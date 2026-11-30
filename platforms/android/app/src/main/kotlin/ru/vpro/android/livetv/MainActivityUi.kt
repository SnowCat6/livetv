// MainActivityUi.kt — UI, аудиокроссфейд, мультивью, кэш, прогрев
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


/**
 * Слой эфира: контейнер, в который попадает TvView. Собирается первым — без
 * него тюнер не запустить, поэтому плашек и панелей здесь нет.
 */
internal fun MainActivity.buildUi() {
        if (liveBox != null || rootView == null) {
            return
        }
        liveBox = FrameLayout(this)
        rootView!!.addView(
            liveBox, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
}

/**
 * Плашки поверх эфира: экран подготовки канала, чип и сообщения. Собираются
 * после команды тюнеру: они нужны зрителю, но настройку не задерживают.
 */
internal fun MainActivity.buildStageOverlays() {
        if (rootView == null || stageView != null) {
            return
        }
        // Каркас мультивью/кроссфейда сюда не входит: он нужен только при
        // вызове соответствующих режимов, а его коробки и подписи стоили
        // лишних миллисекунд перед первым кадром канала.
        val stageStartedAt = SystemClock.uptimeMillis()
        buildHudOverlays()
        Log.i(
            MainActivity.TAG, ("BOOT: экран состояния собран за "
                    + (SystemClock.uptimeMillis() - stageStartedAt) + " мс")
        )
}

/**
 * Страховочный срок фоновой загрузки: ставится на запуске сразу после того,
 * как тюнер получил команду.
 */
internal fun MainActivity.scheduleAfterPicture() {
        handler.removeCallbacks(backgroundDeadline)
        handler.postDelayed(backgroundDeadline, MainActivity.AFTER_PICTURE_DEADLINE_MS)
}

/**
 * Фоновая загрузка после картинки: панели, профиль совместимости, будильники
 * напоминаний и прогрев «О программе». Ни одна из этих задач не нужна для
 * текущего канала, поэтому до картинки их нет: тюнер не делит ни главный
 * поток, ни ядра с диалогами. Вызывается при первом скрытии экрана
 * подготовки и по страховочному сроку.
 */
internal fun MainActivity.startBackgroundAfterPicture() {
        if (afterPictureStarted || destroyed || gameBootPriority) {
            return
        }
        if (!booted) {
            // Запуск ещё не завершён: вернёмся к этому по страховочному сроку.
            scheduleAfterPicture()
            return
        }
        afterPictureStarted = true
        // Список каналов, программа и избранное: чтения TIF — binder-вызовы в
        // том же процессе, что вендорский тюнер. До картинки они отнимали у
        // него секунды, теперь идут только после неё и в фоне.
        ensurePermissionAndStart()
        // Панели — шагами по главному потоку: первый показ не считает раскладку.
        beginPanelsPrewarm()
        val app = getApplicationContext()
        // Профиль устройства и будильники напоминаний — параллельно, на разных
        // ядрах: оба читают только систему и главному потоку не нужны.
        worker.execute(object : Runnable {
            override fun run() {
                val startedAt = SystemClock.uptimeMillis()
                warm(app)
                Log.i(
                    MainActivity.TAG, ("совместимость: профиль собран за "
                            + (SystemClock.uptimeMillis() - startedAt) + " мс")
                )
            }
        })
        worker.execute(object : Runnable {
            override fun run() {
                scheduleAll(app)
            }
        })
        // Программа остальных каналов — после первой картинки и в фоне.
        if (bulkPrefetchRequested) {
            requestBulkPrefetch()
        }
        Log.i(
            MainActivity.TAG, ("BOOT: фоновые задачи запущены · от старта процесса "
                    + processAgeMs() + " мс")
        )
}

/** Скрытая сборка панелей шагами: повторный вызов не начинает вторую ветку.  */
internal fun MainActivity.beginPanelsPrewarm() {
        if (panelsBuilt || deferredPanelsPosted || rootView == null) {
            return
        }
        deferredPanelsPosted = true
        prewarmPanelsAsync()
}

/**
 * Коробки второго слоя: тень для кроссфейда и половина экрана мультивью с
 * подписями. Создаются лениво — при первом запросе режима, не на пути старта.
 */
internal fun MainActivity.ensureMultiviewScaffolding() {
        val root = rootView ?: return
        if (shadowBox == null) {
            shadowBox = FrameLayout(this)
            shadowBox!!.setBackgroundColor(UiTokens.TRANSPARENT)
            val shadowParams = FrameLayout.LayoutParams(dp(2), dp(2))
            root.addView(shadowBox, shadowParams)
        }
        if (multiBox != null) {
            return
        }
        multiBox = FrameLayout(this)
        multiBox!!.setBackgroundResource(R.drawable.app_background)
        multiBox!!.setVisibility(View.GONE)
        root.addView(
            multiBox, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        multiPrimaryLabel = multiLabel()
        val primaryLabelParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        )
        primaryLabelParams.leftMargin = dp(22)
        primaryLabelParams.bottomMargin = dp(18)
        liveBox!!.addView(multiPrimaryLabel, primaryLabelParams)
        multiSecondaryLabel = multiLabel()
        val secondaryLabelParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START
        )
        secondaryLabelParams.leftMargin = dp(22)
        secondaryLabelParams.bottomMargin = dp(18)
        multiBox!!.addView(multiSecondaryLabel, secondaryLabelParams)
        multiPrimaryLabel!!.setVisibility(View.GONE)
        multiSecondaryLabel!!.setVisibility(View.GONE)
    }

internal fun MainActivity.buildHudOverlays() {
        var stepAt = SystemClock.uptimeMillis()
        stageView = ChannelStageView(this)
        Log.i(MainActivity.TAG, "BOOT: [профиль] ChannelStageView() за " + (SystemClock.uptimeMillis() - stepAt) + " мс")
        
        stageView!!.setReduceMotion(settings != null && settings!!.reduceMotion())
        stageView!!.setVisibility(View.GONE)
        rootView!!.addView(
            stageView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        stepAt = SystemClock.uptimeMillis()
        chipView = TextView(this)
        chipView!!.setTextColor(MainActivity.COLOR_INK)
        chipView!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        chipView!!.setPadding(dp(22), dp(11), dp(22), dp(11))
        chipView!!.setBackground(plate(UiTokens.CHIP_BG, dp(14)))
        chipView!!.setVisibility(View.GONE)
        val chipParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        )
        chipParams.rightMargin = dp(48)
        chipParams.bottomMargin = dp(40)
        rootView!!.addView(chipView, chipParams)
        Log.i(MainActivity.TAG, "BOOT: [профиль] chipView за " + (SystemClock.uptimeMillis() - stepAt) + " мс")

        stepAt = SystemClock.uptimeMillis()
        messageView = TextView(this)
        messageView!!.setTextColor(Color.WHITE)
        messageView!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        messageView!!.setPadding(dp(32), dp(24), dp(32), dp(24))
        messageView!!.setBackground(plate(UiTokens.MESSAGE_BG, dp(16)))
        messageView!!.setGravity(Gravity.CENTER)
        messageView!!.setVisibility(View.GONE)
        val messageParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        messageParams.leftMargin = dp(48)
        messageParams.rightMargin = dp(48)
        rootView!!.addView(messageView, messageParams)
        Log.i(MainActivity.TAG, "BOOT: [профиль] messageView за " + (SystemClock.uptimeMillis() - stepAt) + " мс")
    }

internal fun MainActivity.multiLabel(): TextView {
        val view = TextView(this)
        view.setTextColor(MainActivity.COLOR_MUTED)
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        view.setTypeface(view.getTypeface(), Typeface.BOLD)
        view.setPadding(dp(12), dp(7), dp(12), dp(7))
        view.setBackground(plate(UiTokens.CHIP_BG, dp(12)))
        return view
    }

