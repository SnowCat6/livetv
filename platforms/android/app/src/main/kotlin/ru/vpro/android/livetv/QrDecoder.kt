// QrDecoder.kt — чтение QR-кода связки из плоскости яркости YUV-кадра
// Автор: SnowCat.
//
// Собственный декодер без внешних алгоритмических библиотек. Камера отдаёт
// плоскость яркости (первые w*h байт YUV-кадра — это и есть Y). Декодер:
//   1) бинаризует кадр порогом Оцу и ищет три капстона (1:1:3:1:1);
//   2) строит гомографию по центрам капстонов и опорному узору выравнивания;
//   3) сэмплирует модули, читает формат/маску, снимает маску;
//   4) исправляет блоки Рида-Соломона и разбирает байтовый режим.
//
// Поддерживаются версии 1-6 и уровень коррекции M. Перебор четырёх поворотов:
// телефон наводит камеру как придётся.

package ru.vpro.android.livetv

// MARK: - Публичный интерфейс

/**
 * Декодер QR-кодов из плоскости яркости.
 * Автор: SnowCat.
 */
object QrDecoder {

    /**
     * Прочитать первый распознанный QR из плоскости яркости.
     * @param data байты Y-плоскости (длина >= width * height)
     * @param width ширина кадра
     * @param height высота кадра
     * @return строка из QR-кода или null, если код не найден
     */
    fun decode(data: ByteArray, width: Int, height: Int): String? {
        if (width == 0 || height == 0) return null
        if (data.size < width.toLong() * height) return null
        for (rotation in 0..3) {
            val text = decodeRotated(data, width, height, rotation)
            if (text != null) return text
        }
        return null
    }
}

// MARK: - Повороты кадра

/** Индекс источника с учётом поворота. */
private fun sourceCoords(x: Int, y: Int, width: Int, height: Int, rotation: Int): Int {
    val sx: Int
    val sy: Int
    when (rotation) {
        1 -> { sx = y; sy = height - 1 - x }
        2 -> { sx = width - 1 - x; sy = height - 1 - y }
        3 -> { sx = width - 1 - y; sy = x }
        else -> { sx = x; sy = y }
    }
    return sy * width + sx
}

/** Один поворот: координаты повёрнутого кадра -> индексы источника. */
private fun decodeRotated(
    data: ByteArray,
    width: Int,
    height: Int,
    rotation: Int
): String? {
    val columns: Int
    val rows: Int
    if (rotation % 2 == 0) {
        columns = width; rows = height
    } else {
        columns = height; rows = width
    }
    val gray = ByteArray(columns * rows)
    var idx = 0
    for (y in 0 until rows) {
        for (x in 0 until columns) {
            gray[idx++] = data[sourceCoords(x, y, width, height, rotation)]
        }
    }
    val otsu = otsuThreshold(gray)
    val thresholds = intArrayOf(otsu, (otsu - 24).coerceAtLeast(0),
        (otsu + 24).coerceAtMost(255), 128)
        .toSortedSet().toIntArray()
    for (threshold in thresholds) {
        val image = QrBinary(gray, columns, rows, threshold)
        val finders = findFinders(image)
        if (finders.size < 3) continue
        val text = tryFinders(image, finders)
        if (text != null) return text
    }
    return null
}

// MARK: - Бинаризация

/** Порог Оцу: тёмные модули на ТВ-экране дают отдельный пик от светлого фона. */
private fun otsuThreshold(gray: ByteArray): Int {
    val hist = IntArray(256)
    for (value in gray) hist[value.toInt() and 0xFF]++
    var sum = 0.0
    for (value in 0..255) sum += value.toDouble() * hist[value]
    var sumDark = 0.0
    var countDark = 0
    var best = 0.0
    var threshold = 127
    val total = gray.size
    for (value in 0..255) {
        countDark += hist[value]
        if (countDark == 0) continue
        val countLight = total - countDark
        if (countLight == 0) break
        sumDark += value.toDouble() * hist[value]
        val meanDark = sumDark / countDark
        val meanLight = (sum - sumDark) / countLight
        val between = countDark.toDouble() * countLight.toDouble() *
                (meanDark - meanLight) * (meanDark - meanLight)
        if (between > best) {
            best = between
            threshold = value
        }
    }
    return threshold.coerceIn(1, 254)
}

