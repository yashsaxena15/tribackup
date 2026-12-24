package com.tribackup.app.backup

import android.app.Application
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.StorageType
import com.tribackup.app.storage.BackupStorage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Phones that share a place must not touch each other's backups. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneTagTest {
    private class MemoryStorage : BackupStorage {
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

    private val pkg = "org.example.app"
    private val storage = MemoryStorage()
    private val settings = AppSettings(phoneTag = "Poco", keepBackups = 2)
    private val catalog = BackupCatalog(storage, StorageType.TELESTORE)
    private val engine = BackupEngine(RuntimeEnvironment.getApplication(), storage, null, settings, null, null)

    private fun add(id: String, tag: String?) {
        val meta = BackupMeta(packageName = pkg, label = "App", versionCode = 1, timestamp = id.toLong(), mode = "ROOT", tag = tag)
        storage.files["${Layout.backupDir(pkg, id)}/meta.json"] = BackupJson.encodeToString(BackupMeta.serializer(), meta).toByteArray()
    }

    private fun ids() = runBlocking { storage.listDirs(Layout.appDir(pkg)) }

    @Test fun `clearing out old backups leaves other phones and untagged ones alone`() {
        add("1", null); add("2", "Redmi"); add("3", "Poco"); add("4", "Redmi"); add("5", "Poco"); add("6", "Poco"); add("7", "Redmi")
        runBlocking { engine.prune(pkg) }
        assertEquals(listOf("1", "2", "4", "5", "6", "7"), ids())
    }

    @Test fun `another phone's backup doesn't count as this phone's`() {
        add("1", "Poco"); add("2", "Redmi")
        val newest = runBlocking { catalog.newest(pkg, "Poco") }
        assertEquals("Poco", newest.mine?.tag)
        assertEquals("Redmi", newest.other?.tag)
        assertEquals(listOf("1"), runBlocking { engine.listBackups(pkg) }.map { it.id })
    }

    @Test fun `backups from before tags still count`() {
        add("1", null)
        assertEquals(1L, runBlocking { catalog.newest(pkg, "Poco") }.mine?.timestamp)
        assertEquals(1, runBlocking { engine.listBackups(pkg) }.size)
    }
}
