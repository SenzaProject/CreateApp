package com.senzaproject.createapp.ui.keystore

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.senzaproject.createapp.R
import com.senzaproject.createapp.core.signing.KeystoreRecord
import com.senzaproject.createapp.ui.apk.textRes
import com.senzaproject.createapp.ui.components.AppTopBar
import com.senzaproject.createapp.ui.components.ConfirmDestructiveDialog
import com.senzaproject.createapp.ui.components.ContentContainer
import com.senzaproject.createapp.ui.components.EmptyState
import com.senzaproject.createapp.ui.components.KeyValueRow
import com.senzaproject.createapp.ui.components.SectionCard
import com.senzaproject.createapp.ui.components.StatusChip
import com.senzaproject.createapp.ui.theme.CodeTextStyle
import java.text.DateFormat
import java.util.Date

@Composable
fun KeystoreManagerScreen(
    viewModel: KeystoreManagerViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }

    val message = viewModel.message
    LaunchedEffect(message) {
        if (message != null) {
            Toast.makeText(context, context.getString(message.textRes()), Toast.LENGTH_LONG).show()
            viewModel.consumeMessage()
        }
    }
    val failure = viewModel.failure
    LaunchedEffect(failure) {
        // Kegagalan impor ditampilkan di dalam dialognya; sisanya lewat toast.
        if (failure != null && viewModel.pendingImport == null) {
            Toast.makeText(context, context.getString(failure.textRes()), Toast.LENGTH_LONG).show()
            viewModel.consumeFailure()
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        viewModel.onImportPicked(uri)
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/x-pkcs12"),
    ) { uri: Uri? -> viewModel.finishExport(uri) }

    var showCreate by remember { mutableStateOf(false) }
    var exportStarted by remember { mutableStateOf<String?>(null) }
    val pendingExport = viewModel.pendingExport
    LaunchedEffect(pendingExport) {
        if (pendingExport != null && exportStarted != pendingExport.id) {
            exportStarted = pendingExport.id
            try {
                exportLauncher.launch(safeFileName(pendingExport.label) + ".p12")
            } catch (e: ActivityNotFoundException) {
                viewModel.cancelExport()
                viewModel.onPickerUnavailable()
            }
        }
        if (pendingExport == null) exportStarted = null
    }

    Column(modifier = modifier.fillMaxSize()) {
        AppTopBar(title = stringResource(R.string.ks_title), onBack = onBack)
        ContentContainer {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item { BackupWarningCard() }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showCreate = true }, enabled = !viewModel.working) {
                            Text(stringResource(R.string.ks_action_create))
                        }
                        OutlinedButton(
                            onClick = {
                                try {
                                    importLauncher.launch(arrayOf("*/*"))
                                } catch (e: ActivityNotFoundException) {
                                    viewModel.onPickerUnavailable()
                                }
                            },
                            enabled = !viewModel.working,
                        ) { Text(stringResource(R.string.ks_action_import)) }
                    }
                }
                if (viewModel.working) {
                    item {
                        SectionCard(title = stringResource(R.string.ks_working_title)) {
                            Text(stringResource(R.string.ks_working_desc), style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                if (viewModel.records.isEmpty() && !viewModel.loading) {
                    item {
                        EmptyState(
                            icon = Icons.Filled.Android,
                            title = stringResource(R.string.ks_empty_title),
                            description = stringResource(R.string.ks_empty_desc),
                        )
                    }
                }
                items(viewModel.records, key = { it.id }) { record ->
                    KeystoreCard(
                        record = record,
                        enabled = !viewModel.working,
                        onCopyFingerprint = {
                            copyToClipboard(context, record.certificate.sha256)
                            Toast.makeText(context, context.getString(R.string.ks_fingerprint_copied), Toast.LENGTH_SHORT).show()
                        },
                        onExport = { viewModel.requestExport(record) },
                        onSetDefault = { viewModel.setDefault(record) },
                        onForgetPassword = { viewModel.forgetPassword(record) },
                        onDelete = { viewModel.requestDelete(record) },
                    )
                }
            }
        }
    }

    if (showCreate) {
        CreateKeystoreDialog(
            viewModel = viewModel,
            onDismiss = {
                showCreate = false
                viewModel.clearFormError()
            },
        )
        // Tutup formulir setelah berhasil (pengingat cadangan muncul menggantikannya).
        LaunchedEffect(viewModel.backupReminder) {
            if (viewModel.backupReminder != null) showCreate = false
        }
    }

    val importUri = viewModel.pendingImport
    if (importUri != null) {
        ImportKeystoreDialog(viewModel = viewModel)
    }

    val reminder = viewModel.backupReminder
    if (reminder != null) {
        AlertDialog(
            onDismissRequest = viewModel::dismissBackupReminder,
            title = { Text(stringResource(R.string.ks_backup_title)) },
            text = {
                Text(stringResource(R.string.ks_backup_message, reminder.label), style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.dismissBackupReminder()
                        viewModel.requestExport(reminder)
                    },
                ) { Text(stringResource(R.string.ks_backup_export_now)) }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissBackupReminder) { Text(stringResource(R.string.ks_backup_later)) }
            },
        )
    }

    val pendingDelete = viewModel.pendingDelete
    if (pendingDelete != null) {
        ConfirmDestructiveDialog(
            title = stringResource(R.string.ks_delete_title),
            message = stringResource(R.string.ks_delete_message, pendingDelete.label),
            confirmLabel = stringResource(R.string.action_delete),
            onConfirm = viewModel::confirmDelete,
            onDismiss = viewModel::cancelDelete,
        )
    }
}

