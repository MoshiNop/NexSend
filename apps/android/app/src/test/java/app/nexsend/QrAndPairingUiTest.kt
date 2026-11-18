package app.nexsend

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

        // Verify ISO-18004 format bits mirror properly (fixed bit-7 at (8, size - 8)) and Version >10 encodes cleanly
        val longPairingUri =
            "nexsend://pair?ip=192.168.1.50&port=53319&id=DEV-1234&pk=" + "a".repeat(64) +
                "&name=" + "Workstation".repeat(20)
        val largeMatrix = QrEncoderIso18004.encodeQrMatrix(longPairingUri)
        assertTrue("Large pairing URI must scale beyond Version 10 (57x57)", largeMatrix.size > 57)
        // Top-left format bit 7 at (8, 8) (actually bit 7 at (8,8) wait top-left format bit 7 = col 8 row 8 -> row 8 size-8)
        // ISO 18004 dark module at (size - 8, 8) is always true
        assertTrue(matrix[matrix.size - 8][8])
        // Bottom-left bits 0..6 match top-left bits 0..6: row (size-1-i, 8) == (8, i or 7)
        for (i in 0..5) {
            assertEquals("Format bit $i mismatch", matrix[8][i], matrix[matrix.size - 1 - i][8])
        }
        assertEquals("Format bit 6 mismatch", matrix[8][7], matrix[matrix.size - 7][8])
        // Top-right bits 7..14 include col (size - 8)
        assertEquals("Format bit 7 mismatch", matrix[8][8], matrix[8][matrix.size - 8])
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
    }
}
