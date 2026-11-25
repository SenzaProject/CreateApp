package com.senzaproject.createapp.core.git

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant

/**
 * Klien GitHub Actions: memicu workflow, membaca run/job/artefak, mengunduh artefak dan log.
 *
 * Keamanan token:
 * - Token hanya dikirim ke host dasar (api.github.com). Respons pengalihan tidak diikuti otomatis.
 * - Unduhan artefak/log di GitHub memakai pengalihan (302) ke URL bertanda tangan di host penyimpanan; URL itu
 *   diambil TANPA token, hanya untuk host dalam daftar putih (githubusercontent.com / blob.core.windows.net) dan hanya https.
 * - Semua bagian path (owner, repo, workflow, ref, input) divalidasi ketat sebelum dipasang ke URL.
 */
class GitHubActionsApi(
    private val baseUrl: String = "https://api.github.com",
    private val allowInsecureLocalhost: Boolean = false,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 60_000,
) {
    private val base: URI = URI(baseUrl)

    // ---------------- Pemicu dan status ----------------

    /** Memicu `workflow_dispatch` (GitHub menjawab 204 tanpa isi). [inputs] hanya karakter aman. */
    fun dispatch(token: CharArray, target: CloudTarget, inputs: Map<String, String>): GitResult<Unit> {
        validate(target)?.let { return it }
        if (inputs.size > 10 || inputs.any { (k, v) -> !SAFE_INPUT_KEY.matches(k) || !SAFE_INPUT_VALUE.matches(v) }) {
            return GitResult.Fail(GitFailure.INVALID_PARAMS, "Input workflow tidak valid")
        }
        val json = buildString {
            append("{\"ref\":").append(quote(target.ref)).append(",\"inputs\":{")
            append(inputs.entries.joinToString(",") { quote(it.key) + ":" + quote(it.value) })
            append("}}")
        }
        val r = request(token, "POST", "${repoPath(target)}/actions/workflows/${target.workflowFile}/dispatches", json) ?: return unreachable()
        return when (r) {
            is Reply.Fail -> r.failure
            is Reply.Ok -> if (r.code == 204 || r.code == 200) GitResult.Ok(Unit) else GitResult.Fail(GitFailure.UNEXPECTED, "GitHub menjawab kode ${r.code}")
        }
    }

    /** Run workflow terbaru untuk cabang [branch] yang dipicu `workflow_dispatch`. */
    fun listRuns(token: CharArray, target: CloudTarget): GitResult<List<WorkflowRun>> {
        validate(target)?.let { return it }
        val path = "${repoPath(target)}/actions/workflows/${target.workflowFile}/runs?event=workflow_dispatch&branch=${target.ref}&per_page=20"
        return json(token, path) { root ->
            val list = (root as? Map<*, *>)?.get("workflow_runs") as? List<*> ?: return@json null
            list.mapNotNull { parseRun(it) }
        }
    }

    fun getRun(token: CharArray, target: CloudTarget, runId: Long): GitResult<WorkflowRun> {
        validate(target)?.let { return it }
        return json(token, "${repoPath(target)}/actions/runs/$runId") { parseRun(it) }
    }

    fun listJobs(token: CharArray, target: CloudTarget, runId: Long): GitResult<List<JobInfo>> {
        validate(target)?.let { return it }
        return json(token, "${repoPath(target)}/actions/runs/$runId/jobs?per_page=30") { root ->
            val list = (root as? Map<*, *>)?.get("jobs") as? List<*> ?: return@json null
            list.mapNotNull { parseJob(it) }
        }
    }

    fun listArtifacts(token: CharArray, target: CloudTarget, runId: Long): GitResult<List<ArtifactInfo>> {
        validate(target)?.let { return it }
        return json(token, "${repoPath(target)}/actions/runs/$runId/artifacts?per_page=30") { root ->
            val list = (root as? Map<*, *>)?.get("artifacts") as? List<*> ?: return@json null
            list.mapNotNull { a ->
                val m = a as? Map<*, *> ?: return@mapNotNull null
                ArtifactInfo(
                    id = m["id"] as? Long ?: return@mapNotNull null,
                    name = m["name"] as? String ?: return@mapNotNull null,
                    sizeBytes = m["size_in_bytes"] as? Long ?: 0L,
                    expired = m["expired"] as? Boolean ?: false,
                )
            }
        }
    }

    /** Membatalkan run (upaya terbaik; GitHub menjawab 202). */
    fun cancelRun(token: CharArray, target: CloudTarget, runId: Long): GitResult<Unit> {
        validate(target)?.let { return it }
        val r = request(token, "POST", "${repoPath(target)}/actions/runs/$runId/cancel", null) ?: return unreachable()
        return when (r) {
            is Reply.Fail -> r.failure
            is Reply.Ok -> if (r.code in 200..299) GitResult.Ok(Unit) else GitResult.Fail(GitFailure.UNEXPECTED, "GitHub menjawab kode ${r.code}")
        }
    }

    // ---------------- Unduhan ----------------

    /** Mengunduh zip artefak ke [dest]. Mengembalikan jumlah byte. Dibatasi [maxBytes]. */
    fun downloadArtifact(token: CharArray, target: CloudTarget, artifactId: Long, dest: File, maxBytes: Long, onProgress: (Long) -> Unit = {}): GitResult<Long> {
        validate(target)?.let { return it }
        return download(token, "${repoPath(target)}/actions/artifacts/$artifactId/zip", dest, maxBytes, onProgress)
    }

    /** Mengunduh zip log run ke [dest]. */
    fun downloadLogs(token: CharArray, target: CloudTarget, runId: Long, dest: File, maxBytes: Long): GitResult<Long> {
        validate(target)?.let { return it }
        return download(token, "${repoPath(target)}/actions/runs/$runId/logs", dest, maxBytes) {}
    }

    private fun download(token: CharArray, path: String, dest: File, maxBytes: Long, onProgress: (Long) -> Unit): GitResult<Long> {
        val first = request(token, "GET", path, null, readBody = false) ?: return unreachable()
        val location = when (first) {
            is Reply.Fail -> return first.failure
            is Reply.Ok -> first.location ?: return GitResult.Fail(GitFailure.UNEXPECTED, "GitHub tidak memberi alamat unduhan")
        }
        if (!isAllowedDownloadHost(location)) {
            return GitResult.Fail(GitFailure.INVALID_URL, "Alamat unduhan dari host yang tidak diizinkan ditolak")
        }
        // Alamat unduhan bertanda tangan: TANPA header Authorization.
        var connection: HttpURLConnection? = null
        val temp = File(dest.parentFile, dest.name + ".part")
        return try {
            dest.parentFile?.mkdirs()
            connection = URI(location).toURL().openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("User-Agent", "CreateApp")
            val code = connection.responseCode
            if (code !in 200..299) {
                return GitResult.Fail(if (code == 404 || code == 410) GitFailure.NOT_FOUND else GitFailure.UNEXPECTED, "Unduhan ditolak (kode $code)")
            }
            val declared = connection.contentLengthLong
            if (declared > maxBytes) return GitResult.Fail(GitFailure.INVALID_PARAMS, "Berkas terlalu besar")
            var total = 0L
            connection.inputStream.use { input ->
                temp.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) return GitResult.Fail(GitFailure.INVALID_PARAMS, "Berkas terlalu besar")
                        out.write(buffer, 0, n)
                        onProgress(total)
                    }
                }
            }
            if (declared >= 0 && declared != total) return GitResult.Fail(GitFailure.NETWORK, "Unduhan terputus sebelum selesai")
            try {
                Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            GitResult.Ok(total)
        } catch (e: UnknownHostException) {
            GitResult.Fail(GitFailure.NETWORK, "Tidak dapat terhubung ke server unduhan")
        } catch (e: SocketTimeoutException) {
            GitResult.Fail(GitFailure.NETWORK, "Unduhan habis waktu")
        } catch (e: SocketException) {
            GitResult.Fail(GitFailure.NETWORK, "Unduhan terputus")
        } catch (e: IOException) {
            GitResult.Fail(GitFailure.NETWORK, "Gagal mengunduh: ${e.javaClass.simpleName}")
        } finally {
            connection?.disconnect()
            temp.delete()
        }
    }

    // ---------------- Internal ----------------

    private sealed interface Reply {
        class Ok(val code: Int, val body: String, val location: String?) : Reply
        class Fail(val failure: GitResult.Fail) : Reply
    }

    private fun unreachable(): GitResult.Fail = GitResult.Fail(GitFailure.INVALID_URL, "Host tidak diizinkan")

    private fun <T> json(token: CharArray, path: String, parse: (Any?) -> T?): GitResult<T> {
        val reply = request(token, "GET", path, null) ?: return unreachable()
        return when (reply) {
            is Reply.Fail -> reply.failure
            is Reply.Ok -> {
                if (reply.code !in 200..299) return GitResult.Fail(GitFailure.UNEXPECTED, "GitHub menjawab kode ${reply.code}")
                try {
                    val value = parse(MiniJson.parse(reply.body)) ?: return GitResult.Fail(GitFailure.UNEXPECTED, "Respons GitHub tidak dikenali")
                    GitResult.Ok(value)
                } catch (e: MiniJson.JsonException) {
                    GitResult.Fail(GitFailure.UNEXPECTED, "Respons GitHub tidak dapat dibaca")
                }
            }
        }
    }

    /** Null bila URL bukan milik host dasar. Kode galat HTTP umum dipetakan di sini; 3xx dikembalikan apa adanya (untuk unduhan). */
    private fun request(token: CharArray, method: String, path: String, body: String?, readBody: Boolean = true): Reply? {
        if (token.isEmpty() || token.any { it.isISOControl() || it.isWhitespace() }) {
            return Reply.Fail(GitResult.Fail(GitFailure.INVALID_PARAMS, "Token tidak valid"))
        }
        val url = baseUrl.trimEnd('/') + path
        if (!sameOrigin(url)) return null
        var connection: HttpURLConnection? = null
        return try {
            connection = URI(url).toURL().openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = method
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("User-Agent", "CreateApp")
            connection.setRequestProperty("Authorization", "Bearer " + String(token))
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            } else if (method == "POST") {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(0)
            }
            val code = connection.responseCode
            when {
                code == 401 -> Reply.Fail(GitResult.Fail(GitFailure.AUTH_FAILED, "Token ditolak GitHub"))
                code == 403 || code == 429 -> {
                    val remaining = connection.getHeaderField("X-RateLimit-Remaining")
                    Reply.Fail(
                        if (remaining == "0" || code == 429) GitResult.Fail(GitFailure.RATE_LIMITED, "Batas permintaan GitHub tercapai")
                        else GitResult.Fail(GitFailure.FORBIDDEN, "Token tidak punya izin (butuh izin Actions)"),
                    )
                }
                code == 404 -> Reply.Fail(GitResult.Fail(GitFailure.REPO_NOT_FOUND, "Repository atau workflow tidak ditemukan"))
                code == 422 -> Reply.Fail(GitResult.Fail(GitFailure.INVALID_PARAMS, "GitHub menolak parameter (workflow tidak punya workflow_dispatch atau input tidak cocok)"))
                code in 500..599 -> Reply.Fail(GitResult.Fail(GitFailure.NETWORK, "GitHub sedang bermasalah (kode $code)"))
                code in 300..399 -> Reply.Ok(code, "", connection.getHeaderField("Location"))
                else -> {
                    val text = if (readBody && code in 200..299 && code != 204) readLimited(connection.inputStream, MAX_JSON_BYTES) else ""
                    Reply.Ok(code, text, null)
                }
            }
        } catch (e: UnknownHostException) {
            Reply.Fail(GitResult.Fail(GitFailure.NETWORK, "Tidak dapat terhubung ke GitHub"))
        } catch (e: SocketTimeoutException) {
            Reply.Fail(GitResult.Fail(GitFailure.NETWORK, "Koneksi ke GitHub habis waktu"))
        } catch (e: SocketException) {
            Reply.Fail(GitResult.Fail(GitFailure.NETWORK, "Koneksi ke GitHub terputus"))
        } catch (e: IOException) {
            Reply.Fail(GitResult.Fail(GitFailure.NETWORK, "Gagal berkomunikasi dengan GitHub: ${e.javaClass.simpleName}"))
        } finally {
            connection?.disconnect()
        }
    }

    private fun readLimited(input: InputStream, max: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        input.use {
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                total += n
                if (total > max) throw IOException("Respons terlalu besar")
                out.write(buffer, 0, n)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun parseRun(value: Any?): WorkflowRun? {
        val m = value as? Map<*, *> ?: return null
        return WorkflowRun(
            id = m["id"] as? Long ?: return null,
            status = m["status"] as? String ?: return null,
            conclusion = m["conclusion"] as? String,
            htmlUrl = (m["html_url"] as? String)?.takeIf { it.startsWith("https://") }.orEmpty(),
            headBranch = m["head_branch"] as? String,
            event = m["event"] as? String ?: "",
            createdAtMillis = (m["created_at"] as? String)?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L,
            runNumber = (m["run_number"] as? Long)?.toInt() ?: 0,
        )
    }

    private fun parseJob(value: Any?): JobInfo? {
        val m = value as? Map<*, *> ?: return null
        val steps = (m["steps"] as? List<*>).orEmpty().mapNotNull { s ->
            val sm = s as? Map<*, *> ?: return@mapNotNull null
            StepInfo(
                number = (sm["number"] as? Long)?.toInt() ?: 0,
                name = sm["name"] as? String ?: return@mapNotNull null,
                status = sm["status"] as? String ?: "",
                conclusion = sm["conclusion"] as? String,
            )
        }
        return JobInfo(m["id"] as? Long ?: return null, m["name"] as? String ?: "", m["status"] as? String ?: "", m["conclusion"] as? String, steps)
    }

    private fun repoPath(t: CloudTarget) = "/repos/${t.owner}/${t.repo}"

    private fun validate(t: CloudTarget): GitResult.Fail? {
        if (!OWNER.matches(t.owner) || !REPO.matches(t.repo) || t.repo == "." || t.repo == ".." ||
            !WORKFLOW.matches(t.workflowFile) || !isSafeRef(t.ref)
        ) {
            return GitResult.Fail(GitFailure.INVALID_PARAMS, "Sasaran build cloud tidak valid")
        }
        return null
    }

    private fun isSafeRef(ref: String): Boolean =
        ref.isNotEmpty() && ref.length <= 200 && SAFE_REF.matches(ref) && !ref.contains("..") && !ref.startsWith("/") && !ref.endsWith("/") && !ref.endsWith(".lock")

    private fun quote(text: String): String = buildString {
        append('"')
        for (c in text) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    private fun sameOrigin(url: String): Boolean {
        val u = try { URI(url) } catch (e: Exception) { return false }
        val scheme = u.scheme?.lowercase() ?: return false
        val host = u.host?.lowercase() ?: return false
        if (u.userInfo != null || host != base.host?.lowercase() || u.port != base.port) return false
        return scheme == "https" || (allowInsecureLocalhost && scheme == "http" && (host == "localhost" || host == "127.0.0.1"))
    }

    /** Host unduhan bertanda tangan yang dipercaya (bukan host dasar API). */
    internal fun isAllowedDownloadHost(url: String): Boolean {
        val u = try { URI(url) } catch (e: Exception) { return false }
        val scheme = u.scheme?.lowercase() ?: return false
        val host = u.host?.lowercase() ?: return false
        if (u.userInfo != null) return false
        if (scheme == "https") {
            return host.endsWith(".githubusercontent.com") || host == "githubusercontent.com" || host.endsWith(".blob.core.windows.net")
        }
        return allowInsecureLocalhost && scheme == "http" && (host == "localhost" || host == "127.0.0.1")
    }

    private companion object {
        val OWNER = Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}")
        val REPO = Regex("[A-Za-z0-9._-]{1,100}")
        val WORKFLOW = Regex("[A-Za-z0-9._-]{1,100}\\.ya?ml")
        val SAFE_REF = Regex("[A-Za-z0-9._/-]+")
        val SAFE_INPUT_KEY = Regex("[A-Za-z0-9_-]{1,50}")
        val SAFE_INPUT_VALUE = Regex("[A-Za-z0-9._/ :-]{0,100}")
        const val MAX_JSON_BYTES = 4 * 1024 * 1024
    }
}
