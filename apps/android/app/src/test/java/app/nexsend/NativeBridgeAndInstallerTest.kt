package app.nexsend

import app.nexsend.bridge.AndroidPlatformHardwareCallbacks
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.bridge.NexSendDiagLog
import app.nexsend.bridge.NexSendNative
import app.nexsend.bridge.safeCatching
import app.nexsend.service.ApkBundleInstaller
import app.nexsend.service.RealAndroidHardwareAdapter
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier

class NativeBridgeAndInstallerTest {

    @Test
    fun nexSendNativeDeclaresExactV3JniMethodsAndDropsLegacyBlockingCalls() {
        assertEquals(3, NexSendNative.EXPECTED_FFI_ABI_VERSION)

        val nativeMethods = NexSendNative::class.java.declaredMethods
            .filter { Modifier.isNative(it.modifiers) }
            .associateBy { it.name }

        val expectedNames = setOf(
            "nativeAbiProtocolVersion",
            "nativeCreate",
            "nativeGetSnapshotJson",
            "nativeDispatchCommandJson",
            "nativeStageItemsBatchJson",
            "nativeCopyFdToFile",
            "nativeScanNetwork",
            "nativeStartSendFilesAsync",
            "nativeStartSendTextAsync",
            "nativeGetPairingUri",
            "nativeSetEventListener",
            "nativeSetHardwareBridge",
            "nativeShutdown",
            "nativeDestroy",
            "nativeVaultDeriveKeyHex",
            "nativeVaultComputeVerifier",
            "nativeVaultEncryptFileV2",
            "nativeVaultDecryptFile"
        )
        assertEquals(expectedNames, nativeMethods.keys)
        assertFalse("Dead blocking nativeSendFiles must be removed", nativeMethods.containsKey("nativeSendFiles"))
        assertFalse("Dead blocking nativeSendText must be removed", nativeMethods.containsKey("nativeSendText"))
        assertEquals(Int::class.javaPrimitiveType, nativeMethods.getValue("nativeAbiProtocolVersion").returnType)
    }

