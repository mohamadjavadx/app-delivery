package delivery

import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.sql.Connection

const val EXPIRY = 2 * 60 * 60 * 1000L
private fun Row.expiry() = num("updated") + EXPIRY
private fun Row.status() = mapOf(
    "id" to this["id"], "offset" to this["confirmed"], "chunkSize" to this["chunk"],
    "maxBytes" to this["maxBytes"], "size" to this["bytes"], "filename" to this["filename"],
    "fingerprint" to this["fingerprint"], "expires" to expiry(), "buildId" to this["buildId"],
    "state" to if (this["buildId"] == null) "pending" else "complete",
    "buildType" to json.fromJson(text("metadata"),Metadata::class.java).type
)

class Uploads(private val store: Store) {
    // Fixed pool avoids creating an unbounded lock map for untrusted request IDs.
    private val locks = Array(257) { Mutex() }
    private fun lock(id: String) = locks[Math.floorMod(id.hashCode(), locks.size)]
    private fun Connection.find(id: String) = one("SELECT * FROM uploads WHERE id=?",id)

    private fun discard(id: String) {
        Files.deleteIfExists(store.temp.resolve(id))
        store.tx { runSql("DELETE FROM uploads WHERE id=?", id) }
    }

    // A process can stop between the final atomic rename and SQLite's commit.
    // A pending row is authoritative until the build and offset commit together.
    private fun reconcile(row: Row): Boolean {
        val id = row.text("id")
        val temp = store.temp.resolve(id)
        val final = store.files.resolve(id)
        if (Files.notExists(temp) && Files.exists(final)) Files.move(final,temp,ATOMIC_MOVE)
        val offset = row.num("confirmed")
        if (Files.notExists(temp)) return offset == 0L
        if (Files.size(temp) < offset) return false
        if (Files.size(temp) > offset) RandomAccessFile(temp.toFile(),"rw").use { it.setLength(offset) }
        return true
    }

    fun startup() {
        for (row in store.tx { query("SELECT * FROM uploads WHERE buildId IS NULL") }) {
            if (!reconcile(row)) discard(row.text("id"))
        }
        for ((dir,sql) in listOf(
            store.temp to "SELECT id AS name FROM uploads WHERE buildId IS NULL",
            store.files to "SELECT storage AS name FROM builds"
        )) {
            val names = store.tx { query(sql).map { it.text("name") }.toSet() }
            Files.list(dir).use { paths -> paths.forEach {
                val name = it.fileName.toString()
                if (name.matches(Regex("[a-zA-Z0-9_-]{43}")) && name !in names) Files.deleteIfExists(it)
            } }
        }
    }

    suspend fun sweep() {
        val expired = store.tx {
            runSql("DELETE FROM sessions WHERE expires<=?",store.clock())
            query("SELECT id FROM uploads WHERE updated<=?", store.clock()-EXPIRY)
        }
        for (row in expired) {
            val id = row.text("id")
            lock(id).withLock {
                val current = store.tx { find(id) }
                if (current != null && current.expiry() <= store.clock()) discard(id)
            }
        }
        store.drain()
    }

    fun create(data: Fields, user: Row): Row = store.tx {
        val name = data.field("filename",240,true)
        val limits = settings()
        val max = fileLimit(name,limits)
        val size = data["fileSize"]?.toLongOrNull() ?: fail(400,"Invalid file size.")
        if (size > max) tooLarge(max)
        checkInput(size > 0,"Empty file.")
        val fingerprint = data.field("fingerprint",64)
        checkInput(fingerprint.matches(Regex("[0-9a-f]{64}")), "Missing file fingerprint.")
        val id = token()
        runSql("""INSERT INTO uploads(id,owner,metadata,filename,bytes,fingerprint,chunk,maxBytes,updated)
            VALUES(?,?,?,?,?,?,?,?,?)""",id,user["id"],json.toJson(metadata(data)),name,size,fingerprint,
            limits.num("chunk")*1048576L,max,store.clock())
        find(id)!!.status()
    }

    suspend fun handle(call: ApplicationCall, action: String): Row = withContext(Dispatchers.IO) {
        val id = call.parameters["id"] ?: fail(404,"Unknown upload.")
        val user = call.user(store,true)
        lock(id).withLock {
            val row = store.tx { find(id) }?.takeIf { it["owner"] == user["id"] } ?: fail(404,"Unknown upload.")
            if (row.expiry() <= store.clock()) {
                discard(id)
                fail(410,"Upload expired. Start again.")
            }
            if (row["buildId"] != null) return@withLock row.status()
            if (action == "cancel") {
                discard(id)
                return@withLock mapOf("state" to "cancelled")
            }
            if (!reconcile(row)) {
                discard(id)
                fail(410,"Upload storage is incomplete. Start again.")
            }
            if (action == "status") return@withLock row.status()
            val offset = row.num("confirmed")
            if (call.request.header("Upload-Offset")?.toLongOrNull() != offset) fail(409,"Check upload offset.")
            val total = row.num("bytes")
            val length = minOf(row.num("chunk"), total-offset)
            val declared = call.request.contentLength()
            if (declared != null && declared > length) fail(413, "Chunk too large. Expected $length bytes.")
            val path = store.temp.resolve(id)
            RandomAccessFile(path.toFile(),"rw").use { file ->
                file.seek(offset)
                try {
                    val count = call.receiveChannel().writeBounded(file,length,row.num("maxBytes"))
                    checkInput(count == length,"Incomplete chunk.")
                } catch (e: Throwable) {
                    file.setLength(offset)
                    throw e
                }
            }
            call.user(store,true)
            if (offset+length == total) {
                val meta = json.fromJson(row.text("metadata"),Metadata::class.java)
                store.publish(id,meta,row.text("filename"),user.text("name"),total) {}
            } else {
                store.tx { runSql("UPDATE uploads SET confirmed=?,updated=? WHERE id=?",offset+length,store.clock(),id) }
            }
            store.tx { find(id)!! }.status()
        }
    }
}

fun Application.uploads(store: Store): Uploads {
    val uploads = Uploads(store)
    uploads.startup()
    launch(Dispatchers.IO) {
        var lowSpace = false
        while (isActive) {
            try {
                val available = store.root.toFile().usableSpace
                val low = available < maxOf(1_000_000_000L,store.ceiling * 2_000_000L)
                if (low && !lowSpace) ops.warn("Low storage: {} MB free. Expand the data volume.",available/1_000_000)
                if (!low && lowSpace) ops.info("Storage recovered")
                lowSpace = low
                uploads.sweep()
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { log.warn("Storage cleanup will retry: {}", e.javaClass.simpleName) }
            delay(60_000)
        }
    }
    return uploads
}

fun Route.uploadRoutes(store: Store, uploads: Uploads) {
    post("/api/uploads") {
        val user = call.user(store,true)
        call.reply(uploads.create(call.fields(),user),201)
    }
    get("/api/uploads/{id}") { call.reply(uploads.handle(call,"status")) }
    patch("/api/uploads/{id}") { call.reply(uploads.handle(call,"write")) }
    delete("/api/uploads/{id}") { call.reply(uploads.handle(call,"cancel")) }
}
