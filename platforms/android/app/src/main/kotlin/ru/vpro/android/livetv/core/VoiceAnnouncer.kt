// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Озвучивание названия передачи голосом через встроенный в Android движок TTS.
 *
 * Приложение не поставляет свои голосовые данные и не выбирает движок само:
 * оно обращается к тому `TextToSpeech`, который предоставляет система. Движок
 * связывается с сервисом, поэтому создаётся лениво — только когда переключатель
 * «Объявлять голосом» включён, и отпускается, когда живых экранов не осталось.
 * С выключенным переключателем нет ни обращения к сервису, ни фонового расхода.
 *
 * Движок в процессе один: класс держит единственный экземпляр `TextToSpeech` и
 * одну очередь фраз. Все, кто хочет сказать — телевизор, телефон, отладочная
 * проба — приходят через [announce] или [announceTest] и говорят через тот же
 * движок, а не поднимают свой. Очередь строится на правилах самого движка:
 * первая фраза идёт `QUEUE_FLUSH`, следующие — `QUEUE_ADD`, поэтому порядок
 * сохраняется и наложение двух голосов невозможно.
 *
 * Дубли очередь не копит: фраза, которая уже звучит или уже ждёт своей очереди,
 * второй раз не ставится. Это снимает и повтор одного и того же текста при
 * многократных нажатиях кнопки проверки, и событие, которое система приносит
 * дважды.
 *
 * Автор: SnowCat.
 */
internal class VoiceAnnouncer private constructor(context: Context) {

    // MARK: - Вложенные типы

    /** Состояние движка: нужно для честной подписи в настройках. */
    internal enum class State {
        /** Движок ещё не запрашивали. */
        UNKNOWN,

        /** Идёт связывание с сервисом. */
        BINDING,

        /** Движок готов говорить. */
        READY,

        /** Системного TTS нет, или он отказался инициализироваться. */
        MISSING
    }

    /**
     * Одна фраза в очереди. `id` присваивается в момент передачи движку: по нему
     * слушатель понимает, что именно окончилось. Пока движок не готов, `id` пуст,
     * и фраза ждёт своей очереди в [queue].
     */
    private class Job(
        @JvmField val text: String,
        @JvmField val test: Boolean,
        @JvmField val at: Long
    ) {
        @JvmField var id: String? = null
    }

    // MARK: - Свойства

    private val app: Context = context.applicationContext

    private var engine: TextToSpeech? = null
    private var state = State.UNKNOWN

    /** Язык, с которым движок уже согласован; при смене пересогласуем. */
    private var appliedLocale: Locale? = null

    /** Фразы, отданные движку и ещё не договорившие, — в том же порядке, что в движке. */
    private val queue = ArrayList<Job>()

    /** Фраза, о начале которой движок уже сообщил. */
    private var speaking: Job? = null

    /**
     * Поколение связывания: растёт на каждом новом движке и на отпускании.
     * Ответ инициализации приходит асинхронно, и запоздавший ответ от уже
     * отпущенного движка не должен ни переводить живой экземпляр в отказ, ни
     * ставить ему слушатель.
     */
    private var generation = 0

