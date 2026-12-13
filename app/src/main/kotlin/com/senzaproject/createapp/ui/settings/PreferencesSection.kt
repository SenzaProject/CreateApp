package com.senzaproject.createapp.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.senzaproject.createapp.ui.components.SectionCard
import com.senzaproject.createapp.ui.theme.ThemeMode
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object ThemePrefs {
    private fun prefs(context: Context) = context.getSharedPreferences("tampilan", Context.MODE_PRIVATE)

    fun read(context: Context): ThemeMode =
        ThemeMode.entries.firstOrNull { it.name == prefs(context).getString("tema", null) } ?: ThemeMode.DARK

    fun write(context: Context, mode: ThemeMode) = prefs(context).edit().putString("tema", mode.name).apply()
}

private fun size(dir: File): Long = dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

@Composable
fun PreferencesSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shareDir = remember { File(context.cacheDir, "apk-share") }
    var bytes by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { bytes = withContext(Dispatchers.IO) { size(shareDir) } }

    SectionCard(title = "Tampilan") {
        val current = ThemePrefs.read(context)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(ThemeMode.SYSTEM to "Sistem", ThemeMode.DARK to "Gelap", ThemeMode.LIGHT to "Terang").forEach { (mode, label) ->
                FilterChip(
                    selected = mode == current,
                    onClick = {
                        ThemePrefs.write(context, mode)
                        (context as? Activity)?.recreate()
                    },
                    label = { Text(label) },
                )
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            OutlinedButton(onClick = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.parse("package:" + context.packageName)),
                    )
                }
            }) { Text("Bahasa aplikasi") }
        }
    }

    SectionCard(title = "Penyimpanan dan izin") {
        Text("Cache APK: ${bytes / 1024} KB")
        OutlinedButton(onClick = {
            scope.launch {
                bytes = withContext(Dispatchers.IO) {
                    shareDir.listFiles()?.forEach { it.deleteRecursively() }
                    size(shareDir)
                }
            }
        }) { Text("Bersihkan cache APK") }
        OutlinedButton(onClick = {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName)),
            )
        }) { Text("Kelola izin") }
    }
}
