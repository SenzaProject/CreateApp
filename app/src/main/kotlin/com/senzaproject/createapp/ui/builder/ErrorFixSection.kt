package com.senzaproject.createapp.ui.builder

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import com.senzaproject.createapp.domain.analyzer.ErrorAnalyzer
import com.senzaproject.createapp.domain.analyzer.FixProposal
import com.senzaproject.createapp.domain.builder.BuildIssue
import com.senzaproject.createapp.domain.project.ProjectFilesRepository
import com.senzaproject.createapp.domain.result.AppResult
import kotlinx.coroutines.launch

private data class Found(val path: String, val original: String, val fix: FixProposal)

@Composable
fun ErrorFixSection(issue: BuildIssue, projectId: String, files: ProjectFilesRepository) {
    val scope = rememberCoroutineScope()
    var found by remember(issue, projectId) { mutableStateOf<Found?>(null) }
    var applied by remember(issue, projectId) { mutableStateOf<Found?>(null) }
    var note by remember(issue, projectId) { mutableStateOf<String?>(null) }

    suspend fun read(path: String) = (files.readText(projectId, path) as? AppResult.Success)?.value

    Column {
        Text("Saran: " + ErrorAnalyzer.explain(issue.message), style = MaterialTheme.typography.bodySmall)
        val file = issue.file ?: return@Column
        val done = applied
        if (done == null) {
            TextButton(onClick = {
                scope.launch {
                    note = "Tidak ada perbaikan otomatis untuk galat ini."
                    for (path in ErrorAnalyzer.pathCandidates(file)) {
                        val text = read(path) ?: continue
                        ErrorAnalyzer.propose(path, text, issue)?.let { found = Found(path, text, it); note = null }
                        break
                    }
                }
            }) { Text("Lihat perbaikan") }
        } else {
            TextButton(onClick = {
                scope.launch {
                    note = if (read(done.path) != done.fix.newContent) {
                        "Berkas sudah berubah, pembatalan ditolak."
                    } else if (files.writeText(projectId, done.path, done.original) is AppResult.Success) {
                        applied = null
                        "Perubahan dibatalkan."
                    } else "Gagal menulis berkas."
                }
            }) { Text("Batalkan perubahan") }
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }

    found?.let { item ->
        AlertDialog(
            onDismissRequest = { found = null },
            title = { Text(item.fix.title) },
            text = {
                Column {
                    Text("${item.path}, baris ${item.fix.line}")
                    item.fix.before?.let { Text("- $it", color = MaterialTheme.colorScheme.error) }
                    Text("+ ${item.fix.after}", color = MaterialTheme.colorScheme.primary)
                    Text("Ini saran. Tutup dulu berkas ini di editor sebelum menerapkan.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    found = null
                    scope.launch {
                        note = if (read(item.path) != item.original) {
                            "Berkas sudah berubah, coba lagi."
                        } else if (files.writeText(projectId, item.path, item.fix.newContent) is AppResult.Success) {
                            applied = item
                            "Diterapkan. Build ulang untuk memastikan."
                        } else "Gagal menulis berkas."
                    }
                }) { Text("Terapkan") }
            },
            dismissButton = { TextButton(onClick = { found = null }) { Text("Batal") } },
        )
    }
}
