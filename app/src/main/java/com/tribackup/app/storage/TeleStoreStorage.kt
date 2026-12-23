package com.tribackup.app.storage

import android.content.Context
import com.tribackup.app.backup.Operations
import com.tribackup.app.telestore.TeleStoreClient
import com.tribackup.app.telestore.TeleStoreException
import com.tribackup.app.telestore.TelegramAccount
import com.tribackup.app.telestore.TgState
import com.tribackup.app.telestore.TsDirectConfig
import com.tribackup.app.telestore.TsItem
import com.tribackup.app.telestore.TsPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Backups in TeleStore, sent straight to the person's own Telegram storage channel with their
 * Telegram account on this phone. TeleStore records each file, so they show in TeleStore's
 * Files under Home › TriBackup (the same layout as a local folder: TriBackup/apps/<package>/<time>/…).
 *
 * Writing: the archive is streamed into the cache in 1.95 GB pieces (Telegram's limit for one
 * file), then each piece is sent as one message and the server saves the file. Reading: small
 * files (meta.json) come through the server; archives come straight from Telegram.
 */
class TeleStoreStorage(
    private val context: Context,
    private val client: TeleStoreClient,
    private val telegram: TelegramAccount,
) : BackupStorage {

    override val displayName = "TeleStore: ${client.baseUrl.host} › Home › TriBackup"

    private var config: TsDirectConfig? = null
    private val listings = HashMap<String, List<TsItem>>()
    private val madeFolders = HashSet<String>()
    private val lock = Mutex()

    private fun full(path: String): String = (listOf("Home") + splitPath(path)).joinToString("/", prefix = "/")
    private fun parentOf(path: String) = full(splitPath(path).dropLast(1).joinToString("/"))
    private fun nameOf(path: String) = splitPath(path).last()

    private suspend fun list(folder: String): List<TsItem> = lock.withLock {
        listings[folder] ?: client.list(folder).also { listings[folder] = it }
    }

    private suspend fun forget(folder: String) = lock.withLock { listings.remove(folder) }

    /** Forgets [folder] and every folder above it: they may have just gained a new folder. */
    private suspend fun forgetAlong(folder: String) = lock.withLock {
        listings.keys.removeAll { folder == it || folder.startsWith("$it/") }
    }

    private suspend fun find(path: String): TsItem? {
        if (splitPath(path).isEmpty()) return null
        return list(parentOf(path)).lastOrNull { it.name == nameOf(path) }
    }

    /** Telegram on this phone, signed in and started with TeleStore's app ID. */
    private suspend fun ready(): TsDirectConfig {
        val c = config ?: client.directConfig().also { config = it }
        telegram.start(c)
        when (val s = telegram.settled()) {
            is TgState.Ready -> return c
            TgState.Unavailable -> throw IOException("Backups to Telegram need a 64-bit ARM phone.")
            is TgState.Unsupported -> throw IOException(s.what)
            else -> throw IOException("Sign in to Telegram in Settings › TeleStore account first.")
        }
    }

    override suspend fun listDirs(path: String): List<String> =
        list(full(path)).filter { it.isFolder }.map { it.name }

    override suspend fun exists(path: String): Boolean = find(path) != null

    override suspend fun writeFile(path: String, block: suspend (OutputStream) -> Unit) = withContext(Dispatchers.IO) {
        val cfg = ready()
        val folder = parentOf(path)
        val name = nameOf(path)
        val staging = File(context.cacheDir, "telestore-upload/${System.nanoTime()}").apply { mkdirs() }
        try {
            // 1. The stream, cut into pieces as Telegram takes them
            val pieces = Pieces(staging, cfg.partSize)
            try {
                pieces.use { block(it) }
            } catch (e: IOException) {
                if (staging.usableSpace < SPACE_MARGIN) throw IOException("Not enough free space on the phone to prepare $name for Telegram.", e)
                throw e
            }
            val size = pieces.total
            if (size == 0L) throw IOException("$name is empty; Telegram can't store empty files.")

            // 2. Where it goes, then each piece as one message, then TeleStore saves it
            if (folder !in madeFolders) {
                client.createFolderPath(folder)
                madeFolders += folder
                forgetAlong(folder)
            }
            val plan = client.prepare(folder, name, size)
            if (plan.parts.size != pieces.files.size || plan.parts.sortedBy { it.index }.zip(pieces.files).any { (p, f) -> p.length != f.length() }) {
                throw IOException("TeleStore cuts files differently than TriBackup expects. Update TriBackup.")
            }
            val messages = HashMap<Int, Long>()
            var before = 0L
            try {
                for ((part, piece) in plan.parts.sortedBy { it.index }.zip(pieces.files)) {
                    val named = File(piece.parentFile, part.fileName).also { piece.renameTo(it) }
                    val done = before
                    messages[part.index] = telegram.sendDocument(plan.chatId, named, part.caption) { sent ->
                        step("Sending $name to Telegram", done + sent, size)
                    }
                    named.delete()
                    before += part.length
                }
                step("Saving $name in TeleStore", size, size)
                save(path, plan, size, messages)
            } catch (e: Throwable) {
                withContext(NonCancellable) { withTimeoutOrNull(UNDO_MS) { undo(path, plan, messages.values) } }
                throw e
            }
            forget(folder)
            Unit
        } finally {
            staging.deleteRecursively()
        }
    }

    /** Has TeleStore save the sent file. Tries again when the server or the connection is the problem. */
    private suspend fun save(path: String, plan: TsPlan, size: Long, messages: Map<Int, Long>) {
        for (wait in SAVE_WAITS_MS + null) {
            try {
                client.complete(plan.path, plan.fileName, size, messages)
                return
            } catch (e: TeleStoreException) {
                val mayBeSaved = e.status == 0 || e.status == 409 || e.status >= 500
                if (!mayBeSaved) throw e
                // The answer may have been lost after the file was saved
                forget(parentOf(path))
                if (runCatching { find(path) }.getOrNull()?.size == size) return
                if (wait == null || e.status == 409) throw e
                delay(wait)
            }
        }
    }

    /**
     * Takes back what a failed upload left in the Telegram channel. Messages are deleted only once
     * TeleStore says it has no such file, so a saved file never loses its messages.
     */
    private suspend fun undo(path: String, plan: TsPlan, messages: Collection<Long>) {
        if (messages.isEmpty()) return
        runCatching {
            forget(parentOf(path))
            val saved = find(path)
            if (saved != null) client.delete(saved.id) else telegram.deleteMessages(plan.chatId, messages)
            forget(parentOf(path))
        }
    }

    override suspend fun <T> readFile(path: String, block: suspend (InputStream) -> T): T = withContext(Dispatchers.IO) {
        val item = find(path) ?: throw java.io.FileNotFoundException("$path isn't in TeleStore")
        val size = item.size ?: 0L
        if (size <= SMALL || telegram.state.value is TgState.Unavailable) return@withContext client.download(item, block)
        ready()
        val where = client.locate(item.id)
        TelegramPieces(where.parts.sortedBy { it.start }.map { Triple(it.chatId, it.messageId, it.size) }, item.name, size).use { block(it) }
    }

    override suspend fun deleteRecursive(path: String) {
        val item = find(path) ?: return
        client.delete(item.id)
        forget(parentOf(path))
        lock.withLock {
            val gone = full(path)
            listings.keys.removeAll { it == gone || it.startsWith("$gone/") }
            madeFolders.removeAll { it == gone || it.startsWith("$gone/") }
        }
    }

    override suspend fun test() {
        val chat = try {
            client.storageChat()
        } catch (e: TeleStoreException) {
            if (e.status == 401) throw IOException("TeleStore signed TriBackup out. Sign in again.") else throw e
        }
        if (chat == null) throw IOException("Your TeleStore storage channel isn't set up yet. Set it up in TeleStore first.")
        ready()
        telegram.ensureChat(chat)
        val probe = "TriBackup/.write-test"
        writeFile(probe) { it.write("ok".toByteArray()) }
        deleteRecursive(probe)
    }

    private fun step(what: String, done: Long, total: Long) {
        val pct = if (total > 0) (done * 100 / total).coerceIn(0, 100) else 0
        Operations.update { it.copy(step = "$what… $pct%") }
    }

    /** Writes a stream into files of at most [pieceSize] bytes each. */
    private class Pieces(private val dir: File, private val pieceSize: Long) : OutputStream() {
        val files = mutableListOf<File>()
        var total = 0L
            private set
        private var out: OutputStream? = null
        private var inPiece = 0L

        private fun current(): OutputStream {
            if (out == null || inPiece >= pieceSize) {
                out?.close()
                val f = File(dir, "piece${files.size + 1}")
                files += f
                out = f.outputStream().buffered(1 shl 20)
                inPiece = 0
            }
            return out!!
        }

        override fun write(b: Int) {
            current().write(b)
            inPiece++
            total++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                val o2 = current()
                val n = minOf(left.toLong(), pieceSize - inPiece).toInt()
                o2.write(b, o, n)
                inPiece += n
                total += n
                o += n
                left -= n
            }
        }

        override fun flush() {
            out?.flush()
        }

        override fun close() {
            out?.close()
            out = null
        }
    }

    /**
     * A file's messages read back one after another: each is fetched whole from Telegram, read,
     * then deleted from Telegram's cache, so at most one 1.95 GB piece is on the phone at a time.
     */
    private inner class TelegramPieces(
        private val parts: List<Triple<Long, Long, Long>>,
        private val name: String,
        private val size: Long,
    ) : InputStream() {
        private var index = 0
        private var current: InputStream? = null
        private var currentId: Int? = null
        private var before = 0L

        private fun next(): InputStream? {
            current?.let { return it }
            if (index >= parts.size) return null
            val (chat, message, length) = parts[index]
            val done = before
            val (id, file) = runBlocking { telegram.fetch(chat, message, length) { got -> step("Getting $name from Telegram", done + got, size) } }
            currentId = id
            current = FileInputStream(file).buffered(1 shl 20)
            return current
        }

        private fun finishPiece() {
            current?.close()
            current = null
            currentId?.let { id -> runBlocking { telegram.dropFile(id) } }
            currentId = null
            before += parts[index].third
            index++
        }

        override fun read(): Int {
            while (true) {
                val s = next() ?: return -1
                val b = s.read()
                if (b >= 0) return b
                finishPiece()
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (true) {
                val s = next() ?: return -1
                val n = s.read(b, off, len)
                if (n > 0) return n
                finishPiece()
            }
        }

        override fun close() {
            current?.close()
            current = null
            currentId?.let { id -> runBlocking { telegram.dropFile(id) } }
            currentId = null
        }
    }

    private companion object {
        /** Up to this size a file comes through the server (one request, no Telegram cache). */
        const val SMALL = 4L shl 20
        const val SPACE_MARGIN = 64L shl 20
        /** Waits between tries to save a sent file. */
        val SAVE_WAITS_MS = listOf(3_000L, 15_000L, 45_000L)
        const val UNDO_MS = 60_000L
    }
}
