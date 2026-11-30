// Автор: SnowCat.
package ru.vpro.android.livetv

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Общий кэш эфирной информации на весь процесс: каналы, тюнерные индексы и
 * программа передач. Один экземпляр отдаёт данные всем панелям, поэтому
 * открытие диалога не заказывает провайдера заново.
 *
 * Экран подписывается на изменения через [Listener] и обновляет
 * только то, что реально видно: строку канала, панель информации, программу
 * передач. Слушатели вызываются на главном потоке; кэш можно читать оттуда же
 * без блокировок.
 *
 * Программа читается ОДНИМ фоновым потоком в порядке приоритета: текущий
 * канал, соседи, затем остальные тюнерные каналы. Это не нагружает TvProvider
 * параллельными запросами и позволяет держать готовыми все строки списка.
 *
 * Снимок каналов и программы сохраняется в `cacheDir` после паузы
 * изменений. При следующем запуске процесса данные поднимаются до первого
 * запроса к провайдеру: диалоги открываются мгновенно, а свежие данные
 * доезжают фоном.
 *
 * Автор: SnowCat.
 */
@SuppressLint("StaticFieldLeak")
class LiveCache private constructor(app: Context) {

    // MARK: - События кэша

    /** Список каналов и тюнерные индексы обновились. */
    companion object {
        @JvmField val CHANGE_CHANNELS: Int = 1
        /** Доехала программа одного канала; channelId <= 0 — сразу много. */
        @JvmField val CHANGE_EPG: Int = 1 shl 1
        /** Очередь фоновых чтений опустела: можно один раз прогреть раскладку. */
        @JvmField val CHANGE_IDLE: Int = 1 shl 2
        /** Срок жизни программы: устаревшая показывается сразу, свежая — фоном. */
        @JvmField val EPG_TTL_MS: Long = 60_000L

        private const val TAG = "LiveTvCache"
        private const val SNAPSHOT_FILE = "livetv-cache-v1.bin"
        private const val SNAPSHOT_MAGIC = 0x4C545631
        private const val SNAPSHOT_VERSION = 2
        /** Старше этого снимок программы бесполезен: показываем только каналы. */
        private const val SNAPSHOT_MAX_AGE_MS = 12L * 60L * 60L * 1000L
        private const val MAX_EPG_ENTRIES = 384
        private const val MAX_SNAPSHOT_ITEMS = 1024
        private const val MAX_STRING_BYTES = 32768
        private const val SAVE_DELAY_MS = 1500L
        private val UTF8 = Charsets.UTF_8
        private const val CHANGE_NONE = 0

        @Volatile
        private var instance: LiveCache? = null

        @JvmStatic
        fun get(context: Context): LiveCache {
            synchronized(LiveCache::class.java) {
                return instance ?: LiveCache(context.applicationContext).also {
                    instance = it
                    // Снимок с диска читается сразу и отдельным потоком: каналы
                    // и программа доступны до ответа провайдера.
                    it.loadSnapshot()
                }
            }
        }

        /** Отпечаток списка: изменение названия, номера или тюнерного набора. */
        private fun signature(
            list: List<TvApi.Channel>,
            indexes: List<Int>
        ): String {
            val sb = StringBuilder(list.size * 32)
            for (ch in list) {
                sb.append(ch.id).append('|')
                    .append(ch.number).append('|')
                    .append(ch.name).append('|')
                    .append(ch.inputId).append('|')
                    .append(ch.serviceType).append('|')
                    .append(ch.type).append('|')
                    .append(ch.videoFormat).append('|')
                    .append(ch.videoResolution).append('|')
                    .append(ch.description).append('\n')
            }
            sb.append("tuner:")
            for (idx in indexes) sb.append(idx).append(',')
            return sb.toString()
        }

        private fun writeString(out: DataOutputStream, value: String?) {
            val text = value ?: ""
            var bytes = text.toByteArray(UTF8)
            if (bytes.size > MAX_STRING_BYTES) {
                // UTF-8: не более 3 байт на BMP-символ; делим с запасом.
                val length = minOf(text.length, MAX_STRING_BYTES / 4)
                bytes = text.substring(0, length).toByteArray(UTF8)
            }
            out.writeInt(bytes.size)
            out.write(bytes)
        }

        private fun readString(input: DataInputStream): String {
            val length = input.readInt()
            if (length < 0 || length > MAX_STRING_BYTES) {
                throw IllegalArgumentException("строка снимка: $length")
            }
            val bytes = ByteArray(length)
            input.readFully(bytes)
            return String(bytes, UTF8)
        }
    }

