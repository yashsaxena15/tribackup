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
import com.tribackup.app.backup.BackupChoice
import com.tribackup.app.backup.BackupMeta
import com.tribackup.app.backup.BackupRef
import com.tribackup.app.backup.BackupStatus
import com.tribackup.app.backup.BackupWorker
import com.tribackup.app.backup.InstallBlockedException
import com.tribackup.app.backup.Operations
import com.tribackup.app.backup.PartSizes
import com.tribackup.app.backup.RestoreOptions
import com.tribackup.app.backup.measureParts
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.SecretStore
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.ShellManager
import com.tribackup.app.storage.StorageFactory
import com.tribackup.app.telestore.TeleStoreClient
import com.tribackup.app.telestore.TsDirectConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    private val repo = App.repo(app)

    val settings: StateFlow<AppSettings> =
        repo.settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val shellState = ShellManager.state

    /** Null until the settings are read, then whether to show the first-time setup. */
    private val _needsSetup = MutableStateFlow<Boolean?>(null)
    val needsSetup = _needsSetup.asStateFlow()
    val progress = Operations.state

    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps = _apps.asStateFlow()
    private val _loadingApps = MutableStateFlow(false)
    val loadingApps = _loadingApps.asStateFlow()

    /** Newest backup per package, filled in while the storage is being read. */
    private val _statuses = MutableStateFlow<Map<String, BackupStatus>>(emptyMap())
    val statuses = _statuses.asStateFlow()
    private val _loadingStatuses = MutableStateFlow(false)
    val loadingStatuses = _loadingStatuses.asStateFlow()
    private var statusJob: Job? = null

    /** Newest backup of each package that is no longer installed. */
    val archived: StateFlow<List<BackupMeta>> = combine(_apps, _statuses) { apps, statuses ->
        if (apps.isEmpty()) return@combine emptyList()
        val installed = apps.map { it.packageName }.toSet()
        // System apps may be hidden from the list, so ask Android as well.
        statuses.values.map { it.latest }
            .filter { it.packageName !in installed && AppScanner.get(ctx, it.packageName) == null }
            .sortedBy { it.label.lowercase() }
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** An open backup sheet. [sizes] is only measured for a single app. */
    data class BackupRequest(val packages: List<String>, val sizes: PartSizes? = null)

    private val _request = MutableStateFlow<BackupRequest?>(null)
    val request = _request.asStateFlow()

    val selected = MutableStateFlow<Set<String>>(emptySet())

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()

    data class Detail(
        val packageName: String,
        val label: String,
        val app: AppEntry?,
        val sizes: PartSizes? = null,
        val loading: Boolean = true,
        val backups: List<BackupRef> = emptyList(),
        val error: String? = null,
    )

    private val _detail = MutableStateFlow<Detail?>(null)
    val detail = _detail.asStateFlow()

    init {
        viewModelScope.launch {
            val s = repo.settings.current()
            _needsSetup.value = !s.setupDone && !s.storageConfigured
            ShellManager.resolve(ctx, s.mode, interactive = false)
            BackupWorker.applySchedule(ctx, s)
            refreshApps()
        }
        viewModelScope.launch {
            var wasRunning = false
            progress.collect {
                if (wasRunning && !it.running) {
                    refreshStatuses()
                    if (_detail.value != null) loadDetail()
                }
                wasRunning = it.running
            }
        }
    }

    private fun toast(msg: String) {
        _messages.tryEmit(msg)
    }

    fun refreshApps() {
        viewModelScope.launch {
            _loadingApps.value = true
            val s = repo.settings.current()
            _apps.value = withContext(Dispatchers.IO) { AppScanner.scan(ctx, s.includeSystemApps) }
            _loadingApps.value = false
            refreshStatuses()
        }
    }

    private fun refreshStatuses() {
        statusJob?.cancel()
        statusJob = viewModelScope.launch {
            _loadingStatuses.value = true
            try {
                val catalog = repo.catalog()
                val packages = catalog?.packages().orEmpty()
                _statuses.update { old -> old.filterKeys { it in packages } }
                for (pkg in packages) {
                    val status = catalog?.status(pkg)
                    _statuses.update { if (status != null) it + (pkg to status) else it - pkg }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Can't read existing backups: ${e.message}")
            }
            _loadingStatuses.value = false
        }
    }

    fun finishSetup() {
        _needsSetup.value = false
        update { it.copy(setupDone = true) }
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

    /** Opens the sheet that asks what to back up. */
    fun requestBackup(pkgs: Collection<String>) {
        val s = settings.value
        if (!s.storageConfigured) return toast("Choose a backup location in Settings first")
        if (s.encryption && !s.hasPassword) return toast("Set an encryption password first")
        if (pkgs.isEmpty()) return toast("Nothing selected")
        if (progress.value.running) return toast("A backup is already running")
        val req = BackupRequest(pkgs.toList())
        _request.value = req
        val app = _apps.value.firstOrNull { it.packageName == pkgs.singleOrNull() } ?: return
        viewModelScope.launch {
            val sizes = measure(app)
            _request.update { if (it === req) req.copy(sizes = sizes) else it }
        }
    }

    private suspend fun measure(app: AppEntry): PartSizes = withContext(Dispatchers.IO) {
        val skipCache = repo.settings.current().excludeCache
        runCatching { measureParts(app, ShellManager.current(), skipCache) }
            .getOrElse { measureParts(app, null, skipCache) }
    }

    fun dismissRequest() {
        _request.value = null
    }

    /** Returns whether the backup was started. */
    fun startBackup(choice: BackupChoice): Boolean {
        val pkgs = _request.value?.packages ?: return false
        _request.value = null
        if (progress.value.running) {
            toast("A backup is already running")
            return false
        }
        dismissSummary() // the last result, so it isn't taken for this backup's
        BackupWorker.runNow(ctx, pkgs, choice)
        selected.value = emptySet()
        return true
    }

    fun cancelBackup() {
        BackupWorker.cancel(ctx)
        // Cancelling also removed a running periodic job; put the schedule back.
        BackupWorker.applySchedule(ctx, settings.value)
        Operations.set(Operations.Progress(summary = "Backup cancelled"))
    }

    fun openDetail(pkg: String) {
        val app = _apps.value.firstOrNull { it.packageName == pkg }
        _detail.value = Detail(pkg, app?.label ?: _statuses.value[pkg]?.latest?.label ?: pkg, app)
        loadDetail()
    }

    private fun loadDetail() {
        val d = _detail.value ?: return
        viewModelScope.launch {
            fun set(change: (Detail) -> Detail) =
                _detail.update { if (it?.packageName == d.packageName) change(it) else it }
            set { it.copy(loading = true, error = null) }
            // A restore may have just installed or updated the app.
            val app = withContext(Dispatchers.IO) { AppScanner.get(ctx, d.packageName) }
            set { it.copy(app = app) }
            if (app != null) launch {
                val sizes = measure(app)
                set { it.copy(sizes = sizes) }
            }
            runCatching { repo.catalog()?.list(d.packageName).orEmpty() }
                .onSuccess { list -> set { it.copy(loading = false, backups = list) } }
                .onFailure { e -> set { it.copy(loading = false, error = e.message) } }
        }
    }

    fun closeDetail() {
        _detail.value = null
    }

    private var blockedRestore: Pair<BackupRef, RestoreOptions>? = null

    /** Repeats a restore whose install the phone blocked. */
    fun retryRestore(androidInstaller: Boolean) {
        val (ref, opts) = blockedRestore ?: return
        restore(ref, opts.copy(androidInstaller = androidInstaller))
    }

    /** Returns whether the restore was started. */
    fun restore(ref: BackupRef, opts: RestoreOptions): Boolean {
        if (progress.value.running) {
            toast("Another operation is running")
            return false
        }
        val needsInstallPermission = opts.apk && (opts.androidInstaller || ShellManager.current() == null) &&
            !ctx.packageManager.canRequestPackageInstalls()
        if (needsInstallPermission) {
            toast("Allow TriBackup to install apps, then try again")
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        val label = ref.meta.label
        Operations.set(
            Operations.Progress(running = true, title = "Restore", item = label, packageName = ref.meta.packageName, current = 1, total = 1)
        )
        viewModelScope.launch {
            try {
                repo.engine(interactive = true).restore(ref, opts) { step -> Operations.update { it.copy(step = step) } }
                Operations.set(Operations.Progress(summary = "Restored $label"))
                refreshApps()
            } catch (e: InstallBlockedException) {
                blockedRestore = ref to opts
                Operations.set(
                    Operations.Progress(summary = "$label was not installed", errors = listOfNotNull(e.message), installBlocked = true)
                )
            } catch (e: Exception) {
                Operations.set(Operations.Progress(summary = "Restore failed", errors = listOf("$label: ${e.message}")))
            }
        }
        return true
    }

    fun deleteBackup(ref: BackupRef) {
        viewModelScope.launch {
            runCatching { repo.catalog()?.delete(ref) }
                .onFailure { toast("Delete failed: ${it.message}") }
            loadDetail()
            refreshStatuses()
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
            val moved = after.storageType != before.storageType || after.localTreeUri != before.localTreeUri ||
                after.webdavUrl != before.webdavUrl || after.webdavUser != before.webdavUser ||
                after.telestoreUrl != before.telestoreUrl || after.telestoreTokenSealed != before.telestoreTokenSealed
            if (moved) {
                _statuses.value = emptyMap()
                refreshStatuses()
            }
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
    }

    fun setWebDav(url: String, user: String, password: String?) = update {
        it.copy(
            storageType = StorageType.WEBDAV,
            webdavUrl = url.trim(),
            webdavUser = user.trim(),
            webdavPasswordSealed = password?.let(SecretStore::seal) ?: it.webdavPasswordSealed,
        )
    }

    // ---- TeleStore (Telegram) ----

    val telegram = App.telegram(app)

    /** Signs in to TeleStore, keeps the token sealed, and starts Telegram on this phone. */
    suspend fun signInTeleStore(server: String, user: String, password: String) {
        val client = TeleStoreClient(server, null)
        val reply = client.login(user, password)
        val authed = TeleStoreClient(server, reply.token)
        val sealed = SecretStore.seal(reply.token)
        update {
            it.copy(
                storageType = StorageType.TELESTORE,
                telestoreUrl = authed.baseUrl.toString(),
                telestoreUser = reply.username ?: user.trim(),
                telestoreTokenSealed = sealed,
            )
        }
        if (telegram.available) telegram.start(authed.directConfig()) else telegram.start(TsDirectConfig(0, ""))
    }

    /** Starts Telegram with TeleStore's app ID (a saved Telegram session signs in by itself). */
    suspend fun startTelegram() {
        val s = repo.settings.current()
        val token = s.telestoreTokenSealed?.let(SecretStore::open) ?: return
        if (!telegram.available) return telegram.start(TsDirectConfig(0, ""))
        telegram.start(TeleStoreClient(s.telestoreUrl, token).directConfig())
    }

    /** What TeleStore still needs before backups can go to Telegram, or null when it's ready. */
    suspend fun teleStoreMissing(): String? {
        val s = repo.settings.current()
        val token = s.telestoreTokenSealed?.let(SecretStore::open) ?: return null
        val client = TeleStoreClient(s.telestoreUrl, token)
        return when {
            client.profile().telegramId == null -> "Connect your Telegram account to TeleStore first (TeleStore › Account › Connect Telegram)."
            client.storageChat() == null -> "Set up your TeleStore storage channel first (TeleStore › Account › Index chat)."
            else -> null
        }
    }

    fun signOutTeleStore() {
        viewModelScope.launch {
            val s = repo.settings.current()
            s.telestoreTokenSealed?.let(SecretStore::open)?.let { TeleStoreClient(s.telestoreUrl, it).logout() }
            runCatching { telegram.signOut() }
            update { it.copy(telestoreTokenSealed = null, storageType = if (it.storageType == StorageType.TELESTORE) StorageType.LOCAL else it.storageType) }
        }
    }

    /** Sends a small test file to the chosen storage and deletes it; throws what went wrong. */
    suspend fun testStorageNow(): String {
        val storage = StorageFactory.create(ctx, repo.settings.current()) ?: throw IllegalStateException("No backup location set")
        storage.test()
        return "Connected: ${storage.displayName}"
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
