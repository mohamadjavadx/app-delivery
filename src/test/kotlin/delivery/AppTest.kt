package delivery

import com.google.gson.JsonParser
import io.ktor.client.*
import io.ktor.client.plugins.cookies.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

private const val PASS = "long-example-test-password"
private suspend fun HttpResponse.data(expected: Int = 200) = bodyAsText().let {
    assertEquals(it.take(256), expected, status.value)
    JsonParser.parseString(it).asJsonObject
}
private suspend fun HttpClient.send(path: String, vararg args: Pair<String,Any>, status: Int = 200) =
    post("/api/$path") {
        header("X-Delivery", "1")
        setBody(json.toJson(mapOf(*args)))
    }.data(status)

private suspend fun HttpClient.session() = get("/api/session").data()
private suspend fun HttpClient.claim(status: Int = 200) =
    send("login", "username" to "admin", "password" to PASS, "confirm" to PASS, "setup" to true, status = status)

class AppTest {
    private var time = 1_800_000_000_000L
    private fun portal(test: suspend ApplicationTestBuilder.(HttpClient, Store) -> Unit) {
        val root = Files.createTempDirectory("delivery-test")
        try {
            testApplication {
                val store = Store(root,"http://localhost:8080") { time }
                application { delivery(store) }
                val browser = createClient { install(HttpCookies) }
                test(browser, store)
            }
        } finally { root.toFile().deleteRecursively() }
    }

    private suspend fun HttpClient.enroll(): String {
        val secret = session()["secret"].asString
        send("verify", "code" to otp(secret, time/30000))
        return secret
    }

    @Test fun firstClaimAndLogin() = portal { browser, store ->
        assertEquals("first", browser.session()["state"].asString)
        assertEquals(403, client.post("/api/login").status.value)
        browser.claim()
        assertEquals("busy", client.session()["state"].asString)
        client.claim(409)
        assertEquals(200, browser.get("/api/enrollment.svg").status.value)
        val secret = browser.enroll()
        assertEquals("Developer", browser.session()["user"].asJsonObject["role"].asString)
        assertFalse(store.tx { one("SELECT secret FROM users")!!["secret"] } == secret)
        browser.send("logout")
        client.claim(409)
        browser.send("login", "username" to "admin", "password" to PASS)
        browser.send("verify", "code" to otp(secret,time/30000),status=400)
        time += 30000
        browser.send("verify", "code" to otp(secret,time/30000))
        assertEquals("active", browser.session()["state"].asString)
    }
}
