package com.tribackup.app.backup

import android.content.Context
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.SecretStore
import com.tribackup.app.settings.SettingsRepository
import com.tribackup.app.shell.ShellManager
import com.tribackup.app.storage.StorageFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Live progress shared by the UI and the background worker. */
object Operations {
    enum class Outcome { DONE, SKIPPED, FAILED }

    /** What happened to one app in a backup of several. */
    data class AppResult(val packageName: String, val label: String, val outcome: Outcome, val note: String? = null)

    data class Progress(
        val running: Boolean = false,
        val title: String = "",
        val current: Int = 0,
        val total: Int = 0,
        val item: String = "",
        val packageName: String = "",
        val step: String = "",
        val errors: List<String> = emptyList(),
        val summary: String? = null,
        /** The phone blocked the install; the user can try again. */
        val installBlocked: Boolean = false,
        /** Apps already handled, oldest first. */
        val results: List<AppResult> = emptyList(),
    )

    private val _state = MutableStateFlow(Progress())
    val state: StateFlow<Progress> = _state.asStateFlow()

    fun set(p: Progress) {
        _state.value = p
    }

    fun update(f: (Progress) -> Progress) {
        _state.value = f(_state.value)
    }
}

class BackupRepository(private val context: Context) {
    val settings = SettingsRepository(context)

    /** The backups in the chosen storage, or null if no location is set. */
    suspend fun catalog(): BackupCatalog? =
        StorageFactory.create(context, settings.current())?.let(::BackupCatalog)

    /** Builds an engine from current settings, the active mode and the chosen storage. */
    suspend fun engine(interactive: Boolean = false, s: AppSettings? = null): BackupEngine {
        val cfg = s ?: settings.current()
        val shell = ShellManager.resolve(context, cfg.mode, interactive)
        val storage = StorageFactory.create(context, cfg)
            ?: throw IllegalStateException("Choose a backup location in Settings first")
        val password = cfg.encryptionPasswordSealed?.let(SecretStore::open)?.toCharArray()
        if (cfg.encryption && password == null) {
            throw IllegalStateException("Encryption is on but no password is set")
        }
        val crypto = if (cfg.encryption) BackupCrypto.Session(password!!) else null
        return BackupEngine(context, storage, shell, cfg, crypto, password)
    }
}
