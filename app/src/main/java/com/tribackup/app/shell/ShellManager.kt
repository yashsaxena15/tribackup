package com.tribackup.app.shell

import android.content.Context
import android.util.Log
import com.tribackup.app.settings.ModePreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/** Picks the active mode from the user's preference and what the device actually allows. */
object ShellManager {
    private const val TAG = "TriBackup/Shell"

    data class State(
        val active: PrivilegeMode = PrivilegeMode.NORMAL,
        val preference: ModePreference = ModePreference.AUTO,
        val rootGranted: Boolean = false,
        val shizukuInstalled: Boolean = false,
        val shizukuRunning: Boolean = false,
        val shizukuGranted: Boolean = false,
        val shizukuUid: Int = -1,
        // True until the first check finishes, so the UI does not claim "not installed" early.
        val checking: Boolean = true,
        val error: String? = null,
    ) {
        /** The user asked for a specific mode but the device can't provide it. */
        val preferenceUnmet: Boolean
            get() = !checking && when (preference) {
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun current(): PrivilegedShell? = current

    /**
     * Shizuku delivers its binder asynchronously, usually a moment after the app process
     * starts, and again whenever the Shizuku service restarts. Re-check the mode each time.
     */
    fun attach(context: Context, preference: suspend () -> ModePreference) {
        val app = context.applicationContext
        val refresh = {
            scope.launch { runCatching { resolve(app, preference(), interactive = false) } }
            Unit
        }
        Shizuku.addBinderReceivedListenerSticky { Log.i(TAG, "Shizuku binder received"); refresh() }
        Shizuku.addBinderDeadListener { Log.i(TAG, "Shizuku binder dead"); refresh() }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
    }

    /**
     * Resolves the shell to use. When [interactive] is true this may show the Shizuku
     * permission dialog or the root grant prompt. Never throws; problems go to [State.error].
     */
    suspend fun resolve(context: Context, pref: ModePreference, interactive: Boolean): PrivilegedShell? {
        val wantsAdb = pref == ModePreference.AUTO || pref == ModePreference.ADB
        val wantsRoot = pref == ModePreference.AUTO || pref == ModePreference.ROOT
        _state.update { it.copy(checking = true, preference = pref, error = null) }

        // Automatic mode prefers root, so with root there is no reason to ask for Shizuku.
        val rootFirst = if (interactive && pref == ModePreference.AUTO) {
            withContext(Dispatchers.IO) { runCatching { RootManager.check(force = true) }.getOrDefault(false) }
        } else null

        // Ask for Shizuku permission outside the lock, with a timeout: if the dialog is
        // dismissed or never shown, the callback never fires.
        var error: String? = null
        if (interactive && wantsAdb && rootFirst != true && ShizukuManager.isRunning() && !ShizukuManager.hasPermission()) {
            val granted = withContext(Dispatchers.Main) {
                withTimeoutOrNull(60_000) { runCatching { ShizukuManager.requestPermission() }.getOrNull() }
            }
            if (granted != true) error = "Shizuku permission was not granted"
        }

        return lock.withLock {
            withContext(Dispatchers.IO) {
                var shell: PrivilegedShell? = null
                var root = false
                try {
                    root = rootFirst ?: (wantsRoot && RootManager.check(force = interactive))
                    val shizukuGranted = ShizukuManager.hasPermission()
                    shell = when (pref) {
                        ModePreference.NORMAL -> null
                        ModePreference.ROOT -> if (root) RootShell() else null
                        ModePreference.ADB -> if (shizukuGranted) ShizukuManager.obtainShell(context) else null
                        ModePreference.AUTO -> when {
                            root -> RootShell()
                            shizukuGranted -> ShizukuManager.obtainShell(context)
                            else -> null
                        }
                    }
                    if (shell == null && wantsAdb && shizukuGranted && !root) {
                        error = ShizukuManager.lastError ?: "Could not start the Shizuku shell service"
                    }
                    // Sanity check: the shell must actually run commands.
                    if (shell != null) {
                        val r = shell.test()
                        Log.i(TAG, "Active ${shell.mode}: ${r.out.trim()}")
                        if (!r.ok) {
                            error = "Shell test failed: $r"
                            shell = null
                        }
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "resolve failed", t)
                    error = "${t.javaClass.simpleName}: ${t.message}"
                    shell = null
                }
                current = shell
                val running = ShizukuManager.isRunning()
                _state.value = State(
                    active = shell?.mode ?: PrivilegeMode.NORMAL,
                    preference = pref,
                    rootGranted = root,
                    shizukuInstalled = running || ShizukuManager.isInstalled(context),
                    shizukuRunning = running,
                    shizukuGranted = ShizukuManager.hasPermission(),
                    shizukuUid = if (running) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1,
                    checking = false,
                    error = error,
                )
                shell
            }
        }
    }
}
