package com.tribackup.app.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.BackupChoice
import com.tribackup.app.backup.ExistingBackup
import com.tribackup.app.shell.Capability
import java.util.Date

internal fun formatSize(ctx: Context, bytes: Long): String = Formatter.formatShortFileSize(ctx, bytes)

internal fun formatTime(ctx: Context, time: Long): String =
    Date(time).let { DateFormat.getMediumDateFormat(ctx).format(it) + " " + DateFormat.getTimeFormat(ctx).format(it) }

/** Asks what to back up, and what to do about versions that already have a backup. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupSheet(vm: MainViewModel) {
    val request by vm.request.collectAsStateWithLifecycle()
    val req = request ?: return
    val s by vm.settings.collectAsStateWithLifecycle()
    val shell by vm.shellState.collectAsStateWithLifecycle()
    val apps by vm.apps.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val mode = shell.active
    val app = req.packages.singleOrNull()?.let { pkg -> apps.firstOrNull { it.packageName == pkg } }
    val sizes = req.sizes
    val measuring = app != null && sizes == null

    // A single app starts with everything it has; a batch starts with the defaults in Settings.
    val single = app != null
    var apk by remember(req.packages) { mutableStateOf(single || s.backupApk) }
    var data by remember(req.packages) { mutableStateOf(single || s.backupData) }
    var ext by remember(req.packages) { mutableStateOf(single || s.backupExtData) }
    var obb by remember(req.packages) { mutableStateOf(single || s.backupObb) }
    var perms by remember(req.packages) { mutableStateOf(single || s.backupPermissions) }
    var existing by remember(req.packages) {
        mutableStateOf(if (single) ExistingBackup.KEEP_BOTH else ExistingBackup.SKIP)
    }

    val versions = remember(apps) { apps.associate { it.packageName to it.versionCode } }
    val backedUp = req.packages.count { pkg ->
        statuses[pkg]?.let { it.latest.versionCode == versions[pkg] } ?: false
    }

    val dataOk = mode.can(Capability.APP_DATA)
    val extOk = mode.can(Capability.EXTERNAL_DATA) && (!single || sizes?.externalData != null)
    val obbOk = mode.can(Capability.OBB) && (!single || sizes?.obb != null)
    fun missing(c: Capability, needs: String) = when {
        !mode.can(c) -> needs
        measuring -> "Checking…"
        else -> "Nothing to back up"
    }
    fun size(bytes: Long?) = bytes?.let { formatSize(ctx, it) }

    val choice = BackupChoice(
        apk = apk,
        data = data && dataOk,
        externalData = ext && extOk,
        obb = obb && obbOk,
        permissions = perms,
        // Nothing to skip for a single app: the user asked for this one.
        existing = if (single && backedUp == 0) ExistingBackup.KEEP_BOTH else existing,
    )

    ModalBottomSheet(
        onDismissRequest = vm::dismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp),
        ) {
            Text(
                "Back up " + (app?.label ?: "${req.packages.size} apps"),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Text("What to back up", style = MaterialTheme.typography.titleSmall)
            PartOption("App (APK)", size(sizes?.apk), apk, true) { apk = it }
            PartOption("App data", if (dataOk) size(sizes?.data) else "Needs root", data, dataOk) { data = it }
            PartOption(
                "External data",
                if (extOk) size(sizes?.externalData) else missing(Capability.EXTERNAL_DATA, "Needs ADB or root"),
                ext, extOk,
            ) { ext = it }
            PartOption(
                "Expansion files (OBB)",
                if (obbOk) size(sizes?.obb) else missing(Capability.OBB, "Needs ADB or root"),
                obb, obbOk,
            ) { obb = it }
            PartOption("Permissions", "List of granted permissions", perms, true) { perms = it }

            if (!single || backedUp > 0) {
                HorizontalDivider(Modifier.padding(vertical = 12.dp))
                val latest = app?.let { statuses[it.packageName]?.latest }
                Text(
                    when {
                        latest != null -> "This version is already backed up"
                        else -> "Already backed up: $backedUp of ${req.packages.size}"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                if (latest != null) {
                    Text(
                        "${formatTime(ctx, latest.timestamp)} · ${formatSize(ctx, latest.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!single) {
                    ExistingOption("Skip apps whose installed version is backed up", existing == ExistingBackup.SKIP) {
                        existing = ExistingBackup.SKIP
                    }
                }
                ExistingOption("Keep both backups", existing == ExistingBackup.KEEP_BOTH) { existing = ExistingBackup.KEEP_BOTH }
                ExistingOption("Replace older backups of the same version", existing == ExistingBackup.REPLACE) {
                    existing = ExistingBackup.REPLACE
                }
                if (existing == ExistingBackup.REPLACE) {
                    Text(
                        "A backup that has parts you didn't pick here is kept.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Text(
                "Only the newest ${s.keepBackups} backups of each app are kept. You can change this in Settings.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 12.dp),
            )
            Button(
                onClick = { vm.startBackup(choice) },
                enabled = choice.hasContent && !measuring,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Back up") }
        }
    }
}

@Composable
private fun PartOption(label: String, note: String?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = checked && enabled, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked = checked && enabled, onCheckedChange = null, enabled = enabled)
        Text(label, Modifier.weight(1f), color = color)
        if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Composable
private fun ExistingOption(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label)
    }
}
