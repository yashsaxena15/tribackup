package com.tribackup.app.shell

import android.os.ParcelFileDescriptor
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Runs commands straight from the Shizuku server, without a user service.
 *
 * Shizuku 13.6.0 cannot start user services on Android 17 and on many MediaTek devices: its
 * starter crashes in LoadedApk.makeApplication() before loading our class, and the client is
 * never told (RikkaApps/Shizuku#2800, #1198). newProcess is deprecated and may be removed in
 * Shizuku API 14, so [ShizukuManager] still falls back to the user service.
 */
class DirectShizukuShell : PrivilegedShell {
    override val mode = PrivilegeMode.ADB

    private fun start(cmd: String): IRemoteProcess {
        val binder = Shizuku.getBinder() ?: throw IOException("Shizuku is not running")
        return IShizukuService.Stub.asInterface(binder).newProcess(arrayOf("sh", "-c", cmd), null, null)
            ?: throw IOException("Shizuku did not start a process")
    }

    // The server hands out pipes; its own threads copy between them and the process.
    private fun stdout(p: IRemoteProcess) = ParcelFileDescriptor.AutoCloseInputStream(p.inputStream)
    private fun stderr(p: IRemoteProcess) = ParcelFileDescriptor.AutoCloseInputStream(p.errorStream)
    private fun stdin(p: IRemoteProcess) = ParcelFileDescriptor.AutoCloseOutputStream(p.outputStream)

    override fun exec(cmd: String): ShellResult {
        val p = start(cmd)
        stdin(p).close()
        val out = ProcessUtil.Drain(stdout(p), 4 * 1024 * 1024)
        val err = ProcessUtil.Drain(stderr(p))
        val code = p.waitFor()
        return ShellResult(code, out.text(), err.text())
    }

    override fun openRead(cmd: String): InputStream {
        val p = start(cmd)
        stdin(p).close()
        val err = ProcessUtil.Drain(stderr(p))
        return CountingCloseInputStream(stdout(p)) { total ->
            val code = p.waitFor()
            if (code != 0 && total == 0L) throw IOException("`$cmd` failed ($code): ${err.text().trim()}")
        }
    }

    override fun openWrite(cmd: String): OutputStream {
        val p = start(cmd)
        val out = ProcessUtil.Drain(stdout(p))
        val err = ProcessUtil.Drain(stderr(p))
        return CloseHookOutputStream(stdin(p)) {
            val code = p.waitFor()
            if (code != 0) throw IOException("`$cmd` failed ($code): ${err.text().ifBlank { out.text() }.trim()}")
        }
    }
}
