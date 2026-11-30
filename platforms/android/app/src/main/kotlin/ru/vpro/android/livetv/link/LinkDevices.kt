// LinkDevices.kt — реестр сопряжённых телефонов телевизора.
// Автор: SnowCat.
//
// Чистый файл: ни Android, ни сети. Хранение даёт `SettingsStore`, сокет —
// `TvLinkServer`, а здесь только правила: как устройство выглядит на диске,
// кому разрешён вход, кого вытеснить, когда их стало слишком много.
//
// Почему реестр вообще появился: раньше у связки был один общий секрет на
// телевизор, и телефон хранил его у себя. Любая смена этого секрета —
// «Отозвать устройства», переустановка, пустой снимок настроек — молча
// обесценивала сопряжение на всех телефонах сразу, а телевизор при этом не
// помнил даже, кто с ним был сопряжён: имя телефона уходило только в журнал.
// Теперь у каждого телефона свой токен в записи реестра, запись лежит на
// диске и переживает перезапуск приложения и телевизора.

package ru.vpro.android.livetv

import org.json.JSONArray
import org.json.JSONObject

/**
 * Один сопряжённый телефон.
 *
 * [token] — секрет, выданный этому устройству при сопряжении: по нему
 * телевизор пускает телефон и без него не пускает. [lastSeenAt] — когда
 * телефон последний раз входил по своему токену: по нему решается, кого
 * вытеснить из реестра первым.
 */
internal class LinkDevice(
    /** Устойчивый идентификатор записи: не меняется при перепаривании тем же токеном. */
    @JvmField val id: String,
    /** Имя устройства, которое прислал телефон при сопряжении. */
    @JvmField val name: String,
    /** Секрет этого устройства. */
    @JvmField val token: String,
    /** Когда сопряжено, мс с начала эпохи. */
    @JvmField val addedAt: Long,
    /** Когда последний раз заходил, мс с начала эпохи; 0 — ещё не заходил. */
    @JvmField val lastSeenAt: Long
) {
    /** Запись годится для входа: токен не пустой и не обрезанный. */
    val usable: Boolean get() = token.length >= MIN_TOKEN_LENGTH

    /** Копия с новой отметкой входа. */
    fun seenAt(now: Long): LinkDevice = LinkDevice(id, name, token, addedAt, now)

    /** Копия с новым именем — телефон мог переименоваться или представиться иначе. */
    fun named(fresh: String): LinkDevice = LinkDevice(id, fresh, token, addedAt, lastSeenAt)

    companion object {
        /** Короче этого секрета запись не считается токеном: обрывок с диска не пускаем. */
        const val MIN_TOKEN_LENGTH = 24
    }
}

/**
 * Правила реестра: чтение и запись снимка, поиск по токену, вытеснение
 * лишних, отзыв.
 *
 * Автор: SnowCat.
 */
internal object LinkDevices {

    // MARK: - Константы

    /** Сколько телефонов телевизор помнит: дальше вытесняется видевший всех раньше. */
    const val MAX_DEVICES = 8

    /** Отметку входа обновляем не на каждый запрос: диск не должен дёргаться в такт опросу. */
    const val SEEN_THROTTLE_MS = 60_000L

    // MARK: - Снимок на диске

