package com.tribackup.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.tribackup.app.backup.BackupEngine
import com.tribackup.app.backup.BackupRef
import com.tribackup.app.backup.mayBeFrom
import com.tribackup.app.backup.PartType
import com.tribackup.app.backup.RestoreOptions
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode

internal fun partName(t: PartType): String = when (t) {
    PartType.DATA, PartType.DE_DATA -> "app data"
    PartType.EXTERNAL_DATA -> "files"
    PartType.OBB -> "game files"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RestoreSheet(
    ref: BackupRef,
    tag: String,
    mode: PrivilegeMode,
    restorePermissions: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (RestoreOptions) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) { RestoreSheetContent(ref, tag, mode, restorePermissions, onConfirm) }
}

@Composable
internal fun RestoreSheetContent(ref: BackupRef, tag: String, mode: PrivilegeMode, restorePermissions: Boolean, onConfirm: (RestoreOptions) -> Unit) {
    val m = ref.meta
    val ctx = LocalContext.current
    val phoneMayPrompt = remember { BackupEngine.phoneMayPrompt(ctx, m.packageName) }
    val types = m.parts.map { it.type }.toSet()
    val hasData = PartType.DATA in types || PartType.DE_DATA in types
    val dataOk = hasData && mode.can(Capability.APP_DATA)
    val extOk = PartType.EXTERNAL_DATA in types && mode.can(Capability.EXTERNAL_DATA)
    val obbOk = PartType.OBB in types && mode.can(Capability.OBB)
    val permsOk = m.permissions.isNotEmpty() && mode.can(Capability.PERMISSIONS)
    var apk by remember { mutableStateOf(m.apks.isNotEmpty()) }
    var data by remember { mutableStateOf(dataOk) }
    var ext by remember { mutableStateOf(extOk) }
    var obb by remember { mutableStateOf(obbOk) }
    var perms by remember { mutableStateOf(permsOk && restorePermissions) }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp),
    ) {
        Text("Restore ${m.label}", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Note("From ${placeInSentence(ref.place)}, ${formatTime(ctx, m.timestamp)}, version ${m.versionName ?: m.versionCode}", Modifier.padding(top = 4.dp, bottom = 12.dp))
        if (!m.mayBeFrom(tag)) Note(
            "Made on another phone: ${m.tag}." + if (dataOk) " Some apps may ask you to sign in again." else "",
            Modifier.padding(bottom = 12.dp), LocalStatusColors.current.updated,
        )
        // Only what this backup has is worth a switch.
        if (m.apks.isNotEmpty()) SwitchRow("App", "Installs this version", apk, horizontal = 0) { apk = it }
        if (hasData) SwitchRow("App data", if (dataOk) "Replaces the app's current logins and settings" else "Needs root on this phone", data, dataOk, 0) { data = it }
        if (PartType.EXTERNAL_DATA in types) SwitchRow("Files", if (extOk) "Media and downloads the app keeps" else "Needs Shizuku or root", ext, extOk, 0) { ext = it }
        if (PartType.OBB in types) SwitchRow("Game files", if (obbOk) "Extra downloads of large games" else "Needs Shizuku or root", obb, obbOk, 0) { obb = it }
        if (m.permissions.isNotEmpty()) SwitchRow("Permissions", if (permsOk) "What you allowed the app to use" else "Needs Shizuku or root", perms, permsOk, 0) { perms = it }

        if (mode == PrivilegeMode.NORMAL && apk) Note("Android will ask you to confirm the install.", Modifier.padding(top = 8.dp))
        if (mode == PrivilegeMode.ADB && apk && phoneMayPrompt) {
            Note("Your phone may ask before it installs a new app. Tap Install within about 10 seconds.", Modifier.padding(top = 8.dp))
        }
        MainButton("Restore", Modifier.padding(top = 20.dp), enabled = apk || data || ext || obb || perms) {
            onConfirm(RestoreOptions(apk, data, ext, obb, perms))
        }
    }
}
