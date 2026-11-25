package com.senzaproject.createapp.ui.github

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.senzaproject.createapp.R
import com.senzaproject.createapp.core.git.BranchInfo
import com.senzaproject.createapp.core.git.ChangeKind
import com.senzaproject.createapp.core.git.CommitInfo
import com.senzaproject.createapp.core.git.GitFailure
import com.senzaproject.createapp.core.git.RemoteRepo
import com.senzaproject.createapp.core.git.RepoState
import com.senzaproject.createapp.core.git.RepoStatus
import com.senzaproject.createapp.ui.components.AppTopBar
import com.senzaproject.createapp.ui.components.ContentContainer
import com.senzaproject.createapp.ui.components.KeyValueRow
import com.senzaproject.createapp.ui.components.SectionCard
import com.senzaproject.createapp.ui.components.StatusChip
import com.senzaproject.createapp.ui.theme.CodeTextStyle
import java.text.DateFormat
import java.util.Date

@Composable
fun GitHubScreen(
    viewModel: GitHubViewModel,
    cloudViewModel: CloudBuildViewModel,
    onOpenApkManager: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResume() }

    val message = viewModel.message
    LaunchedEffect(message) {
        if (message != null) {
            Toast.makeText(context, context.getString(message.textRes(), viewModel.messageArg.orEmpty()), Toast.LENGTH_LONG).show()
            viewModel.consumeMessage()
        }
    }

    val cloudMessage = cloudViewModel.message
    LaunchedEffect(cloudMessage) {
        if (cloudMessage != null) {
            Toast.makeText(context, context.getString(cloudMessage.textRes()), Toast.LENGTH_LONG).show()
            cloudViewModel.consumeMessage()
        }
    }
    // Sasaran build cloud mengikuti proyek terpilih dan keadaan repository (commit/push/perubahan).
    val cloudKey = listOf(viewModel.selectedProjectId, viewModel.status?.head?.id, viewModel.status?.ahead, viewModel.status?.changes?.size, viewModel.account?.login)
    LaunchedEffect(cloudKey) { cloudViewModel.prepare(viewModel.selectedProjectId) }

    Column(modifier = modifier.fillMaxSize()) {
        AppTopBar(title = stringResource(R.string.nav_github))
        ContentContainer {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TabChip(viewModel, GitTab.ACCOUNT, R.string.gh_tab_account)
                    TabChip(viewModel, GitTab.REPOS, R.string.gh_tab_repos)
                    TabChip(viewModel, GitTab.PROJECT, R.string.gh_tab_project)
                }
                when (viewModel.tab) {
                    GitTab.ACCOUNT -> AccountTab(viewModel)
                    GitTab.REPOS -> ReposTab(viewModel)
                    GitTab.PROJECT -> ProjectTab(viewModel, cloudViewModel, onOpenApkManager)
                }
            }
        }
    }

    GitHubDialogs(viewModel)
}

@Composable
private fun TabChip(viewModel: GitHubViewModel, tab: GitTab, labelRes: Int) {
    FilterChip(selected = viewModel.tab == tab, onClick = { viewModel.selectTab(tab) }, label = { Text(stringResource(labelRes)) })
}

private val ContentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)

// ======================= Akun =======================

@Composable
private fun AccountTab(viewModel: GitHubViewModel) {
    val account = viewModel.account
    var token by remember { mutableStateOf("") }
    val identity = viewModel.identity
    var name by remember(identity) { mutableStateOf(identity?.name.orEmpty()) }
    var email by remember(identity) { mutableStateOf(identity?.email.orEmpty()) }

    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionCard(title = stringResource(R.string.gh_acc_title)) {
                if (account != null) {
                    Text(stringResource(R.string.gh_acc_connected, account.login), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                    OutlinedButton(onClick = viewModel::removeToken) { Text(stringResource(R.string.gh_acc_remove)) }
                    Text(stringResource(R.string.gh_acc_remove_note), style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(stringResource(R.string.gh_acc_none), style = MaterialTheme.typography.bodyMedium)
                }
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.gh_acc_token_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Button(
                    onClick = {
                        viewModel.saveToken(token.trim().toCharArray())
                        token = ""
                    },
                    enabled = token.isNotBlank() && !viewModel.accountBusy,
                ) { Text(stringResource(R.string.gh_acc_save)) }
                if (viewModel.accountBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.gh_acc_security), style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            SectionCard(title = stringResource(R.string.gh_id_title)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.gh_id_name)) }, singleLine = true)
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.gh_id_email)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                )
                Text(stringResource(R.string.gh_id_hint), style = MaterialTheme.typography.bodySmall)
                Button(onClick = { viewModel.saveIdentity(name, email) }, enabled = name.isNotBlank() && email.isNotBlank()) {
                    Text(stringResource(R.string.gh_id_save))
                }
            }
        }
    }
}

