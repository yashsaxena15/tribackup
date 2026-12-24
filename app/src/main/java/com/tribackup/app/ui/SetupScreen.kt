package com.tribackup.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.ShellManager

/** Shown once, on a new phone: what TriBackup can save, where backups go, and a password. */
@Composable
internal fun SetupScreen(vm: MainViewModel, onAccess: () -> Unit) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val shell by vm.shellState.collectAsStateWithLifecycle()
    var ask by remember { mutableStateOf(false) }
    SetupContent(s, shell, rememberPlaceActions(vm, s, makeUsual = true), onAccess, onPassword = { ask = true }, onDone = vm::finishSetup)
    if (ask) PasswordDialog(onDismiss = { ask = false }) { pw ->
        ask = false
        vm.setEncryptionPassword(pw)
    }
}

@Composable
internal fun SetupContent(
    s: AppSettings,
    shell: ShellManager.State,
    place: PlaceActions,
    onAccess: () -> Unit,
    onPassword: () -> Unit,
    onDone: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 32.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Let’s keep your apps safe", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
                Text(
                    "Three short steps. You can change everything later.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Step(1, "What can be saved", if (shell.checking) "Checking this phone…" else accessNote(shell.active), done = !shell.checking) {
                if (!shell.checking && shell.active == PrivilegeMode.NORMAL) TextButton(onClick = onAccess) { Text("Save more") }
            }

            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Step(2, "Where should backups go?", if (s.storageConfigured) placeName(s) else "Pick one", done = s.storageConfigured)
                GroupCard {
                    NavRow("Telegram", "Your own account. Needs a TeleStore server", AppIcons.Send, onClick = place.telegram)
                    RowDivider()
                    NavRow("A folder on this phone", "Easiest to start. Lost if the phone is lost", AppIcons.Folder, onClick = place.folder)
                    RowDivider()
                    NavRow("My own server", "Nextcloud, NAS or any WebDAV server", AppIcons.Cloud, onClick = place.server)
                }
            }

            Step(3, "Set a password", if (s.encryption) "App data is locked" else "Optional. Locks your app data", done = s.encryption) {
                TextButton(onClick = onPassword) { Text(if (s.hasPassword) "Change" else "Set") }
            }
        }
        Box(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            if (s.storageConfigured) MainButton("Start using TriBackup", onClick = onDone)
            else SecondButton("Skip for now", onClick = onDone)
        }
    }
}

@Composable
private fun Step(n: Int, title: String, note: String, done: Boolean, action: @Composable () -> Unit = {}) {
    val c = LocalStatusColors.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(
            Modifier.size(32.dp).background(if (done) c.safe else MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (done) Icon(AppIcons.Check, "Done", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.background)
            else Text("$n", fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Note(note)
        }
        action()
    }
}
