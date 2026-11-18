package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.core.signing.scrubSecrets
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException

/**
 * Klien REST GitHub minimal: verifikasi token dan daftar repository. Token hanya dikirim di header
 * Authorization ke host dasar (api.github.com); tautan halaman berikutnya dari server ditolak bila host berbeda,
 * pengalihan (redirect) tidak diikuti, dan token tidak pernah masuk URL, pesan galat, atau log.
 */
class GitHubApi(
    private val baseUrl: String = "https://api.github.com",
    /** Hanya untuk tes dengan server lokal. Produksi harus false. */
    private val allowInsecureLocalhost: Boolean = false,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val maxPages: Int = 3,
) {
    private val base: URI = URI(baseUrl)

    fun currentUser(token: CharArray): GitResult<GitHubUser> {
        val response = when (val r = get("$baseUrl/user", token)) {
            is GitResult.Fail -> return r
            is GitResult.Ok -> r.value
        }
        return try {
            val map = MiniJson.parse(response.body) as? Map<*, *> ?: return GitResult.Fail(GitFailure.UNEXPECTED, "Respons GitHub tidak dikenali")
            val login = map["login"] as? String ?: return GitResult.Fail(GitFailure.UNEXPECTED, "Respons GitHub tidak dikenali")
            GitResult.Ok(GitHubUser(login, map["name"] as? String, (map["id"] as? Long) ?: 0L))
        } catch (e: MiniJson.JsonException) {
            GitResult.Fail(GitFailure.UNEXPECTED, "Respons GitHub tidak dapat dibaca")
        }
    }

    /** Repository milik, kolaborator, dan organisasi; terbaru diubah lebih dulu; maksimal [maxPages] x 100. */
    fun listRepos(token: CharArray): GitResult<List<RemoteRepo>> {
        val repos = ArrayList<RemoteRepo>()
        var next: String? = "$baseUrl/user/repos?per_page=100&sort=updated&affiliation=owner,collaborator,organization_member"
        var pages = 0
        while (next != null && pages < maxPages) {
            val response = when (val r = get(next, token)) {
                is GitResult.Fail -> return r
                is GitResult.Ok -> r.value
            }
            try {
                val list = MiniJson.parse(response.body) as? List<*> ?: return GitResult.Fail(GitFailure.UNEXPECTED, "Respons GitHub tidak dikenali")
                for (item in list) {
                    val m = item as? Map<*, *> ?: continue
                    val clone = m["clone_url"] as? String ?: continue
                    // Repository dari api.github.com wajib berasal dari github.com: URL lain tidak pernah dipercaya.
                    val parsedClone = GitHubUrls.parse(clone)?.takeIf { it.host == "github.com" } ?: continue
                    val owner = (m["owner"] as? Map<*, *>)?.get("login") as? String ?: continue
                    repos.add(
                        RemoteRepo(
                            fullName = m["full_name"] as? String ?: continue,
                            name = m["name"] as? String ?: continue,
                            owner = owner,
                            isPrivate = m["private"] as? Boolean ?: false,
                            defaultBranch = m["default_branch"] as? String ?: "main",
                            cloneUrl = parsedClone.normalized,
                            description = m["description"] as? String,
                            updatedAt = m["updated_at"] as? String,
                        ),
                    )
                }
            } catch (e: MiniJson.JsonException) {
                return GitResult.Fail(GitFailure.UNEXPECTED, "Respons GitHub tidak dapat dibaca")
            }
            next = nextLink(response.linkHeader)
            pages++
        }
        return GitResult.Ok(repos)
    }

    private class Response(val body: String, val linkHeader: String?)

    private fun get(url: String, token: CharArray): GitResult<Response> {
        if (token.isEmpty() || token.any { it.isISOControl() || it.isWhitespace() }) {
            return GitResult.Fail(GitFailure.INVALID_PARAMS, "Token tidak valid")
        }
        if (!sameOrigin(url)) return GitResult.Fail(GitFailure.INVALID_URL, "Host tidak diizinkan")
        var connection: HttpURLConnection? = null
        return try {
            connection = URI(url).toURL().openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("User-Agent", "CreateApp")
            connection.setRequestProperty("Authorization", "Bearer " + String(token))
            val code = connection.responseCode
            when {
                code in 200..299 -> {
                    val body = connection.inputStream.use { it.readBytes() }
                    GitResult.Ok(Response(String(body, Charsets.UTF_8), connection.getHeaderField("Link")))
                }
                code == 401 -> GitResult.Fail(GitFailure.AUTH_FAILED, "Token ditolak GitHub")
                code == 403 || code == 429 -> {
                    val remaining = connection.getHeaderField("X-RateLimit-Remaining")
                    if (remaining == "0" || code == 429) GitResult.Fail(GitFailure.RATE_LIMITED, "Batas permintaan GitHub tercapai; coba lagi nanti")
                    else GitResult.Fail(GitFailure.FORBIDDEN, "Token tidak punya izin untuk ini")
                }
                code == 404 -> GitResult.Fail(GitFailure.REPO_NOT_FOUND, "Tidak ditemukan")
                code in 300..399 -> GitResult.Fail(GitFailure.UNEXPECTED, "Pengalihan tidak diikuti demi keamanan token")
                else -> GitResult.Fail(GitFailure.UNEXPECTED, "GitHub menjawab kode $code")
            }
        } catch (e: UnknownHostException) {
            GitResult.Fail(GitFailure.NETWORK, "Tidak dapat terhubung ke GitHub")
        } catch (e: SocketTimeoutException) {
            GitResult.Fail(GitFailure.NETWORK, "Koneksi ke GitHub habis waktu")
        } catch (e: SocketException) {
            GitResult.Fail(GitFailure.NETWORK, "Koneksi ke GitHub terputus")
        } catch (e: IOException) {
            GitResult.Fail(GitFailure.NETWORK, scrubSecrets("Gagal berkomunikasi dengan GitHub: ${e.javaClass.simpleName}", token))
        } finally {
            connection?.disconnect()
        }
    }

    /** Tautan halaman berikutnya (`rel="next"`) dari header Link, atau null. */
    private fun nextLink(header: String?): String? {
        if (header == null) return null
        for (part in header.split(',')) {
            val sections = part.split(';').map { it.trim() }
            if (sections.size < 2 || sections.drop(1).none { it.replace(" ", "") == "rel=\"next\"" }) continue
            val url = sections[0].removePrefix("<").removeSuffix(">")
            return if (sameOrigin(url)) url else null
        }
        return null
    }

    private fun sameOrigin(url: String): Boolean {
        val u = try { URI(url) } catch (e: Exception) { return false }
        val scheme = u.scheme?.lowercase() ?: return false
        val host = u.host?.lowercase() ?: return false
        if (u.userInfo != null) return false
        val secureOk = scheme == "https" && host == base.host?.lowercase() && u.port == base.port
        val localOk = allowInsecureLocalhost && (scheme == "http" || scheme == "https") && host == base.host?.lowercase() && u.port == base.port &&
            (host == "localhost" || host == "127.0.0.1")
        return secureOk || localOk
    }
}
