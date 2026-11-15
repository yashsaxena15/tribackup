package com.tribackup.app.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.AppEntry
import com.tribackup.app.backup.BackupRef
import com.tribackup.app.backup.PartType
import com.tribackup.app.backup.RestoreOptions
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date

private object IconCache {
    private val cache = LruCache<String, ImageBitmap>(400)
    fun get(pkg: String): ImageBitmap? = cache.get(pkg)
    fun load(ctx: Context, pkg: String): ImageBitmap? = runCatching {
        ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap().also { cache.put(pkg, it) }
    }.getOrNull()
}

@Composable
private fun AppIcon(pkg: String) {
    val ctx = LocalContext.current
    val bmp by produceState(IconCache.get(pkg), pkg) {
        if (value == null) value = withContext(Dispatchers.IO) { IconCache.load(ctx, pkg) }
    }
    val b = bmp
    if (b != null) Image(b, contentDescription = null, modifier = Modifier.size(40.dp))
    else Box(Modifier.size(40.dp))
}

@Composable
fun AppsScreen(vm: MainViewModel) {
    val apps by vm.apps.collectAsStateWithLifecycle()
    val archived by vm.archived.collectAsStateWithLifecycle()
    val loading by vm.loadingApps.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val detail by vm.detail.collectAsStateWithLifecycle()
    val shell by vm.shellState.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var showArchived by rememberSaveable { mutableStateOf(false) }

    val filtered = remember(apps, query) {
        if (query.isBlank()) apps else apps.filter {
            it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                placeholder = { Text("Search apps") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(selected = !showArchived, onClick = { showArchived = false }, label = { Text("Installed (${apps.size})") })
                FilterChip(selected = showArchived, onClick = { showArchived = true }, label = { Text("Only in backup (${archived.size})") })
                Box(Modifier.weight(1f))
                IconButton(onClick = vm::refreshApps) { Icon(Icons.Filled.Refresh, "Refresh") }
            }
            if (!showArchived) {
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.selectAll(filtered.map { it.packageName }) }) {
                        Text(if (filtered.isNotEmpty() && selected.containsAll(filtered.map { it.packageName })) "Select none" else "Select all")
                    }
                    if (selected.isNotEmpty()) Text("${selected.size} selected", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (loading) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                if (showArchived) {
                    items(archived, key = { it }) { pkg ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.openDetail(pkg) }.padding(horizontal = 16.dp, vertical = 14.dp),
                        ) { Text(pkg, style = MaterialTheme.typography.bodyLarge) }
                        HorizontalDivider()
                    }
                } else {
                    items(filtered, key = { it.packageName }) { app ->
                        AppRow(app, app.packageName in selected, onToggle = { vm.toggle(app.packageName) }, onOpen = { vm.openDetail(app.packageName) })
                    }
                }
            }
        }
        if (selected.isNotEmpty() && !showArchived) {
            ExtendedFloatingActionButton(
                onClick = { vm.backup(selected) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            ) { Text("Back up ${selected.size}") }
        }
    }

    detail?.let { d -> BackupsDialog(d, shell.active, vm) }
}

@Composable
private fun AppRow(app: AppEntry, checked: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppIcon(app.packageName)
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${app.packageName} · ${app.versionName ?: app.versionCode}" + if (app.isSystem) " · system" else "",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}

@Composable
private fun BackupsDialog(d: MainViewModel.Detail, mode: PrivilegeMode, vm: MainViewModel) {
    val ctx = LocalContext.current
    var restoring by remember { mutableStateOf<BackupRef?>(null) }
    var deleting by remember { mutableStateOf<BackupRef?>(null) }

    AlertDialog(
        onDismissRequest = vm::closeDetail,
        title = { Text(d.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    d.loading -> CircularProgressIndicator()
                    d.error != null -> Text(d.error, color = MaterialTheme.colorScheme.error)
                    d.backups.isEmpty() -> Text("No backups yet.")
                }
                LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(d.backups, key = { it.id }) { ref ->
                        val m = ref.meta
                        OutlinedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        DateFormat.getMediumDateFormat(ctx).format(Date(m.timestamp)) + " " +
                                            DateFormat.getTimeFormat(ctx).format(Date(m.timestamp)),
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (m.encrypted) Icon(Icons.Filled.Lock, "Encrypted", Modifier.size(16.dp))
                                }
                                Text(
                                    "v${m.versionName ?: m.versionCode} · ${Formatter.formatShortFileSize(ctx, m.sizeBytes)} · ${m.mode.lowercase()} mode",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    (listOfNotNull(if (m.apks.isNotEmpty()) "APK" + if (m.apks.size > 1) " +${m.apks.size - 1} splits" else "" else null) +
                                        m.parts.map { it.type.label }).joinToString(", "),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Row {
                                    TextButton(onClick = { restoring = ref }) { Text("Restore") }
                                    TextButton(onClick = { deleting = ref }) { Text("Delete") }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = vm::closeDetail) { Text("Close") } },
    )

    restoring?.let { ref -> RestoreDialog(ref, mode, onDismiss = { restoring = null }) { opts -> restoring = null; vm.closeDetail(); vm.restore(ref, opts) } }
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
private fun RestoreDialog(ref: BackupRef, mode: PrivilegeMode, onDismiss: () -> Unit, onConfirm: (RestoreOptions) -> Unit) {
    val m = ref.meta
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
