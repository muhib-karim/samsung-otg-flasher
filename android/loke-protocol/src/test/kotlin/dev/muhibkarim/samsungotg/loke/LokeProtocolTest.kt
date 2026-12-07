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

    @Test
    fun `matches golden Odin Loke packets and PIT roundtrip`() {
        assertEquals("4f44494e", LokePackets.HANDSHAKE_REQUEST.toHex())
        assertEquals("4c4f4b45", LokePackets.HANDSHAKE_EXPECTED.toHex())
        assertEquals("6400000000000000", LokePackets.encodeBeginSession().toHex(8))
        assertEquals("6500000001000000", LokePackets.encodePitDumpRequest().toHex(8))
        assertEquals("650000000200000003000000", LokePackets.encodePitPartRequest(3).toHex(12))
        assertEquals("6700000001000000", LokePackets.encodeEndSession(true).toHex(8))

        val entries = listOf(
            PitEntry(0, 8, 1, 5, 1, 1024, 16384, partitionName = "BOOT", flashFilename = "boot.img"),
            PitEntry(0, 8, 2, 5, 1, 17408, 20480, partitionName = "RECOVERY", flashFilename = "recovery.img"),
        )
        val raw = PitCodec.buildSyntheticPit(entries)
        assertEquals("76983412", raw.toHex(4))
        val parsed = PitCodec.parsePit(raw)
        assertEquals(2, parsed.entries.size)
        assertEquals("RECOVERY", parsed.entries[1].partitionName)
    }

    @Test
    fun `executes read-only handshake and multi-chunk PIT dump over mock transport`() = runTest {
        val pit = PitCodec.buildSyntheticPit(
            (1..4).map { i ->
                PitEntry(0, 8, i, 5, 1, i * 1024L, 8192L, partitionName = "PART$i", flashFilename = "part$i.img")
            },
        )
        val sizeResp = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, 0x65).putInt(4, pit.size).array()

        val replies = ArrayDeque(
            listOf(
                "4c4f4b45".fromHex(),
                "6400000000000300".fromHex(),
                sizeResp,
                pit.copyOfRange(0, 500),
                pit.copyOfRange(500, pit.size),
                "6500000000000000".fromHex(),
                "6700000000000000".fromHex(),
            ),
        )
        val transport = object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int = data.size
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = replies.removeFirst()
        }

        val client = LokeReadOnlyClient(transport)
        client.handshake()
        assertEquals(3, client.beginSession().protocolVersion)
        val dump = client.dumpPit()
        assertEquals(4, dump.parsed.entries.size)
        client.endSession(false)
    }

    @Test
    fun `enforces Samsung anti-rollback binary revision and model prefix`() {
        assertTrue(SamsungSafetyValidator.validateAntiRollback("G975FXXSGHWC1", "G975FXXSGHWC2").safe)
        assertFalse(SamsungSafetyValidator.validateAntiRollback("G975FXXSGHWC1", "G975FXXSFHVA1").safe)
        assertFalse(SamsungSafetyValidator.validateAntiRollback("G975FXXSGHWC1", "G975U1UESGHWC1").safe)
    }
}
