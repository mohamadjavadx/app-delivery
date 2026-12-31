package delivery

import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.RandomAccessFile
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.sql.Connection

data class Metadata(val app: Long, val branch: String, val type: String, val version: Long?,
                    val title: String, val note: String, val jira: String, val commit: String)

fun Connection.metadata(data: Fields, editing: Boolean = false): Metadata {
    val app = if (editing) 0L else data.field("application").toLongOrNull() ?: fail(400, "Choose an application.")
    if (!editing && one("SELECT 1 FROM apps WHERE id=?", app) == null) fail(400, "Unknown application.")
    val type = data.field("buildType").lowercase()
    checkInput(type in setOf("stage","prelive","live"), "Invalid build type.")
    val jira = data.field("jiraLink", 2048)
    if (jira.isNotEmpty()) checkInput(runCatching {
        val url = URI(jira)
        url.scheme == "https" && url.host != null && url.userInfo == null
    }.getOrDefault(false), "Use an HTTPS Jira link.")
    val commit = data.field("commit",64)
    checkInput(commit.isEmpty() || commit.matches(Regex("[0-9a-fA-F]{7,64}")), "Invalid commit.")
    val version = data.field("versionCode", 18).takeIf { it.isNotBlank() }?.let {
        it.toLongOrNull()?.takeIf { n -> n in 1..2147483647 } ?: fail(400, "Invalid version code.")
    }
    return Metadata(app, data.field("branch",255,true),type,version,data.field("title",255),
        data.field("description",8000),jira,commit)
}

fun fileLimit(name: String, limits: Row, ci: Boolean = false): Long {
    val extension = name.substringAfterLast('.',"").lowercase()
    checkInput(name.length in 5..240 && name.none { it.isISOControl() || it in "/\\\"" }, "Invalid filename.")
    checkInput(extension == "apk" || (!ci && extension == "zip"), "Unsupported file type.")
    return limits.num(extension) * 1_000_000L
}
fun tooLarge(max: Long): Nothing = fail(413, "File limit is ${max / 1_000_000} MB.")

// Memory use is independent of the file size. Sync before acknowledging any bytes.
suspend fun ByteReadChannel.writeBounded(out: RandomAccessFile, max: Long, limit: Long): Long {
    val buffer = ByteArray(65536)
    var total = 0L
    while (true) {
        val n = readAvailable(buffer)
        if (n < 0) break
        total += n
        if (total > max) {
            if (max == limit) tooLarge(limit)
            fail(413, "Chunk exceeds its expected size. File limit is ${limit/1_000_000} MB.")
        }
        out.write(buffer, 0, n)
    }
    closedCause?.let { throw it }
    out.fd.sync()
    return total
}

