// MainActivityChannels.kt — разрешения, каналы, выбор, избранное, список
// Автор: SnowCat

package ru.vpro.android.livetv

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.drawable.StateListDrawable
import android.media.AudioManager
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.media.tv.TvRecordingClient
import android.media.tv.TvRecordingClient.RecordingCallback
import android.media.tv.TvTrackInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.Log
import android.util.Rational
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver.OnPreDrawListener
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import ru.vpro.android.livetv.ChannelFader.VolumeSink
import ru.vpro.android.livetv.FavouriteGroupsPanel.ProgramRef
import ru.vpro.android.livetv.FavouritePort.importFrom
import ru.vpro.android.livetv.LiveCache.EpgEntry
import ru.vpro.android.livetv.LiveTv.Companion.encodingOf
import ru.vpro.android.livetv.LiveTv.Companion.languageLabel
import ru.vpro.android.livetv.LiveTv.Companion.languageOf
import ru.vpro.android.livetv.LiveTv.Companion.shortId
import ru.vpro.android.livetv.ProgramTitleMatcher.matchesFavourite
import ru.vpro.android.livetv.ProgramTitleMatcher.normalizeProgramTitle
import ru.vpro.android.livetv.ProgramTitleMatcher.programSignature
import ru.vpro.android.livetv.ProgramTitleMatcher.programTitleMatches
import ru.vpro.android.livetv.QrDecoder.decode
import ru.vpro.android.livetv.QrEncoder.Companion.encode
import ru.vpro.android.livetv.ReminderBus.clearListener
import ru.vpro.android.livetv.ReminderBus.deliverPending
import ru.vpro.android.livetv.ReminderBus.setListener
import ru.vpro.android.livetv.ReminderScheduler.cancel
import ru.vpro.android.livetv.ReminderScheduler.schedule
import ru.vpro.android.livetv.ReminderScheduler.scheduleAll
import ru.vpro.android.livetv.ReminderStore.Reminder
import ru.vpro.android.livetv.TvApi.Program
import ru.vpro.android.livetv.TvApi.byId
import ru.vpro.android.livetv.TvApi.channels
import ru.vpro.android.livetv.TvApi.firstTuner
import ru.vpro.android.livetv.TvApi.inputs
import ru.vpro.android.livetv.TvApi.isTuner
import ru.vpro.android.livetv.TvApi.isTunerInput
import ru.vpro.android.livetv.TvApi.nz
import ru.vpro.android.livetv.TvApi.time
import ru.vpro.android.livetv.TvApi.vendorChannelPre
import ru.vpro.android.livetv.TvApi.vendorChannelStep
import ru.vpro.android.livetv.TvCompatibility.Companion.signalLevelSupported
import ru.vpro.android.livetv.TvCompatibility.Companion.snapshot
import ru.vpro.android.livetv.TvCompatibility.Companion.warm
import ru.vpro.android.livetv.TvCompatibility.Support
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.NetworkInterface
import java.util.Arrays
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min


internal fun MainActivity.hasChannelListings(): Boolean {
        if (Build.VERSION.SDK_INT < 23) {
            return false
        }
        if (listingsAvailable == null) {
            var forced = false
            // Отладочный ключ читаем только в debug: в магазинной сборке
            // лишний binder-вызов на пути к эфиру не нужен.
            if (this.isDebuggable) {
                try {
                    forced = Settings.Global.getInt(
                        getContentResolver(), MainActivity.NO_LISTINGS_KEY, 0
                    ) != 0
                } catch (ignored: Throwable) {
                    // ключа нет — обычный режим
                }
            }
            listingsAvailable = !forced
        }
        return listingsAvailable!!
    }

/**
 * Почему на главном экране нечего показывать: каналы есть, но ни один не
 * принадлежит тюнеру; каналов нет вовсе; или в устройстве нет входа тюнера.
 *
 * Порядок важен. Непустой список сам отвечает на вопрос про каналы, а «тюнер не
 * выяснен» трактуется как «каналов нет»: объявлять отсутствие тюнера по догадке
 * хуже, чем сказать, что каналы не найдены.
 */
internal fun MainActivity.emptyListProblem(): Int {
        if (channels.isNotEmpty()) {
            return MainActivity.PROBLEM_NO_TUNER_CHANNELS
        }
        return if (cache?.hasTunerInput() == false)
            MainActivity.PROBLEM_NO_TUNER
        else
            MainActivity.PROBLEM_NO_CHANNELS
}

/**
 * Список каналов доступен уже сейчас: версия API, системный ключ и выдача
 * разрешения. На запуске по этому признаку решается, можно ли отложить чтение
 * TIF до первого кадра картинки или запрос разрешения нужен сразу.
 */
internal fun MainActivity.canReadListings(): Boolean {
        if (Build.VERSION.SDK_INT < 23 || !hasChannelListings()) {
            return false
        }
        return checkSelfPermission(TvApi.PERMISSION_READ_TV_LISTINGS) ==
                PackageManager.PERMISSION_GRANTED
}

internal fun MainActivity.ensurePermissionAndStart() {
        if (Build.VERSION.SDK_INT < 23 || !hasChannelListings()) {
            scheduleStartupWithoutListings()
            return
        }
        if (checkSelfPermission(TvApi.PERMISSION_READ_TV_LISTINGS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            // Сначала показываем окно с фоном приложения, затем читаем каналы и
            // настраиваемся: создание TvView/настройка до первого кадра на этом ТВ
            // задерживали окно на ~2 секунды.
            scheduleStartupLoad()
            return
        }
        showMessage(getString(R.string.permission_requesting))
        try {
            requestPermissions(arrayOf<String>(TvApi.PERMISSION_READ_TV_LISTINGS), MainActivity.REQ_LISTINGS)
        } catch (e: RuntimeException) {
            showMessage(
                getString(
                    R.string.permission_request_failed,
                    e, getPackageName()
                )
            )
        }
    }

internal fun MainActivity.scheduleStartupLoad() {
        if (startupLoadRequested) {
            return
        }
        startupLoadRequested = true
        postAfterFirstFrame(object : Runnable {
            override fun run() {
                // Подписка — только после первого кадра: снимок кэша не должен
                // запускать настройку раньше окна.
                subscribeCache()
                // 1. Эфир: сохранённый канал мог настроиться сразу после
                //    первого кадра (bootAfterFirstFrame) — тогда повторной
                //    команды тюнеру нет, список лишь уточняет подписи.
                startSavedChannel()
                loadChannels()
                // 2. Всё остальное: избранное, панели, программа.
                ensureFavouritesLoaded()
                scheduleDeferredPanels()
            }
        })
    }

internal fun MainActivity.scheduleStartupWithoutListings() {
        if (startupLoadRequested) {
            return
        }
        startupLoadRequested = true
        postAfterFirstFrame(object : Runnable {
            override fun run() {
                startWithoutListings()
                scheduleDeferredPanels()
            }
        })
    }

internal fun MainActivity.postAfterFirstFrame(work: Runnable) {
        if (firstFrameDrawn) {
            handler.post(work)
            return
        }
        val decor = getWindow().getDecorView()
        decor.getViewTreeObserver().addOnPreDrawListener(
            object : OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    decor.getViewTreeObserver().removeOnPreDrawListener(this)
                    handler.post(work)
                    return true
                }
            })
    }

internal fun MainActivity.startWithoutListings() {
        // Сохранённый URI лежит в настройках и не требует ни списка каналов, ни
        // запроса к TIF: канал открывается сразу после первого кадра, как при
        // обычном старте. Прямая команда без URI — только запасной путь.
        if (startSavedChannel()) {
            return
        }
        val app = getApplicationContext()
        worker.execute(object : Runnable {
            override fun run() {
                var inputId: String? = null
                try {
                    val tuner = firstTuner(app)
                    if (tuner != null) {
                        inputId = tuner.getId()
                    }
                } catch (t: Throwable) {
                    Log.w(MainActivity.TAG, "входы TIF не прочитались: " + t)
                }
                val found = inputId
                handler.post(object : Runnable {
                    override fun run() {
                        tuneWithoutListings(found)
                    }
                })
            }
        })
    }

internal fun MainActivity.fastTuneFromPrefs(): Boolean {
        return tuneFromPrefs()
    }

/**
 * Команда тюнеру на запуске: сохранённый канал открывается до чтения списка.
 * Повторной настройки нет — активная сессия уже показывает эфир.
 */
internal fun MainActivity.startSavedChannel(): Boolean {
        if (live == null || destroyed || sessionSuspended) {
            return false
        }
        if (live!!.isActive()) {
            return true
        }
        return fastTuneFromPrefs()
    }

