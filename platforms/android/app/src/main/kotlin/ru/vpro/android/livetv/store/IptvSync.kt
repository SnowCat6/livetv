// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Синхронизация дополнения из открытого каталога IPTV.
 *
 * Порядок работы:
 * 1. по настройке (по умолчанию выключена) и только пока экран на виду;
 * 2. тянет каталог каналов и перечень «название → id» программы передач;
 * 3. сопоставляет каталог тюнерным каналам ([IptvMerge.match]);
 * 4. тянет программу только для сопоставленных каналов, по одному запросу
 *    на канал и сутки, в два потока;
 * 5. складывает результат в память ([LiveCache]) и в снимок на диске.
 *
 * Сетевых запросов нет, пока настройку не включили, и нет после ухода экрана
 * в фон: у телевизионной сборки нет фоновых служб. Любой отказ источника —
 * не ошибка экрана: остаётся прежний снимок, а причина записывается в состояние
 * и повторяется по сроку годности.
 *
 * Автор: SnowCat.
 */
internal class IptvSync private constructor(context: Context) {

    // MARK: - Слушатель

    /** Слушатель состояния дополнения; вызывается на главном потоке. */
    internal interface Listener {
        fun onIptvChanged()
    }

    // MARK: - Состояние

    private val app: Context = context.applicationContext
    private val main: Handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val fetchers = Executors.newFixedThreadPool(2)
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<Listener>()

    private val busy = AtomicBoolean(false)

    @Volatile
    private var running = false

    @Volatile
    private var enabled = false

    @Volatile
    private var primed = false

    @Volatile
    private var status: IptvStatus = IptvStatus.OFF

    /** Каталог сведений из APK: читается один раз. */
    @Volatile
    private var bundled: List<IptvChannel>? = null

    /** Каталог сведений: id канала каталога → сведения. */
    @Volatile
    private var catalog: Map<String, IptvChannel> = emptyMap()

    /** Сопоставление тюнерных каналов каталогу. */
    @Volatile
    private var pairs: Map<Long, IptvChannel> = emptyMap()

    /** Программа каталога по id тюнерного канала. */
    @Volatile
    private var programs: Map<Long, List<TvApi.Program>> = emptyMap()

    private var syncDueAt = 0L
    private var tickScheduled = false

    // MARK: - Публичный интерфейс

    /**
     * Включает или выключает дополнение и запоминает настройку.
     *
     * Само по себе включение ничего не скачивает: синхронизацию запускает
     * [start], когда экран на виду. Выключение сразу гасит данные в памяти —
     * снимок на диске остаётся, но в интерфейс не попадает.
     */
    fun setEnabled(value: Boolean) {
        enabled = value
        val store = SettingsStore.get(app)
        store?.setIptvSupplementEnabled(value)
        if (!value) {
            catalog = emptyMap()
            pairs = emptyMap()
            programs = emptyMap()
            syncDueAt = 0L
            publish(IptvStatus(false, false, 0L, 0, 0, IptvSource.SOURCE, ""))
            LiveCache.get(app).publishIptv(null, emptyMap())
            return
        }
        prime()
        publish(currentStatus(syncing = false))
        Log.i(TAG, "дополнение включено: экран " + (if (running) "на виду" else "в фоне"))
        if (running) {
            // Включили настройку при живом экране: сверка нужна сразу, а не по
            // часовому такту. Небольшая задержка даёт кадрам эфира пройти.
            main.removeCallbacks(retryTask)
            main.postDelayed(retryTask, ENABLE_DELAY_MS)
        }
    }

    /** Экран на виду: подписка на повторы и, если срок пришёл, синхронизация. */
    fun start() {
        running = true
        enabled = SettingsStore.get(app)?.iptvSupplementEnabled() ?: false
        if (!enabled) {
            publish(IptvStatus(false, false, 0L, 0, 0, IptvSource.SOURCE, ""))
            return
        }
        prime()
        // Данные снимка нужны экрану сразу: до первого запроса показываем то,
        // что осталось с прошлого запуска, а свежее доедет фоном.
        LiveCache.get(app).publishIptv(pairs, programs)
        publish(currentStatus(syncing = false))
        requestSyncIfDue()
        scheduleTick()
    }

