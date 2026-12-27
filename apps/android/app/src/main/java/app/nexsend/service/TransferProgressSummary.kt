package app.nexsend.service

import app.nexsend.bridge.ActiveTransferUiModel
import app.nexsend.bridge.AndroidUiState
import app.nexsend.bridge.BrowserTransferUiModel
import app.nexsend.bridge.NexSendAndroidBridge

/** What the ongoing notification shows while something is being sent or received. */
data class TransferProgressSummary(
    val title: String,
    val text: String,
    val percent: Int,
    val isIndeterminate: Boolean,
    val isPaused: Boolean,
    /** Pause and Cancel act on transfers between devices; browser transfers have neither. */
    val canPauseAndCancel: Boolean
)

/** Sums up all running transfers, or returns `null` when there are none. */
fun summarizeTransferProgress(state: AndroidUiState): TransferProgressSummary? {
    val devices = state.activeTransfers.filter { !it.isTerminal }
    val browsers = if (state.browserShareRunning) state.browserTransfers else emptyList()
    return when {
        devices.isEmpty() && browsers.isEmpty() -> null
        devices.size == 1 && browsers.isEmpty() -> summarizeDevice(devices.single())
        devices.isEmpty() && browsers.size == 1 -> summarizeBrowser(browsers.single())
        else -> summarizeSeveral(devices, browsers)
    }
}

private fun summarizeDevice(transfer: ActiveTransferUiModel): TransferProgressSummary {
    val percent = (transfer.percentComplete * 100f).toInt().coerceIn(0, 100)
    val receiving = transfer.direction.equals("Receiving", ignoreCase = true)
    val action = if (receiving) "Receiving from" else "Sending to"
    val waiting = when (transfer.statusLabel) {
        "Queued" -> "Connecting"
        "AwaitingReceiverApproval" -> if (receiving) "Waiting for your answer" else "Waiting for the other device to accept"
        "VerifyingIntegrity" -> "Checking the files"
        else -> null
    }
    val text = transfer.codeToCompare?.let { "Code $it. Waiting for the other device to accept" } ?: waiting ?: progressText(
        transfer.bytesTransferred,
        transfer.totalBytes,
        if (transfer.isPaused) 0L else transfer.speedBytesPerSec,
        if (transfer.isPaused) null else transfer.etaSeconds
    )
    return TransferProgressSummary(
        title = if (transfer.isPaused) {
            "Paused: ${transfer.peerName} ($percent%)"
        } else {
            "$action ${transfer.peerName} ($percent%)"
        },
        text = text,
        percent = percent,
        isIndeterminate = percent == 0 && !transfer.isPaused,
        isPaused = transfer.isPaused,
        canPauseAndCancel = true
    )
}

private fun summarizeBrowser(transfer: BrowserTransferUiModel): TransferProgressSummary {
    val percent = percentOf(transfer.bytesTransferred, transfer.totalBytes)
    val action = if (transfer.isReceiving) "Receiving from" else "Sending to"
    val file = if (transfer.fileCount > 1) {
        "File ${transfer.fileIndex} of ${transfer.fileCount}"
    } else {
        transfer.fileName
    }
    val progress = progressText(
        transfer.bytesTransferred,
        transfer.totalBytes,
        transfer.speedBytesPerSec,
        null
    )
    return TransferProgressSummary(
        title = "$action ${transfer.visitorLabel} ($percent%)",
        text = "$progress • $file",
        percent = percent,
        isIndeterminate = percent == 0,
        isPaused = false,
        canPauseAndCancel = false
    )
}

private fun summarizeSeveral(
    devices: List<ActiveTransferUiModel>,
    browsers: List<BrowserTransferUiModel>
): TransferProgressSummary {
    val done = devices.sumOf { it.bytesTransferred } + browsers.sumOf { it.bytesTransferred }
    val total = devices.sumOf { it.totalBytes } + browsers.sumOf { it.totalBytes }
    val speed = devices.filter { !it.isPaused }.sumOf { it.speedBytesPerSec } +
        browsers.sumOf { it.speedBytesPerSec }
    val percent = percentOf(done, total)
    return TransferProgressSummary(
        title = "${devices.size + browsers.size} transfers ($percent%)",
        text = progressText(done, total, speed, null),
        percent = percent,
        isIndeterminate = percent == 0,
        isPaused = devices.isNotEmpty() && devices.all { it.isPaused },
        canPauseAndCancel = devices.isNotEmpty()
    )
}

private fun percentOf(done: Long, total: Long): Int =
    if (total <= 0L) 0 else (done.toDouble() / total * 100.0).toInt().coerceIn(0, 100)

private fun progressText(done: Long, total: Long, speed: Long, etaSeconds: Long?): String = buildList {
    val size = NexSendAndroidBridge.formatShortSize(done)
    add(if (total > 0L) "$size of ${NexSendAndroidBridge.formatShortSize(total)}" else size)
    if (speed > 0L) add(NexSendAndroidBridge.formatTransferSpeed(speed))
    if (etaSeconds != null && etaSeconds > 0L) {
        add(if (etaSeconds >= 60L) "${etaSeconds / 60} min left" else "$etaSeconds s left")
    }
}.joinToString(" • ")
