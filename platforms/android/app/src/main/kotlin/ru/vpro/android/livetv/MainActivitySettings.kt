// MainActivitySettings.kt — настройки, диагностика, связка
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
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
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


internal fun MainActivity.startDebugFlags() {
        // Отладочные ключи не читаются в магазинной сборке: это лишние
        // binder-вызовы и запись снимков на пути к эфиру.
        if (!this.isDebuggable || debugFlagsActive) {
            return
        }
        debugFlagsActive = true
        handler.removeCallbacks(debugFlagsTick)
        debugFlagsTick.run()
    }

internal fun MainActivity.stopDebugFlags() {
        debugFlagsActive = false
        handler.removeCallbacks(debugFlagsTick)
    }

internal fun MainActivity.readDebugFlags() {
        val app = getApplicationContext()
        aux.execute(object : Runnable {
            override fun run() {
                val force: Int
                val hold: Int
                val fade: Int
                val stageNonce: Int
                val uiNonce: Int
                val recordProbe: Int
                val multiProbe: Int
                val timeshiftProbe: Int
                val crossfade: Int
                val voiceProbe: Int
                try {
                    val cr = app.getContentResolver()
                    force = Settings.Global.getInt(cr, MainActivity.FORCE_AUDIO_STAGE_KEY, 0)
                    hold = Settings.Global.getInt(cr, MainActivity.SWITCH_HOLD_KEY, 0)
                    fade = Settings.Global.getInt(cr, MainActivity.SWITCH_AUDIO_FADE_KEY, -1)
                    stageNonce = Settings.Global.getInt(cr, MainActivity.STAGE_SNAPSHOT_KEY, 0)
                    uiNonce = Settings.Global.getInt(cr, MainActivity.UI_SNAPSHOT_KEY, 0)
                    recordProbe = Settings.Global.getInt(cr, MainActivity.RECORD_PROBE_KEY, 0)
                    multiProbe = Settings.Global.getInt(cr, MainActivity.MULTI_PROBE_KEY, 0)
                    timeshiftProbe = Settings.Global.getInt(cr, MainActivity.TIMESHIFT_PROBE_KEY, 0)
                    crossfade = Settings.Global.getInt(cr, MainActivity.CROSSFADE_KEY, 0)
                    voiceProbe = Settings.Global.getInt(cr, MainActivity.VOICE_PROBE_KEY, 0)
                } catch (t: Throwable) {
                    // ключей нет — остаются прежние значения
                    return
                }
                handler.post(object : Runnable {
                    override fun run() {
                        val forceAudio = force != 0
                        if (forceAudio != debugForceAudioStage) {
                            debugForceAudioStage = forceAudio
                            // Диагностический ключ должен переключать экран
                            // сразу, не дожидаясь события тюнера.
                            requestStageUpdate()
                        }
                        if (hold >= 500 && hold <= 15000) {
                            debugSwitchHoldMs = hold.toLong()
                        }
                        if (fade >= 0 && fade <= 2000 && fade != debugAudioFadeMs) {
                            debugAudioFadeMs = fade
                            if (fader != null) {
                                fader!!.configure(debugAudioFadeMs.toLong())
                            }
                            Log.i(
                                MainActivity.TAG, ("звук: длительность рампы переключения "
                                        + debugAudioFadeMs + " мс")
                            )
                        }
                        val crossfadeOn = crossfade != 0
                        if (crossfadeOn != debugCrossfadeEnabled) {
                            debugCrossfadeEnabled = crossfadeOn
                            Log.i(
                                MainActivity.TAG, "кроссфейд: " + (if (crossfadeOn)
                                    "включён"
                                else
                                    "выключен")
                            )
                            if (!crossfadeOn) {
                                cancelCrossfade()
                            }
                        }
                        debugStageSnapshotNonce = stageNonce
                        debugUiSnapshotNonce = uiNonce
                        debugRecordProbeNonce = recordProbe
                        debugMultiProbeNonce = multiProbe
                        debugTimeshiftProbeNonce = timeshiftProbe
                        debugVoiceProbeNonce = voiceProbe
                        // Запрос снимка мог прийти, пока панель уже открыта.
                        maybeSaveStageSnapshot()
                        maybeSaveUiSnapshot()
                        maybeProbeRecording()
                        maybeProbeMultiview()
                        maybeProbeTimeshift()
                        maybeProbeVoice()
                    }
                })
            }
        })
    }

internal fun MainActivity.closeOtherDialogs() {
        clearDialogReturnFlags()
        if (favouriteGroupsPanel != null && favouriteGroupsPanel!!.isOpen()) {
            closeFavouriteGroups()
        }
        if (linkQrPanel != null && linkQrPanel!!.isOpen()) {
            closeLinkQr()
        }
        if (aboutPanel != null && aboutPanel!!.isOpen()) {
            closeAbout()
        }
        if (accessibilityPanel != null && accessibilityPanel!!.isOpen()) {
            accessibilityPanel!!.close()
        }
        if (settingsPanel != null && settingsPanel!!.isOpen()) {
            closeSettings()
        }
        if (diagnosticsPanel != null && diagnosticsPanel!!.isOpen()) {
            closeDiagnostics()
        }
        if (scheduleOpen) {
            closeSchedule()
        }
        if (favouriteProgramsOpen) {
            closeFavouriteProgramsPanel()
        }
        if (listOpen) {
            closeChannelList()
        }
        if (infoVisible) {
            hideInfoNow()
        }
    }

internal fun MainActivity.clearDialogReturnFlags() {
        returnToRightSettings = false
        returnToSettingsAfterDiagnostics = false
        returnToRightSettingsAfterQr = false
        returnToSettingsAfterQr = false
        returnToSettingsReturnRightAfterQr = false
        returnToRightSettingsAfterAbout = false
        returnToRightSettingsAfterGroups = false
        returnToSettingsAfterGroups = false
        returnToSettingsReturnRightAfterGroups = false
        returnToSettingsAfterAccessibility = false
        returnToRightSettingsAfterAccessibility = false
        returnToSettingsReturnRightAfterAccessibility = false
        returnToAccessibilityAfterDiagnostics = false
        accessibilityReturnSettingsAfterDiagnostics = false
        accessibilityReturnRightAfterDiagnostics = false
        accessibilitySettingsReturnRightAfterDiagnostics = false
    }

internal fun MainActivity.hideRightPanelForDialog(): Boolean {
        val wasOpen = favouriteProgramsOpen
        closeOtherDialogs()
        return wasOpen
    }

