package dev.muhibkarim.samsungotg.app.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Base64
import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import dev.muhibkarim.samsungotg.modeswitcher.SamsungUsbClassifier
import dev.muhibkarim.samsungotg.modeswitcher.SamsungUsbMode
import dev.muhibkarim.samsungotg.modeswitcher.UsbDeviceDesc
import dev.muhibkarim.samsungotg.modeswitcher.UsbInterfaceDesc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature

class AndroidUsbBulkTransport(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val inEndpoint: UsbEndpoint,
    private val outEndpoint: UsbEndpoint,
) : UsbBulkTransport {

    override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int = withContext(Dispatchers.IO) {
        val written = connection.bulkTransfer(outEndpoint, data, data.size, timeoutMs)
        require(written >= 0) { "Android USB bulkOut failed ($written)" }
        written
    }

    override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = withContext(Dispatchers.IO) {
        val buf = ByteArray(length)
        val read = connection.bulkTransfer(inEndpoint, buf, length, timeoutMs)
        require(read >= 0) { "Android USB bulkIn failed ($read)" }
        buf.copyOf(read)
    }

    fun close() {
        runCatching { connection.releaseInterface(usbInterface) }
        runCatching { connection.close() }
    }
}

data class OpenedAndroidUsb(
    val device: UsbDevice,
    val mode: SamsungUsbMode,
    val transport: AndroidUsbBulkTransport,
)

object AndroidUsbHelper {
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
        return UsbDeviceDesc(device.vendorId, device.productId, ifaces)
    }

    fun classify(device: UsbDevice): SamsungUsbMode = SamsungUsbClassifier.classify(describe(device))

    fun open(usbManager: UsbManager, device: UsbDevice): OpenedAndroidUsb {
        val mode = classify(device)
        val targetIfId = when (mode) {
            is SamsungUsbMode.Adb -> mode.interfaceNumber
            is SamsungUsbMode.DownloadMode -> mode.interfaceNumber
            is SamsungUsbMode.CdcAcm -> mode.interfaceNumber
            is SamsungUsbMode.Unknown -> error("Unsupported USB device VID=0x${device.vendorId.toString(16)}")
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

        // force = true detaches Android's kernel CDC driver on Samsung Download Mode interfaces
        val claimed = conn.claimInterface(usbInterface, true)
        if (!claimed) {
            conn.close()
            error("claimInterface($targetIfId, force=true) failed")
        }

        return OpenedAndroidUsb(device, mode, AndroidUsbBulkTransport(conn, usbInterface, inEp, outEp))
    }
}

object AdbRsaSigner {
    private val keyPair: KeyPair by lazy {
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(2048)
        gen.generateKeyPair()
    }

    fun signToken(token: ByteArray): ByteArray {
        val sig = Signature.getInstance("NONEwithRSA")
        sig.initSign(keyPair.private)
        sig.update(token)
        return sig.sign()
    }

    fun publicKeyBytes(): ByteArray {
        val b64 = Base64.encodeToString(keyPair.public.encoded, Base64.NO_WRAP)
        return "$b64 samsung-otg-flasher@android\u0000".toByteArray(Charsets.US_ASCII)
    }
}