    /** Экран ушёл в фон: новые запросы не начинаются, начатые доходят. */
    fun stop() {
        running = false
        main.removeCallbacks(tick)
        main.removeCallbacks(retryTask)
        tickScheduled = false
    }

    /** Состояние для настроек, диагностики и подписей источника. */
    fun status(): IptvStatus = status

    /** Сведения каталога для тюнерного канала; null — не сопоставлен. */
    fun facts(channelId: Long): IptvFacts? {
        val channel = pairs[channelId] ?: return null
        if (!enabled) return null
        return IptvFacts(channel, IptvSource.SOURCE)
    }

    /** Есть ли что дополнять прямо сейчас. */
    fun hasSupplement(): Boolean = enabled && pairs.isNotEmpty()

    /** Программа каталога для тюнерного канала (без слияния с эфирной). */
    fun programsFor(channelId: Long): List<TvApi.Program> = programs[channelId] ?: emptyList()

    /** Сколько каналов сопоставлено. */
    fun matchedCount(): Int = pairs.size

    fun addListener(listener: Listener?) {
        if (listener != null && !listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener?) {
        if (listener != null) listeners.remove(listener)
    }

    /** Принудительная синхронизация: только включённая настройка и живой экран. */
    fun refreshNow() {
        if (!enabled || !running) return
        syncNow(forced = true)
    }

    /**
     * Список каналов тюнера только что прочитан: если включённая настройка
     * ждала именно его, проход запускается сразу, а не через минуту. Зовётся
     * из общего кэша при изменении каналов.
     */
    fun onTunerChannelsReady() {
        if (!enabled || !running) return
        if (pairs.isNotEmpty() || busy.get()) return
        if (syncDueAt <= 0L) return
        if (System.currentTimeMillis() < syncDueAt && status.error.isEmpty()) return
        syncNow(forced = false)
    }

    // MARK: - Сроки и повторы

    /** Срок пришёл: снимок старше TTL или его нет вовсе. */
    private fun isDue(nowWall: Long): Boolean {
        if (syncDueAt <= 0L) return true
        return nowWall >= syncDueAt
    }

    private fun requestSyncIfDue() {
        val nowWall = System.currentTimeMillis()
        if (isDue(nowWall)) {
            syncNow(forced = false)
            return
        }
        scheduleTick()
    }

    /**
     * Повтор раз в час. Отдельного будильника нет: у телевизора после ухода
     * экрана в фон синхронизации не бывает, поэтому ждать точного срока
     * незачем — проснулись, увидели срок, синхронизировались.
     */
    private fun scheduleTick() {
        if (tickScheduled) return
        tickScheduled = true
        main.removeCallbacks(tick)
        main.postDelayed(tick, TICK_MS)
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            tickScheduled = false
            if (!running || !enabled) return
            if (isDue(System.currentTimeMillis())) {
                syncNow(forced = false)
            } else {
                scheduleTick()
            }
        }
    }

    // MARK: - Синхронизация

    /**
     * Запускает проход в фоне. Повторный вызов во время прохода ничего не
     * делает: два прохода одновременно затёрли бы друг друга.
     */
    private fun syncNow(forced: Boolean) {
        if (!enabled || !running) return
        if (!busy.compareAndSet(false, true)) return
        publish(currentStatus(syncing = true))
        worker.execute {
            try {
                runSync()
            } catch (t: Throwable) {
                Log.w(TAG, "синхронизация не удалась: " + t)
                main.post { finishFailure(describe(t)) }
            } finally {
                busy.set(false)
            }
        }
    }

