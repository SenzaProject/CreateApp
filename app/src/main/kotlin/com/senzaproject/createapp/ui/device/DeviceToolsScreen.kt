package com.senzaproject.createapp.ui.device

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.senzaproject.createapp.apk.ApkInfo
import com.senzaproject.createapp.apk.ApkInfoReader
import com.senzaproject.createapp.apk.ApkIntents
import com.senzaproject.createapp.domain.device.Compatibility
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Picked(val file: File, val info: ApkInfo, val problems: List<String>)

private fun load(context: Context, uri: Uri): Picked? = runCatching {
    val file = File(context.cacheDir, "apk-share/uji.apk").apply { parentFile?.mkdirs() }
    context.contentResolver.openInputStream(uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
    val info = ApkInfoReader.read(context, file) ?: return@runCatching null
    val abis = ZipFile(file).use { zip ->
        zip.entries().asSequence().map { it.name }.filter { it.startsWith("lib/") }
            .map { it.split("/")[1] }.toSet()
    }
    Picked(file, info, Compatibility.problems(info.minSdk, Build.VERSION.SDK_INT, abis, Build.SUPPORTED_ABIS.toList()))
}.getOrNull()

@Composable
fun DeviceToolsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val metrics = context.resources.displayMetrics
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<Picked?>(null) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            picked = null
            picked = withContext(Dispatchers.IO) { load(context, uri) }
            note = if (picked == null) "APK tidak bisa dibaca." else ""
            busy = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(onClick = onBack) { Text("Kembali") }
        Text("Alat Perangkat", style = MaterialTheme.typography.titleLarge)
        Text("${Build.MANUFACTURER} ${Build.MODEL}")
        Text("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        Text("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
        Text("Jendela: ${config.screenWidthDp} x ${config.screenHeightDp} dp, ${metrics.densityDpi} dpi")
        Text("Orientasi: " + if (config.screenWidthDp > config.screenHeightDp) "lanskap" else "potret")

        Button(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text("Pilih APK untuk diuji") }

        picked?.let { apk ->
            Text("${apk.info.label ?: apk.info.packageName} ${apk.info.versionName.orEmpty()}")
            Text(apk.info.packageName)
            if (apk.problems.isEmpty()) Text("Tidak ada masalah kompatibilitas yang terdeteksi.")
            apk.problems.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(enabled = apk.problems.isEmpty(), onClick = {
                note = runCatching {
                    if (ApkIntents.canRequestInstalls(context)) {
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apk.file)
                        context.startActivity(ApkIntents.install(uri))
                        ""
                    } else {
                        context.startActivity(ApkIntents.unknownSourcesSettings(context))
                        "Izinkan pemasangan, lalu tekan Pasang lagi."
                    }
                }.getOrElse { "Pemasang tidak bisa dibuka." }
            }) { Text("Pasang") }
            OutlinedButton(onClick = {
                val launch = context.packageManager.getLaunchIntentForPackage(apk.info.packageName)
                note = if (launch == null) "Aplikasi belum terpasang atau tidak punya layar utama." else {
                    runCatching { context.startActivity(launch); "" }.getOrElse { "Gagal membuka aplikasi." }
                }
            }) { Text("Jalankan") }
        }
        if (note.isNotEmpty()) Text(note)
        Text("Screenshot: gunakan tombol Power + Volume bawah.", style = MaterialTheme.typography.bodySmall)
    }
}
