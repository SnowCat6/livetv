// MainActivityInput.kt — BACK/выход, звук, пульт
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


internal fun MainActivity.closeTopWindow(): Boolean {
        if (multiViewOpen) {
            closeMultiView(false)
            return true
        }
        if (favouriteGroupsPanel != null && favouriteGroupsPanel!!.isOpen()) {
            closeFavouriteGroups()
            return true
        }
        if (linkQrPanel != null && linkQrPanel!!.isOpen()) {
            closeLinkQr()
            return true
        }
        if (aboutPanel != null && aboutPanel!!.isOpen()) {
            closeAbout()
            return true
        }
        if (settingsPanel != null && settingsPanel!!.isOpen()) {
            closeSettings()
            return true
        }
        if (diagnosticsPanel != null && diagnosticsPanel!!.isOpen()) {
            closeDiagnostics()
            return true
        }
        if (scheduleOpen) {
            closeSchedule()
            return true
        }
        if (favouriteProgramsOpen) {
            closeFavouriteProgramsPanel()
            return true
        }
        if (listOpen) {
            closeChannelList()
            return true
        }
        if (infoVisible) {
            hideInfo()
            return true
        }
        return false
    }

    /**
     * Открыт ли любой диалог или панель. Плашка с обещанием «OK — смотреть»
     * под окном бессмысленна: клавишу заберёт панель, а предложение погаснет
     * вместе с плашкой, поэтому такие вещи откладываются.
     */
internal fun MainActivity.anyWindowOpen(): Boolean {
        return scheduleOpen || listOpen || infoVisible || favouriteProgramsOpen
                || groupPanelOpen()
                || (settingsPanel != null && settingsPanel!!.isOpen())
                || (diagnosticsPanel != null && diagnosticsPanel!!.isOpen())
                || (aboutPanel != null && aboutPanel!!.isOpen())
                || (linkQrPanel != null && linkQrPanel!!.isOpen())
    }

internal fun MainActivity.handleBack() {
        if (closeTopWindow()) {
            return
        }
        // На Android 5.x нет ни программы, ни панели канала: подсказываем
        // только реально доступный выход.
        showChip(
            getString(
                if (hasChannelListings())
                    R.string.hint_back
                else
                    R.string.hint_back_minimal
            )
        )
    }

internal fun MainActivity.rebuildListIndexes() {
        listIndexes.clear()
        for (index in navigationIndexes) {
            val channel = channels.get(index!!)
            if (favouritesOnly && !isFavourite(channel)) {
                continue
            }
            listIndexes.add(index)
        }
    }

internal fun MainActivity.rebuildNavigationIndexes() {
        navigationIndexes.clear()
        if (settings == null) {
            navigationIndexes.addAll(tunerIndexes)
            return
        }
        for (index in tunerIndexes) {
            val channel = channels.get(index)
            if (!settings!!.isHidden(channel.id)) {
                navigationIndexes.add(index)
            }
        }
        Collections.sort<Int?>(navigationIndexes, object : Comparator<Int?> {
            override fun compare(left: Int?, right: Int?): Int {
                val a = channels.get(left!!)
                val b = channels.get(right!!)
                val rankA = settings!!.rankOf(a.id)
                val rankB = settings!!.rankOf(b.id)
                if (rankA != rankB) {
                    return if (rankA < rankB) -1 else 1
                }
                val number: Int = MainActivity.compareChannelNumber(a.number, b.number)
                if (number != 0) {
                    return number
                }
                return a.name.compareTo(b.name, ignoreCase = true)
            }
        })
    }

internal fun MainActivity.visibleTunerCount(): Int {
        return navigationIndexes.size
    }

internal fun MainActivity.clampListSelection() {
        val max = listIndexes.size - 1
        if (listSelected < 0) {
            listSelected = 0
        } else if (listSelected > max) {
            listSelected = max
        }
    }

