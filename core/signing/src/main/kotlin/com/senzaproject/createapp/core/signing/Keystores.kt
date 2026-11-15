package com.senzaproject.createapp.core.signing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.UnrecoverableKeyException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECKey
import java.security.interfaces.RSAKey
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneOffset

/** Pembuatan, pembukaan, dan pemeriksaan keystore PKCS#12 (format yang dibaca Android, apksigner, dan keytool). */
object Keystores {
    private const val STORE_TYPE = "PKCS12"
    private const val MAX_ALIAS_LENGTH = 64
    private const val SIGNATURE_ALGORITHM = "SHA256withRSA"
    private const val OID_SHA256_WITH_RSA = "1.2.840.113549.1.1.11"

    /** Ukuran maksimum file keystore yang diterima (keystore sungguhan hanya beberapa KB). */
    const val MAX_KEYSTORE_BYTES = 1024 * 1024

    /** Alias: huruf, angka, `_`, `-`, `.`; tanpa spasi agar aman dipakai di CLI maupun nama berkas. */
    fun isValidAlias(alias: String): Boolean =
        alias.isNotEmpty() && alias.length <= MAX_ALIAS_LENGTH &&
            alias.all { (it.isLetterOrDigit() && it.code < 128) || it == '_' || it == '-' || it == '.' }

    fun validate(spec: NewKeystoreSpec): SigningFailure? {
        if (!isValidAlias(spec.alias)) return SigningFailure.INVALID_PARAMS
        if (spec.password.size < NewKeystoreSpec.MIN_PASSWORD_LENGTH) return SigningFailure.INVALID_PARAMS
        if (spec.keySizeBits !in NewKeystoreSpec.ALLOWED_KEY_SIZES) return SigningFailure.INVALID_PARAMS
        if (spec.validityYears !in 1..NewKeystoreSpec.MAX_VALIDITY_YEARS) return SigningFailure.INVALID_PARAMS
        val dn = spec.dn
        val anyName = listOf(dn.commonName, dn.organizationalUnit, dn.organization, dn.locality, dn.state, dn.country)
            .any { it.isNotBlank() }
        if (!anyName) return SigningFailure.INVALID_PARAMS
        if (dn.country.isNotBlank() && !(dn.country.length == 2 && dn.country.all { it in 'A'..'Z' || it in 'a'..'z' })) {
            return SigningFailure.INVALID_PARAMS
        }
        return null
    }

    /**
     * Membuat keystore PKCS#12 berisi satu kunci RSA dan sertifikat self-signed. Mengembalikan byte file `.p12`.
     * Pembuatan kunci 4096 bit bisa memakan beberapa detik di ponsel: panggil dari thread latar belakang.
     */
    fun create(spec: NewKeystoreSpec, now: Instant = Instant.now(), random: SecureRandom = SecureRandom()): SigningResult<ByteArray> {
        validate(spec)?.let { return SigningResult.Fail(it, "Parameter keystore tidak valid") }
        return try {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(spec.keySizeBits, random)
            val pair = generator.generateKeyPair()
            val notAfter = now.atZone(ZoneOffset.UTC).plusYears(spec.validityYears.toLong()).toInstant()
            val certificate = buildSelfSigned(pair.private, pair.public.encoded, spec.dn, now, notAfter, random)

            val store = KeyStore.getInstance(STORE_TYPE)
            store.load(null, null)
            store.setKeyEntry(spec.alias, pair.private, spec.password, arrayOf(certificate))
            val out = ByteArrayOutputStream()
            store.store(out, spec.password)
            SigningResult.Ok(out.toByteArray())
        } catch (e: Exception) {
            SigningResult.Fail(SigningFailure.IO, "Gagal membuat keystore: ${e.javaClass.simpleName}")
        }
    }

    private fun buildSelfSigned(
        privateKey: PrivateKey,
        encodedPublicKey: ByteArray,
        dn: DistinguishedName,
        notBefore: Instant,
        notAfter: Instant,
        random: SecureRandom,
    ): X509Certificate {
        val name = encodeName(dn)
        val serial = BigInteger(63, random).add(BigInteger.ONE)
        val algorithm = Der.sequence(Der.oid(OID_SHA256_WITH_RSA), Der.nullValue())
        val tbs = Der.sequence(
            Der.explicit(0, Der.integer(2)), // versi 3
            Der.integer(serial),
            algorithm,
            name,
            Der.sequence(Der.time(notBefore), Der.time(notAfter)),
            name,
            encodedPublicKey, // SubjectPublicKeyInfo dari platform sudah berbentuk DER yang benar
        )
        val signer = Signature.getInstance(SIGNATURE_ALGORITHM)
        signer.initSign(privateKey)
        signer.update(tbs)
        val der = Der.sequence(tbs, algorithm, Der.bitString(signer.sign()))
        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }

    private fun encodeName(dn: DistinguishedName): ByteArray {
        val parts = ArrayList<ByteArray>()
        fun add(oid: String, value: String, printable: Boolean = false) {
            val text = value.trim()
            if (text.isEmpty()) return
            val encoded = if (printable) Der.printable(text.uppercase()) else Der.utf8(text)
            parts.add(Der.set(Der.sequence(Der.oid(oid), encoded)))
        }
        // Urutan seperti keytool/Android Studio: C, ST, L, O, OU, CN (dari yang terluas).
        add("2.5.4.6", dn.country, printable = true)
        add("2.5.4.8", dn.state)
        add("2.5.4.7", dn.locality)
        add("2.5.4.10", dn.organization)
        add("2.5.4.11", dn.organizationalUnit)
        add("2.5.4.3", dn.commonName)
        return Der.sequence(*parts.toTypedArray())
    }

