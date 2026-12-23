package com.tribackup.app.ui

import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.tribackup.app.backup.BackupStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private object IconCache {
    private val cache = LruCache<String, ImageBitmap>(400)
    fun get(pkg: String): ImageBitmap? = cache.get(pkg)
    fun load(ctx: Context, pkg: String): ImageBitmap? = runCatching {
        ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap().also { cache.put(pkg, it) }
    }.getOrNull()
}

@Composable
internal fun AppIcon(pkg: String) {
    val ctx = LocalContext.current
    val bmp by produceState(IconCache.get(pkg), pkg) {
        if (value == null) value = withContext(Dispatchers.IO) { IconCache.load(ctx, pkg) }
    }
    val b = bmp
    if (b != null) Image(b, contentDescription = null, modifier = Modifier.size(40.dp))
    else Box(Modifier.size(40.dp))
}

private enum class AppFilter(val label: String) {
    ALL("All"), NOT_BACKED_UP("Not backed up"), UPDATED("Updated since backup"), BACKED_UP("Backed up"),
    NOT_INSTALLED("Only in backup"),
}

private enum class AppSort(val label: String) {
    NAME("Name"), UPDATED("Last updated"), BACKUP_DATE("Backup date"),
}

@Composable
fun AppsScreen(vm: MainViewModel) {
    val apps by vm.apps.collectAsStateWithLifecycle()
    val archived by vm.archived.collectAsStateWithLifecycle()
    val loading by vm.loadingApps.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val detail by vm.detail.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val checking by vm.loadingStatuses.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val listState = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(AppFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(AppSort.NAME) }
    var sortMenu by remember { mutableStateOf(false) }
    val showArchived = filter == AppFilter.NOT_INSTALLED

    fun matches(app: AppEntry, f: AppFilter): Boolean {
        val latest = statuses[app.packageName]?.latest
        return when (f) {
            AppFilter.ALL -> true
            AppFilter.NOT_BACKED_UP -> latest == null
            AppFilter.UPDATED -> latest != null && latest.versionCode != app.versionCode
            AppFilter.BACKED_UP -> latest != null
            AppFilter.NOT_INSTALLED -> false
        }
    }

    val filtered = remember(apps, statuses, query, filter, sort) {
        apps.filter {
            matches(it, filter) &&
                (it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true))
        }.let { list ->
            when (sort) {
                AppSort.NAME -> list // The scanner already sorts by name.
                AppSort.UPDATED -> list.sortedByDescending { it.lastUpdateTime }
                AppSort.BACKUP_DATE -> list.sortedByDescending { statuses[it.packageName]?.latest?.timestamp ?: 0 }
            }
        }
    }
    val filteredArchived = remember(archived, query) {
        archived.filter { it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true) }
    }

    detail?.let {
        AppDetailScreen(it, vm)
        return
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
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AppFilter.entries.forEach { f ->
                    val count = if (f == AppFilter.NOT_INSTALLED) archived.size else apps.count { matches(it, f) }
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text("${f.label} ($count)") })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!showArchived) {
                    TextButton(onClick = { vm.selectAll(filtered.map { it.packageName }) }) {
                        Text(if (filtered.isNotEmpty() && selected.containsAll(filtered.map { it.packageName })) "Select none" else "Select all")
                    }
                }
                Text(
                    when {
                        selected.isNotEmpty() -> "${selected.size} selected"
                        checking -> "Checking backups…"
                        else -> ""
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    TextButton(onClick = { sortMenu = true }) { Text("Sort: ${sort.label}") }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        AppSort.entries.forEach {
                            DropdownMenuItem(text = { Text(it.label) }, onClick = { sort = it; sortMenu = false })
                        }
                    }
                }
                IconButton(onClick = vm::refreshApps) { Icon(Icons.Filled.Refresh, "Refresh") }
            }
            if (loading) {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 80.dp)) {
                if (showArchived) {
                    items(filteredArchived, key = { it.packageName }) { meta ->
                        Column(
                            Modifier.fillMaxWidth().clickable { vm.openDetail(meta.packageName) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(meta.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${meta.packageName} · backed up ${formatTime(ctx, meta.timestamp)}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        HorizontalDivider()
                    }
                } else {
                    items(filtered, key = { it.packageName }) { app ->
                        AppRow(app, statuses[app.packageName], checking, app.packageName in selected, onToggle = { vm.toggle(app.packageName) }, onOpen = { vm.openDetail(app.packageName) })
                    }
                }
            }
        }
        if (selected.isNotEmpty() && !showArchived) {
            ExtendedFloatingActionButton(
                onClick = { vm.requestBackup(selected) },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            ) { Text("Back up ${selected.size}") }
        }
    }
}

@Composable
private fun AppRow(
    app: AppEntry,
    status: BackupStatus?,
    checking: Boolean,
    checked: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
) {
    val ctx = LocalContext.current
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
            val latest = status?.latest
            Text(
                when {
                    latest == null -> if (checking) "Checking…" else "Not backed up"
                    latest.versionCode != app.versionCode -> "Updated since backup of ${formatTime(ctx, latest.timestamp)}"
                    else -> "Backed up ${formatTime(ctx, latest.timestamp)}" + if (status.count > 1) " · ${status.count} backups" else ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    latest == null -> MaterialTheme.colorScheme.outline
                    latest.versionCode != app.versionCode -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.primary
                },
            )
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}