internal fun MainActivity.openSettings() {
        ensurePanelsBuilt()
        hideMessage()
        hideChip()
        if (settingsPanel != null) {
            settingsPanel!!.close()
        }
        showFavouriteProgramsPanel()
        showRightTab(1)
        maybeSaveUiSnapshot()
    }

internal fun MainActivity.applyInterfaceConfiguration() {
        if (settings == null) {
            return
        }
        val config = Configuration(getResources().getConfiguration())
        var locale =
            (if (MainActivity.Companion.systemLocale == null) java.util.Locale.getDefault() else MainActivity.Companion.systemLocale)!!
        val tag = settings!!.locale()
        if (!TextUtils.isEmpty(tag)) {
            val candidate = Locale.forLanguageTag(tag)
            if (!TextUtils.isEmpty(candidate.getLanguage())) {
                locale = candidate
            }
        }
        config.setLocale(locale)
        val configuredScale = settings!!.fontScale()
        // «Обычный» следует системному масштабу; крупный — не меньше него.
        config.fontScale = if (configuredScale > 1.0f) max(configuredScale, MainActivity.systemFontScale) else
            MainActivity.systemFontScale
        // Метрики пересчитываются из конфигурации: так меняется scaledDensity,
        // которым пользуются и TextView, и кастомные виды с sp().
        getResources().updateConfiguration(config, null)
        Locale.setDefault(locale)
    }

internal fun MainActivity.rebuildInterface() {
        if (rootView == null || !panelsBuilt || destroyed) {
            return
        }
        val settingsWasOpen = settingsPanel != null && settingsPanel!!.isOpen()
        val settingsRow = if (settingsPanel == null) 0 else settingsPanel!!.selectedRow()
        val accessibilityWasOpen = accessibilityPanel != null
                && accessibilityPanel!!.isOpen()
        val accessibilityRow = if (accessibilityPanel == null)
            0
        else
            accessibilityPanel!!.selectedRow()
        val rightWasOpen = favouriteProgramsOpen
        val rightTabWas = rightTab
        val rightRow = if (rightSettingsView == null) 0 else rightSettingsView!!.selectedRow()

        // Старые отложенные обновления не должны трогать снятые виды.
        handler.removeCallbacks(applyLiveUpdate)
        handler.removeCallbacks(applyInfoRefresh)
        handler.removeCallbacks(epgTick)
        handler.removeCallbacks(scheduleTick)
        handler.removeCallbacks(listEpgTick)
        handler.removeCallbacks(refreshListPrograms)
        handler.removeCallbacks(favouriteProgramsTick)
        handler.removeCallbacks(prewarmPanels)
        handler.removeCallbacks(preRenderSchedule)
        handler.removeCallbacks(prefetchNeighbourEpg)
        handler.removeCallbacks(prebuildScheduleAllRun)
        stageUpdatePosted = false
        infoRefreshPosted = false

        if (stageView != null) {
            stageView!!.stopAnimation()
        }
        detachFromRoot(stageView)
        stageView = null
        detachFromRoot(chipView)
        chipView = null
        detachFromRoot(messageView)
        messageView = null

        detachFromRoot(infoPlate)
        infoPlate = null
        detachFromRoot(schedulePanel)
        schedulePanel = null
        epgGrid = null
        detachFromRoot(listPanel)
        listPanel = null
        detachFromRoot(favouriteProgramsPanel)
        favouriteProgramsPanel = null
        rightSettingsView = null

        detachFromRoot(if (settingsPanel == null) null else settingsPanel!!.view())
        settingsPanel = null
        detachFromRoot(if (accessibilityPanel == null) null else accessibilityPanel!!.view())
        accessibilityPanel = null
        detachFromRoot(if (diagnosticsPanel == null) null else diagnosticsPanel!!.view())
        diagnosticsPanel = null
        detachFromRoot(if (linkQrPanel == null) null else linkQrPanel!!.view())
        linkQrPanel = null
        detachFromRoot(if (favouriteGroupsPanel == null) null else favouriteGroupsPanel!!.view())
        favouriteGroupsPanel = null
        detachFromRoot(if (aboutPanel == null) null else aboutPanel!!.view())
        aboutPanel = null
        // Диалог «О программе» снесён вместе со сценой: полёт прерывается, а
        // скрытые на его время картинка и звук канала возвращаются.
        if (gameModeActive) {
            gameModeActive = false
            showBroadcastAfterFlight()
        }

        infoVisible = false
        listOpen = false
        scheduleOpen = false
        favouriteProgramsOpen = false
        panelsBuilt = false
        deferredPanelsPosted = false
        panelWarmStep = 0
        panelWarmStartedAt = 0
        panelWarmMaxStepMs = 0
        stageShown = false
        stageVideoMode = false
        stageHideScheduled = false
        startupLoading = false
        listAdapter = null
        listView = null

        buildHudOverlays()
        buildDeferredPanels()
        // Пересборка снесла экран вместе с видом: новый stageView создан скрытым,
        // а updateChannelStage() на экране проблемы ничего не делает (он уступает
        // причине). Без явного показа экран пропал бы и вернулся пустой фон —
        // ровно то, чего этот экран не должен допускать.
        if (stageProblemShown && stageProblemKind != MainActivity.PROBLEM_NONE) {
            val kind = stageProblemKind
            stageProblemShown = false
            showStageProblem(kind)
        } else {
            updateChannelStage()
        }

        if (accessibilityWasOpen && accessibilityPanel != null) {
            accessibilityPanel!!.openAt(accessibilityRow)
        } else if (settingsWasOpen && settingsPanel != null) {
            settingsPanel!!.openAt(settingsRow)
        } else if (rightWasOpen) {
            showFavouriteProgramsPanel()
            showRightTab(rightTabWas)
            if (rightSettingsView != null) {
                rightSettingsView!!.selectRow(rightRow)
            }
        }
        Log.i(
            MainActivity.TAG, ("настройки: интерфейс пересобран · язык "
                    + getResources().getConfiguration().locale
                    + " · шрифт " + getResources().getConfiguration().fontScale)
        )
    }

internal fun MainActivity.detachFromRoot(view: View?) {
        if (view != null && view.getParent() === rootView) {
            rootView!!.removeView(view)
        }
    }

internal fun MainActivity.showDiagnosticsPanel() {
        ensurePanelsBuilt()
        hideMessage()
        hideChip()
        closeOtherDialogs()
        if (diagnosticsPanel != null) {
            diagnosticsPanel!!.open()
            maybeSaveUiSnapshot()
        }
    }

