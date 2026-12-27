package app.nexsend

import app.nexsend.bridge.ActiveTransferUiModel
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.BrowserUploadApprovalUiModel
import app.nexsend.bridge.BrowserVisitorApprovalUiModel
import app.nexsend.bridge.DiagnosticFindingUiModel
import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.IncomingOfferItemUiModel
import app.nexsend.bridge.IncomingTextUiModel
import app.nexsend.bridge.IncomingTransferPromptUiModel
import app.nexsend.bridge.InstalledAppUiModel
import app.nexsend.bridge.LocalSendPinPromptUiModel
import app.nexsend.bridge.PeerUiModel
import app.nexsend.bridge.RecentFileUiModel
import app.nexsend.bridge.RoomDroppedItemUiModel
import app.nexsend.bridge.RoomMemberUiModel
import app.nexsend.bridge.SasPairingPromptUiModel
import app.nexsend.bridge.StagedFileUiModel
import app.nexsend.bridge.TransferItemProgressUiModel
import app.nexsend.bridge.TrashFileUiModel
import app.nexsend.bridge.TrustedDeviceUiModel
import app.nexsend.bridge.VaultFileUiModel

/**
 * UI states that [ScreenGalleryTest] renders. They are hand-written, not read from the Rust core:
 * the values are chosen to stress the layouts (long names, many rows, every optional section on).
 */
object ScreenGalleryFixtures {
    private const val KB = 1024L
    private const val MB = 1024L * KB
    private const val GB = 1024L * MB

    /** A fixed instant, so that captures do not change from run to run. */
    private const val NOW_MS = 1_798_000_000_000L

    const val LONG_PEER_NAME = "Jasmine's Galaxy S24 Ultra 5G"

    /** A fresh install: nothing nearby, nothing staged, no history, default settings. */
    val empty: AndroidUiState = AndroidUiState(
        nativeLibraryLoaded = true,
        nativeLoadError = null,
        alias = "Pixel 8",
        deviceModel = "Pixel 8",
        localIps = listOf("192.168.1.100"),
    )

    val nearbyPeers: List<PeerUiModel> = listOf(
        PeerUiModel(
            deviceId = "A1B2C3D4E5F60718",
            displayName = LONG_PEER_NAME,
            platform = "Android",
            formFactor = "Phone",
            ipPort = "192.168.1.23:53319",
            transportLabel = "Wi-Fi 6 · 5 GHz",
            isFavorite = true,
            trustLevel = "MyDevice",
        ),
        PeerUiModel(
            deviceId = "B7C8D9E0F1A20319",
            displayName = "Studio-PC",
            platform = "Windows",
            formFactor = "Desktop",
            ipPort = "192.168.1.40:53319",
            transportLabel = "LAN Wi-Fi",
            isFavorite = true,
            trustLevel = "MyDevice",
        ),
        PeerUiModel(
            deviceId = "C3D4E5F6A7B8091A",
            displayName = "MacBook Pro 16-inch (Design Team)",
            platform = "MacOs",
            formFactor = "Laptop",
            ipPort = "192.168.1.57:53319",
            transportLabel = "Ethernet",
            isFavorite = false,
            trustLevel = "Trusted",
        ),
        PeerUiModel(
            deviceId = "D4E5F6A7B8C9101B",
            displayName = "Nadia's iPhone 15 Pro Max",
            platform = "iOS",
            formFactor = "Phone",
            ipPort = "192.168.1.61:53317",
            transportLabel = "Local Wi-Fi",
            isFavorite = false,
            trustLevel = "Unknown",
            protocolKind = "LocalSend",
            protocolLabel = "LocalSend",
        ),
        PeerUiModel(
            deviceId = "E5F6A7B8C9D0111C",
            displayName = "TV",
            platform = "Android",
            formFactor = "Tv",
            ipPort = "192.168.1.8:53319",
            transportLabel = "Local Wi-Fi",
            isFavorite = false,
            trustLevel = "Paired",
        ),
        PeerUiModel(
            deviceId = "F6A7B8C9D0E1121D",
            displayName = "Guest-Laptop-ThinkPad-X1-Carbon-Gen-11",
            platform = "Linux",
            formFactor = "Laptop",
            ipPort = "192.168.1.133:53319",
            transportLabel = "Weak Wi-Fi · 2.4 GHz",
            isFavorite = false,
            trustLevel = "Blocked",
        ),
        PeerUiModel(
            deviceId = "0718293A4B5C6D7E",
            displayName = "Purple Otter",
            platform = "Browser",
            formFactor = "Desktop",
            ipPort = "pairdrop.net",
            transportLabel = "Internet relay",
            isFavorite = false,
            trustLevel = "Unknown",
            protocolKind = "PairDrop",
            protocolLabel = "PairDrop room",
        ),
    )

