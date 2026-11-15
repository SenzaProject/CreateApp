package com.senzaproject.createapp.core.signing

import java.security.PrivateKey
import java.security.cert.X509Certificate

/** Alasan kegagalan penandatanganan/keystore. Pesan rinci tidak pernah memuat password. */
enum class SigningFailure {
    INVALID_PARAMS,
    WRONG_PASSWORD,
    INVALID_KEYSTORE,
    ALIAS_NOT_FOUND,
    ALIAS_REQUIRED,
    UNSUPPORTED_KEY,
    INVALID_INPUT,
    VERIFY_FAILED,
    NOT_FOUND,
    TOO_LARGE,
    PASSWORD_REQUIRED,
    DUPLICATE,
    IO,
}

sealed interface SigningResult<out T> {
    data class Ok<T>(val value: T) : SigningResult<T>

    data class Fail(val reason: SigningFailure, val detail: String? = null) : SigningResult<Nothing>
}

inline fun <T> SigningResult<T>.getOrNull(): T? = (this as? SigningResult.Ok<T>)?.value

/** Kunci privat dan rantai sertifikat yang siap dipakai menandatangani. */
class SigningMaterial(
    val alias: String,
    val privateKey: PrivateKey,
    val certificates: List<X509Certificate>,
) {
    val signerCertificate: X509Certificate get() = certificates.first()
}

/** Nama pembeda (distinguished name) sertifikat. Semua opsional, tetapi minimal satu harus diisi. */
data class DistinguishedName(
    val commonName: String = "",
    val organizationalUnit: String = "",
    val organization: String = "",
    val locality: String = "",
    val state: String = "",
    /** Kode negara dua huruf (ISO 3166). */
    val country: String = "",
)

/** Parameter pembuatan keystore baru. [password] dipakai untuk keystore sekaligus kunci (aturan PKCS#12). */
class NewKeystoreSpec(
    val alias: String,
    val password: CharArray,
    val dn: DistinguishedName,
    val keySizeBits: Int = DEFAULT_KEY_SIZE,
    val validityYears: Int = DEFAULT_VALIDITY_YEARS,
) {
    companion object {
        const val DEFAULT_KEY_SIZE = 2048
        const val DEFAULT_VALIDITY_YEARS = 30
        const val MIN_PASSWORD_LENGTH = 8
        val ALLOWED_KEY_SIZES = listOf(2048, 3072, 4096)
        const val MAX_VALIDITY_YEARS = 100
    }
}

/** Keterangan sertifikat yang aman ditampilkan (tidak ada rahasia). */
data class CertificateInfo(
    val subject: String,
    val issuer: String,
    val notBeforeMillis: Long,
    val notAfterMillis: Long,
    val sha256: String,
    val sha1: String,
    val serialHex: String,
    val keyAlgorithm: String,
    val keySizeBits: Int,
)

/** Hasil pemeriksaan tanda tangan sebuah APK atau AAB. */
data class SignatureReport(
    val verified: Boolean,
    val v1: Boolean,
    val v2: Boolean,
    val v3: Boolean,
    /** SHA-256 sertifikat penanda tangan, huruf besar berpasangan dipisah ':'. */
    val signerSha256: List<String>,
    val errors: List<String>,
    val warnings: List<String>,
)
