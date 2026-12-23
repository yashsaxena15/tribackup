package com.tribackup.app.storage

import android.content.Context
import android.net.Uri
import com.tribackup.app.App
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.settings.SecretStore
import com.tribackup.app.settings.StorageType
import com.tribackup.app.telestore.TeleStoreClient
import java.io.InputStream
import java.io.OutputStream

/**
 * A place backups live. Paths are '/'-separated and relative to the storage root.
 * Parent folders are created automatically on write.
 */
interface BackupStorage {
    val displayName: String

    suspend fun listDirs(path: String): List<String>

    suspend fun exists(path: String): Boolean

    /** [block] writes the file contents. The storage closes the stream afterwards. */
    suspend fun writeFile(path: String, block: suspend (OutputStream) -> Unit)

    suspend fun <T> readFile(path: String, block: suspend (InputStream) -> T): T

    suspend fun deleteRecursive(path: String)

    /** Checks that the location is reachable and writable. */
    suspend fun test()
}

object StorageFactory {
    fun create(context: Context, s: AppSettings): BackupStorage? = when (s.storageType) {
        StorageType.LOCAL -> s.localTreeUri?.let { LocalSafStorage(context, Uri.parse(it)) }
        StorageType.WEBDAV -> if (s.webdavUrl.isBlank()) null else WebDavStorage(
            context,
            s.webdavUrl,
            s.webdavUser,
            s.webdavPasswordSealed?.let(SecretStore::open).orEmpty(),
        )
        StorageType.TELESTORE -> {
            val token = s.telestoreTokenSealed?.let(SecretStore::open)
            if (s.telestoreUrl.isBlank() || token == null) null
            else TeleStoreStorage(context, TeleStoreClient(s.telestoreUrl, token), App.telegram(context))
        }
    }
}

internal fun splitPath(path: String) = path.split('/').filter { it.isNotEmpty() }
