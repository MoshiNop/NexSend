package app.nexsend.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * ISO/IEC 18004 QR Code encoder (Versions 1..5, ECC Level L, Byte mode).
 */
object QrEncoderIso18004 {
    private data class QrVersionSpec(val size: Int, val maxBytes: Int, val dataCw: Int, val eccCw: Int, val alignCoord: Int?)

    private val versions = listOf(
        QrVersionSpec(21, 17, 19, 7, null),
        QrVersionSpec(25, 32, 34, 10, 18),
        QrVersionSpec(29, 53, 55, 15, 22),
        QrVersionSpec(33, 78, 80, 20, 26),
        QrVersionSpec(37, 106, 108, 26, 30)
    )

    fun encodeQrMatrix(text: String): Array<BooleanArray> {
        val raw = text.toByteArray(Charsets.UTF_8)
        val spec = versions.firstOrNull { raw.size <= it.maxBytes } ?: versions.last()
        val payload = if (raw.size > spec.maxBytes) raw.copyOf(spec.maxBytes) else raw
        val size = spec.size
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }

        fun setFunc(r: Int, c: Int, dark: Boolean) {
            if (r in 0 until size && c in 0 until size) {
                modules[r][c] = dark
                isFunction[r][c] = true
            }
        }

        fun drawFinder(topR: Int, leftC: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = topR + dr
                    val c = leftC + dc
                    if (r in 0 until size && c in 0 until size) {
                        val inOuter = dr in 0..6 && dc in 0..6 && (dr == 0 || dr == 6 || dc == 0 || dc == 6)
                        val inInner = dr in 2..4 && dc in 2..4
                        setFunc(r, c, inOuter || inInner)
                    }
                }
            }
        }

        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        for (i in 8 until size - 8) {
            setFunc(6, i, i % 2 == 0)
            setFunc(i, 6, i % 2 == 0)
        }

        spec.alignCoord?.let { ac ->
            for (dr in -2..2) {
                for (dc in -2..2) {
                    val dark = dr == -2 || dr == 2 || dc == -2 || dc == 2 || (dr == 0 && dc == 0)
                    setFunc(ac + dr, ac + dc, dark)
                }
            }
        }

        for (i in 0..8) {
            if (!isFunction[8][i]) setFunc(8, i, false)
            if (!isFunction[i][8]) setFunc(i, 8, false)
        }
        for (i in 0..7) {
            if (!isFunction[8][size - 1 - i]) setFunc(8, size - 1 - i, false)
            if (!isFunction[size - 1 - i][8]) setFunc(size - 1 - i, 8, false)
        }
        setFunc(size - 8, 8, true)

        val totalDataBits = spec.dataCw * 8
        val bits = ArrayList<Int>(totalDataBits)
        fun pushBits(value: Int, len: Int) {
            for (i in len - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        pushBits(0b0100, 4)
        pushBits(payload.size, 8)
        for (b in payload) pushBits(b.toInt() and 0xFF, 8)
        repeat(4) { if (bits.size < totalDataBits) bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)
        val padBytes = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        while (bits.size < totalDataBits) {
            pushBits(padBytes[padIdx % 2], 8)
            padIdx++
        }

        val dataCodewords = IntArray(spec.dataCw) { idx ->
            var v = 0
            for (b in 0..7) v = (v shl 1) or bits[idx * 8 + b]
            v
        }

        val eccLen = spec.eccCw
        val gen = IntArray(eccLen).apply { this[eccLen - 1] = 1 }
        var root = 1
        fun gfMul(x: Int, y: Int): Int {
            var res = 0
            var a = x
            var b = y
            for (i in 0..7) {
                if ((b and 1) != 0) res = res xor a
                val hi = a and 0x80
                a = (a shl 1) and 0xFF
                if (hi != 0) a = a xor 0x1D
                b = b ushr 1
            }
            return res
        }
        repeat(eccLen) {
            for (j in 0 until eccLen) {
                gen[j] = gfMul(gen[j], root)
                if (j + 1 < eccLen) gen[j] = gen[j] xor gen[j + 1]
            }
            root = gfMul(root, 2)
        }
        val ecc = IntArray(eccLen)
        for (b in dataCodewords) {
            val factor = b xor ecc[0]
            for (j in 0 until eccLen - 1) ecc[j] = ecc[j + 1] xor gfMul(gen[j], factor)
            ecc[eccLen - 1] = gfMul(gen[eccLen - 1], factor)
        }

        val allBytes = IntArray(spec.dataCw + eccLen)
        System.arraycopy(dataCodewords, 0, allBytes, 0, spec.dataCw)
        System.arraycopy(ecc, 0, allBytes, spec.dataCw, eccLen)

        var bitIdx = 0
        var right = size - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                val r = if (upward) size - 1 - vert else vert
                for (j in 0..1) {
                    val c = right - j
                    if (!isFunction[r][c]) {
                        val dark = if (bitIdx < allBytes.size * 8) {
                            ((allBytes[bitIdx / 8] ushr (7 - (bitIdx % 8))) and 1) != 0
                        } else false
                        modules[r][c] = dark xor ((r + c) % 2 == 0)
                        bitIdx++
                    }
                }
            }
            upward = !upward
            right -= 2
        }

        val formatBits = 0x77C4
        for (i in 0..5) setFunc(8, i, ((formatBits ushr i) and 1) != 0)
        setFunc(8, 7, ((formatBits ushr 6) and 1) != 0)
        setFunc(8, 8, ((formatBits ushr 7) and 1) != 0)
        setFunc(7, 8, ((formatBits ushr 8) and 1) != 0)
        for (i in 9..14) setFunc(14 - i, 8, ((formatBits ushr i) and 1) != 0)
        for (i in 0..7) setFunc(size - 1 - i, 8, ((formatBits ushr i) and 1) != 0)
        for (i in 8..14) setFunc(8, size - 15 + i, ((formatBits ushr i) and 1) != 0)

        return modules
    }
}

@Composable
fun RealQrCodeView(
    payload: String,
    modifier: Modifier = Modifier
) {
    val matrix = remember(payload) { QrEncoderIso18004.encodeQrMatrix(payload) }
    Surface(
        modifier = modifier.semantics {
            contentDescription = "QR code for $payload"
        },
        shape = RoundedCornerShape(14.dp),
        color = Color.White
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(10.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val grid = matrix.size
                val cell = size.minDimension / grid
                val offsetX = (size.width - cell * grid) / 2f
                val offsetY = (size.height - cell * grid) / 2f
                for (r in 0 until grid) {
                    for (c in 0 until grid) {
                        if (matrix[r][c]) {
                            drawRect(
                                color = Color(0xFF141414),
                                topLeft = Offset(offsetX + c * cell, offsetY + r * cell),
                                size = Size(cell * 1.02f, cell * 1.02f)
                            )
                        }
                    }
                }
            }
        }
    }
}
