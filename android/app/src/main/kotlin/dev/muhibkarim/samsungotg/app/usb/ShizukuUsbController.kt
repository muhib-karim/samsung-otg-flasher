package dev.muhibkarim.samsungotg.app.usb

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.InvocationTargetException

enum class ShizukuState {
    NOT_RUNNING,
    NEEDS_PERMISSION,
    READY,
}

sealed interface UsbRoleSwitchResult {
    data class Switched(val portId: String) : UsbRoleSwitchResult
    data class AlreadyHostSource(val portId: String) : UsbRoleSwitchResult
    data object NoCableConnected : UsbRoleSwitchResult
    data class Unavailable(val reason: String) : UsbRoleSwitchResult
}

/**
 * Optional zero-root Shizuku helper that invokes Android's hidden IUsbManager
 * (MANAGE_USB via shell uid=2000) to automatically switch the host phone's USB-C port
 * to Host + Power Source ("Charge connected device") and auto-grant USB permission.
 * Degrades cleanly to zero crashes when Shizuku is not installed or not running.
 */
object ShizukuUsbController {
    const val REQUEST_CODE = 4207
    private const val POWER_ROLE_SOURCE = 1 // UsbPortStatus.POWER_ROLE_SOURCE
    private const val DATA_ROLE_HOST = 1    // UsbPortStatus.DATA_ROLE_HOST

    @Volatile
    private var hiddenApiUnlocked = false

    fun getState(): ShizukuState {
        return runCatching {
            if (!Shizuku.pingBinder()) return ShizukuState.NOT_RUNNING
            if (Shizuku.isPreV11()) return ShizukuState.NOT_RUNNING
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ShizukuState.READY
            } else {
                ShizukuState.NEEDS_PERMISSION
            }
        }.getOrDefault(ShizukuState.NOT_RUNNING)
    }

    fun requestPermission(): Boolean = runCatching {
        if (!Shizuku.pingBinder() || Shizuku.isPreV11()) return false
        Shizuku.requestPermission(REQUEST_CODE)
        true
    }.getOrDefault(false)

    private fun unlockHiddenUsbApis() {
        if (hiddenApiUnlocked) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/hardware/usb/") }
        }
        hiddenApiUnlocked = true
    }

    private fun getPrivilegedUsbManager(): Any? {
        unlockHiddenUsbApis()
        val binder = SystemServiceHelper.getSystemService("usb") ?: return null
        val wrapped = ShizukuBinderWrapper(binder)
        val stubClass = Class.forName("android.hardware.usb.IUsbManager\$Stub")
        return stubClass.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped)
    }

    suspend fun ensureHostAndSourceRole(): UsbRoleSwitchResult = withContext(Dispatchers.IO) {
        if (getState() != ShizukuState.READY) {
            return@withContext UsbRoleSwitchResult.Unavailable("Shizuku permission not active")
        }
        try {
            val iUsb = getPrivilegedUsbManager()
                ?: return@withContext UsbRoleSwitchResult.Unavailable("IUsbManager unavailable")

            val rawPorts = iUsb.javaClass.getMethod("getPorts").invoke(iUsb)
            val ports: List<Any> = when (rawPorts) {
                is List<*> -> rawPorts.filterNotNull()
                is Array<*> -> rawPorts.filterNotNull()
                else -> emptyList()
            }
            if (ports.isEmpty()) {
                return@withContext UsbRoleSwitchResult.Unavailable("No USB-C ports reported by HAL")
            }

            var sawAnyConnected = false
            val getStatusMethod = runCatching { iUsb.javaClass.getMethod("getPortStatus", String::class.java) }.getOrNull()
            val setRolesMethod = iUsb.javaClass.getMethod(
                "setPortRoles",
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )

            for (port in ports) {
                val portId = runCatching { port.javaClass.getMethod("getId").invoke(port) as? String }.getOrNull()
                    ?: continue
                val status = getStatusMethod?.let { m -> runCatching { m.invoke(iUsb, portId) }.getOrNull() }
                if (status != null) {
                    val connected = runCatching { status.javaClass.getMethod("isConnected").invoke(status) as? Boolean }
                        .getOrNull() ?: true
                    if (!connected) continue
                    sawAnyConnected = true
                    val curPower = runCatching { status.javaClass.getMethod("getCurrentPowerRole").invoke(status) as? Int }.getOrNull()
                    val curData = runCatching { status.javaClass.getMethod("getCurrentDataRole").invoke(status) as? Int }.getOrNull()
                    if (curPower == POWER_ROLE_SOURCE && curData == DATA_ROLE_HOST) {
                        return@withContext UsbRoleSwitchResult.AlreadyHostSource(portId)
                    }
                    setRolesMethod.invoke(iUsb, portId, POWER_ROLE_SOURCE, DATA_ROLE_HOST)
                    return@withContext UsbRoleSwitchResult.Switched(portId)
                }
            }

            if (getStatusMethod != null && !sawAnyConnected) {
                return@withContext UsbRoleSwitchResult.NoCableConnected
            }

            // Fallback when status inspection isn't exposed: switch the first port directly
            val firstId = runCatching { ports.first().javaClass.getMethod("getId").invoke(ports.first()) as? String }.getOrNull()
                ?: return@withContext UsbRoleSwitchResult.Unavailable("Could not read USB port ID")
            setRolesMethod.invoke(iUsb, firstId, POWER_ROLE_SOURCE, DATA_ROLE_HOST)
            UsbRoleSwitchResult.Switched(firstId)
        } catch (e: InvocationTargetException) {
            UsbRoleSwitchResult.Unavailable(e.targetException?.message ?: e.message ?: "USB role switch failed")
        } catch (t: Throwable) {
            UsbRoleSwitchResult.Unavailable(t.message ?: t.javaClass.simpleName)
        }
    }

    suspend fun tryGrantDevicePermission(device: UsbDevice, uid: Int = Process.myUid()): Boolean = withContext(Dispatchers.IO) {
        if (getState() != ShizukuState.READY) return@withContext false
        runCatching {
            val iUsb = getPrivilegedUsbManager() ?: return@runCatching false
            val grantMethod = iUsb.javaClass.getMethod(
                "grantDevicePermission",
                UsbDevice::class.java,
                Int::class.javaPrimitiveType,
            )
            grantMethod.invoke(iUsb, device, uid)
            true
        }.getOrDefault(false)
    }

    fun openUsbSettings(context: Context) {
        val candidates = listOf(
            Intent().setClassName("com.android.settings", "com.android.settings.Settings\$UsbDetailsActivity"),
            Intent("android.settings.USB_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (intent in candidates) {
            val launched = runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) return
        }
    }
}