// MARK: - Бинарное изображение

/** Бинаризованное изображение с доступом по координатам. */
internal class QrBinary(
    private val gray: ByteArray,
    val width: Int,
    val height: Int,
    threshold: Int
) {
    private val dark: BooleanArray

    init {
        dark = BooleanArray(width * height)
        for (i in 0 until width * height) {
            dark[i] = (gray[i].toInt() and 0xFF) < threshold
        }
    }

    fun at(x: Int, y: Int): Boolean {
        if (x < 0 || y < 0 || x >= width || y >= height) return false
        return dark[y * width + x]
    }
}

// MARK: - Поиск капстонов

/** Найденный капстон (finder pattern). */
private data class Finder(
    var x: Float,
    var y: Float,
    var module: Float,
    var hits: Int
)

/** Ищет капстоны 1:1:3:1:1 на чётных строках с вертикальной проверкой. */
private fun findFinders(image: QrBinary): List<Finder> {
    val candidates = ArrayList<Finder>()
    for (row in 0 until image.height step 2) {
        val y = row
        // Строим прогоны
        val runs = ArrayList<Triple<Boolean, Int, Int>>() // (color, start, length)
        var x = 0
        while (x < image.width) {
            val color = image.at(x, y)
            val start = x
            while (x < image.width && image.at(x, y) == color) x++
            runs.add(Triple(color, start, x - start))
        }
        if (runs.size < 5) continue
        for (w in 0..runs.size - 5) {
            val first = runs[w]
            val second = runs[w + 1]
            val third = runs[w + 2]
            val fourth = runs[w + 3]
            val fifth = runs[w + 4]
            if (!first.first || second.first || !third.first || fourth.first || !fifth.first) continue
            val total = first.third + second.third + third.third + fourth.third + fifth.third
            val module = total.toFloat() / 7.0f
            if (module < 1.4f) continue
            if (!ratiosOk(intArrayOf(first.third, second.third, third.third,
                    fourth.third, fifth.third), module, 1.0f, 3.0f, 1.2f)) continue
            val centerX = third.second.toFloat() + third.third.toFloat() / 2.0f
            val vc = verticalCenter(image, kotlin.math.round(centerX).toInt(), y)
            if (vc != null) {
                addCandidate(candidates, centerX, vc.first, (module + vc.second) / 2.0f)
            }
        }
    }
    candidates.retainAll { it.hits >= 2 && verifyFinder(image, it) }
    candidates.sortByDescending { it.hits }
    if (candidates.size > 10) return candidates.subList(0, 10)
    return candidates
}

/** Проверка соотношений 1:1:3:1:1. */
private fun ratiosOk(
    lengths: IntArray,
    module: Float,
    single: Float,
    middle: Float,
    tolerance: Float
): Boolean {
    val low = module * (single - tolerance).coerceAtLeast(0.3f)
    val high = module * (single + tolerance)
    val middleLow = module * (middle - tolerance)
    val middleHigh = module * (middle + tolerance)
    return lengths[0].toFloat() in low..high &&
            lengths[1].toFloat() in low..high &&
            lengths[2].toFloat() in middleLow..middleHigh &&
            lengths[3].toFloat() in low..high &&
            lengths[4].toFloat() in low..high
}

/** Вертикальный крест через центр капстона: те же 1:1:3:1:1. */
private fun verticalCenter(image: QrBinary, x: Int, y: Int): Pair<Float, Float>? {
    if (!image.at(x, y)) return null
    var top = y
    while (image.at(x, top - 1)) top--
    var bottom = y
    while (image.at(x, bottom + 1)) bottom++
    val middle = bottom - top + 1
    val (aboveLight, aboveDark) = runsVertical(image, x, top - 1, -1)
    val (belowLight, belowDark) = runsVertical(image, x, bottom + 1, 1)
    val lengths = intArrayOf(aboveDark, aboveLight, middle, belowLight, belowDark)
    val module = lengths.sum().toFloat() / 7.0f
    if (module < 0.8f) return null
    if (!ratiosOk(lengths, module, 1.0f, 3.0f, 1.2f)) return null
    return Pair((top + bottom).toFloat() / 2.0f, module)
}

