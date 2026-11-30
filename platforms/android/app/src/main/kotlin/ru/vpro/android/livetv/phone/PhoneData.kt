// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.content.SharedPreferences
import android.media.tv.TvInputInfo
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.Collator
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.Random
import java.util.concurrent.Executors

/**
 * Данные мобильной версии: демонстрационные каналы и программа передач,
 * избранное и необязательная загрузка реальных названий каналов из iptv-org.
 *
 * Тюнера на телефоне нет, поэтому источник данных отделён от UI: сначала
 * интерфейс получает полный демонстрационный набор и работает офлайн, затем в
 * фоне пытается получить реальный список российских каналов. Названия каналов
 * реальные, программа передач — демонстрационная: публичного EPG без договора
 * с вещателем нет, и приложение не выдаёт её за настоящую.
 *
 * Все изменения списка и избранного происходят в главном потоке; сеть
 * работает в одном фоновом потоке. Слушатели уведомляются после подмены
 * снимка, поэтому адаптеры и экран эфира не видят наполовину собранных данных.
 */
internal class PhoneData private constructor(private val context: Context) {

    // MARK: - Вложенные типы

    interface Listener {
        fun onPhoneDataChanged()
    }

    /** Реальная запись из iptv-org до превращения в [TvApi.Channel]. */
    private class Record(
        val name: String,
        val categories: String,
        val audio: Boolean
    )

    /** Ближайший показ избранной передачи. */
    class Occurrence(
        @JvmField val channel: TvApi.Channel,
        @JvmField val program: TvApi.Program,
        @JvmField val now: Boolean
    )

    // MARK: - Константы

    companion object {
        private const val TAG = "PhoneData"
        private const val PREFS = "livetv-phone"
        private const val KEY_CACHE = "iptv_channels_v1"
        private const val KEY_CACHE_AT = "iptv_channels_at_v1"
        private const val KEY_FAV_CHANNELS = "favourite_channels_v1"
        private const val KEY_FAV_PROGRAMS = "favourite_programs_v1"
        private const val URL_CHANNELS = "https://iptv-org.github.io/api/channels.json"
        private const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        private const val RETRY_MS = 2L * 60L * 1000L
        private const val MAX_REAL_CHANNELS = 140
        private const val MAX_DOWNLOAD_BYTES = 16 * 1024 * 1024
        private const val EPG_HOURS = 40L

        @Volatile
        private var instance: PhoneData? = null

        @JvmStatic
        @Synchronized
        fun get(context: Context): PhoneData {
            val current = instance
            if (current != null) return current
            val created = PhoneData(context.applicationContext)
            instance = created
            return created
        }
    }

    // MARK: - Свойства

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val listeners = mutableListOf<Listener>()
    private val tv: TvLink = TvLink.get(context)
    private val tvListener = object : TvLink.Listener {
        override fun onTvLinkChanged() {
            syncTv()
        }
    }

    /** Снимок без связки: демо-каналы или iptv-org. */
    private var fallbackChannels: List<TvApi.Channel> = emptyList()
    private var fallbackReal: Boolean = false
    private var fallbackAt: Long = 0L
    private var tvMode: Boolean = false
    private var tvChannelsSignature: String = ""

    /** Неизменяемый снимок каналов: подменяется целиком на главном потоке. */
    @Volatile
    private var channels: List<TvApi.Channel> = emptyList()
    private val channelById = mutableMapOf<Long, TvApi.Channel>()

    @Volatile private var realData: Boolean = false
    @Volatile private var refreshing: Boolean = false
    @Volatile private var refreshFailed: Boolean = false
    @Volatile private var loadedAt: Long = 0L
    @Volatile private var lastAttemptAt: Long = 0L

    private val epg = mutableMapOf<Long, List<TvApi.Program>>()
    private var epgDayKey: Int = -1

    private val favouriteChannels = linkedSetOf<String>()
    private val favouritePrograms = linkedMapOf<String, String>()
    private val normalized = mutableMapOf<String, String>()

    // MARK: - Инициализация

