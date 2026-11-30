// QrEncoder.kt — собственный кодер QR-кода без внешних библиотек.
// Автор: SnowCat.
//
// Поддерживает байтовый режим, уровень коррекции M и версии 1–6. Версия
// выбирается по длине строки; маска фиксированная (0), поэтому форматная
// информация всегда согласована с данными. Матрица строится в фоновом потоке,
// а на экран попадает через GL-слой.

package ru.vpro.android.livetv

/**
 * Собственный кодер QR-кода без внешних библиотек.
 *
 * Байтовый режим, уровень коррекции M, версии 1–6.
 */
class QrEncoder private constructor(private val size: Int) {

    // MARK: - Вложенные типы

    /** Готовая матрица: тёмный модуль или светлый, без тихой зоны. */
    class Matrix(
        @JvmField val size: Int,
        private val modules: Array<BooleanArray>
    ) {
        fun dark(x: Int, y: Int): Boolean =
            x >= 0 && y >= 0 && x < size && y < size && modules[y][x]
    }

    private class BitBuffer(private val capacity: Int) {
        private val bits = BooleanArray(capacity)
        private var length = 0

        fun append(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                if (length < capacity) {
                    bits[length++] = ((value ushr i) and 1) != 0
                }
            }
        }

        fun length(): Int = length