/** Две длины подряд от точки: светлая, затем тёмная. */
private fun runsVertical(image: QrBinary, x: Int, startY: Int, step: Int): Pair<Int, Int> {
    var y = startY
    var light = 0
    while (y >= 0 && y < image.height && !image.at(x, y)) {
        light++
        y += step
    }
    var dark = 0
    while (y >= 0 && y < image.height && image.at(x, y)) {
        dark++
        y += step
    }
    return Pair(light, dark)
}

/** Добавляет кандидата или объединяет с близким. */
private fun addCandidate(candidates: ArrayList<Finder>, x: Float, y: Float, module: Float) {
    for (candidate in candidates) {
        val dx = candidate.x - x
        val dy = candidate.y - y
        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
        val ratio = candidate.module / module
        if (distance < module * 2.5f && ratio in 0.55f..1.8f) {
            val hits = candidate.hits.toFloat()
            candidate.x = (candidate.x * hits + x) / (hits + 1.0f)
            candidate.y = (candidate.y * hits + y) / (hits + 1.0f)
            candidate.module = (candidate.module * hits + module) / (hits + 1.0f)
            candidate.hits++
            return
        }
    }
    candidates.add(Finder(x, y, module, 1))
}

/** Полный узор капстона: проверка тёмного кольца и светлого разделителя. */
private fun verifyFinder(image: QrBinary, finder: Finder): Boolean {
    val module = finder.module
    if (module < 0.8f) return false
    var matches = 0
    var total = 0
    for (dy in -3..3) {
        for (dx in -3..3) {
            val distance = kotlin.math.abs(dx).coerceAtLeast(kotlin.math.abs(dy))
            val expected = distance != 2
            val x = kotlin.math.round(finder.x + dx * module).toInt()
            val y = kotlin.math.round(finder.y + dy * module).toInt()
            total++
            if (image.at(x, y) == expected) matches++
        }
    }
    if (matches * 10 < total * 8) return false
    var light = 0
    var ring = 0
    for (dy in -4..4) {
        for (dx in -4..4) {
            if (kotlin.math.abs(dx).coerceAtLeast(kotlin.math.abs(dy)) != 4) continue
            val x = kotlin.math.round(finder.x + dx * module).toInt()
            val y = kotlin.math.round(finder.y + dy * module).toInt()
            ring++
            if (!image.at(x, y)) light++
        }
    }
    return ring > 0 && light * 10 >= ring * 8
}

// MARK: - Выбор тройки и версии

/** Перебирает тройки капстонов. */
private fun tryFinders(image: QrBinary, finders: List<Finder>): String? {
    val count = finders.size.coerceAtMost(16)
    for (i in 0 until count) {
        for (j in i + 1 until count) {
            for (k in j + 1 until count) {
                val text = tryTriplet(image, finders[i], finders[j], finders[k])
                if (text != null) return text
            }
        }
    }
    return null
}

