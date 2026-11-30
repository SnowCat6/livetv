// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.content.SharedPreferences
import android.text.TextUtils
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Пользовательские настройки телевизионной сборки.
 *
 * Один файл `livetv-alt` хранит язык, доступность, порядок и скрытие
 * каналов. Все чтения и записи синхронны и дёшевы: настройки читаются при
 * открытии экрана, а не в горячем пути отрисовки.
 *
 * Схема версионируется ключом `schema_version`. Старые ключи
 * (`channel_id`, `favorites`, `favourite_programs`) не перезаписываются:
 * их читает MainActivity как раньше.
 *
 * Автор: SnowCat.
 */
class SettingsStore private constructor(context: Context) {

    // MARK: - Свойства

    private val app: Context = context.applicationContext
    private val prefs: SharedPreferences =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // MARK: - Инициализация

    init {
        migrate()
    }

    // MARK: - Публичный интерфейс

    // MARK: - Язык

    /** Язык интерфейса или `null`, если выбран системный. */
    fun locale(): String? {
        val value = getString(KEY_LOCALE, SYSTEM_LOCALE)
        if (TextUtils.isEmpty(value) || SYSTEM_LOCALE.equals(value, ignoreCase = true)) {
            return null
        }
        return value
    }

    fun setLocale(tag: String?) {
        put(KEY_LOCALE, if (TextUtils.isEmpty(tag)) SYSTEM_LOCALE else tag)
    }

    fun isSystemLocale(): Boolean = locale() == null

    // MARK: - Доступность

    fun fontScale(): Float = getFloat(KEY_FONT_SCALE, 1.0f)

    fun setFontScale(scale: Float) {
        put(KEY_FONT_SCALE, scale.coerceIn(1.0f, 1.25f))
    }

    fun toggleLargeFont() {
        setFontScale(if (fontScale() >= 1.25f) 1.0f else 1.25f)
    }

    fun reduceMotion(): Boolean = getBoolean(KEY_REDUCE_MOTION, false)

    fun setReduceMotion(value: Boolean) {
        put(KEY_REDUCE_MOTION, value)
    }

    fun highContrast(): Boolean = getBoolean(KEY_HIGH_CONTRAST, false)

    fun setHighContrast(value: Boolean) {
        put(KEY_HIGH_CONTRAST, value)
    }

    /** Панели без полупрозрачности: фон плотный, эфир под ними не просвечивает. */
    fun reduceTransparency(): Boolean = getBoolean(KEY_REDUCE_TRANSPARENCY, false)

    fun setReduceTransparency(value: Boolean) {
        put(KEY_REDUCE_TRANSPARENCY, value)
    }

    /** Подробные подписи TalkBack включены по умолчанию. */
    fun talkbackLabels(): Boolean = getBoolean(KEY_TALKBACK_LABELS, true)

    fun setTalkbackLabels(value: Boolean) {
        put(KEY_TALKBACK_LABELS, value)
    }

    /** Длительность подсказок: `short`, `normal` или `long`. */
    fun hintDuration(): String {
        val value = getString(KEY_HINT_DURATION, HINT_NORMAL)
        if (HINT_SHORT == value || HINT_LONG == value) return value
        return HINT_NORMAL
    }

    fun setHintDuration(value: String?) {
        val next = if (HINT_SHORT == value || HINT_LONG == value) value else HINT_NORMAL
        put(KEY_HINT_DURATION, next)
    }

    /** Масштабирует время жизни подсказки с учётом выбранной длительности. */
    fun hintDurationMs(baseMs: Long): Long {
        val value = hintDuration()
        if (HINT_SHORT == value) return maxOf(900L, baseMs * 2L / 3L)
        if (HINT_LONG == value) return baseMs * 2L
        return baseMs
    }

    // MARK: - Избранные передачи

