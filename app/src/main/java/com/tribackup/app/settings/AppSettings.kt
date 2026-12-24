package com.tribackup.app.settings

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ModePreference(val label: String, val description: String) {
    AUTO("Automatic", "Use root if granted, otherwise Shizuku, otherwise normal"),
    ROOT("Root", "Full backups including app data"),
    ADB("ADB (Shizuku)", "No root needed; APKs, external data, OBB, permissions"),
    NORMAL("Normal", "No special access; APKs only, installs ask for confirmation"),
}

enum class StorageType { LOCAL, WEBDAV, TELESTORE }

data class AppSettings(
    /** The first-time setup was finished or skipped. */
    val setupDone: Boolean = false,

    /** Written into every backup, to tell phones that share a place apart. */
    val phoneTag: String = "",

    // Mode
    val mode: ModePreference = ModePreference.AUTO,

    // What to back up
    val backupApk: Boolean = true,
    val backupData: Boolean = true,
    val backupExtData: Boolean = false,
    val backupObb: Boolean = false,
    val backupPermissions: Boolean = true,
    val includeSystemApps: Boolean = false,
    val excludeCache: Boolean = true,
    val stopAppBeforeBackup: Boolean = true,

    // Archive
    val compression: Boolean = true,
    val compressionLevel: Int = 3,
    val encryption: Boolean = false,
    val encryptionPasswordSealed: String? = null,
    val keepBackups: Int = 3,

    // Location
    val storageType: StorageType = StorageType.LOCAL,
    val localTreeUri: String? = null,
    val webdavUrl: String = "",
    val webdavUser: String = "",
    val webdavPasswordSealed: String? = null,
    /** TeleStore: the server, the account and its sign-in token (sealed); backups go to Home › TriBackup. */
    val telestoreUrl: String = "",
    val telestoreUser: String = "",
    val telestoreTokenSealed: String? = null,

    // Schedule
    val scheduleEnabled: Boolean = false,
    val scheduleIntervalHours: Int = 24,
    val scheduleRequireCharging: Boolean = true,
    val scheduleRequireUnmetered: Boolean = true,
    val scheduleSkipUnchanged: Boolean = true,

    // Restore
    val restoreAllowDowngrade: Boolean = false,
    val restoreAsPlayStore: Boolean = false,
    val restorePermissions: Boolean = true,
) {
    val hasPassword get() = encryptionPasswordSealed != null
    fun isConfigured(place: StorageType) = when (place) {
        StorageType.LOCAL -> localTreeUri != null
        StorageType.WEBDAV -> webdavUrl.isNotBlank()
        StorageType.TELESTORE -> telestoreUrl.isNotBlank() && telestoreTokenSealed != null
    }

    /** Whether the usual place for new backups is ready. */
    val storageConfigured get() = isConfigured(storageType)
    val configuredPlaces get() = StorageType.entries.filter(::isConfigured)

    /** Settings after setting [place] up: it becomes the usual one if asked, or if there is none yet. */
    fun withPlace(place: StorageType, makeUsual: Boolean) =
        copy(storageType = if (makeUsual || !storageConfigured) place else storageType)
}

