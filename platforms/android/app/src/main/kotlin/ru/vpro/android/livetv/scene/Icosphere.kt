package ru.vpro.android.livetv.scene

import kotlin.math.sqrt

/**
 * Икосфера с общими вершинами: базовый двадцатигранник делится пополам, каждая
 * новая точка проецируется на единичную сферу. Середина ребра кэшируется, иначе
 * соседние грани дали бы разные вершины и шов.
 *
 * Автор: SnowCat.
 */
internal class Icosphere(subdivisions: Int) {

    /** Тройки координат вершин. */
    val vertices: Array<FloatArray>

    /** Тройки индексов граней против часовой стрелки снаружи. */
    val faces: List<IntArray>

    init {
        val points = ArrayList<FloatArray>(642)
        val t = (1f + sqrt(5f)) * 0.5f
        val base = arrayOf(
            floatArrayOf(-1f, t, 0f),
            floatArrayOf(1f, t, 0f),
            floatArrayOf(-1f, -t, 0f),
            floatArrayOf(1f, -t, 0f),
            floatArrayOf(0f, -1f, t),
            floatArrayOf(0f, 1f, t),
            floatArrayOf(0f, -1f, -t),
            floatArrayOf(0f, 1f, -t),
            floatArrayOf(t, 0f, -1f),
            floatArrayOf(t, 0f, 1f),
            floatArrayOf(-t, 0f, -1f),
            floatArrayOf(-t, 0f, 1f)
        )
        for (point in base) {
            points.add(normalize(point))
        }
        var current = mutableListOf(
            intArrayOf(0, 11, 5), intArrayOf(0, 5, 1), intArrayOf(0, 1, 7),
            intArrayOf(0, 7, 10), intArrayOf(0, 10, 11), intArrayOf(1, 5, 9),
            intArrayOf(5, 11, 4), intArrayOf(11, 10, 2), intArrayOf(10, 7, 6),
            intArrayOf(7, 1, 8), intArrayOf(3, 9, 4), intArrayOf(3, 4, 2),
            intArrayOf(3, 2, 6), intArrayOf(3, 6, 8), intArrayOf(3, 8, 9),
            intArrayOf(4, 9, 5), intArrayOf(2, 4, 11), intArrayOf(6, 2, 10),
            intArrayOf(8, 6, 7), intArrayOf(9, 8, 1)
        )
        repeat(subdivisions) {
            val cache = HashMap<Long, Int>(current.size * 3)
            val next = ArrayList<IntArray>(current.size * 4)
            for (face in current) {
                val a = face[0]
                val b = face[1]
                val c = face[2]
                val ab = midpoint(a, b, points, cache)
                val bc = midpoint(b, c, points, cache)
                val ca = midpoint(c, a, points, cache)
                next.add(intArrayOf(a, ab, ca))
                next.add(intArrayOf(b, bc, ab))
                next.add(intArrayOf(c, ca, bc))
                next.add(intArrayOf(ab, bc, ca))
            }
            current = next
        }
        vertices = points.toTypedArray()
        faces = current
    }

    private fun midpoint(
        a: Int,
        b: Int,
        points: MutableList<FloatArray>,
        cache: HashMap<Long, Int>
    ): Int {
        val low = minOf(a, b)
        val high = maxOf(a, b)
        val key = (low.toLong() shl 32) or high.toLong()
        cache[key]?.let { return it }
        val va = points[a]
        val vb = points[b]
        val middle = normalize(
            floatArrayOf(
                (va[0] + vb[0]) * 0.5f,
                (va[1] + vb[1]) * 0.5f,
                (va[2] + vb[2]) * 0.5f
            )
        )
        val index = points.size
        points.add(middle)
        cache[key] = index
        return index
    }

    private fun normalize(value: FloatArray): FloatArray {
        val length = sqrt(
            value[0] * value[0] + value[1] * value[1] + value[2] * value[2]
        )
        if (length <= 0.0001f) {
            return floatArrayOf(0f, 0f, 1f)
        }
        return floatArrayOf(
            value[0] / length, value[1] / length, value[2] / length
        )
    }
}
