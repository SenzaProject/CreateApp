package com.senzaproject.createapp.ui.github

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.senzaproject.createapp.core.git.CloudBuildRunner
import com.senzaproject.createapp.core.git.CloudPhase
import com.senzaproject.createapp.core.git.CloudProgress
import com.senzaproject.createapp.core.git.CloudResult
import com.senzaproject.createapp.core.git.CloudTarget
import com.senzaproject.createapp.core.git.CloudWorkflow
import com.senzaproject.createapp.core.git.GitFailure
import com.senzaproject.createapp.core.git.GitHubUrls
import com.senzaproject.createapp.core.git.GitOps
import com.senzaproject.createapp.core.git.GitResult
import com.senzaproject.createapp.core.git.GitTokenVault
import com.senzaproject.createapp.core.git.RepoStatus
import com.senzaproject.createapp.domain.builder.ArtifactStore
import com.senzaproject.createapp.domain.builder.BuildSettingsStore
import com.senzaproject.createapp.domain.result.AppResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class CloudMessage { WORKFLOW_CREATED, WORKFLOW_PRESENT, WORKFLOW_DIFFERENT, SAVED, NEED_FOLDER, NEED_TOKEN, CANCELLED }

/** Mengapa build cloud belum bisa dijalankan untuk proyek terpilih (null = siap). */
enum class CloudBlocker { NOT_A_REPO, NO_REMOTE, NOT_GITHUB, DETACHED, NO_TOKEN, NO_WORKFLOW }

/**
 * Build di GitHub Actions: memasang workflow ke proyek, memicunya, memantau status nyata, mengunduh APK/AAB, dan menyimpannya ke
 * `out/<id proyek>/` di folder bersama sehingga langsung tampil di APK Manager.
 */