    // MARK: - Вложенные типы

    /** Слушатель событий кэша. */
    interface Listener {
        fun onCacheChanged(change: Int, channelId: Long)
    }

    /** Программа канала и момент её чтения. */
    class EpgEntry internal constructor(
        @JvmField val programs: List<TvApi.Program>,
        @JvmField val fetchedAt: Long
    )

    // MARK: - Состояние

    private val app: Context = app
    private val main: Handler = Handler(Looper.getMainLooper())
    private val epgReader = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val disk = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val listeners =
        java.util.concurrent.CopyOnWriteArrayList<Listener>()
    private val epg = linkedMapOf<Long, EpgEntry>()
    private val epgLoading = linkedSetOf<Long>()
    private val epgQueued = linkedSetOf<Long>()
    private val epgQueue = ArrayDeque<Long>()

    /**
     * Дополнение из открытого каталога IPTV: сведения о каналах и программа
     * каталога. Лежат отдельно от эфирной программы, чтобы включение и
     * выключение настройки не трогало то, что пришло из тюнера.
     */
    @Volatile
    private var iptvFacts: Map<Long, IptvFacts> = emptyMap()

    @Volatile
    private var iptvPrograms: Map<Long, List<TvApi.Program>> = emptyMap()

    /** Поколение дополнения: смена данных сбрасывает запомненное слияние. */
    @Volatile
    private var iptvVersion: Long = 0L

    /** Запомненное слияние: id канала → (отпечаток, программа). */
    private val mergedCache = HashMap<Long, Pair<String, EpgEntry>>()

    @Volatile
    private var channels: List<TvApi.Channel> = emptyList()
    @Volatile
    private var tunerIndexes: List<Int> = emptyList()
    @Volatile
    private var tunerInputIds: Set<String> = emptySet()

    /**
     * Есть ли в устройстве вход ТВ-тюнера: null — ещё не знаем (входы не
     * читались или их чтение упало). По этому признаку главный экран выбирает
     * между «нет тюнера» и «нет каналов», поэтому «не знаю» — отдельное
     * значение, а не false.
     */
    @Volatile
    private var tunerInputPresent: Boolean? = null

    private var channelsSignature = ""
    private var channelsLoaded = false
    /**
     * Что ложится в снимок на диске. Обычно это тот же список, что и в памяти,
     * но пустой ответ провайдера (ни одного тюнерного канала) не должен затирать
     * рабочий снимок: следующий запуск иначе откроется по «каналов нет» и
     * покажет экран проблемы, пока свежее чтение не вернёт список.
     */
    private var diskChannels: List<TvApi.Channel> = emptyList()
    private var diskTunerIndexes: List<Int> = emptyList()
    private var epgInFlight = false
    /**
     * Поколение кэша: `trimMemory` увеличивает его, и результат чтения,
     * доехавший после сброса, выбрасывается — иначе он вернул бы в кэш
     * одиночную передачу и снова помметил снимок грязным для записи.
     */
    private var generation = 0
    /** Очередь уже опустела, и об этом сообщили слушателям. */
    private var idleNotified = true
    private var dirty = false
    private var saveScheduled = false

