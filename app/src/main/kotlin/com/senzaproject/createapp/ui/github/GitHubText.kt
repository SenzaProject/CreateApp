package com.senzaproject.createapp.ui.github

import com.senzaproject.createapp.R
import com.senzaproject.createapp.core.git.ChangeKind
import com.senzaproject.createapp.core.git.GitFailure

fun GitFailure.textRes(): Int = when (this) {
    GitFailure.INVALID_URL -> R.string.gh_err_invalid_url
    GitFailure.INVALID_NAME -> R.string.gh_err_invalid_name
    GitFailure.INVALID_PARAMS -> R.string.gh_err_invalid_params
    GitFailure.NOT_A_REPO -> R.string.gh_err_not_a_repo
    GitFailure.ALREADY_EXISTS -> R.string.gh_err_already_exists
    GitFailure.NOT_FOUND -> R.string.gh_err_not_found
    GitFailure.NO_COMMITS -> R.string.gh_err_no_commits
    GitFailure.NO_IDENTITY -> R.string.gh_err_no_identity
    GitFailure.EMPTY_MESSAGE -> R.string.gh_err_empty_message
    GitFailure.NOTHING_TO_COMMIT -> R.string.gh_err_nothing_to_commit
    GitFailure.SECRETS_DETECTED -> R.string.gh_err_secrets_detected
    GitFailure.CONFLICTS_UNRESOLVED -> R.string.gh_err_conflicts_unresolved
    GitFailure.MARKERS_REMAIN -> R.string.gh_err_markers_remain
    GitFailure.UNFINISHED_MERGE -> R.string.gh_err_unfinished_merge
    GitFailure.NOT_MERGING -> R.string.gh_err_not_merging
    GitFailure.DIRTY_WORKTREE -> R.string.gh_err_dirty_worktree
    GitFailure.NO_UPSTREAM -> R.string.gh_err_no_upstream
    GitFailure.NO_REMOTE -> R.string.gh_err_no_remote
    GitFailure.NON_FAST_FORWARD -> R.string.gh_err_non_fast_forward
    GitFailure.UNMERGED -> R.string.gh_err_unmerged
    GitFailure.CURRENT_BRANCH -> R.string.gh_err_current_branch
    GitFailure.AUTH_REQUIRED -> R.string.gh_err_auth_required
    GitFailure.AUTH_FAILED -> R.string.gh_err_auth_failed
    GitFailure.FORBIDDEN -> R.string.gh_err_forbidden
    GitFailure.RATE_LIMITED -> R.string.gh_err_rate_limited
    GitFailure.REPO_NOT_FOUND -> R.string.gh_err_repo_not_found
    GitFailure.NETWORK -> R.string.gh_err_network
    GitFailure.CANCELLED -> R.string.gh_err_cancelled
    GitFailure.UNEXPECTED -> R.string.gh_err_unexpected
}

fun GitMessage.textRes(): Int = when (this) {
    GitMessage.TOKEN_SAVED -> R.string.gh_msg_token_saved
    GitMessage.TOKEN_REMOVED -> R.string.gh_msg_token_removed
    GitMessage.IDENTITY_SAVED -> R.string.gh_msg_identity_saved
    GitMessage.CLONED -> R.string.gh_msg_cloned
    GitMessage.INITIALIZED -> R.string.gh_msg_initialized
    GitMessage.REMOTE_SET -> R.string.gh_msg_remote_set
    GitMessage.COMMITTED -> R.string.gh_msg_committed
    GitMessage.PULL_UP_TO_DATE -> R.string.gh_msg_pull_up_to_date
    GitMessage.PULL_FAST_FORWARD -> R.string.gh_msg_pull_ff
    GitMessage.PULL_MERGED -> R.string.gh_msg_pull_merged
    GitMessage.PUSHED -> R.string.gh_msg_pushed
    GitMessage.PUSH_UP_TO_DATE -> R.string.gh_msg_push_up_to_date
    GitMessage.SYNCED -> R.string.gh_msg_synced
    GitMessage.MERGED -> R.string.gh_msg_merged
    GitMessage.MERGE_UP_TO_DATE -> R.string.gh_msg_merge_up_to_date
    GitMessage.BRANCH_CREATED -> R.string.gh_msg_branch_created
    GitMessage.SWITCHED -> R.string.gh_msg_switched
    GitMessage.BRANCH_DELETED -> R.string.gh_msg_branch_deleted
    GitMessage.RESOLVED -> R.string.gh_msg_resolved
    GitMessage.MERGE_ABORTED -> R.string.gh_msg_merge_aborted
    GitMessage.DISCARDED -> R.string.gh_msg_discarded
    GitMessage.GITIGNORE_UPDATED -> R.string.gh_msg_gitignore_updated
    GitMessage.GITIGNORE_UNCHANGED -> R.string.gh_msg_gitignore_unchanged
    GitMessage.NEED_IDENTITY -> R.string.gh_msg_need_identity
}

fun ChangeKind.labelRes(): Int = when (this) {
    ChangeKind.ADDED -> R.string.gh_kind_added
    ChangeKind.MODIFIED -> R.string.gh_kind_modified
    ChangeKind.DELETED -> R.string.gh_kind_deleted
    ChangeKind.UNTRACKED -> R.string.gh_kind_untracked
    ChangeKind.CONFLICT -> R.string.gh_kind_conflict
}