    init {
        loadFavourites()
        applyFallback(buildDemoChannels(), false, 0L)

        val cache = prefs.getString(KEY_CACHE, null)
        val at = prefs.getLong(KEY_CACHE_AT, 0L)
        if (!TextUtils.isEmpty(cache)) {
            try {
                val records = parseCache(cache!!)
                if (records.size >= 8) {
                    applyFallback(buildRealChannels(records), true, at)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "кэш каналов повреждён: $t")
            }
        }
        tv.addListener(tvListener)
        // Сопряжённый телефон сразу переходит в режим телевизора: демо-набор
        // ему не показывается даже до первого ответа — списки придут от
        // телевизора (или останутся пустыми, пока он молчит).
        if (tv.isPaired()) {
            applyTvSnapshot()
        }
    }

    // MARK: - Публичный интерфейс

    fun addListener(listener: Listener?) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun channels(): List<TvApi.Channel> = channels

    fun isRealData(): Boolean = realData

    fun isRefreshing(): Boolean = !tvMode && refreshing

    fun isRefreshFailed(): Boolean = if (tvMode) !tv.isConnected() else refreshFailed

    fun loadedAt(): Long = if (tvMode) tv.lastUpdateAt() else loadedAt

    fun isTvBacked(): Boolean = tvMode

    /**
     * Демонстрационный набор разрешён только несопряжённому телефону: пара
     * «телефон + телевизор» демо-каналы не показывает даже без связи — там
     * остаются сохранённые данные, полученные от телевизора.
     */
    fun demoAllowed(): Boolean = !tv.isPaired()

    fun isTvConnected(): Boolean = tvMode && tv.isConnected()

    /** Канал помечен на телевизоре как потерявший сигнал или не настроившийся. */
    fun isTvSignalError(channelId: Long): Boolean =
        isTvConnected() && tv.state().signalErrors.contains(channelId)

    fun tvLink(): TvLink = tv

    fun tvCurrentChannel(): TvApi.Channel? = tv.currentChannel()

    fun channelById(id: Long): TvApi.Channel? = channelById[id]

    fun channelByName(name: String): TvApi.Channel? {
        val key = normalize(name)
        for (channel in channels) {
            if (normalize(channel.name) == key) return channel
        }
        return null
    }

    /**
     * Обновление реального списка каналов. Без [force] свежий кэш не
     * перечитывается: приложение не ходит в сеть на каждый запуск.
     */
    fun refresh(force: Boolean) {
        // Пары «телевизор + телефон» демо-режим не касается: свой каталог
        // скачивается только пока телефон ни с чем не соединён.
        if (tv.isPaired()) return
        if (refreshing) return
        val now = System.currentTimeMillis()
        if (!force) {
            if (realData && now - loadedAt < CACHE_TTL_MS) return
            if (refreshFailed && now - lastAttemptAt < RETRY_MS) return
        }
        refreshing = true
        refreshFailed = false
        lastAttemptAt = now
        notifyChanged()
        io.execute {
            val records = downloadAndParse()
            val cacheStr = records?.let { toCache(it) }
            main.post {
                refreshing = false
                if (records == null) {
                    refreshFailed = true
                    notifyChanged()
                    return@post
                }
                val at = System.currentTimeMillis()
                applyFallback(buildRealChannels(records), true, at)
                if (cacheStr != null) {
                    prefs.edit()
                        .putString(KEY_CACHE, cacheStr)
                        .putLong(KEY_CACHE_AT, at)
                        .apply()
                }
                notifyChanged()
            }
        }
    }

    // MARK: - Программа передач

    /** Полная демонстрационная сетка канала на текущие сутки и следующие. */
    fun programs(channelId: Long): List<TvApi.Program> {
        if (tvMode) return tv.programs(channelId)
        val now = Calendar.getInstance()
        val dayKey = now.get(Calendar.YEAR) * 1000 + now.get(Calendar.DAY_OF_YEAR)
        if (dayKey != epgDayKey) {
            epg.clear()
            epgDayKey = dayKey
        }
        val cached = epg[channelId]
        if (cached != null) return cached
        val channel = channelById[channelId] ?: return emptyList()
        val list = buildEpg(channel)
        epg[channelId] = list
        return list
    }

    fun programNow(channelId: Long, nowMs: Long): TvApi.Program? {
        if (tvMode) return tv.nowProgram(channelId)
        val list = programs(channelId)
        for (program in list) {
            if (program.startMs <= nowMs && program.endMs > nowMs) return program
            if (program.startMs > nowMs) return null
        }
        return null
    }

