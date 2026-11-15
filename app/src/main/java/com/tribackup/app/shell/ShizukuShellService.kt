package com.tribackup.app.shell

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Shizuku starts this class in a separate process running as the shell user (uid 2000),
 * or as root when Shizuku itself was started with root. Do not use app singletons here.
 */
@Keep
class ShizukuShellService() : IShellService.Stub() {

    @Keep
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    private class Running(val process: Process, val err: ProcessUtil.Drain)

    private val running = ConcurrentHashMap<Int, Running>()

    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(cmd: String?): Array<String> {
        val r = ProcessUtil.run(arrayOf("sh", "-c", cmd ?: ""))
        return arrayOf(r.code.toString(), r.out, r.err)
    }

    override fun execRead(cmd: String?, token: Int): ParcelFileDescriptor {
        val p = ProcessBuilder("sh", "-c", cmd ?: "").start()
        p.outputStream.close()
        running[token] = Running(p, ProcessUtil.Drain(p.errorStream))
        val pipe = ParcelFileDescriptor.createPipe()
        thread(isDaemon = true, name = "shizuku-read-$token") {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    p.inputStream.use { it.copyTo(out, 256 * 1024) }
                }
            } catch (_: IOException) {
                // Reader closed early; the process gets SIGPIPE.
            }
        }
        return pipe[0]
    }

    override fun execWrite(cmd: String?, token: Int): ParcelFileDescriptor {
        val p = ProcessBuilder("sh", "-c", cmd ?: "").redirectErrorStream(true).start()
        running[token] = Running(p, ProcessUtil.Drain(p.inputStream))
        val pipe = ParcelFileDescriptor.createPipe()
        thread(isDaemon = true, name = "shizuku-write-$token") {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use { input ->
                    p.outputStream.use { input.copyTo(it, 256 * 1024) }
                }
            } catch (_: IOException) {
            }
        }
        return pipe[1]
    }

    override fun waitFor(token: Int): Array<String> {
        val r = running.remove(token) ?: return arrayOf("-1", "unknown stream $token")
        val code = r.process.waitFor()
        return arrayOf(code.toString(), r.err.text())
    }
}