internal fun MainActivity.updateListHeader() {
        val total = visibleTunerCount()
        val shown = if (favouritesOnly) tunerFavouriteCount() else listIndexes.size
        if (favouritesOnly) {
            listCount!!.setText(getString(R.string.list_count_favourites, shown, total))
        } else {
            val marks = tunerFavouriteCount()
            val count = getResources().getQuantityString(
                R.plurals.channels_count, total, total
            )
            listCount!!.setText(if (marks > 0) count + " · ★ " + marks else count)
        }
        if (listTabAll != null && listTabFavorites != null) {
            styleFilterTab(listTabAll!!, !favouritesOnly)
            styleFilterTab(listTabFavorites!!, favouritesOnly)
        }
        updateListEmptyState()
    }

internal fun MainActivity.updateListEmptyState() {
        if (listView == null || listEmpty == null) {
            return
        }
        val empty = listIndexes.isEmpty()
        listView!!.setVisibility(if (empty) View.GONE else View.VISIBLE)
        listEmpty!!.setVisibility(if (empty) View.VISIBLE else View.GONE)
        listEmpty!!.setText(
            if (favouritesOnly)
                R.string.list_favourites_empty
            else
                R.string.list_empty
        )
    }

internal fun MainActivity.toggleFavouritesFilter() {
        if (!listOpen) {
            favouritesOnly = true
            openChannelList()
            return
        }
        setFavouritesFilter(!favouritesOnly)
    }

internal fun MainActivity.setFavouritesFilter(only: Boolean) {
        if (favouritesOnly == only) {
            return
        }
        favouritesOnly = only
        favouritesPendingRefresh = false
        rebuildListIndexes()
        if (listSelected >= listIndexes.size) {
            listSelected = 0
        }
        clampListSelection()
        updateListHeader()
        listAdapter!!.notifyDataSetChanged()
        if (listIndexes.isEmpty()) {
            showChip(getString(R.string.list_no_favourites_hint))
        } else {
            scrollListToSelection()
        }
        Log.i(MainActivity.TAG, "фильтр списка: " + (if (favouritesOnly) "только избранные" else "все каналы"))
    }

internal fun MainActivity.listPositionOf(channelIndex: Int): Int {
        for (i in listIndexes.indices) {
            if (listIndexes.get(i) == channelIndex) {
                return i
            }
        }
        return -1
    }

internal fun MainActivity.listChannel(position: Int): TvApi.Channel {
        return channels.get(listIndexes.get(position)!!)
    }

/**
 * Курсор открытого списка следует за эфиром: клавиши каналов переключают
 * телепрограмму, не закрывая списка, и подсветка должна встать на идущий канал —
 * иначе OK вернул бы зрителя на прежний канал.
 */
internal fun MainActivity.followListSelection() {
        if (!listOpen) {
            return
        }
        val position = listPositionOf(currentIndex)
        if (position < 0 || position == listSelected) {
            return
        }
        val previous = listSelected
        listSelected = position
        repaintListRow(previous)
        repaintListRow(listSelected)
        scrollListRowIntoView()
    }

/**
 * Курсор списка каналов. Механизм листания один на все панели ([ListCursor]),
 * перекраской строки заведует адаптер.
 */
internal fun MainActivity.listCursor(): ListCursor? {
        val view = listView ?: return null
        return ListCursor(view, dp(52), MainActivity.LIST_SCROLL_MS) { position ->
            repaintListRow(position)
        }
    }

internal fun MainActivity.moveListSelection(delta: Int) {
        val total = listIndexes.size
        if (total <= 0) {
            return
        }
        val previous = listSelected
        val cursor = listCursor()
        if (cursor == null) {
            listSelected = ((listSelected + delta) % total + total) % total
            listAdapter!!.notifyDataSetChanged()
            return
        }
        listSelected = cursor.step(listSelected, delta, total)
        // Перерисовываем только две строки — прежнюю и новую. Полный
        // notifyDataSetChanged на каждое нажатие заново собирает все видимые
        // строки, и список подёргивается.
        cursor.move(previous, listSelected, total)
    }