internal fun MainActivity.showStartupStage() {
        if (stageView == null) {
            return
        }
        if (stageProblemShown) {
            // Причина уже на экране и она информативнее «настраиваю»: экран
            // загрузки вернулся бы к пустому фону после своего затухания.
            return
        }
        val firstShow = !stageShown
        startupLoading = true
        stageVideoMode = true
        val p = prefs()
        val number: String = p.getString(MainActivity.KEY_LAST_NUMBER, "")!!
        var name: String = p.getString(MainActivity.KEY_LAST_NAME, "")!!
        if (TextUtils.isEmpty(name)) {
            name = getString(R.string.app_name)
        }
        setStartupStageContent(number, name)
        stageView!!.setAlpha(1f)
        stageView!!.setVisibility(View.VISIBLE)
        if (!stageShown) {
            stageShown = true
            // Запуск без прогресса: экран показывает последний канал статично,
            // без бегущего кольца. Анимация вернётся при обычном переключении.
        }
        if (firstShow) {
            Log.i(
                MainActivity.TAG, ("BOOT: экран загрузки канала показан · от старта процесса "
                        + processAgeMs() + " мс")
            )
        }
    }

internal fun MainActivity.processAgeMs(): Long {
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                return SystemClock.uptimeMillis() - Process.getStartUptimeMillis()
            } catch (ignored: Throwable) {
                // вендорская прошивка могла урезать метод
            }
        }
        return SystemClock.uptimeMillis() - bootStartedAt
    }

/** Подписи экрана проблемы: заголовок, причина, что делать, строка и знак. */
internal class ProblemTexts(
    val title: String,
    val detail: String,
    val action: String,
    val note: String,
    val badge: String
)

/**
 * Подписи по причине пустого экрана. Причина берётся из состояния тюнера и
 * списка каналов, а не из текста исключения: зрителю нужен понятный ответ,
 * почему эфира нет, а не имя класса ошибки.
 */
internal fun MainActivity.problemTexts(kind: Int, detail: String?): ProblemTexts {
    when (kind) {
        MainActivity.PROBLEM_NO_TUNER -> return ProblemTexts(
            getString(R.string.problem_no_tuner_title),
            detail ?: getString(R.string.problem_no_tuner_detail),
            getString(R.string.problem_no_tuner_action),
            getString(R.string.problem_no_tuner_note),
            getString(R.string.problem_no_tuner_badge)
        )
        MainActivity.PROBLEM_NO_CHANNELS -> return ProblemTexts(
            getString(R.string.problem_no_channels_title),
            detail ?: getString(R.string.problem_no_channels_detail),
            getString(R.string.problem_no_channels_action),
            getString(R.string.problem_no_channels_note),
            getString(R.string.problem_no_channels_badge)
        )
        MainActivity.PROBLEM_NO_TUNER_CHANNELS -> return ProblemTexts(
            getString(R.string.problem_no_tuner_channels_title),
            detail ?: getString(R.string.problem_no_tuner_channels_detail),
            getString(R.string.problem_no_tuner_channels_action),
            getString(R.string.problem_no_tuner_channels_note),
            getString(R.string.problem_no_tuner_channels_badge)
        )
        MainActivity.PROBLEM_TUNE_FAILED -> return ProblemTexts(
            getString(R.string.problem_tune_failed_title),
            detail ?: getString(R.string.problem_tune_failed_detail),
            getString(R.string.problem_tune_failed_action),
            getString(R.string.problem_tune_failed_note),
            getString(R.string.problem_tune_failed_badge)
        )
        else -> return ProblemTexts(
            getString(R.string.problem_no_access_title),
            detail ?: getString(R.string.problem_no_access_detail),
            getString(R.string.problem_no_access_action),
            getString(R.string.problem_no_access_note),
            getString(R.string.problem_no_access_badge)
        )
    }
}

/**
 * Причина вместо пустого экрана: главный экран показывает оформленное
 * состояние — тот же экран канала, но с заголовком проблемы, — а не чёрный фон
 * с всплывающей плашкой.
 *
 * Без этого зритель видел ровно пустоту: список пуст, плашка исчезает через
 * несколько секунд, и на экране остаётся фон без единой подсказки.
 */
internal fun MainActivity.showStageProblem(kind: Int, detail: String? = null) {
    if (stageView == null || kind == MainActivity.PROBLEM_NONE) {
        return
    }
    val texts = problemTexts(kind, detail)
    stageProblemShown = true
    stageProblemKind = kind
    // Экран проблемы — уже видимый результат: экран «настраиваю» уступает ему.
    startupLoading = false
    // Плашка на этот случай больше не нужна: причина целиком на экране.
    hideMessage()
    if (chipView != null) {
        chipView!!.setVisibility(View.GONE)
    }
    // Отсчёт и сторож первого видео относятся к каналу: на экране проблемы
    // они не нужны, иначе перерисовали бы его секундами состояния сигнала.
    cancelStageNoteTick()
    cancelFirstVideoWait()
    handler.removeCallbacks(hideStageAfterSwitch)
    stageHideScheduled = false
    handler.removeCallbacks(applyLiveUpdate)
    stageUpdatePosted = false
    val firstShow = !stageShown
    stageShown = true
    stageVideoMode = false
    stageSignalSince = 0L
    // Вид иконки берётся из общего списка состояний: экран проблемы — это
    // телевизионные риски с разрывом и знаком предупреждения, а не эквалайзер.
    stageView!!.setProblem(
        texts.title, texts.detail, texts.action, texts.note, texts.badge,
        StageVisual.ofProblem(kind)
    )
    stageView!!.setAlpha(1f)
    stageView!!.setVisibility(View.VISIBLE)
    stageView!!.startAnimation()
    Log.i(
        MainActivity.TAG, ("экран проблемы: " + texts.title + " · "
                + texts.note + (if (firstShow) " · первый показ" else ""))
    )
}

/** Канал снова показывается: экран проблемы больше не держим. */
/**
 * Отладочная галерея состояний иконки эфира: все варианты [StageVisual] рядом,
 * нарисованные тем же классом, что и главный экран.
 *
 * Открывается только отладочным ключом `livetv_open states` и только в
 * debuggable-сборке: в магазинной экрана нет.
 */
internal fun MainActivity.showStageStates() {
    if (rootView == null) {
        return
    }
    hideMessage()
    hideChip()
    closeOtherDialogs()
    val view = StageStatesView(this)
    rootView!!.addView(view, FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
    ))
    view.bringToFront()
    view.isClickable = true
    Log.i(MainActivity.TAG, "галерея состояний иконки: показано " + StageVisual.values().size)
}

internal fun MainActivity.clearStageProblem() {
    if (!stageProblemShown) {
        return
    }
    stageProblemShown = false
    stageProblemKind = MainActivity.PROBLEM_NONE
}

internal fun MainActivity.setStartupStageContent(number: String?, name: String?) {
        if (stageView == null) {
            return
        }
        val safeNumber = if (number == null) "" else number
        val safeName: String =
            (if (TextUtils.isEmpty(name)) getString(R.string.app_name) else name)!!
        val now = getString(R.string.stage_tuning)
        val note = getString(R.string.stage_signal_waiting)
        stageContentVideo = true
        stageContentName = safeName
        stageContentNow = now
        stageContentNext = ""
        stageContentNote = note
        stageView!!.setContent(true, safeNumber, safeName, now, "", note)
    }

internal fun MainActivity.prepareLiveViewNow() {
        if (live == null || sessionSuspended) {
            return
        }
        val startedAt = SystemClock.uptimeMillis()
        live!!.prepare()
        ensureSessionVolume()
        Log.i(
            MainActivity.TAG, ("BOOT: TvView создан заранее за "
                    + (SystemClock.uptimeMillis() - startedAt) + " мс")
        )
    }

