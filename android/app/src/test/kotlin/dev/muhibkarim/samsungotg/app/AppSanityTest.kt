package dev.muhibkarim.samsungotg.app

import dev.muhibkarim.samsungotg.app.ui.DemoHardware
import dev.muhibkarim.samsungotg.catalog.PreFlightContext
import dev.muhibkarim.samsungotg.catalog.PreFlightSafetyEngine
import dev.muhibkarim.samsungotg.catalog.VisualConfirmations
import dev.muhibkarim.samsungotg.loke.LokeControlledWriter
import dev.muhibkarim.samsungotg.loke.LokeReadOnlyClient
import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class AppSanityTest {
    @Test
    fun demoHardwareCompletesDvifHandshakePitDumpAndDryRunRecoveryFlash() = runTest {
        val client = LokeReadOnlyClient(DemoHardware.createLokeTransport(), sessionSetupDelayMs = 0L)
        val dvif = client.queryDeviceInfoOptional()
        assertEquals("SM-G975F", dvif?.model)
        client.handshake()
        val sess = client.beginSession()
        assertEquals(3, sess.protocolVersion)
        val dump = client.dumpPit()
        assertEquals(DemoHardware.s10PlusEntries.size, dump.parsed.entries.size)
        val rec = dump.parsed.entries.first { it.partitionName == "RECOVERY" }
        assertEquals(16512L * 4096L, rec.partitionSizeBytes)
        client.endSession(false)

        val img = ByteArray(8192) { 0x33 }
        val sha = SamsungSafetyValidator.sha256Hex(img)
        val writer = LokeControlledWriter(DemoHardware.createLokeTransport(), sessionSetupDelayMs = 0L)
        val dry = writer.flashAllowedPartition(sess, dump.parsed, "RECOVERY", img, sha, dryRun = true)
        assertTrue(dry.dryRun)
        assertEquals("RECOVERY", dry.partitionName)
    }

    @Test
    fun safetyEngineEvaluatesDemoProfileAndCatalog() {
        val os = DemoHardware.fallbackDemoCatalog.first()
        val report = PreFlightSafetyEngine.evaluate(
            PreFlightContext(
                device = DemoHardware.demoProfile,
                selectedOs = os,
                hostBatteryPercent = 85,
                hostFreeStorageGb = 30.0,
                recoveryVerifiedSha256 = true,
                otaZipVerifiedSha256 = true,
                visual = VisualConfirmations(
                    confirmedKgChecking = true,
                    confirmedOemLockOff = true,
                    confirmedFrpLockOff = true,
                    confirmedKnoxAndWipeConsent = true,
                ),
            ),
        )
        assertTrue(report.canFlashRecovery)
        assertTrue(report.canStartSideload)
    }
}