/**
 * Перекрашивает прежнюю и новую строки под новое выделение — без записи текста,
 * чтобы список не пересобирал себя и не сбрасывал прокрутку.
 */
internal fun MainActivity.repaintListRow(position: Int) {
        val view = listView ?: return
        val adapter = listAdapter ?: return
        if (position < view.firstVisiblePosition || position > view.lastVisiblePosition) {
            return
        }
        val child = view.getChildAt(position - view.firstVisiblePosition) ?: return
        adapter.applySelectionAt(position, child)
    }

/**
 * Обновляет видимые строки после пачки приехавшей программы. Текст меняется,
 * поэтому строки просят раскладку — чтобы прокрутка не уехала в начало, до и
 * после перерисовки держим якорь: ту же первую строку на том же смещении.
 */
internal fun MainActivity.refreshVisibleListRows() {
        listCursor()?.repaintVisible(listIndexes.size)
    }

/** Держит выбранную строку целиком на экране — обычный шаг листания. */
internal fun MainActivity.scrollListRowIntoView() {
        listCursor()?.keepVisible(listSelected, listIndexes.size)
    }

/**
 * Ставит выбранную строку в середину видимой области. Нужно только там, где
 * позиция меняется разом: открытие списка, смена фильтра, правка порядка
 * каналов. Обычное листание так не работает — там строку докручивает
 * [scrollListRowIntoView], и ход получается пошаговым, без прыжков.
 */
internal fun MainActivity.scrollListToSelection() {
        listCursor()?.jumpTo(listSelected, listIndexes.size)
    }


internal fun MainActivity.activateListSelection() {
        if (listSelected < 0 || listSelected >= listIndexes.size) {
            return
        }
        val channelIndex = listIndexes.get(listSelected)!!
        if (channelIndex == currentIndex) {
            // Короткое OK на текущем канале избранное больше не меняет: канал уже
            // в эфире, поэтому панель просто закрывается. Звезду ставит и снимает
            // долгое OK — оно проводится как нажатие клавиши Favorite.
            closeChannelList()
            return
        }
        if (tuneAt(channelIndex)) {
            closeChannelList()
        }
    }

internal fun MainActivity.handleChannelListKey(keyCode: Int, repeatCount: Int): Boolean {
        if (MainActivity.isGuideKey(keyCode)) {
            // Из списка каналов GUIDE переводит в программу передач.
            closeChannelList()
            openSchedule()
            return true
        }
        if (MainActivity.isChannelListKey(keyCode)) {
            closeChannelList()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (repeatCount == 0) {
                if (favouritesOnly) {
                    // Листания групп в списке больше нет: «влево» возвращает
                    // к общему списку каналов.
                    setFavouritesFilter(false)
                } else {
                    // Первая вкладка: «влево» — тот же триггер, что и открыл
                    // панель, поэтому повторное нажатие её закрывает.
                    closeChannelList()
                }
            }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (repeatCount == 0) {
                if (favouritesOnly) {
                    // Последняя вкладка: «вправо» закрывает панель.
                    closeChannelList()
                } else {
                    setFavouritesFilter(true)
                }
            }
            return true
        }
        // Клавиши каналов и «последний канал» берёт маршрутизатор — список
        // остаётся навигацией стрелок и тоже следует за эфиром.
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            moveListSelection(-1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            moveListSelection(+1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            activateListSelection()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_GREEN || keyCode == KeyEvent.KEYCODE_BOOKMARK || keyCode == KeyEvent.KEYCODE_STAR) {
            toggleFavouriteOfSelection()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_BLUE) {
            toggleFavouritesFilter()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_YELLOW
            || keyCode == KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK
        ) {
            showChip(live!!.nextAudio().replace('\n', ' '))
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_CAPTIONS) {
            showChip(live!!.toggleSubtitles().replace('\n', ' '))
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_INFO) {
            closeChannelList()
            showInfo()
            return true
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            digits.append(('0'.code + (keyCode - KeyEvent.KEYCODE_0)).toChar())
            handler.removeCallbacks(applyDigits)
            handler.postDelayed(applyDigits, MainActivity.DIGIT_MS)
            showChip(getString(R.string.digit_chip, digits), MainActivity.DIGIT_MS)
            return true
        }
        return false
    }

internal fun MainActivity.languageName(code: String?): String {
        val label = languageLabel(this, code)
        return if (label.isEmpty()) getString(R.string.language_unknown) else label
    }

internal fun MainActivity.plate(color: Int, radius: Int): GradientDrawable {
        val shape = GradientDrawable()
        shape.setColor(color)
        if (radius > 0) {
            shape.setCornerRadius(radius.toFloat())
        }
        return shape
    }

internal fun MainActivity.panelBackground(): GradientDrawable {
        val opaque = settings != null
                && (settings!!.highContrast() || settings!!.reduceTransparency())
        // Боковая панель — прямоугольник у края экрана: без скруглений.
        return GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            if (opaque)
                intArrayOf(UiTokens.PANEL_SOLID, UiTokens.PANEL_SOLID)
            else
                intArrayOf(MainActivity.COLOR_PANEL_FROM, MainActivity.COLOR_PANEL_TO)
        )
    }

