// LinkWebSocket.kt — минимальный WebSocket-кодек (RFC 6455) для связки ТВ↔телефон.
// Автор: SnowCat.
//
// Только текстовые фреймы, без сжатия и расширенных подпротоколов. Клиент
// маскирует кадры (как требует стандарт), сервер отвечает без маски. Рукопожатие
// — HTTP Upgrade с SHA-1 и Base64. Реализация без сторонних библиотек: проект
// Kotlin-only, зависимости не допускаются.

package ru.vpro.android.livetv

import android.util.Base64
import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest

/**
 * Минимальный WebSocket-кодек для связки ТВ↔телефон.
 *
 * Используется и сервером (ТВ), и клиентом (телефон). Текстовые сообщения
 * передаются целиком — фрагментация не нужна: JSON-ответы состояния и
 * избранного умещаются в один кадр.
 */
class LinkWebSocket(
    private val socket: Socket,
    private val serverSide: Boolean,
    /**
     * Поток чтения. Сервер передаёт тот же буферизованный поток, из которого
     * уже прочитан HTTP-запрос: пересоздавать поток нельзя — bytes, попавшие в
     * буфер вместе с заголовками (первый кадр клиента), были бы потеряны.
     */
    source: InputStream = socket.getInputStream()
) {

    // MARK: - Вложенные типы

    /** Слушатель событий WebSocket. */
    interface Listener {
        fun onMessage(text: String)
        fun onClose(reason: String)
    }

    // MARK: - Свойства

    private val input: InputStream = source
    private val output: OutputStream = socket.getOutputStream()
    @Volatile
    private var closed: Boolean = false
    var listener: Listener? = null

    // MARK: - Публичный интерфейс

    fun send(text: String) {
        if (closed) return
        synchronized(output) {
            try {
                writeFrame(0x01, text.toByteArray(Charsets.UTF_8))
                output.flush()
            } catch (e: IOException) {
                Log.w(TAG, "send: ${e.message}")
                close()
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        try {
            sendClose()
        } catch (_: IOException) {
        }
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    fun isClosed(): Boolean = closed

    /**
     * Непрерывный цикл чтения фреймов. Блокирует вызывающий поток — запускать
     * только на выделенном потоке (серверный accept-пул или io-поток клиента).
     */
    fun receiveLoop() {
        try {
            while (!closed) {
                val text = readFrame() ?: break
                listener?.onMessage(text)
            }
        } catch (e: IOException) {
            if (!closed) Log.w(TAG, "receive: ${e.message}")
        } finally {
            closed = true
            listener?.onClose("closed")
            try { socket.close() } catch (_: IOException) {}
        }
    }

    // MARK: - Рукопожатие

    /**
     * Серверное рукопожатие по заголовкам, которые обработчик соединения уже
     * прочитал из потока. Второе чтение HTTP-запроса с этого же сокета ушло бы
     * в блок и оборвалось по таймауте: запрос выбран, повторного нет. Здесь
     * остаётся посчитать accept-ключ по RFC 6455 и ответить 101.
     *
     * Возвращает false, если это не корректный Upgrade (ключа нет) — соединение
     * тогда закрывается без перехода в WebSocket.
     */
    fun serverHandshake(headers: Map<String, String>): Boolean {
        val key = headers["sec-websocket-key"]
        if (key.isNullOrEmpty()) return false
        val accept = computeAcceptKey(key)
        val response = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        output.write(response.toByteArray(Charsets.UTF_8))
        output.flush()
        return true
    }

    /** Клиентское рукопожатие: отправляет HTTP Upgrade и проверяет ответ 101. */
    fun clientHandshake(host: String, port: Int, path: String, token: String): Boolean {
        val key = Base64.encodeToString(randomBytes(16), Base64.NO_WRAP)
        val authLine = if (token.isNotEmpty()) {
            "Authorization: Bearer $token\r\n"
        } else {
            ""
        }
        val request = "GET $path HTTP/1.1\r\n" +
            "Host: $host:$port\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Key: $key\r\n" +
            "Sec-WebSocket-Version: 13\r\n" +
            authLine +
            "Origin: http://livetv\r\n" +
            "\r\n"
        output.write(request.toByteArray(Charsets.UTF_8))
        output.flush()
        val statusLine = readHttpLine(input) ?: return false
        // Пропускаем заголовки ответа до пустой строки.
        while (true) {
            val line = readHttpLine(input) ?: return false
            if (line.isEmpty()) break
        }
        return statusLine.contains("101")
    }

    // MARK: - Фреймы

    private fun writeFrame(opcode: Int, payload: ByteArray) {
        val maskFlag = if (serverSide) 0 else 0x80
        output.write(0x80 or opcode)
        when {
            payload.size < 126 -> {
                output.write(maskFlag or payload.size)
            }
            payload.size < 65536 -> {
                output.write(maskFlag or 126)
                output.write((payload.size shr 8) and 0xFF)
                output.write(payload.size and 0xFF)
            }
            else -> {
                output.write(maskFlag or 127)
                for (i in 56 downTo 0 step 8) {
                    output.write(((payload.size.toLong() shr i) and 0xFF).toInt())
                }
            }
        }
        if (!serverSide) {
            val mask = randomBytes(4)
            output.write(mask)
            val masked = ByteArray(payload.size)
            for (i in payload.indices) {
                masked[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
            }
            output.write(masked)
        } else {
            output.write(payload)
        }
        output.flush()
    }

    private fun readFrame(): String? {
        val b0 = input.read()
        if (b0 < 0) return null
        val b1 = input.read()
        if (b1 < 0) return null
        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var length = (b1 and 0x7F).toLong()
        if (length == 126L) {
            length = ((input.read() and 0xFF).toLong() shl 8) or
                (input.read() and 0xFF).toLong()
        } else if (length == 127L) {
            length = 0L
            for (i in 0 until 8) {
                length = (length shl 8) or (input.read() and 0xFF).toLong()
            }
        }
        if (length < 0 || length > MAX_FRAME) {
            close()
            return null
        }
        val maskKey = if (masked) {
            ByteArray(4).also { readFully(it) }
        } else {
            null
        }
        val payload = ByteArray(length.toInt())
        readFully(payload)
        if (maskKey != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
            }
        }
        when (opcode) {
            0x00 -> {
                // Continuation — собираем в буфер фрагментов.
                fragmentBuffer.write(payload)
                if (fin) {
                    val text = String(fragmentBuffer.toByteArray(), Charsets.UTF_8)
                    fragmentBuffer.reset()
                    return text
                }
                return ""
            }
            0x01 -> {
                // Text
                if (fin && fragmentBuffer.size() == 0) {
                    return String(payload, Charsets.UTF_8)
                }
                fragmentBuffer.write(payload)
                if (fin) {
                    val text = String(fragmentBuffer.toByteArray(), Charsets.UTF_8)
                    fragmentBuffer.reset()
                    return text
                }
                return ""
            }
            0x02 -> {
                // Binary — не поддерживаем, пропускаем.
                Log.w(TAG, "binary frame ignored (${payload.size} B)")
                return ""
            }
            0x08 -> {
                // Close
                closed = true
                val reason = if (payload.size >= 2) {
                    val code = ((payload[0].toInt() and 0xFF) shl 8) or
                        (payload[1].toInt() and 0xFF)
                    "close $code"
                } else "closed"
                try { sendClose() } catch (_: IOException) {}
                listener?.onClose(reason)
                return null
            }
            0x09 -> {
                // Ping → Pong
                try {
                    synchronized(output) {
                        writeFrame(0x0A, payload)
                        output.flush()
                    }
                } catch (_: IOException) {}
                return ""
            }
            0x0A -> {
                // Pong — игнорируем.
                return ""
            }
            else -> {
                Log.w(TAG, "unknown opcode 0x${opcode.toString(16)}")
                return ""
            }
        }
    }

    private fun sendClose() {
        if (closed) return
        closed = true
        synchronized(output) {
            writeFrame(0x08, ByteArray(0))
            output.flush()
        }
    }

    // MARK: - Служебное

    private fun readFully(buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) throw IOException("unexpected end of stream")
            offset += read
        }
    }

    private val fragmentBuffer = java.io.ByteArrayOutputStream()

    companion object {
        private const val TAG = "LiveTvWebSocket"
        private const val MAX_FRAME = 256 * 1024L
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        private fun computeAcceptKey(key: String): String {
            val sha1 = MessageDigest.getInstance("SHA-1")
            val hash = sha1.digest((key + WS_GUID).toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(hash, Base64.NO_WRAP)
        }

        private fun randomBytes(count: Int): ByteArray {
            val bytes = ByteArray(count)
            java.security.SecureRandom().nextBytes(bytes)
            return bytes
        }

        /**
         * Читает строку HTTP (до \r\n). Возвращает null только при конце потока
         * без единого байта; пустая строка (голый \r\n) — это разделитель
         * заголовков, а не конец потока.
         */
        private fun readHttpLine(input: InputStream): String? {
            val line = java.io.ByteArrayOutputStream()
            var c: Int
            var any = false
            while (input.read().also { c = it } >= 0) {
                any = true
                if (c == '\n'.code) break
                if (c != '\r'.code) line.write(c)
                if (line.size() > 8192) break
            }
            if (!any) return null
            return String(line.toByteArray(), Charsets.UTF_8)
        }
    }
}
