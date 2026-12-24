package com.tribackup.app.backup

import com.tribackup.app.storage.BackupStorage
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

internal class MemoryStorage : BackupStorage {
    override val displayName = "Memory"
    val files = sortedMapOf<String, ByteArray>()
    override suspend fun listDirs(path: String) =
        files.keys.filter { it.startsWith("$path/") }.map { it.removePrefix("$path/") }.filter { '/' in it }.map { it.substringBefore('/') }.distinct()
    override suspend fun exists(path: String) = path in files
    override suspend fun writeFile(path: String, block: suspend (OutputStream) -> Unit) {
        files[path] = ByteArrayOutputStream().also { block(it) }.toByteArray()
    }
    override suspend fun <T> readFile(path: String, block: suspend (InputStream) -> T): T = block(files.getValue(path).inputStream())
    override suspend fun deleteRecursive(path: String) {
        files.keys.removeAll { it == path || it.startsWith("$path/") }
    }
    override suspend fun test() {}
}