internal fun MainActivity.tuneFromPrefs(): Boolean {
        if (live == null || destroyed || sessionSuspended) {
            return false
        }
        val p = prefs()
        val input: String = p.getString(MainActivity.KEY_LAST_INPUT, "")!!
        val uriText: String = p.getString(MainActivity.KEY_LAST_URI, "")!!
        val id = p.getLong(MainActivity.KEY_CHANNEL_ID, -1L)
        if (TextUtils.isEmpty(input) || TextUtils.isEmpty(uriText) || id <= 0) {
            return false
        }
        // Список уже прочитан: не открываем канал, которого в нём больше нет
        // (провайдер пересканировал каналы) — обычный выбор найдёт живой.
        if (!channels.isEmpty() && tunerIndexById(id) < 0) {
            return false
        }
        val uri: Uri?
        try {
            uri = Uri.parse(uriText)
        } catch (ignored: Throwable) {
            return false
        }
        if (uri == null) {
            return false
        }
        val startedAt = SystemClock.uptimeMillis()
        val answer = live!!.tune(input, uri)
        Log.i(
            MainActivity.TAG, ("BOOT: быстрая настройка сохранённого канала → "
                    + answer.replace('\n', ' ') + " · "
                    + (SystemClock.uptimeMillis() - startedAt) + " мс · от старта процесса "
                    + processAgeMs() + " мс")
        )
        if (!answer.startsWith("OK")) {
            return false
        }
        lastTuneChannelId = id
        hideMessage()
        if (fader != null) {
            fader!!.ensureAudible()
        }
        // Если список уже применён, экран сразу получает настоящее имя канала.
        // Иначе — сохранённое имя и честное «настраиваю».
        val current = currentChannel()
        if (current != null) {
            // beginChannelSwitch сам ставит сторож зависшей настройки.
            beginChannelSwitch(current)
        } else {
            showStartupStage()
            // Список ещё не прочитан: имя канала неизвестно, но сторож нужен и
            // здесь — иначе запуск без списка остался бы без восстановления.
            startTuneStallWatch()
        }
        return true
    }

/**
 * Страховочный путь фоновой сборки (возврат в окно, старт без списка): та же
 * точка входа, что и после картинки, но с паузой — сначала канал.
 */
internal fun MainActivity.scheduleDeferredPanels() {
        if (panelsBuilt || deferredPanelsPosted) {
            return
        }
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!sessionSuspended && !destroyed) {
                    startBackgroundAfterPicture()
                }
            }
        }, MainActivity.AFTER_PICTURE_DEADLINE_MS)
    }

/**
 * Настройка там, где списка каналов нет — при старте и при возврате в окно.
 *
 * Порядок один для обоих случаев: сначала сохранённый URI (`fastTuneFromPrefs`
 * берёт вход и канал из настроек и TvContract не читает), а прямая команда без
 * URI остаётся только входам, которым он и не нужен — HDMI и композиту.
 *
 * Тюнеру без URI настройки нет: `TvView.tune(тюнер, null)` на опорном ТВ роняет
 * сервис эфира (вендорский NPE в `onTimeShiftPlay`), поэтому такая команда не
 * уходит вообще, а [LiveTv.tune] отвечает отказом. Раньше этот путь становился
 * вечным «канал не включается» без причины; теперь зритель видит тот же экран
 * канала с подписью «нет доступа к списку», а не чёрный фон.
 */
internal fun MainActivity.tuneWithoutListings(inputId: String?) {
        if (inputId != null) {
            blindInputId = inputId
        }
        if (startSavedChannel()) {
            return
        }
        val session = live ?: return
        if (inputId == null) {
            showListingsUnavailable()
            return
        }
        val answer = session.tune(inputId, null)
        Log.i(
            MainActivity.TAG, "BOOT: настройка входа без URI → "
                    + answer.replace('\n', ' ')
        )
        if (!answer.startsWith("OK")) {
            showListingsUnavailable()
            return
        }
        // Прямая настройка идёт мимо общего пути: полный уровень выставляем здесь.
        if (fader != null) {
            fader!!.ensureAudible()
        }
        // Слепой режим — тот же отказ возможен: команда принята, а видео нет.
        startTuneStallWatch()
    }

internal fun MainActivity.showListingsUnavailable() {
        // Список каналов закрыт (Android 5.x или нет разрешения): показываем тот
        // же экран канала с причиной, а не плашку на пустом фоне.
        showStageProblem(MainActivity.PROBLEM_NO_ACCESS)
    }

internal fun MainActivity.loadChannels() {
        // Стенд съёмки: список подкладывается демонстрационный. В эмуляторе
        // Android TV провайдера каналов нет вовсе, и обычное чтение вернуло бы
        // пустой список с экраном причины.
        if (shootStand != null && shootStand!!.injectChannels(this)) {
            return
        }
        if (channelsLoading) {
            return
        }
        // Снимок общего кэша уже может содержать каналы: показываем их сразу,
        // а провайдера перечитываем в фоне на случай пересканирования.
        if (channels.isEmpty() && cache != null && cache!!.hasChannels()) {
            applyChannelSnapshot()
        }
        channelsLoading = true
        val app = getApplicationContext()
        val pkg = getPackageName()
        worker.execute(object : Runnable {
            override fun run() {
                val startedAt = SystemClock.uptimeMillis()
                val loaded: MutableList<TvApi.Channel> = ArrayList<TvApi.Channel>()
                val tunerIds: MutableSet<String> = HashSet<String>()
                var error: String? = null
                // Наличие входа тюнера вообще: по нему главный экран отличает
                // «тюнера нет» от «каналов нет». null — перечисление упало.
                var tunerPresent: Boolean? = null
                // Один запрос списка входов на весь разбор: и набор тюнерных
                // входов, и их возможности читаются одним проходом. Раньше входы
                // перечислялись дважды (второй раз — только за возможностями),
                // то есть лишний binder-вызов к TIF на каждом запуске.
                try {
                    for (info in inputs(app)) {
                        if (!isTuner(info)) {
                            continue
                        }
                        tunerIds.add(info.getId())
                        var canRecord = false
                        var tuners = -1
                        try {
                            canRecord = Build.VERSION.SDK_INT >= 23 && info.canRecord()
                            if (Build.VERSION.SDK_INT >= 28) {
                                tuners = info.getTunerCount()
                            }
                        } catch (ignored: Throwable) {
                            // вендорский API мог быть урезан
                        }
                        Log.i(
                            MainActivity.TAG, ("вход " + info.getId() + ": canRecord=" + canRecord
                                    + ", tunerCount=" + tuners)
                        )
                    }
                    // Перечисление удалось: пустой набор означает, что в
                    // устройстве нет ни одного входа тюнера.
                    tunerPresent = !tunerIds.isEmpty()
                } catch (ignored: Throwable) {
                    // входы не прочитались — isTuner сходит в TIF по одному
                }
                try {
                    val all: List<TvApi.Channel> = channels(app, null)
                    if (all != null) {
                        loaded.addAll(all)
                    }
                } catch (e: SecurityException) {
                    error = app.getString(R.string.permission_missing, e.message, pkg)
                } catch (e: RuntimeException) {
                    error = app.getString(R.string.error_tvcontract, e)
                }
                // Тюнерные индексы считаются здесь же: если список входов не
                // прочитался, проверка уйдёт в TIF по каналу — тоже в фоне.
                val tunerIdx: MutableList<Int> = ArrayList<Int>()
                for (i in loaded.indices) {
                    val channel = loaded.get(i)
                    if (channel.inputId == null || channel.inputId.isEmpty()) {
                        continue
                    }
                    val tuner = if (!tunerIds.isEmpty())
                        tunerIds.contains(channel.inputId)
                    else
                        isTunerInput(app, channel.inputId)
                    if (tuner) {
                        tunerIdx.add(i)
                    }
                }
                val failure = error
                val elapsed = SystemClock.uptimeMillis() - startedAt
                val byInput: MutableMap<String?, Int?> = LinkedHashMap<String?, Int?>()
                for (channel in loaded) {
                    val key = if (channel.inputId == null || channel.inputId.isEmpty())
                        "—"
                    else
                        channel.inputId
                    val count = byInput.get(key)
                    byInput.put(key, if (count == null) 1 else count + 1)
                }
                Log.i(
                    MainActivity.TAG, ("каналы прочитаны из TIF: " + loaded.size
                            + ", тюнерных " + tunerIdx.size
                            + " · за " + elapsed + " мс (фон), по входам: " + byInput)
                )
                if (MainActivity.isDebuggable(this@loadChannels)) {
                    val streams = StringBuilder()
                    for (channel in loaded) {
                        if (channel.inputId == null
                            || !channel.inputId.endsWith("/HW0")
                        ) {
                            continue
                        }
                        if (streams.length > 0) {
                            streams.append(", ")
                        }
                        streams.append(channel.number)
                            .append('=').append(channel.transportStreamId)
                    }
                    Log.i(MainActivity.TAG, "TIF: мультиплексы каналов: " + streams)
                }
                handler.post(object : Runnable {
                    override fun run() {
                        channelsLoading = false
                        // Признак тюнера нужен и на экране проблемы, и в
                        // диагностике: публикуем до любых ранних выходов.
                        cache!!.setTunerInputPresent(tunerPresent)
                        // Тюнерный вход есть, а каналов тюнера провайдер не отдал:
                        // на этом телевизоре так выглядит гонка запуска — вход
                        // ещё не перечислился, и провайдер ответил только чужими
                        // строками. Это не приговор: один повтор чтения через
                        // мгновение возвращает полный список. Раньше такой ответ
                        // объявлялся «нет каналов тюнера» и висел до перезапуска.
                        val retry = failure == null
                            && StartupChannels.needsRetry(
                                tunerIdx.size, tunerPresent, channelsRetried)
                        if (retry) {
                            channelsRetried = true
                            Log.w(
                                MainActivity.TAG,
                                ("каналов тюнера нет, хотя вход есть: повтор чтения через "
                                        + MainActivity.TIF_RETRY_MS + " мс")
                            )
                            handler.postDelayed(object : Runnable {
                                override fun run() {
                                    if (!destroyed && !sessionSuspended) {
                                        loadChannels()
                                    }
                                }
                            }, MainActivity.TIF_RETRY_MS)
                        }
                        // С этого мгновения снимок каналов — ответ провайдера,
                        // а не диск: только теперь «каналов нет» можно показывать.
                        if (failure == null && !retry) {
                            channelsFromProvider = true
                        }
                        if (destroyed) {
                            // Экран уже закрыт, но кэш процесса должен получить
                            // свежий список: следующий запуск откроется быстрее.
                            if (failure == null) {
                                cache!!.setChannels(loaded, tunerIds, tunerIdx)
                            }
                            return
                        }
                        if (failure != null) {
                            listRequested = false
                            showMessage(failure)
                            return
                        }
                        // Публикация в общий кэш: подписчик применит снимок и
                        // запустит настройку ровно один раз.
                        cache!!.setChannels(loaded, tunerIds, tunerIdx)
                        if (channels.isEmpty() && cache!!.hasChannels()) {
                            applyChannelSnapshot()
                        }
                        if (!cache!!.hasChannels() && !retry) {
                            // Провайдер ответил, но каналов нет: показываем
                            // оформленную причину вместо пустого экрана. Пока
                            // ждём повтор чтения, причина не объявляется.
                            listRequested = false
                            showStageProblem(emptyListProblem())
                        }
                    }
                })
            }
        })
    }

