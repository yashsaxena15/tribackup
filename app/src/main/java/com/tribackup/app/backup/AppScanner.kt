package com.tribackup.app.backup

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import androidx.core.content.pm.PackageInfoCompat

object AppScanner {

    @Suppress("DEPRECATION")
    fun scan(context: Context, includeSystem: Boolean): List<AppEntry> {
        val pm = context.packageManager
        return pm.getInstalledPackages(0)
            .mapNotNull { toEntry(pm, it) }
            .filter { includeSystem || !it.isSystem }
            .sortedBy { it.label.lowercase() }
    }

    @Suppress("DEPRECATION")
    fun get(context: Context, pkg: String): AppEntry? = try {
        toEntry(context.packageManager, context.packageManager.getPackageInfo(pkg, 0))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun toEntry(pm: PackageManager, pi: PackageInfo): AppEntry? {
        val ai = pi.applicationInfo ?: return null
        val apks = buildList {
            ai.sourceDir?.let { add(it) }
            ai.splitSourceDirs?.let { addAll(it) }
        }
        if (apks.isEmpty()) return null
        return AppEntry(
            packageName = pi.packageName,
            label = ai.loadLabel(pm).toString(),
            versionName = pi.versionName,
            versionCode = PackageInfoCompat.getLongVersionCode(pi),
            isSystem = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0,
            apkPaths = apks,
            uid = ai.uid,
            lastUpdateTime = pi.lastUpdateTime,
        )
    }

    /** Granted runtime ("dangerous") permissions, the only kind `pm grant` can restore. */
    @Suppress("DEPRECATION")
    fun grantedRuntimePermissions(context: Context, pkg: String): List<String> {
        val pm = context.packageManager
        val pi = try {
            pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
        } catch (_: PackageManager.NameNotFoundException) {
            return emptyList()
        }
        val names = pi.requestedPermissions ?: return emptyList()
        val flags = pi.requestedPermissionsFlags ?: return emptyList()
        return names.filterIndexed { i, _ ->
            flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
        }.filter { name ->
            runCatching {
                pm.getPermissionInfo(name, 0).protectionLevel and PermissionInfo.PROTECTION_MASK_BASE ==
                    PermissionInfo.PROTECTION_DANGEROUS
            }.getOrDefault(false)
        }
    }
}
