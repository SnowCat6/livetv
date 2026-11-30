package ru.vpro.android.livetv.scene

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import ru.vpro.android.livetv.gl.GlProgram
import ru.vpro.android.livetv.sim.GameWorld

/**
 * Трёхмерный проход камней: шесть мешей в статических VBO, на кадре GPU крутит
 * готовую геометрию, а CPU обновляет только инстансы (центр, радиус, угол).
 *
 * Глубины у EGL-конфига нет, поэтому выпуклый камень рисуется отсечением
 * задних граней. Света корабля достаточно, чтобы поверхность читалась.
 *
 * Автор: SnowCat.
 */
internal class AsteroidRenderer {

    companion object {
        private const val MAX_INSTANCES = 32
    }

    private class Variant(
        val vao: Int,
        val instanceBuffer: Int,
        val indexCount: Int,
        val instanceData: FloatBuffer
    )

    private val program = GlProgram(
        GlslGame.ASTEROID_VS, GlslGame.ASTEROID_FS, "asteroids"
    )
    private val variants: Array<Variant>
    private val counts = IntArray(AsteroidMesh.VARIANTS)

    private val size = program.loc("uSize")
    private val ship = program.loc("uShip")
    private val tilt = program.loc("uTilt")
    private val lightPower = program.loc("uLightPower")

    init {
        val meshes = AsteroidMesh.buildAll()
        variants = Array(AsteroidMesh.VARIANTS) { index ->
            upload(meshes[index])
        }
    }

    fun draw(world: GameWorld) {
        if (world.state == GameWorld.State.Idle) {
            return
        }
        val width = world.widthPx
        val height = world.heightPx
        if (width <= 0f || height <= 0f) {
            return
        }
        counts.fill(0)
        val zoom = world.zoom * world.density
        for (rock in world.rocks) {
            val cx = world.screenX(rock.x)
            val cy = world.screenY(rock.y)
            val radius = rock.radius * zoom
            if (cx < -radius * 2f || cy < -radius * 2f
                    || cx > width + radius * 2f || cy > height + radius * 2f) {
                continue
            }
            val variant = AsteroidMesh.variant(rock.shape)
            val count = counts[variant]
            if (count >= MAX_INSTANCES) {
                continue
            }
            val data = variants[variant].instanceData
            data.put(count * 4, cx)
            data.put(count * 4 + 1, cy)
            data.put(count * 4 + 2, radius)
            data.put(count * 4 + 3, rock.angle)
            counts[variant] = count + 1
        }

        GLES30.glViewport(0, 0, width.toInt(), height.toInt())
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glFrontFace(GLES30.GL_CCW)
        program.use()
        GLES30.glUniform2f(size, width, height)
        GLES30.glUniform2f(ship, world.screenX(world.shipX), world.screenY(world.shipY))
        GLES30.glUniform1f(
            lightPower, 2f + 0.55f * world.thrustLevel + 0.12f * world.flicker
        )
        for (index in variants.indices) {
            val count = counts[index]
            if (count == 0) {
                continue
            }
            val variant = variants[index]
            GLES30.glBindVertexArray(variant.vao)
            GLES30.glUniform1f(tilt, 0.28f + index * 0.07f)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, variant.instanceBuffer)
            variant.instanceData.position(0)
            GLES30.glBufferSubData(
                GLES30.GL_ARRAY_BUFFER, 0, count * 4 * 4, variant.instanceData
            )
            GLES30.glDrawElementsInstanced(
                GLES30.GL_TRIANGLES, variant.indexCount,
                GLES30.GL_UNSIGNED_INT, 0, count
            )
        }
        GLES30.glBindVertexArray(0)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
    }

    private fun upload(mesh: AsteroidMesh): Variant {
        val ids = IntArray(4)
        GLES30.glGenVertexArrays(1, ids, 0)
        GLES30.glGenBuffers(1, ids, 1)
        GLES30.glGenBuffers(1, ids, 2)
        GLES30.glGenBuffers(1, ids, 3)
        val vao = ids[0]
        val meshBuffer = ids[1]
        val indexBuffer = ids[2]
        val instanceBuffer = ids[3]

        val vertexBuffer = ByteBuffer
            .allocateDirect(mesh.vertices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        vertexBuffer.put(mesh.vertices).position(0)
        val indices: IntBuffer = ByteBuffer
            .allocateDirect(mesh.indices.size * 4)
            .order(ByteOrder.nativeOrder())
            .asIntBuffer()
        indices.put(mesh.indices).position(0)
        val instanceData = ByteBuffer
            .allocateDirect(MAX_INSTANCES * 4 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, meshBuffer)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, mesh.vertices.size * 4,
            vertexBuffer, GLES30.GL_STATIC_DRAW
        )
        val stride = AsteroidMesh.FLOATS_PER_VERTEX * 4
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, stride, 6 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, indexBuffer)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4,
            indices, GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceBuffer)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, MAX_INSTANCES * 4 * 4,
            null, GLES30.GL_DYNAMIC_DRAW
        )
        GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 4 * 4, 0)
        GLES30.glVertexAttribDivisor(3, 1)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glBindVertexArray(0)
        return Variant(vao, instanceBuffer, mesh.indices.size, instanceData)
    }

    fun release() {
        program.release()
        for (variant in variants) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(variant.vao), 0)
            GLES30.glDeleteBuffers(1, intArrayOf(variant.instanceBuffer), 0)
        }
    }
}