    /** Последняя автоматическая фраза: нужна, чтобы не говорить одно и то же дважды. */
    private var lastText = ""
    private var lastSpokenAt = 0L

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            synchronized(this@VoiceAnnouncer) {
                val job = queue.firstOrNull { it.id == utteranceId }
                if (job != null) {
                    speaking = job
                }
            }
            Log.i(TAG, "VOICE: звучит $utteranceId")
        }

        override fun onDone(utteranceId: String?) {
            Log.i(TAG, "VOICE: договорено $utteranceId")
            finish(utteranceId)
        }

        @Deprecated("устаревшая сигнатура обязательна для компиляции")
        override fun onError(utteranceId: String?) {
            Log.w(TAG, "VOICE: ошибка озвучки $utteranceId")
            finish(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            Log.w(TAG, "VOICE: ошибка озвучки $utteranceId код=$errorCode")
            finish(utteranceId)
        }
    }

    // MARK: - Публичные методы

    /**
     * Произносит фразу вслух, поставив её в конец очереди. Молча пропускает,
     * если системного TTS нет, если такая фраза уже звучит или уже ждёт очереди,
     * и не повторяет одно и то же, если событие прилетело дважды.
     */
    fun announce(text: String?) {
        val phrase = clean(text)
        if (phrase.isEmpty()) {
            return
        }
        val now = System.currentTimeMillis()
        if (phrase == lastText && now - lastSpokenAt < DUPLICATE_WINDOW_MS) {
            Log.i(TAG, "VOICE: пропуск повтора события: $phrase")
            return
        }
        lastText = phrase
        lastSpokenAt = now
        synchronized(this) {
            if (queue.any { it.text == phrase }) {
                Log.i(TAG, "VOICE: фраза уже в очереди: $phrase")
                return
            }
            push(Job(phrase, false, now), speaking == null && queue.isEmpty())
        }
    }

    /**
     * Проба голосом по нажатию человека: фраза вытесняет прежнюю пробу и
     * зазвучивает сейчас, а не в конце очереди. Так многократные нажатия кнопки
     * «Проверка озвучивания» не складывают одно и то же сообщение дублями:
     * пока та же проба звучит или ждёт своей очереди, новое нажатие молчит.
     * Автоматические объявления, ещё не начатые вслух, при этом не теряются —
     * они говорят сразу после пробы.
     */
    fun announceTest(text: String?) {
        val phrase = clean(text)
        if (phrase.isEmpty()) {
            return
        }
        val now = System.currentTimeMillis()
        synchronized(this) {
            val current = speaking
            if (current != null && current.test && current.text == phrase) {
                Log.i(TAG, "VOICE: проба уже звучит — не перезапускаем")
                return
            }
            if (queue.any { it.test && it.text == phrase }) {
                Log.i(TAG, "VOICE: проба уже ждёт очереди — не дублируем")
                return
            }
            if (!hasEngine(app)) {
                Log.w(TAG, "VOICE: системного TTS нет — проба молчит")
                state = State.MISSING
                queue.clear()
                speaking = null
                return
            }
            val hadTest = queue.any { it.test } || (current != null && current.test)
            // Движок гасит свою очередь целиком, поэтому несказанные
            // объявления снимаем копиями. Прежняя проба не переезжает: её
            // вытеснили. Звучащее объявление не повторяем — оно уже началось.
            val keep = queue.filter { !it.test && it !== current }
                .map { Job(it.text, false, it.at) }
            stopEngine()
            queue.clear()
            // Гасили движок — значит ничего не звучит, и держать прежнюю
            // фразу «звучащей» нельзя: иначе повторное нажатие молчит вхолостую.
            speaking = null
            if (hadTest) {
                Log.i(TAG, "VOICE: новая проба вытесняет прежнюю")
            }
            // Проба идёт первой: очередь движка тоже начинается с неё, поэтому
            // в неготовом движке она стоит в голове списка, а объявления — за
            // ней. Иначе «проверка сейчас» звучала бы после накопившегося.
            val probe = Job(phrase, true, now)
            queue.add(probe)
            queue.addAll(keep)
            val ready = engine
            if (state == State.READY && ready != null) {
                applyLocale(ready, probe.text)
                speak(ready, probe, TextToSpeech.QUEUE_FLUSH)
                flushWaiting()
            } else if (state != State.BINDING) {
                bind()
            }
        }
    }

    /**
     * Прогрев: связывается с движком заранее, чтобы к моменту начала передачи
     * он уже был готов. На реальных телевизорах процесс движка стартует
     * холодно заметно дольше секунды, и без прогрева первая фраза приходила бы
     * с опозданием.
     */
    fun warmUp() {
        if (state != State.UNKNOWN || !hasEngine(app)) {
            return
        }
        Log.i(TAG, "VOICE: прогрев движка")
        bind()
    }

    /** Гасит очередь и текущую фразу: уход в фон или выключенный переключатель. */
    fun stop() {
        synchronized(this) {
            queue.clear()
            speaking = null
        }
        stopEngine()
    }

    /**
     * Сбрасывает отказ движка: если системный TTS появился или человек выбрал
     * другой движок в настройках, связывание можно пробовать заново.
     */
    fun retryAfterChange() {
        synchronized(this) {
            if (state != State.MISSING) {
                return
            }
            shutdownLocked()
            Log.i(TAG, "VOICE: движок снова виден в системе — забываем отказ")
        }
    }

    /** Состояние движка для настроек: `MISSING` значит «говорить нечем». */
    fun currentState(): State = state

    /** Отпускает сервис; экземпляр после этого не используется. */
    fun shutdown() {
        synchronized(this) {
            shutdownLocked()
        }
    }

    // MARK: - Приватные методы

    /**
     * Ставит фразу в очередь движка: когда движок пуст — первой с вытеснением
     * того, что звучит, иначе следом. До готовности движка фразы ждут без id.
     */
    private fun push(job: Job, first: Boolean) {
        if (!hasEngine(app)) {
            Log.w(TAG, "VOICE: системного TTS нет — молчим")
            state = State.MISSING
            return
        }
        if (state == State.MISSING) {
            // Движок уже отказал: связывание не повторится до смены движка в
            // системе, поэтому фразу не копим — иначе она висела бы в очереди
            // вечно и глушила себя же при следующем таком же событии.
            Log.w(TAG, "VOICE: движок отказал — фразу не ставим: «" + job.text + "»")
            return
        }
        queue.add(job)
        val ready = engine
        if (state != State.READY || ready == null) {
            if (state != State.BINDING) {
                bind()
            }
            return
        }
        applyLocale(ready, job.text)
        speak(ready, job, if (first) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD)
    }

    /** Отдаёт движку всё, что накопилось до его готовности или до вытеснения пробы. */
    private fun flushWaiting() {
        val ready = engine
        if (state != State.READY || ready == null) {
            return
        }
        val now = System.currentTimeMillis()
        val waiting = ArrayList(queue.filter { it.id == null })
        var flush = speaking == null && queue.none { it.id != null }
        for (job in waiting) {
            if (!job.test && now - job.at > PENDING_MAX_AGE_MS) {
                // Смысл фразы («начинается такая-то передача») истёк: говорить
                // её спустя минуту — врать зрителю. Молчим.
                Log.i(TAG, "VOICE: отложенная фраза устарела (${now - job.at} мс) — не говорим")
                queue.remove(job)
                continue
            }
            applyLocale(ready, job.text)
            speak(ready, job, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD)
            flush = false
        }
    }

    /** Убирает договорившую фразу из очереди. */
    private fun finish(utteranceId: String?) {
        synchronized(this) {
            val done = queue.firstOrNull { it.id == utteranceId } ?: return
            queue.remove(done)
            if (speaking === done) {
                speaking = null
            }
        }
    }

    private fun stopEngine() {
        val ready = engine
        if (ready != null && state == State.READY) {
            try {
                ready.stop()
            } catch (t: Throwable) {
                Log.w(TAG, "VOICE: stop не удался: " + t.message)
            }
        }
    }

    private fun shutdownLocked() {
        val ready = engine
        engine = null
        state = State.UNKNOWN
        appliedLocale = null
        queue.clear()
        speaking = null
        // Поколение растёт: запоздавший ответ инициализации этого движка уже
        // не относится к тому состоянию, в котором экземпляр находится сейчас.
        generation++
        if (ready != null) {
            try {
                ready.shutdown()
            } catch (t: Throwable) {
                Log.w(TAG, "VOICE: shutdown не удался: " + t.message)
            }
        }
    }

    private fun bind() {
        if (state == State.BINDING || state == State.READY || state == State.MISSING) {
            return
        }
        state = State.BINDING
        val mine = ++generation
        Log.i(TAG, "VOICE: связывание с системным TTS, поколение $mine")
        val created = try {
            TextToSpeech(app, TextToSpeech.OnInitListener { status -> onInit(mine, status) })
        } catch (t: Throwable) {
            Log.w(TAG, "VOICE: движок не создаётся: " + t.message)
            null
        }
        if (created == null) {
            state = State.MISSING
            queue.clear()
            return
        }
        engine = created
    }

    private fun onInit(mine: Int, status: Int) {
        if (mine != generation) {
            // Ответ от движка, который уже отпустили (экран закрылся или движок
            // пересоздают): к отказу живого экземпляра он не относится.
            Log.i(TAG, "VOICE: запоздалый ответ инициализации поколения $mine (текущее $generation)")
            return
        }
        val ready = engine
        if (ready == null) {
            Log.i(TAG, "VOICE: ответ инициализации без движка (status=$status) — пропуск")
            return
        }
        if (status != TextToSpeech.SUCCESS) {
            state = State.MISSING
            queue.clear()
            Log.w(TAG, "VOICE: инициализация TTS отклонена (status=$status)")
            return
        }
        try {
            ready.setOnUtteranceProgressListener(progressListener)
        } catch (t: Throwable) {
            Log.w(TAG, "VOICE: слушатель не поставлен: " + t.message)
        }
        state = State.READY
        Log.i(TAG, "VOICE: движок готов")
        // Всё, что пришло до готовности, говорит теперь; устаревшее молчит.
        flushWaiting()
    }

    /**
     * Согласует язык движка с языком текста: кириллица просит русскую дорожку,
     * остальное — дорожку интерфейса. Если голосовых данных нужного языка на
     * устройстве нет, говорим как умеет движок, а не молчим.
     */
    private fun applyLocale(ready: TextToSpeech, phrase: String) {
        val wanted = wantedLocale(phrase)
        if (wanted == appliedLocale) {
            return
        }
        val result = try {
            ready.isLanguageAvailable(wanted)
        } catch (t: Throwable) {
            Log.w(TAG, "VOICE: язык не спросить: " + t.message)
            TextToSpeech.LANG_NOT_SUPPORTED
        }
        if (result == TextToSpeech.LANG_AVAILABLE
            || result == TextToSpeech.LANG_COUNTRY_AVAILABLE
            || result == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
        ) {
            try {
                ready.setLanguage(wanted)
            } catch (t: Throwable) {
                Log.w(TAG, "VOICE: язык не поставлен: " + t.message)
            }
            appliedLocale = wanted
            Log.i(TAG, "VOICE: язык $wanted доступен")
            return
        }
        appliedLocale = wanted
        Log.w(TAG, "VOICE: язык $wanted недоступен (код $result) — говорим как умеет движок")
    }

    /** Язык фразы: кириллические названия читаются русской дорожкой. */
    @Suppress("DEPRECATION")
    private fun wantedLocale(phrase: String): Locale {
        if (hasCyrillic(phrase)) {
            return Locale("ru")
        }
        val configured = try {
            val configuration = app.resources.configuration
            if (Build.VERSION.SDK_INT >= 24) configuration.locales.get(0)
            else configuration.locale
        } catch (t: Throwable) {
            null
        }
        val tag = if (configured != null && !configured.language.isNullOrEmpty())
            configured.language else Locale.getDefault().language
        return Locale(tag)
    }

    private fun hasCyrillic(text: String): Boolean =
        text.any { it in 'А'..'Я' || it in 'а'..'я' || it == 'ё' || it == 'Ё' }

    private fun speak(ready: TextToSpeech, job: Job, mode: Int) {
        val id = "livetv_" + UTTERANCE_SEQ.incrementAndGet()
        job.id = id
        val queued = try {
            ready.speak(job.text, mode, null, id)
        } catch (t: Throwable) {
            Log.w(TAG, "VOICE: speak не удался: " + t.message)
            drop(job)
            return
        }
        Log.i(TAG, "VOICE: в очередь: «${job.text}» режим=$mode код=$queued")
        if (queued != TextToSpeech.SUCCESS) {
            // Движок не принял фразу: убираем её из своей очереди, чтобы она не
            // числилась висящей вечно и не мешала следующим.
            Log.w(TAG, "VOICE: движок отверг фразу — снимаем с очереди")
            drop(job)
        }
    }

    /** Снимает фразу с очереди, если движок её не принял. */
    private fun drop(job: Job) {
        queue.remove(job)
        if (speaking === job) {
            speaking = null
        }
    }

    /** Убирает то, что TTS читает неверно: рамки кавычек, разделители, звёзды. */
    private fun clean(text: String?): String {
        if (text == null) {
            return ""
        }
        val builder = StringBuilder(text.length)
        var space = true
        for (symbol in text.toCharArray()) {
            if (Character.isWhitespace(symbol)) {
                if (!space) {
                    builder.append(' ')
                    space = true
                }
                continue
            }
            if (!isSpeechWorthwhile(symbol)) {
                continue
            }
            builder.append(symbol)
            space = false
        }
        var result = builder.toString().trim()
        while (result.length > MAX_SPEECH_CHARS) {
            val cut = result.lastIndexOf(' ', MAX_SPEECH_CHARS)
            result = if (cut > 0) result.substring(0, cut).trim()
            else result.substring(0, MAX_SPEECH_CHARS).trim()
        }
        return result
    }

    private fun isSpeechWorthwhile(symbol: Char): Boolean {
        if (symbol.code < 32) {
            return false
        }
        return when (symbol) {
            '·', '•', '★', '☆', '«', '»', '"', '…', '|', '/', '\\', '@', '#' -> false
            else -> true
        }
    }

    companion object {
        private const val TAG = "LiveTvVoice"

        /** Одна и та же передача не будет озвучена дважды за это время. */
        private const val DUPLICATE_WINDOW_MS = 30_000L

        /** Длинное название режем: слушать его целую минуту никто не просил. */
        private const val MAX_SPEECH_CHARS = 90

        /** Сколько ждём движок, пока отложенная фраза ещё не потеряла смысл. */
        private const val PENDING_MAX_AGE_MS = 20_000L

        /** Порядковый номер фразы: идентификаторы движка не должны повторяться. */
        private val UTTERANCE_SEQ = AtomicLong(0)

        @Volatile
        private var instance: VoiceAnnouncer? = null

        /** Сколько живых экранов держат движок: ноль — отпускать сервис. */
        private var owners = 0

        /** Ответ о наличии движка, кэшированный до следующего пересъёма. */
        @Volatile
        private var engineSeen: Boolean? = null

        @JvmStatic
        @Synchronized
        fun get(context: Context): VoiceAnnouncer {
            return instance ?: VoiceAnnouncer(context).also { instance = it }
        }

        /**
         * Экран держит движок на время своей жизни: `retain` при создании,
         * `release` при уничтожении. Так движок не переживает закрытие
         * приложения и не пересоздаётся, когда второй экран ещё жив: экземпляр
         * `TextToSpeech` в процессе остаётся единственный. Сам движок при этом
         * не создаётся — он поднимается лениво, когда озвучку включили.
         */
        @JvmStatic
        @Synchronized
        fun retain() {
            owners++
        }

        /** Существующий экземпляр без создания: нужен, чтобы погасить озвучку. */
        @JvmStatic
        fun peek(): VoiceAnnouncer? = instance

        /**
         * Есть ли на устройстве хотя бы один TTS-сервис. Проверяется по манифесту,
         * без связывания: так настройка знает «движка нет» заранее и честно
         * об этом сообщает, а не молчит без объяснений.
         *
         * Ответ запоминается: шторка перечитывает состояние на каждом обновлении,
         * а список сервисов сам за кадр не меняется. Свежий движок виден после
         * [recheckEngine] — его зовут при возврате из системных настроек и по
         * изменению выбора движка в них.
         */
        @JvmStatic
        fun hasEngine(context: Context): Boolean {
            val cached = engineSeen
            if (cached != null) {
                return cached
            }
            val present = queryEngine(context)
            engineSeen = present
            return present
        }

        /**
         * Перечитывает список движков после изменения в системе: человек мог
         * установить TTS или выбрать другой движок, не перезапуская приложение.
         * Возвращает, есть ли движок теперь.
         */
        @JvmStatic
        @Synchronized
        fun recheckEngine(context: Context): Boolean {
            val present = queryEngine(context)
            val known = engineSeen
            engineSeen = present
            if (known != null && known != present) {
                Log.i(TAG, "VOICE: список движков изменился: есть $present")
            }
            val active = instance
            if (present) {
                active?.retryAfterChange()
            } else if (active != null) {
                active.shutdown()
            }
            return present
        }

        /** Готов ли движок говорить вообще: нет сервиса или отказ при инициализации. */
        @JvmStatic
        fun engineAvailable(context: Context): Boolean =
            hasEngine(context) && instance?.currentState() != State.MISSING

        private fun queryEngine(context: Context): Boolean {
            return try {
                val services = context.packageManager.queryIntentServices(
                    Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0
                )
                services.isNotEmpty()
            } catch (t: Throwable) {
                Log.w(TAG, "VOICE: список движков не получен: " + t.message)
                false
            }
        }

        /**
         * Экран больше не держит движок. Сервис отпускается, только когда живых
         * экранов не осталось: иначе закрытие одной активности сбрасывало бы
         * связывание у второй — а движок в процессе должен быть один.
         */
        @JvmStatic
        @Synchronized
        fun release() {
            if (owners > 0) {
                owners--
            }
            if (owners > 0) {
                return
            }
            val active = instance
            instance = null
            active?.shutdown()
        }
    }
}