internal fun MainActivity.openGroupsPanel() {
        ensureFavouritesLoaded()
        val fromSettings = settingsPanel != null && settingsPanel!!.isOpen()
        val settingsReturnRight = returnToRightSettings
        val fromRight = hideRightPanelForDialog()
        if (favouriteGroupsPanel == null) {
            ensurePanelsBuilt()
            favouriteGroupsPanel = FavouriteGroupsPanel(this, this)
            rootView!!.addView(
                favouriteGroupsPanel!!.view(), FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        returnToSettingsAfterGroups = fromSettings
        returnToSettingsReturnRightAfterGroups = settingsReturnRight
        returnToRightSettingsAfterGroups = fromRight
        favouriteGroupsPanel!!.open()
        maybeSaveUiSnapshot()
    }

internal fun MainActivity.closeFavouriteGroups() {
        if (favouriteGroupsPanel != null) {
            favouriteGroupsPanel!!.close()
        }
        val backSettings = returnToSettingsAfterGroups
        val backRight = returnToRightSettingsAfterGroups
        val settingsReturnRight = returnToSettingsReturnRightAfterGroups
        returnToSettingsAfterGroups = false
        returnToRightSettingsAfterGroups = false
        returnToSettingsReturnRightAfterGroups = false
        if (backSettings) {
            ensurePanelsBuilt()
            returnToRightSettings = settingsReturnRight
            if (settingsPanel != null) {
                settingsPanel!!.open()
            }
        } else if (backRight) {
            showFavouriteProgramsPanel()
            showRightTab(1)
        }
    }

internal fun MainActivity.refreshAfterGroups() {
        // Фильтра по группам в списке больше нет, но состав избранного (★)
        // меняется — список и панели перерисовываем.
        if (listOpen) {
            rebuildListIndexes()
            clampListSelection()
            updateListHeader()
            if (listAdapter != null) {
                listAdapter!!.notifyDataSetChanged()
            }
        }
        if (settingsPanel != null) {
            settingsPanel!!.refresh()
        }
        if (rightSettingsView != null) {
            rightSettingsView!!.refresh()
        }
    }

internal fun MainActivity.exportFavouritesLegacy() {
        val path = FavouritePort.export(this, favouriteState().portSnapshot())
        if (path == null) {
            showChip(getString(R.string.favourites_export_failed), 4000)
        } else {
            showChip(getString(R.string.favourites_exported, path), 6000)
        }
    }

internal fun MainActivity.importFavouritesLegacy() {
        applyImportedFavourites(importFrom(this))
    }

internal fun MainActivity.exportFavouritesTo(uri: Uri) {
        val app = getApplicationContext()
        // Снимок берётся в главном потоке: в рабочем владелец избранного не живёт.
        val snapshot = favouriteState().portSnapshot()
        worker.execute(object : Runnable {
            override fun run() {
                var error: String? = null
                var out: OutputStream? = null
                try {
                    out = app.getContentResolver().openOutputStream(uri, "w")
                    if (out == null) {
                        error = "поток недоступен"
                    } else {
                        error = FavouritePort.exportTo(out, snapshot)
                    }
                } catch (e: Throwable) {
                    error = e.message.toString()
                } finally {
                    if (out != null) {
                        try {
                            out.close()
                        } catch (ignored: Throwable) {
                            // поток уже закрыт
                        }
                    }
                }
                val failure = error
                val name: String = MainActivity.documentName(app, uri)
                runOnUiThread(object : Runnable {
                    override fun run() {
                        if (destroyed) {
                            return
                        }
                        if (failure != null) {
                            showChip(getString(R.string.favourites_export_failed), 4000)
                        } else {
                            showChip(getString(R.string.favourites_exported, name), 6000)
                        }
                    }
                })
            }
        })
    }

internal fun MainActivity.importFavouritesFrom(uri: Uri) {
        val app = getApplicationContext()
        worker.execute(object : Runnable {
            override fun run() {
                var result: FavouritePort.Result
                var `in`: InputStream? = null
                try {
                    `in` = app.getContentResolver().openInputStream(uri)
                    if (`in` == null) {
                        result = FavouritePort.Result()
                        result.error = "поток недоступен"
                    } else {
                        result = importFrom(`in`)
                    }
                } catch (e: Throwable) {
                    result = FavouritePort.Result()
                    result.error = e.message.toString()
                } finally {
                    if (`in` != null) {
                        try {
                            `in`.close()
                        } catch (ignored: Throwable) {
                            // поток уже закрыт
                        }
                    }
                }
                val imported = result
                runOnUiThread(object : Runnable {
                    override fun run() {
                        if (!destroyed) {
                            applyImportedFavourites(imported)
                        }
                    }
                })
            }
        })
    }

internal fun MainActivity.applyImportedFavourites(result: FavouritePort.Result) {
        if (!result.ok()) {
            showChip(getString(R.string.favourites_import_failed, result.error), 5000)
            return
        }
        val state = favouriteState()
        state.setPersonalChannels(result.channels)
        state.setPersonalPrograms(result.programs)
        state.replaceGroups(
            result.groups, result.channelGroups,
            result.programGroups, result.programTitles
        )
        refreshAfterGroups()
        favouritesPendingRefresh = false
        favouritePanelBuiltAt = 0L
        rebuildNavigationIndexes()
        rebuildListIndexes()
        if (listAdapter != null) {
            listAdapter!!.notifyDataSetChanged()
        }
        refreshFavouriteProgramsPanel()
        if (settingsPanel != null) {
            settingsPanel!!.refresh()
        }
        if (rightSettingsView != null) {
            rightSettingsView!!.refresh()
        }
        showChip(
            getString(
                R.string.favourites_imported,
                result.channels.size, result.programs.size
            ), 5000
        )
    }

internal fun MainActivity.handleReminder(reminder: Reminder?) {
        if (reminder == null || destroyed) {
            return
        }
        runOnUiThread(object : Runnable {
            override fun run() {
                if (destroyed) {
                    return
                }
                // Будильник срабатывает за несколько минут до начала: показываем
                // плашку с предложением перейти по OK. Сам канал ничего не
                // включает — режим «переключать самому» живёт в настройке
                // «Напоминания» и работает через слежение за передачей.
                val channel = channelById(reminder.channelId)
                val title = MainActivity.shortProgramTitle(reminder.title)
                val label = if (channel == null) ""
                    else MainActivity.Companion.channelLabel(channel)
                val index = if (channel == null) -1 else channelIndexOf(channel)
                // Название передаём и голосом: переключатель «Объявлять
                // голосом» не меняет того, что уже происходит на экране.
                announceProgramme(title)
                if (index < 0) {
                    showChip(getString(R.string.reminders_added, reminder.title), 5000)
                    return
                }
                if (anyWindowOpen()) {
                    // Под окном OK принадлежит панели: показываем напоминание без
                    // обещания перехода, иначе обещание окажется ложным.
                    showChip(getString(
                        R.string.reminder_notice_plain,
                        title, label, TvApi.time(reminder.startMs)
                    ), 5000)
                    return
                }
                showSwitchOffer(index, getString(
                    R.string.reminder_notice,
                    title, label, TvApi.time(reminder.startMs)
                ), MainActivity.REMINDER_NOTICE_MS)
            }
        })
    }

internal fun MainActivity.createReminderForSelection() {
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_GRID) {
            addReminder(
                if (epgGrid == null) null else epgGrid!!.selectedChannel(),
                if (epgGrid == null) null else epgGrid!!.selectedProgram()
            )
            return
        }
        var channel: TvApi.Channel? = null
        var program: Program? = null
        val now = System.currentTimeMillis()
        if (scheduleFilter == MainActivity.SCHEDULE_FILTER_ALL) {
            if (scheduleSelected >= 0 && scheduleSelected < scheduleChannelIndexes.size) {
                val index = scheduleChannelIndexes.get(scheduleSelected)!!
                if (index >= 0 && index < channels.size) {
                    channel = channels.get(index)
                }
            }
            if (channel != null && cache != null) {
                val entry = cache!!.epg(channel.id)
                program = if (entry == null) null else MainActivity.Companion.nowProgram(entry.programs, now)
            }
        } else {
            channel = currentChannel()
            program = selectedScheduleProgram()
            if (program == null && channel != null && cache != null) {
                val entry = cache!!.epg(channel.id)
                program = if (entry == null) null else MainActivity.Companion.nowProgram(entry.programs, now)
            }
        }
        addReminder(channel, program)
    }

internal fun MainActivity.addReminder(channel: TvApi.Channel?, program: Program?) {
        if (channel == null || program == null) {
            showChip(getString(R.string.favourite_program_no_title))
            return
        }
        val reminder = Reminder()
        reminder.channelId = channel.id
        reminder.channelName = if (TextUtils.isEmpty(channel.name))
            getString(R.string.channel_generic)
        else
            channel.name
        reminder.title = program.title
        reminder.startMs = program.startMs
        reminder.endMs = program.endMs
        reminder.leadMinutes = 5
        ReminderStore.get(this).add(reminder)
        schedule(this, reminder)
        showChip(getString(R.string.reminders_added, reminder.title), 4000)
    }

internal fun MainActivity.pvrStorageText(): String {
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                val manager = getSystemService(Context.STORAGE_SERVICE) as StorageManager?
                if (manager != null) {
                    for (volume in manager.getStorageVolumes()) {
                        if (volume.isRemovable()
                            && Environment.MEDIA_MOUNTED == volume.getState()
                        ) {
                            return getString(R.string.diagnostics_pvr_volume)
                        }
                    }
                }
            }
        } catch (ignored: Throwable) {
            // вендорский StorageManager мог быть урезан
        }
        return getString(R.string.diagnostics_pvr_none)
    }

