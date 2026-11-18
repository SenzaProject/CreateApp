package com.senzaproject.createapp.core.git

/** Alasan kegagalan operasi Git/GitHub. Detail tidak pernah memuat token. */
enum class GitFailure {
    INVALID_URL,
    INVALID_NAME,
    INVALID_PARAMS,
    NOT_A_REPO,
    ALREADY_EXISTS,
    NOT_FOUND,
    NO_COMMITS,
    NO_IDENTITY,
    EMPTY_MESSAGE,
    NOTHING_TO_COMMIT,
    SECRETS_DETECTED,
    CONFLICTS_UNRESOLVED,
    MARKERS_REMAIN,
    UNFINISHED_MERGE,
    NOT_MERGING,
    DIRTY_WORKTREE,
    NO_UPSTREAM,
    NO_REMOTE,
    NON_FAST_FORWARD,
    UNMERGED,
    CURRENT_BRANCH,
    AUTH_REQUIRED,
    AUTH_FAILED,
    FORBIDDEN,
    RATE_LIMITED,
    REPO_NOT_FOUND,
    NETWORK,
    CANCELLED,
    UNEXPECTED,
}

sealed interface GitResult<out T> {
    data class Ok<T>(val value: T) : GitResult<T>

    /** [paths] berisi berkas yang relevan (konflik, rahasia, dll.); tidak pernah berisi isi berkas. */
    data class Fail(val reason: GitFailure, val detail: String? = null, val paths: List<String> = emptyList()) : GitResult<Nothing>
}

inline fun <T> GitResult<T>.getOrNull(): T? = (this as? GitResult.Ok<T>)?.value

/** Token akses. Tidak pernah dicetak: [toString] disamarkan. */
class GitAuth(private val token: CharArray) {
    fun token(): CharArray = token

    override fun toString(): String = "GitAuth(***)"

    /** Menghapus salinan token dari memori setelah selesai dipakai. */
    fun wipe() = token.fill('\u0000')
}

data class GitIdentity(val name: String, val email: String)

enum class ChangeKind { ADDED, MODIFIED, DELETED, UNTRACKED, CONFLICT }

data class FileChange(val path: String, val kind: ChangeKind, val staged: Boolean)

data class CommitInfo(
    val id: String,
    val shortId: String,
    val message: String,
    val authorName: String,
    val authorEmail: String,
    val timeMillis: Long,
    val parentCount: Int,
)

enum class RepoState { SAFE, MERGING, MERGING_RESOLVED, OTHER }

data class RepoStatus(
    /** Nama cabang, atau id singkat bila HEAD lepas. */
    val branch: String,
    val detached: Boolean,
    val hasCommits: Boolean,
    val head: CommitInfo?,
    val upstream: String?,
    val ahead: Int,
    val behind: Int,
    val changes: List<FileChange>,
    val conflicts: List<String>,
    val state: RepoState,
    val remoteUrl: String?,
    /** True bila URL remote yang tersimpan memuat kredensial (token tertanam): harus diperbaiki. */
    val remoteHasCredentials: Boolean,
) {
    val isClean: Boolean get() = changes.isEmpty() && conflicts.isEmpty()
}

data class BranchInfo(
    val name: String,
    val isCurrent: Boolean,
    val isRemote: Boolean,
    val shortId: String,
)

enum class PullKind { UP_TO_DATE, FAST_FORWARD, MERGED }

enum class MergeKind { UP_TO_DATE, FAST_FORWARD, MERGED }

data class PushOutcome(val branch: String, val commitsPushed: Int, val upToDate: Boolean)

/** Hasil sinkronisasi: pull lalu push. [pushed] null bila push tidak dijalankan. */
data class SyncOutcome(val pull: PullKind, val pushed: PushOutcome?)

/** Satu repository di akun GitHub. */
data class RemoteRepo(
    val fullName: String,
    val name: String,
    val owner: String,
    val isPrivate: Boolean,
    val defaultBranch: String,
    val cloneUrl: String,
    val description: String?,
    val updatedAt: String?,
)

data class GitHubUser(val login: String, val name: String?, val id: Long)
