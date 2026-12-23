package com.tribackup.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.BuildConfig
import com.tribackup.app.settings.ModePreference
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.Capability

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val shell by vm.shellState.collectAsStateWithLifecycle()
    val mode = shell.active
    var showPassword by remember { mutableStateOf(false) }
    var showWebDav by remember { mutableStateOf(false) }
    var showTeleStore by remember { mutableStateOf(false) }
    var showInterval by remember { mutableStateOf(false) }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(vm::setLocalFolder)
    }

    LazyColumn(Modifier.fillMaxWidth()) {
        item { Section("Mode") }
        ModePreference.entries.forEach { p ->
            item(key = "mode_$p") {
                RadioRow(p.label, p.description, s.mode == p) { vm.update { it.copy(mode = p) } }
            }
        }

        item { Section("What to back up") }
        item { SwitchRow("APK files", "Base and split APKs", s.backupApk) { v -> vm.update { it.copy(backupApk = v) } } }
        item {
            SwitchRow("App data", needs(mode.can(Capability.APP_DATA), "Needs root"), s.backupData) { v ->
                vm.update { it.copy(backupData = v) }
            }
        }
        item {
            SwitchRow("External data (Android/data)", needs(mode.can(Capability.EXTERNAL_DATA), "Needs ADB or root"), s.backupExtData) { v ->
                vm.update { it.copy(backupExtData = v) }
            }
        }
        item {
            SwitchRow("Expansion files (Android/obb)", needs(mode.can(Capability.OBB), "Needs ADB or root"), s.backupObb) { v ->
                vm.update { it.copy(backupObb = v) }
            }
        }
        item { SwitchRow("Runtime permissions", "Re-granted on restore in ADB or root mode", s.backupPermissions) { v -> vm.update { it.copy(backupPermissions = v) } } }
        item { SwitchRow("Show system apps", null, s.includeSystemApps) { v -> vm.update { it.copy(includeSystemApps = v) } } }
        item { SwitchRow("Skip cache folders", "Leaves out cache and code_cache", s.excludeCache) { v -> vm.update { it.copy(excludeCache = v) } } }
        item { SwitchRow("Stop app before backup", "Avoids saving data mid-write. Automatic backups never stop apps", s.stopAppBeforeBackup) { v -> vm.update { it.copy(stopAppBeforeBackup = v) } } }

        item { Section("Archive") }
        item { SwitchRow("Compression (zstd)", null, s.compression) { v -> vm.update { it.copy(compression = v) } } }
        if (s.compression) item {
            SliderRow("Compression level", s.compressionLevel, 1..19, "Higher = smaller but slower") { v ->
                vm.update { it.copy(compressionLevel = v) }
            }
        }
        item {
            SwitchRow("Encryption", if (s.hasPassword) "AES-256-GCM, applies to data archives" else "Set a password to enable", s.encryption) { v ->
                if (v && !s.hasPassword) showPassword = true else vm.update { it.copy(encryption = v) }
            }
        }
        item { ClickRow(if (s.hasPassword) "Change encryption password" else "Set encryption password", null) { showPassword = true } }
        item {
            SliderRow("Backups to keep per app", s.keepBackups, 1..10, null) { v -> vm.update { it.copy(keepBackups = v) } }
        }

        item { Section("Backup location") }
        item { RadioRow("Local folder", "Internal storage, SD card or USB drive", s.storageType == StorageType.LOCAL) { vm.update { it.copy(storageType = StorageType.LOCAL) } } }
        item { RadioRow("WebDAV", "Nextcloud, ownCloud, NAS or any WebDAV server", s.storageType == StorageType.WEBDAV) { vm.update { it.copy(storageType = StorageType.WEBDAV) } } }
        item {
            RadioRow("TeleStore (Telegram)", "Straight to your own Telegram, shown in TeleStore under Home › TriBackup", s.storageType == StorageType.TELESTORE) {
                vm.update { it.copy(storageType = StorageType.TELESTORE) }
                if (s.telestoreTokenSealed == null) showTeleStore = true
            }
        }
        when (s.storageType) {
            StorageType.LOCAL -> item {
                ClickRow("Choose folder", s.localTreeUri?.let { Uri.decode(it).substringAfterLast(':').ifEmpty { "Root" } } ?: "Not set") {
                    pickFolder.launch(null)
                }
            }
            StorageType.WEBDAV -> item {
                ClickRow("WebDAV server", s.webdavUrl.ifBlank { "Not set" }) { showWebDav = true }
            }
            StorageType.TELESTORE -> item {
                ClickRow("TeleStore account", if (s.telestoreTokenSealed != null) "${s.telestoreUser} · Telegram sign-in" else "Not signed in") { showTeleStore = true }
            }
        }
        item { ClickRow("Test connection", null, vm::testStorage) }

        item { Section("Schedule") }
        item { SwitchRow("Automatic backups", "Backs up all apps in the background", s.scheduleEnabled) { v -> vm.update { it.copy(scheduleEnabled = v) } } }
        if (s.scheduleEnabled) {
            item { ClickRow("Repeat every", intervalLabel(s.scheduleIntervalHours)) { showInterval = true } }
            item { SwitchRow("Only while charging", null, s.scheduleRequireCharging) { v -> vm.update { it.copy(scheduleRequireCharging = v) } } }
            item { SwitchRow("Only on Wi-Fi", "For WebDAV and TeleStore uploads", s.scheduleRequireUnmetered) { v -> vm.update { it.copy(scheduleRequireUnmetered = v) } } }
            item { SwitchRow("Skip unchanged apps", "When only APKs are backed up, skip apps with no new version", s.scheduleSkipUnchanged) { v -> vm.update { it.copy(scheduleSkipUnchanged = v) } } }
        }

        item { Section("Restore") }
        item { SwitchRow("Allow downgrade", "Install older versions over newer ones (ADB/root)", s.restoreAllowDowngrade) { v -> vm.update { it.copy(restoreAllowDowngrade = v) } } }
        item { SwitchRow("Install as Play Store", "Lets the Play Store update restored apps (ADB/root)", s.restoreAsPlayStore) { v -> vm.update { it.copy(restoreAsPlayStore = v) } } }
        item { SwitchRow("Restore permissions", null, s.restorePermissions) { v -> vm.update { it.copy(restorePermissions = v) } } }

        item { Section("About") }
        item { ClickRow("TriBackup ${BuildConfig.VERSION_NAME}", "Open source, GPL-3.0", null) }
    }

    if (showPassword) PasswordDialog(onDismiss = { showPassword = false }) { pw ->
        showPassword = false
        vm.setEncryptionPassword(pw)
    }
    if (showWebDav) WebDavDialog(s.webdavUrl, s.webdavUser, onDismiss = { showWebDav = false }) { url, user, pw ->
        showWebDav = false
        vm.setWebDav(url, user, pw)
    }
    if (showTeleStore) TeleStoreScreen(vm, onClose = { showTeleStore = false })
    if (showInterval) {
        val options = listOf(6, 12, 24, 48, 72, 168)
        AlertDialog(
            onDismissRequest = { showInterval = false },
            title = { Text("Repeat every") },
            text = {
                Column {
                    options.forEach { h ->
                        RadioRow(intervalLabel(h), null, s.scheduleIntervalHours == h) {
                            showInterval = false
                            vm.update { it.copy(scheduleIntervalHours = h) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showInterval = false }) { Text("Close") } },
        )
    }
}

private fun needs(available: Boolean, why: String): String? = if (available) null else "$why — skipped in the current mode"

private fun intervalLabel(h: Int) = when {
    h % 168 == 0 -> "${h / 168} week" + if (h / 168 > 1) "s" else ""
    h % 24 == 0 -> "${h / 24} day" + if (h / 24 > 1) "s" else ""
    else -> "$h hours"
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun RadioRow(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun ClickRow(title: String, subtitle: String?, onClick: (() -> Unit)?) {
    val mod = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Column(mod.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun SliderRow(title: String, value: Int, range: IntRange, subtitle: String?, onCommit: (Int) -> Unit) {
    var local by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("$title: ${local.toInt()}", style = MaterialTheme.typography.bodyLarge)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onCommit(local.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = range.last - range.first - 1,
        )
    }
}

@Composable
private fun PasswordDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val valid = pw.length >= 6 && pw == confirm
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encryption password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(pw, { pw = it }, label = { Text("Password (min 6)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(confirm, { confirm = it }, label = { Text("Confirm") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Text(
                    "If you forget this password, encrypted backups can't be restored. Older backups keep the password they were made with.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(pw) }, enabled = valid) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun WebDavDialog(url0: String, user0: String, onDismiss: () -> Unit, onSave: (String, String, String?) -> Unit) {
    var url by remember { mutableStateOf(url0) }
    var user by remember { mutableStateOf(user0) }
    var pw by remember { mutableStateOf("") }
    val valid = url.startsWith("http://") || url.startsWith("https://")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("WebDAV server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(url, { url = it }, label = { Text("URL") }, singleLine = true,
                    placeholder = { Text("https://cloud.example.com/remote.php/dav/files/me/") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(user, { user = it }, label = { Text("Username") }, singleLine = true)
                OutlinedTextField(pw, { pw = it }, label = { Text(if (url0.isBlank()) "Password" else "Password (blank = keep)") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            }
        },
        confirmButton = { TextButton(onClick = { onSave(url, user, pw.ifEmpty { null }) }, enabled = valid) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
