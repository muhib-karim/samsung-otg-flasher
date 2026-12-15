package dev.muhibkarim.samsungotg.app.usb

import android.content.Context
import android.hardware.usb.*
import android.util.Base64
import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import dev.muhibkarim.samsungotg.modeswitcher.*
import kotlinx.coroutines.*
import java.security.KeyFactory
import java.security.KeyPair
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import kotlin.math.min

class AndroidUsbBulkTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val inEndpoint: UsbEndpoint,
    private val outEndpoint: UsbEndpoint,
    override val requiresControlZlp: Boolean = false,
) : UsbBulkTransport {
    @Volatile private var closed = false

    override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int = bulkOut(data, 0, data.size, timeoutMs)

    override suspend fun bulkOut(data: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int = withContext(Dispatchers.IO) {
        require(offset >= 0 && length >= 0 && offset + length <= data.size) { "Invalid bulkOut slice [$offset..+${length}] for size=${data.size}" }
        var sent = 0
        while (sent < length) {
            currentCoroutineContext().ensureActive()
            if (closed) throw CancellationException("USB transport closed")
            val written = connection.bulkTransfer(outEndpoint, data, offset + sent, min(MAX_USBFS_CHUNK, length - sent), timeoutMs)
            require(written > 0) { "Android USB bulkOut failed at offset=${offset + sent}/${offset + length} (ret=$written)" }
            sent += written
        }
        sent
    }

    override suspend fun sendZlp(timeoutMs: Int) {
        withContext(Dispatchers.IO) { if (!closed) connection.bulkTransfer(outEndpoint, EMPTY_ZLP, 0, timeoutMs) }
    }

    override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = withContext(Dispatchers.IO) {
        val safeLen = maxOf(length, inEndpoint.maxPacketSize, 512)
        val buf = ByteArray(safeLen)
        val deadline = System.currentTimeMillis() + maxOf(timeoutMs, 1).toLong()
        var lastRead = -1
        do {
            currentCoroutineContext().ensureActive()
            if (closed) throw CancellationException("USB transport closed")
            val slice = minOf((deadline - System.currentTimeMillis()).coerceAtLeast(1L), 1000L).toInt()
            lastRead = connection.bulkTransfer(inEndpoint, buf, safeLen, slice)
            if (lastRead > 0) return@withContext buf.copyOf(lastRead)
            if (closed) throw CancellationException("USB transport closed")
        } while (System.currentTimeMillis() < deadline)
        error("Android USB bulkIn timed out after ${timeoutMs}ms (ret=$lastRead, requested=$safeLen)")
    }

    override suspend fun drainInput(timeoutMs: Int) {
        withContext(Dispatchers.IO) {
            val buf = ByteArray(maxOf(inEndpoint.maxPacketSize, 512))
            repeat(4) { if (closed || connection.bulkTransfer(inEndpoint, buf, buf.size, timeoutMs) <= 0) return@withContext }
        }
    }

    fun close() {
        closed = true
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }

    companion object { const val MAX_USBFS_CHUNK = 16384; private val EMPTY_ZLP = ByteArray(0) }
}

data class OpenedAndroidUsb(val device: UsbDevice, val mode: SamsungUsbMode, val transport: AndroidUsbBulkTransport)

object AndroidUsbHelper {
    val SUPPORTED_VIDS = SUPPORTED_ANDROID_VIDS

    fun isSupportedDevice(device: UsbDevice): Boolean = device.vendorId in SUPPORTED_VIDS || classify(device) !is SamsungUsbMode.Unknown

    fun describe(device: UsbDevice): UsbDeviceDesc = UsbDeviceDesc(
        device.vendorId, device.productId,
        List(device.interfaceCount) { device.getInterface(it).let { i -> UsbInterfaceDesc(i.id, i.interfaceClass, i.interfaceSubclass, i.interfaceProtocol) } },
        device.productName,
    )

    fun classify(device: UsbDevice): SamsungUsbMode = SamsungUsbClassifier.classify(describe(device))

    private fun findBulkEndpoints(iface: UsbInterface): Pair<UsbEndpoint, UsbEndpoint>? {
        var inEp: UsbEndpoint? = null; var outEp: UsbEndpoint? = null
        for (i in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(i)
            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep else if (ep.direction == UsbConstants.USB_DIR_OUT) outEp = ep
            }
        }
        return if (inEp != null && outEp != null) inEp to outEp else null
    }

    fun open(usbManager: UsbManager, device: UsbDevice): OpenedAndroidUsb {
        val mode = classify(device)
        val ifId = when (mode) {
            is SamsungUsbMode.Adb -> mode.interfaceNumber; is SamsungUsbMode.RecoveryAdb -> mode.interfaceNumber
            is SamsungUsbMode.Fastboot -> mode.interfaceNumber; is SamsungUsbMode.DownloadMode -> mode.interfaceNumber
            is SamsungUsbMode.CdcAcm -> mode.interfaceNumber
            is SamsungUsbMode.Unknown -> error("Unsupported USB device VID=0x${device.vendorId.toString(16)} PID=0x${device.productId.toString(16)}")
        }
        val iface = (0 until device.interfaceCount).map(device::getInterface).firstOrNull { it.id == ifId } ?: error("USB interface $ifId not found")
        val (inEp, outEp) = findBulkEndpoints(iface) ?: error("Bulk IN/OUT endpoints missing on interface $ifId")
        val conn = usbManager.openDevice(device) ?: error("UsbManager.openDevice returned null (missing USB permission)")
        if (!conn.claimInterface(iface, true)) { conn.close(); error("claimInterface($ifId, force=true) failed") }
        val zlp = mode is SamsungUsbMode.DownloadMode && (device.productName?.contains("Gadget Serial", true) == true || device.productId in SAMSUNG_DOWNLOAD_PIDS)
        return OpenedAndroidUsb(device, mode, AndroidUsbBulkTransport(conn, iface, inEp, outEp, zlp))
    }

    fun openCdcDataInterface(usbManager: UsbManager, device: UsbDevice): OpenedAndroidUsb? {
        if (device.vendorId != SAMSUNG_VID) return null
        val ifaces = List(device.interfaceCount, device::getInterface)
        val ctrlIf = ifaces.firstOrNull { it.interfaceClass == 0x02 && it.interfaceSubclass == 0x02 } ?: return null
        val dataIf = ifaces.firstOrNull { it.interfaceClass == 0x0A } ?: return null
        val (inEp, outEp) = findBulkEndpoints(dataIf) ?: return null
        val conn = usbManager.openDevice(device) ?: return null
        val ctrlClaimed = runCatching {
            val ok = conn.claimInterface(ctrlIf, true)
            if (ok) conn.controlTransfer(0x21, 0x22, 0x0003, ctrlIf.id, null, 0, 1000)
            ok
        }.getOrDefault(false)
        if (!conn.claimInterface(dataIf, true)) {
            if (ctrlClaimed) runCatching { conn.releaseInterface(ctrlIf) }
            conn.close()
            return null
        }
        return OpenedAndroidUsb(device, SamsungUsbMode.CdcAcm(device.vendorId, device.productId, dataIf.id), AndroidUsbBulkTransport(conn, dataIf, inEp, outEp))
    }
}

