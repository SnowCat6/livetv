// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Шторка настроек мобильной версии: напоминания и озвучивание голосом.
 *
 * На телевизоре эти два пункта живут в панели настроек, куда попадают пультом.
 * У телефона такой панели нет, и то же самое собрано здесь в виде шторки
 * экрана «Эфир» — в той же вёрстке, что панель сведений: затемнение, ручка,
 * прокручиваемая карточка и заголовок с крестиком.
 *
 * Кнопки «Закрыть» внизу нет: шторка снимается крестиком, касанием затемнения и
 * `BACK`, а дублировать то же действие крупной кнопкой внизу карточки незачем —
 * до неё ещё и дотягиваться через всю прокрутку.
 *
 * Класс только показывает состояние и сообщает о касаниях. Решения — писать ли
 * настройку, спрашивать ли право, перестраивать ли будильники — принимает [Host],
 * то есть `PhoneActivity`: у шторки нет права на диск и на системные диалоги.
 *
 * Системные ограничения шторка снять не может, поэтому по каждому из них даёт
 * переход: `Напоминания` ведут в системные права уведомлений и в настройки точных
 * будильников, `Объявлять голосом` — в системный экран голосового движка. Кнопка
 * видна ровно пока ограничение есть: `refresh()` перечитывает состояние и убирает
 * её, как только человек справился в системе.
 *
 * Автор: SnowCat.
 */
internal class PhoneSettingsPanel(private val host: Host) {

    // MARK: - Контур

    /** Что шторка просит у экрана. */
    interface Host {
        /** Контекст для ресурсов и размеров. */
        fun panelContext(): Context

        /** Ландшафтная ли сейчас раскладка. */
        fun panelLandscape(): Boolean

        /** Боковые отступы содержимого — те же, что у ленты программы. */
        fun panelSidePadding(): Int

        /** Выбраны ли напоминания. */
        fun remindersOn(): Boolean

        /** Выбрано ли озвучивание. */
        fun voiceOn(): Boolean

        /** Есть ли в системе голосовой движок. */
        fun voiceEnginePresent(): Boolean

        /** Ограничена ли озвучка системой: движка нет или он не отвечает. */
        fun voiceBlocked(): Boolean

        /** Разрешено ли показывать уведомления (канал не выключен в системе). */
        fun notificationsAllowed(): Boolean

        /** Не выдано ли системное право на уведомления. */
        fun notificationPermissionMissing(): Boolean

        /** Разрешено ли ставить точные будильники (без них уведомление запаздывает). */
        fun exactAlarmsAllowed(): Boolean

        /** Сколько показов намечено будильниками. */
        fun plannedAirings(): Int

        /** Применяет переключение напоминаний. */
        fun setRemindersOn(value: Boolean)

        /** Применяет переключение озвучивания. */
        fun setVoiceOn(value: Boolean)

        /** Открывает системные настройки уведомлений приложения. */
        fun openNotificationSettings()

        /** Открывает системный экран точных будильников приложения. */
        fun openExactAlarmSettings()

        /** Открывает системный экран голосового движка. */
        fun openVoiceSettings()

        /** Произносит короткую фразу, чтобы голос было слышно сразу. */
        fun speakSample()

        /** Показывает короткое сообщение поверх экрана. */
        fun showMessage(text: String)

        /** Закрывает шторку. */
        fun closePanel()
    }

    // MARK: - Вложенные типы

    /**
     * Строка настройки: карточка [card] (строка с заголовком и переключателем,
     * пояснение и всё, что добавлено ниже), пояснение [sub] и сам переключатель
     * [toggle].
     */
    private class Row(
        @JvmField val card: LinearLayout,
        @JvmField val sub: TextView,
        @JvmField val toggle: PhoneSwitch
    )

    // MARK: - Свойства

    private val context: Context = host.panelContext()

    private var remindersRow: Row? = null
    private var remindersPlanned: TextView? = null
    private var remindersAction: TextView? = null
    private var remindersAlarms: TextView? = null
    private var voiceRow: Row? = null
    private var voiceAction: TextView? = null
    private var voiceProbe: TextView? = null

    // MARK: - Публичные методы

