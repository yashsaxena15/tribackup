package com.tribackup.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import com.tribackup.app.backup.CallLogs
import com.tribackup.app.backup.Messages
import com.tribackup.app.backup.PhoneData
import com.tribackup.app.backup.Wallpapers
import com.tribackup.app.backup.WifiNetworks
import com.tribackup.app.backup.BackupJson
import com.tribackup.app.shell.PrivilegeMode
import kotlinx.serialization.builtins.ListSerializer
import com.tribackup.app.backup.Newest
import com.tribackup.app.backup.BackupWorker
import com.tribackup.app.backup.InstallBlockedException
import com.tribackup.app.backup.Operations
import com.tribackup.app.backup.PartSizes
import com.tribackup.app.backup.RestoreOptions
import com.tribackup.app.backup.measureParts
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.MAX_TAG
import com.tribackup.app.settings.SecretStore
import com.tribackup.app.settings.StorageType
import com.tribackup.app.shell.ShellManager
import com.tribackup.app.storage.StorageFactory
import com.tribackup.app.telestore.TeleStoreClient
import com.tribackup.app.telestore.TsDirectConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
            repo.settings.update { it } // keeps the tag when the phone gets another name later
            val s = repo.settings.current()
            _needsSetup.value = !s.setupDone && s.configuredPlaces.isEmpty()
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
            val catalogs = repo.catalogs()
            val tag = repo.settings.current().phoneTag
            fun put(pkg: String, place: StorageType, found: Newest?) = _statuses.update { old ->
                fun Map<StorageType, BackupMeta>?.with(meta: BackupMeta?) = orEmpty().let { if (meta != null) it + (place to meta) else it - place }
                val mine = old[pkg]?.places.with(found?.mine)
                val others = old[pkg]?.others.with(found?.other)
                if (mine.isEmpty() && others.isEmpty()) old - pkg else old + (pkg to BackupStatus(mine, others))
            }
            // Backups in a place that was taken out of TriBackup aren't shown any more.
            for (pkg in _statuses.value.keys) for (place in StorageType.entries - catalogs.keys) put(pkg, place, null)
            // One place that can't be reached must not hide what the others have.
            coroutineScope {
                for ((place, catalog) in catalogs) launch {
                    try {
                        val packages = catalog.packages()
                        for (pkg in _statuses.value.keys - packages.toSet()) put(pkg, place, null)
                        for (pkg in packages) put(pkg, place, catalog.newest(pkg, tag))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        toast("Can't read your backups on ${placeInSentence(place)}: ${e.message}")
                    }
                }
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
        if (s.configuredPlaces.isEmpty()) return toast("Choose where backups go first")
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
        if (progress.value.running || phoneJob?.isActive == true) {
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
            val found = repo.catalogs().map { (place, catalog) ->
                async { place to runCatching { catalog.list(d.packageName) } }
            }.awaitAll()
            set {
                it.copy(
                    loading = false,
                    backups = found.flatMap { (_, r) -> r.getOrDefault(emptyList()) }.sortedByDescending { ref -> ref.meta.timestamp },
                    error = found.mapNotNull { (place, r) ->
                        r.exceptionOrNull()?.let { e -> "Can't read your backups on ${placeInSentence(place)}: ${e.message}" }
                    }.joinToString("\n").ifEmpty { null },
                )
            }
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
        if (progress.value.running || phoneJob?.isActive == true) {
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
            Operations.Progress(running = true, title = "Restore", item = label, packageName = ref.meta.packageName, place = ref.place, current = 1, total = 1)
        )
        viewModelScope.launch {
            try {
                val from = repo.settings.current().copy(storageType = ref.place)
                repo.engine(interactive = true, s = from).restore(ref, opts) { step -> Operations.update { it.copy(step = step) } }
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
            runCatching { repo.catalogs()[ref.place]?.delete(ref) }
                .onFailure { toast("Delete failed: ${it.message}") }
            loadDetail()
            refreshStatuses()
        }
    }

    fun dismissSummary() = Operations.set(Operations.Progress())

    // ---- Call logs, Wi-Fi networks and wallpaper ----

    /** What is missing before phone data can be backed up. */
    enum class Need { NOTHING, PERMISSION, ROOT, PASSWORD }

    data class PhonePage(
        val kind: PhoneData,
        val loading: Boolean = true,
        val need: Need = Need.NOTHING,
        /** What is on the phone now; null if it can't be read or there is nothing. */
        val found: String? = null,
        val remark: String? = null,
        val pictures: Map<String, ByteArray> = emptyMap(),
        val backups: List<BackupRef> = emptyList(),
        val error: String? = null,
        /** What is being done now. */
        val busy: String? = null,
        /** Networks Android itself has to ask about, because there is no shell to add them. */
        val toConfirm: List<WifiNetworks.Network> = emptyList(),
    )

    private val _phonePage = MutableStateFlow<PhonePage?>(null)
    val phonePage = _phonePage.asStateFlow()
    private var phoneJob: Job? = null
    private var pageJob: Job? = null

    private fun setPage(kind: PhoneData, change: (PhonePage) -> PhonePage) =
        _phonePage.update { if (it?.kind == kind) change(it) else it }

    fun openPhoneData(kind: PhoneData) {
        _phonePage.value = PhonePage(kind)
        loadPhoneData()
    }

    fun closePhoneData() {
        _phonePage.value = null
    }

    /** Looks again at what is on the phone and which backups there are. */
    fun loadPhoneData() {
        val kind = _phonePage.value?.kind ?: return
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            setPage(kind) { it.copy(loading = true, error = null) }
            launch {
                val now = withContext(Dispatchers.IO) { lookAtPhone(PhonePage(kind)) }
                setPage(kind) { it.copy(need = now.need, found = now.found, remark = now.remark, pictures = now.pictures) }
            }
            val found = repo.catalogs().map { (place, catalog) ->
                async { place to runCatching { catalog.list(kind.id) } }
            }.awaitAll()
            setPage(kind) {
                it.copy(
                    loading = false,
                    backups = found.flatMap { (_, r) -> r.getOrDefault(emptyList()) }.sortedByDescending { ref -> ref.meta.timestamp },
                    error = found.mapNotNull { (place, r) ->
                        r.exceptionOrNull()?.let { e -> "Can't read your backups on ${placeInSentence(place)}: ${e.message}" }
                    }.joinToString("\n").ifEmpty { null },
                )
            }
        }
    }

    /** Blocks; fills in what [page] says about the phone. */
    private fun lookAtPhone(page: PhonePage): PhonePage = try {
        val shell = ShellManager.current()
        when (page.kind) {
            PhoneData.MESSAGES ->
                if (!PhoneAccess.granted(ctx, page.kind)) page.copy(need = Need.PERMISSION)
                else {
                    val mms = Messages.countMms(ctx)
                    page.copy(
                        found = Messages.read(ctx).size.let { if (it == 0) null else countMessages(it) },
                        remark = listOfNotNull(
                            if (mms > 0) "$mms picture or group messages (MMS) can't be saved yet." else null,
                            if (Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) {
                                "Xiaomi phones can hide bank and code messages from other apps. If some are missing, open this phone's " +
                                    "app settings for TriBackup and allow notification messages (SMS)."
                            } else null,
                            if (shell == null) "Restoring messages needs Shizuku or root." else null,
                        ).joinToString("\n").ifEmpty { null },
                    )
                }
            PhoneData.CALLS ->
                if (!PhoneAccess.granted(ctx, page.kind)) page.copy(need = Need.PERMISSION)
                else page.copy(found = countCalls(CallLogs.read(ctx).size))
            PhoneData.WIFI -> when {
                shell?.mode != PrivilegeMode.ROOT -> page.copy(need = Need.ROOT)
                else -> WifiNetworks.read(shell).let { found ->
                    page.copy(
                        // They hold passwords, so they never leave the phone unlocked.
                        need = if (settings.value.encryption && settings.value.hasPassword) Need.NOTHING else Need.PASSWORD,
                        found = if (found.networks.isEmpty()) null else countNetworks(found.networks.size),
                        remark = if (found.skipped == 0) null else "${found.skipped} can't be saved, such as networks with a company or school sign-in",
                    )
                }
            }
            PhoneData.WALLPAPER ->
                if (!PhoneAccess.granted(ctx, page.kind)) page.copy(need = Need.PERMISSION)
                else Wallpapers.read(ctx).let { found ->
                    page.copy(
                        found = if (found.pictures.isEmpty()) null else found.note,
                        remark = when {
                            found.live -> "Live wallpapers can't be saved, only pictures"
                            found.pictures.isEmpty() -> "This phone uses its built-in wallpaper, so there is no picture to save"
                            else -> null
                        },
                        pictures = found.pictures,
                    )
                }
        }
    } catch (e: Exception) {
        page.copy(remark = "Can't read it: ${e.message}")
    }

    private fun countMessages(n: Int) = if (n == 1) "1 message" else "$n messages"
    private fun countCalls(n: Int) = if (n == 1) "1 call" else "$n calls"
    private fun countNetworks(n: Int) = if (n == 1) "1 network" else "$n networks"

    /** Tries to get the permission through root or Shizuku. Returns whether TriBackup has it now. */
    suspend fun allowWithShell(kind: PhoneData): Boolean = withContext(Dispatchers.IO) {
        runCatching { ShellManager.current()?.let { PhoneAccess.grant(ctx, it, kind) } }
        PhoneAccess.granted(ctx, kind)
    }

    private fun phoneWork(kind: PhoneData, busy: String, failed: String, work: suspend () -> String?) {
        if (progress.value.running || phoneJob?.isActive == true) return toast("Another operation is running")
        phoneJob = viewModelScope.launch {
            setPage(kind) { it.copy(busy = busy) }
            try {
                withContext(Dispatchers.IO) { work() }?.let(::toast)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("$failed: ${e.message}")
            } finally {
                setPage(kind) { it.copy(busy = null) }
            }
            loadPhoneData()
        }
    }

    fun backUpPhoneData(kind: PhoneData, place: StorageType) = phoneWork(kind, "Saving to ${placeInSentence(place)}…", "Backup failed") {
        val s = repo.settings.current().copy(storageType = place)
        val engine = repo.engine(interactive = false, s = s)
        val note: String
        val files: Map<String, ByteArray>
        when (kind) {
            PhoneData.MESSAGES -> {
                val messages = Messages.read(ctx)
                if (messages.isEmpty()) throw IllegalStateException("there are no messages")
                note = countMessages(messages.size)
                files = mapOf(Messages.FILE to BackupJson.encodeToString(ListSerializer(Messages.Message.serializer()), messages).toByteArray())
            }
            PhoneData.CALLS -> {
                val calls = CallLogs.read(ctx)
                if (calls.isEmpty()) throw IllegalStateException("the call log is empty")
                note = countCalls(calls.size)
                files = mapOf(CallLogs.FILE to BackupJson.encodeToString(ListSerializer(CallLogs.Call.serializer()), calls).toByteArray())
            }
            PhoneData.WIFI -> {
                if (!s.encryption) throw IllegalStateException("set a password first")
                val shell = ShellManager.current() ?: throw IllegalStateException("root is needed")
                val networks = WifiNetworks.read(shell).networks
                if (networks.isEmpty()) throw IllegalStateException("there are no networks to save")
                note = countNetworks(networks.size)
                files = mapOf(WifiNetworks.FILE to BackupJson.encodeToString(ListSerializer(WifiNetworks.Network.serializer()), networks).toByteArray())
            }
            PhoneData.WALLPAPER -> {
                val found = Wallpapers.read(ctx)
                if (found.pictures.isEmpty()) throw IllegalStateException("there is no picture to save")
                note = found.note
                files = found.pictures
            }
        }
        engine.savePhoneData(kind, files, note)
        "${kind.title}: saved to ${placeInSentence(place)}"
    }

    fun restorePhoneData(kind: PhoneData, ref: BackupRef) = phoneWork(kind, "Restoring…", "Restore failed") {
        val engine = repo.engine(interactive = false, s = repo.settings.current().copy(storageType = ref.place))
        when (kind) {
            PhoneData.MESSAGES -> {
                val shell = ShellManager.current() ?: throw IllegalStateException("adding messages needs Shizuku or root")
                val messages = BackupJson.decodeFromString(ListSerializer(Messages.Message.serializer()), engine.readPhoneData(ref, Messages.FILE).decodeToString())
                val added = Messages.restore(ctx, shell, messages) { done, total ->
                    setPage(kind) { it.copy(busy = "Restoring… $done of $total. Keep TriBackup open until this is done.") }
                }
                if (added == 0) "All these messages are already on this phone" else "Added ${countMessages(added)}"
            }
            PhoneData.CALLS -> {
                val calls = BackupJson.decodeFromString(ListSerializer(CallLogs.Call.serializer()), engine.readPhoneData(ref, CallLogs.FILE).decodeToString())
                val added = CallLogs.restore(ctx, calls)
                if (added == 0) "All these calls are already on this phone" else "Added ${countCalls(added)}"
            }
            PhoneData.WIFI -> {
                val networks = BackupJson.decodeFromString(ListSerializer(WifiNetworks.Network.serializer()), engine.readPhoneData(ref, WifiNetworks.FILE).decodeToString())
                val shell = ShellManager.current()
                if (shell != null && WifiNetworks.canUseCommands) {
                    val r = WifiNetworks.restore(shell, networks)
                    listOfNotNull(
                        "Added ${countNetworks(r.added)}",
                        if (r.already > 0) "${r.already} already on this phone" else null,
                        if (r.failed.isNotEmpty()) "couldn't add ${r.failed.joinToString()}" else null,
                    ).joinToString(", ")
                } else {
                    if (Build.VERSION.SDK_INT < 30) throw IllegalStateException("adding networks needs Android 11 or newer")
                    setPage(kind) { it.copy(toConfirm = networks) }
                    null
                }
            }
            PhoneData.WALLPAPER -> {
                for (name in ref.meta.files) Wallpapers.restore(ctx, name, engine.readPhoneData(ref, name).inputStream())
                "Wallpaper restored"
            }
        }
    }

    /** Android asked about the first [count] networks. */
    fun networksAsked(count: Int) = setPage(PhoneData.WIFI) { it.copy(toConfirm = it.toConfirm.drop(count)) }

    fun deletePhoneData(kind: PhoneData, ref: BackupRef) = phoneWork(kind, "Deleting…", "Delete failed") {
        repo.catalogs()[ref.place]?.delete(ref)
        null
    }

    // ---- Phones that share the places ----

    /** The backups with one tag; a null tag stands for the older backups that have none. */
    data class Phone(val tag: String?, val backups: List<BackupRef>)
    data class Phones(val busy: Boolean = false, val list: List<Phone> = emptyList(), val error: String? = null)

    private val _phones = MutableStateFlow(Phones())
    val phones = _phones.asStateFlow()
    private var phonesJob: Job? = null

    /** Reads every backup in every place, so it can take a while. */
    fun loadPhones() {
        if (phonesJob?.isActive == true) return
        phonesJob = viewModelScope.launch { readPhones() }
    }

    private suspend fun readPhones() {
        _phones.update { it.copy(busy = true, error = null) }
        val found = coroutineScope {
            repo.catalogs().map { (place, catalog) ->
                async { place to runCatching { (catalog.packages() + PhoneData.entries.map { it.id }).flatMap { catalog.list(it) } } }
            }.awaitAll()
        }
        _phones.value = Phones(
            list = found.flatMap { (_, r) -> r.getOrDefault(emptyList()) }.groupBy { it.meta.tag }
                .map { (tag, refs) -> Phone(tag, refs) }.sortedBy { it.tag?.lowercase() ?: "\uFFFF" },
            error = found.mapNotNull { (place, r) ->
                r.exceptionOrNull()?.let { e -> "Can't read your backups on ${placeInSentence(place)}: ${e.message}" }
            }.joinToString("\n").ifEmpty { null },
        )
    }

    fun setPhoneTag(tag: String) = update { it.copy(phoneTag = tag.trim().take(MAX_TAG)) }

    /** Deletes exactly the backups that were listed for [phone]. */
    fun deletePhone(phone: Phone) {
        if (progress.value.running || phoneJob?.isActive == true) return toast("Wait until the backup or restore is done")
        if (phonesJob?.isActive == true) return
        phonesJob = viewModelScope.launch {
            _phones.update { it.copy(busy = true) }
            val catalogs = repo.catalogs()
            var failed = 0
            for (ref in phone.backups) {
                try {
                    (catalogs[ref.place] ?: throw IllegalStateException("not set up")).delete(ref)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                }
            }
            val done = phone.backups.size - failed
            toast("Deleted $done ${if (done == 1) "backup" else "backups"}" + if (failed > 0) ". $failed couldn't be deleted" else "")
            readPhones()
            refreshStatuses()
        }
    }

    // ---- Settings ----

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            val before = settings.value
            repo.settings.update(transform)
            val after = repo.settings.current()
            if (after.mode != before.mode) ShellManager.resolve(ctx, after.mode, interactive = true)
            if (after.includeSystemApps != before.includeSystemApps) refreshApps()
            val moved = after.localTreeUri != before.localTreeUri ||
                after.webdavUrl != before.webdavUrl || after.webdavUser != before.webdavUser ||
                after.telestoreUrl != before.telestoreUrl || after.telestoreTokenSealed != before.telestoreTokenSealed
            if (moved || after.phoneTag != before.phoneTag) {
                _statuses.value = emptyMap()
                refreshStatuses()
            }
            BackupWorker.applySchedule(ctx, after)
        }
    }

    fun setEncryptionPassword(pw: String) = update {
        it.copy(encryptionPasswordSealed = SecretStore.seal(pw), encryption = true)
    }

    // The places. [makeUsual]: new backups go there from now on, also the automatic ones.

    fun setLocalFolder(uri: Uri, makeUsual: Boolean) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, flags) }
        update { it.withPlace(StorageType.LOCAL, makeUsual).copy(localTreeUri = uri.toString()) }
    }

    fun setWebDav(url: String, user: String, password: String?, makeUsual: Boolean) = update {
        it.withPlace(StorageType.WEBDAV, makeUsual).copy(
            webdavUrl = url.trim(),
            webdavUser = user.trim(),
            webdavPasswordSealed = password?.let(SecretStore::seal) ?: it.webdavPasswordSealed,
        )
    }

    // ---- TeleStore (Telegram) ----

    val telegram = App.telegram(app)

    /** Signs in to TeleStore, keeps the token sealed, and starts Telegram on this phone. */
    suspend fun signInTeleStore(server: String, user: String, password: String, makeUsual: Boolean) {
        val client = TeleStoreClient(server, null)
        val reply = client.login(user, password)
        val authed = TeleStoreClient(server, reply.token)
        val sealed = SecretStore.seal(reply.token)
        update {
            it.withPlace(StorageType.TELESTORE, makeUsual).copy(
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
            update {
                val left = it.copy(telestoreTokenSealed = null)
                if (left.storageConfigured) left else left.copy(storageType = left.configuredPlaces.firstOrNull() ?: StorageType.LOCAL)
            }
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