internal fun MainActivity.buildDeferredPanels() {
        if (panelsBuilt || rootView == null) {
            return
        }
        val startedAt = SystemClock.uptimeMillis()
        panelWarmStartedAt = startedAt
        panelWarmMaxStepMs = 0
        // Синхронный путь — когда панель нужна прямо сейчас (клавиша раньше
        // фонового прогрева): те же шаги, но без пауз.
        for (index in 0..3) {
            buildCorePanel(index)
        }
        for (index in 0..<MainActivity.PANEL_WARM_STEPS - 4) {
            buildExtraPanel(index)
        }
        finishPanels(startedAt)
    }

internal fun MainActivity.prewarmPanelsAsync() {
        if (panelsBuilt || rootView == null || sessionSuspended || destroyed) {
            deferredPanelsPosted = false
            return
        }
        if (gameModeActive) {
            // Панели не нужны, пока идёт полёт: соберём после него.
            deferredPanelsPosted = false
            return
        }
        if (panelWarmStep == 0) {
            panelWarmStartedAt = SystemClock.uptimeMillis()
            panelWarmMaxStepMs = 0
        }
        val stepAt = SystemClock.uptimeMillis()
        if (panelWarmStep < 4) {
            buildCorePanel(panelWarmStep)
        } else {
            buildExtraPanel(panelWarmStep - 4)
        }
        panelWarmMaxStepMs = max(
            panelWarmMaxStepMs,
            SystemClock.uptimeMillis() - stepAt
        )
        panelWarmStep++
        if (panelWarmStep >= MainActivity.PANEL_WARM_STEPS) {
            finishPanels(panelWarmStartedAt)
        } else {
            handler.postDelayed(object : Runnable {
                override fun run() {
                    prewarmPanelsAsync()
                }
            }, MainActivity.PANEL_WARM_GAP_MS)
        }
    }

internal fun MainActivity.buildCorePanel(index: Int) {
        if (rootView == null) {
            return
        }
        when (index) {
            0 -> if (infoPlate == null) {
                buildInfoPlate(rootView!!)
            }

            1 -> if (schedulePanel == null) {
                buildSchedulePanel(rootView!!)
            }

            2 -> if (listPanel == null) {
                buildListPanel(rootView!!)
            }

            else -> if (favouriteProgramsPanel == null) {
                buildFavouriteProgramsPanel(rootView!!)
            }
        }
    }

internal fun MainActivity.buildExtraPanel(index: Int) {
        if (rootView == null) {
            return
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        when (index) {
            0 -> if (settingsPanel == null) {
                settingsPanel = SettingsPanel(this, this)
                rootView!!.addView(settingsPanel!!.view(), params)
            }

            1 -> if (accessibilityPanel == null) {
                accessibilityPanel = AccessibilityPanel(this, this)
                rootView!!.addView(accessibilityPanel!!.view(), params)
            }

            2 -> if (diagnosticsPanel == null) {
                diagnosticsPanel = DiagnosticsPanel(this, this)
                rootView!!.addView(diagnosticsPanel!!.view(), params)
            }
        }
    }

internal fun MainActivity.finishPanels(startedAt: Long) {
        if (panelsBuilt) {
            deferredPanelsPosted = false
            return
        }
        panelsBuilt = true
        deferredPanelsPosted = false
        Log.i(
            MainActivity.TAG, ("BOOT: панели собраны за "
                    + (SystemClock.uptimeMillis() - startedAt) + " мс, макс шаг "
                    + panelWarmMaxStepMs + " мс (после первого кадра)")
        )
        preparePanelsHidden()
        // Голосовой движок стартует холодно дольше секунды: прогреваем его здесь,
        // в отложенном этапе, а не в момент начала передачи и не на пути к эфиру.
        if (settings != null && settings!!.voiceAnnounceEnabled()) {
            VoiceAnnouncer.get(this).warmUp()
        }
    }

internal fun MainActivity.maybeProbeRecording() {
        if (debugRecordProbeNonce == 0 || debugRecordProbeNonce == lastRecordProbeNonce) {
            return
        }
        lastRecordProbeNonce = debugRecordProbeNonce
        if (Build.VERSION.SDK_INT < 24) {
            Log.i(MainActivity.TAG, "RECORD: API < 24")
            return
        }
        if (recordProbeRunning || recordProbeClient != null) {
            Log.i(MainActivity.TAG, "RECORD: проба уже идёт")
            return
        }
        val channel = currentChannel()
        if (channel == null || channel.inputId == null || channel.uri() == null) {
            Log.i(MainActivity.TAG, "RECORD: нет текущего канала")
            return
        }
        val info = byId(this, channel.inputId)
        if (info == null || !info.canRecord()) {
            Log.i(MainActivity.TAG, "RECORD: вход не умеет записывать")
            return
        }
        val entry = if (cache == null) null else cache!!.epg(channel.id)
        val now: Program? = if (entry == null)
            null
        else
            MainActivity.Companion.nowProgram(entry.programs, System.currentTimeMillis())
        if (now == null || now.id <= 0) {
            Log.i(MainActivity.TAG, "RECORD: нет текущей программы с id")
            return
        }
        val inputId = channel.inputId
        val channelUri = channel.uri()
        val programUri = TvContract.buildProgramUri(now.id)
        recordProbeRunning = true
        try {
            recordProbeClient = TvRecordingClient(
                this, inputId,
                object : RecordingCallback() {
                    override fun onTuned(uri: Uri?) {
                        Log.i(MainActivity.TAG, "RECORD: onTuned " + uri)
                        try {
                            recordProbeClient!!.startRecording(programUri)
                            Log.i(MainActivity.TAG, "RECORD: startRecording " + programUri)
                        } catch (e: Throwable) {
                            Log.w(MainActivity.TAG, "RECORD: start failed " + e)
                            stopRecordProbe()
                        }
                    }

                    override fun onRecordingStopped(recordedProgramUri: Uri?) {
                        Log.i(MainActivity.TAG, "RECORD: stopped " + recordedProgramUri)
                        if (recordedProgramUri != null) {
                            try {
                                val deleted = getContentResolver().delete(
                                    recordedProgramUri, null, null
                                )
                                Log.i(MainActivity.TAG, "RECORD: проба удалена, строк " + deleted)
                            } catch (e: Throwable) {
                                Log.w(MainActivity.TAG, "RECORD: не удалось удалить пробу: " + e)
                            }
                        }
                        stopRecordProbe()
                    }

                    override fun onError(error: Int) {
                        Log.w(MainActivity.TAG, "RECORD: error " + error)
                        stopRecordProbe()
                    }

                    override fun onConnectionFailed(failedInputId: String?) {
                        Log.w(MainActivity.TAG, "RECORD: connection failed " + failedInputId)
                        stopRecordProbe()
                    }

                    override fun onDisconnected(disconnectedId: String?) {
                        Log.i(MainActivity.TAG, "RECORD: disconnected " + disconnectedId)
                    }
                }, handler
            )
            recordProbeClient!!.tune(inputId, channelUri)
            Log.i(MainActivity.TAG, "RECORD: tune " + inputId + " " + channelUri)
            handler.postDelayed(object : Runnable {
                override fun run() {
                    if (recordProbeRunning && recordProbeClient != null) {
                        Log.i(MainActivity.TAG, "RECORD: stop по таймеру")
                        try {
                            recordProbeClient!!.stopRecording()
                        } catch (e: Throwable) {
                            Log.w(MainActivity.TAG, "RECORD: stop failed " + e)
                            stopRecordProbe()
                        }
                    }
                }
            }, 8000)
            handler.postDelayed(object : Runnable {
                override fun run() {
                    if (recordProbeRunning) {
                        Log.w(MainActivity.TAG, "RECORD: таймаут, release")
                        stopRecordProbe()
                    }
                }
            }, 12000)
        } catch (e: Throwable) {
            Log.w(MainActivity.TAG, "RECORD: клиент не создан: " + e)
            stopRecordProbe()
        }
    }

internal fun MainActivity.stopRecordProbe() {
        recordProbeRunning = false
        if (recordProbeClient != null) {
            try {
                recordProbeClient!!.release()
            } catch (ignored: Throwable) {
                // сессия уже закрыта
            }
            recordProbeClient = null
        }
    }

internal fun MainActivity.maybeProbeTimeshift() {
        if (debugTimeshiftProbeNonce == 0
            || debugTimeshiftProbeNonce == lastTimeshiftProbeNonce
        ) {
            return
        }
        lastTimeshiftProbeNonce = debugTimeshiftProbeNonce
        if (Build.VERSION.SDK_INT < 24) {
            Log.i(MainActivity.TAG, "TIMESHIFT: API " + Build.VERSION.SDK_INT + " < 24")
            return
        }
        if (live == null || !live!!.isActive()) {
            Log.i(MainActivity.TAG, "TIMESHIFT: нет активной сессии")
            return
        }
        Log.i(
            MainActivity.TAG, ("TIMESHIFT: статус до паузы=" + live!!.timeShiftStatus()
                    + " · видео=" + live!!.videoStatus())
        )
        Log.i(MainActivity.TAG, "TIMESHIFT: pause → " + live!!.timeShiftPause())
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (destroyed || live == null) {
                    return
                }
                Log.i(
                    MainActivity.TAG, ("TIMESHIFT: статус на паузе=" + live!!.timeShiftStatus()
                            + " · видео=" + live!!.videoStatus())
                )
                Log.i(MainActivity.TAG, "TIMESHIFT: resume → " + live!!.timeShiftResume())
            }
        }, 3500)
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (destroyed || live == null) {
                    return
                }
                Log.i(
                    MainActivity.TAG, ("TIMESHIFT: статус после resume="
                            + live!!.timeShiftStatus() + " · видео=" + live!!.videoStatus())
                )
            }
        }, 6000)
    }

