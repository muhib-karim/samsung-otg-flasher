package dev.muhibkarim.samsungotg.app.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Base64
import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import dev.muhibkarim.samsungotg.modeswitcher.AdbRsaCodec
import dev.muhibkarim.samsungotg.modeswitcher.SAMSUNG_DOWNLOAD_PIDS
import dev.muhibkarim.samsungotg.modeswitcher.SAMSUNG_VID
import dev.muhibkarim.samsungotg.modeswitcher.SUPPORTED_ANDROID_VIDS
import dev.muhibkarim.samsungotg.modeswitcher.SamsungUsbClassifier
import dev.muhibkarim.samsungotg.modeswitcher.SamsungUsbMode
import dev.muhibkarim.samsungotg.modeswitcher.UsbDeviceDesc
import dev.muhibkarim.samsungotg.modeswitcher.UsbInterfaceDesc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import kotlin.math.min

/**
 * Hardened Android UsbManager bulk transport:
 *  - Loops bulkOut in <= 16 KiB Linux usbfs-safe slices (prevents -EINVAL / silent truncation on 1 MiB Loke chunks)
 *  - Supports 0-byte ZLP after 1024-byte control commands on Exynos S10 ("Gadget Serial") Download Mode
 *  - Never submits < 512-byte bulkIn requests unless explicitly sized by endpoint maxPacketSize
 */
class AndroidUsbBulkTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val inEndpoint: UsbEndpoint,
    private val outEndpoint: UsbEndpoint,
    override val requiresControlZlp: Boolean = false,
) : UsbBulkTransport {
    @Volatile
    private var closed: Boolean = false

    override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int = withContext(Dispatchers.IO) {
        if (data.isEmpty()) return@withContext 0
        var offset = 0
        while (offset < data.size) {
            currentCoroutineContext().ensureActive()
            if (closed) throw CancellationException("USB transport closed")
            val chunkLen = min(MAX_USBFS_CHUNK, data.size - offset)
            val written = connection.bulkTransfer(outEndpoint, data, offset, chunkLen, timeoutMs)
            require(written > 0) { "Android USB bulkOut failed at offset=$offset/${data.size} (ret=$written)" }
            offset += written
        }
        offset
    }

    override suspend fun sendZlp(timeoutMs: Int) {
        withContext(Dispatchers.IO) {
            if (closed) return@withContext
            // Best-effort 0-byte ZLP required by Exynos S10 ("Gadget Serial") after 1024B control packets
            connection.bulkTransfer(outEndpoint, ByteArray(0), 0, timeoutMs)
        }
    }

    override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = withContext(Dispatchers.IO) {
        val safeLen = maxOf(length, inEndpoint.maxPacketSize, 512)
        val buf = ByteArray(safeLen)
        val deadline = System.currentTimeMillis() + maxOf(timeoutMs, 1).toLong()
        var lastRead = -1
        do {
            currentCoroutineContext().ensureActive()
            if (closed) throw CancellationException("USB transport closed")
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
            val slice = minOf(remaining, 1000L).toInt()
            lastRead = connection.bulkTransfer(inEndpoint, buf, safeLen, slice)
            if (lastRead > 0) return@withContext buf.copyOf(lastRead)
            if (closed) throw CancellationException("USB transport closed")
        } while (System.currentTimeMillis() < deadline)
        error("Android USB bulkIn timed out after ${timeoutMs}ms (ret=$lastRead, requested=$safeLen)")
    }

    override suspend fun drainInput(timeoutMs: Int) {
        withContext(Dispatchers.IO) {
            if (closed) return@withContext
            val buf = ByteArray(maxOf(inEndpoint.maxPacketSize, 512))
            repeat(4) {
                if (closed) return@withContext
                val n = connection.bulkTransfer(inEndpoint, buf, buf.size, timeoutMs)
                if (n <= 0) return@withContext
            }
        }
    }

    fun close() {
        closed = true
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }

    companion object {
        const val MAX_USBFS_CHUNK = 16384 // 16 KiB safe upper bound for Linux USBDEVFS_BULK
    }
}

data class OpenedAndroidUsb(
    val device: UsbDevice,
    val mode: SamsungUsbMode,
    val transport: AndroidUsbBulkTransport,
)

object AndroidUsbHelper {
    val SUPPORTED_VIDS = SUPPORTED_ANDROID_VIDS

    fun isSupportedDevice(device: UsbDevice): Boolean {
        if (device.vendorId in SUPPORTED_VIDS) return true
        return classify(device) !is SamsungUsbMode.Unknown
    }

    fun describe(device: UsbDevice): UsbDeviceDesc {
        val ifaces = (0 until device.interfaceCount).map { idx ->
            val iface = device.getInterface(idx)
            UsbInterfaceDesc(
                interfaceNumber = iface.id,
                interfaceClass = iface.interfaceClass,
                interfaceSubclass = iface.interfaceSubclass,
                interfaceProtocol = iface.interfaceProtocol,
            )
        }
        return UsbDeviceDesc(device.vendorId, device.productId, ifaces, device.productName)
    }

    fun classify(device: UsbDevice): SamsungUsbMode = SamsungUsbClassifier.classify(describe(device))