    /**
     * Стенд съёмки скриншотов: каналы и программа подложены демонстрационные.
     * Пока флаг стоит, очередь чтения провайдера не запускается (демо-программу
     * не перетирает пустой ответ) и снимок на диск не пишется — подставные
     * данные не должны пережить запуск стенда.
     */
    internal var standMode = false

    private val saveTask = Runnable {
        saveScheduled = false
        if (!dirty) return@Runnable
        dirty = false
        scheduleSave()
    }

    // MARK: - Подписка

    fun addListener(listener: Listener?) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener?) {
        if (listener != null) listeners.remove(listener)
    }

    // MARK: - Каналы

    fun hasChannels(): Boolean = channelsLoaded && channels.isNotEmpty()

    fun channelCount(): Int = channels.size

    fun epgCount(): Int = epg.size

    fun channels(): List<TvApi.Channel> = channels

    fun tunerIndexes(): List<Int> = tunerIndexes

    fun tunerInputIds(): Set<String> = tunerInputIds

    /** Наличие входа тюнера: true — есть, false — нет, null — не выяснено. */
    fun hasTunerInput(): Boolean? = tunerInputPresent

    /** Публикует результат перечисления входов (фоновое чтение). */
    fun setTunerInputPresent(present: Boolean?) {
        if (!onMain()) {
            main.post { setTunerInputPresent(present) }
            return
        }
        tunerInputPresent = present
    }

    /**
     * Публикует список каналов из фонового чтения. Одинаковый список не
     * рассылается повторно: экран не перестраивает строки без причины.
     */
    fun setChannels(
        loaded: List<TvApi.Channel>,
        ids: Set<String>,
        indexes: List<Int>
    ) {
        if (!onMain()) {
            val copy = ArrayList(loaded)
            val idCopy = LinkedHashSet(ids)
            val indexCopy = ArrayList(indexes)
            main.post { setChannels(copy, idCopy, indexCopy) }
            return
        }
        val next = java.util.Collections.unmodifiableList(ArrayList(loaded))
        val nextIdx = java.util.Collections.unmodifiableList(ArrayList(indexes))
        val nextIds = java.util.Collections.unmodifiableSet(LinkedHashSet(ids))
        // Пустой ответ провайдера оставляем в памяти (экран скажет правду про
        // текущий запуск), но на диск кладём последний рабочий список — если
        // тюнер в устройстве вообще есть. Так следующий запуск не начнётся с
        // «каналов нет» из-за одного неудачного чтения.
        val keepDisk = nextIdx.isEmpty() && diskChannels.isNotEmpty() && tunerInputPresent != false
        if (!keepDisk) {
            diskChannels = next
            diskTunerIndexes = nextIdx
        }
        val nextSig = signature(next, nextIdx)
        val changed = !channelsLoaded || nextSig != channelsSignature
        channels = next
        tunerIndexes = nextIdx
        tunerInputIds = nextIds
        channelsSignature = nextSig
        channelsLoaded = true
        trimEpg()
        saveSoon()
        if (changed) {
            Log.i(TAG, "каналы приняты: ${next.size}, тюнерных ${nextIdx.size}")
            notifyChanged(CHANGE_CHANNELS, 0L)
        }
    }

    // MARK: - Программа передач

    /**
     * Программа канала. Если включено дополнение из открытого каталога IPTV,
     * ответ — слияние: передачи эфира остаются нетронутыми, передачи каталога
     * занимают только промежутки между ними ([IptvMerge.mergePrograms]).
     * Приоритет всегда у тюнера, поэтому включённый каталог не может ни
     * заменить, ни сдвинуть эфирную передачу.
     */
    fun epg(channelId: Long): EpgEntry? {
        val base = epg[channelId] ?: return mergedIptvOnly(channelId)
        val supplement = iptvPrograms[channelId]
        if (supplement.isNullOrEmpty()) return base
        // Слияние — не горячий путь отрисовки, но строки списка читают его
        // часто, поэтому результат запоминается до смены эфирной программы
        // или дополнения: без памяти каждый пересчёт собирал бы список заново.
        val signature = base.fetchedAt.toString() + "|" + base.programs.size + "|" + iptvVersion
        val cached = mergedCache[channelId]
        if (cached != null && cached.first == signature) return cached.second
        val merged = IptvMerge.mergePrograms(
            base.programs, supplement, System.currentTimeMillis()
        )
        val entry = if (merged.size == base.programs.size) base else EpgEntry(merged, base.fetchedAt)
        mergedCache[channelId] = Pair(signature, entry)
        return entry
    }

    /**
     * Канал, про который эфир ещё не сказал ничего, а каталог уже знает:
     * отдаём только передачи каталога. Пустой ответ провайдера — не повод
     * прятать то, что честно пришло другим путём.
     */
    private fun mergedIptvOnly(channelId: Long): EpgEntry? {
        val supplement = iptvPrograms[channelId] ?: return null
        if (supplement.isEmpty()) return null
        val nowMs = System.currentTimeMillis()
        val relevant = ArrayList<TvApi.Program>(supplement.size)
        for (program in supplement) {
            if (program.endMs > nowMs) relevant.add(program)
        }
        if (relevant.isEmpty()) return null
        return EpgEntry(relevant, System.currentTimeMillis())
    }

    fun hasEpg(channelId: Long): Boolean =
        epg.containsKey(channelId) || !iptvPrograms[channelId].isNullOrEmpty()

    /**
     * Номер публикации дополнения. Меняется на каждом `publishIptv`, поэтому
     * по нему видно, показывал ли экран именно эти данные или отстал.
     */
    internal fun iptvPublicationVersion(): Long = iptvVersion

    /** Сведения открытого каталога IPTV о канале тюнера; null — не сопоставлен. */
    internal fun facts(channelId: Long): IptvFacts? = iptvFacts[channelId]

    /** Дополнение из каталога включено и сопоставлено хотя бы одному каналу. */
    fun hasIptvSupplement(): Boolean = iptvFacts.isNotEmpty()

    /**
     * Публикует результат синхронизации дополнения. Зовётся из [IptvSync] на
     * главном потоке; пустая публикация (настройку выключили) снимает
     * дополнение, но не трогает эфирные данные.
     */
    internal fun publishIptv(
        facts: Map<Long, IptvChannel>?,
        loaded: Map<Long, List<TvApi.Program>>?
    ) {
        if (!onMain()) {
            val factsCopy = if (facts == null) null else HashMap(facts)
            val loadedCopy = if (loaded == null) null else HashMap(loaded)
            main.post { publishIptv(factsCopy, loadedCopy) }
            return
        }
        iptvFacts = if (facts == null) {
            emptyMap()
        } else {
            val mapped = HashMap<Long, IptvFacts>(facts.size * 2)
            for ((channelId, channel) in facts) {
                mapped[channelId] = IptvFacts(channel, IptvSource.SOURCE)
            }
            mapped
        }
        iptvPrograms = if (loaded == null) emptyMap() else HashMap(loaded)
        iptvVersion++
        mergedCache.clear()
        if (iptvFacts.isEmpty()) {
            notifyChanged(CHANGE_EPG, -1L)
            return
        }
        notifyChanged(CHANGE_EPG, -1L)
    }

    /**
     * Кладёт программу канала напрямую, минуя чтение провайдера. Нужен стенду
     * съёмки: в эмуляторе TvProvider нет, и обычный путь вернул бы пустую
     * сетку. Слушателям сообщается так же, как после фонового чтения.
     */
    fun putEpg(channelId: Long, programs: List<TvApi.Program>) {
        if (!onMain()) {
            val copy = ArrayList(programs)
            main.post { putEpg(channelId, copy) }
            return
        }
        epg[channelId] = EpgEntry(programs, SystemClock.uptimeMillis())
        notifyChanged(CHANGE_EPG, channelId)
    }

    fun isEpgLoading(channelId: Long): Boolean =
        epgLoading.contains(channelId) || epgQueued.contains(channelId)

    /**
     * Заказывает программу канала. Свежая запись не перезапрашивается, если
     * force == false; повторные заказы одного канала схлопываются.
     */
    fun requestEpg(channelId: Long, force: Boolean) {
        if (channelId <= 0) return
        // Стенд съёмки: программу подложили, читать провайдера не у кого.
        if (standMode) return
        if (!onMain()) {
            main.post { requestEpg(channelId, force) }
            return
        }
        val cached = epg[channelId]
        val fresh = cached != null
            && SystemClock.uptimeMillis() - cached.fetchedAt < EPG_TTL_MS
        if (!force && fresh) return
        if (epgLoading.contains(channelId) || epgQueued.contains(channelId)) return
        epgQueued.add(channelId)
        epgQueue.addLast(channelId)
        idleNotified = false
        pump()
    }

    /** Ставит в очередь программу всех тюнерных каналов (устаревшее — по TTL). */
    fun requestAllEpg() {
        if (!onMain()) {
            main.post { requestAllEpg() }
            return
        }
        for (i in tunerIndexes.indices) {
            val index = tunerIndexes[i]
            if (index >= 0 && index < channels.size) {
                requestEpg(channels[index].id, false)
            }
        }
    }

    /**
     * Прогрев в порядке важности: текущий канал уже мог быть заказан экраном,
     * затем его соседи, затем весь список. Текущий запрос стартует сразу.
     */
    fun prefetchAll(currentTunerPosition: Int) {
        var position = currentTunerPosition
        if (position >= 0 && position < tunerIndexes.size) {
            val previous = if (position > 0) tunerIndexes[position - 1] else -1
            if (previous >= 0 && previous < channels.size) {
                requestEpg(channels[previous].id, false)
            }
            val next =
                if (position + 1 < tunerIndexes.size) tunerIndexes[position + 1] else -1
            if (next >= 0 && next < channels.size) {
                requestEpg(channels[next].id, false)
            }
        }
        requestAllEpg()
    }

    /** Дождёмся, когда фоновые чтения закончатся, прежде чем писать снимок. */
    fun flush() {
        if (!onMain()) {
            main.post { flush() }
            return
        }
        main.removeCallbacks(saveTask)
        saveScheduled = false
        if (dirty) {
            dirty = false
            scheduleSave()
        }
    }

    // MARK: - Приватные методы: очередь чтения

    private fun pump() {
        if (epgInFlight) return
        var id = epgQueue.removeFirstOrNull()
        while (id != null && !epgQueued.remove(id)) {
            id = epgQueue.removeFirstOrNull()
        }
        if (id == null) {
            notifyIdle()
            return
        }
        epgInFlight = true
        val channelId = id
        epgLoading.add(channelId)
        val startedAt = SystemClock.uptimeMillis()
        val gen = generation
        epgReader.execute {
            val programs = mutableListOf<TvApi.Program>()
            try {
                val loaded = TvApi.programs(app, channelId)
                if (loaded != null) programs.addAll(loaded)
            } catch (t: Throwable) {
                Log.w(TAG, "программа канала $channelId не прочиталась: $t")
            }
            val result = programs.toList()
            val spent = SystemClock.uptimeMillis() - startedAt
            main.post {
                epgInFlight = false
                epgLoading.remove(channelId)
                if (gen != generation) {
                    // Кэш сброшен по требованию системы во время чтения:
                    // результат не возвращаем и снимок не грязним.
                    pump()
                    return@post
                }
                epg[channelId] = EpgEntry(result, SystemClock.uptimeMillis())
                trimEpg()
                saveSoon()
                Log.i(
                    TAG,
                    "программа канала $channelId: ${result.size} передач · за $spent мс"
                )
                notifyChanged(CHANGE_EPG, channelId)
                pump()
            }
        }
    }

    private fun notifyIdle() {
        if (idleNotified || epgInFlight || epgQueue.isNotEmpty()) return
        idleNotified = true
        notifyChanged(CHANGE_IDLE, 0L)
    }

    // MARK: - Предел кэша

    /** Держим программу только для существующих тюнерных каналов. */
    private fun trimEpg() {
        if (tunerIndexes.isEmpty()) return
        val allowed = linkedSetOf<Long>()
        for (i in tunerIndexes.indices) {
            val index = tunerIndexes[i]
            if (index >= 0 && index < channels.size) {
                allowed.add(channels[index].id)
            }
        }
        val it = epg.entries.iterator()
        while (it.hasNext()) {
            if (!allowed.contains(it.next().key)) it.remove()
        }
        if (epg.size <= MAX_EPG_ENTRIES) return
        while (epg.size > MAX_EPG_ENTRIES) {
            var oldestKey: Long? = null
            var oldestAt = Long.MAX_VALUE
            for ((key, value) in epg) {
                if (value.fetchedAt < oldestAt) {
                    oldestAt = value.fetchedAt
                    oldestKey = key
                }
            }
            if (oldestKey == null) return
            epg.remove(oldestKey)
        }
    }

    // MARK: - Уведомления

    private fun notifyChanged(change: Int, channelId: Long) {
        if (change == CHANGE_NONE) return
        if (onMain()) {
            dispatch(change, channelId)
            return
        }
        main.post { dispatch(change, channelId) }
    }

    /** Сбой одного слушателя не должен останавливать очередь чтений. */
    private fun dispatch(change: Int, channelId: Long) {
        for (listener in listeners) {
            try {
                listener.onCacheChanged(change, channelId)
            } catch (t: Throwable) {
                Log.w(TAG, "слушатель кэша упал: $t")
            }
        }
    }

    // MARK: - Снимок

    /**
     * Сбросить программу по требованию системы (onTrimMemory). Данные не
     * теряются: снимок на диске остаётся, а при возврате экран запросит
     * свежие передачи заново. Очередь чтений очищается, чтобы не дочитывать
     * то, что уже никто не ждёт.
     */
    fun trimMemory() {
        if (!onMain()) {
            main.post { trimMemory() }
            return
        }
        val had = epg.isNotEmpty() || epgQueue.isNotEmpty()
        generation++
        epg.clear()
        epgLoading.clear()
        epgQueued.clear()
        epgQueue.clear()
        // Снимок на диске не перезаписываем пустотой: отменяем грязный флаг
        // и отложенную запись — на диске остаёт последний полный снимок.
        dirty = false
        saveScheduled = false
        main.removeCallbacks(saveTask)
        if (had) {
            // Слушателей не будим: рассылка CHANGE_EPG заставила бы панели
            // тут же переспрашивать всю программу — освобождение памяти
            // обернулось бы обратной волной. Данные вернутся сами: тики
            // обновления и следующее открытие диалога.
            Log.i(TAG, "память: программа сброшена по требованию системы")
        }
    }

    private fun saveSoon() {
        dirty = true
        // Хвостовая задержка: пока программа дочитывается пачкой, снимок не
        // перезаписывается на каждый канал — только после затишья.
        main.removeCallbacks(saveTask)
        saveScheduled = true
        main.postDelayed(saveTask, SAVE_DELAY_MS)
    }

    /**
     * Копии снимаются на главном потоке, запись идёт на диске. Пока идёт
     * запись, новые изменения снова помечают кэш грязным и сохранятся позже.
     */
    private fun scheduleSave() {
        // Стенд съёмки: демонстрационные список и сетка не ложатся в снимок на
        // диске, иначе следующий обычный запуск открылся бы по подставным данным.
        if (standMode) return
        val savedAtWall = System.currentTimeMillis()
        val savedAtUptime = SystemClock.uptimeMillis()
        val channelCopy = diskChannels
        val indexCopy = diskTunerIndexes
        val epgCopy = ArrayList<StoredEntry>(epg.size)
        for ((key, value) in epg) {
            val age = savedAtUptime - value.fetchedAt
            epgCopy.add(StoredEntry(key, savedAtWall - age, value.programs))
        }
        disk.execute { writeSnapshot(savedAtWall, channelCopy, indexCopy, epgCopy) }
    }

    private fun loadSnapshot() {
        disk.execute {
            val snapshot = readSnapshot() ?: return@execute
            main.post { applySnapshot(snapshot) }
        }
    }

    /** Снимок не затирает уже прочитанные свежие данные провайдера. */
    private fun applySnapshot(snapshot: Snapshot) {
        val nowWall = System.currentTimeMillis()
        val nowUptime = SystemClock.uptimeMillis()
        if (!channelsLoaded && snapshot.channels.isNotEmpty()) {
            channels = java.util.Collections.unmodifiableList(
                ArrayList(snapshot.channels)
            )
            tunerIndexes = java.util.Collections.unmodifiableList(
                ArrayList(snapshot.tunerIndexes)
            )
            channelsSignature = signature(channels, tunerIndexes)
            // Снимок с диска — заведомо рабочий список: он и остаётся
            // запасным для следующей записи, пока провайдер не ответит лучше.
            diskChannels = channels
            diskTunerIndexes = tunerIndexes
            channelsLoaded = true
            Log.i(
                TAG,
                "снимок: каналов ${channels.size}, тюнерных ${tunerIndexes.size}"
            )
            notifyChanged(CHANGE_CHANNELS, 0L)
        }
        var restored = 0
        val age = nowWall - snapshot.savedAtWall
        if (age in 0..SNAPSHOT_MAX_AGE_MS) {
            for (stored in snapshot.entries) {
                if (epg.containsKey(stored.channelId)) continue
                val entryAge = maxOf(0L, nowWall - stored.fetchedAtWall)
                val fetchedAt = maxOf(0L, nowUptime - entryAge)
                epg[stored.channelId] = EpgEntry(stored.programs, fetchedAt)
                restored++
            }
        }
        trimEpg()
        if (restored > 0) {
            Log.i(TAG, "снимок: программ $restored каналов поднято из кэша")
            notifyChanged(CHANGE_EPG, -1L)
        }
    }

    private fun writeSnapshot(
        savedAtWall: Long,
        channelList: List<TvApi.Channel>,
        indexList: List<Int>,
        entries: List<StoredEntry>
    ) {
        if (channelList.size > MAX_SNAPSHOT_ITEMS
            || entries.size > MAX_SNAPSHOT_ITEMS
        ) return
        val target = File(app.cacheDir, SNAPSHOT_FILE)
        val temp = File(app.cacheDir, "$SNAPSHOT_FILE.tmp")
        var out: DataOutputStream? = null
        try {
            out = DataOutputStream(
                BufferedOutputStream(FileOutputStream(temp))
            )
            out.writeInt(SNAPSHOT_MAGIC)
            out.writeInt(SNAPSHOT_VERSION)
            out.writeLong(savedAtWall)
            out.writeInt(channelList.size)
            for (ch in channelList) {
                out.writeLong(ch.id)
                writeString(out, ch.number)
                writeString(out, ch.name)
                writeString(out, ch.inputId)
                writeString(out, ch.serviceType)
                out.writeInt(ch.type)
                writeString(out, ch.videoFormat)
                writeString(out, ch.videoResolution)
                out.writeBoolean(ch.browsable)
                out.writeBoolean(ch.locked)
                out.writeBoolean(ch.scrambled)
                out.writeInt(ch.transportStreamId)
                writeString(out, ch.description)
            }
            out.writeInt(indexList.size)
            for (idx in indexList) out.writeInt(idx)
            out.writeInt(entries.size)
            for (entry in entries) {
                out.writeLong(entry.channelId)
                out.writeLong(entry.fetchedAtWall)
                out.writeInt(entry.programs.size)
                for (prog in entry.programs) {
                    out.writeLong(prog.id)
                    out.writeLong(prog.channelId)
                    writeString(out, prog.title)
                    writeString(out, prog.episode)
                    out.writeLong(prog.startMs)
                    out.writeLong(prog.endMs)
                    writeString(out, prog.description)
                    writeString(out, prog.rating)
                }
            }
            out.flush()
            out.close()
            out = null
            if (!temp.renameTo(target)) {
                target.delete()
                temp.renameTo(target)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "снимок не записан: $t")
            temp.delete()
        } finally {
            if (out != null) {
                try { out.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun readSnapshot(): Snapshot? {
        val file = File(app.cacheDir, SNAPSHOT_FILE)
        if (!file.isFile) return null
        var input: DataInputStream? = null
        try {
            input = DataInputStream(
                BufferedInputStream(FileInputStream(file))
            )
            if (input.readInt() != SNAPSHOT_MAGIC
                || input.readInt() != SNAPSHOT_VERSION
            ) {
                file.delete()
                return null
            }
            val savedAtWall = input.readLong()
            val channelCount = input.readInt()
            if (channelCount < 0 || channelCount > MAX_SNAPSHOT_ITEMS) {
                file.delete(); return null
            }
            val channelList = ArrayList<TvApi.Channel>(channelCount)
            for (i in 0 until channelCount) {
                channelList.add(
                    TvApi.Channel(
                        input.readLong(),
                        readString(input), readString(input),
                        readString(input), readString(input),
                        input.readInt(),
                        readString(input), readString(input),
                        input.readBoolean(), input.readBoolean(),
                        input.readBoolean(),
                        input.readInt(),
                        readString(input)
                    )
                )
            }
            val indexCount = input.readInt()
            if (indexCount < 0 || indexCount > MAX_SNAPSHOT_ITEMS) {
                file.delete(); return null
            }
            val indexes = ArrayList<Int>(indexCount)
            for (i in 0 until indexCount) {
                val idx = input.readInt()
                if (idx < 0 || idx >= channelCount) {
                    file.delete(); return null
                }
                indexes.add(idx)
            }
            val entryCount = input.readInt()
            if (entryCount < 0 || entryCount > MAX_SNAPSHOT_ITEMS) {
                file.delete(); return null
            }
            val entryList = ArrayList<StoredEntry>(entryCount)
            for (i in 0 until entryCount) {
                val channelId = input.readLong()
                val fetchedAtWall = input.readLong()
                val programCount = input.readInt()
                if (programCount < 0 || programCount > TvApi.MAX_PROGRAMS) {
                    file.delete(); return null
                }
                val programs = ArrayList<TvApi.Program>(programCount)
                for (p in 0 until programCount) {
                    programs.add(
                        TvApi.Program(
                            input.readLong(), input.readLong(),
                            readString(input), readString(input),
                            input.readLong(), input.readLong(),
                            readString(input), readString(input)
                        )
                    )
                }
                entryList.add(StoredEntry(channelId, fetchedAtWall, programs))
            }
            return Snapshot(savedAtWall, channelList, indexes, entryList)
        } catch (t: Throwable) {
            Log.w(TAG, "снимок не прочитан: $t")
            file.delete()
            return null
        } finally {
            if (input != null) {
                try { input.close() } catch (_: Throwable) {}
            }
        }
    }

    // MARK: - Приватные модели снимка

    private class StoredEntry(
        val channelId: Long,
        val fetchedAtWall: Long,
        val programs: List<TvApi.Program>
    )

    private class Snapshot(
        val savedAtWall: Long,
        val channels: List<TvApi.Channel>,
        val tunerIndexes: List<Int>,
        val entries: List<StoredEntry>
    )

    // MARK: - Утилиты

    private fun onMain(): Boolean =
        Looper.myLooper() == Looper.getMainLooper()
}
