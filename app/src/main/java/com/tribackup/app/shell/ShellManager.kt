package com.tribackup.app.shell

import android.content.Context
import com.tribackup.app.settings.ModePreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Picks the active mode from the user's preference and what the device actually allows. */
object ShellManager {

    data class State(
        val active: PrivilegeMode = PrivilegeMode.NORMAL,
        val preference: ModePreference = ModePreference.AUTO,
        val rootGranted: Boolean = false,
        val shizukuInstalled: Boolean = false,
        val shizukuRunning: Boolean = false,
        val shizukuGranted: Boolean = false,
        val checking: Boolean = false,
    ) {
        /** The user asked for a specific mode but the device can't provide it. */
        val preferenceUnmet: Boolean
            get() = when (preference) {
                ModePreference.ROOT -> active != PrivilegeMode.ROOT
                ModePreference.ADB -> active != PrivilegeMode.ADB
                else -> false
            }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var current: PrivilegedShell? = null
    private val lock = Mutex()

    fun current(): PrivilegedShell? = current

    /**
     * Resolves the shell to use. When [interactive] is true this may show the Shizuku
     * permission dialog or the root grant prompt.
     */
    suspend fun resolve(context: Context, pref: ModePreference, interactive: Boolean): PrivilegedShell? =
        lock.withLock {
            withContext(Dispatchers.IO) {
                _state.update { it.copy(checking = true, preference = pref) }
                val wantsAdb = pref == ModePreference.AUTO || pref == ModePreference.ADB
                val wantsRoot = pref == ModePreference.AUTO || pref == ModePreference.ROOT

                val root = if (wantsRoot) RootManager.check(force = interactive) else false
                val running = ShizukuManager.isRunning()
                if (interactive && wantsAdb && !root && running && !ShizukuManager.hasPermission()) {
                    runCatching { ShizukuManager.requestPermission() }
                }
                val shizukuGranted = ShizukuManager.hasPermission()

                val shell: PrivilegedShell? = when (pref) {
                    ModePreference.NORMAL -> null
                    ModePreference.ROOT -> if (root) RootShell() else null
                    ModePreference.ADB -> if (shizukuGranted) ShizukuManager.obtainShell(context) else null
                    ModePreference.AUTO -> when {
                        root -> RootShell()
                        shizukuGranted -> ShizukuManager.obtainShell(context)
                        else -> null
                    }
                }
                current = shell
                _state.value = State(
                    active = shell?.mode ?: PrivilegeMode.NORMAL,
                    preference = pref,
                    rootGranted = root,
                    shizukuInstalled = ShizukuManager.isInstalled(context),
                    shizukuRunning = running,
                    shizukuGranted = shizukuGranted,
                    checking = false,
                )
                shell
            }
        }
}
