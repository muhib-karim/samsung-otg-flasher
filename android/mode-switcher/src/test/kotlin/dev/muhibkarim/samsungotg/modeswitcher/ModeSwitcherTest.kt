package dev.muhibkarim.samsungotg.modeswitcher

import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ModeSwitcherTest {
    @Test
    fun `classifies Samsung ADB and Download Mode descriptors`() {
        val adb = SamsungUsbClassifier.classify(
            UsbDeviceDesc(SAMSUNG_VID, 0x6860, listOf(UsbInterfaceDesc(2, 0xFF, 0x42, 0x01))),
        )
        assertTrue(adb is SamsungUsbMode.Adb)

        val dl = SamsungUsbClassifier.classify(
            UsbDeviceDesc(SAMSUNG_VID, 0x685D, listOf(UsbInterfaceDesc(1, 0x0A, 0x00, 0x00))),
        )
        assertTrue(dl is SamsungUsbMode.DownloadMode)
    }

    @Test
    fun `performs ADB AUTH handshake and sends reboot download`() = runTest {
        val token = ByteArray(20) { 0x5A }
        val banner = "device::SM-G975F\u0000".toByteArray(Charsets.US_ASCII)
        val replies = ArrayDeque(
            listOf(
                AdbWire.encodeHeader(AdbWire.CMD_AUTH, 1, 0, token),
                token,
                AdbWire.encodeHeader(AdbWire.CMD_CNXN, AdbWire.VERSION, AdbWire.MAXDATA, banner),
                banner,
                AdbWire.encodeHeader(AdbWire.CMD_OKAY, 9, 1, ByteArray(0)),
            ),
        )
        val sent = mutableListOf<String>()
        val transport = object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                if (data.size != 24) sent.add(String(data, Charsets.US_ASCII))
                return data.size
            }
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = replies.removeFirst()
        }
        val statuses = mutableListOf<String>()
        val client = AdbRebootClient(
            transport = transport,
            signToken = { ByteArray(256) { 0x11 } },
            getPublicKeyBytes = { "TEST_PUB\u0000".toByteArray() },
            onStatus = { statuses.add(it) },
        )
        val res = client.reboot(RebootTarget.DOWNLOAD)
        assertTrue(res.deviceBanner.contains("SM-G975F"))
        assertTrue("AWAITING_ADB_RSA_CONFIRMATION" in statuses)
        assertTrue(sent.any { it.startsWith("reboot:download") })
    }

    @Test
    fun `parses Samsung AT responses cleanly`() {
        val (status, fields) = SamsungAtProbe.parseResponse("\r\n+DEVCONINFO: MN(SM-G975F);VER(G975FXXSGHWC1)\r\nOK\r\n")
        assertEquals("OK", status)
        assertEquals("SM-G975F", fields["MN"])
        assertEquals("AT_COMMAND_REJECTED_CME_ERROR", SamsungAtProbe.parseResponse("+CME ERROR: 4").first)
    }
}
