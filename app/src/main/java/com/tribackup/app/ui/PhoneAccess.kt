package com.tribackup.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import com.tribackup.app.backup.PhoneData
import com.tribackup.app.shell.PrivilegedShell
import com.tribackup.app.shell.q

/** The Android permissions that messages, call logs and wallpapers need. */
internal object PhoneAccess {
    /** Whether [kind] needs "All files access", which has a settings page instead of a question. */
    fun needsAllFiles(kind: PhoneData) = kind == PhoneData.WALLPAPER && Build.VERSION.SDK_INT >= 33

    fun permissions(kind: PhoneData): List<String> = when {
        kind == PhoneData.MESSAGES -> listOf(Manifest.permission.READ_SMS)
        kind == PhoneData.CALLS -> listOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG)
        kind == PhoneData.WALLPAPER && !needsAllFiles(kind) -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        else -> emptyList()
    }

    fun granted(ctx: Context, kind: PhoneData): Boolean =
        if (Build.VERSION.SDK_INT >= 33 && needsAllFiles(kind)) Environment.isExternalStorageManager()
        else permissions(kind).all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun grant(ctx: Context, sh: PrivilegedShell, kind: PhoneData) {
        val pkg = q(ctx.packageName)
        if (needsAllFiles(kind)) sh.exec("appops set --uid $pkg MANAGE_EXTERNAL_STORAGE allow")
        else permissions(kind).forEach { sh.exec("pm grant $pkg $it") }
    }
}
