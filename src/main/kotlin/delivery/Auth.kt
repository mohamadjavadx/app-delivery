package delivery

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.sql.Connection

private const val CLAIM_SECONDS = 600
private const val SESSION_SECONDS = 30 * 86400
private const val PUBLIC_USER = "u.id, u.name, u.role"
private fun Store.cookieName() = when {
    site.base.isEmpty() -> if (secure) "__Host-delivery" else "delivery"
    else -> (if (secure) "__Secure-delivery-" else "delivery-") + hash(site.base).take(16)
}
fun ApplicationCall.key(store: Store) = hash(request.cookies[store.cookieName()].orEmpty())

fun ApplicationCall.setSession(store: Store, value: String, seconds: Int) {
    response.cookies.append(Cookie(store.cookieName(), value, path = store.site.base.ifEmpty { "/" }, secure = store.secure, httpOnly = true,
        maxAge = seconds, extensions = mapOf("SameSite" to "Lax")))
}

private fun Connection.current(key: String, time: Long) =
    one("SELECT $PUBLIC_USER FROM users u JOIN sessions s ON u.id=s.userId WHERE s.token=? AND s.mode='active' AND s.expires>? AND u.active=1", key, time)

fun ApplicationCall.user(store: Store, developer: Boolean = false): Row {
    val who = store.tx { current(key(store), store.clock()) } ?: fail(401, "Please sign in.")
    if (developer && who["role"] != "Developer") fail(403, "Developer access required.")
    return who
}

private fun Connection.pending(key: String, time: Long) =
    one("SELECT * FROM sessions WHERE token=? AND mode!='active' AND expires>?", key, time)

private fun Connection.first() = one("SELECT initialized FROM settings")!!.num("initialized") == 0L
private fun Connection.busy(time: Long) = one("SELECT 1 FROM sessions WHERE mode='bootstrap' AND expires>?", time) != null

private class Attempts {
    private val counters = mutableMapOf<String, Int>()
    private var window = 0L
    @Synchronized fun count(key: String, time: Long, max: Int = 8) {
        if (window != time / 60000) {
            counters.clear()
            window = time / 60000
        }
        if (counters.merge(key, 1, Int::plus)!! > max) fail(429, "Too many attempts. Try again in a minute.")
    }
}

fun username(data: Fields) = data.field("username", 64, true).also {
    checkInput(it.matches(Regex("[a-zA-Z0-9_.@-]{2,64}")), "Use 2–64 letters, digits or . _ @ -")
}

