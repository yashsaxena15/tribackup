package com.tribackup.app.shell

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Runs commands through `su -c`. Works with Magisk, KernelSU and APatch. */
class RootShell : PrivilegedShell {
    override val mode = PrivilegeMode.ROOT

    override fun exec(cmd: String): ShellResult = ProcessUtil.run(arrayOf("su", "-c", cmd))

    override fun openRead(cmd: String): InputStream {
        val p = ProcessBuilder("su", "-c", cmd).start()
        p.outputStream.close()
        val err = ProcessUtil.Drain(p.errorStream)
        return CountingCloseInputStream(p.inputStream) { total ->
            val code = p.waitFor()
            if (code != 0 && total == 0L) throw IOException("`$cmd` failed ($code): ${err.text().trim()}")
        }
    }

    override fun openWrite(cmd: String): OutputStream {
        val p = ProcessBuilder("su", "-c", cmd).start()
        val out = ProcessUtil.Drain(p.inputStream)
        val err = ProcessUtil.Drain(p.errorStream)
        return CloseHookOutputStream(p.outputStream) {
            val code = p.waitFor()
            if (code != 0) throw IOException("`$cmd` failed ($code): ${err.text().ifBlank { out.text() }.trim()}")
        }
    }
}

object RootManager {
    @Volatile
    private var granted: Boolean? = null

    /** Runs `su -c id`. The first call may show the root manager's grant prompt. */
    fun check(force: Boolean = false): Boolean {
        if (!force) granted?.let { if (it) return true }
        val r = ProcessUtil.run(arrayOf("su", "-c", "id"), timeoutSec = 30)
        return (r.ok && r.out.contains("uid=0")).also { granted = it }
    }
}
