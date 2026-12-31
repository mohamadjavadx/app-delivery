package delivery

import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement

typealias Row = Map<String, Any?>
fun Row.text(k: String) = this[k]?.toString().orEmpty()
fun Row.num(k: String) = (this[k] as Number).toLong()

class Problem(val status: Int, message: String) : RuntimeException(message)
fun fail(status: Int, message: String): Nothing = throw Problem(status, message)
fun checkInput(ok: Boolean, message: String) { if (!ok) fail(400, message) }
fun now() = System.currentTimeMillis()

private fun PreparedStatement.bind(values: Array<out Any?>) {
    values.forEachIndexed { index, value -> setObject(index + 1, value) }
}

fun Connection.runSql(sql: String, vararg args: Any?): Int =
    prepareStatement(sql).use { it.bind(args); it.executeUpdate() }

fun Connection.query(sql: String, vararg args: Any?): List<Row> = prepareStatement(sql).use { stmt ->
    stmt.bind(args)
    stmt.executeQuery().use { rs ->
        val columns = (1..rs.metaData.columnCount).map { rs.metaData.getColumnLabel(it) }
        buildList {
            while (rs.next()) add(columns.associateWith { rs.getObject(it) })
        }
    }
}

fun Connection.one(sql: String, vararg args: Any?) = query(sql, *args).firstOrNull()
fun Connection.settings() = one("SELECT retention,apk,zip,chunk,lastUsed,tokenHash IS NOT NULL AS tokenActive FROM settings")!!

/** One connection per process. Never perform network transfers inside a transaction. */
class Store(val root: Path, publicUrl: String,
            allowNew: Boolean = true, requireNew: Boolean = false,
            val ceiling: Int = fileCeiling(), val clock: () -> Long = ::now) : AutoCloseable {
    val site = Site(publicUrl)
    val origin = site.origin
    private val fresh = prepareData(root,allowNew,requireNew)
    val temp = root.resolve("temp")
    val files = root.resolve("files")
    private val dbDir = root.resolve("database")
    private val db = DriverManager.getConnection("jdbc:sqlite:${dbDir.resolve("delivery.db")}")
    val secure = site.secure
    val maxChunk = (ceiling * 1_000_000L / 1048576L).toInt()
    val vault = Vault(dbDir.resolve("totp.key"), fresh)

    init {
        db.createStatement().use {
            it.execute("PRAGMA foreign_keys=ON")
            it.execute("PRAGMA journal_mode=WAL")
            it.execute("PRAGMA busy_timeout=5000")
        }
        val version = db.one("PRAGMA user_version")!!.num("user_version")
        if (version !in 0L..1L || (!fresh && version == 0L))
            throw ConfigurationError("Unsupported database schema. Use a compatible image or restore the matching backup.")
        ops.info("SQLite schema version {}",version)
        if (version == 0L) tx {
            val sql = javaClass.getResourceAsStream("/schema.sql")!!.bufferedReader().use { it.readText() }
            createStatement().use { stmt -> sql.split(';').filter(String::isNotBlank).forEach { stmt.execute(it) } }
            runSql("UPDATE settings SET apk=min(apk,?),zip=min(zip,?),chunk=min(chunk,?)",ceiling,ceiling,maxChunk)
            ops.info("Created schema version 1")
        }
        val limits = db.settings()
        if (limits.num("apk") > ceiling || limits.num("zip") > ceiling || limits.num("chunk") > maxChunk)
            throw ConfigurationError("Stored limits exceed FILE_CEILING_MB. Restore the prior ceiling, lower limits and chunk size in Settings, then retry.")
        try {
            db.query("SELECT secret FROM users WHERE secret IS NOT NULL").forEach { vault.decrypt(it.text("secret")) }
        } catch (_: Exception) {
            throw ConfigurationError("Cannot decrypt authenticator data. Restore the matching TOTP key and database.")
        }
    }

    @Synchronized
    fun <T> tx(work: Connection.() -> T): T {
        db.autoCommit = false
        try {
            val result = db.work()
            db.commit()
            return result
        } catch (e: Throwable) {
            db.rollback()
            throw e
        } finally {
            db.autoCommit = true
        }
    }

    @Synchronized override fun close() = db.close()
}
