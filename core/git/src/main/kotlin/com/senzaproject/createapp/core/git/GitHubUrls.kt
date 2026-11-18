package com.senzaproject.createapp.core.git

import java.net.URI

/**
 * Aturan URL remote. Token hanya boleh dikirim ke https://github.com: URL lain dapat dipakai untuk
 * clone publik tanpa token, tetapi tidak pernah menerima kredensial. URL dengan kredensial tertanam
 * (`https://user:token@host/...`) ditolak karena akan tersimpan di .git/config.
 */
object GitHubUrls {
    private val OWNER = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})")
    private val REPO = Regex("[A-Za-z0-9._-]{1,100}")

    data class Parsed(val host: String, val owner: String?, val repo: String?, val normalized: String)

    /** Mengurai dan menormalkan URL https; null bila tidak valid. */
    fun parse(raw: String): Parsed? {
        val text = raw.trim()
        if (text.isEmpty() || text.length > 300 || text.any { it.isISOControl() || it.isWhitespace() }) return null
        val uri = try { URI(text) } catch (e: Exception) { return null }
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.port != -1 && uri.port != 443) return null
        val segments = uri.path.orEmpty().trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.any { it == "." || it == ".." }) return null
        if (host == "github.com") {
            if (segments.size != 2) return null
            val owner = segments[0]
            val repo = segments[1].removeSuffix(".git")
            if (!OWNER.matches(owner) || !REPO.matches(repo) || repo == "." || repo == "..") return null
            return Parsed(host, owner, repo, "https://github.com/$owner/$repo.git")
        }
        if (segments.isEmpty()) return null
        return Parsed(host, null, null, "https://$host/" + segments.joinToString("/"))
    }

    /** True bila URL ini boleh menerima token. */
    fun mayReceiveToken(url: String): Boolean = parse(url)?.host == "github.com"

    /** True bila URL memuat kredensial tertanam (`user:pass@`), termasuk bentuk yang tidak valid untuk [parse]. */
    fun hasEmbeddedCredentials(url: String): Boolean {
        val afterScheme = url.substringAfter("://", missingDelimiterValue = "")
        if (afterScheme.isEmpty()) return false
        val authority = afterScheme.substringBefore('/')
        return authority.contains('@')
    }

    /** URL tanpa bagian kredensial, untuk ditampilkan. */
    fun redact(url: String): String {
        val scheme = url.substringBefore("://", missingDelimiterValue = "")
        if (scheme.isEmpty() || !hasEmbeddedCredentials(url)) return url
        val rest = url.substringAfter("://")
        val authority = rest.substringBefore('/')
        val tail = rest.removePrefix(authority)
        return "$scheme://${authority.substringAfterLast('@')}$tail"
    }

    /** Nama proyek yang disarankan dari URL repo. */
    fun repoName(url: String): String? = parse(url)?.repo ?: parse(url)?.normalized?.substringAfterLast('/')?.removeSuffix(".git")?.takeIf { it.isNotBlank() }
}