    /** Один проход: каталог, перечень, сопоставление, программа. */
    private fun runSync() {
        val tuner = tunerChannels()
        if (tuner.isEmpty()) {
            // Каналы ещё не прочитаны: ждать провайдера, а не откладывать
            // синхронизацию на час. Тик повторит через минуту.
            main.post { retryLater("каналы тюнера ещё не прочитаны") }
            return
        }
        prime()
        // Сведения о каналах вложены в сборку: сеть для них не нужна. Сетевыми
        // здесь остаются перечень каналов программы и сама программа.
        val bundled = bundledCatalog()
        if (bundled.isEmpty()) {
            main.post { finishFailure("каталог каналов пуст") }
            return
        }
        val catalogIndex = LinkedHashMap<String, IptvChannel>(bundled.size * 2)
        for (channel in bundled) {
            val key = IptvMerge.matchKey(channel.name)
            if (key.isNotEmpty() && !catalogIndex.containsKey(key)) catalogIndex[key] = channel
        }
        // Перечень «название → id» программы тяжёлый (несколько мегабайт),
        // поэтому живёт в памяти, а в сеть уходит раз в месяц.
        val index = loadGuideIndex()
        if (index.isEmpty()) {
            applyResult(catalogIndex, emptyMap(), emptyMap(), "программа каналов недоступна")
            return
        }
        // Программу сопоставляем по самому перечню: у него русские названия, и
        // радиоканалы тоже находятся — в отличие от каталога сведений, где
        // радиоканалов нет вовсе.
        val guideEntries = ArrayList<IptvChannel>(index.size)
        for ((key, id) in index) {
            guideEntries.add(IptvChannel(id.toString(), key, emptyList(), "", "", "", "", false))
        }
        val guideMatched = IptvMerge.match(tuner, guideEntries, radioParity = false)
        val matched = IptvMerge.match(tuner, bundled)
        if (guideMatched.isEmpty()) {
            applyResult(catalogIndex, matched, emptyMap(), "каналы не сопоставлены")
            return
        }
        val day = IptvSource.dayKey(System.currentTimeMillis())
        val loadedPrograms = HashMap<Long, List<TvApi.Program>>(guideMatched.size * 2)
        // Два потока: у телевизора слабый процессор, но сеть ждёт ввода-вывода,
        // а источник спокойно держит 4–6 одновременных запросов.
        val tasks = ArrayList<java.util.concurrent.Future<*>>(guideMatched.size)
        for ((channelId, guideChannel) in guideMatched) {
            if (!running || !enabled) break
            val guideId = guideChannel.id.toIntOrNull() ?: continue
            tasks.add(
                fetchers.submit(java.util.concurrent.Callable {
                    val url = String.format(IptvSource.GUIDE_DAY_URL, guideId.toString(), day)
                    val body = IptvSource.fetch(url, IptvSource.MAX_DAY_BYTES) ?: return@Callable
                    val parsed = IptvSource.parsePrograms(body, channelId)
                    if (parsed.isEmpty()) return@Callable
                    synchronized(loadedPrograms) {
                        loadedPrograms[channelId] = parsed
                    }
                })
            )
        }
        for (task in tasks) {
            try {
                task.get()
            } catch (_: Throwable) {
            }
        }
        applyResult(catalogIndex, matched, loadedPrograms, "")
    }

    /**
     * Публикует результат прохода: память, снимок, слушатели.
     *
     * Отказ прохода не стирает показанное: пустой результат заменяет прежние
     * данные только там, где свежие действительно пришли ([IptvRetention]).
     * Иначе пропавшая на минуту сеть выносила бы из открытого диалога
     * программы передач и сведения о канале на весь час до повтора, хотя
     * снимок на диске цел.
     */
    private fun applyResult(
        catalogIndex: Map<String, IptvChannel>,
        matched: Map<Long, IptvChannel>,
        loadedPrograms: Map<Long, List<TvApi.Program>>,
        error: String
    ) {
        val nowWall = System.currentTimeMillis()
        main.post {
            val outcome = IptvRetention.resolve(pairs, programs, matched, loadedPrograms, error)
            // Причина для подписи: отказ прохода как есть, а «сопоставилось, но
            // передач не пришло» — это тоже отказ источника, только молчаливый.
            val reason = when {
                error.isNotEmpty() -> error
                !outcome.freshPrograms && outcome.programs.isNotEmpty() -> PROGRAM_MISSING
                else -> ""
            }
            val programCount = outcome.programs.values.sumOf { it.size }
            catalog = catalogIndex
            pairs = outcome.pairs
            programs = outcome.programs
            syncDueAt = if (reason.isEmpty()) nowWall + TTL_MS else nowWall + FAILURE_TTL_MS
            // Снимок переписывается только при свежих передачах: иначе новый
            // штамп времени выдал бы прежние данные за только что полученные.
            if (outcome.freshPrograms) {
                saveSnapshot(nowWall)
            }
            LiveCache.get(app).publishIptv(pairs, programs)
            publish(
                IptvStatus(
                    enabled = true,
                    syncing = false,
                    // Время данных, а не время прохода: прежние передачи не
                    // помолодели от того, что источник не ответил.
                    lastSyncAt = if (outcome.freshPrograms) nowWall else status.lastSyncAt,
                    matched = pairs.size,
                    programs = programCount,
                    source = IptvSource.SOURCE,
                    error = reason
                )
            )
            Log.i(
                TAG,
                "дополнение: сопоставлено " + pairs.size + "/" + tunerChannels().size
                        + ", передач " + programCount
                        + (if (outcome.keptPrevious) ", прежние данные сохранены" else "")
                        + (if (reason.isEmpty()) "" else ", отказ: " + reason)
            )
        }
    }

