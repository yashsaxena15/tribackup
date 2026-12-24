package com.tribackup.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.MAX_TAG

@Composable
internal fun TagPage(vm: MainViewModel, s: AppSettings, onBack: () -> Unit) {
    val phones by vm.phones.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadPhones() }
    TagPageContent(s.phoneTag, phones, onBack, vm::setPhoneTag, vm::deletePhone)
}

/** Names this phone, and lists the phones that have backups in the same places. */
@Composable
internal fun TagPageContent(
    tag: String,
    phones: MainViewModel.Phones,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: (MainViewModel.Phone) -> Unit,
) {
    val ctx = LocalContext.current
    var renaming by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<MainViewModel.Phone?>(null) }
    var deleting by remember { mutableStateOf<MainViewModel.Phone?>(null) }
    fun name(p: MainViewModel.Phone) = p.tag ?: "Without a tag"
    fun count(p: MainViewModel.Phone) = if (p.backups.size == 1) "1 backup" else "${p.backups.size} backups"

    Page(SettingsPage.TAG.title, onBack) {
        GroupCard { NavRow(tag, "This phone. Tap to change", AppIcons.Tag) { renaming = true } }
        Note(
            "Every new backup gets this tag, so you can see which phone it came from. Give each of your phones a different one. " +
                "A phone never clears out another phone's old backups.",
            Modifier.padding(horizontal = 4.dp),
        )
        SectionLabel("Tags in your backups")
        if (phones.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        phones.error?.let { Note(it, Modifier.padding(horizontal = 4.dp), MaterialTheme.colorScheme.error) }
        if (phones.list.isNotEmpty()) GroupCard {
            phones.list.forEachIndexed { i, p ->
                if (i > 0) RowDivider()
                NavRow(
                    name(p) + if (p.tag == tag) " (this phone)" else "",
                    "${count(p)}, ${formatSize(ctx, p.backups.sumOf { it.meta.sizeBytes })}, on ${placesInSentence(p.backups.map { it.place }.toSet())}",
                ) { if (!phones.busy) opened = p }
            }
        } else if (!phones.busy && phones.error == null) Note("No backups yet.", Modifier.padding(horizontal = 4.dp))
    }

    if (renaming) TagDialog(tag, onDismiss = { renaming = false }) { renaming = false; onRename(it) }
    opened?.let { p ->
        AlertDialog(
            onDismissRequest = { opened = null },
            title = { Text(name(p)) },
            text = {
                Text(
                    when (p.tag) {
                        null -> "${count(p)} made before tags were added. They could be from any of your phones, so they are never cleared out automatically."
                        tag -> "${count(p)} made on this phone."
                        else -> "${count(p)} made on another phone. If this is the same phone after a reset, use its tag here to carry on with these backups."
                    }
                )
            },
            confirmButton = {
                Column {
                    if (p.tag != null && p.tag != tag) TextButton(onClick = { opened = null; onRename(p.tag) }) { Text("Use this tag here") }
                    TextButton(onClick = { opened = null; deleting = p }) { Text("Delete its backups", color = MaterialTheme.colorScheme.error) }
                }
            },
            dismissButton = { TextButton(onClick = { opened = null }) { Text("Close") } },
        )
    }
    deleting?.let { p ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${count(p)}?") },
            text = { Text("All backups listed under “${name(p)}” will be deleted from ${placesInSentence(p.backups.map { it.place }.toSet())}. This can't be undone.") },
            confirmButton = { TextButton(onClick = { deleting = null; onDelete(p) }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun TagDialog(tag: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(tag) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Phone tag") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it.take(MAX_TAG) }, label = { Text("Tag") }, singleLine = true)
                Note("Backups you already made keep their old tag, and are no longer cleared out automatically.")
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