    val trustedDevices: List<TrustedDeviceUiModel> = listOf(
        TrustedDeviceUiModel(
            deviceId = "A1B2C3D4E5F60718",
            displayName = LONG_PEER_NAME,
            deviceModel = "SM-S928B",
            platform = "Android",
            trustLevel = "MyDevice",
            isFavorite = true,
            lastSeenUnixMs = NOW_MS - 60_000L,
        ),
        TrustedDeviceUiModel(
            deviceId = "B7C8D9E0F1A20319",
            displayName = "Studio-PC",
            deviceModel = "Custom Desktop",
            platform = "Windows",
            trustLevel = "MyDevice",
            isFavorite = true,
            lastSeenUnixMs = NOW_MS - 5 * 60_000L,
        ),
        TrustedDeviceUiModel(
            deviceId = "9A8B7C6D5E4F3A2B",
            displayName = "Office Surface Laptop Studio 2",
            deviceModel = "Surface Laptop Studio 2",
            platform = "Windows",
            trustLevel = "MyDevice",
            isFavorite = false,
            lastSeenUnixMs = NOW_MS - 3 * 24 * 3_600_000L,
        ),
        TrustedDeviceUiModel(
            deviceId = "C3D4E5F6A7B8091A",
            displayName = "MacBook Pro 16-inch (Design Team)",
            deviceModel = "MacBookPro18,2",
            platform = "MacOs",
            trustLevel = "Trusted",
            isFavorite = false,
            lastSeenUnixMs = NOW_MS - 2 * 3_600_000L,
        ),
        TrustedDeviceUiModel(
            deviceId = "E5F6A7B8C9D0111C",
            displayName = "TV",
            deviceModel = "BRAVIA 4K VH2",
            platform = "Android",
            trustLevel = "Paired",
            isFavorite = false,
            lastSeenUnixMs = NOW_MS - 9 * 24 * 3_600_000L,
        ),
        TrustedDeviceUiModel(
            deviceId = "F6A7B8C9D0E1121D",
            displayName = "Guest-Laptop-ThinkPad-X1-Carbon-Gen-11",
            deviceModel = "ThinkPad X1 Carbon Gen 11",
            platform = "Linux",
            trustLevel = "Blocked",
            isFavorite = false,
            lastSeenUnixMs = NOW_MS - 30 * 24 * 3_600_000L,
        ),
    )

    val stagedItems: List<StagedFileUiModel> = listOf(
        StagedFileUiModel(
            fileId = "staged-1",
            name = "Quarterly business review - final FINAL (approved by legal) v12.pptx",
            sizeBytes = 48 * MB + 300 * KB,
            kind = "File",
            localPath = "/storage/emulated/0/Documents/qbr.pptx",
        ),
        StagedFileUiModel(
            fileId = "staged-2",
            name = "IMG_20261223_184512_HDR.jpg",
            sizeBytes = 6 * MB + 120 * KB,
            kind = "PhotoOrVideo",
            localPath = "/storage/emulated/0/DCIM/Camera/IMG_20261223_184512_HDR.jpg",
        ),
        StagedFileUiModel(
            fileId = "staged-3",
            name = "Wedding photos 2026",
            sizeBytes = 3 * GB + 412 * MB,
            kind = "FolderItem",
            localPath = "/storage/emulated/0/Pictures/Wedding photos 2026",
            progressFraction = 0.4f,
        ),
        StagedFileUiModel(
            fileId = "staged-4",
            name = "Wi-Fi password for the office: correct-horse-battery-staple-2026",
            sizeBytes = 61,
            kind = "TextOrLink",
            localPath = "",
        ),
        StagedFileUiModel(
            fileId = "staged-5",
            name = "a.txt",
            sizeBytes = 12,
            kind = "File",
            localPath = "/storage/emulated/0/Download/a.txt",
            isPaused = true,
        ),
    )