suspend fun ApplicationCall.qr(content: String) {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 1, 1)
    val size = matrix.width
    val svg = buildString {
        append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $size $size" shape-rendering="crispEdges"><rect width="100%" height="100%" fill="white"/><path d="""")
        for (y in 0 until size) for (x in 0 until size) if (matrix[x, y]) append("M$x ${y}h1v1h-1z")
        append("\"/></svg>")
    }
    respondText(svg, ContentType.parse("image/svg+xml"))
}

fun Route.authRoutes(store: Store) {
    val tries = Attempts()
    val dummy = passwordHash(token())
    get("/api/session") {
        val key = call.key(store)
        val time = store.clock()
        val result = store.tx {
            val who = current(key, time)
            val pending = pending(key, time)
            when {
                who != null -> mapOf("state" to "active", "user" to who)
                pending != null && pending["secret"] != null ->
                    mapOf("state" to "enroll", "secret" to store.vault.decrypt(pending.text("secret")))
                pending != null -> mapOf("state" to "verify")
                first() -> mapOf("state" to if (busy(time)) "busy" else "first")
                else -> mapOf("state" to "login")
            }
        }
        call.reply(result)
    }
    post("/api/login") {
        val data = call.fields()
        val name = username(data)
        val password = data["password"].orEmpty()
        val time = store.clock()
        tries.count("login", time, 80)
        tries.count("user:" + name.lowercase(), time)
        val setup = data["setup"] == "true"
        val prior = store.tx { one("SELECT * FROM users WHERE name=? AND active=1", name) }
        val encoded = withContext(Dispatchers.Default) {
            if (setup) {
                checkInput(password == data["confirm"], "Passwords do not match.")
                passwordHash(password)
            } else {
                if (password.length > 256 || !matches(password, prior?.text("password") ?: dummy) || prior == null)
                    fail(401, "Incorrect username or password.")
                null
            }
        }
        val raw = token()
        store.tx {
            runSql("DELETE FROM sessions WHERE expires<=?", time)
            if (setup) {
                if (!first() || busy(time)) fail(409, "Setup is closed or already in progress.")
            } else {
                if (prior != one("SELECT * FROM users WHERE name=? AND active=1", name))
                    fail(409, "Account changed. Sign in again.")
            }
            val enrollment = if (prior?.get("secret") == null) store.vault.encrypt(secret()) else null
            runSql("DELETE FROM sessions WHERE token=?", call.key(store))
            runSql("INSERT INTO sessions(token,userId,expires,mode,secret,name,password) VALUES(?,?,?,?,?,?,?)",
                hash(raw), prior?.get("id"), time + CLAIM_SECONDS * 1000,
                if (setup) "bootstrap" else "pending", enrollment, name, encoded)
        }
        call.setSession(store, raw, CLAIM_SECONDS)
        call.reply()
    }
    post("/api/account/enroll") {
        val who = call.user(store)
        val data = call.fields()
        val time = store.clock()
        tries.count("replace:" + who["id"], time, 5)
        val prior = store.tx { one("SELECT * FROM users WHERE id=?",who["id"])!! }
        val password = data["password"].orEmpty()
        val passwordOk = withContext(Dispatchers.Default) {
            password.length <= 256 && matches(password,prior.text("password"))
        }
        val seed = store.vault.decrypt(prior.text("secret"))
        val step = time / 30000
        val code = data.field("code",6,true)
        val valid = (step-1..step+1).firstOrNull { it > prior.num("lastStep") && same(code,otp(seed,it)) }
        if (!passwordOk || valid == null) fail(400,"Check your password and enter a fresh code.")
        val raw = token()
        store.tx {
            val key = call.key(store)
            if (current(key,time) != who || one("SELECT * FROM users WHERE id=?",who["id"]) != prior)
                fail(409,"Account changed. Sign in again.")
            runSql("UPDATE users SET lastStep=? WHERE id=?",valid,who["id"])
            runSql("DELETE FROM sessions WHERE token=? OR (userId=? AND mode='replace')",key,who["id"])
            runSql("INSERT INTO sessions(token,userId,expires,mode,secret,name) VALUES(?,?,?,'replace',?,?)",
                hash(raw),who["id"],time + CLAIM_SECONDS*1000,store.vault.encrypt(secret()),who["name"])
        }
        call.setSession(store,raw,CLAIM_SECONDS)
        call.reply()
    }
    get("/api/enrollment.svg") {
        val p = store.tx { pending(call.key(store), store.clock()) } ?: fail(401, "Sign in again.")
        if (p["secret"] == null) fail(403, "Already enrolled.")
        val key = store.vault.decrypt(p.text("secret"))
        val label = p.text("name").encodeURLParameter()
        call.qr("otpauth://totp/App%20Delivery:$label?secret=$key&issuer=App%20Delivery")
    }
    post("/api/verify") {
        val code = call.fields().field("code", 6, true)
        val key = call.key(store)
        val time = store.clock()
        val raw = token()
        tries.count("verify", time, 120)
        store.tx {
            val p = pending(key, time) ?: fail(401, "Sign in again.")
            tries.count("otp:" + p.text("name").lowercase(), time)
            val firstLogin = p["mode"] == "bootstrap"
            val u = one("SELECT * FROM users WHERE id=? AND active=1", p["userId"])
            if (firstLogin && !first()) fail(409, "Setup is closed.")
            if (!firstLogin && u == null) fail(401, "Sign in again.")
            val replacing = p["mode"] == "replace"
            if (!replacing && p["secret"] != null && u?.get("secret") != null) fail(409, "Already enrolled.")
            val encrypted = (p["secret"] ?: u?.get("secret")) as? String ?: fail(401, "Sign in again.")
            val secret = store.vault.decrypt(encrypted)
            val step = time / 30000
            val valid = (step-1..step+1).firstOrNull { (replacing || it > (u?.num("lastStep") ?: -1L)) && same(code, otp(secret, it)) }
                ?: fail(400, "Invalid or already used code. Try the next code.")
            val id = if (firstLogin) {
                runSql("INSERT INTO users(name,password,role,secret,lastStep) VALUES(?,?,'Developer',?,?)",
                    p["name"], p["password"], encrypted, valid)
                runSql("UPDATE settings SET initialized=1")
                one("SELECT id FROM users WHERE name=?", p["name"])!!.num("id")
            } else {
                runSql("UPDATE users SET secret=?,lastStep=? WHERE id=?", encrypted, valid, p["userId"])
                p.num("userId")
            }
            if (replacing) runSql("DELETE FROM sessions WHERE userId=?",id)
            runSql("DELETE FROM sessions WHERE token=? OR (userId=? AND mode!='active')", key, id)
            runSql("INSERT INTO sessions(token,userId,expires,mode) VALUES(?,?,?,'active')",
                hash(raw), id, time + SESSION_SECONDS * 1000L)
        }
        call.setSession(store, raw, SESSION_SECONDS)
        call.reply()
    }
    post("/api/logout") {
        store.tx { runSql("DELETE FROM sessions WHERE token=?", call.key(store)) }
        call.setSession(store, "", 0)
        call.reply()
    }
}

// Only available to an operator with filesystem access. Never re-enable first login.
fun recover(store: Store, args: Array<String>) {
    require(args.size == 2 && args[0] == "recover") { "Usage: app-delivery recover USERNAME" }
    val console = requireNotNull(System.console()) { "Interactive terminal required." }
    val pass = String(console.readPassword("New password: "))
    require(pass == String(console.readPassword("Repeat password: ")))
    val encoded = passwordHash(pass)
    store.tx {
        val id = requireNotNull(one("SELECT id FROM users WHERE name=? AND role='Developer'", args[1]))["id"]
        runSql("DELETE FROM sessions WHERE userId=?", id)
        runSql("UPDATE users SET active=1, password=?, secret=NULL, lastStep=-1 WHERE id=?", encoded, id)
    }
    println("Account recovered. Enroll an authenticator on the next login.")
}
