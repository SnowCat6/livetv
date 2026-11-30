// TvLink.kt — единый клиент связки с телевизором.
// Автор: SnowCat.
//
// Хранит адрес сопряжения, опрашивает ТВ по локальной сети, отдаёт каналы,
// программу, состояние и избранное мобильному интерфейсу. Последний успешный
// ответ сохраняется в памяти и в настройках: при обрыве связи интерфейс
// продолжает показывать эти данные без подмены демонстрационными.
//
// Состояние и избранное приходят по WebSocket без опроса — сервер пушит
// изменения сразу, как они произошли на телевизоре. Каналы и программа передач
// по-прежнему читаются HTTP: они большие и меняются редко. Если WebSocket
// оборвался, опрос автоматически возвращается к HTTP-циклу.
//
// Опрос идёт только пока экран мобильного приложения активен. Все слушатели
// уведомляются в главном потоке и только при реальном изменении данных или
// состояния связи.

package ru.vpro.android.livetv

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Единый клиент связки с телевизором.
 */
class TvLink private constructor(context: Context) {

    // MARK: - Вложенные типы

    /** Слушатель изменений состояния связки. */
    interface Listener {
        fun onTvLinkChanged()
    }

    /** Снимок состояния телевизора из /api/v1/state. */
    class State {
        @JvmField var revision: Long = 0
        @JvmField var window: String = "live"
        @JvmField var channelId: Long = -1L
        @JvmField var number: String = ""
        @JvmField var name: String = ""
        /** Признак избранного для текущего канала (channel.favourite). */
        @JvmField var favourite: Boolean = false
        @JvmField var now: String = ""
        @JvmField var nowStart: Long = 0
        @JvmField var nowEnd: Long = 0
        @JvmField var next: String = ""
        @JvmField var nextStart: Long = 0
        @JvmField var nextEnd: Long = 0
        @JvmField var signal: String = ""
        /**
         * Громкость телевизора в процентах шкалы телефона (поток музыки —
         * тот, что меняют аппаратные кнопки). -1 — телевизор её не сообщил,
         * тогда ползунок начинает с середины и живёт своими правками.
         */
        @JvmField var volume: Int = VolumeScale.UNKNOWN
        /**
         * Звук выключен клавишей Mute. Уровень при этом остаётся прежним, и
         * ползунок показывает именно его: метку «без звука» несёт отдельная
         * кнопка накладки, а не нулевая шкала.
         */
        @JvmField var muted: Boolean = false
        @JvmField var signalErrors: MutableSet<Long> = HashSet()
        @JvmField var tracks: String = ""
        /**
         * Нижняя строка экрана канала телевизора: «настройка · слабый сигнал ·
         * звук есть» или текст экрана проблемы. Телефон печатает её как есть,
         * поэтому диагностика на двух экранах звучит одинаково.
         */
        @JvmField var note: String = ""
        /** Строка говорит о неисправности: на телевизоре она красная. */
        @JvmField var noteError: Boolean = false
        @JvmField var version: String = ""
        @JvmField var device: String = ""
        @JvmField var online: Boolean = false

        fun hasNow(): Boolean = !TextUtils.isEmpty(now) && nowEnd > nowStart

        fun hasNext(): Boolean = !TextUtils.isEmpty(next) && nextStart > 0
    }

    // MARK: - Константы

