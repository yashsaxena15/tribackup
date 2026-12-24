package com.tribackup.app.backup

import com.tribackup.app.settings.StorageType
import com.tribackup.app.storage.BackupStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The newest backup made on this phone (or without a tag), and the newest from another phone if that one is newer. */
data class Newest(val mine: BackupMeta?, val other: BackupMeta?)

/** What the app list shows about a package's existing backups, by the place they are in. */
data class BackupStatus(val places: Map<StorageType, BackupMeta>, val others: Map<StorageType, BackupMeta> = emptyMap()) {
    /** The newest one from this phone. */
    val mine: BackupMeta? = places.values.maxByOrNull { it.timestamp }
    val latest: BackupMeta = (places.values + others.values).maxBy { it.timestamp }
    val allPlaces: Set<StorageType> get() = places.keys + others.keys
}

/** Reads the backups in a storage location. Needs no privileged shell. */
class BackupCatalog(private val storage: BackupStorage, private val place: StorageType) {

    suspend fun packages(): List<String> = storage.listDirs(Layout.APPS).sorted()

    suspend fun list(pkg: String): List<BackupRef> = withContext(Dispatchers.IO) {
        ids(pkg).mapNotNull { read(pkg, it) }
    }

    /** Reads no further than this phone's newest backup, so it stays quick for the whole app list. */
    suspend fun newest(pkg: String, tag: String): Newest = withContext(Dispatchers.IO) {
        var other: BackupMeta? = null
        for (id in ids(pkg)) {
            val meta = read(pkg, id)?.meta ?: continue
            if (meta.mayBeFrom(tag)) return@withContext Newest(meta, other)
            if (other == null) other = meta
        }
        Newest(null, other)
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