    val activeTransfers: List<ActiveTransferUiModel> = listOf(
        ActiveTransferUiModel(
            transferId = "tx-active-1",
            peerName = LONG_PEER_NAME,
            direction = "Sending",
            statusLabel = "Transferring",
            isPaused = false,
            percentComplete = 0.47f,
            bytesTransferred = 1 * GB + 620 * MB,
            totalBytes = 3 * GB + 460 * MB,
            speedMbPerSec = 38,
            etaSeconds = 49,
            itemCount = 5,
            items = listOf(
                TransferItemProgressUiModel(
                    fileId = "i1",
                    relativePath = "Wedding photos 2026/Ceremony/DSC_0001_edited_final_color_graded.NEF",
                    bytesTransferred = 52 * MB,
                    totalBytes = 52 * MB,
                    percentComplete = 1f,
                    statusLabel = "Completed",
                ),
                TransferItemProgressUiModel(
                    fileId = "i2",
                    relativePath = "Wedding photos 2026/Reception/4K_drone_footage_golden_hour_take_03.mp4",
                    bytesTransferred = 1 * GB + 480 * MB,
                    totalBytes = 2 * GB + 900 * MB,
                    percentComplete = 0.51f,
                    statusLabel = "Transferring",
                ),
                TransferItemProgressUiModel(
                    fileId = "i3",
                    relativePath = "notes.txt",
                    bytesTransferred = 0,
                    totalBytes = 2 * KB,
                    percentComplete = 0f,
                    statusLabel = "Waiting",
                ),
                TransferItemProgressUiModel(
                    fileId = "i4",
                    relativePath = "Wedding photos 2026/Invoices/photographer-invoice-2026-12.pdf",
                    bytesTransferred = 3 * MB,
                    totalBytes = 9 * MB,
                    percentComplete = 0.33f,
                    statusLabel = "Paused",
                ),
                TransferItemProgressUiModel(
                    fileId = "i5",
                    relativePath = "Wedding photos 2026/broken-archive.zip",
                    bytesTransferred = 20 * MB,
                    totalBytes = 480 * MB,
                    percentComplete = 0.04f,
                    statusLabel = "Failed",
                ),
            ),
            speedBytesPerSec = 38 * MB + 400 * KB,
            peerDeviceId = "A1B2C3D4E5F60718",
        ),
        ActiveTransferUiModel(
            transferId = "tx-active-2",
            peerName = "Studio-PC",
            direction = "Receiving",
            statusLabel = "Waiting for peer",
            isPaused = false,
            percentComplete = 0f,
            bytesTransferred = 0,
            totalBytes = 734 * MB,
            speedMbPerSec = 0,
            etaSeconds = null,
            itemCount = 2,
            items = listOf(
                TransferItemProgressUiModel("j1", "ubuntu-26.10-desktop-amd64.iso", 0, 730 * MB, 0f, "Waiting"),
                TransferItemProgressUiModel("j2", "SHA256SUMS", 0, 4 * KB, 0f, "Waiting"),
            ),
            peerDeviceId = "B7C8D9E0F1A20319",
        ),
        ActiveTransferUiModel(
            transferId = "tx-active-3",
            peerName = "MacBook Pro 16-inch (Design Team)",
            direction = "Sending",
            statusLabel = "Paused",
            isPaused = true,
            percentComplete = 0.82f,
            bytesTransferred = 410 * MB,
            totalBytes = 500 * MB,
            speedMbPerSec = 0,
            etaSeconds = null,
            itemCount = 1,
            items = listOf(
                TransferItemProgressUiModel("k1", "brand-guidelines-2027.fig", 410 * MB, 500 * MB, 0.82f, "Paused"),
            ),
            peerDeviceId = "C3D4E5F6A7B8091A",
        ),
        ActiveTransferUiModel(
            transferId = "tx-active-4",
            peerName = "TV",
            direction = "Sending",
            statusLabel = "Completed",
            isPaused = false,
            isTerminal = true,
            percentComplete = 1f,
            bytesTransferred = 1 * GB + 200 * MB,
            totalBytes = 1 * GB + 200 * MB,
            speedMbPerSec = 0,
            etaSeconds = 0,
            itemCount = 1,
            items = listOf(
                TransferItemProgressUiModel("l1", "family-movie-night.mkv", 1 * GB + 200 * MB, 1 * GB + 200 * MB, 1f, "Completed"),
            ),
            peerDeviceId = "E5F6A7B8C9D0111C",
        ),
    )