    @Test
    fun allThreeAndroidJniLibsExistAndExportCompleteV3SymbolTable() {
        val jniLibsDir = sequenceOf(
            File("src/main/jniLibs"),
            File("app/src/main/jniLibs"),
            File("apps/android/app/src/main/jniLibs")
        ).firstOrNull { it.isDirectory }

        assertTrue("jniLibs directory must exist", jniLibsDir != null && jniLibsDir.isDirectory)

        val requiredSymbols = listOf(
            "Java_app_nexsend_bridge_NexSendNative_nativeAbiProtocolVersion",
            "Java_app_nexsend_bridge_NexSendNative_nativeCreate",
            "Java_app_nexsend_bridge_NexSendNative_nativeStageItemsBatchJson",
            "Java_app_nexsend_bridge_NexSendNative_nativeCopyFdToFile",
            "Java_app_nexsend_bridge_NexSendNative_nativeStartSendFilesAsync",
            "Java_app_nexsend_bridge_NexSendNative_nativeStartSendTextAsync",
            "Java_app_nexsend_bridge_NexSendNative_nativeVaultDeriveKeyHex",
            "Java_app_nexsend_bridge_NexSendNative_nativeVaultEncryptFileV2",
            "Java_app_nexsend_bridge_NexSendNative_nativeVaultDecryptFile"
        )
        val removedSymbols = listOf(
            "Java_app_nexsend_bridge_NexSendNative_nativeSendFiles",
            "Java_app_nexsend_bridge_NexSendNative_nativeSendText"
        )

        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64")) {
            val soFile = File(jniLibsDir!!, "$abi/libnexsend_ffi.so")
            assertTrue("Missing $abi/libnexsend_ffi.so", soFile.isFile && soFile.length() > 100_000L)
            val bytes = soFile.readBytes()
            // ELF magic header: 0x7F 'E' 'L' 'F'
            assertEquals(0x7F.toByte(), bytes[0])
            assertEquals('E'.code.toByte(), bytes[1])
            assertEquals('L'.code.toByte(), bytes[2])
            assertEquals('F'.code.toByte(), bytes[3])

            val asciiView = String(bytes, Charsets.ISO_8859_1)
            for (sym in requiredSymbols) {
                assertTrue("$abi libnexsend_ffi.so missing symbol $sym", asciiView.contains(sym))
            }
            for (deadSym in removedSymbols) {
                // Ensure exact NUL-terminated C symbol is absent (note nativeStartSendFilesAsync is distinct)
                assertFalse("$abi libnexsend_ffi.so still exports dead symbol $deadSym", asciiView.contains("$deadSym\u0000"))
            }
        }
    }

    @Test
    fun hotspotCredentialsJsonIncludesWifiQrStringAndSelectsSoftApGateway() {
        val json = RealAndroidHardwareAdapter.buildHotspotCredentialsJson(
            ssid = "AndroidShare_5G;Lab",
            passphrase = "pass:word\\123",
            gatewayIp = "192.168.43.1"
        )
        assertTrue(json.contains("\"ssid\":\"AndroidShare_5G;Lab\""))
        assertTrue(json.contains("\"gateway_ip\":\"192.168.43.1\""))
        assertTrue(
            "Expected escaped WIFI QR field in JSON: $json",
            json.contains("\"wifi_qr_string\":\"WIFI:T:WPA;S:AndroidShare_5G\\\\;Lab;P:pass\\\\:word\\\\\\\\123;;\"")
        )

        val preSnapshot = setOf("192.168.1.44")
        val postInterfaces = listOf(
            "wlan0" to "192.168.1.44",
            "swlan0" to "192.168.43.119"
        )
        assertEquals(
            "192.168.43.119",
            RealAndroidHardwareAdapter.selectHotspotGatewayIp(
                preHotspotSnapshot = preSnapshot,
                activeInterfaces = postInterfaces,
                requireNewOrSoftAp = true
            )
        )

        // When no SoftAP interface appeared yet during polling, requireNewOrSoftAp returns null so polling continues
        assertNull(
            RealAndroidHardwareAdapter.selectHotspotGatewayIp(
                preHotspotSnapshot = preSnapshot,
                activeInterfaces = listOf("wlan0" to "192.168.1.44", "rmnet0" to "10.55.1.2"),
                requireNewOrSoftAp = true
            )
        )
        // After polling window expires, fallback defaults to 192.168.43.1 instead of home Wi-Fi wlan0 IP
        assertEquals(
            "192.168.43.1",
            RealAndroidHardwareAdapter.selectHotspotGatewayIp(
                preHotspotSnapshot = preSnapshot,
                activeInterfaces = listOf("wlan0" to "192.168.1.44"),
                requireNewOrSoftAp = false
            )
        )
    }

    @Test
    fun mediaStoreGalleryRoutingAndHistoryExportedUriResolutionWorkEndToEnd() {
        assertEquals(
            "images" to "Pictures/NexSend",
            NexSendAndroidBridge.resolveMediaStoreRoute("image/jpeg", saveToGallery = true).let {
                it.collectionKind to it.relativePath
            }
        )
        assertEquals(
            "video" to "Movies/NexSend/Vacation",
            NexSendAndroidBridge.resolveMediaStoreRoute("video/mp4", saveToGallery = true, subDir = "Vacation").let {
                it.collectionKind to it.relativePath
            }
        )
        assertEquals(
            "audio" to "Music/NexSend",
            NexSendAndroidBridge.resolveMediaStoreRoute("audio/flac", saveToGallery = true).let {
                it.collectionKind to it.relativePath
            }
        )
        assertEquals(
            "downloads" to "Download/NexSend",
            NexSendAndroidBridge.resolveMediaStoreRoute("application/pdf", saveToGallery = true).let {
                it.collectionKind to it.relativePath
            }
        )
        assertEquals(
            "downloads" to "Download/NexSend",
            NexSendAndroidBridge.resolveMediaStoreRoute("image/png", saveToGallery = false).let {
                it.collectionKind to it.relativePath
            }
        )

        val incomingRoot = "/data/user/0/app.nexsend/files/Downloads"
        val deletedInternalPath = "$incomingRoot/CameraRoll/IMG_2026.jpg"
        val liveMediaUri = "content://media/external/images/media/9042"
        val fakePrefs = mapOf(
            "${NexSendAndroidBridge.EXPORTED_URI_PREFIX}CameraRoll/IMG_2026.jpg" to liveMediaUri,
            "${NexSendAndroidBridge.EXPORTED_TX_PREFIX}tx-99:app_bundle.apks" to "content://media/external/downloads/77"
        )

        val resolvedNested = NexSendAndroidBridge.resolveExportedHistoryPath(
            rawPath = deletedInternalPath,
            transferId = "tx-12",
            fileName = "IMG_2026.jpg",
            incomingRootPath = incomingRoot,
            lookupPref = { fakePrefs[it] },
            isAccessible = { it.startsWith("content://") }
        )
        assertEquals(liveMediaUri, resolvedNested)

        val resolvedByTxAndName = NexSendAndroidBridge.resolveExportedHistoryPath(
            rawPath = "$incomingRoot/app_bundle.apks",
            transferId = "tx-99",
            fileName = "app_bundle.apks",
            incomingRootPath = incomingRoot,
            lookupPref = { fakePrefs[it] },
            isAccessible = { it.startsWith("content://") }
        )
        assertEquals("content://media/external/downloads/77", resolvedByTxAndName)
    }

    @Test
    fun sensitiveClipboardHelperRedactsSecretsAndSafeCatchingNeverSwallowsCancellationOrErrors() {
        val secretToast = NexSendAndroidBridge.formatClipboardToastMessage(
            label = "Hotspot Password",
            text = "SuperSecretPass99",
            isSensitive = true
        )
        assertFalse("Sensitive toast must never echo secret", secretToast.contains("SuperSecretPass99"))
        assertEquals("Copied Hotspot Password to clipboard", secretToast)

        val publicToast = NexSendAndroidBridge.formatClipboardToastMessage(
            label = "NexSend URL",
            text = "http://192.168.1.20:53320",
            isSensitive = false
        )
        assertTrue(publicToast.contains("http://192.168.1.20:53320"))
        assertEquals("android.content.extra.IS_SENSITIVE", NexSendAndroidBridge.CLIPBOARD_EXTRA_IS_SENSITIVE)

        NexSendDiagLog.clearForTest()
        for (i in 1..135) {
            NexSendDiagLog.warn("UnitTest", "Sample error $i at /data/user/0/app.nexsend/files/secret.pdf")
        }
        val lines = NexSendDiagLog.snapshotLines()
        assertEquals(NexSendDiagLog.MAX_ENTRIES, lines.size)
        assertTrue("Paths must be scrubbed", lines.last().contains("<app-data-path>"))
        assertFalse(lines.last().contains("secret.pdf"))

        // Recoverable Exception is caught and logged
        val recovered = safeCatching("UnitTest", "expected failure") {
            throw IllegalStateException("recoverable")
        }
        assertNull(recovered)

        // CancellationException MUST rethrow
        try {
            safeCatching("UnitTest", "cancel test") {
                throw CancellationException("coroutine cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected
        }

        // VirtualMachineError / Error MUST rethrow
        try {
            safeCatching("UnitTest", "error test") {
                throw AssertionError("fatal error")
            }
            fail("Expected Error to be rethrown")
        } catch (_: AssertionError) {
            // Expected
        }
    }

    @Test
    fun apkAndSplitApksArchiveValidatorRejectsTraversalAndNonApkEntries() {
        assertTrue(ApkBundleInstaller.isApkOrBundleName("Telegram.apk"))
        assertTrue(ApkBundleInstaller.isApkOrBundleName("Signal_Splits.APKS"))
        assertTrue(ApkBundleInstaller.isApkOrBundleName("download_bin", "application/vnd.android.package-archive"))
        assertFalse(ApkBundleInstaller.isApkOrBundleName("archive.zip", "application/zip"))

        assertTrue(ApkBundleInstaller.isSafeApkArchiveEntry("base.apk"))
        assertTrue(ApkBundleInstaller.isSafeApkArchiveEntry("split_config.arm64_v8a.apk"))
        assertTrue(ApkBundleInstaller.isSafeApkArchiveEntry("splits/base-master.apk"))

        assertFalse(ApkBundleInstaller.isSafeApkArchiveEntry("../base.apk"))
        assertFalse(ApkBundleInstaller.isSafeApkArchiveEntry("splits/../../evil.apk"))
        assertFalse(ApkBundleInstaller.isSafeApkArchiveEntry("/data/local/tmp/base.apk"))
        assertFalse(ApkBundleInstaller.isSafeApkArchiveEntry("\\Windows\\evil.apk"))
        assertFalse(ApkBundleInstaller.isSafeApkArchiveEntry("toc.pb"))
        assertFalse(ApkBundleInstaller.isSafeApkArchiveEntry("META-INF/MANIFEST.MF"))
        assertFalse(ApkBundleInstaller.isSafeApkArchiveEntry(".apk"))
        assertFalse(ApkBundleInstaller.isSafeApkArchiveEntry("bad\u0000name.apk"))
    }

    @Test
    fun bleFastBeaconJniCallbackSignatureAnd20ByteCodecRoundtrip() {
        val cbMethod = AndroidPlatformHardwareCallbacks::class.java.getMethod(
            "setBleDiscovery",
            Boolean::class.javaPrimitiveType,
            ByteArray::class.java
        )
        assertEquals(Void.TYPE, cbMethod.returnType)

        val implMethod = RealAndroidHardwareAdapter::class.java.getMethod(
            "setBleDiscovery",
            Boolean::class.javaPrimitiveType,
            ByteArray::class.java
        )
        assertEquals(Void.TYPE, implMethod.returnType)

        val hexFallbackMethod = RealAndroidHardwareAdapter::class.java.getMethod(
            "setBleAdvertising",
            Boolean::class.javaPrimitiveType,
            String::class.java
        )
        assertEquals(Void.TYPE, hexFallbackMethod.returnType)

        val rawBeacon = RealAndroidHardwareAdapter.encodeBleFastBeacon(
            deviceIdHex = "90F1-571B-A433-23C2",
            shortToken = "482-910",
            isTablet = false,
            supportsLan = true,
            supportsWifiDirect = true,
            supportsHotspot = true
        )
        assertEquals(20, rawBeacon.size)
        assertEquals('N'.code.toByte(), rawBeacon[0])
        assertEquals('X'.code.toByte(), rawBeacon[1])

        val parsed = RealAndroidHardwareAdapter.parseBleFastBeacon(rawBeacon)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.version)
        assertEquals(1, parsed.platformNibble)
        assertEquals(1, parsed.formFactorNibble)
        assertEquals("90F1571BA43323C2", parsed.deviceIdHex)
        assertTrue(parsed.supportsLan)
        assertTrue(parsed.supportsWifiDirect)
        assertTrue(parsed.supportsHotspot)
        assertEquals("482910", parsed.shortToken)

        assertNull(RealAndroidHardwareAdapter.parseBleFastBeacon(ByteArray(19)))
        assertNull(RealAndroidHardwareAdapter.parseBleFastBeacon(ByteArray(20)))
        assertEquals("DIRECT-NX-9F2A", RealAndroidHardwareAdapter.buildWifiDirectNetworkName("9F2A"))
        assertTrue(RealAndroidHardwareAdapter.buildWifiDirectNetworkName().startsWith("DIRECT-NX-"))
    }

    @Test
    fun myDeviceWormholeOfflineQueueClipboardAndVcardBuildersMatchCoreContract() {
        assertEquals(
            """{"command":"set_peer_trust","device_id":"90F1571BA43323C2","trust_level":"MyDevice"}""",
            NexSendAndroidBridge.buildSetPeerTrustCommandJson("90F1571BA43323C2", "MyDevice")
        )
        assertEquals(
            """{"command":"send_via_relay_wormhole","wormhole_code":"482-nexus-91","paths":["/storage/emulated/0/DCIM/a.jpg","/data/Contacts.vcf"]}""",
            NexSendAndroidBridge.buildSendViaRelayWormholeCommandJson(
                "482-nexus-91",
                listOf("/storage/emulated/0/DCIM/a.jpg", "/data/Contacts.vcf")
            )
        )
        assertEquals(
            """{"command":"receive_via_relay_wormhole","wormhole_code":"482-nexus-91"}""",
            NexSendAndroidBridge.buildReceiveViaRelayWormholeCommandJson(" 482-nexus-91 ")
        )
        assertEquals(
            """{"command":"queue_for_offline_peer","target_device_id":"DEADBEEF00112233","paths":["/tmp/report.pdf"]}""",
            NexSendAndroidBridge.buildQueueForOfflinePeerCommandJson(
                "DEADBEEF00112233",
                listOf("/tmp/report.pdf")
            )
        )
        assertEquals(
            """{"command":"sync_folder_delta","target_device_id":"DEADBEEF00112233","folder_path":"/data/staged_send/folder_1/Project"}""",
            NexSendAndroidBridge.buildSyncFolderDeltaCommandJson(
                "DEADBEEF00112233",
                "/data/staged_send/folder_1/Project"
            )
        )
        assertEquals(
            """{"command":"set_clipboard_sync_enabled","enabled":true}""",
            NexSendAndroidBridge.buildSetClipboardSyncEnabledCommandJson(true)
        )
        assertEquals(
            """{"command":"push_clipboard_to_my_devices","text_content":"line1\n\"quoted\""}""",
            NexSendAndroidBridge.buildPushClipboardToMyDevicesCommandJson("line1\n\"quoted\"")
        )

        val remoteHash = NexSendAndroidBridge.sha256Hex("synced-from-laptop")
        assertTrue(NexSendAndroidBridge.shouldSkipClipboardPush("", isSensitiveExtra = false, lastRemoteHash = ""))
        assertTrue(NexSendAndroidBridge.shouldSkipClipboardPush("secret", isSensitiveExtra = true, lastRemoteHash = ""))
        assertTrue(NexSendAndroidBridge.shouldSkipClipboardPush("synced-from-laptop", isSensitiveExtra = false, lastRemoteHash = remoteHash))
        assertFalse(NexSendAndroidBridge.shouldSkipClipboardPush("fresh-phone-copy", isSensitiveExtra = false, lastRemoteHash = remoteHash))

        val wormholeCode = NexSendAndroidBridge.generateWormholeCode()
        assertTrue("Unexpected wormhole code format: $wormholeCode", Regex("""^\d{3}-[a-z]+-\d{2}$""").matches(wormholeCode))

        val vcard = NexSendAndroidBridge.buildVCard3Entry(
            displayName = "Ada; Lovelace",
            phones = listOf("+1-555-0100"),
            emails = listOf("ada@example.org")
        )
        assertTrue(vcard.startsWith("BEGIN:VCARD\r\nVERSION:3.0\r\n"))
        assertTrue(vcard.contains("FN:Ada\\; Lovelace\r\n"))
        assertTrue(vcard.contains("TEL;TYPE=CELL:+1-555-0100\r\n"))
        assertTrue(vcard.contains("EMAIL;TYPE=INTERNET:ada@example.org\r\n"))
        assertTrue(vcard.endsWith("END:VCARD\r\n"))
    }

    @Test
    fun multiLanguageCatalogAndRtlLocaleDetectionWorkAcrossAllNineLocales() {
        val codes = NexSendAndroidBridge.SUPPORTED_LOCALES.map { it.first }
        assertEquals(listOf("en", "es", "fr", "de", "bn", "ar", "hi", "ja", "zh"), codes)

        assertTrue(NexSendAndroidBridge.isRtlLocale("ar"))
        assertTrue(NexSendAndroidBridge.isRtlLocale("ar-SA"))
        assertTrue(NexSendAndroidBridge.isRtlLocale("AR_EG"))
        for (ltr in listOf("en", "es", "fr", "de", "bn", "hi", "ja", "zh")) {
            assertFalse("Expected $ltr to be LTR", NexSendAndroidBridge.isRtlLocale(ltr))
        }

        assertEquals(
            """{"command":"set_locale","locale_code":"ar"}""",
            NexSendAndroidBridge.buildSetLocaleCommandJson("ar-SA")
        )
        assertEquals(
            """{"command":"set_locale","locale_code":"bn"}""",
            NexSendAndroidBridge.buildSetLocaleCommandJson("bn")
        )
        assertEquals(
            """{"command":"set_locale","locale_code":"en"}""",
            NexSendAndroidBridge.buildSetLocaleCommandJson("unknown-xx")
        )
        assertEquals("الرئيسية", NexSendAndroidBridge.localizedNavLabel("HOME", "ar"))
        assertEquals("সেটিংস", NexSendAndroidBridge.localizedNavLabel("SETTINGS", "bn"))
    }

    @Test
    fun compatibilityCommandBuildersAndNullSafeJsonStringSanitizerWorkAccurately() {
        assertEquals(
            """{"command":"set_localsend_compat","enabled":true,"pin":"4242"}""",
            NexSendAndroidBridge.buildSetLocalSendCompatCommandJson(true, " 4242 ")
        )
        assertEquals(
            """{"command":"set_localsend_compat","enabled":false,"pin":null}""",
            NexSendAndroidBridge.buildSetLocalSendCompatCommandJson(false, "   ")
        )
        assertEquals(
            """{"command":"set_pairdrop_compat","enabled":true,"server_url":"https://pairdrop.net"}""",
            NexSendAndroidBridge.buildSetPairDropCompatCommandJson(true, "   ")
        )
        assertEquals(
            """{"command":"set_pairdrop_compat","enabled":true,"server_url":"http://127.0.0.1:3000"}""",
            NexSendAndroidBridge.buildSetPairDropCompatCommandJson(true, " http://127.0.0.1:3000 ")
        )
        assertEquals(
            """{"command":"pairdrop_join_pair_key","pair_key":"739204"}""",
            NexSendAndroidBridge.buildPairDropJoinPairKeyCommandJson(" 739204 ")
        )
        assertEquals(
            """{"command":"pairdrop_join_public_room","room_id":null}""",
            NexSendAndroidBridge.buildPairDropJoinPublicRoomCommandJson("  ")
        )
        assertEquals(
            """{"command":"pairdrop_join_public_room","room_id":"abcde"}""",
            NexSendAndroidBridge.buildPairDropJoinPublicRoomCommandJson(" AbCdE ")
        )

        // Ensure JSON `null` (which Android JSONObject.optString turns into `"null"`) never leaks through
        assertNull(NexSendAndroidBridge.sanitizeJsonStringValue(hasKey = false, isNullValue = false, rawOptValue = "null"))
        assertNull(NexSendAndroidBridge.sanitizeJsonStringValue(hasKey = true, isNullValue = true, rawOptValue = "null"))
        assertNull(NexSendAndroidBridge.sanitizeJsonStringValue(hasKey = true, isNullValue = false, rawOptValue = "   "))
        assertEquals(
            "4242",
            NexSendAndroidBridge.sanitizeJsonStringValue(hasKey = true, isNullValue = false, rawOptValue = " 4242 ")
        )
    }

    @Test
    fun uriFallbackDisplayNameRecoversLeafSegmentsAndRejectsBareNumericIds() {
        assertEquals(
            "Vacation_Photo.jpg",
            NexSendAndroidBridge.resolveFallbackDisplayName(
                rawSegment = "primary:DCIM/Camera/Vacation_Photo.jpg",
                mimeType = "image/jpeg"
            )
        )
        assertEquals(
            "shared_file_4321",
            NexSendAndroidBridge.resolveFallbackDisplayName(
                rawSegment = "1000012345",
                mimeType = null,
                suffixSeed = 4321L
            )
        )
    }
}