/**
 * Отладочная проба озвучивания: произносит проверочную фразу через системный
 * TTS и пишет в журнал, что с движком происходит. Нужна, чтобы проверять голос
 * на реальном телевизоре, не дожидаясь начала передачи.
 */
internal fun MainActivity.maybeProbeVoice() {
        if (debugVoiceProbeNonce == 0 || debugVoiceProbeNonce == lastVoiceProbeNonce) {
            return
        }
        lastVoiceProbeNonce = debugVoiceProbeNonce
        if (!VoiceAnnouncer.hasEngine(this)) {
            Log.i(MainActivity.TAG, "VOICE: проба: системного TTS на устройстве нет")
            return
        }
        Log.i(MainActivity.TAG, "VOICE: проба: озвучиваю проверочную фразу")
        VoiceAnnouncer.get(this).announceTest(getString(R.string.voice_probe_phrase))
    }

internal fun MainActivity.maybeProbeMultiview() {
        if (debugMultiProbeNonce == 0 || debugMultiProbeNonce == lastMultiProbeNonce) {
            return
        }
        lastMultiProbeNonce = debugMultiProbeNonce
        if (multiProbeLive != null) {
            Log.i(MainActivity.TAG, "MULTI: проба уже идёт")
            return
        }
        val current = currentChannel()
        if (current == null || current.inputId == null || channels.isEmpty()) {
            Log.i(MainActivity.TAG, "MULTI: нет текущего канала")
            return
        }
        var secondInput: String? = null
        for (info in inputs(this)) {
            if (isTuner(info) && info.getId() != null && (info.getId() != current.inputId)) {
                secondInput = info.getId()
                break
            }
        }
        if (secondInput == null) {
            Log.i(MainActivity.TAG, "MULTI: второго тюнерного входа нет")
            return
        }
        var second: TvApi.Channel? = null
        for (step in 1..<channels.size) {
            val index = (max(0, currentIndex) + step) % channels.size
            val candidate = channels.get(index)
            if (candidate.id != current.id && candidate.inputId != null && isTuner(candidate)) {
                second = candidate
                break
            }
        }
        if (second == null) {
            Log.i(MainActivity.TAG, "MULTI: нет второго канала")
            return
        }
        val input: String? = secondInput
        val channel: TvApi.Channel? = second
        multiProbeBox = FrameLayout(this)
        rootView!!.addView(multiProbeBox, FrameLayout.LayoutParams(dp(320), dp(180)))
        multiProbeLive = LiveTv(this, multiProbeBox!!, object : LiveTv.Fallback {
            override fun onTuneFailed(inputId: String?, channelUri: Uri?, reason: String) {
                Log.w(MainActivity.TAG, "MULTI: tune failed " + inputId + " · " + reason)
            }
        }, object : LiveTv.Listener {
            override fun onLiveChanged(note: String) {
                Log.i(MainActivity.TAG, "MULTI: " + note.replace('\n', ' '))
            }

            override fun onChannelChanged(channelUri: Uri) {
                Log.i(MainActivity.TAG, "MULTI: retuned " + channelUri)
            }
        })
        multiProbeLive!!.prepare()
        val answer = multiProbeLive!!.tune(input, channel!!.uri())
        Log.i(
            MainActivity.TAG, ("MULTI: tune " + input + " " + channel.uri()
                    + " → " + answer.replace('\n', ' '))
        )
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (multiProbeLive == null) {
                    return
                }
                Log.i(
                    MainActivity.TAG, ("MULTI: итог videoStatus=" + multiProbeLive!!.videoStatus()
                            + " audioTracks=" + multiProbeLive!!.count(TvTrackInfo.TYPE_AUDIO)
                            + " videoTracks=" + multiProbeLive!!.count(TvTrackInfo.TYPE_VIDEO))
                )
                stopMultiProbe()
            }
        }, 6000)
    }

internal fun MainActivity.stopMultiProbe() {
        if (multiProbeLive != null) {
            try {
                multiProbeLive!!.reset()
            } catch (ignored: Throwable) {
                // сессия уже закрыта
            }
            multiProbeLive = null
        }
        if (multiProbeBox != null) {
            rootView!!.removeView(multiProbeBox)
            multiProbeBox = null
        }
    }

internal fun MainActivity.crossfadeReadyFor(index: Int): Boolean {
        if (!debugCrossfadeEnabled || index < 0 || index >= channels.size || multiViewOpen || live == null || shadowLive == null || shadowChannel == null) {
            return false
        }
        val target = channels.get(index)
        val current = currentChannel()
        return current != null && current.id == shadowChannel!!.id && target.id != current.id
    }

internal fun MainActivity.scheduleShadowPrewarm(channel: TvApi.Channel?) {
        handler.removeCallbacks(shadowPrewarm)
        if (!debugCrossfadeEnabled || multiViewOpen || secondTunerInput() == null) {
            return
        }
        shadowPrewarmAttempts = 0
        handler.postDelayed(shadowPrewarm, 300)
    }

internal fun MainActivity.startShadow(channel: TvApi.Channel?) {
        if (multiViewOpen || channel == null || secondTunerInput() == null) {
            return
        }
        if (shadowLive != null && shadowChannel != null && shadowChannel!!.id == channel.id) {
            return
        }
        stopShadow()
        val input = secondTunerInput()
        if (input == null) {
            return
        }
        ensureMultiviewScaffolding()
        shadowLive = LiveTv(this, shadowBox!!, object : LiveTv.Fallback {
            override fun onTuneFailed(inputId: String?, channelUri: Uri?, reason: String) {
                Log.w(MainActivity.TAG, "XFADE: теневая сессия не открылась: " + reason)
                stopShadow()
            }
        }, object : LiveTv.Listener {
            override fun onLiveChanged(note: String) {
                // Теневая сессия только держит старый звук.
            }

            override fun onChannelChanged(channelUri: Uri) {
            }
        })
        shadowLive!!.prepare()
        val answer = shadowLive!!.tune(input, channel.uri())
        if (!answer.startsWith("OK")) {
            Log.w(MainActivity.TAG, "XFADE: тень не настроена: " + answer.replace('\n', ' '))
            stopShadow()
            return
        }
        shadowChannel = channel
        shadowLive!!.setRelativeVolume(0f)
        Log.i(MainActivity.TAG, "XFADE: тень готова на " + channel.name)
    }

