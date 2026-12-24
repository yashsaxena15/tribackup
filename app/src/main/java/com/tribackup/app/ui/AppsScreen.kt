package com.tribackup.app.ui

import android.content.Context
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.AppEntry
import com.tribackup.app.backup.BackupMeta
import com.tribackup.app.backup.BackupStatus
import com.tribackup.app.settings.StorageType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

private object IconCache {
    private val cache = LruCache<String, ImageBitmap>(400)
    fun get(pkg: String): ImageBitmap? = cache.get(pkg)
    fun load(ctx: Context, pkg: String): ImageBitmap? = runCatching {
        ctx.packageManager.getApplicationIcon(pkg).toBitmap(144, 144).asImageBitmap().also { cache.put(pkg, it) }
    }.getOrNull()
}

private val tileColors = listOf(0xFF8FC7A6, 0xFFF0A8A0, 0xFFF3D58A, 0xFF9DB9F5, 0xFFC9CED4, 0xFFFFC38A, 0xFFC8B4F0).map { Color(it) }

/** The app's icon, or its first letter when it isn't installed. */
@Composable
internal fun AppIcon(pkg: String, label: String, size: Int = 44) {
    val ctx = LocalContext.current
    val icon by produceState(IconCache.get(pkg), pkg) {
        value = IconCache.get(pkg) ?: withContext(Dispatchers.IO) { IconCache.load(ctx, pkg) }
    }
    val bmp = icon
    if (bmp != null) Image(bmp, contentDescription = null, modifier = Modifier.size(size.dp))
    else Box(
        Modifier.size(size.dp).background(tileColors[abs(pkg.hashCode() % tileColors.size)], RoundedCornerShape((size / 4).dp))
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(label.take(1).uppercase(), color = Color(0xFF10161B), fontWeight = FontWeight.Bold, fontSize = (size * 0.45f).sp)
    }
}

internal enum class AppFilter(val label: String) {
    ALL("All"), PENDING("Needs backup"), BACKED_UP("Backed up"), NOT_INSTALLED("Not on this phone"),
}

private enum class AppSort(val label: String) {
    NAME("Name"), UPDATED("Last updated"), BACKUP_DATE("Backup date"),
}

@Composable
internal fun AppsScreen(vm: MainViewModel, listState: LazyListState = rememberLazyListState()) {
    val apps by vm.apps.collectAsStateWithLifecycle()
    val archived by vm.archived.collectAsStateWithLifecycle()
    val loading by vm.loadingApps.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val checking by vm.loadingStatuses.collectAsStateWithLifecycle()
    AppsContent(
        apps, archived, loading, selected, statuses, checking, listState,
        onOpen = vm::openDetail, onToggle = vm::toggle, onSelectAll = vm::selectAll,
        onClear = { vm.selected.value = emptySet() }, onRefresh = vm::refreshApps, onBackup = vm::requestBackup,
    )
}

