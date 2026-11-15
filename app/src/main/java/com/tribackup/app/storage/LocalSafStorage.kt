package com.tribackup.app.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/** Any folder the user picks through the system picker: internal storage, SD card, USB drive. */
class LocalSafStorage(private val context: Context, treeUri: Uri) : BackupStorage {
    private val root: DocumentFile = DocumentFile.fromTreeUri(context, treeUri)
        ?: throw IOException("Cannot open the chosen folder")

    override val displayName: String = "Local: ${root.name ?: treeUri.lastPathSegment}"

    private fun find(path: String): DocumentFile? {
        var cur = root
        for (seg in splitPath(path)) cur = cur.findFile(seg) ?: return null
        return cur
    }

    private fun mkdirs(segments: List<String>): DocumentFile {
        var cur = root
        for (seg in segments) {
            val existing = cur.findFile(seg)
            cur = when {
                existing == null -> cur.createDirectory(seg) ?: throw IOException("Cannot create folder $seg")
                existing.isDirectory -> existing
                else -> throw IOException("$seg exists and is not a folder")
            }
        }
        return cur
    }

    override suspend fun listDirs(path: String): List<String> = withContext(Dispatchers.IO) {
        val dir = find(path) ?: return@withContext emptyList()
        dir.listFiles().filter { it.isDirectory }.mapNotNull { it.name }
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) { find(path) != null }

    override suspend fun writeFile(path: String, block: suspend (java.io.OutputStream) -> Unit) =
        withContext(Dispatchers.IO) {
            val segs = splitPath(path)
            val parent = mkdirs(segs.dropLast(1))
            val name = segs.last()
            parent.findFile(name)?.delete()
            val file = parent.createFile("application/octet-stream", name)
                ?: throw IOException("Cannot create $path")
            val out = context.contentResolver.openOutputStream(file.uri, "w")
                ?: throw IOException("Cannot write $path")
            try {
                out.use { block(it) }
            } catch (e: Throwable) {
                file.delete()
                throw e
            }
        }

    override suspend fun <T> readFile(path: String, block: suspend (InputStream) -> T): T =
        withContext(Dispatchers.IO) {
            val file = find(path) ?: throw FileNotFoundException(path)
            val input = context.contentResolver.openInputStream(file.uri) ?: throw FileNotFoundException(path)
            input.use { block(it) }
        }

    override suspend fun deleteRecursive(path: String) {
        withContext(Dispatchers.IO) { find(path)?.delete() }
    }

    override suspend fun test() {
        withContext(Dispatchers.IO) {
            if (!root.canWrite()) throw IOException("No write access to the folder. Choose it again.")
        }
    }
}