/**
 * Строки дополнения из IPTV в диагностике: что включено, сколько каналов
 * сопоставлено из всего списка, сколько передач дошло до показа, когда была
 * последняя сверка и чем она кончилась.
 *
 * Строки идут в разделе приложения и до строк совместимости: дополнение —
 * это состояние приложения, а не свойство железа, и рядом с «Программой
 * передач» оно читается на месте. Ни одного сетевого чтения здесь нет:
 * снимок [IptvStatus] уже собран на главном потоке.
 */
internal fun MainActivity.addIptvItems(items: MutableList<DiagnosticsPanel.Item>) {
        val status = IptvSync.get(this).status()
        val total = if (cache == null) 0 else cache!!.channelCount()
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_iptv),
                IptvLabel.diagnosticsValue(this, status, total),
                DiagnosticsPanel.SECTION_APP
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_iptv_source),
                IptvLabel.diagnosticsSource(this, status),
                DiagnosticsPanel.SECTION_APP
            )
        )
    }

internal fun MainActivity.addCompatibilityItems(items: MutableList<DiagnosticsPanel.Item>) {
        addIptvItems(items)
        val compat = snapshot()
        if (compat == null) {
            val pending = getString(R.string.compat_probe_pending)
            items.add(
                DiagnosticsPanel.Item(
                    getString(R.string.diagnostics_signal_level), pending,
                    DiagnosticsPanel.SECTION_DEVICE
                )
            )
            items.add(
                DiagnosticsPanel.Item(
                    getString(R.string.diagnostics_capabilities), pending,
                    DiagnosticsPanel.SECTION_DEVICE
                )
            )
            items.add(
                DiagnosticsPanel.Item(
                    getString(R.string.diagnostics_advanced), pending,
                    DiagnosticsPanel.SECTION_DEVICE
                )
            )
            items.add(
                DiagnosticsPanel.Item(
                    getString(R.string.diagnostics_vendor), pending,
                    DiagnosticsPanel.SECTION_DEVICE
                )
            )
            items.add(
                DiagnosticsPanel.Item(
                    getString(R.string.diagnostics_profile), pending,
                    DiagnosticsPanel.SECTION_DEVICE
                )
            )
            return
        }
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_signal_level),
                compatibilitySignalLevel(compat), DiagnosticsPanel.SECTION_DEVICE
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_capabilities),
                getString(
                    R.string.diagnostics_capabilities_value,
                    compatValue(compat.tif), compatValue(compat.epg),
                    compatValue(compat.signalReason), compatValue(compat.pip)
                ),
                DiagnosticsPanel.SECTION_DEVICE
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_advanced),
                getString(
                    R.string.diagnostics_advanced_value,
                    compatValue(compat.recording), compatValue(compat.multiview),
                    compatValue(compat.hdr), compatValue(compat.cec)
                ),
                DiagnosticsPanel.SECTION_DEVICE
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_vendor),
                getString(
                    R.string.diagnostics_vendor_value,
                    compatValue(compat.vendorApi), compatValue(compat.pictureMenu),
                    compatValue(compat.rootBridge)
                ),
                DiagnosticsPanel.SECTION_DEVICE
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_profile),
                (compat.family.name + " · " + compat.facts.buildLabel()
                        + " · " + compat.variant.name.lowercase()),
                DiagnosticsPanel.SECTION_DEVICE
            )
        )
    }