    companion object {
        @JvmField val PREFS = "livetv-link"
        @JvmField val KEY_HOST = "host"
        @JvmField val KEY_PORT = "port"
        @JvmField val KEY_TOKEN = "token"

        /**
         * Постоянный идентификатор сопряжённого телевизора. Не секрет: по нему
         * вход не пускается, он нужен, чтобы в ответе на опрос сети телефон
         * узнал СВОЙ телевизор, а не чужой экран в том же доме.
         */
        @JvmField val KEY_SERVER_ID = "server_id_v1"

        private const val TAG = "TvLink"
        private const val KEY_STATE = "state_v1"
        private const val KEY_CHANNELS = "channels_v1"
        private const val KEY_GUIDE = "guide_v1"
        private const val KEY_AT = "at_v1"
        private const val KEY_FAVOURITES = "favourites_v1"

        /** Одноразовый код сопряжения: ровно 8 символов (см. SettingsStore). */
        const val PAIRING_CODE_LENGTH = 8
        /** Сопряжение не удалось: код неверный или просрочен. */
        const val PAIR_ERROR_CODE = "code"
        /** Сопряжение не удалось: телевизор не отвечает по сети. */
        const val PAIR_ERROR_UNREACHABLE = "unreachable"

        private const val STATE_POLL_MS = 3000L
        private const val FAIL_POLL_MS = 5000L
        private const val CHANNELS_POLL_MS = 30000L
        private const val GUIDE_POLL_MS = 30000L
        // Избранное читается каждый цикл состояния (3 с), а не раз в 9:
        // ответ — маленький JSON, зато звезда, поставленная или снятая на
        // телевизоре, доезжает до телефона за секунды. Кратно STATE_POLL_MS,
        // чтобы чтение не сдвигалось по фазе.
        private const val FAVOURITES_POLL_MS = 3000L

        /**
         * После стольких неудач подряд телефон пробует найти телевизор широко-
         * вещательной пробой в локальной сети. Две — чтобы единичный сбой (ТВ
         * пересобирает кадр) не поднимал шум в сети.
         */
        private const val DISCOVERY_AFTER_FAILS = 2

        /** Сколько ждать ответов на опрос сети. */
        private const val DISCOVERY_TIMEOUT_MS = 1500L

        /** Не чаще этого порога опрашиваем сеть: проба дорогая и для эфира лишняя. */
        private const val DISCOVERY_GAP_MS = 20_000L

        @Volatile
        private var instance: TvLink? = null

        @JvmStatic
        @Synchronized
        fun get(context: Context): TvLink {
            return instance ?: TvLink(context).also { instance = it }
        }

        private fun parseInt(value: String?, fallback: Int): Int =
            try { value!!.trim().toInt() } catch (_: Throwable) { fallback }

        private fun parseLong(value: String?, fallback: Long): Long =
            try { value!!.trim().toLong() } catch (_: Throwable) { fallback }

        private fun normalizeTitle(value: String?): String {
            if (value == null) return ""
            return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
                .lowercase(java.util.Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
                .trim()
                .replace(Regex("\\s+"), " ")
        }

        /** Отличает неверный код (401) от недоступного телевизора. */
        private fun pairErrorMessage(answer: String?): String {
            if (answer == null) return PAIR_ERROR_UNREACHABLE
            return if (answer.contains("invalid code") || answer.contains("http 401")) {
                PAIR_ERROR_CODE
            } else {
                PAIR_ERROR_UNREACHABLE
            }
        }

        private fun isError(json: String?): Boolean =
            json == null || json.contains("\"error\"")

        private fun errorText(json: String?): String {
            if (json.isNullOrEmpty()) return "нет ответа"
            return try {
                JSONObject(json).optString("error", "")
            } catch (_: Throwable) { "" }
        }
    }

    // MARK: - Свойства

    private val app: Context = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val listeners = ArrayList<Listener>()

    @Volatile private var host: String = ""
    @Volatile private var port: Int = 8765
    @Volatile private var token: String = ""
    /** Идентификатор сопряжённого телевизора: по нему телефон узнаёт его в опросе сети. */
    @Volatile private var serverId: String = ""
    /**
     * Сопряжение сохранено, но телевизор не пускает его секрет: нужен новый код.
     * Отдельный признак, потому что «нет связи» и «вход отвергнут» — разные
     * причины: в первой случай, во второй — действие человека.
     */
    @Volatile private var pairingStale: Boolean = false
    /** Подряд неудачных ответов: по ним решается, пора ли опрашивать сеть. */
    private var failStreak = 0
    private var lastDiscoveryAt = 0L
    @Volatile private var connected: Boolean = false
    /**
     * Экран связки на виду. Ставится только [resume] и снимается [pause]:
     * попытки связи и опрос идут ровно пока приложение на экране. В фоне
     * телефон не тратит батарею на соединение с выключенным телевизором.
     */
    @Volatile private var active: Boolean = false
    private var polling = false
    private var generation = 0

    @Volatile private var lastUpdateAt: Long = 0
    @Volatile private var lastChannelsAt: Long = 0
    @Volatile private var lastGuideAt: Long = 0
    @Volatile private var lastFavouritesAt: Long = 0
    @Volatile private var lastError: String = ""
    @Volatile private var pairError: String = ""

    @Volatile private var channels: List<TvApi.Channel> = Collections.emptyList()
    private val channelById = HashMap<Long, TvApi.Channel>()
    @Volatile private var guide: Map<Long, List<TvApi.Program>> = Collections.emptyMap()
    private val favouriteChannels = HashSet<Long>()
    private val favouritePrograms = HashSet<String>()
    @Volatile private var state: State = State()

    private var stateSignature = ""
    private var channelsSignature = ""
    private var guideSignature = ""
    private var favouritesSignature = ""
    /** Расхождение звезды, для которого избранное уже перечитано. */
    private var favouriteResyncKey = ""
    private var stateCache = ""
    private var channelsCache = ""
    private var guideCache = ""
    private var favouritesCache = ""

    private var poll: Runnable = Runnable {}

    // WebSocket-соединение с телевизором: держит постоянный канал для push-
    // уведомлений состояния и избранного. Пока активно, опрос state/favourites
    // не нужен — сервер пушит изменение в тот же момент, когда оно произошло
    // на телевизоре, и раз в 2 с сверяется как страховка.
    @Volatile private var ws: LinkWebSocket? = null
    @Volatile private var wsConnected: Boolean = false

    // MARK: - Инициализация

    init {
        host = prefs.getString(KEY_HOST, "") ?: ""
        port = prefs.getInt(KEY_PORT, 8765)
        token = prefs.getString(KEY_TOKEN, "") ?: ""
        serverId = prefs.getString(KEY_SERVER_ID, "") ?: ""
        lastUpdateAt = prefs.getLong(KEY_AT, 0L)
        loadCache()
        poll = createPollRunnable()
    }

    private fun createPollRunnable(): Runnable = Runnable {
        // Фон и закрытый экран связи не опрашивают: сокет, WS и повторы
        // соединения живут только пока приложение активно.
        if (!active || !polling || !isPaired()) return@Runnable
        val gen = generation
        val h = host
        val p = port
        val t = token
        val now = System.currentTimeMillis()
        val channelsDue = channels.isEmpty() || now - lastChannelsAt >= CHANNELS_POLL_MS
        val guideDue = guide.isEmpty() || now - lastGuideAt >= GUIDE_POLL_MS
        if (wsConnected) {
            // WebSocket держит состояние и избранное актуальными через push.
            // Опрашиваем только каналы и программу — они не приходят в push.
            io.execute {
                val client = TvLinkClient(h, p, t, true)
                var channelsJson: String? = null
                if (channelsDue) {
                    channelsJson = client.channels()
                    if (isError(channelsJson)) channelsJson = null
                }
                val finalChannels = channelsJson
                var guideJson: String? = null
                if (guideDue) {
                    guideJson = client.guide()
                    if (isError(guideJson)) guideJson = null
                }
                val finalGuide = guideJson
                main.post {
                    if (gen != generation) return@post
                    var changed = false
                    val at = System.currentTimeMillis()
                    if (finalChannels != null) {
                        changed = changed or applyChannels(finalChannels)
                        lastChannelsAt = at
                        lastUpdateAt = at
                    }
                    if (finalGuide != null) {
                        changed = changed or applyGuide(finalGuide)
                        lastGuideAt = at
                        lastUpdateAt = at
                    }
                    if (changed) {
                        saveState()
                        notifyListeners()
                    }
                    if (polling) {
                        main.postDelayed(poll, CHANNELS_POLL_MS)
                    }
                }
            }
            return@Runnable
        }
        // WebSocket не подключён: обычный HTTP-опрос всего.
        io.execute {
            val client = TvLinkClient(h, p, t, true)
            val stateJson = client.state()
            val ok = !isError(stateJson)
            var channelsJson: String? = null
            if (ok && channelsDue) {
                channelsJson = client.channels()
                if (isError(channelsJson)) channelsJson = null
            }
            val finalChannels = channelsJson
            main.post {
                if (gen != generation) return@post
                var changed = false
                if (ok) {
                    val at = System.currentTimeMillis()
                    changed = changed or applyState(stateJson)
                    if (finalChannels != null) {
                        changed = changed or applyChannels(finalChannels)
                        lastChannelsAt = at
                    }
                    // Сверка звезды идёт после списка каналов: в нём тоже есть
                    // признак избранного, и часть расхождений снимается сразу.
                    reconcileFavourite()
                    if (!connected) {
                        connected = true
                        changed = true
                    }
                    // Ответ пришёл: прежние провалы забыты, а «сопряжение
                    // устарело» могло оказаться одиночной сетевой ошибкой.
                    failStreak = 0
                    if (pairingStale) {
                        pairingStale = false
                        changed = true
                    }
                    lastUpdateAt = at
                    lastError = ""
                    if (changed) {
                        saveState()
                        notifyListeners()
                    }
                } else {
                    val was = connected
                    connected = false
                    val error = errorText(stateJson)
                    val rejected = LinkStatus.isPairingRejected(error)
                    if (rejected) {
                        // Телевизор ответил и не пустил секрет: сам вход не
                        // восстановится, нужен новый код. Считать такие ответы
                        // промахами и опрашивать сеть бессмысленно — адрес жив.
                        failStreak = 0
                    } else {
                        failStreak++
                    }
                    val staleChanged = pairingStale != rejected
                    pairingStale = rejected
                    val errorChanged = !TextUtils.equals(error, lastError)
                    lastError = error
                    if (was || errorChanged || staleChanged) notifyListeners()
                    if (!rejected) maybeDiscoverTv()
                }
            }
            if (!ok) {
                main.post {
                    if (gen == generation && polling) {
                        main.postDelayed(poll, FAIL_POLL_MS)
                    }
                }
                return@execute
            }
            var guideJson: String? = null
            if (guideDue) {
                guideJson = client.guide()
                if (isError(guideJson)) guideJson = null
            }
            val finalGuide = guideJson
            var favouritesJson: String? = null
            if (System.currentTimeMillis() - lastFavouritesAt >= FAVOURITES_POLL_MS) {
                favouritesJson = client.favourites()
                if (isError(favouritesJson)) favouritesJson = null
            }
            val finalFavourites = favouritesJson
            main.post {
                if (gen != generation) return@post
                var changed = false
                val at = System.currentTimeMillis()
                if (finalGuide != null) {
                    changed = changed or applyGuide(finalGuide)
                    lastGuideAt = at
                    lastUpdateAt = at
                }
                if (finalFavourites != null) {
                    changed = changed or applyFavourites(finalFavourites)
                    lastFavouritesAt = at
                    lastUpdateAt = at
                }
                if (changed) {
                    saveState()
                    notifyListeners()
                }
                if (polling) {
                    main.postDelayed(poll, STATE_POLL_MS)
                }
            }
        }
    }

    // MARK: - Публичный интерфейс

    fun addListener(listener: Listener?) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener?) {
        listeners.remove(listener)
    }

