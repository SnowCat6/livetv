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
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.media.tv.TvRecordingClient
import android.media.tv.TvRecordingClient.RecordingCallback
import android.media.tv.TvTrackInfo
import android.net.ConnectivityManager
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
 * Альтернативный Live TV: старт СРАЗУ на текущем канале, без верхней строки.
 * 
 * 
 * Экран эфира остаётся чистым. OK открывает «Программу передач» текущего
 * канала: современная карточка с временем, названиями, описанием, отметкой
 * «Сейчас» и полосой хода передачи; ↑↓ — прокрутка, OK/BACK — закрыть.
 * INFO открывает нижнюю панель подробностей о канале (номер, служба, сигнал,
 * дорожки, звук, вход, EPG).
 * 
 * 
 * Список каналов открывается кнопкой эфира/списка на пульте
 * (`GUIDE`, `TV_CONTENTS_MENU`, `MENU`, красная): компактные
 * строки на полупрозрачной панели, ↑↓ — выбор, OK — смотреть, BACK — закрыть.
 * 
 * 
 * Кнопки пульта: CH±/DPAD ↑↓ без списка переключают канал по порядку, цифры —
 * прямой переход по номеру, `LAST_CHANNEL` — предыдущий канал, зелёная —
 * избранное (★), синяя — фильтр «только избранные» в списке, жёлтая — следующая
 * аудиодорожка, `CAPTIONS` — субтитры.
 * 
 * 
 * BACK только закрывает ВЕРХНЕЕ окно (программа передач, список, панель
 * подробностей, дальше — любые новые окна) и НЕ выходит из приложения: выход —
 * отдельная кнопка EXIT на пульте либо системная HOME. Аудиоканалы (цифровое
 * радио) вместо чёрного кадра показывают векторную визуализацию звука с
 * программой из EPG.
 * 
 * 
 * Провайдер TIF не спрашивается на потоке интерфейса: каналы и программа
 * передач живут в общем кэше процесса ([LiveCache]), подписка на который
 * обновляет только видимые части. Программа всех тюнерных каналов читается в
 * фоне сразу после старта, снимок кэша поднимается с диска до первого запроса,
 * строки программы строятся пачками, а содержимое и раскладка диалогов
 * готовятся СКРЫТО. Поэтому фон окна показывается сразу, тяжёлая сборка идёт
 * на нём, а OK/INFO/←/→ открывают готовые панели — даже при медленном
 * провайдере.
 * 
 * 
 * Первый РЕАЛЬНЫЙ кадр и реальный звук публичным API не наблюдаемы (видео идёт
 * sideband-слоем, звук — мимо AudioFlinger), поэтому экран при переключении
 * видеоканала гаснет сразу после объявления сигнала: короткое удержание и
 * быстрое затухание ([.SWITCH_HOLD_MS], подстраивается ключом
 * `livetv_switch_hold_ms`), чтобы не закрывать пришедшее изображение.
 * 
 * 
 * Канал переключается сразу, без паузы на звук: старый звук глушится в
 * момент настройки, новый появляется плавно — громкость относительной ТВ-сессии
 * нарастает за полсекунды, когда тюнер объявит сигнал. Системная громкость
 * ([AudioManager.STREAM_MUSIC]) не меняется.
 * 
 * 
 * Работает обычным приложением рядом с заводским
 * `com.mediatek.wwtv.tvcenter`; `TvView.tune(тюнер, null)` не
 * вызывается (вендорский NPE `TunerInputService.onTimeShiftPlay`).
 * 
 * 
 * Автор: SnowCat.
 */
