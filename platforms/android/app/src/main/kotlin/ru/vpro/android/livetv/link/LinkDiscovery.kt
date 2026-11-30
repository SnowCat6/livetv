// LinkDiscovery.kt — короткий опрос локальной сети «где телевизор LiveTV».
// Автор: SnowCat.
//
// Зачем: телефон хранит адрес телевизора, а адрес даёт роутер. После
// перезагрузки роутера или переподключения телевизора к другой точке прежний
// адрес перестаёт существовать, и сохранённое сопряжение оказывается
// нерабочим, хотя токен телефона по-прежнему действителен. Чтобы человек не
// сопрягал заново из-за чужой цифры, телефон умеет сам найти свой телевизор в
// домашней сети: широковещательный опрос на порт связки, ответ телевизора с его
// постоянным идентификатором, и вход по сохранённому токену на новый адрес.
//
// Границы: только локальная сеть, только пока экран телефона активен, наружу
// ничего не уходит. Идентификатор телевизора постоянный и выдаётся при
// сопряжении, поэтому ответ чужого устройства телефон отклоняет, а вход на
// найденный адрес возможен только токеном, который телефон получил от своего
// телевизора.
//
// Формат пакета — одна текстовая строка: разбирать и собирать её можно без
// Android, поэтому правила здесь, а сокет — в `android`-обёртках ниже.

package ru.vpro.android.livetv

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.Charset

/**
 * Найденный телевизор: чем представился и куда отвечать.
 *
 * [host] — адрес, с которого пришёл ответ (его и берёт телефон), [id] —
 * постоянный идентификатор телевизора, [port] — порт HTTP-связки.
 */
internal class LinkTv(
    @JvmField val host: String,
    @JvmField val id: String,
    @JvmField val port: Int,
    @JvmField val name: String
)

/**
 * Правила опроса и ответа, а также сам сокет-контур.
 *
 * Автор: SnowCat.
 */
internal object LinkDiscovery {

    // MARK: - Константы протокола

    /** Проба телефона: «есть ли в сети телевизор LiveTV». */
    const val PROBE = "LIVETV1 PROBE"

    /** Префикс ответа телевизора. */
    const val ANSWER_PREFIX = "LIVETV1 TV"

    /** Штатный порт связки: на него телефон пробует попасть и потеряв сохранённый. */
    const val DEFAULT_PORT = 8765

    /** Ограничение на имя в ответе: пакет обязан остаться крошечным. */
    private const val MAX_NAME_LENGTH = 32

    private val UTF8: Charset = Charset.forName("UTF-8")

    // MARK: - Сборка и разбор пакета

    /** Собирает ответ телевизора. Имя чистится от разделителей и обрезается. */
    fun encodeAnswer(serverId: String, name: String, port: Int): String =
        "$ANSWER_PREFIX id=$serverId port=$port name=${sanitize(name)}"

    /**
     * Разбирает ответ. Чужой текст, неполный пакет или порт не из диапазона —
     * null: телефон принимает только целиком собранный ответ.
     */
    fun parseAnswer(text: String?, fromHost: String): LinkTv? {
        val line = text ?: return null
        if (!line.startsWith(ANSWER_PREFIX)) return null
        val id = field(line, "id")
        val port = field(line, "port")?.toIntOrNull()
        if (id.isNullOrEmpty() || port == null || port <= 0 || port > 65535) return null
        val name = field(line, "name") ?: ""
        return LinkTv(host = fromHost, id = id, port = port, name = name)
    }

    /** Проба ли это — по ней телевизор решает, отвечать или молчать. */
    fun isProbe(text: String?): Boolean = text != null && text.trim() == PROBE

    /** Имя устройства для ответа: без разделителей, переносов и лишней длины. */
    fun sanitize(name: String?): String {
        val source = name ?: ""
        val builder = StringBuilder(source.length)
        for (symbol in source) {
            if (builder.length >= MAX_NAME_LENGTH) break
            when (symbol) {
                '=', '|', ' ', '\n', '\r', '\t' -> builder.append('_')
                else -> if (symbol.code >= 33 && symbol.code <= 126) builder.append(symbol)
            }
        }
        return builder.toString()
    }