const val MAX_TAG = 40

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.dataStore

    /** The name the owner gave the phone, or its model. The first saved setting keeps it as the tag. */
    private val phoneName = (Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
        ?.trim()?.take(MAX_TAG)).takeUnless { it.isNullOrBlank() } ?: Build.MODEL.orEmpty().ifBlank { "Android" }

    private object K {
        val setupDone = booleanPreferencesKey("setup_done")
        val phoneTag = stringPreferencesKey("phone_tag")
        val mode = stringPreferencesKey("mode")
        val backupApk = booleanPreferencesKey("backup_apk")
        val backupData = booleanPreferencesKey("backup_data")
        val backupExtData = booleanPreferencesKey("backup_ext_data")
        val backupObb = booleanPreferencesKey("backup_obb")
        val backupPermissions = booleanPreferencesKey("backup_permissions")
        val includeSystemApps = booleanPreferencesKey("include_system_apps")
        val excludeCache = booleanPreferencesKey("exclude_cache")
        val stopApp = booleanPreferencesKey("stop_app")
        val compression = booleanPreferencesKey("compression")
        val compressionLevel = intPreferencesKey("compression_level")
        val encryption = booleanPreferencesKey("encryption")
        val encryptionPassword = stringPreferencesKey("encryption_password")
        val keepBackups = intPreferencesKey("keep_backups")
        val storageType = stringPreferencesKey("storage_type")
        val localTreeUri = stringPreferencesKey("local_tree_uri")
        val webdavUrl = stringPreferencesKey("webdav_url")
        val webdavUser = stringPreferencesKey("webdav_user")
        val webdavPassword = stringPreferencesKey("webdav_password")
        val telestoreUrl = stringPreferencesKey("telestore_url")
        val telestoreUser = stringPreferencesKey("telestore_user")
        val telestoreToken = stringPreferencesKey("telestore_token")
        val scheduleEnabled = booleanPreferencesKey("schedule_enabled")
        val scheduleInterval = intPreferencesKey("schedule_interval")
        val scheduleCharging = booleanPreferencesKey("schedule_charging")
        val scheduleUnmetered = booleanPreferencesKey("schedule_unmetered")
        val scheduleSkipUnchanged = booleanPreferencesKey("schedule_skip_unchanged")
        val restoreDowngrade = booleanPreferencesKey("restore_downgrade")
        val restorePlayStore = booleanPreferencesKey("restore_play_store")
        val restorePermissions = booleanPreferencesKey("restore_permissions")
    }

    val flow: Flow<AppSettings> = store.data.map { it.toSettings() }

    suspend fun current(): AppSettings = flow.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        store.edit { prefs -> prefs.write(transform(prefs.toSettings())) }
    }

    private fun Preferences.toSettings(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            setupDone = this[K.setupDone] ?: d.setupDone,
            phoneTag = this[K.phoneTag] ?: phoneName,
            mode = this[K.mode]?.let { runCatching { ModePreference.valueOf(it) }.getOrNull() } ?: d.mode,
            backupApk = this[K.backupApk] ?: d.backupApk,
            backupData = this[K.backupData] ?: d.backupData,
            backupExtData = this[K.backupExtData] ?: d.backupExtData,
            backupObb = this[K.backupObb] ?: d.backupObb,
            backupPermissions = this[K.backupPermissions] ?: d.backupPermissions,
            includeSystemApps = this[K.includeSystemApps] ?: d.includeSystemApps,
            excludeCache = this[K.excludeCache] ?: d.excludeCache,
            stopAppBeforeBackup = this[K.stopApp] ?: d.stopAppBeforeBackup,
            compression = this[K.compression] ?: d.compression,
            compressionLevel = this[K.compressionLevel] ?: d.compressionLevel,
            encryption = this[K.encryption] ?: d.encryption,
            encryptionPasswordSealed = this[K.encryptionPassword],
            keepBackups = this[K.keepBackups] ?: d.keepBackups,
            storageType = this[K.storageType]?.let { runCatching { StorageType.valueOf(it) }.getOrNull() } ?: d.storageType,
            localTreeUri = this[K.localTreeUri],
            webdavUrl = this[K.webdavUrl] ?: d.webdavUrl,
            webdavUser = this[K.webdavUser] ?: d.webdavUser,
            webdavPasswordSealed = this[K.webdavPassword],
            telestoreUrl = this[K.telestoreUrl] ?: d.telestoreUrl,
            telestoreUser = this[K.telestoreUser] ?: d.telestoreUser,
            telestoreTokenSealed = this[K.telestoreToken],
            scheduleEnabled = this[K.scheduleEnabled] ?: d.scheduleEnabled,
            scheduleIntervalHours = this[K.scheduleInterval] ?: d.scheduleIntervalHours,
            scheduleRequireCharging = this[K.scheduleCharging] ?: d.scheduleRequireCharging,
            scheduleRequireUnmetered = this[K.scheduleUnmetered] ?: d.scheduleRequireUnmetered,
            scheduleSkipUnchanged = this[K.scheduleSkipUnchanged] ?: d.scheduleSkipUnchanged,
            restoreAllowDowngrade = this[K.restoreDowngrade] ?: d.restoreAllowDowngrade,
            restoreAsPlayStore = this[K.restorePlayStore] ?: d.restoreAsPlayStore,
            restorePermissions = this[K.restorePermissions] ?: d.restorePermissions,
        )
    }

    private fun <T> MutablePreferences.setOrRemove(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else this[key] = value
    }

    private fun MutablePreferences.write(s: AppSettings) {
        this[K.setupDone] = s.setupDone
        this[K.phoneTag] = s.phoneTag
        this[K.mode] = s.mode.name
        this[K.backupApk] = s.backupApk
        this[K.backupData] = s.backupData
        this[K.backupExtData] = s.backupExtData
        this[K.backupObb] = s.backupObb
        this[K.backupPermissions] = s.backupPermissions
        this[K.includeSystemApps] = s.includeSystemApps
        this[K.excludeCache] = s.excludeCache
        this[K.stopApp] = s.stopAppBeforeBackup
        this[K.compression] = s.compression
        this[K.compressionLevel] = s.compressionLevel
        this[K.encryption] = s.encryption
        setOrRemove(K.encryptionPassword, s.encryptionPasswordSealed)
        this[K.keepBackups] = s.keepBackups
        this[K.storageType] = s.storageType.name
        setOrRemove(K.localTreeUri, s.localTreeUri)
        this[K.webdavUrl] = s.webdavUrl
        this[K.webdavUser] = s.webdavUser
        setOrRemove(K.webdavPassword, s.webdavPasswordSealed)
        this[K.telestoreUrl] = s.telestoreUrl
        this[K.telestoreUser] = s.telestoreUser
        setOrRemove(K.telestoreToken, s.telestoreTokenSealed)
        this[K.scheduleEnabled] = s.scheduleEnabled
        this[K.scheduleInterval] = s.scheduleIntervalHours
        this[K.scheduleCharging] = s.scheduleRequireCharging
        this[K.scheduleUnmetered] = s.scheduleRequireUnmetered
        this[K.scheduleSkipUnchanged] = s.scheduleSkipUnchanged
        this[K.restoreDowngrade] = s.restoreAllowDowngrade
        this[K.restorePlayStore] = s.restoreAsPlayStore
        this[K.restorePermissions] = s.restorePermissions
    }
}
