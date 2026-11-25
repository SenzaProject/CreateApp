package com.senzaproject.createapp.core.git

import java.io.File

data class WorkflowRun(
    val id: Long,
    val status: String,
    val conclusion: String?,
    val htmlUrl: String,
    val headBranch: String?,
    val event: String,
    val createdAtMillis: Long,
    val runNumber: Int,
) {
    val isCompleted: Boolean get() = status == "completed"
}

data class StepInfo(val number: Int, val name: String, val status: String, val conclusion: String?)

data class JobInfo(val id: Long, val name: String, val status: String, val conclusion: String?, val steps: List<StepInfo>)

data class ArtifactInfo(val id: Long, val name: String, val sizeBytes: Long, val expired: Boolean)

/** Sasaran build cloud: repository, berkas workflow, dan cabang (ref) yang dibangun. */
data class CloudTarget(val owner: String, val repo: String, val workflowFile: String, val ref: String)

enum class CloudPhase { DISPATCHING, WAITING_FOR_RUN, QUEUED, RUNNING, DOWNLOADING, EXTRACTING, DONE }

/** Kemajuan yang dilaporkan ke UI. Semua teks berasal dari respons GitHub yang sebenarnya, bukan perkiraan. */
data class CloudProgress(
    val phase: CloudPhase,
    val run: WorkflowRun? = null,
    val jobs: List<JobInfo> = emptyList(),
    val downloadedBytes: Long = 0L,
    val elapsedMillis: Long = 0L,
)

data class CloudResult(
    val run: WorkflowRun,
    /** `success`, `failure`, `cancelled`, `timed_out`, dll. dari GitHub. */
    val conclusion: String,
    /** APK/AAB hasil build yang sudah diekstrak dan diperiksa; kosong bila build gagal. */
    val files: List<File>,
    /** Potongan akhir log langkah yang gagal (maks. ~80 baris); kosong bila tidak tersedia. */
    val logTail: List<String>,
    val jobs: List<JobInfo>,
)