    /** Собирает содержимое шторки и ставит текущее состояние. */
    fun build(): LinearLayout {
        val content = LinearLayout(context)
        content.orientation = LinearLayout.VERTICAL
        val side = host.panelSidePadding()
        content.setPadding(side, dp(18f), side, dp(12f))
        content.addView(buildHeader(), matchWrap())

        val hint = text(context.getString(R.string.phone_settings_hint), 11.5f, PhoneUi.DIM, false)
        hint.setLineSpacing(dp(2f).toFloat(), 1f)
        content.addView(hint, spaced(6f))

        // Напоминания: пояснение, счётчик намеченных показов и переходы туда,
        // где система держит ограничение: права уведомлений и точные будильники.
        val reminders = addSettingRow(content, R.string.settings_reminders) {
            host.setRemindersOn(it)
        }
        remindersPlanned = text("", 11f, PhoneUi.DIM, false).also {
            reminders.card.addView(it, spaced(4f))
        }
        remindersAction = actionButton(R.string.phone_reminders_open_settings) {
            host.openNotificationSettings()
        }.also { reminders.card.addView(it, spaced(10f)) }
        remindersAlarms = actionButton(R.string.phone_reminders_open_alarms) {
            host.openExactAlarmSettings()
        }.also { reminders.card.addView(it, spaced(8f)) }
        remindersRow = reminders

        content.addView(PhoneUi.hairline(context), spaced(16f))

        // Озвучивание: переход к системному голосовому движку, пока говорить
        // нечем, и кнопка пробы — её слышно сразу, а не когда начнётся передача.
        val voice = addSettingRow(content, R.string.settings_voice) { host.setVoiceOn(it) }
        voiceAction = actionButton(R.string.phone_voice_open_settings) {
            host.openVoiceSettings()
        }.also { voice.card.addView(it, spaced(10f)) }
        voiceProbe = actionButton(R.string.voice_probe_phrase) { host.speakSample() }
            .also { voice.card.addView(it, spaced(8f)) }
        voiceRow = voice

        val footer = text(context.getString(R.string.phone_settings_footer), 10.5f, PhoneUi.DIM, false)
        footer.setLineSpacing(dp(2f).toFloat(), 1f)
        content.addView(footer, spaced(20f))

        refresh()
        return content
    }

    /**
     * Перечитывает состояние и обновляет подписи на месте: настройка
     * применяется сразу, а пересборка шторки сбросила бы прокрутку. Здесь же
     * решается, какие переходы в системные настройки нужны сейчас: ограничение
     * снято — кнопка уходит, Появилось — возвращается.
     */
    fun refresh() {
        val reminders = remindersRow ?: return
        val voice = voiceRow ?: return
        val on = host.remindersOn()
        val blocked = !host.notificationsAllowed()
        val noPermission = host.notificationPermissionMissing()
        reminders.toggle.setChecked(on, false)
        reminders.sub.text = context.getString(
            when {
                !on -> R.string.phone_reminders_sub_off
                blocked -> R.string.phone_reminders_sub_blocked
                else -> R.string.phone_reminders_sub_on
            }
        )
        val count = host.plannedAirings()
        val planned = remindersPlanned ?: return
        val plannedText = if (on && count > 0)
            context.getString(R.string.phone_reminders_planned, count) else ""
        planned.text = plannedText
        planned.visibility = if (plannedText.isEmpty()) View.GONE else View.VISIBLE

        // Право на уведомления и запрет канала лечатся в одном системном экране,
        // поэтому кнопка одна, но с честной подписью по тому, чего не хватает.
        val action = remindersAction ?: return
        val needNotifications = blocked || noPermission
        action.visibility = if (needNotifications) View.VISIBLE else View.GONE
        if (needNotifications) {
            action.setText(
                if (noPermission) R.string.phone_reminders_grant_permission
                else R.string.phone_reminders_open_settings
            )
        }
        // Точные будильники ограничивают напоминание, только когда оно включено:
        // иначе будильник не ставится вовсе и вести человека некуда.
        val alarms = remindersAlarms ?: return
        val needAlarms = on && !host.exactAlarmsAllowed()
        alarms.visibility = if (needAlarms) View.VISIBLE else View.GONE

        val voiceOn = host.voiceOn()
        val engine = host.voiceEnginePresent()
        val voiceBlocked = host.voiceBlocked()
        voice.toggle.setChecked(voiceOn, false)
        voice.sub.text = context.getString(
            when {
                !engine -> R.string.phone_voice_sub_no_engine
                voiceBlocked -> R.string.phone_voice_sub_broken
                voiceOn -> R.string.phone_voice_sub_on
                else -> R.string.phone_voice_sub_off
            }
        )
        val toSpeech = voiceAction ?: return
        toSpeech.visibility = if (voiceBlocked) View.VISIBLE else View.GONE
        val probe = voiceProbe ?: return
        probe.visibility = if (!voiceBlocked && voiceOn) View.VISIBLE else View.GONE
    }

    // MARK: - Приватные методы

