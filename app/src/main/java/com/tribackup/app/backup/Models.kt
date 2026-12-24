package com.tribackup.app.backup

import com.tribackup.app.settings.StorageType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class PartType(val label: String) {
    DATA("App data"),
    DE_DATA("Device-protected data"),
    EXTERNAL_DATA("External data"),
    OBB("Expansion files (OBB)"),
}

@Serializable
data class BackupPart(val type: PartType, val file: String, val size: Long)

/** Written last as meta.json; a backup folder without it is incomplete. */
@Serializable
data class BackupMeta(
    val formatVersion: Int = 1,
    val packageName: String,
    val label: String,
    val versionName: String? = null,
    val versionCode: Long,
    val timestamp: Long,
    val mode: String,
    val apks: List<String> = emptyList(),
    val parts: List<BackupPart> = emptyList(),
    val permissions: List<String> = emptyList(),
    /** Package that installed the app, e.g. com.android.vending. Null if unknown or an older backup. */
    val installer: String? = null,
    val compression: String = "none",
    val encrypted: Boolean = false,
    val sizeBytes: Long = 0,
)

data class BackupRef(val id: String, val meta: BackupMeta, val place: StorageType)

data class AppEntry(
    val packageName: String,
    val label: String,
    val versionName: String?,
    val versionCode: Long,
    val isSystem: Boolean,
    val apkPaths: List<String>,
    val uid: Int,
    val lastUpdateTime: Long,
)

/** Folder layout inside the chosen storage location. */
object Layout {
    const val ROOT = "TriBackup"
    const val APPS = "$ROOT/apps"
    fun appDir(pkg: String) = "$APPS/$pkg"
    fun backupDir(pkg: String, id: String) = "${appDir(pkg)}/$id"
}

val BackupJson = Json {
    ignoreUnknownKeys = true
    prettyPrint = true
    encodeDefaults = true
}
