package com.tribackup.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.AppEntry
import com.tribackup.app.backup.BackupEngine
import com.tribackup.app.backup.BackupRef
import com.tribackup.app.backup.PartSizes
import com.tribackup.app.backup.PartType
import com.tribackup.app.backup.RestoreOptions
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode

/** One app: what it has on the phone, a backup button, and its existing backups. */
@Composable
fun AppDetailScreen(d: MainViewModel.Detail, vm: MainViewModel) {
    val shell by vm.shellState.collectAsStateWithLifecycle()
    val mode = shell.active
    var restoring by remember { mutableStateOf<BackupRef?>(null) }
    var deleting by remember { mutableStateOf<BackupRef?>(null) }

    BackHandler(onBack = vm::closeDetail)

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconButton(onClick = vm::closeDetail) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                if (d.app != null) AppIcon(d.packageName)
                Column(Modifier.weight(1f)) {
                    Text(d.label, style = MaterialTheme.typography.titleLarge)
                    Text(d.packageName, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item {
            if (d.app != null) OnDeviceCard(d.app, d.sizes, mode) { vm.requestBackup(listOf(d.packageName)) }
            else Text("Not installed on this phone. You can restore it from a backup below.")
        }
        item { Text("Backups (${d.backups.size})", style = MaterialTheme.typography.titleMedium) }
        when {
            d.error != null -> item { Text(d.error, color = MaterialTheme.colorScheme.error) }
            d.loading && d.backups.isEmpty() -> item { CircularProgressIndicator() }
            d.backups.isEmpty() -> item { Text("No backups yet.") }
        }
        items(d.backups, key = { it.id }) { ref ->
            BackupCard(ref, d.app, onRestore = { restoring = ref }, onDelete = { deleting = ref })
        }
    }

    restoring?.let { ref ->
        RestoreDialog(ref, mode, onDismiss = { restoring = null }) { opts ->
            restoring = null
            vm.restore(ref, opts)
        }
    }
    deleting?.let { ref ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this backup?") },
            text = { Text("This can't be undone.") },
            confirmButton = { TextButton(onClick = { deleting = null; vm.deleteBackup(ref) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun OnDeviceCard(app: AppEntry, sizes: PartSizes?, mode: PrivilegeMode, onBackup: () -> Unit) {
    val ctx = LocalContext.current

    @Composable
    fun part(label: String, bytes: Long?, allowed: Boolean, needs: String) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f))
            Text(
                when {
                    !allowed -> needs
                    sizes == null -> "Checking…"
                    bytes == null -> "Nothing to back up"
                    else -> formatSize(ctx, bytes)
                },
                color = if (bytes != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
            )
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("On this phone", style = MaterialTheme.typography.titleMedium)
            Text(
                "Version ${app.versionName ?: app.versionCode} · updated ${formatTime(ctx, app.lastUpdateTime)}",
                style = MaterialTheme.typography.bodySmall,
            )
            part("App (APK)", sizes?.apk, true, "")
            part("App data", sizes?.data, mode.can(Capability.APP_DATA), "Needs root")
            part("External data", sizes?.externalData, mode.can(Capability.EXTERNAL_DATA), "Needs ADB or root")
            part("Expansion files (OBB)", sizes?.obb, mode.can(Capability.OBB), "Needs ADB or root")
            Button(onClick = onBackup, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("Back up…") }
        }
    }
}

@Composable
private fun BackupCard(ref: BackupRef, app: AppEntry?, onRestore: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val m = ref.meta
    val contents = buildList {
        if (m.apks.isNotEmpty()) add("APK" + if (m.apks.size > 1) " +${m.apks.size - 1} splits" else "")
        m.parts.forEach { add("${it.type.label} (${formatSize(ctx, it.size)})") }
        if (m.permissions.isNotEmpty()) add("${m.permissions.size} permissions")
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatTime(ctx, m.timestamp), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (m.encrypted) Icon(Icons.Filled.Lock, "Encrypted", Modifier.size(16.dp))
            }
            Text(
                "Version ${m.versionName ?: m.versionCode}" +
                    (if (app?.versionCode == m.versionCode) " (installed)" else "") +
                    " · ${formatSize(ctx, m.sizeBytes)} · ${m.mode.lowercase()} mode",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(contents.joinToString(", "), style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = onRestore) { Text("Restore…") }
                TextButton(onClick = onDelete) { Text("Delete") }
            }
        }
    }
}

@Composable
private fun RestoreDialog(ref: BackupRef, mode: PrivilegeMode, onDismiss: () -> Unit, onConfirm: (RestoreOptions) -> Unit) {
    val m = ref.meta
    val ctx = LocalContext.current
    val phoneMayPrompt = remember { BackupEngine.phoneMayPrompt(ctx, m.packageName) }
    val types = m.parts.map { it.type }.toSet()
    val hasData = PartType.DATA in types || PartType.DE_DATA in types
    var apk by remember { mutableStateOf(m.apks.isNotEmpty()) }
    var data by remember { mutableStateOf(hasData && mode.can(Capability.APP_DATA)) }
    var ext by remember { mutableStateOf(PartType.EXTERNAL_DATA in types && mode.can(Capability.EXTERNAL_DATA)) }
    var obb by remember { mutableStateOf(PartType.OBB in types && mode.can(Capability.OBB)) }
    var perms by remember { mutableStateOf(m.permissions.isNotEmpty() && mode.can(Capability.PERMISSIONS)) }

    @Composable
    fun option(label: String, value: Boolean, available: Boolean, why: String, set: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = value && available, onCheckedChange = set, enabled = available)
            Column {
                Text(label)
                if (!available) Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Restore ${m.label}") },
        text = {
            Column {
                option("App (APK)", apk, m.apks.isNotEmpty(), "Not in this backup") { apk = it }
                option("App data", data, hasData && mode.can(Capability.APP_DATA), if (!hasData) "Not in this backup" else "Needs root") { data = it }
                option("External data", ext, PartType.EXTERNAL_DATA in types && mode.can(Capability.EXTERNAL_DATA), if (PartType.EXTERNAL_DATA !in types) "Not in this backup" else "Needs ADB or root") { ext = it }
                option("OBB files", obb, PartType.OBB in types && mode.can(Capability.OBB), if (PartType.OBB !in types) "Not in this backup" else "Needs ADB or root") { obb = it }
                option("Permissions", perms, m.permissions.isNotEmpty() && mode.can(Capability.PERMISSIONS), if (m.permissions.isEmpty()) "None saved" else "Needs ADB or root") { perms = it }
                if (mode == PrivilegeMode.NORMAL && apk) {
                    Text("Android will ask you to confirm the install.", style = MaterialTheme.typography.bodySmall)
                }
                if (mode == PrivilegeMode.ADB && apk && phoneMayPrompt) {
                    Text(
                        "Your phone may ask before it installs a new app. Tap Install within about 10 seconds.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(RestoreOptions(apk, data, ext, obb, perms)) }, enabled = apk || data || ext || obb || perms) {
                Text("Restore")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
