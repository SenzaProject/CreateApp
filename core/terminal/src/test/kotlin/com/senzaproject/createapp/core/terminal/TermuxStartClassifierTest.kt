package com.senzaproject.createapp.core.terminal

import com.senzaproject.createapp.domain.terminal.TerminalFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TermuxStartClassifierTest {

    /** Meniru ForegroundServiceStartNotAllowedException milik Android 12+ (nama kelas dipakai untuk klasifikasi). */
    private class ForegroundServiceStartNotAllowedException(message: String) : IllegalStateException(message)

    @Test
    fun `galat persis dari perangkat nyata dikenali sebagai diblokir latar belakang`() {
        val real = IllegalStateException(
            "Not allowed to start service Intent { act=com.termux.RUN_COMMAND xflg=0x4 " +
                "cmp=com.termux/.app.RunCommandService (has extras) }: app is in background uid null",
        )
        val c = TermuxStartClassifier.classify(real)
        assertEquals(TerminalFailure.TERMUX_BACKGROUND_BLOCKED, c.failure)
        assertNull("teks mentah Android tidak ditampilkan ke pengguna", c.detail)
    }

    @Test
    fun `pengecualian layanan foreground Android 12 dikenali dari nama kelas`() {
        val c = TermuxStartClassifier.classify(ForegroundServiceStartNotAllowedException("startForegroundService() not allowed due to mAllowStartForeground false"))
        assertEquals(TerminalFailure.TERMUX_BACKGROUND_BLOCKED, c.failure)
    }

    @Test
    fun `penyebab bersarang ikut diperiksa`() {
        val wrapped = RuntimeException("gagal", IllegalStateException("app is in background uid null"))
        assertEquals(TerminalFailure.TERMUX_BACKGROUND_BLOCKED, TermuxStartClassifier.classify(wrapped).failure)
    }

    @Test
    fun `izin ditolak dibedakan`() {
        val c = TermuxStartClassifier.classify(SecurityException("Permission Denial: com.termux.permission.RUN_COMMAND"))
        assertEquals(TerminalFailure.TERMUX_PERMISSION_DENIED, c.failure)
        assertEquals("Permission Denial: com.termux.permission.RUN_COMMAND", c.detail)
    }

    @Test
    fun `galat lain tetap ditolak dengan detail`() {
        val c = TermuxStartClassifier.classify(RuntimeException("boom"))
        assertEquals(TerminalFailure.TERMUX_START_REJECTED, c.failure)
        assertEquals("boom", c.detail)
        assertEquals(TerminalFailure.TERMUX_START_REJECTED, TermuxStartClassifier.classify(IllegalArgumentException()).failure)
    }
}
