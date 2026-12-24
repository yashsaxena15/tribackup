package com.tribackup.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.BackupRef
import com.tribackup.app.backup.PhoneData
import com.tribackup.app.backup.Wallpapers
import com.tribackup.app.backup.WifiNetworks
import com.tribackup.app.backup.mayBeFrom
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.StorageType
import kotlinx.coroutines.launch

internal fun phoneDataIcon(kind: PhoneData) = when (kind) {
    PhoneData.MESSAGES -> AppIcons.Message
    PhoneData.CALLS -> AppIcons.Call
    PhoneData.WIFI -> AppIcons.Wifi
    PhoneData.WALLPAPER -> AppIcons.Picture
}

/** The way from Home to what isn't an app. */
@Composable
internal fun PhoneDataTiles(onOpen: (PhoneData) -> Unit) {
    GroupCard(padding = PaddingValues(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            PhoneData.entries.forEach { kind ->
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button) { onOpen(kind) }.padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(phoneDataIcon(kind), null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    Text(kind.title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
internal fun PhoneDataScreen(p: MainViewModel.PhonePage, vm: MainViewModel, onPassword: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by vm.settings.collectAsStateWithLifecycle()
    var restoring by remember { mutableStateOf<BackupRef?>(null) }
    var deleting by remember { mutableStateOf<BackupRef?>(null) }

    BackHandler(onBack = vm::closePhoneData)
    // Also after coming back from the password page.
    LaunchedEffect(s.encryption, s.hasPassword) { vm.loadPhoneData() }

    val openSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.loadPhoneData() }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        // Android stops asking after two refusals; then only its settings page helps.
        val activity = ctx as? Activity
        val blocked = answers.any { (name, ok) -> !ok && activity?.shouldShowRequestPermissionRationale(name) == false }
        if (blocked) openSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
        else vm.loadPhoneData()
    }
    val allow: () -> Unit = {
        scope.launch {
            when {
                vm.allowWithShell(p.kind) -> vm.loadPhoneData()
                PhoneAccess.needsAllFiles(p.kind) ->
                    openSettings.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                else -> ask.launch(PhoneAccess.permissions(p.kind).toTypedArray())
            }
        }
    }

    if (Build.VERSION.SDK_INT >= 30) AskAboutNetworks(p.toConfirm, vm::networksAsked)

    PhoneDataContent(
        p, s, rememberPlaceActions(vm, s, makeUsual = false), onBack = vm::closePhoneData, onAllow = allow, onPassword = onPassword,
        onBackup = { vm.backUpPhoneData(p.kind, it) }, onRestore = { restoring = it }, onDelete = { deleting = it },
    )

    restoring?.let { ref ->
        AlertDialog(
            onDismissRequest = { restoring = null },
            title = { Text("Restore ${p.kind.title.replaceFirstChar { if (p.kind == PhoneData.WIFI) it else it.lowercaseChar() }}?") },
            text = {
                Text(
                    when (p.kind) {
                        PhoneData.MESSAGES -> "Messages from this backup are added to your SMS app. Messages you already have stay, and none are added twice or sent again."
                        PhoneData.CALLS -> "Calls from this backup are added to the call log. Calls you already have stay, and none are added twice."
                        PhoneData.WIFI -> "Networks from this backup are added with their passwords. Networks this phone already knows stay as they are."
                        PhoneData.WALLPAPER -> "This replaces the wallpaper you have now."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    restoring = null
                    if ((p.kind == PhoneData.CALLS || p.kind == PhoneData.MESSAGES) && !PhoneAccess.granted(ctx, p.kind)) allow() else vm.restorePhoneData(p.kind, ref)
                }) { Text("Restore") }
            },
            dismissButton = { TextButton(onClick = { restoring = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { ref ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this backup?") },
            text = { Text("It will be deleted from ${placeInSentence(ref.place)}. This can't be undone.") },
            confirmButton = { TextButton(onClick = { deleting = null; vm.deletePhoneData(p.kind, ref) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/** Lets Android ask whether to save [networks]. It takes five at a time. */
@RequiresApi(30)
@Composable
private fun AskAboutNetworks(networks: List<WifiNetworks.Network>, onAsked: (Int) -> Unit) {
    val next = networks.take(5)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onAsked(5) }
    LaunchedEffect(next) {
        if (next.isEmpty()) return@LaunchedEffect
        val list = next.mapTo(ArrayList()) { n ->
            WifiNetworkSuggestion.Builder().setSsid(n.ssid).setIsHiddenSsid(n.hidden).apply {
                when (n.security) {
                    WifiNetworks.Security.WPA2 -> setWpa2Passphrase(n.password.orEmpty())
                    WifiNetworks.Security.WPA3 -> setWpa3Passphrase(n.password.orEmpty())
                    WifiNetworks.Security.OWE -> setIsEnhancedOpen(true)
                    WifiNetworks.Security.OPEN -> {}
                }
            }.build()
        }
        ask.launch(Intent(Settings.ACTION_WIFI_ADD_NETWORKS).putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, list))
    }
}

@Composable
internal fun PhoneDataContent(
    p: MainViewModel.PhonePage,
    s: AppSettings,
    setUp: PlaceActions,
    onBack: () -> Unit,
    onAllow: () -> Unit,
    onPassword: () -> Unit,
    onBackup: (StorageType) -> Unit,
    onRestore: (BackupRef) -> Unit,
    onDelete: (BackupRef) -> Unit,
) {
    var wanted by remember { mutableStateOf(s.storageType) }
    val place = readyPlace(s, wanted)
    val idle = p.busy == null
    Page(p.kind.title, onBack) {
        GroupCard(padding = PaddingValues(20.dp), spacing = Arrangement.spacedBy(12.dp)) {
            if (p.pictures.isNotEmpty()) Pictures(p.pictures)
            val title = when {
                p.found != null -> p.found
                p.need == MainViewModel.Need.PERMISSION -> "Permission needed"
                p.need == MainViewModel.Need.ROOT -> "Backing up needs root"
                p.remark != null -> "Nothing to save"
                p.loading -> "Looking…"
                else -> "Nothing to save"
            }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Note(
                when (p.need) {
                    MainViewModel.Need.PERMISSION ->
                        if (p.kind == PhoneData.MESSAGES) "Allow TriBackup to read your messages."
                        else if (p.kind == PhoneData.CALLS) "Allow TriBackup to read and add calls."
                        else "Android only shows the wallpaper to apps that may read your files."
                    MainViewModel.Need.ROOT -> "Android shows saved Wi-Fi passwords only to root. You can still restore a backup made on a rooted phone here."
                    MainViewModel.Need.PASSWORD -> "Wi-Fi backups hold your passwords, so they are always locked. Set a password for your backups first."
                    MainViewModel.Need.NOTHING -> when (p.kind) {
                        PhoneData.MESSAGES -> "Your text messages (SMS)."
                        PhoneData.CALLS -> "Who called, when and for how long."
                        PhoneData.WIFI -> "Names and passwords of the networks this phone knows."
                        PhoneData.WALLPAPER -> "The pictures on your home and lock screen."
                    }
                }
            )
            p.remark?.let { Note(it, color = LocalStatusColors.current.updated) }
            when (p.need) {
                MainViewModel.Need.PERMISSION -> MainButton("Allow", onClick = onAllow)
                MainViewModel.Need.PASSWORD -> MainButton("Set a password", onClick = onPassword)
                else -> {}
            }
        }
        if (p.need == MainViewModel.Need.NOTHING && p.found != null) {
            SectionLabel("Where to save it")
            GroupCard { PlacePicker(s, place, setUp, 16) { wanted = it } }
            if ((p.kind == PhoneData.CALLS || p.kind == PhoneData.MESSAGES) && !s.encryption) Note(
                "${if (p.kind == PhoneData.CALLS) "These calls" else "These messages, also those from your bank,"} will be saved without a password. You can set one in Settings.",
                Modifier.padding(horizontal = 4.dp), LocalStatusColors.current.updated,
            )
            MainButton("Back up now", enabled = idle && s.isConfigured(place)) { onBackup(place) }
        }
        p.busy?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Note(it, Modifier.padding(horizontal = 4.dp))
        }

        SectionLabel("Your backups")
        p.error?.let { Note(it, Modifier.padding(horizontal = 4.dp), MaterialTheme.colorScheme.error) }
        when {
            p.loading && p.backups.isEmpty() -> LinearProgressIndicator(Modifier.fillMaxWidth())
            p.backups.isEmpty() && p.error == null -> Note("None yet. Your first backup will show here.", Modifier.padding(horizontal = 4.dp))
        }
        p.backups.forEach { ref -> PhoneBackupCard(ref, s.phoneTag, idle, { onRestore(ref) }, { onDelete(ref) }) }
    }
}

@Composable
private fun Pictures(pictures: Map<String, ByteArray>) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        pictures.forEach { (name, bytes) ->
            val picture = remember(bytes) {
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
                val small = BitmapFactory.Options().apply { inSampleSize = (minOf(size.outWidth, size.outHeight) / 400).coerceAtLeast(1) }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, small)?.asImageBitmap()
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (picture != null) Image(
                    picture, null, Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop,
                )
                Note(Wallpapers.describe(listOf(name)))
            }
        }
    }
}

@Composable
private fun PhoneBackupCard(ref: BackupRef, tag: String, enabled: Boolean, onRestore: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val m = ref.meta
    var menu by remember { mutableStateOf(false) }
    GroupCard(padding = PaddingValues(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(formatTime(ctx, m.timestamp), style = MaterialTheme.typography.titleMedium)
                IconNote(placeIcon(ref.place), "On ${placeInSentence(ref.place)}")
                m.tag?.let { IconNote(AppIcons.Tag, if (m.mayBeFrom(tag)) "$it (this phone)" else it) }
                Note(listOfNotNull(m.note, formatSize(ctx, m.sizeBytes), if (m.encrypted) "locked" else null).joinToString(", "))
            }
            FilledTonalButton(onClick = onRestore, enabled = enabled, modifier = Modifier.padding(start = 8.dp).heightIn(min = 44.dp)) { Text("Restore") }
            Box {
                IconButton(onClick = { menu = true }, enabled = enabled) { Icon(AppIcons.More, "More options") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Delete backup") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}
