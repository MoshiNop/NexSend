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
 * Pure Kotlin ISO/IEC 18004 QR encoder (Byte mode, ECC Level L, Versions 1..18, up to 718 UTF-8 bytes)
 * with Reed-Solomon multi-block interleaving, v7+ version info blocks, BCH format info, and
 * 8-mask penalty evaluation matching `crates/nexsend-core/src/qr.rs`.
 */
object QrEncoderIso18004 {

    private data class VersionSpec(
        val version: Int,
        val size: Int,
        val totalDataCw: Int,
        val eccPerBlock: Int,
        val g1Blocks: Int,
        val g1DataCw: Int,
        val g2Blocks: Int,
        val g2DataCw: Int,
        val alignCoords: IntArray,
        val maxBytes: Int
    )

    private val versions = arrayOf(
        VersionSpec(1, 21, 19, 7, 1, 19, 0, 0, intArrayOf(), 17),
        VersionSpec(2, 25, 34, 10, 1, 34, 0, 0, intArrayOf(6, 18), 32),
        VersionSpec(3, 29, 55, 15, 1, 55, 0, 0, intArrayOf(6, 22), 53),
        VersionSpec(4, 33, 80, 20, 1, 80, 0, 0, intArrayOf(6, 26), 78),
        VersionSpec(5, 37, 108, 26, 1, 108, 0, 0, intArrayOf(6, 30), 106),
        VersionSpec(6, 41, 136, 18, 2, 68, 0, 0, intArrayOf(6, 34), 134),
        VersionSpec(7, 45, 156, 20, 2, 78, 0, 0, intArrayOf(6, 22, 38), 154),
        VersionSpec(8, 49, 194, 24, 2, 97, 0, 0, intArrayOf(6, 24, 42), 192),
        VersionSpec(9, 53, 232, 30, 2, 116, 0, 0, intArrayOf(6, 26, 46), 230),
        VersionSpec(10, 57, 274, 18, 2, 68, 2, 69, intArrayOf(6, 28, 50), 271),
        VersionSpec(11, 61, 324, 20, 4, 81, 0, 0, intArrayOf(6, 30, 54), 321),
        VersionSpec(12, 65, 370, 24, 2, 92, 2, 93, intArrayOf(6, 32, 58), 367),
        VersionSpec(13, 69, 428, 26, 4, 107, 0, 0, intArrayOf(6, 34, 62), 425),
        VersionSpec(14, 73, 461, 30, 3, 115, 1, 116, intArrayOf(6, 26, 46, 66), 458),
        VersionSpec(15, 77, 523, 22, 5, 87, 1, 88, intArrayOf(6, 26, 48, 70), 520),
        VersionSpec(16, 81, 589, 24, 5, 98, 1, 99, intArrayOf(6, 26, 50, 74), 586),
        VersionSpec(17, 85, 647, 28, 1, 107, 5, 108, intArrayOf(6, 30, 54, 78), 644),
        VersionSpec(18, 89, 721, 30, 5, 120, 1, 121, intArrayOf(6, 30, 56, 82), 718)
    )

    fun encodeQrMatrix(text: String): Array<BooleanArray> {
        val raw = text.toByteArray(Charsets.UTF_8)
        val spec = versions.firstOrNull { raw.size <= it.maxBytes } ?: versions.last()
        val dataBytes = if (raw.size > spec.maxBytes) raw.copyOf(spec.maxBytes) else raw

        val bits = ArrayList<Int>(spec.totalDataCw * 8)
        pushBits(bits, 0b0100, 4) // Byte mode
        val charCountBits = if (spec.version >= 10) 16 else 8
        pushBits(bits, dataBytes.size, charCountBits)
        for (b in dataBytes) {
            pushBits(bits, b.toInt() and 0xFF, 8)
        }

        val maxBits = spec.totalDataCw * 8
        val termBits = minOf(4, maxBits - bits.size)
        repeat(termBits) { bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)

        val codewords = ByteArray(spec.totalDataCw)
        val byteCount = bits.size / 8
        for (i in 0 until byteCount) {
            var v = 0
            for (b in 0..7) {
                v = (v shl 1) or bits[i * 8 + b]
            }
            codewords[i] = v.toByte()
        }
        var padIdx = 0
        val padBytes = intArrayOf(0xEC, 0x11)
        for (i in byteCount until spec.totalDataCw) {
            codewords[i] = padBytes[padIdx % 2].toByte()
            padIdx++
        }

        val allCodewords = interleaveBlocksWithEcc(codewords, spec)
        val size = spec.size
        val baseModules = BooleanArray(size * size)
        val isFunc = BooleanArray(size * size)

        placeFunctionPatterns(spec, baseModules, isFunc)
        placeDataBits(size, allCodewords, baseModules, isFunc)

        var bestPenalty = Int.MAX_VALUE
        var bestMask = 0
        var bestModules = baseModules
        for (mask in 0..7) {
            val candidate = baseModules.clone()
            applyMask(size, mask, candidate, isFunc)
            applyFormatInfo(size, mask, candidate, isFunc)
            val score = penaltyScore(size, candidate)
            if (score < bestPenalty) {
                bestPenalty = score
                bestMask = mask
                bestModules = candidate
            }
        }
        if (bestMask < 0) {
            applyFormatInfo(size, 0, bestModules, isFunc)
        }

        return Array(size) { r ->
            BooleanArray(size) { c ->
                bestModules[r * size + c]
            }
        }
    }

