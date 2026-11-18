package com.senzaproject.createapp.core.project

import com.senzaproject.createapp.domain.project.Project
import com.senzaproject.createapp.domain.project.ProjectTemplate
import com.senzaproject.createapp.domain.project.slugify
import com.senzaproject.createapp.domain.result.AppResult
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Mendaftarkan hasil `git clone` sebagai proyek Create App. Klon (panjang, lewat jaringan) berjalan di folder
 * sementara di luar kunci penyimpanan; hanya pemindahan ke nama akhir dan penulisan metadata yang dikunci,
 * jadi daftar proyek tidak pernah memuat klon setengah jadi.
 */
class ClonedProjectRegistrar(
    private val storage: ProjectStorage,
    private val dispatcher: CoroutineDispatcher,
) {
    private val executor = StorageExecutor(storage, dispatcher)

    /** Folder sementara untuk target klon (belum ada; JGit membuatnya). Memastikan ruang kosong memadai. */
    suspend fun newCloneTarget(): AppResult<File> = executor.unlocked {
        storage.ensureRoot()
        storage.requireFreeSpace(MIN_CLONE_FREE_BYTES)
        storage.newStagingDir()
    }

    /** Memindahkan hasil klon di [staging] menjadi proyek bernama [suggestedName] (dibuat unik). Staging dibersihkan bila gagal. */
    suspend fun register(staging: File, suggestedName: String): AppResult<Project> = executor.locked {
        try {
            if (!File(staging, ".git").exists()) throw IOException("Hasil klon tidak valid")
            val displayName = storage.uniqueDisplayName(sanitizeProjectName(suggestedName, FALLBACK_NAME))
            val finalDir = File(storage.root, storage.uniqueId(slugify(displayName)))
            storage.writeMeta(
                staging,
                ProjectMeta(
                    name = displayName,
                    packageName = detectPackageName(staging),
                    favorite = false,
                    template = ProjectTemplate.EMPTY,
                ),
            )
            try {
                java.nio.file.Files.move(staging.toPath(), finalDir.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(staging.toPath(), finalDir.toPath())
            }
            storage.notifyChanged()
            storage.readProject(finalDir)
        } catch (e: Throwable) {
            staging.deleteRecursively()
            throw e
        }
    }

    /** Menghapus folder sementara (mis. klon dibatalkan atau gagal). Aman dipanggil berulang. */
    suspend fun discard(staging: File) {
        withContext(dispatcher) { staging.deleteRecursively() }
    }

    private companion object {
        const val MIN_CLONE_FREE_BYTES = 64L * 1024 * 1024
        const val FALLBACK_NAME = "Repository GitHub"
    }
}
