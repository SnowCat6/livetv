package ru.vpro.android.livetv.scene

import kotlin.math.sqrt

/**
 * Трёхмерный камень: икосфера после трёх делений (1280 граней), вершины
 * выдавлены детерминированным шумом, нормали сглажены по соседним граням.
 *
 * Вершины общие: в VBO около 642 записей вместо 3840 повторов, поэтому
 * вершинный шейдер обрабатывает меньше данных, а поверхность остаётся гладкой.
 * Строится один раз на носитель, в кадре не участвует.
 *
 * Автор: SnowCat.
 */
internal class AsteroidMesh(
    val vertices: FloatArray,
    val indices: IntArray
) {

    companion object {
        const val VARIANTS = 6
        const val FACES = 1280
        const val FLOATS_PER_VERTEX = 7

        /** Собрать все шесть пород. */
        fun buildAll(): Array<AsteroidMesh> = Array(VARIANTS) { build(it) }

        /** Вариант породы по восьми радиусам контура. */
        fun variant(shape: FloatArray): Int {
            var sum = 0f
            for (factor in shape) {
                sum += (factor * 1000f).toInt().toFloat()
            }
            return (sum.toInt() % VARIANTS + VARIANTS) % VARIANTS
        }

        private fun build(variant: Int): AsteroidMesh {
            val sphere = Icosphere(3)
            val seed = variant * 13.73f + 1f
            val count = sphere.vertices.size
            val displaced = FloatArray(count * 3)
            for (index in 0 until count) {
                val dir = sphere.vertices[index]
                val low = hash(dir[0], dir[1], dir[2], seed)
                val high = hash(
                    dir[0] * 3.7f, dir[1] * 3.7f, dir[2] * 3.7f, seed + 5.1f
                )
                val lobe = kotlin.math.sin(dir[0] * 3.1f + seed * 0.7f)
                val radius = (0.82f + 0.24f * (0.7f * low + 0.3f * high)
                        + 0.05f * lobe).coerceIn(0.72f, 1.18f)
                displaced[index * 3] = dir[0] * radius
                displaced[index * 3 + 1] = dir[1] * radius
                displaced[index * 3 + 2] = dir[2] * radius
            }
            val normals = FloatArray(count * 3)
            val indices = IntArray(FACES * 3)
            var at = 0
            for (face in sphere.faces) {
                var a = face[0]
                var b = face[1]
                var c = face[2]
                var nx = crossX(displaced, a, b, c)
                var ny = crossY(displaced, a, b, c)
                var nz = crossZ(displaced, a, b, c)
                if (dotCentroid(nx, ny, nz, displaced, a, b, c) < 0f) {
                    val swap = b
                    b = c
                    c = swap
                    nx = crossX(displaced, a, b, c)
                    ny = crossY(displaced, a, b, c)
                    nz = crossZ(displaced, a, b, c)
                }
                accumulate(normals, a, nx, ny, nz)
                accumulate(normals, b, nx, ny, nz)
                accumulate(normals, c, nx, ny, nz)
                indices[at++] = a
                indices[at++] = b
                indices[at++] = c
            }
            val flat = FloatArray(count * FLOATS_PER_VERTEX)
            for (index in 0 until count) {
                val base = index * FLOATS_PER_VERTEX
                flat[base] = displaced[index * 3]
                flat[base + 1] = displaced[index * 3 + 1]
                flat[base + 2] = displaced[index * 3 + 2]
                val nx = normals[index * 3]
                val ny = normals[index * 3 + 1]
                val nz = normals[index * 3 + 2]
                val length = sqrt(nx * nx + ny * ny + nz * nz)
                val scale = if (length <= 0.0001f) 0f else 1f / length
                flat[base + 3] = nx * scale
                flat[base + 4] = ny * scale
                flat[base + 5] = if (length <= 0.0001f) 1f else nz * scale
                flat[base + 6] = 0.88f + 0.24f * hash(
                    flat[base], flat[base + 1], flat[base + 2], seed + 9f
                )
            }
            return AsteroidMesh(flat, indices)
        }

        private fun accumulate(
            normals: FloatArray,
            index: Int,
            nx: Float,
            ny: Float,
            nz: Float
        ) {
            normals[index * 3] += nx
            normals[index * 3 + 1] += ny
            normals[index * 3 + 2] += nz
        }

        private fun crossX(vertex: FloatArray, a: Int, b: Int, c: Int): Float {
            val abx = vertex[b * 3] - vertex[a * 3]
            val aby = vertex[b * 3 + 1] - vertex[a * 3 + 1]
            val abz = vertex[b * 3 + 2] - vertex[a * 3 + 2]
            val acx = vertex[c * 3] - vertex[a * 3]
            val acy = vertex[c * 3 + 1] - vertex[a * 3 + 1]
            val acz = vertex[c * 3 + 2] - vertex[a * 3 + 2]
            return aby * acz - abz * acy
        }

        private fun crossY(vertex: FloatArray, a: Int, b: Int, c: Int): Float {
            val abx = vertex[b * 3] - vertex[a * 3]
            val aby = vertex[b * 3 + 1] - vertex[a * 3 + 1]
            val abz = vertex[b * 3 + 2] - vertex[a * 3 + 2]
            val acx = vertex[c * 3] - vertex[a * 3]
            val acy = vertex[c * 3 + 1] - vertex[a * 3 + 1]
            val acz = vertex[c * 3 + 2] - vertex[a * 3 + 2]
            return abz * acx - abx * acz
        }

        private fun crossZ(vertex: FloatArray, a: Int, b: Int, c: Int): Float {
            val abx = vertex[b * 3] - vertex[a * 3]
            val aby = vertex[b * 3 + 1] - vertex[a * 3 + 1]
            val abz = vertex[b * 3 + 2] - vertex[a * 3 + 2]
            val acx = vertex[c * 3] - vertex[a * 3]
            val acy = vertex[c * 3 + 1] - vertex[a * 3 + 1]
            val acz = vertex[c * 3 + 2] - vertex[a * 3 + 2]
            return abx * acy - aby * acx
        }

        private fun dotCentroid(
            nx: Float,
            ny: Float,
            nz: Float,
            vertex: FloatArray,
            a: Int,
            b: Int,
            c: Int
        ): Float {
            val px = vertex[a * 3] + vertex[b * 3] + vertex[c * 3]
            val py = vertex[a * 3 + 1] + vertex[b * 3 + 1] + vertex[c * 3 + 1]
            val pz = vertex[a * 3 + 2] + vertex[b * 3 + 2] + vertex[c * 3 + 2]
            return nx * px + ny * py + nz * pz
        }

        private fun hash(x: Float, y: Float, z: Float, seed: Float): Float {
            val h = kotlin.math.sin(
                x * 12.9898f + y * 78.233f + z * 37.719f + seed * 17.17f
            ) * 43758.547f
            return h - kotlin.math.floor(h)
        }
    }
}