    val historyItems: List<HistoryUiModel> = listOf(
        HistoryUiModel(
            transferId = "hist-1",
            fileName = "Screen Recording 2026-12-23 at 18.42.07 - onboarding walkthrough.mp4",
            peerName = LONG_PEER_NAME,
            direction = "Receiving",
            totalBytes = 284 * MB,
            kind = "PhotoOrVideo",
            status = "Completed",
            timestampMs = NOW_MS - 12 * 60_000L,
            formattedTime = "Dec 23, 6:42 PM",
            savedPaths = listOf("/storage/emulated/0/Download/NexSend/Screen Recording.mp4"),
        ),
        HistoryUiModel(
            transferId = "hist-2",
            fileName = "invoice.pdf",
            peerName = "Studio-PC",
            direction = "Sending",
            totalBytes = 212 * KB,
            kind = "File",
            status = "Completed",
            timestampMs = NOW_MS - 2 * 3_600_000L,
            formattedTime = "Dec 23, 4:55 PM",
        ),
        HistoryUiModel(
            transferId = "hist-3",
            fileName = "com.example.superlongpackagename.productivity.suite-release-v12.4.1-arm64.apk",
            peerName = "Nadia's iPhone 15 Pro Max",
            direction = "Receiving",
            totalBytes = 96 * MB,
            kind = "File",
            status = "Completed",
            timestampMs = NOW_MS - 5 * 3_600_000L,
            formattedTime = "Dec 23, 1:10 PM",
            savedPaths = listOf("/storage/emulated/0/Download/NexSend/suite.apk"),
        ),
        HistoryUiModel(
            transferId = "hist-4",
            fileName = "Holiday trip - raw footage (do not delete).zip",
            peerName = "MacBook Pro 16-inch (Design Team)",
            direction = "Sending",
            totalBytes = 12 * GB + 300 * MB,
            kind = "File",
            status = "Failed",
            timestampMs = NOW_MS - 26 * 3_600_000L,
            formattedTime = "Dec 22, 4:02 PM",
        ),
        HistoryUiModel(
            transferId = "hist-5",
            fileName = "Meeting notes",
            peerName = "TV",
            direction = "Sending",
            totalBytes = 1 * KB,
            kind = "TextOrLink",
            status = "Cancelled",
            timestampMs = NOW_MS - 50 * 3_600_000L,
            formattedTime = "Dec 21, 4:11 PM",
        ),
        HistoryUiModel(
            transferId = "hist-6",
            fileName = "podcast-episode-218-the-future-of-local-first-software.flac",
            peerName = "Guest-Laptop-ThinkPad-X1-Carbon-Gen-11",
            direction = "Receiving",
            totalBytes = 148 * MB,
            kind = "File",
            status = "Completed",
            timestampMs = NOW_MS - 72 * 3_600_000L,
            formattedTime = "Dec 20, 6:30 PM",
        ),
    )

    private fun file(
        id: String,
        name: String,
        category: String,
        sizeBytes: Long,
        accent: Int,
        ageHours: Long,
    ) = RecentFileUiModel(
        id = id,
        name = name,
        category = category,
        sizeBytes = sizeBytes,
        // No real file or content URI behind these: thumbnails fall back to the type icon.
        localPath = "/storage/emulated/0/Download/NexSend/$name",
        contentUriString = "",
        accentIndex = accent,
        modifiedMs = NOW_MS - ageHours * 3_600_000L,
    )

    val recentFiles: List<RecentFileUiModel> = listOf(
        file("img-1", "IMG_20261223_184512_HDR_portrait_mode_enhanced.jpg", "Photos", 6 * MB, 0, 1),
        file("vid-1", "VID_20261222_201533_4K60_stabilized_night_mode_long_exposure.mp4", "Videos", 1 * GB + 120 * MB, 1, 20),
        file("doc-1", "Tax return 2026 - signed and scanned copy for the accountant.pdf", "Documents", 3 * MB, 2, 30),
        file("aud-1", "voice-memo.m4a", "Audio", 900 * KB, 3, 44),
        file("apk-1", "NexSend-0.1.0-arm64-v8a-release-signed.apk", "Apps", 42 * MB, 4, 60),
        file("zip-1", "project-backup-2026-12-20T23-59-59Z-full-with-node_modules.tar.gz", "Archives", 2 * GB, 5, 80),
        file("doc-2", "cv.docx", "Documents", 84 * KB, 6, 100),
        file("img-2", "Screenshot_2026-12-19-09-41-00-123_com.android.chrome.png", "Photos", 2 * MB, 7, 110),
    )