internal fun MainActivity.rightPanelBackground(): GradientDrawable {
        val opaque = settings != null
                && (settings!!.highContrast() || settings!!.reduceTransparency())
        // Правая панель — зеркальный прямоугольник у правого края.
        return GradientDrawable(
            GradientDrawable.Orientation.RIGHT_LEFT,
            if (opaque)
                intArrayOf(UiTokens.PANEL_SOLID, UiTokens.PANEL_SOLID)
            else
                intArrayOf(MainActivity.COLOR_PANEL_FROM, MainActivity.COLOR_PANEL_TO)
        )
    }

internal fun MainActivity.dp(value: Int): Int {
        return (value * getResources().getDisplayMetrics().density + 0.5f).toInt()
    }

internal fun MainActivity.ensureSessionVolume() {
        if (fader != null) {
            fader!!.ensureAudible()
        }
    }

internal fun MainActivity.handleWithoutListingsKey(keyCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            // «Вверх» уходит к каналу с меньшим номером: вендорский список
            // листается в обратную сторону. Клавиши каналов разбирает
            // маршрутизатор, здесь остаются только стрелки.
            switchWithoutListings(-1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            switchWithoutListings(+1)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_LAST_CHANNEL) {
            // Своего списка нет — просим вендорский вход вернуть прошлый канал.
            vendorChannelPre(this)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_YELLOW
            || keyCode == KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK
        ) {
            showChip(live!!.nextAudio().replace('\n', ' '))
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_CAPTIONS) {
            showChip(live!!.toggleSubtitles().replace('\n', ' '))
            return true
        }
        // Остальное в слепом режиме нечем обслужить: клавиша уйдёт системе.
        return false
    }

internal fun MainActivity.switchWithoutListings(delta: Int) {
        val keyCode = if (delta > 0)
            KeyEvent.KEYCODE_CHANNEL_UP
        else
            KeyEvent.KEYCODE_CHANNEL_DOWN
        if (live != null && live!!.isActive()) {
            // На Android 5.x канал переключает сама сессия: гасим звук в момент
            // нажатия (без паузы для картинки) и возвращаем, когда тюнер
            // сообщит о смене канала или сработает страховочный таймаут.
            if (fader != null) {
                fader!!.silenceNow()
            }
            if (!live!!.dispatchKey(keyCode)) {
                vendorChannelStep(this, delta > 0)
            }
            if (fader != null && fader!!.isAwaitingIn()) {
                handler.removeCallbacks(fadeInFallback)
                handler.postDelayed(fadeInFallback, MainActivity.SWITCH_AUDIO_RETUNE_MS)
            }
            return
        }
        vendorChannelStep(this, delta > 0)
    }

// MARK: - Долгое нажатие OK

/**
 * OK пульта: центр и ввод. NumPad Enter в правило не входит — там кнопка
 * остаётся за тем, кто её обслуживает (игровой экран).
 */
