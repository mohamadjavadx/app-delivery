package delivery

import java.net.URI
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
class Store(val root: Path, val origin: String, val clock: () -> Long = ::now) : AutoCloseable {
    val temp = Files.createDirectories(root.resolve("temp"))
    val files = Files.createDirectories(root.resolve("files"))
    private val dbDir = Files.createDirectories(root.resolve("database"))
    private val db = DriverManager.getConnection("jdbc:sqlite:${dbDir.resolve("delivery.db")}")
    val secure = origin.startsWith("https://")
    val ceiling = (System.getenv("FILE_CEILING_MB") ?: "499").toInt().also { require(it in 450..100000) }
    val maxChunk = (ceiling * 1_000_000L / 1048576L).toInt()
    val vault = Vault(dbDir.resolve("totp.key"))

    init {
        val u = URI(origin)
        require(u.host != null && u.rawAuthority != null && u.userInfo == null &&
            origin == "${u.scheme}://${u.rawAuthority}" &&
            (secure || (u.scheme == "http" && u.host in listOf("localhost", "127.0.0.1")))) {
            "Set PUBLIC_URL to a single HTTPS origin, or HTTP on localhost."
        }
        db.createStatement().use {
            it.execute("PRAGMA foreign_keys=ON")
            it.execute("PRAGMA journal_mode=WAL")
            it.execute("PRAGMA busy_timeout=5000")
        }
        val version = db.one("PRAGMA user_version")!!.num("user_version")
        require(version in 0..1) { "Unknown database version" }
        if (version == 0L) tx {
            val sql = javaClass.getResourceAsStream("/schema.sql")!!.bufferedReader().use { it.readText() }
            createStatement().use { stmt -> sql.split(';').filter(String::isNotBlank).forEach { stmt.execute(it) } }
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
