// TvLinkClient.kt — клиент отладочной связки: HTTP REST и WebSocket на телевизор.
// Автор: SnowCat.
//
// Транспорт — HttpURLConnection для HTTP-запросов и LinkWebSocket для
// постоянного соединения. Команды, настройка и избранное идут по WebSocket;
// каналы и программа передач — по HTTP (они большие и меняются редко).
package ru.vpro.android.livetv

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * Клиент отладочной связки: HTTP REST и WebSocket на телевизор.
 */
class TvLinkClient {

    // MARK: - Свойства

    private val host: String
    private val port: Int
    private val base: String
    private val token: String
    private val quiet: Boolean

    // MARK: - Инициализация

    @JvmOverloads
    constructor(host: String, port: Int, token: String?, quiet: Boolean = false) {
        this.host = host
        this.port = port
        this.base = "http://$host:$port"
        this.token = token ?: ""
        this.quiet = quiet
    }

    // MARK: - Публичный интерфейс

    fun state(): String = get("/api/v1/state")

    fun channels(): String = get("/api/v1/channels")

    fun guide(): String = get("/api/v1/guide")

    fun favourites(): String = get("/api/v1/favourites")

    fun favouriteChannel(id: String?): String =
        post("/api/v1/favourite_channel", "{\"id\":\"${id ?: ""}\"}")

    fun favouriteProgram(title: String?): String =
        post("/api/v1/favourite_program", "{\"title\":${quote(title)}}")

    fun command(action: String?): String =
        post("/api/v1/command", "{\"action\":\"$action\"}")

    /**
     * Настраивает канал на телевизоре. Строка — готовая типизированная ссылка
     * из [LinkTune] («id:1234»): прежний формат с одним номером на телевизоре
     * разбирался ещё и как id строки TvProvider и уводил на чужой канал.
     */
    fun tune(channel: String?): String =
        post("/api/v1/tune", "{\"channel\":\"$channel\"}")

    /** Обменивает одноразовый код на токен сессии; токен не нужен. */
    fun pair(code: String?, device: String?): String =
        post("/api/v1/pair", "{\"code\":${quote(code)},\"device\":${quote(device)}}")

    /**
     * Открывает WebSocket-соединение с телевизором. Рукопожатие включает токен
     * в заголовок Authorization — сервер проверяет его так же, как в HTTP.
     * Возвращает готовый к обмену сообщениями LinkWebSocket или null при ошибке.
     */
    fun wsConnect(): LinkWebSocket? {
        return try {
            val socket = Socket()
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            // На время рукопожатия чтение с таймаутом: телевизор, который
            // принимает соединение и молчит, иначе повесил бы io-поток клиента
            // навсегда, а resume() породил бы новый каждые несколько секунд.
            socket.soTimeout = HANDSHAKE_READ_TIMEOUT_MS
            val ws = LinkWebSocket(socket, serverSide = false)
            if (!ws.clientHandshake(host, port, "/ws", token)) {
                socket.close()
                if (!quiet) Log.w(TAG, "ws: рукопожатие отклонено")
                return null
            }
            // После 101 читаем без таймаута: в канале телефон молчит, пока не
            // нажмут клавишу, и это штатное ожидание, а не обрыв.
            socket.soTimeout = 0
            if (!quiet) Log.i(TAG, "ws: соединение установлено $host:$port")
            ws
        } catch (e: Throwable) {
            if (!quiet) Log.w(TAG, "ws: ${e.message}")
            null
        }
    }

    // MARK: - HTTP

    private fun get(path: String): String = request("GET", path, null)

    private fun post(path: String, body: String): String = request("POST", path, body)

    private fun request(method: String, path: String, body: String?): String {
        if (!quiet) {
            Log.i(TAG, "$method $base$path${if (body != null) " $body" else ""}")
        }
        var connection: HttpURLConnection? = null
        try {
            val url = URL(base + path)
            connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 2500
            connection.readTimeout = 6000
            connection.requestMethod = method
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                val data = body.toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(data.size)
                val out = connection.outputStream
                out.write(data)
                out.flush()
                out.close()
            }
            val code = connection.responseCode
            val input = if (code >= 400) connection.errorStream else connection.inputStream
            val result = readStream(input)
            if (!quiet) {
                Log.i(TAG, "HTTP $code $result")
            }
            if (code != 200) {
                return "{\"error\":\"http $code\",\"body\":${quote(result)}}"
            }
            return result
        } catch (e: Throwable) {
            return "{\"error\":${quote(e.message ?: "")}}"
        } finally {
            connection?.disconnect()
        }
    }

    // MARK: - Служебное

    companion object {
        private const val TAG = "LiveTvLinkClient"

        /** Те же границы, что у HTTP: connect 2500 мс, чтение 6000 мс. */
        private const val CONNECT_TIMEOUT_MS = 2500
        private const val HANDSHAKE_READ_TIMEOUT_MS = 6000

        private fun readStream(input: java.io.InputStream?): String {
            if (input == null) return ""
            val buffered = BufferedInputStream(input)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var read: Int
            while (buffered.read(buffer).also { read = it } >= 0) {
                out.write(buffer, 0, read)
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        }

        private fun quote(value: String?): String {
            if (value == null) return "null"
            return "\"" + value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r") + "\""
        }
    }
}
