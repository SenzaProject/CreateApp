package com.senzaproject.createapp.core.git

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonAndApiTest {

    // ---------------- MiniJson ----------------

    @Test
    fun `json valid diurai`() {
        val v = MiniJson.parse("""{"a":1,"b":[true,false,null,"x\n\"y\" \u00e9 \u65e5"],"c":{"d":-2.5e1},"e":""}""") as Map<*, *>
        assertEquals(1L, v["a"])
        assertEquals(listOf(true, false, null, "x\n\"y\" é 日"), v["b"])
        assertEquals(-25.0, (v["c"] as Map<*, *>)["d"])
        assertEquals("", v["e"])
        assertEquals(emptyList<Any?>(), MiniJson.parse(" [ ] "))
        assertEquals(emptyMap<String, Any?>(), MiniJson.parse("{}"))
    }

    @Test
    fun `json rusak ditolak dengan pengecualian terkendali`() {
        for (bad in listOf("", "{", "[1,", "{\"a\"}", "{\"a\":}", "[1 2]", "tru", "\"tak ditutup", "{\"a\":1} x", "[\"\\q\"]", "[\"\\u12\"]", "{1:2}", "[\u0001]", "-")) {
            try {
                MiniJson.parse(bad)
                throw AssertionError("harus gagal: '$bad'")
            } catch (e: MiniJson.JsonException) {
                // diharapkan
            }
        }
    }

    @Test
    fun `json bersarang sangat dalam ditolak tanpa StackOverflow`() {
        val bomb = "[".repeat(5000) + "]".repeat(5000)
        try {
            MiniJson.parse(bomb)
            throw AssertionError("harus gagal")
        } catch (e: MiniJson.JsonException) {
            assertTrue(e.message!!.contains("dalam"))
        }
    }

    // ---------------- GitHubApi dengan server lokal ----------------

    private class Fake {
        val requests = CopyOnWriteArrayList<Triple<String, String, Map<String, String>>>() // path+query, method, headers
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base: String get() = "http://127.0.0.1:${server.address.port}"

        fun route(path: String, handler: (HttpExchange) -> Unit) {
            server.createContext(path) { ex ->
                requests.add(Triple(ex.requestURI.toString(), ex.requestMethod, ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") }))
                handler(ex)
                ex.close()
            }
        }

        fun start() = server.start()
        fun stop() = server.stop(0)
    }

    private fun HttpExchange.reply(code: Int, body: String, headers: Map<String, String> = emptyMap()) {
        headers.forEach { (k, v) -> responseHeaders.add(k, v) }
        val bytes = body.toByteArray()
        sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.use { it.write(bytes) }
    }

    private val token = GitTestSupport.fakeToken().toCharArray()

    private inline fun <T> withFake(block: (Fake) -> T): T {
        val fake = Fake()
        try {
            return block(fake)
        } finally {
            fake.stop()
        }
    }

    private fun api(fake: Fake, maxPages: Int = 3) = GitHubApi(fake.base, allowInsecureLocalhost = true, connectTimeoutMs = 3000, readTimeoutMs = 3000, maxPages = maxPages)

    @Test
    fun `currentUser mengirim token hanya di header dan membaca akun`() = withFake { fake ->
        fake.route("/user") { it.reply(200, """{"login":"SenzaProject","name":"Senza","id":123}""") }
        fake.start()
        val user = GitTestSupport.ok(api(fake).currentUser(token))
        assertEquals(GitHubUser("SenzaProject", "Senza", 123L), user)
        val (path, method, headers) = fake.requests.single()
        assertEquals("/user", path)
        assertEquals("GET", method)
        assertEquals("Bearer " + String(token), headers["authorization"])
        assertEquals("CreateApp", headers["user-agent"])
        assertTrue(headers["accept"]!!.contains("github"))
        assertFalse("token tidak boleh ada di URL", path.contains(String(token)))
    }

    @Test
    fun `kode galat HTTP dipetakan`() = withFake { fake ->
        fake.route("/user") { ex ->
            when (ex.requestHeaders.getFirst("X-Case")) {
                else -> ex.reply(401, """{"message":"Bad credentials"}""")
            }
        }
        fake.route("/user/repos") { it.reply(403, "{}", mapOf("X-RateLimit-Remaining" to "0")) }
        fake.route("/e403") { it.reply(403, "{}") }
        fake.start()
        val a = api(fake)
        assertEquals(GitFailure.AUTH_FAILED, GitTestSupport.fail(a.currentUser(token)).reason)
        assertEquals(GitFailure.RATE_LIMITED, GitTestSupport.fail(a.listRepos(token)).reason)
    }

    @Test
    fun `403 biasa dan 500 dan json rusak`() {
        withFake { fake ->
            fake.route("/user") { it.reply(403, "{}") }
            fake.start()
            assertEquals(GitFailure.FORBIDDEN, GitTestSupport.fail(api(fake).currentUser(token)).reason)
        }
        withFake { fake ->
            fake.route("/user") { it.reply(500, "oops") }
            fake.start()
            assertEquals(GitFailure.UNEXPECTED, GitTestSupport.fail(api(fake).currentUser(token)).reason)
        }
        withFake { fake ->
            fake.route("/user") { it.reply(200, "bukan json") }
            fake.start()
            assertEquals(GitFailure.UNEXPECTED, GitTestSupport.fail(api(fake).currentUser(token)).reason)
        }
        withFake { fake ->
            fake.route("/user") { it.reply(200, "[]") }
            fake.start()
            assertEquals(GitFailure.UNEXPECTED, GitTestSupport.fail(api(fake).currentUser(token)).reason)
        }
    }

    @Test
    fun `server tidak dapat dijangkau dilaporkan sebagai jaringan tanpa token di pesan`() {
        val fake = Fake()
        fake.start()
        val a = api(fake)
        fake.stop() // port sekarang tertutup
        val r = GitTestSupport.fail(a.currentUser(token))
        assertEquals(GitFailure.NETWORK, r.reason)
        assertFalse((r.detail ?: "").contains(String(token)))
    }

    @Test
    fun `token berisi spasi atau baris baru ditolak tanpa mengirim permintaan`() = withFake { fake ->
        fake.route("/user") { it.reply(200, """{"login":"x"}""") }
        fake.start()
        for (bad in listOf("abc def", "abc\r\nX-Evil: 1", "", "ab\tc")) {
            assertEquals(GitFailure.INVALID_PARAMS, GitTestSupport.fail(api(fake).currentUser(bad.toCharArray())).reason)
        }
        assertTrue(fake.requests.isEmpty())
    }

    private fun repoJson(name: String, clone: String = "https://github.com/o/$name.git", extra: String = "") =
        """{"full_name":"o/$name","name":"$name","owner":{"login":"o"},"private":${name.startsWith("p")},"default_branch":"main","clone_url":"$clone","description":"Deskripsi \"$name\" é","updated_at":"2026-01-01T00:00:00Z"$extra}"""

    @Test
    fun `daftar repo membaca banyak halaman lewat Link dan memakai token di tiap halaman`() = withFake { fake ->
        fake.route("/user/repos") { ex ->
            val page = ex.requestURI.query.split('&').firstOrNull { it.startsWith("page=") }?.removePrefix("page=")?.toInt() ?: 1
            when (page) {
                1 -> ex.reply(200, "[" + repoJson("satu") + "," + repoJson("pribadi") + "]", mapOf("Link" to "<${fake.base}/user/repos?page=2&per_page=100>; rel=\"next\", <${fake.base}/user/repos?page=9>; rel=\"last\""))
                else -> ex.reply(200, "[" + repoJson("tiga") + "]")
            }
        }
        fake.start()
        val repos = GitTestSupport.ok(api(fake).listRepos(token))
        assertEquals(listOf("satu", "pribadi", "tiga"), repos.map { it.name })
        assertEquals(listOf(false, true, false), repos.map { it.isPrivate })
        assertEquals("https://github.com/o/satu.git", repos[0].cloneUrl)
        assertEquals("Deskripsi \"satu\" é", repos[0].description)
        assertEquals("main", repos[0].defaultBranch)
        assertEquals(2, fake.requests.size)
        assertTrue(fake.requests.all { it.third["authorization"] == "Bearer " + String(token) })
        assertTrue(fake.requests[0].first.contains("per_page=100") && fake.requests[0].first.contains("sort=updated"))
    }

    @Test
    fun `jumlah halaman dibatasi dan entri tidak valid dilewati`() = withFake { fake ->
        fake.route("/user/repos") { ex ->
            val body = "[" + repoJson("ok") + "," + repoJson("jahat", clone = "https://evil.example/a/b.git") + "," + repoJson("http", clone = "http://github.com/o/http.git") + ",5,{\"name\":\"tanpa-lain\"}]"
            ex.reply(200, body, mapOf("Link" to "<${fake.base}/user/repos?page=2>; rel=\"next\""))
        }
        fake.start()
        val repos = GitTestSupport.ok(api(fake, maxPages = 2).listRepos(token))
        assertEquals(2, fake.requests.size)
        // clone_url non-github ditolak seluruhnya: hanya "ok" yang lolos per halaman.
        assertEquals(listOf("ok", "ok"), repos.map { it.name })
    }

    @Test
    fun `tautan halaman ke host lain tidak diikuti dan token tidak bocor`() {
        withFake { evil ->
            evil.route("/") { it.reply(200, "[]") }
            evil.start()
            withFake { fake ->
                fake.route("/user/repos") { ex ->
                    ex.reply(200, "[" + repoJson("satu") + "]", mapOf("Link" to "<${evil.base}/steal>; rel=\"next\""))
                }
                fake.start()
                val repos = GitTestSupport.ok(api(fake).listRepos(token))
                assertEquals(1, repos.size)
                assertEquals("server jahat tidak boleh dihubungi", 0, evil.requests.size)
                assertEquals(1, fake.requests.size)
            }
        }
    }

    @Test
    fun `pengalihan tidak diikuti dan token tidak dikirim ke tujuan pengalihan`() {
        withFake { evil ->
            evil.route("/") { it.reply(200, """{"login":"x"}""") }
            evil.start()
            withFake { fake ->
                fake.route("/user") { ex ->
                    ex.responseHeaders.add("Location", "${evil.base}/curi")
                    ex.reply(302, "")
                }
                fake.start()
                val r = GitTestSupport.fail(api(fake).currentUser(token))
                assertEquals(GitFailure.UNEXPECTED, r.reason)
                assertEquals(0, evil.requests.size)
            }
        }
    }

    @Test
    fun `basis http non-lokal ditolak`() {
        val a = GitHubApi("http://api.github.com", allowInsecureLocalhost = true)
        assertEquals(GitFailure.INVALID_URL, GitTestSupport.fail(a.currentUser(token)).reason)
        val b = GitHubApi("http://127.0.0.1:1", allowInsecureLocalhost = false)
        assertEquals(GitFailure.INVALID_URL, GitTestSupport.fail(b.currentUser(token)).reason)
    }
}