    val receivedFiles: List<RecentFileUiModel> = listOf(
        file("rec-1", "Screen Recording 2026-12-23 at 18.42.07 - onboarding walkthrough.mp4", "Received", 284 * MB, 0, 1),
        file("rec-2", "com.example.superlongpackagename.productivity.suite-release-v12.4.1-arm64.apk", "Received", 96 * MB, 1, 5),
        file("rec-3", "podcast-episode-218-the-future-of-local-first-software.flac", "Received", 148 * MB, 2, 72),
        file("rec-4", "a.txt", "Received", 12, 3, 90),
        file("rec-5", "Family album - grandparents 50th anniversary (scans, 600 dpi).zip", "Received", 5 * GB + 700 * MB, 4, 120),
        file("rec-6", "photo.heic", "Received", 3 * MB, 5, 130),
        file("rec-7", "Präsentation für die Geschäftsführung – Jahresabschluss 2026.pdf", "Received", 18 * MB, 6, 140),
    )

    val installedApps: List<InstalledAppUiModel> = listOf(
        InstalledAppUiModel("Calculator", "com.google.android.calculator", "/data/app/calc/base.apk", 4 * MB),
        InstalledAppUiModel(
            "Microsoft 365 Copilot: Word, Excel, PowerPoint & more",
            "com.microsoft.office.officehubrow",
            "/data/app/office/base.apk",
            512 * MB,
            splitApkPaths = listOf("/data/app/office/split_config.arm64_v8a.apk", "/data/app/office/split_config.en.apk"),
        ),
        InstalledAppUiModel("Maps", "com.google.android.apps.maps", "/data/app/maps/base.apk", 190 * MB),
        InstalledAppUiModel("NexSend", "app.nexsend", "/data/app/nexsend/base.apk", 42 * MB),
        InstalledAppUiModel(
            "Signal Private Messenger",
            "org.thoughtcrime.securesms",
            "/data/app/signal/base.apk",
            88 * MB,
        ),
        InstalledAppUiModel("VLC", "org.videolan.vlc", "/data/app/vlc/base.apk", 61 * MB),
    )

    val vaultItems: List<VaultFileUiModel> = listOf(
        VaultFileUiModel("v1", "Passport scan (both pages) - renewed 2026.pdf", 4 * MB, "/data/vault/v1.nsv", "Dec 20, 9:14 PM"),
        VaultFileUiModel("v2", "keys.kdbx", 220 * KB, "/data/vault/v2.nsv", "Dec 18, 8:02 AM"),
        VaultFileUiModel("v3", "Signed tenancy agreement - 14 Example Street, Flat 3B.pdf", 9 * MB, "/data/vault/v3.nsv", "Nov 30, 11:47 AM"),
    )

    val trashItems: List<TrashFileUiModel> = listOf(
        TrashFileUiModel("t1", "old-draft.docx", 60 * KB, "/data/trash/t1", "Dec 23, 10:05 AM"),
        TrashFileUiModel("t2", "Screenshot_2026-12-01-08-00-00-000_com.whatsapp.png", 1 * MB, "/data/trash/t2", "Dec 21, 7:30 PM"),
        TrashFileUiModel("t3", "duplicate of duplicate of final presentation (3) (1).pptx", 48 * MB, "/data/trash/t3", "Dec 15, 2:22 PM"),
    )

    val diagnosticFindings: List<DiagnosticFindingUiModel> = listOf(
        DiagnosticFindingUiModel(
            checkId = "multicast",
            title = "Multicast discovery",
            severity = "Healthy",
            plainExplanation = "Discovery packets are sent and received on 224.0.0.167:53318.",
        ),
        DiagnosticFindingUiModel(
            checkId = "ap-isolation",
            title = "Router client isolation (AP isolation) appears to be enabled",
            severity = "Warning",
            plainExplanation = "Devices on this Wi-Fi cannot see each other, so nearby discovery finds nothing even though both devices are online.",
            suggestedFix = "Turn off AP isolation or guest mode in the router settings, or start a hotspot from the Connect tab.",
        ),
        DiagnosticFindingUiModel(
            checkId = "vpn",
            title = "VPN active",
            severity = "Error",
            plainExplanation = "A VPN routes local traffic away from the LAN.",
            suggestedFix = "Allow local network access in the VPN app.",
        ),
    )

