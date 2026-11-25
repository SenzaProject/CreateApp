package com.senzaproject.createapp.ui.github

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.senzaproject.createapp.R
import com.senzaproject.createapp.core.git.CloudPhase
import com.senzaproject.createapp.core.git.CloudWorkflow
import com.senzaproject.createapp.core.git.GitFailure
import com.senzaproject.createapp.ui.components.SectionCard
import com.senzaproject.createapp.ui.theme.CodeTextStyle

fun CloudMessage.textRes(): Int = when (this) {
    CloudMessage.WORKFLOW_CREATED -> R.string.cb_msg_workflow_created
    CloudMessage.WORKFLOW_PRESENT -> R.string.cb_msg_workflow_present
    CloudMessage.WORKFLOW_DIFFERENT -> R.string.cb_msg_workflow_different
    CloudMessage.SAVED -> R.string.cb_msg_saved
    CloudMessage.NEED_FOLDER -> R.string.cb_msg_need_folder
    CloudMessage.NEED_TOKEN -> R.string.cb_msg_need_token
    CloudMessage.CANCELLED -> R.string.cb_msg_cancelled
}

private fun CloudBlocker.textRes(): Int = when (this) {
    CloudBlocker.NOT_A_REPO -> R.string.cb_blocker_not_repo
    CloudBlocker.NO_REMOTE -> R.string.cb_blocker_no_remote
    CloudBlocker.NOT_GITHUB -> R.string.cb_blocker_not_github
    CloudBlocker.DETACHED -> R.string.cb_blocker_detached
    CloudBlocker.NO_TOKEN -> R.string.cb_blocker_no_token
    CloudBlocker.NO_WORKFLOW -> R.string.cb_blocker_no_workflow
}

private fun taskRes(task: String): Int = when (task) {
    "assembleDebug" -> R.string.cb_task_assembleDebug
    "assembleRelease" -> R.string.cb_task_assembleRelease
    else -> R.string.cb_task_bundleRelease
}

private fun phaseRes(phase: CloudPhase): Int = when (phase) {
    CloudPhase.DISPATCHING -> R.string.cb_phase_dispatching
    CloudPhase.WAITING_FOR_RUN -> R.string.cb_phase_waiting
    CloudPhase.QUEUED -> R.string.cb_phase_queued
    CloudPhase.RUNNING -> R.string.cb_phase_running
    CloudPhase.DOWNLOADING -> R.string.cb_phase_downloading
    CloudPhase.EXTRACTING -> R.string.cb_phase_extracting
    CloudPhase.DONE -> R.string.cb_phase_done
}

/** Status/kesimpulan dari GitHub dalam bahasa pengguna; nilai yang tidak dikenal ditampilkan apa adanya. */
@Composable
private fun stateText(value: String?): String = when (value) {
    "queued", "waiting", "pending", "requested" -> stringResource(R.string.cb_state_queued)
    "in_progress" -> stringResource(R.string.cb_state_in_progress)
    "completed" -> stringResource(R.string.cb_state_completed)
    "success" -> stringResource(R.string.cb_state_success)
    "failure" -> stringResource(R.string.cb_state_failure)
    "cancelled" -> stringResource(R.string.cb_state_cancelled)
    "skipped" -> stringResource(R.string.cb_state_skipped)
    "timed_out" -> stringResource(R.string.cb_state_timed_out)
    null, "" -> stringResource(R.string.cb_state_unknown)
    else -> value
}

private const val MAX_LOG_LINES_SHOWN = 40