    private fun pushBits(out: MutableList<Int>, value: Int, len: Int) {
        for (i in (len - 1) downTo 0) {
            out.add((value ushr i) and 1)
        }
    }

    private fun gfMul(xInit: Int, yInit: Int): Int {
        var x = xInit and 0xFF
        var y = yInit and 0xFF
        var res = 0
        for (i in 0 until 8) {
            if ((y and 1) != 0) res = res xor x
            val hi = x and 0x80
            x = (x shl 1) and 0xFF
            if (hi != 0) x = x xor 0x1D
            y = y ushr 1
        }
        return res
    }

    private fun rsGenerator(eccLen: Int): IntArray {
        val gen = IntArray(eccLen)
        gen[eccLen - 1] = 1
        var root = 1
        for (i in 0 until eccLen) {
            for (j in 0 until eccLen) {
                gen[j] = gfMul(gen[j], root)
                if (j + 1 < eccLen) gen[j] = gen[j] xor gen[j + 1]
            }
            root = gfMul(root, 0x02)
        }
        return gen
    }

    private fun rsRemainder(data: ByteArray, gen: IntArray): ByteArray {
        val eccLen = gen.size
        val rem = IntArray(eccLen)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor rem[0]
            System.arraycopy(rem, 1, rem, 0, eccLen - 1)
            rem[eccLen - 1] = 0
            for (j in 0 until eccLen) {
                rem[j] = rem[j] xor gfMul(gen[j], factor)
            }
        }
        return ByteArray(eccLen) { rem[it].toByte() }
    }

    private fun interleaveBlocksWithEcc(dataCw: ByteArray, spec: VersionSpec): ByteArray {
        val gen = rsGenerator(spec.eccPerBlock)
        val dataBlocks = ArrayList<ByteArray>(spec.g1Blocks + spec.g2Blocks)
        val eccBlocks = ArrayList<ByteArray>(spec.g1Blocks + spec.g2Blocks)

        var offset = 0
        repeat(spec.g1Blocks) {
            val block = dataCw.copyOfRange(offset, offset + spec.g1DataCw)
            eccBlocks.add(rsRemainder(block, gen))
            dataBlocks.add(block)
            offset += spec.g1DataCw
        }
        repeat(spec.g2Blocks) {
            val block = dataCw.copyOfRange(offset, offset + spec.g2DataCw)
            eccBlocks.add(rsRemainder(block, gen))
            dataBlocks.add(block)
            offset += spec.g2DataCw
        }

        val maxDataLen = maxOf(spec.g1DataCw, spec.g2DataCw)
        val totalOut = dataCw.size + (spec.g1Blocks + spec.g2Blocks) * spec.eccPerBlock
        val out = ByteArray(totalOut)
        var cursor = 0
        for (col in 0 until maxDataLen) {
            for (block in dataBlocks) {
                if (col < block.size) {
                    out[cursor++] = block[col]
                }
            }
        }
        for (col in 0 until spec.eccPerBlock) {
            for (ecc in eccBlocks) {
                out[cursor++] = ecc[col]
            }
        }
        return out
    }

    private fun setFunc(
        size: Int,
        modules: BooleanArray,
        isFunc: BooleanArray,
        r: Int,
        c: Int,
        dark: Boolean
    ) {
        if (r in 0 until size && c in 0 until size) {
            val idx = r * size + c
            modules[idx] = dark
            isFunc[idx] = true
        }
    }

    private fun placeFunctionPatterns(spec: VersionSpec, modules: BooleanArray, isFunc: BooleanArray) {
        val size = spec.size
        fun drawFinder(topR: Int, leftC: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val inOuter = dr in 0..6 && dc in 0..6 && (dr == 0 || dr == 6 || dc == 0 || dc == 6)
                    val inInner = dr in 2..4 && dc in 2..4
                    setFunc(size, modules, isFunc, topR + dr, leftC + dc, inOuter || inInner)
                }
            }
        }

        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)

        for (i in 8 until size - 8) {
            val dark = (i % 2) == 0
            setFunc(size, modules, isFunc, 6, i, dark)
            setFunc(size, modules, isFunc, i, 6, dark)
        }

        for (ar in spec.alignCoords) {
            for (ac in spec.alignCoords) {
                if ((ar == 6 && ac == 6) ||
                    (ar == 6 && ac == size - 7) ||
                    (ar == size - 7 && ac == 6)
                ) continue
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val dark = kotlin.math.abs(dr) == 2 || kotlin.math.abs(dc) == 2 || (dr == 0 && dc == 0)
                        setFunc(size, modules, isFunc, ar + dr, ac + dc, dark)
                    }
                }
            }
        }

        val dummy = BooleanArray(size * size)
        applyFormatInfo(size, 0, dummy, isFunc)
        setFunc(size, modules, isFunc, size - 8, 8, true)

        if (spec.version >= 7) {
            var rem = spec.version
            repeat(12) {
                rem = (rem shl 1) xor (((rem ushr 11) and 1) * 0x1F25)
            }
            val bits = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val dark = ((bits ushr i) and 1) != 0
                val a = size - 11 + (i % 3)
                val b = i / 3
                setFunc(size, modules, isFunc, a, b, dark)
                setFunc(size, modules, isFunc, b, a, dark)
            }
        }
    }

    private fun applyFormatInfo(size: Int, mask: Int, modules: BooleanArray, isFunc: BooleanArray) {
        val data = (0b01 shl 3) or (mask and 0b111) // ECC Level L = 01
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor (((rem ushr 9) and 1) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        for (i in 0..5) {
            setFunc(size, modules, isFunc, 8, i, ((bits ushr (14 - i)) and 1) != 0)
        }
        setFunc(size, modules, isFunc, 8, 7, ((bits ushr 8) and 1) != 0)
        setFunc(size, modules, isFunc, 8, 8, ((bits ushr 7) and 1) != 0)
        setFunc(size, modules, isFunc, 7, 8, ((bits ushr 6) and 1) != 0)
        for (i in 9 until 15) {
            setFunc(size, modules, isFunc, 14 - i, 8, ((bits ushr (14 - i)) and 1) != 0)
        }
        for (i in 0 until 7) {
            setFunc(size, modules, isFunc, size - 1 - i, 8, ((bits ushr (14 - i)) and 1) != 0)
        }
        for (i in 7 until 15) {
            setFunc(size, modules, isFunc, 8, size - 15 + i, ((bits ushr (14 - i)) and 1) != 0)
        }
        setFunc(size, modules, isFunc, size - 8, 8, true)
    }

    private fun placeDataBits(size: Int, codewords: ByteArray, modules: BooleanArray, isFunc: BooleanArray) {
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var right = size - 1

        while (right >= 1) {
            if (right == 6) right = 5
            val upward = (((size - 1 - right) / 2) % 2) == 0
            for (step in 0 until size) {
                val r = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val c = right - dx
                    val idx = r * size + c
                    if (!isFunc[idx]) {
                        val bit = if (bitIdx < totalBits) {
                            (((codewords[bitIdx / 8].toInt() and 0xFF) ushr (7 - (bitIdx % 8))) and 1) != 0
                        } else {
                            false
                        }
                        modules[idx] = bit
                        bitIdx++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(size: Int, mask: Int, modules: BooleanArray, isFunc: BooleanArray) {
        for (r in 0 until size) {
            for (c in 0 until size) {
                val idx = r * size + c
                if (isFunc[idx]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> (r / 2 + c / 3) % 2 == 0
                    5 -> (r * c) % 2 + (r * c) % 3 == 0
                    6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0
                    else -> ((r + c) % 2 + (r * c) % 3) % 2 == 0
                }
                if (invert) modules[idx] = !modules[idx]
            }
        }
    }

    private fun penaltyScore(size: Int, modules: BooleanArray): Int {
        var penalty = 0
        for (r in 0 until size) {
            var run = 1
            for (c in 1 until size) {
                if (modules[r * size + c] == modules[r * size + c - 1]) {
                    run++
                    if (run == 5) penalty += 3 else if (run > 5) penalty += 1
                } else {
                    run = 1
                }
            }
        }
        for (c in 0 until size) {
            var run = 1
            for (r in 1 until size) {
                if (modules[r * size + c] == modules[(r - 1) * size + c]) {
                    run++
                    if (run == 5) penalty += 3 else if (run > 5) penalty += 1
                } else {
                    run = 1
                }
            }
        }
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val color = modules[r * size + c]
                if (modules[r * size + c + 1] == color &&
                    modules[(r + 1) * size + c] == color &&
                    modules[(r + 1) * size + c + 1] == color
                ) {
                    penalty += 3
                }
            }
        }
        var darkCount = 0
        for (b in modules) if (b) darkCount++
        val pct = (darkCount * 100) / (size * size)
        penalty += (kotlin.math.abs(pct - 50) / 5) * 10
        return penalty
    }
}

@Composable
fun RealQrCodeView(
    payload: String,
    modifier: Modifier = Modifier,
    description: String = "QR code for pairing or web access"
) {
    val matrix = remember(payload) { QrEncoderIso18004.encodeQrMatrix(payload) }
    Surface(
        modifier = modifier.semantics {
            contentDescription = description
        },
        shape = RoundedCornerShape(14.dp),
        color = Color.White
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val grid = matrix.size
                val quiet = 4
                val totalModules = grid + quiet * 2
                val cell = size.minDimension / totalModules
                val offsetX = (size.width - cell * totalModules) / 2f + quiet * cell
                val offsetY = (size.height - cell * totalModules) / 2f + quiet * cell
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
