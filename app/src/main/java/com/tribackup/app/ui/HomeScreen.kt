package com.tribackup.app.ui

import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.AppEntry
import com.tribackup.app.backup.BackupStatus
import com.tribackup.app.backup.Operations
import com.tribackup.app.backup.PhoneData
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.ShellManager

internal enum class BackupHealth { SAFE, UPDATED, NONE }

internal fun health(app: AppEntry, status: BackupStatus?): BackupHealth = when {
    status?.mine == null -> BackupHealth.NONE
    status.mine.versionCode != app.versionCode -> BackupHealth.UPDATED
    else -> BackupHealth.SAFE
}

internal fun countApps(n: Int) = if (n == 1) "1 app" else "$n apps"

/** For the middle of a sentence, such as "Backed up yesterday". */
internal fun timeAgo(time: Long): String {
    val now = System.currentTimeMillis()
    if (now - time in 0 until DateUtils.MINUTE_IN_MILLIS) return "just now"
    return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString().replace("Yesterday", "yesterday")
}

/** Where backups go, in the words used on Home and in Settings. */
internal fun placeName(s: AppSettings): String = when (s.storageType) {
    StorageType.LOCAL -> folderName(s)?.let { "Folder: $it" } ?: "This phone"
    StorageType.WEBDAV -> "My server"
    StorageType.TELESTORE -> "Telegram"
}

internal fun folderName(s: AppSettings): String? =
    s.localTreeUri?.let { Uri.decode(it).substringAfterLast(':').ifEmpty { "Whole storage" } }

@Composable
internal fun HomeScreen(
    vm: MainViewModel,
    onOpen: (SettingsPage) -> Unit,
    onChooseApps: () -> Unit,
    onOpenProgress: () -> Unit,
    onPhoneData: (PhoneData) -> Unit,
) {
    val shell by vm.shellState.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    val apps by vm.apps.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val checking by vm.loadingStatuses.collectAsStateWithLifecycle()
    val progress by vm.progress.collectAsStateWithLifecycle()
    HomeContent(shell, s, apps, statuses, checking, progress, vm::requestBackup, onOpen, onChooseApps, onOpenProgress, onPhoneData)
}

@Composable
internal fun HomeContent(
    shell: ShellManager.State,
    s: AppSettings,
    apps: List<AppEntry>,
    statuses: Map<String, BackupStatus>,
    checking: Boolean,
    progress: Operations.Progress,
    onBackup: (List<String>) -> Unit,
    onOpen: (SettingsPage) -> Unit,
    onChooseApps: () -> Unit,
    onOpenProgress: () -> Unit,
    onPhoneData: (PhoneData) -> Unit,
) {
    val byHealth = remember(apps, statuses) { apps.groupBy { health(it, statuses[it.packageName]) } }
    val updated = byHealth[BackupHealth.UPDATED].orEmpty()
    val none = byHealth[BackupHealth.NONE].orEmpty()
    val safe = byHealth[BackupHealth.SAFE].orEmpty()
    val pending = none + updated

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            "TriBackup",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp).semantics { heading() },
        )

        if (progress.running || progress.summary != null) RunningCard(progress, onOpenProgress)

        if (!progress.running) GroupCard(
            // "Choose apps myself" has space of its own below it.
            padding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = if (s.configuredPlaces.isNotEmpty() && apps.isNotEmpty()) 8.dp else 20.dp),
            spacing = Arrangement.spacedBy(16.dp),
        ) {
            when {
                s.configuredPlaces.isEmpty() -> {
                    HeroText("Choose where backups go", "Telegram, a folder on this phone, or your own server.")
                    MainButton("Choose a place") { onOpen(SettingsPage.PLACE) }
                }
                apps.isEmpty() -> HeroText("Looking at your apps…", null)
                checking -> {
                    HeroText("Checking your backups…", "${countApps(apps.size)} on this phone.")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    ChooseLink(onChooseApps)
                }
                pending.isEmpty() -> {
                    HeroText("All your apps are safe", if (apps.size == 1) "Its newest version is backed up." else "The newest versions of all ${apps.size} are backed up.")
                    HealthBar(safe.size, 0, 0)
                    SecondButton("Back up all again") { onBackup(apps.map { it.packageName }) }
                    ChooseLink(onChooseApps)
                }
                else -> {
                    HeroText(if (pending.size == 1) "1 app needs a backup" else "${pending.size} apps need a backup", pendingNote(none.size, updated.size))
                    HealthBar(safe.size, updated.size, none.size)
                    MainButton("Back up ${countApps(pending.size)}") { onBackup(pending.map { it.packageName }) }
                    ChooseLink(onChooseApps)
                }
            }
        }

        if (s.configuredPlaces.isNotEmpty()) PhoneDataTiles(onPhoneData)

        val warn = LocalStatusColors.current.updated
        GroupCard {
            if (s.configuredPlaces.isNotEmpty()) {
                val last = statuses.values.mapNotNull { it.mine?.timestamp }.maxOrNull()
                val note = when {
                    last != null -> "Last backup ${timeAgo(last)}"
                    checking -> "Checking your backups…"
                    else -> "No backups yet"
                }
                NavRow(if (s.storageConfigured) "New backups go to ${placeInSentence(s.storageType)}" else "Choose where new backups go", note, placeIcon(s.storageType)) { onOpen(SettingsPage.PLACE) }
                RowDivider()
            }
            NavRow(
                if (s.scheduleEnabled) "Automatic backups are on" else "Automatic backups are off",
                if (s.scheduleEnabled) intervalLabel(s.scheduleIntervalHours) else "Turn on so you never forget",
                AppIcons.Clock,
                noteColor = if (s.scheduleEnabled) MaterialTheme.colorScheme.onSurfaceVariant else warn,
            ) { onOpen(SettingsPage.SCHEDULE) }
            RowDivider()
            NavRow(
                if (s.encryption) "App data is locked" else "App data isn't locked",
                if (s.encryption) "Only your password opens it" else "Set a password to protect it",
                AppIcons.Lock,
                noteColor = if (s.encryption) MaterialTheme.colorScheme.onSurfaceVariant else warn,
            ) { onOpen(SettingsPage.PASSWORD) }
            RowDivider()
            NavRow(
                if (shell.checking) "Checking access…" else accessTitle(shell.active),
                if (shell.preferenceUnmet) "${shell.preference.label} was chosen but isn't working" else accessNote(shell.active),
                AppIcons.Key,
                noteColor = if (shell.preferenceUnmet || (!shell.checking && shell.active == PrivilegeMode.NORMAL)) warn
                else MaterialTheme.colorScheme.onSurfaceVariant,
            ) { onOpen(SettingsPage.ACCESS) }
        }
    }
}