fun Store.publish(storage: String, meta: Metadata, filename: String, uploader: String,
                  size: Long, check: Connection.() -> Unit): Long {
    val src = temp.resolve(storage)
    val dst = files.resolve(storage)
    val id = tx {
        check()
        checkInput(size > 0 && Files.size(src) == size, "Incomplete file.")
        runSql("""INSERT INTO builds(appId,branch,type,version,title,note,jira,revision,created,
            uploader,filename,bytes,storage) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            meta.app,meta.branch,meta.type,meta.version,meta.title,meta.note,meta.jira,meta.commit,
            clock(),uploader,filename,size,storage)
        val build = one("SELECT last_insert_rowid() AS id")!!.num("id")
        runSql("UPDATE uploads SET confirmed=bytes,buildId=?,updated=? WHERE id=?",build,clock(),storage)
        prune()
        Files.move(src,dst,ATOMIC_MOVE)
        build
    }
    drain()
    return id
}

private fun Connection.requireToken(value: String) {
    val expected = one("SELECT tokenHash FROM settings")!!.text("tokenHash")
    if (expected.isBlank() || !same(hash(value),expected)) fail(401, "Invalid CI token.")
}

private suspend fun ApplicationCall.ci(store: Store): Long = withContext(Dispatchers.IO) {
    val bearer = request.header("Authorization")?.takeIf { it.startsWith("Bearer ") }?.drop(7)
        ?: fail(401,"CI token required.")
    val limits = store.tx { requireToken(bearer); settings() }
    val max = limits.num("apk") * 1_000_000L
    if ((request.contentLength() ?: 0) > max + 1_000_000) tooLarge(max)
    checkInput(request.contentType().match(ContentType.MultiPart.FormData), "Use multipart form data.")
    val key = token()
    val path = store.temp.resolve(key)
    val data = mutableMapOf<String, String>()
    var name = ""
    var size = 0L
    try {
        receiveMultipart(formFieldLimit = max + 1_000_000).forEachPart { part ->
            try {
                val field = part.name.orEmpty()
                when (part) {
                    is PartData.FileItem -> {
                        checkInput(field == "file" && name.isEmpty(), "Send one APK in the file field.")
                        name = part.originalFileName.orEmpty()
                        fileLimit(name, limits, ci = true)
                        size = RandomAccessFile(path.toFile(), "rw").use { part.provider().writeBounded(it, max, max) }
                    }
                    is PartData.FormItem -> {
                        checkInput(data.size < 10 && part.value.length <= 8000 && field !in data, "Invalid fields.")
                        data[field] = part.value
                    }
                    else -> fail(400, "Unsupported multipart data.")
                }
            } finally { part.dispose() }
        }
        checkInput(size > 0, "Send one nonempty APK.")
        store.publish(key,store.tx { metadata(data) },name,"CI",size) {
            requireToken(bearer)
            runSql("UPDATE settings SET lastUsed=?",store.clock())
        }
    } finally { Files.deleteIfExists(path) }
}

fun Route.buildRoutes(store: Store) {
    post("/api/builds") {
        val id = call.ci(store)
        call.reply(mapOf("id" to id,"url" to "${store.origin}${store.site.builds}?build=$id"),201)
    }
    get("/api/builds") {
        val user = call.user(store)
        call.reply(store.tx {
            mapOf("apps" to query("SELECT id,name FROM apps ORDER BY name"),
                "builds" to query("""SELECT b.id,b.appId,a.name AS app,b.branch,b.type,b.version,b.title,b.note,
                    b.jira,b.revision,b.created,b.uploader,b.filename,b.bytes,b.pin
                    FROM builds b JOIN apps a ON a.id=b.appId ORDER BY b.id DESC"""),
                "limits" to if (user["role"] == "Developer") one("SELECT apk,zip,chunk FROM settings") else null)
        })
    }
    get("/api/builds/{id}/qr") {
        call.user(store)
        val id = call.id()
        store.tx { one("SELECT id FROM builds WHERE id=?",id) } ?: fail(404, "Build unavailable.")
        call.qr("${store.origin}${store.site.builds}?build=$id")
    }
    get("${store.site.collection}/{id}/download") {
        call.user(store)
        val b = store.tx { one("SELECT filename,storage FROM builds WHERE id=?",call.id()) }
            ?: fail(404,"Build unavailable.")
        val file = store.files.resolve(b.text("storage")).toFile()
        if (!file.isFile) fail(404,"File unavailable.")
        call.response.header(HttpHeaders.ContentDisposition,ContentDisposition.Attachment
            .withParameter(ContentDisposition.Parameters.FileName, b.text("filename").replace(Regex("[^A-Za-z0-9._-]"),"_")).toString())
        call.respondFile(file)
    }
    get("/apps/{id}/latest") {
        val params = call.request.queryParameters
        val branch = params["branch"].orEmpty().encodeURLParameter()
        val type = params["type"].orEmpty().encodeURLParameter()
        call.respondRedirect("${store.site.builds}?app=${call.id()}&branch=$branch&type=$type&latest=1")
    }
    post("/api/builds/{id}") {
        call.user(store,true)
        val id = call.id()
        val data = call.fields()
        val retained = store.tx {
            if (one("SELECT id FROM builds WHERE id=?",id) == null) fail(404, "Build unavailable.")
            if (data.containsKey("pin")) {
                runSql("UPDATE builds SET pin=? WHERE id=?",data["pin"].toBoolean(),id)
            } else {
                val m = metadata(data,editing=true)
                runSql("UPDATE builds SET branch=?,type=?,title=?,note=?,jira=? WHERE id=?",
                    m.branch,m.type,m.title,m.note,m.jira,id)
            }
            prune()
            one("SELECT id FROM builds WHERE id=?",id) != null
        }
        store.drain()
        call.reply(mapOf("retained" to retained))
    }
    delete("/api/builds/{id}") {
        call.user(store,true)
        store.tx { removeBuild(call.id()) }
        store.drain()
        call.reply()
    }
}