    /**
     * Каналы тюнера. Список провайдера содержит и чужие строки (ссылки на
     * другие приложения): у них нет ни сигнала, ни программы, и запросы на них
     * были бы потрачены зря. Тюнерные каналы отбираются индексом, а если
     * индекс ещё не посчитан — по идентификатору входа.
     */
    private fun tunerChannels(): List<TvApi.Channel> {
        val cache = LiveCache.get(app)
        val all = cache.channels()
        if (all.isEmpty()) return emptyList()
        val out = ArrayList<TvApi.Channel>(all.size)
        val indexes = cache.tunerIndexes()
        if (indexes.isNotEmpty()) {
            for (index in indexes) {
                if (index >= 0 && index < all.size) out.add(all[index])
            }
            return out
        }
        val inputs = cache.tunerInputIds()
        if (inputs.isNotEmpty()) {
            for (channel in all) {
                if (inputs.contains(channel.inputId)) out.add(channel)
            }
            return out
        }
        return out
    }

    /**
     * Не сейчас: каналы ещё не прочитаны, а ждать целый час незачем — тик
     * вернётся через минуту.
     */
    private fun retryLater(reason: String) {
        syncDueAt = System.currentTimeMillis() + RETRY_MS
        // Это не отказ: синхронизация просто ждёт список каналов от провайдера.
        // Показывать причину как ошибку значило бы пугать зрителя тем, что
        // через минуту пройдёт само, поэтому строка остаётся «синхронизация…».
        publish(currentStatus(syncing = true, error = ""))
        // Часовой такт вернулся бы слишком поздно: пока ждём каналы, повтор
        // ставится отдельной короткой задачей.
        if (running && enabled) {
            main.removeCallbacks(retryTask)
            main.postDelayed(retryTask, RETRY_MS)
        }
        Log.i(TAG, "дополнение отложено: " + reason)
    }

    /** Короткий повтор и запуск сразу после включения настройки. */
    private val retryTask: Runnable = object : Runnable {
        override fun run() {
            if (!running || !enabled) {
                Log.i(
                    TAG,
                    "повтор пропущен: экран " + (if (running) "на виду" else "в фоне")
                            + ", настройка " + (if (enabled) "включена" else "выключена")
                )
                return
            }
            syncNow(forced = false)
        }
    }

    /** Отказ прохода: прежние данные остаются, повтор — по короткому сроку. */
    private fun finishFailure(reason: String) {
        syncDueAt = System.currentTimeMillis() + FAILURE_TTL_MS
        publish(currentStatus(syncing = false, error = reason))
        Log.w(TAG, "дополнение не обновлено: " + reason)
    }

    private fun currentStatus(syncing: Boolean, error: String = status.error): IptvStatus {
        if (!enabled) return IptvStatus.OFF
        return IptvStatus(
            enabled = true,
            syncing = syncing,
            lastSyncAt = status.lastSyncAt,
            matched = pairs.size,
            programs = programs.values.sumOf { it.size },
            source = IptvSource.SOURCE,
            error = error
        )
    }


    // MARK: - Публикация

