package delivery

import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

val ops = LoggerFactory.getLogger("delivery")

class ConfigurationError(message: String) : IllegalArgumentException(message)

fun fileCeiling(raw: String = System.getenv("FILE_CEILING_MB") ?: "499"): Int =
    raw.toIntOrNull()?.takeIf { it in 2..100000 }
        ?: throw ConfigurationError("FILE_CEILING_MB must be a whole number from 2 to 100000 (decimal MB).")

private fun folder(path: Path) {
    if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !Files.isReadable(path) ||
        !Files.isWritable(path) || !Files.isExecutable(path))
        throw ConfigurationError("Check DATA_PATH and ownership of ${path.fileName}. The container needs read/write access as UID 10001.")
}

// Inspect the mount before SQLite or Vault can create anything.
fun prepareData(root: Path, allowNew: Boolean, requireNew: Boolean): Boolean {
    if (allowNew) Files.createDirectories(root)
    folder(root)
    if (Files.exists(root.resolve(".restore-in-progress")))
        throw ConfigurationError("Restore interrupted. Inspect the restore staging directory before starting.")
    val fresh = Files.list(root).use { it.findAny().isEmpty }
    if (fresh) {
        if (!allowNew) throw ConfigurationError("Empty storage. Check DATA_PATH and Compose project. Use ./delivery install only for a new installation.")
        ops.info("Initializing empty storage")
        for (name in listOf("files","temp","database")) Files.createDirectory(root.resolve(name))
    } else {
        if (requireNew) throw ConfigurationError("Initialization requires an empty directory. Existing data was not changed.")
        val db = root.resolve("database/delivery.db")
        val key = root.resolve("database/totp.key")
        if (!Files.isRegularFile(db,NOFOLLOW_LINKS) || Files.size(db) == 0L ||
            !Files.isRegularFile(key,NOFOLLOW_LINKS) || Files.size(key) != 32L)
            throw ConfigurationError("Incomplete data. Check the volume or restore the database and its matching 32-byte TOTP key.")
        for (name in listOf("files","temp","database")) folder(root.resolve(name))
        if (!Files.isWritable(db) || !Files.isReadable(key))
            throw ConfigurationError("Check permissions on delivery.db and totp.key for UID 10001.")
    }
    return fresh
}

fun Store.ready(): Boolean = try {
    tx { check(one("SELECT id FROM settings WHERE id=1") != null) }
    check(Files.isReadable(root.resolve("database/delivery.db")))
    check(Files.size(root.resolve("database/totp.key")) == 32L)
    for (path in listOf(root.resolve("database"), files, temp)) {
        folder(path)
        Files.delete(Files.createTempFile(path, ".probe-", null))
    }
    true
} catch (e: Exception) {
    ops.warn("Readiness failed. Check database, disk space and mount permissions ({})",e.javaClass.simpleName)
    false
}