internal fun MainActivity.startAutoTune() {
        val tuneDelay = tuneDelayMs()
        if (tuneDelay > 0) {
            Log.i(MainActivity.TAG, "BOOT: настройка отложена на " + tuneDelay + " мс (диагностика)")
            handler.postDelayed(object : Runnable {
                override fun run() {
                    autoTune()
                }
            }, tuneDelay)
        } else {
            autoTune()
        }
    }

internal fun MainActivity.tuneDelayMs(): Long {
        // Диагностическая задержка существует только в debug: в релизе
        // настройка канала не делает binder-вызов перед стартом эфира.
        if (!this.isDebuggable) {
            return 0
        }
        try {
            val value = Settings.Global.getInt(getContentResolver(), MainActivity.TUNE_DELAY_KEY, 0)
            if (value >= 0 && value <= 15000) {
                return value.toLong()
            }
        } catch (ignored: Throwable) {
            // ключа нет
        }
        return 0
    }

internal fun MainActivity.autoTune() {
        val saved = prefs().getLong(MainActivity.KEY_CHANNEL_ID, -1L)
        var start = -1
        if (saved >= 0) {
            for (i in channels.indices) {
                val channel = channels.get(i)
                if (channel.id == saved && isTuner(channel)) {
                    start = i
                    break
                }
            }
        }
        if (start < 0) {
            start = firstPlayable(0, 1)
        }
        if (start < 0) {
            // Ни одного тюнерного канала нет: причина зависит от того, есть ли
            // каналы вовсе и есть ли в устройстве тюнер.
            showStageProblem(
                if (channels.isEmpty()) emptyListProblem()
                else MainActivity.PROBLEM_NO_TUNER_CHANNELS
            )
            return
        }
        var index = start
        for (i in channels.indices) {
            if (tuneAt(index)) {
                return
            }
            index = (index + 1) % channels.size
        }
        showStageProblem(MainActivity.PROBLEM_TUNE_FAILED)
    }

internal fun MainActivity.firstPlayable(from: Int, delta: Int): Int {
        val n = channels.size
        if (n == 0) {
            return -1
        }
        var index = from
        for (step in 0..<n) {
            if (index < 0 || index >= n) {
                index = (index % n + n) % n
            }
            if (isTuner(channels.get(index))) {
                return index
            }
            index += delta
        }
        return -1
    }

/**
 * Настройка канала по позиции в общем списке.
 *
 * `force = true` нужен путям восстановления эфира (возврат с экрана
 * «О программе», гибель сессии): там перестройка того же канала обязательна,
 * даже если он считается идущим. Обычный выбор из панели, поиска, пульта или
 * набора номера дубликат не настраивает.
 */
internal fun MainActivity.tuneAt(index: Int, force: Boolean = false): Boolean {
        cancelDigits()
        hideChip()
        if (index < 0 || index >= channels.size) {
            return false
        }
        val channel = channels.get(index)
        if (!isTuner(channel)) {
            return false
        }
        if (!force && isChannelOnAir(index)) {
            // Дубликат настройки: канал уже идёт в эфире. Повторный tune только
            // оборвал бы картинку и уронил звук, а зритель просил закрыть
            // диалог. Успех возвращаем, чтобы панель сама закрылась.
            Log.i(
                MainActivity.TAG, ("настройка пропущена: " + MainActivity.channelLabel(channel)
                        + " уже в эфире")
            )
            return true
        }
        if (crossfadePending) {
            cancelCrossfade()
        }
        val crossfade = crossfadeReadyFor(index)
        if (crossfade) {
            // Старый звук продолжает теневая сессия HW1, новый появится на HW0.
            crossfadePending = true
            crossfadeRampRunning = false
            shadowLive!!.setRelativeVolume(1f)
            live!!.setRelativeVolume(0f)
            handler.removeCallbacks(fadeInFallback)
            handler.removeCallbacks(crossfadeFallback)
            handler.postDelayed(crossfadeFallback, MainActivity.SWITCH_AUDIO_FALLBACK_MS + 1000L)
            Log.i(MainActivity.TAG, "XFADE: старый звук в теневой сессии, новый ждёт сигнала")
        } else if (fader != null && live != null && live!!.isActive()) {
            // Мгновенная тишина вместо паузы: картинка и плашка не ждут звук.
            fader!!.silenceNow()
            if (fader!!.isAwaitingIn()) {
                Log.i(
                    MainActivity.TAG, ("звук: тишина на время переключения, затем нарастание "
                            + debugAudioFadeMs + " мс")
                )
            }
        }
        return performTune(index)
    }

/**
 * Идёт ли канал с этой позиции в эфире прямо сейчас: тот же индекс, живая
 * сессия на том же URI, готовый сигнал (для радио — аудиодорожка).
 */
internal fun MainActivity.isChannelOnAir(index: Int): Boolean {
        if (index < 0 || index != currentIndex) {
            return false
        }
        val session = live ?: return false
        if (!session.isActive()) {
            return false
        }
        val channel = channels.get(index)
        // Тюнер мог перестроиться сам (вендорский CH±): чужой URI — не «этот же»
        // канал, настройку пропускаем только когда сессия показывает именно его.
        val tuned = session.currentChannelUri()
        if (tuned != null && channel.uri() != null && tuned != channel.uri()) {
            return false
        }
        // «Уже работает» = картинка у видеоканала и дорожка у радиоканала.
        // Без сигнала канал считается не в эфире: повторный tune остаётся
        // способом восстановления.
        return if (isAudioChannel(channel))
            session.count(TvTrackInfo.TYPE_AUDIO) > 0
        else
            isVideoReady
    }

/**
 * Ручная перенастройка текущего канала — всё, что может сделать приложение
 * против расхождения артикуляции и голоса.
 *
 * Демукс транспортного потока, декодирование и сверку временны́х меток аудио- и
 * видеопотоков выполняет вендорский `TvInputService`: у [android.media.tv.TvView]
 * нет публичного API ни для измерения смещения, ни для задержки звука эфира.
 * Сдвинуть звук внутри приложения нельзя, но можно пересобрать конвейер
 * настройки — новый tune заново выравнивает оба потока по времени эфира.
 *
 * Действие именно настраивает тот же канал заново (`force = true`), а не
 * перезапускает сессию: на опорном ТВ `TvView.reset()` вне состояния «сигнал
 * мёртв» роняет сервис входа MTK (`IllegalStateException: Device already
 * released`, затем `onConnectionFailed`). Пересозданием сессии занимается
 * [MainActivity.tuneStallRecovery], и только когда сигнала действительно нет.
 */
internal fun MainActivity.resyncCurrentChannel(): Boolean {
        val channel = currentChannel() ?: return false
        if (currentIndex < 0 || live == null || !isTuner(channel)) {
            return false
        }
        Log.i(
            MainActivity.TAG,
            "RESYNC: перенастраиваю " + MainActivity.channelLabel(channel)
        )
        hideInfo()
        showChip(getString(R.string.resync_started))
        return tuneAt(currentIndex, true)
    }

