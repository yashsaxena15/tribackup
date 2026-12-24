package com.tribackup.app.ui

import android.content.Context
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.AppEntry
import com.tribackup.app.backup.BackupChoice
import com.tribackup.app.backup.BackupStatus
import com.tribackup.app.backup.ExistingBackup
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode
import java.util.Date

internal fun formatSize(ctx: Context, bytes: Long): String = Formatter.formatShortFileSize(ctx, bytes)

internal fun formatTime(ctx: Context, time: Long): String =
    Date(time).let { DateFormat.getMediumDateFormat(ctx).format(it) + ", " + DateFormat.getTimeFormat(ctx).format(it) }

/** Asks what to back up, and what to do about versions that already have a backup. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupSheet(vm: MainViewModel, onStart: (BackupChoice) -> Unit) {
    val request by vm.request.collectAsStateWithLifecycle()
    val req = request ?: return
    val s by vm.settings.collectAsStateWithLifecycle()
    val shell by vm.shellState.collectAsStateWithLifecycle()
    val apps by vm.apps.collectAsStateWithLifecycle()
    val statuses by vm.statuses.collectAsStateWithLifecycle()
    ModalBottomSheet(
        onDismissRequest = vm::dismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) { BackupSheetContent(req, s, shell.active, apps, statuses, rememberPlaceActions(vm, s, makeUsual = false), onStart) }
}

@Composable
internal fun BackupSheetContent(
    req: MainViewModel.BackupRequest,
    s: AppSettings,
    mode: PrivilegeMode,
    apps: List<AppEntry>,
    statuses: Map<String, BackupStatus>,
    setUp: PlaceActions,
    onStart: (BackupChoice) -> Unit,
) {
    val ctx = LocalContext.current
    val app = req.packages.singleOrNull()?.let { pkg -> apps.firstOrNull { it.packageName == pkg } }
    val sizes = req.sizes
    val measuring = app != null && sizes == null

    // Starts with the usual place. One that isn't set up yet is picked as soon as it is.
    var wanted by remember(req.packages) { mutableStateOf(s.storageType) }
    val place = readyPlace(s, wanted)

    val versions = remember(apps) { apps.associate { it.packageName to it.versionCode } }
    val backedUp = req.packages.count { pkg -> statuses[pkg]?.places?.get(place)?.let { it.versionCode == versions[pkg] } ?: false }

    // A single app starts with everything it has; a batch starts with the defaults in Settings.
    val single = app != null
    var apk by remember(req.packages) { mutableStateOf(single || s.backupApk) }
    var data by remember(req.packages) { mutableStateOf(single || s.backupData) }
    var ext by remember(req.packages) { mutableStateOf(single || s.backupExtData) }
    var obb by remember(req.packages) { mutableStateOf(single || s.backupObb) }
    var perms by remember(req.packages) { mutableStateOf(single || s.backupPermissions) }
    var more by remember(req.packages) { mutableStateOf(false) }
    var existing by remember(req.packages, place) {
        // Skipping would leave nothing to do when every app here is already backed up.
        mutableStateOf(if (single || backedUp == req.packages.size) ExistingBackup.KEEP_BOTH else ExistingBackup.SKIP)
    }

    val dataOk = mode.can(Capability.APP_DATA)
    val extOk = mode.can(Capability.EXTERNAL_DATA) && (!single || sizes?.externalData != null)
    val obbOk = mode.can(Capability.OBB) && (!single || sizes?.obb != null)
    fun size(bytes: Long?) = bytes?.let { ", " + formatSize(ctx, it) }.orEmpty()
    fun missing(c: Capability, none: String) = when {
        !mode.can(c) -> "Needs Shizuku or root"
        measuring -> "Checking…"
        else -> none
    }

    val choice = BackupChoice(
        apk = apk,
        data = data && dataOk,
        externalData = ext && extOk,
        obb = obb && obbOk,
        permissions = perms,
        // Nothing to skip for a single app: the user asked for this one.
        existing = if (single && backedUp == 0) ExistingBackup.KEEP_BOTH else existing,
        place = place,
    )

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
    ) {
        Text(
            "Back up " + (app?.label ?: countApps(req.packages.size)),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.semantics { heading() },
        )
        SectionLabel("Where to save it")
        PlacePicker(s, place, setUp) { wanted = it }
        SectionLabel("What to save")
        SwitchRow("App", "So it can be installed again" + size(sizes?.apk), apk, horizontal = 0) { apk = it }
        SwitchRow("App data", if (dataOk) "Logins, settings and history" + size(sizes?.data) else "Needs root", data && dataOk, dataOk, 0) { data = it }
        SwitchRow(
            "Files",
            if (extOk) (if (single) "Media and downloads" else "Media and downloads. Can be large") + size(sizes?.externalData)
            else missing(Capability.EXTERNAL_DATA, "This app has none"),
            ext && extOk, extOk, 0,
        ) { ext = it }

        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { more = !more }
                .semantics { stateDescription = if (more) "Open" else "Closed" }
                .heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("More options", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            Icon(if (more) AppIcons.Collapse else AppIcons.Expand, null, tint = MaterialTheme.colorScheme.primary)
        }
        if (more) {
            SwitchRow("Permissions", "What you allowed the app to use", perms, horizontal = 0) { perms = it }
            SwitchRow(
                "Game files",
                if (obbOk) "Extra downloads of large games" + size(sizes?.obb) else missing(Capability.OBB, "This app has none"),
                obb && obbOk, obbOk, 0,
            ) { obb = it }
            if (!single || backedUp > 0) {
                SectionLabel(if (single) "This version is already on ${placeInSentence(place)}" else "If an app is already on ${placeInSentence(place)}")
                if (!single) RadioRow("Skip it", null, existing == ExistingBackup.SKIP, 0) { existing = ExistingBackup.SKIP }
                RadioRow("Keep both backups", null, existing == ExistingBackup.KEEP_BOTH, 0) { existing = ExistingBackup.KEEP_BOTH }
                RadioRow(
                    "Replace the old backup", "Unless the old one has something you didn't pick here",
                    existing == ExistingBackup.REPLACE, 0,
                ) { existing = ExistingBackup.REPLACE }
            }
        }
        val skipping = !single && backedUp > 0 && existing == ExistingBackup.SKIP
        Note(
            (if (skipping) "${countApps(backedUp)} already on ${placeInSentence(place)} will be skipped. " else "") +
                (if (s.keepBackups == 1) "Only the newest backup of each app from this phone is kept there." else "The newest ${s.keepBackups} backups of each app from this phone are kept there.") +
                " Tagged “${s.phoneTag}”." +
                if (s.encryption) " App data is locked with your password." else "",
            Modifier.padding(vertical = 12.dp),
        )
        MainButton("Start backup", enabled = choice.hasContent && !measuring) { onStart(choice) }
    }
}

/** [wanted] if it is set up, otherwise the usual place or any other that is. */
internal fun readyPlace(s: AppSettings, wanted: StorageType) =
    if (s.isConfigured(wanted)) wanted else if (s.storageConfigured) s.storageType else s.configuredPlaces.firstOrNull() ?: s.storageType

@Composable
internal fun PlacePicker(s: AppSettings, place: StorageType, setUp: PlaceActions, horizontal: Int = 0, onPick: (StorageType) -> Unit) {
    listOf(StorageType.TELESTORE, StorageType.LOCAL, StorageType.WEBDAV).forEach { p ->
        val ready = s.isConfigured(p)
        RadioRow(
            placeTitle(p),
            if (!ready) "Not set up yet. Tap to set it up" else if (p == StorageType.LOCAL) folderName(s)?.let { "Folder: $it" } else null,
            selected = ready && p == place, horizontal = horizontal,
        ) {
            onPick(p)
            if (!ready) setUp.open(p)
        }
    }
}