    fun programNext(channelId: Long, nowMs: Long): TvApi.Program? {
        if (tvMode) return tv.nextProgram(channelId)
        val list = programs(channelId)
        for (program in list) {
            if (program.startMs > nowMs) return program
        }
        return null
    }

    fun programsBetween(channelId: Long, fromMs: Long, toMs: Long): List<TvApi.Program> {
        val out = mutableListOf<TvApi.Program>()
        for (program in programs(channelId)) {
            if (program.endMs > fromMs && program.startMs < toMs) {
                out.add(program)
            }
        }
        return out
    }

    /**
     * Ближайший показ передачи по названию: сначала идущие сейчас на всех
     * каналах, затем ближайшие в следующие 12 часов.
     */
    fun nearestOccurrence(title: String, nowMs: Long): Occurrence? {
        val key = normalize(title)
        if (key.isEmpty()) return null
        for (channel in channels) {
            val program = programNow(channel.id, nowMs)
            if (program != null && normalize(program.title) == key) {
                return Occurrence(channel, program, true)
            }
        }
        return nextUpcomingOccurrence(title, nowMs)
    }

    /**
     * Следующий показ передачи после [afterMs] — идущая сейчас строка в расчёт не
     * берётся, какой бы она ни была.
     *
     * На это есть причина. Первый проход [nearestOccurrence] спрашивает «что идёт
     * сейчас», а `programNow` в режиме телевизора смотрит на живые часы и переданное
     * время игнорирует: спрос его о будущем показе — и он вернёт ту же передачу,
     * которая идёт сейчас. Планировщик напоминаний, которому нужно лишь «следующее
     * начало», зацикливался на этом ответе: идущий двухчасовой фильм оставался в
     * плане после уведомления и будильник вставал снова — через секунду после
     * каждой пересборки плана. Здесь же горизонт 12 ч и только начало позже
     * [afterMs], поэтому уже начавшийся показ в план не попадает ни при какой сетке.
     */
    fun nextUpcomingOccurrence(title: String, afterMs: Long): Occurrence? {
        val key = normalize(title)
        if (key.isEmpty()) return null
        var best: TvApi.Program? = null
        var bestChannel: TvApi.Channel? = null
        val horizon = afterMs + 12L * 60L * 60L * 1000L
        for (channel in channels) {
            for (program in programs(channel.id)) {
                if (program.startMs <= afterMs) continue
                if (program.startMs > horizon) break
                if (normalize(program.title) != key) continue
                if (best == null || program.startMs < best.startMs) {
                    best = program
                    bestChannel = channel
                }
                break
            }
        }
        return if (best == null) null
        else Occurrence(bestChannel!!, best, false)
    }

    // MARK: - Избранное

    fun isFavouriteChannel(name: String): Boolean {
        if (tvMode) {
            val channel = channelByName(name)
            return channel != null && tv.isFavouriteChannel(channel.id)
        }
        return favouriteChannels.contains(normalize(name))
    }

    fun toggleFavouriteChannel(name: String): Boolean {
        if (tvMode) {
            val channel = channelByName(name) ?: return false
            val added = tv.toggleFavouriteChannel(channel.id)
            notifyChanged()
            return added
        }
        val key = normalize(name)
        if (key.isEmpty()) return false
        val added: Boolean
        if (favouriteChannels.contains(key)) {
            favouriteChannels.remove(key)
            added = false
        } else {
            favouriteChannels.add(key)
            added = true
        }
        prefs.edit()
            .putStringSet(KEY_FAV_CHANNELS, LinkedHashSet(favouriteChannels))
            .apply()
        notifyChanged()
        return added
    }

    fun favouriteChannelList(): List<TvApi.Channel> {
        val out = mutableListOf<TvApi.Channel>()
        for (channel in channels) {
            val favourite = if (tvMode)
                tv.isFavouriteChannel(channel.id)
            else
                favouriteChannels.contains(normalize(channel.name))
            if (favourite) out.add(channel)
        }
        return out
    }

    fun isFavouriteProgram(title: String): Boolean {
        if (tvMode) return tv.isFavouriteProgram(title)
        return favouritePrograms.containsKey(normalize(title))
    }