    /**
     * Читает реестр из строки настроек. Мусор и обрезанные записи пропускает:
     * битая строка не должна превращать связку в «нет устройств» целиком, если
     * остальные читаются.
     */
    fun parse(raw: String?): MutableList<LinkDevice> {
        val devices = ArrayList<LinkDevice>()
        if (raw.isNullOrEmpty()) return devices
        val array = try {
            JSONArray(raw)
        } catch (_: Throwable) {
            return devices
        }
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val device = fromJson(item) ?: continue
            if (device.usable) devices.add(device)
        }
        return devices
    }

    /** Пишет реестр строкой для ключа настроек; пустой список — пустая строка. */
    fun encode(devices: List<LinkDevice>): String {
        if (devices.isEmpty()) return ""
        val array = JSONArray()
        for (device in devices) array.put(toJson(device))
        return array.toString()
    }

    // MARK: - Правила реестра

    /**
     * Добавляет устройство или обновляет прежнюю запись с тем же токеном.
     *
     * Тот же телефон, сопряжённый заново, не плодит вторую запись: токен —
     * опознавательный признак. Переполнение реестра вытесняет запись, которая
     * заходила всех раньше (а при равных отметках — прародительницу), поэтому
     * живой телефон из-за лимита не теряет вход.
     */
    fun add(devices: List<LinkDevice>, device: LinkDevice): MutableList<LinkDevice> {
        val result = ArrayList(devices)
        val index = result.indexOfFirst { it.token == device.token }
        if (index >= 0) {
            val previous = result[index]
            result[index] = LinkDevice(
                id = previous.id,
                name = if (device.name.isEmpty()) previous.name else device.name,
                token = device.token,
                addedAt = previous.addedAt,
                lastSeenAt = maxOf(previous.lastSeenAt, device.lastSeenAt)
            )
            return result
        }
        val byName = result.indexOfFirst {
            it.name.isNotEmpty() && it.name == device.name
        }
        if (byName >= 0) {
            // То же имя, но другой токен — телефон перепаривался: прежняя запись
            // этого же устройства больше не нужна, иначе имена плодятся.
            result[byName] = device
            return result
        }
        result.add(device)
        while (result.size > MAX_DEVICES) {
            var stale = 0
            for (i in 1 until result.size) {
                if (olderEntry(result[i], result[stale])) stale = i
            }
            result.removeAt(stale)
        }
        return result
    }

    /** Запись по токену: единственный вопрос, который сервер задаёт реестру на каждом входе. */
    fun findByToken(devices: List<LinkDevice>, token: String?): LinkDevice? {
        if (token.isNullOrEmpty() || token.length < LinkDevice.MIN_TOKEN_LENGTH) return null
        return devices.firstOrNull { it.usable && it.token == token }
    }

    /**
     * Отметка входа. Возвращает новый список, только если отметку действительно
     * пора двигать: частая запись на диск ни к чему, а `now` внутри порога —
     * просто повторный вход того же телефона.
     */
    fun touch(devices: List<LinkDevice>, token: String?, now: Long): MutableList<LinkDevice>? {
        val device = findByToken(devices, token) ?: return null
        if (device.lastSeenAt != 0L && now - device.lastSeenAt < SEEN_THROTTLE_MS) return null
        val result = ArrayList(devices)
        val index = result.indexOf(device)
        if (index < 0) return null
        result[index] = device.seenAt(now)
        return result
    }

    /**
     * Удаляет одну запись (отзыв одного телефона). Экран связки пока знает
     * только отзыв всех; правило здесь, чтобы отзыв по одному не пришлось
     * изобретать заново, и оно закреплено юнит-проверкой.
     */
    fun remove(devices: List<LinkDevice>, id: String): MutableList<LinkDevice> =
        ArrayList(devices).filterNot { it.id == id }.toMutableList()

    /** Имена для экрана: живые в порядке «свежего входа», пустых имён не показываем. */
    fun names(devices: List<LinkDevice>, limit: Int = MAX_DEVICES): List<String> {
        val ordered = devices.sortedByDescending {
            if (it.lastSeenAt > 0L) it.lastSeenAt else it.addedAt
        }
        val names = ArrayList<String>(limit)
        for (device in ordered) {
            if (names.size >= limit) break
            if (device.name.isEmpty()) continue
            names.add(device.name)
        }
        return names
    }

    // MARK: - Приватные методы

    /**
     * Живёт ли запись `left` всех раньше: сначала по отметке входа, при равной —
     * по дате сопряжения. Такой порядок не вытесняет живой телефон новым.
     */
    private fun olderEntry(left: LinkDevice, right: LinkDevice): Boolean {
        val leftSeen = if (left.lastSeenAt > 0L) left.lastSeenAt else left.addedAt
        val rightSeen = if (right.lastSeenAt > 0L) right.lastSeenAt else right.addedAt
        if (leftSeen != rightSeen) return leftSeen < rightSeen
        return left.addedAt < right.addedAt
    }

    private fun fromJson(item: JSONObject): LinkDevice? {
        val token = item.optString("t")
        if (token.length < LinkDevice.MIN_TOKEN_LENGTH) return null
        val id = item.optString("i")
        // Без идентификатора запись нельзя ни отметить, ни отозвать точечно:
        // такая строка считается битой, а не «записью без id».
        if (id.isEmpty()) return null
        return LinkDevice(
            id = id,
            name = item.optString("n"),
            token = token,
            addedAt = item.optLong("a", 0L),
            lastSeenAt = item.optLong("s", 0L)
        )
    }

    private fun toJson(device: LinkDevice): JSONObject = JSONObject().apply {
        put("i", device.id)
        put("n", device.name)
        put("t", device.token)
        put("a", device.addedAt)
        put("s", device.lastSeenAt)
    }
}
