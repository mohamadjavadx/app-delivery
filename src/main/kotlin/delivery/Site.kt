package delivery

import java.net.URI

/** Only canonical literal segments. Never infer links or trust from forwarded headers. */
class Site(value: String) {
    val origin: String
    val base: String
    val secure: Boolean
    val collection: String
    val builds: String

    init {
        val message = "Set PUBLIC_URL to https://host or https://host/path without credentials, query or fragment. HTTP is local only."
        val url = try { URI(value) } catch (_: Exception) { throw IllegalArgumentException(message) }
        val host = requireNotNull(url.host) { message }.lowercase()
        secure = url.scheme == "https"
        require(secure || (url.scheme == "http" && host in setOf("localhost","127.0.0.1","[::1]"))) { message }
        require(url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null &&
            !url.rawAuthority.endsWith(":") && (url.port == -1 || url.port in 1..65535)) { message }
        val standard = if (secure) 443 else 80
        origin = "${url.scheme}://$host" + if (url.port in listOf(-1,standard)) "" else ":${url.port}"
        base = url.rawPath.removeSuffix("/")
        require(base.length <= 512 && base.matches(Regex("(/[A-Za-z0-9_~-][A-Za-z0-9._~-]*)*"))) {
            "Invalid PUBLIC_URL path. Use literal path segments without escapes, dots at the start or empty segments."
        }
        collection = if (base.endsWith("/builds")) "" else "/builds"
        builds = base + collection
    }
}