    fun toggleFavouriteProgram(title: String): Boolean {
        if (TextUtils.isEmpty(title)) return false
        if (tvMode) {
            val added = tv.toggleFavouriteProgram(title)
            notifyChanged()
            return added
        }
        val key = normalize(title)
        val added: Boolean
        if (favouritePrograms.containsKey(key)) {
            favouritePrograms.remove(key)
            added = false
        } else {
            favouritePrograms[key] = title
            added = true
        }
        persistFavourites()
        notifyChanged()
        return added
    }

    fun favouriteProgramTitles(): List<String> {
        if (tvMode) return tv.favouriteProgramTitles()
        return ArrayList(favouritePrograms.values)
    }

    // MARK: - Сеть

    private fun downloadAndParse(): List<Record>? {
        var connection: HttpURLConnection? = null
        try {
            val url = URL(URL_CHANNELS)
            connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 8000
            connection.readTimeout = 15000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "LiveTV-Android-Phone/1.5")
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "iptv-org HTTP $code")
                return null
            }
            val body = readStream(connection.inputStream)
            val records = parseChannels(body)
            Log.i(TAG, "iptv-org: российских каналов ${records.size}")
            return if (records.isEmpty()) null else records
        } catch (t: Throwable) {
            Log.w(TAG, "iptv-org недоступен: ${t.javaClass.simpleName}: ${t.message}")
            return null
        } finally {
            connection?.disconnect()
        }
    }

    private fun readStream(input: InputStream): String {
        try {
            val out = ByteArrayOutputStream(256 * 1024)
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                total += count
                if (total > MAX_DOWNLOAD_BYTES) {
                    throw IllegalStateException("ответ больше лимита")
                }
                out.write(buffer, 0, count)
            }
            return out.toString("UTF-8")
        } finally {
            input.close()
        }
    }

    private fun parseChannels(json: String): List<Record> {
        val array = JSONArray(json)
        val unique = linkedMapOf<String, Record>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            // Каталог iptv-org отдаёт пустые поля как null, а Android читает
            // такое поле словом «null»: значения снимаются через [JsonText],
            // иначе «null» попадает в название канала или в его категорию.
            if (item.optBoolean("is_nsfw", false)) continue
            if (!"RU".equals(JsonText.value(item.optString("country", "")),
                    ignoreCase = true)) continue
            val closed = JsonText.value(item.optString("closed", ""))
            if (JsonText.present(closed)) continue
            val name = JsonText.value(item.optString("name", ""))
            if (name.length < 2 || name.length > 64) continue
            // Названия вида «.black» и «#C4K360» — технические метки плейлистов,
            // а не каналы: в списке они выглядят как мусор.
            if (!name[0].isLetterOrDigit()) continue
            val categories = StringBuilder()
            var audio = false
            val cats = item.optJSONArray("categories")
            if (cats != null) {
                for (c in 0 until cats.length()) {
                    val category = JsonText.value(cats.optString(c, ""))
                    if (category.isEmpty()) continue
                    if ("radio".equals(category, ignoreCase = true)) audio = true
                    if (categories.isNotEmpty()) categories.append(" \u00B7 ")
                    categories.append(category)
                }
            }
            val key = name.lowercase(Locale.ROOT)
            if (!unique.containsKey(key)) {
                unique[key] = Record(name, categories.toString(), audio)
            }
        }
        val records = ArrayList(unique.values)
        val collator = Collator.getInstance(Locale("ru", "RU"))
        records.sortWith { a, b -> collator.compare(a.name, b.name) }
        if (records.size > MAX_REAL_CHANNELS) {
            return ArrayList(records.subList(0, MAX_REAL_CHANNELS))
        }
        return records
    }

    private fun toCache(records: List<Record>): String? {
        return try {
            val array = JSONArray()
            for (record in records) {
                val item = JSONObject()
                item.put("n", record.name)
                item.put("c", record.categories)
                item.put("a", record.audio)
                array.put(item)
            }
            array.toString()
        } catch (t: Throwable) {
            null
        }
    }

    private fun parseCache(json: String): List<Record> {
        val array = JSONArray(json)
        val records = mutableListOf<Record>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val name = item.optString("n", "").trim()
            if (name.isEmpty()) continue
            records.add(Record(name, item.optString("c", ""),
                item.optBoolean("a", false)))
        }
        return records
    }

    // MARK: - Сборка снимков

    private fun applyFallback(list: List<TvApi.Channel>, real: Boolean, at: Long) {
        fallbackChannels = list.toList()
        fallbackReal = real
        fallbackAt = at
        // Свой каталог показывается только тому, кто ни с чем не соединён:
        // у пары «телефон + телевизор» демо-набор не замена эфиру.
        if (!tvMode && demoAllowed()) {
            applyChannels(list, real, at)
        }
    }

    private fun applyChannels(list: List<TvApi.Channel>, real: Boolean, at: Long) {
        channels = list.toList()
        channelById.clear()
        for (channel in list) {
            channelById[channel.id] = channel
        }
        realData = real
        loadedAt = at
        // Снимок сменился: прежние id каналов могут означать другие каналы.
        epg.clear()
        epgDayKey = -1
    }

    private fun applyTvSnapshot() {
        tvMode = true
        tvChannelsSignature = tvChannelsSignature()
        // Пустой кэш телевизора — это пустой список, а не повод показать
        // демо-каналы: телефон сопряжён и ждёт свой телевизор, а не подмену.
        applyChannels(tv.channels(), true, tv.lastUpdateAt())
    }

    /**
     * Пересобирает снимок по состоянию связки.
     *
     * Сопряжённый телефон живёт только данными телевизора: своего каталога
     * (iptv-org) и демонстрационного набора в этом режиме нет вовсе. Связь могла
     * пропасть — тогда показывается сохранённый кэш телевизора, а не демо-список;
     * когда связь вернётся, снимок обновится живьём. Демо-каналы остаются только
     * у несопряжённого телефона: это его собственный режим, а не замена эфиру.
     */
    private fun syncTv() {
        if (tv.isPaired()) {
            val signature = tvChannelsSignature()
            if (!tvMode || signature != tvChannelsSignature) {
                applyTvSnapshot()
            } else if (tvMode) {
                // Связь могла пропасть или вернуться: подпись каналов та же, но
                // состояние снимка обязано догнать связку.
                applyChannels(tv.channels(), true, tv.lastUpdateAt())
            }
        } else if (tvMode) {
            // Отсоединились: телефон снова сам по себе, и демо-набор ему опять
            // разрешён — он не показан лишь пока тот был сопряжён.
            tvMode = false
            tvChannelsSignature = ""
            applyChannels(fallbackChannels, fallbackReal, fallbackAt)
        } else if (!demoAllowed()) {
            // Сопряглись, а снимок ещё не пересобран: показанное демо-содержимое
            // обязано уйти сразу, не дожидаясь первого ответа телевизора.
            applyChannels(tv.channels(), true, tv.lastUpdateAt())
            tvMode = true
            tvChannelsSignature = tvChannelsSignature()
        }
        notifyChanged()
    }

    private fun tvChannelsSignature(): String {
        val sb = StringBuilder()
        for (channel in tv.channels()) {
            sb.append(channel.id).append('|').append(channel.number)
                .append('|').append(channel.name).append('|')
                .append(channel.serviceType).append('|')
                .append(tv.isFavouriteChannel(channel.id)).append(';')
        }
        return sb.toString()
    }

    private fun buildDemoChannels(): List<TvApi.Channel> {
        val video = arrayOf(
            arrayOf("01", "Первый"), arrayOf("02", "Россия-1"),
            arrayOf("03", "Матч ТВ"), arrayOf("04", "НТВ"),
            arrayOf("05", "Пятница!"), arrayOf("06", "Россия-К"),
            arrayOf("07", "Россия-24"), arrayOf("08", "Карусель"),
            arrayOf("09", "ОТР"), arrayOf("10", "ТВ Центр"),
            arrayOf("11", "РЕН ТВ"), arrayOf("12", "Спас"),
            arrayOf("13", "СТС"), arrayOf("14", "Домашний"),
            arrayOf("15", "ТВ-3"), arrayOf("16", "Звезда"),
            arrayOf("17", "Мир"), arrayOf("18", "ТНТ"),
            arrayOf("19", "Муз-ТВ"), arrayOf("20", "Просвещение"))
        val radio = arrayOf(
            arrayOf("101", "Радио Маяк"), arrayOf("102", "Вести FM"),
            arrayOf("103", "Радио России"), arrayOf("104", "Радио Культура"),
            arrayOf("105", "Детское радио"), arrayOf("106", "Relax FM"))
        val out = mutableListOf<TvApi.Channel>()
        var id = 1001L
        for (item in video) {
            out.add(TvApi.Channel(id++, item[0], item[1], "phone.demo",
                "SERVICE_TYPE_AUDIO_VIDEO", TvInputInfo.TYPE_TUNER,
                "1080p", "1920\u00D71080", true, false, false, 0,
                context.getString(R.string.phone_demo_tv_desc)))
        }
        for (item in radio) {
            out.add(TvApi.Channel(id++, item[0], item[1], "phone.demo",
                "SERVICE_TYPE_AUDIO", TvInputInfo.TYPE_TUNER,
                "", "", true, false, false, 0,
                context.getString(R.string.phone_demo_radio_desc)))
        }
        return out
    }

    private fun buildRealChannels(records: List<Record>): List<TvApi.Channel> {
        val out = mutableListOf<TvApi.Channel>()
        var id = 2001L
        var number = 1
        for (record in records) {
            if (record.name.isEmpty() || !record.name[0].isLetterOrDigit()) continue
            out.add(TvApi.Channel(id++, String.format(Locale.US, "%02d", number++),
                record.name, "phone.iptv",
                if (record.audio) "SERVICE_TYPE_AUDIO" else "SERVICE_TYPE_AUDIO_VIDEO",
                TvInputInfo.TYPE_TUNER, "", "", true, false, false, 0,
                record.categories))
        }
        // Цифровое радио демонстрационное: у iptv-org нет надёжного признака
        // радиоканала, а режим радио должен остаться проверяемым.
        val radio = arrayOf(
            arrayOf("101", "Радио Маяк"), arrayOf("102", "Вести FM"),
            arrayOf("103", "Радио России"), arrayOf("104", "Радио Культура"),
            arrayOf("105", "Детское радио"), arrayOf("106", "Relax FM"))
        id = 3001L
        for (item in radio) {
            out.add(TvApi.Channel(id++, item[0], item[1], "phone.demo",
                "SERVICE_TYPE_AUDIO", TvInputInfo.TYPE_TUNER,
                "", "", true, false, false, 0,
                context.getString(R.string.phone_demo_radio_desc)))
        }
        return out
    }

    // MARK: - Демонстрационная программа передач

    private fun buildEpg(channel: TvApi.Channel): List<TvApi.Program> {
        val start = Calendar.getInstance()
        start.set(Calendar.HOUR_OF_DAY, 0)
        start.set(Calendar.MINUTE, 0)
        start.set(Calendar.SECOND, 0)
        start.set(Calendar.MILLISECOND, 0)
        val from = start.timeInMillis
        val to = from + EPG_HOURS * 60L * 60L * 1000L
        val seed = channel.name.hashCode().toLong() * 31L + epgDayKey
        val random = Random(seed)
        val titles = programTitles(channel.name)
        val notes = programNotes(channel.name)
        val lengths = programLengths(channel.name)
        val out = mutableListOf<TvApi.Program>()
        var cursor = from
        var index = 0
        var titleIndex = random.nextInt(titles.size)
        while (cursor < to) {
            val minutes = lengths[random.nextInt(lengths.size)]
            val end = minOf(cursor + minutes * 60L * 1000L, to)
            val title = titles[titleIndex % titles.size]
            val note = notes[(titleIndex + index) % notes.size]
            out.add(TvApi.Program(channel.id * 1000L + index, channel.id,
                title, "", cursor, end, note, ""))
            titleIndex++
            index++
            cursor = end
        }
        return out
    }

    private fun programTitles(channelName: String): Array<String> {
        val name = channelName.lowercase(Locale.ROOT)
        if (name.contains("матч"))
            return arrayOf("Спортивные новости", "Футбол. Обзор тура",
                "Хоккей. Матч дня", "Олимпийский дневник", "Спорт без границ",
                "Биатлон. Кубок мира")
        if (name.contains("карусель") || name.contains("детское"))
            return arrayOf("Смешарики", "Фиксики", "Турбозавры",
                "Мультфильмы", "Сказка на ночь", "Утро в Простоквашино")
        if (name.contains("муз") || name.contains("relax"))
            return arrayOf("Музыкальный нон-стоп", "Топ-10", "Клипы",
                "Концерт", "Утренний эфир", "Вечерний плейлист")
        if (name.contains("24") || name.contains("вести") || name.contains("маяк"))
            return arrayOf("Новости", "Вести", "Страна и мир",
                "Специальный репортаж", "Интервью", "Экономика сегодня")
        if (name.contains("культур") || name.contains("просвещ"))
            return arrayOf("Культурный обмен", "Лекторий", "Документальный фильм",
                "Театральный вечер", "Классика", "Разговор о культуре")
        if (name.contains("спас"))
            return arrayOf("Беседа", "Православный календарь", "Документальный фильм",
                "Духовная музыка", "Слово пастыря", "Паломничество")
        if (name.contains("звезда"))
            return arrayOf("Легенды армии", "Военный архив", "Документальный фильм",
                "Парад Победы", "Оружие России", "История в лицах")
        if (name.contains("стс") || name.contains("тнт") || name.contains("тв-3")
            || name.contains("домашний") || name.contains("пятница"))
            return arrayOf("Большая страна", "Роковой мужчина", "Девушка и дельфин",
                "Капкан для двоих", "Сериал", "Премьера", "Парад юмора")
        return arrayOf("Доброе утро", "Новости", "Парад юмора", "Вести",
            "Пусть говорят", "Человек и закон", "Вечерний эфир", "Кинопоказ")
    }

    private fun programNotes(channelName: String): Array<String> {
        val name = channelName.lowercase(Locale.ROOT)
        if (name.contains("матч"))
            return arrayOf("Главные события спортивного дня.",
                "Разбор матчей и интервью.", "Прямая трансляция.")
        if (name.contains("карусель") || name.contains("детское"))
            return arrayOf("Мультфильмы для всей семьи.", "Любимые герои и новые истории.")
        if (name.contains("муз") || name.contains("relax"))
            return arrayOf("Музыка без перерыва.", "Лучшие клипы и новинки.")
        if (name.contains("24") || name.contains("вести") || name.contains("маяк"))
            return arrayOf("Главные новости часа.", "Репортажи и комментарии.")
        return arrayOf("Демонстрационная программа передач.",
            "Новый выпуск.", "Лучшее за неделю.")
    }

    private fun programLengths(channelName: String): IntArray {
        val name = channelName.lowercase(Locale.ROOT)
        if (name.contains("24") || name.contains("вести") || name.contains("маяк"))
            return intArrayOf(30, 30, 60, 60, 30)
        if (name.contains("карусель") || name.contains("детское"))
            return intArrayOf(30, 30, 30, 60)
        return intArrayOf(30, 45, 60, 60, 90, 120)
    }

    // MARK: - Служебное

    private fun loadFavourites() {
        val channelSet = prefs.getStringSet(KEY_FAV_CHANNELS, null)
        if (channelSet != null) {
            favouriteChannels.addAll(channelSet)
        }
        val programSet = prefs.getStringSet(KEY_FAV_PROGRAMS, null)
        if (programSet != null) {
            for (value in programSet) {
                val tab = value.indexOf('\t')
                if (tab <= 0) continue
                val key = value.substring(0, tab)
                val title = value.substring(tab + 1)
                if (key.isNotEmpty() && title.isNotEmpty()) {
                    favouritePrograms[key] = title
                }
            }
        }
    }

    private fun persistFavourites() {
        val values = linkedSetOf<String>()
        for ((key, value) in favouritePrograms) {
            values.add("$key\t$value")
        }
        prefs.edit().putStringSet(KEY_FAV_PROGRAMS, values).apply()
    }

    private fun normalize(value: String?): String {
        if (value == null) return ""
        val cached = normalized[value]
        if (cached != null) return cached
        val plain = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
        normalized[value] = plain
        return plain
    }

    private fun notifyChanged() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { dispatchChanged() }
            return
        }
        dispatchChanged()
    }

    private fun dispatchChanged() {
        for (listener in listeners.toList()) {
            listener.onPhoneDataChanged()
        }
    }
}