class MainActivity : Activity(), SettingsPanel.Host, DiagnosticsPanel.Host, EpgGridView.Host,
    RightSettingsView.Host, AboutPanel.Host,
    LinkQrPanel.Host, FavouriteGroupsPanel.Host, AccessibilityPanel.Host,
    Favourites.Listener {
    internal var liveBox: FrameLayout? = null

    /** Вторая панель мультивью (HW1); скрыта вне режима.  */
    internal var multiBox: FrameLayout? = null
    internal var shadowBox: FrameLayout? = null
    internal var shadowLive: LiveTv? = null
    internal var shadowChannel: TvApi.Channel? = null
    internal var crossfadePending = false
    internal var crossfadeRampRunning = false
    internal var shadowPrewarmAttempts = 0
    internal var multiPrimaryLabel: TextView? = null
    internal var multiSecondaryLabel: TextView? = null
    internal var multiLive: LiveTv? = null
    internal var multiChannel: TvApi.Channel? = null
    internal var multiViewOpen = false
    internal var multiAudioSecondary = false

    /**
     * Корень окна: фон. Живёт с первого кадра, поэтому фон стартового окна
     * системы и первого кадра приложения — один и тот же drawable.
     */
    internal var windowRoot: FrameLayout? = null

    /** Корень окна: панели диалогов добавляются в него после первого кадра.  */
    internal var rootView: FrameLayout? = null

    /** Первый кадр окна уже нарисован: можно занимать поток сборкой интерфейса.  */
    internal var firstFrameDrawn = false

    /** Интерфейс и контроллер собраны: клавиши и onResume работают как обычно.  */
    internal var booted = false

    /** Показан экран «настраиваю канал»: до первого канала его нельзя прятать.  */
    internal var startupLoading = false

    /**
     * Первое видео после запуска или возврата в окно: экран канала ждёт не
     * раннего `onVideoAvailable`, а готовности потока
     * ([LiveTv.videoSettled]). Позже, при переключении каналов, на
     * слое уже есть кадр, и ждать нечего.
     */
    internal var firstVideoWarmup = true

    /**
     * Экран канала держится, пока тюнер не описал поток ([LiveTv.videoSettled]).
     *
     * Причина не косметическая: `onVideoAvailable` приходит раньше настоящего
     * кадра, и если убрать плашку сразу, зритель получает пустой аппаратный слой
     * — тот самый чёрный экран вместо канала. Флаг ставится на каждой настройке
     * ([beginChannelSwitch]) и снимается первым описанием потока либо сторожем
     * [stageStreamWaitTimeout].
     */
    internal var stageStreamWait = false

    /** Сторож ожидания потока уже поставлен для текущей настройки.  */
    internal var stageStreamWaitPosted = false

    /** Канал, настроенный по сохранённому URI до чтения списка TvProvider.  */
    internal var lastTuneChannelId = -1L

    internal var deferredPanelsPosted = false
    internal var panelsBuilt = false

    /** Фоновая загрузка уже пошла: картинка на экране или истёк срок.  */
    internal var afterPictureStarted = false

    /** Чтение списка каналов уже заказано: вторую ветку загрузки не готовим.  */
    internal var startupLoadRequested = false

    /**
     * Список каналов прочитан у провайдера в этом процессе. До этого экран
     * живёт снимком с диска, и снимок не имеет права объявлять «каналов нет»:
     * кэш мог остаться от запуска, когда провайдер отвечал пусто, а свежее
     * чтение идёт сразу после картинки и всё исправит.
     */
    internal var channelsFromProvider = false

    /**
     * Повтор чтения списка уже был. Провайдер иногда отвечает на запуске
     * только чужими строками (вход тюнера ещё не перечислился), и один повтор
     * возвращает полный список; второй повтор при пустом ответе смысла не имеет.
     */
    internal var channelsRetried = false

    /** Шаг фоновой сборки панелей 0..PANEL_WARM_STEPS-1.  */
    internal var panelWarmStep = 0
    internal var panelWarmStartedAt: Long = 0
    internal var panelWarmMaxStepMs: Long = 0
    internal var stageView: ChannelStageView? = null

    /** Последний известный сбой сигнала текущего канала: красная цифра/метка. */
    internal var currentSignalError = false
    internal val signalErrorChannels = HashSet<Long>()

    /**
     * Идёт полёт игры: клавиши каналов и телефонный пульт не обслуживаются.
     * Эфир при этом не глушится — диалог занимает часть экрана, канал идёт.
     */
    internal var gameModeActive = false

    /** Отдельный фокус игрового аудиоканала; телевизор отдаёт его на полёт. */
    private var gameFocusRequest: Any? = null
    private var gameFocusListener: AudioManager.OnAudioFocusChangeListener? = null


    /** Стартовый экран «О программе»: за окно диалога не выходим.  */
    internal var gameBootPriority = false

    /** Видимость liveBox до полёта: куда её вернуть после игры. */
    internal var liveBoxBeforeFlight = View.VISIBLE
    internal var stageShown = false
    internal var stageVideoMode = false

    /**
     * На главном экране показана причина, а не канал: нет тюнера, нет каналов
     * или нет доступа к списку. Пока флаг стоит, обычный путь канала экран не
     * перерисовывает и не скрывает — иначе пустой фон вернулся бы поверх
     * объяснения.
     */
    internal var stageProblemShown = false

    /** Какой именно экран проблемы показан: [PROBLEM_NO_TUNER] и соседние. */
    internal var stageProblemKind = 0

    /**
     * Стенд съёмки скриншотов: подмена каналов, программы и картинки эфира.
     * Живёт только в отладочной сборке и только по аргументу запуска
     * `--es livetv_open shoot`; в остальных случаях здесь null, и каждая
     * развилка на него проходит мимо.
     */
    internal var shootStand: ShootStand? = null

    /** Начало текущего ожидания или сбоя сигнала для строки состояния.  */
    internal var stageSignalSince = 0L

    /** Секундный тик строки состояния, пока экран канала показывает сбой.  */
    internal var stageNotePosted = false

    internal var stageHideScheduled = false
    internal var messageView: TextView? = null
    internal var chipView: TextView? = null
    internal var listPanel: FrameLayout? = null
    internal var listView: ListView? = null
    internal var listAdapter: ChannelAdapter? = null
    internal var listCount: TextView? = null
    internal var listEmpty: TextView? = null
    internal var listTabAll: FilterTab? = null
    internal var listTabFavorites: FilterTab? = null
    internal var favouriteProgramRows: LinearLayout? = null
    internal var favouriteProgramsPanel: FrameLayout? = null
    internal var favouriteProgramsScroll: ScrollView? = null
    internal var favouriteProgramsOpen = false
    internal var rightTabPrograms: TextView? = null
    internal var rightTabSettings: TextView? = null
    internal var rightTabProgramsBar: View? = null
    internal var rightTabSettingsBar: View? = null
    internal var rightProgramsContent: LinearLayout? = null
    internal var rightSettingsContainer: FrameLayout? = null
    internal var rightSettingsView: RightSettingsView? = null
    internal var rightTab = 0
    internal var returnToRightSettings = false
    internal var returnToSettingsAfterDiagnostics = false

    /** Правая панель скрыта диалогом и вернётся после его закрытия.  */
    internal var returnToRightSettingsAfterQr = false
    internal var returnToSettingsAfterQr = false
    internal var returnToSettingsReturnRightAfterQr = false
    internal var returnToRightSettingsAfterAbout = false
    internal var returnToRightSettingsAfterGroups = false
    internal var returnToSettingsAfterGroups = false
    internal var returnToSettingsReturnRightAfterGroups = false
    internal var returnToSettingsAfterAccessibility = false
    internal var returnToRightSettingsAfterAccessibility = false
    internal var returnToSettingsReturnRightAfterAccessibility = false

    /** Диагностика открыта из доступности: BACK возвращает в неё, а не в эфир. */
    internal var returnToAccessibilityAfterDiagnostics = false
    /** Стек возврата доступности, сохранённый на время диагностики. */
    internal var accessibilityReturnSettingsAfterDiagnostics = false
    internal var accessibilityReturnRightAfterDiagnostics = false
    internal var accessibilitySettingsReturnRightAfterDiagnostics = false
    internal val favouritePanelItems: MutableList<FavouriteProgramItem> =
        ArrayList<FavouriteProgramItem>()
    internal val favouritePanelRowViews: MutableList<View?> = ArrayList<View?>()
    internal var favouritePanelAddView: View? = null
    internal var favouritePanelSelected = 0
    internal var favouritePanelUserNavigated = false

    /** В избранном поменяли звезду: строки панели не пересобираем до закрытия.  */
    internal var favouritePanelPendingRefresh = false

    internal var infoPlate: LinearLayout? = null
    internal var infoBody: LinearLayout? = null
    internal var infoNumber: TextView? = null
    internal var infoName: TextView? = null
    internal var infoSub: TextView? = null
    internal var infoLiveChip: TextView? = null
    internal var infoFavChip: TextView? = null
    internal var infoPipChip: TextView? = null
    /** Контекстное действие «перенастроить канал» против расхождения звука и картинки.  */
    internal var infoResyncChip: TextView? = null

    /** Панель информации была открыта до входа в PiP и вернётся после выхода.  */
    internal var pipReopenInfo = false

    /** Канал и версия программы, для которых содержимое панели уже построено.  */
    internal var infoBuiltChannelId = -1L
    internal var infoBuiltEpgAt = -1L

    internal var schedulePanel: FrameLayout? = null
    internal val scheduleScroll: ScrollView? = null
    internal val scheduleRows: LinearLayout? = null
    internal var scheduleName: TextView? = null
    internal var scheduleClock: TextView? = null
    internal var scheduleOpen = false
    internal var scheduleFilter: Int = SCHEDULE_FILTER_GRID
    internal val scheduleTabAll: FilterTab? = null
    internal val scheduleTabCurrent: FilterTab? = null
    internal val scheduleTabGrid: FilterTab? = null
    internal var scheduleHint: TextView? = null
    /**
     * Полное название выбранной передачи под заголовком диалога программы:
     * в блок сетки длинное название целиком не помещается, и здесь оно
     * читается без обрезки.
     */
    internal var scheduleProgramTitle: TextView? = null
    internal var epgGrid: EpgGridView? = null
    internal val schedulePrograms: MutableList<Program> = ArrayList<Program>()

    /** Индекс канала в [.channels] для каждой строки режима «все каналы».  */
    internal val scheduleChannelIndexes: MutableList<Int?> = ArrayList<Int?>()
    internal val scheduleRowViews: MutableList<View> = ArrayList<View>()
    internal val scheduleRowPast: MutableList<Boolean?> = ArrayList<Boolean?>()
    internal var scheduleSelected = -1

    /** Настройки и диагностика — отдельные экраны поверх эфира.  */
    internal var settingsPanel: SettingsPanel? = null
    internal var accessibilityPanel: AccessibilityPanel? = null
    internal var aboutPanel: AboutPanel? = null
    internal var linkQrPanel: LinkQrPanel? = null
    internal var favouriteGroupsPanel: FavouriteGroupsPanel? = null
    internal var diagnosticsPanel: DiagnosticsPanel? = null
    internal var reminderListener: ReminderBus.Listener? = null
    internal val listSettingsEntry: TextView? = null

    /** Сервер связки с телефоном: поднимается при включённой настройке и живёт, пока экран активен. */
    internal var linkServer: TvLinkServer? = null

    /**
     * Адрес, на котором связка реально слушает. Нужен, чтобы заметить смену
     * адреса сети: сервер привязан к одному адресу, и без перепривязки
     * сопряжённый телефон остался бы стучаться в прежний.
     */
    internal var linkBoundAddress = ""

    /** Слушатель сети: поднимает связку, когда адрес появился уже после старта экрана. */
    internal var linkNetworkCallback: ConnectivityManager.NetworkCallback? = null

    /** Момент последней попытки поднять связку: по нему склеены частые повторы. */
    internal var linkAddressRetryAt = 0L

    internal var linkEnabled = false
    internal var linkPort = 8765
    internal var linkToken = "livetv-debug"

    /** Диалог открыт заново: при построении строк выбрать текущую передачу.  */
    internal var scheduleSelectCurrentPending = false

    /** Версия программы, по которой строки уже построены: повторное открытие мгновенно.  */
    internal var scheduleRenderedChannelId = -1L
    internal var scheduleRenderedFetchedAt = -1L
    internal val scheduleQueue: MutableList<Program> = ArrayList<Program>()

    /** Очередь индексов каналов для режима «все каналы».  */
    internal val scheduleChannelQueue: MutableList<Int> = ArrayList<Int>()

    /** true — строятся строки каналов, false — строки передач текущего канала.  */
    internal var scheduleQueueAllMode = false

    /** Готовые строки ждут ОДНОГО добавления: по одной в живом списке — дорого.  */
    internal val scheduleReadyRows: MutableList<View?> = ArrayList<View?>()
    internal var scheduleQueueIndex = 0
    internal var scheduleQueueNowMs: Long = 0
    internal var scheduleQueueCurrent = -1
    internal var scheduleQueueSelect = -1
    internal var scheduleQueueChannelId = -1L
    internal var scheduleQueueFetchedAt = -1L
    internal var scheduleRenderStartedAt: Long = 0
    internal var scheduleBatchQueued = false

    /** Строки «Все каналы» построены целиком: открытие не перестраивает список.  */
    internal var scheduleAllBuilt = false

    /** Текущий канал, для которого расставлены отметки «сейчас» в строках.  */
    internal var scheduleBuiltCurrentIndex = -1

    /** Строки строятся пачками прямо сейчас (панель может быть ещё скрыта).  */
    internal var scheduleRowsRendering = false

    /** Панели уже измерены в скрытом состоянии: первый показ не считает раскладку.  */
    internal var infoPrewarmed = false
    internal var schedulePrewarmed = false
    internal var listPrewarmed = false
    internal var favouritePrewarmed = false

    /** Когда правая панель собрана: повторное открытие не сканирует каналы.  */
    internal var favouritePanelBuiltAt: Long = 0

    /** Фоновый прогрев программы всех каналов уже заказан.  */
    internal var bulkPrefetchRequested = false

    /** После первой волны прогрева нужно один раз измерить скрытые панели.  */
    internal var startupPrewarmPending = false

    internal var cache: LiveCache? = null
    internal var cacheSubscribed = false

    /** Активность уже уничтожена: фоновые ответы не должны трогать виды.  */
    internal var destroyed = false

    internal var live: LiveTv? = null
    internal var bootStartedAt: Long = 0

    /** Снимки общего кэша: обновляются подпиской, а не собственным чтением.  */
    internal var channels: MutableList<TvApi.Channel> = ArrayList<TvApi.Channel>()
    internal var tunerIndexes: MutableList<Int> = ArrayList<Int>()

    /** Тюнерные каналы в пользовательском порядке, без скрытых.  */
    internal val navigationIndexes: MutableList<Int?> = ArrayList<Int?>()
    internal var tunerInputIds: MutableSet<String?> = HashSet<String?>()
    val listIndexes: MutableList<Int?> = ArrayList<Int?>()
    internal var settings: SettingsStore? = null
    /**
     * Избранное: личные отметки каналов и передач, состав и активность групп.
     * Владелец один — [Favourites]; читать лениво, до первого канала загрузка
     * избранного старту не задерживает.
     */
    internal var favourites: Favourites? = null

    // Уже обработанные показы избранных передач живут не здесь, а на диске — в
    // реестре `ReminderStore.shownShowings()` по правилу `ReminderOnce`. Память
    // процесса теряла ответ при каждом перезапуске, а вендорская прошивка снимает
    // приложение из фона, и идущая передача предлагалась бы заново после каждого
    // такого снятия.

    /**
     * Канал, на который зовёт видимая плашка о начале передачи (−1 — предложения
     * нет). Пока плашка на экране, OK на главном экране настраивает именно его.
     */
    internal var favouriteOfferIndex = -1

    internal var favouriteCheckRunning = false

    /** Частые события тюнера обновляют экран и панель не чаще одного раза в кадр/300 мс.  */
    internal var stageUpdatePosted = false
    internal var infoRefreshPosted = false

    /** Подпись уже показанного экрана канала: одинаковое содержимое не перерисовывается.  */
    internal var stageContentVideo = false
    internal var stageContentName = ""
    internal var stageContentNow = ""
    internal var stageContentNext = ""
    internal var stageContentNote = ""
    internal var stageContentError = false
    var currentIndex: Int = -1
    internal var prevIndex = -1

    /** Плавное нарастание громкости канала после переключения.  */
    internal var fader: ChannelFader? = null
    internal var debugAudioFadeMs = SWITCH_AUDIO_FADE_MS.toInt()

    internal var listOpen = false
    var listSelected: Int = 0
    internal var favouritesOnly = false

    /** Убрали канал из избранного, но строка остаётся до переключения канала.  */
    internal var favouritesPendingRefresh = false

    internal var infoVisible = false
    internal var sessionSuspended = false

    /** Что просили открыть при запуске (см. [.EXTRA_OPEN]); ждёт сборки.  */
    internal var pendingOpen: String? = null

    /**
     * Android 5.x: вход, на который настраиваемся напрямую, без списка каналов
     * (TvProvider там не отдаёт чужие записи). Пусто — режим не включён.
     */
    internal var blindInputId: String? = null

    /** Кэш доступности списка каналов: Settings читаем один раз, не на каждую клавишу.  */
    internal var listingsAvailable: Boolean? = null

    /**
     * Значения диагностических ключей. Settings.Global — это binder-вызов, поэтому
     * главный поток читает только эти поля, а перечитывает их фоновый поток.
     */
    internal var debugFlagsActive = false
    internal var debugForceAudioStage = false

    /**
     * Кроссфейд — только отладочный эксперимент. На опорном ТВ вторая сессия
     * HW1 после переключения ломает следующую перестройку HW0, поэтому в
     * магазинной сборке тень не поднимается; включить можно ключом
     * `livetv_crossfade` в debuggable-сборке.
     */
    internal var debugCrossfadeEnabled = false
    internal var debugSwitchHoldMs: Long = SWITCH_HOLD_MS
    internal var debugStageSnapshotNonce = 0
    internal var debugUiSnapshotNonce = 0
    internal var debugRecordProbeNonce = 0
    internal var lastRecordProbeNonce = 0
    internal var debugTimeshiftProbeNonce = 0
    internal var lastTimeshiftProbeNonce = 0
    internal var debugVoiceProbeNonce = 0
    internal var lastVoiceProbeNonce = 0
    internal var recordProbeClient: TvRecordingClient? = null
    internal var recordProbeRunning = false
    internal var debugMultiProbeNonce = 0
    internal var lastMultiProbeNonce = 0
    internal var multiProbeLive: LiveTv? = null
    internal var multiProbeBox: FrameLayout? = null
    internal var lastSnapshotNonce = 0
    internal var lastUiSnapshotNonce = 0

    /** Фоновые читатели TIF/EPG: интерфейс не ждёт провайдера.  */
    internal val worker: ExecutorService = Executors.newFixedThreadPool(
        max(2, min(4, Runtime.getRuntime().availableProcessors()))
    )

    /**
     * Вспомогательный поток для редких задач, которым не место на главном:
     * чтение диагностических ключей, запись снимков, разбор избранных передач.
     * Отдельный от [.worker], чтобы прогрев EPG не задерживал их.
     */
    internal val aux: ExecutorService = Executors.newSingleThreadExecutor()
    internal var channelsLoading = false

    /** Список попросили до прихода каналов: откроем сразу, как они доедут.  */
    internal var listRequested = false
    internal var epgKnown = false
    internal var epgNow = ""
    internal var epgNext = ""

    internal val handler = Handler(Looper.getMainLooper())
    internal val digits = StringBuilder()

    internal val hideMessage: Runnable = object : Runnable {
        override fun run() {
            if (messageView != null) {
                messageView!!.setVisibility(View.GONE)
            }
        }
    }
    internal val hideChip: Runnable = object : Runnable {
        override fun run() {
            if (chipView != null) {
                chipView!!.setVisibility(View.GONE)
            }
        }
    }
    internal val applyDigits: Runnable = object : Runnable {
        override fun run() {
            val typed = digits.toString()
            digits.setLength(0)
            if (!typed.isEmpty()) {
                jumpToNumber(typed)
            }
        }
    }

    /**
     * Страховка фоновой загрузки: если экран подготовки так и не был скрыт
     * (тюнер молчит, нет сигнала), панели и остальное собираются всё равно.
     */
    internal val backgroundDeadline: Runnable = object : Runnable {
        override fun run() {
            startBackgroundAfterPicture()
        }
    }

    /**
     * Зажатое OK, для которого ещё не выбрано действие.
     *
     * Единое правило пульта: короткое OK выполняет обычное действие экрана,
     * а нажатие дольше [OK_LONG_PRESS_MS] становится нажатием клавиши Favorite
     * (зелёная / BOOKMARK / ★). Поэтому обычное действие по OK откладывается до
     * отдачи кнопки, а долгое нажатие проводится через тот же маршрутизатор, что
     * и настоящая клавиша избранного.
     */
    internal var okHoldDown: KeyEvent? = null

    /** Долгое OK уже отработало как Favorite: его отдачу показывать не нужно.  */
    internal var okHoldFavoriteFired = false

    /** Текущее нажатие OK принадлежит приложению (его DOWN перехвачен здесь).  */
    internal var okHoldOwned = false

    internal val okLongPress: Runnable = object : Runnable {
        override fun run() {
            val down = okHoldDown ?: return
            this@MainActivity.fireOkFavorite(down)
        }
    }

    /**
     * Страховка нарастания: если тюнер не объявил ни дорожек, ни видеосигнала,
     * звук всё равно возвращается — молчащий канал хуже отсутствия плавности.
     */
    internal val fadeInFallback: Runnable = object : Runnable {
        override fun run() {
            if (fader == null || fader!!.isHeld() || !fader!!.isAwaitingIn()) {
                return
            }
            Log.i(TAG, "звук: сигнал не объявлен — возвращаю громкость по таймауту")
            fader!!.fadeIn()
        }
    }

    /**
     * Раз в минуту освежает программу текущего канала в фоне. Работает и при
     * скрытом экране состояния: к открытию INFO/OK данные уже свежие, а
     * подписчики кэша сами обновят видимые части.
     */
    internal val epgTick: Runnable = object : Runnable {
        override fun run() {
            if (sessionSuspended) {
                return
            }
            val channel = currentChannel()
            if (channel != null) {
                requestEpg(channel.id, true)
            }
            if (stageShown) {
                updateChannelStage()
            }
            handler.postDelayed(this, EPG_TTL_MS)
        }
    }

    /** Раз в минуту освежает программу передач, пока она открыта (в фоне).  */
    internal val scheduleTick: Runnable = object : Runnable {
        override fun run() {
            if (!scheduleOpen) {
                return
            }
            val channel = currentChannel()
            if (cache != null) {
                cache!!.requestAllEpg()
            }
            if (epgGrid != null) {
                epgGrid!!.refresh()
            }
            updateScheduleHeader(channel)
            handler.postDelayed(this, EPG_TTL_MS)
        }
    }

    /** Раз в минуту освежает программы в списке каналов, пока он открыт.  */
    internal val listEpgTick: Runnable = object : Runnable {
        override fun run() {
            if (!listOpen) {
                return
            }
            requestListEpg()
            refreshListPrograms.run()
            handler.postDelayed(this, EPG_TTL_MS)
        }
    }

    /** Одна перерисовка видимых строк после пачки доехавших программ.  */
    internal val refreshListPrograms: Runnable = object : Runnable {
        override fun run() {
            if (listOpen && listAdapter != null) {
                // Только видимые строки, на месте: полный notifyDataSetChanged
                // сбрасывал прокрутку в начало, и список «переустанавливался»
                // под курсором каждую пачку программ.
                refreshVisibleListRows()
            }
        }
    }

    /** Раз в минуту освежает правую панель избранных передач, пока она открыта.  */
    internal val favouriteProgramsTick: Runnable = object : Runnable {
        override fun run() {
            if (!favouriteProgramsOpen) {
                return
            }
            requestListEpg()
            refreshFavouriteProgramsPanel()
            handler.postDelayed(this, EPG_TTL_MS)
        }
    }

    /** Одна перерисовка правой панели после пачки доехавших программ.  */
    internal val refreshFavouritePrograms: Runnable = object : Runnable {
        override fun run() {
            if (!panelsBuilt) {
                return
            }
            // Обход всех каналов не должен отбирать кадры у построения
            // программы передач: переносим на следующую паузу.
            if (scheduleRowsRendering) {
                handler.removeCallbacks(this)
                handler.postDelayed(this, 300)
                return
            }
            refreshFavouriteProgramsPanel()
        }
    }

    /** Следит за началом избранных передач и переключает канал.  */
    internal val favouriteWatchTick: Runnable = object : Runnable {
        override fun run() {
            if (sessionSuspended) {
                return
            }
            if (hasProgramFavouritesWatch()) {
                requestListEpg()
                checkFavouritePrograms()
            }
            handler.postDelayed(this, FAVOURITE_CHECK_MS)
        }
    }

    /** Быстрая проверка после доехавшей программы, без ожидания тика.  */
    internal val favouriteCheckNow: Runnable = object : Runnable {
        override fun run() {
            checkFavouritePrograms()
        }
    }

    /** Заранее читает программу соседних каналов: листание становится мгновенным.  */
    internal val prefetchNeighbourEpg: Runnable = object : Runnable {
        override fun run() {
            val previous = neighbourTunerIndex(-1)
            if (previous >= 0) {
                requestEpg(channels.get(previous).id, false)
            }
            val next = neighbourTunerIndex(+1)
            if (next >= 0 && next != previous) {
                requestEpg(channels.get(next).id, false)
            }
        }
    }

    /** Очередная пачка строк программы передач; следующая — следующим кадром.  */
    internal val scheduleBatchTick: Runnable = object : Runnable {
        override fun run() {
            scheduleBatchQueued = false
            buildScheduleBatch()
        }
    }

    /**
     * Заранее строит строки программы передач текущего канала (панель скрыта):
     * первое открытие OK тогда не строит список, а только показывает готовый.
     */
    internal val preRenderSchedule: Runnable = object : Runnable {
        override fun run() {
            val channel = currentChannel()
            if (channel == null || scheduleOpen
                || scheduleFilter != SCHEDULE_FILTER_CURRENT
            ) {
                return
            }
            if (cache!!.epg(channel.id) == null) {
                return
            }
            renderSchedule(channel)
        }
    }

    /** Один пересчёт экрана канала на пачку событий тюнера.  */
    internal val applyLiveUpdate: Runnable = object : Runnable {
        override fun run() {
            stageUpdatePosted = false
            if (!sessionSuspended) {
                updateChannelStage()
            }
        }
    }

    /**
     * Строка состояния сигнала живёт, пока экран канала показывает сбой:
     * раз в секунду обновляет длительность и попытку переподключения.
     * Когда канал снова играет или экран скрыт, тик не переставляется.
     */
    internal val stageNoteTick: Runnable = object : Runnable {
        override fun run() {
            stageNotePosted = false
            if (!stageShown || sessionSuspended || destroyed) {
                return
            }
            val channel = currentChannel() ?: return
            if (isAudioChannel(channel) || this@MainActivity.isVideoReady) {
                return
            }
            updateChannelStage()
        }
    }
    /**
     * Перечитывание `Settings.Global` идёт в фоне: на этом классе ТВ это
     * binder-вызов, и повторять его на каждое событие тюнера нельзя. Главный
     * поток видит только готовые поля.
     */
    internal val debugFlagsTick: Runnable = object : Runnable {
        override fun run() {
            if (!debugFlagsActive) {
                return
            }
            readDebugFlags()
            handler.postDelayed(this, DEBUG_FLAGS_MS)
        }
    }
    internal val applyInfoRefresh: Runnable = object : Runnable {
        override fun run() {
            infoRefreshPosted = false
            if (infoVisible) {
                refreshInfo()
            }
        }
    }

    /**
     * Поток так и не описан за [.FIRST_VIDEO_WAIT_MS] (или
     * [.SWITCH_STREAM_WAIT_MS] при переключении): дальше держать экран нельзя —
     * показываем видео. Вендор мог не прислать последнее объявление, хотя
     * картинка уже идёт, а плашка заслонила бы живой кадр.
     */
    internal val stageStreamWaitTimeout: Runnable = object : Runnable {
        override fun run() {
            stageStreamWaitPosted = false
            if (!stageStreamWait) {
                return
            }
            stageStreamWait = false
            firstVideoWarmup = false
            Log.w(
                TAG, ("поток не описан за " + FIRST_VIDEO_WAIT_MS
                        + " мс — показываю аппаратный слой")
            )
            updateChannelStage()
        }
    }

    /** Сколько раз пробовали переподключить оборванную сессию. */
    internal var reconnectAttempts = 0
    internal var reconnectPosted = false

    /**
     * Оборванная сессия тюнера (`onConnectionFailed`/`onDisconnected`) не
     * восстанавливается сама: после показа экрана канала пробуем tune заново по
     * расписанию [TunerRecovery].
     *
     * Раньше было три попытки с шагом 1,2 с. На опорном ТВ (MTK MT5891) сервис
     * эфира после аварии поднимается дольше: бюджет тратился на попытки в ещё не
     * поднявшийся процесс, и экран причины оставался до перезапуска приложения —
     * хотя тот же `tune` через несколько секунд проходит. Расписание растянуто
     * на ~19 с и растёт после каждой неудачи.
     */
    internal val signalReconnect: Runnable = object : Runnable {
        override fun run() {
            reconnectPosted = false
            val session = live
            if (session == null || destroyed) {
                return
            }
            val input = session.currentInputId()
            val uri = session.currentChannelUri()
            if (!TunerRecovery.shouldRetry(
                    reconnectAttempts,
                    sessionSuspended,
                    session.isActive(),
                    !input.isNullOrEmpty(),
                    uri != null
                )
            ) {
                if (TunerRecovery.exhausted(reconnectAttempts)) {
                    Log.w(
                        TAG, ("переподключение: повторы исчерпаны ("
                                + reconnectAttempts + "/" + TunerRecovery.maxAttempts + ")")
                    )
                }
                return
            }
            val attempt = TunerRecovery.nextAttempts(reconnectAttempts)
            reconnectAttempts = attempt
            Log.i(TAG, "переподключение сессии " + attempt + "/" + TunerRecovery.maxAttempts + ": " + input)
            session.prepare()
            val answer = session.tune(input, uri)
            Log.i(TAG, "переподключение: " + answer.replace('\n', ' '))
            if (answer.startsWith("OK")) {
                // Команда принята — но сигнал ещё может не прийти: за этим
                // следит сторож зависшей настройки.
                startTuneStallWatch()
            }
            if (!answer.startsWith("OK") && !TunerRecovery.exhausted(attempt)) {
                reconnectPosted = true
                handler.postDelayed(this, TunerRecovery.delayMs(attempt))
            }
        }
    }

    // MARK: - Сторож зависшей настройки

    /**
     * Сколько раз пересоздавали сессию из-за того, что команда настройки
     * принята, а видео не пришло.
     */
    internal var tuneStallAttempts = 0
    internal var tuneStallPosted = false

    /**
     * Сторож зависшей настройки: `tune` вернул OK, но ни видео, ни дорожек нет.
     *
     * Так выглядит отказ вендорской сессии эфира на опорном ТВ: она застревает в
     * состоянии «телевизор уже играет» (`true == bPlaying return false!` и
     * `mtkTvChannelInfo is null`), после чего повторный `tune` в той же сессии
     * игнорируется — картинки не будет никогда, а экран «Настройка сигнала»
     * висел до перезапуска приложения (в живом журнале 262 с). Здесь сессия
     * пересоздаётся целиком: `reset()` отпускает аппаратный слой, новый
     * `TvView` открывает сессию заново, и вендор настраивает канал с чистого
     * состояния.
     *
     * Правила (когда и через сколько) — чистые, в [TuneStall].
     */
    internal val tuneStallRecovery: Runnable = object : Runnable {
        override fun run() {
            tuneStallPosted = false
            if (destroyed) {
                return
            }
            val session = live ?: return
            // Сессия не открыта вовсе — это путь onConnectionFailed и
            // [signalReconnect], здесь пересоздавать нечего.
            if (!session.isActive()) {
                return
            }
            // Мультивью: пересоздание первой сессии рвёт аппаратный слой обеих
            // панелей, а вторая панель уже показала, что вендорская прошивка
            // после двух одновременных сессий может остаться без эфира вовсе.
            if (multiViewOpen) {
                return
            }
            // Канал и его служба читаются один раз: признаки ниже обязаны судить
            // один и тот же канал, а не два снимка списка, снятые в разное время.
            val stalled = currentChannel()
            val stalledAudio = stalled?.let { isAudioChannel(it) } ?: false
            if (!TuneStall.shouldRecover(
                    attempts = tuneStallAttempts,
                    suspended = sessionSuspended,
                    shootStand = shootStand != null,
                    audioChannel = stalledAudio,
                    hasChannel = stalled != null,
                    hasInput = !session.currentInputId().isNullOrEmpty(),
                    hasChannelUri = session.currentChannelUri() != null,
                    // Готовность — того канала, который настраиваем: у видеоканала
                    // один только звук ничего не доказывает (дорожки прежнего
                    // канала лежат в сессии и после потери картинки), поэтому
                    // правило сведено в чистый [TuneStall.mediaReady].
                    mediaReady = TuneStall.mediaReady(
                        audioChannel = stalledAudio,
                        hasAudioTrack = session.count(TvTrackInfo.TYPE_AUDIO) > 0,
                        hasVideoTrack = session.count(TvTrackInfo.TYPE_VIDEO) > 0,
                        videoAnnounced = session.videoStatus() == LiveTv.VIDEO_AVAILABLE,
                    ),
                    // Явная причина отказа (слабый сигнал, «только звук»,
                    // буферизация) — не повод пересоздавать сессию.
                    unknownReason = session.videoStatus() != LiveTv.VIDEO_UNAVAILABLE
                        || session.videoUnavailableReason() <= 0
                )
            ) {
                return
            }
            val channel = stalled ?: return
            val input = session.currentInputId() ?: return
            val uri = session.currentChannelUri() ?: return
            tuneStallAttempts = TuneStall.nextAttempt(tuneStallAttempts)
            Log.w(
                TAG, ("настройка зависла (попытка " + tuneStallAttempts + "): пересоздаю сессию "
                        + channelLabel(channel) + " · видео=" + session.videoStatus())
            )
            cancelCrossfade()
            stopShadow()
            // Порядок важен: сессия выбрасывается целиком, а не переиспользуется.
            // Вендорская сессия эфира после «тв уже играет» повторный tune в той
            // же сессии игнорирует, поэтому новый TvView открывает её заново.
            Log.i(TAG, "настройка зависла: " + session.reopen())
            session.prepare()
            firstVideoWarmup = true
            cancelFirstVideoWait()
            val answer = session.tune(input, uri)
            Log.i(TAG, "настройка зависла: пересоздание → " + answer.replace('\n', ' '))
            if (fader != null) {
                fader!!.ensureAudible()
            }
            // Экран канала снова ждёт поток: причина отказа не снята, и подпись
            // должна показывать ожидание, а не «картинка идёт».
            stageVideoMode = true
            stageStreamWait = true
            stageSignalSince = SystemClock.uptimeMillis()
            updateChannelStage()
            // Следующая проверка — с сохранением счёта попыток: сброс дал бы
            // вечный быстрый цикл пересозданий.
            scheduleTuneStallCheck()
        }
    }

    /**
     * Поставить очередную проверку по расписанию [TuneStall], не сбрасывая
     * счётчик попыток.
     */
    internal fun scheduleTuneStallCheck() {
        handler.removeCallbacks(tuneStallRecovery)
        tuneStallPosted = false
        if (destroyed || sessionSuspended) {
            return
        }
        tuneStallPosted = true
        handler.postDelayed(tuneStallRecovery, TuneStall.watchDelayMs(tuneStallAttempts))
    }

    /**
     * Поставить сторож зависшей настройки. Отсчёт проверок начинается с нуля:
     * каждый новый `tune` получает свой бюджет быстрых проверок.
     */
    internal fun startTuneStallWatch() {
        handler.removeCallbacks(tuneStallRecovery)
        tuneStallPosted = false
        tuneStallAttempts = 0
        if (destroyed || sessionSuspended || shootStand != null) {
            return
        }
        tuneStallPosted = true
        handler.postDelayed(tuneStallRecovery, TuneStall.watchDelayMs(tuneStallAttempts))
    }

    /** Снять сторож: сигнал пришёл или экран ушёл в фон. */
    internal fun stopTuneStallWatch() {
        handler.removeCallbacks(tuneStallRecovery)
        tuneStallPosted = false
        tuneStallAttempts = 0
    }

    // MARK: - Сторож здоровья входа тюнера

    /**
     * Сколько подряд проверок увидели вход тюнера отключённым. Обнуляется первым
     * же живым чтением.
     */
    internal var tunerStrikes = 0
    internal var tunerHealthPosted = false

    /**
     * Сторож здоровья входа тюнера.
     *
     * На опорном ТВ сервис эфира MTK может остаться в отказе уже после того, как
     * картинка пропала: сессия числится открытой, новых объявлений сигнала нет, а
     * аппаратный слой остаётся пустым. Приложение в этом состоянии ничего не
     * делает до действия зрителя — и чёрный экран остаётся до перезапуска.
     *
     * Раз в [TunerRecovery.HEALTH_CHECK_MS] читается состояние входа
     * (`TvInputManager.getInputState`); два чтения подряд «отключён» — сессия
     * пересоздаётся тем же путём, что и обычное переключение. Одного чтения мало:
     * состояние меняется и во время честной настройки.
     */
    internal val tunerHealthCheck: Runnable = object : Runnable {
        override fun run() {
            tunerHealthPosted = false
            if (destroyed || sessionSuspended || !booted) {
                return
            }
            val session = live
            if (session == null || !session.isActive()) {
                tunerStrikes = 0
                startTunerHealthWatch()
                return
            }
            startTunerHealthWatch()
            val input = session.currentInputId()
            if (input.isNullOrEmpty()) {
                return
            }
            val state = try {
                val manager = getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
                manager?.getInputState(input) ?: -1
            } catch (ignored: Throwable) {
                // Неизвестный вход или отказ binder-вызова — не повод
                // пересоздавать живую сессию.
                -1
            }
            tunerStrikes = TunerRecovery.nextStrikes(state, tunerStrikes)
            if (!TunerRecovery.needsRepair(tunerStrikes)) {
                return
            }
            tunerStrikes = 0
            val channel = currentChannel()
            val uri = session.currentChannelUri()
            if (channel == null || uri == null) {
                return
            }
            Log.w(TAG, "тюнер: вход " + input + " отключён — пересоздаю сессию")
            reconnectAttempts = 0
            cancelCrossfade()
            session.reset()
            session.prepare()
            // Пересоздание сессии — снова первый кадр: экран канала ждёт поток.
            firstVideoWarmup = true
            stageVideoMode = true
            stageStreamWait = true
            updateChannelStage()
            val answer = session.tune(channel.inputId, uri)
            Log.i(TAG, "тюнер: пересоздание → " + answer.replace('\n', ' '))
            if (answer.startsWith("OK")) {
                startTuneStallWatch()
            }
            if (fader != null) {
                fader!!.ensureAudible()
            }
        }
    }

    internal fun startTunerHealthWatch() {
        if (tunerHealthPosted || destroyed || sessionSuspended) {
            return
        }
        tunerHealthPosted = true
        handler.postDelayed(tunerHealthCheck, TunerRecovery.HEALTH_CHECK_MS)
    }

    internal fun stopTunerHealthWatch() {
        tunerHealthPosted = false
        handler.removeCallbacks(tunerHealthCheck)
    }

    /** Гасит картинку переключения через [.SWITCH_HOLD_MS] после видеосигнала.  */
    internal val hideStageAfterSwitch: Runnable = object : Runnable {
        override fun run() {
            if (!stageVideoMode) {
                return
            }
            if (!this@MainActivity.isVideoReady) {
                // Сигнал мигнул на границе ожидания: держим экран и ждём
                // следующего объявления, иначе плашка застыла бы навсегда.
                stageHideScheduled = false
                return
            }
            stageVideoMode = false
            // Первый аппаратный кадр уже под экраном: дальше переключения
            // показывают старый кадр и не нуждаются в ожидании.
            firstVideoWarmup = false
            cancelFirstVideoWait()
            updateChannelStage()
        }
    }

    // MARK: - Жизненный цикл
    /**
     * Язык интерфейса берётся из ресурсов по локали устройства. Отладочный ключ
     * `livetv_locale` позволяет проверить любую локализацию без смены
     * языка системы: `settings put global livetv_locale en`.
     */
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(localeOverride(base))
    }

    /**
     * Первый кадр — только фон окна, без знака и без анимации. Класс activity,
     * кэш, TvView, панели и чтение каналов грузятся после кадра: на медленном
     * ТВ именно они задерживали появление окна. Фон стартового окна системы и
     * первый кадр приложения — один и тот же `app_background`, поэтому
     * переход к экрану подготовки канала не мигает.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Экран держит голосовой движок на время своей жизни: счётчик экранов
        // решает, когда отпускать сервис, а сам движок поднимается лениво —
        // только при включённой озвучке. Экземпляр `TextToSpeech` один на процесс.
        VoiceAnnouncer.retain()
        // Шина клавиш: единственный вход нажатий. Подписка до первого кадра —
        // клавиша, нажатая во время запуска, не должна потеряться.
        RemoteKeyBus.subscribe(remoteKeySink)
        // Замерный экран Kotlin GLES (план миграции, Э1). Скрытый extra, а не
        // ярлык: production-путь и манифест магазина не меняются.
        if (getIntent() != null
            && getIntent().getBooleanExtra("livetv_spike", false)
        ) {
            try {
                val screen = Class.forName(
                    "ru.vpro.android.livetv.spike.SpikeActivity"
                )
                val spike = Intent(this, screen)
                spike.putExtra(
                    "livetv_layers",
                    getIntent().getIntExtra("livetv_layers", 0x3FF)
                )
                spike.putExtra(
                    "livetv_nohud",
                    getIntent().getBooleanExtra("livetv_nohud", false)
                )
                startActivity(spike)
                finish()
                return
            } catch (ignored: ClassNotFoundException) {
                // В магазинной сборке спайка нет — обычный экран.
            }
        }
        // Сквозная проверка QR-шва: матрица нашего кодера → плоскость яркости
        // → маленький нативный декодер. Только по скрытому extra.
        if (getIntent() != null
            && getIntent().getBooleanExtra("livetv_qr_selftest", false)
        ) {
            try {
                val matrix = encode("LTV1|192.168.1.42|ABC2DE3F")
                val scale = 6
                val quiet = 4
                val side = (matrix!!.size + quiet * 2) * scale
                val luma = ByteArray(side * side)
                Arrays.fill(luma, 255.toByte())
                for (y in 0..<matrix.size) {
                    for (x in 0..<matrix.size) {
                        if (!matrix.dark(x, y)) {
                            continue
                        }
                        for (py in 0..<scale) {
                            val row = (y + quiet) * scale + py
                            for (px in 0..<scale) {
                                luma[row * side + (x + quiet) * scale + px] = 0
                            }
                        }
                    }
                }
                val text = decode(luma, side, side)
                Log.i(TAG, "QR self-test: side=" + side + ", text=" + text)
            } catch (error: Throwable) {
                Log.e(TAG, "QR self-test упал", error)
            }
            finish()
            return
        }
        pendingOpen = openRequest(getIntent())
        settings = SettingsStore.get(this)
        reminderListener = object : ReminderBus.Listener {
            override fun onReminder(reminder: Reminder) {
                handleReminder(reminder)
            }
        }
        setListener(reminderListener)
        // Будильники напоминаний не стоят на пути к эфиру: они ставятся
        // фоновым потоком после первого канала (см. bootAfterFirstFrame).
        bootStartedAt = SystemClock.uptimeMillis()
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        windowRoot = FrameLayout(this)
        windowRoot!!.setBackgroundResource(R.drawable.app_background)
        rootView = FrameLayout(this)
        windowRoot!!.addView(
            rootView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(windowRoot)
        // Регулятор ТВ и аппаратные кнопки громкости работают с музыкой;
        // приложение уровень этого потока не меняет.
        setVolumeControlStream(AudioManager.STREAM_MUSIC)

        val decor = getWindow().getDecorView()
        decor.getViewTreeObserver().addOnPreDrawListener(
            object : OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    decor.getViewTreeObserver().removeOnPreDrawListener(this)
                    firstFrameDrawn = true
                    Log.i(
                        TAG, ("BOOT: первый кадр фона через "
                                + (SystemClock.uptimeMillis() - bootStartedAt) + " мс")
                    )
                    // Кадр уже отдан на отрисовку; лишь теперь занимаем
                    // главный поток тяжёлой сборкой. Без дополнительной
                    // паузы: канал должен начаться сразу.
                    handler.post(bootAfterFirstFrame)
                    return true
                }
            })
    }

    /**
     * Тяжёлая часть запуска: выполняется после первого кадра, на фоне окна.
     * Порядок подчинён эфиру: слой эфира и экран подготовки, затем команда
     * тюнеру. Список каналов, программа, панели и диалоги — только после
     * картинки, каждая задача на своём потоке. Здесь же доделывается работа
     * onResume, пропущенная до готовности интерфейса.
     */
    internal val bootAfterFirstFrame: Runnable = object : Runnable {
        override fun run() {
            if (booted || destroyed) {
                return
            }
            if (sessionSuspended) {
                // Успели уйти в фон до конца запуска: соберёмся при возврате
                // (onResume снова поставит эту задачу).
                return
            }
            val profileBootStart = SystemClock.uptimeMillis()
            Log.i(
                TAG, ("BOOT: сборка после кадра начата через "
                        + (profileBootStart - bootStartedAt) + " мс"
                        + " · запрос=" + pendingOpen)
            )
            if (pendingOpen == null) {
                pendingOpen = openRequest(getIntent())
            }
            if (OPEN_GAME == pendingOpen) {
                startGamePriorityBoot()
                return
            }
            // 1. Эфир первым: кэш (снимок с диска читается в фоне — это
            // только чтение файла, без обращения к TIF), контейнер и TvView.
            // Предзагрузка классов TV Framework в фоне: пока кэш и UI
            // собираются, классы TvView/TvInputManager загружаются в ClassLoader.
            val tvClassesPreloaded = java.util.concurrent.CountDownLatch(1)
            worker.execute {
                val preloadStart = SystemClock.uptimeMillis()
                try {
                    // Обращение к классам загружает их в ClassLoader
                    Class.forName("android.media.tv.TvView")
                    Class.forName("android.media.tv.TvInputManager")
                    Class.forName("android.media.tv.TvInputInfo")
                    Class.forName("android.media.tv.TvContract")
                    Log.i(TAG, "BOOT: [профиль] предзагрузка TV классов за " + (SystemClock.uptimeMillis() - preloadStart) + " мс")
                } catch (e: Throwable) {
                    Log.w(TAG, "BOOT: предзагрузка TV классов не удалась: $e")
                } finally {
                    tvClassesPreloaded.countDown()
                }
            }
            
            var stepStartedAt = SystemClock.uptimeMillis()
            cache = LiveCache.get(this@MainActivity)
            Log.i(TAG, "BOOT: [профиль] LiveCache.get() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            stepStartedAt = SystemClock.uptimeMillis()
            subscribeCache()
            Log.i(TAG, "BOOT: [профиль] subscribeCache() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            stepStartedAt = SystemClock.uptimeMillis()
            buildUi()
            Log.i(TAG, "BOOT: [профиль] buildUi() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            // Предзагрузка классов почти всегда закончена (1–2 мс): ждём её
            // коротким сроком, чтобы не отдавать полсекунды главного потока
            // ради подсказки ClassLoader'у.
            tvClassesPreloaded.await(60, java.util.concurrent.TimeUnit.MILLISECONDS)
            
            stepStartedAt = SystemClock.uptimeMillis()
            createLiveController()
            Log.i(TAG, "BOOT: [профиль] createLiveController() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            stepStartedAt = SystemClock.uptimeMillis()
            prepareLiveViewNow()
            Log.i(TAG, "BOOT: [профиль] prepareLiveViewNow() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            // 2. Экран подготовки и плашки — до команды тюнеру: за это время
            // система успевает подключить сессию к видеослою, и tune отрабатывает
            // сразу. Команда в тот же миг, что и addView, отдаляется тюнером на
            // секунды.
            stepStartedAt = SystemClock.uptimeMillis()
            buildStageOverlays()
            Log.i(TAG, "BOOT: [профиль] buildStageOverlays() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            stepStartedAt = SystemClock.uptimeMillis()
            showStartupStage()
            Log.i(TAG, "BOOT: [профиль] showStartupStage() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            Log.i(
                TAG, ("BOOT: экран подготовки канала собран за "
                        + (SystemClock.uptimeMillis() - bootStartedAt) + " мс")
            )
            // 3. Настройка — первой же командой после сборки слоя.
            // Стенд съёмки подменяет тюнер демонстрационными данными: если
            // запрошен, запускается вместо обычной настройки канала.
            stepStartedAt = SystemClock.uptimeMillis()
            if (OPEN_SHOOT == pendingOpen && isDebuggable) {
                pendingOpen = null
                startShootStand()
            } else {
                startSavedChannel()
            }
            Log.i(TAG, "BOOT: [профиль] startSavedChannel() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            Log.i(
                TAG, ("BOOT: тюнер получил команду за "
                        + (SystemClock.uptimeMillis() - bootStartedAt) + " мс")
            )
            booted = true
            
            stepStartedAt = SystemClock.uptimeMillis()
            resumeScreen()
            Log.i(TAG, "BOOT: [профиль] resumeScreen() за " + (SystemClock.uptimeMillis() - stepStartedAt) + " мс")
            
            // 4. Список каналов, программа, панели, совместимость, напоминания
            // и «О программе» — только когда текущая программа на экране:
            // чтения TIF идут в том же процессе, что и тюнер, и на пути к
            // первому кадру отнимали у него секунды.
            if (!canReadListings()) {
                ensurePermissionAndStart()
            }
            scheduleAfterPicture()
            Log.i(
                TAG, ("BOOT: фоновая загрузка запущена за "
                        + (SystemClock.uptimeMillis() - bootStartedAt) + " мс")
            )
            Log.i(TAG, "BOOT: [профиль] ИТОГО запуск занял " + (SystemClock.uptimeMillis() - profileBootStart) + " мс (без учёта фона)")
        }
    }

    /**
     * Холодный запуск игры по ярлыку: сначала только окно и сцена. Тюнер,
     * ядро, кэш, совместимость и панели не трогаются, пока игра на экране.
     * Если это не первый кадр (обычный запуск), ветка не используется.
     */
    internal fun startGamePriorityBoot() {
        gameBootPriority = true
        // Ни liveBox, ни этапа, ни панелей: сцене нужен только rootView.
        booted = true
        pendingOpen = null
        openAbout()
        if (aboutPanel != null) {
            aboutPanel!!.startGameFromShortcut()
        }
        Log.i(
            TAG, ("BOOT: игра запущена первой за "
                    + (SystemClock.uptimeMillis() - bootStartedAt) + " мс; эфир и ядро — позже")
        )
    }

    /** Интерфейс эфира собирается только когда игра уже не первая.  */
    internal fun ensureLiveUiBuilt() {
        if (rootView == null) {
            return
        }
        buildUi()
        buildStageOverlays()
    }

    /**
     * Повторный запуск (домашний экран, «Недавние», сторонний лаунчер) не создаёт
     * вторую копию: activity объявлена `singleTask`, поэтому система
     * поднимает существующую задачу и присылает intent сюда. Сессию TvView не
     * пересоздаём — экран продолжает показывать текущий канал; если activity была
     * в фоне, возврат всё равно пройдёт через [.onResume] и настроит вход
     * заново.
     */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingOpen = openRequest(intent)
        Log.i(TAG, "LIFECYCLE: повторный запуск — открыт существующий экземпляр")
        applyOpenRequest()
    }

    /**
     * Открывает запрошенное, когда интерфейс уже собран. До сборки запрос
     * остаётся в [.pendingOpen] и будет выполнен из [.resumeScreen].
     */
    internal fun applyOpenRequest() {
        if (OPEN_GAME != pendingOpen && OPEN_ABOUT != pendingOpen
            && OPEN_GROUPS != pendingOpen && OPEN_SETTINGS != pendingOpen
            && OPEN_STATES != pendingOpen && OPEN_SHOOT != pendingOpen
        ) {
            return
        }
        if (!booted || sessionSuspended) {
            return
        }
        if (OPEN_SHOOT == pendingOpen) {
            // Стенд съёмки: только debuggable-сборка. В магазинной класса стенда
            // нет, и запрос молча проходит мимо — экран остаётся обычным.
            pendingOpen = null
            if (isDebuggable) {
                startShootStand()
            } else {
                Log.w(TAG, "запуск: стенд съёмки недоступен в магазинной сборке")
            }
            return
        }
        if (OPEN_STATES == pendingOpen) {
            // Отладочная галерея: только в debuggable-сборке, чтобы в магазинной
            // экрана состояний не существовало вовсе.
            pendingOpen = null
            if (isDebuggable) {
                Log.i(TAG, "запуск: открываю галерею состояний иконки")
                showStageStates()
            }
            return
        }
        if (OPEN_GROUPS == pendingOpen) {
            pendingOpen = null
            Log.i(TAG, "запуск: открываю диалог групп")
            openGroupsPanel()
            return
        }
        if (OPEN_SETTINGS == pendingOpen) {
            pendingOpen = null
            Log.i(TAG, "запуск: открываю панель настроек")
            openSettings()
            return
        }
        val fly = OPEN_GAME == pendingOpen
        pendingOpen = null
        Log.i(
            TAG, if (fly)
                "запуск: открываю игру по ярлыку"
            else
                "запуск: открываю экран «О программе»"
        )
        openAbout()
        if (fly && aboutPanel != null) {
            aboutPanel!!.startGameFromShortcut()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!booted) {
            // Экран ещё не собран: работу onResume выполнит bootAfterFirstFrame
            // после первого кадра. До кадра его ставит pre-draw из onCreate;
            // если запуск отложился (успели уйти в фон), повторим здесь.
            if (firstFrameDrawn) {
                handler.removeCallbacks(bootAfterFirstFrame)
                handler.postDelayed(bootAfterFirstFrame, 16)
            }
            return
        }
        resumeScreen()
    }

    /** Экранная часть onResume: после первого кадра и при каждом возврате в окно.  */
    internal fun resumeScreen() {
        val returning = sessionSuspended
        sessionSuspended = false
        // Возврат в окно — новый отсчёт повторов: в фоне бюджет мог быть
        // израсходован на отказ, который с тех пор уже вылечился.
        if (live == null || !live!!.isActive()) {
            reconnectAttempts = 0
            tunerStrikes = 0
        }
        if (gameBootPriority && aboutPanel != null && aboutPanel!!.isOpen()) {
            // На экране игра, запущенная первой: эфир не трогаем.
            return
        }
        if (live == null && booted && !destroyed) {
            ensureLiveUiBuilt()
            cache = LiveCache.get(this)
            startupLoading = true
            createLiveController()
            ensurePermissionAndStart()
        }
        if (returning && (live == null || !live!!.isActive())) {
            if (stageProblemKind != MainActivity.PROBLEM_NONE) {
                // Причина уже известна: возврат из фона её перерисовывает, а не
                // заменяет экраном «настраиваю» — тот после затухания оставил
                // бы пустой фон.
                showStageProblem(stageProblemKind)
            } else {
                // Возврат в окно: показываем загрузку, пока сохранённый канал
                // настраивается заново, вместо пустого фона.
                showStartupStage()
            }
        }
        var applied = false
        // Пока экран был в фоне, кэш мог наполниться или обновиться: применяем
        // снимок сразу, не дожидаясь нового чтения провайдера.
        if (cache != null && cache!!.hasChannels() && cache!!.channels() !== channels) {
            applyChannelSnapshot()
            applied = true
        }
        if (panelsBuilt) {
            if (currentChannel() != null) {
                refreshInfo()
            }
            refreshFavouriteProgramsPanel()
        }
        if (!hasChannelListings()) {
            // Список каналов недоступен: тот же путь, что при старте —
            // сохранённый URI, а прямая команда входу без URI только там, где
            // он не нужен (HDMI, композит). Тюнеру null-настройка запрещена.
            if (!live!!.isActive()) {
                tuneWithoutListings(blindInputId)
            }
        } else if (!applied && !live!!.isActive() && !channels.isEmpty()) {
            // Возврат в окно: сохранённый URI открывает канал быстрее, чем
            // повторный выбор по списку. При отказе — обычный автозапуск.
            if (!fastTuneFromPrefs()) {
                autoTune()
            }
        }
        if (returning) {
            Log.i(TAG, "LIFECYCLE: возврат из фона — сессия TvView пересоздана")
        }
        if (stageShown && stageView != null) {
            stageView!!.startAnimation()
        }
        updateChannelStage()
        // Даже когда плашка состояния скрыта, программа текущего канала
        // освежается в фоне: диалоги должны открываться со свежими данными.
        handler.removeCallbacks(epgTick)
        if (!channels.isEmpty()) {
            handler.postDelayed(epgTick, EPG_TTL_MS)
        }
        if (scheduleOpen) {
            if (epgGrid != null) {
                epgGrid!!.refresh()
            }
            updateScheduleHeader(currentChannel())
            handler.removeCallbacks(scheduleTick)
            handler.postDelayed(scheduleTick, EPG_TTL_MS)
        }
        if (listOpen) {
            requestListEpg()
            handler.removeCallbacks(listEpgTick)
            handler.postDelayed(listEpgTick, EPG_TTL_MS)
            handler.post(refreshListPrograms)
        }
        if (favouriteProgramsOpen) {
            requestListEpg()
            handler.removeCallbacks(favouriteProgramsTick)
            handler.postDelayed(favouriteProgramsTick, EPG_TTL_MS)
            handler.post(refreshFavouritePrograms)
        handler.removeCallbacks(favouriteWatchTick)
        // Без списка каналов избранных передач нет: следить не за чем.
        if (hasChannelListings()) {
            handler.postDelayed(favouriteWatchTick, 3000)
        }
        // Диагностические ключи перечитываются в фоне, пока экран видим.
        startDebugFlags()
        // Сторож входа тюнера: зависший сервис эфира возвращается к жизни сам,
        // без перезапуска приложения и без перезагрузки телевизора.
        startTunerHealthWatch()
            requestSchedulePrebuild(400)
            handler.removeCallbacks(prewarmPanels)
            handler.postDelayed(prewarmPanels, 600)
        } else if (!panelsBuilt) {
            scheduleDeferredPanels()
        }
        startLinkServerIfNeeded()
        // Связка живёт не только с экраном: адрес телевизора даёт роутер, и он
        // мог появиться уже после старта (холодный запуск раньше Wi-Fi) или
        // смениться после перезагрузки сети.
        startLinkNetworkWatch()
        // Дополнение из открытого каталога IPTV: только пока экран на виду.
        // Выключенная настройка не делает ни одного запроса.
        IptvSync.get(this).addListener(iptvListener)
        IptvSync.get(this).start()
        // Отложенные напоминания не должны отбирать кадры у канала.
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!sessionSuspended && !destroyed) {
                    deliverPending(this@MainActivity, reminderListener)
                }
            }
        }, 800)
    }

    override fun onPause() {
        if (stageView != null) {
            stageView!!.stopAnimation()
        }
        // Пока открыт QR-код связки, сервер должен работать: телефон
        // подключается именно в этот момент (см. onStop).
        // Незавершённый переход не должен оставлять канал приглушённым после
        // возврата. Отсрочка самого перехода живёт у сервиса эфира
        // (`LiveTv.pendingTune`) и снимается вместе с сессией.
        cancelChannelFade()
        // Сторож входа не опрашивает тюнер, пока экран в фоне.
        stopTunerHealthWatch()
        // Сторож зависшей настройки тоже: в фоне настройку никто не увидит.
        stopTuneStallWatch()
        stopDebugFlags()
        handler.removeCallbacks(epgTick)
        handler.removeCallbacks(scheduleTick)
        handler.removeCallbacks(preRenderSchedule)
        handler.removeCallbacks(prefetchNeighbourEpg)
        handler.removeCallbacks(listEpgTick)
        handler.removeCallbacks(refreshListPrograms)
        handler.removeCallbacks(favouriteProgramsTick)
        handler.removeCallbacks(refreshFavouritePrograms)
        handler.removeCallbacks(favouriteWatchTick)
        handler.removeCallbacks(favouriteCheckNow)
        handler.removeCallbacks(applyLiveUpdate)
        handler.removeCallbacks(applyInfoRefresh)
        cancelStageNoteTick()
        // Незавершённое удержание OK в фоне сработало бы по разобранному
        // состоянию интерфейса — снимается вместе с остальными отложенными.
        clearOkHold()
        // Телевизор, ушедший в фон и говорящий оттуда, — сюрприз для зрителя:
        // недосказанную фразу гасим сразу.
        VoiceAnnouncer.peek()?.stop()
        // У телевизионной сборки нет фоновых служб: ушли с экрана — сетевые
        // запросы дополнения прекращаются, начатые доходят без повторов.
        IptvSync.get(this).stop()
        handler.removeCallbacks(signalReconnect)
        reconnectPosted = false
        stageUpdatePosted = false
        infoRefreshPosted = false
        // Снимок пишется только если кэш действительно менялся.
        if (cache != null) {
            cache!!.flush()
        }
        super.onPause()
    }

    /**
     * Home (и вообще уход в фон) снимает видеоcлой: вендорская сессия TvView
     * перестаёт отдавать звук и картинку, но остаётся «активной». Поэтому при
     * уходе закрываем её честно, а на возврате (onResume) настраиваемся заново —
     * иначе звук и изображение появлялись только после переключения канала.
     */
    override fun onStop() {
        super.onStop()
        stopLinkNetworkWatch()
        stopLinkServer()
        if (isFinishing()) {
            return
        }
        sessionSuspended = true
        clearDialogReturnFlags()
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
            hideInfo()
        }
        if (settingsPanel != null) {
            settingsPanel!!.close()
        }
        if (accessibilityPanel != null) {
            accessibilityPanel!!.close()
        }
        if (diagnosticsPanel != null) {
            diagnosticsPanel!!.close()
        }
        if (aboutPanel != null) {
            aboutPanel!!.close()
        }
        gameBootPriority = false
        if (linkQrPanel != null) {
            linkQrPanel!!.close()
        }
        if (favouriteGroupsPanel != null) {
            favouriteGroupsPanel!!.close()
        }
        hideStage()
        cancelCrossfade()
        if (live != null) {
            live!!.reset()
        }
        // Возврат в окно снова создаёт первую сессию: ждём настоящий поток,
        // чтобы не показать чёрный аппаратный слой.
        firstVideoWarmup = true
        cancelFirstVideoWait()
        Log.i(TAG, "LIFECYCLE: фон — сессия TvView закрыта")
    }

    /**
     * Система зовёт на память: освобождаем то, что воспроизводится без
     * потери — кэш программы передач и GL-контекст сцены «О программе».
     * Список каналов держим: его перечитывание у провайдера медленное, и он
     * нужен первым же делом при возврате. Прогрев сцены при следующем
     * возврате поднимет всё заново в фоне.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level < TRIM_MEMORY_RUNNING_CRITICAL) {
            return
        }
        cache?.trimMemory()
        aboutPanel?.releaseForMemory()
        Log.i(TAG, "память: уровень " + level + " — освобождены программа и сцена About")
    }

    override fun onDestroy() {
        destroyed = true
        // Шина живёт в процессе: снятая подписка не даёт разбирать клавиши
        // закрытой активности.
        RemoteKeyBus.unsubscribe(remoteKeySink)
        // Отписываемся от изменений избранного: Favourites — синглтон на процесс,
        // он переживает активность и не должен держать ссылку на мёртвый UI.
        favourites?.removeListener(this)
        IptvSync.get(this).removeListener(iptvListener)
        clearListener()
        stopLinkNetworkWatch()
        stopLinkServer()
        handler.removeCallbacksAndMessages(null)
        abandonGameAudioFocus()
        live?.setSilenceLock(false)
        shadowLive?.setSilenceLock(false)
        multiLive?.setSilenceLock(false)
        if (cache != null) {
            cache!!.removeListener(cacheListener)
            cache!!.flush()
        }
        if (stageView != null) {
            stageView!!.stopAnimation()
        }
        if (live != null) {
            live!!.reset()
        }
        stopRecordProbe()
        stopMultiProbe()
        // Голосовой движок — внешний сервис: без него приложение не остаётся
        // висеть в памяти и не держит Binder-связь после закрытия.
        VoiceAnnouncer.release()
        closeMultiView(false)
        stopShadow()
        // Фоновые чтения TIF больше не нужны: их результат уже некуда отдать.
        worker.shutdownNow()
        aux.shutdownNow()
        super.onDestroy()
    }

    // MARK: - UI
    /**
     * Интерфейс строится в [.rootView] поверх фона окна. Собственного
     * фона у слоёв нет: [.windowRoot] и экран канала рисуют один и тот
     * же drawable, иначе при запуске был бы виден переход фона.
     */

    /**
     * Экран состояния канала, подсказка и сообщение. Выделены отдельно: при
     * смене языка или масштаба их нужно собрать заново, не трогая видео.
     */

    /** Плашка подписи панели мультивью.  */

    /**
     * Первый экран после фона окна — сразу экран загрузки канала, а не пустой
     * фон. Пока список TvProvider не прочитан, показываем последний канал из
     * сохранённых данных; имя и номер уточнятся, когда придёт список.
     */

    /**
     * Возраст процесса от запуска. `Process.getStartUptimeMillis` есть с
     * API 24; на старых ТВ считаем от начала onCreate.
     */

    /** Содержимое экрана загрузки: последний канал и честное «настраиваю».  */

    /**
     * TvView создаём сразу после первого кадра: конструктор и подключение к
     * окну не должны совпадать с первой настройкой канала.
     */

    /**
     * Диалоги (программа передач, подробности, список каналов) строятся ПОСЛЕ
     * первого кадра, но ДО настройки канала: окно с фоном показывается раньше,
     * а к первому нажатию панели уже готовы. Если клавишу нажали раньше —
     * собираем на месте.
     */

    /** Фоновая сборка панелей по одной за такт: без длинного рывка.  */

    /** Основная панель по шагу: список, программа, сведения, избранное.  */

    /** Дополнительная панель по шагу: настройки, доступность, диагностика, поиск, напоминания.  */

    /** Все панели готовы: один лог с общим временем и худшим шагом.  */

    /**
     * Диагностическая проба записи TIF: только debug-ключ
     * `livetv_record_probe`. Проверяет TvRecordingClient на текущем
     * канале, пишет 8 секунд и удаляет пробную запись.
     */


    /**
     * Проба паузы эфира через timeshift (F14). Только debug-ключ
     * `livetv_timeshift_probe`: проверяет, даёт ли провайдер паузу без
     * PVR-хранилища. Пауза держится 3,5 с, затем эфир продолжается.
     */

    /**
     * Проба второй сессии TvView на другом входе (F13). Нужна, чтобы понять,
     * даёт ли провайдер два независимых потока на этом ТВ. Только debug-ключ
     * `livetv_multi_probe`; в продукте мультивью пока скрыто.
     */


    // MARK: - Аудиокроссфейд
    /** Готова ли теневая сессия со старым каналом для плавного перехода.  */


    internal val shadowPrewarm: Runnable = object : Runnable {
        override fun run() {
            val channel = currentChannel()
            if (channel == null || multiViewOpen || !debugCrossfadeEnabled) {
                return
            }
            // Тень поднимаем во время экрана настройки, пока основной сессии
            // ещё не показан кадр: на этом тюнере вторая сессия после выхода
            // канала в эфир ломает следующую перестройку HW0.
            if (live == null || !live!!.isActive()) {
                if (++shadowPrewarmAttempts <= 10) {
                    handler.postDelayed(this, 300)
                }
                return
            }
            shadowPrewarmAttempts = 0
            startShadow(channel)
        }
    }






    internal val crossfadeFallback: Runnable = object : Runnable {
        override fun run() {
            if (crossfadePending) {
                Log.w(TAG, "XFADE: сигнал не пришёл, возвращаю основной звук")
                finishCrossfade()
            }
        }
    }

    // MARK: - Мультивью
    // Пункт меню скрыт решением владельца от 06.11.2026: режим остаётся в коде
    // (вход когда-нибудь вернут или отдадут отладке), но из панелей настроек
    // его больше не открыть — методы не входят в контракты панелей.
    internal fun multiViewSupported(): Boolean {
        return secondTunerInput() != null && secondTunerChannel() != null && currentChannel() != null && !isAudioChannel(
            currentChannel()
        )
    }



    internal fun openMultiView() {
        if (multiViewOpen) {
            return
        }
        val secondInput = secondTunerInput()
        val second = secondTunerChannel()
        if (secondInput == null || second == null) {
            showChip(getString(R.string.multiview_unavailable))
            return
        }
        closeOtherDialogs()
        hideMessage()
        hideChip()
        cancelCrossfade()
        stopShadow()
        if (stageShown) {
            hideStage()
        }
        multiViewOpen = true
        multiAudioSecondary = false
        multiChannel = second
        ensureMultiviewScaffolding()
        val width = getResources().getDisplayMetrics().widthPixels / 2
        liveBox!!.setLayoutParams(
            FrameLayout.LayoutParams(
                width,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START
            )
        )
        multiBox!!.setLayoutParams(
            FrameLayout.LayoutParams(
                width,
                ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END
            )
        )
        multiBox!!.setVisibility(View.VISIBLE)
        multiPrimaryLabel!!.setVisibility(View.VISIBLE)
        multiSecondaryLabel!!.setVisibility(View.VISIBLE)
        multiPrimaryLabel!!.setText(getString(R.string.multiview_primary, currentChannel()!!.name))
        multiSecondaryLabel!!.setText(getString(R.string.multiview_secondary, second.name))
        multiLive = LiveTv(this, multiBox!!, object : LiveTv.Fallback {
            override fun onTuneFailed(inputId: String?, channelUri: Uri?, reason: String) {
                Log.w(TAG, "MULTI: вторая сессия не открылась: " + reason)
                closeMultiView(true)
            }
        }, object : LiveTv.Listener {
            override fun onLiveChanged(note: String) {
                if (multiViewOpen) {
                    Log.i(TAG, "MULTI: вторая " + note.replace('\n', ' '))
                    applyMultiAudio()
                }
            }

            override fun onChannelChanged(channelUri: Uri) {
                // Вторая панель — самостоятельная сессия; подписи не меняем.
            }
        })
        multiLive!!.prepare()
        val answer = multiLive!!.tune(secondInput, second.uri())
        if (!answer.startsWith("OK")) {
            Log.w(TAG, "MULTI: " + answer.replace('\n', ' '))
            closeMultiView(true)
            return
        }
        live!!.setRelativeVolume(1f)
        // Заглушение второй панели и проверка, что прошивка его принимает,
        // внутри applyMultiAudio.
        applyMultiAudio()
        showChip(getString(R.string.multiview_opened), 5000)
        Log.i(TAG, "MULTI: открыто " + currentChannel()!!.name + " + " + second.name)
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!multiViewOpen || multiLive == null) {
                    return
                }
                Log.i(
                    TAG, ("MULTI: вторая videoStatus=" + multiLive!!.videoStatus()
                            + " audio=" + multiLive!!.count(TvTrackInfo.TYPE_AUDIO))
                )
                if (!multiSecondaryHasSound()) {
                    showChip(getString(R.string.multiview_no_secondary_signal), 5000)
                }
            }
        }, 3000)
    }

    /** Есть ли у второй панели чем звучать: дорожка и живой видеослой.  */

    /** Подписи панелей по фактическому каналу: основной мог переключиться.  */





    // MARK: - Общий кэш и скрытый прогрев
    /**
     * Экран подписан на общий кэш: любое изменение каналов или программы
     * приходит одним событием и обновляет только видимые (или готовящиеся
     * скрыто) части интерфейса.
     */
    /**
     * Дополнение из IPTV меняется редко (раз в 12 часов и по настройке), но
     * приходит из фонового потока: экран перерисовывается одним движением,
     * а не на каждый канал.
     */
    /** Номер публикации дополнения, который экран уже показал. −1 — ничего. */
    internal var iptvShownVersion: Long = -1L

    /** Состояние дополнения, которое экран показал в прошлый раз. */
    internal var iptvShownStatus: IptvStatus? = null

    internal val iptvListener: IptvSync.Listener = object : IptvSync.Listener {
        override fun onIptvChanged() {
            if (sessionSuspended || destroyed) return
            handler.removeCallbacks(applyIptvRefresh)
            handler.post(applyIptvRefresh)
        }
    }

    /**
     * Разбирает событие дополнения по [IptvRefreshPlan]: данные, строки и
     * плашка — три разные надобности, и каждая включается только тогда, когда
     * экран действительно отстал от состояния.
     */
    private val applyIptvRefresh: Runnable = Runnable {
        if (destroyed) return@Runnable
        val cache = cache
        val version = if (cache == null) -1L else cache.iptvPublicationVersion()
        val status = IptvSync.get(this).status()
        val plan = IptvRefreshPlan.plan(
            iptvShownVersion, version, iptvShownStatus, status
        )
        iptvShownVersion = version
        iptvShownStatus = status
        if (plan.data && panelsBuilt) {
            // Свежая публикация: её ещё не показывал ни один вид. Панель
            // информации живёт отдельно от событий кэша, поэтому перечитывается
            // здесь (скрытая — для показа, видимая — чтобы не отстать от данных);
            // диалог программы, список и избранное обновляет сам кэш
            // (CHANGE_EPG), и второй раз их трогать незачем.
            if (currentChannel() != null) {
                refreshInfo()
            }
        }
        if (plan.labels) {
            // Строка дополнения живёт в диалоге «Доступность» (перенесена из
            // панелей настроек 06.11.2026): только её подпись и отстаёт от
            // состояния сверки, и только её незачем перерисовывать дважды.
            if (accessibilityPanel != null && accessibilityPanel!!.isOpen()) {
                accessibilityPanel!!.refresh()
            }
        }
        if (plan.chip) {
            updateIptvChip()
        }
    }

    /** Чип о ходе дополнения: включение не должно выглядеть как «ничего не произошло». */
    private fun updateIptvChip() {
        val status = IptvSync.get(this).status()
        if (!status.enabled) return
        if (status.syncing) {
            showChip(getString(R.string.iptv_chip_syncing), CHIP_MS)
        } else if (status.error.isNotEmpty()) {
            showChip(getString(R.string.iptv_chip_failed), CHIP_MS)
        } else if (status.matched > 0) {
            showChip(
                getString(R.string.iptv_chip_done, status.matched, status.programs),
                CHIP_MS
            )
        }
    }

    internal val cacheListener: LiveCache.Listener = object : LiveCache.Listener {
        override fun onCacheChanged(change: Int, channelId: Long) {
            if (sessionSuspended) {
                // В фоне кэш продолжает наполняться, но вид не трогаем:
                // onResume применит готовые данные одним движением.
                return
            }
            if (change == LiveCache.CHANGE_CHANNELS) {
                applyChannelSnapshot()
                // Каналы прочитаны: включённое дополнение из IPTV ждало их.
                IptvSync.get(this@MainActivity).onTunerChannelsReady()
            } else if (change == LiveCache.CHANGE_EPG) {
                if (channelId > 0) {
                    onEpgFromCache(channelId)
                } else {
                    onEpgBulkFromCache()
                }
            } else if (change == LiveCache.CHANGE_IDLE) {
                if (panelsBuilt && startupPrewarmPending) {
                    // Первая волна программы доехала: строки стали видимыми,
                    // измеряем их один раз в скрытом состоянии.
                    schedulePrewarmed = false
                    listPrewarmed = false
                    infoPrewarmed = false
                    favouritePrewarmed = false
                    startupPrewarmPending = false
                }
                if (panelsBuilt && !favouriteProgramsOpen
                    && !favouriteState().personalProgramsSnapshot().isEmpty()) {
                    // Все программы уже в кэше: один точный пересбор панели
                    // после прогрева, не на критическом пути старта.
                    handler.removeCallbacks(refreshFavouritePrograms)
                    handler.post(refreshFavouritePrograms)
                }
                prewarmPanels.run()
            }
        }
    }

    /** Единственная точка подписки: после выдачи прав, до первых чтений.  */

    /**
     * Скрытая подготовка всех диалогов: содержимое строится заранее, по
     * кэшу, а не в момент нажатия. Так первый OK/INFO/←/→ не платит за
     * создание строк.
     */

    /** Предзагрузка программы всех видимых каналов для таймлайна.  */
    internal val prebuildScheduleAllRun: Runnable = object : Runnable {
        override fun run() {
            if (sessionSuspended || !panelsBuilt || scheduleOpen) {
                return
            }
            if (cache != null) {
                cache!!.requestAllEpg()
            }
        }
    }


    /**
     * Раскладка скрытых панелей. `measure/layout` для GONE-вида родитель
     * не делает, поэтому первый показ заново считал бы все строки. Делаем это
     * один раз в фоне окна — к нажатию кнопки панель уже измерена.
     */
    internal val prewarmPanels: Runnable = object : Runnable {
        override fun run() {
            if (sessionSuspended || destroyed || !panelsBuilt || rootView == null) {
                return
            }
            // Одна панель за такт: прежний общий прогон стоил ~70 мс
            // главного потока и давал рывок поверх уже идущего эфира.
            val startedAt = SystemClock.uptimeMillis()
            var warmed = false
            val scheduleReady = epgGrid != null
            // Программа передач — главный диалог: её строки измеряются первыми.
            if (!schedulePrewarmed && !scheduleRowsRendering && scheduleReady) {
                schedulePrewarmed = prewarmPanel(schedulePanel, false)
                warmed = schedulePrewarmed
            }
            if (!warmed && !infoPrewarmed && currentChannel() != null) {
                infoPrewarmed = prewarmPanel(infoPlate, true)
                warmed = infoPrewarmed
            }
            // Список измеряется дольше строк программы и только после них.
            if (!warmed && !listPrewarmed && !scheduleRowsRendering && scheduleReady
                && listPanel != null && !listIndexes.isEmpty()
            ) {
                if (listAdapter != null) {
                    listAdapter!!.notifyDataSetChanged()
                }
                listPrewarmed = prewarmPanel(listPanel, false)
                if (listPrewarmed) {
                    Log.i(
                        TAG, ("BOOT: список каналов измерен скрыто ("
                                + listIndexes.size + " строк)")
                    )
                }
                warmed = listPrewarmed
            }
            if (!warmed && !favouritePrewarmed && favouriteProgramsPanel != null) {
                favouritePrewarmed = prewarmPanel(favouriteProgramsPanel, false)
                warmed = favouritePrewarmed
            }
            if (warmed) {
                Log.i(
                    TAG, ("BOOT: раскладка панели прогрета за "
                            + (SystemClock.uptimeMillis() - startedAt) + " мс")
                )
                if (!schedulePrewarmed || !infoPrewarmed || !listPrewarmed || !favouritePrewarmed) {
                    handler.postDelayed(this, 16)
                }
            }
        }
    }

    /** @return `true`, если панель действительно измерена и разложена.
     */

    /**
     * Каналы из общего кэша: список заменяется снимком, текущий канал
     * находится по id (порядок мог измениться), живая сессия не перезапускается
     * из-за фонового обновления метаданных.
     */

    /** Позиция текущего канала в тюнерном списке (для приоритета прогрева).  */

    /** Индекс канала, который сейчас играет в сессии, по входу и URI.  */


    /** Программа одного канала доехала: обновляем только связанные виды.  */

    /** Из снимка поднялась программа сразу многих каналов.  */

    /**
     * Полноэкранный слой диалога. Фон прозрачный: эфирная картинка под
     * открытым окном не затемняется, иначе пропадает смысл смотреть канал
     * во время работы с диалогом. Само окно остаётся на своей поверхности.
     */

    /** Нижняя панель подробностей: полупрозрачная, по OK/INFO.  */

    /** Программа передач канала: карточка с горизонтальным таймлайном.  */

    /** Вкладка фильтра: подпись и акцентная черта под выбранной.  */

    // MARK: - Программа передач


    /**
     * Строит программу передач из КЭША: панель открывается мгновенно, а свежие
     * данные доезжают фоном и заменяют строки. Провайдер на потоке интерфейса
     * не спрашивается никогда.
     */

    /** Заголовок и вкладки программы передач для выбранного фильтра.  */

    /** Подсвечивает выбранную вкладку фильтра.  */


    /** ←/→: «Все каналы» → «Текущий канал» → «Сетка».  */

    /**
     * Режим «все каналы»: одна строка на тюнерный канал с текущей и следующей
     * передачей. Строки строятся пачками, EPG дочитывается в фоне.
     */

    /** Дочитывает в фоне программу всех тюнерных каналов (устаревшее — по TTL).  */

    /** Обновляет тексты строк режима «все каналы» без перестройки списка.  */

    /** Программа одного канала доехала: обновляем только его строку.  */

    /** Доехавшая программа сделала строку видимой: обновим скрытую раскладку.  */



    /** Одна пачка: строим строки, пока укладываемся в бюджет кадра.  */

    /** Список достроен: выбор, прокрутка к текущей передаче, отчёт о задержке.  */

    /**
     * Строка передачи — общий визуальный контейнер для «Все каналы» и «Текущий
     * канал»: одинаковые отступы, типографика, полоса прогресса и блок отсчёта.
     * Вторую строку заполняет вызывающий: у передачи — описание, у канала — имя.
     */

    /** Строка передачи текущего канала: вторая строка — описание.  */

    /** Название, отсчёт, диапазон и прогресс — одинаково в обоих режимах.  */

    /** Подставляет в готовую строку название, описание и обратный отсчёт.  */

    /** Обновляет обратный отсчёт и прогресс, не перестраивая строки.  */

    /** «До начала 10 мин», «До конца 1 ч 05 мин» или «Закончилась».
     * Служебная фраза набрана тише, длительность остаётся акцентной.  */

    /** Метка «До конца» / «left» тише, значение времени — без изменений.  */


    /** Минуты, а для длинных интервалов — часы и минуты: «25 мин», «1 ч 05 мин».  */


    /** Строка режима «все каналы»: тот же контейнер, что и у передачи.  */

    /** Подставляет в готовую строку канал, текущую и следующую передачу.  */


    /** Скрытые строки (нет данных о передаче) не должны получать фокус.  */


    /** OK в режиме «все каналы» сразу переключает на выбранный канал.  */

    /** Выбранная в программе передача (на таймлайне — под курсором).  */

    /**
     * Выбор на текущую передачу текущего канала (в «Все каналы» — на строку
     * текущего канала): диалог всегда открывается на ней, даже если строки
     * были построены заранее. Пока данных нет, выбор сделает построение строк.
     * 
     * @return true, если строки уже есть и выбор применён
     */

    /** Текущая передача; если её нет — ближайшая будущая, иначе первая строка.  */

    /** `immediate` — при открытии панели ставим прокрутку без анимации.  */

    /**
     * Ставит строку в середину окна прокрутки. Начало списка не сдвигается:
     * у верхних строк прокрутка остаётся на нуле, у последних упирается в
     * конец списка — первая строка всегда остаётся первой на экране.
     * 
     * @return фактическое смещение прокрутки
     */



    /** Компактный полупрозрачный список каналов слева.  */

    /** Отдельная правая панель: только избранные телепередачи.  */




    /** Служебное сообщение по центру (только когда без него нельзя).  */


    /** Плашка-подсказка с явным временем жизни (ввод номера держим весь таймер).  */
    /** Короткая плашка (номер цифрами, избранное, звук): не «строка статистики».  */


    // MARK: - Панель информации

    /** Сбрасывает незавершённый набор номера (переключение канала, список, OK).  */



    /** Мгновенно убирает панель: перед открытием другого окна не должно быть двух.  */

    /** Пересобирает содержимое панели под текущий канал (в том числе скрыто).  */

    /** Звезда в шапке: золотая ★ у избранного канала, приглушённая ☆ у остальных.  */

    /** Фон звезды: нажатие и фокус подсвечивают кнопку, состояние — золотом.  */

    /**
     * Системная картинка в картинке: только API 26+, только при поддержке
     * прошивки и только для видеоканала. На радиоканале окно бессмысленно.
     */

    /** Вход в PiP из панели информации; панель вернётся после выхода.  */

    override fun onPictureInPictureModeChanged(inPip: Boolean, config: Configuration?) {
        super.onPictureInPictureModeChanged(inPip, config)
        if (inPip) {
            if (infoVisible) {
                pipReopenInfo = true
            }
            closeOtherDialogs()
            hideMessage()
            hideChip()
            if (stageShown) {
                hideStage()
            }
            Log.i(TAG, "PIP: режим маленького окна включён")
        } else {
            if (stageShown && stageView != null) {
                stageView!!.startAnimation()
            }
            stageVideoMode = false
            if (pipReopenInfo) {
                pipReopenInfo = false
                showInfo()
            } else if (currentChannel() != null) {
                updateChannelStage()
            }
            Log.i(TAG, "PIP: возврат из маленького окна")
        }
    }

    /** Обводка поверх плашки: заметный фокус на пульте.  */

    /** Фон кнопки «В окно»: нажатие и фокус заметны, состояние — акцент.  */

    /** Блок «сейчас/далее»: главная информация панели.  */


    /** Две колонки характеристик: сигнал, дорожки, звук, качество, доступ, вход.  */



    /** Значение сигнала с цветной точкой состояния.  */


    /** Подпись типа службы канала: «ТВ»/«радио» берутся из ресурсов.  */


    /** Уровень сигнала для строки состояния; пусто, если уровень недоступен.  */

    /** Текст состояния экрана канала с уровнем сигнала, если он известен.  */

    /** Причина отсутствия видео по коду `TvInputManager.VIDEO_UNAVAILABLE_*`.  */





    // MARK: - Программа передач: кэш и фоновые чтения
    /**
     * «Сейчас»/«далее» для текущего канала ИЗ КЭША. Промах кэша заказывает
     * чтение в фоне: панель и экран состояния показываются сразу, строки
     * программы подставляются, когда провайдер ответит.
     */

    /** Раскладывает список передач в две строки: текущая и следующая.  */

    /**
     * Программа канала заказывается в общем кэше: один запрос на канал,
     * свежая запись не перезапрашивается, результат приходит подпиской.
     */

    // MARK: - Экран «цифровое радио»

    /** Канал по идентификатору: панель информации помнит, о ком построена.  */

    /** Позиция канала в общем списке тюнера (`-1` — не найден).  */

    /**
     * Аудиоканал: служба объявлена как AUDIO либо (по факту дорожек) звук есть,
     * видеодорожки нет и видеослой недоступен. Видеоканалы сюда не попадают.
     */

    /** Отладочный показ экрана на любом канале: settings put global … 1.  */

    internal val isVideoReady: Boolean
        /**
         * Видеосигнал объявлен доступным. Важно: строка «видео: недоступно» тоже
         * содержит слово «доступно», поэтому проверка точная — иначе картинка
         * гасла ещё во время настройки, за секунду до реального сигнала.
         */
        get() {
            // Стенд съёмки: картинка подготовлена заранее и не зависит от
            // сессии тюнера, которой в эмуляторе нет.
            shootStand?.let { return it.hasVideo(this, currentIndex) }
            if (live == null || !live!!.isActive()) {
                return false
            }
            // Потеря сигнала сильнее наличия дорожки: при `onVideoUnavailable`
            // тюнер ещё держит описание потока, но аппаратный слой уже чёрный.
            if (live!!.videoStatus() == LiveTv.VIDEO_UNAVAILABLE) {
                return false
            }
            if (live!!.count(TvTrackInfo.TYPE_VIDEO) > 0) {
                return true
            }
            return live!!.videoStatus() == LiveTv.VIDEO_AVAILABLE
        }

    /** Запас удержания картинки; переопределяется отладочным ключом.  */

    /** Один пересчёт экрана канала на пачку событий тюнера (следующим кадром).  */

    /** Панель информации перерисовывается не чаще INFO_REFRESH_MS.  */

    /** Началось переключение: для видеоканала — временный экран состояния.  */

    /**
     * Экран состояния канала: постоянный для аудиоканалов и временный для
     * видеоканала — с начала настройки и ещё [.SWITCH_HOLD_MS] после
     * появления сигнала. Чёрного кадра при переключении больше нет.
     * 
     * 
     * При плохом сигнале события приходят пачками; одинаковое содержимое
     * не перерисовывает экран, а работа ограничена одним обновлением на кадр.
     */

    /** Снимает сторож первого видео: параметры потока уже пришли.  */

    /** Прячет экран состояния канала: живой видеокадр уже виден.  */

    /**
     * Отладочный снимок экрана радио: `settings put global livetv_stage_snapshot 1`. Нужен потому, что `screencap` на этом ТВ
     * возвращает пустой файл, пока жив видеооверлей TvView.
     */

    /**
     * Отладочный снимок ВСЕГО интерфейса (фон, панели, список) без видеослоя:
     * `settings put global livetv_ui_snapshot N`. Нужен для документации и
     * приёмки на ТВ, где `screencap` пуст, пока жив видеооверлей.
     */


    /**
     * PNG кодируется и пишется в фоновом потоке. Растровое изображение уже
     * содержит копию кадра, поэтому главный поток его больше не трогает.
     */


    // MARK: - Диагностические ключи
    /**
     * Перечитывание `Settings.Global` идёт в фоне: на этом классе ТВ это
     * binder-вызов, и повторять его на каждое событие тюнера нельзя. Главный
     * поток видит только готовые поля.
     */



    // MARK: - Разрешение и каналы
    /**
     * Каналы и программа передач доступны с API 23: в Android 5.x TvProvider
     * отдаёт стороннему приложению только его собственные записи, а
     * `READ_TV_LISTINGS` ещё не существует. На 5.x список, программа,
     * избранное и ввод номера не показываются вовсе. Отладочный ключ
     * `livetv_no_listings` включает тот же режим на новом устройстве.
     */


    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String?>,
        grants: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grants)
        subscribeCache()
        // Права только что выданы: сначала канал, панели — после эфира.
        showStartupStage()
        fastTuneFromPrefs()
        loadChannels()
        ensureFavouritesLoaded()
        scheduleDeferredPanels()
    }

    /** Каналы читаем ПОСЛЕ первого кадра: фон окна уже на экране.  */

    /**
     * Android 5.x: список каналов недоступен системно, поэтому после первого
     * кадра настраиваемся напрямую на первый вход тюнера. Всё, что требует
     * канала из TvContract (программа, список, избранное, номер), скрыто.
     */

    /**
     * Откладывает работу до первого кадра. Из [.bootAfterFirstFrame]
     * кадр уже нарисован — работа запускается сразу; если метод позвали
     * раньше, ждём pre-draw, как и прежде.
     */

    /** Поиск входа — в фоне; настройка TvView — на потоке интерфейса.  */

    /**
     * Быстрый старт: настраиваем последний канал по сохранённому входу и URI,
     * не дожидаясь чтения списка TvProvider. Список доедет фоном и уточнит
     * имя, номер и программу; повторной настройки не будет.
     */

    /** Настройка сохранённого канала при старте и после возврата в окно.  */

    /**
     * Панели, избранное и программа передач не нужны для первого канала.
     * Собираем их после того, как эфир уже на экране; нажатие любой клавиши
     * по-прежнему соберёт нужную панель на месте (см. [.ensurePanelsBuilt]).
     */

    /**
     * Прямая настройка входа без URI канала. На части устройств тюнер её
     * принимает; если вход отказывает, остаётся честное пояснение вместо
     * пустого экрана.
     */

    /**
     * Постоянное пояснение для Android 5.x. Это не функция, а причина, по
     * которой список каналов и программа передач не показываются: система не
     * отдаёт их стороннему приложению.
     */


    /** Настройка с учётом диагностической задержки (отделяет кадр окна от видео).  */

    /** Диагностика: отложенная настройка, чтобы отделить первый кадр окна от видео.  */

    // MARK: - Выбор и переключение
    /** Старт на последнем канале; первый запуск — первый канал с входом тюнера.  */


    /**
     * Открывает канал; `true` — переключение принято. Верхней плашки не
     * показывает.
     * 
     * 
     * Изображение и информация о новом канале переключаются сразу: звук
     * старого канала гасится в тот же момент, а настройка не ждёт таймера.
     * Плавным остаётся только нарастание нового звука ([ChannelFader]);
     * системный регулятор не затрагивается.
     */

    /** Настройка выбранного канала: вызывается сразу, без паузы на звук.  */

    /** Отменить незавершённый переход и вернуть слышимость.  */

    /**
     * Сигнал нового канала объявлен: начинаем нарастание. Триггер тот же, что
     * у экрана переключения, — дорожки или доступное видео; поэтому звук
     * возвращается вместе с картинкой, а не по фиксированной задержке.
     */

    /**
     * Соседний канал по нашему списку (пропуская app-link): `delta > 0` —
     * в сторону большего номера, `delta < 0` — меньшего.
     * Если избранные каналы есть, CH± листает только по ним; выбор канала в
     * списке слева при этом настраивает любой канал напрямую.
     */

    /** Канал годится для CH±: тюнерный и, в режиме избранного, отмеченный ★.  */

    /** Предыдущий канал (кнопка `LAST_CHANNEL`).  */

    /**
     * Ближайший канал в направлении `delta` (без переключения).
     * В режиме избранного — ближайший избранный: именно его покажет CH±.
     */


    /** Канал эфирного тюнера (app-link каналы Netflix/Play не тюнятся).  */


    // MARK: - Избранное




    /** Избранное изменилось: предвычисления и кэш сверки больше не годятся.  */


    /**
     * Подготовленный список избранных названий. Нормализация и разбор на слова
     * выполняются один раз, а не на каждую строку списка и обновление экрана.
     */



    /** Заголовок передачи с золотой звездой, если она в избранном.  */


    /** Добавить/убрать передачу по её названию (общая точка для панелей).  */

    /** Проверка избранных передач после доехавшего EPG, без ожидания тика.  */

    /**
     * Если на каком-то канале сейчас идёт избранная передача — переключаемся.
     * Каждый показ обрабатывается один раз: после ручного ухода не возвращаем.
     * 
     * 
     * Сверка названий — регулярные выражения и разбор слов, поэтому она идёт
     * в фоновом потоке. На главный поток возвращается только готовое решение.
     */

    /** Решение фоновой проверки применяется на главном потоке.  */



    /** ★ на зелёной кнопке: добавить/убрать канал из избранного.  */



    // MARK: - Список каналов
    /** Догружает программу всех тюнерных каналов для второй строки списка.  */

    /** Вторая строка канала: текущая передача и сколько до её конца.  */




    /** Пересобирает правую панель: текущая передача + избранные.  */

    /** Текущая передача и все избранные; текущая добавляется временной строкой.  */

    /**
     * Обновляет звёзды строк открытой панели без пересборки: снятая передача
     * остаётся на месте с ☆ до закрытия окна и возвращается повторным OK.
     */


    /** Заголовок строки панели: звезда состояния и название передачи.  */





    /** ★ / зелёная / BOOKMARK в панели: звезда выбранной передачи.  */

    /** Ближайший показ избранной передачи: сначала «сейчас», затем «далее».  */




    // MARK: - Правая панель избранных передач



    /** Из правой панели: открыть таймлайн, чтобы выбрать передачу.  */

    // MARK: - Правило одного диалога
    /**
     * Правило экрана: одновременно открыто только ОДНО диалоговое окно.
     * Перед показом нового закрываются все остальные — включая правую панель
     * настроек. Вызывающий сам решает, вернуть ли панель после закрытия
     * (флаги `returnTo...`): их сброс здесь обязателен, иначе закрытие
     * чужого окна вернуло бы панель под новое.
     */

    /** Сбрасывает намерения вернуть правую панель: диалоги закрываются без неё.  */

    /**
     * Готовит экран к показу диалога и сообщает, была ли открыта правая
     * панель: по этому признаку её вернут после закрытия.
     */

    // MARK: - Настройки и диагностика



    override fun settings(): SettingsStore {
        return settings!!
    }

    override fun channelsForSettings(): List<TvApi.Channel> {
        val indexes: MutableList<Int> = ArrayList<Int>(tunerIndexes)
        Collections.sort<Int>(indexes, object : Comparator<Int> {
            override fun compare(left: Int, right: Int): Int {
                val a = channels.get(left)
                val b = channels.get(right)
                val rankA = settings!!.rankOf(a.id)
                val rankB = settings!!.rankOf(b.id)
                if (rankA != rankB) {
                    return if (rankA < rankB) -1 else 1
                }
                val number: Int = compareChannelNumber(a.number, b.number)
                if (number != 0) {
                    return number
                }
                return a.name.compareTo(b.name, ignoreCase = true)
            }
        })
        val result: MutableList<TvApi.Channel> = ArrayList<TvApi.Channel>()
        for (index in indexes) {
            result.add(channels.get(index))
        }
        return result
    }

    /**
     * Применяет язык и масштаб шрифта к ресурсам уже открытого окна. Новые
     * виды получают строки и размеры сразу; старые пересобираются отдельно,
     * чтобы эфир и TvView не перезапускались.
     */

    /**
     * Пересобирает только интерфейс: экран канала, подсказки, панели и
     * диалоги. Видео и текущая сессия тюнера остаются на месте, канал не
     * перенастраивается. Открытый экран настроек или доступности возвращается
     * на ту же строку.
     */


    override fun onSettingsChanged(recreate: Boolean) {
        if (stageView != null && settings != null) {
            stageView!!.setReduceMotion(settings!!.reduceMotion())
        }
        if (recreate) {
            // Язык, шрифт, контраст и плотность панелей пересобирают только
            // разметку. Активность и тюнер не пересоздаются: эфир продолжает
            // идти, а настройки применяются сразу.
            applyInterfaceConfiguration()
            rebuildInterface()
        }
    }

    /**
     * Есть ли на устройстве системный голосовой движок. Спрашиваем манифест,
     * а не связываемся с сервисом: настройка должна знать это до включения.
     */
    override fun voiceEnginePresent(): Boolean = VoiceAnnouncer.hasEngine(this)

    /**
     * Включает или выключает озвучивание и применяет сразу: при включении
     * движок тут же произносит короткую фразу, поэтому результат слышно, не
     * дожидаясь начала передачи. При выключении недосказанное гасится.
     */
    override fun setVoiceAnnounceEnabled(enabled: Boolean) {
        if (settings != null) {
            settings!!.setVoiceAnnounceEnabled(enabled)
        }
        onSettingsChanged(false)
        val announcer = VoiceAnnouncer.get(this)
        if (enabled) {
            announcer.warmUp()
            // Проба, а не объявление: клавишу нажал человек сам, голос должен
            // прозвучать сейчас, а не встать в очередь за передачей.
            announcer.announceTest(getString(R.string.voice_sample_on))
        } else {
            announcer.stop()
        }
    }

    /**
     * Озвучивает начало передачи, если включён переключатель «Объявлять
     * голосом». Молчит, когда движка нет: о нём человек уже узнал из подписи
     * в настройках, и второй раз напоминать звуком незачем.
     */
    internal fun announceProgramme(title: String?) {
        if (destroyed || title == null || title.isEmpty()) {
            return
        }
        if (settings == null || !settings!!.voiceAnnounceEnabled()) {
            return
        }
        VoiceAnnouncer.get(this).announce(getString(R.string.voice_program_starts, title))
    }

    override fun onChannelLayoutChanged() {
        rebuildNavigationIndexes()
        rebuildListIndexes()
        clampListSelection()
        updateListHeader()
        if (listAdapter != null) {
            listAdapter!!.notifyDataSetChanged()
        }
        if (listView != null) {
            scrollListToSelection()
        }
    }

    override fun openDiagnostics() {
        val fromRight = favouriteProgramsOpen
        // Диагностика переехала в доступность: запоминаем, откуда открыли, и
        // весь стек возврата доступности — closeOtherDialogs() его сотрёт.
        val fromAccessibility = accessibilityPanel != null && accessibilityPanel!!.isOpen()
        val accSettings = returnToSettingsAfterAccessibility
        val accRight = returnToRightSettingsAfterAccessibility
        val accSettingsRight = returnToSettingsReturnRightAfterAccessibility
        showDiagnosticsPanel()
        returnToSettingsAfterDiagnostics = fromRight
        returnToAccessibilityAfterDiagnostics = fromAccessibility
        accessibilityReturnSettingsAfterDiagnostics = accSettings
        accessibilityReturnRightAfterDiagnostics = accRight
        accessibilitySettingsReturnRightAfterDiagnostics = accSettingsRight
    }


    override fun closeSettings() {
        val back = returnToRightSettings
        if (settingsPanel != null) {
            settingsPanel!!.close()
        }
        returnToRightSettings = false
        if (back) {
            showFavouriteProgramsPanel()
            showRightTab(1)
        }
    }

    override fun openAccessibility() {
        val fromSettings = settingsPanel != null && settingsPanel!!.isOpen()
        val settingsReturnRight = returnToRightSettings
        val fromRight = favouriteProgramsOpen
        ensurePanelsBuilt()
        hideMessage()
        hideChip()
        closeOtherDialogs()
        returnToSettingsAfterAccessibility = fromSettings
        returnToSettingsReturnRightAfterAccessibility = settingsReturnRight
        returnToRightSettingsAfterAccessibility = fromRight
        if (accessibilityPanel != null) {
            accessibilityPanel!!.open()
            maybeSaveUiSnapshot()
        }
    }

    override fun closeAccessibility() {
        val backSettings = returnToSettingsAfterAccessibility
        val backRight = returnToRightSettingsAfterAccessibility
        val settingsReturnRight = returnToSettingsReturnRightAfterAccessibility
        if (accessibilityPanel != null) {
            accessibilityPanel!!.close()
        }
        returnToSettingsAfterAccessibility = false
        returnToRightSettingsAfterAccessibility = false
        returnToSettingsReturnRightAfterAccessibility = false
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

    override fun settingsAboutText(): String {
        val build = if ((getApplicationInfo().flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            "debug"
        else
            "release"
        return getString(R.string.settings_about_body, versionName(), versionCode(), build)
    }

    override fun linkAddressValue(): String {
        if (!linkIsRunning()) {
            return ""
        }
        return localIpv4() + ":" + linkPort
    }

    override fun linkTokenValue(): String {
        return linkToken
    }

    override fun linkAddress(): String {
        return linkAddressValue()
    }

    override fun linkToken(): String {
        return linkTokenValue()
    }

    override fun openLinkQr() {
        if (settings == null) {
            settings = SettingsStore.get(this)
        }
        if (!settings!!.linkEnabled()) {
            settings!!.setLinkEnabled(true)
        }
        startLinkServerIfNeeded()
        val address = linkAddress()
        if (TextUtils.isEmpty(address)) {
            showChip(getString(R.string.link_unavailable))
            return
        }
        // QR — единственный диалог на экране: панель настроек под ним не
        // остаётся, иначе карточка QR читается на её фоне.
        val fromSettings = settingsPanel != null && settingsPanel!!.isOpen()
        val settingsReturnRight = returnToRightSettings
        val fromRight = hideRightPanelForDialog()
        returnToSettingsAfterQr = fromSettings
        returnToSettingsReturnRightAfterQr = settingsReturnRight
        if (linkQrPanel == null) {
            ensurePanelsBuilt()
            linkQrPanel = LinkQrPanel(this, this)
            rootView!!.addView(
                linkQrPanel!!.view(), FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        returnToRightSettingsAfterQr = fromRight
        linkQrPanel!!.open(address, settings!!.pairingCode())
        maybeSaveUiSnapshot()
    }

    override fun linkEnabled(): Boolean {
        return settings != null && settings!!.linkEnabled()
    }

    /** Сколько телефонов телевизор помнит как сопряжённые (реестр на диске). */
    override fun pairedDeviceCount(): Int {
        return settings?.linkDeviceCount() ?: 0
    }

    override fun pairedDeviceNames(limit: Int): List<String> {
        return settings?.linkDeviceNames(limit) ?: emptyList()
    }

    override fun newLinkCode() {
        if (settings == null) {
            settings = SettingsStore.get(this)
        }
        settings!!.refreshPairingCode()
        startLinkServerIfNeeded()
        if (linkQrPanel != null && linkQrPanel!!.isOpen()) {
            linkQrPanel!!.open(linkAddress(), settings!!.pairingCode())
        }
        showChip(getString(R.string.link_qr_new_code_done))
    }

    override fun revokeLinkDevices() {
        if (settings == null) {
            settings = SettingsStore.get(this)
        }
        settings!!.revokeLinkToken()
        stopLinkServer()
        startLinkServerIfNeeded()
        if (linkQrPanel != null && linkQrPanel!!.isOpen()) {
            linkQrPanel!!.open(linkAddress(), settings!!.pairingCode())
        }
        showChip(getString(R.string.link_qr_revoked))
    }

    override fun disableLink() {
        if (settings == null) {
            settings = SettingsStore.get(this)
        }
        settings!!.setLinkEnabled(false)
        stopLinkServer()
        closeLinkQr()
        showChip(getString(R.string.link_qr_disabled))
    }

    override fun closeLinkQr() {
        if (linkQrPanel != null) {
            linkQrPanel!!.close()
        }
        val backSettings = returnToSettingsAfterQr
        val backRight = returnToRightSettingsAfterQr
        val settingsReturnRight = returnToSettingsReturnRightAfterQr
        returnToSettingsAfterQr = false
        returnToRightSettingsAfterQr = false
        returnToSettingsReturnRightAfterQr = false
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

    override fun groupCount(): Int {
        // Зашитые группы показывать целиком бессмысленно: в строке настроек
        // считаем группы, в которых кто-то есть.
        val store = favouriteState().groups()
        var filled = 0
        for (group in store.groups()) {
            if (store.groupChannelIds(group.id).isNotEmpty() ||
                store.groupProgramSignatures(group.id).isNotEmpty()
            ) {
                filled++
            }
        }
        return filled
    }

    override fun openFavouriteGroups() {
        openGroupsPanel()
    }


    override fun closeGroups() {
        closeFavouriteGroups()
    }

    /** Диалог групп перерисован: отладочный снимок, если запрос стоит. */
    override fun requestUiSnapshot() {
        maybeSaveUiSnapshot()
    }

    override fun groups(): List<FavouriteGroups.Group> {
        return favouriteState().groups().groups()
    }

    /**
     * Каналы группы в порядке добавления: он и есть порядок в первой очереди
     * вкладки. Берёмся по всем тюнерным каналам, а не по видимому списку: скрытый
     * канал остаётся участником группы и виден в её вкладке. Канал, которого в
     * списке нет (вход пропал), в состав вкладки не попадает — его нечем показать.
     */
    override fun groupChannelMembers(groupId: String): List<TvApi.Channel> {
        val byId = HashMap<String, TvApi.Channel>()
        for (index in tunerIndexes) {
            val channel = channels.get(index)
            byId[channel.id.toString()] = channel
        }
        val result: MutableList<TvApi.Channel> = ArrayList<TvApi.Channel>()
        for (id in favouriteState().groupChannelIds(groupId)) {
            val channel = byId.get(id) ?: continue
            result.add(channel)
        }
        return result
    }

    override fun groupProgramMembers(groupId: String): List<ProgramRef> {
        val result: MutableList<ProgramRef> = ArrayList<ProgramRef>()
        val state = favouriteState()
        // Сигнатуры группы уже идут в порядке добавления: порядок сохраняем.
        for (signature in state.groupProgramSignatures(groupId)) {
            val title = state.programTitle(signature)
            if (title.isNotEmpty()) {
                result.add(ProgramRef(signature, title))
            }
        }
        return result
    }

    override fun allChannelsForGroups(): List<TvApi.Channel> {
        val result: MutableList<TvApi.Channel> = ArrayList<TvApi.Channel>()
        for (index in navigationIndexes) {
            result.add(channels.get(index!!))
        }
        return result
    }

    /** Передачи из программы: ближайшие и будущие, без повторов по названию. */
    override fun availableProgramsForGroups(): List<ProgramRef> {
        val result: MutableList<ProgramRef> = ArrayList<ProgramRef>()
        if (cache == null) {
            return result
        }
        val seen: MutableSet<String> = HashSet<String>()
        val now = System.currentTimeMillis()
        val items: MutableList<Triple<Long, String, String>> = ArrayList()
        for (i in tunerIndexes.indices) {
            val channel = channels.get(tunerIndexes.get(i))
            val entry = cache!!.epg(channel.id) ?: continue
            for (program in entry.programs) {
                if (program.endMs <= now || TextUtils.isEmpty(program.title)) {
                    continue
                }
                val title = program.title.trim { it <= ' ' }
                val signature = programSignature(title)
                if (signature.isEmpty() || !seen.add(signature)) {
                    continue
                }
                items.add(Triple(program.startMs, signature, title))
            }
        }
        items.sortWith(Comparator { a, b ->
            if (a.first != b.first) {
                if (a.first < b.first) -1 else 1
            } else {
                a.third.compareTo(b.third, ignoreCase = true)
            }
        })
        for (i in items.indices) {
            if (i >= PROGRAM_PICKER_MAX) {
                break
            }
            result.add(ProgramRef(items.get(i).second, items.get(i).third))
        }
        return result
    }

    /**
     * Эфирный канал для вкладки «Каналы»: на его строку ставится курсор при
     * входе в группу.
     */
    override fun currentChannelForGroups(): TvApi.Channel? {
        return currentChannel()
    }

    /**
     * Идущая сейчас передача эфирного канала для вкладки «Телепередачи».
     * Без телепрограммы возвращается null — список показывается без отметки
     * эфира.
     */
    override fun currentProgramForGroups(): ProgramRef? {
        val channel = currentChannel() ?: return null
        val store = cache ?: return null
        val entry = store.epg(channel.id) ?: return null
        val now = nowProgram(entry.programs, System.currentTimeMillis()) ?: return null
        val title = now.title.trim { it <= ' ' }
        if (title.isEmpty()) {
            return null
        }
        val signature = programSignature(title)
        if (signature.isEmpty()) {
            return null
        }
        return ProgramRef(signature, title)
    }

    override fun isChannelInGroup(channelId: String, groupId: String): Boolean {
        return favouriteState().isChannelInGroup(channelId, groupId)
    }

    override fun isProgramInGroup(signature: String, groupId: String): Boolean {
        return favouriteState().isProgramInGroup(signature, groupId)
    }

    override fun toggleChannelMembership(channelId: String, groupId: String) {
        val on = !favouriteState().isChannelInGroup(channelId, groupId)
        favouriteState().setChannelInGroup(channelId, groupId, on)
        refreshAfterGroups()
        refreshFavouritePanels()
        showChip(getString(R.string.groups_assigned_channel))
    }

    override fun toggleProgramMembership(
        signature: String, title: String, groupId: String
    ) {
        val on = !favouriteState().isProgramInGroup(signature, groupId)
        favouriteState().setProgramInGroup(signature, title, groupId, on)
        refreshAfterGroups()
        refreshFavouritePanels()
        showChip(getString(R.string.groups_assigned_programme))
    }

    /**
     * Активность группы: пока она включена, все участники считаются избранными.
     * Снятие активности состав не трогает.
     */
    override fun toggleGroupActive(groupId: String) {
        val on = favouriteState().toggleGroupActive(groupId)
        val name = favouriteState().groups().byId(groupId)?.name ?: ""
        // Передачи, уже идущие в эфире из включённой группы, должны сработать
        // сразу: у группы забываются показы её собственных передач, а чужие
        // отмеченные показы остаются — прежнее `clear()` снимало весь реестр, и
        // передачи, о начале которых человек уже узнал, предлагались заново.
        val store = ReminderStore.get(this)
        for (signature in favouriteState().groupProgramSignatures(groupId)) {
            store.forgetShown(signature)
        }
        refreshAfterGroups()
        refreshFavouritePanels()
        showChip(getString(
            if (on) R.string.groups_active_on else R.string.groups_active_off,
            name
        ))
        scheduleFavouriteCheck()
    }

    override fun isGroupActive(groupId: String): Boolean {
        return favouriteState().isGroupActive(groupId)
    }


    override fun openAbout() {
        val fromRight = hideRightPanelForDialog()
        ensureAboutPanel()
        returnToRightSettingsAfterAbout = fromRight
        aboutPanel!!.open()
        maybeSaveUiSnapshot()
    }

    /**
     * Собрать диалог «О программе» и повесить его оверлеем (скрытым).
     * Сама сцена готовится только при открытии диалога: до этого ни GL-поток,
     * ни шейдеры не поднимаются.
     */
    internal fun ensureAboutPanel() {
        if (aboutPanel == null && rootView != null) {
            aboutPanel = AboutPanel(this, this, false)
            rootView!!.addView(
                aboutPanel!!.view(), FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    override fun closeAbout() {
        val wasGamePriority = gameBootPriority
        if (aboutPanel != null) {
            aboutPanel!!.close()
        }
        gameBootPriority = false
        if (wasGamePriority && live == null && booted && !destroyed) {
            // Игра была первым экраном; интерфейс эфира, тюнер и ядро — только сейчас.
            ensureLiveUiBuilt()
            cache = LiveCache.get(this)
            startupLoading = true
            createLiveController()
            ensurePermissionAndStart()
        }
        if (!panelsBuilt) {
            scheduleDeferredPanels()
        }
        val back = returnToRightSettingsAfterAbout
        returnToRightSettingsAfterAbout = false
        if (back) {
            showFavouriteProgramsPanel()
            showRightTab(1)
        }
    }

    /**
     * Идёт полёт игры. Сессия тюнера не закрывается и канал не перестраивается:
     * на время полёта скрывается картинка канала и глушится звук его сессии,
     * на выходе и то и другое возвращается на место.
     */
    override fun setGameMode(active: Boolean) {
        if (gameModeActive == active) {
            return
        }
        gameModeActive = active
        if (active) {
            hideBroadcastForFlight()
        } else {
            showBroadcastAfterFlight()
        }
    }

    /**
     * Полёт: картинка канала уходит за экран, звук сессии — в тишину.
     *
     * Слой именно УВОДИТСЯ, а не скрывается: `visibility = INVISIBLE` уничтожает
     * поверхность `SurfaceView`, вендорский тюнер после этого перестаёт отдавать
     * поток и сам его не возобновляет — после полёта оставался чёрный экран до
     * перестройки канала. Сдвинутый слой поверхность сохраняет: эфир идёт всё
     * время полёта и возвращается сразу, без `tune`.
     */
    internal fun hideBroadcastForFlight() {
        AboutSfx.guard = { reassertGameAudioMute() }
        requestGameAudioFocus()
        handler.removeCallbacks(resumeTune)
        handler.removeCallbacks(restoreTvAudio)
        // Пауза тюнера: скрытая поверхность останавливает поток и звук эфира.
        live?.setVideoVisible(false)
        // Замок сессии — вторая страховка на всё время полёта.
        live?.setSilenceLock(true)
        shadowLive?.setSilenceLock(true)
        multiLive?.setSilenceLock(true)
        if (fader != null) {
            fader!!.hold()
        }
        // Тень кросфейда может держать старый звук: завершаем переход, пока
        // обе сессии уже немые. Прогретую тень не трогаем — она и так в нуле,
        // а её сброс на старте полёта стоил бы кадра.
        if (crossfadePending) {
            finishCrossfade()
        }
        live?.setRelativeVolume(0f)
        val box = liveBox
        if (box != null) {
            liveBoxBeforeFlight = box.visibility
            val width = if (box.width > 0) box.width else resources.displayMetrics.widthPixels
            box.translationX = -width.toFloat()
        }
    }

    /** Конец полёта: слой и звук возвращаются, канал всё это время шёл. */
    internal fun showBroadcastAfterFlight() {
        AboutSfx.guard = null
        live?.setSilenceLock(false)
        shadowLive?.setSilenceLock(false)
        multiLive?.setSilenceLock(false)
        if (fader != null) {
            fader!!.release()
        }
        val box = liveBox
        if (box != null) {
            box.setVisibility(liveBoxBeforeFlight)
            box.translationX = 0f
            box.requestLayout()
            box.invalidate()
        }
        if (live == null) {
            return
        }
        live!!.setVideoVisible(true)
        live!!.setRelativeVolume(1f)
        abandonGameAudioFocus()
        handler.removeCallbacks(resumeTune)
        handler.removeCallbacks(restoreTvAudio)
        handler.postDelayed(resumeTune, RESUME_TUNE_MS)
        handler.postDelayed(restoreTvAudio, RESTORE_AUDIO_MS)
    }


    /** Повторить тишину эфира после остановки игрового трека. */
    private fun reassertGameAudioMute() {
        live?.reassertSilence()
        shadowLive?.reassertSilence()
        multiLive?.reassertSilence()
    }

    /**
     * Игровой аудиоканал: отдельный фокус звука с атрибутами игры. Телевизор
     * на время полёта отдаёт фокус, а после выхода возвращает свой звук.
     */
    private fun requestGameAudioFocus() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val listener = AudioManager.OnAudioFocusChangeListener { }
        gameFocusListener = listener
        if (Build.VERSION.SDK_INT >= 26) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(listener)
                .build()
            audio.requestAudioFocus(request)
            gameFocusRequest = request
        } else {
            @Suppress("DEPRECATION")
            audio.requestAudioFocus(
                listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun abandonGameAudioFocus() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            (gameFocusRequest as? AudioFocusRequest)?.let { audio.abandonAudioFocusRequest(it) }
        } else {
            gameFocusListener?.let { audio.abandonAudioFocus(it) }
        }
        gameFocusRequest = null
        gameFocusListener = null
    }

    /** После паузы тюнера вернуть текущий канал той же настройкой. */
    private val resumeTune = Runnable {
        if (destroyed || gameModeActive || live == null) {
            return@Runnable
        }
        val index = currentIndex
        if (index >= 0 && index < channels.size) {
            tuneAt(index, true)
        }
    }

    /** Вернуть звук канала после перенастройки: главный звук ТВ не глушим. */
    private val restoreTvAudio = Runnable {
        if (destroyed || gameModeActive || live == null) {
            return@Runnable
        }
        live!!.setRelativeVolume(1f)
        if (fader != null) {
            fader!!.restore()
        }
    }

    /**
     * Ярлык игры на рабочем столе.
     * 
     * 
     * Просим лаунчер закрепить ярлык (`requestPinShortcut`, API 26+)
     * и параллельно кладём динамический ярлык — его показывают лаунчеры,
     * которые не умеют закреплять, но открывают список по долгому нажатию.
     * Интент ярлыка тот же, что и у аргумента командной строки, поэтому
     * нажатие на иконку приводит прямо к старту корабля. Где лаунчер
     * ярлыков не поддерживает (ТВ-оболочки часто такие) — честно говорим
     * об этом, а не делаем вид, что всё вышло.
     */
    override fun createGameShortcut() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
            showChip(getString(R.string.game_shortcut_unsupported))
            return
        }
        val shortcuts = getSystemService<ShortcutManager?>(ShortcutManager::class.java)
        if (shortcuts == null) {
            showChip(getString(R.string.game_shortcut_unsupported))
            return
        }
        val intent: Intent = Intent(this, MainActivity::class.java)
            .setAction(ACTION_GAME)
            .putExtra(EXTRA_OPEN, OPEN_GAME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val shortcut = ShortcutInfo.Builder(this, GAME_SHORTCUT_ID)
            .setShortLabel(getString(R.string.game_shortcut_label))
            .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        try {
            val dynamic: MutableList<ShortcutInfo?> = ArrayList<ShortcutInfo?>()
            dynamic.add(shortcut)
            shortcuts.setDynamicShortcuts(dynamic)
        } catch (ignored: Throwable) {
            // Лаунчер без динамических ярлыков: это не ошибка пользователя.
        }
        var requested = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                requested = shortcuts.isRequestPinShortcutSupported()
                if (requested) {
                    shortcuts.requestPinShortcut(shortcut, null)
                }
            } catch (ignored: Throwable) {
                requested = false
            }
        }
        showChip(
            getString(
                if (requested)
                    R.string.game_shortcut_requested
                else
                    R.string.game_shortcut_unsupported
            )
        )
    }

    override fun openChannelSettings() {
        val fromRight = hideRightPanelForDialog()
        ensurePanelsBuilt()
        returnToRightSettings = fromRight
        if (settingsPanel != null) {
            settingsPanel!!.openChannelsOnly()
        }
        maybeSaveUiSnapshot()
    }

    override fun gridChannels(): List<TvApi.Channel> {
        val result: MutableList<TvApi.Channel> = ArrayList<TvApi.Channel>()
        for (index in navigationIndexes) {
            result.add(channels.get(index!!))
        }
        return result
    }

    override fun gridPrograms(channelId: Long): List<TvApi.Program>? {
        val entry = if (cache == null) null else cache!!.epg(channelId)
        return if (entry == null) null else entry.programs
    }

    override fun gridCurrentChannelId(): Long {
        val channel = currentChannel()
        return if (channel == null) -1L else channel.id
    }

    override fun onGridTune(channel: TvApi.Channel?) {
        if (channel == null) {
            return
        }
        val index = channelIndexOf(channel)
        if (index >= 0 && tuneAt(index) && scheduleOpen) {
            closeSchedule()
        }
    }

    override fun gridIsFavourite(title: String?): Boolean {
        return isFavouriteProgram(title)
    }

    override fun onGridFavourite(program: Program?) {
        if (program == null) {
            showChip(getString(R.string.favourite_program_no_title))
            return
        }
        toggleFavouriteProgram(program)
        if (epgGrid != null) {
            epgGrid!!.refresh()
        }
    }

    override fun onGridRemind(channel: TvApi.Channel?, program: Program?) {
        addReminder(channel, program)
    }

    override fun channelCount(): Int {
        return navigationIndexes.size
    }

    override fun favouriteCount(): Int {
        return favouriteState().totalCount()
    }

    override fun exportFavourites() {
        ensureFavouritesLoaded()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.setType("application/json")
        intent.putExtra(Intent.EXTRA_TITLE, "livetv-favourites.json")
        if (intent.resolveActivity(getPackageManager()) == null) {
            exportFavouritesLegacy()
            return
        }
        try {
            startActivityForResult(intent, REQ_EXPORT)
        } catch (e: ActivityNotFoundException) {
            exportFavouritesLegacy()
        }
    }

    override fun importFavourites() {
        ensureFavouritesLoaded()
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.setType("application/json")
        if (intent.resolveActivity(getPackageManager()) == null) {
            importFavouritesLegacy()
            return
        }
        try {
            startActivityForResult(intent, REQ_IMPORT)
        } catch (e: ActivityNotFoundException) {
            importFavouritesLegacy()
        }
    }






    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return
        }
        val uri = data.getData()
        if (requestCode == REQ_EXPORT) {
            exportFavouritesTo(uri!!)
        } else if (requestCode == REQ_IMPORT) {
            importFavouritesFrom(uri!!)
        }
    }


    /** Жёлтая кнопка в программе передач: напомнить о выбранной передаче.  */

    /** Создаёт напоминание для конкретной передачи и показывает плашку.  */

    override fun showSettingsChip(text: String) {
        showChip(text)
    }

    /**
     * Показатели для карточек сетки: восемь главных наверху, остальное ниже
     * списком. Порядок — тот же, что в отчёте, чтобы копия и экран совпадали.
     */
    override fun diagnosticsItems(): List<DiagnosticsPanel.Item> {
        val items: MutableList<DiagnosticsPanel.Item> = ArrayList<DiagnosticsPanel.Item>()
        val channel = currentChannel()
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_signal),
                safe(signalText()), DiagnosticsPanel.SECTION_SIGNAL,
                if (booted && isVideoReady) DiagnosticsCard.TONE_GOOD
                else DiagnosticsCard.TONE_MUTED,
                DiagnosticsCard.ICON_SCREEN, true
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_tracks),
                safe(tracksText()), DiagnosticsPanel.SECTION_SIGNAL,
                DiagnosticsCard.TONE_NEUTRAL, DiagnosticsCard.ICON_SOUND, true
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_quality),
                safe(qualityText()), DiagnosticsPanel.SECTION_SIGNAL,
                DiagnosticsCard.TONE_NEUTRAL, DiagnosticsCard.ICON_GRID, true
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_resolution),
                if (live == null) getString(R.string.diagnostics_unavailable)
                else safe(live!!.videoSize()),
                DiagnosticsPanel.SECTION_SIGNAL,
                DiagnosticsCard.TONE_NEUTRAL, DiagnosticsCard.ICON_TAG, true
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_input),
                if (channel == null)
                    getString(R.string.diagnostics_unavailable)
                else
                    shortId(channel.inputId),
                DiagnosticsPanel.SECTION_SIGNAL,
                DiagnosticsCard.TONE_NEUTRAL, DiagnosticsCard.ICON_INFO, true
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_epg),
                if (cache == null)
                    getString(R.string.diagnostics_unavailable)
                else
                    getString(
                        R.string.diagnostics_epg_value,
                        cache!!.channelCount(), cache!!.epgCount()
                    ),
                DiagnosticsPanel.SECTION_APP,
                DiagnosticsCard.TONE_NEUTRAL, DiagnosticsCard.ICON_CLOCK, true
            )
        )
        // Карточке нужно короткое значение: status() — многострочный дамп для
        // журнала и отчёта, в карточке он превращался в нечитаемую кашу.
        // Подробности остаются в тексте отчёта (diagnosticsReport).
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_session),
                if (live == null) getString(R.string.diagnostics_unavailable)
                else if (live!!.isActive()) getString(R.string.diagnostics_session_active)
                else getString(R.string.diagnostics_session_idle),
                DiagnosticsPanel.SECTION_APP,
                if (live != null && live!!.isActive()) DiagnosticsCard.TONE_GOOD
                else DiagnosticsCard.TONE_MUTED,
                DiagnosticsCard.ICON_SESSION, true
            )
        )
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_version),
                versionName() + " (" + versionCode() + ")", DiagnosticsPanel.SECTION_APP,
                DiagnosticsCard.TONE_NEUTRAL, DiagnosticsCard.ICON_SHIELD, true
            )
        )
        addCompatibilityItems(items)
        items.add(
            DiagnosticsPanel.Item(
                getString(R.string.diagnostics_pvr_storage),
                pvrStorageText(), DiagnosticsPanel.SECTION_DEVICE
            )
        )
        return items
    }

    /**
     * Есть ли съёмный том для PVR. Провайдеру записи нужен внешний носитель;
     * без него запись и пауза скрыты, и диагностика должна это объяснять.
     */




    override fun diagnosticsReport(): String {
        val report = StringBuilder()
        for (item in diagnosticsItems()) {
            report.append(item.label).append(": ").append(item.value).append('\n')
        }
        return report.toString()
    }

    override fun closeDiagnostics() {
        val back = returnToSettingsAfterDiagnostics
        val backAccessibility = returnToAccessibilityAfterDiagnostics
        val accSettings = accessibilityReturnSettingsAfterDiagnostics
        val accRight = accessibilityReturnRightAfterDiagnostics
        val accSettingsRight = accessibilitySettingsReturnRightAfterDiagnostics
        if (diagnosticsPanel != null) {
            diagnosticsPanel!!.close()
        }
        returnToSettingsAfterDiagnostics = false
        returnToAccessibilityAfterDiagnostics = false
        accessibilityReturnSettingsAfterDiagnostics = false
        accessibilityReturnRightAfterDiagnostics = false
        accessibilitySettingsReturnRightAfterDiagnostics = false
        if (backAccessibility) {
            // Возврат в доступность на ту же строку и со своим стеком возврата:
            // BACK из неё снова уведёт туда, откуда её открыли.
            ensurePanelsBuilt()
            returnToSettingsAfterAccessibility = accSettings
            returnToSettingsReturnRightAfterAccessibility = accSettingsRight
            returnToRightSettingsAfterAccessibility = accRight
            if (accessibilityPanel != null) {
                accessibilityPanel!!.open()
            }
        } else if (back) {
            showFavouriteProgramsPanel()
            showRightTab(1)
        }
    }

    override fun copyDiagnostics(text: String) {
        try {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager?
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("LiveTV diagnostics", text))
                showChip(getString(R.string.diagnostics_copied))
            }
        } catch (ignored: Throwable) {
            showChip(getString(R.string.diagnostics_unavailable))
        }
    }

    // MARK: - Отладочная связка с телефоном
    internal val linkHost: TvLinkServer.Host = object : TvLinkServer.Host {
        override fun stateJson(): String {
            return onMainJson(object : Callable<String> {
                override fun call(): String {
                    return buildLinkState()
                }
            })
        }

        override fun channelsJson(): String {
            return onMainJson(object : Callable<String> {
                override fun call(): String {
                    return buildLinkChannels()
                }
            })
        }

        override fun tune(channel: String?): String {
            return onMainJson(object : Callable<String> {
                override fun call(): String {
                    return buildLinkTune(channel ?: "")
                }
            })
        }

        override fun command(action: String?): String {
            return onMainJson(object : Callable<String> {
                override fun call(): String {
                    return buildLinkCommand(action)
                }
            })
        }

        override fun guideJson(): String {
            return onMainJson(object : Callable<String> {
                override fun call(): String {
                    return buildLinkGuide()
                }
            })
        }

        override fun favouriteChannel(id: String?): String {
            return onMainJson(object : Callable<String> {
                override fun call(): String {
                    return buildLinkFavourite(id ?: "")
                }
            })
        }

        override fun favouritesJson(): String {
            return onMainJson(object : Callable<String> {
                override fun call(): String {
                    return buildLinkFavourites()
                }
            })
        }

        override fun favouriteProgram(title: String?): String {
            return onMainJson(object : Callable<String> {
                override fun call(): String {
                    return buildLinkFavouriteProgram(title)
                }
            })
        }

        /**
         * Сопряжение по одноразовому коду: код гасится и телефону выдаётся его
         * собственный токен, который ложится в реестр устройств на диске. Поэтому
         * перезапуск приложения и телевизора вход не отменяет, а отзыв одного
         * секрета не трогает остальные телефоны.
         */
        override fun pairDevice(code: String?, deviceName: String?): String {
            val local = settings ?: return ""
            if (!local.consumePairingCode(code)) return ""
            val device = local.pairLinkDevice(deviceName, System.currentTimeMillis())
            // Открытая панель связки должна показать приход сразу, а не после
            // следующего перерисовывания экрана.
            handler.post { refreshLinkDevices() }
            return device.token
        }

        /** Пускает ли связка секрет: запись реестра устройств или прежний общий токен. */
        override fun tokenAllowed(token: String?): Boolean =
            settings?.linkTokenAllowed(token) == true

        /** Отметка входа устройства в реестре; хранилище само не дёргается чаще раза в минуту. */
        override fun noteDeviceSeen(token: String?) {
            settings?.markLinkDeviceSeen(token, System.currentTimeMillis())
        }

        override fun serverId(): String = settings?.linkServerId() ?: ""

        override fun serverName(): String = Build.MODEL ?: "LiveTV"
    }


    /** Что делает старт связки независимо от транспорта.  */

    /** Сервер связки работает на TvLinkServer.  */



    internal val isDebuggable: Boolean
        get() = isDebuggable(this)














    // MARK: - BACK и выход
    /**
     * BACK закрывает ВЕРХНЕЕ окно (список каналов, панель подробностей, а в
     * будущем — любые новые окна). Приложение BACK НЕ закрывает: выход — только
     * отдельной кнопкой EXIT на пульте либо системной HOME. Приоритет задаётся
     * здесь ОДНИМ списком, чтобы новые окна не заводили своих обработчиков.
     */



    /**
     * Собирает тюнерные каналы в пользовательском порядке и убирает скрытые.
     * Список и CH± используют один и тот же порядок; скрытый канал остаётся
     * доступен по цифрам, но не участвует в листании.
     */





    /** Пустая вкладка избранного остаётся на месте и объясняет, что делать.  */

    /** Синяя кнопка или вкладка: фильтр «только избранные» (в списке или при открытии).  */

    /** Id группы канала или null, если канал вне групп.  */

    /** Перестроить чипы групп над списком избранных каналов.  */




    /** Сдвинуть фильтр по группам; false — дальше вкладок/закрытие.  */






    /**
     * Держит выбранный канал в середине окна списка. У первых строк прокрутка
     * остаётся на нуле: начало списка в середину не сдвигается.
     * 
     * @param immediate true — при открытии панели, без анимации
     */



    /** Клавиши в открытом списке: навигация, выбор, избранное, фильтр, звук.  */



    /** Полупрозрачная панель списка: слева плотнее, к правому краю светлее.  */

    /** Правая панель — зеркало левой: справа плотнее, к левому краю светлее.  */


    // MARK: - Звук
    /**
     * Звук приложения — только ОТНОСИТЕЛЬНАЯ громкость ТВ-сессии
     * ([android.media.tv.TvView.setStreamVolume]). Системный
     * уровень [AudioManager.STREAM_MUSIC] не меняется: телевизор остаётся
     * на громкости, которую выставил владелец.
     * 
     * 
     * Вызывается при старте, когда [android.media.tv.TvView] уже создан,
     * и повторно при каждой настройке канала. Если вид ещё не готов,
     * [ChannelFader] применит уровень после подключения сессии.
     */

    // MARK: - Пульт
    /**
     * Android 5.x: список каналов, программа передач, избранное, INFO и ввод
     * номера недоступны (TvProvider не отдаёт чужие записи). Клавиши этих
     * функций гасим, чтобы не открывались пустые панели; работают только
     * переключение каналов, звук и субтитры.
     */

    /** Переключение без списка: своя сессия TvView, иначе вендорский broadcast.  */

    /**
     * Перехват ДО TvView: он забирает BACK/DPAD себе, поэтому переключение
     * каналов, список, панель информации и избранное решаются здесь.
     *
     * OK разбирается не в момент нажатия, а на отдаче кнопки: короткое нажатие
     * оставляет за экраном его обычное действие, долгое (дольше
     * [OK_LONG_PRESS_MS]) проводится как нажатие клавиши Favorite. Хранение
     * удержания и сборка Favorite-нажатия — в `MainActivityInput.kt`.
     */
    /** Единственный потребитель шины: разбор нажатия по экранам. */
    private val remoteKeySink: RemoteKeyBus.Consumer = object : RemoteKeyBus.Consumer {
        override fun onRemoteKey(key: RemoteKey): Boolean {
            val handled = dispatchAppKeyDown(key.event, key.keyCode)
            if (handled) {
                // Любое принятое нажатие могло открыть или закрыть окно,
                // переключить канал, поставить звезду: телефоны узнают о нём
                // в этом же кадре, а не к следующей сверке сервера.
                notifyLinkStateChanged()
            }
            return handled
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Клавиатура приводится к клавишам пульта на входе: Escape, Backspace и
        // NumPad Enter становятся тем же нажатием, что и с пульта, и дальше
        // экраны видят обычный KeyEvent, не зная, чем его нажали.
        val normalized = RemoteKeyBus.normalize(event)
        val key = normalized.event
        val keyCode = key.getKeyCode()
        val action = key.getAction()
        if (action == KeyEvent.ACTION_UP) {
            if (booted && isOkKey(keyCode)) {
                val decision = finishOkHold(key)
                if (decision != null) {
                    // Долгое OK разобралось в ★ только на отдаче: об этом телефон
                    // тоже узнаёт сразу, а не через 2 с.
                    notifyLinkStateChanged()
                    return decision
                }
            }
            return super.dispatchKeyEvent(event)
        }
        if (action != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event)
        }
        if (booted && isOkKey(keyCode)) {
            beginOkPress(key)
            // Удержание OK не рассылаем повторами: действие по нему одно.
            return true
        }
        if (okHoldDown != null) {
            // Иная клавиша прервала удержание: засчитываем её как короткое OK.
            completeOkHold()
        }
        // Дальше — только через шину: экраны и панели получают нажатие как
        // клавишу пульта и не знают, пришло ли оно с пульта или с клавиатуры.
        return RemoteKeyBus.publish(normalized)
    }

    /**
     * Маршрутизатор нажатия по экранам: боковые панели → переключение
     * телепрограммы → список каналов, программа, правая панель, плашка
     * информации, главный экран. Разбирает и нажатие, собранное из долгого OK
     * (`dispatchFavoriteKey`), поэтому ★ и долгое OK проходят один путь.
     */
    internal fun dispatchAppKeyDown(event: KeyEvent, keyCode: Int): Boolean {
        // Диагностика пульта: по этой строке видно, какой код шлёт кнопка
        // «список каналов»/«избранное» на конкретном пульте.
        Log.i(
            TAG, ("key=" + keyCode + " name=" + KeyEvent.keyCodeToString(keyCode)
                    + " scan=" + event.getScanCode())
        )

        if (keyCode == KeyEvent.KEYCODE_MEDIA_CLOSE || (keyCode == KeyEvent.KEYCODE_BACK
                    && event.getScanCode() == EXIT_SCAN_CODE)
        ) {
            // Отдельная кнопка EXIT на пульте: MEDIA_CLOSE либо BACK с
            // вендорским scan-кодом (как на Skyworth). Клавиатурный Escape сюда
            // не попадает: шина переводит его в BACK до разбора, поэтому выход
            // остаётся за настоящей кнопкой EXIT. HOME обрабатывает система.
            Log.i(
                TAG, ("выход по кнопке EXIT ("
                        + KeyEvent.keyCodeToString(keyCode)
                        + ", scan=" + event.getScanCode() + ")")
            )
            finish()
            return true
        }
        if (!booted) {
            // Идёт запуск: контроллер канала и панели ещё не собраны,
            // обслуживать клавиши нечем — отдаём их системе. BACK остаётся
            // за приложением: по политике BACK не закрывает его, а закрывать
            // на экране подготовки нечего, пусть висит вместо чужой кнопки.
            return keyCode == KeyEvent.KEYCODE_BACK || super.dispatchKeyEvent(event)
        }
        if (multiViewOpen) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (event.getRepeatCount() == 0) {
                    toggleMultiAudio()
                }
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                closeMultiView(false)
                return true
            }
            // Перестройка любого тюнера внутри живого мультивью на этой
            // прошивке клинит вторую (а иногда и основную) сессию до
            // перезапуска процесса — клавиши каналов здесь не обслуживаются
            // и уходят системе вместо глушения в пустоту.
            return super.dispatchKeyEvent(event)
        }
        // Боковые панели берут навигацию, но не клавиши каналов: свободную
        // клавишу разбирает единый маршрутизатор переключения телепрограммы,
        // поэтому настройка, «О программе» и диагностика больше не глушат CH±.
        val openPanels = openRemotePanels()
        for (panel in openPanels) {
            if (panel.handleKey(keyCode, event.getRepeatCount())) {
                return true
            }
        }
        if (routeChannelKey(keyCode, false)) {
            return true
        }
        if (openPanels.isNotEmpty()) {
            // Панель открыта, а маршрутизатор клавишу не взял: остальное уходит
            // системе, как и раньше, — на главном экране его перехватили бы ниже.
            return super.dispatchKeyEvent(event)
        }
        if (keyCode == KeyEvent.KEYCODE_SEARCH) {
            // Поиска в телевизоре больше нет: каналы и так лежат в списке, а
            // отдельный экран с клавиатурой только мешал. Клавишу гасим, чтобы
            // система не позвала чужой поиск.
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_SETTINGS) {
            openSettings()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            handleBack()
            return true
        }

        if (!hasChannelListings()) {
            // Слепая настройка: список каналов недоступен, поэтому часть
            // клавиш обслуживается напрямую сессией или вендорским входом.
            // То, что не обслуживаем, отдаём системе — не глушим в пустоту.
            if (handleWithoutListingsKey(keyCode)) {
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        if (scheduleOpen) {
            if (handleScheduleKey(keyCode, event.getRepeatCount())) {
                return true
            }
        }

        if (favouriteProgramsOpen) {
            if (handleFavouriteProgramsKey(keyCode, event.getRepeatCount())) {
                return true
            }
            if (rightTab == 1) {
                // Правая панель настроек клавишу не обслуживает: пусть её
                // получит система, а не фоновый экран канала.
                return super.dispatchKeyEvent(event)
            }
        }

        if (listOpen) {
            if (handleChannelListKey(keyCode, event.getRepeatCount())) {
                return true
            }
        }

        if (isGuideKey(keyCode)) {
            // GUIDE открывает программу передач — так она работает на
            // телевизорах; повторное нажатие закрывает её обратно.
            if (scheduleOpen) {
                closeSchedule()
            } else {
                openSchedule()
            }
            return true
        }
        if (isChannelListKey(keyCode)) {
            openChannelList()
            return true
        }
        if (infoVisible) {
            // ←/→ ходят по чипам шапки в их визуальном порядке
            // (★ · «Эфир» · «В окно» · «Перенастроить»), OK бьёт по
            // сфокусированному; вне чипов OK остаётся у звезды.
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                moveInfoChipFocus(-1)
                return true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                moveInfoChipFocus(+1)
                return true
            }
            if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                        || keyCode == KeyEvent.KEYCODE_ENTER)
                && event.getRepeatCount() == 0
            ) {
                performInfoChipClick()
                return true
            }
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.getRepeatCount() == 0) {
            // На главном экране «влево» тоже открывает список каналов.
            openChannelList()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.getRepeatCount() == 0) {
            // «Вправо» открывает отдельную панель избранных телепередач.
            showFavouriteProgramsPanel()
            return true
        }
        if (routeChannelKey(keyCode, true)) {
            // Единый маршрутизатор: CH± и стрелки идут к одному шагу по каналам.
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_PROG_GREEN || keyCode == KeyEvent.KEYCODE_BOOKMARK || keyCode == KeyEvent.KEYCODE_STAR) {
            toggleFavouriteOfCurrent()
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
            if (infoVisible) {
                refreshInfo()
            }
            return true
        }
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            startDigitInput(keyCode)
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (digits.length > 0) {
                handler.removeCallbacks(applyDigits)
                val typed = digits.toString()
                digits.setLength(0)
                jumpToNumber(typed)
                return true
            }
            // Видима плашка о начале избранной передачи: OK идёт на неё,
            // программа передач открывается только когда предложения нет.
            val offered = favouriteOfferIndex
            if (offered >= 0 && event.getRepeatCount() == 0) {
                favouriteOfferIndex = -1
                if (tuneAt(offered)) {
                    return true
                }
                showChip(getString(R.string.favourite_program_unavailable))
                return true
            }
            openSchedule()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_INFO) {
            toggleInfo()
            return true
        }
        Log.i(
            TAG, ("клавиша не обработана: key=" + keyCode
                    + " name=" + KeyEvent.keyCodeToString(keyCode)
                    + " scan=" + event.getScanCode())
        )
        return super.dispatchKeyEvent(event)
    }

    // MARK: - Favourites.Listener

    /**
     * Избраное изменилось — обновляем все открытые экраны, показывающие звёзды.
     * Вызывается на главном потоке из Favourites после любой правки: личная
     * отметка, группа, импорт. Единая точка обновления заменяет ручные вызовы
     * refreshOpenWindows() из каждого места, меняющего избранное.
     */
    override fun onFavouritesChanged() {
        if (destroyed) {
            return
        }
        refreshOpenWindows()
    }

    companion object {
        internal const val TAG = "LiveTvAlt"

        /** Системный язык до подмены: к нему возвращает выбор «Системный».  */
        internal var systemLocale: Locale? = null

        /** Системный масштаб шрифта: «Обычный» в приложении не должен его уменьшать.  */
        internal var systemFontScale = 1.0f
        internal const val PREFS = "livetv-alt"
        internal const val KEY_CHANNEL_ID = "channel_id"

        /**
         * Последний успешно настроенный вход и URI. Нужны для быстрого старта:
         * канал открывается по сохранённым данным, не дожидаясь чтения TvProvider.
         */
        internal const val KEY_LAST_INPUT = "last_input_id"
        internal const val KEY_LAST_URI = "last_channel_uri"
        internal const val KEY_LAST_NUMBER = "last_channel_number"
        internal const val KEY_LAST_NAME = "last_channel_name"
        internal const val FAVOURITE_CHECK_MS: Long = 15000

        /** Передач в списке выбора для группы: не перегружаем панель.  */
        internal const val PROGRAM_PICKER_MAX = 400

        /** Как часто фоновый поток перечитывает диагностические ключи Settings.Global.  */
        internal const val DEBUG_FLAGS_MS: Long = 3000

        /** Обновление панели информации при частых событиях тюнера — не чаще.  */
        internal const val INFO_REFRESH_MS: Long = 300

        /** Слова, не влияющие на совпадение названий передач.  */
        internal const val REQ_LISTINGS = 7
        internal const val REQ_EXPORT = 0xE001
        internal const val REQ_IMPORT = 0xE002
        internal const val MESSAGE_MS: Long = 6000

        // Экраны проблемы главного экрана: вместо пустого фона зритель видит
        // оформленную причину. Значения — стабильные номера для журнала.
        internal const val PROBLEM_NONE = 0

        /** В устройстве нет входа ТВ-тюнера (нет TIF или тюнера на плате). */
        internal const val PROBLEM_NO_TUNER = 1

        /** Тюнер есть, но TvProvider вернул пустой список каналов. */
        internal const val PROBLEM_NO_CHANNELS = 2

        /** Каналы есть, но ни один не принадлежит тюнеру (только app-link). */
        internal const val PROBLEM_NO_TUNER_CHANNELS = 3

        /** Список каналов недоступен: Android 5.x или нет READ_TV_LISTINGS. */
        internal const val PROBLEM_NO_ACCESS = 4

        /** Каналы есть, но тюнер отклонил настройку на каждый из них. */
        internal const val PROBLEM_TUNE_FAILED = 5

        /**
         * Фоновая сборка панелей: 4 основных + 3 дополнительных, по одной за такт.
         * Одна сборка всех сразу стоила ~160 мс главного потока на globe — заметный
         * рывок через две секунды после старта; шаги дают кадру пройти между ними.
         */
        internal const val PANEL_WARM_STEPS = 7
        internal const val PANEL_WARM_GAP_MS = 24L

        /**
         * Страховка фоновой загрузки: если экран подготовки так и не был скрыт
         * (тюнер молчит, нет сигнала), панели и остальное собираются всё равно.
         * Срок заведомо больше времени первой настройки: сборка панелей идёт по
         * главному потоку и отобрала бы кадры у тюнера.
         */
        internal const val AFTER_PICTURE_DEADLINE_MS = 6000L

    /**
     * Пауза перед единственным повтором чтения списка каналов, когда провайдер
     * ответил без тюнерных строк: входу тюнера нужно мгновение, чтобы
     * перечислиться после холодного старта процесса.
     */
    internal const val TIF_RETRY_MS = 900L

        /**
         * Сколько висит плашка о начале избранной передачи: её надо успеть
         * прочитать и нажать OK, поэтому дольше обычной подсказки.
         */
        internal const val REMINDER_NOTICE_MS: Long = 9000
        internal const val CHIP_MS: Long = 1800

        /** Окно набора многозначного номера: два-три нажатия должны успеть слиться.  */
        internal const val DIGIT_MS: Long = 2800

        /**
         * Порог долгого нажатия OK: дольше — нажатие клавиши Favorite. Норма
         * Android (ViewConfiguration longPressTimeout ≈ 500 мс), вынесена в
         * константу, чтобы пульт вёл себя одинаково на всех прошивках.
         */
        internal const val OK_LONG_PRESS_MS: Long = 500

        /**
         * Кнопка EXIT на пульте Skyworth/MTK приходит как BACK с этим scan-кодом:
         * вендорский keylayout `mtkinp_events.kl` отображает код 174
         * (KEYCODE_EXIT в `ttxkeymap.ini`) в BACK, а 158 — обычный Return.
         * Без этого различия EXIT лишь показывает подсказку, как BACK.
         */
        internal const val EXIT_SCAN_CODE = 174
        internal const val EPG_TTL_MS: Long = 60000

        /**
         * Сколько длится докрутка списка на одно нажатие: достаточно коротко,
         * чтобы идти в ногу с пультом, и достаточно длинно, чтобы шаг читался
         * как плавный ход, а не как прыжок.
         */
        internal const val LIST_SCROLL_MS: Int = 140

        /** Обновление строки состояния сигнала на экране канала.  */
        internal const val STAGE_NOTE_MS: Long = 1000

        /** Отладочный ключ: показать экран «цифровое радио» на любом канале.  */
        internal const val FORCE_AUDIO_STAGE_KEY = "livetv_force_audio_stage"

        /** Отладочный ключ: сохранить PNG-снимок экрана канала (screencap ТВ режет оверлей).  */
        internal const val STAGE_SNAPSHOT_KEY = "livetv_stage_snapshot"

        /**
         * Плашка переключения гаснет сразу после объявления видеосигнала: короткое
         * удержание (кадр обычно появляется в эти же ~1,5 с) и быстрое затухание,
         * чтобы не закрывать уже пришедшее изображение. Первый РЕАЛЬНЫЙ кадр
         * публичным API не виден (видео идёт sideband-слоем), поэтому точную
         * задержку можно подстроить: settings put global livetv_switch_hold_ms …
         */
        internal const val SWITCH_HOLD_MS: Long = 1500

        /**
         * Тюнер сообщил реальный размер кадра: картинка уже идёт, поэтому экран
         * загрузки можно убрать почти сразу. Это главный путь быстрого старта.
         */
        internal const val VIDEO_SIZE_HOLD_MS: Long = 120

        /**
         * Удержание экрана загрузки на первом канале, если первый видеослой уже
         * показывался. Само первое видео ждёт готовности потока и уходит по
         * [.FIRST_VIDEO_HOLD_MS]; здесь остаётся общий короткий запас.
         */
        internal const val STARTUP_HOLD_MS: Long = 220

        /**
         * Первое включение тюнера: `onVideoAvailable` приходит раньше
         * настоящего потока, поэтому экран канала ждёт готовности по
         * [LiveTv.videoSettled]. Выдержка нужна только на первые кадры
         * аппаратного слоя после последнего объявления видео.
         */
        internal const val FIRST_VIDEO_HOLD_MS: Long = 180

        /**
         * Если готовность потока так и не объявлена — показываем видео без
         * ожидания. По журналу ТВ обновление формата видео приходит через
         * 0,6–1,7 с после раннего `onVideoAvailable`; 2,5 с оставляют запас
         * на медленную настройку и не держат экран дольше необходимого.
         */
        internal const val FIRST_VIDEO_WAIT_MS: Long = 2500

        /**
         * Ожидание описания потока при переключении канала.
         *
         * На опорном ТВ `onTracksChanged` приходит через 0,1–0,3 с после
         * `onVideoAvailable`, поэтому 1,5 с — запас на медленную настройку, за
         * которым плашка уступает картинке даже у канала, который тюнер так и
         * не описал.
         */
        internal const val SWITCH_STREAM_WAIT_MS: Long = 1500
        internal const val SWITCH_FADE_MS: Long = 200
        internal const val SWITCH_HOLD_KEY = "livetv_switch_hold_ms"
        /**
         * Плавное нарастание звука после переключения: относительная громкость
         * ТВ-сессии возвращается к полной за полсекунды. Картинка и информация о
         * канале не ждут звук — старый канал глушится в момент переключения.
         * Системная громкость не меняется, используется
         * [android.media.tv.TvView.setStreamVolume]. Отладочный ключ
         * `livetv_switch_fade_ms` задаёт длительность нарастания (0 — без
         * плавности).
         */
        internal const val SWITCH_AUDIO_FADE_MS: Long = 500

        /** Страховка: сигнал не объявлен — вернуть звук, чтобы не оставить тишину.  */
        internal const val SWITCH_AUDIO_FALLBACK_MS: Long = 2000

        /** Тюнер сообщил о смене канала сам — возвращаем звук после короткой паузы.  */
        internal const val SWITCH_AUDIO_RETUNE_MS: Long = 700
        internal const val SWITCH_AUDIO_FADE_KEY = "livetv_switch_fade_ms"

        /** Пауза перед возвратом канала: поверхность успевает прикрепиться. */
        internal const val RESUME_TUNE_MS: Long = 250L

        /** Возврат звука канала после перенастройки. */
        internal const val RESTORE_AUDIO_MS: Long = 2200L


        /** Отладочный ключ: задержать первую настройку, чтобы измерить первый кадр окна.  */
        internal const val TUNE_DELAY_KEY = "livetv_tune_delay_ms"

        /**
         * Отладочный ключ: принудительный язык интерфейса для проверки локализации
         * (`en`, `ru`, `de`…). Пустое значение или `system` —
         * язык устройства. Те же ключи существуют на устройстве у остальных
         * диагностических переключателей приложения.
         */
        internal const val LOCALE_KEY = "livetv_locale"

        /** Отладочный ключ: сохранить PNG всего интерфейса (без видеослоя) — для документации.  */
        internal const val UI_SNAPSHOT_KEY = "livetv_ui_snapshot"

        /**
         * Запуск игры прямо из ярлыка или из командной строки:
         * `am start -n ru.vpro.android.livetv/.MainActivity --es livetv_open game`
         * или тем же действием `ru.vpro.android.livetv.action.GAME`.
         * Экран «О программе» открывается, и корабль стартует с площадки сам.
         */
        const val EXTRA_OPEN: String = "livetv_open"
        const val OPEN_GAME: String = "game"

        /**
         * Тот же механизм, но без полёта: `--es livetv_open about` открывает
         * диалог «О программе» и оставляет его в обычном виде — карточка со
         * сценой, эфир идёт вокруг него.
         */
        const val OPEN_ABOUT: String = "about"

        /**
         * Открывает диалог групп: `--es livetv_open groups`. Нужен для приёмки
         * панелей на устройствах без списка каналов (эмулятор, слепой режим):
         * из настроек туда ведёт строка «Группы», но клавиша SETTINGS на них
         * достаётся системе.
         */
        const val OPEN_GROUPS: String = "groups"

        /**
         * Открывает настройки: `--es livetv_open settings`. Это вкладка «Настройки»
         * правой панели — туда ведёт клавиша SETTINGS, которую на многих
         * прошивках перехватывает система, так что впрыском из adb в неё не
         * попасть.
         */
        const val OPEN_SETTINGS: String = "settings"

        /**
         * Открывает отладочную галерею состояний иконки эфира:
         * `am start -n ru.vpro.android.livetv/.MainActivity --es livetv_open states`.
         * Только отладочная сборка: в магазинной экрана нет.
         */
        const val OPEN_STATES: String = "states"

        /**
         * Включает стенд съёмки скриншотов:
         * `am start -n ru.vpro.android.livetv/.MainActivity --es livetv_open shoot`.
         * Эмулятор Android TV не имеет тюнера и TvProvider, поэтому без стенда
         * эфир, список каналов и программа передач на нём не снимаются: стенд
         * подкладывает демонстрационные данные и подготовленный кадр картинки.
         * Только отладочная сборка: в магазинной нет ни класса стенда, ни
         * картинки, ни самого экрана.
         */
        const val OPEN_SHOOT: String = "shoot"
        const val ACTION_GAME: String = "ru.vpro.android.livetv.action.GAME"

        /** Идентификатор ярлыка игры в лаунчере.  */
        internal const val GAME_SHORTCUT_ID = "livetv_game"

        /**
         * Отладочный ключ: включить режим Android 5.x (без списка каналов) на любом
         * устройстве, чтобы проверить урезанный интерфейс и скрытие функций.
         */
        internal const val NO_LISTINGS_KEY = "livetv_no_listings"

        /** Отладочный локальный REST-сервер связки с телефоном.  */
        internal const val RECORD_PROBE_KEY = "livetv_record_probe"
        internal const val MULTI_PROBE_KEY = "livetv_multi_probe"

        /** Отладочная проба паузы эфира через timeshift.  */
        internal const val TIMESHIFT_PROBE_KEY = "livetv_timeshift_probe"

        /** Отладочная проба озвучивания: произносит проверочную фразу голосом. */
        internal const val VOICE_PROBE_KEY = "livetv_voice_probe"

        /** Отладочный ключ: 0 — выключить аудиокроссфейд и теневую сессию.  */
        internal const val CROSSFADE_KEY = "livetv_crossfade"
        internal const val LINK_ENABLED_KEY = "livetv_link"
        internal const val LINK_PORT_KEY = "livetv_link_port"
        internal const val LINK_TOKEN_KEY = "livetv_link_token"

        val COLOR_INK: Int = UiTokens.INK
        val COLOR_MUTED: Int = UiTokens.MUTED
        val COLOR_DIM: Int = UiTokens.DIM
        val COLOR_ACCENT: Int = UiTokens.ACCENT
        val COLOR_LIVE: Int = UiTokens.LIVE
        val COLOR_FAV: Int = UiTokens.FAVOURITE
        /** Пустая ☆ нейтральным серым tertiary: тонкий выключенный знак,
         * который показывает место избранного, но не отвлекает внимание. */
        val COLOR_FAV_DIM: Int = UiTokens.withAlpha(UiTokens.DIM, 0x8C)

        internal val COLOR_PANEL_FROM = UiTokens.PANEL_FROM
        internal val COLOR_PANEL_TO = UiTokens.PANEL_TO
        internal val COLOR_PLATE = UiTokens.PLATE
        val COLOR_SELECTED: Int = UiTokens.SELECTED
        internal val COLOR_HAIRLINE = UiTokens.HAIRLINE

        /** Фильтр программы передач: все каналы (по умолчанию) или текущий канал.  */
        internal const val SCHEDULE_FILTER_ALL = 0
        internal const val SCHEDULE_FILTER_CURRENT = 1
        internal const val SCHEDULE_FILTER_GRID = 2

        /**
         * Строки программы передач строятся ПАЧКАМИ в бюджет кадра: панель и
         * заголовок показываются сразу, список наполняется за считанные кадры без
         * одного длинного блока на потоке интерфейса.
         */
        internal const val SCHEDULE_BATCH_MS: Long = 25
        internal fun isDebuggable(context: Context): Boolean {
            return (context.getApplicationInfo().flags
                    and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        }

        internal fun localeOverride(base: Context): Context? {
            if (systemLocale == null) {
                val baseConfig = base.getResources().getConfiguration()
                systemLocale = if (Build.VERSION.SDK_INT >= 24)
                    baseConfig.getLocales().get(0)
                else
                    baseConfig.locale
                systemFontScale = baseConfig.fontScale
            }
            var tag: String? = null
            var fontScale = 1.0f
            try {
                val settings = SettingsStore.get(base)
                if (settings != null) {
                    tag = settings.locale()
                    fontScale = settings.fontScale()
                }
            } catch (ignored: Throwable) {
                // настройки ещё недоступны — работает системный язык
            }
            if (TextUtils.isEmpty(tag) && isDebuggable(base)) {
                // Отладочный язык: Settings.Global — binder-вызов, поэтому в
                // магазинной сборке его на пути к первому кадру нет.
                try {
                    tag = Settings.Global.getString(base.getContentResolver(), LOCALE_KEY)
                } catch (ignored: Throwable) {
                    tag = null
                }
            }
            var locale: Locale? = null
            if (!TextUtils.isEmpty(tag) && !"system".equals(tag, ignoreCase = true)) {
                val candidate = Locale.forLanguageTag(tag)
                if (!TextUtils.isEmpty(candidate.getLanguage())) {
                    locale = candidate
                }
            }
            if (locale == null && fontScale == 1.0f) {
                return base
            }
            val config = Configuration(base.getResources().getConfiguration())
            if (locale != null) {
                config.setLocale(locale)
                Locale.setDefault(locale)
            }
            if (fontScale > 1.0f) {
                // Крупный шрифт приложения не должен оказаться меньше системного.
                config.fontScale = max(fontScale, systemFontScale)
            }
            return base.createConfigurationContext(config)
        }

        /**
         * Что просили открыть: ярлык игры передаёт действие или доп-параметр
         * `livetv_open=game`; `livetv_open=about` — только экран
         * «О программе», без полёта; обычный запуск с домашнего экрана ничего
         * не возвращает.
         */
        internal fun openRequest(intent: Intent?): String? {
            if (intent == null) {
                return null
            }
            if (ACTION_GAME == intent.getAction()) {
                return OPEN_GAME
            }
            val requested = intent.getStringExtra(EXTRA_OPEN)
            return if (OPEN_GAME == requested || OPEN_ABOUT == requested
                || OPEN_GROUPS == requested || OPEN_SETTINGS == requested
                || OPEN_STATES == requested || OPEN_SHOOT == requested)
                requested
            else
                null
        }

        /** Название уже начинается с номера канала: «04 НТВ» или «4 НТВ».  */
        fun channelNameHasNumber(channel: TvApi.Channel?): Boolean {
            if (channel == null || TextUtils.isEmpty(channel.number)
                || TextUtils.isEmpty(channel.name)
            ) {
                return false
            }
            val number = channel.number.trim { it <= ' ' }
            val name = channel.name.trim { it <= ' ' }
            if (name.startsWith(number)) {
                return true
            }
            var end = 0
            while (end < name.length && !Character.isWhitespace(name.get(end)) && name.get(end) != '.') {
                end++
            }
            if (end == 0) {
                return false
            }
            try {
                return name.substring(0, end).toInt() == number.toInt()
            } catch (ignored: NumberFormatException) {
                return false
            }
        }

        internal fun channelLabel(channel: TvApi.Channel): String {
            val number = if (channel.number == null || channel.number.isEmpty())
                "—"
            else
                channel.number
            val name = if (channel.name == null) "" else channel.name
            if (channelNameHasNumber(channel)) {
                return name
            }
            return number + "  " + name
        }

        /**
         * Название канала для строки списка: одиночная цифра номера из всех
         * списков убрана, поэтому подпись строки — только имя. Номер остаётся
         * частью названия, если провайдер прислал его вместе с ним. Для плашек,
         * журналов и ошибок настройки остаётся [channelLabel] с номером.
         */
        internal fun channelListName(channel: TvApi.Channel?): String {
            if (channel == null) {
                return ""
            }
            return if (TextUtils.isEmpty(channel.name)) "—" else channel.name
        }

        internal fun shortProgramTitle(title: String?): String {
            if (title == null) {
                return ""
            }
            val value = title.trim { it <= ' ' }
            return if (value.length <= 42) value else value.substring(0, 41)
                .trim { it <= ' ' } + "…"
        }

        internal fun nowProgram(programs: List<Program>?, nowMs: Long): Program? {
            if (programs == null) {
                return null
            }
            for (i in programs.indices) {
                val program = programs.get(i)
                if (program.startMs <= nowMs && nowMs < program.endMs) {
                    return program
                }
            }
            return null
        }

        internal fun nextProgram(programs: List<Program>?, nowMs: Long): Program? {
            if (programs == null) {
                return null
            }
            var best: Program? = null
            for (i in programs.indices) {
                val program = programs.get(i)
                if (program.startMs > nowMs
                    && (best == null || program.startMs < best.startMs)
                ) {
                    best = program
                }
            }
            return best
        }

        /** Имя документа SAF; на старых прошивках — последний сегмент URI.  */
        internal fun documentName(context: Context, uri: Uri): String {
            var cursor: Cursor? = null
            try {
                cursor = context.getContentResolver().query(
                    uri,
                    arrayOf<String>(OpenableColumns.DISPLAY_NAME),
                    null, null, null
                )
                if (cursor != null && cursor.moveToFirst()) {
                    val name = cursor.getString(0)
                    if (name != null && !name.isEmpty()) {
                        return name
                    }
                }
            } catch (ignored: Throwable) {
                // провайдер не отдал имя — покажем URI
            } finally {
                if (cursor != null) {
                    try {
                        cursor.close()
                    } catch (ignored: Throwable) {
                        // курсор уже закрыт
                    }
                }
            }
            val last = uri.getLastPathSegment()
            return if (last == null || last.isEmpty()) uri.toString() else last
        }

        internal fun safe(value: String?): String {
            return if (value == null || value.isEmpty())
                "—"
            else
                value.replace('\n', ' ')
        }

        internal fun parseSetting(value: String, fallback: Int): Int {
            try {
                return value.toInt()
            } catch (ignored: Throwable) {
                return fallback
            }
        }

        /**
         * Порядок двух номеров списка. Правило вынесено в [ChannelNumber]:
         * номер — число, поэтому «05» и «5» дают один и тот же порядок.
         */
        internal fun compareChannelNumber(left: String, right: String): Int =
            ChannelNumber.compare(left, right)

        /** Список каналов по кнопке эфира/списка на пульте.  */
        /**
         * Клавиши списка каналов. GUIDE здесь больше нет: по стандарту
         * телевизоров она открывает программу передач, а список каналов
         * остаётся за MENU и красной.
         */
        internal fun isChannelListKey(keyCode: Int): Boolean {
            return keyCode == KeyEvent.KEYCODE_TV_CONTENTS_MENU || keyCode == KeyEvent.KEYCODE_TV_MEDIA_CONTEXT_MENU || keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_PROG_RED
        }

        /** GUIDE — программа передач, как на любом телевизоре. */
        internal fun isGuideKey(keyCode: Int): Boolean {
            return keyCode == KeyEvent.KEYCODE_GUIDE
        }

        /**
         * Подписи для служебной информации: слова в нужном падеже и человеческие
         * названия для чисел TvContract (кодек/разрешение/язык не выдумываются,
         * при неизвестном значении показывается как есть).
         */
        internal fun resolutionLabel(raw: String?): String {
            if (raw == null || raw.isEmpty()) {
                return ""
            }
            if ("1" == raw) {
                return "SD"
            }
            if ("2" == raw) {
                return "HD"
            }
            if ("3" == raw) {
                return "FHD"
            }
            if ("4" == raw) {
                return "UHD"
            }
            return raw
        }

        /** Провайдер иногда кладёт в описание заглушку — её не показываем.  */
        internal fun meaningfulDescription(text: String?): String {
            if (text == null) {
                return ""
            }
            val value = text.trim { it <= ' ' }
            if (value.isEmpty()) {
                return ""
            }
            val lower = value.lowercase()
            if ("description" == lower || "описание" == lower
                || "n/a" == lower || "-" == lower
            ) {
                return ""
            }
            return value
        }

        /** Каналы аудиодорожки: поле тоже читается с защитой (вендор режет API).  */
        internal fun audioChannelCount(track: TvTrackInfo?): Int {
            if (track == null) {
                return 0
            }
            try {
                return track.getAudioChannelCount()
            } catch (ignored: Throwable) {
                return 0
            }
        }

        /**
         * Подавление раскладки на время пакетного наполнения списка есть только
         * с API 29. На Android 6–9 строки добавляются обычным порядком: программа
         * передач строится теми же пачками, теряется лишь оптимизация раскладки.
         */
        internal fun setLayoutSuppressed(group: ViewGroup?, suppressed: Boolean) {
            if (group == null || Build.VERSION.SDK_INT < 29) {
                return
            }
            group.suppressLayout(suppressed)
        }
    }
}
