package com.senzaproject.createapp.core.signing

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECKey
import java.security.interfaces.RSAKey
import java.util.Base64
import java.util.jar.Attributes
import java.util.jar.JarFile
import java.util.jar.Manifest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Tanda tangan JAR (v1) untuk AAB, setara `jarsigner -sigalg SHA256withRSA -digestalg SHA-256`. Google Play
 * menerima AAB bertanda tangan JAR dengan upload key. Penulisan: MANIFEST.MF, `META-INF/CERT.SF`, dan blok PKCS#7
 * `META-INF/CERT.RSA|EC`. Diverifikasi ulang dengan `java.util.jar.JarFile` (pemverifikasi JDK) sebelum dipakai.
 */
object JarSigning {

    private const val BLOCK_BASENAME = "META-INF/CERT"
    private const val OID_SIGNED_DATA = "1.2.840.113549.1.7.2"
    private const val OID_DATA = "1.2.840.113549.1.7.1"
    private const val OID_SHA256 = "2.16.840.1.101.3.4.2.1"
    private const val OID_RSA_ENCRYPTION = "1.2.840.113549.1.1.1"
    private const val OID_ECDSA_SHA256 = "1.2.840.10045.4.3.2"

    fun sign(input: File, output: File, material: SigningMaterial): SigningResult<SignatureReport> {
        if (!input.isFile) return SigningResult.Fail(SigningFailure.NOT_FOUND, "AAB masukan tidak ditemukan")
        if (input.canonicalFile == output.canonicalFile) {
            return SigningResult.Fail(SigningFailure.INVALID_PARAMS, "Berkas keluaran harus berbeda dari masukan")
        }
        val key = material.privateKey
        val (sigAlg, blockExt, digestEncAlg) = when {
            key is RSAKey -> Triple("SHA256withRSA", "RSA", Der.sequence(Der.oid(OID_RSA_ENCRYPTION), Der.nullValue()))
            key is ECKey -> Triple("SHA256withECDSA", "EC", Der.sequence(Der.oid(OID_ECDSA_SHA256)))
            else -> return SigningResult.Fail(SigningFailure.UNSUPPORTED_KEY, "Jenis kunci tidak didukung")
        }
        val temp = File(output.parentFile, output.name + ".tmp")
        try {
            ZipFile(input).use { zip ->
                val entries = zip.entries().toList().filter { !it.isDirectory && !isSignatureRelated(it.name) }
                if (entries.none { it.name.startsWith("base/") || it.name == "BundleConfig.pb" }) {
                    return SigningResult.Fail(SigningFailure.INVALID_INPUT, "Berkas bukan AAB yang valid")
                }

                // 1) MANIFEST.MF: digest tiap entri.
                val manifest = Manifest()
                manifest.mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
                manifest.mainAttributes[Attributes.Name("Created-By")] = "Create App"
                for (entry in entries) {
                    val attrs = Attributes()
                    attrs.putValue("SHA-256-Digest", Base64.getEncoder().encodeToString(digestOf(zip, entry)))
                    manifest.entries[entry.name] = attrs
                }
                val manifestBytes = toBytes(manifest)

                // 2) CERT.SF: digest manifest utuh dan tiap bagian entri di manifest.
                val sections = splitSections(manifestBytes)
                val sf = Manifest()
                sf.mainAttributes[Attributes.Name.SIGNATURE_VERSION] = "1.0"
                sf.mainAttributes[Attributes.Name("Created-By")] = "Create App"
                sf.mainAttributes.putValue("SHA-256-Digest-Manifest", Base64.getEncoder().encodeToString(sha256(manifestBytes)))
                for (entry in entries) {
                    val section = sections[entry.name] ?: return SigningResult.Fail(SigningFailure.IO, "Manifest tidak konsisten")
                    val attrs = Attributes()
                    attrs.putValue("SHA-256-Digest", Base64.getEncoder().encodeToString(sha256(section)))
                    sf.entries[entry.name] = attrs
                }
                val sfBytes = toBytes(sf)

                // 3) Blok tanda tangan PKCS#7 (terpisah dari isi) atas CERT.SF.
                val signer = Signature.getInstance(sigAlg)
                signer.initSign(key)
                signer.update(sfBytes)
                val block = pkcs7(material, signer.sign(), digestEncAlg)

                ZipOutputStream(Files.newOutputStream(temp.toPath())).use { out ->
                    putBytes(out, "META-INF/MANIFEST.MF", manifestBytes)
                    putBytes(out, "$BLOCK_BASENAME.SF", sfBytes)
                    putBytes(out, "$BLOCK_BASENAME.$blockExt", block)
                    for (entry in entries) copyEntry(zip, entry, out)
                }
            }

            val report = verify(temp)
            if (!report.verified) {
                return SigningResult.Fail(SigningFailure.VERIFY_FAILED, report.errors.firstOrNull() ?: "Verifikasi gagal")
            }
            if (Keystores.fingerprint(material.signerCertificate, "SHA-256") !in report.signerSha256) {
                return SigningResult.Fail(SigningFailure.VERIFY_FAILED, "Penanda tangan hasil tidak cocok dengan keystore")
            }
            try {
                Files.move(temp.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return SigningResult.Ok(report)
        } catch (e: java.util.zip.ZipException) {
            return SigningResult.Fail(SigningFailure.INVALID_INPUT, "Berkas bukan AAB yang valid")
        } catch (e: IOException) {
            return SigningResult.Fail(SigningFailure.IO, "Gagal membaca/menulis berkas")
        } catch (e: java.security.GeneralSecurityException) {
            return SigningResult.Fail(SigningFailure.UNSUPPORTED_KEY, "Penandatanganan gagal")
        } finally {
            temp.delete()
        }
    }

    /**
     * Memeriksa tanda tangan JAR memakai pemverifikasi bawaan JDK/Android: tiap entri non-META-INF harus
     * punya penanda tangan dan isinya tidak boleh berubah.
     */
    fun verify(file: File): SignatureReport {
        return try {
            val signers = LinkedHashSet<String>()
            var unsigned = 0
            var checked = 0
            JarFile(file, true).use { jar ->
                val buffer = ByteArray(64 * 1024)
                for (entry in jar.entries()) {
                    if (entry.isDirectory) continue
                    // Wajib dibaca sampai habis: verifikasi digest terjadi saat akhir aliran.
                    jar.getInputStream(entry).use { stream -> while (stream.read(buffer) >= 0) { /* baca */ } }
                    if (entry.name.startsWith("META-INF/")) continue
                    checked++
                    // getCertificates() tersedia di JDK maupun Android (getCodeSigners() tidak dijamin di Android).
                    val chain = entry.certificates?.filterIsInstance<java.security.cert.X509Certificate>().orEmpty()
                    if (chain.isEmpty()) {
                        unsigned++
                    } else {
                        for (cert in leafCertificates(chain)) signers.add(Keystores.fingerprint(cert, "SHA-256"))
                    }
                }
            }
            val errors = ArrayList<String>()
            if (checked == 0) errors.add("Tidak ada isi untuk diperiksa")
            if (unsigned > 0) errors.add("$unsigned entri tidak bertanda tangan")
            if (signers.isEmpty()) errors.add("Tidak ada tanda tangan")
            SignatureReport(
                verified = errors.isEmpty(),
                v1 = errors.isEmpty(),
                v2 = false,
                v3 = false,
                signerSha256 = signers.toList(),
                errors = errors,
                warnings = emptyList(),
            )
        } catch (e: SecurityException) {
            SignatureReport(false, false, false, false, emptyList(), listOf("Isi berkas tidak cocok dengan tanda tangan"), emptyList())
        } catch (e: Exception) {
            SignatureReport(false, false, false, false, emptyList(), listOf("Berkas tidak dapat diperiksa: ${e.javaClass.simpleName}"), emptyList())
        }
    }

    /** Sertifikat ujung (bukan penerbit bagi sertifikat lain di daftar): penanda tangan sebenarnya. */
    private fun leafCertificates(chain: List<java.security.cert.X509Certificate>): List<java.security.cert.X509Certificate> {
        val leaves = chain.filter { candidate ->
            chain.none { other -> other !== candidate && other.issuerX500Principal == candidate.subjectX500Principal && other.subjectX500Principal != candidate.subjectX500Principal }
        }
        return leaves.ifEmpty { chain.take(1) }
    }

    private fun isSignatureRelated(name: String): Boolean {
        val upper = name.uppercase()
        if (upper == "META-INF/MANIFEST.MF") return true
        if (!upper.startsWith("META-INF/")) return false
        val base = upper.removePrefix("META-INF/")
        if (base.contains('/')) return false
        return base.endsWith(".SF") || base.endsWith(".RSA") || base.endsWith(".DSA") || base.endsWith(".EC") || base.startsWith("SIG-")
    }

    private fun digestOf(zip: ZipFile, entry: ZipEntry): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        zip.getInputStream(entry).use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest()
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun toBytes(manifest: Manifest): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        manifest.write(out)
        return out.toByteArray()
    }

    /** Memecah manifest hasil tulis menjadi bagian per entri (termasuk baris kosong penutup), kunci = nama entri. */
    private fun splitSections(manifest: ByteArray): Map<String, ByteArray> {
        val text = String(manifest, Charsets.ISO_8859_1)
        val separator = "\r\n\r\n"
        val result = LinkedHashMap<String, ByteArray>()
        var start = text.indexOf(separator) + separator.length // lewati bagian utama
        while (start in 0 until text.length) {
            val end = text.indexOf(separator, start)
            if (end < 0) break
            val section = text.substring(start, end + separator.length)
            // Nama bisa dilipat ke banyak baris (lanjutan diawali spasi): gabungkan sebelum membaca.
            val unfolded = section.replace("\r\n ", "")
            val firstLine = unfolded.substringBefore("\r\n")
            if (firstLine.startsWith("Name: ")) {
                val name = String(firstLine.removePrefix("Name: ").toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
                result[name] = section.toByteArray(Charsets.ISO_8859_1)
            }
            start = end + separator.length
        }
        return result
    }

    private fun pkcs7(material: SigningMaterial, signature: ByteArray, digestEncryptionAlgorithm: ByteArray): ByteArray {
        val sha256Id = Der.sequence(Der.oid(OID_SHA256), Der.nullValue())
        val signerCert = material.signerCertificate
        val signerInfo = Der.sequence(
            Der.integer(1),
            Der.sequence(signerCert.issuerX500Principal.encoded, Der.integer(signerCert.serialNumber)),
            sha256Id,
            digestEncryptionAlgorithm,
            Der.octetString(signature),
        )
        val certificates = Der.implicitConstructed(0, Der.concat(*material.certificates.map { it.encoded }.toTypedArray()))
        val signedData = Der.sequence(
            Der.integer(1),
            Der.set(sha256Id),
            Der.sequence(Der.oid(OID_DATA)),
            certificates,
            Der.set(signerInfo),
        )
        return Der.sequence(Der.oid(OID_SIGNED_DATA), Der.explicit(0, signedData))
    }

    private fun putBytes(out: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name)
        entry.method = ZipEntry.DEFLATED
        out.putNextEntry(entry)
        out.write(bytes)
        out.closeEntry()
    }

    private fun copyEntry(zip: ZipFile, source: ZipEntry, out: ZipOutputStream) {
        val entry = ZipEntry(source.name)
        if (source.method == ZipEntry.STORED) {
            entry.method = ZipEntry.STORED
            entry.size = source.size
            entry.compressedSize = source.size
            entry.crc = if (source.crc >= 0) source.crc else crcOf(zip, source)
        } else {
            entry.method = ZipEntry.DEFLATED
        }
        if (source.time != -1L) entry.time = source.time
        out.putNextEntry(entry)
        zip.getInputStream(source).use { copy(it, out) }
        out.closeEntry()
    }

    private fun crcOf(zip: ZipFile, entry: ZipEntry): Long {
        val crc = CRC32()
        zip.getInputStream(entry).use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                crc.update(buffer, 0, n)
            }
        }
        return crc.value
    }

    private fun copy(input: java.io.InputStream, out: OutputStream) {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
    }
}
