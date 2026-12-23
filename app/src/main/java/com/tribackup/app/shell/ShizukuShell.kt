package com.tribackup.app.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import com.tribackup.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/** Runs commands in our own process started by Shizuku (a "user service"). */
class ShizukuShell(private val service: IShellService) : PrivilegedShell {
    override val mode = PrivilegeMode.ADB
    private val tokens = AtomicInteger(1)

    override fun exec(cmd: String): ShellResult {
        val r = service.exec(cmd)
        return ShellResult(r[0].toInt(), r[1], r[2])
    }

    override fun openRead(cmd: String): InputStream {
        val token = tokens.getAndIncrement()
        val pfd = service.execRead(cmd, token)
        return CountingCloseInputStream(ParcelFileDescriptor.AutoCloseInputStream(pfd)) { total ->
            val r = service.waitFor(token)
            if (r[0] != "0" && total == 0L) throw IOException("`$cmd` failed (${r[0]}): ${r[1].trim()}")
        }
    }

    override fun openWrite(cmd: String): OutputStream {
        val token = tokens.getAndIncrement()
        val pfd = service.execWrite(cmd, token)
        return CloseHookOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(pfd)) {
            val r = service.waitFor(token)
            if (r[0] != "0") throw IOException("`$cmd` failed (${r[0]}): ${r[1].trim()}")
        }
    }
}

object ShizukuManager {
    private const val TAG = "TriBackup/Shizuku"
    private const val REQUEST_CODE = 4201
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    @Volatile
    private var service: IShellService? = null
    private val bindLock = Mutex()

    /** Last reason binding the shell service failed, for the diagnostics line. */
    @Volatile
    var lastError: String? = null
        private set

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun isRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = isRunning() && try {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    suspend fun requestPermission(): Boolean {
        if (!isRunning()) return false
        if (hasPermission()) return true
        return suspendCancellableCoroutine { cont ->
            val listener = object : Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    if (requestCode != REQUEST_CODE) return
                    Shizuku.removeRequestPermissionResultListener(this)
                    if (cont.isActive) cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                }
            }
            Shizuku.addRequestPermissionResultListener(listener)
            cont.invokeOnCancellation { Shizuku.removeRequestPermissionResultListener(listener) }
            Shizuku.requestPermission(REQUEST_CODE)
        }
    }

    /**
     * Prefers running commands directly from the Shizuku server, which works even where user
     * services crash on start. The user service is the fallback for servers without newProcess.
     */
    suspend fun obtainShell(context: Context): PrivilegedShell? {
        if (!hasPermission()) return null
        val direct = DirectShizukuShell()
        val test = direct.test()
        if (test.ok) return direct
        Log.w(TAG, "Direct Shizuku shell unavailable: $test")
        if (test.code == 124) {
            // The server itself is stuck, so a user service would hang as well.
            lastError = "Shizuku is not responding. Restart it in the Shizuku app"
            return null
        }
        return obtainServiceShell(context)
    }

    private suspend fun obtainServiceShell(context: Context): ShizukuShell? {
        service?.takeIf { it.asBinder().pingBinder() }?.let { return ShizukuShell(it) }
        return bindLock.withLock {
            val existing = service?.takeIf { it.asBinder().pingBinder() }
            if (existing != null) return@withLock ShizukuShell(existing)
            lastError = null
            val bound = try {
                withTimeoutOrNull(20_000) { withContext(Dispatchers.Main) { bind(context) } }
            } catch (t: Throwable) {
                Log.e(TAG, "bindUserService failed", t)
                lastError = "Shizuku bind failed: ${t.javaClass.simpleName}: ${t.message}"
                return@withLock null
            }
            if (bound == null) {
                // Shizuku keeps a failed start for 30 s and a retry would join it; drop it now.
                runCatching { Shizuku.unbindUserService(serviceArgs(context), null, true) }
                lastError = "Shizuku shell service did not start within 20 s"
                return@withLock null
            }
            service = bound
            ShizukuShell(bound)
        }
    }

    // Not debuggable: the extra runtime flags stop the service from starting on some devices.
    private fun serviceArgs(context: Context) = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, ShizukuShellService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("shell")
        .debuggable(false)
        .version(BuildConfig.VERSION_CODE)

    private suspend fun bind(context: Context): IShellService = suspendCancellableCoroutine { cont ->
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder() && cont.isActive) {
                    cont.resume(IShellService.Stub.asInterface(binder))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
            }
        }
        Log.i(TAG, "Binding Shizuku user service (Shizuku uid ${runCatching { Shizuku.getUid() }.getOrNull()})")
        Shizuku.bindUserService(serviceArgs(context), conn)
    }
}