internal fun MainActivity.stopShadow() {
        handler.removeCallbacks(shadowPrewarm)
        if (shadowLive != null) {
            try {
                shadowLive!!.reset()
            } catch (ignored: Throwable) {
                // сессия уже закрыта
            }
            shadowLive = null
        }
        shadowChannel = null
    }

internal fun MainActivity.startCrossfadeRamp() {
        if (!crossfadePending || crossfadeRampRunning || live == null || shadowLive == null) {
            return
        }
        val ready = live!!.count(TvTrackInfo.TYPE_AUDIO) > 0
                || live!!.videoStatus() == LiveTv.VIDEO_AVAILABLE
        if (!ready) {
            return
        }
        crossfadeRampRunning = true
        handler.removeCallbacks(crossfadeFallback)
        val startedAt = SystemClock.uptimeMillis()
        handler.post(object : Runnable {
            override fun run() {
                if (!crossfadePending || live == null) {
                    return
                }
                val t = min(1f, (SystemClock.uptimeMillis() - startedAt) / 350f)
                live!!.setRelativeVolume(t)
                if (shadowLive != null) {
                    shadowLive!!.setRelativeVolume(1f - t)
                }
                if (t < 1f) {
                    handler.postDelayed(this, 20)
                } else {
                    finishCrossfade()
                }
            }
        })
        Log.i(MainActivity.TAG, "XFADE: нарастание нового звука")
    }

internal fun MainActivity.finishCrossfade() {
        crossfadePending = false
        crossfadeRampRunning = false
        if (live != null) {
            live!!.setRelativeVolume(1f)
        }
        stopShadow()
        if (fader != null) {
            fader!!.restore()
        }
        // Новую тень здесь не поднимаем: канал уже в эфире, а вторая сессия
        // в этот момент мешает следующей перестройке. Следующее обычное
        // переключение поднимет её на своём экране настройки.
        Log.i(MainActivity.TAG, "XFADE: завершено")
    }

internal fun MainActivity.cancelCrossfade() {
        handler.removeCallbacks(crossfadeFallback)
        crossfadePending = false
        crossfadeRampRunning = false
        if (live != null) {
            live!!.setRelativeVolume(1f)
        }
        stopShadow()
    }

internal fun MainActivity.secondTunerInput(): String? {
        val current = currentChannel()
        if (current == null || current.inputId == null) {
            return null
        }
        for (info in inputs(this)) {
            if (isTuner(info) && info.getId() != null && (info.getId() != current.inputId)) {
                return info.getId()
            }
        }
        return null
    }

internal fun MainActivity.secondTunerChannel(): TvApi.Channel? {
        val current = currentChannel()
        if (current == null || channels.isEmpty()) {
            return null
        }
        val secondInput = secondTunerInput()
        if (secondInput == null) {
            return null
        }
        val start = max(0, currentIndex)
        for (step in 1..<channels.size) {
            val candidate = channels.get((start + step) % channels.size)
            if (candidate.id == current.id || !isTuner(candidate) || isAudioChannel(candidate)) {
                continue
            }
            // На референсном ТВ HW1 работает только через мультиплекс: канал
            // того же транспортного потока вторая панель не покажет — это и
            // был чёрный экран. Вход у кандидата может быть и основной:
            // настройка чужого URI на HW1 здесь рабочая, спорить не о чем.
            // transportStreamId == 0 — провайдер молчит, считаем совместимым.
            if (current.transportStreamId != 0 && candidate.transportStreamId != 0 && current.transportStreamId == candidate.transportStreamId) {
                continue
            }
            return candidate
        }
        return null
    }

internal fun MainActivity.multiSecondaryHasSound(): Boolean {
        if (multiLive == null
            || multiLive!!.videoStatus() == LiveTv.VIDEO_UNAVAILABLE
        ) {
            // Объявленные дорожки остаются в списке и после того, как сессия
            // на HW1 заклинила: доверять им нельзя, иначе звук уйдёт мёртвой
            // панели и пользователь останется в тишине.
            return false
        }
        return multiLive!!.count(TvTrackInfo.TYPE_AUDIO) > 0
                || multiLive!!.videoStatus() == LiveTv.VIDEO_AVAILABLE
    }

internal fun MainActivity.refreshMultiLabels() {
        if (!multiViewOpen || multiPrimaryLabel == null) {
            return
        }
        val primary = currentChannel()
        if (primary != null) {
            multiPrimaryLabel!!.setText(getString(R.string.multiview_primary, primary.name))
        }
    }

internal fun MainActivity.toggleMultiAudio() {
        if (!multiAudioSecondary && !multiSecondaryHasSound()) {
            // Вторая панель мертва: отдать ей звук значило бы оставить обе
            // немые. Первый канал продолжает играть.
            showChip(getString(R.string.multiview_no_secondary_sound), 5000)
            return
        }
        multiAudioSecondary = !multiAudioSecondary
        applyMultiAudio()
    }

internal fun MainActivity.applyMultiAudio() {
        if (!multiViewOpen || multiLive == null) {
            return
        }
        if (multiAudioSecondary && !multiSecondaryHasSound()) {
            multiAudioSecondary = false
        }
        // Из двух открытых сессий звучать обязана одна: если прошивка не
        // глушит относительной громкостью, зритель слышит оба канала сразу, и
        // голос перестаёт совпадать с артикуляцией на экране.
        val audible = if (multiAudioSecondary) multiLive else live
        val silent = if (multiAudioSecondary) live else multiLive
        audible?.setRelativeVolume(1f)
        if (silent != null && !silent.setRelativeVolume(0f)) {
            Log.w(
                MainActivity.TAG,
                "MULTI: прошивка не глушит вторую сессию — каналы звучат вместе"
            )
            showChip(getString(R.string.multiview_audio_mix), 6000)
        }
        multiPrimaryLabel!!.setTextColor(if (multiAudioSecondary) MainActivity.COLOR_MUTED else MainActivity.COLOR_INK)
        multiSecondaryLabel!!.setTextColor(if (multiAudioSecondary) MainActivity.COLOR_INK else MainActivity.COLOR_MUTED)
        multiPrimaryLabel!!.setBackground(
            plate(
                if (multiAudioSecondary)
                    UiTheme.Surface.plateDim
                else
                    UiTokens.INFO_PLATE, dp(12)
            )
        )
        multiSecondaryLabel!!.setBackground(
            plate(
                if (multiAudioSecondary)
                    UiTokens.INFO_PLATE
                else
                    UiTheme.Surface.plateDim, dp(12)
            )
        )
    }

