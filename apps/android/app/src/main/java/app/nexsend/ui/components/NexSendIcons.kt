package app.nexsend.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp 24dp Material-style geometric ImageVector icons so NexSend renders uniform
 * high-contrast icons across all densities without heavyweight dependency bloat or
 * un-accessible Canvas placeholders.
 */
object NexSendIcons {

    private fun strokeIcon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).apply(block).build()

    private val strokeBrush = SolidColor(Color.Black)

    val Send: ImageVector by lazy {
        strokeIcon("Send") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 19f); lineTo(12f, 5f)
                moveTo(5f, 12f); lineTo(12f, 5f); lineTo(19f, 12f)
            }
        }
    }

    val Receive: ImageVector by lazy {
        strokeIcon("Receive") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 4f); lineTo(12f, 16f)
                moveTo(7f, 11f); lineTo(12f, 16f); lineTo(17f, 11f)
                moveTo(4f, 18f); lineTo(4f, 20f); lineTo(20f, 20f); lineTo(20f, 18f)
            }
        }
    }

    val WifiDirect: ImageVector by lazy {
        strokeIcon("WifiDirect") {
            path(stroke = strokeBrush, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
                moveTo(5f, 12.55f); curveTo(9f, 8.8f, 15f, 8.8f, 19f, 12.55f)
                moveTo(8.5f, 16f); curveTo(10.5f, 14.1f, 13.5f, 14.1f, 15.5f, 16f)
                moveTo(1.8f, 9.2f); curveTo(7.4f, 4.1f, 16.6f, 4.1f, 22.2f, 9.2f)
            }
            path(fill = strokeBrush) {
                moveTo(12f, 19.5f)
                moveToRelative(-1.5f, 0f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, 3f, 0f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, -3f, 0f)
            }
        }
    }

    val Bluetooth: ImageVector by lazy {
        strokeIcon("Bluetooth") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6.5f, 6.5f); lineTo(17.5f, 17.5f)
                lineTo(12f, 22f); lineTo(12f, 2f)
                lineTo(17.5f, 6.5f); lineTo(6.5f, 17.5f)
            }
        }
    }

    val QrScanner: ImageVector by lazy {
        strokeIcon("QrScanner") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 8f); lineTo(4f, 4f); lineTo(8f, 4f)
                moveTo(16f, 4f); lineTo(20f, 4f); lineTo(20f, 8f)
                moveTo(20f, 16f); lineTo(20f, 20f); lineTo(16f, 20f)
                moveTo(8f, 20f); lineTo(4f, 20f); lineTo(4f, 16f)
                moveTo(7f, 12f); lineTo(17f, 12f)
            }
        }
    }

    val WebLink: ImageVector by lazy {
        strokeIcon("WebLink") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(10f, 13f)
                arcToRelative(5f, 5f, 0f, false, false, 7.54f, 0.54f)
                lineTo(20.5f, 10.5f)
                arcToRelative(5f, 5f, 0f, false, false, -7.07f, -7.07f)
                lineTo(11.7f, 5.1f)
                moveTo(14f, 11f)
                arcToRelative(5f, 5f, 0f, false, false, -7.54f, -0.54f)
                lineTo(3.5f, 13.5f)
                arcToRelative(5f, 5f, 0f, false, false, 7.07f, 7.07f)
                lineTo(12.2f, 18.9f)
            }
        }
    }

    val Folder: ImageVector by lazy {
        strokeIcon("Folder") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 6f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, -2f)
                lineTo(9.5f, 4f); lineTo(11.5f, 6.5f); lineTo(19f, 6.5f)
                arcToRelative(2f, 2f, 0f, false, true, 2f, 2f)
                lineTo(21f, 18f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, 2f)
                lineTo(5f, 20f)
                arcToRelative(2f, 2f, 0f, false, true, -2f, -2f)
                close()
            }
        }
    }

    val Photo: ImageVector by lazy {
        strokeIcon("Photo") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 4f); lineTo(20f, 4f); lineTo(20f, 20f); lineTo(4f, 20f); close()
                moveTo(4f, 16f); lineTo(9f, 11f); lineTo(14f, 16f)
                moveTo(13f, 14f); lineTo(16f, 11f); lineTo(20f, 15f)
            }
            path(fill = strokeBrush) {
                moveTo(8.5f, 8.5f)
                moveToRelative(-1.5f, 0f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, 3f, 0f)
                arcToRelative(1.5f, 1.5f, 0f, true, true, -3f, 0f)
            }
        }
    }

    val Video: ImageVector by lazy {
        strokeIcon("Video") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 6f); lineTo(15f, 6f); lineTo(15f, 18f); lineTo(3f, 18f); close()
                moveTo(15f, 10f); lineTo(21f, 7f); lineTo(21f, 17f); lineTo(15f, 14f); close()
            }
        }
    }

    val Audio: ImageVector by lazy {
        strokeIcon("Audio") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9f, 18f); lineTo(9f, 5f); lineTo(19f, 3f); lineTo(19f, 16f)
                moveTo(7f, 18f)
                arcToRelative(2f, 2f, 0f, true, true, 4f, 0f)
                arcToRelative(2f, 2f, 0f, true, true, -4f, 0f)
                moveTo(15f, 16f)
                arcToRelative(2f, 2f, 0f, true, true, 4f, 0f)
                arcToRelative(2f, 2f, 0f, true, true, -4f, 0f)
            }
        }
    }

    val Document: ImageVector by lazy {
        strokeIcon("Document") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(6f, 2f); lineTo(14f, 2f); lineTo(19f, 7f); lineTo(19f, 21f); lineTo(6f, 21f); close()
                moveTo(14f, 2f); lineTo(14f, 7f); lineTo(19f, 7f)
                moveTo(9f, 12f); lineTo(16f, 12f)
                moveTo(9f, 16f); lineTo(16f, 16f)
            }
        }
    }

    val Apps: ImageVector by lazy {
        strokeIcon("Apps") {
            path(stroke = strokeBrush, strokeLineWidth = 2f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 4f); lineTo(10f, 4f); lineTo(10f, 10f); lineTo(4f, 10f); close()
                moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f); lineTo(14f, 10f); close()
                moveTo(4f, 14f); lineTo(10f, 14f); lineTo(10f, 20f); lineTo(4f, 20f); close()
                moveTo(14f, 14f); lineTo(20f, 14f); lineTo(20f, 20f); lineTo(14f, 20f); close()
            }
        }
    }

    val Archive: ImageVector by lazy {
        strokeIcon("Archive") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 4f); lineTo(20f, 4f); lineTo(20f, 8f); lineTo(4f, 8f); close()
                moveTo(5f, 8f); lineTo(5f, 20f); lineTo(19f, 20f); lineTo(19f, 8f)
                moveTo(10f, 12f); lineTo(14f, 12f)
            }
        }
    }

    val Lock: ImageVector by lazy {
        strokeIcon("Lock") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(5f, 11f); lineTo(19f, 11f); lineTo(19f, 21f); lineTo(5f, 21f); close()
                moveTo(8f, 11f); lineTo(8f, 7f)
                arcToRelative(4f, 4f, 0f, false, true, 8f, 0f)
                lineTo(16f, 11f)
            }
        }
    }

    val Trash: ImageVector by lazy {
        strokeIcon("Trash") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 6f); lineTo(20f, 6f)
                moveTo(9f, 6f); lineTo(9f, 3f); lineTo(15f, 3f); lineTo(15f, 6f)
                moveTo(6f, 6f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 6f)
            }
        }
    }

    val PhoneClone: ImageVector by lazy {
        strokeIcon("PhoneClone") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(4f, 4f); lineTo(13f, 4f); lineTo(13f, 17f); lineTo(4f, 17f); close()
                moveTo(11f, 7f); lineTo(20f, 7f); lineTo(20f, 20f); lineTo(11f, 20f); close()
            }
        }
    }

    val StorageChart: ImageVector by lazy {
        strokeIcon("StorageChart") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(18f, 20f); lineTo(18f, 10f)
                moveTo(12f, 20f); lineTo(12f, 4f)
                moveTo(6f, 20f); lineTo(6f, 14f)
            }
        }
    }

    val Devices: ImageVector by lazy {
        strokeIcon("Devices") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(3f, 5f); lineTo(17f, 5f); lineTo(17f, 15f); lineTo(3f, 15f); close()
                moveTo(7f, 19f); lineTo(13f, 19f)
                moveTo(15f, 9f); lineTo(21f, 9f); lineTo(21f, 20f); lineTo(15f, 20f); close()
            }
        }
    }

    val Group: ImageVector by lazy {
        strokeIcon("Group") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(16f, 21f); lineTo(16f, 19f)
                arcToRelative(4f, 4f, 0f, false, false, -4f, -4f)
                lineTo(6f, 15f)
                arcToRelative(4f, 4f, 0f, false, false, -4f, 4f)
                lineTo(2f, 21f)
                moveTo(9f, 7f)
                arcToRelative(4f, 4f, 0f, true, true, 0f, 8f)
                arcToRelative(4f, 4f, 0f, true, true, 0f, -8f)
                moveTo(22f, 21f); lineTo(22f, 19f)
                arcToRelative(3.5f, 3.5f, 0f, false, false, -2.5f, -3.3f)
                moveTo(17f, 5.2f)
                arcToRelative(3.5f, 3.5f, 0f, false, true, 0f, 6.6f)
            }
        }
    }

    val Pause: ImageVector by lazy {
        strokeIcon("Pause") {
            path(fill = strokeBrush) {
                moveTo(6f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(6f, 19f); close()
                moveTo(14f, 5f); lineTo(18f, 5f); lineTo(18f, 19f); lineTo(14f, 19f); close()
            }
        }
    }

    val Play: ImageVector by lazy {
        strokeIcon("Play") {
            path(fill = strokeBrush) {
                moveTo(7f, 4f); lineTo(19f, 12f); lineTo(7f, 20f); close()
            }
        }
    }

    val Copy: ImageVector by lazy {
        strokeIcon("Copy") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(9f, 9f); lineTo(20f, 9f); lineTo(20f, 20f); lineTo(9f, 20f); close()
                moveTo(5f, 15f); lineTo(4f, 15f); lineTo(4f, 4f); lineTo(15f, 4f); lineTo(15f, 5f)
            }
        }
    }

    val Paste: ImageVector by lazy {
        strokeIcon("Paste") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(8f, 4f); lineTo(16f, 4f); lineTo(16f, 6f); lineTo(8f, 6f); close()
                moveTo(16f, 5f); lineTo(19f, 5f); lineTo(19f, 21f); lineTo(5f, 21f); lineTo(5f, 5f); lineTo(8f, 5f)
            }
        }
    }

    val SwapArrows: ImageVector by lazy {
        strokeIcon("SwapArrows") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(7f, 16f); lineTo(3f, 12f); lineTo(7f, 8f)
                moveTo(3f, 12f); lineTo(16f, 12f)
                moveTo(17f, 8f); lineTo(21f, 12f); lineTo(17f, 16f)
            }
        }
    }

    val Flash: ImageVector by lazy {
        strokeIcon("Flash") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(13f, 2f); lineTo(4f, 14f); lineTo(12f, 14f); lineTo(11f, 22f); lineTo(20f, 10f); lineTo(12f, 10f); close()
            }
        }
    }

    val Share: ImageVector by lazy {
        strokeIcon("Share") {
            path(
                stroke = strokeBrush,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(18f, 5f); moveToRelative(-2.5f, 0f); arcToRelative(2.5f, 2.5f, 0f, true, true, 5f, 0f); arcToRelative(2.5f, 2.5f, 0f, true, true, -5f, 0f)
                moveTo(6f, 12f); moveToRelative(-2.5f, 0f); arcToRelative(2.5f, 2.5f, 0f, true, true, 5f, 0f); arcToRelative(2.5f, 2.5f, 0f, true, true, -5f, 0f)
                moveTo(18f, 19f); moveToRelative(-2.5f, 0f); arcToRelative(2.5f, 2.5f, 0f, true, true, 5f, 0f); arcToRelative(2.5f, 2.5f, 0f, true, true, -5f, 0f)
                moveTo(8.2f, 10.9f); lineTo(15.8f, 6.1f)
                moveTo(8.2f, 13.1f); lineTo(15.8f, 17.9f)
            }
        }
    }
}
