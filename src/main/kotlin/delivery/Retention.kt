package delivery

import java.io.IOException
import java.nio.file.Files
import java.sql.Connection

fun Connection.removeBuild(id: Long) {
    if (runSql("INSERT INTO garbage(storage) SELECT storage FROM builds WHERE id=?", id) == 0)
        fail(404, "Build unavailable.")
    runSql("DELETE FROM builds WHERE id=?", id)
}

// Pinning removes a build from the ordinary retention budget.
fun Connection.prune() {
    val excess = query("""
        SELECT id FROM (
          SELECT id, row_number() OVER (PARTITION BY appId, branch, type ORDER BY id DESC) AS position
          FROM builds WHERE pin=0
        ) WHERE position > (SELECT retention FROM settings)
    """.trimIndent())
    for (row in excess) removeBuild(row.num("id"))
}

// Journal deletions with the database change. A failed unlink can be retried later.
fun Store.drain() {
    for (entry in tx { query("SELECT storage FROM garbage") }) {
        val name = entry.text("storage")
        try {
            Files.deleteIfExists(files.resolve(name))
            tx { runSql("DELETE FROM garbage WHERE storage=?", name) }
        } catch (e: IOException) { ops.warn("File cleanup failed, will retry ({})",e.javaClass.simpleName) }
    }
}
