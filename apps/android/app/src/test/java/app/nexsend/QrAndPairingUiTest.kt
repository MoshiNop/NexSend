package app.nexsend

import app.nexsend.bridge.HistoryUiModel
import app.nexsend.bridge.SendingQueueTracker
import app.nexsend.ui.components.AcceptOptions
import app.nexsend.ui.components.HistoryAction
import app.nexsend.ui.components.TrustOptions
import app.nexsend.ui.components.VisibilityChoice
import app.nexsend.ui.components.acceptLabel
import app.nexsend.ui.components.historyActionsFor
import app.nexsend.ui.components.trustLabel
import app.nexsend.ui.components.trustValue
import app.nexsend.ui.components.visibilityChoiceOf
import app.nexsend.ui.components.visibilityCommandJson
import app.nexsend.ui.components.visibilityOptions
import app.nexsend.ui.components.visibilitySummary
import app.nexsend.bridge.CORE_VISIBILITY_MODES
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.NexSendAndroidBridge
import app.nexsend.ui.components.QrEncoderIso18004
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrAndPairingUiTest {

    @Test
    fun sentFilesLeaveTheQueueAndFailedOnesComeBack() {
        val queue = SendingQueueTracker()
        queue.start("tx-1", listOf("a", "b"), nowMs = 0)
        assertEquals(setOf("a", "b"), queue.fileIds())
        assertEquals(setOf("a", "b"), queue.finish("tx-1", delivered = true))
        assertTrue(queue.fileIds().isEmpty())

        queue.start("tx-2", listOf("c"), nowMs = 0)
        assertTrue(queue.finish("tx-2", delivered = false).isEmpty())
        assertTrue(queue.fileIds().isEmpty())
        assertTrue(queue.finish("tx-unknown", delivered = true).isEmpty())
    }

    @Test
    fun theQueueCatchesUpWithTransfersWhoseEndWasMissed() {
        val queue = SendingQueueTracker()
        queue.start("done", listOf("a"), nowMs = 0)
        queue.start("stopped", listOf("b"), nowMs = 0)
        queue.start("running", listOf("c"), nowMs = 0)
        queue.start("just-started", listOf("d"), nowMs = 100_000)
        queue.start("lost", listOf("e"), nowMs = 0)
        val delivered = queue.reconcile(
            delivered = setOf("done"),
            stopped = setOf("stopped"),
            running = setOf("running"),
            nowMs = 100_500,
        )
        assertEquals(setOf("a"), delivered)
        assertEquals(setOf("c", "d"), queue.fileIds())
    }

    @Test
    fun aPastTransferOffersOnlyWhatCanBeDoneWithIt() {
        val received = HistoryUiModel(
            transferId = "h1", fileName = "album.zip", peerName = "Pixel", direction = "Receiving",
            totalBytes = 1, kind = "File", status = "Completed", timestampMs = 1, formattedTime = "",
            savedPaths = listOf("/storage/emulated/0/Download/NexSend/album.zip"),
        )
        assertEquals(
            listOf(HistoryAction.Open, HistoryAction.ShowInFolder, HistoryAction.Share, HistoryAction.Remove),
            historyActionsFor(received, emptySet()),
        )
        val failed = received.copy(direction = "Sending", status = "Failed", savedPaths = emptyList())
        assertEquals(listOf(HistoryAction.Retry, HistoryAction.Remove), historyActionsFor(failed, setOf("h1")))
        assertEquals("Download/NexSend", NexSendAndroidBridge.publicFolderOf(received.savedPaths.first()))
        assertNull(NexSendAndroidBridge.publicFolderOf("/data/user/0/app.nexsend/cache/staged_send/a.txt"))
        assertEquals(
            """{"command":"clear_known_devices","include_paired":true}""",
            NexSendAndroidBridge.clearKnownDevicesCommandJson(true),
        )
    }

    @Test
    fun everyVisibilityChoiceSendsACommandTheCoreAccepts() {
        // The sheet once sent "Favorites", which the core rejects, so the middle choice did nothing.
        assertEquals(listOf("Everyone", "ContactsOnly", "Hidden"), CORE_VISIBILITY_MODES)
        assertEquals(CORE_VISIBILITY_MODES.toSet(), VisibilityChoice.entries.mapNotNull { it.coreMode }.toSet())
        assertEquals(VisibilityChoice.entries.toSet(), visibilityOptions(null).map { it.value }.toSet())
        assertTrue(visibilityCommandJson(VisibilityChoice.EveryoneTimed).contains("enable_everyone_for_ten_minutes"))
        assertTrue(visibilityCommandJson(VisibilityChoice.PairedOnly).contains("ContactsOnly"))
    }

    @Test
    fun aRunningTimerIsItsOwnChoiceAndShowsTheTimeLeft() {
        assertEquals(VisibilityChoice.EveryoneTimed, visibilityChoiceOf("Everyone", 540))
        assertEquals("Visible to everyone · 9:00", visibilitySummary("Everyone", 540))
        assertEquals("9:00 left", visibilityOptions(540).first { it.value == VisibilityChoice.EveryoneTimed }.note)
        // Without a timer, and after another choice, the timed entry is no longer the chosen one.
        assertEquals(VisibilityChoice.Everyone, visibilityChoiceOf("Everyone", null))
        assertEquals(VisibilityChoice.Everyone, visibilityChoiceOf("Everyone", 0))
        assertEquals(VisibilityChoice.Hidden, visibilityChoiceOf("Hidden", null))
    }

    @Test
    fun trustAndAcceptChoicesCoverEveryValueOfTheCore() {
        assertEquals(setOf("MyDevice", "Trusted", "Unknown", "Blocked"), TrustOptions.map { it.value }.toSet())
        assertEquals("Trusted", trustValue("Paired"))
        assertEquals("Not paired", trustLabel("Unknown"))
        assertEquals(setOf("Off", "Favorites", "On"), AcceptOptions.map { it.value }.toSet())
        assertEquals("Ask every time", acceptLabel("Off"))
    }

    @Test
    fun directWebLinkUrlEncodesValidQrMatrix() {
        val url = "http://192.168.1.50:53320"
        val matrix = QrEncoderIso18004.encodeQrMatrix(url)
        assertTrue("QR size must be >= 21", matrix.size >= 21)
        assertEquals("QR matrix must be square", matrix.size, matrix[0].size)
        // Top-left 7x7 finder pattern corner is always dark
        assertTrue(matrix[0][0])
        assertTrue(matrix[0][6])
        assertTrue(matrix[6][0])
        assertTrue(matrix[6][6])

        val other = QrEncoderIso18004.encodeQrMatrix("http://192.168.1.51:53320")
        assertNotEquals(
            "Distinct URLs must produce distinct QR patterns",
            matrix.map { it.toList() },
            other.map { it.toList() }
        )

        // Verify ISO-18004 Table C.1 format bits (MSB-first in both Copy 1 and Copy 2) across Web, Pairing & Smart Dual QRs
        val validEccLFormatWords = setOf(0x77C4, 0x72F3, 0x7DAA, 0x789D, 0x662F, 0x6318, 0x6C41, 0x6976)
        val smartUrl = NexSendAndroidBridge.buildSmartWebShareQrPayload(
            "http://192.168.1.50:53320",
            "nexsend://pair?ip=192.168.1.50&port=53319&id=DEV-1234&name=Pixel%209&code=482-910"
        )
        assertTrue(smartUrl.startsWith("http://192.168.1.50:53320#nexsend-pair="))
        assertFalse("RFC 3986 encoding must not emit '+'", smartUrl.contains('+'))

        val longPairingUri =
            "nexsend://pair?ip=192.168.1.50&port=53319&id=DEV-1234&pk=" + "a".repeat(64) +
                "&name=" + "Workstation".repeat(20)
        val largeMatrix = QrEncoderIso18004.encodeQrMatrix(longPairingUri)
        assertTrue("Large pairing URI must scale beyond Version 10 (57x57)", largeMatrix.size > 57)

        for (qr in listOf(matrix, QrEncoderIso18004.encodeQrMatrix(smartUrl), largeMatrix)) {
            val s = qr.size
            assertTrue("ISO 18004 dark module missing", qr[s - 8][8])

            var copy1 = 0
            val copy1Coords = listOf(
                8 to 0, 8 to 1, 8 to 2, 8 to 3, 8 to 4, 8 to 5,
                8 to 7, 8 to 8, 7 to 8,
                5 to 8, 4 to 8, 3 to 8, 2 to 8, 1 to 8, 0 to 8
            )
            for ((r, c) in copy1Coords) {
                copy1 = (copy1 shl 1) or if (qr[r][c]) 1 else 0
            }

            var copy2 = 0
            for (i in 0 until 7) {
                copy2 = (copy2 shl 1) or if (qr[s - 1 - i][8]) 1 else 0
            }
            for (i in 7 until 15) {
                copy2 = (copy2 shl 1) or if (qr[8][s - 15 + i]) 1 else 0
            }

            assertEquals("Format info copies must match", copy1, copy2)
            assertTrue(
                "Format word 0x${copy1.toString(16)} is invalid per ISO/IEC 18004 Table C.1",
                copy1 in validEccLFormatWords
            )
        }

        // Over-limit Smart Dual QR must gracefully degrade to plain Web Share URL instead of silent truncation
        val oversizedDual = NexSendAndroidBridge.buildSmartWebShareQrPayload(
            "http://192.168.1.50:53320",
            "nexsend://pair?ip=192.168.1.50&port=53319&name=" + "VeryLongName".repeat(60)
        )
        assertEquals("http://192.168.1.50:53320", oversizedDual)
    }

    @Test
    fun manualPairingValidationAcceptsValidCodesUrisAndIps() {
        assertNull(NexSendAndroidBridge.validateManualPairingInput("482-910"))
        assertNull(NexSendAndroidBridge.validateManualPairingInput("482910"))
        assertNull(NexSendAndroidBridge.validateManualPairingInput("482 910"))
        assertNull(NexSendAndroidBridge.validateManualPairingInput("nexsend://pair?ip=192.168.1.42&port=53319"))
        assertNull(NexSendAndroidBridge.validateManualPairingInput("192.168.1.42"))
        assertNull(NexSendAndroidBridge.validateManualPairingInput("192.168.1.42:53319"))
        assertNull(NexSendAndroidBridge.validateManualPairingInput("[fd00::1]:53319"))

        assertEquals("192.168.1.42" to 53319, NexSendAndroidBridge.parseHostAndPort("192.168.1.42"))
        assertEquals("192.168.1.42" to 6000, NexSendAndroidBridge.parseHostAndPort("192.168.1.42:6000"))
    }

    @Test
    fun manualPairingValidationRejectsInvalidInputs() {
        assertNotNull(NexSendAndroidBridge.validateManualPairingInput(""))
        assertNotNull(NexSendAndroidBridge.validateManualPairingInput("   "))
        assertNotNull(NexSendAndroidBridge.validateManualPairingInput("12345"))
        assertNotNull(NexSendAndroidBridge.validateManualPairingInput("abc-123"))
        assertNotNull(NexSendAndroidBridge.validateManualPairingInput("192.168.1.42:99999"))
        assertNotNull(NexSendAndroidBridge.validateManualPairingInput("nexsend://"))
        assertNotNull(NexSendAndroidBridge.validateManualPairingInput("not a valid peer"))
    }

    @Test
    fun qrPayloadClassifierSupportsWebLinksPairingUrisWifiAndCodes() {
        assertTrue(NexSendAndroidBridge.isSupportedQrPayload("http://192.168.1.50:53320"))
        assertTrue(NexSendAndroidBridge.isSupportedQrPayload("https://192.168.1.50:53320"))
        assertTrue(NexSendAndroidBridge.isSupportedQrPayload("nexsend://pair?ip=192.168.1.50&port=53319"))
        assertTrue(NexSendAndroidBridge.isSupportedQrPayload("WIFI:T:WPA;S:NexSend;P:12345678;;"))
        assertTrue(NexSendAndroidBridge.isSupportedQrPayload("482-910"))
        assertTrue(NexSendAndroidBridge.isSupportedQrPayload("192.168.1.50"))
        assertFalse(NexSendAndroidBridge.isSupportedQrPayload("hello world"))
        assertFalse(NexSendAndroidBridge.isSupportedQrPayload(""))

        val defaultState = AndroidUiState()
        assertTrue("LocalSend compat should be enabled by default", defaultState.enableLocalSendCompat)
        assertTrue("PairDrop compat should be enabled by default", defaultState.enablePairDropCompat)
        assertTrue("Quick Share compat should be enabled by default", defaultState.enableQuickShareCompat)
        assertTrue("LocalSend PIN should default to empty/hidden", defaultState.localSendPin.isEmpty())
    }
}