    fun isPaired(): Boolean = !TextUtils.isEmpty(host)

    fun isConnected(): Boolean = isPaired() && connected

    /**
     * Сопряжение сохранено, но телевизор его секрет не пускает. Экран обязан
     * сказать это прямо: «нет связи» человек ждёт, а отвергнутый вход сам
     * не восстановится.
     */
    fun isPairingStale(): Boolean = isPaired() && pairingStale

    fun hasData(): Boolean = channels.isNotEmpty()

    fun host(): String = host

    fun port(): Int = port

    fun token(): String = token

    fun pairError(): String = pairError

    fun clearPairError() { pairError = "" }

    /**
     * Сопряжение по одноразовому коду с ТВ. Старый отладочный payload с
     * длинным токеном подключается напрямую и не ломает проверку.
     */
    fun pairFromAddress(address: String?, code: String?) {
        if (TextUtils.isEmpty(address) || TextUtils.isEmpty(code)) return
        val value = address!!.trim()
        var hostValue = value
        var portValue = 8765
        val colon = value.lastIndexOf(':')
        if (colon > 0) {
            hostValue = value.substring(0, colon)
            portValue = parseInt(value.substring(colon + 1), 8765)
        }
        val targetHost = hostValue
        val targetPort = portValue
        val candidate = code!!.trim()
        if (candidate.length > PAIRING_CODE_LENGTH) {
            // Поле длиннее одноразового кода — это токен сессии (исторический
            // отладочный QR). Ровно 8 символов — код сопряжения.
            connect(targetHost, targetPort, candidate)
            return
        }
        pairError = ""
        notifyListeners()
        io.execute {
            val answer = TvLinkClient(targetHost, targetPort, "", true)
                .pair(candidate, Build.MODEL ?: "phone")
            var tokenValue = ""
            var serverIdValue = ""
            try {
                val obj = JSONObject(answer)
                tokenValue = obj.optString("token", "")
                // Идентификатор телевизора приходит вместе с токеном: без него
                // телефон не отличит свой экран от чужого в опросе сети.
                serverIdValue = obj.optString("id", "")
            } catch (_: Throwable) { tokenValue = "" }
            val pairedToken = tokenValue
            val pairedId = serverIdValue
            main.post {
                if (pairedToken.isEmpty()) {
                    pairError = pairErrorMessage(answer)
                    notifyListeners()
                } else {
                    pairError = ""
                    connect(targetHost, targetPort, pairedToken, pairedId)
                }
            }
        }
    }

    fun address(): String = if (TextUtils.isEmpty(host)) "" else "$host:$port"

