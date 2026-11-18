package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.core.signing.PasswordProtector
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

data class GitAccount(val login: String, val name: String?, val savedAtMillis: Long)

/**
 * Penyimpanan token GitHub dan identitas commit di folder privat aplikasi. Token dibungkus oleh
 * [PasswordProtector] (Android Keystore di perangkat); tidak pernah ditulis polos, tidak pernah masuk repository,
 * dan hanya [account] (login) yang aman ditampilkan.
 */
class GitTokenVault(
    private val dir: File,
    private val protector: PasswordProtector,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    /** Token GitHub: tanpa spasi/kontrol, 20..255 karakter (token klasik, fine-grained, dan OAuth memenuhi). */
    fun isPlausibleToken(token: CharArray): Boolean =
        token.size in 20..255 && token.all { !it.isWhitespace() && !it.isISOControl() && it.code in 33..126 }

    fun save(token: CharArray, user: GitHubUser): GitResult<Unit> = synchronized(lock) {
        if (!isPlausibleToken(token)) return GitResult.Fail(GitFailure.INVALID_PARAMS, "Format token tidak valid")
        val plain = String(token).toByteArray(Charsets.UTF_8)
        try {
            if (!dir.isDirectory && !dir.mkdirs()) return GitResult.Fail(GitFailure.UNEXPECTED, "Gagal membuat folder penyimpanan")
            writeAtomic(File(dir, TOKEN_FILE), protector.protect(plain))
            val props = Properties()
            props.setProperty("login", user.login)
            user.name?.let { props.setProperty("name", it) }
            props.setProperty("savedAt", clock().toString())
            val out = java.io.ByteArrayOutputStream()
            java.io.OutputStreamWriter(out, Charsets.UTF_8).use { props.store(it, null) }
            writeAtomic(File(dir, ACCOUNT_FILE), out.toByteArray())
            GitResult.Ok(Unit)
        } catch (e: Exception) {
            GitResult.Fail(GitFailure.UNEXPECTED, "Gagal menyimpan token")
        } finally {
            plain.fill(0)
        }
    }

    /** Token tersimpan, atau null bila belum ada / tidak bisa dibuka (kunci pembungkus hilang). Pemanggil wajib menghapus array-nya. */
    fun load(): CharArray? = synchronized(lock) {
        val file = File(dir, TOKEN_FILE)
        if (!file.isFile) return null
        try {
            val plain = protector.unprotect(file.readBytes()) ?: return null
            try {
                String(plain, Charsets.UTF_8).toCharArray()
            } finally {
                plain.fill(0)
            }
        } catch (e: Exception) {
            null
        }
    }

    fun account(): GitAccount? = synchronized(lock) {
        val file = File(dir, ACCOUNT_FILE)
        if (!file.isFile || !File(dir, TOKEN_FILE).isFile) return null
        try {
            val props = Properties()
            file.reader(Charsets.UTF_8).use { props.load(it) }
            GitAccount(props.getProperty("login") ?: return null, props.getProperty("name"), props.getProperty("savedAt")?.toLongOrNull() ?: 0L)
        } catch (e: Exception) {
            null
        }
    }

    /** Menghapus token dan data akun dari perangkat. (Token di sisi GitHub harus dicabut pengguna di pengaturan GitHub.) */
    fun clear() = synchronized(lock) {
        File(dir, TOKEN_FILE).delete()
        File(dir, ACCOUNT_FILE).delete()
        Unit
    }

    fun identity(): GitIdentity? = synchronized(lock) {
        val file = File(dir, IDENTITY_FILE)
        if (!file.isFile) return null
        try {
            val props = Properties()
            file.reader(Charsets.UTF_8).use { props.load(it) }
            val name = props.getProperty("name") ?: return null
            val email = props.getProperty("email") ?: return null
            GitIdentity(name, email)
        } catch (e: Exception) {
            null
        }
    }

    fun saveIdentity(identity: GitIdentity): GitResult<Unit> = synchronized(lock) {
        // Karakter kontrol (mis. baris baru) ditolak sebelum dipangkas; spasi di tepi dipangkas lalu divalidasi.
        val name = identity.name.trim()
        val email = identity.email.trim()
        if (name.isEmpty() || name.length > 100 || identity.name.any { it.isISOControl() } ||
            !email.contains('@') || email.length > 200 || identity.email.any { it.isISOControl() } || email.any { it.isWhitespace() }
        ) {
            return GitResult.Fail(GitFailure.INVALID_PARAMS, "Nama atau email tidak valid")
        }
        try {
            if (!dir.isDirectory && !dir.mkdirs()) return GitResult.Fail(GitFailure.UNEXPECTED, "Gagal membuat folder penyimpanan")
            val props = Properties()
            props.setProperty("name", name)
            props.setProperty("email", email)
            val out = java.io.ByteArrayOutputStream()
            java.io.OutputStreamWriter(out, Charsets.UTF_8).use { props.store(it, null) }
            writeAtomic(File(dir, IDENTITY_FILE), out.toByteArray())
            GitResult.Ok(Unit)
        } catch (e: IOException) {
            GitResult.Fail(GitFailure.UNEXPECTED, "Gagal menyimpan identitas")
        }
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeBytes(bytes)
            temp.setReadable(false, false); temp.setWritable(false, false)
            temp.setReadable(true, true); temp.setWritable(true, true)
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    private companion object {
        const val TOKEN_FILE = "token.bin"
        const val ACCOUNT_FILE = "account.properties"
        const val IDENTITY_FILE = "identity.properties"
    }
}
