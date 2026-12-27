package app.nexsend

import android.app.Notification
import app.nexsend.bridge.ActiveTransferUiModel
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.BrowserTransferUiModel
import app.nexsend.bridge.isEverythingPaused
import app.nexsend.service.NexSendTransferService
import app.nexsend.service.summarizeTransferProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TransferNotificationTest {

    private val mb = 1024L * 1024L

    private fun device(
        direction: String = "Sending",
        status: String = "InProgress",
        done: Long = 45 * mb,
        paused: Boolean = false,
        terminal: Boolean = false
    ) = ActiveTransferUiModel(
        transferId = "t-$direction-$done",
        peerName = "Pixel 9",
        direction = direction,
        statusLabel = status,
        isPaused = paused,
        isTerminal = terminal,
        percentComplete = done / (100f * mb),
        bytesTransferred = done,
        totalBytes = 100 * mb,
        speedMbPerSec = 12,
        etaSeconds = 130L,
        itemCount = 1,
        speedBytesPerSec = 12 * mb
    )

    private fun browser(receiving: Boolean = true, count: Int = 1) = BrowserTransferUiModel(
        transferId = "web-$receiving",
        visitorLabel = "Browser (192.168.1.5)",
        isReceiving = receiving,
        fileName = "holiday.mp4",
        fileIndex = count,
        fileCount = count,
        bytesTransferred = 25 * mb,
        totalBytes = 100 * mb,
        speedBytesPerSec = 5 * mb
    )

    private fun webState(vararg transfers: BrowserTransferUiModel) =
        AndroidUiState(browserShareRunning = true, browserTransfers = transfers.toList())

    @Test
    fun deviceTransfersNameTheirDirectionAmountSpeedAndTimeLeft() {
        val sending = summarizeTransferProgress(AndroidUiState(activeTransfers = listOf(device())))!!
        assertEquals("Sending to Pixel 9 (45%)", sending.title)
        assertEquals("45.0 MB of 100.0 MB • 12.0 MB/s • 2 min left", sending.text)
        assertTrue(sending.canPauseAndCancel)

        val receiving = summarizeTransferProgress(
            AndroidUiState(activeTransfers = listOf(device(direction = "Receiving")))
        )!!
        assertEquals("Receiving from Pixel 9 (45%)", receiving.title)

        val comparing = summarizeTransferProgress(
            AndroidUiState(activeTransfers = listOf(device(done = 0).copy(codeToCompare = "0482")))
        )!!
        assertEquals("Code 0482. Waiting for the other device to accept", comparing.text)
    }

    @Test
    fun pausedAndWaitingTransfersSaySo() {
        val paused = summarizeTransferProgress(
            AndroidUiState(activeTransfers = listOf(device(status = "Paused", paused = true)))
        )!!
        assertEquals("Paused: Pixel 9 (45%)", paused.title)
        assertEquals("45.0 MB of 100.0 MB", paused.text)
        assertTrue(paused.isPaused)

        val waiting = summarizeTransferProgress(
            AndroidUiState(activeTransfers = listOf(device(status = "AwaitingReceiverApproval", done = 0L)))
        )!!
        assertEquals("Waiting for the other device to accept", waiting.text)
        assertTrue(waiting.isIndeterminate)
    }

    @Test
    fun browserTransfersShowProgressWithoutPauseOrCancel() {
        val upload = summarizeTransferProgress(webState(browser()))!!
        assertEquals("Receiving from Browser (192.168.1.5) (25%)", upload.title)
        assertEquals("25.0 MB of 100.0 MB • 5.0 MB/s • holiday.mp4", upload.text)
        assertFalse(upload.canPauseAndCancel)

        val batch = summarizeTransferProgress(webState(browser(count = 12)))!!
        assertTrue(batch.text.endsWith("File 12 of 12"))
        val download = summarizeTransferProgress(webState(browser(receiving = false)))!!
        assertTrue(download.title.startsWith("Sending to "))
    }

    @Test
    fun severalTransfersAreAddedUpAndFinishedOnesAreLeftOut() {
        val both = webState(browser()).copy(
            activeTransfers = listOf(device(), device(terminal = true, done = 99 * mb))
        )
        val summary = summarizeTransferProgress(both)!!
        assertEquals("2 transfers (35%)", summary.title)
        assertEquals("70.0 MB of 200.0 MB • 17.0 MB/s", summary.text)

        assertNull(summarizeTransferProgress(AndroidUiState(activeTransfers = listOf(device(terminal = true)))))
        assertNull(summarizeTransferProgress(webState(browser()).copy(browserShareRunning = false)))
    }

    @Test
    fun notificationCarriesTheProgressBarTheNewIconAndTheBrandColour() {
        val service = Robolectric.buildService(NexSendTransferService::class.java).get()
        for (state in listOf(AndroidUiState(activeTransfers = listOf(device())), webState(browser()))) {
            val expected = summarizeTransferProgress(state)!!
            val notification = service.buildNotification(state)
            val extras = notification.extras
            assertEquals(100, extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            assertEquals(expected.percent, extras.getInt(Notification.EXTRA_PROGRESS))
            assertEquals(expected.title, extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(R.drawable.ic_stat_nexsend, notification.smallIcon.resId)
            assertEquals(0xFFA3423F.toInt(), notification.color)
            assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        }
        val idle = service.buildNotification(AndroidUiState())
        assertEquals(0, idle.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
        assertEquals(0xFFA3423F.toInt(), idle.color)
    }

    @Test
    fun `pause and resume follow the transfers that run, not the last tap`() {
        val pausedOne = AndroidUiState(activeTransfers = listOf(device(paused = true)))
        assertTrue("paused one by one in the app", pausedOne.isEverythingPaused)
        val oneStillRuns = AndroidUiState(
            isAllPaused = true,
            activeTransfers = listOf(device(paused = true), device(direction = "Receiving"), device(terminal = true))
        )
        assertFalse(oneStillRuns.isEverythingPaused)
        assertTrue(AndroidUiState(isAllPaused = true).isEverythingPaused)
    }
}