    /**
     * Напоминание вместо переключения. Включено: когда избранная передача
     * начинается, приложение только показывает надпись и предлагает перейти по
     * клавише OK, а эфир остаётся текущим. Выключено: канал включится сам.
     */
    fun remindersEnabled(): Boolean = getBoolean(KEY_REMINDERS_ENABLED, true)

    fun setRemindersEnabled(value: Boolean) {
        put(KEY_REMINDERS_ENABLED, value)
    }

    /**
     * Озвучивание начала передачи голосом. Работает поверх любого режима
     * напоминаний: и когда показывает плашку, и когда канал включается сам.
     * Выключено по умолчанию — телевизор сам собой заговаривать не должен.
     */
    fun voiceAnnounceEnabled(): Boolean = getBoolean(KEY_VOICE_ANNOUNCE, false)

    fun setVoiceAnnounceEnabled(value: Boolean) {
        put(KEY_VOICE_ANNOUNCE, value)
    }

    // MARK: - Дополнение из IPTV

    /**
     * Чтение открытого каталога IPTV для дополнения сведений о каналах и
     * программы передач. По умолчанию выключено: пока настройку не включили,
     * телевизор не выходит во внешнюю сеть, а единственным источником остаётся
     * тюнер. Включение не отдаёт каталогу главенство: сведения и передачи
     * эфира остаются неприкосновенными (см. [IptvMerge]).
     */
    fun iptvSupplementEnabled(): Boolean = getBoolean(KEY_IPTV_ENABLED, false)

    fun setIptvSupplementEnabled(value: Boolean) {
        put(KEY_IPTV_ENABLED, value)
    }

    // MARK: - Связка с телефоном

    fun linkEnabled(): Boolean = getBoolean(KEY_LINK_ENABLED, false)

    fun setLinkEnabled(value: Boolean) {
        put(KEY_LINK_ENABLED, value)
    }

    fun linkToken(): String = getString(KEY_LINK_TOKEN, "")

    /** Постоянный токен сессии; создаётся при первом включении связки. */
    fun ensureLinkToken(): String {
        val value = linkToken()
        if (value.length >= 24) return value
        val generated = randomToken()
        put(KEY_LINK_TOKEN, generated)
        return generated
    }

    /** Отзывает все сопряжённые телефоны: новый токен, новый код и пустой реестр. */
    fun revokeLinkToken(): String {
        val generated = randomToken()
        put(KEY_LINK_TOKEN, generated)
        put(KEY_LINK_CODE, null)
        put(KEY_LINK_CODE_AT, null)
        // Реестр живёт теми же секретами: после отзыва ни один прежний телефон
        // не должен сохранять вход.
        put(KEY_LINK_DEVICES, null)
        return generated
    }

    /** Одноразовый код на 5 минут; создаётся заново после пары или истечения. */
    fun pairingCode(): String {
        val code = getString(KEY_LINK_CODE, "")
        val at = getLong(KEY_LINK_CODE_AT, 0L)
        val now = System.currentTimeMillis()
        if (code.length == 8 && now - at in 0 until FIVE_MINUTES_MS) {
            return code
        }
        return refreshPairingCode()
    }

    fun refreshPairingCode(): String {
        val code = randomCode()
        put(KEY_LINK_CODE, code)
        put(KEY_LINK_CODE_AT, System.currentTimeMillis())
        return code
    }

    fun pairingCodeExpiresAt(): Long =
        getLong(KEY_LINK_CODE_AT, 0L) + FIVE_MINUTES_MS

    /** Проверяет одноразовый код и гасит его после успешного сопряжения. */
    fun consumePairingCode(candidate: String?): Boolean {
        if (TextUtils.isEmpty(candidate)) return false
        val code = getString(KEY_LINK_CODE, "")
        val at = getLong(KEY_LINK_CODE_AT, 0L)
        val now = System.currentTimeMillis()
        if (code.length != 8 || now - at < 0 || now - at >= FIVE_MINUTES_MS) {
            return false
        }
        if (!code.equals(candidate!!.trim(), ignoreCase = true)) {
            return false
        }
        put(KEY_LINK_CODE, null)
        put(KEY_LINK_CODE_AT, null)
        return true
    }

