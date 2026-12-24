package com.tribackup.app.backup

import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.StorageType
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
    /** Where this backup goes. */
    val place: StorageType,
) {
    val hasContent get() = apk || data || externalData || obb

    fun applyTo(s: AppSettings) = s.copy(
        backupApk = apk,
        backupData = data,
        backupExtData = externalData,
        backupObb = obb,
        backupPermissions = permissions,
        storageType = place,
    )
}

/** Size of each part in bytes, without skipped caches; null if there is nothing this mode can back up. */
data class PartSizes(val apk: Long, val data: Long?, val externalData: Long?, val obb: Long?)

internal val currentUserId: Int get() = android.os.Process.myUid() / 100_000

internal fun partDir(type: PartType, pkg: String): String = when (type) {
    PartType.DATA -> "/data/user/$currentUserId/$pkg"
    PartType.DE_DATA -> "/data/user_de/$currentUserId/$pkg"
    PartType.EXTERNAL_DATA -> "/storage/emulated/$currentUserId/Android/data/$pkg"
    PartType.OBB -> "/storage/emulated/$currentUserId/Android/obb/$pkg"
}

/** Top-level entries of a part's folder that are never backed up. */
internal fun skippedEntries(type: PartType, excludeCache: Boolean): Set<String> {
    val cache = if (excludeCache) setOf("cache", "code_cache") else emptySet()
    // lib is a symlink to the installed native libraries; never back it up or overwrite it.
    return if (type == PartType.DATA || type == PartType.DE_DATA) cache + "lib" else cache
}

/** Top-level entries of [dir] minus [skip], or null if the folder doesn't exist. */
internal fun listEntries(sh: PrivilegedShell, dir: String, skip: Set<String>): List<String>? {
    val r = sh.exec("ls -A ${q(dir)}")
    if (!r.ok) return null
    return r.out.lines().map { it.trim() }.filter { it.isNotEmpty() && it !in skip }
}

/** Whether all that tar complains about is that it couldn't set the time of something it unpacked. */
internal fun onlyTimesFailed(tarOutput: String): Boolean {
    val lines = tarOutput.lines().map { it.trim() }.filter { it.isNotEmpty() && it != "tar: had errors" }
    return lines.isNotEmpty() && lines.all { it.startsWith("tar: settime ") }
}

/** Measures the parts of [app]. Blocks; call from Dispatchers.IO. */
fun measureParts(app: AppEntry, shell: PrivilegedShell?, excludeCache: Boolean): PartSizes {
    fun size(type: PartType): Long? {
        if (shell == null) return null
        val dir = partDir(type, app.packageName)
        val entries = listEntries(shell, dir, skippedEntries(type, excludeCache))
        if (entries.isNullOrEmpty()) return null
        val r = shell.exec("cd ${q(dir)} && du -sk -- " + entries.joinToString(" ") { q(it) })
        return r.out.lines().sumOf { it.trim().substringBefore('\t').substringBefore(' ').toLongOrNull() ?: 0 } * 1024
    }
    return PartSizes(
        apk = app.apkPaths.sumOf { File(it).length() },
        data = if (shell?.mode == PrivilegeMode.ROOT) size(PartType.DATA) else null,
        externalData = size(PartType.EXTERNAL_DATA),
        obb = size(PartType.OBB),
    )
}
