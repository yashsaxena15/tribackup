package com.tribackup.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.BuildConfig
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.ModePreference
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.ShellManager
import com.tribackup.app.shell.ShizukuManager

internal enum class SettingsPage(val title: String) {
    PLACE("Where backups go"),
    TAG("Phone tag"),
    CONTENT("What gets saved"),
    SCHEDULE("Automatic backups"),
    PASSWORD("Password"),
    ACCESS("Access"),
    RESTORE("Restoring"),
    ADVANCED("Advanced"),
    ABOUT("About"),
}

private typealias Change = ((AppSettings) -> AppSettings) -> Unit

/** The list of settings pages. Each row says what is chosen now. */
@Composable
internal fun SettingsList(s: AppSettings, mode: PrivilegeMode, onOpen: (SettingsPage) -> Unit) {
    val saved = buildList {
        if (s.backupApk) add("apps")
        if (s.backupData && mode.can(Capability.APP_DATA)) add("app data")
        if (s.backupExtData && mode.can(Capability.EXTERNAL_DATA)) add("files")
        if (s.backupObb && mode.can(Capability.OBB)) add("game files")
        if (s.backupPermissions) add("permissions")
    }.joinToString(", ").replaceFirstChar { it.uppercase() }.ifEmpty { "Nothing" }

    @Composable
    fun row(p: SettingsPage, note: String, icon: ImageVector) =
        NavRow(p.title, note, icon) { onOpen(p) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Settings",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp).semantics { heading() },
        )
        SectionLabel("Your backups")
        GroupCard {
            row(SettingsPage.PLACE, if (s.storageConfigured) placeName(s) else "Not chosen yet", placeIcon(s.storageType))
            RowDivider()
            row(SettingsPage.TAG, s.phoneTag, AppIcons.Tag)
            RowDivider()
            row(SettingsPage.CONTENT, saved, AppIcons.Box)
            RowDivider()
            row(SettingsPage.SCHEDULE, if (s.scheduleEnabled) intervalLabel(s.scheduleIntervalHours) else "Off", AppIcons.Clock)
            RowDivider()
            row(SettingsPage.PASSWORD, if (s.encryption) "On" else "Off", AppIcons.Lock)
        }
        SectionLabel("This app")
        GroupCard {
            row(SettingsPage.ACCESS, accessTitle(mode), AppIcons.Key)
            RowDivider()
            row(SettingsPage.RESTORE, "Older versions, Play Store updates", AppIcons.Restore)
            RowDivider()
            row(SettingsPage.ADVANCED, "Compression, backups to keep, cache", AppIcons.Tune)
            RowDivider()
            row(SettingsPage.ABOUT, "Version ${BuildConfig.VERSION_NAME}", AppIcons.Info)
        }
    }
}

@Composable
internal fun SettingsPageScreen(vm: MainViewModel, page: SettingsPage, onBack: () -> Unit) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val shell by vm.shellState.collectAsStateWithLifecycle()
    when (page) {
        SettingsPage.PLACE -> PlacePage(vm, s, onBack)
        SettingsPage.TAG -> TagPage(vm, s, onBack)
        SettingsPage.CONTENT -> ContentPage(s, shell.active, onBack, vm::update)
        SettingsPage.SCHEDULE -> SchedulePage(s, onBack, vm::update)
        SettingsPage.PASSWORD -> PasswordPage(s, onBack, vm::update, vm::setEncryptionPassword)
        SettingsPage.ACCESS -> AccessPage(shell, s.mode, onBack, vm::recheckMode) { p -> vm.update { it.copy(mode = p) } }
        SettingsPage.RESTORE -> RestorePage(s, onBack, vm::update)
        SettingsPage.ADVANCED -> AdvancedPage(s, onBack, vm::update)
        SettingsPage.ABOUT -> Page(page.title, onBack) {
            GroupCard(padding = PaddingValues(16.dp), spacing = Arrangement.spacedBy(4.dp)) {
                Text("TriBackup ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
                Note("Open source, GPL-3.0")
            }
        }
    }
}

/** The folder picker, server form and Telegram sign-in, shared by the setup and the settings page. */
internal class PlaceActions(val folder: () -> Unit, val server: () -> Unit, val telegram: () -> Unit) {
    fun open(place: StorageType) = when (place) {
        StorageType.LOCAL -> folder()
        StorageType.WEBDAV -> server()
        StorageType.TELESTORE -> telegram()
    }
}

