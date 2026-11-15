package com.senzaproject.createapp.apk

import android.content.Context
import com.senzaproject.createapp.core.signing.ApkSigning
import com.senzaproject.createapp.core.signing.FileKeystoreVault
import com.senzaproject.createapp.core.signing.JarSigning
import com.senzaproject.createapp.core.signing.SignatureReport
import com.senzaproject.createapp.core.signing.SignedNames
import com.senzaproject.createapp.core.signing.SigningFailure
import com.senzaproject.createapp.core.signing.SigningResult
import com.senzaproject.createapp.domain.builder.ArtifactEntry
import com.senzaproject.createapp.domain.builder.ArtifactKind
import com.senzaproject.createapp.domain.builder.ArtifactStore
import com.senzaproject.createapp.domain.result.AppError
import com.senzaproject.createapp.domain.result.AppResult
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

sealed interface SignOutcome {
    /** [name] adalah nama berkas hasil di `out/<id proyek>/`. */
    data class Signed(val name: String, val report: SignatureReport) : SignOutcome

    data class SigningError(val failure: SigningFailure) : SignOutcome

    data class StorageError(val error: AppError) : SignOutcome
}

sealed interface VerifyOutcome {
    data class Checked(val report: SignatureReport) : VerifyOutcome

    data class StorageError(val error: AppError) : VerifyOutcome
}

/**
 * Alur tanda tangan: salin berkas ke cache -> buka keystore -> tandatangani ke berkas sementara -> verifikasi ->
 * tulis ke `out/<id proyek>/` -> hapus sementara. Password hanya hidup di memori selama proses dan dihapus sesudahnya.
 */
class ApkSignCoordinator(
    context: Context,
    private val stager: ApkStager,
    private val vault: FileKeystoreVault,
    private val store: ArtifactStore,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private val appContext: Context = context.applicationContext
    private val outDir = File(appContext.cacheDir, DIR_NAME)

    suspend fun sign(
        treeUri: String,
        entry: ArtifactEntry,
        keystoreId: String,
        password: CharArray?,
        onProgress: (Long) -> Unit,
    ): SignOutcome {
        val outName = SignedNames.outputName(entry.name)
            ?: return SignOutcome.SigningError(SigningFailure.INVALID_PARAMS)

        val staged = when (val result = stager.stage(treeUri, entry, onProgress)) {
            is AppResult.Failure -> return SignOutcome.StorageError(result.error)
            is AppResult.Success -> result.value
        }

        return try {
            withContext(ioDispatcher) {
                val material = when (val loaded = vault.load(keystoreId, password)) {
                    is SigningResult.Fail -> return@withContext SignOutcome.SigningError(loaded.reason)
                    is SigningResult.Ok -> loaded.value
                }
                outDir.listFiles()?.forEach { it.deleteRecursively() }
                if (!outDir.isDirectory && !outDir.mkdirs()) {
                    return@withContext SignOutcome.StorageError(AppError.Storage("Gagal membuat folder sementara"))
                }
                val signed = File(outDir, outName)
                val signedResult = when (entry.kind) {
                    ArtifactKind.APK -> ApkSigning.sign(staged.file, signed, material)
                    ArtifactKind.AAB -> JarSigning.sign(staged.file, signed, material)
                }
                val report = when (signedResult) {
                    is SigningResult.Fail -> return@withContext SignOutcome.SigningError(signedResult.reason)
                    is SigningResult.Ok -> signedResult.value
                }
                when (val written = store.write(treeUri, entry.projectId, outName, signed)) {
                    is AppResult.Failure -> SignOutcome.StorageError(written.error)
                    is AppResult.Success -> SignOutcome.Signed(outName, report)
                }
            }
        } finally {
            password?.fill('\u0000')
            withContext(ioDispatcher) { outDir.listFiles()?.forEach { it.deleteRecursively() } }
        }
    }

    suspend fun verify(treeUri: String, entry: ArtifactEntry, onProgress: (Long) -> Unit): VerifyOutcome {
        val staged = when (val result = stager.stage(treeUri, entry, onProgress)) {
            is AppResult.Failure -> return VerifyOutcome.StorageError(result.error)
            is AppResult.Success -> result.value
        }
        return withContext(ioDispatcher) {
            VerifyOutcome.Checked(
                when (entry.kind) {
                    ArtifactKind.APK -> ApkSigning.verify(staged.file)
                    ArtifactKind.AAB -> JarSigning.verify(staged.file)
                },
            )
        }
    }

    companion object {
        const val DIR_NAME = "apk-signed"
    }
}
