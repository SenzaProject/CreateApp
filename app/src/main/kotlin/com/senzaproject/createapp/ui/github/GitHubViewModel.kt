package com.senzaproject.createapp.ui.github

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.senzaproject.createapp.core.git.BranchInfo
import com.senzaproject.createapp.core.git.CommitInfo
import com.senzaproject.createapp.core.git.GitAccount
import com.senzaproject.createapp.core.git.GitAuth
import com.senzaproject.createapp.core.git.GitFailure
import com.senzaproject.createapp.core.git.GitHubApi
import com.senzaproject.createapp.core.git.GitHubUrls
import com.senzaproject.createapp.core.git.GitIdentity
import com.senzaproject.createapp.core.git.GitIgnoreTemplates
import com.senzaproject.createapp.core.git.GitOps
import com.senzaproject.createapp.core.git.GitResult
import com.senzaproject.createapp.core.git.GitTokenVault
import com.senzaproject.createapp.core.git.PullKind
import com.senzaproject.createapp.core.git.RemoteRepo
import com.senzaproject.createapp.core.git.RepoStatus
import com.senzaproject.createapp.core.project.ClonedProjectRegistrar
import com.senzaproject.createapp.domain.project.ObserveProjectsUseCase
import com.senzaproject.createapp.domain.project.Project
import com.senzaproject.createapp.domain.result.AppError
import com.senzaproject.createapp.domain.result.AppResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class GitTab { ACCOUNT, REPOS, PROJECT }

/** Pesan sukses singkat; teks ditentukan UI. [GitHubViewModel.messageArg] membawa satu argumen (jumlah, nama, dll.). */
enum class GitMessage {
    TOKEN_SAVED, TOKEN_REMOVED, IDENTITY_SAVED, CLONED, INITIALIZED, REMOTE_SET, COMMITTED,
    PULL_UP_TO_DATE, PULL_FAST_FORWARD, PULL_MERGED, PUSHED, PUSH_UP_TO_DATE, SYNCED,
    MERGED, MERGE_UP_TO_DATE, BRANCH_CREATED, SWITCHED, BRANCH_DELETED, RESOLVED, MERGE_ABORTED,
    DISCARDED, GITIGNORE_UPDATED, GITIGNORE_UNCHANGED, NEED_IDENTITY,
}

/** Kegagalan untuk ditampilkan: alasan terklasifikasi + berkas terkait (konflik/rahasia). Tidak pernah memuat token. */
class GitFailureView(val reason: GitFailure, val detail: String?, val paths: List<String>)

class CloneProgress(val repoName: String, val stage: String, val percent: Int)

/** Operasi berisiko yang menunggu konfirmasi pengguna. */
sealed interface GitConfirm {
    data class Push(val branch: String, val ahead: Int) : GitConfirm
    data class Discard(val paths: List<String>) : GitConfirm
    data object AbortMerge : GitConfirm
    data class Merge(val branch: String) : GitConfirm
    data class DeleteBranch(val name: String) : GitConfirm
    data class ForceDeleteBranch(val name: String) : GitConfirm
}