@Composable
internal fun rememberPlaceActions(vm: MainViewModel, s: AppSettings, makeUsual: Boolean): PlaceActions {
    var showWebDav by remember { mutableStateOf(false) }
    var showTeleStore by remember { mutableStateOf(false) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { vm.setLocalFolder(it, makeUsual) }
    }
    if (showWebDav) WebDavDialog(s.webdavUrl, s.webdavUser, onDismiss = { showWebDav = false }) { url, user, pw ->
        showWebDav = false
        vm.setWebDav(url, user, pw, makeUsual)
    }
    if (showTeleStore) TeleStoreScreen(vm, makeUsual, onClose = { showTeleStore = false })
    return PlaceActions({ pickFolder.launch(null) }, { showWebDav = true }, { showTeleStore = true })
}

@Composable
private fun PlacePage(vm: MainViewModel, s: AppSettings, onBack: () -> Unit) {
    val open = rememberPlaceActions(vm, s, makeUsual = true)
    PlacePageContent(s, open, onBack, vm::testStorage, vm::update)
}

@Composable
internal fun PlacePageContent(s: AppSettings, open: PlaceActions, onBack: () -> Unit, onTest: () -> Unit, change: Change) {
    Page(SettingsPage.PLACE.title, onBack) {
        SectionLabel("Usual place for new backups")
        GroupCard {
            listOf(
                StorageType.TELESTORE to "Your own account, through your TeleStore server",
                StorageType.LOCAL to "A folder, SD card or USB drive. Lost if the phone is lost",
                StorageType.WEBDAV to "Nextcloud, NAS or any WebDAV server",
            ).forEachIndexed { i, (p, note) ->
                if (i > 0) RowDivider()
                RadioRow(placeTitle(p), note, s.storageType == p) {
                    // Setting it up makes it the usual place; leaving that halfway changes nothing.
                    if (s.isConfigured(p)) change { it.copy(storageType = p) } else open.open(p)
                }
            }
        }
        GroupCard {
            when (s.storageType) {
                StorageType.LOCAL -> NavRow("Folder", folderName(s) ?: "Not chosen yet", onClick = open.folder)
                StorageType.WEBDAV -> NavRow("Server", s.webdavUrl.ifBlank { "Not set up yet" }, onClick = open.server)
                StorageType.TELESTORE -> NavRow(
                    "Telegram sign-in",
                    if (s.telestoreTokenSealed != null) "TeleStore account ${s.telestoreUser}" else "Not signed in",
                    onClick = open.telegram,
                )
            }
            if (s.storageConfigured) {
                RowDivider()
                NavRow("Test it", "Saves a small file and deletes it again", showArrow = false, onClick = onTest)
            }
        }
        Note("Automatic backups go here. When you start a backup yourself, you can pick another place. The app shows your backups from every place you set up.", Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
internal fun ContentPage(s: AppSettings, mode: PrivilegeMode, onBack: () -> Unit, change: Change) {
    fun note(c: Capability, needs: String, text: String) = if (mode.can(c)) text else "$needs, so it's skipped on this phone"
    Page(SettingsPage.CONTENT.title, onBack) {
        GroupCard {
            SwitchRow("Apps", "So they can be installed again", s.backupApk) { v -> change { it.copy(backupApk = v) } }
            RowDivider()
            SwitchRow("App data", note(Capability.APP_DATA, "Needs root", "Logins, settings and history"), s.backupData) { v -> change { it.copy(backupData = v) } }
            RowDivider()
            SwitchRow("Files", note(Capability.EXTERNAL_DATA, "Needs Shizuku or root", "Media and downloads. Can be large"), s.backupExtData) { v -> change { it.copy(backupExtData = v) } }
            RowDivider()
            SwitchRow("Game files", note(Capability.OBB, "Needs Shizuku or root", "Extra downloads of large games"), s.backupObb) { v -> change { it.copy(backupObb = v) } }
            RowDivider()
            SwitchRow("Permissions", "What you allowed each app to use", s.backupPermissions) { v -> change { it.copy(backupPermissions = v) } }
        }
        GroupCard {
            SwitchRow("Include system apps", "Apps that came with the phone", s.includeSystemApps) { v -> change { it.copy(includeSystemApps = v) } }
        }
        Note("Automatic backups use these. When you start a backup yourself, you can still change them.", Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
internal fun SchedulePage(s: AppSettings, onBack: () -> Unit, change: Change) {
    var pick by remember { mutableStateOf(false) }
    Page(SettingsPage.SCHEDULE.title, onBack) {
        GroupCard {
            SwitchRow("Back up automatically", if (s.storageConfigured) "All your apps, to ${placeInSentence(s.storageType)}" else "All your apps, in the background", s.scheduleEnabled) { v -> change { it.copy(scheduleEnabled = v) } }
        }
        if (s.scheduleEnabled) {
            if (!s.storageConfigured) Note("Choose where backups go first.", Modifier.padding(horizontal = 4.dp), LocalStatusColors.current.updated)
            GroupCard {
                NavRow("How often", intervalLabel(s.scheduleIntervalHours)) { pick = true }
                RowDivider()
                SwitchRow("Only while charging", null, s.scheduleRequireCharging) { v -> change { it.copy(scheduleRequireCharging = v) } }
                if (s.storageType != StorageType.LOCAL) {
                    RowDivider()
                    SwitchRow("Only on Wi-Fi", "Saves your mobile data", s.scheduleRequireUnmetered) { v -> change { it.copy(scheduleRequireUnmetered = v) } }
                }
                RowDivider()
                SwitchRow("Skip unchanged apps", "Only works when just the apps are saved, without their data", s.scheduleSkipUnchanged) { v -> change { it.copy(scheduleSkipUnchanged = v) } }
            }
            Note("With app data on, every app is saved again each time. Once a week uses less space.", Modifier.padding(horizontal = 4.dp))
        }
    }
    if (pick) AlertDialog(
        onDismissRequest = { pick = false },
        title = { Text("How often") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf(6, 12, 24, 48, 72, 168).forEach { h ->
                    RadioRow(intervalLabel(h), null, s.scheduleIntervalHours == h, 0) {
                        pick = false
                        change { it.copy(scheduleIntervalHours = h) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { pick = false }) { Text("Close") } },
    )
}

@Composable
internal fun PasswordPage(s: AppSettings, onBack: () -> Unit, change: Change, onSave: (String) -> Unit) {
    var ask by remember { mutableStateOf(false) }
    Page(SettingsPage.PASSWORD.title, onBack) {
        GroupCard {
            SwitchRow("Lock app data with a password", "Applies to new backups", s.encryption) { v ->
                if (v && !s.hasPassword) ask = true else change { it.copy(encryption = v) }
            }
            if (s.hasPassword) {
                RowDivider()
                NavRow("Change password", null) { ask = true }
            }
        }
        Note(
            "Logins, settings and files are locked. The apps themselves aren't, because they hold nothing private.\n\n" +
                "Write the password down: without it, locked backups can't be opened by anyone.",
            Modifier.padding(horizontal = 4.dp),
        )
    }
    if (ask) PasswordDialog(onDismiss = { ask = false }) { pw ->
        ask = false
        onSave(pw)
    }
}

@Composable
internal fun AccessPage(
    shell: ShellManager.State,
    preference: ModePreference,
    onBack: () -> Unit,
    onCheck: () -> Unit,
    onPick: (ModePreference) -> Unit,
) {
    val ctx = LocalContext.current
    val c = LocalStatusColors.current
    Page(SettingsPage.ACCESS.title, onBack) {
        GroupCard(padding = PaddingValues(20.dp), spacing = Arrangement.spacedBy(12.dp)) {
            Text(if (shell.checking) "Checking access…" else accessTitle(shell.active), style = MaterialTheme.typography.headlineSmall)
            if (shell.preferenceUnmet) Note("${shell.preference.label} was chosen but isn't working, so TriBackup uses less access.", color = c.updated)
            listOf(
                Capability.APK to "Save and restore apps",
                Capability.SILENT_INSTALL to "Install without asking for each app",
                Capability.PERMISSIONS to "Give permissions back",
                Capability.EXTERNAL_DATA to "Files and game files",
                Capability.APP_DATA to "App data, such as logins",
            ).forEach { (cap, label) ->
                val ok = shell.active.can(cap)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(
                        if (ok) AppIcons.Check else AppIcons.Close, if (ok) "Yes" else "No", Modifier.size(20.dp),
                        tint = if (ok) c.safe else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(label, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            shell.error?.let { Note("Problem: $it", color = MaterialTheme.colorScheme.error) }
            when {
                shell.checking || shell.active == PrivilegeMode.ROOT -> {} // root does everything Shizuku can
                shell.shizukuRunning && !shell.shizukuGranted -> {
                    Note("Shizuku is running. Allow TriBackup to use it.")
                    MainButton("Allow in Shizuku", onClick = onCheck)
                }
                shell.shizukuInstalled && !shell.shizukuRunning -> {
                    Note("Shizuku is installed but not running. Open it and tap Start.")
                    MainButton("Open Shizuku") {
                        ctx.packageManager.getLaunchIntentForPackage(ShizukuManager.SHIZUKU_PACKAGE)?.let(ctx::startActivity)
                    }
                }
                !shell.shizukuInstalled && !shell.shizukuRunning -> {
                    Note("Want to save more? The free app Shizuku gives TriBackup extra access, without root.")
                    MainButton("Get Shizuku") {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                    }
                }
            }
            SecondButton("Check again", enabled = !shell.checking, onClick = onCheck)
        }
        SectionLabel("Which access to use")
        GroupCard {
            ModePreference.entries.forEachIndexed { i, p ->
                if (i > 0) RowDivider()
                val note = when (p) {
                    ModePreference.AUTO -> "The most this phone allows. Best for most people"
                    ModePreference.ROOT -> "Everything, including app data"
                    ModePreference.ADB -> "Everything except app data. No root needed"
                    ModePreference.NORMAL -> "Only the apps. Android asks before each install"
                }
                RadioRow(if (p == ModePreference.NORMAL) "Basic" else p.label, note, preference == p) { onPick(p) }
            }
        }
    }
}

@Composable
internal fun RestorePage(s: AppSettings, onBack: () -> Unit, change: Change) {
    Page(SettingsPage.RESTORE.title, onBack) {
        GroupCard {
            SwitchRow("Restore permissions", "Give apps back what you had allowed", s.restorePermissions) { v -> change { it.copy(restorePermissions = v) } }
            RowDivider()
            SwitchRow("Allow older versions", "Install a backup over a newer version", s.restoreAllowDowngrade) { v -> change { it.copy(restoreAllowDowngrade = v) } }
            RowDivider()
            SwitchRow("Install as Play Store", "Lets the Play Store update restored apps", s.restoreAsPlayStore) { v -> change { it.copy(restoreAsPlayStore = v) } }
        }
        Note("These need Shizuku or root.", Modifier.padding(horizontal = 4.dp))
    }
}

@Composable
internal fun AdvancedPage(s: AppSettings, onBack: () -> Unit, change: Change) {
    Page(SettingsPage.ADVANCED.title, onBack) {
        GroupCard {
            SliderRow("Backups to keep for each app", s.keepBackups, 1..10, "This phone's older ones are deleted") { v -> change { it.copy(keepBackups = v) } }
        }
        GroupCard {
            SwitchRow("Compression", "Makes backups smaller (zstd)", s.compression) { v -> change { it.copy(compression = v) } }
            if (s.compression) {
                RowDivider()
                SliderRow("Compression level", s.compressionLevel, 1..19, "Higher is smaller but slower") { v -> change { it.copy(compressionLevel = v) } }
            }
        }
        GroupCard {
            SwitchRow("Skip temporary files", "Leaves out each app's cache", s.excludeCache) { v -> change { it.copy(excludeCache = v) } }
            RowDivider()
            SwitchRow("Stop app before backup", "Avoids saving data mid-write. Automatic backups never stop apps", s.stopAppBeforeBackup) { v -> change { it.copy(stopAppBeforeBackup = v) } }
        }
    }
}

internal fun intervalLabel(h: Int) = when (h) {
    24 -> "Every day"
    168 -> "Every week"
    else -> if (h % 24 == 0) "Every ${h / 24} days" else "Every $h hours"
}

@Composable
private fun SliderRow(title: String, value: Int, range: IntRange, subtitle: String?, onCommit: (Int) -> Unit) {
    var local by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("$title: ${local.toInt()}", style = MaterialTheme.typography.bodyLarge)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
internal fun PasswordDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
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
        title = { Text("My own server (WebDAV)") },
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