    fun lastUpdateAt(): Long = lastUpdateAt

    fun lastError(): String = lastError

    fun channels(): List<TvApi.Channel> = channels

    fun state(): State = state

    fun channelById(id: Long): TvApi.Channel? = channelById[id]

    fun currentChannel(): TvApi.Channel? = channelById[state.channelId]

    fun isCurrentChannel(channelId: Long): Boolean =
        state.channelId > 0 && state.channelId == channelId

    fun isFavouriteChannel(channelId: Long): Boolean =
        favouriteChannels.contains(channelId)

    fun isFavouriteProgram(title: String?): Boolean {
        val key = normalizeTitle(title)
        if (key.isEmpty()) return false
        for (value in favouritePrograms) {
            if (normalizeTitle(value) == key) return true
        }
        return false
    }

    fun favouriteProgramTitles(): List<String> = ArrayList(favouritePrograms)

    fun guideChannelCount(): Int = guide.size

    /**
     * Программа канала; для текущего канала дополняется «сейчас/далее».
     *
     * Пустое имя передачи — не строка сетки: разбора связки её отбрасывает,
     * поэтому в списке не бывает строк с названием «null» или с пустым названием.
     */
    fun programs(channelId: Long): List<TvApi.Program> {
        val source = guide[channelId]
        if (!isCurrentChannel(channelId)) {
            return source ?: Collections.emptyList()
        }
        val merged = ArrayList<TvApi.Program>()
        if (source != null) merged.addAll(source)
        addStateProgram(merged, true)
        addStateProgram(merged, false)
        merged.sortWith(compareBy { it.startMs })
        return merged
    }

    fun nowProgram(channelId: Long): TvApi.Program? {
        if (isCurrentChannel(channelId) && state.hasNow()) {
            return TvApi.Program(0L, channelId, state.now, "",
                state.nowStart, state.nowEnd, "", "")
        }
        val now = System.currentTimeMillis()
        for (program in programs(channelId)) {
            if (program.startMs <= now && program.endMs > now) return program
        }
        return null
    }

    fun nextProgram(channelId: Long): TvApi.Program? {
        if (isCurrentChannel(channelId) && state.hasNext()) {
            return TvApi.Program(0L, channelId, state.next, "",
                state.nextStart, maxOf(state.nextEnd, state.nextStart + 60000L),
                "", "")
        }
        val now = System.currentTimeMillis()
        for (program in programs(channelId)) {
            if (program.startMs > now) return program
        }
        return null
    }

    fun connectFromAddress(address: String?, token: String?) {
        if (TextUtils.isEmpty(address)) return
        val value = address!!.trim()
        val colon = value.lastIndexOf(':')
        if (colon > 0) {
            val parsed = parseInt(value.substring(colon + 1), 8765)
            connect(value.substring(0, colon), parsed, token)
        } else {
            connect(value, 8765, token)
        }
    }

    /**
     * Сохраняет пару «телевизор + секрет» и поднимает связь.
     *
     * [serverId] — постоянный идентификатор телевизора из ответа сопряжения; с
     * ним телефон умеет узнать свой экран в опросе сети, если адрес сменится.
     * Повторное подключение к той же паре идентификатор не переписывает.
     */
    @JvmOverloads
    fun connect(host: String, port: Int, token: String?, serverId: String? = null) {
        val nextHost = host.trim()
        if (nextHost.isEmpty()) return
        val same = nextHost == this.host && port == this.port
            && TextUtils.equals(token ?: "", this.token)
        generation++
        main.removeCallbacks(poll)
        polling = false
        this.host = nextHost
        this.port = if (port <= 0) 8765 else port
        this.token = token ?: ""
        if (!same) {
            // Новый адрес или новый секрет — это другая пара: прежний
            // идентификатор телевизора к ней не относится.
            this.serverId = serverId ?: ""
            pairingStale = false
        } else if (!serverId.isNullOrEmpty()) {
            this.serverId = serverId
        }
        failStreak = 0
        prefs.edit()
            .putString(KEY_HOST, this.host)
            .putInt(KEY_PORT, this.port)
            .putString(KEY_TOKEN, this.token)
            .putString(KEY_SERVER_ID, this.serverId)
            .apply()
        if (!same) clearData()
        connected = false
        lastError = ""
        pairError = ""
        notifyListeners()
        // Поднятие связи — один вход: [resume] запускает опрос и, если канала
        // ещё нет, открывает WebSocket. Прежний второй вызов connectWebSocket
        // здесь же плодил второе рукопожатие, и на телевизоре висели два
        // клиента одного телефона (push приходился дважды).
        resume()
    }

    fun disconnect() {
        generation++
        polling = false
        main.removeCallbacks(poll)
        ws?.close()
        ws = null
        wsConnected = false
        host = ""
        port = 8765
        token = ""
        serverId = ""
        pairingStale = false
        failStreak = 0
        prefs.edit()
            .remove(KEY_HOST)
            .remove(KEY_PORT)
            .remove(KEY_TOKEN)
            .remove(KEY_SERVER_ID)
            .apply()
        clearData()
        connected = false
        lastError = ""
        pairError = ""
        notifyListeners()
    }

    fun resume() {
        reloadPairing()
        active = true
        if (!isPaired() || polling) return
        polling = true
        main.removeCallbacks(poll)
        main.post(poll)
        // Переподключаем WebSocket, если он был закрыт.
        if (!wsConnected) connectWebSocket()
    }

    /**
     * Экран ушёл с глаз: соединение закрывается, опрос и повторы
     * останавливаются. Возврат на экран ([resume]) поднимает всё заново.
     * Иначе телефон в фоне держал бы сокет и стучался в выключенный телевизор.
     */
    fun pause() {
        active = false
        polling = false
        generation++
        main.removeCallbacks(poll)
        ws?.close()
        ws = null
        wsConnected = false
    }

