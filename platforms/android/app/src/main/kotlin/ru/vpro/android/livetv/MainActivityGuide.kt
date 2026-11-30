// MainActivityGuide.kt — программа передач, панель информации, радио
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
import android.content.res.ColorStateList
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


internal fun MainActivity.openSchedule() {
        val channel = currentChannel()
        if (channel == null) {
            showChip(getString(R.string.channel_not_selected))
            return
        }
        ensurePanelsBuilt()
        ensureFavouritesLoaded()
        cancelDigits()
        hideInfoNow()
        if (listOpen) {
            closeChannelList()
        }
        if (favouriteProgramsOpen) {
            closeFavouriteProgramsPanel()
        }
        val openedAt = SystemClock.uptimeMillis()
        scheduleOpen = true
        if (scheduleScroll != null) {
            scheduleScroll.setVisibility(View.GONE)
        }
        if (epgGrid != null) {
            epgGrid!!.setVisibility(View.VISIBLE)
            epgGrid!!.open()
        }
        if (scheduleHint != null) {
            scheduleHint!!.setText(R.string.schedule_grid_hint)
        }
        updateScheduleHeader(channel)
        if (cache != null) {
            cache!!.requestAllEpg()
        }
        schedulePanel!!.setVisibility(View.VISIBLE)
        schedulePanel!!.bringToFront()
        schedulePanel!!.setAlpha(0f)
        schedulePanel!!.setTranslationY(dp(12).toFloat())
        schedulePanel!!.animate().alpha(1f).translationY(0f).setDuration(180).start()
        handler.removeCallbacks(scheduleTick)
        handler.postDelayed(scheduleTick, MainActivity.EPG_TTL_MS)
        maybeSaveUiSnapshot()
        Log.i(
            MainActivity.TAG, ("программа передач: таймлайн открыт · "
                    + (SystemClock.uptimeMillis() - openedAt) + " мс"
                    + (if (cache != null && cache!!.hasEpg(channel.id)) " (кэш)" else " (ждём TIF)"))
        )
    }

internal fun MainActivity.closeSchedule() {
        if (!scheduleOpen) {
            return
        }
        scheduleOpen = false
        handler.removeCallbacks(scheduleTick)
        schedulePanel!!.setVisibility(View.GONE)
        handler.removeCallbacks(favouriteWatchTick)
        handler.postDelayed(favouriteWatchTick, 700)
        Log.i(MainActivity.TAG, "программа передач закрыта")
    }

internal fun MainActivity.renderSchedule(channel: TvApi.Channel?) {
        if (channel == null || scheduleRows == null) {
            return
        }
        val renderStartedAt = SystemClock.uptimeMillis()
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_ALL) {
            updateScheduleHeader(channel)
            // Строки «Все каналы» могли быть построены скрыто: показ не
            // перестраивает список и не ждёт пачек.
            if (scheduleRowsRendering && scheduleQueueAllMode) {
                return
            }
            if (scheduleAllBuilt && !scheduleRowsRendering && !scheduleRowViews.isEmpty()) {
                return
            }
            renderAllChannelsSchedule()
            return
        }
        // Идёт пачка строк этого же канала: не начинаем её заново.
        if (scheduleRowsRendering && !scheduleQueueAllMode && scheduleQueueChannelId == channel.id) {
            return
        }
        scheduleAllBuilt = false
        schedulePrewarmed = false
        // Что было выбрано: фоновое обновление не должно сбрасывать прокрутку.
        var keepStart = -1L
        var keepTitle: String? = null
        if (scheduleSelected >= 0 && scheduleSelected < schedulePrograms.size) {
            val previous = schedulePrograms.get(scheduleSelected)
            keepStart = previous.startMs
            keepTitle = previous.title
        }
        val entry = cache!!.epg(channel.id)
        val loaded = entry != null
        schedulePrograms.clear()
        if (loaded) {
            schedulePrograms.addAll(entry!!.programs)
        }
        val age = if (entry == null) Long.Companion.MAX_VALUE else
            SystemClock.uptimeMillis() - entry.fetchedAt
        if (age >= MainActivity.EPG_TTL_MS) {
            // Устаревшая программа показывается сразу, свежая доедет из фона.
            requestEpg(channel.id, false)
        }

        updateScheduleHeader(channel)

        if (entry != null && scheduleRenderedChannelId == channel.id && scheduleRenderedFetchedAt == entry.fetchedAt && !scheduleRowViews.isEmpty()) {
            // Те же данные уже построены: повторное открытие не платит за строки.
            return
        }

        scheduleRows.removeAllViews()
        scheduleRowViews.clear()
        scheduleRowPast.clear()

        if (!loaded) {
            scheduleQueue.clear()
            scheduleQueueIndex = 0
            scheduleReadyRows.clear()
            scheduleRowsRendering = false
            MainActivity.setLayoutSuppressed(scheduleRows, false)
            val loading = TextView(this)
            loading.setText(R.string.schedule_loading)
            loading.setTextColor(MainActivity.COLOR_MUTED)
            loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            loading.setGravity(Gravity.CENTER)
            loading.setPadding(0, dp(40), 0, dp(40))
            scheduleRows.addView(
                loading, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            scheduleSelected = -1
            scheduleRenderedChannelId = -1L
            scheduleRenderedFetchedAt = -1L
            return
        }

        val nowMs = System.currentTimeMillis()
        if (schedulePrograms.isEmpty()) {
            scheduleQueue.clear()
            scheduleQueueIndex = 0
            scheduleReadyRows.clear()
            scheduleRowsRendering = false
            MainActivity.setLayoutSuppressed(scheduleRows, false)
            val empty = TextView(this)
            empty.setText(R.string.schedule_unavailable)
            empty.setTextColor(MainActivity.COLOR_MUTED)
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            empty.setGravity(Gravity.CENTER)
            empty.setPadding(0, dp(40), 0, dp(40))
            scheduleRows.addView(
                empty, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            scheduleSelected = -1
            scheduleRenderedChannelId = channel.id
            scheduleRenderedFetchedAt = entry!!.fetchedAt
            return
        }
        var currentIndex = -1
        for (i in schedulePrograms.indices) {
            val program = schedulePrograms.get(i)
            if (program.startMs <= nowMs && nowMs < program.endMs) {
                currentIndex = i
                break
            }
        }
        var select = -1
        val forceCurrent = scheduleSelectCurrentPending
        if (!forceCurrent && keepStart >= 0) {
            for (i in schedulePrograms.indices) {
                val program = schedulePrograms.get(i)
                if (program.startMs == keepStart
                    && (keepTitle == null || keepTitle == program.title)
                ) {
                    select = i
                    break
                }
            }
        }
        if (forceCurrent || select < 0) {
            select = currentIndex
        }
        if (select < 0) {
            select = 0
            for (i in schedulePrograms.indices) {
                if (schedulePrograms.get(i).startMs > nowMs) {
                    select = i
                    break
                }
            }
        }
        scheduleSelectCurrentPending = false
        // Строки строятся пачками: вызывающий сразу получает управление и может
        // показать панель, а список наполнится следующими кадрами.
        scheduleQueue.clear()
        scheduleQueue.addAll(schedulePrograms)
        scheduleChannelQueue.clear()
        scheduleQueueAllMode = false
        scheduleReadyRows.clear()
        scheduleQueueIndex = 0
        scheduleRowsRendering = true
        schedulePrewarmed = false
        scheduleQueueNowMs = nowMs
        scheduleQueueCurrent = currentIndex
        scheduleQueueSelect = select
        scheduleQueueChannelId = channel.id
        scheduleQueueFetchedAt = entry!!.fetchedAt
        scheduleRenderStartedAt = renderStartedAt
        // Пока строки строятся, раскладку не гоняем: иначе каждая добавленная
        // строка перекладывает весь список и наполнение растягивается.
        MainActivity.setLayoutSuppressed(scheduleRows, true)
        queueScheduleBatch()
    }

internal fun MainActivity.updateScheduleHeader(channel: TvApi.Channel?) {
        if (channel == null) {
            return
        }
        scheduleClock!!.setText(time(System.currentTimeMillis()))
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_ALL) {
            scheduleName!!.setText(R.string.schedule_filter_all)
        } else if (scheduleFilter == MainActivity.SCHEDULE_FILTER_GRID) {
            scheduleName!!.setText(R.string.schedule_title)
        } else {
            // Заголовок начинается с имени канала: плашки с номером нет — цифра
            // остаётся частью названия, а отдельная цифра рядом с ним только
            // дублировала её и сдвигала заголовок.
            val name = if (TextUtils.isEmpty(channel.name))
                getString(R.string.channel_generic)
            else
                channel.name
            scheduleName!!.setText(channelTitleText(name, channel))
        }
        updateFilterTabs()
        updateScheduleProgramTitle()
    }

/**
 * Подпись под заголовком диалога программы: полное название выбранной передачи
 * вместе с её временем, а в сетке — ещё и с каналом выбранной строки. В блок
 * сетки длинное название целиком не помещается и режется многоточием, поэтому
 * здесь оно печатается без сокращения, до двух строк. Строка исчезает, когда
 * выбора нет (пустой слот в сетке или передачи ещё не пришли): пустая полоса
 * над таймлайном ничего не сообщает.
 *
 * Канал в подписи нужен только сетке: заголовок диалога держит настроенный
 * канал, а строка выбора в таймлайне может быть другим каналом — без подписи
 * название приписали бы не тому, кто его идёт.
 */
internal fun MainActivity.updateScheduleProgramTitle() {
        val view = scheduleProgramTitle ?: return
        val program = selectedScheduleProgram()
        val title = if (program == null) null else program.title
        if (title == null || title.isEmpty()) {
            view.visibility = View.GONE
            view.text = ""
            return
        }
        val builder = StringBuilder()
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_GRID && epgGrid != null) {
            val channel = epgGrid!!.selectedChannel()
            if (channel != null) {
                // Без отдельной цифры номера: подпись начинает канал его именем.
                builder.append(
                    if (TextUtils.isEmpty(channel.name))
                        getString(R.string.channel_generic) else channel.name
                )
                builder.append(" · ")
            }
        }
        builder.append(timeRange(program!!)).append(" · ").append(title)
        // В сетке передач блок каталога не подписан (рисование сетки не в этой
        // правке), поэтому источник называет подпись под заголовком: она и так
        // описывает выбранную передачу.
        view.text = if (IptvMerge.isIptvProgram(program)) IptvLabel.marked(this, builder) else builder
        view.visibility = View.VISIBLE
    }

internal fun MainActivity.updateFilterTabs() {
        if (scheduleTabAll == null || scheduleTabCurrent == null || scheduleTabGrid == null) {
            return
        }
        styleFilterTab(scheduleTabAll, scheduleFilter == MainActivity.SCHEDULE_FILTER_ALL)
        styleFilterTab(scheduleTabCurrent, scheduleFilter == MainActivity.SCHEDULE_FILTER_CURRENT)
        styleFilterTab(scheduleTabGrid, scheduleFilter == MainActivity.SCHEDULE_FILTER_GRID)
    }

internal fun MainActivity.styleFilterTab(tab: FilterTab, selected: Boolean) {
        // Вид вкладки общий с диалогом групп: меняется только цвет и черта
        // под подписью, размер и начертание остаются.
        tab.applySelection(selected)
    }

internal fun MainActivity.setScheduleFilter(filter: Int) {
        if (scheduleFilter == filter) {
            return
        }
        scheduleFilter = filter
        scheduleSelected = -1
        val grid = filter == MainActivity.SCHEDULE_FILTER_GRID
        if (scheduleScroll != null) {
            scheduleScroll.setVisibility(if (grid) View.GONE else View.VISIBLE)
        }
        if (epgGrid != null) {
            epgGrid!!.setVisibility(if (grid) View.VISIBLE else View.GONE)
        }
        if (scheduleHint != null) {
            scheduleHint!!.setText(if (grid) R.string.schedule_grid_hint else R.string.hint_schedule)
        }
        // «Текущий канал» открывается на идущей передаче; «Все каналы» сами
        // выделяют строку текущего канала.
        scheduleSelectCurrentPending = filter == MainActivity.SCHEDULE_FILTER_CURRENT
        scheduleChannelIndexes.clear()
        scheduleRenderedChannelId = -1L
        scheduleRenderedFetchedAt = -1L
        // Прежний набор строк относится к другому режиму: его нельзя показывать.
        scheduleAllBuilt = false
        scheduleRowsRendering = false
        schedulePrewarmed = false
        handler.removeCallbacks(scheduleBatchTick)
        scheduleBatchQueued = false
        Log.i(
            MainActivity.TAG, "программа передач: фильтр "
                    + (if (filter == MainActivity.SCHEDULE_FILTER_ALL)
                "все каналы"
            else
                if (filter == MainActivity.SCHEDULE_FILTER_CURRENT) "текущий канал" else "сетка")
        )
        updateScheduleHeader(currentChannel())
        if (grid) {
            if (epgGrid != null) {
                epgGrid!!.open()
            }
            if (cache != null) {
                cache!!.requestAllEpg()
            }
            if (scheduleOpen) {
                handler.removeCallbacks(scheduleTick)
                handler.postDelayed(scheduleTick, MainActivity.EPG_TTL_MS)
            }
            return
        }
        renderSchedule(currentChannel())
    }

