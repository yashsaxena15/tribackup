package com.tribackup.app.shell

import java.io.InputStream
import java.io.OutputStream

/** The three operating modes. Each one unlocks a different set of backup features. */
enum class PrivilegeMode(val label: String) {
    NORMAL("Normal"),
    ADB("ADB (Shizuku)"),
    ROOT("Root");

    val capabilities: Set<Capability>
        get() = when (this) {
            NORMAL -> setOf(Capability.APK)
            ADB -> setOf(
                Capability.APK, Capability.SILENT_INSTALL, Capability.EXTERNAL_DATA,
                Capability.OBB, Capability.PERMISSIONS,
            )
            ROOT -> Capability.entries.toSet()
        }

    fun can(c: Capability) = c in capabilities
}

enum class Capability(val label: String) {
    APK("Back up and restore APKs"),
    SILENT_INSTALL("Install without a confirmation per app"),
    APP_DATA("App data (/data/data)"),
    EXTERNAL_DATA("External data (Android/data)"),
    OBB("Expansion files (Android/obb)"),
    PERMISSIONS("Restore runtime permissions"),
}

data class ShellResult(val code: Int, val out: String, val err: String) {
    val ok get() = code == 0
    override fun toString() = "exit=$code ${err.ifBlank { out }.trim()}"
}

/**
 * A command runner with elevated privileges (shell uid via Shizuku, or uid 0 via su).
 * Normal mode has no shell; callers fall back to regular Android APIs.
 * All calls block; use them from Dispatchers.IO.
 */
interface PrivilegedShell {
    val mode: PrivilegeMode

    fun exec(cmd: String): ShellResult

    /** stdout of [cmd] as a stream. close() waits for the process and throws if it failed. */
    fun openRead(cmd: String): InputStream

    /** stdin of [cmd] as a stream. close() waits for the process and throws if it failed. */
    fun openWrite(cmd: String): OutputStream
}

/** Single-quote a value for safe use in a shell command line. */
fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"
