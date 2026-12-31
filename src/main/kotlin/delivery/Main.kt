package delivery

import com.google.gson.Gson
import com.google.gson.JsonParser
import freemarker.template.Configuration
import freemarker.template.TemplateExceptionHandler
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*
import kotlinx.io.readByteArray
import io.ktor.utils.io.readRemaining
import java.nio.file.Path
import java.sql.SQLException

val json = Gson()
suspend fun ApplicationCall.reply(value: Any = mapOf("ok" to true), code: Int = 200) =
    respondText(json.toJson(value), ContentType.Application.Json, HttpStatusCode.fromValue(code))

typealias Fields = Map<String, String>
suspend fun ApplicationCall.fields(): Fields {
    val bytes = receiveChannel().readRemaining(65537).readByteArray()
    if (bytes.size > 65536) fail(413, "Request too large.")
    return try {
        JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject.entrySet().associate {
            it.key to if (it.value.isJsonNull) "" else it.value.asString
        }
    } catch (_: RuntimeException) { fail(400, "Expected a JSON object with simple values.") }
}

fun Fields.field(key: String, max: Int = 160, required: Boolean = false): String {
    val v = get(key).orEmpty().trim()
    checkInput(v.length <= max && (!required || v.isNotEmpty()) && '\u0000' !in v, "Invalid $key.")
    return v
}

fun ApplicationCall.id() = parameters["id"]?.toLongOrNull() ?: fail(400, "Invalid ID.")
fun main(args: Array<String>) {
    val store = try {
        val url = System.getenv("PUBLIC_URL") ?: "http://localhost:8080"
        val init = args.contentEquals(arrayOf("init"))
        val directory = System.getenv("DATA_DIR")
        Store(Path.of(directory ?: "data"), url, allowNew = init || (directory == null && args.isEmpty()), requireNew = init)
    } catch (e: Exception) {
        val message = when (e) {
            is ConfigurationError -> e.message
            is IllegalArgumentException -> "Check PUBLIC_URL. Use an HTTPS origin and optional literal path without credentials, query or fragment."
            else -> "Check SQLite integrity, disk capacity and storage ownership (UID 10001)."
        }
        ops.error("Startup failed ({}). {}",e.javaClass.simpleName,message)
        kotlin.system.exitProcess(1)
    }
    if (args.isNotEmpty()) {
        store.use { if (args.contentEquals(arrayOf("init"))) ops.info("Storage initialized") else recover(it,args) }
        return
    }
    ops.info("Serving on container port 8080. Upload ceiling {} MB",store.ceiling)
    embeddedServer(Netty, port = 8080) { delivery(store) }.start(wait = true)
}

fun Application.delivery(store: Store) {
    val template = Configuration(Configuration.VERSION_2_3_34).apply {
        setClassForTemplateLoading(Store::class.java, "/templates/")
        defaultEncoding = "UTF-8"
        templateExceptionHandler = TemplateExceptionHandler.RETHROW_HANDLER
    }
    install(IgnoreTrailingSlash)
    install(StatusPages) {
        exception<Problem> { call, e ->
            if (call.request.httpMethod != HttpMethod.Get && (call.request.path().endsWith("/api/builds") ||
                call.request.path().contains("/api/uploads"))) ops.warn("Upload request rejected (HTTP {})",e.status)
            call.reply(mapOf("error" to e.message), e.status)
        }
        exception<Throwable> { call, e ->
            if (e is CancellationException) throw e
            if (e is SQLException && e.errorCode == 19) {
                call.reply(mapOf("error" to "Name or record already exists."), 409)
            } else {
                ops.error("Unexpected request failure ({}) at {}", e.javaClass.simpleName,
                    e.stackTrace.firstOrNull { it.className.startsWith("delivery.") } ?: "framework")
                call.reply(mapOf("error" to "Request failed. Please try again."), 500)
            }
        }
    }
    intercept(ApplicationCallPipeline.Plugins) {
        call.response.header("Cache-Control", "no-store")
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Referrer-Policy", "no-referrer")
        call.response.header("Content-Security-Policy",
            "default-src 'self'; frame-ancestors 'none'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; object-src 'none'; base-uri 'none'; form-action 'self'")
        val req = call.request
        if (req.httpMethod != HttpMethod.Get && req.httpMethod != HttpMethod.Head &&
            !(req.httpMethod == HttpMethod.Post && req.path().removeSuffix("/") == store.site.base + "/api/builds")) {
            val origin = req.header("Origin")
            if (req.header("X-Delivery") != "1" || (origin != null && origin != store.origin))
                fail(403, "Use the configured application origin.")
        }
    }
    monitor.subscribe(ApplicationStopped) { store.close() }
    val sessions = uploads(store)
    fun Route.portal() {
        get("/health/live") { call.respondText("OK") }
        for (path in listOf("/health","/health/ready")) get(path) {
            if (withContext(Dispatchers.IO) { store.ready() }) call.respondText("OK")
            else call.respondText("Unavailable",status=HttpStatusCode.ServiceUnavailable)
        }
        authRoutes(store)
        adminRoutes(store)
        buildRoutes(store)
        uploadRoutes(store,sessions)
        for (asset in listOf("app.css", "app.js", "manage.js", "transfer.js")) {
            get("/$asset") {
                val text = Store::class.java.getResourceAsStream("/web/$asset")?.bufferedReader()?.use { it.readText() }
                    ?: fail(404, "Missing asset.")
                call.respondText(text, if (asset.endsWith(".css")) ContentType.Text.CSS else ContentType.parse("text/javascript"))
            }
        }
        for (route in listOf("/", "/login", "/verify", "/setup-totp", "/upload", "${store.site.collection}/{id}/edit",
            "/applications", "/users", "/settings", "/account", store.site.collection).filter { it.isNotEmpty() }) {
            get(route) {
                val output = java.io.StringWriter()
                template.getTemplate("app.ftlh").process(mapOf("origin" to store.origin, "base" to store.site.base), output)
                call.respondText(output.toString(), ContentType.Text.Html)
            }
        }
    }
    routing {
        if (store.site.base.isEmpty()) portal()
        else route(store.site.base) { portal() }
    }
}