    private fun publish(next: IptvStatus) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { publish(next) }
            return
        }
        status = next
        for (listener in listeners) {
            try {
                listener.onIptvChanged()
            } catch (t: Throwable) {
                Log.w(TAG, "слушатель дополнения упал: " + t)
            }
        }
    }

    // MARK: - Снимок на диске

    /**
     * Снимок: каталог (только нужные поля), пары и программа. Лежит в
     * cacheDir, пишется одним файлом после прохода. Без него каждый запуск
     * начинался бы с пустого экрана и ждал сеть, хотя вчерашние передачи ещё
     * годятся для промежутков.
     */
    private fun saveSnapshot(savedAtWall: Long) {
        if (storageMode) return
        val catalogCopy = catalog
        val pairsCopy = pairs
        val programCopy = programs
        worker.execute {
            val temp = File(app.cacheDir, SNAPSHOT_FILE + ".tmp")
            val target = File(app.cacheDir, SNAPSHOT_FILE)
            var out: DataOutputStream? = null
            try {
                out = DataOutputStream(FileOutputStream(temp))
                out.writeInt(SNAPSHOT_MAGIC)
                out.writeInt(SNAPSHOT_VERSION)
                out.writeLong(savedAtWall)
                out.writeInt(catalogCopy.size)
                for (channel in catalogCopy.values) {
                    writeString(out, channel.id)
                    writeString(out, channel.name)
                    writeString(out, channel.group)
                    writeString(out, channel.logo)
                    writeString(out, channel.website)
                    writeString(out, channel.language)
                    out.writeBoolean(channel.radio)
                }
                out.writeInt(pairsCopy.size)
                for ((channelId, channel) in pairsCopy) {
                    out.writeLong(channelId)
                    writeString(out, channel.id)
                }
                out.writeInt(programCopy.size)
                for ((channelId, list) in programCopy) {
                    out.writeLong(channelId)
                    out.writeInt(list.size)
                    for (program in list) {
                        writeString(out, program.title)
                        out.writeLong(program.startMs)
                        out.writeLong(program.endMs)
                        writeString(out, program.description)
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
                Log.w(TAG, "снимок дополнения не записан: " + t)
                temp.delete()
            } finally {
                if (out != null) {
                    try {
                        out.close()
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    /** Поднимает снимок в память; устаревший не читается вовсе. */
    private fun readSnapshot(): Boolean {
        val file = File(app.cacheDir, SNAPSHOT_FILE)
        if (!file.isFile) return false
        var input: DataInputStream? = null
        try {
            input = DataInputStream(FileInputStream(file))
            if (input.readInt() != SNAPSHOT_MAGIC || input.readInt() != SNAPSHOT_VERSION) {
                file.delete()
                return false
            }
            val savedAtWall = input.readLong()
            val catalogSize = input.readInt()
            if (catalogSize < 0 || catalogSize > MAX_CATALOG_ITEMS) {
                file.delete()
                return false
            }
            val loadedCatalog = LinkedHashMap<String, IptvChannel>(catalogSize * 2)
            for (i in 0 until catalogSize) {
                val id = readString(input)
                loadedCatalog[id] = IptvChannel(
                    id,
                    readString(input),
                    emptyList(),
                    readString(input),
                    readString(input),
                    readString(input),
                    readString(input),
                    input.readBoolean()
                )
            }
            val pairCount = input.readInt()
            if (pairCount < 0 || pairCount > MAX_CATALOG_ITEMS) {
                file.delete()
                return false
            }
            val loadedPairs = LinkedHashMap<Long, IptvChannel>(pairCount * 2)
            for (i in 0 until pairCount) {
                val channelId = input.readLong()
                val channel = loadedCatalog[readString(input)] ?: continue
                loadedPairs[channelId] = channel
            }
            val programCount = input.readInt()
            if (programCount < 0 || programCount > MAX_CATALOG_ITEMS) {
                file.delete()
                return false
            }
            val loadedPrograms = HashMap<Long, List<TvApi.Program>>(programCount * 2)
            for (i in 0 until programCount) {
                val channelId = input.readLong()
                val count = input.readInt()
                if (count < 0 || count > TvApi.MAX_PROGRAMS) {
                    file.delete()
                    return false
                }
                val list = ArrayList<TvApi.Program>(count)
                for (p in 0 until count) {
                    // Снимок мог быть записан сборкой до правила нормализации,
                    // поэтому поле «нет данных» читается пустым и здесь.
                    val title = JsonText.value(readString(input))
                    val start = input.readLong()
                    val end = input.readLong()
                    val description = JsonText.value(readString(input))
                    list.add(
                        TvApi.Program(
                            IptvMerge.iptvProgramId(start), channelId, title, "",
                            start, end, description, ""
                        )
                    )
                }
                loadedPrograms[channelId] = list
            }
            // Устаревший снимок не показываем: передачи каталога нужны
            // свежими, иначе они займут промежутки прошедшего дня.
            if (System.currentTimeMillis() - savedAtWall > SNAPSHOT_MAX_AGE_MS) {
                file.delete()
                return false
            }
            if (loadedPairs.isEmpty()) return false
            catalog = loadedCatalog
            pairs = loadedPairs
            programs = loadedPrograms
            status = IptvStatus(
                true, false, savedAtWall, loadedPairs.size,
                loadedPrograms.values.sumOf { it.size }, IptvSource.SOURCE, ""
            )
            return true
        } catch (t: Throwable) {
            Log.w(TAG, "снимок дополнения не прочитан: " + t)
            file.delete()
            return false
        } finally {
            if (input != null) {
                try {
                    input.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun writeString(out: DataOutputStream, value: String?) {
        val text = value ?: ""
        val bytes = text.toByteArray(Charsets.UTF_8)
        val limit = minOf(bytes.size, MAX_STRING_BYTES)
        out.writeInt(limit)
        out.write(bytes, 0, limit)
    }

    private fun readString(input: DataInputStream): String {
        val length = input.readInt()
        if (length < 0 || length > MAX_STRING_BYTES) {
            throw IllegalArgumentException("строка снимка: " + length)
        }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    /**
     * Каталог сведений из APK. Читается один раз за процесс: файл вложен в
     * сборку и на диске не меняется.
     */
    private fun bundledCatalog(): List<IptvChannel> {
        val cached = bundled
        if (cached != null) return cached
        val loaded = IptvSource.readBundledCatalog(app)
        bundled = loaded
        return loaded
    }

    /**
     * Перечень «название → id» программы.
     *
     * Порядок: память, затем файл в cacheDir, затем сеть. Файл нужен потому,
     * что страница перечня весит больше четырёх мегабайт: без него каждый
     * запуск после выключения телевизора заново тянул бы её целиком. Срок
     * годности — месяц: идентификаторы источника стабильны, но не объявлены
     * вечными, поэтому перечень периодически обновляется.
     */
    private fun loadGuideIndex(): Map<String, Int> {
        val cached = guideIndex
        if (cached.isNotEmpty() && System.currentTimeMillis() - guideIndexAt < INDEX_TTL_MS) {
            return cached
        }
        val stored = readGuideIndexFile()
        if (stored.isNotEmpty()) {
            guideIndex = stored
            guideIndexAt = System.currentTimeMillis()
            return stored
        }
        val body = IptvSource.fetch(IptvSource.GUIDE_INDEX_URL, IptvSource.MAX_INDEX_BYTES)
            ?: return cached
        val parsed = IptvSource.parseGuideIndex(body)
        if (parsed.isEmpty()) return cached
        guideIndex = parsed
        guideIndexAt = System.currentTimeMillis()
        writeGuideIndexFile(parsed)
        return parsed
    }

    /** Читает перечень из файла; устаревший или битый удаляет. */
    private fun readGuideIndexFile(): Map<String, Int> {
        val file = File(app.cacheDir, INDEX_FILE)
        if (!file.isFile) return emptyMap()
        var input: DataInputStream? = null
        try {
            input = DataInputStream(java.io.BufferedInputStream(FileInputStream(file)))
            if (input.readInt() != INDEX_MAGIC || input.readInt() != INDEX_VERSION) {
                file.delete()
                return emptyMap()
            }
            val savedAtWall = input.readLong()
            if (System.currentTimeMillis() - savedAtWall > INDEX_TTL_MS) {
                file.delete()
                return emptyMap()
            }
            val count = input.readInt()
            if (count <= 0 || count > MAX_INDEX_ITEMS) {
                file.delete()
                return emptyMap()
            }
            val out = HashMap<String, Int>(count * 2)
            for (i in 0 until count) {
                val key = readString(input)
                val id = input.readInt()
                if (key.isNotEmpty() && id > 0) out[key] = id
            }
            return out
        } catch (t: Throwable) {
            Log.w(TAG, "перечень программы не прочитан: " + t)
            file.delete()
            return emptyMap()
        } finally {
            if (input != null) {
                try {
                    input.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /** Пишет перечень в файл атомарно: половина перечня хуже его отсутствия. */
    private fun writeGuideIndexFile(index: Map<String, Int>) {
        if (storageMode) return
        val temp = File(app.cacheDir, INDEX_FILE + ".tmp")
        val target = File(app.cacheDir, INDEX_FILE)
        try {
            val out = DataOutputStream(java.io.BufferedOutputStream(FileOutputStream(temp)))
            out.writeInt(INDEX_MAGIC)
            out.writeInt(INDEX_VERSION)
            out.writeLong(System.currentTimeMillis())
            out.writeInt(index.size)
            for ((key, id) in index) {
                writeString(out, key)
                out.writeInt(id)
            }
            out.flush()
            out.close()
            if (!temp.renameTo(target)) {
                target.delete()
                temp.renameTo(target)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "перечень программы не записан: " + t)
            temp.delete()
        }
    }

    // MARK: - Служебное

    /** Первое обращение: настройка из хранилища и снимок с диска. */
    @Synchronized
    private fun prime() {
        if (primed) return
        primed = true
        enabled = SettingsStore.get(app)?.iptvSupplementEnabled() ?: false
        if (!enabled) return
        val restored = readSnapshot()
        if (restored) {
            syncDueAt = status.lastSyncAt + TTL_MS
            LiveCache.get(app).publishIptv(pairs, programs)
            Log.i(TAG, "дополнение поднято из снимка: каналов " + pairs.size)
        }
    }

    private fun describe(t: Throwable): String {
        val name = t.javaClass.simpleName
        return if (name.isEmpty()) "сбой синхронизации" else name
    }

    // MARK: - Сопутствующие объекты

    companion object {
        /** Срок годности данных дополнения: сетка эфира меняется раз в сутки. */
        const val TTL_MS: Long = 12L * 60L * 60L * 1000L
        /** После отказа повтор раньше: источник мог просто не ответить. */
        private const val FAILURE_TTL_MS: Long = 60L * 60L * 1000L
        /** Каналы ещё не прочитаны: перепроверить через минуту. */
        private const val RETRY_MS: Long = 60L * 1000L
        /** Задержка первой сверки после включения настройки на живом экране. */
        private const val ENABLE_DELAY_MS: Long = 1200L
        /**
         * Проход сопоставил каналы, но передач не принёс: источник промолчал.
         * Это не успех, хотя исключения не было, — иначе настройка бодро
         * сообщала бы «0 передач», оставляя зрителя без объяснения.
         */
        internal const val PROGRAM_MISSING = "нет ответа источника"
        /** Перечень каналов программы меняется редко. */
        private const val INDEX_TTL_MS: Long = 7L * 24L * 60L * 60L * 1000L
        private const val TICK_MS: Long = 60L * 60L * 1000L
        private const val SNAPSHOT_FILE = "livetv-iptv-v1.bin"
        private const val INDEX_FILE = "livetv-iptv-index-v1.bin"
        private const val INDEX_MAGIC = 0x4C545049 + 1
        private const val INDEX_VERSION = 1
        /** Потолок пар «название → id»: у источника их несколько тысяч. */
        private const val MAX_INDEX_ITEMS = 20000
        private const val SNAPSHOT_MAGIC = 0x4C545049
        private const val SNAPSHOT_VERSION = 1
        private const val SNAPSHOT_MAX_AGE_MS: Long = 36L * 60L * 60L * 1000L
        private const val MAX_CATALOG_ITEMS = 4096
        private const val MAX_STRING_BYTES = 4096
        private const val TAG = "IptvSync"

        @Volatile
        private var guideIndex: Map<String, Int> = emptyMap()

        @Volatile
        private var guideIndexAt = 0L

        /**
         * Стенд съёмки: подставные данные не должны пережить запуск стенда,
         * поэтому запись снимка отключается — как у кэша эфира.
         */
        @Volatile
        internal var storageMode = false

        @Volatile
        private var instance: IptvSync? = null

        @JvmStatic
        fun get(context: Context): IptvSync {
            synchronized(IptvSync::class.java) {
                return instance ?: IptvSync(context.applicationContext).also { instance = it }
            }
        }
    }
}