class GitHubViewModel(
    private val tokens: GitTokenVault,
    private val api: GitHubApi,
    private val ops: GitOps,
    private val registrar: ClonedProjectRegistrar,
    private val observeProjects: ObserveProjectsUseCase,
    private val projectDir: (String) -> File,
) : ViewModel() {

    var tab: GitTab by mutableStateOf(GitTab.ACCOUNT)
        private set

    // --- Akun ---
    var account: GitAccount? by mutableStateOf(null)
        private set
    var identity: GitIdentity? by mutableStateOf(null)
        private set
    var accountBusy: Boolean by mutableStateOf(false)
        private set

    // --- Repositori ---
    var repos: List<RemoteRepo>? by mutableStateOf(null)
        private set
    var reposLoading: Boolean by mutableStateOf(false)
        private set
    var cloneCandidate: RemoteRepo? by mutableStateOf(null)
        private set
    var cloneProgress: CloneProgress? by mutableStateOf(null)
        private set

    // --- Proyek ---
    var projects: List<Project> by mutableStateOf(emptyList())
        private set
    var selectedProjectId: String? by mutableStateOf(null)
        private set
    var status: RepoStatus? by mutableStateOf(null)
        private set
    /** True bila proyek terpilih belum berupa repository Git. */
    var notARepo: Boolean by mutableStateOf(false)
        private set
    var busy: Boolean by mutableStateOf(false)
        private set
    var log: List<CommitInfo>? by mutableStateOf(null)
        private set
    var branches: List<BranchInfo>? by mutableStateOf(null)
        private set
    var diff: Pair<String, String>? by mutableStateOf(null)
        private set
    var pendingConfirm: GitConfirm? by mutableStateOf(null)
        private set

    var showCommitDialog: Boolean by mutableStateOf(false)
        private set
    var showRemoteDialog: Boolean by mutableStateOf(false)
        private set

    /** Cabang yang gagal dihapus karena belum di-merge; bila terisi, dialog galat menawarkan hapus paksa. */
    var forceDeleteCandidate: String? by mutableStateOf(null)
        private set

    // --- Umpan balik ---
    var message: GitMessage? by mutableStateOf(null)
        private set
    var messageArg: String? by mutableStateOf(null)
        private set
    var failure: GitFailureView? by mutableStateOf(null)
        private set

    private var cloneJob: Job? = null

    fun selectTab(value: GitTab) {
        tab = value
        if (value == GitTab.PROJECT) refreshStatus()
    }

    /** Dipanggil tiap layar kembali tampil. */
    fun onResume() {
        account = tokens.account()
        identity = tokens.identity()
        viewModelScope.launch {
            projects = observeProjects().first().sortedBy { it.name.lowercase() }
            if (selectedProjectId != null && projects.none { it.id == selectedProjectId }) selectedProjectId = null
            if (selectedProjectId == null) selectedProjectId = projects.firstOrNull()?.id
            if (tab == GitTab.PROJECT) refreshStatus()
        }
    }

    // ---------------- Akun ----------------

    /** Memverifikasi token ke GitHub; hanya bila valid token disimpan. Array [token] dihapus setelah dipakai. */
    fun saveToken(token: CharArray) {
        if (accountBusy) return
        accountBusy = true
        viewModelScope.launch {
            try {
                if (!tokens.isPlausibleToken(token)) {
                    failure = GitFailureView(GitFailure.INVALID_PARAMS, null, emptyList())
                    return@launch
                }
                when (val user = withContext(Dispatchers.IO) { api.currentUser(token) }) {
                    is GitResult.Fail -> failure = user.toView()
                    is GitResult.Ok -> when (val saved = withContext(Dispatchers.IO) { tokens.save(token, user.value) }) {
                        is GitResult.Fail -> failure = saved.toView()
                        is GitResult.Ok -> {
                            account = tokens.account()
                            repos = null
                            notify(GitMessage.TOKEN_SAVED, user.value.login)
                        }
                    }
                }
            } finally {
                token.fill('\u0000')
                accountBusy = false
            }
        }
    }

    /** Menghapus token dari perangkat. Token di sisi GitHub tetap aktif sampai pengguna mencabutnya di pengaturan GitHub. */
    fun removeToken() {
        tokens.clear()
        account = null
        repos = null
        notify(GitMessage.TOKEN_REMOVED)
    }

    fun saveIdentity(name: String, email: String) {
        when (val r = tokens.saveIdentity(GitIdentity(name, email))) {
            is GitResult.Fail -> failure = r.toView()
            is GitResult.Ok -> {
                identity = tokens.identity()
                notify(GitMessage.IDENTITY_SAVED)
            }
        }
    }

    // ---------------- Repositori dan klon ----------------

    fun loadRepos() {
        if (reposLoading) return
        reposLoading = true
        viewModelScope.launch {
            try {
                val token = withContext(Dispatchers.IO) { tokens.load() }
                if (token == null) {
                    failure = GitFailureView(GitFailure.AUTH_REQUIRED, null, emptyList())
                    return@launch
                }
                try {
                    when (val r = withContext(Dispatchers.IO) { api.listRepos(token) }) {
                        is GitResult.Ok -> repos = r.value
                        is GitResult.Fail -> failure = r.toView()
                    }
                } finally {
                    token.fill('\u0000')
                }
            } finally {
                reposLoading = false
            }
        }
    }

    fun requestClone(repo: RemoteRepo) {
        if (cloneProgress == null) cloneCandidate = repo
    }

    fun cancelCloneRequest() {
        cloneCandidate = null
    }

    /** Mengklon [repo] ke folder sementara lalu mendaftarkannya sebagai proyek baru. */
    fun confirmClone(projectName: String) {
        val repo = cloneCandidate ?: return
        cloneCandidate = null
        if (cloneProgress != null) return
        cloneProgress = CloneProgress(repo.fullName, "", -1)
        cloneJob = viewModelScope.launch {
            val context = currentCoroutineContext()
            var staging: File? = null
            try {
                staging = when (val target = registrar.newCloneTarget()) {
                    is AppResult.Failure -> {
                        failure = GitFailureView(GitFailure.UNEXPECTED, "Penyimpanan tidak mencukupi atau tidak dapat dibuat", emptyList())
                        return@launch
                    }
                    is AppResult.Success -> target.value
                }
                val token = withContext(Dispatchers.IO) { tokens.load() }
                val auth = token?.let { GitAuth(it) }
                val result = try {
                    withContext(Dispatchers.IO) {
                        ops.clone(
                            url = repo.cloneUrl,
                            dir = staging,
                            auth = auth,
                            isCancelled = { !context.isActive },
                            onProgress = { stage, percent -> cloneProgress = CloneProgress(repo.fullName, stage, percent) },
                        )
                    }
                } finally {
                    auth?.wipe()
                }
                when (result) {
                    is GitResult.Fail -> {
                        registrar.discard(staging)
                        if (result.reason != GitFailure.CANCELLED) failure = result.toView()
                    }
                    is GitResult.Ok -> when (val registered = registrar.register(staging, projectName.ifBlank { repo.name })) {
                        is AppResult.Failure -> failure = GitFailureView(GitFailure.UNEXPECTED, "Gagal mendaftarkan proyek", emptyList())
                        is AppResult.Success -> {
                            selectedProjectId = registered.value.id
                            notify(GitMessage.CLONED, registered.value.name)
                            onResume()
                            tab = GitTab.PROJECT
                        }
                    }
                }
            } finally {
                // Pembatalan coroutine (mis. layar ditutup) tidak boleh meninggalkan klon setengah jadi.
                if (staging != null && staging.exists() && !File(staging, ".createapp").exists()) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { registrar.discard(staging) }
                }
                cloneProgress = null
            }
        }
    }

    fun cancelClone() {
        cloneJob?.cancel()
    }

    // ---------------- Proyek: status ----------------

    fun selectProject(id: String) {
        selectedProjectId = id
        status = null
        notARepo = false
        refreshStatus()
    }

    fun refreshStatus() {
        val id = selectedProjectId ?: return
        viewModelScope.launch {
            when (val r = withContext(Dispatchers.IO) { ops.status(projectDir(id)) }) {
                is GitResult.Ok -> {
                    status = r.value
                    notARepo = false
                }
                is GitResult.Fail -> {
                    status = null
                    notARepo = r.reason == GitFailure.NOT_A_REPO
                    if (!notARepo) failure = r.toView()
                }
            }
        }
    }

    // ---------------- Proyek: operasi ----------------

    private fun requireProject(): File? = selectedProjectId?.let(projectDir)

    /** Menjalankan satu operasi Git di latar belakang (satu per satu), lalu menyegarkan status. */
    private fun <T> run(
        block: (File, GitAuth?) -> GitResult<T>,
        onFail: (GitResult.Fail) -> Unit = {},
        onOk: (T) -> Unit,
    ) {
        val dir = requireProject() ?: return
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                val token = withContext(Dispatchers.IO) { tokens.load() }
                val auth = token?.let { GitAuth(it) }
                try {
                    when (val r = withContext(Dispatchers.IO) { block(dir, auth) }) {
                        is GitResult.Ok -> onOk(r.value)
                        is GitResult.Fail -> {
                            failure = r.toView()
                            onFail(r)
                        }
                    }
                } finally {
                    auth?.wipe()
                }
            } finally {
                busy = false
                refreshStatus()
            }
        }
    }

    fun initRepo() = run({ dir, _ -> ops.init(dir) }) { notify(GitMessage.INITIALIZED) }

    fun setRemote(url: String) {
        showRemoteDialog = false
        run({ dir, _ -> ops.setRemote(dir, url) }) { notify(GitMessage.REMOTE_SET, GitHubUrls.redact(it)) }
    }

    /** Menambahkan aturan rahasia/metadata ke .gitignore (tidak pernah menimpa isi yang ada). */
    fun ensureGitignore() = run({ dir, _ -> GitResult.Ok(GitIgnoreTemplates.ensure(dir, GitIgnoreTemplates.ANDROID_RULES)) }) { added ->
        notify(if (added > 0) GitMessage.GITIGNORE_UPDATED else GitMessage.GITIGNORE_UNCHANGED, added.toString())
    }

    fun openCommitDialog() {
        if (identity == null) {
            notify(GitMessage.NEED_IDENTITY)
            return
        }
        showCommitDialog = true
    }

    fun closeCommitDialog() {
        showCommitDialog = false
    }

    fun openRemoteDialog() {
        showRemoteDialog = true
    }

    fun closeRemoteDialog() {
        showRemoteDialog = false
    }

    fun commit(message: String, paths: List<String>? = null) {
        val who = identity
        showCommitDialog = false
        if (who == null) {
            notify(GitMessage.NEED_IDENTITY)
            return
        }
        run({ dir, _ -> ops.commit(dir, message, who, paths) }) { notify(GitMessage.COMMITTED, it.shortId) }
    }

    fun pull() = run({ dir, auth -> ops.pull(dir, auth) }) {
        notify(
            when (it) {
                PullKind.UP_TO_DATE -> GitMessage.PULL_UP_TO_DATE
                PullKind.FAST_FORWARD -> GitMessage.PULL_FAST_FORWARD
                PullKind.MERGED -> GitMessage.PULL_MERGED
            },
        )
    }

    /** Push dimulai dari konfirmasi: menampilkan cabang dan jumlah commit yang akan dikirim. */
    fun requestPush() {
        val s = status ?: return
        pendingConfirm = GitConfirm.Push(s.branch, s.ahead)
    }

    fun sync() = run({ dir, auth -> ops.sync(dir, auth) }) { notify(GitMessage.SYNCED, (it.pushed?.commitsPushed ?: 0).toString()) }

    private fun push() = run({ dir, auth -> ops.push(dir, auth) }) {
        notify(if (it.upToDate) GitMessage.PUSH_UP_TO_DATE else GitMessage.PUSHED, it.branch)
    }

    // ---------------- Cabang, merge, konflik ----------------

    fun openBranches() {
        val dir = requireProject() ?: return
        viewModelScope.launch {
            when (val r = withContext(Dispatchers.IO) { ops.branches(dir) }) {
                is GitResult.Ok -> branches = r.value
                is GitResult.Fail -> failure = r.toView()
            }
        }
    }

    fun closeBranches() {
        branches = null
    }

    fun createBranch(name: String, checkout: Boolean) = run({ dir, _ -> ops.createBranch(dir, name.trim(), checkout) }) {
        notify(GitMessage.BRANCH_CREATED, name.trim())
        branches = null
    }

    fun checkout(name: String) = run({ dir, _ -> ops.checkout(dir, name) }) {
        notify(GitMessage.SWITCHED, name)
        branches = null
    }

    fun requestMerge(branch: String) {
        pendingConfirm = GitConfirm.Merge(branch)
    }

    fun requestDeleteBranch(name: String) {
        pendingConfirm = GitConfirm.DeleteBranch(name)
    }

    fun resolveOurs(path: String) = run({ dir, _ -> ops.resolve(dir, path, GitOps.Side.OURS) }) { notify(GitMessage.RESOLVED, path) }

    fun resolveTheirs(path: String) = run({ dir, _ -> ops.resolve(dir, path, GitOps.Side.THEIRS) }) { notify(GitMessage.RESOLVED, path) }

    fun markResolved(path: String) = run({ dir, _ -> ops.markResolved(dir, path) }) { notify(GitMessage.RESOLVED, path) }

    fun requestAbortMerge() {
        pendingConfirm = GitConfirm.AbortMerge
    }

    /** Pesan merge bawaan untuk dialog commit saat menyelesaikan merge. */
    fun suggestedMergeMessage(): String? = requireProject()?.let { ops.mergeMessage(it) }

    fun requestDiscard(paths: List<String>) {
        if (paths.isNotEmpty()) pendingConfirm = GitConfirm.Discard(paths)
    }

    // ---------------- Konfirmasi ----------------

    fun cancelConfirm() {
        pendingConfirm = null
    }

    fun confirm() {
        val action = pendingConfirm ?: return
        pendingConfirm = null
        when (action) {
            is GitConfirm.Push -> push()
            is GitConfirm.Discard -> run({ dir, _ -> ops.discard(dir, action.paths) }) { notify(GitMessage.DISCARDED, it.toString()) }
            GitConfirm.AbortMerge -> run({ dir, _ -> ops.abortMerge(dir) }) { notify(GitMessage.MERGE_ABORTED) }
            is GitConfirm.Merge -> run({ dir, _ -> ops.merge(dir, action.branch) }) {
                notify(if (it == com.senzaproject.createapp.core.git.MergeKind.UP_TO_DATE) GitMessage.MERGE_UP_TO_DATE else GitMessage.MERGED, action.branch)
                branches = null
            }
            is GitConfirm.DeleteBranch -> run(
                { dir, _ -> ops.deleteBranch(dir, action.name, force = false) },
                onFail = { if (it.reason == GitFailure.UNMERGED) forceDeleteCandidate = action.name },
            ) {
                notify(GitMessage.BRANCH_DELETED, action.name)
                openBranches()
            }
            is GitConfirm.ForceDeleteBranch -> run({ dir, _ -> ops.deleteBranch(dir, action.name, force = true) }) {
                notify(GitMessage.BRANCH_DELETED, action.name)
                openBranches()
            }
        }
    }

    /** Cabang belum di-merge: tawarkan penghapusan paksa dengan konfirmasi kedua. */
    fun offerForceDelete() {
        val name = forceDeleteCandidate ?: return
        forceDeleteCandidate = null
        failure = null
        pendingConfirm = GitConfirm.ForceDeleteBranch(name)
    }

    // ---------------- Log dan diff ----------------

    fun openLog() {
        val dir = requireProject() ?: return
        viewModelScope.launch {
            when (val r = withContext(Dispatchers.IO) { ops.log(dir, 50) }) {
                is GitResult.Ok -> log = r.value
                is GitResult.Fail -> failure = r.toView()
            }
        }
    }

    fun closeLog() {
        log = null
    }

    fun openDiff(path: String) {
        val dir = requireProject() ?: return
        viewModelScope.launch {
            when (val r = withContext(Dispatchers.IO) { ops.diff(dir, path) }) {
                is GitResult.Ok -> diff = path to r.value
                is GitResult.Fail -> failure = r.toView()
            }
        }
    }

    fun closeDiff() {
        diff = null
    }

    // ---------------- Umpan balik ----------------

    fun consumeMessage() {
        message = null
        messageArg = null
    }

    fun dismissFailure() {
        failure = null
        forceDeleteCandidate = null
    }

    private fun notify(kind: GitMessage, arg: String? = null) {
        message = kind
        messageArg = arg
    }

    private fun GitResult.Fail.toView(): GitFailureView = GitFailureView(reason, detail, paths)

    override fun onCleared() {
        super.onCleared()
        cloneJob?.cancel()
    }
}
