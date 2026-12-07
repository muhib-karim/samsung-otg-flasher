package dev.muhibkarim.samsungotg.app

import dev.muhibkarim.samsungotg.app.ui.DemoHardware
import dev.muhibkarim.samsungotg.loke.LokeReadOnlyClient
import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AppSanityTest {
    @Test
    fun demoHardwareCompletesReadOnlyLokePitDump() = runTest {
        val client = LokeReadOnlyClient(DemoHardware.createLokeTransport())
        client.handshake()
        assertEquals(3, client.beginSession().protocolVersion)
        val dump = client.dumpPit()
        assertEquals(DemoHardware.s10PlusEntries.size, dump.parsed.entries.size)
        assertTrue(dump.parsed.entries.any { it.partitionName == "RECOVERY" })
        client.endSession(false)
    }

    @Test
    fun antiRollbackBlocksDowngrade() {
        assertTrue(SamsungSafetyValidator.validateAntiRollback("G975FXXSGHWC1", "G975FXXSGHWC2").safe)
        assertFalse(SamsungSafetyValidator.validateAntiRollback("G975FXXSGHWC1", "G975FXXSFHVA1").safe)
    }
}
