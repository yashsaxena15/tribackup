package com.tribackup.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tribackup.app.App
import com.tribackup.app.backup.AppEntry
import com.tribackup.app.backup.AppScanner
import com.tribackup.app.backup.BackupRef
import com.tribackup.app.backup.BackupWorker
import com.tribackup.app.backup.Operations
import com.tribackup.app.backup.RestoreOptions
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.SecretStore
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.ShellManager
import com.tribackup.app.storage.StorageFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val repo = App.repo(app)

    val settings: StateFlow<AppSettings> =
        repo.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val shellState = ShellManager.state
    val progress = Operations.state

    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps = _apps.asStateFlow()
    private val _loadingApps = MutableStateFlow(false)
    val loadingApps = _loadingApps.asStateFlow()

    /** Packages that have backups in storage but are not installed. */
    private val _archived = MutableStateFlow<List<String>>(emptyList())
    val archived = _archived.asStateFlow()

    val selected = MutableStateFlow<Set<String>>(emptySet())

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    data class Detail(
        val packageName: String,
        val label: String,
        val installed: Boolean,
        val loading: Boolean = true,
        val backups: List<BackupRef> = emptyList(),
        val error: String? = null,
    )

    private val _detail = MutableStateFlow<Detail?>(null)
    val detail = _detail.asStateFlow()

    init {
        viewModelScope.launch {
            val s = repo.settings.current()
            ShellManager.resolve(ctx, s.mode, interactive = false)
            BackupWorker.applySchedule(ctx, s)
            refreshApps()
        }
    }

    private fun toast(msg: String) {
        _messages.tryEmit(msg)
    }

    fun refreshApps() {
        viewModelScope.launch {
            _loadingApps.value = true
            val s = settings.value
            _apps.value = withContext(Dispatchers.IO) { AppScanner.scan(ctx, s.includeSystemApps) }
            _loadingApps.value = false
            refreshArchived()
        }
    }

    private suspend fun refreshArchived() {
        if (!settings.value.storageConfigured) return
        runCatching {
            val engine = repo.engine()
            val installed = _apps.value.map { it.packageName }.toSet()
            engine.listBackedUpPackages().filter { it !in installed }
        }.onSuccess { _archived.value = it }
    }

    fun recheckMode() {
        viewModelScope.launch {
            ShellManager.resolve(ctx, settings.value.mode, interactive = true)
        }
    }

    fun toggle(pkg: String) {
        selected.value = selected.value.let { if (pkg in it) it - pkg else it + pkg }
    }

    fun selectAll(pkgs: List<String>) {
        selected.value = if (selected.value.containsAll(pkgs)) emptySet() else pkgs.toSet()
    }

    fun backup(pkgs: Collection<String>) {
        val s = settings.value
        if (!s.storageConfigured) return toast("Choose a backup location in Settings first")
        if (s.encryption && !s.hasPassword) return toast("Set an encryption password first")
        if (pkgs.isEmpty()) return toast("Nothing selected")
        if (progress.value.running) return toast("A backup is already running")
        BackupWorker.runNow(ctx, pkgs.toList())
        selected.value = emptySet()
        toast("Backup started for ${pkgs.size} app(s)")
    }

    fun backupAll() = backup(_apps.value.map { it.packageName })

    fun cancelBackup() {
        BackupWorker.cancel(ctx)
        // Cancelling also removed a running periodic job; put the schedule back.
        BackupWorker.applySchedule(ctx, settings.value)
        Operations.set(Operations.Progress(summary = "Backup cancelled"))
    }

    fun openDetail(pkg: String) {
        val app = _apps.value.firstOrNull { it.packageName == pkg }
        _detail.value = Detail(pkg, app?.label ?: pkg, installed = app != null)
        loadDetail()
    }

    private fun loadDetail() {
        val d = _detail.value ?: return
        viewModelScope.launch {
            _detail.value = d.copy(loading = true, error = null)
            runCatching { repo.engine().listBackups(d.packageName) }
                .onSuccess { list -> _detail.value = _detail.value?.copy(loading = false, backups = list) }
                .onFailure { e -> _detail.value = _detail.value?.copy(loading = false, error = e.message) }
        }
    }

    fun closeDetail() {
        _detail.value = null
    }

    fun restore(ref: BackupRef, opts: RestoreOptions) {
        if (progress.value.running) return toast("Another operation is running")
        val needsInstallPermission = opts.apk && ShellManager.current() == null &&
            !ctx.packageManager.canRequestPackageInstalls()
        if (needsInstallPermission) {
            toast("Allow TriBackup to install apps, then try again")
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        viewModelScope.launch {
            val label = ref.meta.label
            Operations.set(Operations.Progress(running = true, title = "Restore", item = label, current = 1, total = 1))
            try {
                repo.engine(interactive = true).restore(ref, opts) { step -> Operations.update { it.copy(step = step) } }
                Operations.set(Operations.Progress(summary = "Restored $label"))
                refreshApps()
            } catch (e: Exception) {
                Operations.set(Operations.Progress(summary = "Restore failed", errors = listOf("$label: ${e.message}")))
            }
        }
    }

    fun deleteBackup(ref: BackupRef) {
        viewModelScope.launch {
            runCatching { repo.engine().delete(ref) }
                .onFailure { toast("Delete failed: ${it.message}") }
            loadDetail()
        }
    }

    fun dismissSummary() = Operations.set(Operations.Progress())

    // ---- Settings ----

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            val before = settings.value
            repo.settings.update(transform)
            val after = repo.settings.current()
            if (after.mode != before.mode) ShellManager.resolve(ctx, after.mode, interactive = true)
            if (after.includeSystemApps != before.includeSystemApps) refreshApps()
            BackupWorker.applySchedule(ctx, after)
        }
    }

    fun setEncryptionPassword(pw: String) = update {
        it.copy(encryptionPasswordSealed = SecretStore.seal(pw), encryption = true)
    }

    fun setLocalFolder(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, flags) }
        update { it.copy(storageType = StorageType.LOCAL, localTreeUri = uri.toString()) }
        refreshApps()
    }

    fun setWebDav(url: String, user: String, password: String?) = update {
        it.copy(
            storageType = StorageType.WEBDAV,
            webdavUrl = url.trim(),
            webdavUser = user.trim(),
            webdavPasswordSealed = password?.let(SecretStore::seal) ?: it.webdavPasswordSealed,
        )
    }

    fun testStorage() {
        viewModelScope.launch {
            val storage = StorageFactory.create(ctx, settings.value)
                ?: return@launch toast("No backup location set")
            runCatching { storage.test() }
                .onSuccess { toast("Connected: ${storage.displayName}") }
                .onFailure { toast("Failed: ${it.message}") }
        }
    }
}