internal fun accessTitle(mode: PrivilegeMode) = when (mode) {
    PrivilegeMode.ROOT -> "Full access (root)"
    PrivilegeMode.ADB -> "Extra access (Shizuku)"
    PrivilegeMode.NORMAL -> "Basic access"
}

internal fun accessNote(mode: PrivilegeMode) = when (mode) {
    PrivilegeMode.ROOT -> "Saves apps, their data and permissions"
    PrivilegeMode.ADB -> "Saves apps, their files and permissions"
    PrivilegeMode.NORMAL -> "Saves only the apps, not their data"
}

private fun pendingNote(none: Int, updated: Int): String = buildList {
    if (none > 0) add(if (none == 1) "1 isn't backed up yet." else "$none aren't backed up yet.")
    if (updated > 0) add(if (updated == 1) "1 has a new version since." else "$updated have a new version since.")
}.joinToString(" ")

@Composable
private fun HeroText(title: String, note: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        note?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun ChooseLink(onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        TextButton(onClick, Modifier.heightIn(min = 48.dp)) { Text("Choose apps myself", style = MaterialTheme.typography.titleSmall) }
    }
}

@Composable
private fun HealthBar(safe: Int, updated: Int, none: Int) {
    val c = LocalStatusColors.current
    val parts = listOf(Triple(safe, c.safe, "safe"), Triple(updated, c.updated, "updated"), Triple(none, c.none, "not yet"))
        .filter { it.first > 0 }
    Column(
        Modifier.clearAndSetSemantics { contentDescription = "$safe of ${countApps(safe + updated + none)} are safe" },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(12.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            parts.forEach { (n, color, _) -> Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(color, CircleShape)) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            parts.forEach { (n, color, label) -> Legend(color, "$n $label") }
        }
    }
}

@Composable
private fun Legend(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Note(text)
    }
}

internal fun placeTitle(place: StorageType): String = when (place) {
    StorageType.LOCAL -> "This phone"
    StorageType.WEBDAV -> "My server"
    StorageType.TELESTORE -> "Telegram"
}

/** Fits after "to" and "on". */
internal fun placeInSentence(place: StorageType): String = when (place) {
    StorageType.LOCAL -> "this phone"
    StorageType.WEBDAV -> "your server"
    StorageType.TELESTORE -> "Telegram"
}

internal fun placesInSentence(places: Collection<StorageType>): String {
    val names = places.sorted().map(::placeInSentence)
    return if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()
}

internal fun placeIcon(place: StorageType) = when (place) {
    StorageType.LOCAL -> AppIcons.Folder
    StorageType.WEBDAV -> AppIcons.Cloud
    StorageType.TELESTORE -> AppIcons.Send
}
