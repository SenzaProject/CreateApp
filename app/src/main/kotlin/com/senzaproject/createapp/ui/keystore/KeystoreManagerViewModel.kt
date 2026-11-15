package com.senzaproject.createapp.ui.keystore

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.senzaproject.createapp.core.signing.DistinguishedName
import com.senzaproject.createapp.core.signing.FileKeystoreVault
import com.senzaproject.createapp.core.signing.Keystores
import com.senzaproject.createapp.core.signing.KeystoreRecord
import com.senzaproject.createapp.core.signing.NewKeystoreSpec
import com.senzaproject.createapp.core.signing.SigningFailure
import com.senzaproject.createapp.core.signing.SigningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class KeystoreMessage { CREATED, IMPORTED, EXPORTED, DELETED, DEFAULT_SET, PASSWORD_FORGOTTEN, PICKER_UNAVAILABLE }

/** Kesalahan isian formulir yang bisa dikenali sebelum menyentuh vault. */
enum class KeystoreFormError { LABEL_EMPTY, ALIAS_INVALID, PASSWORD_SHORT, PASSWORD_MISMATCH, NAME_EMPTY, COUNTRY_INVALID, VALIDITY_INVALID, PASSWORD_EMPTY }

class KeystoreManagerViewModel(
    private val vault: FileKeystoreVault,
    private val readBytes: suspend (Uri) -> ByteArray?,
    private val writeBytes: suspend (Uri, ByteArray) -> Boolean,
) : ViewModel() {

    var records: List<KeystoreRecord> by mutableStateOf(emptyList())
        private set

    var loading: Boolean by mutableStateOf(false)
        private set

    /** True selama operasi yang bisa lama (pembuatan kunci 4096 bit di ponsel dapat memakan beberapa detik). */
    var working: Boolean by mutableStateOf(false)
        private set

    var message: KeystoreMessage? by mutableStateOf(null)
        private set

    var failure: SigningFailure? by mutableStateOf(null)
        private set

    var formError: KeystoreFormError? by mutableStateOf(null)
        private set

    /** Setelah membuat/mengimpor: pengingat cadangan yang wajib dikonfirmasi pengguna. */
    var backupReminder: KeystoreRecord? by mutableStateOf(null)
        private set

    var pendingDelete: KeystoreRecord? by mutableStateOf(null)
        private set

    /** Berkas impor yang sudah dipilih dan menunggu password/alias. */
    var pendingImport: Uri? by mutableStateOf(null)
        private set

    /** Keystore yang akan diekspor setelah pengguna memilih tujuan. */
    var pendingExport: KeystoreRecord? by mutableStateOf(null)
        private set

    fun refresh() {
        viewModelScope.launch {
            loading = true
            try {
                records = withContext(Dispatchers.IO) { vault.list() }
            } finally {
                loading = false
            }
        }
    }

    fun create(
        label: String,
        alias: String,
        password: CharArray,
        confirm: CharArray,
        commonName: String,
        organization: String,
        country: String,
        validityYears: String,
        keySizeBits: Int,
        remember: Boolean,
    ) {
        formError = null
        failure = null
        val years = validityYears.trim().toIntOrNull()
        val error = when {
            label.isBlank() -> KeystoreFormError.LABEL_EMPTY
            !Keystores.isValidAlias(alias.trim()) -> KeystoreFormError.ALIAS_INVALID
            password.size < NewKeystoreSpec.MIN_PASSWORD_LENGTH -> KeystoreFormError.PASSWORD_SHORT
            !password.contentEquals(confirm) -> KeystoreFormError.PASSWORD_MISMATCH
            commonName.isBlank() && organization.isBlank() -> KeystoreFormError.NAME_EMPTY
            country.isNotBlank() && !(country.trim().length == 2 && country.trim().all { it.isLetter() && it.code < 128 }) -> KeystoreFormError.COUNTRY_INVALID
            years == null || years !in 1..NewKeystoreSpec.MAX_VALIDITY_YEARS -> KeystoreFormError.VALIDITY_INVALID
            else -> null
        }
        if (error != null) {
            formError = error
            password.fill('\u0000')
            confirm.fill('\u0000')
            return
        }
        val spec = NewKeystoreSpec(
            alias = alias.trim(),
            password = password,
            dn = DistinguishedName(commonName = commonName.trim(), organization = organization.trim(), country = country.trim().uppercase()),
            keySizeBits = keySizeBits,
            validityYears = years!!,
        )
        working = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { vault.create(label, spec, remember) }
                handleStored(result, KeystoreMessage.CREATED)
            } finally {
                password.fill('\u0000')
                confirm.fill('\u0000')
                working = false
            }
        }
    }

    fun onImportPicked(uri: Uri?) {
        pendingImport = uri
    }

    fun cancelImport() {
        pendingImport = null
        formError = null
        failure = null
    }

    fun import(label: String, password: CharArray, alias: String, remember: Boolean) {
        val uri = pendingImport ?: return
        formError = null
        failure = null
        if (label.isBlank()) {
            formError = KeystoreFormError.LABEL_EMPTY
            password.fill('\u0000')
            return
        }
        if (password.isEmpty()) {
            formError = KeystoreFormError.PASSWORD_EMPTY
            return
        }
        working = true
        viewModelScope.launch {
            try {
                val bytes = readBytes(uri)
                if (bytes == null) {
                    failure = SigningFailure.IO
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    vault.import(label, bytes, password, alias.trim().ifEmpty { null }, remember)
                }
                if (result is SigningResult.Ok) pendingImport = null
                handleStored(result, KeystoreMessage.IMPORTED)
            } finally {
                password.fill('\u0000')
                working = false
            }
        }
    }

    private fun handleStored(result: SigningResult<KeystoreRecord>, done: KeystoreMessage) {
        when (result) {
            is SigningResult.Ok -> {
                message = done
                backupReminder = result.value
                refresh()
            }

            is SigningResult.Fail -> failure = result.reason
        }
    }

    fun dismissBackupReminder() {
        backupReminder = null
    }

    fun requestExport(record: KeystoreRecord) {
        pendingExport = record
    }

    fun cancelExport() {
        pendingExport = null
    }

    fun finishExport(destination: Uri?) {
        val record = pendingExport ?: return
        pendingExport = null
        if (destination == null) return
        working = true
        viewModelScope.launch {
            try {
                when (val bytes = withContext(Dispatchers.IO) { vault.exportBytes(record.id) }) {
                    is SigningResult.Fail -> failure = bytes.reason
                    is SigningResult.Ok -> {
                        if (writeBytes(destination, bytes.value)) message = KeystoreMessage.EXPORTED else failure = SigningFailure.IO
                    }
                }
            } finally {
                working = false
            }
        }
    }

    fun requestDelete(record: KeystoreRecord) {
        pendingDelete = record
    }

    fun cancelDelete() {
        pendingDelete = null
    }

    fun confirmDelete() {
        val record = pendingDelete ?: return
        pendingDelete = null
        viewModelScope.launch {
            when (val result = withContext(Dispatchers.IO) { vault.delete(record.id) }) {
                is SigningResult.Ok -> message = KeystoreMessage.DELETED
                is SigningResult.Fail -> failure = result.reason
            }
            refresh()
        }
    }

    fun setDefault(record: KeystoreRecord) {
        viewModelScope.launch {
            when (val result = withContext(Dispatchers.IO) { vault.setDefault(record.id) }) {
                is SigningResult.Ok -> message = KeystoreMessage.DEFAULT_SET
                is SigningResult.Fail -> failure = result.reason
            }
            refresh()
        }
    }

    fun forgetPassword(record: KeystoreRecord) {
        viewModelScope.launch {
            when (val result = withContext(Dispatchers.IO) { vault.forgetPassword(record.id) }) {
                is SigningResult.Ok -> message = KeystoreMessage.PASSWORD_FORGOTTEN
                is SigningResult.Fail -> failure = result.reason
            }
            refresh()
        }
    }

    fun onPickerUnavailable() {
        message = KeystoreMessage.PICKER_UNAVAILABLE
    }

    fun consumeMessage() {
        message = null
    }

    fun consumeFailure() {
        failure = null
    }

    fun clearFormError() {
        formError = null
    }
}
