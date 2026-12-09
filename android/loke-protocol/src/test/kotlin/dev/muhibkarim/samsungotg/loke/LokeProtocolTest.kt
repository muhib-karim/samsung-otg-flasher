package dev.muhibkarim.samsungotg.loke

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LokeProtocolTest {
    private fun ByteArray.toHex(len: Int = size): String =
        take(len).joinToString("") { "%02x".format(it) }

    private fun String.fromHex(): ByteArray =
        chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun resp(type: Int, value: Int): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0, type).putInt(4, value).array()

    @Test
    fun `matches golden Odin Loke packets and true UFS 4096B PIT capacity`() {
        assertEquals("4f44494e", LokePackets.HANDSHAKE_REQUEST.toHex())
        assertEquals("4c4f4b45", LokePackets.HANDSHAKE_EXPECTED.toHex())
        assertEquals("6400000000000000", LokePackets.encodeBeginSession().toHex(8))
        assertEquals("640000000000000005000000", LokePackets.encodeBeginSession(0x05).toHex(12))
        assertEquals("6500000001000000", LokePackets.encodePitDumpRequest().toHex(8))
        assertEquals("650000000200000003000000", LokePackets.encodePitPartRequest(3).toHex(12))
        assertEquals("6700000001000000", LokePackets.encodeEndSession(true).toHex(8))

        // Verify 128 KiB slice alignment and u64 TotalBytes (>4 GiB)
        assertEquals(0x20000, LokePackets.alignSliceSize(1))
        assertEquals(0x20000, LokePackets.alignSliceSize(50_000))
        assertEquals(0x20000, LokePackets.alignSliceSize(0x20000))
        assertEquals(0x40000, LokePackets.alignSliceSize(0x20001))
        val bigTotal = 5_368_709_120L // 5 GiB
        val totalPkt = ByteBuffer.wrap(LokePackets.encodeTotalBytes(bigTotal)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x64, totalPkt.getInt(0))
        assertEquals(0x02, totalPkt.getInt(4))
        assertEquals(bigTotal, totalPkt.getLong(8))

        // UFS (deviceType=8) uses 4096B sectors; start_block=0 must NOT zero out capacity!
        val entries = listOf(
            PitEntry(0, 8, 1, 5, 1, 0, 2048, partitionName = "BOTA0", flashFilename = "bota0.bin"),
            PitEntry(0, 8, 11, 5, 1, 46592, 16512, partitionName = "RECOVERY", flashFilename = "recovery.img"),
        )
        val raw = PitCodec.buildSyntheticPit(entries)
        assertEquals("76983412", raw.toHex(4))
        val parsed = PitCodec.parsePit(raw)
        assertEquals(2048L * 4096L, parsed.entries[0].partitionSizeBytes)
        assertEquals(16512L * 4096L, parsed.entries[1].partitionSizeBytes)
    }

    @Test
    fun `drains stale DVIF FAILunknown command FIFO and completes PIT dump with Gadget Serial ZLP`() = runTest {
        val pit = PitCodec.buildSyntheticPit(
            (1..4).map { i ->
                PitEntry(0, 8, i, 5, 1, i * 1024L, 8192L, partitionName = "PART$i", flashFilename = "part$i.img")
            },
        )
        val replies = ArrayDeque(
            listOf(
                "FAILunknown command".toByteArray(Charsets.US_ASCII), // stale FIFO from DVIF
                ByteArray(0), // ZLP-IN retry test
                "4c4f4b45".fromHex(),
                "6400000000800300".fromHex(), // v3 + LZ4 flag (0x8000)
                resp(0x65, pit.size),
                pit.copyOfRange(0, 500),
                pit.copyOfRange(500, pit.size),
                resp(0x65, 0),
                resp(0x67, 0),
            ),
        )
        var zlpCount = 0
        val transport = object : UsbBulkTransport {
            override val requiresControlZlp: Boolean = true
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int = data.size
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = replies.removeFirst()
            override suspend fun sendZlp(timeoutMs: Int) { zlpCount++ }
        }

        val client = LokeReadOnlyClient(transport, sessionSetupDelayMs = 0L)
        client.handshake()
        val sess = client.beginSession()
        assertEquals(3, sess.protocolVersion)
        assertTrue(sess.lz4Supported)
        val dump = client.dumpPit()
        assertEquals(4, dump.parsed.entries.size)
        client.endSession(false)
        assertTrue(zlpCount >= 5)
    }

    @Test
    fun `flashes allowlisted RECOVERY with exact 0x66 wire framing and blocks SBOOT or overflow`() = runTest {
        val image = ByteArray(150_000) { (it % 251).toByte() } // >128KiB, <1MiB -> aligned slice = 256KiB (0x40000)
        val sha = SamsungSafetyValidator.sha256Hex(image)
        val pit = PitData(
            magic = PitCodec.PIT_MAGIC,
            entryCount = 2,
            unknown1 = 0,
            unknown2 = 0,
            entries = listOf(
                PitEntry(0, 8, 11, 5, 1, 46592, 64, partitionName = "RECOVERY", flashFilename = "recovery.img"), // 64*4096=262144B
                PitEntry(0, 8, 1, 5, 1, 0, 1024, partitionName = "SBOOT", flashFilename = "sboot.bin"),
            ),
        )

        val zlpPositions = mutableListOf<String>()
        val sentPackets = mutableListOf<ByteArray>()
        val replies = ArrayDeque(
            listOf(
                resp(0x64, 0), // PacketSize ACK
                resp(0x64, 0), // TotalBytes ACK
                resp(0x66, 0), // Flash Start ACK
                resp(0x66, 0), // Slice header ACK
                resp(0x00, 0), // Chunk 0 ACK (1 MiB packet covers 256 KiB aligned slice!)
                resp(0x66, 0), // SliceCommit End ACK
            ),
        )
        val transport = object : UsbBulkTransport {
            override val requiresControlZlp: Boolean = true
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                sentPackets.add(data)
                zlpPositions.add(if (data.size == 1024) "CTRL" else "DATA:${data.size}")
                return data.size
            }
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = replies.removeFirst()
            override suspend fun sendZlp(timeoutMs: Int) { zlpPositions.add("ZLP") }
        }

        val writer = LokeControlledWriter(transport, sessionSetupDelayMs = 0L)
        val sess = LokeSessionInfo(protocolVersion = 3, rawResult = 0x00038000)

        // 1. Hard denylist blocks SBOOT
        val denyEx = try {
            writer.flashAllowedPartition(sess, pit, "SBOOT", image, sha)
            throw AssertionError("Expected SBOOT to be denylisted")
        } catch (e: LokeProtocolException) {
            e
        }
        assertEquals("PARTITION_DENYLISTED", denyEx.code)

        // 2. Overflow guard blocks image > 64*4096 (262144B)
        val huge = ByteArray(300_000) { 0x42 }
        val overEx = try {
            writer.flashAllowedPartition(sess, pit, "RECOVERY", huge, SamsungSafetyValidator.sha256Hex(huge))
            throw AssertionError("Expected RECOVERY overflow to be rejected")
        } catch (e: LokeProtocolException) {
            e
        }
        assertEquals("PARTITION_OVERFLOW", overEx.code)

        // 3. Valid RECOVERY flash executes with ZLP after control packets and NO ZLP after data chunk
        val report = writer.flashAllowedPartition(sess, pit, "RECOVERY", image, sha)
        assertEquals("RECOVERY", report.partitionName)
        assertEquals(150_000L, report.bytesWritten)
        assertEquals(1, report.slicesCommitted)
        // Verify ZLP never immediately follows DATA
        for (i in 0 until zlpPositions.size - 1) {
            if (zlpPositions[i].startsWith("DATA:")) {
                assertNotEquals("ZLP", zlpPositions[i + 1], "Must NOT send ZLP after raw data chunk")
            }
        }
        // Verify SliceCommit (last packet) carries UNALIGNED byte count 150000 and partitionId=11, eof=1
        val endPkt = ByteBuffer.wrap(sentPackets.last()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x66, endPkt.getInt(0))
        assertEquals(0x03, endPkt.getInt(4))
        assertEquals(0, endPkt.getInt(8)) // Unified magic
        assertEquals(150_000, endPkt.getInt(12))
        assertEquals(11, endPkt.getInt(24))
        assertEquals(1, endPkt.getInt(28))

        // 4. Verify endSession(reboot=true) ALWAYS sends (0x67, 0x00) CloseConnection BEFORE (0x67, 0x01) RebootDevice!
        replies.add(resp(0x67, 0))
        val endStartIdx = sentPackets.size
        writer.endSession(rebootDevice = true)
        assertEquals(2, sentPackets.size - endStartIdx)
        val closePkt = ByteBuffer.wrap(sentPackets[endStartIdx]).order(ByteOrder.LITTLE_ENDIAN)
        val rebootPkt = ByteBuffer.wrap(sentPackets[endStartIdx + 1]).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x67, closePkt.getInt(0))
        assertEquals(0x00, closePkt.getInt(4))
        assertEquals(0x67, rebootPkt.getInt(0))
        assertEquals(0x01, rebootPkt.getInt(4))
    }

    @Test
    fun `enforces anti-rollback with SM- normalization, Android 12 baseline, and HOME_CSC blocker`() {
        assertTrue(SamsungSafetyValidator.validateAntiRollback("G975FXXSGHWC1", "G975FXXSGHWC2").safe)
        assertTrue(SamsungSafetyValidator.validateAntiRollback("SM-G975FXXSGHWC1", "G975FXXSGHWC2").safe)
        assertFalse(SamsungSafetyValidator.validateAntiRollback("G975FXXSGHWC1", "G975FXXSFHVA1").safe)
        assertFalse(SamsungSafetyValidator.validateAntiRollback("G975FXXSGHWC1", "G975NXXSGHWC1").safe)

        assertTrue(SamsungSafetyValidator.validateAndroid12FirmwareBaseline("12", "G975FXXSGHWC1", "beyond2lte").meetsBaseline)
        assertFalse(SamsungSafetyValidator.validateAndroid12FirmwareBaseline("11", "G975FXXS9EUB1", "beyond2lte").meetsBaseline)

        assertFalse(
            SamsungSafetyValidator.validateStockRestorePackage(
                listOf("BL_G975F.tar.md5", "AP_G975F.tar.md5", "HOME_CSC_OXM.tar.md5"),
                revertingFromCustomOs = true,
            ).safe,
        )
        assertTrue(
            SamsungSafetyValidator.validateStockRestorePackage(
                listOf("BL_G975F.tar.md5", "AP_G975F.tar.md5", "CSC_OXM.tar.md5"),
                revertingFromCustomOs = true,
            ).safe,
        )
    }
}