private fun formatElapsed(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/** Kartu build cloud di tab Proyek. */
@Composable
fun CloudBuildSection(viewModel: CloudBuildViewModel, onOpenApkManager: () -> Unit) {
    val context = LocalContext.current
    val blocker = viewModel.blocker
    SectionCard(title = stringResource(R.string.cb_title)) {
        Text(stringResource(R.string.cb_desc), style = MaterialTheme.typography.bodySmall)

        if (blocker != null) {
            Text(stringResource(blocker.textRes()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            if (blocker == CloudBlocker.NO_WORKFLOW) {
                Button(onClick = viewModel::installWorkflow, enabled = !viewModel.running) { Text(stringResource(R.string.cb_install)) }
            }
        } else {
            if (viewModel.localChangesNotOnGitHub) {
                Text(stringResource(R.string.cb_unpushed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Text(stringResource(R.string.cb_task), style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CloudWorkflow.TASKS.forEach { t ->
                    FilterChip(
                        selected = viewModel.task == t,
                        onClick = { viewModel.selectTask(t) },
                        enabled = !viewModel.running,
                        label = { Text(stringResource(taskRes(t)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
            if (viewModel.running) {
                OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.cb_cancel)) }
            } else {
                Button(onClick = viewModel::start) { Text(stringResource(R.string.cb_start)) }
            }
        }

        val progress = viewModel.progress
        if (viewModel.running && progress != null) {
            Text(stringResource(phaseRes(progress.phase)), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            progress.run?.let { run ->
                Text(
                    stringResource(R.string.cb_run_number, run.runNumber) + " • " + stringResource(R.string.cb_elapsed, formatElapsed(progress.elapsedMillis)),
                    style = MaterialTheme.typography.bodySmall,
                )
            } ?: Text(stringResource(R.string.cb_elapsed, formatElapsed(progress.elapsedMillis)), style = MaterialTheme.typography.bodySmall)
            progress.jobs.forEach { job ->
                job.steps.forEach { step ->
                    val state = if (step.conclusion != null) step.conclusion else step.status
                    Text(stringResource(R.string.cb_step_line, step.name, stateText(state)), style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        val result = viewModel.result
        if (!viewModel.running && result != null) {
            if (result.conclusion == "success") {
                Text(
                    stringResource(if (viewModel.savedNames.isNotEmpty()) R.string.cb_result_success else R.string.cb_result_success_unsaved, viewModel.savedNames.size),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                )
                viewModel.savedNames.forEach { Text(it, style = CodeTextStyle) }
                if (viewModel.task != "assembleDebug") Text(stringResource(R.string.cb_note_release), style = MaterialTheme.typography.bodySmall)
                if (viewModel.savedNames.isNotEmpty()) Button(onClick = onOpenApkManager) { Text(stringResource(R.string.cb_open_apks)) }
            } else {
                Text(
                    stringResource(R.string.cb_result_failed, stateText(result.conclusion)),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error,
                )
                if (result.logTail.isNotEmpty()) {
                    Text(stringResource(R.string.cb_log_title), style = MaterialTheme.typography.bodySmall)
                    // Tanpa verticalScroll: kartu ini berada di dalam LazyColumn (tinggi tak terbatas akan membuat crash).
                    Text(result.logTail.takeLast(MAX_LOG_LINES_SHOWN).joinToString("\n"), style = CodeTextStyle)
                    TextButton(onClick = { copyText(context, result.logTail.joinToString("\n")) }) { Text(stringResource(R.string.cb_copy_log)) }
                }
            }
            val url = result.run.htmlUrl
            if (url.startsWith("https://github.com/")) {
                TextButton(onClick = { openUrl(context, url) }) { Text(stringResource(R.string.cb_open_run)) }
            }
            TextButton(onClick = viewModel::dismissResult) { Text(stringResource(R.string.bld_close)) }
        }

        val failure = viewModel.failure
        if (!viewModel.running && failure != null) {
            Text(stringResource(failure.textRes()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            val detail = viewModel.failureDetail
            if (!detail.isNullOrBlank() && (failure == GitFailure.UNEXPECTED || failure == GitFailure.NOT_FOUND || failure == GitFailure.INVALID_PARAMS)) {
                Text(detail, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = viewModel::dismissResult) { Text(stringResource(R.string.bld_close)) }
        }
    }
}

private fun openUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        // Tidak ada peramban: abaikan, tautan tetap bisa dibuka manual dari GitHub.
    }
}

private fun copyText(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Create App", text))
}
