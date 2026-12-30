package com.focus.app.device

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import com.focus.app.domain.ProtectionPolicy
import com.focus.app.domain.MIN_SHIZUKU_VERSION
import com.focus.app.domain.ShizukuState
import com.focus.app.domain.shizukuStateOf
import rikka.shizuku.Shizuku

/**
 * The only class that uses the Shizuku API: state, permission and the user service, all through
 * the public, supported calls. Nothing is reached by reflection.
 */
internal class ShizukuGateway(context: Context) {
    private val app = context.applicationContext

    private val connector = ServiceConnector(UserServiceLink(app), BIND_TIMEOUT_MILLIS)

    val transport: ShellTransport = UserServiceShell(connector)

    init {
        // A restarted or updated Shizuku means a new service: drop the old connection at once.
        Shizuku.addBinderDeadListener { connector.reset() }
    }

    fun state(): ShizukuState = try {
        shizukuStateOf(
            alive = Shizuku.pingBinder(),
            installed = ::installed,
            tooOld = { Shizuku.isPreV11() || Shizuku.getVersion() < MIN_SHIZUKU_VERSION },
            granted = { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED },
            deniedForGood = { Shizuku.shouldShowRequestPermissionRationale() },
        )
    } catch (_: Exception) {
        ShizukuState.NotRunning
    }

    /** Shows Shizuku's permission dialog. True if the request was sent. */
    fun requestPermission(): Boolean = try {
        if (state() != ShizukuState.NeedsPermission) {
            false
        } else {
            Shizuku.requestPermission(REQUEST_CODE)
            true
        }
    } catch (_: Exception) {
        false
    }

    /** What the package manager itself says, without any shell. Null when the package cannot be seen. */
    fun packageSuspended(packageName: String): Boolean? = try {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            app.packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
        } else {
            app.packageManager.getApplicationInfo(packageName, 0)
        }
        info.flags and ApplicationInfo.FLAG_SUSPENDED != 0
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun installed(): Boolean = try {
        app.packageManager.getPackageInfo(ProtectionPolicy.SHIZUKU_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private class UserServiceLink(context: Context) : ServiceLink {
        private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellUserService::class.java.name))
            .daemon(false) // ends with the fOCUS process
            .tag("focus_shell") // stable even when R8 renames things
            .processNameSuffix("shell")
            .debuggable(false)
            .version(SERVICE_VERSION)

        @Volatile private var onConnected: (RemoteShell) -> Unit = {}
        @Volatile private var onLost: () -> Unit = {}

        // One object for every bind, so the library never collects old connections.
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder == null || !binder.pingBinder()) onLost() else onConnected(BinderShell(IShellService.Stub.asInterface(binder)))
            }

            override fun onServiceDisconnected(name: ComponentName?) = onLost()
        }

        override fun bind(onConnected: (RemoteShell) -> Unit, onLost: () -> Unit) {
            this.onConnected = onConnected
            this.onLost = onLost
            Shizuku.bindUserService(args, connection)
        }

        override fun unbind() = Shizuku.unbindUserService(args, connection, true)
    }

    private class BinderShell(private val service: IShellService) : RemoteShell {
        override fun run(id: Long, command: List<String>, timeoutMillis: Long, maxChars: Int): ShellResult {
            val reply = service.run(id, command.toTypedArray(), timeoutMillis, maxChars)
            return ShellResult(
                exitCode = if (reply.containsKey(RESULT_EXIT)) reply.getInt(RESULT_EXIT) else null,
                output = reply.getString(RESULT_OUTPUT).orEmpty(),
                timedOut = reply.getBoolean(RESULT_TIMED_OUT),
                truncated = reply.getBoolean(RESULT_TRUNCATED),
                cancelled = reply.getBoolean(RESULT_CANCELLED),
            )
        }

        override fun cancel(id: Long) = service.cancel(id)
    }

    private companion object {
        const val REQUEST_CODE = 4711
        /** Raise when [ShellUserService] or its AIDL changes. Not the app's version. */
        const val SERVICE_VERSION = 1
        const val BIND_TIMEOUT_MILLIS = 15_000L
    }
}