internal fun MainActivity.closeMultiView(unavailable: Boolean) {
        if (!multiViewOpen && multiLive == null) {
            return
        }
        multiViewOpen = false
        if (liveBox != null) {
            liveBox!!.setLayoutParams(
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        if (multiBox != null) {
            multiBox!!.setVisibility(View.GONE)
        }
        if (multiPrimaryLabel != null) {
            multiPrimaryLabel!!.setVisibility(View.GONE)
        }
        if (multiSecondaryLabel != null) {
            multiSecondaryLabel!!.setVisibility(View.GONE)
        }
        if (multiLive != null) {
            try {
                multiLive!!.reset()
            } catch (ignored: Throwable) {
                // сессия уже закрыта
            }
            multiLive = null
        }
        multiChannel = null
        multiAudioSecondary = false
        if (live != null) {
            live!!.setRelativeVolume(1f)
        }
        if (unavailable) {
            showChip(getString(R.string.multiview_unavailable))
        }
        scheduleShadowPrewarm(currentChannel())
        Log.i(MainActivity.TAG, "MULTI: закрыто")
    }

internal fun MainActivity.ensurePanelsBuilt() {
        if (!panelsBuilt) {
            buildDeferredPanels()
        }
    }

internal fun MainActivity.subscribeCache() {
        if (cacheSubscribed || cache == null) {
            return
        }
        cacheSubscribed = true
        cache!!.addListener(cacheListener)
    }

internal fun MainActivity.preparePanelsHidden() {
        if (destroyed || !panelsBuilt || rootView == null) {
            return
        }
        val startedAt = SystemClock.uptimeMillis()
        val infoStartedAt = startedAt
        if (currentChannel() != null) {
            refreshInfo()
        }
        val infoSpent = SystemClock.uptimeMillis() - infoStartedAt
        val favouriteStartedAt = SystemClock.uptimeMillis()
        // Без каналов строки избранного ничего не покажут: соберём их после
        // применения снимка, уже с программой.
        if (!channels.isEmpty()) {
            refreshFavouriteProgramsPanel()
        }
        val favouriteSpent = SystemClock.uptimeMillis() - favouriteStartedAt
        listPrewarmed = false
        requestSchedulePrebuild(400)
        handler.removeCallbacks(prewarmPanels)
        handler.postDelayed(prewarmPanels, 900)
        Log.i(
            MainActivity.TAG, ("BOOT: содержимое диалогов подготовлено скрыто за "
                    + (SystemClock.uptimeMillis() - startedAt) + " мс"
                    + " (информация " + infoSpent + ", избранное " + favouriteSpent + ")")
        )
    }

internal fun MainActivity.requestSchedulePrebuild(delayMs: Long) {
        handler.removeCallbacks(prebuildScheduleAllRun)
        if (panelsBuilt) {
            handler.postDelayed(prebuildScheduleAllRun, delayMs)
        }
    }

internal fun MainActivity.prewarmPanel(panel: View?, wrapHeight: Boolean): Boolean {
        if (panel == null || rootView == null || panel.getVisibility() != View.GONE) {
            return false
        }
        val width = rootView!!.getWidth()
        val height = rootView!!.getHeight()
        if (width <= 0 || height <= 0) {
            return false
        }
        val heightMode = if (wrapHeight)
            View.MeasureSpec.AT_MOST
        else
            View.MeasureSpec.EXACTLY
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, heightMode)
        )
        panel.layout(0, 0, width, panel.getMeasuredHeight())
        return true
    }

internal fun MainActivity.applyChannelSnapshot() {
        if (destroyed || cache == null || !cache!!.hasChannels()) {
            return
        }
        var currentId = if (currentChannel() == null) lastTuneChannelId else currentChannel()!!.id
        if (currentId <= 0) {
            // Канал уже играет по сохранённому URI, но список ещё не пришёл.
            currentId = prefs().getLong(MainActivity.KEY_CHANNEL_ID, -1L)
        }
        val previousId = if (prevIndex >= 0 && prevIndex < channels.size)
            channels.get(prevIndex).id
        else
            -1L
        channels = ArrayList(cache!!.channels())
        tunerIndexes = ArrayList(cache!!.tunerIndexes())
        tunerInputIds = HashSet(cache!!.tunerInputIds())
        rebuildNavigationIndexes()
        Log.i(
            MainActivity.TAG, ("каналов из кэша: " + channels.size
                    + ", из них тюнерных: " + tunerIndexes.size
                    + ", избранных: " + tunerFavouriteCount())
        )
        if (tunerIndexes.isEmpty()) {
            if (StartupChannels.emptyIsFinal(tunerIndexes.size, channelsFromProvider)) {
                // Провайдер ответил в этом процессе, и открывать нечего: причина
                // на экране, а не всплывающей плашкой поверх пустого фона.
                listRequested = false
                showStageProblem(emptyListProblem())
                return
            }
            // Снимок с диска без тюнерных каналов — не приговор: свежее чтение
            // провайдера идёт сразу после картинки. Экран подготовки остаётся,
            // причина не объявляется — иначе зритель видит «каналов нет» там, где
            // через секунду появятся все каналы.
            Log.i(
                MainActivity.TAG,
                "каналов из кэша без тюнерных: жду чтения провайдера, причина не показана"
            )
            return
        }
        rebuildListIndexes()
        var mapped = tunerIndexById(currentId)
        if (mapped < 0 && live != null && live!!.isActive()) {
            // Провайдер мог пересканировать каналы: находим играющий канал
            // по входу и URI сессии, чтобы подписи совпали с картинкой.
            mapped = tunerIndexForLiveSession()
            if (mapped >= 0) {
                currentId = channels.get(mapped).id
            }
        }
        if (mapped >= 0) {
            currentIndex = mapped
            lastTuneChannelId = currentId
        } else if (live != null && live!!.isActive()) {
            // Быстрая настройка открыла канал, которого больше нет в списке
            // (провайдер пересканировал каналы): закрываем устаревшую сессию
            // и выбираем живой канал, а не показываем чужой эфир.
            currentIndex = -1
            lastTuneChannelId = -1L
            startupLoading = false
            hideStage()
            live!!.reset()
            // Новая сессия на сохранённом канале: снова ждём первое видео.
            firstVideoWarmup = true
            cancelFirstVideoWait()
            startAutoTune()
        } else if (currentIndex >= channels.size) {
            currentIndex = -1
        }
        prevIndex = tunerIndexById(previousId)
        if (listAdapter != null) {
            listAdapter!!.notifyDataSetChanged()
        }
        if (listOpen) {
            clampListSelection()
            updateListHeader()
        }
        listPrewarmed = false
        bulkPrefetchRequested = false
        startupPrewarmPending = true
        favouritePanelBuiltAt = 0L
        if (scheduleRows != null) {
            // Пачка строк могла строиться для прежнего набора каналов.
            handler.removeCallbacks(scheduleBatchTick)
            scheduleBatchQueued = false
            scheduleQueue.clear()
            scheduleChannelQueue.clear()
            scheduleReadyRows.clear()
            scheduleRowViews.clear()
            scheduleChannelIndexes.clear()
            scheduleRows.removeAllViews()
            MainActivity.setLayoutSuppressed(scheduleRows, false)
        }
        scheduleAllBuilt = false
        scheduleRowsRendering = false
        schedulePrewarmed = false
        scheduleBuiltCurrentIndex = -1
        scheduleRenderedChannelId = -1L
        scheduleRenderedFetchedAt = -1L
        // Если быстрая настройка уже приняла сохранённый канал, повторно не
        // настраиваем: список лишь уточняет подписи. Иначе — обычный старт.
        val needTune = live == null || !live!!.isActive()
        if (needTune) {
            // Сначала настройка (она обновит и панель информации), затем
            // скрытая подготовка содержимого — окно канала не ждёт диалогов.
            // Сохранённый URI открывает канал быстрее выбора по списку.
            if (!fastTuneFromPrefs()) {
                startAutoTune()
            }
        } else {
            val channel = currentChannel()
            if (channel != null) {
                requestEpg(channel.id, false)
            }
            updateChannelStage()
        }
        if (panelsBuilt) {
            if (!needTune && currentChannel() != null) {
                refreshInfo()
            }
            // Избранное сканирует все каналы: готовим его после строк
            // программы, чтобы не отбирать главный поток у настройки.
            handler.removeCallbacks(refreshFavouritePrograms)
            handler.postDelayed(refreshFavouritePrograms, 900)
            if (scheduleOpen) {
                if (epgGrid != null) {
                    // Каналы могли пересканироваться, но окно времени и выбор
                    // зрителя трогать незачем: диалог уже открыт, и возврат к
                    // «сейчас» отобрал бы у него то место программы, которое
                    // он смотрит.
                    epgGrid!!.syncChannelListOnly()
                }
            } else {
                requestSchedulePrebuild(100)
            }
        }
        bulkPrefetchRequested = true
        requestBulkPrefetch()
        if (listRequested) {
            listRequested = false
            openChannelList()
        }
    }

/**
 * Прогрев программы всех каналов. Очередь чтений EPG идёт в тот же процесс,
 * что и тюнер, поэтому до первого кадра картинки она не запускается: запрос
 * живёт флагом и стартует из [.startBackgroundAfterPicture].
 */