/** Пробует одну тройку капстонов: определяет TL/TR/BL и версию. */
private fun tryTriplet(image: QrBinary, a: Finder, b: Finder, c: Finder): String? {
    val distAB = dist(a, b)
    val distAC = dist(a, c)
    val distBC = dist(b, c)
    val tl: Finder
    val first: Finder
    val second: Finder
    if (distBC >= distAB && distBC >= distAC) {
        tl = a; first = b; second = c
    } else if (distAC >= distAB) {
        tl = b; first = a; second = c
    } else {
        tl = c; first = a; second = b
    }
    val legA = dist(tl, first)
    val legB = dist(tl, second)
    if (legA < 8.0f || legB < 8.0f) return null
    if (legA.coerceAtLeast(legB) / legA.coerceAtMost(legB) > 2.2f) return null
    val dot = ((first.x - tl.x) * (second.x - tl.x) + (first.y - tl.y) * (second.y - tl.y)) /
            (legA * legB)
    if (kotlin.math.abs(dot) > 0.45f) return null
    val modules = floatArrayOf(tl.module, first.module, second.module)
    val moduleMin = modules.min()
    val moduleMax = modules.max()
    if (moduleMax / moduleMin > 1.9f) return null

    // В координатах кадра y вниз: TR правее, BL ниже. Крест < 0 — поменять.
    var tr = first
    var bl = second
    val cross = (tr.x - tl.x) * (bl.y - tl.y) - (tr.y - tl.y) * (bl.x - tl.x)
    if (cross < 0.0f) {
        val tmp = tr; tr = bl; bl = tmp
    }
    val leg = (legA + legB) / 2.0f
    val measured = (tl.module + tr.module + bl.module) / 3.0f
    if (leg / measured < 14.0f) return null

    // Подбор версии по размеру ног
    data class VersionScore(val index: Int, val score: Float)
    val order = Array(6) { idx ->
        val dim = DIMENSIONS[idx]
        val module = leg / (dim - 7).toFloat()
        VersionScore(idx, kotlin.math.ln((module / measured).toDouble()).toFloat().let { kotlin.math.abs(it) })
    }
    order.sortBy { it.score }
    for (vs in order) {
        if (vs.score > 0.7f) continue
        val version = vs.index + 1
        val text = tryVersion(image, tl, tr, bl, version, measured)
        if (text != null) return text
    }
    return null
}

private fun dist(a: Finder, b: Finder): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return kotlin.math.sqrt(dx * dx + dy * dy)
}

// MARK: - Попытка декодирования для конкретной версии

/** Пробует декодировать QR для конкретной версии с гомографией. */
private fun tryVersion(
    image: QrBinary,
    tl: Finder,
    tr: Finder,
    bl: Finder,
    version: Int,
    module: Float
): String? {
    val dim = DIMENSIONS[version - 1]
    val sourceAffine = arrayOf(
        Pair(3.5, 3.5),
        Pair(dim.toDouble() - 3.5, 3.5),
        Pair(3.5, dim.toDouble() - 3.5),
        Pair(dim.toDouble() - 3.5, dim.toDouble() - 3.5)
    )
    val sourceAlignment = arrayOf(
        Pair(3.5, 3.5),
        Pair(dim.toDouble() - 3.5, 3.5),
        Pair(3.5, dim.toDouble() - 3.5),
        Pair(dim.toDouble() - 6.5, dim.toDouble() - 6.5)
    )
    val target = arrayOf(
        Pair(tl.x.toDouble(), tl.y.toDouble()),
        Pair(tr.x.toDouble(), tr.y.toDouble()),
        Pair(bl.x.toDouble(), bl.y.toDouble()),
        Pair((tr.x + bl.x - tl.x).toDouble(), (tr.y + bl.y - tl.y).toDouble())
    )

    val variants = ArrayList<Pair<Array<Pair<Double, Double>>, Array<Pair<Double, Double>>>>()
    if (version >= 2) {
        val factor = (dim.toFloat() - 10.0f) / (dim.toFloat() - 7.0f)
        val estimateX = tl.x + (tr.x - tl.x) * factor + (bl.x - tl.x) * factor
        val estimateY = tl.y + (tr.y - tl.y) * factor + (bl.y - tl.y) * factor
        val center = findAlignment(image, Pair(estimateX, estimateY), module)
        if (center != null) {
            val withAlignment = target.clone()
            withAlignment[3] = Pair(center.first.toDouble(), center.second.toDouble())
            variants.add(Pair(sourceAlignment, withAlignment))
        }
    }
    variants.add(Pair(sourceAffine, target))

    for ((source, points) in variants) {
        val text = decodeGrid(image, source, points, dim, version)
        if (text != null) return text
    }
    return null
}

