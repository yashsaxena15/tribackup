package com.tribackup.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private data class Tab(val title: String, val icon: ImageVector)

private val tabs = listOf(Tab("Home", AppIcons.Home), Tab("Apps", AppIcons.Apps), Tab("Settings", AppIcons.Tune))

@Composable
fun MainScreen(vm: MainViewModel) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var showProgress by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val progress by vm.progress.collectAsStateWithLifecycle()
    val needsSetup by vm.needsSetup.collectAsStateWithLifecycle()
    val detail by vm.detail.collectAsStateWithLifecycle()
    val phonePage by vm.phonePage.collectAsStateWithLifecycle()
    val kept = rememberSaveableStateHolder()
    val appList = rememberLazyListState()

    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }

    // Back from another tab goes Home first; anything opened on top handles Back before this.
    BackHandler(enabled = tab != 0) { tab = 0 }

    val setup = needsSetup != false
    val d = detail
    val open = page
    val phone = phonePage
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (!setup && !showProgress && open == null && d == null && phone == null) Column {
                if (tab != 0) RunningStrip(progress) { showProgress = true }
                NavBar(tab) { tab = it }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            when {
                needsSetup == null -> {} // the settings are still being read
                open != null -> {
                    BackHandler { page = null }
                    SettingsPageScreen(vm, open) { page = null }
                }
                setup -> SetupScreen(vm, onAccess = { page = SettingsPage.ACCESS })
                showProgress -> {
                    BackHandler {
                        showProgress = false
                        if (!progress.running) vm.dismissSummary()
                    }
                    ProgressScreen(
                        progress,
                        onBack = { showProgress = false },
                        onStop = vm::cancelBackup,
                        onDone = { showProgress = false; vm.dismissSummary() },
                        onRetry = { vm.retryRestore(it) },
                    )
                }
                phone != null -> PhoneDataScreen(phone, vm, onPassword = { page = SettingsPage.PASSWORD })
                d != null -> AppDetailScreen(d, vm) { ref, opts -> if (vm.restore(ref, opts)) showProgress = true }
                tab == 0 -> HomeScreen(vm, onOpen = { page = it }, onChooseApps = { tab = 1 }, onOpenProgress = { showProgress = true }, onPhoneData = vm::openPhoneData)
                // Keeps the search, filter and place in the list while an app is open.
                tab == 1 -> kept.SaveableStateProvider("apps") { AppsScreen(vm, appList) }
                else -> {
                    val s by vm.settings.collectAsStateWithLifecycle()
                    val shell by vm.shellState.collectAsStateWithLifecycle()
                    SettingsList(s, shell.active) { page = it }
                }
            }
        }
    }
    BackupSheet(vm) { choice -> if (vm.startBackup(choice)) showProgress = true }
}

@Composable
internal fun NavBar(tab: Int, onTab: (Int) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        tabs.forEachIndexed { i, t ->
            NavigationBarItem(
                selected = tab == i,
                onClick = { onTab(i) },
                icon = { Icon(t.icon, contentDescription = null) },
                label = { Text(t.title) },
            )
        }
    }
}