internal fun MainActivity.requestBulkPrefetch() {
        if (!afterPictureStarted || cache == null) {
            return
        }
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!sessionSuspended && !destroyed && cache != null) {
                    cache!!.prefetchAll(currentTunerPosition())
                }
            }
        }, 250)
    }

internal fun MainActivity.currentTunerPosition(): Int {
        if (currentIndex < 0) {
            return -1
        }
        for (i in tunerIndexes.indices) {
            if (tunerIndexes.get(i) == currentIndex) {
                return i
            }
        }
        return -1
    }

internal fun MainActivity.tunerIndexForLiveSession(): Int {
        if (live == null || !live!!.isActive()) {
            return -1
        }
        val input = live!!.currentInputId()
        val uri = live!!.currentChannelUri()
        for (i in tunerIndexes.indices) {
            val index = tunerIndexes.get(i)
            if (index < 0 || index >= channels.size) {
                continue
            }
            val channel = channels.get(index)
            if (input != null && input != channel.inputId) {
                continue
            }
            if (uri != null && channel.uri() != null && uri == channel.uri()) {
                return index
            }
        }
        return -1
    }

internal fun MainActivity.tunerIndexById(channelId: Long): Int {
        if (channelId <= 0) {
            return -1
        }
        for (i in tunerIndexes.indices) {
            val index = tunerIndexes.get(i)
            if (index >= 0 && index < channels.size && channels.get(index).id == channelId) {
                return index
            }
        }
        return -1
    }

internal fun MainActivity.onEpgFromCache(channelId: Long) {
        if (destroyed) {
            return
        }
        if (favouriteProgramsOpen) {
            // Скрытая панель избранного обновится один раз после прогрева:
            // пересобирать её на каждый канал при старте слишком дорого.
            handler.removeCallbacks(refreshFavouritePrograms)
            handler.postDelayed(refreshFavouritePrograms, 120)
        }
        if (listOpen) {
            handler.removeCallbacks(refreshListPrograms)
            handler.postDelayed(refreshListPrograms, 120)
        }
        scheduleFavouriteCheck()
        if (scheduleAllBuilt) {
            refreshAllScheduleRow(channelId)
        }
        if (scheduleOpen && scheduleFilter == MainActivity.SCHEDULE_FILTER_GRID && epgGrid != null) {
            epgGrid!!.refresh()
        }
        val channel = currentChannel()
        val isCurrent = channel != null && channel.id == channelId
        if (!isCurrent) {
            return
        }
        updateEpgFields(channel)
        if (panelsBuilt) {
            refreshInfo()
        }
        if (stageShown) {
            updateChannelStage()
        }
        if (scheduleOpen) {
            if (scheduleFilter == MainActivity.SCHEDULE_FILTER_CURRENT) {
                renderSchedule(channel)
            }
        } else if (panelsBuilt && scheduleFilter == MainActivity.SCHEDULE_FILTER_CURRENT) {
            // Строки программы текущего канала готовим заранее, пока панель
            // скрыта. У радио экран-визуализация постоянный: строки — после старта.
            val audioStage = isAudioChannel(channel) || forceAudioStage()
            if (!stageShown || audioStage) {
                scheduleSchedulePreRender((if (audioStage) 1500 else 400).toLong())
            }
        }
        // Соседние каналы готовим заранее: переключение и OK откроются мгновенно.
        handler.removeCallbacks(prefetchNeighbourEpg)
        handler.postDelayed(prefetchNeighbourEpg, 700)
    }

internal fun MainActivity.onEpgBulkFromCache() {
        if (destroyed) {
            return
        }
        val channel = currentChannel()
        if (channel != null) {
            updateEpgFields(channel)
            if (panelsBuilt) {
                refreshInfo()
            }
            if (stageShown) {
                updateChannelStage()
            }
        }
        if (listOpen) {
            handler.removeCallbacks(refreshListPrograms)
            handler.postDelayed(refreshListPrograms, 120)
        }
        if (panelsBuilt) {
            handler.removeCallbacks(refreshFavouritePrograms)
            handler.postDelayed(refreshFavouritePrograms, 120)
        }
        if (scheduleAllBuilt) {
            refreshAllScheduleRows()
        }
        if (scheduleOpen && scheduleFilter == MainActivity.SCHEDULE_FILTER_GRID && epgGrid != null) {
            epgGrid!!.refresh()
        }
        prewarmPanels.run()
    }

internal fun MainActivity.dialogLayer(): FrameLayout {
        val layer = FrameLayout(this)
        layer.setBackgroundColor(Color.TRANSPARENT)
        layer.setVisibility(View.GONE)
        layer.setClickable(true)
        return layer
    }