    /** Заголовок шторки и крестик: тот же верх, что у панели сведений. */
    private fun buildHeader(): LinearLayout {
        val header = LinearLayout(context)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val title = text(context.getString(R.string.settings_title), 20f, PhoneUi.INK, true)
        header.addView(title, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = text("\u00d7", 24f, PhoneUi.MUTED, false)
        close.gravity = Gravity.CENTER
        close.contentDescription = context.getString(R.string.phone_info_close)
        close.setOnClickListener { host.closePanel() }
        header.addView(close, wrap(dp(40f), dp(40f)))
        return header
    }

    /**
     * Строка настройки: заголовок и переключатель в одной строке, пояснение —
     * отдельной полосой на всю ширину под ними.
     *
     * Пояснение живёт вне строки с переключателем намеренно: в прежней вёрстке
     * оно лежало в одной колонке с заголовком, ширина колонки считалась за
     * вычетом переключателя, и длинный текст переносился узкой лентой, а сам
     * переключатель, выровненный по центру колонки, оказывался напротив
     * середины пояснения — глаз читал его не в строке параметра. Теперь
     * заголовок один в своей строке слева, переключатель справа на той же
     * линии, а пояснение, счётчик и переходы в системные экраны занимают всю
     * ширину карточки.
     *
     * Касание строки целиком ведёт себя как касание переключателя — по цели
     * 48 dp попасть в дорожку на телефоне труднее, чем в строку.
     */
    private fun addSettingRow(
        parent: LinearLayout, titleRes: Int, onChange: (Boolean) -> Unit
    ): Row {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.VERTICAL
        row.minimumHeight = dp(56f)
        row.background = PhoneUi.ripple(
            context, PhoneUi.rounded(context, UiTheme.Surface.ghostSoft, 14f)
        )
        row.isClickable = true
        row.isFocusable = true
        row.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))

        // Верхняя строка: название параметра и переключатель. Заголовок берёт
        // всю оставшуюся ширину и держится одной строкой — переключатель обязан
        // стоять на линии названия, а не съезжать по центру высокого блока.
        val line = LinearLayout(context)
        line.orientation = LinearLayout.HORIZONTAL
        line.gravity = Gravity.CENTER_VERTICAL
        val title = text(context.getString(titleRes), 15f, PhoneUi.INK, true)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        line.addView(title, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Роль элемента управления несёт сам переключатель: у него есть и
        // подпись, и состояние. Строка нажимаема ради цели во всю ширину, но
        // отдельным узлом TalkBack ей быть незачем — безымянная нажимаемая
        // строка перед тем же переключателем давала второй проход фокуса по
        // одному элементу; название рядом с ним повторяет его подпись.
        row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        title.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val toggle = PhoneSwitch(context)
        toggle.onChange = onChange
        toggle.contentDescription = context.getString(titleRes)
        line.addView(toggle, wrap(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        row.addView(line, matchWrap())

        // Пояснение — на всю ширину карточки, под строкой с переключателем.
        val sub = text("", 11.5f, PhoneUi.MUTED, false)
        sub.setLineSpacing(dp(2f).toFloat(), 1f)
        row.addView(sub, spaced(4f))
        row.setOnClickListener { toggle.performClick() }

        parent.addView(row, matchWrap())
        return Row(row, sub, toggle)
    }

    /**
     * Переход в системные настройки: та же акцентная обводка, что у кнопок
     * телефона, но цель не меньше 48 dp и подпись в полке по центру — по такой
     * кнопке палец попадает с первого касания, даже когда под ней ещё одна.
     */
    private fun actionButton(labelRes: Int, action: () -> Unit): TextView {
        val view = text(context.getString(labelRes), 12.5f, PhoneUi.ACCENT, true)
        view.gravity = Gravity.CENTER
        view.minimumHeight = dp(48f)
        view.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        view.background = PhoneUi.ripple(
            context,
            PhoneUi.stroke(
                context, UiTheme.Surface.ghostSoft, UiTheme.Line.accentStroke, 1f, 14f
            )
        )
        view.isClickable = true
        view.isFocusable = true
        view.setOnClickListener { action() }
        return view
    }

    private fun text(value: CharSequence, sizeSp: Float, color: Int, bold: Boolean): TextView =
        PhoneUi.text(context, value, sizeSp, color, bold)

    private fun matchWrap(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    private fun wrap(width: Int, height: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(width, height)

    private fun spaced(topDp: Float): LinearLayout.LayoutParams {
        val params = matchWrap()
        params.topMargin = dp(topDp)
        return params
    }

    private fun dp(value: Float): Int = PhoneUi.dp(context, value)
}
