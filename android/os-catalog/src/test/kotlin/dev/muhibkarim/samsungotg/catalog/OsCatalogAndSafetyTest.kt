package dev.muhibkarim.samsungotg.catalog

import dev.muhibkarim.samsungotg.modeswitcher.InspectedDeviceProfile
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class OsCatalogAndSafetyTest {

    @Test
    fun `parses LineageOS v2, sorts eOS Android 15 ahead of Android 13, parses crDroid and Samsung FOTA`() {
        val lineageJson = """
            [
              {
                "version": "23.2",
                "date": "2026-12-05",
                "type": "nightly",
                "files": [
                  {"filename": "lineage-23.2-20261205-nightly-beyond2lte-signed.zip", "size": 1174840699, "sha256": "1e638946", "url": "https://mirrorbits.lineageos.org/full/beyond2lte/20261205/lineage.zip"},
                  {"filename": "recovery.img", "size": 67633152, "sha256": "0480749e", "url": "https://mirrorbits.lineageos.org/full/beyond2lte/20261205/recovery.img"}
                ]
              }
            ]
        """.trimIndent()
        val lin = OsCatalogParsers.parseLineageV2("beyond2lte", lineageJson)
        assertEquals(1, lin.size)
        assertEquals(16, lin[0].androidVersion)
        assertEquals(OsTier.TIER_1_VERIFIED, lin[0].tier)
        assertEquals("recovery.img", lin[0].recoveryArtifact?.filename)

        // Regression test: /e/OS builds[0] is Android 13 with a NEWER timestamp than builds[1] (Android 15)!
        val eosJson = """
            {
              "device": "beyond2lte",
              "builds": [
                {
                  "version": "4.5.1",
                  "android_version": 13,
                  "type": "community",
                  "date": "2026-11-20",
                  "datetime": 1795168572,
                  "files": [
                    {"ftype": "OTA", "filename": "e-4.5.1-t.zip", "url": "https://images.ecloud.global/a13.zip", "size": 1451567153, "sha256": "aaa"},
                    {"ftype": "recovery", "filename": "recovery-e-4.5.1-t.img", "url": "https://images.ecloud.global/a13.img", "size": 67633152, "sha256": "bbb"}
                  ]
                },
                {
                  "version": "4.5.1",
                  "android_version": 15,
                  "type": "community",
                  "date": "2026-11-18",
                  "datetime": 1795035447,
                  "files": [
                    {"ftype": "OTA", "filename": "e-4.5.1-a15.zip", "url": "https://images.ecloud.global/a15.zip", "size": 1550000000, "sha256": "ccc"},
                    {"ftype": "recovery", "filename": "recovery-e-4.5.1-a15.img", "url": "https://images.ecloud.global/a15.img", "size": 67633152, "sha256": "ddd"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val eos = OsCatalogParsers.parseEosV2("beyond2lte", eosJson)
        assertEquals(2, eos.size)
        assertEquals(15, eos[0].androidVersion, "Android 15 must ALWAYS sort ahead of Android 13!")
        assertEquals(13, eos[1].androidVersion)

        val fotaXml = """
            <?xml version="1.0" encoding="UTF-8" ?>
            <versioninfo><firmware><model>SM-G975F</model><cc>XSA</cc>
            <version><latest o='12'>G975FXXSGHWC1/G975FOXMGHWA3/G975FXXSGHWB3</latest></version>
            </firmware></versioninfo>
        """.trimIndent()
        val stock = OsCatalogParsers.parseSamsungFotaXml("SM-G975F", "XSA", fotaXml)
        assertNotNull(stock)
        assertEquals(OsTier.STOCK_RECOVERY_ANCHOR, stock!!.tier)
        assertEquals("G975F", stock.modelFilter)
        assertEquals(16, stock.requiredHostStorageGb)
    }

    @Test
    fun `9-gate safety engine blocks unsafe conditions and unlocks only when all gates pass`() {
        val sampleOs = OsCatalogEntry(
            id = "lineage-beyond2lte-23.2",
            provider = "LineageOS",
            title = "LineageOS 23.2",
            version = "23.2",
            androidVersion = 16,
            releaseDate = "2026-12-05",
            codename = "beyond2lte",
            tier = OsTier.TIER_1_VERIFIED,
            summary = "Test",
            recoveryArtifact = OsArtifact(ArtifactRole.RECOVERY_IMAGE, "recovery.img", "https://ex/rec.img", 67_000_000L, "abc"),
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, "lineage.zip", "https://ex/os.zip", 1_170_000_000L, "def"),
        )

        val unsafeDevice = InspectedDeviceProfile(
            codename = "beyond2lte",
            model = "SM-G975F",
            bootloaderVersion = "G975FXXS9EUB1",
            androidRelease = "11", // Fails A12 baseline!
            salesCode = "XSA",
            flashLocked = true, // Locked!
            knoxWarrantyBit = 0,
            batteryPercent = 35, // < 50%!
            detectedAccountsCount = 2, // FRP risk!
            hasDeviceOwner = false,
            isCustomOs = false,
            deviceBanner = "device::beyond2lte",
        )
        val blocked = PreFlightSafetyEngine.evaluate(
            PreFlightContext(unsafeDevice, sampleOs, hostBatteryPercent = 80, hostFreeStorageGb = 20.0, recoveryVerifiedSha256 = false, otaZipVerifiedSha256 = false),
        )
        assertFalse(blocked.canFlashRecovery)
        assertFalse(blocked.canStartSideload)
        assertTrue(blocked.blockingReasons.any { it.contains("Android 12") })
        assertTrue(blocked.blockingReasons.any { it.contains("locked", ignoreCase = true) })
        assertTrue(blocked.blockingReasons.any { it.contains("account", ignoreCase = true) })
        assertTrue(blocked.blockingReasons.any { it.contains("35%") })

        val readyDevice = unsafeDevice.copy(
            bootloaderVersion = "G975FXXSGHWC1",
            androidRelease = "12",
            flashLocked = false,
            batteryPercent = 84,
            detectedAccountsCount = 0,
            inspectedViaAdb = true,
        )
        // ADB-verified unlocked phone only needs the single erase confirmation — NO redundant Download Mode checkboxes!
        val awaitingConsent = PreFlightSafetyEngine.evaluate(
            PreFlightContext(readyDevice, sampleOs, hostBatteryPercent = 35, hostFreeStorageGb = 40.0, recoveryVerifiedSha256 = true, otaZipVerifiedSha256 = true),
        )
        assertFalse(awaitingConsent.canFlashRecovery)
        assertFalse(awaitingConsent.requiresDownloadModeVisualCheck)
        assertEquals(1, awaitingConsent.gates.count { it.status == GateStatus.REQUIRES_VISUAL })

        // Passes cleanly at 35% host battery with ONLY single erase consent!
        val greenAdb = PreFlightSafetyEngine.evaluate(
            PreFlightContext(
                readyDevice,
                sampleOs,
                hostBatteryPercent = 35,
                hostFreeStorageGb = 40.0,
                recoveryVerifiedSha256 = true,
                otaZipVerifiedSha256 = true,
                visual = VisualConfirmations(confirmedKnoxAndWipeConsent = true),
            ),
        )
        assertTrue(greenAdb.canFlashRecovery)
        assertTrue(greenAdb.canStartSideload)
        assertTrue(greenAdb.blockingReasons.isEmpty())

        // Direct Download Mode connect (no ADB) still enforces Samsung visual KG/OEM/FRP check!
        val directDlDevice = readyDevice.copy(flashLocked = null, inspectedViaAdb = false)
        val dlNeedsVisual = PreFlightSafetyEngine.evaluate(
            PreFlightContext(
                directDlDevice,
                sampleOs,
                hostBatteryPercent = 35,
                hostFreeStorageGb = 40.0,
                recoveryVerifiedSha256 = true,
                otaZipVerifiedSha256 = true,
                visual = VisualConfirmations(confirmedKnoxAndWipeConsent = true),
            ),
        )
        assertTrue(dlNeedsVisual.requiresDownloadModeVisualCheck)
        assertFalse(dlNeedsVisual.canFlashRecovery)

        // Universal Fastboot device (Google Pixel 8 `shiba`) works with ZERO Samsung checks & vendor_boot.img!
        val pixelOs = OsCatalogParsers.parseLineageV2(
            "shiba",
            """[{"version":"23.2","date":"2026-12-05","files":[{"filename":"vendor_boot.img","size":67108864,"sha256":"aaa","url":"https://mirrorbits.lineageos.org/vendor_boot.img"},{"filename":"lineage-23.2-shiba.zip","size":1200000000,"sha256":"bbb","url":"https://mirrorbits.lineageos.org/lineage-23.2-shiba.zip"}]}]""",
        ).first()
        assertEquals("vendor_boot", pixelOs.recoveryArtifact?.targetPartition)
        assertFalse(pixelOs.requiresAndroid12Baseline)
        val pixel = InspectedDeviceProfile(
            codename = "shiba",
            model = "Pixel 8",
            manufacturer = "Google",
            bootloaderVersion = "ripcurrent-1.0",
            androidRelease = "15",
            salesCode = "",
            flashLocked = false,
            knoxWarrantyBit = null,
            batteryPercent = 45,
            detectedAccountsCount = 0,
            hasDeviceOwner = false,
            isCustomOs = false,
            isAbDevice = true,
            deviceBanner = "device::shiba",
        )
        val pixelGreen = PreFlightSafetyEngine.evaluate(
            PreFlightContext(
                pixel,
                pixelOs,
                hostBatteryPercent = 25,
                hostFreeStorageGb = 20.0,
                recoveryVerifiedSha256 = true,
                otaZipVerifiedSha256 = true,
                visual = VisualConfirmations(confirmedKnoxAndWipeConsent = true),
            ),
        )
        assertTrue(pixelGreen.canFlashRecovery)
        assertFalse(pixelGreen.requiresDownloadModeVisualCheck)

        // North American locked Snapdragon Samsung (SM-G975U / beyond2q) is cleanly blocked with clear explanation!
        val usSnapdragon = DeviceRegistry.resolve("beyond2q", "SM-G975U", "samsung")
        assertTrue(usSnapdragon.isLockedCarrierVariant)
        assertEquals(SamsungButtonStyle.VOL_UP_VOL_DOWN, DeviceRegistry.resolve("a52sxq", "SM-A528B", "samsung").samsungButtonStyle)
    }

    @Test
    fun `TransferEtaTracker calculates accurate speed and remaining ETA`() {
        var now = 1000L
        val tracker = TransferEtaTracker(totalBytes = 100_000_000L, nowMs = { now })
        val s0 = tracker.update(0L)
        assertEquals(0, s0.percent)
        now = 3000L // 2.0 seconds elapsed
        val s1 = tracker.update(20_000_000L) // 10 MB/s -> 80 MB left = 8s ETA
        assertEquals(20, s1.percent)
        assertEquals(8L, s1.etaSeconds)
        assertEquals("8s", s1.formatEta())
        assertTrue(s1.formatSpeed().contains("MB/s"))
        // Also supports dynamic Content-Length total override
        val s2 = tracker.update(20_000_000L, overrideTotalBytes = 40_000_000L)
        assertEquals(50, s2.percent)
        assertEquals(2L, s2.etaSeconds)
    }

    @Test
    fun `AppUpdateChecker compares semantic versions and parses GitHub release APK + SHA256`() {
        assertTrue(AppUpdateChecker.isNewerVersion("0.2.5", "v0.2.6"))
        assertTrue(AppUpdateChecker.isNewerVersion("0.2.9", "v0.2.10"))
        assertTrue(AppUpdateChecker.isNewerVersion("0.2.9", "v0.3.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("0.2.6", "v0.2.6"))
        assertFalse(AppUpdateChecker.isNewerVersion("0.2.7", "v0.2.6"))

        val fakeRelease = """
            {
              "tag_name": "v0.2.7",
              "html_url": "https://github.com/muhib-karim/samsung-otg-flasher/releases/tag/v0.2.7",
              "body": "In-app update test",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "samsung-otg-flasher-v0.2.7.apk",
                  "size": 6700000,
                  "browser_download_url": "https://github.com/muhib-karim/samsung-otg-flasher/releases/download/v0.2.7/samsung-otg-flasher-v0.2.7.apk"
                },
                {
                  "name": "samsung-otg-flasher-v0.2.7.apk.sha256",
                  "size": 97,
                  "browser_download_url": "https://github.com/muhib-karim/samsung-otg-flasher/releases/download/v0.2.7/samsung-otg-flasher-v0.2.7.apk.sha256"
                }
              ]
            }
        """.trimIndent()
        val parsed = AppUpdateChecker.parseLatestReleaseJson(fakeRelease)
        assertNotNull(parsed)
        assertEquals("v0.2.7", parsed!!.tagName)
        assertEquals("0.2.7", parsed.versionName)
        assertEquals("samsung-otg-flasher-v0.2.7.apk", parsed.apkName)
        assertEquals(6700000L, parsed.apkSizeBytes)
        assertTrue(parsed.sha256Url!!.endsWith(".apk.sha256"))

        val sha = AppUpdateChecker.parseSha256Text("5ebd47e411613aae8588bd39a253a6828ff67481134e7a96b4aa89d29f39aee2  samsung-otg-flasher-v0.2.5.apk\n")
        assertEquals("5ebd47e411613aae8588bd39a253a6828ff67481134e7a96b4aa89d29f39aee2", sha)
        assertNull(AppUpdateChecker.parseSha256Text("not-a-sha"))
    }

    @Test
    fun `MirrorFailover extracts unique HTTPS mirrors from MirrorBits HTML and skips failed hosts`() {
        val sampleHtml = """
            <ul>
              <li><a href="https://mirrors.ocf.berkeley.edu/lineageos/full/beyond2lte/20261205/recovery.img">berkeley</a></li>
              <li><a href="https://mirror.accum.se/mirror/lineageos/full/beyond2lte/20261205/recovery.img">accum-1</a></li>
              <li><a href="https://mirror.accum.se/mirror/lineageos/full/beyond2lte/20261205/recovery.img">accum-dup</a></li>
              <li><a href="http://insecure.example.com/recovery.img">http-ignored</a></li>
              <li><a href="https://ftp.fau.de/lineageos/full/beyond2lte/20261205/recovery.img">fau</a></li>
              <li><a href="https://mirrorbits.lineageos.org/full/beyond2lte/20261205/recovery.img">self</a></li>
            </ul>
        """.trimIndent()
        val parsed = MirrorFailover.parseMirrorBitsHtml(sampleHtml, "recovery.img")
        assertEquals(3, parsed.size)
        assertTrue(parsed[0].contains("mirrors.ocf.berkeley.edu"))
        assertTrue(parsed[1].contains("mirror.accum.se"))
        assertTrue(parsed[2].contains("ftp.fau.de"))

        val filtered = MirrorFailover.buildCandidateUrls(
            primaryUrl = "https://mirrorbits.lineageos.org/full/beyond2lte/20261205/recovery.img",
            mirrorListUrls = parsed,
            failedHosts = setOf("mirrors.ocf.berkeley.edu"),
        )
        assertEquals(3, filtered.size)
        assertFalse(filtered.any { it.contains("berkeley.edu") })
        assertTrue(filtered[1].contains("mirror.accum.se"))
    }
}
