package com.senzaproject.createapp.domain.analyzer

import com.senzaproject.createapp.domain.builder.BuildIssue

data class FixProposal(val title: String, val line: Int, val before: String?, val after: String, val newContent: String)

/** Analisis berbasis aturan (offline). Hasilnya SARAN, bukan kepastian. */
object ErrorAnalyzer {
    private val imports = mapOf(
        "Composable" to "androidx.compose.runtime.Composable",
        "remember" to "androidx.compose.runtime.remember",
        "mutableStateOf" to "androidx.compose.runtime.mutableStateOf",
        "Modifier" to "androidx.compose.ui.Modifier",
        "Text" to "androidx.compose.material3.Text",
        "Button" to "androidx.compose.material3.Button",
        "Column" to "androidx.compose.foundation.layout.Column",
        "Row" to "androidx.compose.foundation.layout.Row",
        "dp" to "androidx.compose.ui.unit.dp",
        "Context" to "android.content.Context",
        "Intent" to "android.content.Intent",
        "Bundle" to "android.os.Bundle",
    )
    private val unresolved = Regex("Unresolved reference:? '?([A-Za-z_]\\w*)")

    fun explain(message: String): String = when {
        unresolved.containsMatchIn(message) -> "Nama tidak dikenal. Periksa ejaan, import, atau dependensi."
        "mismatch" in message -> "Tipe nilai tidak sesuai dengan yang diharapkan."
        "cannot be reassigned" in message -> "Variabel val tidak bisa diisi ulang."
        "Expecting" in message || "expected" in message -> "Kesalahan sintaks. Periksa kurung atau tanda baca di sekitar baris ini."
        "No value passed" in message -> "Ada parameter wajib yang belum diisi."
        "Could not resolve" in message -> "Dependensi gagal diunduh. Periksa koneksi, repositori, dan versi."
        "SDK location not found" in message -> "Android SDK belum diatur (local.properties atau ANDROID_HOME)."
        else -> "Belum ada penjelasan otomatis. Lihat pesan asli dan log."
    }

    /** Path relatif yang mungkin, dari yang terpanjang (log berisi path absolut). */
    fun pathCandidates(file: String): List<String> {
        val parts = file.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
        return parts.indices.map { parts.drop(it).joinToString("/") }
    }

    fun propose(path: String, content: String, issue: BuildIssue): FixProposal? {
        val lines = content.split("\n")
        val number = issue.line ?: return null
        val target = lines.getOrNull(number - 1) ?: return null

        unresolved.find(issue.message)?.let { match ->
            val name = match.groupValues[1]
            val full = imports[name] ?: return null
            if (!path.endsWith(".kt") || !Regex("\\b$name\\b").containsMatchIn(target)) return null
            if (lines.any { it.trim() == "import $full" }) return null
            val lastImport = lines.indexOfLast { it.startsWith("import ") }
            val at = if (lastImport >= 0) lastImport + 1 else lines.indexOfFirst { it.startsWith("package ") } + 1
            val cr = if (content.contains("\r\n")) "\r" else ""
            val updated = lines.toMutableList().apply { add(at, "import $full$cr") }
            return FixProposal("Tambah import $name", at + 1, null, "import $full", updated.joinToString("\n"))
        }

        if (path.endsWith(".java") && issue.message == "';' expected" && !target.trimEnd().endsWith(";") && "//" !in target) {
            val fixed = target.trimEnd() + ";" + if (target.endsWith("\r")) "\r" else ""
            val updated = lines.toMutableList().apply { set(number - 1, fixed) }
            return FixProposal("Tambah titik koma", number, target.trimEnd(), fixed.trimEnd(), updated.joinToString("\n"))
        }
        return null
    }
}
