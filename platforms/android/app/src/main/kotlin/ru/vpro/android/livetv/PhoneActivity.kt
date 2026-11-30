// Автор: SnowCat.
package ru.vpro.android.livetv

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.hardware.Camera
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/**
 * Мобильная версия LiveTV: заглушка тюнера и полноценный обзор эфира.
 *
 * На телефоне нет TIF-тюнера, поэтому вместо изображения канала показывается
 * экономичная шейдерная заставка. Остальной интерфейс повторяет телевизионный,
 * а напоминания о начале избранной передачи доставляются двумя способами,
 * каких на телевизоре нет: системным уведомлением по будильнику и шторкой
 * настроек ([PhoneSettingsPanel]).
 *
 * Автор: SnowCat.
 */
internal class PhoneActivity : Activity(),
    PhoneData.Listener,
    PhoneChannelsAdapter.Host,
    PhoneStageCard.Host,
    PhoneGuideAdapter.Host,
    PhoneFavouritesAdapter.Host,
    EpgGridView.Host,
    AboutPanel.Host,
    ReminderBus.Listener,
    PhoneSettingsPanel.Host,
    TvLink.Listener,
    SurfaceHolder.Callback {

    companion object {
        private const val TAG = "PhoneLiveTv"
        private const val UI_PREFS = "livetv-phone-ui"
        private const val KEY_SELECTED_CHANNEL = "selected_channel"
        private const val STATE_TAB = "tab"
        private const val STATE_CHANNEL = "channel"
        private const val STATE_GUIDE_FILTER = "guide_filter"
        private const val STATE_FAVOURITES_TAB = "favourites_tab"
        private const val STATE_ABOUT = "about"
        private const val TAB_STAGE = 0
        private const val TAB_CHANNELS = 1
        private const val TAB_GUIDE = 2
        private const val TAB_FAVOURITES = 3
        private const val TAB_PAIRING = 4
        private const val GUIDE_ALL = 0
        private const val GUIDE_CURRENT = 1
        private const val FAVOURITES_CHANNELS = 0
        private const val FAVOURITES_PROGRAMS = 1
        private const val TICK_MS = 30000L
        private const val SNACK_MS = 2600L
        private const val REQ_SCAN_LINK = 41
        private const val REQ_SCAN_PAIRING = 42
        private const val REQ_POST_NOTIFICATIONS = 43
        private const val REQ_CAMERA_PAIRING = 44
        private const val GAME_SHORTCUT_ID = "livetv-game-phone"
        private const val PAIRING_CAMERA_WEIGHT = 3f
        private val TAB_ICONS = arrayOf("▶", "☰", "▦", "★", "⇄")
    }

    private lateinit var data: PhoneData
    private lateinit var uiPrefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private var landscape = false
    private lateinit var rootView: FrameLayout
    private lateinit var contentHost: FrameLayout
    private lateinit var shell: LinearLayout
    private lateinit var navBar: LinearLayout
    private val navItems = ArrayList<PhoneNavItem>()
    private lateinit var stageScreen: FrameLayout
    private lateinit var channelsScreen: LinearLayout
    private lateinit var guideScreen: LinearLayout
    private lateinit var favouritesScreen: LinearLayout
    private lateinit var pairingScreen: LinearLayout
    private lateinit var pairingStatus: TextView
    private lateinit var pairingAddress: TextView
    private lateinit var pairingUpdated: TextView
    private lateinit var pairingChannel: TextView
    private lateinit var pairingNow: TextView
    private lateinit var pairingNext: TextView
    private lateinit var pairingSignal: TextView
    private lateinit var pairingTracks: TextView
    private lateinit var pairingWindow: TextView
    private lateinit var pairingChannels: TextView
    private lateinit var pairingVersion: TextView
    private lateinit var pairingStats: LinearLayout
    /**
     * Состояние связи в шапке вкладки — вход в накладку сведений о соединении.
     * Держим ссылку, чтобы запирать вход, пока телевизор не сопряжён.
     */
    private lateinit var pairingStatusBox: View
    private lateinit var pairingStatusDot: View
    private lateinit var pairingHint: TextView
    /**
     * Карточка сопряжения поверх пульта: появляется при любой потерянной связи
     * сохранённой пары и несёт два пути вернуть её — камерой и руками. Подпись
     * карточки называется причину ([LinkStatus.pairingStale] — отвергнутый.secret,
     * иначе — потеря связи), потому что лечатся они разным: в первом случае ждут
     * нового кода, во втором — чтобы телевизор просто ожил.
     */
    private lateinit var pairingHelpRow: LinearLayout
    private lateinit var pairingHelpText: TextView
    private var pairingEntered = false
    private var shownPairError = ""
    // Камера QR-сканера встроена во вкладку «Сопряжение»: SurfaceView,
    // буфер декодирования и флаг «камера открыта».
    private var pairingCamera: Camera? = null
    private var pairingCameraSurface: SurfaceView? = null
    private var pairingCameraSurfaceReady = false
    @Volatile private var pairingDecoding = false
    @Volatile private var pairingCameraStopped = true
    private var pairingDecodeWorker: ExecutorService? = null
    private var pairingPreviewWidth = 0
    private var pairingPreviewHeight = 0
    private var pairingLastDecodeAt = 0L
    // Пульт в вкладке «Сопряжение»: вид пульта и поля индикатора.
    private var pairingRemote: RemoteControlView? = null

    /**
     * Буфер цифр пульта: набранное применяется само по паузе, как на настоящем
     * пульте телевизора (`PhoneDial`).
     */
    private val pairingDial = PhoneDial()

    /** Отсчёт паузы после последней цифры; снимается TUNE/CLR и новой цифрой. */
    private val commitPairingDial = Runnable { commitPairingDial() }
    private var pairingContentFrame: FrameLayout? = null
    private var pairingNotPairedView: LinearLayout? = null
    /**
     * Сопряжённое состояние вкладки: пульт на всю область и полоса
     * «сопряжение устарело» поверх него.
     */
    private var pairingPairedView: FrameLayout? = null
    private var pairingCameraFrame: FrameLayout? = null
    private var pairingInfoOverlay: FrameLayout? = null
    /**
     * Телефон остался сопряжённым, но сам открыл сканер, чтобы взять новый QR-код
     * (сопряжение отвергнуто). Пока флаг стоит, вкладка показывает камеру и
     * кнопку возврата к пульту.
     */
    private var pairingRescan = false
    /** Шторка ручного ввода адреса и кода — свой экран приложения, не системный диалог. */
    private var pairingCodeOverlay: FrameLayout? = null
    private lateinit var pairingRescanBack: TextView
    /** Накладка «Громкость ТВ»: открывается клавишей AUDIO на пульте. */
    private var volumePanel: PhoneVolumePanel? = null
    private lateinit var stage: PhoneStageCard
    private lateinit var stageSource: TextView
    /**
     * Состояние связи в карточке эфира: точка и подпись «на связи» / «нет
     * связи» / «не сопряжено» — та же плашка, что в шапке вкладки «Связка».
     */
    private lateinit var stageLinkPill: View
    private lateinit var stageLinkDot: View
    private lateinit var stageLinkText: TextView
    private lateinit var stageNote: TextView
    private lateinit var stageNoteDot: View
    private lateinit var stageList: ListView
    private lateinit var stageAdapter: PhoneChannelsAdapter
    private lateinit var stageEmpty: TextView
    private lateinit var stageCount: TextView
    /**
     * Позиция текущего канала в списке эфира: по ней список следует за
     * переключением и не спорит с прокруткой пальцем.
     */
    private var stageSelectedPosition = -1
    private lateinit var channelsAdapter: PhoneChannelsAdapter
    private lateinit var channelsList: ListView
    private lateinit var channelsEmpty: TextView
    /**
     * Строка связи в шапке «Каналов»: точка и подпись. Такие же строки стоят
     * в шапках «Программы» и «Избранного», и собирает их один метод
     * [applyListLine] — поэтому текст и цвет на трёх экранах совпадают.
     */
    private lateinit var channelsSource: TextView
    /** Пояснение демонстрационного режима на экране «Каналы» (только несопряжённый телефон). */
    private lateinit var channelsNote: TextView
    private lateinit var channelsSourceDot: View
    private lateinit var channelsRefresh: TextView
    private lateinit var guideAdapter: PhoneGuideAdapter
    private lateinit var guideList: ListView
    private var guideTimeline: EpgGridView? = null
    private var guideTimelineOpened = false
    private var guideTimelineNeedsOpen = false
    private var guideTimelineSignature = ""
    private lateinit var guideClock: TextView
    /** Та же строка связи, что в шапке «Каналов» и «Избранного». */
    private lateinit var guideSource: TextView
    private lateinit var guideSourceDot: View
    /** То же пояснение демонстрационного режима на экране «Программа». */
    private lateinit var guideNote: TextView
    private lateinit var guideEmpty: TextView
    private var guideTimelineHint: TextView? = null
    private lateinit var guideTabAll: PhoneFilterTab
    private lateinit var guideTabCurrent: PhoneFilterTab
    private var guideFilter = GUIDE_CURRENT
    private lateinit var favouritesTabChannels: PhoneFilterTab
    private lateinit var favouritesTabPrograms: PhoneFilterTab
    /** Та же строка связи в шапке «Избранного»: раньше её здесь не было вовсе. */
    private lateinit var favouritesSource: TextView
    private lateinit var favouritesSourceDot: View
    private lateinit var favouritesChannelsList: ListView
    private lateinit var favouritesChannelsEmpty: TextView
    private lateinit var favouritesProgramsList: ListView
    private lateinit var favouritesProgramsEmpty: TextView
    private lateinit var favouritesAdd: TextView
    private var favouritesChannelFrame: FrameLayout? = null
    private var favouritesProgramFrame: FrameLayout? = null
    private lateinit var favouritesChannelAdapter: PhoneChannelsAdapter
    private lateinit var favouritesAdapter: PhoneFavouritesAdapter
    /** Вкладка избранного: каналы или телепередачи; по умолчанию первая — каналы. */
    private var favouritesTab = FAVOURITES_CHANNELS
    /**
     * Снятые на открытом экране избранного каналы и передачи: строки остаются
     * в списках до обновления экрана — того же поведения держит телевизор.
     * Повторное нажатие на пустую ☆ в той же строке возвращает избранное,
     * отменяя снятие. Списки очищаются при новом входе на вкладку.
     */
    private val pendingRemovedChannels = ArrayList<String>()
    private val pendingRemovedPrograms = ArrayList<String>()
    private var infoOverlay: FrameLayout? = null
    private var infoVisible = false
    /** Открытая шторка «О канале»: у неё своя звезда, поэтому панель следует за телевизором. */
    private var infoSheet: PhoneChannelInfoSheet? = null
    private var infoChannelName = ""
    /** Шторка настроек: напоминания и озвучивание голосом. */
    private var settingsOverlay: FrameLayout? = null
    private var settingsPanel: PhoneSettingsPanel? = null
    private var settingsVisible = false
    /** Настройки телефона: тот же носитель и те же ключи, что у телевизора. */
    private var settings: SettingsStore? = null
    /** Сколько показов намечено будильниками: ставит [PhoneReminders]. */
    private var armedReminders = 0
    /**
     * Прежний ответ системы про точные будильники. Право не наблюдается
     * событием, поэтому смену видно только сравнением снимков — и по ней
     * будильники переставляются, даже когда план напоминаний не изменился.
     */
    private var exactAlarmsAllowed: Boolean? = null
    /** Слушатель системного выбора голосового движка: живёт, пока экран жив. */
    private var systemWatcher: PhoneSystemWatcher? = null
    private var snackView: TextView? = null
    private var snackVisible = false
    private val hideSnackRunnable = Runnable { hideSnack() }
    private var currentTab = TAB_STAGE
    private var selectedChannelId = -1L
    private var selectedChannelName = ""
    private var sawRefreshing = false
    private var aboutPanel: AboutPanel? = null
    private var aboutVisible = false
    /** Полёт игры: вывод передачи заглушён, поэтому переключение каналов запрещено.  */
    private var gameModeActive = false
    private var pendingGame = false

    private val tick = object : Runnable {
        override fun run() {
            updateStage()
            updateGuideClock()
            when (currentTab) {
                TAB_CHANNELS -> { channelsAdapter.notifyDataSetChanged(); refreshChannelsHeader() }
                TAB_GUIDE -> refreshGuide(false)
                TAB_FAVOURITES -> refreshFavourites()
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    // MARK: - Жизненный цикл

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        data = PhoneData.get(this)
        uiPrefs = getSharedPreferences(UI_PREFS, MODE_PRIVATE)
        settings = SettingsStore.get(this)
        if (savedInstanceState != null) {
            currentTab = savedInstanceState.getInt(STATE_TAB, TAB_STAGE)
            selectedChannelName = savedInstanceState.getString(STATE_CHANNEL, "") ?: ""
            guideFilter = savedInstanceState.getInt(STATE_GUIDE_FILTER, GUIDE_CURRENT)
            favouritesTab = savedInstanceState.getInt(STATE_FAVOURITES_TAB, FAVOURITES_CHANNELS)
            aboutVisible = savedInstanceState.getBoolean(STATE_ABOUT, false)
        } else {
            selectedChannelName = uiPrefs.getString(KEY_SELECTED_CHANNEL, "") ?: ""
        }
        pendingGame = MainActivity.OPEN_GAME == openRequest(intent)
        resolveSelectedChannel()
        rootView = FrameLayout(this)
        rootView.setBackgroundResource(R.drawable.app_background)
        setContentView(rootView)
        buildShell()
        buildScreens()
        pairingEntered = true
        showTab(currentTab, false)
        data.addListener(this)
        TvLink.get(this).addListener(this)
        data.refresh(false)
        updateAll()
        // Будильники на ближайшие показы избранных передач: телефон спит,
        // а начало передачи человек видит только в шторке уведомлений.
        armedReminders = PhoneReminders.sync(this, data, settings)
        // Экран держит голосовой движок на время своей жизни: счётчик экранов
        // решает, когда отпускать сервис, а сам движок создаётся лениво — только
        // при включённой озвучке. Экземпляр `TextToSpeech` в процессе один.
        VoiceAnnouncer.retain()
        if (aboutVisible) openAbout()
        applyOpenRequest()
        Log.i(TAG, "MOBILE: старт, каналов " + data.channels().size +
            ", реальные данные: " + data.isRealData() +
            ", ориентация: " + if (landscape) "ландшафт" else "портрет")
    }

    override fun onResume() {
        super.onResume()
        // Живой экран — единственное место, где у телефона есть голос: из
        // приёмника будильника синтез речи не поднимается, поэтому озвучку
        // берёт на себя этот слушатель, а уведомление — приёмник.
        ReminderBus.setListener(this)
        if (aboutVisible) openAbout()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TICK_MS)
        updateAll()
        TvLink.get(this).resume()
        data.refresh(false)
        if (settings?.voiceAnnounceEnabled() == true) VoiceAnnouncer.get(this).warmUp()
        // Возврат из системных настроек: право уведомлений, точные будильники и
        // выбор голосового движка человек мог изменить, пока приложение спало.
        startSystemWatcher()
        refreshSystemLimits()
        // Камера QR-сканера во вкладке «Сопряжение»: запускаем, если вкладка
        // активна и телефон ещё не сопряжён.
        if (currentTab == TAB_PAIRING && !linkStatus().paired) startPairingCamera()
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        // Набранный номер доезжает до телевизора, даже если человек успел
        // уйти с экрана: пауза в наборе и есть подтверждение. Одна команда —
        // не фоновый опрос связи.
        commitPairingDial()
        handler.removeCallbacks(commitPairingDial)
        ReminderBus.clearListener()
        systemWatcher?.stop()
        VoiceAnnouncer.peek()?.stop()
        TvLink.get(this).pause()
        val panel = aboutPanel
        if (panel != null && panel.isOpen()) panel.close()
        hidePairingInfoOverlay()
        // Шторка ввода живёт на той же вкладке: уходить в фон с открытым полем
        // кода нельзя — код тем временем протухает.
        hideManualPairing()
        stopPairingCamera()
        hideKeyboard()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (MainActivity.OPEN_GAME == openRequest(intent)) { pendingGame = true; applyOpenRequest() }
    }

    /** Система зовёт на память: закрыть GL-контекст сцены, если экран не виден. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL) {
            aboutPanel?.releaseForMemory()
        }
    }

    override fun onDestroy() {
        // Снимает и отсчёт набора номера: умирающему экрану нечего отправлять.
        handler.removeCallbacksAndMessages(null)
        data.removeListener(this)
        TvLink.get(this).removeListener(this)
        stopPairingCamera()
        pairingDecodeWorker?.shutdownNow()
        aboutPanel?.close()
        systemWatcher?.stop()
        systemWatcher = null
        // Голосовой движок — внешний сервис: без живых экранов приложение не
        // держит Binder-связь и не висит в памяти.
        VoiceAnnouncer.release()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTab)
        outState.putString(STATE_CHANNEL, selectedChannelName)
        outState.putInt(STATE_GUIDE_FILTER, guideFilter)
        outState.putInt(STATE_FAVOURITES_TAB, favouritesTab)
        outState.putBoolean(STATE_ABOUT, aboutVisible)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        if (resultCode != RESULT_OK || resultData == null) return
        // Сканер запускают два места: вкладка «Сопряжение» (REQ_SCAN_PAIRING)
        // и кнопка пульта (REQ_SCAN_LINK). Раньше проверка ниже требовала
        // только REQ_SCAN_LINK, поэтому результат сопряжения отбрасывался:
        // сканер закрывался, а экран оставался с двумя кнопками.
        if (requestCode != REQ_SCAN_LINK && requestCode != REQ_SCAN_PAIRING) return
        val address = resultData.getStringExtra("address")
        if (address.isNullOrEmpty()) return
        val token = resultData.getStringExtra("token")
        var code = resultData.getStringExtra("code")
        if (code.isNullOrEmpty()) code = token
        if (requestCode == REQ_SCAN_PAIRING) {
            Log.i(TAG, "LINK: QR считан, адрес $address")
            TvLink.get(this).pairFromAddress(address, code ?: "")
            refreshPairingScreen()
            showSnack(getString(R.string.phone_pairing_connecting))
            return
        }
        val intent = Intent(this, TvLinkActivity::class.java)
        intent.putExtra("address", address)
        intent.putExtra("token", token)
        startActivity(intent)
    }

    /**
     * Ответ на системный диалог о уведомлениях. Настройка включается только
     * по согласию: отказ не оставляет её включённой на словах и молчащей на
     * деле.
     */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String?>,
        grants: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grants)
        if (requestCode == REQ_CAMERA_PAIRING) {
            // Разрешение на камеру для встроенного QR-сканера: при согласии
            // запускаем предпросмотр, при отказе — остаёмся на ручном вводе.
            if (grants.isNotEmpty() && grants[0] == PackageManager.PERMISSION_GRANTED) {
                startPairingCamera()
            }
            return
        }
        if (requestCode != REQ_POST_NOTIFICATIONS) return
        if (grants.isEmpty() || grants[0] != PackageManager.PERMISSION_GRANTED) {
            showMessage(getString(R.string.phone_reminders_denied))
            settingsPanel?.refresh()
            return
        }
        settings?.setRemindersEnabled(true)
        syncReminders()
        showMessage(getString(R.string.phone_reminders_on, armedReminders))
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // Громкость — верхняя накладка, если открыта: BACK закрывает её, а не
        // вкладку под ней (правило «один диалог, BACK закрывает верхний»).
        val volume = volumePanel
        if (volume != null && volume.isShown()) { volume.hide(); return }
        if (pairingInfoOverlay != null) { hidePairingInfoOverlay(); return }
        // Шторка ввода адреса и кода — верхний оверлей, пока открыта.
        if (pairingCodeOverlay != null) { hideManualPairing(); return }
        // Сканирование поверх сохранённого сопряжения: BACK возвращает к пульту,
        // не разрывая пару.
        if (currentTab == TAB_PAIRING && pairingRescan) { stopPairingRescan(); return }
        if (aboutVisible) {
            val panel = aboutPanel
            if (panel == null || !panel.handleKey(KeyEvent.KEYCODE_BACK, 0)) closeAbout()
            return
        }
        if (settingsVisible) { hideSettings(); return }
        if (infoVisible) { hideInfo(); return }
        if (currentTab != TAB_STAGE) { showTab(TAB_STAGE, true); return }
        super.onBackPressed()
    }

    private fun openRequest(intent: Intent?): String? {
        if (intent == null) return null
        if (MainActivity.ACTION_GAME == intent.action) return MainActivity.OPEN_GAME
        return if (MainActivity.OPEN_GAME == intent.getStringExtra(MainActivity.EXTRA_OPEN))
            MainActivity.OPEN_GAME else null
    }

    private fun applyOpenRequest() {
        if (!pendingGame) return
        pendingGame = false
        openAbout()
        aboutPanel?.startGameFromShortcut()
    }

    // MARK: - Разметка

    private fun buildShell() {
        shell = LinearLayout(this)
        shell.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        shell.setBackgroundColor(UiTheme.transparent)
        contentHost = FrameLayout(this)
        if (landscape) {
            navBar = LinearLayout(this)
            navBar.orientation = LinearLayout.VERTICAL
            navBar.setBackgroundColor(UiTheme.Surface.bar)
            buildPhoneNavItems()
            val rail = LinearLayout(this)
            rail.orientation = LinearLayout.HORIZONTAL
            rail.addView(navBar, PhoneUi.linear(PhoneUi.dp(this, 92f), ViewGroup.LayoutParams.MATCH_PARENT))
            val railLine = View(this)
            railLine.setBackgroundColor(PhoneUi.HAIRLINE)
            rail.addView(railLine, PhoneUi.linear(Math.max(1, PhoneUi.dp(this, 0.5f)), ViewGroup.LayoutParams.MATCH_PARENT))
            shell.addView(rail, PhoneUi.linear(PhoneUi.dp(this, 93f), ViewGroup.LayoutParams.MATCH_PARENT))
            shell.addView(contentHost, PhoneUi.linear(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        } else {
            shell.addView(contentHost, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            val navShell = LinearLayout(this)
            navShell.orientation = LinearLayout.VERTICAL
            navShell.addView(PhoneUi.hairline(this), PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, PhoneUi.dp(this, 0.5f))))
            navBar = LinearLayout(this)
            navBar.orientation = LinearLayout.HORIZONTAL
            navBar.setBackgroundColor(UiTheme.Surface.bar)
            buildPhoneNavItems()
            navShell.addView(navBar, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 64f)))
            shell.addView(navShell, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        rootView.addView(shell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun buildPhoneNavItems() {
        navItems.clear()
        val labels = intArrayOf(R.string.phone_nav_stage, R.string.phone_nav_channels, R.string.phone_nav_guide, R.string.phone_nav_favourites, R.string.phone_nav_pairing)
        for (i in labels.indices) {
            val tab = i
            val item = PhoneNavItem()
            item.tab = tab
            item.root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isClickable = true; isFocusable = true; contentDescription = getString(labels[i]) }
            item.icon = PhoneUi.text(this, TAB_ICONS[i], 17f, PhoneUi.DIM, false).apply { gravity = Gravity.CENTER }
            item.label = PhoneUi.text(this, getString(labels[i]), 10f, PhoneUi.DIM, false).apply { gravity = Gravity.CENTER; setSingleLine(true) }
            val iconParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            if (landscape) iconParams.topMargin = PhoneUi.dp(this, 14f)
            item.root!!.addView(item.icon, iconParams)
            val labelParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            labelParams.topMargin = PhoneUi.dp(this, 4f)
            item.root!!.addView(item.label, labelParams)
            item.root!!.setOnClickListener { if (tab == TAB_PAIRING) pairingEntered = false; showTab(tab, true) }
            navItems.add(item)
            navBar.addView(item.root, if (landscape) PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 70f)) else PhoneUi.linear(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            if (landscape && i < labels.size - 1) {
                val line = View(this); line.setBackgroundColor(PhoneUi.HAIRLINE)
                val lineParams = PhoneUi.linear(PhoneUi.dp(this, 42f), Math.max(1, PhoneUi.dp(this, 0.5f))); lineParams.leftMargin = PhoneUi.dp(this, 25f)
                navBar.addView(line, lineParams)
            }
        }
    }

    private fun buildScreens() {
        val top = PhoneUi.dp(this, if (landscape) 14f else 10f)
        stageScreen = buildStageScreen(top); channelsScreen = buildChannelsScreen(top)
        guideScreen = buildGuideScreen(top); favouritesScreen = buildFavouritesScreen(top)
        pairingScreen = buildPairingScreen(top)
        addScreen(stageScreen); addScreen(channelsScreen); addScreen(guideScreen)
        addScreen(favouritesScreen); addScreen(pairingScreen)
    }

    private fun addScreen(screen: View) {
        screen.visibility = View.GONE
        contentHost.addView(screen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun contentSidePadding(): Int {
        if (!landscape) return PhoneUi.dp(this, 16f)
        val widthDp = Math.round(PhoneUi.screenWidth(this) / PhoneUi.density(this))
        return PhoneUi.dp(this, Math.max(24, (widthDp - 93 - 760) / 2).toFloat())
    }

    // MARK: - Экран эфира

    /**
     * Главный экран телефона: карточка канала в том же составе, что рисует
     * экран канала телевизора, и список телеканалов рядом — переключение
     * делается на одном экране, без перехода на вкладку «Каналы».
     *
     * Портрет: карточка и подпись списка становятся заголовком самого списка,
     * поэтому весь контент над нижними кнопками листается одним скроллом,
     * прокрутка следует за текущим каналом, а строка диагностики остаётся
     * внизу — там же, где у телевизора строка состояния эфира.
     *
     * Ландшафт и планшет: левая половина — карточка, управление и диагностика;
     * карточка при этом листается сама (если две строки названия передачи в
     * половину не входят, остаётся одна), а управление и диагностика под ней
     * неподвижны. Правая половина — список телеканалов, его листание своё.
     */
    private fun buildStageScreen(top: Int): FrameLayout {
        stage = PhoneStageCard(this, landscape, this)
        val screen = FrameLayout(this)
        val content = LinearLayout(this); content.orientation = LinearLayout.VERTICAL
        val side = PhoneUi.dp(this, if (landscape) 24f else 14f)
        content.setPadding(side, top, side, PhoneUi.dp(this, 8f))
        screen.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        content.addView(buildStageHeader(), PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val card = buildStageCardFrame()
        val controls = buildStageControls()
        val note = buildStageNoteRow()
        if (landscape) {
            val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL
            val left = LinearLayout(this); left.orientation = LinearLayout.VERTICAL
            // Карточка занимает всю левую половину, но содержимое не режется:
            // высота считается от текста, и если две строки названия передачи
            // в остаток не помещаются, половина листается — вместо обрезанной
            // строки «Далее». Полоса прокрутки не показывается: это не список.
            val cardScroll = ScrollView(this)
            cardScroll.isFillViewport = true
            cardScroll.isVerticalScrollBarEnabled = false
            cardScroll.addView(card)
            // Высота половины экрана известна только после раскладки: по ней и
            // решаем, сколько строк названия передачи поместится.
            cardScroll.addOnLayoutChangeListener { _, _, _, _, h, _, _, _, _ ->
                stage.fitToAvailableHeight(h)
            }
            left.addView(cardScroll, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            left.addView(controls, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            left.addView(note, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(left, PhoneUi.linear(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            // Разделителя между половинами нет: волосяная линия проходила ровно
            // за кнопкой «Следующий» и читалась её бордюром, а половины и так
            // разделены отступом списка.
            row.addView(buildStageListPane(), PhoneUi.linear(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            content.addView(row, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        } else {
            val block = LinearLayout(this); block.orientation = LinearLayout.VERTICAL
            block.addView(card, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            block.addView(buildStageListLabel(), PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            content.addView(buildStageList(block), PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            content.addView(controls, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            content.addView(note, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        refreshStageList()
        return screen
    }

    /**
     * Шапка экрана эфира: имя приложения, источник, `i` и `⚙`.
     *
     * Стрелки-перемычки (`⇄`) в шапке нет: она стояла перед чипом источника
     * второй такой же стрелкой, как вкладка «Связка» внизу, и читалась
     * случайным дублем. Состояние связи несут цвет и подпись чипа источника,
     * а вход в «Связку» держат сам чип и нижняя вкладка.
     */
    private fun buildStageHeader(): LinearLayout {
        val header = LinearLayout(this); header.orientation = LinearLayout.HORIZONTAL; header.gravity = Gravity.CENTER_VERTICAL
        header.addView(buildWordmark(), PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        header.addView(View(this), PhoneUi.linear(0, 0, 1f))
        // Состояние связи — одна на весь экран и только здесь, в шапке: та же
        // плашка, что в шапке «Связки» (точка и слово). В карточке канала её
        // больше нет — там она повторяла ту же мысль вторым знаком.
        val pillParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        // Отступ от чипа источника: две нажимаемые плашки вплотную читались
        // одной кнопкой, а палец на их границе попадал в случайную из двух.
        pillParams.rightMargin = PhoneUi.dp(this, 2f)
        header.addView(buildLinkStatusPill(), pillParams)
        // Чип источника кликабелен: карточка эфира теперь ведёт в программу
        // передач, а в «Сопряжение» нужен отдельный вход рядом. Это подпись
        // источника данных, а не состояния связи: «ТВ» / «iptv-org» / «демо»
        // остаются на месте и при потере связи — о ней говорит плашка слева.
        stageSource = PhoneUi.chip(this, "", PhoneUi.MUTED, UiTheme.Surface.ghost, 8.5f)
        stageSource.contentDescription = getString(R.string.phone_link_desc)
        stageSource.setOnClickListener { showTab(TAB_PAIRING, true) }
        val sourceParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); sourceParams.rightMargin = PhoneUi.dp(this, 6f)
        header.addView(stageSource, sourceParams)
        val infoButton = PhoneUi.text(this, "i", 15f, PhoneUi.ACCENT, true)
        infoButton.gravity = Gravity.CENTER; infoButton.background = PhoneUi.ripple(this, PhoneUi.rounded(this, UiTheme.State.focus, 20f))
        infoButton.contentDescription = getString(R.string.phone_info); infoButton.setOnClickListener { showInfo() }
        header.addView(infoButton, PhoneUi.linear(PhoneUi.dp(this, 38f), PhoneUi.dp(this, 38f)))
        // ⚙ — настройки напоминаний и озвучки: те два пункта, что на
        // телевизоре лежат в панели настроек, а здесь живут в шторке.
        val settingsButton = PhoneUi.text(this, "\u2699", 15f, PhoneUi.ACCENT, false)
        settingsButton.gravity = Gravity.CENTER
        settingsButton.background = PhoneUi.ripple(this, PhoneUi.rounded(this, UiTheme.State.focus, 20f))
        settingsButton.contentDescription = getString(R.string.settings_title)
        settingsButton.setOnClickListener { showSettings() }
        val settingsParams = PhoneUi.linear(PhoneUi.dp(this, 38f), PhoneUi.dp(this, 38f))
        settingsParams.leftMargin = PhoneUi.dp(this, 4f)
        header.addView(settingsButton, settingsParams)
        return header
    }

    /**
     * Карточка эфира: только содержимое из [PhoneStageCard].
     *
     * Своего фона у карточки нет — ни подложки, ни затемнения, ни заставки:
     * плашка другого цвета со скруглёнными углами читалась как отдельная панель
     * поверх экрана и спорила с карточками списка. Подписи канала лежат прямо
     * на фоне экрана, как на телевизоре лежат поверх картинки. Кольца эфира
     * остались, но это фон самого экрана (`R.drawable.phone_air_rings`), а не
     * карточки — см. [buildStageScreen].
     *
     * Касание карточки вне кнопок открывает программу передач — тот же смысл,
     * что короткое OK на главном экране телевизора.
     */
    private fun buildStageCardFrame(): FrameLayout {
        val card = FrameLayout(this)
        // Кольца эфира — векторный фон (`drawable/phone_air_rings`) только этой
        // карточки: под подписями канала и передачи, в правом верхнем углу, срез
        // по её краям. Рисунок больше не лежит под всем экраном: там он читался
        // фоном интерфейса и спорил с шапкой и списком, а своё место у него
        // одно — карточка сведений о канале.
        val air = ImageView(this)
        air.setImageResource(R.drawable.phone_air_rings)
        // Половина от прежней яркости: кольца остаются фоном и не спорят с
        // подписями — 0,28 в ландшафте и 0,38 в портрете.
        air.alpha = if (landscape) 0.28f else 0.38f
        val airWidth = (resources.displayMetrics.widthPixels *
            if (landscape) 0.42f else 0.86f).toInt()
        val airParams = FrameLayout.LayoutParams(airWidth, airWidth,
            Gravity.TOP or Gravity.END)
        airParams.topMargin = PhoneUi.dp(this, -34f)
        airParams.rightMargin = PhoneUi.dp(this, -46f)
        card.addView(air, airParams)
        card.addView(stage.view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Индикатора связи в карточке нет: он стоял здесь вторым таким же
        // знаком, как плашка в шапке, и человек читал об одном состоянии дважды.
        card.isClickable = true; card.isFocusable = true
        card.setOnClickListener { showTab(TAB_GUIDE, true) }
        return card
    }

    /** Подпись «Каналы» со счётчиком: отделает карточку от списка. */
    private fun buildStageListLabel(): LinearLayout {
        val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL; row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(PhoneUi.dp(this, 2f), PhoneUi.dp(this, 8f), PhoneUi.dp(this, 2f), PhoneUi.dp(this, 2f))
        row.addView(PhoneUi.label(this, getString(R.string.list_title), PhoneUi.ACCENT), PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        stageCount = PhoneUi.text(this, "", 11f, PhoneUi.DIM, false)
        val countParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); countParams.leftMargin = PhoneUi.dp(this, 8f)
        row.addView(stageCount, countParams)
        return row
    }

    /** Правая половина ландшафта: подпись и список; листается только список. */
    private fun buildStageListPane(): LinearLayout {
        val pane = LinearLayout(this); pane.orientation = LinearLayout.VERTICAL
        val gap = PhoneUi.dp(this, 12f)
        pane.setPadding(gap, 0, 0, 0)
        pane.addView(buildStageListLabel(), PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pane.addView(buildStageList(null), PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return pane
    }

    /**
     * Список телеканалов на экране эфира: вёрстка строки та же, что на вкладке
     * «Каналы», минус звезда избранного — отметка на главной живёт в карточке,
     * а список здесь нужен для быстрого перехода. Пустую колонку под знак не
     * оставляем, иначе строка выглядит обрезанной. Полоса текущего канала и
     * подпись передачи общие с вкладкой. `header` — карточка эфира: в портрете
     * она уходит в заголовок списка и листается вместе с ним.
     */
    private fun buildStageList(header: LinearLayout?): View {
        val list = createList()
        if (header != null) list.addHeaderView(header, null, false)
        stageList = list
        stageAdapter = PhoneChannelsAdapter(this, data, this, favouriteStars = false)
        list.adapter = stageAdapter
        stageEmpty = PhoneUi.text(this, getString(R.string.list_empty), 13f, PhoneUi.DIM, false)
        stageEmpty.gravity = Gravity.CENTER
        stageEmpty.setPadding(0, PhoneUi.dp(this, 30f), 0, PhoneUi.dp(this, 30f))
        list.emptyView = stageEmpty
        val frame = FrameLayout(this)
        frame.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(stageEmpty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return frame
    }

    /**
     * Нижняя строка: то же место, что у строки состояния эфира на телевизоре.
     *
     * Разделителя над ней нет: строка стоит прямо под кнопками переключения
     * канала, и волосяная линия читалась их подчёркиванием с рамкой. Отделяет
     * её от кнопок только отступ.
     */
    private fun buildStageNoteRow(): LinearLayout {
        val block = LinearLayout(this); block.orientation = LinearLayout.VERTICAL
        val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL
        row.gravity = if (landscape) Gravity.START else Gravity.CENTER
        row.setPadding(0, PhoneUi.dp(this, 6f), 0, 0)
        stageNoteDot = PhoneUi.circle(this, 5f, PhoneUi.ACCENT)
        row.addView(stageNoteDot, PhoneUi.linear(PhoneUi.dp(this, 5f), PhoneUi.dp(this, 5f)))
        stageNote = PhoneUi.text(this, "", 10.5f, PhoneUi.DIM, false)
        stageNote.setSingleLine(true); stageNote.ellipsize = TextUtils.TruncateAt.END
        val noteParams = PhoneUi.linear(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        noteParams.leftMargin = PhoneUi.dp(this, 7f)
        row.addView(stageNote, noteParams)
        block.addView(row, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return block
    }

    private fun buildWordmark(): View {
        val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL; row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(PhoneUi.dp(this, 4f), PhoneUi.dp(this, 4f), PhoneUi.dp(this, 6f), PhoneUi.dp(this, 4f))
        row.background = PhoneUi.ripple(this, PhoneUi.rounded(this, UiTheme.Surface.ghostSoft, 14f))
        row.contentDescription = getString(R.string.phone_about); row.isClickable = true; row.isFocusable = true
        row.addView(PhoneUi.circle(this, 7f, PhoneUi.LIVE), PhoneUi.linear(PhoneUi.dp(this, 7f), PhoneUi.dp(this, 7f)))
        // Плашки «МОБИЛЬНАЯ ВЕРСИЯ» в шапке нет: в телефонной сборке она не
        // сообщает ничего нового (версию и так видно по устройству), а место
        // занимала и удлиняла строку. Остаётся только имя приложения.
        val word = PhoneUi.text(this, "LiveTV", if (landscape) 19f else 18f, PhoneUi.INK, true); word.letterSpacing = 0.02f
        val wordParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); wordParams.leftMargin = PhoneUi.dp(this, 7f)
        row.addView(word, wordParams)
        row.setOnClickListener { openAbout() }; return row
    }

    private fun buildAirChip(): View {
        val chip = LinearLayout(this); chip.orientation = LinearLayout.HORIZONTAL; chip.gravity = Gravity.CENTER_VERTICAL
        chip.background = PhoneUi.rounded(this, UiTheme.State.liveSoft, 20f)
        chip.setPadding(PhoneUi.dp(this, 9f), PhoneUi.dp(this, 5f), PhoneUi.dp(this, 10f), PhoneUi.dp(this, 5f))
        chip.addView(PhoneUi.circle(this, 7f, PhoneUi.LIVE), PhoneUi.linear(PhoneUi.dp(this, 7f), PhoneUi.dp(this, 7f)))
        val text = PhoneUi.text(this, getString(R.string.phone_air), 9f, PhoneUi.INK, true); text.letterSpacing = 0.10f
        val params = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); params.leftMargin = PhoneUi.dp(this, 6f)
        chip.addView(text, params); return chip
    }

    /**
     * Состояние связи в шапке эфира — та же плашка, что в шапке «Связки».
     *
     * Единственная индикация связи на главной. Раньше на экране их было две:
     * плашка в карточке канала и слова «Нет связи с телевизором» в чипе
     * источника — об одном состоянии человек читал дважды. Теперь плашка
     * живёт только в шапке (точка 8 dp, слово 11,5 sp bold, прозрачная рябь
     * касания), а чип рядом отвечает только за источник данных.
     *
     * Нажатие ведёт туда же, куда на «Связке»: у сопряжённого телефона
     * открываются сведения о соединении, у несопряжённого — вкладка «Связка»
     * с QR-кодом (сведений ещё нет, а сканер живёт именно там).
     */
    private fun buildLinkStatusPill(): View {
        val pill = LinearLayout(this); pill.orientation = LinearLayout.HORIZONTAL
        pill.gravity = Gravity.CENTER_VERTICAL
        pill.setPadding(PhoneUi.dp(this, 9f), PhoneUi.dp(this, 6f), PhoneUi.dp(this, 7f), PhoneUi.dp(this, 6f))
        pill.background = PhoneUi.ripple(this, PhoneUi.rounded(this, UiTheme.transparent, 16f))
        pill.contentDescription = getString(R.string.phone_link_info)
        pill.isClickable = true; pill.isFocusable = true
        pill.setOnClickListener { if (linkStatus().paired) openLinkInfo() else showTab(TAB_PAIRING, true) }
        stageLinkPill = pill
        stageLinkDot = PhoneUi.circle(this, 8f, PhoneUi.DIM)
        pill.addView(stageLinkDot, PhoneUi.linear(PhoneUi.dp(this, 8f), PhoneUi.dp(this, 8f)))
        stageLinkText = PhoneUi.text(this, "", 11.5f, PhoneUi.MUTED, true)
        val textParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        textParams.leftMargin = PhoneUi.dp(this, 7f)
        pill.addView(stageLinkText, textParams)
        return pill
    }

    /**
     * Кнопки переключения канала. Подложки и обводки у них нет: под ними уже
     * стоит карточка эфира, и плашка с рамкой читались как ещё одна панель на
     * панели. Остаётся только рябь касания — она и показывает нажатие.
     */
    private fun buildStageControls(): View {
        val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL
        val prev = PhoneUi.text(this, "‹ " + getString(R.string.phone_prev), 12f, PhoneUi.ACCENT, true)
        prev.gravity = Gravity.CENTER; prev.background = PhoneUi.ripple(this, PhoneUi.rounded(this, UiTheme.transparent, 20f))
        prev.contentDescription = getString(R.string.phone_prev); prev.setOnClickListener { switchChannel(-1) }
        val prevParams = PhoneUi.linear(0, PhoneUi.dp(this, 42f), 1f); prevParams.rightMargin = PhoneUi.dp(this, 4f)
        row.addView(prev, prevParams)
        val next = PhoneUi.text(this, getString(R.string.phone_next) + " ›", 12f, PhoneUi.ACCENT, true)
        next.gravity = Gravity.CENTER; next.background = PhoneUi.ripple(this, PhoneUi.rounded(this, UiTheme.transparent, 20f))
        next.contentDescription = getString(R.string.phone_next); next.setOnClickListener { switchChannel(1) }
        val nextParams = PhoneUi.linear(0, PhoneUi.dp(this, 42f), 1f); nextParams.leftMargin = PhoneUi.dp(this, 4f)
        row.addView(next, nextParams); return row
    }

    // MARK: - Экран каналов

    private fun buildChannelsScreen(top: Int): LinearLayout {
        val screen = LinearLayout(this); screen.orientation = LinearLayout.VERTICAL; val side = contentSidePadding()
        screen.setPadding(side, top, side, 0)
        val header = LinearLayout(this); header.orientation = LinearLayout.HORIZONTAL; header.gravity = Gravity.CENTER_VERTICAL
        val title = PhoneUi.text(this, getString(R.string.list_title), 26f, PhoneUi.INK, true)
        header.addView(title, PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        header.addView(View(this), PhoneUi.linear(0, 0, 1f))
        channelsRefresh = PhoneUi.text(this, getString(R.string.phone_refresh), 12f, PhoneUi.ACCENT, true)
        channelsRefresh.setPadding(PhoneUi.dp(this, 10f), PhoneUi.dp(this, 8f), PhoneUi.dp(this, 4f), PhoneUi.dp(this, 8f))
        // Кнопка обновления ведёт себя по тому же снимку связи: данные с
        // телевизора обновляет сам телевизор, свой источник — сеть.
        channelsRefresh.setOnClickListener { if (actionsLocked()) { tellActionsLocked(); return@setOnClickListener }; if (linkStatus().fromTv) { TvLink.get(this@PhoneActivity).refreshNow(); showSnack(getString(R.string.phone_pairing_refreshing)) } else { data.refresh(true); showSnack(getString(R.string.phone_source_loading)) } }
        header.addView(channelsRefresh, PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        screen.addView(header, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val sourceLine = buildListLine()
        channelsSourceDot = sourceLine.dot; channelsSource = sourceLine.text
        screen.addView(sourceLine.row, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Сообщение о потере связи стоит над списком: списки сохранены и видны,
        // но действия ждут восстановления — человек должен видеть причину.
        channelsNote = PhoneUi.text(this, "", 11.5f, PhoneUi.FAVOURITE, false)
        channelsNote.setLineSpacing(PhoneUi.dp(this, 2f).toFloat(), 1f)
        channelsNote.visibility = View.GONE
        val noteParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        noteParams.topMargin = PhoneUi.dp(this, 6f)
        screen.addView(channelsNote, noteParams)
        // Поиска и вкладки избранного здесь нет: избранное живёт отдельным
        // экраном с двумя вкладками, а список каналов показывает все каналы.
        channelsAdapter = PhoneChannelsAdapter(this, data, this); channelsList = createList(); channelsList.adapter = channelsAdapter
        channelsEmpty = PhoneUi.text(this, "", 13f, PhoneUi.DIM, false); channelsEmpty.gravity = Gravity.CENTER
        channelsEmpty.setPadding(0, PhoneUi.dp(this, 40f), 0, PhoneUi.dp(this, 40f)); channelsList.emptyView = channelsEmpty
        val listFrame = FrameLayout(this)
        listFrame.addView(channelsList, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        listFrame.addView(channelsEmpty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val listParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f); listParams.topMargin = PhoneUi.dp(this, 6f)
        screen.addView(listFrame, listParams)
        refreshChannelList()
        return screen
    }

    // MARK: - Строка связи в шапках списков

    /**
     * Одна строка связи для «Каналов», «Программы» и «Избранного»: точка и
     * подпись. Собирается одним методом, чтобы три экрана не разошлись ни
     * текстом, ни цветом, — а обновляется [applyListLine].
     */
    private class ListLine(
        @JvmField val row: LinearLayout,
        @JvmField val dot: View,
        @JvmField val text: TextView
    )

    private fun buildListLine(): ListLine {
        val row = LinearLayout(this); row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val dot = PhoneUi.circle(this, 6f, PhoneUi.ACCENT)
        row.addView(dot, PhoneUi.linear(PhoneUi.dp(this, 6f), PhoneUi.dp(this, 6f)))
        val text = PhoneUi.text(this, "", 11f, PhoneUi.DIM, false)
        val params = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.leftMargin = PhoneUi.dp(this, 7f)
        row.addView(text, params)
        return ListLine(row, dot, text)
    }

    /**
     * Текст и цвет строки берутся из общего снимка связи: при потере связи на
     * всех трёх экранах горит одна и та же фраза словаря
     * («Нет связи с телевизором») одним и тем же цветом.
     */
    private fun applyListLine(dot: View?, text: TextView?, status: LinkStatus) {
        if (text == null) return
        val color = PhoneLinkUi.listLineColor(status)
        text.text = PhoneLinkUi.listLineText(this, status)
        text.setTextColor(color)
        dot?.background = PhoneUi.circle(this, 6f, color).background
    }

    private fun refreshChannelList() {
        if (!::channelsAdapter.isInitialized) return
        val all = data.channels()
        channelsAdapter.setItems(all); refreshChannelsHeader()
        channelsEmpty.setText(R.string.list_empty)
    }

    private fun refreshChannelsHeader() {
        if (!::channelsSource.isInitialized) return
        // Подпись источника приходит из общего снимка связи, а не считается
        // здесь заново: иначе «Каналы» и «Эфир» спорили о том, есть ли связь.
        applyLinkStatus()
        channelsRefresh.text = if (data.isRefreshing()) "…" else getString(R.string.phone_refresh)
        channelsRefresh.isEnabled = !data.isRefreshing(); channelsRefresh.alpha = if (data.isRefreshing()) 0.55f else 1f
    }

    // MARK: - Экран программы передач

    private fun buildGuideScreen(top: Int): LinearLayout {
        val screen = LinearLayout(this); screen.orientation = LinearLayout.VERTICAL; val side = contentSidePadding(); screen.setPadding(side, top, side, 0)
        val header = LinearLayout(this); header.orientation = LinearLayout.HORIZONTAL; header.gravity = Gravity.CENTER_VERTICAL
        val title = PhoneUi.text(this, getString(R.string.phone_guide_title), 26f, PhoneUi.INK, true)
        header.addView(title, PhoneUi.linear(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        guideClock = PhoneUi.text(this, "", 13f, PhoneUi.MUTED, true)
        header.addView(guideClock, PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        screen.addView(header, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val guideLine = buildListLine()
        guideSourceDot = guideLine.dot; guideSource = guideLine.text
        val sourceParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); sourceParams.topMargin = PhoneUi.dp(this, 2f)
        screen.addView(guideLine.row, sourceParams)
        guideNote = PhoneUi.text(this, "", 11.5f, PhoneUi.FAVOURITE, false)
        guideNote.setLineSpacing(PhoneUi.dp(this, 2f).toFloat(), 1f)
        guideNote.visibility = View.GONE
        val guideNoteParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        guideNoteParams.topMargin = PhoneUi.dp(this, 4f)
        screen.addView(guideNote, guideNoteParams)
        val tabs = LinearLayout(this); tabs.orientation = LinearLayout.HORIZONTAL
        guideTabAll = addPhoneFilterTab(tabs, R.string.phone_filter_all) { setGuideFilter(GUIDE_ALL) }
        guideTabCurrent = addPhoneFilterTab(tabs, R.string.phone_filter_current) { setGuideFilter(GUIDE_CURRENT) }
        val tabsParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); tabsParams.topMargin = PhoneUi.dp(this, 8f)
        screen.addView(tabs, tabsParams)
        if (landscape) tabs.visibility = View.GONE
        val listFrame = FrameLayout(this)
        if (landscape) { guideTimeline = EpgGridView(this, this); listFrame.addView(guideTimeline, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        else {
            guideAdapter = PhoneGuideAdapter(this, this); guideList = createList(); guideList.adapter = guideAdapter
            guideEmpty = PhoneUi.text(this, "", 13f, PhoneUi.DIM, false); guideEmpty.gravity = Gravity.CENTER
            guideEmpty.setPadding(0, PhoneUi.dp(this, 40f), 0, PhoneUi.dp(this, 40f)); guideList.emptyView = guideEmpty
            listFrame.addView(guideList, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            listFrame.addView(guideEmpty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val listParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f); listParams.topMargin = PhoneUi.dp(this, 6f)
        screen.addView(listFrame, listParams)
        if (landscape) { guideTimelineHint = PhoneUi.text(this, getString(R.string.phone_guide_timeline_hint), 11f, PhoneUi.DIM, false); guideTimelineHint!!.setPadding(0, PhoneUi.dp(this, 8f), 0, PhoneUi.dp(this, 12f)); screen.addView(guideTimelineHint, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        setGuideFilter(guideFilter); return screen
    }

    private fun setGuideFilter(value: Int) {
        guideFilter = value; if (!::guideTabAll.isInitialized) return
        setPhoneFilterTab(guideTabAll, guideFilter == GUIDE_ALL); setPhoneFilterTab(guideTabCurrent, guideFilter == GUIDE_CURRENT); refreshGuide(true)
    }

    private fun refreshGuide(scrollToNow: Boolean) {
        updateGuideSource(); updateGuideClock()
        val timeline = guideTimeline
        if (timeline != null) {
            val signature = timelineSignature()
            if (!guideTimelineOpened || guideTimelineNeedsOpen || signature != guideTimelineSignature) { timeline.open(); guideTimelineOpened = true; guideTimelineNeedsOpen = false; guideTimelineSignature = signature }
            else timeline.refresh()
            return
        }
        if (!::guideAdapter.isInitialized) return
        val now = System.currentTimeMillis(); val current = currentChannel(); val rows = ArrayList<PhoneGuideAdapter.Row>(); var scrollIndex = -1
        if (guideFilter == GUIDE_CURRENT) {
            if (current != null) { val programs = data.programsBetween(current.id, now - 3600000L, now + 28800000L); for (program in programs) { rows.add(PhoneGuideAdapter.Row(current, program, null, false)); if (program.startMs <= now && program.endMs > now) scrollIndex = rows.size - 1 } }
            guideEmpty.setText(R.string.schedule_unavailable)
        } else {
            for (channel in data.channels()) { val program = data.programNow(channel.id, now) ?: continue; val next = data.programNext(channel.id, now); rows.add(PhoneGuideAdapter.Row(channel, program, next, true)); if (channel.id == selectedChannelId) scrollIndex = rows.size - 1 }
            guideEmpty.setText(R.string.schedule_no_channels)
        }
        guideAdapter.setRows(rows)
        if (scrollToNow) { val target = Math.max(0, scrollIndex); guideList.post { guideList.setSelection(Math.max(0, target - 1)) } }
    }

    private fun updateGuideSource() {
        if (!::guideSource.isInitialized) return
        // Программа тоже берёт подпись источника из общего снимка связи: с
        // телевизора она приходит живьём или из кэша, и это видно словами.
        applyListLine(guideSourceDot, guideSource, linkStatus())
    }

    private fun timelineSignature(): String { val list = data.channels(); return if (list.isEmpty()) "0" else "${list.size}:${list[0].id}:${list[list.size - 1].id}" }
    private fun updateGuideClock() { if (::guideClock.isInitialized) guideClock.text = TvApi.time(System.currentTimeMillis()) }

    // MARK: - Экран избранного

    private fun buildFavouritesScreen(top: Int): LinearLayout {
        val screen = LinearLayout(this); screen.orientation = LinearLayout.VERTICAL; val side = contentSidePadding(); screen.setPadding(side, top, side, 0)
        val header = LinearLayout(this); header.orientation = LinearLayout.HORIZONTAL; header.gravity = Gravity.CENTER_VERTICAL
        val title = PhoneUi.text(this, getString(R.string.phone_favourites_title), 26f, PhoneUi.INK, true)
        header.addView(title, PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        screen.addView(header, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Строка связи — та же, что в шапках «Каналов» и «Программы»: раньше
        // её здесь не было, и при потере связи «Избранное» молчало о причине,
        // по которой действия заблокированы.
        val favouritesLine = buildListLine()
        favouritesSourceDot = favouritesLine.dot; favouritesSource = favouritesLine.text
        val favouritesLineParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        favouritesLineParams.topMargin = PhoneUi.dp(this, 2f)
        screen.addView(favouritesLine.row, favouritesLineParams)
        // Избранное делится на две вкладки: каналы и телепередачи. Раньше
        // каналы шли лентой чипов над передачами, и один экран показывал два
        // разных списка сразу.
        val tabs = LinearLayout(this); tabs.orientation = LinearLayout.HORIZONTAL
        favouritesTabChannels = addPhoneFilterTab(tabs, R.string.phone_favourites_tab_channels) { setFavouritesTab(FAVOURITES_CHANNELS) }
        favouritesTabPrograms = addPhoneFilterTab(tabs, R.string.phone_favourites_tab_programs) { setFavouritesTab(FAVOURITES_PROGRAMS) }
        val tabsParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); tabsParams.topMargin = PhoneUi.dp(this, 8f)
        screen.addView(tabs, tabsParams)
        val listFrame = FrameLayout(this); val listParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f); listParams.topMargin = PhoneUi.dp(this, 6f)
        screen.addView(listFrame, listParams)
        val channelsFrame = FrameLayout(this)
        favouritesChannelAdapter = PhoneChannelsAdapter(this, data, this); favouritesChannelsList = createList(); favouritesChannelsList.adapter = favouritesChannelAdapter
        favouritesChannelsEmpty = PhoneUi.text(this, "", 13f, PhoneUi.DIM, false); favouritesChannelsEmpty.gravity = Gravity.CENTER
        favouritesChannelsEmpty.setPadding(0, PhoneUi.dp(this, 30f), 0, PhoneUi.dp(this, 30f)); favouritesChannelsList.emptyView = favouritesChannelsEmpty
        channelsFrame.addView(favouritesChannelsList, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        channelsFrame.addView(favouritesChannelsEmpty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        listFrame.addView(channelsFrame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val programsFrame = FrameLayout(this)
        favouritesAdapter = PhoneFavouritesAdapter(this, this); favouritesProgramsList = createList(); favouritesProgramsList.adapter = favouritesAdapter
        favouritesProgramsEmpty = PhoneUi.text(this, "", 13f, PhoneUi.DIM, false); favouritesProgramsEmpty.gravity = Gravity.CENTER
        favouritesProgramsEmpty.setPadding(0, PhoneUi.dp(this, 30f), 0, PhoneUi.dp(this, 30f)); favouritesProgramsList.emptyView = favouritesProgramsEmpty
        programsFrame.addView(favouritesProgramsList, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        programsFrame.addView(favouritesProgramsEmpty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        listFrame.addView(programsFrame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        favouritesChannelFrame = channelsFrame; favouritesProgramFrame = programsFrame
        favouritesAdd = PhoneUi.text(this, getString(R.string.phone_favourites_add), 12f, PhoneUi.ACCENT, true); favouritesAdd.gravity = Gravity.CENTER
        favouritesAdd.background = PhoneUi.ripple(this, PhoneUi.stroke(this, UiTheme.Surface.ghostSoft, UiTheme.State.selectedSoft, 1f, 20f))
        favouritesAdd.contentDescription = getString(R.string.phone_favourites_add)
        favouritesAdd.setOnClickListener { showTab(TAB_GUIDE, true); setGuideFilter(GUIDE_ALL) }
        val addParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 42f)); addParams.topMargin = PhoneUi.dp(this, 8f); addParams.bottomMargin = PhoneUi.dp(this, 8f)
        screen.addView(favouritesAdd, addParams)
        setFavouritesTab(favouritesTab); return screen
    }

    /** Переключение вкладок избранного: счётчик, кнопка добавления и списки следуют за вкладкой. */
    private fun setFavouritesTab(value: Int) {
        favouritesTab = value; if (!::favouritesTabChannels.isInitialized) return
        val channels = favouritesTab == FAVOURITES_CHANNELS
        setPhoneFilterTab(favouritesTabChannels, channels); setPhoneFilterTab(favouritesTabPrograms, !channels)
        favouritesChannelFrame?.visibility = if (channels) View.VISIBLE else View.GONE
        favouritesProgramFrame?.visibility = if (channels) View.GONE else View.VISIBLE
        // «Добавить передачу» относится только к телепередачам: на вкладке
        // каналов действие не имеет смысла и не должно занимать место.
        if (::favouritesAdd.isInitialized) favouritesAdd.visibility = if (channels) View.GONE else View.VISIBLE
        refreshFavourites()
    }

    private fun refreshFavourites() {
        if (!::favouritesAdapter.isInitialized) return
        val now = System.currentTimeMillis()
        val channels = data.favouriteChannelList()
        val titles = data.favouriteProgramTitles()
        // Видимые списки = избранное плюс снятое на этом же просмотре вкладки:
        // строки остаются до обновления экрана, как на телевизоре, и повторное
        // нажатие на ☆ отменяет снятие. Счётчик честно считает только избранное.
        val visibleChannels = ArrayList(channels)
        for (name in pendingRemovedChannels) {
            if (data.isFavouriteChannel(name)) continue
            val channel = data.channelByName(name) ?: continue
            if (visibleChannels.none { it.name == name }) visibleChannels.add(channel)
        }
        favouritesChannelAdapter.setItems(visibleChannels)
        favouritesChannelsEmpty.setText(R.string.list_favourites_empty)
        val visibleTitles = ArrayList<String>(titles)
        for (title in pendingRemovedPrograms) {
            if (!data.isFavouriteProgram(title) && !visibleTitles.contains(title)) visibleTitles.add(title)
        }
        val items = ArrayList<PhoneFavouritesAdapter.Item>(); for (title in visibleTitles) items.add(PhoneFavouritesAdapter.Item(title, data.nearestOccurrence(title, now), data.isFavouriteProgram(title)))
        favouritesAdapter.setItems(items)
        favouritesProgramsEmpty.setText(R.string.phone_favourites_empty)
    }

    /**
     * Снятие ★ канала на открытом экране избранного оставляет строку в списке;
     * возврат в избранное убирает строку из временного удержания.
     */
    private fun noteChannelFavouriteRemoved(name: String, added: Boolean) {
        if (added) { pendingRemovedChannels.remove(name); return }
        if (currentTab == TAB_FAVOURITES && favouritesTab == FAVOURITES_CHANNELS
            && !pendingRemovedChannels.contains(name)) pendingRemovedChannels.add(name)
    }

    /** То же для телепередач: снятая строка ждёт отмены, пока экран не обновится. */
    private fun noteProgramFavouriteRemoved(title: String, added: Boolean) {
        if (added) { pendingRemovedPrograms.remove(title); return }
        if (currentTab == TAB_FAVOURITES && favouritesTab == FAVOURITES_PROGRAMS
            && !pendingRemovedPrograms.contains(title)) pendingRemovedPrograms.add(title)
    }

    /** Экран обновлён: временные строки больше не нужны, список строится по избранному. */
    private fun clearPendingFavourites() {
        pendingRemovedChannels.clear(); pendingRemovedPrograms.clear()
    }

    // MARK: - Сопряжение с телевизором

    private fun buildPairingScreen(top: Int): LinearLayout {
        val screen = LinearLayout(this); screen.orientation = LinearLayout.VERTICAL
        val side = contentSidePadding(); screen.setPadding(side, top, side, PhoneUi.dp(this, 8f))
        // Общий заголовок: название, точка состояния и подпись.
        val header = LinearLayout(this); header.orientation = LinearLayout.HORIZONTAL; header.gravity = Gravity.CENTER_VERTICAL
        header.addView(PhoneUi.text(this, getString(R.string.phone_pairing_title), 26f, PhoneUi.INK, true), PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        header.addView(View(this), PhoneUi.linear(0, 0, 1f))
        // Состояние связи в правом верхнем углу — это вход в сведения о
        // соединении: точка и подпись «на связи» собраны в одну нажимаемую
        // плашку. Отдельной полосы сведений над пультом больше нет (её
        // заменяет индикатор самого пульта), а «Отсоединиться» переехала
        // внутрь накладки — так единственный путь к разрыву связи лежит там,
        // где человек ищет сведения о ней.
        val statusBox = LinearLayout(this); statusBox.orientation = LinearLayout.HORIZONTAL
        statusBox.gravity = Gravity.CENTER_VERTICAL
        statusBox.setPadding(PhoneUi.dp(this, 9f), PhoneUi.dp(this, 6f), PhoneUi.dp(this, 7f), PhoneUi.dp(this, 6f))
        statusBox.background = PhoneUi.ripple(this, PhoneUi.rounded(this, UiTheme.transparent, 16f))
        statusBox.contentDescription = getString(R.string.phone_link_info)
        statusBox.isClickable = true; statusBox.isFocusable = true
        statusBox.setOnClickListener { openLinkInfo() }
        pairingStatusBox = statusBox
        pairingStatusDot = PhoneUi.circle(this, 8f, PhoneUi.DIM); statusBox.addView(pairingStatusDot, PhoneUi.linear(PhoneUi.dp(this, 8f), PhoneUi.dp(this, 8f)))
        pairingStatus = PhoneUi.text(this, "", 11.5f, PhoneUi.MUTED, true)
        val statusParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); statusParams.leftMargin = PhoneUi.dp(this, 7f)
        statusBox.addView(pairingStatus, statusParams)
        val statusBoxParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        header.addView(statusBox, statusBoxParams)
        screen.addView(header, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val subtitle = PhoneUi.text(this, getString(R.string.phone_pairing_sub), 12f, PhoneUi.DIM, false)
        val subtitleParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); subtitleParams.topMargin = PhoneUi.dp(this, 3f)
        screen.addView(subtitle, subtitleParams)
        // Контейнер, в котором живут два непересекающихся состояния:
        // «не сопряжено» (камера + ручной ввод) и «сопряжено» (пульт).
        pairingContentFrame = FrameLayout(this)
        val contentParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f); contentParams.topMargin = PhoneUi.dp(this, 10f)
        screen.addView(pairingContentFrame!!, contentParams)
        pairingNotPairedView = buildPairingNotPairedContent()
        pairingPairedView = buildPairingPairedContent()
        pairingContentFrame!!.addView(pairingNotPairedView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        pairingContentFrame!!.addView(pairingPairedView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Блок статистики — для накладки сведений о сопряжении.
        pairingStats = LinearLayout(this); pairingStats.orientation = LinearLayout.VERTICAL
        pairingStats.addView(PhoneUi.label(this, getString(R.string.phone_pairing_stats), PhoneUi.ACCENT), PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pairingAddress = addPairingRow(pairingStats, R.string.phone_pairing_address); pairingUpdated = addPairingRow(pairingStats, R.string.phone_pairing_updated)
        pairingChannel = addPairingRow(pairingStats, R.string.phone_pairing_channel); pairingNow = addPairingRow(pairingStats, R.string.phone_pairing_now)
        pairingNext = addPairingRow(pairingStats, R.string.phone_pairing_next); pairingSignal = addPairingRow(pairingStats, R.string.phone_pairing_signal)
        pairingTracks = addPairingRow(pairingStats, R.string.phone_pairing_tracks); pairingWindow = addPairingRow(pairingStats, R.string.phone_pairing_window)
        pairingChannels = addPairingRow(pairingStats, R.string.phone_pairing_channels); pairingVersion = addPairingRow(pairingStats, R.string.phone_pairing_version)
        refreshPairingScreen(); return screen
    }

    /**
     * Содержимое вкладки «Сопряжение», когда телефон не сопряжён с телевизором:
     * подсказка, встроенный предпросмотр камеры (QR-сканер) и кнопка ручного
     * ввода. Камера занимает бо́льшую часть места, интерфейс вкладки (шапка,
     * нижняя полоса навигации) остаётся на месте — в отличие от прежнего
     * отдельного экрана QrScannerActivity.
     */
    private fun buildPairingNotPairedContent(): LinearLayout {
        val layout = LinearLayout(this); layout.orientation = LinearLayout.VERTICAL
        pairingHint = PhoneUi.text(this, getString(R.string.phone_pairing_none_body), 13f, PhoneUi.MUTED, false)
        pairingHint.setLineSpacing(PhoneUi.dp(this, 3f).toFloat(), 1f)
        pairingHint.setPadding(0, PhoneUi.dp(this, 4f), 0, PhoneUi.dp(this, 8f))
        layout.addView(pairingHint, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Встроенная камера QR-сканера: SurfaceView занимает бо́льшую часть
        // пространства, снизу — кнопка ручного ввода.
        val cameraFrame = FrameLayout(this)
        cameraFrame.background = PhoneUi.rounded(this, PhoneUi.PANEL_SOFT, 12f)
        cameraFrame.clipToPadding = false; cameraFrame.clipChildren = true
        pairingCameraFrame = cameraFrame
        if (QrScannerActivity.hasUsableCamera(this)) {
            pairingCameraSurface = SurfaceView(this)
            pairingCameraSurface!!.holder.addCallback(this)
            cameraFrame.addView(pairingCameraSurface, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val camHint = PhoneUi.text(this, getString(R.string.link_scan_hint), 12f, PhoneUi.MUTED, false)
            camHint.gravity = Gravity.CENTER
            camHint.background = PhoneUi.rounded(this, UiTheme.Surface.cardDeep, 10f)
            camHint.setPadding(PhoneUi.dp(this, 12f), PhoneUi.dp(this, 6f), PhoneUi.dp(this, 12f), PhoneUi.dp(this, 6f))
            val hintParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            cameraFrame.addView(camHint, hintParams)
        } else {
            val noCamera = PhoneUi.text(this, getString(R.string.link_camera_unavailable), 13f, PhoneUi.MUTED, false)
            noCamera.gravity = Gravity.CENTER
            cameraFrame.addView(noCamera, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        layout.addView(cameraFrame, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, PAIRING_CAMERA_WEIGHT))
        val manualBtn = pairingButton(getString(R.string.phone_pairing_manual), PhoneUi.ACCENT, UiTheme.State.pressed)
        manualBtn.setOnClickListener { showManualPairing() }
        val btnParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 44f))
        btnParams.topMargin = PhoneUi.dp(this, 8f)
        layout.addView(manualBtn, btnParams)
        // Выход из сканирования поверх сохранённого сопряжения: тот же путь, что
        // и BACK, но видимый — человек не должен догадываться о клавише.
        pairingRescanBack = pairingButton(
            getString(R.string.phone_pairing_back_to_remote), PhoneUi.DIM, UiTheme.State.focus
        )
        pairingRescanBack.visibility = View.GONE
        pairingRescanBack.setOnClickListener { stopPairingRescan() }
        val backParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 44f))
        backParams.topMargin = PhoneUi.dp(this, 8f)
        layout.addView(pairingRescanBack, backParams)
        return layout
    }

    /**
     * Содержимое вкладки «Сопряжение», когда телефон сопряжён с телевизором:
     * пульт [RemoteControlView] на всё отведённое место, а карточка сопряжения
     * лежит НАД ним — при потерянной связи или отвергнутом секрете.
     *
     * Прежний вариант ставил полосу строкой над пультом, и пульт терял в высоте
     * ровно столько, сколько занимало сообщение: орган управления сжимался из-за
     * чужого состояния. Пульт заперт и затемнён (`setLocked`), поэтому перекрыть
     * его частью карточки можно — клавиши видны вокруг, а размер не меняется.
     */
    private fun buildPairingPairedContent(): FrameLayout {
        val layout = FrameLayout(this)
        // Пульт занимает всё отведённое место. Индикатор канала и передачи
        // рисуется внутри RemoteControlView — отдельная полоса сведений
        // дублировала бы его, поэтому от полосы отказались.
        pairingRemote = RemoteControlView(this)
        pairingRemote!!.setListener(object : RemoteControlView.Listener {
            override fun onRemoteAction(action: String) { onPairingRemoteAction(action) }
        })
        layout.addView(
            pairingRemote,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        // Карточка поверх пульта: связи нет, пульт заперт, и человек должен
        // видеть оба пути вернуть её, а не гадать, куда нажимать. Прятать
        // причину под общее «нет связи» нельзя — при отвергнутом секрете
        // ожидание ничего не вернёт, нужен новый код.
        pairingHelpRow = LinearLayout(this); pairingHelpRow.orientation = LinearLayout.VERTICAL
        pairingHelpRow.visibility = View.GONE
        pairingHelpRow.background = PhoneUi.rounded(this, UiTheme.Surface.info, 16f)
        val helpPad = PhoneUi.dp(this, 16f)
        pairingHelpRow.setPadding(helpPad, helpPad, helpPad, helpPad)
        pairingHelpText = PhoneUi.text(this, "", 12.5f, PhoneUi.FAVOURITE, true)
        pairingHelpText.setLineSpacing(PhoneUi.dp(this, 2f).toFloat(), 1f)
        pairingHelpRow.addView(
            pairingHelpText,
            PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        // Два пути взять новый код — камерой и руками: у человека под рукой то
        // телевизор, то пульт от него.
        val scan = pairingButton(getString(R.string.phone_pairing_scan), PhoneUi.ACCENT, UiTheme.State.pressed)
        scan.setOnClickListener { startPairingRescan() }
        val scanParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 44f))
        scanParams.topMargin = PhoneUi.dp(this, 12f)
        pairingHelpRow.addView(scan, scanParams)
        val again = pairingButton(getString(R.string.phone_pairing_manual), PhoneUi.ACCENT, UiTheme.State.pressed)
        again.setOnClickListener { showManualPairing() }
        val againParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 44f))
        againParams.topMargin = PhoneUi.dp(this, 8f)
        pairingHelpRow.addView(again, againParams)
        val helpParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        )
        val sideMargin = PhoneUi.dp(this, 20f)
        helpParams.leftMargin = sideMargin; helpParams.rightMargin = sideMargin
        layout.addView(pairingHelpRow, helpParams)
        return layout
    }

    /**
     * Скан QR-кода поверх сохранённого сопряжения: телефон не отключается, а
     * просто показывает камеру и даёт новый код. Выход — BACK или «Назад к
     * пульту».
     */
    private fun startPairingRescan() {
        pairingRescan = true
        refreshPairingScreen()
        if (QrScannerActivity.hasUsableCamera(this)) startPairingCamera()
    }

    private fun stopPairingRescan() {
        if (!pairingRescan) return
        pairingRescan = false
        stopPairingCamera()
        refreshPairingScreen()
    }

    /**
     * Вход в сведения о соединении: нажатие на состояние связи в шапке вкладки.
     * Пока телевизор не сопряжён, накладке нечего показать — отвечаем той же
     * подписью словаря, что стоит в шапке.
     */
    private fun openLinkInfo() {
        if (!linkStatus().paired) { showSnack(getString(R.string.link_state_not_paired)); return }
        showPairingInfoOverlay()
    }

    /**
     * Разрыв сопряжения. Запирать и разбирать экран берут на себя общий снимок
     * связи и [refreshPairingScreen]: они же обновят все индикаторы, поэтому
     * накладку закрываем первой — иначе она осталась бы с данными уже
     * отсоединённого телевизора.
     */
    private fun disconnectTv() {
        hidePairingInfoOverlay()
        pairingRescan = false
        TvLink.get(this).disconnect()
        pairingEntered = true
        refreshPairingScreen()
        updateAll()
        showSnack(getString(R.string.phone_pairing_disconnected))
    }

    private fun pairingButton(text: String, textColor: Int, background: Int): TextView { val b = PhoneUi.text(this, text, 13f, textColor, true); b.gravity = Gravity.CENTER; b.background = PhoneUi.ripple(this, PhoneUi.rounded(this, background, 14f)); return b }
    private fun addPairingRow(parent: LinearLayout, labelRes: Int): TextView {
        val row = LinearLayout(this); row.orientation = LinearLayout.VERTICAL
        val rowParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); rowParams.topMargin = PhoneUi.dp(this, 9f); parent.addView(row, rowParams)
        row.addView(PhoneUi.label(this, getString(labelRes), PhoneUi.DIM), PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val value = PhoneUi.text(this, "—", 13f, PhoneUi.INK, false); value.maxLines = 3; value.setLineSpacing(PhoneUi.dp(this, 2f).toFloat(), 1f)
        val valueParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT); valueParams.topMargin = PhoneUi.dp(this, 2f); row.addView(value, valueParams); return value
    }

    /**
     * Ручной ввод адреса и кода — шторка приложения, а не системный `AlertDialog`.
     *
     * Прежний диалог рисовался текмами рамки: свои кегли, свои цвета, своя
     * подсветка полей и чужая тема — на экране он читался вставкой из другой
     * программы. Здесь те же каркас, радиусы, подписи и способ закрытия, что у
     * панели сведений и шторки настроек: один `openSheet`, затемнение, карточка
     * снизу, BACK и касание по краям закрывают верхний оверлей.
     */
    private fun showManualPairing() {
        if (pairingCodeOverlay != null) return
        val box = LinearLayout(this); box.orientation = LinearLayout.VERTICAL
        val pad = PhoneUi.dp(this, 18f)
        box.setPadding(pad, 0, pad, pad)
        box.addView(
            PhoneUi.text(this, getString(R.string.phone_pairing_manual_title), 16f, PhoneUi.ACCENT, true),
            PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        val address = pairingField(box, R.string.phone_pairing_address,
            R.string.phone_pairing_manual_address, InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI)
        val known = TvLink.get(this).address()
        if (!TextUtils.isEmpty(known)) address.setText(known)
        val code = pairingField(box, R.string.phone_pairing_manual_code,
            R.string.phone_pairing_manual_code, InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        // Подсказка о сроке кода — тем же шрифтом и тем же словом, что и на
        // экране телевизора: формулировки двух сторон не расходятся.
        val hint = PhoneUi.text(this, getString(R.string.link_qr_code_hint), 10.5f, PhoneUi.DIM, false)
        val hintText = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        hintText.topMargin = PhoneUi.dp(this, 6f)
        box.addView(hint, hintText)
        val connect = pairingButton(getString(R.string.phone_pairing_connect), PhoneUi.ACCENT, UiTheme.State.currentSoft)
        connect.setOnClickListener {
            val host = address.text.toString().trim()
            val pair = code.text.toString().trim()
            if (TextUtils.isEmpty(host) || TextUtils.isEmpty(pair)) return@setOnClickListener
            hideManualPairing()
            TvLink.get(this).pairFromAddress(host, pair)
            showSnack(getString(R.string.phone_pairing_connecting))
            refreshPairingScreen()
        }
        val connectParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 48f))
        connectParams.topMargin = PhoneUi.dp(this, 14f)
        box.addView(connect, connectParams)
        val cancel = pairingButton(getString(R.string.phone_pairing_cancel), PhoneUi.DIM, UiTheme.State.focus)
        cancel.setOnClickListener { hideManualPairing() }
        val cancelParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 44f))
        cancelParams.topMargin = PhoneUi.dp(this, 8f)
        box.addView(cancel, cancelParams)
        pairingCodeOverlay = openSheet(box) { hideManualPairing() }
        // Кода человек ждёт больше, чем адреса: он на телевизоре и меняется, а
        // адрес чаще уже подставлен.
        code.requestFocus()
        showKeyboard(code)
    }

    /** Поле ввода в стиле приложения: подпись сверху, значение на подложке-плитке. */
    private fun pairingField(
        parent: LinearLayout,
        labelRes: Int,
        hintRes: Int,
        inputType: Int
    ): EditText {
        val row = LinearLayout(this); row.orientation = LinearLayout.VERTICAL
        val rowParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        rowParams.topMargin = PhoneUi.dp(this, 12f)
        parent.addView(row, rowParams)
        row.addView(
            PhoneUi.label(this, getString(labelRes), PhoneUi.DIM),
            PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        val field = EditText(this)
        field.setHint(hintRes)
        field.setSingleLine(true)
        field.inputType = inputType
        field.maxEms = 64
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        field.setTextColor(PhoneUi.INK)
        field.setHintTextColor(PhoneUi.MUTED)
        field.background = PhoneUi.rounded(this, PhoneUi.PANEL_SOFT, 12f)
        val inner = PhoneUi.dp(this, 12f)
        field.setPadding(inner, inner, inner, inner)
        field.minHeight = PhoneUi.dp(this, 48f)
        val fieldParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        fieldParams.topMargin = PhoneUi.dp(this, 4f)
        row.addView(field, fieldParams)
        return field
    }

    private fun showKeyboard(view: View) {
        val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        manager.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideManualPairing() {
        val overlay = pairingCodeOverlay ?: return
        pairingCodeOverlay = null
        hideKeyboard()
        closeSheet(overlay)
    }

    private fun maybeAutoScanPairing() {
        // Раньше здесь запускался отдельный QrScannerActivity; теперь камера
        // встроена во вкладку «Сопряжение» и стартует из жизненного цикла
        // SurfaceView. Достаточно запросить разрешение, если его нет.
        if (currentTab != TAB_PAIRING || pairingEntered) return
        pairingEntered = true
        if (PairingTabMode.cameraAllowed(pairingMode()) && QrScannerActivity.hasUsableCamera(this)
            && Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA_PAIRING)
        }
    }

    private fun refreshPairingScreen() {
        if (!::pairingStatus.isInitialized) return
        val link = TvLink.get(this)
        // Состояние «на связи / нет связи / не сопряжено» и всё оформление
        // вкладки берутся из общего снимка связи — того же, что у шапки эфира.
        val status = linkStatus()
        applyPairingStatus(status)
        // Ошибку сопряжения показываем и при сохранённом адресе: после отзыва
        // устройств на ТВ экран остаётся «нет связи», и новый QR-код раньше
        // молча не срабатывал.
        val error = link.pairError()
        if (error.isNotEmpty() && error != shownPairError) {
            shownPairError = error
            showSnack(getString(if (error == TvLink.PAIR_ERROR_UNREACHABLE)
                R.string.phone_pairing_tv_unreachable else R.string.phone_pairing_code_failed))
            link.clearPairError()
        }
        if (!status.paired) { shownPairError = ""; return }
        shownPairError = ""
        // Заполняем статистику для накладки сведений и обновляем полосу
        // информации над пультом.
        val state = link.state()
        pairingAddress.text = link.address(); pairingUpdated.text = stamp(link.lastUpdateAt())
        pairingChannel.text = if (TextUtils.isEmpty(state.number) && TextUtils.isEmpty(state.name)) "—" else "${state.number} · ${state.name}"
        pairingNow.text = if (state.hasNow()) "${TvApi.time(state.nowStart)}–${TvApi.time(state.nowEnd)} · ${state.now}" else getString(R.string.phone_pairing_no_data)
        pairingNext.text = if (state.hasNext()) "${TvApi.time(state.nextStart)} · ${state.next}" else getString(R.string.phone_pairing_no_data)
        pairingSignal.text = if (TextUtils.isEmpty(state.signal)) "—" else state.signal; pairingTracks.text = if (TextUtils.isEmpty(state.tracks)) "—" else state.tracks
        pairingWindow.text = windowLabel(state.window)
        pairingChannels.text = getString(R.string.phone_pairing_channels_value, link.channels().size, link.guideChannelCount())
        val version = StringBuilder(); if (!TextUtils.isEmpty(state.version)) version.append("v").append(state.version)
        if (!TextUtils.isEmpty(state.device)) { if (version.isNotEmpty()) version.append(" · "); version.append(state.device) }
        pairingVersion.text = if (version.isEmpty()) "—" else version.toString()
        // Обновляем индикатор пульта.
        updatePairingRemoteDisplay()
    }

    private fun windowLabel(window: String): String = when (window) { "info" -> getString(R.string.phone_window_info); "guide" -> getString(R.string.phone_window_guide); "list" -> getString(R.string.phone_window_list); "favourites" -> getString(R.string.phone_window_favourites); "settings" -> getString(R.string.phone_window_settings); "diagnostics" -> getString(R.string.phone_window_diagnostics); "search" -> getString(R.string.phone_window_search); else -> getString(R.string.phone_window_live) }
    private fun stamp(ms: Long): String = if (ms <= 0) "—" else SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(ms))

    // MARK: - Списки и вкладки

    private fun createList(): ListView = ListView(this).apply { divider = null; dividerHeight = 0; cacheColorHint = Color.TRANSPARENT; isVerticalScrollBarEnabled = false; clipToPadding = false; setPadding(0, PhoneUi.dp(this@PhoneActivity, 2f), 0, PhoneUi.dp(this@PhoneActivity, 12f)); selector = ColorDrawable(Color.TRANSPARENT) }

    private fun addPhoneFilterTab(parent: LinearLayout, textRes: Int, listener: View.OnClickListener): PhoneFilterTab {
        val tab = PhoneFilterTab(); tab.root = LinearLayout(this); tab.root!!.orientation = LinearLayout.VERTICAL; tab.root!!.isClickable = true; tab.root!!.isFocusable = true; tab.root!!.setOnClickListener(listener)
        tab.text = PhoneUi.text(this, getString(textRes), 12f, PhoneUi.MUTED, true); tab.root!!.addView(tab.text, PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        tab.underline = View(this); tab.underline!!.background = PhoneUi.rounded(this, PhoneUi.ACCENT, 1f)
        val lineParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 2f)); lineParams.topMargin = PhoneUi.dp(this, 6f); tab.underline!!.visibility = View.INVISIBLE; tab.root!!.addView(tab.underline, lineParams)
        val rootParams = PhoneUi.linear(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); rootParams.rightMargin = PhoneUi.dp(this, 20f); parent.addView(tab.root, rootParams); return tab
    }

    private fun setPhoneFilterTab(tab: PhoneFilterTab, selected: Boolean) { if (tab.text == null) return; tab.text!!.setTextColor(if (selected) PhoneUi.ACCENT else PhoneUi.MUTED); tab.text!!.typeface = if (selected) PhoneUi.BOLD else null; tab.underline!!.visibility = if (selected) View.VISIBLE else View.INVISIBLE }

    // MARK: - Навигация и данные

    // MARK: - Камера QR-сканера во вкладке «Сопряжение»

    /**
     * Камера встроена во вкладку «Сопряжение»: SurfaceView живёт в
     * [pairingCameraFrame], а управление камерой — здесь. Предпросмотр
     * стартует только после создания поверхности (surfaceCreated) и только
     * если вкладка активна и телефон не сопряжён.
     */
    private fun startPairingCamera() {
        val surface = pairingCameraSurface ?: return
        if (pairingCamera != null || !pairingCameraSurfaceReady) return
        if (!QrScannerActivity.hasUsableCamera(this)) return
        if (!hasPairingCameraPermission()) return
        try {
            val cam = Camera.open()
            val parameters = cam.parameters
            parameters.previewFormat = android.graphics.ImageFormat.NV21
            val size = choosePairingPreviewSize(parameters)
            if (size != null) {
                parameters.setPreviewSize(size.width, size.height)
                pairingPreviewWidth = size.width
                pairingPreviewHeight = size.height
            }
            if (parameters.supportedFocusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO)) {
                parameters.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
            }
            cam.parameters = parameters
            cam.setDisplayOrientation(90)
            cam.setPreviewDisplay(pairingCameraSurface!!.holder)
            cam.setPreviewCallback { data, _ -> decodePairingFrame(data) }
            cam.startPreview()
            pairingCamera = cam
            pairingCameraStopped = false
        } catch (_: Throwable) {
            stopPairingCamera()
        }
    }

    private fun stopPairingCamera() {
        val cam = pairingCamera
        pairingCamera = null
        pairingCameraStopped = true
        if (cam != null) {
            try { cam.setPreviewCallback(null); cam.stopPreview() } catch (_: Throwable) {}
            try { cam.release() } catch (_: Throwable) {}
        }
    }

    private fun choosePairingPreviewSize(parameters: Camera.Parameters): Camera.Size? {
        var best: Camera.Size? = null
        for (size in parameters.supportedPreviewSizes) {
            if (size.width <= 1280 && size.height <= 720) {
                if (best == null || size.width * size.height > best.width * best.height) best = size
            }
        }
        return best
    }

    private fun hasPairingCameraPermission(): Boolean =
        Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun decodePairingFrame(data: ByteArray?) {
        if (pairingCameraStopped || pairingDecoding || data == null) return
        val now = SystemClock.uptimeMillis()
        if (now - pairingLastDecodeAt < 250) return
        pairingLastDecodeAt = now
        val width = pairingPreviewWidth; val height = pairingPreviewHeight
        if (width <= 0 || height <= 0 || data.size < width * height) return
        val luma = data.copyOf(width * height)
        pairingDecoding = true
        if (pairingDecodeWorker == null) {
            pairingDecodeWorker = Executors.newSingleThreadExecutor(ThreadFactory { task ->
                Thread(task, "qr-pair").apply { isDaemon = true }
            })
        }
        pairingDecodeWorker!!.execute {
            try {
                if (pairingCameraStopped) return@execute
                val text = QrDecoder.decode(luma, width, height)
                if (!text.isNullOrEmpty()) {
                    handler.post { if (!pairingCameraStopped) onPairingQr(text) }
                }
            } catch (_: Throwable) {}
            finally { pairingDecoding = false }
        }
    }

    /**
     * QR считан встроенной камерой: запускаем сопряжение по тому же пути,
     * что и прежний onActivityResult от отдельного QrScannerActivity.
     */
    private fun onPairingQr(text: String) {
        if (!text.startsWith("LTV1|")) return
        val parts = text.split("|")
        if (parts.size < 3) return
        val address = parts[1]; val token = parts[2]
        Log.i(TAG, "LINK: QR считан (встроенная камера), адрес $address")
        TvLink.get(this).pairFromAddress(address, token)
        refreshPairingScreen()
        showSnack(getString(R.string.phone_pairing_connecting))
    }

    // MARK: - SurfaceHolder.Callback (камера вкладки «Сопряжение»)

    override fun surfaceCreated(holder: SurfaceHolder) {
        pairingCameraSurfaceReady = true
        // Сканер нужен и при сохранённом сопряжении: человек мог попросить
        // новый QR-код, не разрывая пару.
        if (currentTab == TAB_PAIRING && PairingTabMode.cameraAllowed(pairingMode())) startPairingCamera()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val cam = pairingCamera
        if (cam != null) {
            try { cam.setPreviewDisplay(holder); cam.startPreview() } catch (_: Throwable) { stopPairingCamera(); startPairingCamera() }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        pairingCameraSurfaceReady = false
        stopPairingCamera()
    }

    // MARK: - Пульт во вкладке «Сопряжение»

    /**
     * Действие пульта, встроенного во вкладку «Сопряжение». Повторяет логику
     * TvLinkActivity и поведение настоящего пульта ТВ: цифры копятся в буфере
     * и уходят на телевизор сами, как только набор прекращается
     * ([PhoneDial.COMMIT_PAUSE_MS]); OK и TUNE ускоряют это, CLR снимает набор.
     * Остальные действия уходят напрямую через TvLink.send().
     */
    private fun onPairingRemoteAction(action: String) {
        // Пульт заперт без связи: та же фраза словаря, что и на самом пульте.
        if (actionsLocked()) { tellActionsLocked(); return }
        // AUDIO — громкость телевизора, а не переключение звуковой дорожки:
        // уровень двигают пальцем по полосе, а дорожку переключает сам
        // телевизор. Так требует владелец: «при нажатии на пульте кнопки
        // аудио — выводить диалог, где можно, двигая пальцем, изменять уровень
        // громкости».
        if (action == "audio") { openVolumePanel(); return }
        val outcome = pairingDial.onAction(action)
        if (action.startsWith("digit:")) {
            updatePairingRemoteDisplay()
            handler.removeCallbacks(commitPairingDial)
            handler.postDelayed(commitPairingDial, PhoneDial.COMMIT_PAUSE_MS)
            return
        }
        if (outcome.send) { sendPairingDialNumber(outcome.number); return }
        if (action == "clr") {
            handler.removeCallbacks(commitPairingDial)
            updatePairingRemoteDisplay()
            return
        }
        // «ok» при пустом наборе — обычное OK телевизора; TUNE без цифр значит
        // то же: номер уже ушёл по паузе, а молчащая клавиша читалась бы как
        // неисправный пульт.
        if (action == "tune") { TvLink.get(this).send("ok"); return }
        TvLink.get(this).send(action)
    }

    /** Пауза в наборе кончилась: человек закончил набирать — применяем номер. */
    private fun commitPairingDial() {
        val outcome = pairingDial.commit()
        if (!outcome.send) return
        sendPairingDialNumber(outcome.number)
    }

    /**
     * Отправляет набранный номер на телевизор. Цифры к этому моменту уже сняты
     * с индикатора, поэтому повторное нажатие TUNE второго переключения не даст.
     */
    private fun sendPairingDialNumber(number: String) {
        handler.removeCallbacks(commitPairingDial)
        updatePairingRemoteDisplay()
        TvLink.get(this).send(PhoneDial.numberCommand(number))
    }

    /** Обновляет индикатор пульта: либо набранный номер, либо данные канала. */
    private fun updatePairingRemoteDisplay() {
        val r = pairingRemote ?: return
        val link = TvLink.get(this)
        if (!pairingDial.isEmpty) {
            r.setDisplay(pairingDial.digits, "НАБОР НОМЕРА", "")
        } else {
            val state = link.state()
            val number = if (TextUtils.isEmpty(state.number)) "—" else state.number
            val name = if (TextUtils.isEmpty(state.name)) "ЭФИР" else state.name
            val program = if (state.hasNow()) state.now else ""
            r.setDisplay(number, name, program)
        }
        // Подсветка пульта тоже из общего снимка: «пульт на связи» и точка в
        // шапке отвечают одним состоянием.
        r.setConnected(linkStatus().online)
    }

    // MARK: - Громкость телевизора с пульта

    /**
     * Громкость телевизора — клавиша AUDIO на пульте.
     *
     * Правки уходят на телевизор сразу, без кнопки «применить»: ползунок и есть
     * подтверждение. Начальный уровень берётся из состояния связки, поэтому,
     * если громкость изменили на самом телевизоре, шкала покажет его значение,
     * а не воспоминание телефона о прошлом.
     *
     * Накладка одна на активити: повторное нажатие AUDIO не плодит вторую
     * поверх первой, а только сверяет шкалу с телевизором.
     */
    private fun openVolumePanel() {
        if (actionsLocked()) { tellActionsLocked(); return }
        val panel = volumePanel ?: PhoneVolumePanel(this, object : PhoneVolumePanel.Host {
            override fun onVolumeLevel(percent: Int) {
                TvLink.get(this@PhoneActivity).sendVolume(percent)
            }

            override fun tvVolumePercent(): Int =
                TvLink.get(this@PhoneActivity).state().volume

            // Mute — отдельная команда: звук гаснет, уровень не меняется,
            // поэтому вернуть его можно на прежнюю громкость.
            override fun onMute(muted: Boolean) {
                TvLink.get(this@PhoneActivity).sendMute(muted)
            }

            override fun tvMuted(): Boolean =
                TvLink.get(this@PhoneActivity).state().muted
        }).also { volumePanel = it }
        panel.show(rootView)
        // Ещё раз сверяем шкалу сразу после показа: между последним кадром
        // связи и нажатием громкость на телевизоре могли изменить.
        panel.syncFromTv()
    }

    // MARK: - Накладка сведений о сопряжении

    /**
     * Полная информация о сопряжении: показывается поверх вкладки «Сопряжение»
     * при нажатии на состояние связи в правом верхнем углу. Та же статистика,
     * что раньше занимала весь экран, живёт в компактной накладке — и там же
     * стоит «Отсоединиться»: разрыв связи относится к сведениям о ней, а не к
     * органу управления телевизором.
     */
    private fun showPairingInfoOverlay() {
        if (pairingInfoOverlay != null) { hidePairingInfoOverlay(); return }
        val overlay = FrameLayout(this)
        overlay.setBackgroundColor(Color.argb(200, 0, 0, 0))
        overlay.isClickable = true; overlay.isFocusable = true
        overlay.setOnClickListener { hidePairingInfoOverlay() }
        val card = ScrollView(this); card.isFillViewport = false
        card.background = PhoneUi.rounded(this, PhoneUi.PANEL, 16f)
        card.setPadding(PhoneUi.dp(this, 16f), PhoneUi.dp(this, 14f), PhoneUi.dp(this, 16f), PhoneUi.dp(this, 14f))
        val inner = LinearLayout(this); inner.orientation = LinearLayout.VERTICAL
        inner.addView(PhoneUi.text(this, getString(R.string.phone_link_info), 16f, PhoneUi.ACCENT, true))
        // Блок статистики переезжает из прошлой накладки: та закрыта, но её
        // карточка ещё держит блок родителем, а addView к живому родителю — это
        // IllegalStateException прямо в обработчике нажатия.
        (pairingStats.parent as? ViewGroup)?.removeView(pairingStats)
        inner.addView(pairingStats, PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // «Отсоединиться» — единственное действие накладки и единственный путь
        // к разрыву связи: раньше кнопка висела под пультом и читалась его
        // частью, хотя к органу управления не относится.
        val disconnectBtn = pairingButton(getString(R.string.phone_pairing_disconnect), PhoneUi.LIVE, UiTheme.State.liveGhost)
        disconnectBtn.setOnClickListener { disconnectTv() }
        val disconnectParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 44f))
        disconnectParams.topMargin = PhoneUi.dp(this, 14f)
        inner.addView(disconnectBtn, disconnectParams)
        val closeBtn = pairingButton(getString(R.string.phone_info_close), PhoneUi.DIM, UiTheme.State.focus)
        closeBtn.setOnClickListener { hidePairingInfoOverlay() }
        val closeParams = PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, PhoneUi.dp(this, 40f))
        closeParams.topMargin = PhoneUi.dp(this, 8f)
        inner.addView(closeBtn, closeParams)
        card.addView(inner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val cardParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        cardParams.leftMargin = PhoneUi.dp(this, 24f); cardParams.rightMargin = PhoneUi.dp(this, 24f)
        overlay.addView(card, cardParams)
        pairingInfoOverlay = overlay
        rootView.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun hidePairingInfoOverlay() {
        val overlay = pairingInfoOverlay ?: return
        rootView.removeView(overlay)
        pairingInfoOverlay = null
    }

    // MARK: - TvLink.Listener

    override fun onTvLinkChanged() {
        // Индикация связи — одна на все экраны и обновляется всегда, а не
        // только у открытой вкладки: иначе соседний экран показывал бы
        // состояние, каким оно было при прошлом заходе.
        applyLinkStatus()
        if (currentTab == TAB_PAIRING) refreshPairingScreen()
        // Накладка громкости живёт по тому же снимку связи: шкала следует за
        // телевизором (громкость могли изменить его собственным пультом), а при
        // обрыве связи накладка закрывается — управлять больше нечем, и
        // обещать действие нельзя.
        val volume = volumePanel
        if (volume != null && volume.isShown()) {
            if (actionsLocked()) { volume.hide(); tellActionsLocked() } else volume.syncFromTv()
        }
        // Кадр состояния из связки — это и новая строка диагностики, и
        // переключённый на телевизоре канал: экран эфира отзывается сразу,
        // а не на ближайшем получасовом тике.
        if (::stage.isInitialized && currentTab == TAB_STAGE) updateStage()
        // Смена состояния связки может потребовать перестроить содержимое
        // вкладки: сопряжение установлено → пульт вместо камеры.
        if (pairingContentFrame != null &&
            !PairingTabMode.cameraAllowed(pairingMode())
        ) stopPairingCamera()
    }

    private fun showTab(tab: Int, animate: Boolean) {
        // Накладка громкости принадлежит вкладке «Связка»: уход с неё закрывает
        // накладку, иначе она осталась бы поверх чужого экрана.
        volumePanel?.hide()
        // Шторка ввода адреса и кода тоже принадлежит вкладке «Связка».
        if (pairingCodeOverlay != null) hideManualPairing()
        currentTab = tab; stageScreen.visibility = if (tab == TAB_STAGE) View.VISIBLE else View.GONE; channelsScreen.visibility = if (tab == TAB_CHANNELS) View.VISIBLE else View.GONE
        guideScreen.visibility = if (tab == TAB_GUIDE) View.VISIBLE else View.GONE; favouritesScreen.visibility = if (tab == TAB_FAVOURITES) View.VISIBLE else View.GONE
        pairingScreen.visibility = if (tab == TAB_PAIRING) View.VISIBLE else View.GONE; updateNav(); hideKeyboard()
        if (tab == TAB_STAGE) updateStage()
        // Камера QR-сканера живёт только на вкладке «Сопряжение» и только
        // пока телефон не сопряжён: при уходе — останавливаем, при входе —
        // запускаем (если поверхность готова).
        if (tab != TAB_PAIRING) {
            pairingRescan = false
            stopPairingCamera()
            // Набор номера тоже принадлежит пульту: уход с вкладки снимает
            // непрочитанный номер, а не отправляет его чужому экрану.
            handler.removeCallbacks(commitPairingDial)
            pairingDial.clear()
        }
        when (tab) { TAB_CHANNELS -> refreshChannelList(); TAB_GUIDE -> { guideTimelineNeedsOpen = true; refreshGuide(true) }; TAB_FAVOURITES -> { clearPendingFavourites(); refreshFavourites() }; TAB_PAIRING -> { refreshPairingScreen(); maybeAutoScanPairing(); if (PairingTabMode.cameraAllowed(pairingMode())) startPairingCamera() } }
        if (tab != TAB_PAIRING) pairingEntered = false
        if (animate) { val target = when (tab) { TAB_STAGE -> stageScreen; TAB_CHANNELS -> channelsScreen; TAB_GUIDE -> guideScreen; TAB_FAVOURITES -> favouritesScreen; else -> pairingScreen }; target.alpha = 0f; target.animate().alpha(1f).setDuration(140).start() }
    }

    private fun updateNav() { for (item in navItems) { val selected = item.tab == currentTab; val color = if (selected) PhoneUi.ACCENT else PhoneUi.DIM; item.icon!!.setTextColor(color); item.label!!.setTextColor(color); item.label!!.typeface = if (selected) PhoneUi.BOLD else null } }
    private fun updateAll() { updateNav(); updateStage(); refreshChannelList(); refreshChannelsHeader(); refreshGuide(false); refreshFavourites(); refreshPairingScreen(); refreshInfoStar() }

    private fun resolveSelectedChannel() {
        if (data.channels().isEmpty()) { selectedChannelId = -1L; selectedChannelName = ""; return }
        var channel = if (TextUtils.isEmpty(selectedChannelName)) null else data.channelByName(selectedChannelName)
        if (channel == null) channel = data.channelById(selectedChannelId)
        if (channel == null) channel = data.channels()[0]
        selectedChannelId = channel.id; selectedChannelName = channel.name
    }

    private fun currentChannel(): TvApi.Channel? { var ch = data.channelById(selectedChannelId); if (ch == null && !TextUtils.isEmpty(selectedChannelName)) ch = data.channelByName(selectedChannelName); return ch }

    private fun selectChannel(channel: TvApi.Channel?, goStage: Boolean) {
        if (channel == null) return
        // Связи нет: списки видны, но переключить канал нечем — телевизор не
        // ответит, а свой демо-эфир в этом режиме не показывается.
        if (actionsLocked()) { tellActionsLocked(); return }; selectedChannelId = channel.id; selectedChannelName = channel.name
        uiPrefs.edit().putString(KEY_SELECTED_CHANNEL, selectedChannelName).apply()
        // Переключение уходит на телевизор из любого места экрана: тап по
        // строке на самом экране эфира — то же действие, что и с вкладки.
        // Отправка идёт по тому же снимку, что и индикация: если экран
        // показывает «на связи», команда действительно уходит на телевизор.
        //
        // Канал называется идентификатором строки TvProvider, а не номером:
        // номер «04» на телевизоре ещё и совпадал с чужим id 4, и телевизор
        // настраивал не тот канал (см. LinkTune). Номер остаётся запасной
        // ссылкой для канала без id.
        if (linkStatus().online) TvLink.get(this).tune(channel.id, channel.number)
        if (infoVisible) hideInfo(); updateStage(); channelsAdapter.notifyDataSetChanged()
        if (currentTab == TAB_GUIDE) refreshGuide(true); if (currentTab == TAB_FAVOURITES) refreshFavourites()
        // На экране эфира список уже перед глазами: перестраивать вкладку и
        // гасить весь экран анимацией на каждое переключение не нужно.
        if (goStage && currentTab != TAB_STAGE) showTab(TAB_STAGE, true)
    }

    /**
     * Кнопки «Предыдущий» / «Следующий» листают ровно тот список, который
     * виден на экране: есть избранные каналы — только их, избранных нет — все.
     * Раньше листание шло по полному списку, и при свёрнутом до избранного
     * экране «Следующий» уводил на канал, которого в этом списке нет вовсе.
     *
     * Видимый список берётся у самого адаптера: он и есть то, что человек
     * видит, поэтому листание и строки не могут разойтись. Если текущего канала
     * в списке нет (его сняли с избранного), листание начинается с края: вперёд
     * — с первого, назад — с последнего.
     */
    private fun switchChannel(delta: Int) {
        // Полёт игры заглушает вывод передачи: переключение каналов доступно
        // только когда передача идёт — то же правило, что и на телевизоре.
        if (gameModeActive) return
        if (actionsLocked()) { tellActionsLocked(); return }
        val shown = stageShownChannels()
        if (shown.isEmpty()) return
        var index = -1
        for (i in shown.indices) if (shown[i].id == selectedChannelId) { index = i; break }
        val next = when {
            index >= 0 -> (index + delta + shown.size) % shown.size
            delta > 0 -> 0
            else -> shown.size - 1
        }
        // selectChannel сам решает, отправить настройку на телевизор или
        // переключить свой источник, и обновляет карточку и список.
        selectChannel(shown[next], false)
    }

    /**
     * Телеканалы в том порядке и составе, в каком они стоят на экране эфира.
     * До первой раскладки адаптера ещё нет — тогда честно берём полный список.
     */
    private fun stageShownChannels(): List<TvApi.Channel> {
        if (::stageAdapter.isInitialized) {
            val items = stageAdapter.items()
            if (items.isNotEmpty()) return items
        }
        return data.channels()
    }

    // MARK: - Обновление экрана эфира

    private fun updateStage() {
        if (!::stage.isInitialized) return
        val status = linkStatus()
        val state = TvLink.get(this).state()
        val online = status.online
        val channel = currentChannel()
        val now = System.currentTimeMillis()
        val program = if (channel == null) null else data.programNow(channel.id, now)
        val next = if (channel == null) null else data.programNext(channel.id, now)
        // Красный держит телевизор: свою потерю сигнала у канала телефон видит
        // по списку ошибок, чужую — по строке состояния из связки.
        val signalError = channel != null &&
            (data.isTvSignalError(channel.id) || (online && state.noteError))
        val remain = if (program == null) "" else {
            val value = PhoneText.countdownValue(this, program, now)
            if (value.isEmpty()) "" else PhoneText.countdownLabel(this, program, now) + " " + value
        }
        // Подписи карточки подписываются через [PhoneText.sanitize]: отсутствующие
        // данные дают пустую строку, а не служебное слово из разбора JSON.
        val programTitle = if (program == null) "" else PhoneText.sanitize(program.title)
        stage.bind(PhoneStageCard.Content(
            hasChannel = channel != null,
            number = if (channel == null) "" else PhoneText.sanitize(channel.number),
            name = if (channel == null) "" else PhoneText.sanitize(channel.name),
            radio = channel != null && channel.serviceType.endsWith("AUDIO"),
            signalError = signalError,
            programNow = programTitle,
            timeRange = if (program == null) "" else PhoneText.timeRange(program),
            remain = remain,
            nextLine = if (next == null) "" else {
                val title = PhoneText.sanitize(next.title)
                if (title.isEmpty()) "" else
                    getString(R.string.phone_guide_next, title) + " \u00B7 " + TvApi.time(next.startMs)
            },
            channelFavourite = channel != null && data.isFavouriteChannel(channel.name),
            programFavourite = program != null && data.isFavouriteProgram(program.title),
            programKnown = program != null
        ))
        // Индикация связи и подписи источника — одним снимком на все экраны:
        // шапка, карточка, диагностика и соседние вкладки не могут разойтись.
        applyLinkStatus(status)
        refreshStageList()
        followStageSelection()
    }

    // MARK: - Связь с телевизором

    /**
     * Снимок состояния связи. Единственный входной пункт: всё, что показывает
     * телефон про связь и источник данных, читает этот снимок, поэтому ответ
     * не может отличаться от экрана к экрану.
     */
    private fun linkStatus(): LinkStatus = PhoneLinkUi.status(TvLink.get(this), data)

    /**
     * Действия экранов заперты: телефон сопряжён, но связи нет. Демо-режим
     * сюда не попадает — у несопряжённого телефона свои данные и свои действия
     * работают как прежде.
     */
    private fun actionsLocked(status: LinkStatus = linkStatus()): Boolean =
        status.actionsLocked

    /**
     * Единый ответ на попытку действия без связи: та же фраза словаря, что и в
     * сообщении на экране, — человек не должен читать два разных текста.
     */
    private fun tellActionsLocked() {
        showSnack(PhoneMessages.actionsLocked(this))
    }

    /**
     * Пояснение над списком — только про демонстрационный режим.
     *
     * Баннера о потере связи над списками больше нет: о том же состоянии
     * говорят плашка в карточке эфира и вкладка «Связка», а красная простыня
     * над списком дублировала их и отодвигала сами каналы. Списки при потере
     * связи по-прежнему остаются на месте — сохранённые каналы и программа не
     * прячутся, а подпись источника честно говорит «кэш от …».
     */
    private fun applyDemoNotice(view: TextView?, status: LinkStatus) {
        if (view == null) return
        // Свой источник (iptv-org или демо-набор) — режим несопряжённого
        // телефона: об этом честно сказано над списком, и он исчезнет, как
        // только телефон соединится с телевизором.
        val text = if (status.demoAllowed && !status.fromTv) PhoneMessages.demoHint(this) else ""
        view.text = text
        view.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    /**
     * Раскладывает снимок связи по всем индикаторам сразу: плашку связи и
     * чип источника в шапке эфира, чип источника в панели сведений,
     * строка источника на «Каналах» и
     * «Программе», подпись состояния на «Связке», строка диагностики эфира и
     * индикатор пульта. Обновляются все, независимо от открытой вкладки, —
     * иначе соседний экран показывал бы состояние, каким оно было при прошлом
     * заходе.
     */
    private fun applyLinkStatus(status: LinkStatus = linkStatus()) {
        val locked = status.mode == LinkStatus.Mode.OFFLINE
        if (::stageSource.isInitialized) {
            // Чип в шапке — это источник данных, а не состояние связи: «ТВ»,
            // «iptv-org», «демо» остаются на месте и при потере связи (её цвет
            // для кэша и так золотой). Раньше он при потере связи подменялся
            // словами «Нет связи с телевизором» и повторял плашку рядом.
            stageSource.text = PhoneLinkUi.sourceText(this, status)
            stageSource.setTextColor(PhoneLinkUi.sourceColor(status))
        }
        if (::channelsNote.isInitialized) applyDemoNotice(channelsNote, status)
        if (::guideNote.isInitialized) applyDemoNotice(guideNote, status)
        pairingRemote?.let { it.setLocked(locked, PhoneMessages.offlineBody(this, status)) }
        if (::stageLinkPill.isInitialized) {
            // Плашка связи в шапке эфира — тот же знак, что в шапке «Связки»:
            // точка и слово одного цвета, и цвет отвечает за состояние
            // (зелёный — на связи, золотой — сопряжено, но связи нет, серый —
            // не сопряжено). Это единственная индикация связи на главной.
            val color = PhoneLinkUi.statusColor(status)
            stageLinkDot.background = PhoneUi.circle(this, 8f, color).background
            stageLinkText.setText(PhoneLinkUi.statusRes(status))
            stageLinkText.setTextColor(color)
        }
        if (::stageNote.isInitialized) {
            stageNote.text = PhoneLinkUi.stageNoteText(this, status)
            stageNote.setTextColor(if (status.fault) PhoneUi.LIVE else PhoneUi.DIM)
            val dot = GradientDrawable(); dot.shape = GradientDrawable.OVAL
            dot.setColor(if (status.fault) PhoneUi.LIVE else PhoneLinkUi.sourceColor(status))
            stageNoteDot.background = dot
        }
        // Строка связи в шапках трёх списков — одним вызовом на каждую: текст
        // и цвет считает словарь и снимок связи, поэтому «Каналы»,
        // «Программа» и «Избранное» не могут ответить о потере связи по-разному.
        if (::channelsSource.isInitialized) applyListLine(channelsSourceDot, channelsSource, status)
        if (::guideSource.isInitialized) applyListLine(guideSourceDot, guideSource, status)
        if (::favouritesSource.isInitialized) applyListLine(favouritesSourceDot, favouritesSource, status)
        applyPairingStatus(status)
    }

    /**
     * Вкладка «Связка» из того же снимка: подпись состояния, её цвет, точка и
     * переключение «камера ↔ пульт». Раньше эта вкладка смотрела только
     * `isPaired()`, поэтому при живом сопряжении и потерянной связи показывала
     * «нет связи» рядом с зелёной точкой в шапке — теперь источник один.
     */
    /** Что сейчас на вкладке «Связка»: пульт, сканер или сканер поверх сохранённой пары. */
    private fun pairingMode(): PairingTabMode.Mode =
        PairingTabMode.of(linkStatus().paired, pairingRescan)

    private fun applyPairingStatus(status: LinkStatus) {
        if (!::pairingStatus.isInitialized) return
        // Живая связь — сканирование больше не нужно: пара восстановилась.
        if (status.online) pairingRescan = false
        val color = PhoneLinkUi.statusColor(status)
        pairingStatusDot.background = PhoneUi.circle(this, 8f, color).background
        pairingStatus.setText(PhoneLinkUi.statusRes(status))
        pairingStatus.setTextColor(color)
        // Вход в сведения о соединении живой только при сопряжении: у
        // несопряжённого телефона показывать нечего, и подпись «не сопряжено»
        // остаётся просто подписью, а не кнопкой в пустой диалог.
        pairingStatusBox.isClickable = status.paired
        pairingStatusBox.isFocusable = status.paired
        // Два состояния вкладки: «не сопряжено» — камера, «сопряжено» — пульт.
        // Пульт живёт и без живой связи: у него есть кэш телевизора, а потеря
        // связи видна подписью статуса, а не исчезновением пульта. Третье —
        // сканирование поверх сохранённого сопряжения: оно показывает камеру,
        // ничего не разрывая.
        val mode = PairingTabMode.of(status.paired, pairingRescan)
        pairingNotPairedView?.visibility =
            if (PairingTabMode.scannerShown(mode)) View.VISIBLE else View.GONE
        pairingPairedView?.visibility =
            if (PairingTabMode.remoteShown(mode)) View.VISIBLE else View.GONE
        if (::pairingHelpRow.isInitialized) {
            // Карточка нужна при любой остановленной паре: «сопряжение устарело»
            // и «нет связи» лечатся одним — новым кодом, — и прятать второй
            // случай значило оставить человека перед запертым пультом без цели.
            pairingHelpRow.visibility = if (status.needsPairingHelp) View.VISIBLE else View.GONE
            if (status.needsPairingHelp) {
                // Подпись называется причину, цвет её же: золото — связь могла
                // восстановиться сама, красный — сама не восстановится никогда.
                pairingHelpText.setText(PhoneMessages.stateText(this, status))
                pairingHelpText.setTextColor(PhoneLinkUi.statusColor(status))
            }
        }
        if (::pairingRescanBack.isInitialized) {
            pairingRescanBack.visibility =
                if (PairingTabMode.backToShowRemote(mode)) View.VISIBLE else View.GONE
        }
        if (::pairingHint.isInitialized) {
            // В режиме сканирования телефон сопряжён, и подсказка «телевизор не
            // сопряжён» была бы неправдой: здесь объясняет себя сам повод.
            pairingHint.setText(
                if (mode == PairingTabMode.Mode.RESCAN)
                    R.string.link_stale_body else R.string.phone_pairing_none_body
            )
        }
    }

    /**
     * Список каналов на экране эфира следует правилу телевизора: есть избранные
     * каналы — на главной показываем только их, избранных нет — показываем все.
     * Порядок строк при этом общий (как в списке каналов), а подпись честная:
     * «★ N из M» вместо счётчика всех каналов. Фильтром управлять не нужно:
     * режим определяется сам, и снятие последней звезды само возвращает все
     * каналы — подсказка телевизора здесь избыточна.
     */
    private fun refreshStageList() {
        if (!::stageAdapter.isInitialized) return
        val all = data.channels()
        val favourites = ArrayList<TvApi.Channel>()
        for (channel in all) if (data.isFavouriteChannel(channel.name)) favourites.add(channel)
        val shown = if (favourites.isEmpty()) all else favourites
        stageAdapter.setItems(shown)
        stageCount.text = if (favourites.isEmpty())
            resources.getQuantityString(R.plurals.channels_count, all.size, all.size)
        else
            getString(R.string.list_count_favourites, favourites.size, all.size)
    }

    /**
     * Прокрутка списка следует за текущим каналом: телевизор переключил —
     * строка попадает на экран. Пользовательскую прокрутку не трогаем, пока
     * выбранный канал и так видно, и не прижимаем список к началу на каждом
     * обновлении экрана.
     */
    private fun followStageSelection() {
        if (!::stageList.isInitialized || !::stageAdapter.isInitialized) return
        val items = stageAdapter.items()
        var index = -1
        for (i in items.indices) if (items[i].id == selectedChannelId) { index = i; break }
        if (index < 0) return
        val position = index + stageList.headerViewsCount
        if (stageSelectedPosition < 0) {
            // Первый кадр: в портрете оставляем карточку наверху — она и есть
            // начало экрана; в ландшафте список занимает всю правую половину,
            // поэтому показываем текущий канал сразу.
            stageSelectedPosition = position
            if (landscape) stageList.setSelection(position)
            return
        }
        if (position == stageSelectedPosition) return
        stageSelectedPosition = position
        if (position < stageList.firstVisiblePosition || position > stageList.lastVisiblePosition) {
            stageList.setSelection(position)
        }
    }


    // MARK: - Обратная связь от данных и адаптеров

    override fun onPhoneDataChanged() {
        // Синхронизация текущего канала с телевизором работает на любой вкладке,
        // а не только на главной: если ТВ переключил канал, телефон показывает
        // тот же канал везде, где нужны данные о нём.
        if (linkStatus().online) { val current = data.tvCurrentChannel(); if (current != null && current.id != selectedChannelId) { selectedChannelId = current.id; selectedChannelName = current.name; uiPrefs.edit().putString(KEY_SELECTED_CHANNEL, selectedChannelName).apply() } }
        val wasRefreshing = sawRefreshing; sawRefreshing = data.isRefreshing()
        if (wasRefreshing && !data.isRefreshing()) { if (data.isRefreshFailed() && !data.isRealData()) showSnack(getString(R.string.phone_data_failed)) else if (data.isRealData()) showSnack(getString(R.string.phone_data_updated, data.channels().size)) }
        val previous = selectedChannelName; resolveSelectedChannel(); if (previous != selectedChannelName) uiPrefs.edit().putString(KEY_SELECTED_CHANNEL, selectedChannelName).apply(); updateAll(); syncReminders()
    }

    override fun onChannelSelected(channel: TvApi.Channel) { selectChannel(channel, true) }
    override fun onChannelFavouriteToggled(channel: TvApi.Channel) { if (actionsLocked()) { tellActionsLocked(); return }; val added = data.toggleFavouriteChannel(channel.name); noteChannelFavouriteRemoved(channel.name, added); showSnack(getString(if (added) R.string.phone_fav_added else R.string.phone_fav_removed, channel.name)); refreshChannelList(); refreshFavourites(); refreshStageList(); followStageSelection() }
    override fun isChannelFavourite(channel: TvApi.Channel): Boolean = data.isFavouriteChannel(channel.name)
    override fun isChannelSignalError(channel: TvApi.Channel): Boolean = data.isTvSignalError(channel.id)
    override fun selectedChannelId(): Long = selectedChannelId

    // Звёзды на карточке эфира: канал и идущая передача. Тот же PhoneData,
    // что у списков, поэтому звезда на карточке и в списке — одно и то же
    // избранное, а не отдельный набор. Удержание снятой строки в открытом
    // избранном — общее правило списка, здесь тот же хук.
    override fun onStageChannelFavourite(name: String) { if (actionsLocked()) { tellActionsLocked(); return }
        if (TextUtils.isEmpty(name)) return
        val added = data.toggleFavouriteChannel(name)
        noteChannelFavouriteRemoved(name, added)
        showSnack(getString(if (added) R.string.phone_fav_added else R.string.phone_fav_removed, name))
        updateStage(); refreshChannelList(); refreshFavourites()
    }

    override fun onStageProgramFavourite(title: String) { if (actionsLocked()) { tellActionsLocked(); return }
        if (TextUtils.isEmpty(title)) return
        val added = data.toggleFavouriteProgram(title)
        noteProgramFavouriteRemoved(title, added)
        showSnack(getString(if (added) R.string.phone_prog_fav_added else R.string.phone_prog_fav_removed, title))
        updateStage(); refreshGuide(false); refreshFavourites(); syncReminders()
    }
    override fun onGuideRowClicked(row: PhoneGuideAdapter.Row) { if (row.channel != null) selectChannel(row.channel, true) }
    override fun onProgramFavouriteToggled(program: TvApi.Program) { if (actionsLocked()) { tellActionsLocked(); return }; val added = data.toggleFavouriteProgram(program.title); noteProgramFavouriteRemoved(program.title, added); showSnack(getString(if (added) R.string.phone_prog_fav_added else R.string.phone_prog_fav_removed, program.title)); refreshFavourites(); syncReminders() }
    override fun isProgramFavourite(program: TvApi.Program): Boolean = data.isFavouriteProgram(program.title)

    // MARK: - Таймлайн программы передач

    override fun gridChannels(): List<TvApi.Channel> = data.channels()
    override fun gridPrograms(channelId: Long): List<TvApi.Program>? = data.programs(channelId)
    override fun gridCurrentChannelId(): Long = selectedChannelId
    override fun onGridTune(channel: TvApi.Channel?) { selectChannel(channel, true) }
    override fun gridIsFavourite(title: String?): Boolean = data.isFavouriteProgram(title ?: "")
    override fun onGridFavourite(program: TvApi.Program?) { if (program == null) return; if (actionsLocked()) { tellActionsLocked(); return }; val added = data.toggleFavouriteProgram(program.title); noteProgramFavouriteRemoved(program.title, added); showSnack(getString(if (added) R.string.phone_prog_fav_added else R.string.phone_prog_fav_removed, program.title)); refreshGuide(false); syncReminders() }
    override fun onGridRemind(channel: TvApi.Channel?, program: TvApi.Program?) {}
    override fun onFavouriteClicked(item: PhoneFavouritesAdapter.Item) { if (item.occurrence == null) { showSnack(getString(R.string.favourites_panel_none)); return }; selectChannel(item.occurrence!!.channel, true) }
    override fun onFavouriteStarToggled(title: String) { if (TextUtils.isEmpty(title)) return; if (actionsLocked()) { tellActionsLocked(); return }; val added = data.toggleFavouriteProgram(title); noteProgramFavouriteRemoved(title, added); showSnack(getString(if (added) R.string.phone_prog_fav_added else R.string.phone_prog_fav_removed, title)); refreshFavourites(); syncReminders() }

    // MARK: - Панель сведений

    /**
     * Шторка «О канале». Содержимое собирает [PhoneChannelInfoSheet], а экран
     * даёт ему готовые подписи и действия: у шторки нет ни данных, ни прав на
     * избранное, ни перехода в «О программе».
     */
    private fun showInfo() {
        val channel = currentChannel() ?: return
        if (infoVisible) return
        infoVisible = true; if (settingsVisible) hideSettings()
        val sheet = PhoneChannelInfoSheet(infoHost())
        infoSheet = sheet
        infoChannelName = channel.name
        infoOverlay = openSheet(sheet.build(infoContent(channel))) { hideInfo() }
    }

    /** Что шторка просит у экрана: размеры, избранное, «О программе» и закрытие. */
    private fun infoHost(): PhoneChannelInfoSheet.Host = object : PhoneChannelInfoSheet.Host {
        override fun panelContext(): Context = this@PhoneActivity
        override fun panelLandscape(): Boolean = landscape
        override fun panelSidePadding(): Int = contentSidePadding()
        override fun panelSheetWidth(): Int = if (landscape) PhoneUi.dp(this@PhoneActivity, 440f)
            else PhoneUi.screenWidth(this@PhoneActivity) - PhoneUi.dp(this@PhoneActivity, 32f)
        override fun onInfoFavourite(name: String) {
            val added = data.toggleFavouriteChannel(name)
            infoSheet?.refreshFavourite(added)
            showSnack(getString(if (added) R.string.phone_fav_added else R.string.phone_fav_removed, name))
            refreshChannelList()
        }
        // «О программе и игре» — тот же переход, что был ссылкой в прежней
        // панели: шторка сведений закрывается, открывается накладка.
        override fun onInfoClose() { hideInfo() }
    }

    /**
     * Окно шторки: затемнение, карточка с ручкой и прокруткой. Панель
     * сведений и шторка настроек строятся одним кодом, чтобы их форма,
     * радиусы и способ закрытия не расходились.
     */
    private fun openSheet(content: View, onClose: () -> Unit): FrameLayout {
        val overlay = FrameLayout(this); overlay.setBackgroundColor(UiTheme.transparent)
        val scrim = View(this); scrim.setBackgroundColor(UiTheme.Surface.scrim); scrim.setOnClickListener { onClose() }
        overlay.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val card = LinearLayout(this); card.orientation = LinearLayout.VERTICAL; card.background = PhoneUi.rounded(this, UiTheme.Surface.info, 24f)
        if (!landscape) { val grabber = View(this); grabber.background = PhoneUi.rounded(this, UiTheme.whiteSoft, 2f); val gp = PhoneUi.linear(PhoneUi.dp(this, 36f), PhoneUi.dp(this, 4f)); gp.gravity = Gravity.CENTER_HORIZONTAL; gp.topMargin = PhoneUi.dp(this, 8f); card.addView(grabber, gp) }
        val scroll = MaxHeightScrollView(this); val maxHeight = if (landscape) PhoneUi.screenHeight(this) - PhoneUi.dp(this, 32f) else (PhoneUi.screenHeight(this) * 0.82f).toInt(); scroll.setMaxHeight(maxHeight)
        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(scroll, if (landscape) PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f) else PhoneUi.linear(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val cardParams: FrameLayout.LayoutParams = if (landscape) FrameLayout.LayoutParams(PhoneUi.dp(this, 440f), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END).apply { topMargin = PhoneUi.dp(this@PhoneActivity, 12f); bottomMargin = PhoneUi.dp(this@PhoneActivity, 12f); rightMargin = PhoneUi.dp(this@PhoneActivity, 12f) } else FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { leftMargin = PhoneUi.dp(this@PhoneActivity, 16f); rightMargin = PhoneUi.dp(this@PhoneActivity, 16f); bottomMargin = PhoneUi.dp(this@PhoneActivity, 16f) }
        overlay.addView(card, cardParams); rootView.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay.alpha = 0f; overlay.animate().alpha(1f).setDuration(160).start()
        return overlay
    }

    /** Уводит шторку с экрана тем же жестом, каким она появилась. */
    private fun closeSheet(overlay: FrameLayout?) {
        if (overlay == null) return
        overlay.animate().alpha(0f).setDuration(140).withEndAction { rootView.removeView(overlay) }.start()
    }

    /**
     * Звезда в открытой панели сведений: избранное могли переключить на
     * телевизоре, а шторка собирается один раз и сама не перерисовывается.
     */
    private fun refreshInfoStar() {
        if (!infoVisible) return
        infoSheet?.refreshFavourite(data.isFavouriteChannel(infoChannelName))
    }

    /**
     * Снимок панели: всё, что она показывает, посчитано здесь — передачи
     * «сейчас» и «далее» и строки параметров. Шторка не читает ни данных, ни
     * ресурсов: она рисует готовые подписи.
     */
    private fun infoContent(channel: TvApi.Channel): PhoneChannelInfoSheet.Content {
        val now = System.currentTimeMillis()
        val programNow = data.programNow(channel.id, now)
        val programNext = data.programNext(channel.id, now)
        val radio = channel.serviceType.endsWith("AUDIO")
        val status = linkStatus()
        val facts = ArrayList<PhoneChannelInfoSheet.Fact>(5)
        // Параметры, которых у телефона нет, подписаны честно: живые сигнал и
        // дорожки приходят только с телевизора.
        facts.add(PhoneChannelInfoSheet.Fact(getString(R.string.phone_info_signal), getString(R.string.phone_info_signal_value)))
        facts.add(PhoneChannelInfoSheet.Fact(getString(R.string.phone_info_input), getString(R.string.phone_info_input_value)))
        facts.add(PhoneChannelInfoSheet.Fact(getString(R.string.phone_info_tracks), getString(R.string.phone_info_tracks_value)))
        // Строка ДАННЫЕ называет источник и не говорит о копии: слово «кэш»
        // из интерфейса телефона убрано, сохранённый список виден по дате в
        // строке ОБНОВЛЕНО. Поэтому каталог и его копия подписаны одним именем,
        // а «· интернет» стоит только у живого списка.
        val dataRes = when {
            !data.isRealData() -> R.string.phone_info_data_demo
            data.isRefreshFailed() -> R.string.phone_info_data_cache
            else -> R.string.phone_info_data_net
        }
        facts.add(PhoneChannelInfoSheet.Fact(getString(R.string.phone_info_data), getString(dataRes)))
        facts.add(PhoneChannelInfoSheet.Fact(getString(R.string.phone_info_updated),
            if (data.loadedAt() > 0) TvApi.dateTime(data.loadedAt()) else "\u2014"))
        return PhoneChannelInfoSheet.Content(
            number = PhoneText.sanitize(channel.number),
            name = PhoneText.sanitize(channel.name),
            // Вид службы берётся тем же ресурсом, что у карточки эфира: чип
            // панели и чип карточки не могут назвать эфир по-разному.
            service = getString(if (radio) R.string.stage_mode_radio else R.string.stage_mode_tv),
            source = PhoneLinkUi.sourceText(this, status),
            sourceColor = PhoneLinkUi.sourceColor(status),
            favourite = data.isFavouriteChannel(channel.name),
            nowLabel = getString(R.string.info_label_now),
            nowTitle = programNow?.title.let { PhoneText.sanitize(it) },
            nowMeta = programMeta(programNow, now),
            nextLabel = getString(R.string.info_label_next),
            nextTitle = programNext?.title.let { PhoneText.sanitize(it) },
            nextMeta = programMeta(programNext, now),
            facts = facts,
            description = PhoneText.sanitize(channel.description),
            descriptionLabel = getString(R.string.info_label_description),
            footer = getString(R.string.phone_info_footer),
            favouriteAdd = getString(R.string.info_fav_add),
            favouriteRemove = getString(R.string.info_fav_remove)
        )
    }

    /** Строка под названием передачи: время и остаток до конца или до начала. */
    private fun programMeta(program: TvApi.Program?, now: Long): String {
        if (program == null) return ""
        val meta = StringBuilder(PhoneText.timeRange(program))
        val value = PhoneText.countdownValue(this, program, now)
        if (value.isNotEmpty()) {
            meta.append(" \u00B7 ").append(PhoneText.countdownLabel(this, program, now)).append(' ').append(value)
        }
        return meta.toString()
    }

    private fun hideInfo() { if (!infoVisible) return; val overlay = infoOverlay ?: return; infoVisible = false; infoOverlay = null; infoSheet = null; infoChannelName = ""; closeSheet(overlay) }

    // MARK: - Шторка настроек

    private fun showSettings() {
        if (settingsVisible) return
        settingsVisible = true; if (infoVisible) hideInfo()
        val panel = PhoneSettingsPanel(this)
        settingsPanel = panel
        settingsOverlay = openSheet(panel.build()) { hideSettings() }
    }

    private fun hideSettings() {
        if (!settingsVisible) return
        val overlay = settingsOverlay ?: return
        settingsVisible = false; settingsOverlay = null; settingsPanel = null
        closeSheet(overlay)
    }

    /**
     * Перестраивает будильники по избранным передачам и обновляет счётчик в
     * шторке. Зовётся при старте, после загрузки данных, при смене звезды и
     * при переключении настройки.
     */
    private fun syncReminders() {
        armedReminders = PhoneReminders.sync(this, data, settings)
        settingsPanel?.refresh()
    }

    // MARK: - Напоминания и озвучка мобильной версии

    /**
     * Начало избранной передачи, застает телефон на экране: короткое сообщение
     * и голос. Если приложение спало, это же событие уже легло системным
     * уведомлением, и второй раз показывать его незачем.
     */
    override fun onReminder(reminder: ReminderStore.Reminder) {
        showSnack(getString(R.string.phone_fav_started, reminder.title, reminder.channelName))
        announceProgramme(reminder.title)
        syncReminders()
        updateStage()
        refreshFavourites()
    }

    /**
     * Озвучивает название передачи, если включён переключатель «Объявлять
     * голосом». Молчит без движка: о его отсутствии человек уже прочитал в
     * подписи настройки.
     */
    private fun announceProgramme(title: String?) {
        if (title.isNullOrEmpty()) return
        if (settings?.voiceAnnounceEnabled() != true) return
        VoiceAnnouncer.get(this).announce(getString(R.string.voice_program_starts, title))
    }

    override fun panelContext(): Context = this
    override fun panelLandscape(): Boolean = landscape
    override fun panelSidePadding(): Int = contentSidePadding()
    override fun remindersOn(): Boolean = settings?.remindersEnabled() ?: true
    override fun voiceOn(): Boolean = settings?.voiceAnnounceEnabled() ?: false
    override fun voiceEnginePresent(): Boolean = VoiceAnnouncer.hasEngine(this)
    override fun voiceBlocked(): Boolean = !VoiceAnnouncer.engineAvailable(this)
    override fun notificationsAllowed(): Boolean = ReminderNotifier.allowed(this)
    override fun notificationPermissionMissing(): Boolean = ReminderNotifier.needsPermission(this)
    override fun exactAlarmsAllowed(): Boolean = ReminderScheduler.exactAllowed(this)
    override fun plannedAirings(): Int = armedReminders
    override fun showMessage(text: String) { showSnack(text) }
    override fun closePanel() { hideSettings() }

    /**
     * Проба голоса по кнопке шторки: идёт через тот же движок и ту же очередь,
     * что и объявления, поэтому прежняя проба вытесняется, а не накладывается и
     * не попадает в очередь дублем. Отдельного движка под проверку не заводим.
     */
    override fun speakSample() {
        VoiceAnnouncer.get(this).announceTest(getString(R.string.voice_probe_phrase))
    }

    /**
     * Переключает напоминания. Включение без системного права настройку не
     * сохраняет: иначе человек решит, что телефон будет будить, а он молчит.
     * Право спрашивается один раз, и ответ система запоминает.
     */
    override fun setRemindersOn(value: Boolean) {
        val store = settings ?: return
        if (!value) {
            store.setRemindersEnabled(false)
            syncReminders()
            showMessage(getString(R.string.phone_reminders_off))
            return
        }
        if (ReminderNotifier.needsPermission(this)) {
            requestPermissions(arrayOf(ReminderNotifier.permissionName()), REQ_POST_NOTIFICATIONS)
            settingsPanel?.refresh()
            return
        }
        if (!ReminderNotifier.allowed(this)) {
            showMessage(getString(R.string.phone_reminders_blocked))
            settingsPanel?.refresh()
            return
        }
        store.setRemindersEnabled(true)
        syncReminders()
        showMessage(getString(R.string.phone_reminders_on, armedReminders))
    }

    /**
     * Переключает озвучивание и применяет сразу: при включении движок тут же
     * произносит короткую фразу, поэтому результат слышно, не дожидаясь
     * начала передачи. Без движка включение честно не происходит.
     */
    override fun setVoiceOn(value: Boolean) {
        val store = settings ?: return
        // Включение без отвечающего движка настройку не сохраняет: иначе человек
        // решит, что телефон будет говорить, а он молчит.
        if (value && !VoiceAnnouncer.engineAvailable(this)) {
            showMessage(getString(R.string.settings_voice_chip_no_engine))
            settingsPanel?.refresh()
            return
        }
        store.setVoiceAnnounceEnabled(value)
        val announcer = VoiceAnnouncer.get(this)
        if (value) {
            announcer.warmUp()
            // Проба, а не объявление: переключатель нажал человек сам, и голос
            // должен прозвучать сейчас, а не встать в очередь за передачей.
            announcer.announceTest(getString(R.string.voice_sample_on))
        } else {
            announcer.stop()
        }
        showMessage(getString(
            if (value) R.string.settings_voice_chip_on else R.string.settings_voice_chip_off
        ))
        settingsPanel?.refresh()
    }

    /** Системные настройки уведомлений приложения: там канал мог быть выключен. */
    override fun openNotificationSettings() {
        val intent = if (Build.VERSION.SDK_INT >= 26) {
            Intent("android.settings.APP_NOTIFICATION_SETTINGS")
                .putExtra("android.provider.extra.APP_PACKAGE", packageName)
        } else {
            Intent("android.settings.APPLICATION_DETAILS_SETTINGS")
                .setData(Uri.fromParts("package", packageName, null))
        }
        openSystemScreen(intent, getString(R.string.phone_settings_unavailable))
    }

    /**
     * Системный экран точных будильников приложения: без этого права будильник
     * становится неточным, и начало передачи приходит с запозданием.
     *
     * Экран открывается для текущей сборки: одно действие само по себе даёт
     * список всех приложений, а имя пакета подтверждается data URI
     * [PhoneSystemState.exactAlarmLink]. Идентификатор не зашит константой —
     * сборки семейства разные (`…livetv.tv`, `…livetv.mobile`, `…livetv`,
     * `…livetv.debug`), и своей сборке адрес даёт только сам процесс.
     */
    override fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < 31) {
            // До Android 12 право выдаётся установкой — идти некуда.
            showMessage(getString(R.string.phone_settings_unavailable))
            return
        }
        val app = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            .setData(Uri.parse(PhoneSystemState.exactAlarmLink(packageName)))
            .putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
        if (startSystemScreen(app)) {
            return
        }
        // Прошивка не знает адреса приложения: ведём в общий список, где себя
        // можно найти руками. Это по-прежнему переход, а не молчаливый возврат.
        if (startSystemScreen(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
            )) {
            return
        }
        showMessage(getString(R.string.phone_settings_unavailable))
    }

    /** Системный экран голосового движка: там выбирается TTS и качаются данные. */
    override fun openVoiceSettings() {
        val speech = Intent(PhoneSystemState.speechSettingsAction())
        if (speech.resolveActivity(packageManager) != null) {
            openSystemScreen(speech, getString(R.string.phone_settings_unavailable))
            return
        }
        // Экрана TTS на этой прошивке нет: ведём хотя бы в сведения о приложении,
        // где на большинстве устройств лежит путь к языку и вводу.
        openSystemScreen(
            Intent("android.settings.APPLICATION_DETAILS_SETTINGS")
                .setData(Uri.fromParts("package", packageName, null)),
            getString(R.string.phone_settings_unavailable)
        )
    }

    /**
     * Открытие системного экрана наружу. Отказ не роняет шторку: часть прошивок
     * не даёт прямой доступ к экрану будильников или TTS, и человек получает
     * честное сообщение, а не молчаливый возврат на тот же экран.
     */
    private fun openSystemScreen(intent: Intent, failureMessage: String) {
        if (!startSystemScreen(intent)) {
            showMessage(failureMessage)
        }
    }

    /**
     * Попытка открыть системный экран без сообщения зрителю: у перехода может
     * быть запасной адрес, и сообщение об отказе тогда не нужно — важно лишь,
     * открылось ли что-нибудь. Отказ прошивки пишется в журнал и возвращает false.
     */
    private fun startSystemScreen(intent: Intent): Boolean {
        try {
            startActivity(intent)
            return true
        } catch (e: Throwable) {
            Log.w(TAG, "системный экран не открылся: ${e.message}")
            return false
        }
    }

    /**
     * Подписка на системный выбор голосового движка: живёт, пока экран виден.
     * Право уведомлений и точных будильников система не отдаёт наблюдать, они
     * переснимаются в [refreshSystemLimits] при возврате к приложению.
     */
    private fun startSystemWatcher() {
        val watcher = systemWatcher ?: PhoneSystemWatcher(this, handler) {
            refreshSystemLimits()
        }.also { systemWatcher = it }
        watcher.start()
    }

    /**
     * Пересъём системных ограничений: движок, права и будильники перечитываются,
     * шторка показывает или убирает свои переходы, а будильники переставляются,
     * если право на точный возврат дали только что. Ничего не опрашивается по
     * таймеру: зовём при возврате на экран и по изменению выбора движка.
     */
    private fun refreshSystemLimits() {
        VoiceAnnouncer.recheckEngine(this)
        if (settings?.voiceAnnounceEnabled() == true && VoiceAnnouncer.engineAvailable(this)) {
            VoiceAnnouncer.get(this).warmUp()
        }
        val exact = ReminderScheduler.exactAllowed(this)
        val known = exactAlarmsAllowed
        exactAlarmsAllowed = exact
        if (known != null && known != exact) {
            // План напоминаний при смене одного права не меняется, поэтому
            // sync() промолчит, а записи останутся в прежнем окне доставки:
            // переставляем их сами, иначе выданное право не действует до
            // перезапуска приложения.
            PhoneReminders.rearm(this)
            armedReminders = PhoneReminders.armedCount(this)
            Log.i(TAG, "право точных будильников: $known → $exact, будильники переставлены ($armedReminders)")
            settingsPanel?.refresh()
            return
        }
        val before = armedReminders
        syncReminders()
        if (before != armedReminders) {
            Log.i(TAG, "Будильники переставлены после изменения прав: $before → $armedReminders")
        }
        settingsPanel?.refresh()
    }

    // MARK: - Экран «О программе»

    private fun openAbout() {
        if (aboutPanel == null) { aboutPanel = AboutPanel(this, this, true); rootView.addView(aboutPanel!!.view(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        aboutVisible = true; if (aboutPanel!!.isOpen()) return; if (infoVisible) hideInfo(); if (settingsVisible) hideSettings(); aboutPanel!!.open()
    }

    override fun closeAbout() { aboutVisible = false; aboutPanel?.close() }
    override fun setGameMode(active: Boolean) { gameModeActive = active }

    override fun createGameShortcut() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) { showSnack(getString(R.string.game_shortcut_unsupported)); return }
        val shortcuts = getSystemService(ShortcutManager::class.java) ?: run { showSnack(getString(R.string.game_shortcut_unsupported)); return }
        val intent = Intent(this, PhoneActivity::class.java).setAction(MainActivity.ACTION_GAME).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_GAME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val shortcut = ShortcutInfo.Builder(this, GAME_SHORTCUT_ID).setShortLabel(getString(R.string.game_shortcut_label)).setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher)).setIntent(intent).build()
        try { shortcuts.setDynamicShortcuts(listOf(shortcut)) } catch (_: Throwable) {}
        var requested = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) { try { requested = shortcuts.isRequestPinShortcutSupported; if (requested) shortcuts.requestPinShortcut(shortcut, null) } catch (_: Throwable) { requested = false } }
        showSnack(getString(if (requested) R.string.game_shortcut_requested else R.string.game_shortcut_unsupported))
    }

    // MARK: - Сообщения и клавиатура

    private fun showSnack(text: String?) {
        if (TextUtils.isEmpty(text)) return; var view = snackView
        if (view == null) { view = TextView(this).apply { setTextColor(PhoneUi.INK); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); gravity = Gravity.CENTER; background = PhoneUi.rounded(this@PhoneActivity, UiTheme.Surface.snack, 14f); setPadding(PhoneUi.dp(this@PhoneActivity, 16f), PhoneUi.dp(this@PhoneActivity, 10f), PhoneUi.dp(this@PhoneActivity, 16f), PhoneUi.dp(this@PhoneActivity, 10f)); elevation = PhoneUi.dp(this@PhoneActivity, 8f).toFloat() }; snackView = view }
        view!!.text = text
        if (view.parent == null) { val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL); params.bottomMargin = PhoneUi.dp(this, if (landscape) 18f else 78f); params.leftMargin = PhoneUi.dp(this, 24f); params.rightMargin = PhoneUi.dp(this, 24f); rootView.addView(view, params) }
        rootView.bringChildToFront(view); view.alpha = 0f; view.visibility = View.VISIBLE; view.animate().alpha(1f).setDuration(160).start(); snackVisible = true; handler.removeCallbacks(hideSnackRunnable); handler.postDelayed(hideSnackRunnable, SNACK_MS)
    }

    private fun hideSnack() { if (!snackVisible) return; val view = snackView ?: return; snackVisible = false; view.animate().alpha(0f).setDuration(180).withEndAction { view.visibility = View.GONE }.start() }
    private fun hideKeyboard() { val focus = currentFocus ?: return; val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager; manager?.hideSoftInputFromWindow(focus.windowToken, 0); focus.clearFocus() }
}