    /**
     * Правдоподобен ли адрес с того же сегмента, что и сохранённый телевизор.
     *
     * Защита от ответа чужой машины в той же сети: широковещательный пакет
     * приходит с любого адреса сегмента, а сопряжённый телевизор живёт в том же
     * /24, что и адрес, с которым телефон сопрягался. Адреса вне сегмента
     * телефон отбрасывает, даже если пакет удалось послать.
     */
    fun sameLan(storedHost: String, foundHost: String): Boolean {
        val left = octets(storedHost) ?: return false
        val right = octets(foundHost) ?: return false
        return left[0] == right[0] && left[1] == right[1] && left[2] == right[2]
    }

    // MARK: - Сокет телефона (опрос)

    /**
     * Куда уходит проба. Кроме адреса «всем узлам» многие домашние роутеры
     * пропускают только адрес подсети (`….255`), поэтому телефон шлёт и туда:
     * иначе телевизор в соседней комнате мог вообще не услышать.
     */
    fun broadcastTargets(storedHost: String): List<String> {
        val targets = ArrayList<String>(2)
        targets.add("255.255.255.255")
        val octets = octets(storedHost) ?: return targets
        val directed = "${octets[0]}.${octets[1]}.${octets[2]}.255"
        if (directed != "255.255.255.255") targets.add(directed)
        return targets
    }

    /**
     * Опрос сети на нескольких портах: сначала на сохранённом, затем на штатном
     * (см. [DEFAULT_PORT]). Второй нужен затем, что найденный когда-то адрес мог
     * сам устареть: телефон запомнил чужой порт, а телевизор снова слушает
     * привычный.
     *
     * Возвращает всё, что откликнулось, в том числе чужие телевизоры — фильтрует
     * вызывающий по идентификатору. Ничего не бросает: сеть могла не пустить
     * широковещательный пакет, и для экрана это «не нашёл», а не ошибка.
     */
    fun probe(ports: List<Int>, timeoutMs: Long, storedHost: String): List<LinkTv> {
        for (port in ports.filter { it > 0 }.distinct()) {
            val found = probeOnce(port, timeoutMs, storedHost)
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private fun probeOnce(port: Int, timeoutMs: Long, storedHost: String): List<LinkTv> {
        val found = ArrayList<LinkTv>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket()
            socket.broadcast = true
            socket.soTimeout = timeoutMs.toInt().coerceIn(200, 5000)
            val payload = PROBE.toByteArray(UTF8)
            for (target in broadcastTargets(storedHost)) {
                try {
                    socket.send(DatagramPacket(payload, payload.size,
                        InetAddress.getByName(target), port))
                } catch (_: Throwable) {
                    // Этот адрес сеть не пустила — пробуем следующий.
                }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(256)
            while (System.currentTimeMillis() < deadline && found.size < 8) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                socket.soTimeout = left.toInt().coerceAtLeast(50)
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: Throwable) {
                    break
                }
                val text = String(packet.data, 0, packet.length, UTF8)
                val host = packet.address.hostAddress ?: continue
                val tv = parseAnswer(text, host) ?: continue
                found.add(tv)
            }
        } catch (_: Throwable) {
            // Сокета нет, сеть не пускает, права кончились — ответа не будет.
        } finally {
            try { socket?.close() } catch (_: Throwable) {}
        }
        return found
    }

    // MARK: - Сокет телевизора (ответ)

    /**
     * Слушатель проб на телевизоре. Bind на ноль, а не на адрес интерфейса:
     * широковещательный пакет приходит на адрес подсети, и сокет, привязанный к
     * одному адресу, его не увидит.
     *
     * Живёт ровно пока связка запущена: с остановкой сервера закрывается сокет,
     * поток выходит по таймауту чтения.
     */
    fun openListener(port: Int): DatagramSocket? = try {
        DatagramSocket(port).apply { soTimeout = 2000 }
    } catch (_: Throwable) {
        null
    }

    // MARK: - Приватные методы

    /** Поле формата `ключ=значение` из ответа. */
    private fun field(line: String, key: String): String? {
        val marker = " $key="
        val start = line.indexOf(marker)
        if (start < 0) return null
        var end = line.indexOf(' ', start + marker.length)
        if (end < 0) end = line.length
        val value = line.substring(start + marker.length, end)
        return if (value.isEmpty()) null else value
    }

    /** Числа IPv4-адреса или null, если это не адрес (имя хоста не сравниваем). */
    private fun octets(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val values = IntArray(4)
        for (i in 0..3) {
            val value = parts[i].toIntOrNull() ?: return null
            if (value < 0 || value > 255) return null
            values[i] = value
        }
        return values
    }
}
