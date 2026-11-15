package com.senzaproject.createapp.core.signing

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Properties

/**
 * Pembungkus rahasia kecil (password keystore). Di Android diimplementasikan dengan kunci AES-GCM di
 * Android Keystore sehingga password yang tersimpan hanya bisa dibuka oleh aplikasi ini di perangkat ini.
 */
interface PasswordProtector {
    fun protect(plain: ByteArray): ByteArray

    /** Null bila blob rusak atau kunci pembungkus sudah tidak ada. */
    fun unprotect(blob: ByteArray): ByteArray?
}

/** Satu keystore tersimpan. Tidak memuat rahasia apa pun. */
data class KeystoreRecord(
    val id: String,
    val label: String,
    val alias: String,
    val createdAtMillis: Long,
    val certificate: CertificateInfo,
    val passwordSaved: Boolean,
    val isDefault: Boolean,
)

/**
 * Penyimpanan keystore di folder privat aplikasi: `<id>.p12` (terlindungi password pengguna), `<id>.properties`
 * (keterangan sertifikat, bukan rahasia), `<id>.pw` (password terbungkus, opsional). Tidak pernah menulis di luar
 * folder ini dan tidak pernah mencatat rahasia ke mana pun.
 */
class FileKeystoreVault(
    private val dir: File,
    private val protector: PasswordProtector,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    private val lock = Any()

    fun list(): List<KeystoreRecord> = synchronized(lock) {
        val defaultId = readDefaultId()
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(META_SUFFIX) }.orEmpty()
        files.mapNotNull { readRecord(it.name.removeSuffix(META_SUFFIX), defaultId) }
            .sortedWith(compareByDescending<KeystoreRecord> { it.isDefault }.thenByDescending { it.createdAtMillis }.thenBy { it.id })
    }

    fun get(id: String): KeystoreRecord? = synchronized(lock) { if (isValidId(id)) readRecord(id, readDefaultId()) else null }

    /** Membuat keystore baru. Keystore pertama otomatis menjadi bawaan. */
    fun create(label: String, spec: NewKeystoreSpec, rememberPassword: Boolean): SigningResult<KeystoreRecord> {
        cleanLabel(label) ?: return SigningResult.Fail(SigningFailure.INVALID_PARAMS, "Nama keystore tidak valid")
        val bytes = when (val created = Keystores.create(spec)) {
            is SigningResult.Fail -> return created
            is SigningResult.Ok -> created.value
        }
        return store(label, bytes, spec.password, spec.alias, rememberPassword)
    }

    /** Mengimpor berkas `.p12`. Alias boleh kosong bila hanya ada satu kunci. */
    fun import(label: String, bytes: ByteArray, password: CharArray, alias: String?, rememberPassword: Boolean): SigningResult<KeystoreRecord> {
        cleanLabel(label) ?: return SigningResult.Fail(SigningFailure.INVALID_PARAMS, "Nama keystore tidak valid")
        return store(label, bytes, password, alias, rememberPassword)
    }

    private fun store(label: String, bytes: ByteArray, password: CharArray, alias: String?, remember: Boolean): SigningResult<KeystoreRecord> {
        val material = when (val loaded = Keystores.loadSigner(bytes, password, alias)) {
            is SigningResult.Fail -> return loaded
            is SigningResult.Ok -> loaded.value
        }
        val info = Keystores.describe(material.signerCertificate)
        synchronized(lock) {
            if (list().any { it.certificate.sha256 == info.sha256 }) {
                return SigningResult.Fail(SigningFailure.DUPLICATE, "Keystore dengan sertifikat yang sama sudah ada")
            }
            return try {
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Gagal membuat folder keystore")
                val id = newId()
                writeAtomic(File(dir, id + KEYSTORE_SUFFIX), bytes)
                if (remember) {
                    val plain = String(password).toByteArray(Charsets.UTF_8)
                    try {
                        writeAtomic(File(dir, id + PASSWORD_SUFFIX), protector.protect(plain))
                    } finally {
                        plain.fill(0)
                    }
                }
                val props = Properties()
                props.setProperty("label", label.trim())
                props.setProperty("alias", material.alias)
                props.setProperty("createdAt", clock().toString())
                props.setProperty("subject", info.subject)
                props.setProperty("issuer", info.issuer)
                props.setProperty("notBefore", info.notBeforeMillis.toString())
                props.setProperty("notAfter", info.notAfterMillis.toString())
                props.setProperty("sha256", info.sha256)
                props.setProperty("sha1", info.sha1)
                props.setProperty("serial", info.serialHex)
                props.setProperty("keyAlgorithm", info.keyAlgorithm)
                props.setProperty("keyBits", info.keySizeBits.toString())
                val out = java.io.ByteArrayOutputStream()
                java.io.OutputStreamWriter(out, Charsets.UTF_8).use { props.store(it, null) }
                writeAtomic(File(dir, id + META_SUFFIX), out.toByteArray())
                if (readDefaultId() == null) writeAtomic(File(dir, DEFAULT_FILE), id.toByteArray())
                restrict(File(dir, id + KEYSTORE_SUFFIX))
                SigningResult.Ok(readRecord(id, readDefaultId())!!)
            } catch (e: Exception) {
                SigningResult.Fail(SigningFailure.IO, "Gagal menyimpan keystore")
            }
        }
    }

    /** Byte berkas `.p12` apa adanya (sudah terlindungi password) untuk dicadangkan oleh pengguna. */
    fun exportBytes(id: String): SigningResult<ByteArray> = synchronized(lock) {
        if (!isValidId(id)) return SigningResult.Fail(SigningFailure.NOT_FOUND, "Keystore tidak ditemukan")
        val file = File(dir, id + KEYSTORE_SUFFIX)
        if (!file.isFile) return SigningResult.Fail(SigningFailure.NOT_FOUND, "Keystore tidak ditemukan")
        try {
            SigningResult.Ok(file.readBytes())
        } catch (e: IOException) {
            SigningResult.Fail(SigningFailure.IO, "Gagal membaca keystore")
        }
    }

    /**
     * Memuat kunci untuk menandatangani. [password] null berarti pakai password tersimpan; bila tidak ada,
     * hasilnya [SigningFailure.PASSWORD_REQUIRED].
     */
    fun load(id: String, password: CharArray?): SigningResult<SigningMaterial> {
        val record = get(id) ?: return SigningResult.Fail(SigningFailure.NOT_FOUND, "Keystore tidak ditemukan")
        val bytes = when (val raw = exportBytes(id)) {
            is SigningResult.Fail -> return raw
            is SigningResult.Ok -> raw.value
        }
        val effective: CharArray = password ?: (savedPassword(id) ?: return SigningResult.Fail(SigningFailure.PASSWORD_REQUIRED, "Password diperlukan"))
        try {
            return Keystores.loadSigner(bytes, effective, record.alias)
        } finally {
            if (password == null) effective.fill('\u0000')
        }
    }

    /** True bila password tersimpan masih bisa dibuka (kunci pembungkus belum hilang). */
    fun hasUsableSavedPassword(id: String): Boolean = savedPassword(id)?.also { it.fill('\u0000') } != null

    private fun savedPassword(id: String): CharArray? {
        if (!isValidId(id)) return null
        val file = File(dir, id + PASSWORD_SUFFIX)
        if (!file.isFile) return null
        return try {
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

    /** Menghapus password tersimpan; keystore tetap ada dan password akan diminta saat menandatangani. */
    fun forgetPassword(id: String): SigningResult<Unit> = synchronized(lock) {
        if (!isValidId(id) || !File(dir, id + META_SUFFIX).isFile) return SigningResult.Fail(SigningFailure.NOT_FOUND, "Keystore tidak ditemukan")
        File(dir, id + PASSWORD_SUFFIX).delete()
        SigningResult.Ok(Unit)
    }

    fun setDefault(id: String): SigningResult<Unit> = synchronized(lock) {
        if (get(id) == null) return SigningResult.Fail(SigningFailure.NOT_FOUND, "Keystore tidak ditemukan")
        try {
            writeAtomic(File(dir, DEFAULT_FILE), id.toByteArray())
            SigningResult.Ok(Unit)
        } catch (e: IOException) {
            SigningResult.Fail(SigningFailure.IO, "Gagal menyimpan pengaturan")
        }
    }

    /** Menghapus keystore beserta password tersimpan. Tidak bisa dibatalkan: pengguna wajib sudah mencadangkan. */
    fun delete(id: String): SigningResult<Unit> = synchronized(lock) {
        if (!isValidId(id) || !File(dir, id + META_SUFFIX).isFile) return SigningResult.Fail(SigningFailure.NOT_FOUND, "Keystore tidak ditemukan")
        val wasDefault = readDefaultId() == id
        // Berkas p12 dihapus lebih dulu: bila terhenti di tengah, tidak ada metadata yatim yang menunjuk berkas hilang.
        val ok = File(dir, id + KEYSTORE_SUFFIX).delete() or !File(dir, id + KEYSTORE_SUFFIX).exists()
        File(dir, id + PASSWORD_SUFFIX).delete()
        File(dir, id + META_SUFFIX).delete()
        if (!ok) return SigningResult.Fail(SigningFailure.IO, "Gagal menghapus keystore")
        if (wasDefault) {
            File(dir, DEFAULT_FILE).delete()
            list().firstOrNull()?.let { writeAtomic(File(dir, DEFAULT_FILE), it.id.toByteArray()) }
        }
        SigningResult.Ok(Unit)
    }

    // --- internal ---

    private fun readRecord(id: String, defaultId: String?): KeystoreRecord? {
        if (!isValidId(id)) return null
        val meta = File(dir, id + META_SUFFIX)
        val p12 = File(dir, id + KEYSTORE_SUFFIX)
        if (!meta.isFile || !p12.isFile) return null
        return try {
            val props = Properties()
            meta.reader(Charsets.UTF_8).use { props.load(it) }
            KeystoreRecord(
                id = id,
                label = props.getProperty("label") ?: return null,
                alias = props.getProperty("alias") ?: return null,
                createdAtMillis = props.getProperty("createdAt")?.toLongOrNull() ?: 0L,
                certificate = CertificateInfo(
                    subject = props.getProperty("subject").orEmpty(),
                    issuer = props.getProperty("issuer").orEmpty(),
                    notBeforeMillis = props.getProperty("notBefore")?.toLongOrNull() ?: 0L,
                    notAfterMillis = props.getProperty("notAfter")?.toLongOrNull() ?: 0L,
                    sha256 = props.getProperty("sha256").orEmpty(),
                    sha1 = props.getProperty("sha1").orEmpty(),
                    serialHex = props.getProperty("serial").orEmpty(),
                    keyAlgorithm = props.getProperty("keyAlgorithm").orEmpty(),
                    keySizeBits = props.getProperty("keyBits")?.toIntOrNull() ?: 0,
                ),
                passwordSaved = File(dir, id + PASSWORD_SUFFIX).isFile,
                isDefault = id == defaultId,
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun readDefaultId(): String? {
        val file = File(dir, DEFAULT_FILE)
        if (!file.isFile) return null
        val id = try { file.readText().trim() } catch (e: IOException) { return null }
        return id.takeIf { isValidId(it) && File(dir, it + META_SUFFIX).isFile }
    }

    private fun newId(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun isValidId(id: String): Boolean = id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' }

    private fun cleanLabel(label: String): String? {
        val trimmed = label.trim()
        return trimmed.takeIf { it.isNotEmpty() && it.length <= MAX_LABEL && it.none { c -> c.isISOControl() } }
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeBytes(bytes)
            restrict(temp)
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    /** Hanya pemilik yang boleh membaca/menulis (lapisan tambahan di atas folder privat aplikasi). */
    private fun restrict(file: File) {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }

    companion object {
        const val KEYSTORE_SUFFIX = ".p12"
        const val META_SUFFIX = ".properties"
        const val PASSWORD_SUFFIX = ".pw"
        const val DEFAULT_FILE = "default"
        const val MAX_LABEL = 60
    }
}
