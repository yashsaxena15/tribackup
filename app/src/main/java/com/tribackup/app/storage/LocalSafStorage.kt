package com.tribackup.app.storage

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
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

    private class Child(val name: String, val uri: Uri, val isDir: Boolean)

    /** Lists a folder with one query. DocumentFile.findFile asks for every file's name separately. */
    private fun children(dir: DocumentFile): List<Child> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(dir.uri, DocumentsContract.getDocumentId(dir.uri))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val cursor = context.contentResolver.query(query, columns, null, null, null)
            ?: throw IOException("Cannot list ${dir.uri.lastPathSegment}")
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(dir.uri, c.getString(0))
                    add(Child(c.getString(1) ?: continue, uri, c.getString(2) == Document.MIME_TYPE_DIR))
                }
            }
        }
    }

    private fun child(dir: DocumentFile, name: String): DocumentFile? =
        children(dir).firstOrNull { it.name == name }?.let { DocumentFile.fromTreeUri(context, it.uri) }

    private fun find(path: String): DocumentFile? {
        var cur = root
        for (seg in splitPath(path)) cur = child(cur, seg) ?: return null
        return cur
    }

    private fun mkdirs(segments: List<String>): DocumentFile {
        var cur = root
        for (seg in segments) {
            val existing = child(cur, seg)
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
        children(dir).filter { it.isDir }.map { it.name }
    }

    override suspend fun exists(path: String): Boolean = withContext(Dispatchers.IO) { find(path) != null }

    override suspend fun writeFile(path: String, block: suspend (java.io.OutputStream) -> Unit) =
        withContext(Dispatchers.IO) {
            val segs = splitPath(path)
            val parent = mkdirs(segs.dropLast(1))
            val name = segs.last()
            child(parent, name)?.delete()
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