@Composable
internal fun AppsContent(
    apps: List<AppEntry>,
    archived: List<BackupMeta>,
    loading: Boolean,
    selected: Set<String>,
    statuses: Map<String, BackupStatus>,
    checking: Boolean,
    listState: LazyListState,
    onOpen: (String) -> Unit,
    onToggle: (String) -> Unit,
    onSelectAll: (List<String>) -> Unit,
    onClear: () -> Unit,
    onRefresh: () -> Unit,
    onBackup: (Collection<String>) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(AppFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(AppSort.NAME) }
    // Its chip goes away with the last such backup.
    val filter = if (chosen == AppFilter.NOT_INSTALLED && archived.isEmpty()) AppFilter.ALL else chosen
    val showArchived = filter == AppFilter.NOT_INSTALLED
    // "Select several" starts with nothing selected.
    var picking by remember { mutableStateOf(false) }
    val selecting = picking || selected.isNotEmpty()
    fun stop() {
        picking = false
        onClear()
    }

    val filtered = remember(apps, statuses, query, filter, sort) {
        apps.filter { app ->
            when (filter) {
                AppFilter.PENDING -> health(app, statuses[app.packageName]) != BackupHealth.SAFE
                AppFilter.BACKED_UP -> statuses[app.packageName] != null
                else -> true
            } && (app.label.contains(query, ignoreCase = true) || app.packageName.contains(query, ignoreCase = true))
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

    BackHandler(enabled = selecting, onBack = ::stop)

    Column(Modifier.fillMaxSize()) {
        if (selecting) SelectionBar(selected.size, ::stop) { onSelectAll(filtered.map { it.packageName }) }
        else SearchBox(query, apps.size) { query = it }

        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AppFilter.entries.filter { it != AppFilter.NOT_INSTALLED || (archived.isNotEmpty() && !selecting) }.forEach { f ->
                    FilterChip(selected = filter == f, onClick = { chosen = f }, label = { Text(f.label) })
                }
            }
            ListMenu(
                sort, onSort = { sort = it }, onRefresh = onRefresh,
                onSelect = if (showArchived || selecting) null else ({ picking = true }),
            )
        }
        if (loading || checking) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(vertical = 8.dp)) {
            if (showArchived) items(filteredArchived, key = { it.packageName }) { m ->
                val status = statuses[m.packageName]
                val places = status?.allPlaces.orEmpty()
                val note = if (status?.mine == null && m.tag != null) "Backed up from ${m.tag} ${timeAgo(m.timestamp)}" else backedUpNote(places, m.timestamp)
                AppRow(m.packageName, m.label, note, LocalStatusColors.current.safe, places, null, { onOpen(m.packageName) }, null)
            } else items(filtered, key = { it.packageName }) { app ->
                val status = statuses[app.packageName]
                val c = LocalStatusColors.current
                val (note, color) = when (health(app, status)) {
                    BackupHealth.SAFE -> backedUpNote(status!!.places.filterValues { it.versionCode == app.versionCode }.keys, status.mine!!.timestamp) to c.safe
                    BackupHealth.UPDATED -> "New version since your backup" to c.updated
                    BackupHealth.NONE -> (status?.latest?.tag?.let { "Only backed up from $it" } ?: if (checking) "Checking…" else "Not backed up") to MaterialTheme.colorScheme.onSurfaceVariant
                }
                AppRow(
                    app.packageName, app.label, note, color, status?.allPlaces.orEmpty(),
                    checked = if (selecting) app.packageName in selected else null,
                    onClick = { if (selecting) onToggle(app.packageName) else onOpen(app.packageName) },
                    onLongClick = { onToggle(app.packageName) },
                )
            }
            if (!loading && (if (showArchived) filteredArchived.isEmpty() else filtered.isEmpty())) item {
                Note(if (query.isBlank()) "Nothing here." else "No app matches “$query”.", Modifier.padding(24.dp))
            }
        }
        if (selected.isNotEmpty()) Box(Modifier.padding(16.dp)) { MainButton("Back up ${countApps(selected.size)}") { onBackup(selected) } }
    }
}

private fun backedUpNote(places: Collection<StorageType>, time: Long) =
    "Backed up to ${placesInSentence(places)} ${timeAgo(time)}"

@Composable
private fun SearchBox(query: String, count: Int, onChange: (String) -> Unit) {
    TextField(
        value = query,
        onValueChange = onChange,
        placeholder = { Text(if (count == 0) "Search apps" else "Search ${countApps(count)}") },
        leadingIcon = { Icon(AppIcons.Search, null) },
        trailingIcon = if (query.isEmpty()) null else ({ IconButton(onClick = { onChange("") }) { Icon(AppIcons.Close, "Clear search") } }),
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun SelectionBar(count: Int, onClear: () -> Unit, onSelectAll: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(start = 8.dp, end = 12.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClear) { Icon(AppIcons.Close, "Stop selecting") }
        Text("$count selected", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 4.dp))
        TextButton(onClick = onSelectAll) { Text("All / none") }
    }
}

@Composable
private fun ListMenu(sort: AppSort, onSort: (AppSort) -> Unit, onRefresh: () -> Unit, onSelect: (() -> Unit)?) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(AppIcons.Sort, "Sort and select") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            AppSort.entries.forEach {
                DropdownMenuItem(
                    text = { Text("Sort by ${it.label.lowercase()}") },
                    onClick = { open = false; onSort(it) },
                    trailingIcon = if (it == sort) ({ Icon(AppIcons.Check, "Selected") }) else null,
                )
            }
            HorizontalDivider()
            if (onSelect != null) DropdownMenuItem(text = { Text("Select several") }, onClick = { open = false; onSelect() })
            DropdownMenuItem(text = { Text("Refresh") }, onClick = { open = false; onRefresh() })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppRow(
    pkg: String,
    label: String,
    note: String,
    noteColor: Color,
    places: Set<StorageType>,
    checked: Boolean?,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth()
            .combinedClickable(onLongClickLabel = if (onLongClick != null) "Select" else null, onLongClick = onLongClick, onClick = onClick)
            .semantics { if (checked != null) selected = checked }
            .heightIn(min = 68.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AppIcon(pkg, label)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Note(note, color = noteColor)
        }
        if (checked != null) Checkbox(checked = checked, onCheckedChange = null)
        else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            places.sorted().forEach {
                Icon(placeIcon(it), "Has a backup on ${placeInSentence(it)}", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
