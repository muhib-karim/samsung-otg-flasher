package dev.muhibkarim.samsungotg.app.usb

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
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

enum class ShizukuState { NOT_RUNNING, NEEDS_PERMISSION, READY }

sealed interface UsbRoleSwitchResult {
    data class Switched(val portId: String) : UsbRoleSwitchResult
    data class AlreadyHostSource(val portId: String) : UsbRoleSwitchResult
    data object NoCableConnected : UsbRoleSwitchResult
    data class Unavailable(val reason: String) : UsbRoleSwitchResult
}

object ShizukuUsbController {
    private val PORT_ID_REGEX = Regex("id=([^,}\\s]+)")
    const val REQUEST_CODE = 4207
    private const val POWER_ROLE_SOURCE = 1
    private const val DATA_ROLE_HOST = 1
    @Volatile private var hiddenApiUnlocked = false

    fun getState(): ShizukuState = runCatching {
        if (!Shizuku.pingBinder() || Shizuku.isPreV11()) ShizukuState.NOT_RUNNING
        else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) ShizukuState.READY
        else ShizukuState.NEEDS_PERMISSION
    }.getOrDefault(ShizukuState.NOT_RUNNING)

    fun requestPermission(): Boolean = runCatching {
        if (!Shizuku.pingBinder() || Shizuku.isPreV11()) false else { Shizuku.requestPermission(REQUEST_CODE); true }
    }.getOrDefault(false)

    private fun getPrivilegedUsbManager(): Any? {
        if (!hiddenApiUnlocked) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/hardware/usb/") }
            hiddenApiUnlocked = true
        }
        val binder = SystemServiceHelper.getSystemService("usb") ?: return null
        return Class.forName("android.hardware.usb.IUsbManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, ShizukuBinderWrapper(binder))
    }

    private fun extractPortId(port: Any, usbManager: UsbManager?): String? =
        runCatching { port.javaClass.getDeclaredField("mId").apply { isAccessible = true }.get(port) as? String }.getOrNull()?.takeIf(String::isNotBlank)
            ?: usbManager?.let { runCatching { port.javaClass.getMethod("getUsbPort", UsbManager::class.java).invoke(port, it)?.let { u -> u.javaClass.getMethod("getId").invoke(u) as? String } }.getOrNull()?.takeIf(String::isNotBlank) }
            ?: runCatching { port.javaClass.getMethod("getId").invoke(port) as? String }.getOrNull()?.takeIf(String::isNotBlank)
            ?: PORT_ID_REGEX.find(port.toString())?.groupValues?.getOrNull(1)?.takeIf(String::isNotBlank)

    suspend fun ensureHostAndSourceRole(usbManager: UsbManager? = null): UsbRoleSwitchResult = withContext(Dispatchers.IO) {
        if (getState() != ShizukuState.READY) return@withContext UsbRoleSwitchResult.Unavailable("Shizuku permission not active")
        try {
            val iUsb = getPrivilegedUsbManager() ?: return@withContext UsbRoleSwitchResult.Unavailable("IUsbManager unavailable")
            val ports = when (val raw = iUsb.javaClass.getMethod("getPorts").invoke(iUsb)) {
                is List<*> -> raw.filterNotNull(); is Array<*> -> raw.filterNotNull(); else -> emptyList()
            }
            if (ports.isEmpty()) return@withContext UsbRoleSwitchResult.Unavailable("No USB-C ports reported by HAL")
            val portIds = ports.mapNotNull { extractPortId(it, usbManager) }
            if (portIds.isEmpty()) return@withContext UsbRoleSwitchResult.Unavailable("Could not extract portId from ${ports.first().javaClass.name}")

            val getStatus = runCatching { iUsb.javaClass.getMethod("getPortStatus", String::class.java) }.getOrNull()
            val setRoles = iUsb.javaClass.getMethod("setPortRoles", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            var sawConnected = false
            for (portId in portIds) {
                val st = getStatus?.let { m -> runCatching { m.invoke(iUsb, portId) }.getOrNull() } ?: continue
                if (runCatching { st.javaClass.getMethod("isConnected").invoke(st) as? Boolean }.getOrNull() == false) continue
                sawConnected = true
                val pwr = runCatching { st.javaClass.getMethod("getCurrentPowerRole").invoke(st) as? Int }.getOrNull()
                val data = runCatching { st.javaClass.getMethod("getCurrentDataRole").invoke(st) as? Int }.getOrNull()
                if (pwr == POWER_ROLE_SOURCE && data == DATA_ROLE_HOST) return@withContext UsbRoleSwitchResult.AlreadyHostSource(portId)
                setRoles.invoke(iUsb, portId, POWER_ROLE_SOURCE, DATA_ROLE_HOST)
                return@withContext UsbRoleSwitchResult.Switched(portId)
            }
            if (getStatus != null && !sawConnected) return@withContext UsbRoleSwitchResult.NoCableConnected
            setRoles.invoke(iUsb, portIds.first(), POWER_ROLE_SOURCE, DATA_ROLE_HOST)
            UsbRoleSwitchResult.Switched(portIds.first())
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
            iUsb.javaClass.getMethod("grantDevicePermission", UsbDevice::class.java, Int::class.javaPrimitiveType).invoke(iUsb, device, uid)
            true
        }.getOrDefault(false)
    }

    fun openUsbSettings(context: Context) {
        listOf(
            Intent().setClassName("com.android.settings", "com.android.settings.Settings\$UsbDetailsActivity"),
            Intent("android.settings.USB_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS),
        ).firstOrNull { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false) }
    }
}
