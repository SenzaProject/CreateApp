package com.senzaproject.createapp.core.git

import java.io.File

/**
 * Pemeriksa rahasia sebelum commit. Hanya mengembalikan NAMA berkas yang bermasalah dan jenisnya,
 * tidak pernah isi/nilai rahasia. Tidak ada cara menimpa pemeriksaan ini dari UI: hapus berkas atau
 * masukkan ke .gitignore.
 */
object SecretScanner {

    enum class Kind { KEYSTORE_FILE, PRIVATE_KEY, CREDENTIAL_FILE, TOKEN_IN_CONTENT }

    data class Hit(val path: String, val kind: Kind)

    private val SENSITIVE_EXTENSIONS = setOf("jks", "keystore", "p12", "pfx", "pem", "key", "pk8", "p8", "ppk", "bks", "kdbx")
    private val SENSITIVE_NAMES = setOf(
        "keystore.properties", "signing.properties", ".env", ".netrc", "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519",
        ".git-credentials", "credentials.json", "secrets.json",
    )
    private val TOKEN_PATTERNS = listOf(
        Regex("gh[pousr]_[A-Za-z0-9]{36,255}"),
        Regex("github_pat_[A-Za-z0-9_]{50,255}"),
        Regex("-----BEGIN (?:RSA |EC |DSA |OPENSSH |ENCRYPTED )?PRIVATE KEY-----"),
        Regex("AKIA[0-9A-Z]{16}"),
    )
    private const val MAX_SCAN_BYTES = 512L * 1024

    /** Pemeriksaan berdasarkan nama/path saja (murah). */
    fun checkPath(path: String): Kind? {
        val name = path.substringAfterLast('/').lowercase()
        if (name in SENSITIVE_NAMES) return Kind.CREDENTIAL_FILE
        val ext = name.substringAfterLast('.', missingDelimiterValue = "")
        if (ext in SENSITIVE_EXTENSIONS) return if (ext == "pem" || ext == "key" || ext == "pk8" || ext == "p8" || ext == "ppk") Kind.PRIVATE_KEY else Kind.KEYSTORE_FILE
        return null
    }

    /** Pemeriksaan isi berkas teks kecil terhadap pola token/kunci pribadi. */
    fun checkContent(file: File): Kind? {
        if (!file.isFile || file.length() > MAX_SCAN_BYTES) return null
        val bytes = try { file.readBytes() } catch (e: Exception) { return null }
        // Berkas biner (ada byte NUL) dilewati: pola teks tidak bermakna di sana.
        if (bytes.any { it == 0.toByte() }) return null
        val text = String(bytes, Charsets.ISO_8859_1)
        return if (TOKEN_PATTERNS.any { it.containsMatchIn(text) }) Kind.TOKEN_IN_CONTENT else null
    }

    /** Memeriksa daftar path relatif di bawah [root]. */
    fun scan(root: File, paths: List<String>): List<Hit> {
        val hits = ArrayList<Hit>()
        for (path in paths) {
            val byName = checkPath(path)
            if (byName != null) {
                hits.add(Hit(path, byName))
                continue
            }
            val byContent = checkContent(File(root, path))
            if (byContent != null) hits.add(Hit(path, byContent))
        }
        return hits
    }
}
