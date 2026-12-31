package delivery

import io.ktor.client.request.forms.*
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

    @Test fun replaceAuthenticator() = portal { browser, store ->
        browser.claim()
        val original = browser.enroll()
        time += 30000
        val code = otp(original,time/30000)
        browser.send("account/enroll","password" to "wrong","code" to code,status=400)
        browser.send("account/enroll","password" to PASS,"code" to code)
        assertEquals("enroll",browser.session()["state"].asString)
        fun activeSecret() = store.vault.decrypt(store.tx { one("SELECT secret FROM users")!!.text("secret") })
        assertEquals(original,activeSecret())
        val replacement = browser.enroll()
        assertNotEquals(original,replacement)
        assertEquals(replacement,activeSecret())
    }

    @Test fun publishAndAuthorize() = portal { browser, store ->
        browser.claim()
        browser.enroll()
        val app = browser.send("apps","name" to "Reader")["id"].asLong
        val token = browser.send("token","action" to "rotate")["token"].asString
        browser.send("users","username" to "tester","password" to PASS,"role" to "QA")
        val qa = createClient { install(HttpCookies) }
        qa.send("login","username" to "tester","password" to PASS)
        qa.enroll()
        qa.send("apps","name" to "Test",status=403)
        qa.send("settings",status=403)
        val bytes = ByteArray(90000) { (it%255).toByte() }
        suspend fun publish(status: Int = 201, branch: String = "main", file: ByteArray = bytes) =
            client.post("/api/builds") {
                bearerAuth(token)
                setBody(MultiPartFormDataContent(formData {
                    append("application",app.toString())
                    append("branch",branch)
                    append("file",file, Headers.build {
                        append(HttpHeaders.ContentDisposition,"filename=example.apk")
                        append(HttpHeaders.ContentType,"application/octet-stream")
                    })
                    append("buildType","stage")
                }))
            }.data(status)
        val first = publish()["id"].asLong
        val fileUrl = "/builds/$first/download"
        for (url in listOf(fileUrl, "/api/builds/$first/qr", "/api/builds")) {
            assertEquals(401, client.get(url).status.value)
        }
        val visitor = createClient { install(HttpCookies) }
        val shared = visitor.get("/builds?build=$first")
        assertEquals(200,shared.status.value)
        assertFalse(shared.bodyAsText().contains("example.apk"))
        val latest = visitor.get("/apps/$app/latest?branch=fix%2Fslow&type=stage")
        assertEquals("fix/slow",latest.request.url.parameters["branch"])
        visitor.send("login","username" to "tester","password" to PASS)
        assertEquals(401,visitor.get(fileUrl).status.value)
        time += 30_000
        val seed = store.tx { one("SELECT secret FROM users WHERE name='tester'")!!.text("secret") }
        visitor.send("verify","code" to otp(store.vault.decrypt(seed),time/30000))
        assertArrayEquals(bytes,visitor.get(fileUrl).bodyAsBytes())
        visitor.send("logout")
        assertEquals(401,visitor.get(fileUrl).status.value)
        assertEquals(401,client.get("/builds/$first/download") { bearerAuth(token) }.status.value)
        assertArrayEquals(bytes,qa.get("/builds/$first/download").bodyAsBytes())
        assertEquals(200,qa.get("/api/builds/$first/qr").status.value)
        assertFalse(qa.get("/api/builds").data()["builds"].asJsonArray[0].asJsonObject.has("version"))
        browser.send("builds/$first","pin" to true)
        val second = publish()["id"].asLong
        browser.send("builds/$second","pin" to true)
        repeat(4) { publish() }
        publish(branch="fix/slow")
        assertEquals(6,qa.get("/api/builds").data()["builds"].asJsonArray.size())
        assertEquals(6L, Files.list(store.files).use { it.count() })
        assertEquals(404,qa.get("/builds/3/download").status.value)
        browser.send("settings","retention" to 2,"chunk" to 1,"apk" to 1,"zip" to 2)
        publish(file = ByteArray(1_000_000))
        publish(413,file = ByteArray(1_000_001))
        assertEquals(5,qa.get("/api/builds").data()["builds"].asJsonArray.size())
        browser.send("token","action" to "revoke")
        publish(401)
        browser.send("users/2","action" to "disable")
        assertEquals(401,qa.get("/api/builds").status.value)
    }

    @Test fun resumeAndExpire() = portal { browser, store ->
        browser.claim()
        browser.enroll()
        val app = browser.send("apps","name" to "Maps")["id"].asLong
        suspend fun set(apk: Int, chunk: Int) {
            browser.send("settings","apk" to apk, "zip" to 2,"chunk" to chunk,"retention" to 3)
        }
        browser.send("settings","retention" to 6)
        browser.send("settings","chunk" to 2)
        browser.send("settings","apk" to 1,"zip" to 5)
        browser.send("settings","apk" to 7,"zip" to 0,status=400)
        val limits = store.tx { settings() }
        assertEquals(6L,limits.num("retention"))
        assertEquals(2L,limits.num("chunk"))
        assertEquals(1L,limits.num("apk"))
        assertEquals(5L,limits.num("zip"))
        set(3,1)
        val chunk = ByteArray(1048576) { (it%251).toByte() }
        suspend fun start(size: Int, status: Int = 201) = browser.send("uploads","application" to app,
            "filename" to "map.apk","fileSize" to size,"branch" to "main","buildType" to "stage",
            "fingerprint" to "0".repeat(64),status=status)
        val session = start(chunk.size+1)
        val id = session["id"].asString
        val url = "/api/uploads/$id"
        suspend fun write(offset: Int, bytes: ByteArray, expected: Int = 200) = browser.patch(url) {
            header("Upload-Offset", offset)
            header("X-Delivery","1")
            setBody(bytes)
        }.data(expected)
        write(0,byteArrayOf(1),400)
        assertEquals(0, browser.get(url).data()["offset"].asInt)
        write(0,chunk)
        write(0,chunk,409)
        set(1,2)
        start(1_000_001,413)
        val later = start(1_000_000)
        assertEquals(2097152,later["chunkSize"].asInt)
        val saved = browser.get(url).data()
        assertEquals(1048576,saved["chunkSize"].asInt)
        assertEquals(3000000,saved["maxBytes"].asInt)
        val path = store.temp.resolve(id)
        Files.write(path,byteArrayOf(76),java.nio.file.StandardOpenOption.APPEND)
        Files.move(path,store.files.resolve(id))
        Uploads(store).startup()
        assertEquals(1048576L,Files.size(path))
        time += EXPIRY-1
        val build = write(chunk.size, byteArrayOf(55))["buildId"].asInt
        assertEquals(build,write(chunk.size, byteArrayOf(55))["buildId"].asInt)
        assertArrayEquals(chunk+55.toByte(),browser.get("/builds/$build/download").bodyAsBytes())
        assertEquals(1,browser.get("/api/builds").data()["builds"].asJsonArray.size())
        val pending = "/api/uploads/" + later["id"].asString
        assertEquals(200,browser.get(pending).status.value)
        time++
        assertEquals(410,browser.get(pending).status.value)
        assertEquals(200,browser.get(url).status.value)
    }

    @Test fun webPagesLoad() = portal { _, _ ->
        for (page in listOf("/", "/builds", "/settings", "/upload", "/login", "/account", "/builds/1/edit")) {
            val response = client.get(page)
            assertEquals(200, response.status.value)
            assertTrue(response.bodyAsText().contains("data-origin=\"http://localhost:8080\""))
        }
        for (asset in listOf("app.css", "app.js", "manage.js", "transfer.js")) {
            val response = client.get("/$asset")
            assertEquals(200, response.status.value)
            assertTrue(response.bodyAsText().isNotBlank())
        }
        assertEquals(403, client.post("/api/login") {
            header("Origin","https://other.example")
            header("X-Delivery","1")
        }.status.value)
    }

    @Test fun ownerOnlyAndCancel() = portal { owner, store ->
        owner.claim()
        owner.enroll()
        owner.send("users","username" to "other","password" to PASS,"role" to "Developer")
        val other = createClient { install(HttpCookies) }
        other.send("login","username" to "other","password" to PASS)
        other.enroll()
        val app = owner.send("apps","name" to "Reader")["id"].asLong
        val session = owner.send("uploads","application" to app, "filename" to "demo.apk",
            "branch" to "feature/demo", "buildType" to "Stage", "fileSize" to 32,
            "fingerprint" to "c".repeat(64), status=201)
        val id = session["id"].asString
        val url = "/api/uploads/$id"
        assertEquals(404,other.get(url).status.value)
        assertEquals(404,other.delete(url) { header("X-Delivery","1") }.status.value)
        assertEquals(404,other.patch(url) {
            header("X-Delivery","1")
            header("Upload-Offset",0)
            setBody(ByteArray(32))
        }.status.value)
        assertEquals(0L,owner.get(url).data()["offset"].asLong)
        assertEquals(200,owner.delete(url) { header("X-Delivery","1") }.status.value)
        assertEquals(404,owner.get(url).status.value)
        assertFalse(Files.exists(store.temp.resolve(id)))
        assertEquals(0,owner.get("/api/builds").data()["builds"].asJsonArray.size())
    }

    @Test fun publicPaths() {
        assertEquals("/builds",Site("https://builds.company.com/").builds)
        assertEquals("/builds",Site("https://stage.company.com/builds/").builds)
        assertEquals("/portal/builds",Site("https://stage.company.com/portal").builds)
        for (bad in listOf("http://stage.company.com","https://name@host","https://host/a?b",
            "https://host/a#x","https://host/../x","https://host/x//y","https://host/%2f")) {
            assertThrows(IllegalArgumentException::class.java) { Site(bad) }
        }
    }

    @Test fun prefixRoutingAndOrigin() {
        val dir = Files.createTempDirectory("prefix")
        try {
            testApplication {
                val store = Store(dir,"https://stage.company.com/builds/")
                application { delivery(store) }
                for (path in listOf("", "/", "/app.css", "/app.js", "/1/edit", "/api/session", "/health")) {
                    assertEquals(path,200,client.get("/builds$path").status.value)
                }
                assertEquals(404,client.get("/api/session").status.value)
                assertTrue(client.get("/builds").bodyAsText().contains("src=\"/builds/app.js\""))
                suspend fun login(origin: String) = client.post("/builds/api/login") {
                    header("Origin",origin)
                    header("X-Delivery","1")
                    setBody(json.toJson(mapOf("setup" to true,"username" to "dev",
                        "password" to PASS,"confirm" to PASS)))
                }
                assertEquals(403,login("https://stage.company.com/builds").status.value)
                val response = login("https://stage.company.com")
                assertEquals(200,response.status.value)
                val cookie = response.headers["Set-Cookie"]!!
                assertTrue(cookie.startsWith("__Secure-delivery-"))
                assertTrue(cookie.contains("Path=/builds",true))
                assertTrue(cookie.contains("; Secure",true))
                assertTrue(cookie.contains("HttpOnly",true))
            }
        } finally { dir.toFile().deleteRecursively() }
    }

    @Test fun protectStorageAndPersist() {
        val dir = Files.createTempDirectory("mount")
        val url = "https://builds.company.com"
        try {
            assertThrows(ConfigurationError::class.java) { Store(dir,url,allowNew=false) }
            assertThrows(ConfigurationError::class.java) { fileCeiling("0") }
            Store(dir,url,requireNew=true,ceiling=50).use {
                assertTrue(it.ready())
                assertEquals(50L,it.tx { settings().num("zip") })
                it.tx { runSql("INSERT INTO apps(name) VALUES('Example')") }
            }
            assertThrows(ConfigurationError::class.java) { Store(dir,url,requireNew=true) }
            Store(dir,url,allowNew=false).use {
                assertEquals("Example",it.tx { one("SELECT name FROM apps")!!.text("name") })
                Files.delete(dir.resolve("database/totp.key"))
                assertFalse(it.ready())
            }
            assertThrows(ConfigurationError::class.java) { Store(dir,url,allowNew=false) }
            assertFalse(Files.exists(dir.resolve("database/totp.key")))
        } finally { dir.toFile().deleteRecursively() }
    }
}
