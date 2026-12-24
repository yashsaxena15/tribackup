package com.tribackup.app.backup

import com.tribackup.app.settings.StorageType
import com.tribackup.app.storage.BackupStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the app list shows about a package's existing backups: the newest one in each place that has any. */
data class BackupStatus(val places: Map<StorageType, BackupMeta>) {
    val latest: BackupMeta = places.values.maxBy { it.timestamp }
}

/** Reads the backups in a storage location. Needs no privileged shell. */
class BackupCatalog(private val storage: BackupStorage, private val place: StorageType) {

    suspend fun packages(): List<String> = storage.listDirs(Layout.APPS).sorted()

    suspend fun list(pkg: String): List<BackupRef> = withContext(Dispatchers.IO) {
        ids(pkg).mapNotNull { read(pkg, it) }
    }

    /** Reads only the newest usable backup, so it stays quick for the whole app list. */
    suspend fun latest(pkg: String): BackupMeta? = withContext(Dispatchers.IO) {
        ids(pkg).firstNotNullOfOrNull { read(pkg, it) }?.meta
    }

    suspend fun delete(ref: BackupRef) = storage.deleteRecursive(Layout.backupDir(ref.meta.packageName, ref.id))

    private suspend fun ids(pkg: String) = storage.listDirs(Layout.appDir(pkg)).sortedDescending()

    /** Null when meta.json is missing or unreadable, i.e. the backup never finished. */
    private suspend fun read(pkg: String, id: String): BackupRef? = runCatching {
        val meta = storage.readFile("${Layout.backupDir(pkg, id)}/meta.json") {
            BackupJson.decodeFromString(BackupMeta.serializer(), it.readBytes().decodeToString())
        }
        BackupRef(id, meta, place)
    }.getOrNull()
}
