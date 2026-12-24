package com.tribackup.app.shell

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A command that ended with an error; [output] is what it printed about it. */
internal class ShellException(cmd: String, code: String, val output: String) : IOException("`$cmd` failed ($code): $output")

internal object ProcessUtil {

    /** Collects a stream on a background thread so the child process never blocks on a full pipe. */
    class Drain(stream: InputStream, private val limit: Int = 64 * 1024) {
        private val buf = StringBuilder()
        private val worker = thread(isDaemon = true, name = "drain") {
            try {
                stream.bufferedReader().use { r ->
                    val chunk = CharArray(8192)
                    while (true) {
                        val n = r.read(chunk)
                        if (n < 0) break
                        synchronized(buf) { if (buf.length < limit) buf.append(chunk, 0, n) }
                    }
                }
            } catch (_: IOException) {
            }
        }

        fun text(): String {
            worker.join(5_000)
            return synchronized(buf) { buf.toString() }
        }
    }

    fun run(argv: Array<String>, timeoutSec: Long = 0): ShellResult {
        val p = try {
            ProcessBuilder(*argv).start()
        } catch (e: IOException) {
            return ShellResult(127, "", e.message ?: "cannot start ${argv[0]}")
        }
        p.outputStream.close()
        val out = Drain(p.inputStream, 4 * 1024 * 1024)
        val err = Drain(p.errorStream)
        val code = if (timeoutSec > 0) {
            if (p.waitFor(timeoutSec, TimeUnit.SECONDS)) p.exitValue() else {
                p.destroy(); 124
            }
        } else p.waitFor()
        return ShellResult(code, out.text(), err.text())
    }
}

/** Counts bytes read; [onClose] receives the total and may throw to report failure. */
internal class CountingCloseInputStream(
    input: InputStream,
    private val onClose: (Long) -> Unit,
) : FilterInputStream(input) {
    private var total = 0L
    private var closed = false

    override fun read(): Int = super.read().also { if (it >= 0) total++ }
    override fun read(b: ByteArray, off: Int, len: Int): Int =
        super.read(b, off, len).also { if (it > 0) total += it }

    override fun close() {
        if (closed) return
        closed = true
        super.close()
        onClose(total)
    }
}

/** Forwards bulk writes (FilterOutputStream writes byte-by-byte) and runs [onClose] after closing. */
internal class CloseHookOutputStream(
    private val out: OutputStream,
    private val onClose: () -> Unit,
) : OutputStream() {
    private var closed = false
    override fun write(b: Int) = out.write(b)
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
    override fun flush() = out.flush()
    override fun close() {
        if (closed) return
        closed = true
        out.close()
        onClose()
    }
}