internal fun MainActivity.compatibilitySignalLevel(compat: TvCompatibility.Snapshot): String {
        val support = compatValue(compat.signalLevel)
        if (compat.facts.sdk < 33) {
            return getString(R.string.compat_signal_level_api, support)
        }
        if (!compat.facts.tif) {
            return getString(R.string.compat_signal_level_no_tif, support)
        }
        return support
    }

internal fun MainActivity.compatValue(support: Support): String {
        when (support) {
            Support.YES -> return getString(R.string.compat_yes)
            Support.NO -> return getString(R.string.compat_no)
            Support.PRIVILEGED -> return getString(R.string.compat_privileged)
            else -> return getString(R.string.compat_unknown)
        }
    }

internal fun MainActivity.startLinkServerIfNeeded() {
        configureLink()
        if (!linkEnabled) {
            return
        }
        val address = localIpv4()
        if (address == null || address.isEmpty() || "0.0.0.0" == address) {
            // Холодный старт: телевизор ещё не получил адрес. Связка ждёт
            // слушателя сети и повторяет попытку сама, а не до следующего
            // выхода из экрана — иначе сопряжённый телефон висел бы «нет связи»
            // до тех пор, пока человек сам не тронет настройки.
            Log.w(MainActivity.TAG, "LINK: нет локального адреса — жду сеть")
            scheduleLinkAddressRetry()
            return
        }
        if (linkIsRunning()) {
            if (address == linkBoundAddress) {
                return
            }
            // Адрес сменился (роутер, переподключение): сервер слушает старый,
            // и телефону туда не достучаться. Перепривязка держит то же
            // сопряжение — реестр устройств и секреты не меняются.
            Log.i(MainActivity.TAG, "LINK: адрес сменился $linkBoundAddress → $address")
            stopLinkServer()
        }
        linkToken = settings!!.ensureLinkToken()
        settings!!.ensureLinkServerId()
        val server = TvLinkServer()
        if (server.start(linkPort, address, linkToken, linkHost)) {
            linkServer = server
            linkBoundAddress = address
            Log.i(MainActivity.TAG, "LINK: http://" + address + ":" + linkPort)
            afterLinkStarted(address)
        } else {
            linkBoundAddress = ""
            scheduleLinkAddressRetry()
        }
    }

/**
 * Одна отложенная попытка поднять связку: нужна, пока адрес не выдан.
 * Попытка дешёвая и идемпотентная ([startLinkServerIfNeeded] выходит сразу,
 * если сервер уже слушает нужный адрес), повторы склеены порогом.
 */
internal fun MainActivity.scheduleLinkAddressRetry() {
        val now = SystemClock.elapsedRealtime()
        if (now - linkAddressRetryAt < LINK_RETRY_GAP_MS) {
            return
        }
        linkAddressRetryAt = now
        handler.postDelayed({
            if (!sessionSuspended && !destroyed) {
                startLinkServerIfNeeded()
            }
        }, LINK_RETRY_MS)
    }

/**
 * Слушатель сети для связки.
 *
 * Адрес телевизора даёт роутер, поэтому в момент старта экрана его ещё может не
 * быть, а после перезагрузки роутера он вовсе меняется. Без этого слушателя
 * связка поднималась только на `onResume`, и телефон терял телевизор до
 * следующего выхода из экрана.
 *
 * Живёт ровно пока экран активен: фоновых служб у ТВ-сборки нет, и сигнал о
 * сети в фоне некому обрабатывать.
 */
internal fun MainActivity.startLinkNetworkWatch() {
        if (linkNetworkCallback != null) {
            return
        }
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onNetworkMightHaveLinkAddress()
            }

            override fun onLost(network: Network) {
                // Сеть упала: адрес, на котором слушает сервер, больше не его.
                // Следующий onAvailable даст новый адрес, и попытка перепривязать
                // придёт сама.
                onNetworkMightHaveLinkAddress()
            }
        }
        linkNetworkCallback = callback
        try {
            manager.registerNetworkCallback(NetworkRequest.Builder().build(), callback)
        } catch (e: Throwable) {
            // Прошивка не пустила слушателя: связка по-прежнему поднимается на
            // каждом onResume, это не отказ, а прежний путь.
            Log.w(MainActivity.TAG, "LINK: слушатель сети недоступен: ${e.message}")
            linkNetworkCallback = null
        }
    }

internal fun MainActivity.stopLinkNetworkWatch() {
        val callback = linkNetworkCallback ?: return
        linkNetworkCallback = null
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        try {
            manager.unregisterNetworkCallback(callback)
        } catch (ignored: Throwable) {
            // Already unregistered by the system.
        }
    }

/** Сеть шевельнулась: возможно, адрес появился или сменился. */
internal fun MainActivity.onNetworkMightHaveLinkAddress() {
        val now = SystemClock.elapsedRealtime()
        if (now - linkAddressRetryAt < LINK_RETRY_GAP_MS) {
            return
        }
        linkAddressRetryAt = now
        handler.post { startLinkServerIfNeeded() }
    }

/**
 * Строка сопряжённых телефонов на панели связки: человек должен видеть, что
 * телевизор помнит его устройство, а не только «ждём QR».
 */
internal fun MainActivity.refreshLinkDevices() {
        val panel = linkQrPanel ?: return
        if (!panel.isOpen()) {
            return
        }
        panel.refreshDevices()
    }

internal fun MainActivity.afterLinkStarted(address: String) {
        if (cache != null) {
            cache!!.requestAllEpg()
        }
        settings!!.pairingCode()
        if (linkQrPanel != null && linkQrPanel!!.isOpen()) {
            linkQrPanel!!.open(address, settings!!.pairingCode())
        }
    }

internal fun MainActivity.linkIsRunning(): Boolean {
        return linkServer != null && linkServer!!.isRunning()
    }

