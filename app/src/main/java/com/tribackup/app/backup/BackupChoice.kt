package com.tribackup.app.backup

import com.tribackup.app.settings.AppSettings
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.PrivilegedShell
import com.tribackup.app.shell.q
import java.io.File

/** What to do when the installed version of an app already has a backup. */
enum class ExistingBackup { KEEP_BOTH, REPLACE, SKIP }

/** The parts picked in the backup sheet. They override the defaults in Settings for one run. */
data class BackupChoice(
    val apk: Boolean,
    val data: Boolean,
    val externalData: Boolean,
    val obb: Boolean,
    val permissions: Boolean,
    val existing: ExistingBackup,
) {
    val hasContent get() = apk || data || externalData || obb

    fun applyTo(s: AppSettings) = s.copy(
        backupApk = apk,
        backupData = data,
        backupExtData = externalData,
        backupObb = obb,
        backupPermissions = permissions,
    )
}

/** Size of each part in bytes; null when the app has none or this mode can't read it. */
data class PartSizes(val apk: Long, val data: Long?, val externalData: Long?, val obb: Long?)

internal val currentUserId: Int get() = android.os.Process.myUid() / 100_000

internal fun partDir(type: PartType, pkg: String): String = when (type) {
    PartType.DATA -> "/data/user/$currentUserId/$pkg"
    PartType.DE_DATA -> "/data/user_de/$currentUserId/$pkg"
    PartType.EXTERNAL_DATA -> "/storage/emulated/$currentUserId/Android/data/$pkg"
    PartType.OBB -> "/storage/emulated/$currentUserId/Android/obb/$pkg"
}

/** Measures the parts of [app]. Blocks; call from Dispatchers.IO. */
fun measureParts(app: AppEntry, shell: PrivilegedShell?): PartSizes {
    fun size(type: PartType): Long? {
        val dir = q(partDir(type, app.packageName))
        // An empty folder counts as nothing to back up, the same as in BackupEngine.
        val r = shell?.exec("[ -n \"$(ls -A $dir 2>/dev/null)\" ] && du -sk $dir") ?: return null
        return r.out.trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull()?.times(1024)
    }
    return PartSizes(
        apk = app.apkPaths.sumOf { File(it).length() },
        data = if (shell?.mode == PrivilegeMode.ROOT) size(PartType.DATA) else null,
        externalData = size(PartType.EXTERNAL_DATA),
        obb = size(PartType.OBB),
    )
}
