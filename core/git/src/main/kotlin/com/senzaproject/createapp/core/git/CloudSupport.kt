package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.domain.builder.ArtifactKind
import com.senzaproject.createapp.domain.builder.ArtifactRules
import com.senzaproject.createapp.domain.builder.ArtifactValidation
import com.senzaproject.createapp.domain.builder.ArtifactValidator
import com.senzaproject.createapp.domain.builder.HelperProtocol
import java.io.File
import java.io.IOException
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** Mengekstrak hasil build dari zip artefak GitHub dan membaca log, dengan batas ukuran/jumlah dan tanpa zip-slip. */
object ArtifactZip {
    private const val MAX_ENTRIES = 500
    private val ANSI = Regex("\u001B\\[[0-9;?]*[A-Za-z]")
    private val TIMESTAMP = Regex("^\\d{4}-\\d{2}-\\d{2}T[0-9:.]+Z ")

    /**
     * Mengekstrak hanya APK/AAB ke [destDir] (nama dasar saja, jadi path di dalam zip tidak pernah dipakai), memeriksa struktur tiap
     * berkas, dan membuang yang rusak. Gagal bila tidak ada satu pun berkas valid atau batas terlampaui.
     */
    fun extractBinaries(zip: File, destDir: File, maxTotalBytes: Long): GitResult<List<File>> {
        return try {
            ZipFile(zip).use { zf ->
                val entries = zf.entries().toList()
                if (entries.size > MAX_ENTRIES) return GitResult.Fail(GitFailure.INVALID_PARAMS, "Arsip berisi terlalu banyak berkas")
                destDir.mkdirs()
                val written = ArrayList<File>()
                var total = 0L
                for (entry in entries) {
                    if (entry.isDirectory) continue
                    val base = entry.name.replace('\\', '/').substringAfterLast('/')
                    val kind = ArtifactRules.kindOf(base) ?: continue
                    if (!HelperProtocol.isSafeFileName(base)) continue
                    val target = uniqueFile(destDir, base)
                    zf.getInputStream(entry).use { input ->
                        target.outputStream().use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                total += n
                                if (total > maxTotalBytes) {
                                    target.delete()
                                    written.forEach { it.delete() }
                                    return GitResult.Fail(GitFailure.INVALID_PARAMS, "Hasil build melebihi batas ukuran")
                                }
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                    val valid = target.inputStream().use { ArtifactValidator.validate(kind, it) } == ArtifactValidation.VALID
                    if (valid) written.add(target) else target.delete()
                }
                if (written.isEmpty()) GitResult.Fail(GitFailure.NOT_FOUND, "Tidak ada APK/AAB valid di artefak") else GitResult.Ok(written)
            }
        } catch (e: ZipException) {
            GitResult.Fail(GitFailure.UNEXPECTED, "Arsip artefak rusak")
        } catch (e: IOException) {
            GitResult.Fail(GitFailure.UNEXPECTED, "Gagal membaca arsip artefak")
        }
    }

    /** Baris terakhir log job dari zip log GitHub (tanpa awalan waktu dan kode warna). Kosong bila tidak ada. */
    fun logTail(zip: File, maxLines: Int = 80, maxReadBytes: Long = 20L * 1024 * 1024): List<String> {
        return try {
            ZipFile(zip).use { zf ->
                // Log gabungan satu job berada di tingkat atas (`<n>_<nama job>.txt`); log per langkah ada di dalam folder.
                val top = zf.entries().toList().filter { !it.isDirectory && !it.name.contains('/') && it.name.endsWith(".txt") }
                val entry = top.maxByOrNull { it.size } ?: return emptyList()
                val ring = ArrayDeque<String>()
                var read = 0L
                zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).useLines { lines ->
                    for (raw in lines) {
                        read += raw.length + 1
                        if (read > maxReadBytes) break
                        val line = TIMESTAMP.replaceFirst(ANSI.replace(raw, ""), "")
                        ring.addLast(line)
                        if (ring.size > maxLines) ring.removeFirst()
                    }
                }
                ring.toList()
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.')
        var i = 2
        while (candidate.exists()) {
            candidate = File(dir, "$stem-$i.$ext")
            i++
        }
        return candidate
    }
}

/** Workflow GitHub Actions yang dipasang ke proyek: build Gradle atas permintaan (workflow_dispatch) dan unggah APK/AAB. */
object CloudWorkflow {
    const val FILE_NAME = "createapp-build.yml"
    const val PATH = ".github/workflows/$FILE_NAME"
    val TASKS = listOf("assembleDebug", "assembleRelease", "bundleRelease")

    fun yaml(javaVersion: Int = 17, gradleVersion: String = "8.13"): String = """
        # Dibuat oleh Create App. Dijalankan dari aplikasi (workflow_dispatch); tidak memakai secret apa pun.
        # Hasil release di sini BELUM ditandatangani; tandatangani di Create App (Keystore Manager) atau lewat secret terpisah.
        name: Create App Build

        on:
          workflow_dispatch:
            inputs:
              task:
                description: Tugas Gradle
                required: true
                default: assembleDebug
                type: choice
                options:
                  - assembleDebug
                  - assembleRelease
                  - bundleRelease

        permissions:
          contents: read

        jobs:
          build:
            runs-on: ubuntu-latest
            timeout-minutes: 45
            steps:
              - uses: actions/checkout@v4

              - uses: actions/setup-java@v4
                with:
                  distribution: temurin
                  java-version: "$javaVersion"

              - uses: gradle/actions/setup-gradle@v4
                with:
                  gradle-version: "$gradleVersion"

              - name: Siapkan Gradle Wrapper bila belum ada
                run: |
                  if [ ! -f gradlew ]; then gradle wrapper --gradle-version $gradleVersion; fi
                  chmod +x gradlew

              - name: Build
                env:
                  GRADLE_TASK: $\{{ inputs.task }}
                run: ./gradlew --no-daemon --console=plain "${'$'}GRADLE_TASK"

              - name: Unggah APK
                if: $\{{ inputs.task != 'bundleRelease' }}
                uses: actions/upload-artifact@v4
                with:
                  name: apk
                  path: "**/build/outputs/apk/**/*.apk"
                  if-no-files-found: error

              - name: Unggah AAB
                if: $\{{ inputs.task == 'bundleRelease' }}
                uses: actions/upload-artifact@v4
                with:
                  name: aab
                  path: "**/build/outputs/bundle/**/*.aab"
                  if-no-files-found: error
    """.trimIndent().replace("$\\{{", "\${{") + "\n"

    enum class Install { CREATED, ALREADY_PRESENT, DIFFERENT_EXISTS }

    /** Menulis workflow ke [projectDir]; tidak pernah menimpa berkas yang sudah ada. */
    fun install(projectDir: File): Install {
        val file = File(projectDir, PATH)
        val text = yaml()
        if (file.exists()) return if (file.readText() == text) Install.ALREADY_PRESENT else Install.DIFFERENT_EXISTS
        file.parentFile.mkdirs()
        file.writeText(text)
        return Install.CREATED
    }

    fun isInstalled(projectDir: File): Boolean = File(projectDir, PATH).isFile
}
