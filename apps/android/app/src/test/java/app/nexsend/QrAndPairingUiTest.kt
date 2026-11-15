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