/** Ищет узор выравнивания в окрестности ожидаемой позиции. */
private fun findAlignment(
    image: QrBinary,
    expected: Pair<Float, Float>,
    module: Float
): Pair<Float, Float>? {
    val radius = (module * 5.0f).coerceAtLeast(4.0f)
    val step = (module * 0.5f).coerceAtLeast(1.0f)
    var best: Triple<Float, Float, Float>? = null // (x, y, distance)
    var dy = -radius
    while (dy <= radius) {
        var dx = -radius
        while (dx <= radius) {
            val x = expected.first + dx
            val y = expected.second + dy
            if (alignmentScore(image, x, y, module) != null) {
                val distance = dx * dx + dy * dy
                if (best == null || distance < best!!.third) {
                    best = Triple(x, y, distance)
                }
            }
            dx += step
        }
        dy += step
    }
    return if (best != null) Pair(best!!.first, best!!.second) else null
}

/** Оценивает точку как центр узора выравнивания. */
private fun alignmentScore(image: QrBinary, x: Float, y: Float, module: Float): Float? {
    val center = image.at(kotlin.math.round(x).toInt(), kotlin.math.round(y).toInt())
    if (!center) return null
    var score = 0.0f
    var total = 0.0f
    for (ring in 0..2) {
        val radius = ring.toFloat() * module
        val expectedDark = ring != 1
        val dirs = arrayOf(
            Pair(-1.0f, 0.0f), Pair(1.0f, 0.0f),
            Pair(0.0f, -1.0f), Pair(0.0f, 1.0f)
        )
        for ((ddx, ddy) in dirs) {
            val px = kotlin.math.round(x + ddx * radius).toInt()
            val py = kotlin.math.round(y + ddy * radius).toInt()
            val dark = image.at(px, py)
            total += 1.0f
            if (dark == expectedDark) score += 1.0f
        }
    }
    return if (total > 0.0f && score / total > 0.72f) score / total else null
}

// MARK: - Декодирование сетки

/** Декодирует сетку модулей через гомографию. */
private fun decodeGrid(
    image: QrBinary,
    source: Array<Pair<Double, Double>>,
    target: Array<Pair<Double, Double>>,
    dim: Int,
    version: Int
): String? {
    val h = homography(source, target) ?: return null
    val modules = sampleModules(image, h, dim)
    val function = functionMap(dim, version)
    val order = maskOrder(modules, dim)
    for ((mask, _) in order) {
        val text = decodeMask(modules, function, dim, version, mask)
        if (text != null) return text
    }
    return null
}

/** Снимает маску, извлекает биты, исправляет RS и разбирает данные. */
private fun decodeMask(
    modules: BooleanArray,
    function: BooleanArray,
    dim: Int,
    version: Int,
    mask: Int
): String? {
    val bits = dataBits(modules, function, dim, mask)
    val blocks = M_BLOCKS[version]
    val dataPerBlock = M_DATA[version]
    val eccPerBlock = M_ECC[version]
    val total = blocks * (dataPerBlock + eccPerBlock)
    if (bits.size < total * 8) return null
    val codewords = ByteArray(total)
    for (index in 0 until total * 8) {
        if (bits[index]) {
            codewords[index / 8] = (codewords[index / 8].toInt() or (0x80 shr (index % 8))).toByte()
        }
    }
    val data = Array(blocks) { IntArray(dataPerBlock + eccPerBlock) }
    var idx = 0
    for (position in 0 until dataPerBlock) {
        for (block in 0 until blocks) {
            data[block][position] = codewords[idx].toInt() and 0xFF
            idx++
        }
    }
    for (position in 0 until eccPerBlock) {
        for (block in 0 until blocks) {
            data[block][dataPerBlock + position] = codewords[idx].toInt() and 0xFF
            idx++
        }
    }
    val payload = ArrayList<Byte>()
    for (block in 0 until blocks) {
        if (!rsCorrect(data[block], eccPerBlock)) return null
        for (i in 0 until dataPerBlock) {
            payload.add(data[block][i].toByte())
        }
    }
    return parsePayload(payload.toByteArray())
}
