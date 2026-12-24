package com.tribackup.app.backup

import android.content.Context
import android.os.Build
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import com.tribackup.app.settings.AppSettings
import com.tribackup.app.shell.Capability
import com.tribackup.app.shell.PrivilegeMode
import com.tribackup.app.shell.PrivilegedShell
import com.tribackup.app.shell.ShellException
import com.tribackup.app.shell.q
import com.tribackup.app.storage.BackupStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
    /** Install through Android's own confirmation screen even when a shell is available. */
    val androidInstaller: Boolean = false,
)

/** The phone's own "install via USB" prompt was declined or ran out of time. */
class InstallBlockedException : IOException(
    "The phone blocked the install. It shows its own prompt for a few seconds, and Install has to be tapped there."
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

    private val userId = currentUserId
    private val catalog = BackupCatalog(storage, settings.storageType)

    private data class PartSpec(val type: PartType, val dir: String, val skip: Set<String>)

    /** The data parts this mode and these settings will back up (APKs not included). */
    fun plannedParts(pkg: String): List<PartType> = buildList {
        if (settings.backupData && mode.can(Capability.APP_DATA)) {
            add(PartType.DATA); add(PartType.DE_DATA)
        }
        if (settings.backupExtData && mode.can(Capability.EXTERNAL_DATA)) add(PartType.EXTERNAL_DATA)
        if (settings.backupObb && mode.can(Capability.OBB)) add(PartType.OBB)
    }

    private fun specFor(type: PartType, pkg: String): PartSpec {
        return PartSpec(type, partDir(type, pkg), skippedEntries(type, settings.excludeCache))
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

    suspend fun backup(
        app: AppEntry,
        replaceSameVersion: Boolean = false,
        onStep: (String) -> Unit = {},
    ): BackupMeta = withContext(Dispatchers.IO) {
        val pkg = app.packageName
        val id = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = Layout.backupDir(pkg, id)
        val meta = try {
            write(app, dir, onStep)
        } catch (e: Throwable) {
            // Take a half-written backup away again, also when the person cancelled it.
            withContext(NonCancellable) { runCatching { storage.deleteRecursive(dir) } }
            throw e
        }
        if (replaceSameVersion) deleteReplacedBy(id, meta)
        prune(pkg)
        meta
    }

    /** Writes everything into [dir]. meta.json comes last: a backup without it never finished. */
    private suspend fun write(app: AppEntry, dir: String, onStep: (String) -> Unit): BackupMeta {
        val pkg = app.packageName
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
            tag = settings.phoneTag,
            apks = apkNames,
            parts = parts,
            permissions = if (settings.backupPermissions) AppScanner.grantedRuntimePermissions(context, pkg) else emptyList(),
            installer = AppScanner.installerOf(context, pkg),
            compression = if (settings.compression) "zstd" else "none",
            encrypted = crypto != null,
            sizeBytes = total,
        )
        storage.writeFile("$dir/meta.json") { it.write(BackupJson.encodeToString(BackupMeta.serializer(), meta).toByteArray()) }
        return meta
    }

    /** Saves call logs, Wi-Fi networks or wallpapers. [files] are their contents by name. */
    suspend fun savePhoneData(kind: PhoneData, files: Map<String, ByteArray>, note: String) = withContext(Dispatchers.IO) {
        val dir = Layout.backupDir(kind.id, SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()))
        try {
            var total = 0L
            for ((name, bytes) in files) storage.writeFile("$dir/$name") { raw ->
                val counter = CountingOutputStream(raw)
                (crypto?.encrypt(counter) ?: counter).use { it.write(bytes) }
                total += counter.count
            }
            val meta = BackupMeta(
                packageName = kind.id, label = kind.title, versionCode = 0, timestamp = System.currentTimeMillis(),
                mode = mode.name, tag = settings.phoneTag, encrypted = crypto != null, sizeBytes = total,
                files = files.keys.toList(), note = note,
            )
            storage.writeFile("$dir/meta.json") { it.write(BackupJson.encodeToString(BackupMeta.serializer(), meta).toByteArray()) }
        } catch (e: Throwable) {
            withContext(NonCancellable) { runCatching { storage.deleteRecursive(dir) } }
            throw e
        }
        prune(kind.id)
    }

    suspend fun readPhoneData(ref: BackupRef, name: String): ByteArray = withContext(Dispatchers.IO) {
        storage.readFile("${Layout.backupDir(ref.meta.packageName, ref.id)}/$name") { raw ->
            val input = if (!ref.meta.encrypted) raw
            else BackupCrypto.decrypt(raw, password ?: throw IOException("Backup is locked; set its password in Settings"))
            input.readBytes()
        }
    }

    /** Deletes this phone's older backups of the same version, but only those with nothing [new] lacks. */
    private suspend fun deleteReplacedBy(newId: String, new: BackupMeta) {
        val newParts = new.parts.map { it.type }.toSet()
        catalog.list(new.packageName).filter { (id, old) ->
            id != newId && old.tag == new.tag && old.versionCode == new.versionCode &&
                (old.apks.isEmpty() || new.apks.isNotEmpty()) &&
                old.parts.all { it.type in newParts } &&
                (old.permissions.isEmpty() || settings.backupPermissions)
        }.forEach { catalog.delete(it) }
    }

    /**
     * Deletes this phone's oldest backups beyond the "keep" setting. Backups that never finished must
     * not count, or they would push out good ones. Other phones may use the same place, so backups
     * with another tag, or with none, are left alone.
     */
    suspend fun prune(pkg: String) {
        catalog.list(pkg).filter { it.meta.tag == settings.phoneTag }
            .drop(settings.keepBackups.coerceAtLeast(1)).forEach { catalog.delete(it) }
    }

    /** The backups this phone may have made, newest first. */
    suspend fun listBackups(pkg: String): List<BackupRef> = catalog.list(pkg).filter { it.meta.mayBeFrom(settings.phoneTag) }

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
                val sh = shell.takeUnless { opts.androidInstaller }
                val prompt = sh?.mode == PrivilegeMode.ADB && phoneMayPrompt(context, pkg)
                onStep(if (prompt) "Installing. If your phone asks, tap Install right away" else "Installing")
                if (sh != null) installWithShell(sh, files, meta.installer) else NormalInstaller.install(context, files)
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
        val target = partDir(part.type, pkg)
        val isInternal = part.type == PartType.DATA || part.type == PartType.DE_DATA

        // App data is unpacked next to the current data and swapped in only once all of it is there:
        // a wrong password or a lost connection must not cost the person what the app has now.
        val unpackTo = if (isInternal) "$target/$STAGING" else target
        if (isInternal) {
            listEntries(sh, target, emptySet()) ?: throw IOException("$target not found")
            sh.exec("rm -rf ${q(unpackTo)}")
        }
        sh.exec("mkdir -p ${q(unpackTo)}").let { if (!it.ok) throw IOException("Can't write to $target: $it") }

        try {
            unpack(sh, meta, "$dir/${part.file}", unpackTo)
        } catch (e: Throwable) {
            // Without root the shell can't date a folder that the app itself has made already.
            // By then everything is unpacked, so that alone is no reason to fail.
            val harmless = !isInternal && e is ShellException && onlyTimesFailed(e.output)
            if (isInternal) withContext(NonCancellable) { sh.exec("rm -rf ${q(unpackTo)}") }
            if (!harmless) throw e
        }
        if (isInternal) swapIn(sh, target)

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

    /** Unpacks one archive of a backup into [into]. */
    private suspend fun unpack(sh: PrivilegedShell, meta: BackupMeta, file: String, into: String) {
        storage.readFile(file) { raw ->
            var input: InputStream = raw
            if (meta.encrypted) {
                input = BackupCrypto.decrypt(input, password ?: throw IOException("Backup is encrypted; set the password in Settings"))
            }
            if (meta.compression == "zstd") input = ZstdInputStream(input)
            sh.openWrite("tar -xf - -C ${q(into)}").use { o -> input.copyTo(o, BUF) }
        }
    }

    /** Replaces the data in [target] with what was unpacked, keeping the system's lib symlink. */
    private fun swapIn(sh: PrivilegedShell, target: String) {
        val fresh = listEntries(sh, "$target/$STAGING", emptySet()) ?: throw IOException("Can't read the unpacked data")
        val old = listEntries(sh, target, setOf("lib", STAGING)).orEmpty()
        if (old.isNotEmpty()) sh.exec("cd ${q(target)} && rm -rf " + old.joinToString(" ") { q(it) })
        if (fresh.isNotEmpty()) {
            val moved = sh.exec("cd ${q("$target/$STAGING")} && mv -f " + fresh.joinToString(" ") { q(it) } + " ..")
            if (!moved.ok) throw IOException("Couldn't move the restored data into place: $moved")
        }
        sh.exec("rmdir ${q("$target/$STAGING")}")
    }

    private fun installWithShell(sh: PrivilegedShell, apks: List<File>, savedInstaller: String?) {
        // Keep the original installer so that store keeps updating the app. Skip one that is gone.
        val installer = if (settings.restoreAsPlayStore) "com.android.vending"
        else savedInstaller?.takeIf { AppScanner.get(context, it) != null }
        val flags = buildString {
            append("-r")
            if (settings.restoreAllowDowngrade) append(" -d")
            if (installer != null) append(" -i ${q(installer)}")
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
            if ("INSTALL_FAILED_USER_RESTRICTED" in commit.out + commit.err) throw InstallBlockedException()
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
        private const val STAGING = ".tribackup-restore"

        /** MIUI and HyperOS confirm each new app that the shell installs; updates go through silently. */
        fun phoneMayPrompt(context: Context, pkg: String): Boolean =
            Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) && AppScanner.get(context, pkg) == null
    }
}
