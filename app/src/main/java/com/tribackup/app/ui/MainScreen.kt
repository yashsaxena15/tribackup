package com.tribackup.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tribackup.app.backup.Operations

private data class Tab(val title: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("Home", Icons.Filled.Home),
    Tab("Apps", Icons.AutoMirrored.Filled.List),
    Tab("Settings", Icons.Filled.Settings),
)

@Composable
fun MainScreen(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val progress by vm.progress.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(t.icon, contentDescription = null) },
                        label = { Text(t.title) },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ProgressBanner(progress, onCancel = vm::cancelBackup, onDismiss = vm::dismissSummary, onRetry = vm::retryRestore)
            when (tab) {
                0 -> HomeScreen(vm, onOpenSettings = { tab = 2 })
                1 -> AppsScreen(vm)
                else -> SettingsScreen(vm)
            }
        }
    }
    BackupSheet(vm)
}

@Composable
private fun ProgressBanner(
    p: Operations.Progress,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: (androidInstaller: Boolean) -> Unit,
) {
    if (!p.running && p.summary == null) return
    Card(
        Modifier.fillMaxWidth().padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (p.running) {
                Text(
                    "${p.title}: ${p.item}" + if (p.total > 1) "  (${p.current}/${p.total})" else "",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (p.step.isNotBlank()) Text(p.step, style = MaterialTheme.typography.bodySmall)
                if (p.total > 1) {
                    LinearProgressIndicator(progress = { p.current / p.total.toFloat() }, Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else {
                Text(p.summary.orEmpty(), style = MaterialTheme.typography.titleSmall)
            }
            p.errors.take(5).forEach {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (p.errors.size > 5) Text("…and ${p.errors.size - 5} more", style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                if (p.running && p.title == "Backup") TextButton(onClick = onCancel) { Text("Cancel") }
                if (p.installBlocked) {
                    TextButton(onClick = { onRetry(true) }) { Text("Use Android's installer") }
                    TextButton(onClick = { onRetry(false) }) { Text("Try again") }
                }
                if (!p.running) TextButton(onClick = onDismiss) { Text("Dismiss") }
                Spacer(Modifier.width(0.dp))
            }
        }
    }
}