/**
 * Заявляет серверу связки, что состояние телевизора изменилось: открылась или
 * закрылась панель, настроен канал, поставлена или снята звезда, пропал сигнал.
 * Сервер будит свой поток рассылки, и телефон получает состояние по WebSocket
 * в том же кадре, а не к следующей плановой сверке.
 *
 * Вызывается с главного потока: сервер ничего здесь не читает и не отправляет,
 * у него остаётся только отметка «изменилось». Когда связка выключена, стоимость
 * вызова — проверка поля.
 *
 * Покрытие: нажатия (пульт, клавиатура и клавиши с телефона — через шину
 * [RemoteKeyBus]), долгое OK, всё, что пересобирает открытые окна, экран канала
 * и признак ошибки сигнала. Перемены без своего события (переход «сейчас/далее»
 * по программе) доносит плановая сверка сервера.
 */
internal fun MainActivity.notifyLinkStateChanged() {
        linkServer?.notifyStateChanged()
    }

internal fun MainActivity.stopLinkServer() {
        if (linkServer != null) {
            linkServer!!.stop()
            linkServer = null
        }
        linkBoundAddress = ""
    }

internal fun MainActivity.configureLink() {
        if (settings == null) {
            settings = SettingsStore.get(this)
        }
        linkEnabled = settings!!.linkEnabled()
        linkPort = 8765
        linkToken = settings!!.linkToken()
        // Отладочные ключи могут только включить связку для проверки; токен и
        // код всегда берутся из пользовательского хранилища.
        if (this.isDebuggable) {
            try {
                if ("1" == Settings.Global.getString(
                        getContentResolver(), MainActivity.LINK_ENABLED_KEY
                    )
                ) {
                    linkEnabled = true
                }
                linkPort = MainActivity.parseSetting(
                    Settings.Global.getString(
                        getContentResolver(), MainActivity.LINK_PORT_KEY
                    ), linkPort
                )
            } catch (ignored: Throwable) {
                // ключей нет — обычный режим
            }
        }
    }

internal fun MainActivity.localIpv4(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val network = interfaces.nextElement()
                if (network.isLoopback() || !network.isUp()) {
                    continue
                }
                val addresses = network.getInetAddresses()
                while (addresses.hasMoreElements()) {
                    val address = addresses.nextElement()
                    if (!address.isLoopbackAddress() && address.getAddress() != null && address.getAddress().size == 4 && address.isSiteLocalAddress()) {
                        return address.getHostAddress()
                    }
                }
            }
        } catch (ignored: Throwable) {
        }
        return "0.0.0.0"
    }

internal fun MainActivity.onMainJson(task: Callable<String>): String {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return task.call()
            } catch (ignored: Throwable) {
                return "{\"error\":\"internal\"}"
            }
        }
        val result = arrayOfNulls<String>(1)
        val latch = CountDownLatch(1)
        runOnUiThread(object : Runnable {
            override fun run() {
                try {
                    result[0] = task.call()
                } catch (ignored: Throwable) {
                    result[0] = "{\"error\":\"internal\"}"
                } finally {
                    latch.countDown()
                }
            }
        })
        try {
            if (!latch.await(1500, TimeUnit.MILLISECONDS)) {
                return "{\"error\":\"timeout\"}"
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return "{\"error\":\"interrupted\"}"
        }
        return (if (result[0] == null) "{\"error\":\"empty\"}" else result[0])!!
    }

internal fun MainActivity.buildLinkState(): String {
        try {
            val state = JSONObject()
            state.put("revision", SystemClock.uptimeMillis())
            state.put("window", linkWindow())
            val channel = currentChannel()
            if (channel != null) {
                val item = JSONObject()
                item.put("id", channel.id)
                item.put("number", channel.number)
                item.put("name", channel.name)
                item.put("favourite", isFavourite(channel))
                state.put("channel", item)
                val entry = if (cache == null) null else cache!!.epg(channel.id)
                val now = System.currentTimeMillis()
                val current: Program? =
                    if (entry == null) null else MainActivity.Companion.nowProgram(entry.programs, now)
                val next: Program? =
                    if (entry == null) null else MainActivity.Companion.nextProgram(entry.programs, now)
                if (current != null) {
                    state.put("now", current.title)
                    state.put("nowStart", current.startMs)
                    state.put("nowEnd", current.endMs)
                }
                if (next != null) {
                    state.put("next", next.title)
                    state.put("nextStart", next.startMs)
                    state.put("nextEnd", next.endMs)
                }
            }
            val errors = JSONArray()
            for (id in signalErrorChannels) errors.put(id)
            state.put("signalErrors", errors)
            state.put("signal", MainActivity.safe(signalText()))
            state.put("tracks", MainActivity.safe(tracksText()))
            // Нижняя строка экрана канала уезжает на телефон готовой: телефон
            // показывает те же слова про сигнал, а не собирает их заново из
            // `signal` и `tracks` — иначе формулировки на двух экранах разойдутся.
            // Здесь лежит ровно то, что видел зритель телевизора: и про настройку,
            // и про потерю, и про экран проблемы.
            state.put("note", MainActivity.safe(stageContentNote))
            state.put("noteError", currentSignalError)
            state.put("version", versionName())
            state.put("build", versionCode())
            state.put(
                "device", if (Build.MODEL == null)
                    ""
                else
                    Build.MODEL
            )
            state.put("online", true)
            // Громкость телевизора — та же, что меняют аппаратные кнопки
            // громкости: поток музыки. Ползунок на телефоне показывает её как
            // есть и двигает, а не догадывается о положении по своим шагам.
            state.put("volume", linkVolumePercent())
            // Выключен ли звук клавишей Mute. Уровень при этом не меняется:
            // телефон рисует на ползунке прежнюю громкость и отдельную метку
            // «без звука», а не ноль — иначе после возврата звука он бы его
            // «восстанавливал» на чужое значение.
            state.put("muted", linkVolumeMuted())
            return state.toString()
        } catch (e: Throwable) {
            return "{\"error\":\"state\"}"
        }
    }

internal fun MainActivity.buildLinkChannels(): String {
        try {
            val result = JSONArray()
            for (index in navigationIndexes) {
                val channel = channels.get(index!!)
                val item = JSONObject()
                item.put("id", channel.id)
                item.put("number", channel.number)
                item.put("name", channel.name)
                item.put("serviceType", nz(channel.serviceType))
                item.put("videoFormat", nz(channel.videoFormat))
                item.put("videoResolution", nz(channel.videoResolution))
                item.put("browsable", channel.browsable)
                item.put("locked", channel.locked)
                item.put("scrambled", channel.scrambled)
                item.put("favourite", isFavourite(channel))
                result.put(item)
            }
            val root = JSONObject()
            root.put("channels", result)
            return root.toString()
        } catch (e: Throwable) {
            return "{\"error\":\"channels\"}"
        }
    }

