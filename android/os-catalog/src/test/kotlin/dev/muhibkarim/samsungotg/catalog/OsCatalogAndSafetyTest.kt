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
              "html_url": "https://github.com/muhib-karim/universal-android-flasher/releases/tag/v0.2.7",
              "body": "In-app update test",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "universal-android-flasher-v0.2.7.apk",
                  "size": 6700000,
                  "browser_download_url": "https://github.com/muhib-karim/universal-android-flasher/releases/download/v0.2.7/universal-android-flasher-v0.2.7.apk"
                },
                {
                  "name": "universal-android-flasher-v0.2.7.apk.sha256",
                  "size": 97,
                  "browser_download_url": "https://github.com/muhib-karim/universal-android-flasher/releases/download/v0.2.7/universal-android-flasher-v0.2.7.apk.sha256"
                }
              ]
            }
        """.trimIndent()
        val parsed = AppUpdateChecker.parseLatestReleaseJson(fakeRelease)
        assertNotNull(parsed)
        assertEquals("v0.2.7", parsed!!.tagName)
        assertEquals("0.2.7", parsed.versionName)
        assertEquals("universal-android-flasher-v0.2.7.apk", parsed.apkName)
        assertEquals(6700000L, parsed.apkSizeBytes)
        assertTrue(parsed.sha256Url!!.endsWith(".apk.sha256"))

        val sha = AppUpdateChecker.parseSha256Text("5ebd47e411613aae8588bd39a253a6828ff67481134e7a96b4aa89d29f39aee2  universal-android-flasher-v0.2.5.apk\n")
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

    @Test
    fun `parses LineageOS for microG, Evolution X, PixelOS, GrapheneOS and regional vendor rules`() {
        val microgJson = """
            [
              {"name":"lineage-23.2-20261122-microG-beyond2lte-recovery.img","size":67633152},
              {"name":"lineage-23.2-20261122-microG-beyond2lte-recovery.img.sha256sum","size":115},
              {"name":"lineage-23.2-20261122-microG-beyond2lte.zip","size":1269256933},
              {"name":"lineage-23.2-20261122-microG-beyond2lte.zip.sha256sum","size":106}
            ]
        """.trimIndent()
        val (mgEntries, shaFiles) = OsCatalogParsers.parseLineageMicroG("beyond2lte", microgJson)
        assertEquals(1, mgEntries.size)
        assertEquals(2, shaFiles.size)
        assertEquals(GappsPolicy.BUILT_IN_MICROG, mgEntries[0].gappsPolicy)
        assertEquals(16, mgEntries[0].androidVersion)

        val (mgVerified, _) = OsCatalogParsers.parseLineageMicroG(
            "beyond2lte",
            microgJson,
            mapOf(
                "lineage-23.2-20261122-microG-beyond2lte-recovery.img" to "a".repeat(64),
                "lineage-23.2-20261122-microG-beyond2lte.zip" to "b".repeat(64),
            ),
        )
        assertEquals(OsTier.TIER_1_VERIFIED, mgVerified[0].tier)

        val evoXJson = """
            {"response":[{"currently_maintained":true,"filename":"EvolutionX-16.0-20260917-beyond2lte-11.11-Official.zip","download":"https://cdn.evolution-x.org/beyond2lte/16/EvolutionX-16.0-20260917-beyond2lte-11.11-Official.zip/download","sha256":"0cdd","size":3059834400,"version":"11.11","timestamp":1789624000,"initial_installation_images":["recovery"]}]}
        """.trimIndent()
        val evoX = OsCatalogParsers.parseEvolutionX("beyond2lte", 16, evoXJson)
        assertEquals(1, evoX.size)
        assertEquals(GappsPolicy.INCLUDED_GAPPS, evoX[0].gappsPolicy)
        assertEquals("https://cdn.evolution-x.org/beyond2lte/16/recovery.img", evoX[0].recoveryArtifact?.url)
        assertFalse(evoX[0].archived)

        val pixelOsJson = """{"active":false,"version":"fourteen","last_updated":"19 October 2024","download_link":"https://sourceforge.net/projects/pixelos-releases/files/fourteen/beyond2lte/"}"""
        val pos = OsCatalogParsers.parsePixelOs("beyond2lte", pixelOsJson)
        assertEquals(1, pos.size)
        assertTrue(pos[0].archived)
        assertEquals(14, pos[0].androidVersion)
        assertEquals(GappsPolicy.INCLUDED_GAPPS, pos[0].gappsPolicy)

        val graphene = OsCatalogParsers.parseGrapheneOsChannel("shiba", "2026120600 1796535492 shiba stable")
        assertEquals(1, graphene.size)
        assertEquals(GappsPolicy.SANDBOXED_GPLAY, graphene[0].gappsPolicy)
        assertTrue(graphene[0].otaZipArtifact!!.url.contains("shiba-ota_update-2026120600.zip"))

        // Regional & vendor guards: Japan Samsung carrier lock, HK Snapdragon warning, Xiaomi wait, One UI 8 stock lockdown
        assertTrue(DeviceRegistry.resolve("beyond2q", "SC-04L", "samsung").isLockedCarrierVariant)
        assertTrue(DeviceRegistry.resolve("beyond2q", "SM-G975J", "samsung").isLockedCarrierVariant)
        val hkSnap = DeviceRegistry.resolve("beyond2qlte", "SM-G9750", "samsung")
        assertFalse(hkSnap.isLockedCarrierVariant)
        assertTrue(hkSnap.isChinaHkSnapdragonSamsung)
        assertEquals(UnlockMethodType.XIAOMI_WAIT_PERIOD, DeviceRegistry.resolve("marble", "23049PCD8G", "Xiaomi").unlockMethod)
        assertEquals(UnlockMethodType.OEM_PORTAL_KEY, DeviceRegistry.resolve("pdx234", "XQ-DQ54", "Sony").unlockMethod)
        assertEquals(UnlockMethodType.CARRIER_OR_VENDOR_LOCKED, DeviceRegistry.resolve("ai2302", "ASUS_AI2302", "ASUS").unlockMethod)

        // Samsung One UI 8 (Stock Android 16) locked bootloader guard
        val oneUi8Locked = InspectedDeviceProfile(
            codename = "dm3q",
            model = "SM-S918B",
            manufacturer = "samsung",
            bootloaderVersion = "S918BXXU8EYI1",
            androidRelease = "16",
            salesCode = "XSA",
            flashLocked = true,
            knoxWarrantyBit = 0,
            batteryPercent = 85,
            detectedAccountsCount = 0,
            hasDeviceOwner = false,
            isCustomOs = false,
            deviceBanner = "device::dm3q",
        )
        val oneUi8Os = evoX[0].copy(codename = "dm3q")
        val oneUi8Report = PreFlightSafetyEngine.evaluate(
            PreFlightContext(oneUi8Locked, oneUi8Os, hostBatteryPercent = 80, hostFreeStorageGb = 30.0, recoveryVerifiedSha256 = true, otaZipVerifiedSha256 = true),
        )
        assertFalse(oneUi8Report.canFlashRecovery)
        assertTrue(oneUi8Report.blockingReasons.any { it.contains("One UI 8", ignoreCase = true) })

        // LineageWiki hardware spec + multi-partition boot-stack extraction (Pixel 8 shiba)
        val shibaWiki = """
            name: Pixel 8
            vendor: Google
            models: [GKWS6, G9BQD]
            install_method: fastboot_nexus
            is_ab_device: true
            recovery_partition_name: vendor_boot
            before_install: {instructions: 'needs_specific_android_fw', ships_fw: true, version: '17'}
            before_recovery_install: {instructions: 'boot_stack', partitions: [boot, dtbo, vendor_kernel_boot]}
            download_boot: With the device powered off, hold <kbd>Volume Down</kbd> + <kbd>Power</kbd> and connect to PC.
            recovery_boot: Hold <kbd>Volume Down</kbd> + <kbd>Power</kbd> then select *Recovery Mode*.
        """.trimIndent()
        val spec = OsCatalogParsers.parseLineageWikiYaml("shiba", shibaWiki)
        assertNotNull(spec)
        assertEquals(listOf("boot", "dtbo", "vendor_kernel_boot"), spec!!.bootStackPartitions)
        assertEquals("vendor_boot", spec.recoveryPartitionName)
        assertEquals("17", spec.requiredStockAndroidVersion)
        assertFalse(spec.downloadBootCombo.contains("PC"), "Sanitized instructions must not refer to PC")

        val shibaBuilds = """
            [{"version":"24.0","date":"2026-12-06","files":[
              {"filename":"boot.img","size":67108864,"sha256":"111","url":"https://ex/boot.img"},
              {"filename":"dtbo.img","size":16777216,"sha256":"222","url":"https://ex/dtbo.img"},
              {"filename":"vendor_kernel_boot.img","size":67108864,"sha256":"333","url":"https://ex/vkb.img"},
              {"filename":"vendor_boot.img","size":67108864,"sha256":"444","url":"https://ex/vb.img"},
              {"filename":"lineage-24.0-20261206-nightly-shiba-signed.zip","size":1496912274,"sha256":"555","url":"https://ex/shiba.zip"}
            ]}]
        """.trimIndent()
        val shibaLin = OsCatalogParsers.parseLineageV2("shiba", shibaBuilds, spec).first()
        assertEquals("vendor_boot", shibaLin.recoveryArtifact?.targetPartition)
        assertEquals(listOf("boot", "dtbo", "vendor_kernel_boot"), shibaLin.additionalFlashArtifacts.map { it.targetPartition })

        // Global 38-OEM index + DerpFest + Project Infinity X + AxionAOSP + Paranoid Android + Project Treble GSI
        val oems = OsCatalogParsers.parseLineageOemsJson("""[{"name":"Nothing","devices":[{"model":"Spacewar","name":"Phone (1)"}]}]""")
        assertEquals(1, oems.size)
        assertEquals("Spacewar", oems[0].codename)

        val derp = OsCatalogParsers.parseDerpFest("Spacewar", """{"response":[{"datetime":1762886914,"filename":"DerpFest-v16.0-20251111-Spacewar-Official.zip","id":"${"a".repeat(64)}","size":2236764962,"url":"https://sf/derp.zip","version":"v16.0"}]}""")
        assertEquals(1, derp.size)
        assertEquals(GappsPolicy.INCLUDED_GAPPS, derp[0].gappsPolicy)

        val inf = OsCatalogParsers.parseInfinityX("X6833B", 17, true, """{"response":[{"filename":"Project_Infinity-X-4.2-X6833B-GAPPS.zip","download":"https://sf/inf.zip","timestamp":1795759309,"size":2529502389,"version":"4.2"}]}""")
        assertEquals(1, inf.size)
        assertEquals(17, inf[0].androidVersion)

        val axion = OsCatalogParsers.parseAxionAosp("Pacman", """{"response":[{"datetime":1791642948,"filename":"axion-2.9-Pacman.zip","size":2443925311,"url":"https://cdn.axionos.org/Pacman/axion.zip","version":"2.9"}]}""")
        assertEquals(1, axion.size)

        val aospa = OsCatalogParsers.parseParanoidAndroid("marble", """{"updates":[{"date":"2024-09-03","filename":"aospa-uvite-beta-marble.zip","url":"https://builds.paranoidandroid.co/aospa.zip","recovery_sha256":"${"c".repeat(64)}"}]}""")
        assertEquals(1, aospa.size)
        assertEquals(14, aospa[0].androidVersion)

        val gsis = OsCatalogParsers.parseTrebleGsiRelease("infinix_x6833b", "arm64", """{"tag_name":"v2025.06.25","assets":[{"name":"aosp-arm64-ab-gapps-16.0-20250625.img.xz","browser_download_url":"https://gh/gapps.img.xz","size":1530400108,"digest":"sha256:${"d".repeat(64)}"},{"name":"aosp-arm64-ab-vanilla-16.0-20250625.img.xz","browser_download_url":"https://gh/van.img.xz","size":882462536,"digest":"sha256:${"e".repeat(64)}"}]}""")
        assertEquals(2, gsis.size)
        assertTrue(gsis.all { it.isTrebleGsi })

        // Global 25+ OEM unlock rules
        assertEquals(UnlockMethodType.CARRIER_OR_VENDOR_LOCKED, DeviceRegistry.resolve("pd2241", "V2241", "vivo").unlockMethod)
        assertEquals(UnlockMethodType.CARRIER_OR_VENDOR_LOCKED, DeviceRegistry.resolve("els", "ELS-NX9", "HUAWEI").unlockMethod)
        assertEquals(UnlockMethodType.OEM_PORTAL_KEY, DeviceRegistry.resolve("RMX2061", "RMX2061", "realme").unlockMethod)
        assertEquals(UnlockMethodType.FASTBOOT_DIRECT, DeviceRegistry.resolve("X6833B", "Infinix X6833B", "Infinix").unlockMethod)

        // v2.0 Sharded Edge Catalog + RisingOS Revived + YAAP parsers
        val edgeDir = OsCatalogParsers.parseEdgeDeviceDirectory("""{"devices":[{"c":"shiba","r":"shiba","v":"Google","n":"Pixel 8","p":"F","o":["LineageOS"],"a":16,"k":"s"}]}""")
        assertEquals(1, edgeDir.size)
        assertEquals("Google", edgeDir[0].vendor)

        val edgeGapps = OsCatalogParsers.parseEdgeMindTheGapps("""{"gapps":{"16-arm64":{"filename":"MindTheGapps-16.0.0-arm64.zip","url":"https://gh/mtg.zip","sizeBytes":1234,"sha256Hex":"${"a".repeat(64)}"}}}""", 16, "arm64")
        assertNotNull(edgeGapps)
        assertEquals("MindTheGapps-16.0.0-arm64.zip", edgeGapps!!.filename)

        val edgeShard = OsCatalogParsers.parseEdgeShardDevice("""{"s":"s","d":{"shiba":{"spec":{"codename":"shiba","name":"Pixel 8","vendor":"Google","recoveryPartitionName":"vendor_boot","bootStackPartitions":["boot","dtbo"],"isAbDevice":true},"builds":[{"id":"calyx-shiba","provider":"CalyxOS","title":"CalyxOS 8.0","version":"8.0","androidVersion":17,"releaseDate":"2026-12-01","codename":"shiba","tier":"TIER_1_VERIFIED","summary":"Privacy OS","gappsPolicy":"BUILT_IN_MICROG"}]}}}""", "shiba")
        assertNotNull(edgeShard)
        assertEquals("CalyxOS", edgeShard!!.first[0].provider)
        assertEquals("vendor_boot", edgeShard.second?.recoveryPartitionName)

        assertEquals(1, OsCatalogParsers.parseRisingOs("Pong", 15, """{"response":[{"filename":"RisingOS_Revived-8.0-Pong.zip","download":"https://sf/r.zip","sha256":"${"b".repeat(64)}","version":"8.0"}]}""").size)
        assertEquals(1, OsCatalogParsers.parseYaap("a71", """{"response":[{"filename":"YAAP-15-Voyager-a71-20250302.zip","datetime":1740922807}]}""").size)
    }
}
