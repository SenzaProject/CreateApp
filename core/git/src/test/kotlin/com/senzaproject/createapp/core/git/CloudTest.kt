package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.core.git.GitTestSupport.fail
import com.senzaproject.createapp.core.git.GitTestSupport.ok
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val token = GitTestSupport.fakeToken().toCharArray()
    private val target = CloudTarget("o", "r", "createapp-build.yml", "main")

    // ---------------- Server GitHub palsu ----------------

    private class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String)

    private inner class FakeGitHub {
        val api: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val blob: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val apiRequests = CopyOnWriteArrayList<Req>()
        val blobRequests = CopyOnWriteArrayList<Req>()
        val runPolls = AtomicInteger(0)

        // Perilaku yang bisa diatur tes
        @Volatile var dispatchCode = 204
        @Volatile var runAppearsAfterListCalls = 1
        @Volatile var finalConclusion: String? = "success"
        @Volatile var completeAfterPolls = 3
        @Volatile var failGetRunTimes = 0
        @Volatile var artifactZip: ByteArray = apkZip()
        @Volatile var logZip: ByteArray = logsZip(listOf("x"))
        @Volatile var artifactsJson: String = """{"artifacts":[{"id":7,"name":"apk","size_in_bytes":1000,"expired":false}]}"""
        @Volatile var truncateBlob = false
        @Volatile var redirectTo: String? = null
        private val listCalls = AtomicInteger(0)
        val createdAt: String get() = Instant.now().plusSeconds(1).toString()

        val apiBase: String get() = "http://127.0.0.1:${api.address.port}"
        val blobBase: String get() = "http://127.0.0.1:${blob.address.port}"

        fun start() {
            api.createContext("/") { ex -> handle(ex) }
            blob.createContext("/") { ex ->
                blobRequests.add(record(ex))
                val bytes = if (ex.requestURI.path.contains("logs")) logZip else artifactZip
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { out -> out.write(if (truncateBlob) bytes.copyOf(bytes.size / 2) else bytes) }
                ex.close()
            }
            api.start(); blob.start()
        }

        fun stop() { api.stop(0); blob.stop(0) }

        private fun record(ex: HttpExchange) = Req(
            ex.requestMethod, ex.requestURI.toString(),
            ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") },
            String(ex.requestBody.readBytes()),
        )

        private fun reply(ex: HttpExchange, code: Int, body: String = "", headers: Map<String, String> = emptyMap()) {
            headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
            ex.close()
        }

        private fun runJson(status: String, conclusion: String?) =
            """{"id":42,"status":"$status","conclusion":${if (conclusion == null) "null" else "\"$conclusion\""},"html_url":"https://github.com/o/r/actions/runs/42","head_branch":"main","event":"workflow_dispatch","created_at":"$createdAt","run_number":5}"""

        private fun handle(ex: HttpExchange) {
            val req = record(ex)
            apiRequests.add(req)
            val path = ex.requestURI.path
            when {
                req.method == "POST" && path.endsWith("/dispatches") -> reply(ex, dispatchCode)
                req.method == "POST" && path.endsWith("/cancel") -> reply(ex, 202)
                path.endsWith("/runs") && req.method == "GET" -> {
                    val n = listCalls.incrementAndGet()
                    val body = if (n >= runAppearsAfterListCalls) """{"workflow_runs":[${runJson("queued", null)}]}""" else """{"workflow_runs":[]}"""
                    reply(ex, 200, body)
                }
                path.endsWith("/runs/42") -> {
                    val n = runPolls.incrementAndGet()
                    when {
                        n <= failGetRunTimes -> reply(ex, 500, "boom")
                        n - failGetRunTimes >= completeAfterPolls -> reply(ex, 200, runJson("completed", finalConclusion))
                        n - failGetRunTimes == 1 -> reply(ex, 200, runJson("queued", null))
                        else -> reply(ex, 200, runJson("in_progress", null))
                    }
                }
                path.endsWith("/runs/42/jobs") -> reply(ex, 200, """{"jobs":[{"id":9,"name":"build","status":"in_progress","conclusion":null,"steps":[{"number":1,"name":"Set up job","status":"completed","conclusion":"success"},{"number":2,"name":"Build","status":"in_progress","conclusion":null}]}]}""")
                path.endsWith("/runs/42/artifacts") -> reply(ex, 200, artifactsJson)
                path.endsWith("/artifacts/7/zip") -> reply(ex, 302, "", mapOf("Location" to (redirectTo ?: "$blobBase/blob/artifact.zip")))
                path.endsWith("/runs/42/logs") -> reply(ex, 302, "", mapOf("Location" to (redirectTo ?: "$blobBase/blob/logs.zip")))
                else -> reply(ex, 404, "{}")
            }
        }
    }

    private var server: FakeGitHub? = null

    private fun fake(block: FakeGitHub.() -> Unit = {}): FakeGitHub {
        val f = FakeGitHub()
        f.block()
        f.start()
        server = f
        return f
    }

    @After
    fun tearDown() { server?.stop() }

    private fun apiFor(f: FakeGitHub) = GitHubActionsApi(f.apiBase, allowInsecureLocalhost = true, connectTimeoutMs = 3000, readTimeoutMs = 5000)

    private fun runner(f: FakeGitHub, now: () -> Long = System::currentTimeMillis, sleep: (Long) -> Unit = { Thread.sleep(5) }, find: Long = 60_000, build: Long = 600_000, errors: Int = 3) =
        CloudBuildRunner(apiFor(f), clock = now, sleep = sleep, pollIntervalMillis = 1, findRunTimeoutMillis = find, buildTimeoutMillis = build, maxConsecutiveErrors = errors)

    // ---------------- Berkas uji ----------------

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return out.toByteArray()
    }

    private fun apkBytes() = zip("AndroidManifest.xml" to ByteArray(32) { 1 }, "classes.dex" to ByteArray(500) { it.toByte() })
    private fun aabBytes() = zip("BundleConfig.pb" to ByteArray(8), "base/manifest/AndroidManifest.xml" to ByteArray(32) { 1 })
    private fun apkZip(name: String = "app-debug.apk") = zip("outputs/apk/debug/$name" to apkBytes())
    private fun logsZip(lines: List<String>) = zip("1_build.txt" to lines.joinToString("\n").toByteArray(), "build/2_Build.txt" to "langkah".toByteArray())

    // ---------------- Alur sukses ----------------

    @Test
    fun `build sukses dari pemicuan sampai APK terunduh dan token tidak bocor ke host unduhan`() {
        val f = fake()
        val phases = ArrayList<CloudPhase>()
        val progress = ArrayList<CloudProgress>()
        val result = ok(runner(f).run(token, target, "assembleDebug", tmp.newFolder("w"), onProgress = { progress.add(it); if (phases.lastOrNull() != it.phase) phases.add(it.phase) }))

        assertEquals("success", result.conclusion)
        assertEquals(42L, result.run.id)
        assertEquals(1, result.files.size)
        val apk = result.files.single()
        assertEquals("app-debug.apk", apk.name)
        assertTrue(apk.isFile && apk.length() > 0)
        assertTrue("urutan fase", phases.indexOf(CloudPhase.DISPATCHING) < phases.indexOf(CloudPhase.WAITING_FOR_RUN))
        assertTrue(phases.indexOf(CloudPhase.WAITING_FOR_RUN) < phases.indexOf(CloudPhase.RUNNING))
        assertTrue(phases.indexOf(CloudPhase.RUNNING) < phases.indexOf(CloudPhase.DOWNLOADING))
        assertEquals(CloudPhase.DONE, phases.last())
        assertTrue("rincian job nyata dilaporkan", progress.any { p -> p.jobs.any { it.steps.any { s -> s.name == "Build" } } })
        assertTrue(progress.last().elapsedMillis >= 0)

        // Permintaan dispatch: cabang dan input tugas; semua panggilan API membawa token; unduhan blob TIDAK.
        val dispatch = f.apiRequests.first { it.path.endsWith("/dispatches") }
        assertEquals("POST", dispatch.method)
        assertTrue(dispatch.body, dispatch.body.contains("\"ref\":\"main\"") && dispatch.body.contains("\"task\":\"assembleDebug\""))
        assertTrue(f.apiRequests.all { it.headers["authorization"] == "Bearer " + String(token) })
        assertTrue(f.blobRequests.isNotEmpty())
        assertTrue("token tidak boleh dikirim ke host unduhan", f.blobRequests.all { !it.headers.containsKey("authorization") })
        assertFalse(f.blobRequests.any { it.path.contains(String(token)) })
        assertFalse(f.apiRequests.any { it.path.contains(String(token)) })
        assertTrue("zip sementara dihapus", tmp.root.walkTopDown().none { it.name.endsWith(".zip") || it.name.endsWith(".part") })
    }

    @Test
    fun `build AAB mengunduh dan memvalidasi aab`() {
        val f = fake { artifactZip = zip("outputs/bundle/release/app-release.aab" to aabBytes()); artifactsJson = """{"artifacts":[{"id":7,"name":"aab","size_in_bytes":9,"expired":false}]}""" }
        val r = ok(runner(f).run(token, target, "bundleRelease", tmp.newFolder("w")))
        assertEquals(listOf("app-release.aab"), r.files.map { it.name })
        assertTrue(f.apiRequests.first { it.path.endsWith("/dispatches") }.body.contains("bundleRelease"))
    }

    @Test
    fun `run yang belum muncul ditunggu`() {
        val f = fake { runAppearsAfterListCalls = 3 }
        val r = ok(runner(f).run(token, target, "assembleDebug", tmp.newFolder("w")))
        assertEquals("success", r.conclusion)
        assertTrue(f.apiRequests.count { it.path.contains("/workflows/") && it.path.contains("/runs?") } >= 3)
    }

    @Test
    fun `run yang tidak pernah muncul berakhir NOT_FOUND`() {
        val f = fake { runAppearsAfterListCalls = Int.MAX_VALUE }
        var now = 1_000_000L
        val r = fail(runner(f, now = { now }, sleep = { now += 30_000 }, find = 90_000).run(token, target, "assembleDebug", tmp.newFolder("w")))
        assertEquals(GitFailure.NOT_FOUND, r.reason)
        assertTrue(r.detail!!.contains("main"))
    }

    // ---------------- Gagal, batal, batas waktu ----------------

    @Test
    fun `build gagal mengembalikan kesimpulan dan potongan log tanpa awalan waktu dan kode warna`() {
        val lines = (1..120).map { "2026-11-18T10:00:%02d.0000000Z baris $it".format(it % 60) } + "2026-11-18T10:01:00.0000000Z \u001B[31mFAILURE: Build failed with an exception.\u001B[0m" + "2026-11-18T10:01:01.0000000Z > Task :app:compileDebugKotlin FAILED"
        val f = fake { finalConclusion = "failure"; logZip = logsZip(lines) }
        val r = ok(runner(f).run(token, target, "assembleDebug", tmp.newFolder("w")))
        assertEquals("failure", r.conclusion)
        assertTrue(r.files.isEmpty())
        assertEquals(80, r.logTail.size)
        assertEquals("> Task :app:compileDebugKotlin FAILED", r.logTail.last())
        assertTrue(r.logTail.contains("FAILURE: Build failed with an exception."))
        assertTrue(r.logTail.none { it.contains("\u001B") || it.startsWith("2026-") })
        assertEquals("https://github.com/o/r/actions/runs/42", r.run.htmlUrl)
    }

    @Test
    fun `build dibatalkan pengguna membatalkan run di GitHub`() {
        val f = fake { completeAfterPolls = 1000 }
        var polls = 0
        val r = fail(runner(f).run(token, target, "assembleDebug", tmp.newFolder("w"), isCancelled = { polls++ > 3 }))
        assertEquals(GitFailure.CANCELLED, r.reason)
        assertTrue("permintaan cancel terkirim", f.apiRequests.any { it.path.endsWith("/runs/42/cancel") && it.method == "POST" })
    }

    @Test
    fun `batas waktu build membatalkan run`() {
        val f = fake { completeAfterPolls = 100000 }
        var now = 0L
        val r = fail(runner(f, now = { now }, sleep = { now += 60_000 }, build = 5 * 60_000).run(token, target, "assembleDebug", tmp.newFolder("w")))
        assertEquals(GitFailure.NETWORK, r.reason)
        assertTrue(r.detail!!.contains("batas waktu"))
        assertTrue(f.apiRequests.any { it.path.endsWith("/cancel") })
    }

    // ---------------- Gangguan jaringan dan galat HTTP ----------------

    @Test
    fun `gangguan sesaat GitHub diulang lalu berhasil`() {
        val f = fake { failGetRunTimes = 2 }
        val r = ok(runner(f, errors = 5).run(token, target, "assembleDebug", tmp.newFolder("w")))
        assertEquals("success", r.conclusion)
    }

    @Test
    fun `gangguan yang berkepanjangan menyerah dengan NETWORK`() {
        val f = fake { failGetRunTimes = 1000 }
        assertEquals(GitFailure.NETWORK, fail(runner(f, errors = 3).run(token, target, "assembleDebug", tmp.newFolder("w"))).reason)
    }

    @Test
    fun `kode galat dispatch dipetakan`() {
        for ((code, reason) in listOf(401 to GitFailure.AUTH_FAILED, 403 to GitFailure.FORBIDDEN, 404 to GitFailure.REPO_NOT_FOUND, 422 to GitFailure.INVALID_PARAMS)) {
            val f = fake { dispatchCode = code }
            assertEquals("kode $code", reason, fail(runner(f).run(token, target, "assembleDebug", tmp.newFolder("w$code"))).reason)
            f.stop()
        }
    }

    @Test
    fun `server tidak terjangkau dilaporkan jaringan`() {
        val f = fake()
        val api = apiFor(f)
        f.stop()
        assertEquals(GitFailure.NETWORK, fail(api.dispatch(token, target, mapOf("task" to "assembleDebug"))).reason)
    }

    // ---------------- Unduhan aman ----------------

    @Test
    fun `daftar putih host unduhan`() {
        val api = GitHubActionsApi()
        for (ok in listOf("https://pipelines.actions.githubusercontent.com/x", "https://objects.githubusercontent.com/a?b=c", "https://productionresultssa1.blob.core.windows.net/z")) {
            assertTrue(ok, api.isAllowedDownloadHost(ok))
        }
        for (bad in listOf("http://objects.githubusercontent.com/x", "https://evilgithubusercontent.com/x", "https://githubusercontent.com.evil.test/x", "https://evil.example/x",
            "https://user:pw@objects.githubusercontent.com/x", "https://blob.core.windows.net.evil.test/x", "ftp://objects.githubusercontent.com/x", "https://127.0.0.1/x", "bukan url")) {
            assertFalse("harus ditolak: $bad", api.isAllowedDownloadHost(bad))
        }
    }

    @Test
    fun `pengalihan unduhan ke host asing ditolak tanpa menghubunginya`() {
        val evil = fake()
        // Server API kedua yang menjawab 302 ke "host jahat" https non-daftar-putih.
        val f = fake { redirectTo = "https://evil.example/steal.zip" }
        val r = fail(apiFor(f).downloadArtifact(token, target, 7, File(tmp.root, "a.zip"), 1_000_000))
        assertEquals(GitFailure.INVALID_URL, r.reason)
        assertEquals(0, f.blobRequests.size)
        assertFalse(File(tmp.root, "a.zip").exists())
        evil.stop()
    }

    @Test
    fun `unduhan melebihi batas atau terpotong ditolak dan tidak meninggalkan berkas`() {
        val f = fake { artifactZip = ByteArray(100_000) { 1 } }
        val tooBig = fail(apiFor(f).downloadArtifact(token, target, 7, File(tmp.root, "big.zip"), 50_000))
        assertEquals(GitFailure.INVALID_PARAMS, tooBig.reason)
        assertFalse(File(tmp.root, "big.zip").exists())
        f.truncateBlob = true
        val cut = fail(apiFor(f).downloadArtifact(token, target, 7, File(tmp.root, "cut.zip"), 1_000_000))
        assertTrue(cut.reason == GitFailure.NETWORK)
        assertFalse(File(tmp.root, "cut.zip").exists())
        assertTrue(tmp.root.walkTopDown().none { it.name.endsWith(".part") })
    }

    @Test
    fun `artefak yang kedaluwarsa atau kosong menghasilkan galat jelas`() {
        val f1 = fake { artifactsJson = """{"artifacts":[{"id":7,"name":"apk","size_in_bytes":1,"expired":true}]}""" }
        assertEquals(GitFailure.NOT_FOUND, fail(runner(f1).run(token, target, "assembleDebug", tmp.newFolder("w1"))).reason)
        f1.stop()
        val f2 = fake { artifactsJson = """{"artifacts":[]}""" }
        assertEquals(GitFailure.NOT_FOUND, fail(runner(f2).run(token, target, "assembleDebug", tmp.newFolder("w2"))).reason)
    }

    @Test
    fun `artefak berisi APK rusak ditolak`() {
        val f = fake { artifactZip = zip("outputs/rusak.apk" to ByteArray(300) { 5 }) }
        val r = fail(runner(f).run(token, target, "assembleDebug", tmp.newFolder("w")))
        assertEquals(GitFailure.NOT_FOUND, r.reason)
    }

    // ---------------- Validasi masukan ----------------

    @Test
    fun `sasaran dan input berbahaya ditolak sebelum permintaan apa pun`() {
        val f = fake()
        val api = apiFor(f)
        val bad = listOf(
            target.copy(owner = "../x"), target.copy(repo = "a/b"), target.copy(repo = ".."), target.copy(workflowFile = "../x.yml"),
            target.copy(workflowFile = "x.sh"), target.copy(ref = "a b"), target.copy(ref = "../x"), target.copy(ref = "x?y=1"), target.copy(ref = ""),
            target.copy(owner = "o\nx"),
        )
        for (t in bad) {
            assertEquals("harus ditolak: $t", GitFailure.INVALID_PARAMS, fail(api.dispatch(token, t, mapOf("task" to "assembleDebug"))).reason)
            assertEquals(GitFailure.INVALID_PARAMS, fail(api.listRuns(token, t)).reason)
        }
        assertEquals(GitFailure.INVALID_PARAMS, fail(api.dispatch(token, target, mapOf("task" to "x\"; rm"))).reason)
        assertEquals(GitFailure.INVALID_PARAMS, fail(api.dispatch(token, target, mapOf("a b" to "x"))).reason)
        assertEquals(GitFailure.INVALID_PARAMS, fail(runner(f).run(token, target, "format c:", tmp.newFolder("w"))).reason)
        assertTrue(f.apiRequests.isEmpty())
    }

    // ---------------- ArtifactZip ----------------

    @Test
    fun `ekstraksi hanya mengambil nama dasar apk dan aab yang valid`() {
        val z = File(tmp.root, "a.zip").also {
            it.writeBytes(zip("../../etc/evil.apk" to apkBytes(), "a/b/app.apk" to apkBytes(), "c/app.apk" to apkBytes(), "x/readme.txt" to ByteArray(3), "y/app-release.aab" to aabBytes(), "z/rusak.apk" to ByteArray(9)))
        }
        val dest = File(tmp.root, "out")
        val files = ok(ArtifactZip.extractBinaries(z, dest, 10_000_000)).map { it.name }.sorted()
        assertEquals(listOf("app-2.apk", "app-release.aab", "app.apk", "evil.apk"), files)
        assertEquals(files, dest.list()!!.sorted())
        assertFalse(File(tmp.root, "etc").exists())
        assertFalse(File("/etc/evil.apk").exists())
    }

    @Test
    fun `ekstraksi menolak arsip terlalu besar atau terlalu banyak berkas`() {
        val big = File(tmp.root, "big.zip").also { it.writeBytes(zip("a.apk" to apkBytes() + ByteArray(50_000))) }
        val r = fail(ArtifactZip.extractBinaries(big, File(tmp.root, "o1"), 10_000))
        assertEquals(GitFailure.INVALID_PARAMS, r.reason)
        assertTrue(File(tmp.root, "o1").list()!!.isEmpty())
        val many = File(tmp.root, "many.zip").also { f -> f.writeBytes(zip(*(1..600).map { "f$it.txt" to ByteArray(1) }.toTypedArray())) }
        assertEquals(GitFailure.INVALID_PARAMS, fail(ArtifactZip.extractBinaries(many, File(tmp.root, "o2"), 10_000_000)).reason)
        val junk = File(tmp.root, "junk.zip").also { it.writeBytes(ByteArray(100) { 7 }) }
        assertEquals(GitFailure.UNEXPECTED, fail(ArtifactZip.extractBinaries(junk, File(tmp.root, "o3"), 10_000_000)).reason)
    }

    @Test
    fun `potongan log kosong bila zip tidak valid`() {
        assertTrue(ArtifactZip.logTail(File(tmp.root, "tidak-ada.zip")).isEmpty())
        val junk = File(tmp.root, "j.zip").also { it.writeBytes(ByteArray(50)) }
        assertTrue(ArtifactZip.logTail(junk).isEmpty())
    }

    // ---------------- Workflow ----------------

    @Test
    fun `workflow dipasang tanpa menimpa berkas yang ada`() {
        val dir = tmp.newFolder("proj")
        assertFalse(CloudWorkflow.isInstalled(dir))
        assertEquals(CloudWorkflow.Install.CREATED, CloudWorkflow.install(dir))
        assertTrue(CloudWorkflow.isInstalled(dir))
        assertEquals(CloudWorkflow.Install.ALREADY_PRESENT, CloudWorkflow.install(dir))
        val file = File(dir, CloudWorkflow.PATH)
        file.writeText("name: punya saya\n")
        assertEquals(CloudWorkflow.Install.DIFFERENT_EXISTS, CloudWorkflow.install(dir))
        assertEquals("name: punya saya\n", file.readText())
    }

    @Test
    fun `isi workflow aman dan sesuai kontrak aplikasi`() {
        val y = CloudWorkflow.yaml()
        assertTrue(y.contains("workflow_dispatch:") && y.contains("type: choice"))
        for (task in CloudWorkflow.TASKS) assertTrue(task, y.contains("- $task"))
        assertFalse("tidak memakai secret", y.contains("secrets."))
        assertFalse("tanpa tab", y.contains('\t'))
        assertTrue(y.contains("contents: read"))
        assertTrue(y.contains("if-no-files-found: error"))
        // Input tidak disisipkan langsung ke baris perintah shell: lewat env.
        val runLines = y.lines().filter { it.trim().startsWith("run:") }
        assertTrue(runLines.none { it.contains("inputs.") })
        assertTrue(y.contains("GRADLE_TASK: \${{ inputs.task }}"))
        assertTrue(y.contains("name: apk") && y.contains("name: aab"))
        assertTrue(y.contains("\${{ inputs.task != 'bundleRelease' }}"))
        assertEquals(CloudWorkflow.FILE_NAME, CloudWorkflow.PATH.substringAfterLast('/'))
    }
}