internal fun MainActivity.performTune(index: Int): Boolean {
        if (index < 0 || index >= channels.size) {
            return false
        }
        val channel = channels.get(index)
        // Стенд съёмки: канал показывается подготовленным кадром, команды
        // тюнеру не уходит — в эмуляторе её принимать некому.
        if (shootStand != null && shootStand!!.tune(this, index)) {
            return true
        }
        if (!isTuner(channel)) {
            return false
        }
        val label: String = MainActivity.Companion.channelLabel(channel)
        val tuneStartedAt = SystemClock.uptimeMillis()
        val answer = live!!.tune(channel.inputId, channel.uri())
        Log.i(
            MainActivity.TAG, ("tune " + label + " → " + answer.replace('\n', ' ')
                    + " · " + (SystemClock.uptimeMillis() - tuneStartedAt) + " мс")
        )
        if (!answer.startsWith("OK")) {
            Log.w(MainActivity.TAG, "tune failed: " + label + " · " + answer.replace('\n', ' '))
            cancelCrossfade()
            if (fader != null) {
                fader!!.restore()
            }
            return false
        }
        // Новая сессия могла не унаследовать уровень, выставленный до настройки.
        if (crossfadePending) {
            if (live != null) {
                live!!.setRelativeVolume(0f)
            }
        } else if (fader != null && fader!!.isAwaitingIn()) {
            fader!!.silenceNow()
            handler.removeCallbacks(fadeInFallback)
            handler.postDelayed(fadeInFallback, MainActivity.SWITCH_AUDIO_FALLBACK_MS)
        } else if (fader != null) {
            // Обычная настройка: уровень полный. Заодно снимает возможный ноль,
            // оставшийся от процесса, убитого посреди тишины.
            fader!!.ensureAudible()
        }
        if (currentIndex >= 0 && currentIndex != index) {
            prevIndex = currentIndex
        }
        currentIndex = index
        lastTuneChannelId = channel.id
        // Удачная настройка закрывает историю отказов: и бюджет повторов, и
        // счётчик мёртвого входа начинают с нуля — иначе следующий разовый
        // сбой получил бы уже израсходованный бюджет.
        reconnectAttempts = 0
        tunerStrikes = 0
        // Сохраняем всё, что нужно для мгновенного старта в следующий раз:
        // вход и URI позволяют настроиться до чтения списка TvProvider.
        val saved = prefs().edit()
            .putLong(MainActivity.KEY_CHANNEL_ID, channel.id)
            .putString(MainActivity.KEY_LAST_INPUT, if (channel.inputId == null) "" else channel.inputId)
            .putString(
                MainActivity.KEY_LAST_URI,
                if (channel.uri() == null) "" else channel.uri().toString()
            )
            .putString(MainActivity.KEY_LAST_NUMBER, if (channel.number == null) "" else channel.number)
            .putString(MainActivity.KEY_LAST_NAME, if (channel.name == null) "" else channel.name)
        saved.apply()
        hideMessage()
        if (listOpen && favouritesOnly && favouritesPendingRefresh) {
            // Канал переключили — отложенное удаление из избранного применяем.
            favouritesPendingRefresh = false
            rebuildListIndexes()
            clampListSelection()
            updateListHeader()
        }
        if (listAdapter != null) {
            listAdapter!!.notifyDataSetChanged()
        }
        // Открытый список идёт за эфиром: клавиши каналов работают и с ним.
        followListSelection()
        // Панель информации готовим скрыто: INFO покажет её без сборки.
        refreshInfo()
        beginChannelSwitch(channel)
        if (!crossfadePending) {
            scheduleShadowPrewarm(channel)
        }
        return true
    }

internal fun MainActivity.cancelChannelFade() {
        handler.removeCallbacks(fadeInFallback)
        if (fader != null) {
            fader!!.restore()
        }
    }

internal fun MainActivity.fadeInIfSignalReady() {
        if (crossfadePending) {
            startCrossfadeRamp()
            return
        }
        if (fader == null || !fader!!.isAwaitingIn() || live == null) {
            return
        }
        val ready = live!!.count(TvTrackInfo.TYPE_AUDIO) > 0
                || live!!.videoStatus() == LiveTv.VIDEO_AVAILABLE
        if (!ready) {
            return
        }
        handler.removeCallbacks(fadeInFallback)
        if (fader!!.fadeIn()) {
            Log.i(MainActivity.TAG, "звук: сигнал есть — плавно возвращаю громкость")
        }
    }

internal fun MainActivity.switchBy(delta: Int) {
        if (navigationIndexes.isEmpty()) {
            if (channels.isEmpty()) {
                loadChannels()
            } else {
                showMessage(getString(R.string.no_channel_this_direction))
            }
            return
        }
        val favouritesOnlySwitch = tunerFavouriteCount() > 0
        val n = navigationIndexes.size
        var position = navigationIndexes.indexOf(currentIndex)
        for (step in 0..<n) {
            if (position < 0) {
                position = if (delta > 0) 0 else n - 1
            } else {
                position = (position + delta + n) % n
            }
            val index = navigationIndexes.get(position)!!
            if (index == currentIndex || !isSwitchTarget(index, favouritesOnlySwitch)) {
                continue
            }
            if (tuneAt(index)) {
                return
            }
        }
        showMessage(getString(R.string.no_channel_this_direction))
    }

internal fun MainActivity.isSwitchTarget(index: Int, favouritesOnlySwitch: Boolean): Boolean {
        val channel = channels.get(index)
        if (!isTuner(channel)) {
            return false
        }
        return !favouritesOnlySwitch || isFavourite(channel)
    }

internal fun MainActivity.tunePrevious() {
        if (prevIndex < 0 || prevIndex >= channels.size || !isTuner(channels.get(prevIndex))) {
            showChip(getString(R.string.no_previous_channel))
            return
        }
        tuneAt(prevIndex)
    }

internal fun MainActivity.neighbourTunerIndex(delta: Int): Int {
        val n = navigationIndexes.size
        if (n == 0 || currentIndex < 0) {
            return -1
        }
        val favouritesOnlySwitch = tunerFavouriteCount() > 0
        var position = navigationIndexes.indexOf(currentIndex)
        for (step in 0..<n) {
            if (position < 0) {
                position = if (delta > 0) 0 else n - 1
            } else {
                position = ((position + delta) % n + n) % n
            }
            val index = navigationIndexes.get(position)!!
            if (isSwitchTarget(index, favouritesOnlySwitch)) {
                return index
            }
        }
        return -1
    }

internal fun MainActivity.jumpToNumber(typed: String) {
        // Номер сверяется как число: провайдер ведёт нули как хочет, а зритель
        // набирает «05». Прежнее посимвольное сравнение не находило канал «5»
        // и печатал «Канал не найден» на существующий канал.
        for (i in channels.indices) {
            val channel = channels.get(i)
            if (ChannelNumber.matches(typed, channel.number) && isTuner(channel)) {
                if (tuneAt(i) && listOpen) {
                    closeChannelList()
                }
                return
            }
        }
        showMessage(getString(R.string.channel_not_found, typed))
    }

internal fun MainActivity.isTuner(channel: TvApi.Channel?): Boolean {
        if (channel == null || channel.inputId == null || channel.inputId.isEmpty()) {
            return false
        }
        if (!tunerInputIds.isEmpty()) {
            return tunerInputIds.contains(channel.inputId)
        }
        return isTunerInput(this, channel.inputId)
    }

internal fun MainActivity.prefs(): SharedPreferences {
        return getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
    }

/**
 * Избранное: единственный владелец личных отметок, состава и активности групп.
 * Сам класс ничего не знает о TvApi — здесь только мост от панелей к нему.
 */
internal fun MainActivity.favouriteState(): Favourites {
    var current = favourites
    if (current == null) {
        current = Favourites.get(this)
        favourites = current
    }
    return current
}

/** Отметки читаются при первом обращении: старт канала они не задерживает.  */
internal fun MainActivity.ensureFavouritesLoaded() {
    val state = favouriteState()
    // Подписываем MainActivity на изменения избранного: любой экран, показывающий
    // звёзды, обновится автоматически — не нужно помнить о вызове refreshOpenWindows().
    state.addListener(this)
}

internal fun MainActivity.groupPanelOpen(): Boolean {
    return favouriteGroupsPanel != null && favouriteGroupsPanel!!.isOpen()
}

/** Есть ли за чем следить: избранные передачи — личные или из активных групп.  */
internal fun MainActivity.hasProgramFavouritesWatch(): Boolean {
    return favouriteState().hasProgramsWatch()
}

/** Все избранные названия передач; индексы сравнения живут в фасаде.  */
internal fun MainActivity.favouriteTitles(): List<FavouriteTitle> {
    return favouriteState().favouriteProgramTitles()
}