internal fun MainActivity.buildLinkGuide(): String {
        try {
            if (cache != null) {
                cache!!.requestAllEpg()
            }
            val now = System.currentTimeMillis()
            val from = now - 2L * 60L * 60L * 1000L
            val to = now + 24L * 60L * 60L * 1000L
            val guide = JSONObject()
            for (channel in channels) {
                val entry = if (cache == null) null else cache!!.epg(channel.id)
                if (entry == null || entry.programs == null) {
                    continue
                }
                val list = JSONArray()
                for (program in entry.programs) {
                    if (program.endMs < from || program.startMs > to) {
                        continue
                    }
                    val item = JSONObject()
                    item.put("id", program.id)
                    item.put("t", nz(program.title))
                    item.put("s", program.startMs)
                    item.put("e", program.endMs)
                    if (!TextUtils.isEmpty(program.description)) {
                        item.put("d", program.description)
                    }
                    if (!TextUtils.isEmpty(program.rating)) {
                        item.put("r", program.rating)
                    }
                    list.put(item)
                }
                if (list.length() > 0) {
                    guide.put(channel.id.toString(), list)
                }
            }
            val root = JSONObject()
            root.put("guide", guide)
            root.put("at", now)
            return root.toString()
        } catch (e: Throwable) {
            return "{\"error\":\"guide\"}"
        }
    }

internal fun MainActivity.buildLinkFavourites(): String {
        try {
            val state = favouriteState()
            val channels = JSONArray()
            // Телефон получает эффективное избранное: личные отметки и каналы
            // активных групп — то же, что показывает список на телевизоре.
            for (value in state.favouriteChannelIds()) {
                try {
                    channels.put(value.toLong())
                } catch (ignored: Throwable) {
                }
            }
            val programs = JSONArray()
            for (title in state.favouriteProgramTitles()) {
                if (!TextUtils.isEmpty(title.title)) {
                    programs.put(title.title)
                }
            }
            val root = JSONObject()
            root.put("channels", channels)
            root.put("programs", programs)
            return root.toString()
        } catch (e: Throwable) {
            return "{\"error\":\"favourites\"}"
        }
    }

internal fun MainActivity.buildLinkFavouriteProgram(title: String?): String {
        if (TextUtils.isEmpty(title)) {
            return "{\"ok\":false}"
        }
        toggleFavouriteProgramTitle(title)
        // Слушатель Favourites.Listener автоматически обновит открытые окна телевизора.
        return "{\"ok\":true,\"favourite\":" + isFavouriteProgram(title) + "}"
    }

internal fun MainActivity.buildLinkFavourite(value: String): String {
        // Отметка избранного приходит с телефона идентификатором строки
        // TvProvider, поэтому значение без префикса читается как id, а номером
        // оно становится только при отсутствии такого id: прежний разбор одним
        // условием ставил звезду чужому каналу, если его номер совпадал со
        // значением (см. LinkTune).
        val index = LinkTune.indexOf(
            value,
            channels.size,
            { channels.get(it).id },
            { channels.get(it).number },
            plainMeansId = true
        )
        if (index < 0) {
            return "{\"ok\":false}"
        }
        val channel = channels.get(index)
        toggleFavourite(channel)
        // Слушатель Favourites.Listener автоматически обновит открытые окна телевизора.
        return ("{\"ok\":true,\"favourite\":" + isFavourite(channel)
                + ",\"id\":" + channel.id + "}")
    }

/**
 * Настройка канала по ссылке из связки.
 *
 * Слово от телефона больше не разбирается «и как id, и как номер» одним
 * условием. Номер «04» — это четыре, а столбец _ID таблицы каналов TvProvider
 * тоже автоинкремент, то есть небольшие целые числа: прежняя проверка
 * `channel.id == value.toLong()` срабатывала раньше проверки номера на канале,
 * чья строка имеет id 4, и телевизор настраивал чужой канал. Теперь вид ссылки
 * приходит из [LinkTune]: `id:1234` — только по id строки, `number:04` — только
 * по номеру, голое значение — как в прежней сборке телефона (номер, затем id).
 */
internal fun MainActivity.buildLinkTune(value: String): String {
        val index = LinkTune.indexOf(
            value,
            channels.size,
            { channels.get(it).id },
            { channels.get(it).number },
            // Настраивать можно только тюнерный вход: чужой канал с тем же
            // номером в списке не перекрывает канал эфира.
            { this.isTuner(channels.get(it)) }
        )
        val ok = index >= 0 && tuneAt(index)
        // Переключение с телефона видно и в открытых окнах: строка списка,
        // звёзды панели передач, плашка информации и экран канала.
        refreshOpenWindows()
        return "{\"ok\":" + ok + ",\"window\":\"" + linkWindow() + "\"}"
    }

/**
 * Громкость телевизора в процентах шкалы телефона; [VolumeScale.UNKNOWN] —
 * поток недоступен.
 *
 * Читается тот же поток, что меняют аппаратные кнопки громкости телевизора
 * ([AudioManager.STREAM_MUSIC], см. setVolumeControlStream в MainActivity),
 * поэтому ползунок на телефоне показывает настоящую громкость телевизора, а не
 * относительную громкость ТВ-сессии, которой управляют плавные переходы канала.
 */
internal fun MainActivity.linkVolumePercent(): Int {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return VolumeScale.UNKNOWN
        return try {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            // У выключенного звука getStreamVolume честно отвечает нулём: сама
            // система уровень помнит, но прочитать его нечем. Поэтому при
            // выключенном звуке телевизор отдаёт последний известный уровень —
            // иначе шкала на телефоне падала бы в ноль, хотя громкость не
            // менялась, и после возврата звука зритель видел бы неправду.
            if (linkVolumeMuted() && lastVolumePercent != VolumeScale.UNKNOWN) {
                lastVolumePercent
            } else {
                val percent = VolumeScale.percent(
                    audio.getStreamVolume(AudioManager.STREAM_MUSIC), max
                )
                lastVolumePercent = percent
                percent
            }
        } catch (ignored: Throwable) {
            VolumeScale.UNKNOWN
        }
    }

/**
 * Последний измеренный уровень громкости телевизора, проценты шкалы.
 *
 * Нужен только на время выключенного звука: система отвечает нулём, а
 * запомненный уровень остаётся настоящим — телевизор его не менял.
 */