    fun refreshNow() {
        // Обновление по кнопке — действие живого экрана: без него (кнопка
        // нажата, экран сразу ушёл) опрос не поднимается в фоне.
        if (!active || !isPaired()) return
        if (wsConnected) {
            // WebSocket уже держит данные актуальными через push.
            return
        }
        polling = true
        main.removeCallbacks(poll)
        main.post(poll)
    }

    // MARK: - Смена адреса телевизора

    /**
     * Пробует найти сопряжённый телевизор в локальной сети.
     *
     * Нужно после смены адреса телевизором: прежний адрес перестаёт отвечать, а
     * сопряжение и секрет остаются действующими — телевизор помнит устройство в
     * своём реестре. Ищем только СВОЙ телевизор (по сохранённому
     * идентификатору), только в том же сегменте, где он был сопряжён, и только
     * пока экран активен: в фоне телефон сети не спрашивает.
     */
    private fun maybeDiscoverTv() {
        if (!active || !polling || failStreak < DISCOVERY_AFTER_FAILS) return
        val id = serverId
        val knownHost = host
        if (TextUtils.isEmpty(id) || TextUtils.isEmpty(knownHost)) return
        val now = System.currentTimeMillis()
        if (now - lastDiscoveryAt < DISCOVERY_GAP_MS) return
        lastDiscoveryAt = now
        val p = port
        val t = token
        val gen = generation
        io.execute {
            val answers = LinkDiscovery.probe(
                listOf(p, LinkDiscovery.DEFAULT_PORT), DISCOVERY_TIMEOUT_MS, knownHost
            )
            val match = answers.firstOrNull {
                it.id == id && LinkDiscovery.sameLan(knownHost, it.host) &&
                    (it.host != knownHost || it.port != p)
            } ?: return@execute
            main.post {
                if (gen != generation || !active || !polling) return@post
                Log.i(TAG, "найден телевизор ${match.host}:${match.port}")
                connect(match.host, match.port, t, id)
            }
        }
    }

    // MARK: - WebSocket

    /**
     * Открывает WebSocket-соединение с телевизором. Работает на io-потоке:
     * TCP-рукопожатие блокирует поток на несколько сотен миллисекунд.
     */
    private fun connectWebSocket() {
        if (wsConnected || !isPaired()) return
        val h = host
        val p = port
        val t = token
        val gen = generation
        io.execute {
            if (wsConnected || !isPaired()) return@execute
            val client = TvLinkClient(h, p, t, true)
            val socket = client.wsConnect()
            if (socket == null) {
                // Рукопожатие провалилось — обычный HTTP-опрос продолжит работу.
                return@execute
            }
            main.post {
                // Пока шло рукопожатие, связь могли отзывать или разорвать
                // («Отсоединиться», смена адреса): чужое поколение не должно
                // поднимать фантомное «на связи» поверх разрыва.
                // Экран мог уйти с глаз, пока шло рукопожатие: тогда сокет
                // закрывается, иначе телефон держал бы соединение в фоне.
                if (gen != generation || !isPaired() || !active || !polling) {
                    socket.close()
                    return@post
                }
                ws = socket
                wsConnected = true
                startWsReceiveLoop(socket)
                Log.i(TAG, "ws: подключён к $h:$p")
            }
        }
    }

    private fun startWsReceiveLoop(socket: LinkWebSocket) {
        Thread({
            socket.listener = object : LinkWebSocket.Listener {
                override fun onMessage(text: String) {
                    handleWsMessage(text)
                }
                override fun onClose(reason: String) {
                    main.post {
                        wsConnected = false
                        ws = null
                        Log.i(TAG, "ws: закрыт ($reason)")
                        // Возвращаемся к HTTP-опросу, пока WS не переподключится.
                        if (active && polling && isPaired()) {
                            main.removeCallbacks(poll)
                            main.post(poll)
                        }
                    }
                }
            }
            socket.receiveLoop()
        }, "LiveTvLinkWs").apply {
            isDaemon = true
            start()
        }
    }

    /** Разбор push-сообщения от сервера: состояние или избранное. */
    private fun handleWsMessage(text: String) {
        try {
            val obj = JSONObject(text)
            val type = obj.optString("type", "")
            val data = obj.opt("data")
            val json = when (data) {
                is JSONObject -> data.toString()
                is String -> data
                else -> return
            }
            val gen = generation
            main.post {
                if (gen != generation) return@post
                var changed = false
                when (type) {
                    "state" -> {
                        changed = applyState(json)
                        reconcileFavourite()
                        if (!connected) connected = true
                        lastUpdateAt = System.currentTimeMillis()
                    }
                    "favourites" -> {
                        changed = applyFavourites(json)
                        lastFavouritesAt = System.currentTimeMillis()
                    }
                    "ack" -> {
                        // Ответ на команду — состояние придёт следующим push.
                    }
                }
                if (changed) {
                    saveState()
                    notifyListeners()
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "ws message: ${e.message}")
        }
    }

    /** Отправляет JSON-сообщение по WebSocket; возвращает false при обрыве. */
    private fun sendWs(json: String): Boolean {
        val socket = ws
        if (socket == null || !wsConnected) return false
        return try {
            socket.send(json)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "ws send: ${e.message}")
            false
        }
    }

    /**
     * Уровень громкости телевизора с ползунка на телефоне: процент шкалы
     * уходит командой «volume:45» тем же путём, что и клавиши пульта.
     *
     * Отдельный метод, а не [send] со строкой в вызывающем коде: перевод
     * процента в команду живёт в [VolumeScale], и никто не собирает её вручную.
     */
    /**
     * Выключить или вернуть звук телевизора, не меняя громкости.
     *
     * Команда «mute:on» / «mute:off» идёт тем же путём, что и клавиши: сокет
     * поднят — текстовым кадром, иначе HTTP-запасом. Уровень телефон не
     * трогает, поэтому после возврата звука слышна прежняя громкость.
     */
    fun sendMute(muted: Boolean) {
        send(VolumeScale.muteCommand(muted))
    }