    // MARK: - Сопряжённые устройства

    /**
     * Постоянный идентификатор этого телевизора для связки.
     *
     * Он отдаётся телефону при сопряжении и заявляется в ответе на опрос сети,
     * поэтому телефон узнаёт СВОЙ телевизор, даже когда тот вышел на новый
     * адрес. Не секрет: по нему ничего не пускается, вход держит токен
     * устройства.
     */
    fun linkServerId(): String = getString(KEY_LINK_SERVER_ID, "")

    /** Идентификатор телевизора; создаётся один раз и больше не меняется. */
    fun ensureLinkServerId(): String {
        val value = linkServerId()
        if (value.length >= 8) return value
        val generated = randomId()
        put(KEY_LINK_SERVER_ID, generated)
        return generated
    }

    /** Реестр сопряжённых телефонов в том порядке, в каком он лежит на диске. */
    internal fun linkDevices(): MutableList<LinkDevice> =
        LinkDevices.parse(getString(KEY_LINK_DEVICES, ""))

    /**
     * Сопрягает телефон: выдаёт ему СВОЙ токен и записывает устройство в
     * реестр. Повторное сопряжение тем же токеном не плодит запись (см.
     * [LinkDevices.add]).
     */
    internal fun pairLinkDevice(name: String?, now: Long): LinkDevice {
        val device = LinkDevice(
            id = randomId(),
            name = LinkDiscovery.sanitize(name).ifEmpty { "phone" },
            token = randomToken(),
            addedAt = now,
            lastSeenAt = now
        )
        saveLinkDevices(LinkDevices.add(linkDevices(), device))
        return device
    }

    /**
     * Пускает ли связка этот секрет: запись реестра этого устройства или прежний
     * общий токен телевизора (по нему живы телефоны, сопряжённые до реестра).
     *
     * Сравнение постоянное по времени: секрет не должен утекать по тому, на
     * каком символе чтение оборвалось.
     */
    fun linkTokenAllowed(token: String?): Boolean {
        if (token.isNullOrEmpty() ||
            token.length < LinkDevice.MIN_TOKEN_LENGTH
        ) {
            return false
        }
        val candidate = token.toByteArray(Charsets.UTF_8)
        val host = linkToken()
        if (host.length >= LinkDevice.MIN_TOKEN_LENGTH &&
            MessageDigest.isEqual(host.toByteArray(Charsets.UTF_8), candidate)
        ) {
            return true
        }
        for (device in linkDevices()) {
            if (device.usable &&
                MessageDigest.isEqual(device.token.toByteArray(Charsets.UTF_8), candidate)
            ) {
                return true
            }
        }
        return false
    }

    /** Отметка входа устройства; запись на диск трогается не чаще раза в минуту. */
    fun markLinkDeviceSeen(token: String?, now: Long) {
        val updated = LinkDevices.touch(linkDevices(), token, now) ?: return
        saveLinkDevices(updated)
    }

    /** Имена сопряжённых телефонов для экрана: свежие входы первыми. */
    fun linkDeviceNames(limit: Int = LinkDevices.MAX_DEVICES): List<String> =
        LinkDevices.names(linkDevices(), limit)

    /** Сколько телефонов помнит телевизор. */
    fun linkDeviceCount(): Int = linkDevices().size

    private fun saveLinkDevices(devices: List<LinkDevice>) {
        put(KEY_LINK_DEVICES, LinkDevices.encode(devices))
    }

    // MARK: - Порядок каналов

