package com.example.taskprocessmanager

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku

const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

enum class ShizukuStatus { NOT_RUNNING, NEED_PERMISSION, CONNECTING, READY, UNSUPPORTED }

fun ShizukuStatus.text(ctx: Context): String = ctx.getString(
    when (this) {
        ShizukuStatus.NOT_RUNNING -> R.string.shizuku_status_not_running
        ShizukuStatus.NEED_PERMISSION -> R.string.shizuku_status_need_permission
        ShizukuStatus.CONNECTING -> R.string.shizuku_status_connecting
        ShizukuStatus.READY -> R.string.shizuku_status_ready
        ShizukuStatus.UNSUPPORTED -> R.string.shizuku_status_unsupported
    },
)

/** Mengelola koneksi ke Shizuku dan user service yang membaca /proc. */
class ShizukuController(context: Context) {

    private val _status = MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    @Volatile
    private var service: IUserService? = null

    val isReady: Boolean get() = service != null

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, ShizukuUserService::class.java.name),
    ).processNameSuffix("service").version(1)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                service = IUserService.Stub.asInterface(binder)
                _status.value = ShizukuStatus.READY
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            refresh()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refresh() }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        service = null
        _status.value = ShizukuStatus.NOT_RUNNING
    }

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                refresh()
            } else {
                _status.value = ShizukuStatus.NEED_PERMISSION
            }
        }

    init {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionListener)
    }

    /** Periksa ulang kondisi Shizuku dan sambungkan jika memungkinkan. */
    fun refresh(force: Boolean = false) {
        try {
            if (!Shizuku.pingBinder()) {
                service = null
                _status.value = ShizukuStatus.NOT_RUNNING
                return
            }
            if (Shizuku.isPreV11()) {
                _status.value = ShizukuStatus.UNSUPPORTED
                return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                _status.value = ShizukuStatus.NEED_PERMISSION
                return
            }
            if (service != null) {
                _status.value = ShizukuStatus.READY
                return
            }
            if (_status.value == ShizukuStatus.CONNECTING && !force) return

            _status.value = ShizukuStatus.CONNECTING
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (e: Exception) {
            service = null
            _status.value = ShizukuStatus.NOT_RUNNING
        }
    }

    fun requestPermission() {
        try {
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (e: Exception) {
            refresh()
        }
    }

    /** Data mentah semua proses, atau null jika gagal. */
    fun sampleProcesses(): String? = try {
        service?.sampleProcesses()
    } catch (e: Exception) {
        null
    }

    /** 0 = berhasil, selain itu kode errno; -1 jika layanan tidak tersedia. */
    fun killPid(pid: Int, signal: Int = 9): Int = try {
        service?.killPid(pid, signal) ?: -1
    } catch (e: Exception) {
        -1
    }

    /** String kosong = berhasil; null jika layanan tidak tersedia. */
    fun forceStop(pkg: String): String? = try {
        service?.forceStop(pkg)
    } catch (e: Exception) {
        null
    }

    /** "berhasil/total" lalu nama langkah yang gagal; null jika layanan tidak tersedia. */
    fun applyMode(pkg: String, mode: Int): String? = try {
        service?.applyMode(pkg, mode)
    } catch (e: Exception) {
        null
    }

    fun readFile(path: String): String? = try {
        service?.readFile(path)
    } catch (e: Exception) {
        null
    }

    fun listServices(): String? = try {
        service?.listServices()
    } catch (e: Exception) {
        null
    }

    fun sampleGpu(): String? = try {
        service?.sampleGpu()
    } catch (e: Exception) {
        null
    }

    fun gfxFrames(pkgs: String): String? = try {
        service?.gfxFrames(pkgs)
    } catch (e: Exception) {
        null
    }

    fun close() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (e: Exception) {
            // abaikan
        }
        service = null
    }

    private companion object {
        const val REQUEST_CODE = 1001
    }
}
