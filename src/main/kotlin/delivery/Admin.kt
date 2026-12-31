package delivery

import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun Fields.role() = field("role").also { checkInput(it in listOf("Developer", "QA"), "Invalid role.") }
private fun Fields.limit(k: String, max: Int) = field(k).toIntOrNull()?.takeIf { it in 1..max }
    ?: fail(400, "Enter a whole number from 1 to $max for $k.")

fun Route.adminRoutes(store: Store) {
    get("/api/admin") {
        call.user(store, true)
        call.reply(store.tx {
            mapOf("users" to query("SELECT id,name,role,active,secret IS NOT NULL AS enrolled FROM users ORDER BY name"),
                "apps" to query("SELECT id,name FROM apps ORDER BY name"), "settings" to settings(),
                "capacity" to store.root.toFile().usableSpace,
                "usage" to one("SELECT COALESCE(SUM(bytes),0) AS total FROM builds")!!["total"],
                "ceiling" to store.ceiling)
        })
    }
    post("/api/apps") {
        call.user(store, true)
        val data = call.fields()
        val name = data.field("name", 80, true)
        val id = store.tx {
            if (data["id"].isNullOrBlank()) {
                runSql("INSERT INTO apps(name) VALUES(?)", name)
            } else if (runSql("UPDATE apps SET name=? WHERE id=?", name, data["id"]) == 0)
                fail(404, "Unknown application.")
            one("SELECT id FROM apps WHERE name=?", name)!!["id"]
        }
        call.reply(mapOf("id" to id))
    }
    post("/api/users") {
        call.user(store, true)
        val data = call.fields()
        val name = username(data)
        val role = data.role()
        val password = withContext(Dispatchers.Default) { passwordHash(data["password"].orEmpty()) }
        store.tx { runSql("INSERT INTO users(name,role,password) VALUES(?,?,?)", name, role, password) }
        call.reply()
    }
    post("/api/users/{id}") {
        val me = call.user(store, true)
        val id = call.id()
        checkInput(me.num("id") != id, "Use My account for your own credentials.")
        val data = call.fields()
        val password = data["password"]?.let { withContext(Dispatchers.Default) { passwordHash(it) } }
        store.tx {
            if (one("SELECT id FROM users WHERE id=? AND role='Developer' AND active=1", me["id"]) == null)
                fail(403, "Developer access required.")
            if (one("SELECT id FROM users WHERE id=?", id) == null) fail(404, "Unknown account.")
            when (data["action"]) {
                "role" -> runSql("UPDATE users SET role=? WHERE id=?", data.role(), id)
                "enable", "disable" -> runSql("UPDATE users SET active=? WHERE id=?", data["action"] == "enable", id)
                "reset" -> runSql("UPDATE users SET secret=NULL,lastStep=-1 WHERE id=?", id)
                "password" -> runSql("UPDATE users SET password=? WHERE id=?", password ?: fail(400,"Enter a password."), id)
                "revoke" -> Unit
                else -> fail(400, "Unknown user action.")
            }
            runSql("DELETE FROM sessions WHERE userId=?", id)
        }
        call.reply()
    }
    post("/api/account") {
        val me = call.user(store)
        val id = me["id"]
        val data = call.fields()
        val prior = store.tx { one("SELECT password FROM users WHERE id=?", id)!! }.text("password")
        val next = withContext(Dispatchers.Default) {
            val current = data["current"].orEmpty()
            checkInput(current.length <= 256 && matches(current, prior), "Incorrect password.")
            passwordHash(data["password"].orEmpty())
        }
        store.tx {
            if (runSql("UPDATE users SET password=? WHERE id=? AND password=?", next, id, prior) != 1)
                fail(409, "Credentials changed. Sign in again.")
            runSql("DELETE FROM sessions WHERE userId=?", id)
        }
        call.setSession(store, "", 0)
        call.reply()
    }
    post("/api/token") {
        call.user(store, true)
        val value = when (call.fields()["action"]) {
            "rotate" -> token()
            "revoke" -> null
            else -> fail(400, "Choose rotate or revoke.")
        }
        store.tx { runSql("UPDATE settings SET tokenHash=?,lastUsed=NULL", value?.let(::hash)) }
        call.reply(mapOf("token" to value))
    }
    post("/api/settings") {
        call.user(store, true)
        val data = call.fields()
        checkInput(data.isNotEmpty() && data.keys.all { it in setOf("retention", "apk", "zip", "chunk") },
            "Unknown or missing setting.")
        store.tx {
            if ("apk" in data || "zip" in data) {
                runSql("UPDATE settings SET apk=?,zip=?", data.limit("apk",store.ceiling), data.limit("zip",store.ceiling))
            }
            if ("chunk" in data)
                runSql("UPDATE settings SET chunk=?", data.limit("chunk",store.maxChunk))
            if ("retention" in data) {
                runSql("UPDATE settings SET retention=?",data.limit("retention",10000))
                prune()
            }
        }
        store.drain()
        call.reply()
    }
}