        fun codewords(): ByteArray {
            val result = ByteArray(capacity / 8)
            for (i in 0 until capacity) {
                if (bits[i]) {
                    result[i ushr 3] = (result[i ushr 3].toInt() or (0x80 ushr (i and 7))).toByte()
                }
            }
            return result
        }
    }

    // MARK: - Свойства

    private val modules = Array(size) { BooleanArray(size) }
    private val function = Array(size) { BooleanArray(size) }

    // MARK: - Публичный интерфейс

    /** Построить QR-код уровня M, выбрав минимальную подходящую версию. */
    companion object {
        private const val EC_LEVEL_M = 0x00
        private const val MASK = 0

        private val ECC_PER_BLOCK = intArrayOf(0, 10, 16, 26, 18, 24, 16)
        private val BLOCK_COUNT = intArrayOf(0, 1, 1, 1, 2, 2, 4)
        private val BLOCK_DATA = intArrayOf(0, 16, 28, 44, 32, 43, 27)
        private val ALIGNMENT = arrayOf(
            intArrayOf(),
            intArrayOf(),
            intArrayOf(6, 18),
            intArrayOf(6, 22),
            intArrayOf(6, 26),
            intArrayOf(6, 30),
            intArrayOf(6, 34)
        )

        @JvmStatic
        fun encode(text: String?): Matrix? {
            if (text == null) return null
            val data = text.toByteArray(Charsets.UTF_8)
            val version = chooseVersion(data.size)
            if (version == 0) return null
            val encoder = QrEncoder(17 + version * 4)
            encoder.drawFunctionPatterns(version)
            val totalData = BLOCK_COUNT[version] * BLOCK_DATA[version]
            encoder.drawData(data, totalData)
            encoder.applyMask()
            return Matrix(encoder.size, encoder.modules)
        }

        // MARK: - Версия и данные

        private fun chooseVersion(byteLength: Int): Int {
            for (version in 1..6) {
                val totalData = BLOCK_COUNT[version] * BLOCK_DATA[version]
                if (byteLength <= totalData - 2) return version
            }
            return 0
        }
    }

    // MARK: - Приватные методы

    private fun drawData(content: ByteArray, totalDataCodewords: Int) {
        val capacityBits = totalDataCodewords * 8
        val buffer = BitBuffer(capacityBits)
        buffer.append(0x4, 4)
        buffer.append(content.size, 8)
        for (value in content) {
            buffer.append(value.toInt() and 0xFF, 8)
        }
        val terminator = minOf(4, capacityBits - buffer.length())
        buffer.append(0, terminator)
        while (buffer.length() % 8 != 0) {
            buffer.append(0, 1)
        }
        var useEc = true
        while (buffer.length() < capacityBits) {
            buffer.append(if (useEc) 0xEC else 0x11, 8)
            useEc = !useEc
        }

        val version = versionOf(size)
        val blockCount = BLOCK_COUNT[version]
        val dataPerBlock = BLOCK_DATA[version]
        val eccPerBlock = ECC_PER_BLOCK[version]
        val codewords = buffer.codewords()
        val blocks = Array(blockCount) { ByteArray(dataPerBlock) }
        var offset = 0
        for (i in 0 until blockCount) {
            System.arraycopy(codewords, offset, blocks[i], 0, dataPerBlock)
            offset += dataPerBlock
        }
        val divisor = reedSolomonDivisor(eccPerBlock)
        val eccBlocks = Array(blockCount) { b -> reedSolomonRemainder(blocks[b], divisor) }

        val bits = BooleanArray(totalDataCodewords * 8 + blockCount * eccPerBlock * 8)
        var bitIndex = 0
        for (i in 0 until dataPerBlock) {
            for (b in 0 until blockCount) {
                bitIndex = appendByte(bits, bitIndex, blocks[b][i])
            }
        }
        for (i in 0 until eccPerBlock) {
            for (b in 0 until blockCount) {
                bitIndex = appendByte(bits, bitIndex, eccBlocks[b][i])
            }
        }
        placeBits(bits)
    }

    private fun versionOf(size: Int): Int = (size - 17) / 4

    private fun appendByte(bits: BooleanArray, index: Int, value: Byte): Int {
        var idx = index
        for (i in 7 downTo 0) {
            bits[idx++] = ((value.toInt() ushr i) and 1) != 0
        }
        return idx
    }

    // MARK: - Шаблон матрицы

    private fun drawFunctionPatterns(version: Int) {
        for (i in 0 until size) {
            setFunction(6, i, i % 2 == 0)
            setFunction(i, 6, i % 2 == 0)
        }
        drawFinder(0, 0)
        drawFinder(size - 7, 0)
        drawFinder(0, size - 7)

        val centers = ALIGNMENT[version]
        for (cy in centers) {
            for (cx in centers) {
                if ((cx == 6 && cy == 6)
                    || (cx == 6 && cy == size - 7)
                    || (cx == size - 7 && cy == 6)
                ) continue
                drawAlignment(cx, cy)
            }
        }
        drawFormatBits()
        setFunction(8, size - 8, true)
    }

    private fun drawFinder(left: Int, top: Int) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val distance = maxOf(Math.abs(dx - 3), Math.abs(dy - 3))
                setFunction(left + dx, top + dy, distance != 2 && distance != 4)
            }
        }
    }

    private fun drawAlignment(centerX: Int, centerY: Int) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val distance = maxOf(Math.abs(dx), Math.abs(dy))
                setFunction(centerX + dx, centerY + dy, distance != 1)
            }
        }
    }

    private fun drawFormatBits() {
        val data = (EC_LEVEL_M shl 3) or MASK
        var remainder = data
        for (i in 0 until 10) {
            remainder = (remainder shl 1) xor ((remainder ushr 9) * 0x537)
        }
        val bits = ((data shl 10) or remainder) xor 0x5412

        for (i in 0..5) setFunction(8, i, bit(bits, i))
        setFunction(8, 7, bit(bits, 6))
        setFunction(8, 8, bit(bits, 7))
        setFunction(7, 8, bit(bits, 8))
        for (i in 9 until 15) setFunction(14 - i, 8, bit(bits, i))
        for (i in 0 until 8) setFunction(size - 1 - i, 8, bit(bits, i))
        for (i in 8 until 15) setFunction(8, size - 15 + i, bit(bits, i))
    }

    private fun placeBits(bits: BooleanArray) {
        var index = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!function[y][x] && index < bits.size) {
                        modules[y][x] = bits[index++]
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask() {
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (!function[y][x] && (x + y) % 2 == 0) {
                    modules[y][x] = !modules[y][x]
                }
            }
        }
    }

    private fun setFunction(x: Int, y: Int, dark: Boolean) {
        if (x < 0 || y < 0 || x >= size || y >= size) return
        modules[y][x] = dark
        function[y][x] = true
    }

    // MARK: - Код Рида — Соломона

    private fun reedSolomonDivisor(degree: Int): ByteArray {
        val result = ByteArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in result.indices) {
                result[j] = multiply(result[j].toInt() and 0xFF, root).toByte()
                if (j + 1 < result.size) {
                    result[j] = (result[j].toInt() xor (result[j + 1].toInt())).toByte()
                }
            }
            root = multiply(root, 0x02)
        }
        return result
    }

    private fun reedSolomonRemainder(data: ByteArray, divisor: ByteArray): ByteArray {
        val result = ByteArray(divisor.size)
        for (value in data) {
            val factor = (value.toInt() xor result[0].toInt()) and 0xFF
            System.arraycopy(result, 1, result, 0, result.size - 1)
            result[result.size - 1] = 0
            for (i in result.indices) {
                result[i] = (result[i].toInt() xor multiply(divisor[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return result
    }

    private fun multiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z and 0xFF
    }

    private fun bit(value: Int, index: Int): Boolean = ((value ushr index) and 1) != 0
}