object AdbRsaSigner {
    private const val PREFS_NAME = "samsung_otg_adb_rsa_v2"
    @Volatile private var cachedPair: KeyPair? = null

    private fun getOrCreateKeyPair(context: Context): KeyPair {
        cachedPair?.let { return it }
        return synchronized(this) {
            cachedPair?.let { return@synchronized it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val privB64 = prefs.getString("pkcs8_priv_b64", null); val pubB64 = prefs.getString("x509_pub_b64", null)
            if (privB64 != null && pubB64 != null) {
                runCatching {
                    val kf = KeyFactory.getInstance("RSA")
                    KeyPair(kf.generatePublic(X509EncodedKeySpec(Base64.decode(pubB64, Base64.DEFAULT))), kf.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.DEFAULT))))
                }.getOrNull()?.also { cachedPair = it; return@synchronized it }
            }
            AdbRsaCodec.generateKeyPair().also { kp ->
                prefs.edit()
                    .putString("pkcs8_priv_b64", Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP))
                    .putString("x509_pub_b64", Base64.encodeToString(kp.public.encoded, Base64.NO_WRAP)).apply()
                cachedPair = kp
            }
        }
    }

    fun signToken(context: Context, token: ByteArray): ByteArray = AdbRsaCodec.signAdbToken(getOrCreateKeyPair(context).private, token)
    fun publicKeyBytes(context: Context): ByteArray = AdbRsaCodec.encodeAndroidPubkeyPayload(getOrCreateKeyPair(context).public as RSAPublicKey, "universal-android-flasher@android")
}