    fun sendVolume(percent: Int) {
        if (!isPaired()) return
        val action = VolumeScale.command(percent)
        if (sendWs("{\"type\":\"command\",\"action\":\"$action\"}")) return
        // HTTP-запас без чтения состояния: палец на ползунке двигается десятки
        // раз в секунду, и лишний GET после каждой команды держал бы очередь
        // отправки, из-за чего громкость отставала бы от пальца. Уровень и так
        // приедет следующим циклом опроса.
        val h = host
        val p = port
        val t = token
        io.execute { TvLinkClient(h, p, t, true).command(action) }
    }

    fun send(action: String?) {
        if (!isPaired() || TextUtils.isEmpty(action)) return
        // WebSocket: команда уходит мгновенно, состояние придёт push-ом.
        if (sendWs("{\"type\":\"command\",\"action\":\"$action\"}")) {
            return
        }
        val gen = generation
        val h = host
        val p = port
        val t = token
        io.execute {
            val client = TvLinkClient(h, p, t, true)
            client.command(action)
            val stateJson = client.state()
            main.post {
                if (gen != generation || isError(stateJson)) return@post
                applyState(stateJson)
                // Команда или переключение могли сменить канал: звезда нового
                // канала могла разойтись с локальным избранным — сверяем сразу.
                reconcileFavourite()
                connected = true
                lastUpdateAt = System.currentTimeMillis()
                saveState()
                notifyListeners()
            }
        }
    }

    /**
     * Переключает канал на телевизоре.
     *
     * Канал называется идентификатором строки TvProvider, а не номером: номер
     * («04») на телевизоре — это ещё и небольшие целые числа столбца _ID, и
     * прежний разбор одного слова «и как id, и как номер» уводил настройку на
     * чужой канал (подробно в [LinkTune]). Номер уходит только тогда, когда id
     * неизвестен: телефон без него канал не смог бы назвать вовсе.
     */
    fun tune(channelId: Long, number: String?) {
        val ref = LinkTune.encode(channelId, number ?: "")
        if (!isPaired() || TextUtils.isEmpty(ref)) return
        // WebSocket: переключение канала без HTTP-запроса.
        if (sendWs("{\"type\":\"tune\",\"channel\":\"$ref\"}")) {
            return
        }
        val gen = generation
        val h = host
        val p = port
        val t = token
        io.execute {
            val client = TvLinkClient(h, p, t, true)
            client.tune(ref)
            val stateJson = client.state()
            main.post {
                if (gen != generation || isError(stateJson)) return@post
                applyState(stateJson)
                // Команда или переключение могли сменить канал: звезда нового
                // канала могла разойтись с локальным избранным — сверяем сразу.
                reconcileFavourite()
                connected = true
                lastUpdateAt = System.currentTimeMillis()
                saveState()
                notifyListeners()
            }
        }
    }

    fun toggleFavouriteChannel(channelId: Long): Boolean {
        if (!isPaired() || channelId <= 0) return false
        val added = !favouriteChannels.contains(channelId)
        if (added) favouriteChannels.add(channelId)
        else favouriteChannels.remove(channelId)
        notifyListeners()
        // WebSocket: команда уходит мгновенно, сервер подтвердит push-ом.
        if (sendWs("{\"type\":\"favourite_channel\",\"id\":\"$channelId\"}")) {
            return added
        }
        val gen = generation
        val h = host
        val p = port
        val t = token
        // Сбрасываем отметку: следующий цикл опроса сразу перечитает избранное
        // с телевизора и подтвердит изменение (как делает toggleFavouriteProgram).
        lastFavouritesAt = 0L
        io.execute {
            TvLinkClient(h, p, t, true).favouriteChannel(channelId.toString())
            val stateJson = TvLinkClient(h, p, t, true).state()
            main.post {
                if (gen != generation || isError(stateJson)) return@post
                applyState(stateJson)
                connected = true
                lastUpdateAt = System.currentTimeMillis()
                notifyListeners()
            }
        }
        return added
    }

    fun toggleFavouriteProgram(title: String?): Boolean {
        if (!isPaired() || TextUtils.isEmpty(title)) return false
        val value = title!!.trim()
        var existing: String? = null
        val key = normalizeTitle(value)
        for (program in favouritePrograms) {
            if (normalizeTitle(program) == key) {
                existing = program
                break
            }
        }
        val added = existing == null
        if (added) favouritePrograms.add(value)
        else favouritePrograms.remove(existing)
        notifyListeners()
        // WebSocket: команда без отдельного HTTP-запроса.
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        if (sendWs("{\"type\":\"favourite_program\",\"title\":\"$escaped\"}")) {
            return added
        }
        val gen = generation
        val h = host
        val p = port
        val t = token
        io.execute {
            val result = TvLinkClient(h, p, t, true).favouriteProgram(value)
            main.post {
                if (gen != generation || isError(result)) return@post
                lastFavouritesAt = 0L
                refreshNow()
            }
        }
        return added
    }

    // MARK: - Опрос

    // MARK: - Разбор данных