internal fun MainActivity.isOkKey(keyCode: Int): Boolean {
    return keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
}

/**
 * Снимает удержание OK: отложенное обычное действие, признак долгого нажатия и
 * саму принадлежность клавиши приложению.
 */
internal fun MainActivity.clearOkHold() {
    handler.removeCallbacks(okLongPress)
    okHoldDown = null
    okHoldFavoriteFired = false
    okHoldOwned = false
}

/**
 * Нажатие OK. Первое событие запускает отсчёт долгого; повторы удержания дольше
 * порога и нажатия, помеченные источником как долгие (`input keyevent
 * --longpress`, мосты, часть пультов), проводят Favorite сразу.
 */
internal fun MainActivity.beginOkPress(event: KeyEvent) {
    if (event.getRepeatCount() != 0) {
        // Повторы удержания: таймер мог застрять в очереди главного потока.
        val heldMs = event.getEventTime() - event.getDownTime()
        val longFlag = (event.getFlags() and KeyEvent.FLAG_LONG_PRESS) != 0
        if (okHoldDown != null && !okHoldFavoriteFired
            && (longFlag || heldMs >= MainActivity.OK_LONG_PRESS_MS)
        ) {
            fireOkFavorite(event)
        }
        return
    }
    // Новое нажатие забывает следы прежнего: потерянная отдача (чужое окно,
    // вендорский пульт) не должна глушить следующий клик.
    clearOkHold()
    okHoldOwned = true
    if ((event.getFlags() and KeyEvent.FLAG_LONG_PRESS) != 0) {
        fireOkFavorite(event)
        return
    }
    okHoldDown = KeyEvent(event)
    handler.postDelayed(okLongPress, MainActivity.OK_LONG_PRESS_MS)
}

/**
 * Отдача OK: короткое нажатие получает обычное действие своего экрана.
 *
 * `null` — нажатие приложением не перехватывалось, отдачу разбирает система.
 */
internal fun MainActivity.finishOkHold(event: KeyEvent): Boolean? {
    val down = okHoldDown
    val fired = okHoldFavoriteFired
    val owned = okHoldOwned
    clearOkHold()
    if (down != null) {
        return dispatchAppKeyDown(down, down.getKeyCode())
    }
    if (fired || owned) {
        // Долгое уже отработало как Favorite, либо обычное действие сняла другая
        // клавиша: второго действия экран не получает.
        return true
    }
    return null
}

/**
 * Короткое OK, прерванное другой клавишей: выполняем его обычное действие до
 * того, как разберём новую клавишу.
 */
internal fun MainActivity.completeOkHold() {
    val down = okHoldDown ?: return
    clearOkHold()
    dispatchAppKeyDown(down, down.getKeyCode())
}

/**
 * Долгое OK сработало: обычное действие экрана больше не откладывается, нажатие
 * уходит как клавиша Favorite. Её отдача гасится ([okHoldFavoriteFired]).
 */
internal fun MainActivity.fireOkFavorite(down: KeyEvent) {
    clearOkHold()
    okHoldOwned = true
    okHoldFavoriteFired = true
    Log.i(MainActivity.TAG, "долгое OK → проводим как нажатие клавиши Favorite")
    dispatchFavoriteKey(down)
}

/**
 * Долгое OK как нажатие Favorite: из зажатого OK собирается событие с кодом
 * BOOKMARK и уходит в тот же маршрутизатор, что и настоящая клавиша избранного.
 * Каждый экран получает ровно то, что получает по ★, — включая «ничего» там,
 * где ★ сейчас ничего не делает.
 */
internal fun MainActivity.dispatchFavoriteKey(down: KeyEvent) {
    val favorite = KeyEvent(
        down.getDownTime(), SystemClock.uptimeMillis(),
        KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BOOKMARK, 0, 0,
        down.getFlags(), down.getDeviceId(), down.getScanCode()
    )
    dispatchAppKeyDown(favorite, favorite.getKeyCode())
}