    /** A busy install: several peers, a running transfer, history, files and every optional section. */
    val rich: AndroidUiState = empty.copy(
        alias = "Pixel 8 Pro (Work)",
        deviceModel = "Pixel 8 Pro",
        deviceId = "90F1571BA43323C2",
        fingerprintHex = "90F1571BA43323C2D41C8E0F6B7A9952",
        publicKeyHex = "3f9a1c7e5b2d4086a1f3c5e7092b4d6f8a0c2e4f60718293a4b5c6d7e8f90a1b",
        localIps = listOf("192.168.1.100", "10.0.0.12"),
        largeFileLinkExpiry = "24 hours",
        largeFileLinkPasswordEnabled = true,
        largeFileLinkPassword = "correct-horse-battery",
        visibilityMode = "Everyone",
        timerRemainingSecs = 272,
        quickSaveMode = "Favorites",
        conflictResolutionPolicy = "Rename",
        privacyNoHistoryMode = false,
        maxUploadBytesPerSec = 5 * MB,
        maxDownloadBytesPerSec = 20 * MB,
        enableInternetRelayOptIn = true,
        relayServerUrl = "https://relay.example-company-infrastructure.internal:8443/nexsend",
        enableClipboardSync = true,
        localSendPin = "482913",
        pairDropConnected = true,
        enableQuickShareCompat = true,
        pairDropDisplayName = "Purple Otter",
        pairDropActivePairKey = "731 209",
        pairDropPublicRoomId = "office-third-floor",
        pairDropPairedRoomCount = 2,
        bleDiscoveryActive = true,
        wifiDirectActive = true,
        wifiDirectSsid = "DIRECT-nX-Pixel 8 Pro (Work)",
        wifiDirectPass = "k7Qp2mVx9Lw4",
        wifiDirectGatewayIp = "192.168.49.1",
        wifiDirectBandLabel = "5 GHz",
        wifiDirectQr = "WIFI:T:WPA;S:DIRECT-nX-Pixel8Pro;P:k7Qp2mVx9Lw4;;",
        downloadDir = "Internal storage/Download/NexSend/Received from my devices",
        browserShareRunning = true,
        browserShareUrl = "http://192.168.1.100:53320",
        browserShareSlugUrl = "http://192.168.1.100:53320/s/quiet-amber-falcon",
        browserShareCode = "482-910",
        browserSharePin = "7731",
        browserShareHasApprovedVisitor = true,
        activeRoomCode = "NX-4821",
        roomMemberCount = 4,
        roomMembers = listOf(
            RoomMemberUiModel("90F1571BA43323C2", "Pixel 8 Pro (Work)", "Android"),
            RoomMemberUiModel("A1B2C3D4E5F60718", LONG_PEER_NAME, "Android"),
            RoomMemberUiModel("B7C8D9E0F1A20319", "Studio-PC", "Windows"),
            RoomMemberUiModel("C3D4E5F6A7B8091A", "MacBook Pro 16-inch (Design Team)", "MacOs"),
        ),
        roomDroppedItems = listOf(
            RoomDroppedItemUiModel("d1", "Studio-PC", "Sprint retro board export - December 2026.pdf", 2 * MB),
            RoomDroppedItemUiModel("d2", LONG_PEER_NAME, "lunch?", 6),
        ),
        hotspotActive = true,
        hotspotSsid = "AndroidShare_4821_Pixel8Pro",
        hotspotPass = "f3k9-2mqa-77xz",
        hotspotWifiQr = "WIFI:T:WPA;S:AndroidShare_4821_Pixel8Pro;P:f3k9-2mqa-77xz;;",
        isScanning = true,
        isStagingFiles = true,
        stagingFileCount = 128,
        pendingTargetPeer = nearbyPeers[0],
        diagnosticOverallHealthy = false,
        diagnosticFindings = diagnosticFindings,
        diagnosticScrubbedLog = "[18:42:07.118] WARN CoreBridge: multicast join failed on wlan0\n" +
            "[18:42:07.431] ERROR Discovery: no reply from 192.168.1.1 within 1500 ms\n" +
            "[18:42:08.002] WARN Net: VPN interface tun0 is the default route",
        isTransferringNow = true,
        powerLocksActive = true,
        activeNetworkSummary = "Wi-Fi 6 · HomeNetwork-5G · 192.168.1.100",
        activeTransferProgress = 0.47f,
        activeTransferSpeedMbPerSec = 38,
        activeTransferRemainingText = "49 s left",
        storageUsedGb = 201,
        storageTotalGb = 256,
        storageFreeGb = 55,
        storagePrimaryFraction = 0.62f,
        storageSecondaryFraction = 0.17f,
        nearbyPeers = nearbyPeers,
        trustedDevices = trustedDevices,
        stagedItems = stagedItems,
        historyItems = historyItems,
        retryableTransferIds = setOf("hist-4"),
        installedApps = installedApps,
        vaultItems = vaultItems,
        trashItems = trashItems,
        recentFiles = recentFiles,
        receivedFiles = receivedFiles,
        activeTransfers = activeTransfers,
        vaultPinInitialized = true,
        vaultUnlocked = true,
    )

