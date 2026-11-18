package com.senzaproject.createapp.core.git

import java.io.File

/** Pembuat .gitignore. Tidak pernah menimpa: hanya membuat atau menambahkan baris yang belum ada. */
object GitIgnoreTemplates {

    const val METADATA_DIR = ".createapp"

    /** Aturan untuk proyek Android/Kotlin ditambah rahasia dan metadata Create App. */
    val ANDROID_RULES: List<String> = listOf(
        "# Gradle / build",
        ".gradle/",
        "build/",
        "local.properties",
        "captures/",
        ".externalNativeBuild/",
        ".cxx/",
        "",
        "# IDE",
        ".idea/",
        "*.iml",
        ".DS_Store",
        "",
        "# Metadata Create App (khusus perangkat ini)",
        "$METADATA_DIR/",
        "",
        "# Rahasia: JANGAN PERNAH di-commit",
        "*.jks",
        "*.keystore",
        "*.p12",
        "*.pfx",
        "*.pem",
        "keystore.properties",
        "signing.properties",
        ".env",
        "*.token",
        "",
        "# Artefak hasil build",
        "*.apk",
        "*.aab",
        "*.ap_",
        "",
        "# Log lokal",
        "*.log",
    )

    /** Aturan minimum yang selalu ditambahkan ke repo mana pun (rahasia + metadata). */
    val ESSENTIAL_RULES: List<String> = listOf(
        "$METADATA_DIR/", "*.jks", "*.keystore", "*.p12", "*.pfx", "*.pem", "keystore.properties", "signing.properties", ".env", "*.token",
    )

    /**
     * Membuat .gitignore bila belum ada, atau menambahkan aturan yang belum ada ke berkas yang sudah ada.
     * Mengembalikan jumlah baris aturan yang ditambahkan (0 = tidak ada perubahan).
     */
    fun ensure(repoDir: File, rules: List<String> = ANDROID_RULES): Int {
        val file = File(repoDir, ".gitignore")
        if (!file.exists()) {
            file.writeText(rules.joinToString("\n") + "\n")
            return rules.count { it.isNotBlank() && !it.startsWith("#") }
        }
        val existing = file.readLines().map { it.trim() }.toSet()
        val missing = rules.filter { it.isNotBlank() && !it.startsWith("#") && it !in existing }
        if (missing.isEmpty()) return 0
        val current = file.readText()
        val separator = if (current.isEmpty() || current.endsWith("\n")) "" else "\n"
        file.appendText(separator + "\n# Ditambahkan oleh Create App\n" + missing.joinToString("\n") + "\n")
        return missing.size
    }
}