    fun open(usbManager: UsbManager, device: UsbDevice): OpenedAndroidUsb {
        val mode = classify(device)
        val targetIfId = when (mode) {
            is SamsungUsbMode.Adb -> mode.interfaceNumber
            is SamsungUsbMode.RecoveryAdb -> mode.interfaceNumber
            is SamsungUsbMode.Fastboot -> mode.interfaceNumber
            is SamsungUsbMode.DownloadMode -> mode.interfaceNumber
            is SamsungUsbMode.CdcAcm -> mode.interfaceNumber
            is SamsungUsbMode.Unknown -> error("Unsupported USB device VID=0x${device.vendorId.toString(16)} PID=0x${device.productId.toString(16)}")
        }

        val usbInterface = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.id == targetIfId }
            ?: error("USB interface $targetIfId not found on ${device.deviceName}")

        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until usbInterface.endpointCount) {
            val ep = usbInterface.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep
                if (ep.direction == UsbConstants.USB_DIR_OUT) outEp = ep
            }
        }
        requireNotNull(inEp) { "Bulk IN endpoint missing on interface $targetIfId" }
        requireNotNull(outEp) { "Bulk OUT endpoint missing on interface $targetIfId" }

        val conn = usbManager.openDevice(device)
            ?: error("UsbManager.openDevice returned null (missing USB permission)")

        // force = true detaches Android's kernel CDC driver on Samsung Download Mode / CDC Data interfaces
        val claimed = conn.claimInterface(usbInterface, true)
        if (!claimed) {
            conn.close()
            error("claimInterface($targetIfId, force=true) failed")
        }

        val isGadgetSerial = mode is SamsungUsbMode.DownloadMode && (
            device.productName?.contains("Gadget Serial", ignoreCase = true) == true ||
                device.productId in SAMSUNG_DOWNLOAD_PIDS
            )

        return OpenedAndroidUsb(
            device,
            mode,
            AndroidUsbBulkTransport(conn, usbInterface, inEp, outEp, requiresControlZlp = isGadgetSerial),
        )
    }

    /**
     * Opens Samsung Stock CDC-ACM Data interface (Class 0x0A) directly even when ADB is also exposed
     * on the same composite device (e.g. PID 0x6860), enabling zero-popup AT+SUDDLMOD=0,0 Download Mode reboot.
     */
    fun openCdcDataInterface(usbManager: UsbManager, device: UsbDevice): OpenedAndroidUsb? {
        if (device.vendorId != SAMSUNG_VID) return null
        val ctrlIf = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.interfaceClass == 0x02 && it.interfaceSubclass == 0x02 }
            ?: return null
        val dataIf = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.interfaceClass == 0x0A }
            ?: return null

        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until dataIf.endpointCount) {
            val ep = dataIf.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep
                if (ep.direction == UsbConstants.USB_DIR_OUT) outEp = ep
            }
        }
        if (inEp == null || outEp == null) return null
        val conn = usbManager.openDevice(device) ?: return null
        // Best-effort claim CDC Control & assert DTR+RTS (SET_CONTROL_LINE_STATE) so Samsung ttyGS0 wakes up
        runCatching {
            conn.claimInterface(ctrlIf, true)
            conn.controlTransfer(0x21, 0x22, 0x0003, ctrlIf.id, null, 0, 1000)
        }
        if (!conn.claimInterface(dataIf, true)) {
            conn.close()
            return null
        }
        return OpenedAndroidUsb(
            device,
            SamsungUsbMode.CdcAcm(device.vendorId, device.productId, dataIf.id),
            AndroidUsbBulkTransport(conn, dataIf, inEp, outEp, requiresControlZlp = false),
        )
    }
}

object AdbRsaSigner {
    private const val PREFS_NAME = "samsung_otg_adb_rsa_v2"
    private const val KEY_PRIV = "pkcs8_priv_b64"
    private const val KEY_PUB = "x509_pub_b64"

    @Volatile
    private var cachedPair: KeyPair? = null

    private fun getOrCreateKeyPair(context: Context): KeyPair {
        cachedPair?.let { return it }
        synchronized(this) {
            cachedPair?.let { return it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val privB64 = prefs.getString(KEY_PRIV, null)
            val pubB64 = prefs.getString(KEY_PUB, null)
            if (privB64 != null && pubB64 != null) {
                runCatching {
                    val kf = KeyFactory.getInstance("RSA")
                    val priv = kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.DEFAULT)))
                    val pub = kf.generatePublic(X509EncodedKeySpec(Base64.decode(pubB64, Base64.DEFAULT)))
                    KeyPair(pub, priv)
                }.getOrNull()?.let { loaded ->
                    cachedPair = loaded
                    return loaded
                }
            }
            val fresh = AdbRsaCodec.generateKeyPair()
            prefs.edit()
                .putString(KEY_PRIV, Base64.encodeToString(fresh.private.encoded, Base64.NO_WRAP))
                .putString(KEY_PUB, Base64.encodeToString(fresh.public.encoded, Base64.NO_WRAP))
                .apply()
            cachedPair = fresh
            return fresh
        }
    }

    fun signToken(context: Context, token: ByteArray): ByteArray {
        val pair = getOrCreateKeyPair(context)
        return AdbRsaCodec.signAdbToken(pair.private, token)
    }

    fun publicKeyBytes(context: Context): ByteArray {
        val pair = getOrCreateKeyPair(context)
        return AdbRsaCodec.encodeAndroidPubkeyPayload(
            pair.public as RSAPublicKey,
            "samsung-otg-flasher@android",
        )
    }
}
