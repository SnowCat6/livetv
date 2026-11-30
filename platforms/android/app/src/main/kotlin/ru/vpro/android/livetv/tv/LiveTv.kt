// Автор: SnowCat.
@file:Suppress("unused", "MemberVisibilityCanBePrivate")

package ru.vpro.android.livetv

import android.app.Activity
import android.content.Context
import android.media.tv.TvContentRating
import android.media.tv.TvInputInfo
import android.media.tv.TvTrackInfo
import android.media.tv.TvView
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.util.Locale

/**
 * Собственная сессия живого ТВ внутри демо: TvView + дорожки + отказы.
 *
 * Это главный путь «переключить канал самим»: демо создаёт сессию на входе
 * тюнера, показывает картинку у себя и передаёт клавиши CH±/цифры в сессию.
 * Если вендорский вход сессию не даёт, вызывается [Fallback] — демо
 * переключает канал вендорским широковещанием и честно пишет об этом.
 *
 * Автор: SnowCat.
 */
internal class LiveTv(
    private val activity: Activity,
    private val container: FrameLayout,
    private val fallback: Fallback,
    private val listener: Listener?
) {

    // MARK: - Вложенные типы

    /** Куда сообщать о невозможности своей сессии (вендорский фолбэк). */
    interface Fallback {
        fun onTuneFailed(inputId: String?, channelUri: Uri?, reason: String)
    }

    /** Наблюдатель за сменой состояния (обновляет строку поверх картинки). */
    interface Listener {
        fun onLiveChanged(note: String)
        /** Тюнер сам переключил канал (onChannelRetuned). */
        fun onChannelChanged(channelUri: Uri)
    }

    // MARK: - Static Properties

    companion object {
        private const val TAG = "LiveTv"
        /** Уровень сигнала обновляем не чаще раза в секунду. */
        private const val SIGNAL_NOTIFY_MS = 1000L

        /** Шаг сторожа тишины: пока идёт полёт, ноль повторяется. */
        private const val SILENCE_TICK_MS = 200L
        /**
         * Сколько объявлений видео означают готовый поток.
         */
        private const val VIDEO_SETTLED_DECLARATIONS = 3

        const val VIDEO_UNKNOWN = 0
        const val VIDEO_WAITING = 1
        const val VIDEO_AVAILABLE = 2
        const val VIDEO_UNAVAILABLE = 3
        /** TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING. */
        const val REASON_TUNING = 1
        /** TvInputManager.VIDEO_UNAVAILABLE_REASON_WEAK_SIGNAL. */
        const val REASON_WEAK_SIGNAL = 2
        /** TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING. */
        const val REASON_BUFFERING = 3
        /** TvInputManager.VIDEO_UNAVAILABLE_REASON_AUDIO_ONLY. */
        const val REASON_ONLY_AUDIO = 4

        /**
         * Момент последней команды настройки, ушедшей вендору.
         *
         * Один на все сессии процесса, а не на каждую `TvView`: сервис эфира
         * обрабатывает настройки одним рабочим, и потому вторая сессия
         * (кросфейд, мультивью, сторож) в том же шаге опасна ровно так же, как
         * вторая команда в той же сессии. Значит ограничение ставится ниже
         * уровня объекта — иначе три живых сессии складываются в те самые
         * наложенные запросы, после которых `com.mediatek.tvinput` умирает.
         */
        private var lastTuneAt = 0L

        // MARK: - Статические утилиты

        @JvmStatic
        fun shortId(id: String?): String {
            if (id == null) return "—"
            val slash = id.lastIndexOf('/')
            return if (slash >= 0) id.substring(slash + 1) else id
        }

        /** Подпись входа для строки состояния. */
        @JvmStatic
        fun inputLabel(info: TvInputInfo, activity: Activity): String =
            TvApi.label(info, activity) + " [" + shortId(info.id) + "]"

        /**
         * Человеческая подпись языка дорожки.
         */
        @JvmStatic
        fun languageLabel(context: Context, code: String?): String {
            if (code.isNullOrEmpty()) return ""
            val clean = buildString {
                for (ch in code) {
                    if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-') {
                        append(ch)
                    }
                }
            }
            val value = clean.lowercase(Locale.US)
            if (value.startsWith("ru") || value == "rus") return context.getString(R.string.lang_russian)
            if (value.startsWith("en") || value == "eng") return context.getString(R.string.lang_english)
            if (value.startsWith("uk") || value == "ukr") return context.getString(R.string.lang_ukrainian)
            if (value.startsWith("de") || value == "deu" || value == "ger") return context.getString(R.string.lang_german)
            if (value.startsWith("fr") || value == "fra") return context.getString(R.string.lang_french)
            return clean
        }

        /** Язык дорожки с защитой от урезанного вендорского API. */
        @JvmStatic
        fun languageOf(track: TvTrackInfo?): String? {
            if (track == null) return null
            return try {
                track.language
            } catch (_: Throwable) {
                null
            }
        }

        /** Описание дорожки с защитой от урезанного вендорского API. */
        @JvmStatic
        fun descriptionOf(track: TvTrackInfo?): String {
            if (track == null || Build.VERSION.SDK_INT < 23) return ""
            return try {
                track.description?.toString() ?: ""
            } catch (_: Throwable) {
                ""
            }
        }

        /**
         * Кодек дорожки через отражение: вендор урезал getEncoding().
         */
        @JvmStatic
        fun encodingOf(track: TvTrackInfo?): String {
            if (track == null) return ""
            return try {
                val value = TvTrackInfo::class.java.getMethod("getEncoding").invoke(track)
                value?.toString() ?: ""
            } catch (_: Throwable) {
                ""
            }
        }

        /**
         * Булев признак дорожки (API 30+): аудиодескрипция, слабослышащие, и т.д.
         */
        @JvmStatic
        fun trackFlag(track: TvTrackInfo?, method: String): Boolean {
            if (track == null || Build.VERSION.SDK_INT < 30) return false
            return try {
                val value = TvTrackInfo::class.java.getMethod(method).invoke(track)
                java.lang.Boolean.TRUE == value
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun describeTrack(track: TvTrackInfo?): String {
            if (track == null) return "дорожка: —"
            val sb = StringBuilder()
            val type = track.type
            sb.append(typeName(type)).append(" id=").append(track.id)
            val language = languageOf(track)
            if (!language.isNullOrEmpty()) sb.append(" язык=").append(language)
            val description = descriptionOf(track)
            if (description.isNotEmpty()) sb.append(" описание=").append(description)
            val encoding = encodingOf(track)
            if (encoding.isNotEmpty()) sb.append(" кодек=").append(encoding)
            if (type == TvTrackInfo.TYPE_AUDIO) {
                if (track.audioChannelCount > 0) {
                    sb.append(" каналов=").append(track.audioChannelCount)
                }
                if (track.audioSampleRate > 0) {
                    sb.append(" Гц=").append(track.audioSampleRate)
                }
                if (trackFlag(track, "isAudioDescription")) {
                    sb.append(" [аудиодескрипция]")
                }
                if (trackFlag(track, "isHardOfHearing")) {
                    sb.append(" [для слабослышащих]")
                }
            }
            if (type == TvTrackInfo.TYPE_VIDEO) {
                if (track.videoWidth > 0 && track.videoHeight > 0) {
                    sb.append(' ').append(track.videoWidth).append('x').append(track.videoHeight)
                }
                if (track.videoFrameRate > 0f) {
                    sb.append(String.format(Locale.US, " %.2f fps", track.videoFrameRate))
                }
            }
            if (type == TvTrackInfo.TYPE_SUBTITLE && trackFlag(track, "isSpokenSubtitle")) {
                sb.append(" [озвученные]")
            }
            if (trackFlag(track, "isEncrypted")) {
                sb.append(" [шифрована]")
            }
            return sb.toString()
        }

        @JvmStatic
        fun typeName(type: Int): String = when (type) {
            TvTrackInfo.TYPE_AUDIO -> "аудио"
            TvTrackInfo.TYPE_VIDEO -> "видео"
            TvTrackInfo.TYPE_SUBTITLE -> "субтитры"
            else -> "тип $type"
        }

        /** Человеческая причина отсутствия видео. */
        @JvmStatic
        fun videoReason(reason: Int): String = when (reason) {
            0 -> "причина неизвестна"
            1 -> "идёт настройка"
            2 -> "слабый сигнал"
            3 -> "буферизация"
            4 -> "только звук"
            else -> "reason=$reason"
        }

        /**
         * У дорожки настоящие параметры, а не заглушка.
         */
        private fun hasFullAudioInfo(track: TvTrackInfo?): Boolean {
            if (track == null || track.type != TvTrackInfo.TYPE_AUDIO) return false
            return try {
                track.audioChannelCount > 0 && track.audioSampleRate > 0
            } catch (_: Throwable) {
                false
            }
        }

    }

    // MARK: - Private Properties

    private var view: TvView? = null
    private var inputId: String? = null
    private var channelUri: Uri? = null
    private var active = false
    /** Видеослой скрыт (панель «О программе»/игра), сессия и звук живут. */
    private var videoHidden = false

    /**
     * Сессия уже закрыта: повторный `reset()` вендора не трогает.
     *
     * `TvView.reset()` — binder-вызов сервису эфира вместе с операцией над
     * поверхностью. На опорном ТВ (MTK MT5891) лишняя операция после того, как
     * аппаратный слой отдан другому приложению, роняет сервис входа
     * (`IllegalStateException: Device already released`), и тогда картинку не
     * отдаёт уже никто до перезагрузки телевизора. Приложение закрывает сессию
     * и в onStop, и в onDestroy — второй вызов до вендора доходить не должен.
     */
    private var released = true

    /**
     * Единственная точка управления звуком сессии — [setRelativeVolume].
     * Пока [silenceLocked], любой вызов даёт ноль: фейдер, кросфейд, новая
     * настройка и восстановление сигнала не могут поднять эфир в полёте.
     */
    private var silenceLocked = false
    private var enforcingVolume = false

    /** Сторож: пока блокировка стоит, ноль повторяется каждые 200 мс. */
    private val silenceTick: Runnable = object : Runnable {
        override fun run() {
            if (!silenceLocked) {
                return
            }
            enforceSilence()
            handler.postDelayed(this, SILENCE_TICK_MS)
        }
    }

    /** Тюнер уже разобрал поток: у аудиодорожки есть каналы и частота. */
    private var streamDescribed = false
    /**
     * Тюнер прислал дорожки: поток разобран, и картинка есть, даже если
     * отдельного объявления «видео доступно» ещё не было. Это главный признак
     * готовности на запуске — без него экран «настраиваю» висел до второго-третьего
     * повтора onVideoAvailable (на опорном ТВ это 1,5–2 с лишнего ожидания).
     */
    private var tracksDescribed = false
    /** Сколько раз тюнер объявил видео. */
    private var videoAvailableCount = 0
    /** Тюнер сообщил размер кадра: поток уже разобран. */
    private var videoSized = false
    private var state = "сессия не создана"
    private var videoState = "видео: нет данных"
    private var videoStatus = VIDEO_UNKNOWN
    private var videoUnavailableReason = -1
    private var videoSize = ""
    private var selectedAudioId: String? = null
    private var selectedSubtitleId: String? = null
    private var audioIndex = -1
    private var signalStrength = 0
    /** Последний TIME_SHIFT_STATUS_*; -1 — событий ещё не было. */
    private var timeShiftStatus = -1
    private var signalNotifiedAt = 0L
    private val tracks = mutableListOf<TvTrackInfo>()
    private val handler = Handler(Looper.getMainLooper())
    private val signalNotify = Runnable {
        signalNotifiedAt = SystemClock.uptimeMillis()
        notifyChanged()
    }

    /**
     * Настройка, отложенная из-за ритма вендора ([TuneCadence]) или из-за
     * готовности аппаратного слоя ([TuneSurface]).
     *
     * Живёт до своего часа, пока её не снимет новая команда (побеждает
     * последняя) или `reset()`. Хранить её нужно здесь, а не у callers: у
     * отсрочки нет своего владельца, а две pending-настройки в один вендор
     * складываются ровно в те наложенные запросы, после которых сервис эфира
     * умирает. Слот один на оба правила — иначе команда, ждущая слоя, могла бы
     * ждать его в компании уже отменённой.
     */
    private var pendingTune: Runnable? = null

    /**
     * Начало ожидания аппаратного слоя для **текущей** отложенной команды, мс;
     * 0 — ожидание ещё не началось.
     *
     * Отсчёт свой у каждой команды ([TuneSurface.remainMs]): зритель, нажавший
     * клавишу позже, не обязан доплачивать за чужое ожидание, поэтому новая
     * команда обнуляет это поле, а не наследует прежний штамп.
     */
    private var surfaceWaitSince = 0L

    /**
     * Слой, за которым уже следит [surfaceWatcher], — внутренний `SurfaceView`
     * текущего `TvView`. Нужен только чтобы не подписаться на него дважды;
     * снимается вместе с `view` в [reopen].
     */
    private var watchedLayer: SurfaceView? = null

    /**
     * Прослойка между `TvView` и вендором: слой создан — будим отложенную
     * настройку, не дожидаясь потолка ожидания.
     *
     * Будить нужно событием, а не таймером: на опорном ТВ между отказом
     * вендора (`reSelectSurface (currentSurface == null)`) и `onSurfaceChanged`
     * проходит 3–5 мс. Команда, ушедшая по этому событию, не отнимает у зрителя
     * ни кадра, а ожидание по потолку в 500 мс отнимало бы их тридцать.
     */
    private val surfaceWatcher = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            onSurfaceReady()
        }

        override fun surfaceChanged(
            holder: SurfaceHolder, format: Int, width: Int, height: Int
        ) {
            onSurfaceReady()
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            // Снятие слоя не отзывает уже отправленную настройку; новая команда
            // сама проверит готовность через hasSurface().
        }
    }

    // MARK: - Свойства для стенда съёмки

    /**
     * Вето на команду тюнеру: стенд съёмки подставляет свой вход и ставит
     * фильтр, чтобы tune не уходил в TvView. null — обычный путь настройки.
     */
    internal var tuneVeto: ((String) -> Boolean)? = null

    // MARK: - Public Interface

    /** Создать TvView заранее, после первого кадра окна. */
    fun prepare() {
        ensureView()
    }

    /** Создать (если нужно) TvView и настроиться на вход/канал. */
    fun tune(inputId: String?, channelUri: Uri?): String {
        if (inputId.isNullOrEmpty()) {
            return "нет inputId — tune невозможен"
        }
        // Стенд съёмки: подставной вход тюнеру не отправляется — в эмуляторе
        // сервиса входа нет, и команда только падала бы на onConnectionFailed.
        if (tuneVeto?.invoke(inputId) == true) {
            this.inputId = inputId
            this.channelUri = channelUri
            state = "стенд съёмки: tune(${shortId(inputId)}) пропущен"
            active = true
            return "OK · стенд съёмки: команда тюнеру не отправлена"
        }
        if (channelUri == null && inputId.contains(".dtv.")) {
            return "НЕ ВЫПОЛНЕНО: TvView.tune(тюнер, null) на этом ТВ роняет" +
                    " сервис эфира (vendor NPE в onTimeShiftPlay)." +
                    "\nНужен реальный URI канала из TvContract; переключение" +
                    " эфира — CH± (broadcast)."
        }
        ensureView()
        this.inputId = inputId
        this.channelUri = channelUri
        resetSessionProof()
        val uriPart = if (channelUri != null) ", $channelUri" else ""
        val label = "tune(${shortId(inputId)}$uriPart)"
        // Ритм вендора: сервис эфира обрабатывает настройки одним рабочим, и
        // вторая команда, ушедшая раньше шага, не ускоряет картинку, а копится
        // в наложенные запросы. Поэтому команда либо уходит сразу, либо
        // откладывается до окончания шага — и никогда не идёт вразрез.
        val waitMs = TuneCadence.waitMs(lastTuneAt, SystemClock.uptimeMillis())
        if (waitMs > 0L) {
            surfaceWaitSince = 0L
            state = "$label · жду шаг вендора ${waitMs} мс"
            return scheduleTune(inputId, channelUri, waitMs, label, "ритм вендора")
        }
        // Слой раньше команды: картинку держит внутренний `SurfaceView`
        // `TvView`, и настройка, ушедшая до готовности аппаратного слоя, доходит
        // у вендора только до `reSelectSurface`, а оттуда — в отказ. Команда
        // ждёт слой, а не наоборот.
        if (TuneSurface.shouldWait(hasSurface(), videoHidden, 0L)) {
            surfaceWaitSince = SystemClock.uptimeMillis()
            attachSurfaceLayer()
            val hold = TuneSurface.remainMs(0L)
            state = "$label · жду видеослой ${hold} мс"
            return scheduleTune(inputId, channelUri, hold, label, "аппаратный слой")
        }
        surfaceWaitSince = 0L
        return issueTune(inputId, channelUri, label)
    }

    /**
     * Единственный метод управления звуком сессии: 0…1. Пока стоит
     * [silenceLocked], значение принудительно равно нулю. Все прочие места
     * (фейдер, кросфейд, настройка, восстановление) ходят только сюда.
     */
    fun setRelativeVolume(volume: Float): Boolean {
        val v = view ?: return false
        val clamped = if (silenceLocked) 0f else volume.coerceIn(0f, 1f)
        return try {
            v.setStreamVolume(clamped)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** Блокировка звука на время полёта: `true` — ноль, `false` — уровень. */
    fun setSilenceLock(locked: Boolean) {
        silenceLocked = locked
        handler.removeCallbacks(silenceTick)
        if (!locked) {
            setRelativeVolume(1f)
            return
        }
        enforceSilence()
        handler.postDelayed(silenceTick, SILENCE_TICK_MS)
    }

    /** Повторить тишину без смены блокировки: после остановки эффекта. */
    fun reassertSilence() {
        if (!silenceLocked) {
            return
        }
        enforceSilence()
        handler.removeCallbacks(silenceTick)
        handler.postDelayed(silenceTick, SILENCE_TICK_MS)
    }

    /** Показать/скрыть аппаратный видеослой, не закрывая сессию. */
    fun setVideoVisible(visible: Boolean) {
        videoHidden = !visible
        val v = view ?: return
        v.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (visible) {
            // После долгого INVISIBLE (полёт игры в «О программе») SurfaceView
            // обязан заново прикрепить аппаратный слой; без этого до первого
            // нажатия остаётся чёрный кадр.
            v.post {
                if (!videoHidden) {
                    v.requestLayout()
                    v.invalidate()
                }
            }
        }
    }

    /**
     * Закрыть сессию и убрать картинку (возврат к экрану демо).
     *
     * Повторный вызов вендора не трогает (см. [released]): приложение закрывает
     * сессию и при уходе в фон, и при уничтожении экрана, а каждый лишний
     * `TvView.reset()` — риск уронить сервис эфира и оставить зрителя с чёрным
     * экраном до перезагрузки телевизора.
     *
     * Уровень звука при закрытии не восстанавливается: канал закрывается, и
     * значение никому не нужно — это был бы ещё один вызов в тот же сервис.
     */
    fun reset(): String {
        val v = view
        val wasOpen = !released
        pendingTune?.let { handler.removeCallbacks(it) }
        pendingTune = null
        // Спрятанный view теряет слой, поэтому чужой отсчёт ожидания здесь ни
        // к чему: следующей команде слой придётся ждать заново и с нуля.
        surfaceWaitSince = 0L
        if (v != null && wasOpen) {
            try { v.reset() } catch (_: Throwable) { }
        }
        if (v != null) {
            v.visibility = View.GONE
        }
        released = true
        active = false
        state = "сессия закрыта"
        resetSessionProof()
        videoState = "видео: нет данных"
        videoStatus = VIDEO_UNKNOWN
        notifyChanged()
        return if (wasOpen)
            "TvView.reset(): картинка убрана, экран демо возвращён"
        else
            "TvView.reset(): сессия уже была закрыта"
    }

    /**
     * Пересоздать сессию с нуля: отпустить вендорскую сессию и собрать
     * `TvView` заново.
     *
     * Одного `reset()` + `tune()` не хватает там, где вендорская сессия
     * застряла в своём состоянии: на опорном ТВ она считает, что «телевизор уже
     * играет», и повторную настройку в той же сессии игнорирует
     * (`true == bPlaying return false!`), а после `IllegalStateException:
     * Device already released` отказывает и в новой команде. Поэтому поверхность
     * тюнера выбрасывается вместе с сессией, а не переиспользуется: новый
     * `TvView` открывает сессию у сервиса с чистого состояния.
     *
     * Возвращает строку для журнала.
     */
    fun reopen(): String {
        val first = reset()
        val old = view
        if (old != null) {
            try {
                container.removeView(old)
            } catch (ignored: Throwable) {
                // уже отвязан от контейнера
            }
        }
        view = null
        watchedLayer = null
        released = true
        ensureView()
        state = "сессия пересоздана"
        notifyChanged()
        return "сессия пересоздана (" + first + ")"
    }

    fun isActive(): Boolean = active
    fun currentInputId(): String? = inputId
    fun currentChannelUri(): Uri? = channelUri

    // MARK: - Клавиши и дорожки

    /** Передать клавишу в сессию. */
    fun dispatchKey(keyCode: Int): Boolean {
        val v = view
        if (v == null || !active) return false
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        val up = KeyEvent(now, now + 10, KeyEvent.ACTION_UP, keyCode, 0)
        return try {
            var handled = v.dispatchKeyEvent(down)
            handled = handled or v.dispatchKeyEvent(up)
            if (handled) {
                state = "сессия взяла ${KeyEvent.keyCodeToString(keyCode)}"
                notifyChanged()
            }
            handled
        } catch (t: Throwable) {
            state = "dispatchKeyEvent(${KeyEvent.keyCodeToString(keyCode)}): ${describe(t)}"
            notifyChanged()
            false
        }
    }

    fun tracks(): List<TvTrackInfo> = ArrayList(tracks)

    /** Сколько дорожек этого рода объявил тюнер. */
    fun count(type: Int): Int = countTracks(type)

    /** Выбранная аудиодорожка или null. */
    fun selectedAudio(): TvTrackInfo? {
        for (track in tracks) {
            if (track.type == TvTrackInfo.TYPE_AUDIO
                && track.id != null && track.id == selectedAudioId
            ) return track
        }
        return null
    }

    /** Первая видеодорожка. */
    fun firstVideo(): TvTrackInfo? {
        for (track in tracks) {
            if (track.type == TvTrackInfo.TYPE_VIDEO) return track
        }
        return null
    }

    /** Субтитры по кнопке CAPTIONS: включить/переключить/выключить. */
    fun toggleSubtitles(): String {
        if (!active) return activity.getString(R.string.subtitles_no_session)
        val subtitles = tracks.filter { it.type == TvTrackInfo.TYPE_SUBTITLE }
        if (subtitles.isEmpty()) return activity.getString(R.string.subtitles_none)
        var current = -1
        for (i in subtitles.indices) {
            if (subtitles[i].id != null && subtitles[i].id == selectedSubtitleId) {
                current = i
            }
        }
        val nextId: String?
        val label: String
        when {
            current < 0 -> {
                nextId = subtitles[0].id
                label = activity.getString(R.string.subtitles_on, describeSubtitle(subtitles[0]))
            }
            current + 1 < subtitles.size -> {
                nextId = subtitles[current + 1].id
                label = activity.getString(R.string.subtitles_on, describeSubtitle(subtitles[current + 1]))
            }
            else -> {
                nextId = null
                label = activity.getString(R.string.subtitles_off)
            }
        }
        return try {
            view!!.selectTrack(TvTrackInfo.TYPE_SUBTITLE, nextId)
            selectedSubtitleId = nextId
            notifyChanged()
            label
        } catch (t: Throwable) {
            activity.getString(R.string.subtitles_error, describe(t))
        }
    }

    /** Текст по всем дорожкам сессии. */
    fun tracksText(): String {
        if (!active) {
            return "Сессия TvView не создана — дорожек нет." +
                    "\nСначала выполните «Тюн в TvView» или откройте канал из списка."
        }
        if (tracks.isEmpty()) {
            return "Сессия активна (${shortId(inputId)}), но onTracksChanged ещё не пришёл." +
                    "\nСостояние: $state\n$videoState" +
                    "\n\nДорожки появятся, когда тюнер отдаст поток."
        }
        val sb = StringBuilder()
        sb.append("вход: ").append(shortId(inputId)).append('\n')
        sb.append("канал: ").append(channelUri?.toString() ?: "—").append('\n')
        sb.append("дорожек: ").append(tracks.size).append('\n')
        var audio = 0
        for (track in tracks) {
            sb.append('\n').append(describeTrack(track))
            if (track.type == TvTrackInfo.TYPE_AUDIO) {
                audio++
                if (track.id != null && track.id == selectedAudioId) {
                    sb.append("\n      выбрана: да")
                }
            }
        }
        sb.append("\nаудиодорожек: ").append(audio)
        if (audio > 1) {
            sb.append(" · «Следующая дорожка» переключает selectTrack()")
        }
        return sb.toString()
    }

    /** Выбрать следующую аудиодорожку. */
    fun nextAudio(): String {
        if (!active) return activity.getString(R.string.audio_switch_no_session)
        val audio = tracks.filter { it.type == TvTrackInfo.TYPE_AUDIO }
        if (audio.isEmpty()) return activity.getString(R.string.audio_switch_no_tracks)
        if (audio.size == 1) return activity.getString(R.string.audio_switch_single)
        audioIndex = (audioIndex + 1) % audio.size
        val track = audio[audioIndex]
        return try {
            view!!.selectTrack(TvTrackInfo.TYPE_AUDIO, track.id)
            selectedAudioId = track.id
            notifyChanged()
            var language = languageLabel(activity, languageOf(track))
            if (language.isEmpty()) language = activity.getString(R.string.language_unknown)
            activity.getString(R.string.audio_switched, language, audioIndex + 1, audio.size)
        } catch (_: NoSuchMethodError) {
            activity.getString(R.string.audio_switch_unsupported)
        } catch (t: Throwable) {
            activity.getString(R.string.audio_switch_error, describe(t))
        }
    }

    // MARK: - Состояние

    fun status(): String {
        val sb = StringBuilder()
        sb.append("СОБСТВЕННАЯ СЕССИЯ TvView\n")
        sb.append("  активна     : ").append(if (active) "да" else "нет").append('\n')
        sb.append("  вход        : ").append(inputId ?: "—").append('\n')
        sb.append("  канал       : ").append(channelUri?.toString() ?: "—").append('\n')
        sb.append("  состояние   : ").append(state).append('\n')
        sb.append("  видео       : ").append(videoState).append('\n')
        sb.append("  дорожек     : ").append(tracks.size)
            .append(" (аудио ").append(countTracks(TvTrackInfo.TYPE_AUDIO))
            .append(", видео ").append(countTracks(TvTrackInfo.TYPE_VIDEO))
            .append(", субтитры ").append(countTracks(TvTrackInfo.TYPE_SUBTITLE))
            .append(")\n")
        if (selectedAudioId != null) {
            sb.append("  аудио       : id=").append(selectedAudioId).append('\n')
        }
        sb.append("\nКлавиши в live-режиме: CH±/цифры/OK уходят в сессию," +
                " BACK — вернуться в демо. Если вход не даёт сессию," +
                " CH± переключает вендорским broadcast.")
        return sb.toString()
    }

    fun videoState(): String = videoState
    fun videoStatus(): Int = videoStatus
    fun videoUnavailableReason(): Int = videoUnavailableReason
    fun signalStrength(): Int = signalStrength
    fun timeShiftStatus(): Int = timeShiftStatus

    fun timeShiftPause(): String {
        if (Build.VERSION.SDK_INT < 24 || view == null) return "НЕДОСТУПНО: API ${Build.VERSION.SDK_INT}"
        return try { view!!.timeShiftPause(); "OK" } catch (t: Throwable) { "ОШИБКА: ${describe(t)}" }
    }

    fun timeShiftResume(): String {
        if (Build.VERSION.SDK_INT < 24 || view == null) return "НЕДОСТУПНО: API ${Build.VERSION.SDK_INT}"
        return try { view!!.timeShiftResume(); "OK" } catch (t: Throwable) { "ОШИБКА: ${describe(t)}" }
    }

    fun timeShiftSeekTo(timeMs: Long): String {
        if (Build.VERSION.SDK_INT < 24 || view == null) return "НЕДОСТУПНО: API ${Build.VERSION.SDK_INT}"
        return try { view!!.timeShiftSeekTo(timeMs); "OK" } catch (t: Throwable) { "ОШИБКА: ${describe(t)}" }
    }

    fun videoSize(): String = videoSize

    /**
     * Поток разобран и картинка есть — экран канала можно убирать.
     *
     * Признак готовности снимается вендорским `onVideoUnavailable`: без этого
     * «разобранный поток» переживал потерю сигнала, потому что `videoSized` и
     * объявленные дорожки — память о прошлом канале, а не доказательство, что
     * аппаратный слой отдаёт кадры сейчас. Экран радио к этой проверке не
     * доходит (ветка возвращается раньше), поэтому «только звук» тут не мешает.
     */
    fun videoSettled(): Boolean =
        videoStatus != VIDEO_UNAVAILABLE &&
            (videoAvailableCount >= VIDEO_SETTLED_DECLARATIONS
                || streamDescribed || videoSized || tracksDescribed)

    /** Короткая строка поверх картинки. */
    fun liveLine(): String {
        val sb = StringBuilder("LIVE · ")
        if (inputId != null) sb.append(shortId(inputId!!)) else sb.append("—")
        if (channelUri != null) sb.append(" · ").append(channelUri!!.lastPathSegment)
        sb.append(" · ").append(videoState)
        sb.append(" · ").append(state)
        return sb.toString()
    }

    // MARK: - Private Methods

    /**
     * Снять все доказательства готовой картинки: новая настройка ничего о
     * прежнем потоке не знает.
     *
     * Прежний путь убирал только счётчики объявлений, а `videoStatus` и список
     * дорожек оставались как были: после `onVideoUnavailable` экран канала мог
     * не показаться вовсе — [videoSettled] считал поток разобранным по признакам
     * прошлого канала, зритель видел пустой аппаратный слой, а сторож зависшей
     * настройки не срабатывал, потому что аудиодорожка прежнего канала лежала в
     * списке и доказывала «поток жив», там где картинка именно умерла.
     */
    private fun resetSessionProof() {
        tracks.clear()
        selectedAudioId = null
        selectedSubtitleId = null
        audioIndex = -1
        videoState = "видео: ожидание"
        videoStatus = VIDEO_WAITING
        videoUnavailableReason = -1
        videoSize = ""
        streamDescribed = false
        tracksDescribed = false
        videoAvailableCount = 0
        videoSized = false
        signalStrength = 0
        timeShiftStatus = -1
        handler.removeCallbacks(signalNotify)
    }

    /**
     * Отложить настройку — до окончания шага вендора ([TuneCadence]) или до
     * готовности аппаратного слоя ([TuneSurface]).
     *
     * Побеждает последняя команда: прежнему отсроченному запросу снимается
     * очередь, иначе две настройки, дожидаясь своего часа, ушли бы в сервис
     * эфира наложенными запросами — ровно тем, после чего `com.mediatek.tvinput`
     * умирает. Ответ начинается с «OK», потому что вызывающий код судит именно
     * по префиксу: отсрочка — не отказ тюнера, а обычный путь настройки, чуть
     * позднее.
     *
     * Пробуждение проверяет **оба** правила, поэтому порядок отсрочки не важен:
     * команда, ждавшая слой, обязана выждать ещё и шаг вендора, а команда,
     * ждавшая шаг, обязана дождаться слоя. Потолок ожидания считается от
     * `surfaceWaitSince` этой же команды, а не от появления `TvView`: зритель,
     * нажавший клавишу позже, не доплачивает за чужое ожидание.
     */
    private fun scheduleTune(
        inputId: String,
        channelUri: Uri?,
        waitMs: Long,
        label: String,
        reason: String
    ): String {
        pendingTune?.let { handler.removeCallbacks(it) }
        val job = object : Runnable {
            override fun run() {
                pendingTune = null
                if (view == null) {
                    return
                }
                val now = SystemClock.uptimeMillis()
                val remain = TuneCadence.waitMs(lastTuneAt, now)
                if (remain > 0L) {
                    pendingTune = this
                    handler.postDelayed(this, remain)
                    return
                }
                val waited = if (surfaceWaitSince == 0L) 0L else now - surfaceWaitSince
                if (TuneSurface.shouldWait(hasSurface(), videoHidden, waited)) {
                    if (surfaceWaitSince == 0L) {
                        surfaceWaitSince = now
                        attachSurfaceLayer()
                    }
                    val hold = TuneSurface.remainMs(waited)
                    state = "$label · жду видеослой $hold мс"
                    pendingTune = this
                    handler.postDelayed(this, hold)
                    notifyChanged()
                    return
                }
                surfaceWaitSince = 0L
                issueTune(inputId, channelUri, label)
            }
        }
        pendingTune = job
        handler.postDelayed(job, waitMs)
        notifyChanged()
        return "OK · TvView.$label отложена на $waitMs мс ($reason)" +
                "\nожидаю onTuned/onVideoAvailable; состояние: $state"
    }

    /**
     * Жив ли аппаратный слой эфира **сейчас**.
     *
     * `TvView` — не `SurfaceView`, а `ViewGroup`: картинку эфира держит его
     * внутренний `SurfaceView`, поэтому слой ищется среди детей, а не
     * спрашивается у самого view. Не нашёлся — значит на этой прошивке слой
     * устроен иначе и проверить его нечем: считаем «готов», и команда уходит
     * без задержки. Правило не вправе добавлять полсекунды к каждой настройке
     * там, где ему не на что посмотреть.
     *
     * Кэшировать этот признак нельзя: `reset()` прячет view, и слой снимается,
     * поэтому сохранённое «готов» соврало бы вендору ровно в том случае, ради
     * которого правило и написано. Сбой чтения слоя, который найден, считается
     * как «слоя нет»: тогда работает потолок ожидания, а не бесконечное
     * ожидание.
     */
    private fun hasSurface(): Boolean {
        val layer = findSurfaceView(view) ?: return true
        return try {
            layer.holder.surface?.isValid == true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Внутренний `SurfaceView` фреймворкового `TvView` — носитель аппаратного
     * слоя. Ищется при каждом обращении: дерево `TvView` создаётся самим
     * фреймворком, и зашивать в код его структуру — значит проверить её ровно
     * на одной прошивке.
     */
    private fun findSurfaceView(node: View?): SurfaceView? {
        if (node == null) return null
        if (node is SurfaceView) return node
        if (node !is ViewGroup) return null
        for (i in 0 until node.childCount) {
            val found = findSurfaceView(node.getChildAt(i))
            if (found != null) return found
        }
        return null
    }

    /**
     * Подписаться на готовность аппаратного слоя — на holder внутреннего
     * `SurfaceView`, а не на `TvView`: у того holder'а нет и быть не может.
     *
     * Метод вызывается столько раз, сколько слой может родиться: до первой
     * раскладки внутреннего `SurfaceView` ещё нет, и пропущенная подписка
     * означала бы ожидание по потолку вместо события. Повторная подписка на
     * тот же слой безвредна и отбрасывается по [watchedLayer]: слушатель
     * вызывается по числу подписок, а двойное «слой создан» будило бы
     * отложенную команду дважды. [watchedLayer] обнуляется вместе с `view`,
     * поэтому [reopen] подписывается на свой новый слой.
     */
    private fun watchSurfaceLayer(root: View?) {
        val layer = findSurfaceView(root) ?: return
        if (layer === watchedLayer) return
        try {
            layer.holder.addCallback(surfaceWatcher)
            watchedLayer = layer
        } catch (_: Throwable) {
            // Нет слушателя — не беда: команда уйдёт по потолку ожидания слоя.
        }
    }

    /**
     * Дать слою шанс появиться: спрятанный `TvView` не создаёт слой своего
     * внутреннего `SurfaceView` — видимость родителя здесь решающая.
     *
     * Только показать — уже половина дела: поверхность появляется на ближайшей
     * раскладке, и [surfaceWatcher] будит отложенную команду через один кадр.
     * Подписка обновляется до `requestLayout()`, а не после: раскладка — тот
     * самый момент, когда фреймворк дособирает `SurfaceView`, и опоздать с
     * слушателем значит пропустить `surfaceCreated`. Пока видеослой сознательно
     * спрятан (полёт игры, панель «О программе»), view не трогаем: ждать было
     * бы нечего, и команда ушла бы по потолку.
     */
    private fun attachSurfaceLayer() {
        val v = view ?: return
        if (videoHidden) return
        if (v.visibility != View.VISIBLE) {
            v.visibility = View.VISIBLE
            v.bringToFront()
        }
        watchSurfaceLayer(v)
        v.requestLayout()
        v.invalidate()
    }

    /** Слой прибыл — будим отложенную настройку, не дожидаясь потолка. */
    private fun onSurfaceReady() {
        val job = pendingTune ?: return
        handler.removeCallbacks(job)
        handler.post(job)
    }

    /**
     * Единственный выход команды в вендор: здесь создаётся сессия и здесь же
     * ставится признак того, что она открыта.
     *
     * `released = false` обязан стоять именно тут: [reset] отпускает сессию у
     * сервиса только для открытой. Без этого шага `reopen()` собирал новый
     * `TvView`, никогда не сообщив вендору о смерти прежней сессии, — а три
     * висящие сессии на опорном ТВ и есть верный способ убить вход.
     */
    private fun issueTune(inputId: String, channelUri: Uri?, label: String): String {
        val v = view ?: return "ОШИБКА · TvView не создан — настройка не отправлена"
        state = label
        lastTuneAt = SystemClock.uptimeMillis()
        v.visibility = if (videoHidden) View.INVISIBLE else View.VISIBLE
        if (!videoHidden) v.bringToFront()
        active = true
        released = false
        return try {
            v.tune(inputId, channelUri)
            if (silenceLocked) {
                // Новая сессия не наследует ноль: глушим её сразу.
                reassertSilence()
            }
            notifyChanged()
            "OK · TvView.$label" +
                    "\nожидаю onTuned/onVideoAvailable; состояние: $state"
        } catch (t: Throwable) {
            active = false
            state = "tune: ${describe(t)}"
            notifyChanged()
            fallback.onTuneFailed(inputId, channelUri, describe(t))
            "ОШИБКА · $state"
        }
    }

    private fun describeSubtitle(track: TvTrackInfo?): String {
        if (track == null) return "—"
        val language = languageLabel(activity, languageOf(track))
        if (language.isNotEmpty()) return language
        val description = descriptionOf(track)
        if (description.isNotEmpty()) return description
        return track.id ?: activity.getString(R.string.track_unnamed)
    }

    private fun ensureView() {
        if (view != null) return
        val tvView = TvView(activity)
        tvView.setBackgroundResource(R.drawable.app_background)
        tvView.setFocusable(false)
        tvView.setFocusableInTouchMode(false)
        tvView.setCallback(object : TvView.TvInputCallback() {
            override fun onConnectionFailed(failedInputId: String) {
                active = false
                state = "onConnectionFailed(${shortId(failedInputId)})"
                notifyChanged()
                fallback.onTuneFailed(failedInputId, channelUri,
                    "сервис входа отказал в сессии (onConnectionFailed)")
            }

            override fun onDisconnected(disconnectedId: String) {
                active = false
                state = "onDisconnected(${shortId(disconnectedId)})"
                notifyChanged()
            }

            override fun onChannelRetuned(tunedInputId: String, tunedUri: Uri) {
                channelUri = tunedUri
                state = "onChannelRetuned(${shortId(tunedInputId)})"
                notifyChanged()
                listener?.onChannelChanged(tunedUri)
            }

            override fun onTracksChanged(tracksInputId: String, list: List<TvTrackInfo>?) {
                tracks.clear()
                if (list != null) tracks.addAll(list)
                state = "onTracksChanged(${tracks.size})"
                for (track in tracks) {
                    if (track.type == TvTrackInfo.TYPE_AUDIO
                        && track.id != null && track.id == selectedAudioId
                    ) {
                        audioIndex = audioIndexOf(track)
                    }
                    if (hasFullAudioInfo(track)) streamDescribed = true
                }
                // Дорожки пришли — поток разобран: этим готовность и закрывается.
                if (!tracks.isEmpty()) tracksDescribed = true
                notifyChanged()
            }

            override fun onSignalStrengthUpdated(updatedInputId: String, strength: Int) {
                if (!active) return
                if (inputId != null && inputId != updatedInputId) return
                if (strength == signalStrength) return
                signalStrength = strength
                val now = SystemClock.uptimeMillis()
                val wait = SIGNAL_NOTIFY_MS - (now - signalNotifiedAt)
                handler.removeCallbacks(signalNotify)
                if (wait <= 0) {
                    signalNotifiedAt = now
                    notifyChanged()
                } else {
                    handler.postDelayed(signalNotify, wait)
                }
            }

            override fun onTrackSelected(selectedInputId: String, type: Int, trackId: String?) {
                if (type == TvTrackInfo.TYPE_AUDIO) selectedAudioId = trackId
                if (type == TvTrackInfo.TYPE_SUBTITLE) selectedSubtitleId = trackId
                notifyChanged()
            }

            override fun onVideoSizeChanged(sizedInputId: String, width: Int, height: Int) {
                videoState = "видео: ${width}x${height}"
                videoSize = "${width}x${height}"
                videoStatus = VIDEO_AVAILABLE
                videoUnavailableReason = -1
                videoSized = true
                notifyChanged()
            }

            override fun onVideoAvailable(availableInputId: String) {
                videoState = "видео: доступно"
                videoStatus = VIDEO_AVAILABLE
                videoUnavailableReason = -1
                videoAvailableCount++
                notifyChanged()
            }

            override fun onVideoUnavailable(unavailableInputId: String, reason: Int) {
                videoState = "видео: недоступно (${videoReason(reason)})"
                videoStatus = VIDEO_UNAVAILABLE
                videoUnavailableReason = reason
                notifyChanged()
            }

            override fun onContentAllowed(allowedInputId: String) {
                state = "контент разрешён"
                notifyChanged()
            }

            override fun onContentBlocked(blockedInputId: String, rating: TvContentRating) {
                state = "контент заблокирован: $rating"
                notifyChanged()
            }

            override fun onTimeShiftStatusChanged(shiftedInputId: String, status: Int) {
                timeShiftStatus = status
                state = "timeshift status=$status"
                notifyChanged()
            }
        })
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        // View создаётся открытым (если видеослой не спрятан сознательно): слой
        // внутреннего `SurfaceView` есть только у видимого view, поэтому `GONE`
        // на старте означал бы, что к первой команде тюнера слоя нет в помине.
        // Чёрного кадра при этом не появляется: экран канала (`ChannelStageView`)
        // — сосед по иерархии, добавлен после `liveBox` и пишет непрозрачный
        // фон, так что картинка открывается ровно тогда, когда её показывают.
        tvView.visibility = if (videoHidden) View.GONE else View.VISIBLE
        container.addView(tvView, 0, params)
        view = tvView
        // Слушатель вешается ПОСЛЕ добавления в иерархию и повторяется на
        // каждой раскладке. Фреймворк собирает внутренний `SurfaceView` не в
        // конструкторе `TvView`, поэтому единственная попытка до attach ничего
        // не находила и молчала: пробуждение не приходило вовсе, а настройка
        // уходила по потолку ожидания (замер 07.11.2026 на globe — первая
        // команда отдалась вендору на 558 мс позже, чем была готова).
        watchSurfaceLayer(tvView)
        tvView.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            watchSurfaceLayer(v)
        }
    }

    private fun audioIndexOf(want: TvTrackInfo): Int {
        var index = 0
        for (track in tracks) {
            if (track.type != TvTrackInfo.TYPE_AUDIO) continue
            if (track === want || (track.id != null && track.id == want.id)) return index
            index++
        }
        return -1
    }

    private fun countTracks(type: Int): Int {
        var n = 0
        for (track in tracks) {
            if (track.type == type) n++
        }
        return n
    }

    private fun notifyChanged() {
        if (silenceLocked) {
            enforceSilence()
        }
        listener?.onLiveChanged(liveLine())
    }

    /** Ноль через единственный метод громкости; без рекурсии. */
    private fun enforceSilence() {
        if (!silenceLocked || enforcingVolume) {
            return
        }
        enforcingVolume = true
        try {
            setRelativeVolume(0f)
        } finally {
            enforcingVolume = false
        }
    }

    private fun describe(t: Throwable?): String {
        if (t == null) return activity.getString(R.string.error_generic)
        val message = t.message
        return t.javaClass.simpleName + (if (message != null) ": $message" else "")
    }
}
