package com.senzaproject.createapp.core.git

import java.io.File

/**
 * Menjalankan satu build di GitHub Actions dari awal sampai hasil terunduh:
 * picu workflow -> tunggu run muncul -> pantau status/job nyata -> unduh artefak (atau potongan log bila gagal).
 *
 * Semua status berasal dari respons GitHub; tidak ada kemajuan buatan. Bisa dibatalkan ([isCancelled]): run di GitHub ikut dibatalkan
 * (upaya terbaik). Galat jaringan sesaat diulang beberapa kali dengan jeda sebelum menyerah.
 */
class CloudBuildRunner(
    private val api: GitHubActionsApi,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val pollIntervalMillis: Long = 5_000L,
    private val findRunTimeoutMillis: Long = 3 * 60_000L,
    private val buildTimeoutMillis: Long = 60 * 60_000L,
    private val maxConsecutiveErrors: Int = 5,
    private val maxArtifactBytes: Long = 500L * 1024 * 1024,
) {

    fun run(
        token: CharArray,
        target: CloudTarget,
        task: String,
        workDir: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (CloudProgress) -> Unit = {},
    ): GitResult<CloudResult> {
        if (task !in CloudWorkflow.TASKS) return GitResult.Fail(GitFailure.INVALID_PARAMS, "Tugas build tidak dikenal")
        val start = clock()
        fun elapsed() = clock() - start
        fun report(phase: CloudPhase, run: WorkflowRun? = null, jobs: List<JobInfo> = emptyList(), bytes: Long = 0L) =
            onProgress(CloudProgress(phase, run, jobs, bytes, elapsed()))

        report(CloudPhase.DISPATCHING)
        val dispatchedAt = clock()
        when (val r = retrying(isCancelled) { api.dispatch(token, target, mapOf("task" to task)) }) {
            is GitResult.Fail -> return r
            is GitResult.Ok -> Unit
        }

        // 1) Menunggu run yang baru dibuat muncul. GitHub tidak mengembalikan id run saat dispatch, jadi dicari berdasarkan waktu.
        var run: WorkflowRun? = null
        while (run == null) {
            if (isCancelled()) return GitResult.Fail(GitFailure.CANCELLED, "Dibatalkan")
            if (elapsed() > findRunTimeoutMillis) return GitResult.Fail(GitFailure.NOT_FOUND, "Run workflow tidak muncul di GitHub (periksa bahwa workflow ada di cabang ${target.ref})")
            report(CloudPhase.WAITING_FOR_RUN)
            when (val r = retrying(isCancelled) { api.listRuns(token, target) }) {
                is GitResult.Fail -> return r
                is GitResult.Ok -> run = r.value
                    .filter { it.event == "workflow_dispatch" && it.createdAtMillis >= dispatchedAt - CLOCK_SKEW_MILLIS }
                    .minByOrNull { it.createdAtMillis }
            }
            if (run == null) sleep(pollIntervalMillis)
        }

        // 2) Memantau sampai selesai.
        var current: WorkflowRun = run
        var jobs: List<JobInfo> = emptyList()
        while (!current.isCompleted) {
            if (isCancelled()) {
                api.cancelRun(token, target, current.id)
                return GitResult.Fail(GitFailure.CANCELLED, "Dibatalkan")
            }
            if (elapsed() > buildTimeoutMillis) {
                api.cancelRun(token, target, current.id)
                return GitResult.Fail(GitFailure.NETWORK, "Build melebihi batas waktu ${buildTimeoutMillis / 60_000} menit dan dibatalkan")
            }
            report(if (current.status == "in_progress") CloudPhase.RUNNING else CloudPhase.QUEUED, current, jobs)
            sleep(pollIntervalMillis)
            when (val r = retrying(isCancelled) { api.getRun(token, target, current.id) }) {
                is GitResult.Fail -> return r
                is GitResult.Ok -> current = r.value
            }
            if (!current.isCompleted) {
                // Rincian job/langkah bersifat tambahan: kegagalan mengambilnya tidak boleh menggagalkan pemantauan.
                (api.listJobs(token, target, current.id) as? GitResult.Ok)?.let { jobs = it.value }
            }
        }
        (api.listJobs(token, target, current.id) as? GitResult.Ok)?.let { jobs = it.value }
        val conclusion = current.conclusion ?: "unknown"

        // 3a) Gagal/dibatalkan: ambil potongan log yang berguna.
        if (conclusion != "success") {
            report(CloudPhase.DOWNLOADING, current, jobs)
            val tail = fetchLogTail(token, target, current.id, workDir)
            report(CloudPhase.DONE, current, jobs)
            return GitResult.Ok(CloudResult(current, conclusion, emptyList(), tail, jobs))
        }

        // 3b) Sukses: unduh dan ekstrak artefak.
        val artifacts = when (val r = retrying(isCancelled) { api.listArtifacts(token, target, current.id) }) {
            is GitResult.Fail -> return r
            is GitResult.Ok -> r.value.filter { !it.expired }
        }
        if (artifacts.isEmpty()) return GitResult.Fail(GitFailure.NOT_FOUND, "Build sukses tetapi tidak ada artefak yang bisa diunduh")
        val results = File(workDir, "results-${current.id}")
        results.deleteRecursively()
        val files = ArrayList<File>()
        for (artifact in artifacts) {
            if (isCancelled()) return GitResult.Fail(GitFailure.CANCELLED, "Dibatalkan")
            val zip = File(workDir, "artifact-${artifact.id}.zip")
            report(CloudPhase.DOWNLOADING, current, jobs)
            when (val d = retrying(isCancelled) { api.downloadArtifact(token, target, artifact.id, zip, maxArtifactBytes) { report(CloudPhase.DOWNLOADING, current, jobs, it) } }) {
                is GitResult.Fail -> { zip.delete(); return d }
                is GitResult.Ok -> Unit
            }
            report(CloudPhase.EXTRACTING, current, jobs)
            val extracted = ArtifactZip.extractBinaries(zip, results, maxArtifactBytes)
            zip.delete()
            when (extracted) {
                is GitResult.Fail -> { results.deleteRecursively(); return extracted }
                is GitResult.Ok -> files.addAll(extracted.value)
            }
        }
        report(CloudPhase.DONE, current, jobs)
        return GitResult.Ok(CloudResult(current, conclusion, files, emptyList(), jobs))
    }

    private fun fetchLogTail(token: CharArray, target: CloudTarget, runId: Long, workDir: File): List<String> {
        val zip = File(workDir, "logs-$runId.zip")
        return try {
            when (api.downloadLogs(token, target, runId, zip, 50L * 1024 * 1024)) {
                is GitResult.Ok -> ArtifactZip.logTail(zip)
                is GitResult.Fail -> emptyList()
            }
        } finally {
            zip.delete()
        }
    }

    /** Mengulang panggilan yang gagal karena jaringan/gangguan GitHub; galat lain (auth, izin, parameter) langsung dikembalikan. */
    private fun <T> retrying(isCancelled: () -> Boolean, call: () -> GitResult<T>): GitResult<T> {
        var errors = 0
        while (true) {
            val r = call()
            if (r is GitResult.Ok) return r
            r as GitResult.Fail
            val transient = r.reason == GitFailure.NETWORK
            if (!transient) return r
            errors++
            if (errors >= maxConsecutiveErrors || isCancelled()) return r
            sleep(pollIntervalMillis * errors)
        }
    }

    private companion object {
        /** Selisih jam perangkat dengan GitHub yang ditoleransi saat mencocokkan run dengan dispatch. */
        const val CLOCK_SKEW_MILLIS = 60_000L
    }
}
