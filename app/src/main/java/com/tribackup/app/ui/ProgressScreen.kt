package com.tribackup.app.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tribackup.app.backup.Operations
import com.tribackup.app.settings.StorageType

private val Operations.Progress.isRestore get() = title == "Restore"

private fun headline(p: Operations.Progress) = when {
    !p.running -> p.summary ?: "Starting…"
    p.isRestore -> "Restoring ${p.item}"
    p.total > 1 -> "App ${p.current} of ${p.total}"
    p.item.isNotEmpty() -> p.item
    else -> "Getting ready…"
}

@Composable
private fun Bar(p: Operations.Progress) {
    // The current app isn't finished yet, so it doesn't count.
    if (p.total > 1) LinearProgressIndicator(progress = { (p.current - 1) / p.total.toFloat() }, Modifier.fillMaxWidth())
    else LinearProgressIndicator(Modifier.fillMaxWidth())
}

/** The running backup or restore, or how it ended. */
@Composable
internal fun ProgressScreen(
    p: Operations.Progress,
    onBack: () -> Unit,
    onStop: () -> Unit,
    onDone: () -> Unit,
    onRetry: (androidInstaller: Boolean) -> Unit,
) {
    val finished = !p.running && p.summary != null
    Column(Modifier.fillMaxSize()) {
        PageHeader(
            when {
                finished && p.results.isEmpty() && p.errors.isNotEmpty() -> "Something went wrong"
                finished -> "Finished"
                p.isRestore -> "Restoring"
                else -> "Backing up"
            },
            onBack = if (finished) onDone else onBack,
        )
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                GroupCard(padding = PaddingValues(20.dp), spacing = Arrangement.spacedBy(12.dp)) {
                    Text(
                        headline(p),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
                    )
                    if (!finished) {
                        Note(
                            when {
                                p.isRestore -> (p.place?.let { "From ${placeInSentence(it)}. " } ?: "") + "Keep TriBackup open until this is done."
                                else -> (p.place?.let { "Saving to ${placeInSentence(it)}. " } ?: "") + "You can leave this screen."
                            }
                        )
                        Bar(p)
                        if (p.isRestore && p.step.isNotBlank()) Note(p.step)
                    }
                    // Backups show a failed app's reason next to that app instead.
                    if (p.results.isEmpty()) p.errors.forEach { Note(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            if (!p.isRestore && ((p.running && p.item.isNotEmpty()) || p.results.isNotEmpty())) item {
                GroupCard(padding = PaddingValues(vertical = 8.dp)) {
                    if (p.running && p.results.none { it.packageName == p.packageName }) {
                        AppLine(p.packageName, p.item, p.step.ifBlank { "Working…" }, null)
                    }
                    // Newest first, so the list doesn't need scrolling to follow it.
                    p.results.asReversed().forEach { AppLine(it.packageName, it.label, note(it, p.place), it.outcome) }
                }
            }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (p.running && !p.isRestore) SecondButton("Stop backup", onClick = onStop)
            if (finished && p.installBlocked) {
                MainButton("Try again") { onRetry(false) }
                SecondButton("Use Android's installer") { onRetry(true) }
            }
            if (finished) {
                if (p.installBlocked) SecondButton("Close", onClick = onDone) else MainButton("Done", onClick = onDone)
            }
        }
    }
}

private fun note(r: Operations.AppResult, place: StorageType?) = when (r.outcome) {
    Operations.Outcome.DONE -> if (place != null) "Saved to ${placeInSentence(place)}" else "Done"
    Operations.Outcome.SKIPPED -> if (place != null) "Already on ${placeInSentence(place)}" else "Already backed up"
    Operations.Outcome.FAILED -> r.note ?: "Failed"
}

@Composable
private fun AppLine(pkg: String, label: String, note: String, outcome: Operations.Outcome?) {
    val c = LocalStatusColors.current
    val color = when (outcome) {
        null -> MaterialTheme.colorScheme.primary
        Operations.Outcome.DONE -> c.safe
        Operations.Outcome.SKIPPED -> MaterialTheme.colorScheme.onSurfaceVariant
        Operations.Outcome.FAILED -> MaterialTheme.colorScheme.error
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AppIcon(pkg, label, 40)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Note(note, color = color)
        }
        when (outcome) {
            Operations.Outcome.DONE -> Icon(AppIcons.Check, null, tint = color)
            Operations.Outcome.SKIPPED -> Icon(AppIcons.Skip, null, tint = color)
            Operations.Outcome.FAILED -> Icon(AppIcons.Warning, null, tint = color)
            null -> {}
        }
    }
}

/** On Home: what is running, or how it ended. Opens the full screen. */
@Composable
internal fun RunningCard(p: Operations.Progress, onOpen: () -> Unit) {
    GroupCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (p.running && !p.isRestore && p.total > 1) "Backing up app ${p.current} of ${p.total}"
                    else if (p.running && !p.isRestore && p.item.isNotEmpty()) "Backing up ${p.item}"
                    else headline(p),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Icon(AppIcons.Next, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (p.running) {
                Bar(p)
                if (p.total > 1) Note(p.item)
            } else if (p.errors.isNotEmpty()) {
                Note("Tap to see what went wrong", color = MaterialTheme.colorScheme.error)
            } else {
                Note("Tap to see the details")
            }
        }
    }
}

/** On the other tabs: a slim strip above the navigation bar. */
@Composable
internal fun RunningStrip(p: Operations.Progress, onOpen: () -> Unit) {
    if (!p.running && p.summary == null) return
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.clickable(role = Role.Button, onClick = onOpen)) {
            Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (!p.running || p.isRestore) headline(p)
                    else "Backing up ${p.item}" + if (p.total > 1) " (${p.current} of ${p.total})" else "",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(AppIcons.Next, null, Modifier.size(20.dp))
            }
            if (p.running) Box(Modifier.fillMaxWidth()) { Bar(p) }
        }
    }
}