/**
 * Значок избранного один на всё приложение: «личная» и «групповая» избранность
 * ничем не различаются, поэтому двойной звезды в интерфейсе больше нет.
 * Неизбранное показывается тонкой серой ☆ — место под избранное заметно,
 * но не отвлекает внимание.
 */
internal fun favouriteMark(favourite: Boolean): String {
    return if (favourite) Favourites.STAR else Favourites.HOLLOW_STAR
}

/** Цвет значка: золотая ★ у избранного, нейтрально-серая ☆ у выключенного. */
internal fun favouriteMarkColor(favourite: Boolean): Int {
    return if (favourite) MainActivity.COLOR_FAV else MainActivity.COLOR_FAV_DIM
}

internal fun MainActivity.favouriteMarkForChannel(channel: TvApi.Channel?): String {
    return favouriteMark(isFavourite(channel))
}

internal fun MainActivity.favouriteMarkForProgram(title: String?): String {
    return favouriteMark(isFavouriteProgram(title))
}

/** Избрана ли передача: личная отметка или передача активной группы.  */
internal fun MainActivity.isFavouriteProgram(title: String?): Boolean {
    return favouriteState().isProgramFavourite(title)
}

/** Личная звезда канала — без групп: для чипа ★/☆ на экране канала.  */
internal fun MainActivity.isPersonalFavourite(channel: TvApi.Channel?): Boolean {
    return favouriteState().isPersonalChannel(channel?.id?.toString())
}

internal fun MainActivity.favouriteTitleOf(title: String?): FavouriteTitle {
    val value = title ?: ""
    for (favourite in favouriteTitles()) {
        if (favourite.title == value) {
            return favourite
        }
    }
    return FavouriteTitle(value)
}

