package com.tribackup.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import com.tribackup.app.backup.mayBeFrom
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.AppEntry
import com.tribackup.app.backup.BackupRef
import com.tribackup.app.backup.PartSizes
import com.tribackup.app.backup.RestoreOptions
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode

/** One app: what it has on the phone, a backup button, and its existing backups. */
@Composable
internal fun AppDetailScreen(d: MainViewModel.Detail, vm: MainViewModel, onRestore: (BackupRef, RestoreOptions) -> Unit) {
    val shell by vm.shellState.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    var restoring by remember { mutableStateOf<BackupRef?>(null) }
    var deleting by remember { mutableStateOf<BackupRef?>(null) }

    BackHandler(onBack = vm::closeDetail)
    AppDetailContent(
        d, s.phoneTag, shell.active, onBack = vm::closeDetail, onBackup = { vm.requestBackup(listOf(d.packageName)) },
        onRestore = { restoring = it }, onDelete = { deleting = it },
    )

    restoring?.let { ref ->
        RestoreSheet(ref, s.phoneTag, shell.active, s.restorePermissions, onDismiss = { restoring = null }) { opts ->
            restoring = null
            onRestore(ref, opts)
        }
    }
    deleting?.let { ref ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this backup?") },
            text = { Text("It will be deleted from ${placeInSentence(ref.place)}. This can't be undone.") },
            confirmButton = { TextButton(onClick = { deleting = null; vm.deleteBackup(ref) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun AppDetailContent(
    d: MainViewModel.Detail,
    tag: String,
    mode: PrivilegeMode,
    onBack: () -> Unit,
    onBackup: () -> Unit,
    onRestore: (BackupRef) -> Unit,
    onDelete: (BackupRef) -> Unit,
) {
    val c = LocalStatusColors.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxSize()) {
        PageHeader("", onBack)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    AppIcon(d.packageName, d.label, 64)
                    Column(Modifier.weight(1f)) {
                        Text(d.label, style = MaterialTheme.typography.headlineSmall)
                        val mine = d.backups.firstOrNull { it.meta.mayBeFrom(tag) }
                        val newest = mine?.meta
                        val other = d.backups.firstOrNull()?.meta?.tag
                        val (note, color) = when {
                            d.app == null -> "Not on this phone" to muted
                            d.loading && newest == null -> "Checking your backups…" to muted
                            newest == null && d.error != null -> "" to muted
                            newest == null && other != null -> "Only backed up from $other" to c.updated
                            newest == null -> "Not backed up" to c.updated
                            newest.versionCode != d.app.versionCode -> "New version since your last backup" to c.updated
                            else -> "Backed up to ${placeInSentence(mine!!.place)} ${timeAgo(newest.timestamp)}" to c.safe
                        }
                        if (note.isNotEmpty()) Note(note, color = color)
                    }
                }
            }
            if (d.app != null) {
                item { SectionLabel("On this phone") }
                item { OnPhone(d.app, d.sizes, mode) }
                item { MainButton("Back up now", onClick = onBackup) }
            }
            item { SectionLabel("Your backups") }
            when {
                d.error != null -> item { Note(d.error, Modifier.padding(horizontal = 4.dp), MaterialTheme.colorScheme.error) }
                d.loading && d.backups.isEmpty() -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                d.backups.isEmpty() -> item { Note("None yet. Your first backup will show here.", Modifier.padding(horizontal = 4.dp)) }
            }
            items(d.backups, key = { "${it.place}/${it.id}" }) { ref ->
                BackupCard(ref, tag, d.app, onRestore = { onRestore(ref) }, onDelete = { onDelete(ref) })
            }
            item { Note(d.packageName, Modifier.padding(horizontal = 4.dp)) }
        }
    }
}

@Composable
private fun OnPhone(app: AppEntry, sizes: PartSizes?, mode: PrivilegeMode) {
    val ctx = LocalContext.current

    @Composable
    fun part(title: String, note: String, bytes: Long?, allowed: Boolean, needs: String) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Note(note)
            }
            Note(
                when {
                    !allowed -> needs
                    sizes == null -> "Checking…"
                    bytes == null -> "None"
                    else -> formatSize(ctx, bytes)
                }
            )
        }
    }

    GroupCard {
        part("App", "Version ${app.versionName ?: app.versionCode}", sizes?.apk, true, "")
        RowDivider()
        part("App data", "Logins, settings and history", sizes?.data, mode.can(Capability.APP_DATA), "Needs root")
        RowDivider()
        part("Files", "Media and downloads the app keeps", sizes?.externalData, mode.can(Capability.EXTERNAL_DATA), "Needs Shizuku")
        if (sizes?.obb != null) {
            RowDivider()
            part("Game files", "Extra downloads of large games", sizes.obb, mode.can(Capability.OBB), "Needs Shizuku")
        }
    }
}

@Composable
internal fun IconNote(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Note(text, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun BackupCard(ref: BackupRef, tag: String, app: AppEntry?, onRestore: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val m = ref.meta
    var menu by remember { mutableStateOf(false) }
    val contents = buildList {
        if (m.apks.isNotEmpty()) add("app")
        m.parts.map { partName(it.type) }.distinct().forEach(::add)
        if (m.permissions.isNotEmpty()) add("permissions")
    }
    GroupCard(padding = PaddingValues(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(formatTime(ctx, m.timestamp), style = MaterialTheme.typography.titleMedium)
                Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconNote(placeIcon(ref.place), "On ${placeInSentence(ref.place)}")
                    m.tag?.let { IconNote(AppIcons.Tag, if (it == tag) "$it (this phone)" else it) }
                }
                Note(
                    "Version ${m.versionName ?: m.versionCode}" + (if (app?.versionCode == m.versionCode) " (same as now)" else "") +
                        ", ${formatSize(ctx, m.sizeBytes)}" + if (m.encrypted) ", locked" else ""
                )
                Note(contents.joinToString(", ").replaceFirstChar { it.uppercase() })
            }
            FilledTonalButton(onClick = onRestore, modifier = Modifier.padding(start = 8.dp).heightIn(min = 44.dp)) { Text("Restore") }
            Box {
                IconButton(onClick = { menu = true }) { Icon(AppIcons.More, "More options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Delete backup") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}