internal fun MainActivity.renderAllChannelsSchedule() {
        if (scheduleRows == null) {
            return
        }
        val renderStartedAt = SystemClock.uptimeMillis()
        // Диалог всегда выделяет строку текущего канала: выбор прошлого раза
        // не переживает повторное открытие.
        val current = currentChannel()
        val selectChannelId = if (current == null) -1L else current.id
        scheduleAllBuilt = false
        scheduleRowsRendering = true
        schedulePrewarmed = false

        schedulePrograms.clear()
        scheduleRows.removeAllViews()
        scheduleRowViews.clear()
        scheduleRowPast.clear()
        scheduleChannelIndexes.clear()
        scheduleChannelQueue.clear()
        scheduleChannelQueue.addAll(tunerIndexes)

        var select = 0
        for (i in scheduleChannelQueue.indices) {
            if (channels.get(scheduleChannelQueue.get(i)).id == selectChannelId) {
                select = i
                break
            }
        }
        scheduleQueueAllMode = true
        scheduleReadyRows.clear()
        scheduleQueueIndex = 0
        scheduleQueueNowMs = System.currentTimeMillis()
        scheduleQueueCurrent = -1
        scheduleQueueSelect = select
        scheduleQueueChannelId = if (current == null) -1L else current.id
        scheduleQueueFetchedAt = 0L
        scheduleRenderStartedAt = renderStartedAt

        if (scheduleChannelQueue.isEmpty()) {
            scheduleRowsRendering = false
            MainActivity.setLayoutSuppressed(scheduleRows, false)
            val empty = TextView(this)
            empty.setText(R.string.schedule_no_channels)
            empty.setTextColor(MainActivity.COLOR_MUTED)
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            empty.setGravity(Gravity.CENTER)
            empty.setPadding(0, dp(40), 0, dp(40))
            scheduleRows.addView(
                empty, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            scheduleSelected = -1
            return
        }
        MainActivity.setLayoutSuppressed(scheduleRows, true)
        queueScheduleBatch()
        requestAllScheduleEpg()
    }

internal fun MainActivity.requestAllScheduleEpg() {
        for (i in tunerIndexes.indices) {
            val channel = channels.get(tunerIndexes.get(i))
            requestEpg(channel.id, false)
        }
    }

internal fun MainActivity.refreshAllScheduleRows() {
        if (!scheduleAllBuilt || scheduleFilter != MainActivity.SCHEDULE_FILTER_ALL) {
            return
        }
        val nowMs = System.currentTimeMillis()
        val count = min(scheduleRowViews.size, scheduleChannelIndexes.size)
        for (i in 0..<count) {
            bindAllScheduleRow(scheduleRowViews.get(i), scheduleChannelIndexes.get(i)!!, nowMs)
        }
        scheduleBuiltCurrentIndex = currentIndex
        applyScheduleSelection()
    }

internal fun MainActivity.refreshAllScheduleRow(channelId: Long) {
        if (!scheduleAllBuilt || scheduleFilter != MainActivity.SCHEDULE_FILTER_ALL) {
            return
        }
        val nowMs = System.currentTimeMillis()
        val count = min(scheduleRowViews.size, scheduleChannelIndexes.size)
        for (i in 0..<count) {
            val channelIndex = scheduleChannelIndexes.get(i)!!
            if (channelIndex >= 0 && channelIndex < channels.size && channels.get(channelIndex).id == channelId) {
                bindAllScheduleRow(scheduleRowViews.get(i), channelIndex, nowMs)
                applyScheduleSelection()
                return
            }
        }
    }

internal fun MainActivity.requestHiddenPrewarm() {
        if (scheduleOpen || !panelsBuilt) {
            return
        }
        schedulePrewarmed = false
        handler.removeCallbacks(prewarmPanels)
        handler.postDelayed(prewarmPanels, 180)
    }

internal fun MainActivity.queueScheduleBatch() {
        if (scheduleBatchQueued) {
            return
        }
        scheduleBatchQueued = true
        handler.post(scheduleBatchTick)
    }

internal fun MainActivity.scheduleSchedulePreRender(delayMs: Long) {
        handler.removeCallbacks(preRenderSchedule)
        handler.postDelayed(preRenderSchedule, delayMs)
    }

internal fun MainActivity.buildScheduleBatch() {
        val queueSize = if (scheduleQueueAllMode)
            scheduleChannelQueue.size
        else
            scheduleQueue.size
        if (scheduleQueueIndex >= queueSize) {
            finishScheduleRender()
            return
        }
        val startedAt = SystemClock.uptimeMillis()
        while (scheduleQueueIndex < queueSize
            && SystemClock.uptimeMillis() - startedAt < MainActivity.SCHEDULE_BATCH_MS
        ) {
            val index = scheduleQueueIndex
            if (scheduleQueueAllMode) {
                scheduleReadyRows.add(
                    buildAllScheduleRow(
                        scheduleChannelQueue.get(index), scheduleQueueNowMs
                    )
                )
                scheduleRowPast.add(false)
            } else {
                val program = scheduleQueue.get(index)
                val past = program.endMs <= scheduleQueueNowMs
                scheduleReadyRows.add(buildScheduleRow(program))
                scheduleRowPast.add(past)
            }
            scheduleQueueIndex++
        }
        if (scheduleQueueIndex < queueSize) {
            queueScheduleBatch()
        } else {
            finishScheduleRender()
        }
    }

internal fun MainActivity.finishScheduleRender() {
        val queueSize = if (scheduleQueueAllMode)
            scheduleChannelQueue.size
        else
            scheduleQueue.size
        if (queueSize == 0) {
            scheduleRowsRendering = false
            MainActivity.setLayoutSuppressed(scheduleRows, false)
            return
        }
        scheduleRowsRendering = false
        scheduleAllBuilt = scheduleQueueAllMode
        scheduleBuiltCurrentIndex = if (scheduleQueueAllMode) currentIndex else -1
        schedulePrewarmed = false
        // Первая волна программы уже разложена: повторный сброс прогрева
        // по событию простоя больше не нужен.
        startupPrewarmPending = false
        if (scheduleQueueAllMode) {
            scheduleChannelIndexes.clear()
            scheduleChannelIndexes.addAll(scheduleChannelQueue)
        }
        scheduleSelected = scheduleQueueSelect
        scheduleRenderedChannelId = if (scheduleQueueAllMode) -1L else scheduleQueueChannelId
        scheduleRenderedFetchedAt = if (scheduleQueueAllMode) -1L else scheduleQueueFetchedAt
        // Одно добавление и одна раскладка на весь готовый список.
        for (row in scheduleReadyRows) {
            scheduleRows!!.addView(
                row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            scheduleRowViews.add(row!!)
        }
        scheduleReadyRows.clear()
        MainActivity.setLayoutSuppressed(scheduleRows, false)
        // Диалог открыли, пока строки строились: доводим выбор до текущей
        // передачи, а не до той, что была выбрана при прошлом показе.
        if (scheduleSelectCurrentPending) {
            val index = currentScheduleProgramIndex(System.currentTimeMillis())
            if (index >= 0) {
                scheduleSelected = index
            }
            scheduleSelectCurrentPending = false
        }
        applyScheduleSelection()
        scrollScheduleToSelection(scheduleQueueAllMode)
        if (scheduleQueueAllMode) {
            // Программа могла доехать, пока строки строились: строки ещё не
            // были в списке, поэтому подставляем всё из кэша одним проходом.
            refreshAllScheduleRows()
            if (scheduleOpen) {
                // Снимок — после раскладки: правый столбец с отсчётом должен
                // попасть в кадр, а не остаться непрорисованным.
                handler.postDelayed(object : Runnable {
                    override fun run() {
                        if (scheduleOpen) {
                            maybeSaveStageSnapshot()
                        }
                    }
                }, 250)
            }
            Log.i(
                MainActivity.TAG, ("программа передач: все каналы, строк " + scheduleRowViews.size
                        + ", выбрана " + scheduleQueueSelect
                        + " · строки за " + (SystemClock.uptimeMillis() - scheduleRenderStartedAt) + " мс")
            )
            requestHiddenPrewarm()
            return
        }
        Log.i(
            MainActivity.TAG, ("программа передач: " + queueSize
                    + " передач (кэш), окно " + time(scheduleQueue.get(0).startMs)
                    + "–" + time(scheduleQueue.get(queueSize - 1).endMs)
                    + ", текущая " + scheduleQueueCurrent + ", выбрана " + scheduleQueueSelect
                    + " · строки за " + (SystemClock.uptimeMillis() - scheduleRenderStartedAt) + " мс")
        )
        requestHiddenPrewarm()
    }

internal fun MainActivity.buildProgramRow(): View {
        val row = LinearLayout(this)
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setGravity(Gravity.CENTER_VERTICAL)
        row.setPadding(dp(14), dp(10), dp(14), dp(10))

        val content = LinearLayout(this)
        content.setOrientation(LinearLayout.VERTICAL)

        val title = TextView(this)
        title.setTag("title")
        title.setTextColor(MainActivity.COLOR_INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        title.setSingleLine(true)
        title.setEllipsize(TextUtils.TruncateAt.END)
        content.addView(
            title, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val info = TextView(this)
        info.setTag("info")
        info.setTextColor(MainActivity.COLOR_DIM)
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        info.setEllipsize(TextUtils.TruncateAt.END)
        val infoParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        infoParams.topMargin = dp(2)
        content.addView(info, infoParams)

        val progress = ProgressLine(this, MainActivity.COLOR_ACCENT)
        progress.setTag("progress")
        val progressParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
        )
        progressParams.topMargin = dp(6)
        content.addView(progress, progressParams)

        row.addView(
            content, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        )

        val clock = LinearLayout(this)
        clock.setOrientation(LinearLayout.VERTICAL)
        clock.setGravity(Gravity.END)

        val countdown = TextView(this)
        countdown.setTag("countdown")
        countdown.setTextColor(MainActivity.COLOR_ACCENT)
        countdown.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        countdown.setTypeface(countdown.getTypeface(), Typeface.BOLD)
        countdown.setGravity(Gravity.END)
        countdown.setSingleLine(true)
        clock.addView(
            countdown, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val range = TextView(this)
        range.setTag("range")
        range.setTextColor(MainActivity.COLOR_DIM)
        range.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        range.setGravity(Gravity.END)
        range.setSingleLine(true)
        val rangeParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rangeParams.topMargin = dp(2)
        clock.addView(range, rangeParams)

        val clockParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        clockParams.leftMargin = dp(18)
        row.addView(clock, clockParams)
        return row
    }

internal fun MainActivity.buildScheduleRow(program: Program?): View {
        val row = buildProgramRow()
        bindScheduleRow(row, program, System.currentTimeMillis())
        return row
    }

internal fun MainActivity.bindProgramRow(row: View, program: Program, nowMs: Long) {
        val current = program.startMs <= nowMs && nowMs < program.endMs
        val past = program.endMs <= nowMs

        val title = row.findViewWithTag<View?>("title") as TextView
        title.setText(programTitleText(program.title))
        title.setTextColor(if (past) MainActivity.COLOR_MUTED else MainActivity.COLOR_INK)
        // Текущая передача выделяется цветом/прогрессом, но не начертанием.
        title.setTypeface(null, Typeface.NORMAL)

        val countdown = row.findViewWithTag<View?>("countdown") as TextView
        countdown.setVisibility(View.VISIBLE)
        countdown.setText(countdownText(program, nowMs))
        countdown.setTextColor(if (past) MainActivity.COLOR_DIM else MainActivity.COLOR_ACCENT)

        val range = row.findViewWithTag<View?>("range") as TextView
        range.setVisibility(View.VISIBLE)
        range.setText(timeRange(program))

        val progress = row.findViewWithTag<View?>("progress") as ProgressLine
        progress.setVisibility(if (current) View.VISIBLE else View.GONE)
        if (current) {
            val total = max(1L, program.endMs - program.startMs)
            val elapsed = max(0L, min(total, nowMs - program.startMs))
            progress.setProgressValue((1000L * elapsed / total).toInt())
        }
        row.setContentDescription(
            ((if (program.title == null) "" else program.title)
                    + ", " + timeRange(program)
                    + ", " + countdownText(program, nowMs).toString())
        )
    }

internal fun MainActivity.bindScheduleRow(row: View, program: Program?, nowMs: Long) {
        if (program == null) {
            return
        }
        val current = program.startMs <= nowMs && nowMs < program.endMs
        bindProgramRow(row, program, nowMs)

        val sub = StringBuilder()
        if (program.episode != null && !program.episode.isEmpty()) {
            sub.append(program.episode)
        }
        // rating у этого провайдера — служебный домен (com.android.tv/DVB/…),
        // в программе передач он только мешает.
        if (program.description != null && !program.description.isEmpty()) {
            if (sub.length > 0) {
                sub.append(" · ")
            }
            sub.append(program.description.trim { it <= ' ' })
        }
        val info = row.findViewWithTag<View?>("info") as TextView
        // Передача каталога видна по тихой метке: описание у неё обычно пустое,
        // и без метки строка ничем не отличалась бы от эфирной.
        val fromCatalogue = IptvMerge.isIptvProgram(program)
        info.setText(
            if (fromCatalogue) IptvLabel.marked(this, if (sub.length == 0) null else sub)
            else sub.toString()
        )
        info.setMaxLines(if (current) 2 else 1)
        info.setVisibility(if (sub.length == 0 && !fromCatalogue) View.GONE else View.VISIBLE)
        if (fromCatalogue) {
            // Метка тихая на экране, но не для TalkBack: озвучка называет
            // источник словами, иначе «iptv» читалось бы как часть описания.
            row.setContentDescription(
                row.getContentDescription().toString() + " · " + getString(R.string.iptv_mark_desc)
            )
        }
    }

internal fun MainActivity.refreshScheduleRows() {
        if (!scheduleOpen || scheduleFilter != MainActivity.SCHEDULE_FILTER_CURRENT) {
            return
        }
        val nowMs = System.currentTimeMillis()
        val count = min(scheduleRowViews.size, schedulePrograms.size)
        for (i in 0..<count) {
            val program = schedulePrograms.get(i)
            bindScheduleRow(scheduleRowViews.get(i), program, nowMs)
            if (i < scheduleRowPast.size) {
                scheduleRowPast.set(i, program.endMs <= nowMs)
            }
        }
        applyScheduleSelection()
    }

internal fun MainActivity.countdownText(program: Program?, nowMs: Long): CharSequence {
        if (program == null) {
            return ""
        }
        if (nowMs < program.startMs) {
            return countdownWithQuietLabel(
                R.string.schedule_until_start,
                durationText(program.startMs - nowMs)
            )
        }
        if (nowMs < program.endMs) {
            return countdownWithQuietLabel(
                R.string.schedule_until_end,
                durationText(program.endMs - nowMs)
            )
        }
        return getString(R.string.schedule_ended)
    }

internal fun MainActivity.countdownWithQuietLabel(templateRes: Int, duration: String): CharSequence {
        val full = getString(templateRes, duration)
        val start = full.indexOf(duration)
        if (start < 0) {
            return full
        }
        val text = SpannableStringBuilder(full)
        val end = start + duration.length
        if (start > 0) {
            applyQuietLabel(text, 0, start)
        }
        if (end < full.length) {
            applyQuietLabel(text, end, full.length)
        }
        return text
    }

internal fun MainActivity.applyQuietLabel(text: SpannableStringBuilder, start: Int, end: Int) {
        text.setSpan(
            ForegroundColorSpan(MainActivity.COLOR_DIM), start, end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.setSpan(
            RelativeSizeSpan(0.72f), start, end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
    }

internal fun MainActivity.durationText(ms: Long): String {
        val minutes = max(1L, (ms + 59999L) / 60000L)
        if (minutes < 60) {
            return minutes.toString() + " " + getString(R.string.schedule_unit_minutes)
        }
        val hours = minutes / 60
        val rest = minutes % 60
        return (hours.toString() + " " + getString(R.string.schedule_unit_hours) + " "
                + String.format(Locale.US, "%02d", rest) + " "
                + getString(R.string.schedule_unit_minutes))
    }

internal fun MainActivity.timeRange(program: Program): String {
        return time(program.startMs) + "–" + time(program.endMs)
    }

internal fun MainActivity.buildAllScheduleRow(channelIndex: Int, nowMs: Long): View {
        val row = buildProgramRow()
        row.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                val position = scheduleRowViews.indexOf(v)
                if (position < 0) {
                    return
                }
                scheduleSelected = position
                applyScheduleSelection()
                activateScheduleSelection()
            }
        })
        bindAllScheduleRow(row, channelIndex, nowMs)
        return row
    }

internal fun MainActivity.bindAllScheduleRow(row: View, channelIndex: Int, nowMs: Long) {
        if (channelIndex < 0 || channelIndex >= channels.size) {
            return
        }
        val channel = channels.get(channelIndex)
        val isCurrent = channelIndex == currentIndex
        val entry = cache!!.epg(channel.id)
        val now: Program? = if (entry == null) null else MainActivity.Companion.nowProgram(entry.programs, nowMs)
        val next: Program? =
            if (entry == null) null else MainActivity.Companion.nextProgram(entry.programs, nowMs)
        val primaryIsNext = now == null && next != null
        val primary = if (now != null) now else next
        val hasProgram = primary != null && !TextUtils.isEmpty(primary.title)
        val loading = entry == null && cache!!.isEpgLoading(channel.id)
        if (!hasProgram && !loading) {
            // Нет данных о передаче — не показываем строку канала в программе.
            row.setVisibility(View.GONE)
            return
        }
        row.setVisibility(View.VISIBLE)

        if (hasProgram) {
            bindProgramRow(row, primary!!, nowMs)
        } else {
            val title = row.findViewWithTag<View?>("title") as TextView
            title.setText(R.string.schedule_loading)
            title.setTextColor(MainActivity.COLOR_MUTED)
            title.setTypeface(null, Typeface.NORMAL)
            row.findViewWithTag<View?>("countdown").setVisibility(View.GONE)
            row.findViewWithTag<View?>("range").setVisibility(View.GONE)
            row.findViewWithTag<View?>("progress").setVisibility(View.GONE)
        }

        // Номер канала — второстепенная информация: он идёт последним в строке
        // канала рядом с названием, а не отдельной колонкой слева.
        val info = SpannableStringBuilder()
        if (isCurrent) {
            val dotStart = info.length
            info.append("● ")
            info.setSpan(
                ForegroundColorSpan(MainActivity.COLOR_LIVE), dotStart, info.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        if (primaryIsNext) {
            info.append(getString(R.string.schedule_next)).append(" · ")
        }
        val name = if (TextUtils.isEmpty(channel.name))
            getString(R.string.channel_generic)
        else
            channel.name
        // Номер отдельной цифрой не печатается: провайдер обычно уже включает
        // его в название («04 НТВ»), и строка канала начинается с имени.
        info.append(name)
        // Знак избранного в строке всегда на месте: ★ у избранного канала,
        // пустая ☆ у остальных — по ней видно, что канал можно добавить.
        val channelFavourite = isFavourite(channel)
        val starStart = info.length
        info.append(" ").append(favouriteMark(channelFavourite))
        info.setSpan(
            ForegroundColorSpan(favouriteMarkColor(channelFavourite)), starStart, info.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        if (now != null && next != null && !TextUtils.isEmpty(next.title)) {
            info.append(" · ").append(getString(R.string.schedule_channel_next, next.title))
        }
        val infoView = row.findViewWithTag<View?>("info") as TextView
        // Ведущая передача строки может прийти из каталога: метка стоит в конце
        // строки канала, как и в списке текущего канала.
        infoView.setText(
            if (IptvMerge.isIptvProgram(primary)) IptvLabel.marked(this, info) else info
        )
        // Текущая передача, как и в списке текущего канала, получает две строки.
        val current = primary != null && primary.startMs <= nowMs && nowMs < primary.endMs
        infoView.setMaxLines(if (current) 2 else 1)
        row.setContentDescription(
            (if (primary == null) "" else primary.title + ", ")
                    + info.toString()
                    + if (IptvMerge.isIptvProgram(primary))
                        " · " + getString(R.string.iptv_mark_desc) else ""
        )
    }

internal fun MainActivity.applyScheduleSelection() {
        ensureSelectableScheduleRow()
        for (i in scheduleRowViews.indices) {
            val row = scheduleRowViews.get(i)
            val selected = i == scheduleSelected
            row.setSelected(selected)
            if (selected) {
                row.setBackground(plate(UiTokens.SELECTED_SOFT, dp(10)))
                row.setAlpha(1f)
            } else {
                row.setBackground(null)
                row.setAlpha(if (scheduleRowPast.get(i) == true) 0.55f else 1f)
            }
        }
        // Список и «все каналы» выбирают передачу здесь, а не в сетке:
        // подпись под заголовком обязана идти за тем же выбором.
        updateScheduleProgramTitle()
    }

internal fun MainActivity.ensureSelectableScheduleRow() {
        val count = scheduleRowViews.size
        if (count == 0) {
            scheduleSelected = -1
            return
        }
        if (scheduleSelected >= 0 && scheduleSelected < count && scheduleRowViews.get(
                scheduleSelected
            ).getVisibility() == View.VISIBLE
        ) {
            return
        }
        for (i in 0..<count) {
            if (scheduleRowViews.get(i).getVisibility() == View.VISIBLE) {
                scheduleSelected = i
                return
            }
        }
        scheduleSelected = -1
    }

internal fun MainActivity.moveScheduleSelection(delta: Int) {
        val count = scheduleRowViews.size
        if (count == 0) {
            return
        }
        if (scheduleSelected < 0) {
            ensureSelectableScheduleRow()
            applyScheduleSelection()
            scrollScheduleToSelection()
            return
        }
        var next = scheduleSelected
        while (true) {
            next += delta
            if (next < 0 || next >= count) {
                return
            }
            if (scheduleRowViews.get(next).getVisibility() == View.VISIBLE) {
                break
            }
        }
        if (next == scheduleSelected) {
            return
        }
        scheduleSelected = next
        applyScheduleSelection()
        scrollScheduleToSelection()
        Log.i(
            MainActivity.TAG, ("программа передач: выбрана " + (scheduleSelected + 1)
                    + " из " + count)
        )
    }

internal fun MainActivity.activateScheduleSelection() {
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_ALL) {
            if (scheduleSelected < 0 || scheduleSelected >= scheduleChannelIndexes.size) {
                return
            }
            val channelIndex = scheduleChannelIndexes.get(scheduleSelected)!!
            if (channelIndex == currentIndex) {
                closeSchedule()
                return
            }
            if (tuneAt(channelIndex)) {
                closeSchedule()
            }
            return
        }
        closeSchedule()
    }

internal fun MainActivity.selectedScheduleProgram(): Program? {
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_GRID) {
            return if (epgGrid == null) null else epgGrid!!.selectedProgram()
        }
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_ALL) {
            if (scheduleSelected < 0 || scheduleSelected >= scheduleChannelIndexes.size) {
                return null
            }
            val channelIndex = scheduleChannelIndexes.get(scheduleSelected)!!
            if (channelIndex < 0 || channelIndex >= channels.size) {
                return null
            }
            val entry = cache!!.epg(channels.get(channelIndex).id)
            if (entry == null) {
                return null
            }
            val nowMs = System.currentTimeMillis()
            val now: Program? = MainActivity.Companion.nowProgram(entry.programs, nowMs)
            return if (now != null) now else MainActivity.Companion.nextProgram(entry.programs, nowMs)
        }
        if (scheduleSelected < 0 || scheduleSelected >= schedulePrograms.size) {
            return null
        }
        return schedulePrograms.get(scheduleSelected)
    }

internal fun MainActivity.selectScheduleCurrentNow(): Boolean {
        if (scheduleRowViews.isEmpty()) {
            return false
        }
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_ALL) {
            var position = -1
            for (i in scheduleChannelIndexes.indices) {
                if (scheduleChannelIndexes.get(i) == currentIndex) {
                    position = i
                    break
                }
            }
            if (position < 0) {
                return false
            }
            scheduleSelected = position
        } else {
            val index = currentScheduleProgramIndex(System.currentTimeMillis())
            if (index < 0 || index >= scheduleRowViews.size) {
                return false
            }
            scheduleSelected = index
        }
        applyScheduleSelection()
        return true
    }

internal fun MainActivity.currentScheduleProgramIndex(nowMs: Long): Int {
        val count = min(schedulePrograms.size, scheduleRowViews.size)
        for (i in 0..<count) {
            val program = schedulePrograms.get(i)
            if (program.startMs <= nowMs && nowMs < program.endMs) {
                return i
            }
        }
        for (i in 0..<count) {
            if (schedulePrograms.get(i).startMs > nowMs) {
                return i
            }
        }
        return if (count > 0) 0 else -1
    }

internal fun MainActivity.scrollScheduleToSelection(immediate: Boolean = false) {
        if (scheduleScroll == null || scheduleSelected < 0 || scheduleSelected >= scheduleRowViews.size) {
            return
        }
        val row = scheduleRowViews.get(scheduleSelected)
        // Панель могла быть ещё GONE в момент построения строк: ждём раскладку,
        // иначе getTop()==0 и прокрутка к текущей передаче не срабатывает.
        scheduleScroll.postDelayed(object : Runnable {
            override fun run() {
                val y = scrollRowToCenter(scheduleScroll, row, immediate)
                Log.i(
                    MainActivity.TAG, ("программа передач: прокрутка к передаче "
                            + (scheduleSelected + 1) + " (y=" + y + ")")
                )
            }
        }, 80)
    }

internal fun MainActivity.scrollRowToCenter(scroll: ScrollView?, row: View?, immediate: Boolean): Int {
        if (scroll == null || row == null) {
            return 0
        }
        val viewport = scroll.getHeight()
        val content = scroll.getChildAt(0)
        val contentHeight = if (content == null) 0 else content.getHeight()
        val max = max(0, contentHeight - viewport)
        val rowHeight = if (row.getHeight() > 0) row.getHeight() else row.getBottom() - row.getTop()
        var y = row.getTop() + rowHeight / 2 - viewport / 2
        y = max(0, min(max, y))
        if (immediate) {
            scroll.scrollTo(0, y)
        } else {
            scroll.smoothScrollTo(0, y)
        }
        return y
    }

internal fun MainActivity.handleScheduleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_GRID && epgGrid != null && epgGrid!!.handleKey(
                keyCode,
                repeatCount
            )
        ) {
            return true
        }
        // CH± и «последний канал» переключают эфир (маршрутизатор), выбор в
        // программе листают стрелки.
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            moveScheduleSelection(-1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            moveScheduleSelection(+1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
            || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        ) {
            // В единственной временной шкале горизонтальные клавиши не нужны.
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            activateScheduleSelection()
            return true
        }
        if (MainActivity.isGuideKey(keyCode)) {
            // Программа уже открыта: GUIDE закрывает её, как на телевизоре.
            closeSchedule()
            return true
        }
        if (MainActivity.isChannelListKey(keyCode)) {
            closeSchedule()
            openChannelList()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_INFO) {
            closeSchedule()
            toggleInfo()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_GREEN || keyCode == KeyEvent.KEYCODE_BOOKMARK || keyCode == KeyEvent.KEYCODE_STAR) {
            // В программе передач ★ относится к выбранной телепередаче.
            val program = selectedScheduleProgram()
            if (program != null) {
                toggleFavouriteProgram(program)
            } else {
                showChip(getString(R.string.favourite_program_no_title))
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_BLUE) {
            // Вкладок больше нет: синяя не переключает вид.
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_YELLOW) {
            createReminderForSelection()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK) {
            showChip(live!!.nextAudio().replace('\n', ' '))
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_CAPTIONS) {
            showChip(live!!.toggleSubtitles().replace('\n', ' '))
            return true
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            closeSchedule()
            startDigitInput(keyCode)
            return true
        }
        return false
    }

internal fun MainActivity.startDigitInput(keyCode: Int) {
        if (infoVisible) {
            hideInfo()
        }
        if (listOpen) {
            closeChannelList()
        }
        digits.append(('0'.code + (keyCode - KeyEvent.KEYCODE_0)).toChar())
        handler.removeCallbacks(applyDigits)
        handler.postDelayed(applyDigits, MainActivity.DIGIT_MS)
        showChip(getString(R.string.digit_chip, digits), MainActivity.DIGIT_MS)
    }

internal fun MainActivity.buildListPanel(root: FrameLayout) {
        if (listPanel != null) {
            return
        }
        listPanel = dialogLayer()
        root.addView(
            listPanel, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val panel = LinearLayout(this)
        panel.setOrientation(LinearLayout.VERTICAL)
        panel.setBackground(panelBackground())
        panel.setPadding(dp(10), dp(20), dp(10), dp(12))
        val panelParams = FrameLayout.LayoutParams(
            (getResources().getDisplayMetrics().widthPixels * 0.34f).toInt(),
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.START
        )
        listPanel!!.addView(panel, panelParams)

        val header = LinearLayout(this)
        header.setOrientation(LinearLayout.HORIZONTAL)
        header.setGravity(Gravity.CENTER_VERTICAL)
        val headerParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        headerParams.leftMargin = dp(12)
        headerParams.rightMargin = dp(12)
        panel.addView(header, headerParams)

        val title = TextView(this)
        title.setText(R.string.list_title)
        title.setTextColor(MainActivity.COLOR_INK)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        title.setTypeface(title.getTypeface(), Typeface.BOLD)
        header.addView(
            title, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        )

        listCount = TextView(this)
        listCount!!.setTextColor(MainActivity.COLOR_MUTED)
        listCount!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        header.addView(
            listCount, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val tabs = LinearLayout(this)
        tabs.setOrientation(LinearLayout.HORIZONTAL)
        tabs.setGravity(Gravity.CENTER_VERTICAL)
        val tabsParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        tabsParams.leftMargin = dp(12)
        tabsParams.rightMargin = dp(12)
        tabsParams.topMargin = dp(8)
        tabsParams.bottomMargin = dp(2)
        panel.addView(tabs, tabsParams)
        listTabAll = addFilterTab(tabs, R.string.list_filter_all)
        listTabFavorites = addFilterTab(tabs, R.string.list_filter_favourites)
        listTabAll!!.label.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                setFavouritesFilter(false)
            }
        })
        listTabFavorites!!.label.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                setFavouritesFilter(true)
            }
        })

        listView = ListView(this)
        listView!!.setDivider(null)
        listView!!.setDividerHeight(0)
        listView!!.setSelector(ColorDrawable(Color.TRANSPARENT))
        listView!!.setFocusable(false)
        listView!!.setItemsCanFocus(false)
        listView!!.setCacheColorHint(Color.TRANSPARENT)
        listView!!.setVerticalScrollBarEnabled(false)
        listView!!.setOverScrollMode(View.OVER_SCROLL_NEVER)
        listAdapter = ChannelAdapter(this)
        listView!!.setAdapter(listAdapter)
        val listParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        listParams.topMargin = dp(2)
        panel.addView(listView, listParams)

        listEmpty = TextView(this)
        listEmpty!!.setTextColor(MainActivity.COLOR_MUTED)
        listEmpty!!.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        listEmpty!!.setGravity(Gravity.CENTER)
        listEmpty!!.setLineSpacing(dp(4).toFloat(), 1f)
        listEmpty!!.setPadding(dp(16), dp(28), dp(16), dp(28))
        listEmpty!!.setVisibility(View.GONE)
        panel.addView(
            listEmpty, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        val hint = TextView(this)
        hint.setText(R.string.hint_channel_list)
        hint.setTextColor(MainActivity.COLOR_MUTED)
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        hint.setPadding(dp(12), dp(10), dp(8), 0)
        panel.addView(
            hint, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

internal fun MainActivity.buildFavouriteProgramsPanel(root: FrameLayout) {
        if (favouriteProgramsPanel != null) {
            return
        }
        favouriteProgramsPanel = dialogLayer()
        root.addView(
            favouriteProgramsPanel, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val card = LinearLayout(this)
        card.setOrientation(LinearLayout.VERTICAL)
        // Фон правой панели зеркалит левую: та же плотность у внешнего края.
        card.setBackground(rightPanelBackground())
        card.setPadding(dp(20), dp(22), dp(20), dp(14))
        val cardParams = FrameLayout.LayoutParams(
            (getResources().getDisplayMetrics().widthPixels * 0.34f).toInt(),
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.END
        )
        favouriteProgramsPanel!!.addView(card, cardParams)

        // Заголовок и счётчик передач не рисуем: вкладки должны стоять на
        // одном и том же месте при переключении, без скачка по вертикали.
        val rightTabs = LinearLayout(this)
        rightTabs.setOrientation(LinearLayout.HORIZONTAL)
        rightTabs.setGravity(Gravity.CENTER_VERTICAL)
        val rightTabsParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rightTabsParams.topMargin = dp(10)
        card.addView(rightTabs, rightTabsParams)

        val programsBox = rightTabBox(rightTabs, R.string.favourites_panel_title)
        rightTabPrograms = programsBox.getChildAt(0) as TextView
        rightTabProgramsBar = programsBox.getChildAt(1)
        val settingsBox = rightTabBox(rightTabs, R.string.settings_title)
        rightTabSettings = settingsBox.getChildAt(0) as TextView
        rightTabSettingsBar = settingsBox.getChildAt(1)
        rightTabPrograms!!.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                showRightTab(0)
            }
        })
        rightTabSettings!!.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                showRightTab(1)
            }
        })

        rightProgramsContent = LinearLayout(this)
        rightProgramsContent!!.setOrientation(LinearLayout.VERTICAL)
        card.addView(
            rightProgramsContent, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        val hint = TextView(this)
        hint.setText(R.string.favourites_panel_hint)
        hint.setTextColor(MainActivity.COLOR_MUTED)
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        val hintParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hintParams.topMargin = dp(4)
        hintParams.bottomMargin = dp(8)
        rightProgramsContent!!.addView(hint, hintParams)

        favouriteProgramsScroll = ScrollView(this)
        favouriteProgramsScroll!!.setFillViewport(true)
        favouriteProgramsScroll!!.setVerticalScrollBarEnabled(false)
        favouriteProgramsScroll!!.setOverScrollMode(View.OVER_SCROLL_NEVER)
        favouriteProgramRows = LinearLayout(this)
        favouriteProgramRows!!.setOrientation(LinearLayout.VERTICAL)
        favouriteProgramsScroll!!.addView(
            favouriteProgramRows, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        rightProgramsContent!!.addView(
            favouriteProgramsScroll, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )

        val add = LinearLayout(this)
        add.setOrientation(LinearLayout.VERTICAL)
        add.setBackground(plate(UiTokens.ACCENT_SOFT, dp(12)))
        add.setPadding(dp(14), dp(10), dp(14), dp(10))
        add.setClickable(true)
        add.setOnClickListener(object : View.OnClickListener {
            override fun onClick(v: View?) {
                openProgramPickerFromFavourites()
            }
        })
        val addParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        addParams.topMargin = dp(8)
        rightProgramsContent!!.addView(add, addParams)
        favouritePanelAddView = add

        val addTitle = TextView(this)
        addTitle.setText(R.string.favourites_panel_add)
        addTitle.setTextColor(MainActivity.COLOR_ACCENT)
        addTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        addTitle.setTypeface(addTitle.getTypeface(), Typeface.BOLD)
        add.addView(
            addTitle, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val addHint = TextView(this)
        addHint.setText(R.string.favourites_panel_add_hint)
        addHint.setTextColor(MainActivity.COLOR_MUTED)
        addHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        val addHintParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        addHintParams.topMargin = dp(2)
        add.addView(addHint, addHintParams)

        val footer = TextView(this)
        footer.setText(R.string.hint_favourites_panel)
        footer.setTextColor(MainActivity.COLOR_MUTED)
        footer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        val footerParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        footerParams.topMargin = dp(10)
        rightProgramsContent!!.addView(footer, footerParams)

        rightSettingsContainer = FrameLayout(this)
        rightSettingsContainer!!.setVisibility(View.GONE)
        rightSettingsView = RightSettingsView(this, this)
        rightSettingsContainer!!.addView(
            rightSettingsView!!.view(), FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        card.addView(
            rightSettingsContainer, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
    }

internal fun MainActivity.rightTabBox(parent: LinearLayout, textRes: Int): LinearLayout {
        val box = LinearLayout(this)
        box.setOrientation(LinearLayout.VERTICAL)
        val tab = TextView(this)
        tab.setText(textRes)
        tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        tab.setTextColor(MainActivity.COLOR_MUTED)
        tab.setPadding(0, dp(4), 0, dp(4))
        box.addView(
            tab, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        val bar = View(this)
        bar.setBackgroundColor(MainActivity.COLOR_ACCENT)
        bar.setVisibility(View.INVISIBLE)
        box.addView(
            bar, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2)
            )
        )
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.rightMargin = dp(18)
        parent.addView(box, params)
        return box
    }

internal fun MainActivity.showRightTab(tab: Int) {
        if (rightProgramsContent == null || rightSettingsContainer == null) {
            return
        }
        rightTab = tab
        val programs = tab == 0
        rightProgramsContent!!.setVisibility(if (programs) View.VISIBLE else View.GONE)
        rightSettingsContainer!!.setVisibility(if (programs) View.GONE else View.VISIBLE)
        rightTabPrograms!!.setTextColor(if (programs) MainActivity.COLOR_ACCENT else MainActivity.COLOR_MUTED)
        rightTabSettings!!.setTextColor(if (programs) MainActivity.COLOR_MUTED else MainActivity.COLOR_ACCENT)
        rightTabProgramsBar!!.setVisibility(if (programs) View.VISIBLE else View.INVISIBLE)
        rightTabSettingsBar!!.setVisibility(if (programs) View.INVISIBLE else View.VISIBLE)
        if (!programs && rightSettingsView != null) {
            rightSettingsView!!.refresh()
        }
        maybeSaveUiSnapshot()
    }

internal fun MainActivity.createLiveController() {
        live = LiveTv(this, liveBox!!, object : LiveTv.Fallback {
            override fun onTuneFailed(inputId: String?, channelUri: Uri?, reason: String) {
                Log.w(MainActivity.TAG, "tune failed: " + inputId + " · " + reason)
                runOnUiThread(object : Runnable {
                    override fun run() {
                        // Красная метка на канале: зритель видит, что сбой
                        // сигнала, даже если ошибка пришла до открытия списка.
                        currentChannel()?.let {
                            currentSignalError = true
                            signalErrorChannels.add(it.id)
                        }
                        requestStageUpdate()
                        // Настройка не удалась: тишину после затухания не держим.
                        if (fader != null) {
                            fader!!.restore()
                        }
                        handler.removeCallbacks(fadeInFallback)
                        if (!hasChannelListings()) {
                            // Android 5.x: канал не открылся — объясняем, что
                            // список каналов на этой версии недоступен.
                            showListingsUnavailable()
                            return
                        }
                        if (currentChannel() == null) {
                            // Канала нет вовсе: оставляем причину на экране,
                            // а не плашку над пустым фоном.
                            showStageProblem(
                                MainActivity.PROBLEM_TUNE_FAILED,
                                getString(R.string.error_tune_failed, reason)
                            )
                            return
                        }
                        showMessage(getString(R.string.error_tune_failed, reason))
                    }
                })
            }
        }, object : LiveTv.Listener {
            override fun onLiveChanged(note: String) {
                runOnUiThread(object : Runnable {
                    override fun run() {
                        if (sessionSuspended) {
                            return
                        }
                        Log.i(MainActivity.TAG, "live: " + note.replace('\n', ' '))
                        // Сессия оборвалась/не поднялась — экран канала уже
                        // показывает состояние, а tune пробуем сами.
                        if (!live!!.isActive() && !reconnectPosted) {
                            reconnectPosted = true
                            handler.postDelayed(signalReconnect, 1200L)
                        } else if (this@createLiveController.isVideoReady) {
                            reconnectAttempts = 0
                        }
                        // События сигнала/дорожек приходят пачками: собираем их в
                        // одно обновление экрана и одно обновление панели.
                        if (infoVisible) {
                            scheduleInfoRefresh()
                        }
                        requestStageUpdate()
                    }
                })
            }

            override fun onChannelChanged(channelUri: Uri) {
                // Тюнер переключил канал сам: незавершённый ввод номера начинается
                // заново — новые цифры не продолжают прежние.
                runOnUiThread(object : Runnable {
                    override fun run() {
                        if (sessionSuspended) {
                            return
                        }
                        cancelDigits()
                        hideChip()
                        if (scheduleOpen) {
                            renderSchedule(currentChannel())
                        }
                        // В мультивью подпись первой панели обязана соответствовать
                        // факту: канал мог переключить сам тюнер.
                        refreshMultiLabels()
                        // Тюнер переключил канал сам (вендорский broadcast):
                        // звук возвращаем, дождавшись нового сигнала или таймаута.
                        if (fader != null && fader!!.isAwaitingIn()) {
                            handler.removeCallbacks(fadeInFallback)
                            handler.postDelayed(fadeInFallback, MainActivity.SWITCH_AUDIO_RETUNE_MS)
                        }
                    }
                })
            }
        })
        // Видеослой всегда виден: диалог «О программе» его не прячет.
        live!!.setVideoVisible(true)
        fader = ChannelFader(handler, object : VolumeSink {
            override fun setVolume(volume: Float): Boolean {
                return live != null && live!!.setRelativeVolume(volume)
            }
        })
        fader!!.configure(debugAudioFadeMs.toLong())
    }

internal fun MainActivity.showMessage(text: String) {
        if (messageView == null) {
            return
        }
        if ((settingsPanel != null && settingsPanel!!.isOpen())
            || (diagnosticsPanel != null && diagnosticsPanel!!.isOpen())
        ) {
            // Экран настроек/диагностики — модальный: фоновая ошибка не должна
            // перекрывать его содержимое. Она останется в журнале.
            Log.i(MainActivity.TAG, "сообщение скрыто настройками: " + text.replace('\n', ' '))
            return
        }
        // Сообщение — уже видимый результат загрузки; экран «настраиваю»
        // уступает ошибке.
        startupLoading = false
        if (stageShown && currentChannel() == null && !stageProblemShown) {
            // Канала ещё нет: экран «настраиваю» не должен висеть под ошибкой.
            // Экран проблемы не гасим: под плашкой должна оставаться причина, а
            // не пустой фон — иначе зритель снова видел бы пустоту.
            hideStage()
        }
        messageView!!.setText(text)
        messageView!!.setVisibility(View.VISIBLE)
        messageView!!.bringToFront()
        handler.removeCallbacks(hideMessage)
        handler.postDelayed(hideMessage, MainActivity.MESSAGE_MS)
    }

internal fun MainActivity.hideMessage() {
        handler.removeCallbacks(hideMessage)
        if (messageView != null) {
            messageView!!.setVisibility(View.GONE)
        }
    }

internal fun MainActivity.showChip(text: String, durationMs: Long = MainActivity.CHIP_MS) {
        // Любая новая подсказка снимает прежнее предложение перехода по OK:
        // иначе OK сработал бы уже невидимой плашке.
        favouriteOfferIndex = -1
        if (chipView == null) {
            return
        }
        chipView!!.setText(text)
        chipView!!.setVisibility(View.VISIBLE)
        chipView!!.bringToFront()
        Log.i(MainActivity.TAG, "подсказка: " + text.replace('\n', ' '))
        handler.removeCallbacks(hideChip)
        val duration = if (settings == null) durationMs else settings!!.hintDurationMs(durationMs)
        handler.postDelayed(hideChip, duration)
    }

internal fun MainActivity.hideChip() {
        // Плашки нет — переход по OK больше не предлагается.
        favouriteOfferIndex = -1
        handler.removeCallbacks(hideChip)
        if (chipView != null) {
            chipView!!.setVisibility(View.GONE)
        }
    }

internal fun MainActivity.toggleInfo() {
        cancelDigits()
        if (infoVisible) {
            hideInfo()
            return
        }
        showInfo()
    }

internal fun MainActivity.cancelDigits() {
        handler.removeCallbacks(applyDigits)
        digits.setLength(0)
    }

internal fun MainActivity.showInfo() {
        if (currentIndex < 0 || currentIndex >= channels.size) {
            showChip(getString(R.string.channel_not_selected))
            return
        }
        ensurePanelsBuilt()
        if (scheduleOpen) {
            closeSchedule()
        }
        if (listOpen) {
            closeChannelList()
        }
        if (favouriteProgramsOpen) {
            closeFavouriteProgramsPanel()
        }
        if (infoVisible) {
            return
        }
        infoVisible = true
        val openedAt = SystemClock.uptimeMillis()
        val channel = channels.get(currentIndex)
        val entry = cache!!.epg(channel.id)
        val epgAt = if (entry == null) -1L else entry.fetchedAt
        // Содержимое обычно уже построено скрыто: не собираем его заново.
        if (infoBuiltChannelId != channel.id || infoBuiltEpgAt != epgAt || infoBody!!.getChildCount() == 0) {
            refreshInfo()
        }
        infoPlate!!.setVisibility(View.VISIBLE)
        infoPlate!!.bringToFront()
        infoPlate!!.setAlpha(0f)
        infoPlate!!.setTranslationY(dp(14).toFloat())
        infoPlate!!.animate().alpha(1f).translationY(0f).setDuration(170).start()
        // Единственная кнопка окна — звезда избранного: OK на пульте
        // переключает избранное канала, о котором показана панель.
        if (infoFavChip != null) {
            infoFavChip!!.requestFocus()
        }
        // Значения сигнала и дорожек обновятся через кадр-два после показа.
        scheduleInfoRefresh()
        maybeSaveUiSnapshot()
        Log.i(
            MainActivity.TAG, ("панель информации показана: " + MainActivity.channelLabel(channels.get(currentIndex))
                    + " · " + (SystemClock.uptimeMillis() - openedAt) + " мс"
                    + (if (epgAt >= 0) " (содержимое готово)" else " (ждём программу)"))
        )
    }

internal fun MainActivity.hideInfo() {
        if (!infoVisible) {
            return
        }
        infoVisible = false
        infoPlate!!.animate().alpha(0f).translationY(dp(14).toFloat()).setDuration(140)
            .withEndAction(object : Runnable {
                override fun run() {
                    if (!infoVisible && infoPlate != null) {
                        infoPlate!!.setVisibility(View.GONE)
                    }
                }
            }).start()
        handler.removeCallbacks(favouriteWatchTick)
        handler.postDelayed(favouriteWatchTick, 700)
        Log.i(MainActivity.TAG, "панель информации скрыта")
    }

internal fun MainActivity.hideInfoNow() {
        infoVisible = false
        if (infoPlate != null) {
            infoPlate!!.animate().cancel()
            infoPlate!!.setVisibility(View.GONE)
        }
    }

internal fun MainActivity.refreshInfo() {
        if (infoPlate == null || currentIndex < 0 || currentIndex >= channels.size) {
            return
        }
        val channel = channels.get(currentIndex)
        val entry = cache!!.epg(channel.id)
        infoBuiltChannelId = channel.id
        infoBuiltEpgAt = if (entry == null) -1L else entry.fetchedAt
        infoPrewarmed = false
        val nameHasNumber: Boolean = MainActivity.channelNameHasNumber(channel)
        infoNumber!!.setVisibility(if (nameHasNumber) View.GONE else View.VISIBLE)
        infoNumber!!.setText(
            if (TextUtils.isEmpty(channel.number))
                getString(R.string.value_dash)
            else
                channel.number
        )
        infoName!!.setText(
            if (TextUtils.isEmpty(channel.name))
                getString(R.string.channel_untitled)
            else
                channel.name
        )
        infoSub!!.setText(metaLine(channel))
        updateEpgFields(channel)
        infoLiveChip!!.setVisibility(
            if (live != null && live!!.isActive())
                View.VISIBLE
            else
                View.GONE
        )
        updateInfoFavChip(isPersonalFavourite(channel))
        if (infoPipChip != null) {
            infoPipChip!!.setVisibility(if (canEnterPip()) View.VISIBLE else View.GONE)
        }
        updateInfoResyncChip(channel)

        infoBody!!.removeAllViews()
        addInfoPrograms(channel)
        addInfoStats(channel)
        val description: String = MainActivity.meaningfulDescription(channel.description)
        if (!description.isEmpty()) {
            addInfoDescription(description)
        }
        if (!infoVisible) {
            handler.removeCallbacks(prewarmPanels)
            handler.postDelayed(prewarmPanels, 150)
        }
    }

/**
 * Видимость чипа «Перенастроить»: действие нужно там, где есть чем расходить —
 * живая видеосессия ТВ-канала. Радио и закрытая сессия чипа не просят.
 */
internal fun MainActivity.updateInfoResyncChip(channel: TvApi.Channel?) {
        val chip = infoResyncChip ?: return
        val available = channel != null && isTuner(channel) && !isAudioChannel(channel)
                && live != null && live!!.isActive()
        chip.setVisibility(if (available) View.VISIBLE else View.GONE)
        chip.setTextColor(
            chipTextColor(
                if (available) MainActivity.COLOR_ACCENT else MainActivity.COLOR_MUTED
            )
        )
    }

internal fun MainActivity.updateInfoFavChip(favourite: Boolean) {
        infoFavChip!!.setVisibility(View.VISIBLE)
        infoFavChip!!.setText(if (favourite) Favourites.STAR else Favourites.HOLLOW_STAR)
        // Выключенная ☆ — тонкий контурный глиф, меньше и нейтрально серая.
        infoFavChip!!.setTextSize(
            TypedValue.COMPLEX_UNIT_SP, if (favourite) 13f else 11f
        )
        infoFavChip!!.setTextColor(
            chipTextColor(if (favourite) MainActivity.COLOR_FAV else MainActivity.COLOR_FAV_DIM)
        )
        infoFavChip!!.setContentDescription(
            getString(
                if (favourite) R.string.info_fav_remove else R.string.info_fav_add
            )
        )
    }

/**
 * Цвет текста чипа шапки панели информации.
 *
 * Подложек у чипов нет: на плашке с номером, названием и подписями программы
 * цветные «таблетки» давали визуальный шум. Нажатие и фокус по-прежнему
 * различимы — только цветом текста, без изменения геометрии.
 */
internal fun MainActivity.chipTextColor(base: Int): ColorStateList {
        val states = arrayOf(
            intArrayOf(android.R.attr.state_pressed),
            intArrayOf(android.R.attr.state_focused),
            IntArray(0)
        )
        return ColorStateList(states, intArrayOf(
            MainActivity.COLOR_INK, MainActivity.COLOR_INK, base
        ))
    }

/**
 * Переход фокуса по чипам шапки в их визуальном порядке
 * (звезда → «В окно» → «Перенастроить»); скрытые чипы пропускаются.
 * На краях фокус остаётся на месте: стрелка не уводит его через всю панель.
 */
internal fun MainActivity.moveInfoChipFocus(delta: Int) {
        val chips = ArrayList<TextView>(3)
        val fav = infoFavChip
        if (fav != null && fav.getVisibility() == View.VISIBLE) chips.add(fav)
        val pip = infoPipChip
        if (pip != null && pip.getVisibility() == View.VISIBLE) chips.add(pip)
        val resync = infoResyncChip
        if (resync != null && resync.getVisibility() == View.VISIBLE) chips.add(resync)
        if (chips.isEmpty()) {
            return
        }
        val focused = getCurrentFocus()
        val index = chips.indexOf(focused)
        val target = if (index < 0) {
            // Фокус был не на чипе: «влево» — с конца, «вправо» — с начала.
            if (delta < 0) chips.size - 1 else 0
        } else {
            (index + delta).coerceIn(0, chips.size - 1)
        }
        chips.get(target).requestFocus()
    }

/** Чип, по которому бьёт OK: сфокусированный, иначе — звезда. */
internal fun MainActivity.performInfoChipClick() {
        val focused = getCurrentFocus()
        val chip = if (focused === infoFavChip || focused === infoPipChip
            || focused === infoResyncChip
        ) {
            focused as? TextView
        } else {
            null
        }
        if (chip != null && chip.getVisibility() == View.VISIBLE) {
            chip.performClick()
        } else if (infoFavChip != null) {
            infoFavChip!!.performClick()
        }
    }

internal fun MainActivity.canEnterPip(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || isFinishing()) {
            return false
        }
        if (!getPackageManager().hasSystemFeature(
                PackageManager.FEATURE_PICTURE_IN_PICTURE
            )
        ) {
            return false
        }
        if (isInPictureInPictureMode()) {
            return false
        }
        val channel = currentChannel()
        return channel != null && !isAudioChannel(channel)
    }

internal fun MainActivity.enterPip() {
        if (Build.VERSION.SDK_INT < 26
            || !getPackageManager().hasSystemFeature(
                PackageManager.FEATURE_PICTURE_IN_PICTURE
            )
        ) {
            showChip(getString(R.string.pip_unavailable))
            return
        }
        if (!canEnterPip()) {
            return
        }
        pipReopenInfo = infoVisible
        hideInfoNow()
        hideMessage()
        hideChip()
        if (stageShown) {
            hideStage()
        }
        try {
            val builder = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
            if (Build.VERSION.SDK_INT >= 31) {
                builder.setSeamlessResizeEnabled(false)
            }
            enterPictureInPictureMode(builder.build())
            Log.i(MainActivity.TAG, "PIP: вход в маленькое окно")
        } catch (e: Throwable) {
            pipReopenInfo = false
            Log.w(MainActivity.TAG, "PIP: вход не удался: " + e)
            showChip(getString(R.string.pip_failed))
        }
    }

internal fun MainActivity.addInfoPrograms(channel: TvApi.Channel) {
        val nowMs = System.currentTimeMillis()
        val entry = cache!!.epg(channel.id)
        val now: Program? = if (entry == null) null else MainActivity.Companion.nowProgram(entry.programs, nowMs)
        val next: Program? =
            if (entry == null) null else MainActivity.Companion.nextProgram(entry.programs, nowMs)

        val block = LinearLayout(this)
        block.setOrientation(LinearLayout.VERTICAL)
        block.setBackground(plate(UiTokens.ACCENT_BLOCK, dp(14)))
        block.setPadding(dp(18), dp(12), dp(18), dp(12))

        if (entry == null && cache!!.isEpgLoading(channel.id)) {
            addInfoProgramRow(
                block, R.string.info_label_now,
                getString(R.string.schedule_loading), "", false
            )
        } else {
            // Нет данных о передаче — блок «сейчас/далее» не показываем.
            if (now != null && !TextUtils.isEmpty(now.title)) {
                addInfoProgramRow(
                    block, R.string.info_label_now, now.title,
                    iptvMeta(now, timeRange(now) + " · " + countdownText(now, nowMs)), true
                )
            }
            if (next != null && !TextUtils.isEmpty(next.title)) {
                addInfoProgramRow(
                    block, R.string.info_label_next, next.title,
                    iptvMeta(next, timeRange(next) + " · " + countdownText(next, nowMs)), false
                )
            }
        }
        if (block.getChildCount() == 0) {
            return
        }
        infoBody!!.addView(
            block, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

/**
 * Строка передачи с тихой меткой «iptv», если передача пришла из каталога.
 *
 * Метка одна и та же во всей программе передач и в панели информации: само
 * слово «iptv» приглушённым цветом и уменьшенным кеглем. Без неё передачу
 * каталога не отличить от эфирной, а приоритет у эфира — тишина здесь была бы
 * умолчанием о чужом источнике.
 */
internal fun MainActivity.iptvMeta(program: Program?, meta: CharSequence?): CharSequence? {
        if (!IptvMerge.isIptvProgram(program)) return meta
        return IptvLabel.marked(this, meta)
    }

internal fun MainActivity.addInfoProgramRow(
        parent: LinearLayout, labelRes: Int,
        title: String?, meta: CharSequence?, highlighted: Boolean
    ) {
        val row = LinearLayout(this)
        row.setOrientation(LinearLayout.HORIZONTAL)
        row.setGravity(Gravity.TOP)

        val label = TextView(this)
        label.setText(labelRes)
        label.setTextColor(if (highlighted) MainActivity.COLOR_ACCENT else MainActivity.COLOR_MUTED)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        label.setLetterSpacing(0.1f)
        label.setPadding(0, dp(3), dp(12), 0)
        row.addView(
            label, LinearLayout.LayoutParams(
                dp(72), ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val content = LinearLayout(this)
        content.setOrientation(LinearLayout.VERTICAL)
        if (TextUtils.isEmpty(title)) {
            return
        }
        val value = TextView(this)
        // Звезда в строке всегда на месте: ★ у избранной передачи,
        // пустая ☆ у остальных.
        value.setText(programTitleText(title))
        value.setTextColor(if (highlighted) MainActivity.COLOR_INK else MainActivity.COLOR_MUTED)
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (highlighted) 18f else 14f)
        if (highlighted) {
            value.setTypeface(value.getTypeface(), Typeface.BOLD)
        }
        value.setSingleLine(true)
        value.setEllipsize(TextUtils.TruncateAt.END)
        content.addView(
            value, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        if (!TextUtils.isEmpty(meta)) {
            val detail = TextView(this)
            detail.setText(meta)
            detail.setTextColor(MainActivity.COLOR_DIM)
            detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            detail.setSingleLine(true)
            detail.setEllipsize(TextUtils.TruncateAt.END)
            val detailParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            detailParams.topMargin = dp(3)
            content.addView(detail, detailParams)
        }
        row.addView(
            content, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        )

        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.topMargin = dp(6)
        parent.addView(row, params)
    }

internal fun MainActivity.addInfoStats(channel: TvApi.Channel) {
        val cells: MutableList<Array<CharSequence?>?> = ArrayList<Array<CharSequence?>?>()
        cells.add(arrayOf<CharSequence?>(getString(R.string.info_label_signal), signalValue()))
        cells.add(arrayOf<CharSequence?>(getString(R.string.info_label_tracks), tracksText()))
        cells.add(arrayOf<CharSequence?>(getString(R.string.info_label_audio), audioText()))
        val quality = qualityText()
        if (!quality.isEmpty()) {
            cells.add(arrayOf<CharSequence?>(getString(R.string.info_label_quality), quality))
        }
        val access = accessText(channel)
        if (!access.isEmpty()) {
            cells.add(arrayOf<CharSequence?>(getString(R.string.info_label_access), access))
        }
        cells.add(
            arrayOf<CharSequence?>(
                getString(R.string.info_label_input),
                shortId(channel.inputId)
            )
        )
        // Сведения каталога стоят после тюнерных: тюнер главнее, и его поля
        // читаются первыми. Ни одно поле тюнера каталог не переписывает —
        // добавляется только то, чего в эфире нет.
        val facts = iptvFacts(channel)
        if (facts != null) {
            // Категория каталога приходит латинской меткой («general», «kids»):
            // в панели она называется словами интерфейса.
            val group = IptvLabel.categoryLabel(this, facts.channel.group)
            if (!TextUtils.isEmpty(group)) {
                cells.add(arrayOf<CharSequence?>(getString(R.string.info_label_category), group))
            }
            // Языка в каталоге нет: страна ленты одна, и поле всегда пустое —
            // строка «ЯЗЫК» была бы мёртвой. Сайт даётся коротким хостом.
            val site = IptvSource.shortHost(facts.channel.website)
            if (!site.isEmpty()) {
                cells.add(arrayOf<CharSequence?>(getString(R.string.info_label_site), site))
            }
        }

        val grid = LinearLayout(this)
        grid.setOrientation(LinearLayout.VERTICAL)
        var i = 0
        while (i < cells.size) {
            val row = LinearLayout(this)
            row.setOrientation(LinearLayout.HORIZONTAL)
            addInfoCell(row, cells.get(i)!![0], cells.get(i)!![1])
            if (i + 1 < cells.size) {
                addInfoCell(row, cells.get(i + 1)!![0], cells.get(i + 1)!![1])
            } else {
                row.addView(
                    View(this), LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    )
                )
            }
            grid.addView(
                row, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            i += 2
        }
        val gridParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        gridParams.topMargin = dp(10)
        infoBody!!.addView(grid, gridParams)
        if (facts != null) {
            addInfoIptvSource(facts)
        }
    }

    /**
     * Сведения каталога IPTV для канала: null — дополнения нет.
     *
     * Единственная точка входа для интерфейса: [LiveCache.facts] отдаёт
     * значение только когда настройка включена, канал сопоставлен и сверка
     * уже была. Поэтому панель информации не проверяет три условия сама и не
     * может показать «полувключённое» дополнение.
     */
    internal fun MainActivity.iptvFacts(channel: TvApi.Channel?): IptvFacts? {
        if (channel == null) return null
        val holder = cache ?: return null
        return holder.facts(channel.id)
    }

    /**
     * Одна честная строка источника под сеткой: «IPTV · iptv-org · 05.11 12:40».
     * Зритель видит, откуда взялись дополненные поля, и что это каталог, а не
     * эфир. Строка приглушена: она поясняет, а не спорит с данными канала.
     */
    internal fun MainActivity.addInfoIptvSource(facts: IptvFacts) {
        val status = IptvSync.get(this).status()
        val line = TextView(this)
        line.setText(IptvLabel.sourceLine(this, facts.source, status.lastSyncAt))
        line.setTextColor(MainActivity.COLOR_DIM)
        line.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        line.setLetterSpacing(0.04f)
        line.setSingleLine(true)
        line.setEllipsize(TextUtils.TruncateAt.END)
        line.setContentDescription(getString(R.string.info_iptv_source_desc))
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.topMargin = dp(6)
        infoBody!!.addView(line, params)
    }

internal fun MainActivity.addInfoCell(row: LinearLayout, label: CharSequence?, value: CharSequence?) {
        val cell = LinearLayout(this)
        cell.setOrientation(LinearLayout.VERTICAL)
        cell.setPadding(0, dp(5), dp(20), dp(5))

        val key = TextView(this)
        key.setText(label)
        key.setTextColor(MainActivity.COLOR_MUTED)
        key.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        key.setLetterSpacing(0.08f)
        cell.addView(
            key, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val `val` = TextView(this)
        `val`.setText(value)
        `val`.setTextColor(MainActivity.COLOR_INK)
        `val`.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        `val`.setMaxLines(2)
        `val`.setEllipsize(TextUtils.TruncateAt.END)
        val valParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        valParams.topMargin = dp(2)
        cell.addView(`val`, valParams)

        row.addView(
            cell, LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        )
    }

internal fun MainActivity.addInfoDescription(description: String?) {
        val block = LinearLayout(this)
        block.setOrientation(LinearLayout.VERTICAL)

        val label = TextView(this)
        label.setText(R.string.info_label_description)
        label.setTextColor(MainActivity.COLOR_MUTED)
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
        label.setLetterSpacing(0.08f)
        block.addView(
            label, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val text = TextView(this)
        text.setText(description)
        text.setTextColor(MainActivity.COLOR_DIM)
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        text.setMaxLines(3)
        text.setEllipsize(TextUtils.TruncateAt.END)
        val textParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        textParams.topMargin = dp(3)
        block.addView(text, textParams)

        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        params.topMargin = dp(10)
        infoBody!!.addView(block, params)
    }

internal fun MainActivity.signalValue(): CharSequence {
        var color: Int = MainActivity.COLOR_MUTED
        if (live != null && live!!.isActive()) {
            val channel = currentChannel()
            if (channel != null && isAudioChannel(channel)) {
                color = MainActivity.COLOR_ACCENT
            } else {
                when (live!!.videoStatus()) {
                    LiveTv.VIDEO_AVAILABLE -> color = UiTokens.GREEN
                    LiveTv.VIDEO_WAITING -> color = UiTokens.FAVOURITE
                    LiveTv.VIDEO_UNAVAILABLE -> color = MainActivity.COLOR_LIVE
                    else -> color = MainActivity.COLOR_MUTED
                }
            }
        }
        val text = SpannableStringBuilder("● ")
        text.setSpan(
            ForegroundColorSpan(color), 0, 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        text.append(signalText())
        return text
    }

internal fun MainActivity.metaLine(channel: TvApi.Channel): String {
        val parts: MutableList<String?> = ArrayList<String?>()
        parts.add(serviceLabel(channel.serviceType))
        val resolution: String = MainActivity.resolutionLabel(channel.videoResolution)
        if (!resolution.isEmpty()) {
            parts.add(resolution)
        }
        if (!TextUtils.isEmpty(channel.videoFormat)) {
            parts.add(channel.videoFormat)
        }
        val audio = if (live == null) 0 else live!!.count(TvTrackInfo.TYPE_AUDIO)
        if (audio > 1) {
            parts.add(
                getResources().getQuantityString(
                    R.plurals.tracks_count, audio, audio
                )
            )
        }
        return TextUtils.join(" · ", parts)
    }

internal fun MainActivity.serviceLabel(serviceType: String?): String {
        if (TextUtils.isEmpty(serviceType) || "—" == serviceType) {
            return getString(R.string.value_dash)
        }
        if (serviceType!!.endsWith("AUDIO_VIDEO")) {
            return getString(R.string.service_tv)
        }
        if (serviceType.endsWith("AUDIO")) {
            return getString(R.string.service_radio)
        }
        return serviceType.replace("SERVICE_TYPE_", "")
    }

internal fun MainActivity.signalText(): String {
        val base: String
        if (live == null || !live!!.isActive()) {
            base = getString(R.string.signal_no_session)
        } else {
            val channel = currentChannel()
            if (channel != null && isAudioChannel(channel)) {
                base = getString(R.string.signal_audio_only)
            } else {
                when (live!!.videoStatus()) {
                    LiveTv.VIDEO_AVAILABLE -> base = getString(R.string.signal_available)
                    LiveTv.VIDEO_WAITING -> base = getString(R.string.signal_waiting)
                    LiveTv.VIDEO_UNAVAILABLE -> base = getString(
                        R.string.signal_unavailable_reason,
                        reasonText(live!!.videoUnavailableReason())
                    )

                    else -> base = getString(R.string.value_no_data)
                }
            }
        }
        val level = signalLevelLabel()
        return if (level.isEmpty())
            base
        else
            getString(R.string.signal_with_level, base, level)
    }

internal fun MainActivity.signalLevelLabel(): String {
        if (live == null || !live!!.isActive() || !signalLevelSupported()) {
            return ""
        }
        when (live!!.signalStrength()) {
            TvInputManager.SIGNAL_STRENGTH_STRONG -> return getString(R.string.signal_level_strong)
            TvInputManager.SIGNAL_STRENGTH_WEAK -> return getString(R.string.signal_level_weak)
            TvInputManager.SIGNAL_STRENGTH_LOST -> return getString(R.string.signal_level_lost)
            else -> return ""
        }
    }

internal fun MainActivity.stageSignalNote(fallbackRes: Int): String {
        val level = signalLevelLabel()
        if (fallbackRes == R.string.stage_signal_ok) {
            return if (level.isEmpty())
                getString(fallbackRes)
            else
                getString(R.string.stage_signal_level, level)
        }
        // Строка для быстрой диагностики: что случилось, слышно ли звук,
        // сколько это длится и не идёт ли переподключение.
        val parts = ArrayList<String>(6)
        parts.add(getString(fallbackRes))
        val session = live
        if (session != null && session.isActive()) {
            var reason = -1
            if (session.videoStatus() == LiveTv.VIDEO_UNAVAILABLE) {
                reason = session.videoUnavailableReason()
                // «Настройка сигнала» уже сказала то же самое.
                if (!(fallbackRes == R.string.stage_signal_waiting
                        && reason == LiveTv.REASON_TUNING)) {
                    parts.add(reasonText(reason))
                }
            }
            if (level.isNotEmpty() && reason != LiveTv.REASON_WEAK_SIGNAL) {
                parts.add(getString(R.string.stage_signal_level, level))
            }
            parts.add(getString(
                if (session.count(TvTrackInfo.TYPE_AUDIO) > 0)
                    R.string.stage_signal_audio_on
                else
                    R.string.stage_signal_audio_off
            ))
        }
        if (stageSignalSince > 0L) {
            val seconds = (SystemClock.uptimeMillis() - stageSignalSince) / 1000L
            if (seconds >= 3L) {
                parts.add(getString(R.string.stage_signal_age, seconds))
            }
        }
        if (tuneStallPosted || tuneStallAttempts > 0) {
            val attempt = TuneStall.visibleAttempt(Math.max(tuneStallAttempts, 1))
            parts.add(getString(R.string.stage_signal_retry, attempt, TuneStall.VISIBLE_ATTEMPTS))
        } else if (reconnectPosted || reconnectAttempts > 0) {
            val attempt = Math.min(3, Math.max(1, reconnectAttempts))
            parts.add(getString(R.string.stage_signal_retry, attempt, 3))
        }
        return TextUtils.join(" · ", parts)
    }

internal fun MainActivity.reasonText(reason: Int): String {
        when (reason) {
            1 -> return getString(R.string.reason_tuning)
            2 -> return getString(R.string.reason_weak_signal)
            3 -> return getString(R.string.reason_buffering)
            4 -> return getString(R.string.reason_audio_only)
            else -> return getString(R.string.reason_unknown)
        }
    }

internal fun MainActivity.tracksText(): String {
        if (live == null) {
            return getString(R.string.value_no_data)
        }
        val audio = live!!.count(TvTrackInfo.TYPE_AUDIO)
        val subs = live!!.count(TvTrackInfo.TYPE_SUBTITLE)
        val videoTracks = live!!.count(TvTrackInfo.TYPE_VIDEO)
        val channel = currentChannel()
        val video: String?
        if (channel != null && isAudioChannel(channel)) {
            video = getString(R.string.track_video_no)
        } else if (videoTracks > 0 || this.isVideoReady) {
            // Вендор не присылает видеодорожку в onTracksChanged (в списке только
            // аудио/субтитры), поэтому наличие видео определяется сигналом.
            video = getString(R.string.track_video_yes)
        } else if (live!!.videoStatus() == LiveTv.VIDEO_UNAVAILABLE) {
            video = getString(R.string.signal_unavailable)
        } else {
            video = getString(R.string.signal_waiting)
        }
        if (subs > 0) {
            return getString(R.string.tracks_line_with_subtitles, video, audio, subs)
        }
        return getString(R.string.tracks_line, video, audio)
    }

internal fun MainActivity.audioText(): String? {
        if (live == null || !live!!.isActive()) {
            return getString(R.string.signal_no_session)
        }
        val count = live!!.count(TvTrackInfo.TYPE_AUDIO)
        val selected = live!!.selectedAudio()
        if (selected == null) {
            if (count == 0) {
                return getString(R.string.value_no_data)
            }
            return (getResources().getQuantityString(R.plurals.tracks_count, count, count)
                    + " · " + getString(R.string.audio_not_selected))
        }
        val parts: MutableList<String?> = ArrayList<String?>()
        parts.add(languageName(languageOf(selected)))
        val encoding = encodingOf(selected)
        if (!TextUtils.isEmpty(encoding)) {
            parts.add(encoding)
        }
        val channels: Int = MainActivity.audioChannelCount(selected)
        if (channels > 0) {
            parts.add(getString(R.string.audio_channels_short, channels))
        }
        if (count > 1) {
            parts.add(
                getResources().getQuantityString(
                    R.plurals.tracks_count, count, count
                )
            )
        }
        return TextUtils.join(" · ", parts)
    }

internal fun MainActivity.qualityText(): String {
        val video = if (live == null) null else live!!.firstVideo()
        if (video != null) {
            try {
                val width = video.getVideoWidth()
                val height = video.getVideoHeight()
                if (width > 0 && height > 0) {
                    val sb = StringBuilder()
                    sb.append(width).append('×').append(height)
                    val fps = video.getVideoFrameRate()
                    if (fps > 0.5f) {
                        sb.append(" · ").append(
                            getString(R.string.quality_fps, Math.round(fps))
                        )
                    }
                    return sb.toString()
                }
            } catch (ignored: Throwable) {
                // поля дорожки не обязательны: ниже останется состояние видеослоя
            }
        }
        if (live != null && !TextUtils.isEmpty(live!!.videoSize())) {
            return live!!.videoSize()
        }
        if (currentIndex >= 0 && currentIndex < channels.size) {
            val channel = channels.get(currentIndex)
            val parts: MutableList<String?> = ArrayList<String?>()
            val resolution: String = MainActivity.resolutionLabel(channel.videoResolution)
            if (!resolution.isEmpty()) {
                parts.add(resolution)
            }
            if (!TextUtils.isEmpty(channel.videoFormat)) {
                parts.add(channel.videoFormat)
            }
            return TextUtils.join(" · ", parts)
        }
        return ""
    }

internal fun MainActivity.accessText(channel: TvApi.Channel): String {
        val parts: MutableList<String?> = ArrayList<String?>()
        if (channel.locked) {
            parts.add(getString(R.string.access_locked))
        }
        if (channel.scrambled) {
            parts.add(getString(R.string.access_scrambled))
        }
        if (!channel.browsable) {
            parts.add(getString(R.string.access_hidden))
        }
        return TextUtils.join(" · ", parts)
    }

internal fun MainActivity.updateEpgFields(channel: TvApi.Channel?) {
        epgKnown = false
        epgNow = ""
        epgNext = ""
        if (channel == null) {
            return
        }
        val entry = cache!!.epg(channel.id)
        if (entry == null) {
            requestEpg(channel.id, false)
            return
        }
        epgKnown = true
        fillEpgLines(entry.programs)
        if (SystemClock.uptimeMillis() - entry.fetchedAt >= MainActivity.EPG_TTL_MS) {
            requestEpg(channel.id, false)
        }
    }

internal fun MainActivity.fillEpgLines(programs: List<Program>) {
        val nowMs = System.currentTimeMillis()
        epgNow = ""
        epgNext = ""
        for (program in programs) {
            // Время впереди: длинное название усекается, интервал остаётся виден.
            val line = (time(program.startMs) + "–" + time(program.endMs)
                    + " · " + program.title)
            if (epgNow.isEmpty() && program.startMs <= nowMs && nowMs < program.endMs) {
                epgNow = line
            } else if (epgNext.isEmpty() && program.startMs > nowMs) {
                epgNext = line
            }
            if (!epgNow.isEmpty() && !epgNext.isEmpty()) {
                return
            }
        }
    }

internal fun MainActivity.requestEpg(channelId: Long, force: Boolean) {
        if (cache != null) {
            cache!!.requestEpg(channelId, force)
        }
    }

internal fun MainActivity.currentChannel(): TvApi.Channel? {
        return if (currentIndex >= 0 && currentIndex < channels.size)
            channels.get(currentIndex)
        else
            null
    }

internal fun MainActivity.channelById(channelId: Long): TvApi.Channel? {
        if (channelId <= 0) {
            return null
        }
        for (i in channels.indices) {
            val channel = channels.get(i)
            if (channel.id == channelId) {
                return channel
            }
        }
        return null
    }

internal fun MainActivity.channelIndexOf(target: TvApi.Channel?): Int {
        if (target == null) {
            return -1
        }
        for (i in channels.indices) {
            if (channels.get(i).id == target.id) {
                return i
            }
        }
        return -1
    }

/**
 * Красная метка канала: ошибка сигнала/соединения, а не сбой интерфейса.
 * Ошибка запоминается за каналом до следующего успешного видео.
 */
internal fun MainActivity.refreshSignalError(channel: TvApi.Channel?) {
    if (channel == null || live == null) return
    val l = live!!
    val active = l.isActive()
    val audio = isAudioChannel(channel)
    val lost = l.signalStrength() == TvInputManager.SIGNAL_STRENGTH_LOST
    val status = l.videoStatus()
    val reason = l.videoUnavailableReason()
    val videoError = !audio && status == LiveTv.VIDEO_UNAVAILABLE &&
            reason != LiveTv.REASON_TUNING && reason != LiveTv.REASON_ONLY_AUDIO
    val wasError = signalErrorChannels.contains(channel.id)
    val audioReady = active && !lost && l.count(TvTrackInfo.TYPE_AUDIO) > 0
    // Ошибка не снимается в момент переподключения: держим красную метку,
    // пока не появится реальный видеокадр или звук радио.
    val error = !active || lost || videoError ||
            (wasError && !(if (audio) audioReady else this.isVideoReady))
    val ready = if (audio) audioReady else this.isVideoReady
    val wasCurrentError = currentSignalError
    currentSignalError = if (ready) false else error
    if (ready) {
        signalErrorChannels.remove(channel.id)
        stageSignalSince = 0L
        // Сигнал пришёл: восстанавливать нечего.
        stopTuneStallWatch()
    } else if (error) {
        signalErrorChannels.add(channel.id)
        // Отсчёт для строки состояния начинается с реального сбоя, а не с
        // любого события тюнера, пока сбой уже идёт.
        if (!wasCurrentError || stageSignalSince == 0L) {
            stageSignalSince = SystemClock.uptimeMillis()
        }
    }
}

internal fun MainActivity.isSignalError(channelId: Long): Boolean =
    signalErrorChannels.contains(channelId) ||
            (currentSignalError && currentChannel()?.id == channelId)

internal fun MainActivity.isAudioChannel(channel: TvApi.Channel?): Boolean {
        if (channel == null) {
            return false
        }
        val service = if (channel.serviceType == null) "" else channel.serviceType
        if (service.endsWith("SERVICE_TYPE_AUDIO")) {
            return true
        }
        if (live != null && live!!.isActive()) {
            val audio = live!!.count(TvTrackInfo.TYPE_AUDIO)
            val video = live!!.count(TvTrackInfo.TYPE_VIDEO)
            // Только явная причина «только звук»: состояние «идёт настройка»
            // бывает и у видеоканала, пока тюнер настраивается.
            val onlySound = live!!.videoStatus() == LiveTv.VIDEO_UNAVAILABLE
                    && live!!.videoUnavailableReason() == LiveTv.REASON_ONLY_AUDIO
            return audio > 0 && video == 0 && onlySound
        }
        return false
    }

internal fun MainActivity.forceAudioStage(): Boolean {
        return debugForceAudioStage
    }

internal fun MainActivity.switchHoldMs(): Long {
        return debugSwitchHoldMs
    }

internal fun MainActivity.requestStageUpdate() {
        if (stageUpdatePosted) {
            return
        }
        stageUpdatePosted = true
        handler.post(applyLiveUpdate)
    }

internal fun MainActivity.scheduleInfoRefresh() {
        if (!infoVisible || infoRefreshPosted) {
            return
        }
        infoRefreshPosted = true
        handler.postDelayed(applyInfoRefresh, MainActivity.INFO_REFRESH_MS)
    }

internal fun MainActivity.beginChannelSwitch(channel: TvApi.Channel?) {
        clearStageProblem()
        // Новая настройка: прежний бюджет восстановления не переносится.
        startTuneStallWatch()
        handler.removeCallbacks(hideStageAfterSwitch)
        stageHideScheduled = false
        // Ожидание потока относится к прежнему каналу: на новом оно отсчитало
        // бы остаток старого ожидания и открыло слой раньше времени.
        cancelFirstVideoWait()
        // Новая настройка: плашка держится, пока тюнер не опишет поток. Без
        // этого «видео доступно», пришедшее раньше кадра, отдаёт зрителю
        // пустой аппаратный слой — тот самый чёрный экран вместо канала.
        stageStreamWait = true
        stageVideoMode = channel != null && !isAudioChannel(channel)
        // Пока идёт настройка, строка состояния тоже считает секунды.
        stageSignalSince = if (stageVideoMode) SystemClock.uptimeMillis() else 0L
        updateChannelStage()
    }

internal fun MainActivity.updateChannelStage() {
        if (stageView == null) {
            return
        }
        // Экран канала пересматривается там, где поменялось что-то из того,
        // что телефон видит в состоянии: канал, сигнал, дорожки, идущая
        // передача. Сервер связки узнаёт об этом в этом же кадре.
        notifyLinkStateChanged()
        if (stageProblemShown) {
            // На экране причина (нет тюнера, каналов или доступа): путь канала
            // без канала скрыл бы её и вернул пустой фон. Уступает только
            // настоящему каналу — его сбрасывает beginChannelSwitch().
            return
        }
        // В мультивью экран загрузки закрыл бы обе панели.
        if (multiViewOpen) {
            if (stageShown) {
                hideStage()
            }
            return
        }
        // В маленьком окне экран загрузки закрыл бы само видео: там нужен
        // только живой кадр, а состояние остаётся в журнале.
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode()) {
            if (stageShown) {
                hideStage()
            }
            return
        }
        // Возврат из PiP: панель информации откроется сама, а экран загрузки
        // не должен перекрывать уже идущую картинку.
        if (pipReopenInfo) {
            stageVideoMode = false
            if (stageShown) {
                hideStage()
            }
            return
        }
        // Возврат звука привязан к объявлению сигнала, а не к таймеру.
        fadeInIfSignalReady()
        val channel = currentChannel()
        if (channel == null) {
            // Пока список TvProvider не пришёл, экран загрузки не прячем:
            // быстрая настройка уже показывает эфир по сохранённому URI.
            // Но если картинка уже идёт, список можно читать: без него у
            // экрана нет подписи и программа не покажется.
            if (startupLoading) {
                if (this.isVideoReady) {
                    startBackgroundAfterPicture()
                }
                return
            }
            hideStage()
            return
        }
        refreshSignalError(channel)
        // Первый канал после запуска/возврата: экран загрузки убирается
        // быстрее. Флаг снимается только когда экран действительно скрыт,
        // иначе первое же событие «видео ещё настраивается» потеряло бы его.
        val startupChannel = startupLoading
        val audio = isAudioChannel(channel) || forceAudioStage()
        // После первого кадра stageVideoMode уже false. Если сигнал пропал,
        // чёрный аппаратный слой нельзя оставлять: возвращаем экран канала.
        if (!audio && !stageVideoMode && this.isVideoReady) {
            hideStage()
            return
        }
        updateEpgFields(channel)

        var lostSignal = false
        val note: String
        if (audio) {
            note = getString(R.string.stage_audio_note)
            if (stageHideScheduled) {
                stageHideScheduled = false
                handler.removeCallbacks(hideStageAfterSwitch)
            }
        } else if (this.isVideoReady) {
            note = stageSignalNote(R.string.stage_signal_ok)
            // Тюнер объявляет видео раньше, чем отдаёт настоящий поток: до
            // описания потока аппаратный слой может остаться пустым, поэтому
            // экран канала пока не убираем. Раньше это правило действовало
            // только на первый канал, и переключение, на котором тюнер
            // молчал, показывало зрителю чёрный экран без объяснения.
            val settled = live == null || live!!.videoSettled()
            if (stageStreamWait && settled) {
                stageStreamWait = false
                stageStreamWaitPosted = false
                handler.removeCallbacks(stageStreamWaitTimeout)
            }
            val waitStream = stageStreamWait && !settled
            if (waitStream) {
                if (stageHideScheduled) {
                    stageHideScheduled = false
                    handler.removeCallbacks(hideStageAfterSwitch)
                }
                if (!stageStreamWaitPosted) {
                    stageStreamWaitPosted = true
                    // Первый канал ждёт дольше: там поток разбирается с нуля.
                    val waitMs = if (firstVideoWarmup)
                        MainActivity.FIRST_VIDEO_WAIT_MS
                    else
                        MainActivity.SWITCH_STREAM_WAIT_MS
                    handler.postDelayed(stageStreamWaitTimeout, waitMs)
                    Log.i(
                        MainActivity.TAG, ("жду описание потока (до "
                                + waitMs + " мс)")
                    )
                }
            } else if (!stageHideScheduled) {
                // Стенд съёмки подчиняется тому же правилу, что настоящий тюнер:
                // картинка готова — экран канала уступает ей после обычной
                // выдержки, подписей поверх эфира нет.
                cancelFirstVideoWait()
                stageHideScheduled = true
                val size = if (live == null) "" else live!!.videoSize()
                // Реальный размер кадра — сильнее простого «видео доступно»:
                // не держим экран загрузки дольше необходимого.
                var hold = if (size != null && !size.isEmpty())
                    MainActivity.VIDEO_SIZE_HOLD_MS
                else
                    (if (startupChannel) MainActivity.STARTUP_HOLD_MS else switchHoldMs())
                if (firstVideoWarmup) {
                    // Готовность потока уже объявлена: хватает нескольких
                    // кадров, а не общего запаса переключения.
                    hold = MainActivity.FIRST_VIDEO_HOLD_MS
                }
                handler.removeCallbacks(hideStageAfterSwitch)
                handler.postDelayed(hideStageAfterSwitch, hold)
                Log.i(
                    MainActivity.TAG, ("видеосигнал объявлен" + (if (size == null || size.isEmpty())
                        ""
                    else
                        " (" + size + ")") + ", картинка ещё " + hold + " мс"
                            + (if (startupChannel) " (первый канал)" else ""))
                )
            }
        } else {
            // До первого кадра — «настройка», после него — именно потеря
            // сигнала: так экран честно объясняет чёрный кадр.
            val lost = !stageVideoMode
            lostSignal = lost
            note = stageSignalNote(
                if (lost) R.string.stage_signal_lost else R.string.stage_signal_waiting
            )
            if (lost) {
                currentSignalError = true
                signalErrorChannels.add(channel.id)
                Log.w(MainActivity.TAG, "сигнал пропал — показан экран канала")
            }
            if (stageHideScheduled) {
                stageHideScheduled = false
                handler.removeCallbacks(hideStageAfterSwitch)
            }
        }

        val stageMark = favouriteMarkForChannel(channel)
        val stageName = channel.name + (if (stageMark.isEmpty()) "" else " $stageMark")
        var stageNow = if (epgKnown) epgNow else getString(R.string.epg_loading)
        val nowMark = favouriteMarkForProgram(epgNow)
        if (epgKnown && !nowMark.isEmpty()) {
            stageNow = stageNow + " " + nowMark
        }
        var stageNext = if (epgKnown) epgNext else ""
        val nextMark = favouriteMarkForProgram(epgNext)
        if (epgKnown && !nextMark.isEmpty()) {
            stageNext = stageNext + " " + nextMark
        }
        val changed =
            !stageShown || stageContentVideo != audio ||
                    stageContentName != stageName || stageContentNow != stageNow ||
                    stageContentNext != stageNext || stageContentNote != note ||
                    stageContentError != currentSignalError
        // Долгое ожидание без сигнала: индикатор экрана реже перерисовывается,
        // чтобы не отбирать процессор у самого тюнера (см. TuneStall).
        if (!this.isVideoReady && stageSignalSince > 0L) {
            stageView!!.setWaitElapsedMs(SystemClock.uptimeMillis() - stageSignalSince)
        } else {
            stageView!!.setWaitElapsedMs(0L)
        }
        if (changed) {
            // Строка состояния видна зрителю и полезна в журнале при разборе
            // жалоб на сигнал: фиксируем только её изменения, не каждый кадр.
            if (stageContentNote != note) {
                Log.i(MainActivity.TAG, "сигнал: " + note.replace('\n', ' '))
            }
            stageContentVideo = audio
            stageContentName = stageName
            stageContentNow = stageNow
            stageContentNext = stageNext
            stageContentNote = note
            stageContentError = currentSignalError
            stageView!!.setContent(
                !audio, channel.number, stageName,
                stageNow, stageNext, note, currentSignalError
            )
            // Смена данных на уже показанном экране тоже не должна
            // оставлять индикатор статичным.
            stageView!!.startAnimation()
        }
        if (stageShown) {
            // Программа на экране обновляется раз в минуту, даже если подпись
            // сигнала не менялась.
            handler.removeCallbacks(epgTick)
            handler.postDelayed(epgTick, MainActivity.EPG_TTL_MS)
        }
        if (!stageShown) {
            stageShown = true
            stageView!!.setAlpha(0f)
            stageView!!.setVisibility(View.VISIBLE)
            stageView!!.animate().alpha(1f).setDuration(160).start()
            // Анимация индикатора не зависит от готовности видео: экран
            // канала включается сразу и для ТВ, и для радио. При системном
            // reduceMotion startAnimation сам оставит статичный кадр.
            stageView!!.startAnimation()
            Log.i(
                MainActivity.TAG, ("экран канала показан: " + MainActivity.channelLabel(channel)
                        + (if (audio) " (радио)"
                        else if (lostSignal) " (потеря сигнала)"
                        else " (переключение видео)"))
            )
            handler.removeCallbacks(epgTick)
            handler.postDelayed(epgTick, MainActivity.EPG_TTL_MS)
            // Запрос снимка мог прийти до показа экрана.
            maybeSaveStageSnapshot()
        }
        // Сбой/настройка видеоканала: строка состояния обновляется раз в
        // секунду, пока экран виден. У радио и готового видео тика нет.
        if (!audio && !this.isVideoReady) {
            scheduleStageNoteTick()
        } else {
            cancelStageNoteTick()
        }
    }

internal fun MainActivity.scheduleStageNoteTick() {
        if (stageNotePosted || !stageShown || sessionSuspended) return
        stageNotePosted = true
        handler.postDelayed(stageNoteTick, MainActivity.STAGE_NOTE_MS)
    }

internal fun MainActivity.cancelStageNoteTick() {
        stageNotePosted = false
        handler.removeCallbacks(stageNoteTick)
    }

internal fun MainActivity.cancelFirstVideoWait() {
        stageStreamWait = false
        stageStreamWaitPosted = false
        handler.removeCallbacks(stageStreamWaitTimeout)
    }
/**
 * Подпись сигнала для состояния связки в момент, когда экран канала скрыт.
 *
 * Телефон узнаёт про сигнал телевизора только из [MainActivity.stageContentNote],
 * и берётся она из того, что зритель видит на экране канала. Пока экран виден,
 * переменная пересчитывается на каждом обновлении. Но экран прячется и по
 * раннему выходу ([MainActivity.updateChannelStage], где картинка уже пошла),
 * а там подпись не трогалась: после короткого сбоя телефон до следующей смены
 * канала держал «Сигнал потерян · ждём восстановления», хотя эфир на телевизоре
 * уже шёл. Здесь подпись приводится к тому, что видит зритель — картинку.
 *
 * Ошибка сигнала ([MainActivity.currentSignalError]) — не наша забота: тогда
 * экран канала не прячется, и подпись уже правильная.
 */
internal fun MainActivity.syncHiddenStageNote() {
        val channel = currentChannel()
        val audio = channel != null && (isAudioChannel(channel) || forceAudioStage())
        val note = when (HiddenStageNote.kind(
            problem = stageProblemShown,
            error = currentSignalError,
            hasChannel = channel != null,
            audio = audio,
            videoReady = this.isVideoReady
        )) {
            HiddenStageNote.AUDIO -> getString(R.string.stage_audio_note)
            HiddenStageNote.VIDEO -> stageSignalNote(R.string.stage_signal_ok)
            // Экран проблемы, ошибка сигнала или канала нет: подпись уже верна.
            else -> return
        }
        if (stageContentNote == note) {
            return
        }
        stageContentNote = note
        Log.i(MainActivity.TAG, "сигнал: " + note.replace('\n', ' '))
        // Состояние связки собирается из этой переменной: без уведомления
        // телефон увидел бы новую подпись только к следующему событию.
        notifyLinkStateChanged()
}

internal fun MainActivity.hideStage() {
        handler.removeCallbacks(hideStageAfterSwitch)
        stageHideScheduled = false
        startupLoading = false
        // Картинка уже на экране: ожидание описания потока больше не нужно.
        cancelFirstVideoWait()
        cancelStageNoteTick()
        stageSignalSince = 0L
        if (!stageShown) {
            return
        }
        stageShown = false
        syncHiddenStageNote()
        // Причину не забываем: экран прячется на время ухода в фон, мультивью
        // или PiP, и при возврате её нужно показать снова, а не пустой фон.
        stageProblemShown = false
        // Долгое затухание: если реальный кадр приходит позже объявления сигнала,
        // картинка не «прыгает» в чёрное, а проявляется под гаснущей плашкой.
        stageView!!.animate().alpha(0f).setDuration(MainActivity.SWITCH_FADE_MS)
            .withEndAction(object : Runnable {
                override fun run() {
                    if (!stageShown && stageView != null) {
                        stageView!!.setVisibility(View.GONE)
                        stageView!!.stopAnimation()
                    }
                }
            }).start()
        Log.i(MainActivity.TAG, "экран канала скрыт")
        // Текущая программа уже на экране: панели, совместимость, напоминания и
        // «О программе» можно грузить в фоне, не забирая процессор у тюнера.
        startBackgroundAfterPicture()
        // Экран скрыт — интерфейс в покое: готовим строки программы передач.
        if (!sessionSuspended) {
            scheduleSchedulePreRender(600)
        }
    }

internal fun MainActivity.maybeSaveStageSnapshot() {
        // Номер запроса уже прочитан фоновым потоком: здесь только сравнение.
        val nonce = debugStageSnapshotNonce
        // Приложению нельзя писать в Settings.Global (нужен WRITE_SECURE_SETTINGS),
        // поэтому просьба о снимке — это НОМЕР запроса: новый номер ⟹ новый снимок.
        if (nonce == 0 || nonce == lastSnapshotNonce) {
            return
        }
        val target = if (scheduleOpen && schedulePanel != null)
            schedulePanel
        else
            if (stageShown) stageView else null
        if (target == null) {
            // Экран ещё не показан: запрос остаётся необработанным до его появления.
            return
        }
        lastSnapshotNonce = nonce
        saveSnapshot(target, "stage_preview.png")
    }

internal fun MainActivity.maybeSaveUiSnapshot() {
        // Номер запроса уже прочитан фоновым потоком: здесь только сравнение.
        val nonce = debugUiSnapshotNonce
        if (nonce == 0 || nonce == lastUiSnapshotNonce) {
            return
        }
        // Снимок делается с ВИДИМОЙ панели на фоне приложения: корень содержит
        // SurfaceView (TvView), который в программный Canvas не рисуется.
        var target: View? = null
        if (favouriteGroupsPanel != null && favouriteGroupsPanel!!.isOpen()) {
            target = favouriteGroupsPanel!!.view()
        } else if (linkQrPanel != null && linkQrPanel!!.isOpen()) {
            target = linkQrPanel!!.view()
        } else if (aboutPanel != null && aboutPanel!!.isOpen()) {
            target = aboutPanel!!.view()
        } else if (accessibilityPanel != null && accessibilityPanel!!.isOpen()) {
            target = accessibilityPanel!!.view()
        } else if (settingsPanel != null && settingsPanel!!.isOpen()) {
            target = settingsPanel!!.view()
        } else if (diagnosticsPanel != null && diagnosticsPanel!!.isOpen()) {
            target = diagnosticsPanel!!.view()
        } else if (scheduleOpen && schedulePanel != null) {
            target = schedulePanel
        } else if (listOpen && listPanel != null) {
            target = listPanel
        } else if (favouriteProgramsOpen && favouriteProgramsPanel != null) {
            target = favouriteProgramsPanel
        } else if (infoVisible && infoPlate != null) {
            target = infoPlate
        }
        if (target == null) {
            // Панель ещё не открыта: запрос остаётся необработанным до её показа.
            return
        }
        lastUiSnapshotNonce = nonce
        // Панель только что показана: раскладка произойдёт следующим кадром.
        val snapshot: View? = target
        // Программа передач строится пачками и дочитывает EPG: даём панели
        // собраться, иначе снимок для документации окажется пустым.
        val delayMs = if (scheduleOpen)
            2600L
        else
            (if (favouriteProgramsOpen) 420L else 180L)
        snapshot!!.postDelayed(object : Runnable {
            override fun run() {
                saveOverlaySnapshot(snapshot, "ui_preview.png")
            }
        }, delayMs)
    }

internal fun MainActivity.saveOverlaySnapshot(target: View?, fileName: String) {
        if (target == null) {
            return
        }
        var bitmap: Bitmap? = null
        try {
            val width = getResources().getDisplayMetrics().widthPixels
            val height = getResources().getDisplayMetrics().heightPixels
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val background =
                getResources().getDrawable(R.drawable.app_background, getTheme())
            background.setBounds(0, 0, width, height)
            background.draw(canvas)
            canvas.save()
            canvas.translate(target.getLeft().toFloat(), target.getTop().toFloat())
            val savedAlpha = target.getAlpha()
            target.setAlpha(1f)
            target.draw(canvas)
            target.setAlpha(savedAlpha)
            canvas.restore()
            // Сжатие PNG и запись файла — в фоне: на слабом ТВ это десятки мс.
            writePngInBackground(bitmap, fileName)
            bitmap = null // владение передано фоновому потоку
        } catch (t: Throwable) {
            Log.w(MainActivity.TAG, "снимок интерфейса не удался: " + t)
        } finally {
            if (bitmap != null) {
                bitmap.recycle()
            }
        }
    }

internal fun MainActivity.writePngInBackground(bitmap: Bitmap, fileName: String) {
        val app = getApplicationContext()
        aux.execute(object : Runnable {
            override fun run() {
                var out: FileOutputStream? = null
                try {
                    val dir = app.getExternalFilesDir(null)
                    if (dir == null) {
                        Log.w(MainActivity.TAG, "снимок интерфейса: внешнее хранилище недоступно")
                        return
                    }
                    val file = File(dir, fileName)
                    out = FileOutputStream(file)
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    Log.i(MainActivity.TAG, "снимок интерфейса: " + file)
                } catch (t: Throwable) {
                    Log.w(MainActivity.TAG, "снимок интерфейса не удался: " + t)
                } finally {
                    if (out != null) {
                        try {
                            out.close()
                        } catch (ignored: Throwable) {
                            // файл уже записан
                        }
                    }
                    bitmap.recycle()
                }
            }
        })
    }

internal fun MainActivity.saveSnapshot(target: View?, fileName: String) {
        if (target == null) {
            return
        }
        var bitmap: Bitmap? = null
        try {
            val width = getResources().getDisplayMetrics().widthPixels
            val height = getResources().getDisplayMetrics().heightPixels
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            target.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            target.layout(0, 0, width, height)
            val savedAlpha = target.getAlpha()
            target.setAlpha(1f)
            target.draw(canvas)
            target.setAlpha(savedAlpha)
            // Сжатие PNG и запись файла — в фоне: на слабом ТВ это десятки мс.
            writePngInBackground(bitmap, fileName)
            bitmap = null // владение передано фоновому потоку
        } catch (t: Throwable) {
            Log.w(MainActivity.TAG, "снимок интерфейса не удался: " + t)
        } finally {
            if (bitmap != null) {
                bitmap.recycle()
            }
        }
    }