internal fun MainActivity.programTitleText(title: String?): CharSequence {
        val value = if (title == null) "" else title
        val favourite = isFavouriteProgram(value)
        val mark = favouriteMark(favourite)
        val text = SpannableStringBuilder(mark + " ")
        text.setSpan(
            ForegroundColorSpan(favouriteMarkColor(favourite)), 0, mark.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.append(value)
        return text
    }

internal fun MainActivity.toggleFavouriteProgram(program: Program?) {
        if (program == null || TextUtils.isEmpty(program.title)) {
            showChip(getString(R.string.favourite_program_no_title))
            return
        }
        toggleFavouriteProgramTitle(program.title)
    }

internal fun MainActivity.toggleFavouriteProgramTitle(rawTitle: String?) {
        if (TextUtils.isEmpty(rawTitle)) {
            showChip(getString(R.string.favourite_program_no_title))
            return
        }
        val title = rawTitle!!.trim { it <= ' ' }
        // Личная звезда — по сигнатуре названия; группа остаётся отдельным
        // контейнером: снятие личной звезды не убирает передачу из группы.
        val added = favouriteState().togglePersonalProgram(
            programSignature(title), title
        )
        // Снятие и повторная звезда по этой передаче должны объявить её идущий
        // показ заново, а чужие показы остаются отмечаемыми: прежнее `clear()`
        // убирало весь реестр, и показ, о котором человек уже знал, предлагался
        // вторично на том же тике слежения.
        ReminderStore.get(this).forgetShown(programSignature(title))
        showChip(
            getString(
                if (added)
                    R.string.favourite_program_added
                else
                    R.string.favourite_program_removed,
                MainActivity.shortProgramTitle(title)
            )
        )
        Log.i(
            MainActivity.TAG, ("избранная передача: " + title + " → " + added
                    + " (всего " + favouriteState().personalProgramsSnapshot().size + ")")
        )
        if (scheduleOpen) {
            if (scheduleFilter == MainActivity.SCHEDULE_FILTER_ALL) {
                refreshAllScheduleRows()
            } else {
                refreshScheduleRows()
            }
        }
        // Полная пересборка панели: строки перестраиваются сразу, даже если
        // панель открыта. Связка с телефоном меняет избранное удалённо —
        // отложенное обновление («строки не пересобираем до закрытия»)
        // оставляло снятую передачу видимой в открытой панели.
        favouritePanelPendingRefresh = false
        if (panelsBuilt) {
            refreshFavouriteProgramsPanel()
        }
        if (stageShown) {
            updateChannelStage()
        }
        handler.removeCallbacks(favouriteWatchTick)
        handler.postDelayed(favouriteWatchTick, 1500)
    }

internal fun MainActivity.scheduleFavouriteCheck() {
        if (!hasProgramFavouritesWatch() || anyWindowOpen()) {
            return
        }
        handler.removeCallbacks(favouriteCheckNow)
        handler.postDelayed(favouriteCheckNow, 250)
    }

internal fun MainActivity.checkFavouritePrograms() {
        // Под любым открытым окном слежение встаёт: автопереключение и плашка с
        // обещанием «OK — смотреть» не должны спорить с панелью.
        if (!hasProgramFavouritesWatch() || anyWindowOpen()) {
            return
        }
        if (sessionSuspended || live == null || !live!!.isActive() || digits.length > 0) {
            return
        }
        if (favouriteCheckRunning) {
            return
        }
        // Снимок для фона: сами списки передач после публикации не меняются,
        // поэтому достаточно ссылок, построенных на главном потоке.
        val favourites: MutableList<FavouriteTitle> =
            ArrayList<FavouriteTitle>(favouriteTitles())
        val snapshot: MutableList<ChannelPrograms> = ArrayList<ChannelPrograms>()
        for (i in tunerIndexes.indices) {
            val channelIndex = tunerIndexes.get(i)
            val channel = channels.get(channelIndex)
            val entry = cache!!.epg(channel.id)
            if (entry == null) {
                requestEpg(channel.id, false)
                continue
            }
            snapshot.add(ChannelPrograms(channelIndex, channel, entry.programs))
        }
        if (snapshot.isEmpty()) {
            return
        }
        favouriteCheckRunning = true
        val nowMs = System.currentTimeMillis()
        aux.execute(object : Runnable {
            override fun run() {
                val matches: MutableList<FavouriteMatch> = ArrayList<FavouriteMatch>()
                for (i in snapshot.indices) {
                    val item = snapshot.get(i)
                    val now: Program? = MainActivity.Companion.nowProgram(item.programs, nowMs)
                    if (now == null || !matchesFavourite(now.title, favourites)) {
                        continue
                    }
                    matches.add(
                        FavouriteMatch(
                            item.channelIndex, item.channel, now,
                            ReminderOnce.key(item.channel.id, programSignature(now.title),
                                    now.startMs)
                        )
                    )
                }
                handler.post(object : Runnable {
                    override fun run() {
                        favouriteCheckRunning = false
                        applyFavouriteMatches(matches)
                    }
                })
            }
        })
    }

internal fun MainActivity.applyFavouriteMatches(matches: MutableList<FavouriteMatch>) {
        if (sessionSuspended || live == null || !live!!.isActive() || digits.length > 0
            || anyWindowOpen() || matches.isEmpty()
        ) {
            return
        }
        val notifyOnly = settings == null || settings!!.remindersEnabled()
        // Реестр объявленных показов живёт на диске: показ, о котором человек уже
        // узнал, не всплывёт ни после перезапуска приложения, ни после смены
        // звезды у другой передачи. Прежнее множество жило в памяти процесса и
        // очищалось целиком, поэтому идущий фильм предлагался снова и снова.
        val store = ReminderStore.get(this)
        val shown = store.shownShowings()
        var shownChanged = false
        var watchingFavourite = false
        var candidate: FavouriteMatch? = null
        for (i in matches.indices) {
            val match = matches.get(i)
            val signature = programSignature(match.program.title)
            if (ReminderOnce.shown(
                    shown, match.channel.id, signature, match.program.startMs
                )
            ) {
                continue
            }
            if (match.channelIndex == currentIndex) {
                // Эту передачу смотрим: предлагать нечего, показ закрыт.
                ReminderOnce.mark(
                    shown, match.channel.id, signature,
                    match.program.startMs, match.program.endMs
                )
                shownChanged = true
                watchingFavourite = true
                continue
            }
            if (!notifyOnly) {
                // Автопереключение: все показы считаются обработанными сразу,
                // иначе следующий тик утащил бы с уже выбранного канала.
                ReminderOnce.mark(
                    shown, match.channel.id, signature,
                    match.program.startMs, match.program.endMs
                )
                shownChanged = true
            }
            if (candidate == null) {
                candidate = match
            }
        }
        if (watchingFavourite) {
            if (shownChanged) store.putShownShowings(shown)
            return
        }
        val target = candidate ?: run {
            if (shownChanged) store.putShownShowings(shown)
            return
        }
        if (notifyOnly) {
            // Напоминания включены: эфир не трогаем — висящая плашка говорит о
            // начале передачи, а переход делает OK. Остальные совпадения остаются
            // неотмеченными: их предложит следующий тик, когда плашка уйдёт.
            ReminderOnce.mark(
                shown, target.channel.id, programSignature(target.program.title),
                target.program.startMs, target.program.endMs
            )
            store.putShownShowings(shown)
            val title = MainActivity.shortProgramTitle(target.program.title)
            val label = MainActivity.Companion.channelLabel(target.channel)
            showSwitchOffer(target.channelIndex,
                getString(R.string.favourite_program_notice, title, label),
                MainActivity.REMINDER_NOTICE_MS)
            announceProgramme(title)
            Log.i(
                MainActivity.TAG, ("избранная передача началась: " + title + " · " + label
                        + " · напоминание, зовём по OK")
            )
            return
        }
        if (tuneAt(target.channelIndex)) {
            announceProgramme(MainActivity.shortProgramTitle(target.program.title))
            showChip(
                getString(
                    R.string.favourite_program_switch,
                    MainActivity.shortProgramTitle(target.program.title),
                    MainActivity.Companion.channelLabel(target.channel)
                )
            )
            // Автопереключение тоже отметило показы — с них не нужно повторного
            // предложения после перезапуска процесса.
            store.putShownShowings(shown)
            Log.i(
                MainActivity.TAG, ("избранная передача началась: " + target.program.title
                        + " · " + MainActivity.Companion.channelLabel(target.channel)
                        + " · " + time(target.program.startMs))
            )
        }
    }

    /**
     * Плашка с предложением перехода: OK на главном экране настроит
     * `channelIndex`. Предложение живёт ровно пока плашка — `showChip` и
     * `hideChip` его сбрасывают, поэтому устаревший переход не сработает.
     */
internal fun MainActivity.showSwitchOffer(channelIndex: Int, text: String, durationMs: Long) {
        showChip(text, durationMs)
        // Без панели плашку показать нечем: иначе OK переключал бы канал
        // по невидимому обещанию.
        if (chipView != null) {
            favouriteOfferIndex = channelIndex
        }
    }

internal fun MainActivity.isFavourite(channel: TvApi.Channel?): Boolean {
        // Канал избран: личная звезда либо участие в активной группе.
        return channel != null &&
                favouriteState().isChannelFavourite(channel.id.toString())
    }

internal fun MainActivity.tunerFavouriteCount(): Int {
        var count = 0
        for (index in navigationIndexes) {
            if (isFavourite(channels.get(index!!))) {
                count++
            }
        }
        return count
    }

internal fun MainActivity.toggleFavourite(channel: TvApi.Channel?) {
        if (channel == null) {
            return
        }
        // Группа — отдельный контейнер: снятие личной звезды не убирает канал
        // из группы и не меняет его избранность через активную группу.
        val added = favouriteState().togglePersonalChannel(channel.id.toString())
        showChip(
            getString(
                if (added) R.string.favourite_added else R.string.favourite_removed,
                MainActivity.channelLabel(channel)
            )
        )
        Log.i(
            MainActivity.TAG, ("избранное: " + MainActivity.channelLabel(channel) + " → " + added
                    + " (всего " + tunerFavouriteCount() + ")")
        )
        if (listOpen) {
            // Полный пересбор списка: и в обычном режиме, и в фильтре
            // «только избранные». Связка с телефоном меняет избранное удалённо —
            // отложенное обновление («строка остаётся до переключения канала»)
            // оставляло снятую звезду видимой в открытом списке.
            favouritesPendingRefresh = false
            rebuildListIndexes()
            clampListSelection()
            updateListHeader()
            listAdapter!!.notifyDataSetChanged()
        }
        // Звезда видна и в скрыто подготовленной панели информации.
        refreshInfo()
        if (stageShown) {
            updateChannelStage()
        }
    }

internal fun MainActivity.toggleFavouriteOfSelection() {
        if (listIndexes.isEmpty()) {
            if (favouritesOnly) {
                showChip(getString(R.string.list_no_favourites_hint))
                setFavouritesFilter(false)
            }
            return
        }
        if (listSelected < 0 || listSelected >= listIndexes.size) {
            return
        }
        toggleFavourite(channels.get(listIndexes.get(listSelected)!!))
    }

internal fun MainActivity.toggleFavouriteOfCurrent() {
        if (currentIndex < 0 || currentIndex >= channels.size) {
            showChip(getString(R.string.channel_not_selected))
            return
        }
        toggleFavourite(channels.get(currentIndex))
    }

internal fun MainActivity.requestListEpg() {
        for (i in tunerIndexes.indices) {
            requestEpg(channels.get(tunerIndexes.get(i)).id, false)
        }
    }

internal fun MainActivity.channelProgramLine(channel: TvApi.Channel?, nowMs: Long): CharSequence? {
        if (channel == null) {
            return ""
        }
        val entry = cache!!.epg(channel.id)
        if (entry == null) {
            // Нет данных — вторую строку не показываем; идёт только загрузка.
            return if (cache!!.isEpgLoading(channel.id))
                getString(R.string.schedule_loading)
            else
                ""
        }
        val now: Program? = MainActivity.Companion.nowProgram(entry.programs, nowMs)
        if (now != null && !TextUtils.isEmpty(now.title)) {
            return withProgramStar(now.title + " · " + countdownText(now, nowMs), now.title)
        }
        val next: Program? = MainActivity.Companion.nextProgram(entry.programs, nowMs)
        if (next != null && !TextUtils.isEmpty(next.title)) {
            return withProgramStar(
                (getString(R.string.schedule_next) + ": " + next.title
                        + " · " + countdownText(next, nowMs)), next.title
            )
        }
        return ""
    }

internal fun MainActivity.withProgramStar(line: String?, programTitle: String?): CharSequence? {
        val favourite = isFavouriteProgram(programTitle)
        val mark = favouriteMark(favourite)
        val text = SpannableStringBuilder(mark + " ")
        text.setSpan(
            ForegroundColorSpan(favouriteMarkColor(favourite)), 0, mark.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.append(line)
        return text
    }

internal fun MainActivity.channelTitleText(name: String?, favourite: Boolean): CharSequence? {
        val text = SpannableStringBuilder(name)
        appendFavouriteMark(text, favouriteMark(favourite))
        return text
    }

/** Заголовок канала со знаком избранного: ★ у избранного, пустая ☆ у остальных. */
internal fun MainActivity.channelTitleText(name: String?, channel: TvApi.Channel?): CharSequence? {
        val text = SpannableStringBuilder(name)
        appendFavouriteMark(text, favouriteMarkForChannel(channel))
        return text
    }

/** Знак избранного после названия: золотая ★ или тонкая серая пустая ☆. */
internal fun MainActivity.appendFavouriteMark(text: SpannableStringBuilder, mark: String) {
        val start = text.length
        text.append(" ").append(mark)
        text.setSpan(
            ForegroundColorSpan(
                if (mark == Favourites.STAR) MainActivity.COLOR_FAV else MainActivity.COLOR_FAV_DIM
            ),
            start, text.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }

internal fun MainActivity.refreshFavouriteProgramsPanel() {
        if (favouriteProgramRows == null) {
            return
        }
        if (favouriteProgramsOpen && favouritePanelPendingRefresh) {
            // Пока в панели есть неприменённое на вид изменение звёзд, строки
            // остаются на месте: пользователь должен закрыть окно сам.
            return
        }
        val nowMs = System.currentTimeMillis()
        favouritePrewarmed = false
        val keepTitle = if (favouritePanelSelected >= 0
            && favouritePanelSelected < favouritePanelItems.size
        )
            favouritePanelItems.get(favouritePanelSelected).title
        else
            null
        val keepAdd = favouritePanelSelected >= favouritePanelItems.size

        val items = buildFavouritePanelItems(nowMs)
        favouritePanelItems.clear()
        favouritePanelItems.addAll(items)

        var currentIndex = -1
        for (i in items.indices) {
            if (items.get(i).current) {
                currentIndex = i
                break
            }
        }
        var select = -1
        if (!favouritePanelUserNavigated) {
            select = currentIndex
        } else if (keepAdd) {
            select = items.size
        } else if (keepTitle != null) {
            for (i in items.indices) {
                if (keepTitle == items.get(i).title) {
                    select = i
                    break
                }
            }
        }
        if (select < 0) {
            select = if (currentIndex >= 0) currentIndex else 0
        }
        favouritePanelSelected = max(0, min(items.size, select))

        favouriteProgramRows!!.removeAllViews()
        favouritePanelRowViews.clear()
        if (items.isEmpty()) {
            val empty = TextView(this)
            empty.setText(R.string.favourites_panel_empty)
            empty.setTextColor(MainActivity.COLOR_MUTED)
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            empty.setGravity(Gravity.CENTER)
            empty.setLineSpacing(dp(4).toFloat(), 1f)
            empty.setPadding(dp(12), dp(28), dp(12), dp(28))
            favouriteProgramRows!!.addView(
                empty, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        } else {
            for (i in items.indices) {
                val index = i
                val row = buildFavouriteProgramRow(items.get(i), nowMs)
                row.setOnClickListener(object : View.OnClickListener {
                    override fun onClick(v: View?) {
                        favouritePanelSelected = index
                        favouritePanelUserNavigated = true
                        applyFavouritePanelSelection()
                        scrollFavouritePanelSelection()
                    }
                })
                val rowParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                rowParams.topMargin = dp(4)
                favouriteProgramRows!!.addView(row, rowParams)
                favouritePanelRowViews.add(row)
            }
        }
        applyFavouritePanelSelection()
        scrollFavouritePanelSelection()
        favouritePanelBuiltAt = SystemClock.uptimeMillis()
        if (!favouriteProgramsOpen) {
            handler.removeCallbacks(prewarmPanels)
            handler.postDelayed(prewarmPanels, 180)
        }
    }

internal fun MainActivity.buildFavouritePanelItems(nowMs: Long): MutableList<FavouriteProgramItem> {
        val items: MutableList<FavouriteProgramItem> = ArrayList<FavouriteProgramItem>()
        val channel = currentChannel()
        var currentNow: Program? = null
        if (channel != null) {
            val entry = cache!!.epg(channel.id)
            if (entry != null) {
                currentNow = MainActivity.Companion.nowProgram(entry.programs, nowMs)
            }
        }
        val currentIsFavourite = currentNow != null
                && isFavouriteProgram(currentNow.title)
        if (currentNow != null && !currentIsFavourite) {
            items.add(
                FavouriteProgramItem(
                    currentNow.title, channel!!, currentNow,
                    true, true, true
                )
            )
        }
        for (favourite in favouriteTitles()) {
            val title = favourite.title
            val occurrence = findProgramOccurrence(title, nowMs)
            val isCurrent = currentNow != null
                    && programTitleMatches(currentNow.title, favourite)
            val itemChannel = if (isCurrent)
                channel
            else
                if (occurrence == null) null else occurrence.channel
            val itemProgram = if (isCurrent)
                currentNow
            else
                if (occurrence == null) null else occurrence.program
            val itemNow = isCurrent || (occurrence != null && occurrence.now)
            items.add(
                FavouriteProgramItem(
                    // Без ближайшего показа строка остаётся: у неё снимается
                    // отметка. Пустые канал и передача — нормальное состояние,
                    // а не ошибка.
                    title, itemChannel, itemProgram,
                    itemNow, false, isCurrent
                )
            )
        }
        return items
    }

internal fun MainActivity.updateFavouritePanelStars() {
        var i = 0
        while (i < favouritePanelRowViews.size
            && i < favouritePanelItems.size
        ) {
            applyFavouritePanelStar(
                favouritePanelRowViews.get(i),
                favouritePanelItems.get(i)
            )
            i++
        }
    }

internal fun MainActivity.applyFavouritePanelStar(row: View?, item: FavouriteProgramItem?) {
        if (item == null || (row !is LinearLayout) || row.getChildCount() == 0) {
            return
        }
        val first = row.getChildAt(0)
        if (first !is TextView) {
            return
        }
        val favourite = isFavouriteProgram(item.title)
        val name = first
        name.setText(favouriteProgramHeading(favourite, item.title))
        name.setTextColor(if (favourite) MainActivity.COLOR_INK else MainActivity.COLOR_MUTED)
    }

/** Строка панели передач: тонкая серая ☆ — не избрана, золотая ★ — избрана. */
internal fun MainActivity.favouriteProgramHeading(favourite: Boolean, title: String?): CharSequence {
        val mark = if (favourite) Favourites.STAR else Favourites.HOLLOW_STAR
        val heading = SpannableStringBuilder(mark + " ")
        heading.setSpan(
            ForegroundColorSpan(favouriteMarkColor(favourite)), 0, mark.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        if (!favourite) {
            // Выключенный знак меньше и светлее обычного текста — намёк,
            // а не акцент.
            heading.setSpan(
                RelativeSizeSpan(0.78f), 0, mark.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        heading.append(if (title == null) "" else title)
        return heading
    }

/** Перерисовать все места со знаком избранного после изменения групп. */
internal fun MainActivity.refreshFavouritePanels() {
        updateFavouritePanelStars()
        if (favouriteProgramsOpen) {
            handler.post(refreshFavouritePrograms)
        }
        if (listOpen && listAdapter != null) {
            rebuildListIndexes()
            clampListSelection()
            updateListHeader()
            listAdapter!!.notifyDataSetChanged()
        }
        if (scheduleOpen && epgGrid != null) {
            epgGrid!!.refresh()
        }
        if (infoVisible) {
            refreshInfo()
        }
        if (stageShown) {
            updateChannelStage()
        }
    }

internal fun MainActivity.applyFavouritePanelSelection() {
        for (i in favouritePanelRowViews.indices) {
            val selected = i == favouritePanelSelected
            val current = i < favouritePanelItems.size
                    && favouritePanelItems.get(i).current
            favouritePanelRowViews.get(i)!!.setBackground(
                if (selected)
                    plate(UiTokens.SELECTED_SOFT, dp(10))
                else
                    if (current) plate(UiTokens.CURRENT_SOFT, dp(10)) else null
            )
        }
        if (favouritePanelAddView != null) {
            favouritePanelAddView!!.setBackground(
                plate(
                    if (favouritePanelSelected >= favouritePanelItems.size)
                        UiTokens.CURRENT_BAR
                    else
                        UiTokens.ACCENT_SOFT, dp(12)
                )
            )
        }
    }

internal fun MainActivity.scrollFavouritePanelSelection() {
        if (favouriteProgramsScroll == null) {
            return
        }
        val selected = favouritePanelSelected
        // Строки могли только что появиться: ждём раскладку, иначе getTop()==0.
        favouriteProgramsScroll!!.postDelayed(object : Runnable {
            override fun run() {
                if (selected >= 0 && selected < favouritePanelRowViews.size) {
                    scrollRowToCenter(
                        favouriteProgramsScroll,
                        favouritePanelRowViews.get(selected), false
                    )
                } else {
                    favouriteProgramsScroll!!.fullScroll(View.FOCUS_DOWN)
                }
            }
        }, 50)
    }

internal fun MainActivity.moveFavouritePanelSelection(delta: Int) {
        favouritePanelUserNavigated = true
        val max = favouritePanelItems.size
        val next = max(0, min(max, favouritePanelSelected + delta))
        if (next == favouritePanelSelected) {
            return
        }
        favouritePanelSelected = next
        applyFavouritePanelSelection()
        scrollFavouritePanelSelection()
    }

internal fun MainActivity.activateFavouritePanelSelection() {
        if (favouritePanelSelected >= favouritePanelItems.size) {
            openProgramPickerFromFavourites()
            return
        }
        val item = favouritePanelItems.get(favouritePanelSelected)
        favouritePanelUserNavigated = true
        if (item.current) {
            // Короткое OK на текущей передаче звезду больше не меняет: её канал
            // уже в эфире, панель закрывается. Отметку ставит и снимает долгое OK
            // — оно проводится как нажатие клавиши Favorite.
            closeFavouriteProgramsPanel()
            return
        }
        if (item.channel == null) {
            showChip(getString(R.string.favourites_panel_none))
            return
        }
        val channelIndex = channelIndexOf(item.channel)
        if (channelIndex < 0) {
            showChip(getString(R.string.favourites_panel_none))
            return
        }
        // Другая передача: OK — «посмотреть», а не снять избранное. Канал
        // переключается, окно закрывается.
        if (channelIndex != currentIndex && !tuneAt(channelIndex)) {
            showChip(
                getString(
                    R.string.error_tune_failed,
                    MainActivity.channelLabel(item.channel)
                )
            )
            return
        }
        closeFavouriteProgramsPanel()
    }

internal fun MainActivity.toggleFavouriteOfPanelSelection() {
        if (favouritePanelSelected >= favouritePanelItems.size) {
            return
        }
        favouritePanelUserNavigated = true
        toggleFavouriteProgramTitle(
            favouritePanelItems.get(favouritePanelSelected).title
        )
    }

internal fun MainActivity.findProgramOccurrence(favouriteTitle: String?, nowMs: Long): ProgramOccurrence? {
        val favourite = favouriteTitleOf(favouriteTitle)
        var bestNext: ProgramOccurrence? = null
        for (i in tunerIndexes.indices) {
            val channel = channels.get(tunerIndexes.get(i))
            val entry = cache!!.epg(channel.id)
            if (entry == null) {
                continue
            }
            val now: Program? = MainActivity.Companion.nowProgram(entry.programs, nowMs)
            if (now != null && programTitleMatches(now.title, favourite)) {
                return ProgramOccurrence(channel, now, true)
            }
            for (program in entry.programs) {
                if (program.startMs <= nowMs
                    || !programTitleMatches(program.title, favourite)
                ) {
                    continue
                }
                if (bestNext == null || program.startMs < bestNext.program.startMs) {
                    bestNext = ProgramOccurrence(channel, program, false)
                }
                break
            }
        }
        return bestNext
    }

internal fun MainActivity.buildFavouriteProgramRow(item: FavouriteProgramItem, nowMs: Long): View {
        val row = LinearLayout(this)
        row.setOrientation(LinearLayout.VERTICAL)
        row.setPadding(dp(10), dp(8), dp(10), dp(8))

        val favourite = isFavouriteProgram(item.title)
        val name = TextView(this)
        name.setText(favouriteProgramHeading(favourite, item.title))
        name.setTextColor(if (favourite) MainActivity.COLOR_INK else MainActivity.COLOR_MUTED)
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        name.setMaxLines(2)
        name.setEllipsize(TextUtils.TruncateAt.END)
        row.addView(
            name, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val meta = TextView(this)
        meta.setTextColor(MainActivity.COLOR_DIM)
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        meta.setSingleLine(true)
        meta.setEllipsize(TextUtils.TruncateAt.END)
        if (item.channel == null || item.program == null) {
            meta.setText(R.string.favourites_panel_none)
        } else if (item.current || item.now) {
            val line = SpannableStringBuilder()
            line.append(getString(R.string.favourites_panel_now)).append(" · ")
                .append(MainActivity.channelListName(item.channel))
            appendFavouriteMark(line, favouriteMarkForChannel(item.channel))
            line.append(" · ").append(countdownText(item.program, nowMs))
            meta.setText(line)
        } else {
            val line = SpannableStringBuilder()
            line.append(getString(R.string.favourites_panel_next)).append(" · ")
                .append(time(item.program.startMs)).append(" · ")
                .append(MainActivity.channelListName(item.channel))
            appendFavouriteMark(line, favouriteMarkForChannel(item.channel))
            meta.setText(line)
        }
        val metaParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        metaParams.topMargin = dp(3)
        row.addView(meta, metaParams)

        return row
    }

internal fun MainActivity.openChannelList() {
        val openedAt = SystemClock.uptimeMillis()
        cancelDigits()
        if (scheduleOpen) {
            closeSchedule()
        }
        if (favouriteProgramsOpen) {
            closeFavouriteProgramsPanel()
        }
        hideInfoNow()
        ensureFavouritesLoaded()
        if (channels.isEmpty()) {
            // Каналы читаются в фоне: панель откроется сразу, как они доедут.
            loadChannels()
            listRequested = true
            showChip(getString(R.string.list_loading))
            return
        }
        if (tunerIndexes.isEmpty()) {
            // Списка нет, потому что нет тюнерных каналов: вместо плашки поверх
            // пустого фона подтверждаем причину тем же экраном — он и есть ответ
            // на нажатие MENU.
            showStageProblem(emptyListProblem())
            return
        }
        ensurePanelsBuilt()
        hideInfoNow()
        favouritesPendingRefresh = false
        rebuildListIndexes()
        if (listIndexes.isEmpty() && !favouritesOnly) {
            showMessage(getString(R.string.list_empty))
            return
        }
        listSelected = max(0, listPositionOf(currentIndex))
        listAdapter!!.notifyDataSetChanged()
        updateListHeader()
        listPanel!!.setVisibility(View.VISIBLE)
        listPanel!!.bringToFront()
        listOpen = true
        scrollListToSelection()
        requestListEpg()
        handler.removeCallbacks(listEpgTick)
        handler.postDelayed(listEpgTick, MainActivity.EPG_TTL_MS)
        handler.removeCallbacks(refreshListPrograms)
        handler.postDelayed(refreshListPrograms, 250)
        hideChip()
        maybeSaveUiSnapshot()
        Log.i(
            MainActivity.TAG, ("список каналов открыт: " + listIndexes.size
                    + (if (favouritesOnly) " (только избранные)" else "")
                    + ", выбран " + (if (listIndexes.isEmpty())
                "—"
            else
                listChannel(listSelected)!!.number)
                    + " · " + (SystemClock.uptimeMillis() - openedAt) + " мс")
        )
    }

internal fun MainActivity.closeChannelList() {
        listPanel!!.setVisibility(View.GONE)
        listOpen = false
        favouritesPendingRefresh = false
        handler.removeCallbacks(listEpgTick)
        handler.removeCallbacks(refreshListPrograms)
        handler.removeCallbacks(favouriteWatchTick)
        handler.postDelayed(favouriteWatchTick, 700)
        Log.i(MainActivity.TAG, "список каналов закрыт")
    }

internal fun MainActivity.showFavouriteProgramsPanel() {
        val openedAt = SystemClock.uptimeMillis()
        ensurePanelsBuilt()
        ensureFavouritesLoaded()
        cancelDigits()
        hideChip()
        if (scheduleOpen) {
            closeSchedule()
        }
        if (listOpen) {
            closeChannelList()
        }
        hideInfoNow()
        favouriteProgramsOpen = true
        favouritePanelUserNavigated = false
        favouritePanelSelected = 0
        favouritePanelPendingRefresh = false
        showRightTab(0)
        // Готовая панель показывается сразу, а свежесть догоняет фоновым
        // пересбором: первый «вправо» не ждёт обхода всех каналов.
        val panelReady = favouritePanelBuiltAt > 0
        if (!panelReady) {
            refreshFavouriteProgramsPanel()
        }
        requestListEpg()
        favouriteProgramsPanel!!.setVisibility(View.VISIBLE)
        favouriteProgramsPanel!!.bringToFront()
        favouriteProgramsPanel!!.setAlpha(0f)
        favouriteProgramsPanel!!.setTranslationX(dp(18).toFloat())
        favouriteProgramsPanel!!.animate().alpha(1f).translationX(0f)
            .setDuration(170).start()
        if (panelReady) {
            handler.removeCallbacks(refreshFavouritePrograms)
            handler.postDelayed(refreshFavouritePrograms, 150)
        }
        handler.removeCallbacks(favouriteProgramsTick)
        handler.postDelayed(favouriteProgramsTick, MainActivity.EPG_TTL_MS)
        maybeSaveUiSnapshot()
        Log.i(
            MainActivity.TAG, ("правая панель передач открыта: "
                    + favouriteState().favouriteProgramTitles().size
                    + " · " + (SystemClock.uptimeMillis() - openedAt) + " мс")
        )
    }

internal fun MainActivity.closeFavouriteProgramsPanel() {
        if (!favouriteProgramsOpen) {
            return
        }
        returnToRightSettings = false
        returnToSettingsAfterDiagnostics = false
        favouriteProgramsOpen = false
        if (favouriteProgramsPanel != null) {
            favouriteProgramsPanel!!.setVisibility(View.GONE)
        }
        // Отложенные изменения звёзд применяем только сейчас: пользователь
        // уже не видит строк, и снятая передача может исчезнуть из списка.
        if (favouritePanelPendingRefresh) {
            favouritePanelPendingRefresh = false
            refreshFavouriteProgramsPanel()
        }
        handler.removeCallbacks(favouriteProgramsTick)
        handler.removeCallbacks(refreshFavouritePrograms)
        handler.removeCallbacks(favouriteWatchTick)
        handler.postDelayed(favouriteWatchTick, 700)
        Log.i(MainActivity.TAG, "правая панель передач закрыта")
    }

internal fun MainActivity.handleFavouriteProgramsKey(keyCode: Int, repeatCount: Int): Boolean {
        if (rightTab == 1) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                showRightTab(0)
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                closeFavouriteProgramsPanel()
                return true
            }
            if (rightSettingsView != null
                && rightSettingsView!!.handleKey(keyCode, repeatCount)
            ) {
                return true
            }
            return false
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (repeatCount == 0) {
                closeFavouriteProgramsPanel()
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (repeatCount == 0) {
                showRightTab(1)
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
            || keyCode == KeyEvent.KEYCODE_ENTER
        ) {
            // OK: «смотреть» — включить канал выбранной передачи и закрыть
            // панель. Звезду ставит и снимает долгое OK (клавиша Favorite).
            activateFavouritePanelSelection()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_GREEN || keyCode == KeyEvent.KEYCODE_BOOKMARK || keyCode == KeyEvent.KEYCODE_STAR) {
            // ★: звезда выбранной передачи, панель не закрывается.
            toggleFavouriteOfPanelSelection()
            return true
        }
        if (MainActivity.isGuideKey(keyCode)) {
            // GUIDE из избранного ведёт в программу передач — как и с пульта
            // на главном экране.
            closeFavouriteProgramsPanel()
            openSchedule()
            return true
        }
        if (MainActivity.isChannelListKey(keyCode)) {
            closeFavouriteProgramsPanel()
            openChannelList()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_INFO) {
            closeFavouriteProgramsPanel()
            showInfo()
            return true
        }
        // Клавиши каналов переключают эфир, выбор в панели листают стрелки.
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            moveFavouritePanelSelection(-1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            moveFavouritePanelSelection(+1)
            return true
        }
        // Панель модальная: остальные клавиши не уходят на главный экран.
        return true
    }

internal fun MainActivity.openProgramPickerFromFavourites() {
        closeFavouriteProgramsPanel()
        scheduleFilter = MainActivity.SCHEDULE_FILTER_GRID
        scheduleSelected = -1
        openSchedule()
    }
