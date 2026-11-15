package com.senzaproject.createapp.core.signing

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import com.android.apksig.apk.ApkFormatException
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.InvalidKeyException
import java.security.NoSuchAlgorithmException
import java.security.SignatureException

/**
 * Menandatangani dan memverifikasi APK dengan pustaka apksig (skema v1/v2/v3, sama dengan `apksigner`).
 *
 * Keluaran ditulis ke berkas sementara, diverifikasi ulang, dan baru dipindahkan ke tujuan bila terbukti
 * valid DAN ditandatangani oleh sertifikat yang dimaksud. Hasil setengah jadi tidak pernah tertinggal.
 */
object ApkSigning {

    private const val SIGNER_NAME = "CREATEAPP"

    fun sign(input: File, output: File, material: SigningMaterial): SigningResult<SignatureReport> {
        if (!input.isFile) return SigningResult.Fail(SigningFailure.NOT_FOUND, "APK masukan tidak ditemukan")
        if (input.canonicalFile == output.canonicalFile) {
            return SigningResult.Fail(SigningFailure.INVALID_PARAMS, "Berkas keluaran harus berbeda dari masukan")
        }
        val temp = File(output.parentFile, output.name + ".tmp")
        try {
            val config = ApkSigner.SignerConfig.Builder(SIGNER_NAME, material.privateKey, material.certificates).build()
            ApkSigner.Builder(listOf(config))
                .setInputApk(input)
                .setOutputApk(temp)
                .setCreatedBy("Create App")
                .build()
                .sign()

            val report = verify(temp)
            if (!report.verified) {
                return SigningResult.Fail(SigningFailure.VERIFY_FAILED, report.errors.firstOrNull() ?: "Verifikasi gagal")
            }
            val expected = Keystores.fingerprint(material.signerCertificate, "SHA-256")
            if (expected !in report.signerSha256) {
                return SigningResult.Fail(SigningFailure.VERIFY_FAILED, "Penanda tangan hasil tidak cocok dengan keystore")
            }
            moveInto(temp, output)
            return SigningResult.Ok(report)
        } catch (e: ApkFormatException) {
            return SigningResult.Fail(SigningFailure.INVALID_INPUT, "Berkas bukan APK yang valid")
        } catch (e: InvalidKeyException) {
            return SigningResult.Fail(SigningFailure.UNSUPPORTED_KEY, "Kunci tidak dapat dipakai menandatangani: ${e.message.orEmpty().take(200)}")
        } catch (e: NoSuchAlgorithmException) {
            return SigningResult.Fail(SigningFailure.UNSUPPORTED_KEY, "Algoritma tanda tangan tidak didukung")
        } catch (e: SignatureException) {
            return SigningResult.Fail(SigningFailure.VERIFY_FAILED, "Penandatanganan gagal")
        } catch (e: IOException) {
            return SigningResult.Fail(SigningFailure.IO, "Gagal membaca/menulis berkas")
        } catch (e: IllegalStateException) {
            return SigningResult.Fail(SigningFailure.INVALID_INPUT, "APK tidak dapat diproses")
        } finally {
            temp.delete()
        }
    }

    /** Memeriksa tanda tangan APK. Tidak pernah melempar: kegagalan membaca dilaporkan sebagai tidak terverifikasi. */
    fun verify(file: File): SignatureReport {
        return try {
            val result = ApkVerifier.Builder(file).build().verify()
            val errors = ArrayList<String>()
            val warnings = ArrayList<String>()
            result.errors.mapTo(errors) { it.toString() }
            result.warnings.mapTo(warnings) { it.toString() }
            for (signer in result.v1SchemeSigners) {
                signer.errors.mapTo(errors) { it.toString() }
                signer.warnings.mapTo(warnings) { it.toString() }
            }
            for (signer in result.v2SchemeSigners) {
                signer.errors.mapTo(errors) { it.toString() }
                signer.warnings.mapTo(warnings) { it.toString() }
            }
            for (signer in result.v3SchemeSigners) {
                signer.errors.mapTo(errors) { it.toString() }
                signer.warnings.mapTo(warnings) { it.toString() }
            }
            SignatureReport(
                verified = result.isVerified,
                v1 = result.isVerifiedUsingV1Scheme,
                v2 = result.isVerifiedUsingV2Scheme,
                v3 = result.isVerifiedUsingV3Scheme,
                signerSha256 = result.signerCertificates.map { Keystores.fingerprint(it, "SHA-256") },
                errors = errors.distinct(),
                warnings = warnings.distinct(),
            )
        } catch (e: Exception) {
            SignatureReport(false, false, false, false, emptyList(), listOf("Berkas tidak dapat diperiksa: ${e.javaClass.simpleName}"), emptyList())
        }
    }

    private fun moveInto(temp: File, output: File) {
        try {
            Files.move(temp.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
