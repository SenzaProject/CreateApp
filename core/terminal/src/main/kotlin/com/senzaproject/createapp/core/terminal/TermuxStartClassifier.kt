package com.senzaproject.createapp.core.terminal

import com.senzaproject.createapp.domain.terminal.TerminalFailure

/**
 * Mengklasifikasikan galat saat mengirim intent `RUN_COMMAND` ke Termux. Kotlin murni agar bisa diuji di JVM.
 *
 * Galat yang paling sering di perangkat nyata: Android 8+ menolak `startService` ke aplikasi yang sedang tidak
 * berjalan ("Not allowed to start service Intent ... app is in background uid null"). Jalur yang benar adalah
 * `startForegroundService`; bila tetap ditolak (mis. penghemat baterai OEM), pengguna perlu membuka Termux dulu.
 */
object TermuxStartClassifier {

    data class Classified(val failure: TerminalFailure, val detail: String?)

    fun classify(error: Throwable): Classified {
        if (error is SecurityException) return Classified(TerminalFailure.TERMUX_PERMISSION_DENIED, error.message)
        val chain = generateSequence(error) { it.cause }.toList()
        val text = chain.mapNotNull { it.message }.joinToString(" | ").lowercase()
        val blocked = chain.any {
            val name = it.javaClass.simpleName
            name.contains("ForegroundServiceStartNotAllowed") || name.contains("BackgroundServiceStartNotAllowed")
        } || text.contains("app is in background") || text.contains("not allowed to start service") ||
            text.contains("startforegroundservice") && text.contains("not allowed")
        if (blocked) {
            // Teks mentah Android (berisi Intent lengkap) tidak berguna bagi pengguna: jangan ditampilkan.
            return Classified(TerminalFailure.TERMUX_BACKGROUND_BLOCKED, null)
        }
        return Classified(TerminalFailure.TERMUX_START_REJECTED, error.message)
    }
}