    val incomingPrompt = IncomingTransferPromptUiModel(
        transferId = "tx-incoming-1",
        senderName = LONG_PEER_NAME,
        itemCount = 4,
        itemNames = listOf(
            "Wedding photos 2026/Ceremony/DSC_0001_edited_final_color_graded.NEF",
            "installer-setup-x64.exe",
            "notes.txt",
            "4K_drone_footage_golden_hour_take_03.mp4",
        ),
        totalBytes = 3 * GB + 12 * MB,
        textPreview = null,
        sasDigits = "4821 0937",
        sasEmojis = listOf("🦊", "🌵", "🚀", "🎧"),
        hasExecutableWarning = true,
        senderDeviceId = "A1B2C3D4E5F60718",
        items = listOf(
            IncomingOfferItemUiModel("o1", "Wedding photos 2026/Ceremony/DSC_0001_edited_final_color_graded.NEF", 52 * MB, "image/x-nikon-nef"),
            IncomingOfferItemUiModel("o2", "installer-setup-x64.exe", 48 * MB, "application/x-msdownload", isExecutableWarning = true),
            IncomingOfferItemUiModel("o3", "notes.txt", 2 * KB, "text/plain"),
            IncomingOfferItemUiModel("o4", "4K_drone_footage_golden_hour_take_03.mp4", 2 * GB + 900 * MB, "video/mp4"),
        ),
    )

    val sasPrompt = SasPairingPromptUiModel(
        deviceId = "A1B2C3D4E5F60718",
        peerName = LONG_PEER_NAME,
        sasDigits = "4821 0937",
        sasEmojis = listOf("🦊", "🌵", "🚀", "🎧"),
    )

    val localSendPinPrompt = LocalSendPinPromptUiModel(
        transferId = "tx-localsend-1",
        peerDeviceId = "D4E5F6A7B8C9101B",
        peerDisplayName = "Nadia's iPhone 15 Pro Max",
        invalidAttempt = true,
    )

    val incomingText = IncomingTextUiModel(
        senderName = LONG_PEER_NAME,
        textContent = "Here is the link for tonight: https://meet.example.com/rooms/quarterly-planning-2027?pwd=8f2c1d&ref=calendar " +
            "- please join five minutes early so we can test the screen share. Dial-in backup: +1 555 0100, code 482910#.",
        savedPath = "/storage/emulated/0/Download/NexSend/message-2026-12-23.txt",
    )

    val visitorApproval = BrowserVisitorApprovalUiModel(
        requestId = "visit-1",
        visitorLabel = "Chrome 143 on Windows 11 · 192.168.1.40 (Studio-PC)",
    )

    val uploadApproval = BrowserUploadApprovalUiModel(
        requestId = "upload-1",
        clientLabel = "Safari on iPhone · 192.168.1.61",
        fileNames = listOf(
            "IMG_4821.HEIC",
            "Scanned contract - countersigned by both parties - December 2026.pdf",
            "voice note.m4a",
        ),
        totalBytes = 27 * MB,
    )
}