    /** Сохранённый порядок: id канала → ранг. Пустая карта — порядок TIF. */
    fun channelOrder(): Map<Long, Int> {
        val raw = getString(KEY_CHANNEL_ORDER, "")
        if (TextUtils.isEmpty(raw)) return emptyMap()
        val order = HashMap<Long, Int>()
        try {
            val obj = JSONObject(raw)
            val names = obj.names() ?: return order
            for (i in 0 until names.length()) {
                val key = names.getString(i)
                val id = key.toLong()
                order[id] = obj.optInt(key, Int.MAX_VALUE)
            }
        } catch (_: Throwable) {
            return emptyMap()
        }
        return order
    }

    fun saveChannelOrder(order: Map<Long, Int>) {
        val obj = JSONObject()
        try {
            for ((key, value) in order) {
                obj.put(key.toString(), value)
            }
        } catch (_: Throwable) {
            return
        }
        put(KEY_CHANNEL_ORDER, obj.toString())
    }

    /** Ранг канала или [Int.MAX_VALUE], если порядок не задан. */
    fun rankOf(channelId: Long): Int =
        channelOrder()[channelId] ?: Int.MAX_VALUE

    /** Сдвигает канал на одну позицию в переданном списке id. */
    fun moveChannel(orderedIds: MutableList<Long>, channelId: Long, delta: Int) {
        val index = orderedIds.indexOf(channelId)
        if (index < 0) return
        val target = index + delta
        if (target < 0 || target >= orderedIds.size) return
        java.util.Collections.swap(orderedIds, index, target)
        val order = HashMap<Long, Int>()
        for (i in orderedIds.indices) {
            order[orderedIds[i]] = i
        }
        saveChannelOrder(order)
    }

    fun resetChannelOrder() {
        put(KEY_CHANNEL_ORDER, null)
    }

    // MARK: - Скрытие каналов

