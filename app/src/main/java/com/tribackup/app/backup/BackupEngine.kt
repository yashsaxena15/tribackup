package com.tribackup.app.backup

import android.content.Context
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.PrivilegedShell
import com.tribackup.app.shell.q
import com.tribackup.app.storage.BackupStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RestoreOptions(
    val apk: Boolean = true,
    val data: Boolean = true,
    val externalData: Boolean = true,
    val obb: Boolean = true,
    val permissions: Boolean = true,
)

/**
 * Backs up and restores single apps. Each part is streamed:
 *   shell `tar -c` -> zstd -> (encryption) -> storage
 * and back the other way for restore, so large data never sits in memory.
 */
class BackupEngine(
    private val context: Context,
    private val storage: BackupStorage,
    private val shell: PrivilegedShell?,
    private val settings: AppSettings,
    private val crypto: BackupCrypto.Session?,
    private val password: CharArray?,
) {
    val mode: PrivilegeMode = shell?.mode ?: PrivilegeMode.NORMAL

    private val userId = android.os.Process.myUid() / 100_000

    private data class PartSpec(val type: PartType, val dir: String, val skip: Set<String>)

    private fun dirFor(type: PartType, pkg: String) = when (type) {
        PartType.DATA -> "/data/user/$userId/$pkg"
        PartType.DE_DATA -> "/data/user_de/$userId/$pkg"
        PartType.EXTERNAL_DATA -> "/storage/emulated/$userId/Android/data/$pkg"
        PartType.OBB -> "/storage/emulated/$userId/Android/obb/$pkg"
    }

    /** The data parts this mode and these settings will back up (APKs not included). */
    fun plannedParts(pkg: String): List<PartType> = buildList {
        if (settings.backupData && mode.can(Capability.APP_DATA)) {
            add(PartType.DATA); add(PartType.DE_DATA)
        }
        if (settings.backupExtData && mode.can(Capability.EXTERNAL_DATA)) add(PartType.EXTERNAL_DATA)
        if (settings.backupObb && mode.can(Capability.OBB)) add(PartType.OBB)
    }

    private fun specFor(type: PartType, pkg: String): PartSpec {
        val cache = if (settings.excludeCache) setOf("cache", "code_cache") else emptySet()
        // lib is a symlink to the installed native libraries; never back it up or overwrite it.
        val skip = if (type == PartType.DATA || type == PartType.DE_DATA) cache + "lib" else cache
        return PartSpec(type, dirFor(type, pkg), skip)
    }

    /** Top-level entries of [dir] minus [skip], or null if the folder doesn't exist. */
    private fun listEntries(sh: PrivilegedShell, dir: String, skip: Set<String>): List<String>? {
        val r = sh.exec("ls -A ${q(dir)}")
        if (!r.ok) return null
        return r.out.lines().map { it.trim() }.filter { it.isNotEmpty() && it !in skip }
    }

    private fun archiveName(type: PartType): String {
        val base = when (type) {
            PartType.DATA -> "data"
            PartType.DE_DATA -> "data_de"
            PartType.EXTERNAL_DATA -> "ext_data"
            PartType.OBB -> "obb"
        }
        return base + ".tar" + (if (settings.compression) ".zst" else "") + (if (crypto != null) ".enc" else "")
    }

    private fun openApk(path: String): InputStream = try {
        File(path).inputStream()
    } catch (e: IOException) {
        shell?.openRead("cat ${q(path)}") ?: throw e
    }

    suspend fun backup(app: AppEntry, onStep: (String) -> Unit = {}): BackupMeta = withContext(Dispatchers.IO) {
        val pkg = app.packageName
        val id = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = Layout.backupDir(pkg, id)
        var total = 0L

        val apkNames = mutableListOf<String>()
        if (settings.backupApk) {
            for (path in app.apkPaths) {
                val name = File(path).name
                onStep("Copying $name")
                storage.writeFile("$dir/$name") { out -> openApk(path).use { total += it.copyTo(out, BUF) } }
                apkNames += name
            }
        }

        val parts = mutableListOf<BackupPart>()
        val planned = plannedParts(pkg)
        if (planned.isNotEmpty()) {
            val sh = shell ?: throw IllegalStateException("No privileged shell")
            if (settings.stopAppBeforeBackup && pkg != context.packageName) sh.exec("am force-stop ${q(pkg)}")
            for (type in planned) {
                val spec = specFor(type, pkg)
                val entries = listEntries(sh, spec.dir, spec.skip)
                if (entries.isNullOrEmpty()) continue
                onStep("Archiving ${type.label.lowercase()}")
                val file = archiveName(type)
                val cmd = "tar -cf - -C ${q(spec.dir)} " + entries.joinToString(" ") { q(it) }
                var written = 0L
                storage.writeFile("$dir/$file") { raw ->
                    val counter = CountingOutputStream(raw)
                    var out: OutputStream = counter
                    crypto?.let { out = it.encrypt(out) }
                    if (settings.compression) out = ZstdOutputStream(out, settings.compressionLevel)
                    out.use { o -> sh.openRead(cmd).use { it.copyTo(o, BUF) } }
                    written = counter.count
                }
                parts += BackupPart(type, file, written)
                total += written
            }
        }

        if (apkNames.isEmpty() && parts.isEmpty()) throw IOException("Nothing to back up with the current mode and settings")

        val meta = BackupMeta(
            packageName = pkg,
            label = app.label,
            versionName = app.versionName,
            versionCode = app.versionCode,
            timestamp = System.currentTimeMillis(),
            mode = mode.name,
            apks = apkNames,
            parts = parts,
            permissions = if (settings.backupPermissions) AppScanner.grantedRuntimePermissions(context, pkg) else emptyList(),
            compression = if (settings.compression) "zstd" else "none",
            encrypted = crypto != null,
            sizeBytes = total,
        )
        storage.writeFile("$dir/meta.json") { it.write(BackupJson.encodeToString(BackupMeta.serializer(), meta).toByteArray()) }
        prune(pkg)
        meta
    }

    /** Deletes the oldest backups beyond the "keep" setting. */
    suspend fun prune(pkg: String) {
        val ids = storage.listDirs(Layout.appDir(pkg)).sortedDescending()
        ids.drop(settings.keepBackups.coerceAtLeast(1)).forEach {
            storage.deleteRecursive(Layout.backupDir(pkg, it))
        }
    }

    suspend fun listBackups(pkg: String): List<BackupRef> = withContext(Dispatchers.IO) {
        storage.listDirs(Layout.appDir(pkg)).sortedDescending().mapNotNull { id ->
            runCatching {
                val meta = storage.readFile("${Layout.backupDir(pkg, id)}/meta.json") {
                    BackupJson.decodeFromString(BackupMeta.serializer(), it.readBytes().decodeToString())
                }
                BackupRef(id, meta)
            }.getOrNull()
        }
    }

    suspend fun listBackedUpPackages(): List<String> = storage.listDirs(Layout.APPS).sorted()

    suspend fun delete(ref: BackupRef) = storage.deleteRecursive(Layout.backupDir(ref.meta.packageName, ref.id))

    suspend fun restore(ref: BackupRef, opts: RestoreOptions, onStep: (String) -> Unit = {}) = withContext(Dispatchers.IO) {
        val meta = ref.meta
        val pkg = meta.packageName
        val dir = Layout.backupDir(pkg, ref.id)

        if (opts.apk && meta.apks.isNotEmpty()) {
            val tmp = File(context.cacheDir, "restore/$pkg").apply { deleteRecursively(); mkdirs() }
            try {
                val files = meta.apks.map { name ->
                    onStep("Downloading $name")
                    File(tmp, name).also { f ->
                        storage.readFile("$dir/$name") { input -> f.outputStream().use { input.copyTo(it, BUF) } }
                    }
                }
                onStep("Installing")
                val sh = shell
                if (sh != null) installWithShell(sh, files) else NormalInstaller.install(context, files)
            } finally {
                tmp.deleteRecursively()
            }
        }

        val wanted = meta.parts.filter {
            when (it.type) {
                PartType.DATA, PartType.DE_DATA -> opts.data && mode.can(Capability.APP_DATA)
                PartType.EXTERNAL_DATA -> opts.externalData && mode.can(Capability.EXTERNAL_DATA)
                PartType.OBB -> opts.obb && mode.can(Capability.OBB)
            }
        }
        if (wanted.isNotEmpty()) {
            val sh = shell ?: throw IllegalStateException("Restoring data needs ADB or root mode")
            val app = AppScanner.get(context, pkg) ?: throw IOException("$pkg is not installed; restore the APK first")
            sh.exec("am force-stop ${q(pkg)}")
            for (part in wanted) {
                onStep("Restoring ${part.type.label.lowercase()}")
                restorePart(sh, meta, dir, part, app.uid)
            }
        }

        if (opts.permissions && meta.permissions.isNotEmpty()) {
            shell?.let { sh ->
                onStep("Granting permissions")
                meta.permissions.forEach { sh.exec("pm grant ${q(pkg)} ${q(it)}") }
            }
        }
        Unit
    }

    private suspend fun restorePart(sh: PrivilegedShell, meta: BackupMeta, dir: String, part: BackupPart, uid: Int) {
        val pkg = meta.packageName
        val target = dirFor(part.type, pkg)
        val isInternal = part.type == PartType.DATA || part.type == PartType.DE_DATA

        if (isInternal) {
            // Clear current data but keep the lib symlink owned by the system.
            val existing = listEntries(sh, target, setOf("lib")) ?: throw IOException("$target not found")
            if (existing.isNotEmpty()) {
                sh.exec("cd ${q(target)} && rm -rf " + existing.joinToString(" ") { q(it) })
            }
        } else {
            sh.exec("mkdir -p ${q(target)}")
        }

        storage.readFile("$dir/${part.file}") { raw ->
            var input: InputStream = raw
            if (meta.encrypted) {
                input = BackupCrypto.decrypt(input, password ?: throw IOException("Backup is encrypted; set the password in Settings"))
            }
            if (meta.compression == "zstd") input = ZstdInputStream(input)
            sh.openWrite("tar -xf - -C ${q(target)}").use { o -> input.copyTo(o, BUF) }
        }

        if (mode == PrivilegeMode.ROOT) {
            if (isInternal) {
                val restored = listEntries(sh, target, setOf("lib")).orEmpty()
                if (restored.isNotEmpty()) {
                    sh.exec("cd ${q(target)} && chown -R $uid:$uid " + restored.joinToString(" ") { q(it) })
                }
                sh.exec("restorecon -RF ${q(target)}")
            } else {
                // Lower filesystem behind /storage/emulated; groups ext_data_rw (1078) / ext_obb_rw (1079).
                val sub = if (part.type == PartType.OBB) "obb" else "data"
                val gid = if (part.type == PartType.OBB) 1079 else 1078
                val media = "/data/media/$userId/Android/$sub/$pkg"
                sh.exec("[ -d ${q(media)} ] && chown -R $uid:$gid ${q(media)} && restorecon -RF ${q(media)}")
            }
        }
    }

    private fun installWithShell(sh: PrivilegedShell, apks: List<File>) {
        val flags = buildString {
            append("-r")
            if (settings.restoreAllowDowngrade) append(" -d")
            if (settings.restoreAsPlayStore) append(" -i com.android.vending")
            append(" --user $userId")
        }
        val create = sh.exec("pm install-create $flags -S ${apks.sumOf { it.length() }}")
        val sid = Regex("\\[(\\d+)]").find(create.out)?.groupValues?.get(1)
            ?: throw IOException("pm install-create failed: $create")
        try {
            for (apk in apks) {
                sh.openWrite("pm install-write -S ${apk.length()} $sid ${q(apk.name)} -").use { out ->
                    apk.inputStream().use { it.copyTo(out, BUF) }
                }
            }
            val commit = sh.exec("pm install-commit $sid")
            if (!commit.out.contains("Success")) throw IOException("Install failed: $commit")
        } catch (e: Exception) {
            sh.exec("pm install-abandon $sid")
            throw e
        }
    }

    private class CountingOutputStream(private val out: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b); count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len); count += len
        }

        override fun flush() = out.flush()
        override fun close() = out.close()
    }

    companion object {
        private const val BUF = 256 * 1024
    }
}