    private fun applyState(json: String): Boolean {
        if (isError(json)) return false
        return try {
            val obj = JSONObject(json)
            val next = State()
            // Ответ телевизора читается через [JsonText]: отсутствующее поле не
            // должно превращаться в слово «null» — оно доезжает до подписей
            // экрана, а там уже неотличимо от настоящих данных.
            next.revision = obj.optLong("revision", 0L)
            next.window = JsonText.value(obj.optString("window", ""), "live")
            val channel = obj.optJSONObject("channel")
            if (channel != null) {
                next.channelId = channel.optLong("id", -1L)
                next.number = JsonText.value(channel.optString("number", ""))
                next.name = JsonText.value(channel.optString("name", ""))
                // Телевизор присылает звезду канала прямо в состоянии: по ней
                // телефон замечает смену избранного, не дожидаясь списка.
                next.favourite = channel.optBoolean("favourite", false)
            }
            next.now = JsonText.value(obj.optString("now", ""))
            next.nowStart = obj.optLong("nowStart", 0L)
            next.nowEnd = obj.optLong("nowEnd", 0L)
            next.next = JsonText.value(obj.optString("next", ""))
            next.nextStart = obj.optLong("nextStart", 0L)
            next.nextEnd = obj.optLong("nextEnd", 0L)
            next.signal = JsonText.value(obj.optString("signal", ""))
            // Громкость приходит числом шкалы: телефон не пересчитывает её из
            // индекса потока — максимум у прошивки свой, и пересчёт разошёлся
            // бы с тем, что показывает телевизор.
            next.volume = obj.optInt("volume", VolumeScale.UNKNOWN)
            next.muted = obj.optBoolean("muted", false)
            val errors = obj.optJSONArray("signalErrors")
            if (errors != null) {
                for (i in 0 until errors.length()) {
                    next.signalErrors.add(errors.optLong(i, -1L))
                }
            }
            next.tracks = JsonText.value(obj.optString("tracks", ""))
            next.note = JsonText.value(obj.optString("note", ""))
            next.noteError = obj.optBoolean("noteError", false)
            next.version = JsonText.value(obj.optString("version", ""))
            next.device = JsonText.value(obj.optString("device", ""))
            next.online = obj.optBoolean("online", false)
            val signature = "${next.window}|${next.channelId}|${next.number}" +
                "|${next.name}|${next.favourite}|${next.now}|${next.nowStart}" +
                "|${next.next}|${next.nextStart}|${next.nextEnd}" +
                "|${next.signal}|${next.volume}|${next.muted}" +
                "|${next.signalErrors}|${next.tracks}" +
                "|${next.note}|${next.noteError}" +
                "|${next.version}|${next.device}|${next.online}"
            val changed = signature != stateSignature
            stateSignature = signature
            state = next
            stateCache = json
            changed
        } catch (e: Throwable) {
            Log.w(TAG, "state: ${e.message}")
            false
        }
    }

    /**
     * Сверяет звезду текущего канала из состояния со списком избранного.
     *
     * Телевизор сообщает признак избранного в каждом ответе /api/v1/state
     * (раз в 3 секунды), а сам список избранного телефон читал раз в 30 секунд:
     * звезда отставала до полуминуты. При расхождении сбрасываем отметку
     * последнего чтения — следующий цикл опроса перечитает избранное, и звезда
     * сойдётся с телевизором примерно за 3 секунды вместо 30.
     */
    private fun reconcileFavourite() {
        val current = state
        val channelId = current.channelId
        if (channelId <= 0 || favouriteChannels.contains(channelId) == current.favourite) {
            favouriteResyncKey = ""
            return
        }
        // Одно и то же расхождение форсируем один раз: если телевизор ещё не
        // сошёлся (список избранного не успел обновиться), не дёргаем эндпоинт
        // каждые 3 секунды — обычный опрос вернётся к 9 секундам.
        val key = channelId.toString() + ":" + current.favourite
        if (key == favouriteResyncKey) return
        favouriteResyncKey = key
        lastFavouritesAt = 0L
    }

