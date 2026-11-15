package com.senzaproject.createapp.core.signing

/** Aturan penamaan hasil tanda tangan. Nama hasil tidak boleh lagi memuat "unsigned" agar APK Manager menganggapnya bertanda tangan. */
object SignedNames {

    /**
     * `app-release-unsigned.apk` -> `app-release-signed.apk`; nama tanpa "unsigned" mendapat sufiks `-signed`
     * sebelum ekstensi. Mengembalikan null bila nama bukan `.apk`/`.aab`.
     */
    fun outputName(inputName: String): String? {
        val extension = when {
            inputName.endsWith(".apk", ignoreCase = true) -> inputName.takeLast(4)
            inputName.endsWith(".aab", ignoreCase = true) -> inputName.takeLast(4)
            else -> return null
        }
        val stem = inputName.dropLast(4)
        if (stem.isEmpty()) return null
        val replaced = Regex("unsigned", RegexOption.IGNORE_CASE).replace(stem, "signed")
        val result = if (replaced == stem) "$stem-signed" else replaced
        return result + extension.lowercase()
    }
}
