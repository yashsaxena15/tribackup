package com.tribackup.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.ShizukuManager

@Composable
fun HomeScreen(vm: MainViewModel, onOpenSettings: () -> Unit) {
    val shell by vm.shellState.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    val apps by vm.apps.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val checking by vm.loadingStatuses.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Mode: ${shell.active.label}", style = MaterialTheme.typography.titleLarge)
                if (shell.checking) Text("Checking access…", style = MaterialTheme.typography.bodySmall)
                if (shell.preferenceUnmet) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.error)
                        Text(
                            "  ${shell.preference.label} mode is selected but not available; using ${shell.active.label}.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Capability.entries.forEach { c ->
                    val ok = shell.active.can(c)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Close,
                            contentDescription = null,
                            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(18.dp),
                        )
                        Text("  ${c.label}", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text(
                    "Root: ${if (shell.rootGranted) "granted" else "not available"} · " +
                        "Shizuku: " + when {
                            shell.shizukuGranted -> "ready"
                            shell.shizukuRunning -> "running, needs permission"
                            shell.shizukuInstalled -> "installed, not running"
                            shell.checking -> "checking…"
                            else -> "not installed"
                        },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (shell.shizukuUid >= 0) {
                    Text(
                        "Shizuku runs as " + when (shell.shizukuUid) {
                            0 -> "root"
                            2000 -> "ADB shell"
                            else -> "uid ${shell.shizukuUid}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                shell.error?.let {
                    Text("Problem: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = vm::recheckMode, enabled = !shell.checking) { Text("Check again") }
                    when {
                        shell.active == PrivilegeMode.ROOT -> {} // root does everything Shizuku can
                        shell.shizukuRunning && !shell.shizukuGranted ->
                            Button(onClick = vm::recheckMode) { Text("Grant Shizuku") }
                        shell.shizukuInstalled && !shell.shizukuRunning ->
                            Button(onClick = {
                                ctx.packageManager.getLaunchIntentForPackage(ShizukuManager.SHIZUKU_PACKAGE)
                                    ?.let(ctx::startActivity)
                            }) { Text("Open Shizuku") }
                        !shell.checking && !shell.shizukuInstalled && !shell.shizukuRunning && !shell.rootGranted ->
                            Button(onClick = {
                                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                            }) { Text("Get Shizuku") }
                    }
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Backup location", style = MaterialTheme.typography.titleMedium)
                val where = when {
                    !s.storageConfigured -> "Not set"
                    s.storageType == StorageType.LOCAL -> "Local folder: " + Uri.decode(s.localTreeUri.orEmpty()).substringAfterLast(':')
                    s.storageType == StorageType.TELESTORE -> "TeleStore (Telegram): ${s.telestoreUser} › Home › TriBackup"
                    else -> "WebDAV: ${s.webdavUrl}"
                }
                Text(where, style = MaterialTheme.typography.bodyMedium)
                Text(
                    buildString {
                        append(if (s.compression) "zstd level ${s.compressionLevel}" else "No compression")
                        append(" · ")
                        append(if (s.encryption) "Encrypted" else "Not encrypted")
                        append(" · keep ${s.keepBackups}")
                        if (s.scheduleEnabled) append(" · every ${s.scheduleIntervalHours}h")
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenSettings) { Text("Change") }
                    if (s.storageConfigured) OutlinedButton(onClick = vm::testStorage) { Text("Test") }
                }
            }
        }

        // New apps, and apps updated since their last backup.
        val pending = remember(apps, statuses) {
            apps.filter { statuses[it.packageName]?.latest?.versionCode != it.versionCode }.map { it.packageName }
        }
        Button(
            onClick = { vm.requestBackup(pending) },
            enabled = !progress.running && !checking && pending.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                when {
                    checking -> "Checking existing backups…"
                    apps.isEmpty() -> "Loading apps…"
                    pending.isEmpty() -> "Every app is backed up"
                    else -> "Back up ${pending.size} new or updated apps…"
                }
            )
        }
        OutlinedButton(
            onClick = vm::backupAll,
            enabled = !progress.running && apps.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Back up all ${apps.size} apps…")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Tip: pick individual apps in the Apps tab. Tap an app to see and restore its backups.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.width(0.dp).weight(1f),
            )
        }
    }
}