    private fun applyChannels(json: String): Boolean {
        return try {
            val root = JSONObject(json)
            val array = root.optJSONArray("channels") ?: return false
            val list = ArrayList<TvApi.Channel>()
            val favourites = HashSet<Long>()
            val signature = StringBuilder()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val id = item.optLong("id", -1L)
                if (id <= 0) continue
                val number = JsonText.value(item.optString("number", ""))
                val name = JsonText.value(item.optString("name", ""))
                val serviceType = JsonText.value(item.optString("serviceType", ""),
                    "SERVICE_TYPE_AUDIO_VIDEO")
                val videoFormat = JsonText.value(item.optString("videoFormat", ""))
                val videoResolution = JsonText.value(item.optString("videoResolution", ""))
                val browsable = item.optBoolean("browsable", true)
                val locked = item.optBoolean("locked", false)
                val scrambled = item.optBoolean("scrambled", false)
                val favourite = item.optBoolean("favourite", false)
                val transportStreamId = item.optInt("transportStreamId", 0)
                list.add(TvApi.Channel(id, number, name, "tv.link", serviceType,
                    android.media.tv.TvInputInfo.TYPE_TUNER, videoFormat,
                    videoResolution, browsable, locked, scrambled,
                    transportStreamId, TvApi.serviceLabel(serviceType)))
                if (favourite) favourites.add(id)
                signature.append(id).append('|').append(number).append('|')
                    .append(name).append('|').append(serviceType).append('|')
                    .append(favourite).append(';')
            }
            val sig = signature.toString()
            val changed = sig != channelsSignature
            channelsSignature = sig
            channelsCache = json
            if (changed) {
                channels = Collections.unmodifiableList(list)
                channelById.clear()
                for (ch in list) channelById[ch.id] = ch
                favouriteChannels.clear()
                favouriteChannels.addAll(favourites)
            } else {
                favouriteChannels.clear()
                favouriteChannels.addAll(favourites)
            }
            changed
        } catch (e: Throwable) {
            Log.w(TAG, "channels: ${e.message}")
            false
        }
    }

    private fun applyGuide(json: String): Boolean {
        return try {
            val root = JSONObject(json)
            val guideObj = root.optJSONObject("guide") ?: return false
            val parsed = HashMap<Long, List<TvApi.Program>>()
            val signature = StringBuilder()
            val names = guideObj.names() ?: return false
            for (i in 0 until names.length()) {
                val key = names.optString(i, "")
                val channelId = parseLong(key, -1L)
                val array = guideObj.optJSONArray(key)
                if (channelId <= 0 || array == null) continue
                val programs = ArrayList<TvApi.Program>()
                for (p in 0 until array.length()) {
                    val item = array.optJSONObject(p) ?: continue
                    val start = item.optLong("s", 0L)
                    val end = item.optLong("e", 0L)
                    if (end <= start) continue
                    // Пустое имя — не строка сетки: без него передачу не назвать,
                    // а «null» в колонке названия читался бы как настоящее имя.
                    val title = JsonText.value(item.optString("t", ""))
                    if (title.isEmpty()) continue
                    programs.add(TvApi.Program(
                        item.optLong("id", 0L), channelId, title, "", start, end,
                        JsonText.value(item.optString("d", "")),
                        JsonText.value(item.optString("r", ""))))
                }
                if (programs.isNotEmpty()) {
                    programs.sortWith(compareBy { it.startMs })
                    parsed[channelId] = programs
                    signature.append(channelId).append(':').append(programs.size)
                        .append(':').append(programs[0].startMs).append(':')
                        .append(programs[programs.size - 1].endMs).append(';')
                }
            }
            val sig = signature.toString()
            val changed = sig != guideSignature
            guideSignature = sig
            guideCache = json
            if (changed) {
                guide = Collections.unmodifiableMap(parsed)
            }
            changed
        } catch (e: Throwable) {
            Log.w(TAG, "guide: ${e.message}")
            false
        }
    }

    private fun applyFavourites(json: String): Boolean {
        return try {
            val root = JSONObject(json)
            val chSet = HashSet<Long>()
            val channelArray = root.optJSONArray("channels")
            if (channelArray != null) {
                for (i in 0 until channelArray.length()) {
                    val id = channelArray.optLong(i, -1L)
                    if (id > 0) chSet.add(id)
                }
            }
            val prSet = HashSet<String>()
            val programArray = root.optJSONArray("programs")
            if (programArray != null) {
                for (i in 0 until programArray.length()) {
                    val title = programArray.optString(i, "").trim()
                    if (title.isNotEmpty()) prSet.add(title)
                }
            }
            val signature = StringBuilder()
            for (id in chSet) signature.append(id).append(';')
            signature.append('|')
            for (title in prSet) signature.append(normalizeTitle(title)).append(';')
            val sig = signature.toString()
            val changed = sig != favouritesSignature
            favouritesSignature = sig
            favouritesCache = json
            favouriteChannels.clear()
            favouriteChannels.addAll(chSet)
            favouritePrograms.clear()
            favouritePrograms.addAll(prSet)
            changed
        } catch (e: Throwable) {
            Log.w(TAG, "favourites: ${e.message}")
            false
        }
    }

    private fun addStateProgram(list: MutableList<TvApi.Program>, now: Boolean) {
        val title = if (now) state.now else state.next
        val start = if (now) state.nowStart else state.nextStart
        val end = if (now) state.nowEnd else maxOf(state.nextEnd, start + 60000L)
        if (TextUtils.isEmpty(title) || start <= 0) return
        for (program in list) {
            if (program.startMs == start) return
        }
        list.add(TvApi.Program(0L, state.channelId, title, "", start,
            maxOf(end, start + 1000L), "", ""))
    }

    // MARK: - Кэш

    private fun loadCache() {
        stateCache = prefs.getString(KEY_STATE, "") ?: ""
        channelsCache = prefs.getString(KEY_CHANNELS, "") ?: ""
        guideCache = prefs.getString(KEY_GUIDE, "") ?: ""
        favouritesCache = prefs.getString(KEY_FAVOURITES, "") ?: ""
        if (stateCache.isNotEmpty()) applyState(stateCache)
        if (channelsCache.isNotEmpty()) applyChannels(channelsCache)
        if (guideCache.isNotEmpty()) applyGuide(guideCache)
        if (favouritesCache.isNotEmpty()) applyFavourites(favouritesCache)
    }

    private fun saveState() {
        if (stateCache.isEmpty() || channelsCache.isEmpty()) return
        prefs.edit()
            .putString(KEY_STATE, stateCache)
            .putString(KEY_CHANNELS, channelsCache)
            .putString(KEY_GUIDE, guideCache.ifEmpty { "" })
            .putString(KEY_FAVOURITES, favouritesCache.ifEmpty { "" })
            .putLong(KEY_AT, lastUpdateAt)
            .apply()
    }

    private fun clearData() {
        channels = Collections.emptyList()
        channelById.clear()
        guide = Collections.emptyMap()
        favouriteChannels.clear()
        favouritePrograms.clear()
        state = State()
        stateSignature = ""
        channelsSignature = ""
        guideSignature = ""
        favouritesSignature = ""
        favouriteResyncKey = ""
        stateCache = ""
        channelsCache = ""
        guideCache = ""
        favouritesCache = ""
        lastUpdateAt = 0L
        lastChannelsAt = 0L
        lastGuideAt = 0L
        lastFavouritesAt = 0L
        prefs.edit()
            .remove(KEY_STATE)
            .remove(KEY_CHANNELS)
            .remove(KEY_GUIDE)
            .remove(KEY_FAVOURITES)
            .remove(KEY_AT)
            .apply()
    }

    // MARK: - Служебное

    private fun notifyListeners() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { dispatchChanged() }
            return
        }
        dispatchChanged()
    }

    private fun dispatchChanged() {
        for (listener in ArrayList(listeners)) {
            listener.onTvLinkChanged()
        }
    }

    /** Подхватывает сопряжение, сохранённое пультом или экраном QR. */
    private fun reloadPairing() {
        val stored = prefs.getString(KEY_HOST, "") ?: ""
        // Пульт пишет адрес, порт и токен одним нажатием: сравнение только по
        // адресу оставляло в памяти прежний токен, и опрос получал 401 —
        // «сопряжено», но никогда «на связи».
        val storedPort = prefs.getInt(KEY_PORT, 8765)
        val storedToken = prefs.getString(KEY_TOKEN, "") ?: ""
        val storedId = prefs.getString(KEY_SERVER_ID, "") ?: ""
        if (TextUtils.equals(stored, host) && storedPort == port
            && TextUtils.equals(storedToken, token) && TextUtils.equals(storedId, serverId)
        ) return
        generation++
        polling = false
        main.removeCallbacks(poll)
        if (TextUtils.isEmpty(stored)) {
            host = ""
            port = 8765
            token = ""
            serverId = ""
            pairingStale = false
            clearData()
        } else {
            host = stored
            port = storedPort
            token = storedToken
            serverId = storedId
            connected = false
            loadCache()
        }
        notifyListeners()
    }
}