internal fun MainActivity.buildInfoPlate(root: FrameLayout) {
        if (infoPlate != null) {
            return
        }
        infoPlate = LinearLayout(this)
        infoPlate!!.setOrientation(LinearLayout.VERTICAL)
        infoPlate!!.setBackground(plate(UiTokens.INFO_PLATE, dp(22)))
        infoPlate!!.setPadding(dp(30), dp(22), dp(30), dp(16))
        infoPlate!!.setVisibility(View.GONE)
        infoPlate!!.setAlpha(0f)
        val plateParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        plateParams.leftMargin = dp(56)
        plateParams.rightMargin = dp(56)
        plateParams.bottomMargin = dp(28)
        root.addView(infoPlate, plateParams)

        val header = LinearLayout(this)
        header.setOrientation(LinearLayout.HORIZONTAL)
        header.setGravity(Gravity.CENTER_VERTICAL)
        infoPlate!!.addView(
            header, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        infoNumber = TextView(this)
        infoNumber!!.setTextColor(MainActivity.COLOR_MUTED)
        infoNumber!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        infoNumber!!.setTypeface(infoNumber!!.getTypeface(), Typeface.BOLD)
        infoNumber!!.setGravity(Gravity.CENTER)
        infoNumber!!.setMinWidth(dp(38))
        infoNumber!!.setPadding(dp(8), dp(2), dp(8), dp(2))
        infoNumber!!.setBackground(plate(UiTokens.PLATE_SOFT, dp(8)))
        header.addView(
            infoNumber, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        infoName = TextView(this)
        infoName!!.setTextColor(MainActivity.COLOR_INK)
        infoName!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
        infoName!!.setTypeface(infoName!!.getTypeface(), Typeface.BOLD)
        infoName!!.setSingleLine(true)
        infoName!!.setEllipsize(TextUtils.TruncateAt.END)
        val nameParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        nameParams.leftMargin = dp(14)
        nameParams.rightMargin = dp(12)
        header.addView(infoName, nameParams)

        // Чипы шапки идут в порядке ★ · «Эфир» · «В окно» · «Перенастроить».
        // Подложек у них нет: на плашке с номером, названием и подписями
        // программы цветные прямоугольники создавали визуальный шум, а
        // нажатие и фокус остаются различимы только цветом текста.
        // Звезда — настоящая кнопка: касание или указатель переключают
        // избранное канала, о котором построена панель. На пульте то же
        // действие делает ★ / зелёная / BOOKMARK.
        infoFavChip = TextView(this)
        infoFavChip!!.setText(Favourites.HOLLOW_STAR)
        infoFavChip!!.setTextColor(
            chipTextColor(MainActivity.COLOR_FAV_DIM)
        )
        // Начальное состояние — выключенная ☆: тонкий контурный глиф меньше
        // активной ★; updateInfoFavChip вернёт кегль при смене состояния.
        infoFavChip!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        infoFavChip!!.setGravity(Gravity.CENTER)
        infoFavChip!!.setPadding(dp(9), dp(4), dp(9), dp(4))
        infoFavChip!!.setMinWidth(dp(40))
        infoFavChip!!.setMinHeight(dp(32))
        infoFavChip!!.setFocusable(true)
        infoFavChip!!.setFocusableInTouchMode(true)
        infoFavChip!!.setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                val channel = channelById(infoBuiltChannelId)
                toggleFavourite(if (channel != null) channel else currentChannel())
            }
        })
        header.addView(
            infoFavChip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        infoLiveChip = TextView(this)
        infoLiveChip!!.setText(R.string.info_live_chip)
        infoLiveChip!!.setTextColor(MainActivity.COLOR_LIVE)
        infoLiveChip!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        infoLiveChip!!.setPadding(dp(10), dp(4), dp(10), dp(4))
        val liveParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        liveParams.leftMargin = dp(8)
        header.addView(infoLiveChip, liveParams)

        // «В окно» — системная картинка в картинке. Кнопка видна только там,
        // где PiP поддерживается и текущий канал не радиовещание.
        infoPipChip = TextView(this)
        infoPipChip!!.setText(R.string.info_pip_action)
        infoPipChip!!.setTextColor(chipTextColor(MainActivity.COLOR_ACCENT))
        infoPipChip!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        infoPipChip!!.setTypeface(infoPipChip!!.getTypeface(), Typeface.BOLD)
        infoPipChip!!.setGravity(Gravity.CENTER)
        infoPipChip!!.setPadding(dp(10), dp(4), dp(10), dp(4))
        infoPipChip!!.setMinHeight(dp(32))
        infoPipChip!!.setFocusable(true)
        infoPipChip!!.setFocusableInTouchMode(true)
        infoPipChip!!.setContentDescription(getString(R.string.info_pip_desc))
        infoPipChip!!.setVisibility(View.GONE)
        infoPipChip!!.setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                enterPip()
            }
        })
        val pipParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        pipParams.leftMargin = dp(8)
        header.addView(infoPipChip, pipParams)

        // «Перенастроить» — действие против расхождения артикуляции и голоса:
        // новый tune пересобирает конвейер вендорского сервиса и заново
        // выравнивает звук с картинкой. Видно только на живом ТВ-канале.
        infoResyncChip = TextView(this)
        infoResyncChip!!.setText(R.string.info_resync_action)
        infoResyncChip!!.setTextColor(chipTextColor(MainActivity.COLOR_ACCENT))
        infoResyncChip!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        infoResyncChip!!.setGravity(Gravity.CENTER)
        infoResyncChip!!.setPadding(dp(10), dp(4), dp(10), dp(4))
        infoResyncChip!!.setMinHeight(dp(32))
        infoResyncChip!!.setFocusable(true)
        infoResyncChip!!.setFocusableInTouchMode(true)
        infoResyncChip!!.setContentDescription(getString(R.string.info_resync_desc))
        infoResyncChip!!.setVisibility(View.GONE)
        infoResyncChip!!.setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                resyncCurrentChannel()
            }
        })
        val resyncParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        resyncParams.leftMargin = dp(8)
        header.addView(infoResyncChip, resyncParams)

        infoSub = TextView(this)
        infoSub!!.setTextColor(MainActivity.COLOR_MUTED)
        infoSub!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        infoSub!!.setLetterSpacing(0.04f)
        infoSub!!.setSingleLine(true)
        infoSub!!.setEllipsize(TextUtils.TruncateAt.END)
        val subParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        subParams.topMargin = dp(4)
        infoPlate!!.addView(infoSub, subParams)

        val hairline = View(this)
        hairline.setBackgroundColor(MainActivity.COLOR_HAIRLINE)
        val lineParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
        )
        lineParams.topMargin = dp(12)
        infoPlate!!.addView(hairline, lineParams)

        infoBody = LinearLayout(this)
        infoBody!!.setOrientation(LinearLayout.VERTICAL)
        val bodyParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        bodyParams.topMargin = dp(10)
        infoPlate!!.addView(infoBody, bodyParams)

        val hints = TextView(this)
        hints.setText(R.string.hint_info_panel)
        hints.setTextColor(MainActivity.COLOR_MUTED)
        hints.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        val hintParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hintParams.topMargin = dp(10)
        infoPlate!!.addView(hints, hintParams)
    }

internal fun MainActivity.buildSchedulePanel(root: FrameLayout) {
        if (schedulePanel != null) {
            return
        }
        schedulePanel = dialogLayer()
        root.addView(
            schedulePanel, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val card = LinearLayout(this)
        card.setOrientation(LinearLayout.VERTICAL)
        card.setBackground(plate(UiTokens.SCHEDULE_CARD, dp(22)))
        card.setPadding(dp(28), dp(22), dp(28), dp(14))
        val cardParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        )
        cardParams.leftMargin = dp(64)
        cardParams.rightMargin = dp(64)
        cardParams.topMargin = dp(40)
        cardParams.bottomMargin = dp(40)
        schedulePanel!!.addView(card, cardParams)

        val header = LinearLayout(this)
        header.setOrientation(LinearLayout.HORIZONTAL)
        header.setGravity(Gravity.CENTER_VERTICAL)
        card.addView(
            header, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Плашки с номером канала в шапке нет: одиночная цифра убрана из
        // всех списков и заголовков, номер остаётся частью названия. Заголовок
        // начинается с имени, поэтому место под плашку не резервируется.
        scheduleName = TextView(this)
        scheduleName!!.setTextColor(MainActivity.COLOR_INK)
        scheduleName!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
        scheduleName!!.setTypeface(scheduleName!!.getTypeface(), Typeface.BOLD)
        scheduleName!!.setSingleLine(true)
        scheduleName!!.setEllipsize(TextUtils.TruncateAt.END)
        val nameParams = LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        )
        nameParams.leftMargin = dp(14)
        nameParams.rightMargin = dp(10)
        header.addView(scheduleName, nameParams)

        scheduleClock = TextView(this)
        scheduleClock!!.setTextColor(MainActivity.COLOR_MUTED)
        scheduleClock!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        header.addView(
            scheduleClock, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Подзаголовок диалога: полное название выбранной передачи. В блок
        // сетки длинное название не помещается и режется многоточием — здесь
        // оно читается целиком, до двух строк.
        scheduleProgramTitle = TextView(this)
        scheduleProgramTitle!!.setTextColor(MainActivity.COLOR_INK)
        scheduleProgramTitle!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        scheduleProgramTitle!!.setMaxLines(2)
        scheduleProgramTitle!!.setEllipsize(TextUtils.TruncateAt.END)
        val titleParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        titleParams.topMargin = dp(8)
        card.addView(scheduleProgramTitle, titleParams)

        // Программа передач — один горизонтальный таймлайн: каналы по
        // вертикали, время по горизонтали. Примитивного списка передач нет.
        val hairline = View(this)
        hairline.setBackgroundColor(MainActivity.COLOR_HAIRLINE)
        val lineParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
        )
        lineParams.topMargin = dp(12)
        card.addView(hairline, lineParams)

        epgGrid = EpgGridView(this, this)
        // Сетка меняет выбор сама (стрелки, тап, возврат к «сейчас»): подпись
        // под заголовком обязана идти за ним в тот же кадр.
        epgGrid!!.onSelectionChanged = { updateScheduleProgramTitle() }
        val gridParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        gridParams.topMargin = dp(10)
        card.addView(epgGrid, gridParams)

        scheduleHint = TextView(this)
        scheduleHint!!.setText(R.string.schedule_grid_hint)
        scheduleHint!!.setTextColor(MainActivity.COLOR_MUTED)
        scheduleHint!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        val hintParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hintParams.topMargin = dp(10)
        card.addView(scheduleHint, hintParams)
    }

internal fun MainActivity.addFilterTab(parent: LinearLayout, textRes: Int): FilterTab {
        val tab = LinearLayout(this)
        tab.setOrientation(LinearLayout.VERTICAL)
        val label = TextView(this)
        label.setText(textRes)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        label.setPadding(0, dp(4), 0, dp(4))
        tab.addView(
            label, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val bar = View(this)
        bar.setBackgroundColor(MainActivity.COLOR_ACCENT)
        val barParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(2)
        )
        tab.addView(bar, barParams)

        val tabParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        tabParams.rightMargin = dp(24)
        parent.addView(tab, tabParams)
        return FilterTab(label, bar)
    }