class CloudBuildViewModel(
    private val tokens: GitTokenVault,
    private val runner: CloudBuildRunner,
    private val ops: GitOps,
    private val store: ArtifactStore,
    private val settings: BuildSettingsStore,
    private val projectDir: (String) -> File,
    private val workRoot: File,
) : ViewModel() {

    var projectId: String? by mutableStateOf(null)
        private set
    var target: CloudTarget? by mutableStateOf(null)
        private set
    var status: RepoStatus? by mutableStateOf(null)
        private set
    var blocker: CloudBlocker? by mutableStateOf(null)
        private set
    var task: String by mutableStateOf(CloudWorkflow.TASKS.first())
        private set

    var running: Boolean by mutableStateOf(false)
        private set
    var progress: CloudProgress? by mutableStateOf(null)
        private set
    var result: CloudResult? by mutableStateOf(null)
        private set
    var savedNames: List<String> by mutableStateOf(emptyList())
        private set
    var failure: GitFailure? by mutableStateOf(null)
        private set
    var failureDetail: String? by mutableStateOf(null)
        private set
    var message: CloudMessage? by mutableStateOf(null)
        private set

    private var job: Job? = null

    fun selectTask(value: String) {
        if (!running && value in CloudWorkflow.TASKS) task = value
    }

    /** Menghitung sasaran dan syarat untuk proyek [id]; dipanggil saat proyek/status berubah. */
    fun prepare(id: String?) {
        projectId = id
        if (id == null) {
            target = null
            blocker = CloudBlocker.NOT_A_REPO
            return
        }
        viewModelScope.launch {
            val dir = projectDir(id)
            val st = withContext(Dispatchers.IO) { ops.status(dir) }
            val hasToken = withContext(Dispatchers.IO) { tokens.account() != null }
            when (st) {
                is GitResult.Fail -> {
                    status = null
                    target = null
                    blocker = CloudBlocker.NOT_A_REPO
                }
                is GitResult.Ok -> {
                    status = st.value
                    val parsed = st.value.remoteUrl?.let { GitHubUrls.parse(it) }
                    target = null
                    blocker = when {
                        st.value.remoteUrl == null -> CloudBlocker.NO_REMOTE
                        parsed == null || parsed.owner == null || parsed.repo == null -> CloudBlocker.NOT_GITHUB
                        st.value.detached -> CloudBlocker.DETACHED
                        !hasToken -> CloudBlocker.NO_TOKEN
                        !CloudWorkflow.isInstalled(dir) -> CloudBlocker.NO_WORKFLOW
                        else -> null
                    }
                    if (parsed?.owner != null && parsed.repo != null && !st.value.detached) {
                        target = CloudTarget(parsed.owner!!, parsed.repo!!, CloudWorkflow.FILE_NAME, st.value.branch)
                    }
                }
            }
        }
    }

    /** True bila workflow/commit belum sampai di GitHub: build di cloud memakai kode di GitHub, bukan di ponsel. */
    val localChangesNotOnGitHub: Boolean
        get() = status?.let { it.ahead > 0 || it.changes.isNotEmpty() || it.upstream == null } ?: false

    fun installWorkflow() {
        val id = projectId ?: return
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { CloudWorkflow.install(projectDir(id)) }
            message = when (outcome) {
                CloudWorkflow.Install.CREATED -> CloudMessage.WORKFLOW_CREATED
                CloudWorkflow.Install.ALREADY_PRESENT -> CloudMessage.WORKFLOW_PRESENT
                CloudWorkflow.Install.DIFFERENT_EXISTS -> CloudMessage.WORKFLOW_DIFFERENT
            }
            prepare(id)
        }
    }

    fun start() {
        val id = projectId ?: return
        val t = target ?: return
        if (running) return
        if (settings.sharedTreeUri == null) {
            message = CloudMessage.NEED_FOLDER
            return
        }
        running = true
        result = null
        failure = null
        failureDetail = null
        savedNames = emptyList()
        progress = CloudProgress(CloudPhase.DISPATCHING)
        val chosenTask = task
        job = viewModelScope.launch {
            val ctx = currentCoroutineContext()
            val work = File(workRoot, "cloud-" + id.take(40))
            try {
                val token = withContext(Dispatchers.IO) { tokens.load() }
                if (token == null) {
                    message = CloudMessage.NEED_TOKEN
                    return@launch
                }
                try {
                    work.deleteRecursively()
                    work.mkdirs()
                    val r = withContext(Dispatchers.IO) {
                        runner.run(token, t, chosenTask, work, isCancelled = { !ctx.isActive }, onProgress = { progress = it })
                    }
                    when (r) {
                        is GitResult.Fail -> {
                            if (r.reason == GitFailure.CANCELLED) message = CloudMessage.CANCELLED else { failure = r.reason; failureDetail = r.detail }
                        }
                        is GitResult.Ok -> {
                            result = r.value
                            if (r.value.files.isNotEmpty()) saveToSharedFolder(id, r.value)
                        }
                    }
                } finally {
                    token.fill('\u0000')
                }
            } finally {
                // Berkas sementara (zip, hasil ekstrak) tidak boleh tertinggal, juga bila dibatalkan.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { work.deleteRecursively() }
                running = false
            }
        }
    }

    private suspend fun saveToSharedFolder(id: String, res: CloudResult) {
        val uri = settings.sharedTreeUri
        if (uri == null) {
            message = CloudMessage.NEED_FOLDER
            return
        }
        val names = ArrayList<String>()
        for (file in res.files) {
            when (val w = store.write(uri, id, file.name, file)) {
                is AppResult.Success -> names.add(file.name)
                is AppResult.Failure -> {
                    failure = GitFailure.UNEXPECTED
                    failureDetail = "Gagal menyimpan ${file.name} ke folder bersama"
                }
            }
        }
        savedNames = names
        if (names.isNotEmpty()) message = CloudMessage.SAVED
    }

    fun cancel() {
        job?.cancel()
    }

    fun consumeMessage() {
        message = null
    }

    fun dismissResult() {
        result = null
        failure = null
        failureDetail = null
        savedNames = emptyList()
        progress = null
    }

    override fun onCleared() {
        super.onCleared()
        job?.cancel()
    }
}
