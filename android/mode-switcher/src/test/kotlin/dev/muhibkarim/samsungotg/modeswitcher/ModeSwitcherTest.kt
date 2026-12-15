package dev.muhibkarim.samsungotg.modeswitcher

import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ModeSwitcherTest {
    @Test
    fun `classifies Samsung ADB, Google Recovery 0x18D1, Download Mode, and CDC-ACM Data 0x0A`() {
        val adb = SamsungUsbClassifier.classify(
            UsbDeviceDesc(SAMSUNG_VID, 0x6860, listOf(UsbInterfaceDesc(4, 0xFF, 0x42, 0x01))),
        )
        assertTrue(adb is SamsungUsbMode.Adb)

        val recovery = SamsungUsbClassifier.classify(
            UsbDeviceDesc(GOOGLE_VID, 0x4EE7, listOf(UsbInterfaceDesc(0, 0xFF, 0x42, 0x01))),
        )
        assertTrue(recovery is SamsungUsbMode.RecoveryAdb)
        assertEquals(0, (recovery as SamsungUsbMode.RecoveryAdb).interfaceNumber)

        val dl = SamsungUsbClassifier.classify(
            UsbDeviceDesc(SAMSUNG_VID, 0x685D, listOf(UsbInterfaceDesc(1, 0x0A, 0x00, 0x00))),
        )
        assertTrue(dl is SamsungUsbMode.DownloadMode)

        val cdc = SamsungUsbClassifier.classify(
            UsbDeviceDesc(
                SAMSUNG_VID,
                0x6860,
                listOf(
                    UsbInterfaceDesc(1, 0x02, 0x02, 0x01),
                    UsbInterfaceDesc(2, 0x0A, 0x00, 0x00),
                ),
            ),
        )
        assertTrue(cdc is SamsungUsbMode.CdcAcm)
        assertEquals(2, (cdc as SamsungUsbMode.CdcAcm).interfaceNumber)
    }

    @Test
    fun `performs ADB AUTH handshake with buffered at least 512B reads and sends reboot download`() = runTest {
        val token = ByteArray(20) { 0x5A }
        val banner = "device::SM-G975F\u0000".toByteArray(Charsets.US_ASCII)
        val replies = ArrayDeque(
            listOf(
                AdbWire.encodeHeader(AdbWire.CMD_AUTH, 1, 0, token) + token,
                AdbWire.encodeHeader(AdbWire.CMD_CNXN, AdbWire.VERSION, AdbWire.MAXDATA, banner) + banner,
                AdbWire.encodeHeader(AdbWire.CMD_OKAY, 9, 1, ByteArray(0)),
            ),
        )
        val sent = mutableListOf<String>()
        val requestedInSizes = mutableListOf<Int>()
        val transport = object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                if (data.size != 24) sent.add(String(data, Charsets.US_ASCII))
                return data.size
            }
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray {
                requestedInSizes.add(length)
                return replies.removeFirst()
            }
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
        assertTrue(requestedInSizes.all { it >= 512 }, "All bulkIn reads must be >= 512B to avoid xHCI EOVERFLOW")
    }

    @Test
    fun `ignores stale CLSE frames during ADB connect handshake`() = runTest {
        val banner = "device::SM-G975F\u0000".toByteArray(Charsets.US_ASCII)
        val replies = ArrayDeque(
            listOf(
                AdbWire.encodeHeader(AdbWire.CMD_CLSE, 5, 1, ByteArray(0)),
                AdbWire.encodeHeader(AdbWire.CMD_CNXN, AdbWire.VERSION, AdbWire.MAXDATA, banner) + banner,
            ),
        )
        val transport = object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int = data.size
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = replies.removeFirst()
        }
        val sess = AdbTransportSession(transport, { ByteArray(256) }, { "PUB\u0000".toByteArray() }).connect()
        assertEquals("device::SM-G975F", sess.deviceBanner)
    }

    @Test
    fun `parses ADB device inspection output and AT+SUDDLMOD command cleanly`() {
        assertEquals("AT+SUDDLMOD=0,0\r", String(SamsungAtProbe.buildRebootDownloadCommand(), Charsets.US_ASCII))
        val (status, fields) = SamsungAtProbe.parseResponse("\r\n+DEVCONINFO: MN(SM-G975F);VER(G975FXXSGHWC1)\r\nOK\r\n")
        assertEquals("OK", status)
        assertEquals("SM-G975F", fields["MN"])

        val profile = AdbDeviceInspector.parseInspectionOutput(
            """
            DEVICE=beyond2lte
            MODEL=SM-G975F
            BOOTLOADER=G975FXXSGHWC1
            RELEASE=12
            CSC=XSA
            FLASH_LOCKED=1
            WARRANTY_BIT=0
            BATTERY=82
            ACCOUNTS=2
            DEVOWNER=0
            """.trimIndent(),
            "device::ro.product.name=beyond2ltexx",
        )
        assertEquals("beyond2lte", profile.codename)
        assertEquals("SM-G975F", profile.model)
        assertEquals("G975FXXSGHWC1", profile.bootloaderVersion)
        assertEquals(82, profile.batteryPercent)
        assertEquals(true, profile.flashLocked)
        assertEquals(2, profile.detectedAccountsCount)
        assertFalse(profile.isCustomOs)

        // Stock Samsung One UI on SM-G975F reports ro.product.device=beyond2 -> must canonicalize to beyond2lte
        val stockBeyond2 = AdbDeviceInspector.parseInspectionOutput(
            "DEVICE=beyond2\nMODEL=SM-G975F\nBOOTLOADER=G975FXXSGHWC1\nRELEASE=12",
            "device::",
        )
        assertEquals("beyond2lte", stockBeyond2.codename)
        // Qualcomm Snapdragon SM-G975U (beyond2q) must NEVER be remapped to beyond2lte
        val snapdragon = AdbDeviceInspector.parseInspectionOutput(
            "DEVICE=beyond2q\nMODEL=SM-G975U\nBOOTLOADER=G975USQU7HWC1\nRELEASE=12",
            "device::",
        )
        assertEquals("beyond2q", snapdragon.codename)
    }

    @Test
    fun `streams random-access blocks over sideload-host including trailing block and DONEDONE`() = runTest {
        val pkg = ByteArray(150_000) { ((it * 7) % 251).toByte() } // 3 blocks: 65536 + 65536 + 18928
        val banner = "sideload::\u0000".toByteArray(Charsets.US_ASCII)
        val replies = ArrayDeque(
            listOf(
                AdbWire.encodeHeader(AdbWire.CMD_CNXN, AdbWire.VERSION, 32768, banner) + banner, // peerMaxData=32768
                AdbWire.encodeHeader(AdbWire.CMD_OKAY, 42, 11, ByteArray(0)),
                // Recovery requests block 2 (tail signature check first!)
                AdbWire.encodeHeader(AdbWire.CMD_WRTE, 42, 11, "00000002".toByteArray()) + "00000002".toByteArray(),
                AdbWire.encodeHeader(AdbWire.CMD_OKAY, 42, 11, ByteArray(0)), // ACK for 18928B WRTE
                // Recovery requests block 0 (65536B -> split into 2 x 32768B WRTE frames!)
                AdbWire.encodeHeader(AdbWire.CMD_WRTE, 42, 11, "00000000".toByteArray()) + "00000000".toByteArray(),
                AdbWire.encodeHeader(AdbWire.CMD_OKAY, 42, 11, ByteArray(0)),
                AdbWire.encodeHeader(AdbWire.CMD_OKAY, 42, 11, ByteArray(0)),
                // Recovery finishes with DONEDONE
                AdbWire.encodeHeader(AdbWire.CMD_WRTE, 42, 11, "DONEDONE".toByteArray()) + "DONEDONE".toByteArray(),
            ),
        )
        val wrtePayloads = mutableListOf<ByteArray>()
        var lastCmd = 0
        val transport = object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                if (data.size == 24) {
                    lastCmd = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0)
                } else if (lastCmd == AdbWire.CMD_WRTE) {
                    wrtePayloads.add(data)
                }
                return data.size
            }
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = replies.removeFirst()
        }

        val sideloadClient = AdbSideloadClient(
            transport = transport,
            signToken = { ByteArray(256) },
            getPublicKeyBytes = { "PUB\u0000".toByteArray() },
        )
        val result = sideloadClient.sideload(
            fileSize = pkg.size.toLong(),
            readSlice = { offset, len -> pkg.copyOfRange(offset.toInt(), offset.toInt() + len) },
        )
        assertEquals(SideloadOutcome.AWAITING_VISUAL_STATUS_0, result.outcome)
        assertEquals(2L, result.blocksServed)
        assertEquals(18928 + 65536, result.bytesServed.toInt())
        // First WRTE was unpadded trailing 18928 bytes; next two were 32768 + 32768 respecting peerMaxData!
        assertEquals(listOf(18928, 32768, 32768), wrtePayloads.map { it.size })
        assertArrayEquals(pkg.copyOfRange(131072, 150000), wrtePayloads[0])
    }

    @Test
    fun `encodes AOSP 524-byte ADB RSAPublicKey struct and valid PKCS1v15 SHA1 DigestInfo signature`() {
        val pair = AdbRsaCodec.generateKeyPair()
        val pub = pair.public as java.security.interfaces.RSAPublicKey
        val struct = AdbRsaCodec.encodeAndroidPubkeyStruct(pub)
        assertEquals(524, struct.size)

        val bb = java.nio.ByteBuffer.wrap(struct).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, bb.getInt(0))
        val n0invUnsigned = bb.getInt(4).toLong() and 0xFFFFFFFFL
        val r32 = java.math.BigInteger.ONE.shiftLeft(32)
        val check = pub.modulus.multiply(java.math.BigInteger.valueOf(n0invUnsigned)).negate().mod(r32)
        assertEquals(java.math.BigInteger.ONE, check)
        assertEquals(pub.publicExponent.toInt(), bb.getInt(520))

        val payload = String(AdbRsaCodec.encodeAndroidPubkeyPayload(pub, "test@otg"), Charsets.US_ASCII)
        assertTrue(payload.endsWith(" test@otg\u0000"))

        val token = ByteArray(20) { (it + 1).toByte() }
        val sig = AdbRsaCodec.signAdbToken(pair.private, token)
        assertEquals(256, sig.size)

        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, pub)
        val decrypted = cipher.doFinal(sig)
        assertArrayEquals(AdbRsaCodec.SHA1_DIGEST_INFO_PREFIX + token, decrypted)
    }

    @Test
    fun `BufferedUsbReader enforces wall-clock deadline instead of looping infinitely on empty packets`() = runTest {
        var fakeTime = 10_000L
        val emptyTransport = object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int = data.size
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray {
                fakeTime += 400L
                return ByteArray(0)
            }
        }
        val reader = BufferedUsbReader(emptyTransport, nowMs = { fakeTime })
        val ex = assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { reader.readExact(24, timeoutMs = 1000) }
        }
        assertTrue(ex.message.orEmpty().contains("timed out"))
    }

    @Test
    fun `classifies Fastboot across vendors and Pixel ADB vs Custom Recovery`() {
        val fb = SamsungUsbClassifier.classify(
            UsbDeviceDesc(GOOGLE_VID, 0x4EE0, listOf(UsbInterfaceDesc(0, 0xFF, 0x42, 0x03))),
        )
        assertTrue(fb is SamsungUsbMode.Fastboot)

        val pixelAdb = SamsungUsbClassifier.classify(
            UsbDeviceDesc(GOOGLE_VID, 0x4EE2, listOf(UsbInterfaceDesc(1, 0xFF, 0x42, 0x01))),
        )
        assertTrue(pixelAdb is SamsungUsbMode.Adb)

        val oneplusAdb = SamsungUsbClassifier.classify(
            UsbDeviceDesc(ONEPLUS_VID, 0x9011, listOf(UsbInterfaceDesc(0, 0xFF, 0x42, 0x01))),
        )
        assertTrue(oneplusAdb is SamsungUsbMode.Adb)
    }

    @Test
    fun `FastbootClient inspects vars, flashes allowlisted recovery, and blocks forbidden partitions`() = runTest {
        val image = ByteArray(1024) { (it and 0xFF).toByte() }
        val sent = mutableListOf<String>()
        val replies = ArrayDeque(
            listOf(
                "OKAYshiba".toByteArray(),
                "OKAYyes".toByteArray(),
                "OKAYa".toByteArray(),
                "OKAY0x10000000".toByteArray(),
                "OKAYripcurrent-1.0".toByteArray(),
                "OKAYno".toByteArray(),
                "OKAY12345678".toByteArray(),
                "DATA00000400".toByteArray(),
                "OKAY".toByteArray(),
                "INFOwriting 'vendor_boot'...".toByteArray(),
                "OKAY".toByteArray(),
            ),
        )
        val transport = object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                if (data.size <= 64) sent.add(String(data, Charsets.US_ASCII))
                return data.size
            }
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = replies.removeFirst()
        }

        val fb = FastbootClient(transport)
        val info = fb.inspectDevice()
        assertEquals("shiba", info.product)
        assertEquals(true, info.unlocked)
        assertEquals("a", info.currentSlot)
        assertEquals(0x10000000L, info.maxDownloadSize)

        val report = fb.flashSafePartition("vendor_boot", image)
        assertEquals("vendor_boot", report.partition)
        assertEquals(1024L, report.bytesWritten)
        assertTrue(sent.contains("download:00000400"))
        assertTrue(sent.contains("flash:vendor_boot"))

        assertThrows(FastbootException::class.java) {
            kotlinx.coroutines.runBlocking { fb.flashSafePartition("bootloader", image) }
        }
    }

    @Test
    fun `SparseImageCodec splits oversized raw image, compresses zeros, and round-trip decodes bit-for-bit`() = runTest {
        val raw = ByteArray(160 * 1024 + 137)
        for (i in 0 until 12 * 1024) raw[i] = ((i * 31 + 7) and 0xFF).toByte()
        for (i in 132 * 1024 until raw.size) raw[i] = ((i * 17 + 3) and 0xFF).toByte()

        val chunks = SparseImageCodec.splitToSparseChunks(raw, 32L * 1024L)
        assertTrue(chunks.size >= 2)
        for (c in chunks) {
            assertTrue(SparseImageCodec.isSparseImage(c))
            assertTrue(c.size <= 32 * 1024)
        }
        assertTrue(chunks.sumOf { it.size } < raw.size / 2)
        val decoded = SparseImageCodec.decodeSparseChunks(chunks)
        assertArrayEquals(raw, decoded.copyOfRange(0, raw.size))

        var flashes = 0
        val replies = ArrayDeque<ByteArray>()
        val fb = FastbootClient(object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                val txt = if (data.size <= 64) String(data, Charsets.US_ASCII) else ""
                when {
                    txt.startsWith("download:") -> replies.addLast("DATA${txt.removePrefix("download:")}".toByteArray())
                    txt.startsWith("flash:") -> { flashes++; replies.addLast("OKAY".toByteArray()) }
                    else -> replies.addLast("OKAY".toByteArray())
                }
                return data.size
            }
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = replies.removeFirstOrNull() ?: "OKAY".toByteArray()
        })
        val rep = fb.flashSafePartition("vendor_boot", raw, maxDownloadSizeBytes = 32L * 1024L)
        assertEquals(raw.size.toLong(), rep.bytesWritten)
        assertEquals(chunks.size, flashes)
    }
}