private var lastVolumePercent = VolumeScale.UNKNOWN

/**
 * Ставит громкость телевизора по проценту с ползунка телефона и возвращает
 * применённый процент: прошивка округляет уровень до своего шага (у потока их
 * немного), и телефон показывает ровно то, что стало слышно на телевизоре.
 */
internal fun MainActivity.applyLinkVolume(percent: Int): Int {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return VolumeScale.UNKNOWN
        return try {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(
                AudioManager.STREAM_MUSIC, VolumeScale.index(percent, max), 0
            )
            // Смена уровня сама снимает выключенный звук — так ведёт себя
            // система, и для зрителя это естественно: он потянул громкость.
            val applied = VolumeScale.percent(
                audio.getStreamVolume(AudioManager.STREAM_MUSIC), max
            )
            lastVolumePercent = applied
            applied
        } catch (ignored: Throwable) {
            VolumeScale.UNKNOWN
        }
    }

/**
 * Выключен ли звук телевизора клавишей Mute.
 *
 * Спрашиваем у системы флаг потока музыки, а не запоминаем своё состояние: звук
 * глушат и аппаратная клавиша MUTING телевизора, и системное меню, и сама
 * связка — телефон обязан показывать то, что слышит зритель.
 */
internal fun MainActivity.linkVolumeMuted(): Boolean {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return linkMuteFallback
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return linkMuteFallback
        return try {
            audio.isStreamMute(AudioManager.STREAM_MUSIC)
        } catch (ignored: Throwable) {
            linkMuteFallback
        }
    }

/**
 * Состояние звука для прошивок без штатного переключателя (до Android 6).
 * Там глушение идёт нулём относительной громкости ТВ-сессии, и спросить у
 * системы «выключен ли звук» нечем — запоминаем сами.
 */
private var linkMuteFallback = false

/**
 * Выключает или возвращает звук телевизора, не трогая уровень громкости.
 *
 * Клавиша Mute на телефоне присылает «mute:on» / «mute:off», а не «volume:0»:
 * уровень остаётся тем, что стоял, и после возврата звука зритель слышит
 * прежнюю громкость. Прошивка, которая не знает штатного переключателя
 * (до Android 6 такого вызова нет), глушится через ноль относительной
 * громкости ТВ-сессии — тогда вещание замолкает, а системный уровень остаётся
 * нетронутым.
 */
internal fun MainActivity.applyLinkMute(mode: Int): Boolean {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false
        return try {
            val muted = linkVolumeMuted()
            val wantMuted = when (mode) {
                VolumeScale.MUTE_ON -> true
                VolumeScale.MUTE_OFF -> false
                else -> !muted
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val direction = if (wantMuted) AudioManager.ADJUST_MUTE
                    else AudioManager.ADJUST_UNMUTE
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
            } else {
                // До Android 6 штатного переключателя нет: глушим вещание
                // нулём относительной громкости ТВ-сессии, системный уровень
                // при этом не меняется. Флаг запоминаем — спросить его у
                // системы на этой версии нельзя.
                linkMuteFallback = wantMuted
                live?.setRelativeVolume(if (wantMuted) 0f else 1f)
            }
            linkVolumeMuted() == wantMuted
        } catch (ignored: Throwable) {
            false
        }
    }

internal fun MainActivity.buildLinkCommand(action: String?): String {
        // Кнопка телефона — это нажатие клавиши пульта, а не отдельная
        // команда: она проходит тот же вход (dispatchKeyEvent → шина), поэтому
        // открытые панели, удержание OK, полёт игры и прочие состояния экрана
        // обрабатывают её ровно так же, как нажатие с настоящего пульта.
        //
        // Набор номера приходит префиксом keys: — цифры и OK уходят в шину
        // поштучно, как будто их набрали на пульте.
        // Громкость приходит не клавишей, а числом шкалы: палец на ползунке
        // двигается десятки раз в секунду, и переводить это в «громче/тише»
        // значило бы гадать о шаге. Процент переводится в индекс потока музыки
        // — того же, что у аппаратных кнопок громкости.
        // Mute — отдельная команда: «mute:on» гасит звук, не трогая уровень,
        // поэтому вернуть звук можно на ту же громкость.
        val mute = VolumeScale.parseMute(action)
        if (mute != VolumeScale.UNKNOWN) {
            val ok = applyLinkMute(mute)
            return ("{\"ok\":" + ok + ",\"muted\":" + linkVolumeMuted()
                    + ",\"volume\":" + linkVolumePercent() + "}")
        }
        val volume = VolumeScale.parseCommand(action)
        if (volume != VolumeScale.UNKNOWN) {
            val applied = applyLinkVolume(volume)
            return ("{\"ok\":" + (applied != VolumeScale.UNKNOWN)
                    + ",\"volume\":" + applied + "}")
        }
        if (action != null && action.startsWith("keys:")) {
            injectChannelNumber(action.substring(5))
            refreshOpenWindows()
            return "{\"ok\":true,\"window\":\"" + linkWindow() + "\"}"
        }
        val keyCode = LinkKeys.keyCodeFor(action)
        val handled = injectRemoteKey(keyCode)
        // Нажатие могло поменять то, что видно в открытом окне (звезда, канал,
        // сама панель) — окна обновляем на месте, фокус не перехватываем.
        refreshOpenWindows()
        return "{\"ok\":" + handled + ",\"window\":\"" + linkWindow() + "\"}"
    }

internal fun MainActivity.linkWindow(): String {
        if (settingsPanel != null && settingsPanel!!.isOpen()) {
            return "settings"
        }
        if (diagnosticsPanel != null && diagnosticsPanel!!.isOpen()) {
            return "diagnostics"
        }
        if (scheduleOpen) {
            return "guide"
        }
        if (favouriteProgramsOpen) {
            return "favourites"
        }
        if (listOpen) {
            return "list"
        }
        if (infoVisible) {
            return "info"
        }
        return "live"
    }

internal fun MainActivity.versionName(): String? {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName
        } catch (ignored: Throwable) {
            return "?"
        }
    }

internal fun MainActivity.versionCode(): Int {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode
        } catch (ignored: Throwable) {
            return 0
        }
    }

// MARK: - Пороги подъёма связки

/** Пауза между попытками поднять связку, когда адреса ещё нет. */
private const val LINK_RETRY_MS = 5000L

/** Не чаще этого порога повторяем попытку: сеть может шевелиться на каждом кадре. */
private const val LINK_RETRY_GAP_MS = 3000L