// ======================= Repositori =======================

@Composable
private fun ReposTab(viewModel: GitHubViewModel) {
    val repos = viewModel.repos
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val progress = viewModel.cloneProgress
        if (progress != null) {
            item {
                SectionCard(title = stringResource(R.string.gh_clone_progress, progress.repoName)) {
                    Text(progress.stage, style = MaterialTheme.typography.bodySmall)
                    if (progress.percent >= 0) {
                        LinearProgressIndicator(progress = { progress.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    TextButton(onClick = viewModel::cancelClone) { Text(stringResource(R.string.gh_clone_cancel)) }
                }
            }
        }
        item {
            SectionCard(title = stringResource(R.string.gh_repos_title)) {
                if (viewModel.account == null) {
                    Text(stringResource(R.string.gh_repos_need_token), style = MaterialTheme.typography.bodyMedium)
                } else {
                    Button(onClick = viewModel::loadRepos, enabled = !viewModel.reposLoading) {
                        Text(stringResource(if (repos == null) R.string.gh_repos_load else R.string.gh_repos_refresh))
                    }
                    if (viewModel.reposLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    if (repos != null && repos.isEmpty()) Text(stringResource(R.string.gh_repos_empty), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (repos != null) {
            items(repos, key = { it.fullName }) { repo -> RepoCard(repo, enabled = viewModel.cloneProgress == null, onClone = { viewModel.requestClone(repo) }) }
        }
    }
}

@Composable
private fun RepoCard(repo: RemoteRepo, enabled: Boolean, onClone: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    SectionCard(title = repo.fullName) {
        StatusChip(
            text = stringResource(if (repo.isPrivate) R.string.gh_repo_private else R.string.gh_repo_public),
            containerColor = if (repo.isPrivate) scheme.tertiaryContainer else scheme.surfaceVariant,
            contentColor = if (repo.isPrivate) scheme.onTertiaryContainer else scheme.onSurfaceVariant,
        )
        repo.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        Text(stringResource(R.string.gh_repo_branch, repo.defaultBranch), style = MaterialTheme.typography.bodySmall)
        Button(onClick = onClone, enabled = enabled) { Text(stringResource(R.string.gh_repo_clone)) }
    }
}

// ======================= Proyek =======================

@Composable
private fun ProjectTab(viewModel: GitHubViewModel, cloudViewModel: CloudBuildViewModel, onOpenApkManager: () -> Unit) {
    val status = viewModel.status
    LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = ContentPadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ProjectPicker(viewModel) }
        if (viewModel.projects.isEmpty()) {
            item { Text(stringResource(R.string.gh_proj_none), style = MaterialTheme.typography.bodyMedium) }
        }
        if (viewModel.busy) item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
        if (viewModel.notARepo) {
            item {
                SectionCard(title = stringResource(R.string.gh_proj_not_repo_title)) {
                    Text(stringResource(R.string.gh_proj_not_repo_desc), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = viewModel::initRepo, enabled = !viewModel.busy) { Text(stringResource(R.string.gh_proj_init)) }
                }
            }
        }
        if (status != null) {
            item { StatusCard(status) }
            item { ActionsCard(viewModel, status) }
            if (status.state != RepoState.SAFE) item { ConflictCard(viewModel, status) }
            item { ChangesCard(viewModel, status) }
            item { CloudBuildSection(cloudViewModel, onOpenApkManager) }
        }
    }
}

@Composable
private fun ProjectPicker(viewModel: GitHubViewModel) {
    if (viewModel.projects.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    val selected = viewModel.projects.firstOrNull { it.id == viewModel.selectedProjectId }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.gh_proj_pick) + ": " + (selected?.name ?: "-"), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            viewModel.projects.forEach { project ->
                DropdownMenuItem(
                    text = { Text(project.name) },
                    onClick = {
                        open = false
                        viewModel.selectProject(project.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun StatusCard(status: RepoStatus) {
    val scheme = MaterialTheme.colorScheme
    SectionCard(title = stringResource(R.string.gh_status_title)) {
        KeyValueRow(
            label = stringResource(R.string.gh_status_branch),
            value = if (status.detached) stringResource(R.string.gh_status_detached) + " (" + status.branch + ")" else status.branch,
        )
        KeyValueRow(
            label = stringResource(R.string.gh_status_last),
            value = status.head?.let { it.shortId + " " + it.message } ?: stringResource(R.string.gh_status_no_commits),
        )
        KeyValueRow(label = stringResource(R.string.gh_status_upstream), value = status.upstream ?: stringResource(R.string.gh_status_no_upstream))
        if (status.upstream != null && (status.ahead > 0 || status.behind > 0)) {
            Text(stringResource(R.string.gh_status_sync, status.ahead, status.behind), style = MaterialTheme.typography.bodySmall)
        }
        KeyValueRow(label = stringResource(R.string.gh_status_remote), value = status.remoteUrl ?: stringResource(R.string.gh_status_no_remote))
        if (status.remoteHasCredentials) {
            Text(stringResource(R.string.gh_status_creds_warn), style = MaterialTheme.typography.bodySmall, color = scheme.error)
        }
        if (status.state != RepoState.SAFE) {
            Text(stringResource(R.string.gh_status_merging), style = MaterialTheme.typography.bodySmall, color = scheme.error)
        }
    }
}

@Composable
private fun ActionsCard(viewModel: GitHubViewModel, status: RepoStatus) {
    val enabled = !viewModel.busy
    SectionCard(title = stringResource(R.string.gh_tab_project)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { viewModel.openCommitDialog() }, enabled = enabled) { Text(stringResource(R.string.gh_act_commit)) }
            OutlinedButton(onClick = viewModel::pull, enabled = enabled && status.state == RepoState.SAFE) { Text(stringResource(R.string.gh_act_pull)) }
            OutlinedButton(onClick = viewModel::requestPush, enabled = enabled && status.hasCommits && status.state == RepoState.SAFE) {
                Text(stringResource(R.string.gh_act_push))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = viewModel::sync, enabled = enabled && status.hasCommits && status.state == RepoState.SAFE) {
                Text(stringResource(R.string.gh_act_sync))
            }
            OutlinedButton(onClick = viewModel::openBranches, enabled = enabled) { Text(stringResource(R.string.gh_act_branches)) }
            OutlinedButton(onClick = viewModel::openLog, enabled = enabled) { Text(stringResource(R.string.gh_act_log)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { viewModel.openRemoteDialog() }, enabled = enabled) { Text(stringResource(R.string.gh_act_remote)) }
            OutlinedButton(onClick = viewModel::ensureGitignore, enabled = enabled) { Text(stringResource(R.string.gh_act_gitignore)) }
            TextButton(onClick = viewModel::refreshStatus, enabled = enabled) { Text(stringResource(R.string.gh_act_refresh)) }
        }
    }
}

@Composable
private fun ConflictCard(viewModel: GitHubViewModel, status: RepoStatus) {
    SectionCard(title = stringResource(R.string.gh_conf_title, status.conflicts.size)) {
        Text(stringResource(R.string.gh_conf_desc), style = MaterialTheme.typography.bodySmall)
        status.conflicts.forEach { path ->
            Text(path, style = CodeTextStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { viewModel.resolveOurs(path) }, enabled = !viewModel.busy) { Text(stringResource(R.string.gh_conf_ours)) }
                TextButton(onClick = { viewModel.resolveTheirs(path) }, enabled = !viewModel.busy) { Text(stringResource(R.string.gh_conf_theirs)) }
            }
            TextButton(onClick = { viewModel.markResolved(path) }, enabled = !viewModel.busy) { Text(stringResource(R.string.gh_conf_mark)) }
        }
        OutlinedButton(onClick = viewModel::requestAbortMerge, enabled = !viewModel.busy) { Text(stringResource(R.string.gh_conf_abort)) }
    }
}

@Composable
private fun ChangesCard(viewModel: GitHubViewModel, status: RepoStatus) {
    SectionCard(title = stringResource(R.string.gh_changes_title, status.changes.size)) {
        if (status.changes.isEmpty()) {
            Text(stringResource(R.string.gh_status_clean), style = MaterialTheme.typography.bodyMedium)
            return@SectionCard
        }
        status.changes.take(MAX_CHANGES_SHOWN).forEach { change ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(change.path, style = CodeTextStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    val scheme = MaterialTheme.colorScheme
                    StatusChip(
                        text = stringResource(change.kind.labelRes()),
                        containerColor = if (change.kind == ChangeKind.CONFLICT) scheme.errorContainer else scheme.surfaceVariant,
                        contentColor = if (change.kind == ChangeKind.CONFLICT) scheme.onErrorContainer else scheme.onSurfaceVariant,
                    )
                    if (change.kind != ChangeKind.CONFLICT) {
                        TextButton(onClick = { viewModel.openDiff(change.path) }) { Text(stringResource(R.string.gh_act_diff)) }
                        TextButton(onClick = { viewModel.requestDiscard(listOf(change.path)) }, enabled = !viewModel.busy) {
                            Text(stringResource(R.string.gh_act_discard), color = scheme.error)
                        }
                    }
                }
            }
        }
        if (status.changes.size > MAX_CHANGES_SHOWN) Text("…", style = MaterialTheme.typography.bodySmall)
    }
}

private const val MAX_CHANGES_SHOWN = 100

// ======================= Dialog =======================

@Composable
private fun GitHubDialogs(viewModel: GitHubViewModel) {
    val candidate = viewModel.cloneCandidate
    if (candidate != null) CloneDialog(candidate, onConfirm = viewModel::confirmClone, onDismiss = viewModel::cancelCloneRequest)

    if (viewModel.showCommitDialog) {
        CommitDialog(
            initial = viewModel.suggestedMergeMessage().orEmpty(),
            onSubmit = { viewModel.commit(it) },
            onDismiss = viewModel::closeCommitDialog,
        )
    }
    if (viewModel.showRemoteDialog) {
        RemoteDialog(initial = viewModel.status?.remoteUrl.orEmpty(), onSave = { viewModel.setRemote(it) }, onDismiss = viewModel::closeRemoteDialog)
    }
    viewModel.branches?.let { BranchesDialog(viewModel, it) }
    viewModel.log?.let { LogDialog(it, viewModel::closeLog) }
    viewModel.diff?.let { (path, text) -> DiffDialog(path, text, viewModel::closeDiff) }
    viewModel.pendingConfirm?.let { ConfirmDialog(it, viewModel::confirm, viewModel::cancelConfirm) }
    viewModel.failure?.let { FailureDialog(it, canForceDelete = viewModel.forceDeleteCandidate != null, onForceDelete = viewModel::offerForceDelete, onDismiss = viewModel::dismissFailure) }
}

@Composable
private fun CloneDialog(repo: RemoteRepo, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember(repo.fullName) { mutableStateOf(repo.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gh_clone_title, repo.fullName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.gh_clone_desc), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.gh_clone_name)) }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }) { Text(stringResource(R.string.gh_repo_clone)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun CommitDialog(initial: String, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gh_commit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.gh_commit_message)) }, minLines = 3)
                Text(stringResource(R.string.gh_commit_all), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onSubmit(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.gh_commit_submit)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun RemoteDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gh_remote_title)) },
        text = {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.gh_remote_url)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(url) }, enabled = url.isNotBlank()) { Text(stringResource(R.string.gh_remote_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun BranchesDialog(viewModel: GitHubViewModel, branches: List<BranchInfo>) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = viewModel::closeBranches,
        title = { Text(stringResource(R.string.gh_br_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                branches.forEach { branch ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(branch.name + "  " + branch.shortId, style = CodeTextStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (branch.isCurrent) Text(stringResource(R.string.gh_br_current), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            if (branch.isRemote) Text(stringResource(R.string.gh_br_remote), style = MaterialTheme.typography.bodySmall)
                            if (!branch.isCurrent) {
                                TextButton(onClick = { viewModel.checkout(branch.name) }, enabled = !viewModel.busy) { Text(stringResource(R.string.gh_br_switch)) }
                                TextButton(onClick = { viewModel.requestMerge(branch.name) }, enabled = !viewModel.busy) { Text(stringResource(R.string.gh_br_merge)) }
                                if (!branch.isRemote) {
                                    TextButton(onClick = { viewModel.requestDeleteBranch(branch.name) }, enabled = !viewModel.busy) {
                                        Text(stringResource(R.string.gh_br_delete), color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
                OutlinedTextField(value = newName, onValueChange = { newName = it }, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.gh_br_new)) }, singleLine = true)
                Button(onClick = { viewModel.createBranch(newName, checkout = true) }, enabled = newName.isNotBlank() && !viewModel.busy) {
                    Text(stringResource(R.string.gh_br_create))
                }
            }
        },
        confirmButton = { TextButton(onClick = viewModel::closeBranches) { Text(stringResource(R.string.bld_close)) } },
    )
}

@Composable
private fun LogDialog(commits: List<CommitInfo>, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.gh_log_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (commits.isEmpty()) Text(stringResource(R.string.gh_log_empty), style = MaterialTheme.typography.bodyMedium)
                commits.forEach { c ->
                    Column {
                        Text(c.shortId + "  " + c.message, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            c.authorName + " • " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(c.timeMillis)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.bld_close)) } },
    )
}

@Composable
private fun DiffDialog(path: String, text: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.gh_diff_title, path), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(text.ifBlank { stringResource(R.string.gh_diff_empty) }, style = CodeTextStyle)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.bld_close)) } },
    )
}