    fun hiddenChannels(): Set<Long> {
        val raw = getString(KEY_HIDDEN_CHANNELS, "")
        if (TextUtils.isEmpty(raw)) return HashSet()
        val hidden = HashSet<Long>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                hidden.add(array.getLong(i))
            }
        } catch (_: Throwable) {
            return HashSet()
        }
        return hidden
    }

    fun isHidden(channelId: Long): Boolean = hiddenChannels().contains(channelId)

    fun setHidden(channelId: Long, hidden: Boolean) {
        val current = hiddenChannels().toMutableSet()
        if (hidden) current.add(channelId) else current.remove(channelId)
        val array = JSONArray()
        for (id in current) {
            array.put(id)
        }
        put(KEY_HIDDEN_CHANNELS, array.toString())
    }

    fun resetHidden() {
        put(KEY_HIDDEN_CHANNELS, null)
    }

    fun resetChannelLayout() {
        put(KEY_CHANNEL_ORDER, null)
        put(KEY_HIDDEN_CHANNELS, null)
    }

    // MARK: - Служебное

    fun schemaVersion(): Int = prefs.getInt(KEY_SCHEMA, 0)

    // MARK: - Приватные методы

    companion object {
        const val PREFS: String = "livetv-alt"

        /**
         * Версия схемы сохранённых данных. Увеличивается только вместе с
         * миграцией; старые ключи не удаляются, поэтому откат на прежнюю
         * версию приложения видит привычные значения.
         */
        const val SCHEMA_VERSION: Int = 3

        private const val KEY_SCHEMA = "schema_version"
        private const val KEY_LOCALE = "settings_locale"
        private const val KEY_FONT_SCALE = "settings_font_scale"
        private const val KEY_REDUCE_MOTION = "settings_reduce_motion"
        private const val KEY_HIGH_CONTRAST = "settings_high_contrast"
        private const val KEY_REDUCE_TRANSPARENCY = "settings_reduce_transparency"
        private const val KEY_TALKBACK_LABELS = "settings_talkback_labels"
        private const val KEY_HINT_DURATION = "settings_hint_duration"
        private const val KEY_CHANNEL_ORDER = "settings_channel_order"
        private const val KEY_HIDDEN_CHANNELS = "settings_hidden_channels"
        private const val KEY_REMINDERS_ENABLED = "reminders_enabled"
        private const val KEY_VOICE_ANNOUNCE = "voice_announce_enabled"
        private const val KEY_LINK_ENABLED = "link_enabled"
        private const val KEY_IPTV_ENABLED = "iptv_supplement_enabled"
        private const val KEY_LINK_TOKEN = "link_token"
        private const val KEY_LINK_CODE = "link_code"
        private const val KEY_LINK_CODE_AT = "link_code_at"

        /** Реестр сопряжённых телефонов: имя, выданный токен, отметки входа. */
        private const val KEY_LINK_DEVICES = "link_devices_v1"

        /** Постоянный идентификатор телевизора для связки (не секрет). */
        private const val KEY_LINK_SERVER_ID = "link_server_id"

        /**
         * Порядок переключения языка: системный, русский, английский.
         *
         * Список один на обе панели (правую «Передачи» и полную «Настройки»):
         * иначе «вправо» уводило бы к разным языкам, а значение строки
         * расходилось бы с тем, что записано. `null` — системный язык.
         */
        val LOCALE_CYCLE: Array<String?> = arrayOf(null, "ru", "en")

        private const val SYSTEM_LOCALE = "system"
        private const val HINT_SHORT = "short"
        private const val HINT_NORMAL = "normal"
        private const val HINT_LONG = "long"
        private const val FIVE_MINUTES_MS = 5L * 60L * 1000L

        @Volatile
        private var instance: SettingsStore? = null

        @JvmStatic
        fun get(context: Context?): SettingsStore? {
            if (instance == null && context != null) {
                instance = SettingsStore(context)
            }
            return instance
        }
    }

    /** Запись значения в хранилище; null убирает ключ. */
    @Synchronized
    private fun put(key: String, value: Any?) {
        writePrefs(key, value)
    }

    private fun writePrefs(key: String, value: Any?) {
        val editor = prefs.edit()
        when (value) {
            null -> editor.remove(key)
            is String -> editor.putString(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is Boolean -> editor.putBoolean(key, value)
        }
        // Синхронно: переключатель, нажатый перед выключением телевизора,
        // должен оказаться на диске, а не в очереди фоновой записи.
        editor.commit()
    }

    private fun getString(key: String, def: String): String =
        prefs.getString(key, def) ?: def

    private fun getFloat(key: String, def: Float): Float =
        prefs.getFloat(key, def)

    private fun getBoolean(key: String, def: Boolean): Boolean =
        prefs.getBoolean(key, def)

    private fun getLong(key: String, def: Long): Long =
        prefs.getLong(key, def)

    /**
     * Обновление приложения. Версия схемы растёт только вместе с изменением
     * формата; ключи прежних версий не переименовываются и не удаляются,
     * поэтому откат на прежнюю версию видит привычные значения.
     *
     * v1 — ключи с умолчаниями; v2 — прозрачность, подписи TalkBack и
     * длительность подсказок; v3 — версионированные наборы избранного
     * (их переносит [Favourites] при первом чтении).
     */
    private fun migrate() {
        val from = prefs.getInt(KEY_SCHEMA, 0)
        if (from >= SCHEMA_VERSION) {
            return
        }
        prefs.edit().putInt(KEY_SCHEMA, SCHEMA_VERSION).commit()
    }
}

// MARK: - Случайные токены и коды

private fun randomToken(): String {
    val bytes = ByteArray(24)
    SecureRandom().nextBytes(bytes)
    return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}

/** Короткий печатный идентификатор: запись реестра или сам телевизор. */
private fun randomId(): String {
    val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
    val random = SecureRandom()
    return buildString(12) {
        repeat(12) {
            append(alphabet[random.nextInt(alphabet.length)])
        }
    }
}

private fun randomCode(): String {
    val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val random = SecureRandom()
    return buildString(8) {
        repeat(8) {
            append(alphabet[random.nextInt(alphabet.length)])
        }
    }
}