@Composable
private fun BackupWarningCard() {
    SectionCard(title = stringResource(R.string.ks_warning_title)) {
        Text(
            text = stringResource(R.string.ks_warning_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun KeystoreCard(
    record: KeystoreRecord,
    enabled: Boolean,
    onCopyFingerprint: () -> Unit,
    onExport: () -> Unit,
    onSetDefault: () -> Unit,
    onForgetPassword: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var menuOpen by remember { mutableStateOf(false) }
    val info = record.certificate
    SectionCard(title = record.label) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (record.isDefault) {
                StatusChip(text = stringResource(R.string.ks_chip_default), containerColor = scheme.primaryContainer, contentColor = scheme.onPrimaryContainer)
            }
            if (record.passwordSaved) {
                StatusChip(text = stringResource(R.string.ks_chip_password_saved), containerColor = scheme.surfaceVariant, contentColor = scheme.onSurfaceVariant)
            }
        }
        KeyValueRow(label = stringResource(R.string.ks_field_alias), value = record.alias)
        KeyValueRow(label = stringResource(R.string.ks_field_subject), value = info.subject)
        KeyValueRow(label = stringResource(R.string.ks_field_key), value = info.keyAlgorithm + " " + info.keySizeBits)
        KeyValueRow(label = stringResource(R.string.ks_field_valid_until), value = formatDate(info.notAfterMillis))
        Text(stringResource(R.string.ks_field_sha256), style = MaterialTheme.typography.bodySmall)
        Text(
            text = info.sha256,
            style = CodeTextStyle,
            modifier = Modifier.clickable(onClick = onCopyFingerprint),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onExport, enabled = enabled) { Text(stringResource(R.string.ks_action_backup)) }
            androidx.compose.foundation.layout.Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.apk_more))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ks_action_set_default)) },
                        enabled = enabled && !record.isDefault,
                        onClick = {
                            menuOpen = false
                            onSetDefault()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.ks_action_forget_password)) },
                        enabled = enabled && record.passwordSaved,
                        onClick = {
                            menuOpen = false
                            onForgetPassword()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.apk_action_delete), color = scheme.error) },
                        enabled = enabled,
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CreateKeystoreDialog(viewModel: KeystoreManagerViewModel, onDismiss: () -> Unit) {
    var label by remember { mutableStateOf("") }
    var alias by remember { mutableStateOf("upload") }
    var commonName by remember { mutableStateOf("") }
    var organization by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("") }
    var validity by remember { mutableStateOf("30") }
    var bits by remember { mutableStateOf(2048) }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var rememberPw by remember { mutableStateOf(true) }
    val error = viewModel.formError
    val failure = viewModel.failure

    AlertDialog(
        onDismissRequest = { if (!viewModel.working) onDismiss() },
        title = { Text(stringResource(R.string.ks_create_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FormField(label, { label = it }, R.string.ks_form_label, error == KeystoreFormError.LABEL_EMPTY, R.string.ks_err_label)
                FormField(alias, { alias = it }, R.string.ks_form_alias, error == KeystoreFormError.ALIAS_INVALID, R.string.ks_err_alias)
                FormField(commonName, { commonName = it }, R.string.ks_form_cn, error == KeystoreFormError.NAME_EMPTY, R.string.ks_err_name)
                FormField(organization, { organization = it }, R.string.ks_form_org, false, 0)
                FormField(country, { country = it.take(2) }, R.string.ks_form_country, error == KeystoreFormError.COUNTRY_INVALID, R.string.ks_err_country)
                FormField(validity, { validity = it.filter { c -> c.isDigit() }.take(3) }, R.string.ks_form_validity, error == KeystoreFormError.VALIDITY_INVALID, R.string.ks_err_validity)
                Text(stringResource(R.string.ks_form_key_size), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2048, 3072, 4096).forEach { size ->
                        FilterChip(selected = bits == size, onClick = { bits = size }, label = { Text(size.toString()) })
                    }
                }
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.sign_password_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = error == KeystoreFormError.PASSWORD_SHORT,
                    supportingText = { Text(stringResource(if (error == KeystoreFormError.PASSWORD_SHORT) R.string.ks_err_password_short else R.string.ks_form_password_hint)) },
                )
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.ks_form_confirm)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = error == KeystoreFormError.PASSWORD_MISMATCH,
                    supportingText = if (error == KeystoreFormError.PASSWORD_MISMATCH) {
                        { Text(stringResource(R.string.ks_err_password_mismatch)) }
                    } else {
                        null
                    },
                )
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { rememberPw = !rememberPw },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = rememberPw, onCheckedChange = null)
                    Text(stringResource(R.string.ks_form_remember), modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                }
                Text(stringResource(R.string.ks_form_password_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (failure != null) {
                    Text(stringResource(failure.textRes()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (viewModel.working) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(
                enabled = !viewModel.working,
                onClick = {
                    viewModel.create(
                        label = label,
                        alias = alias,
                        password = password.toCharArray(),
                        confirm = confirm.toCharArray(),
                        commonName = commonName,
                        organization = organization,
                        country = country,
                        validityYears = validity,
                        keySizeBits = bits,
                        remember = rememberPw,
                    )
                },
            ) { Text(stringResource(R.string.action_create)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !viewModel.working) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun ImportKeystoreDialog(viewModel: KeystoreManagerViewModel) {
    var label by remember { mutableStateOf("") }
    var alias by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var rememberPw by remember { mutableStateOf(true) }
    val error = viewModel.formError
    val failure = viewModel.failure
    AlertDialog(
        onDismissRequest = { if (!viewModel.working) viewModel.cancelImport() },
        title = { Text(stringResource(R.string.ks_import_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ks_import_hint), style = MaterialTheme.typography.bodySmall)
                FormField(label, { label = it }, R.string.ks_form_label, error == KeystoreFormError.LABEL_EMPTY, R.string.ks_err_label)
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.sign_password_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    isError = error == KeystoreFormError.PASSWORD_EMPTY,
                )
                FormField(alias, { alias = it }, R.string.ks_import_alias_optional, false, 0)
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { rememberPw = !rememberPw },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = rememberPw, onCheckedChange = null)
                    Text(stringResource(R.string.ks_form_remember), modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                }
                if (failure != null) {
                    Text(stringResource(failure.textRes()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (viewModel.working) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(
                enabled = !viewModel.working,
                onClick = { viewModel.import(label, password.toCharArray(), alias, rememberPw) },
            ) { Text(stringResource(R.string.ks_action_import)) }
        },
        dismissButton = {
            TextButton(onClick = viewModel::cancelImport, enabled = !viewModel.working) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun FormField(value: String, onChange: (String) -> Unit, labelRes: Int, isError: Boolean, errorRes: Int) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(labelRes)) },
        singleLine = true,
        isError = isError,
        supportingText = if (isError && errorRes != 0) {
            { Text(stringResource(errorRes)) }
        } else {
            null
        },
    )
}

private fun KeystoreMessage.textRes(): Int = when (this) {
    KeystoreMessage.CREATED -> R.string.ks_msg_created
    KeystoreMessage.IMPORTED -> R.string.ks_msg_imported
    KeystoreMessage.EXPORTED -> R.string.ks_msg_exported
    KeystoreMessage.DELETED -> R.string.ks_msg_deleted
    KeystoreMessage.DEFAULT_SET -> R.string.ks_msg_default_set
    KeystoreMessage.PASSWORD_FORGOTTEN -> R.string.ks_msg_password_forgotten
    KeystoreMessage.PICKER_UNAVAILABLE -> R.string.apk_no_app
}

private fun safeFileName(label: String): String {
    val cleaned = label.map { if (it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_') it else '_' }.joinToString("").trim('_')
    return cleaned.ifEmpty { "keystore" }.take(60)
}

private fun formatDate(millis: Long): String =
    if (millis <= 0L) "-" else DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(millis))

private fun copyToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Create App", text))
}