@Composable
private fun ConfirmDialog(action: GitConfirm, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val (title, body) = when (action) {
        is GitConfirm.Push -> R.string.gh_confirm_push_title to stringResource(R.string.gh_confirm_push_msg, action.ahead, action.branch)
        is GitConfirm.Discard -> R.string.gh_confirm_discard_title to stringResource(R.string.gh_confirm_discard_msg, action.paths.size)
        GitConfirm.AbortMerge -> R.string.gh_confirm_abort_title to stringResource(R.string.gh_confirm_abort_msg)
        is GitConfirm.Merge -> R.string.gh_confirm_merge_title to stringResource(R.string.gh_confirm_merge_msg, action.branch)
        is GitConfirm.DeleteBranch -> R.string.gh_confirm_delete_title to stringResource(R.string.gh_confirm_delete_msg, action.name)
        is GitConfirm.ForceDeleteBranch -> R.string.gh_confirm_force_title to stringResource(R.string.gh_confirm_force_msg, action.name)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.gh_confirm_yes)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun FailureDialog(failure: GitFailureView, canForceDelete: Boolean, onForceDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.gh_err_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(failure.reason.textRes()), style = MaterialTheme.typography.bodyMedium)
                if (failure.reason == GitFailure.SECRETS_DETECTED) {
                    Text(stringResource(R.string.gh_err_secrets_hint), style = MaterialTheme.typography.bodySmall)
                }
                if (failure.paths.isNotEmpty()) {
                    Text(stringResource(R.string.gh_err_paths), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    failure.paths.take(MAX_PATHS_SHOWN).forEach { Text(it, style = CodeTextStyle) }
                    if (failure.paths.size > MAX_PATHS_SHOWN) Text("…", style = MaterialTheme.typography.bodySmall)
                }
                // Detail teknis hanya untuk galat tak terduga; tidak pernah memuat token.
                if (failure.reason == GitFailure.UNEXPECTED && !failure.detail.isNullOrBlank()) {
                    Text(failure.detail, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.bld_close)) } },
        dismissButton = if (canForceDelete) {
            { TextButton(onClick = onForceDelete) { Text(stringResource(R.string.gh_err_force_delete)) } }
        } else {
            null
        },
    )
}

private const val MAX_PATHS_SHOWN = 20