    /** Daftar alias yang berisi kunci privat. Gagal dengan [SigningFailure.WRONG_PASSWORD] bila password salah. */
    fun listKeyAliases(bytes: ByteArray, password: CharArray): SigningResult<List<String>> {
        if (bytes.size > MAX_KEYSTORE_BYTES) return SigningResult.Fail(SigningFailure.TOO_LARGE, "Keystore terlalu besar")
        return when (val opened = open(bytes, password)) {
            is SigningResult.Fail -> opened
            is SigningResult.Ok -> {
                val store = opened.value
                SigningResult.Ok(store.aliases().toList().filter { store.isKeyEntry(it) })
            }
        }
    }

    /**
     * Memuat kunci dan rantai sertifikat. Bila [alias] kosong dan hanya ada satu kunci, kunci itu dipakai;
     * bila ada beberapa, hasilnya [SigningFailure.ALIAS_REQUIRED].
     */
    fun loadSigner(bytes: ByteArray, password: CharArray, alias: String?): SigningResult<SigningMaterial> {
        if (bytes.size > MAX_KEYSTORE_BYTES) return SigningResult.Fail(SigningFailure.TOO_LARGE, "Keystore terlalu besar")
        val store = when (val opened = open(bytes, password)) {
            is SigningResult.Fail -> return opened
            is SigningResult.Ok -> opened.value
        }
        return try {
            val keyAliases = store.aliases().toList().filter { store.isKeyEntry(it) }
            val chosen = when {
                !alias.isNullOrBlank() ->
                    keyAliases.firstOrNull { it.equals(alias, ignoreCase = true) }
                        ?: return SigningResult.Fail(SigningFailure.ALIAS_NOT_FOUND, "Alias tidak ditemukan")

                keyAliases.size == 1 -> keyAliases[0]
                keyAliases.isEmpty() -> return SigningResult.Fail(SigningFailure.INVALID_KEYSTORE, "Keystore tidak berisi kunci privat")
                else -> return SigningResult.Fail(SigningFailure.ALIAS_REQUIRED, "Pilih salah satu alias")
            }
            val key = store.getKey(chosen, password) as? PrivateKey
                ?: return SigningResult.Fail(SigningFailure.INVALID_KEYSTORE, "Entri bukan kunci privat")
            if (!isSupported(key)) return SigningResult.Fail(SigningFailure.UNSUPPORTED_KEY, "Jenis kunci tidak didukung")
            val chain = store.getCertificateChain(chosen)?.filterIsInstance<X509Certificate>().orEmpty()
            if (chain.isEmpty()) return SigningResult.Fail(SigningFailure.INVALID_KEYSTORE, "Sertifikat tidak ada")
            SigningResult.Ok(SigningMaterial(chosen, key, chain))
        } catch (e: UnrecoverableKeyException) {
            SigningResult.Fail(SigningFailure.WRONG_PASSWORD, "Password salah")
        } catch (e: Exception) {
            SigningResult.Fail(SigningFailure.INVALID_KEYSTORE, "Keystore tidak dapat dibaca")
        }
    }

    private fun isSupported(key: PrivateKey): Boolean = key is RSAKey || key is ECKey

    private fun open(bytes: ByteArray, password: CharArray): SigningResult<KeyStore> {
        return try {
            val store = KeyStore.getInstance(STORE_TYPE)
            store.load(ByteArrayInputStream(bytes), password)
            SigningResult.Ok(store)
        } catch (e: IOException) {
            // PKCS#12 yang salah password gagal pada pemeriksaan MAC dan dilaporkan sebagai IOException.
            val cause = generateSequence<Throwable>(e) { it.cause }.toList()
            val wrong = cause.any { it is UnrecoverableKeyException || it.message?.contains("password", ignoreCase = true) == true }
            if (wrong) SigningResult.Fail(SigningFailure.WRONG_PASSWORD, "Password salah atau file rusak")
            else SigningResult.Fail(SigningFailure.INVALID_KEYSTORE, "Bukan keystore PKCS#12 yang valid")
        } catch (e: Exception) {
            SigningResult.Fail(SigningFailure.INVALID_KEYSTORE, "Bukan keystore PKCS#12 yang valid")
        }
    }

    /** Keterangan sertifikat untuk ditampilkan (nama, masa berlaku, sidik jari). */
    fun describe(certificate: X509Certificate): CertificateInfo {
        val keyBits = when (val key = certificate.publicKey) {
            is java.security.interfaces.RSAPublicKey -> key.modulus.bitLength()
            is java.security.interfaces.ECPublicKey -> key.params.order.bitLength()
            else -> 0
        }
        return CertificateInfo(
            subject = certificate.subjectX500Principal.name,
            issuer = certificate.issuerX500Principal.name,
            notBeforeMillis = certificate.notBefore.time,
            notAfterMillis = certificate.notAfter.time,
            sha256 = fingerprint(certificate, "SHA-256"),
            sha1 = fingerprint(certificate, "SHA-1"),
            serialHex = certificate.serialNumber.toString(16).uppercase(),
            keyAlgorithm = certificate.publicKey.algorithm,
            keySizeBits = keyBits,
        )
    }

    /** Sidik jari berformat `AB:CD:...` (huruf besar). */
    fun fingerprint(certificate: X509Certificate, algorithm: String): String = formatHex(MessageDigest.getInstance(algorithm).digest(certificate.encoded))

    fun formatHex(bytes: ByteArray): String = bytes.joinToString(":") { "%02X".format(it) }
}

/** Menghapus password dari teks sebelum disimpan/ditampilkan (lapisan pengaman kedua; pesan kita memang tidak memuatnya). */
fun scrubSecrets(text: String, vararg secrets: CharArray): String {
    var result = text
    for (secret in secrets) {
        if (secret.size >= 4) result = result.replace(String(secret), "***")
    }
    return result
}
