// Автор: SnowCat.
@file:SuppressLint("WrongConstant")
@file:Suppress("unused", "MemberVisibilityCanBePrivate")

package ru.vpro.android.livetv

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.Cursor
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Тонкая обёртка над публичным Android TV API (TIF): входы, их состояние,
 * каналы и программы через [TvContract], видимость входов и CEC.
 *
 * Ничего не пишет в систему: все методы — чтение или подготовка данных.
 * Изменяющие действия (тюн, переключение входа, громкость) живут в
 * MainActivity, потому что требуют TvView или широковещания.
 *
 * Автор: SnowCat.
 */
object TvApi {

    private const val TAG = "TvApi"

    /** Ключ скрытых входов; измерено: живёт в Settings.Secure, URL-encoded. */
    @JvmField
    val HIDDEN_KEY: String = "tv_input_hidden_inputs"

    /**
     * Разрешение на все каналы/программы. На стенде объявлено самим
     * com.android.providers.tv с уровнем dangerous.
     */
    @JvmField
    val PERMISSION_READ_TV_LISTINGS: String = "android.permission.READ_TV_LISTINGS"

    /** Потолок строк каналов/программ в одном ответе (экран и отчёт). */
    @JvmField
    val MAX_CHANNELS: Int = 300

    @JvmField
    val MAX_PROGRAMS: Int = 60

    // MARK: - Проекции колонок

    /**
     * Полный набор колонок канала. Базовые есть с API 21; browsable и
     * locked открыты в API 26, video_resolution и scrambled — в API 31.
     */
    private val CHANNEL_PROJECTION_FULL = arrayOf(
        TvContract.Channels._ID,
        TvContract.Channels.COLUMN_DISPLAY_NUMBER,
        TvContract.Channels.COLUMN_DISPLAY_NAME,
        TvContract.Channels.COLUMN_INPUT_ID,
        TvContract.Channels.COLUMN_SERVICE_TYPE,
        TvContract.Channels.COLUMN_TYPE,
        TvContract.Channels.COLUMN_VIDEO_FORMAT,
        TvContract.Channels.COLUMN_VIDEO_RESOLUTION,
        TvContract.Channels.COLUMN_BROWSABLE,
        TvContract.Channels.COLUMN_LOCKED,
        TvContract.Channels.COLUMN_SCRAMBLED,
        TvContract.Channels.COLUMN_TRANSPORT_STREAM_ID,
        TvContract.Channels.COLUMN_DESCRIPTION
    )

    /** Колонки, которые TvProvider знает с API 21. */
    private val CHANNEL_PROJECTION_STANDARD = arrayOf(
        TvContract.Channels._ID,
        TvContract.Channels.COLUMN_DISPLAY_NUMBER,
        TvContract.Channels.COLUMN_DISPLAY_NAME,
        TvContract.Channels.COLUMN_INPUT_ID,
        TvContract.Channels.COLUMN_SERVICE_TYPE,
        TvContract.Channels.COLUMN_TYPE,
        TvContract.Channels.COLUMN_VIDEO_FORMAT,
        TvContract.Channels.COLUMN_BROWSABLE,
        TvContract.Channels.COLUMN_LOCKED,
        TvContract.Channels.COLUMN_TRANSPORT_STREAM_ID,
        TvContract.Channels.COLUMN_DESCRIPTION
    )

    /** Минимум, без которого список каналов не построить (запасной вариант). */
    private val CHANNEL_PROJECTION_MIN = arrayOf(
        TvContract.Channels._ID,
        TvContract.Channels.COLUMN_DISPLAY_NUMBER,
        TvContract.Channels.COLUMN_DISPLAY_NAME,
        TvContract.Channels.COLUMN_INPUT_ID,
        TvContract.Channels.COLUMN_SERVICE_TYPE,
        TvContract.Channels.COLUMN_TYPE,
        TvContract.Channels.COLUMN_VIDEO_FORMAT,
        TvContract.Channels.COLUMN_DESCRIPTION
    )

    private val PROGRAM_PROJECTION = arrayOf(
        TvContract.Programs._ID,
        TvContract.Programs.COLUMN_CHANNEL_ID,
        TvContract.Programs.COLUMN_TITLE,
        TvContract.Programs.COLUMN_EPISODE_TITLE,
        TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS,
        TvContract.Programs.COLUMN_END_TIME_UTC_MILLIS,
        TvContract.Programs.COLUMN_SHORT_DESCRIPTION,
        TvContract.Programs.COLUMN_CONTENT_RATING
    )

    // MARK: - Форматтеры времени

    /**
     * Форматтеры времени кэшируются на поток: SimpleDateFormat не
     * потокобезопасен, а создавать его на каждую строку списка слишком дорого
     * для слабого телевизора.
     */
    private val TIME_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm", Locale.US)
    }

    private val DATE_TIME_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("dd.MM HH:mm", Locale.US)
    }

    // MARK: - Сервис

    @JvmStatic
    fun tim(context: Context): TvInputManager? =
        context.applicationContext.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager

    /** Все входы устройства, отсортированные по типу и подписи. */
    @JvmStatic
    fun inputs(context: Context): List<TvInputInfo> {
        val manager = tim(context)
        if (manager == null) return mutableListOf()
        val out = mutableListOf<TvInputInfo>()
        val raw = manager.tvInputList
        if (raw != null) {
            out.addAll(raw)
        }
        out.sortWith(Comparator { a, b ->
            val ta = a?.type ?: 0
            val tb = b?.type ?: 0
            if (ta != tb) return@Comparator if (ta < tb) -1 else 1
            val la = if (a != null) label(a) else ""
            val lb = if (b != null) label(b) else ""
            la.compareTo(lb, ignoreCase = true)
        })
        return out
    }

    /** Состояние входа или -1, если такого входа нет. */
    @JvmStatic
    fun state(context: Context, inputId: String?): Int {
        val manager = tim(context)
        if (manager == null || inputId.isNullOrEmpty()) return -1
        return try {
            manager.getInputState(inputId)
        } catch (_: IllegalArgumentException) {
            -1
        }
    }

    /** Имя типа входа в домене TvInputInfo.TYPE_* (не HAL-домен дампов). */
    @JvmStatic
    fun typeName(type: Int): String = when (type) {
        TvInputInfo.TYPE_TUNER -> "TYPE_TUNER (0)"
        TvInputInfo.TYPE_OTHER -> "TYPE_OTHER (1000)"
        TvInputInfo.TYPE_COMPOSITE -> "TYPE_COMPOSITE (1001)"
        TvInputInfo.TYPE_SVIDEO -> "TYPE_SVIDEO (1002)"
        TvInputInfo.TYPE_SCART -> "TYPE_SCART (1003)"
        TvInputInfo.TYPE_COMPONENT -> "TYPE_COMPONENT (1004)"
        TvInputInfo.TYPE_VGA -> "TYPE_VGA (1005)"
        TvInputInfo.TYPE_DVI -> "TYPE_DVI (1006)"
        TvInputInfo.TYPE_HDMI -> "TYPE_HDMI (1007)"
        TvInputInfo.TYPE_DISPLAY_PORT -> "TYPE_DISPLAY_PORT (1008)"
        else -> "тип $type (нет имени)"
    }

    /** Имя состояния входа в домене TvInputManager.INPUT_STATE_*. */
    @JvmStatic
    fun stateName(state: Int): String = when (state) {
        TvInputManager.INPUT_STATE_CONNECTED -> "подключён"
        TvInputManager.INPUT_STATE_CONNECTED_STANDBY -> "в ожидании"
        TvInputManager.INPUT_STATE_DISCONNECTED -> "отключён"
        else -> if (state < 0) "неизвестно" else "состояние $state"
    }

    /** Подпись входа без исключений: loadLabel может не ответить. */
    @JvmStatic
    fun label(info: TvInputInfo?): String {
        if (info == null) return "—"
        // Java-версия вызывала loadLabel(null); в Kotlin non-null параметр не
        // позволяет передать null напрямую, поэтому используем отражение.
        return try {
            val method = info.javaClass.getMethod("loadLabel", Context::class.java)
            val cs = method.invoke(info, null) as? CharSequence
            if (cs != null && cs.isNotEmpty()) cs.toString() else info.id
        } catch (_: Throwable) {
            info.id
        }
    }

    @JvmStatic
    fun label(info: TvInputInfo?, context: Context): String {
        if (info == null) return "—"
        return try {
            val cs = info.loadLabel(context)
            if (cs != null && cs.isNotEmpty()) cs.toString() else info.id
        } catch (_: Throwable) {
            info.id
        }
    }

    @JvmStatic
    fun isTuner(info: TvInputInfo?): Boolean =
        info != null && info.type == TvInputInfo.TYPE_TUNER

    /** Является ли вход тюнером (по строке inputId, без исключений). */
    @JvmStatic
    fun isTunerInput(context: Context, inputId: String?): Boolean =
        isTuner(byId(context, inputId))

    @JvmStatic
    fun firstTuner(context: Context): TvInputInfo? {
        // Цифровой тюнер вперёд: именно у него на стенде есть каналы и EPG.
        var fallback: TvInputInfo? = null
        for (info in inputs(context)) {
            if (!isTuner(info)) continue
            val lbl = label(info, context).uppercase(Locale.US)
            val id = info.id
            if (lbl.contains("DTV") || (id != null && id.endsWith("/HW0"))) {
                return info
            }
            if (fallback == null) {
                fallback = info
            }
        }
        return fallback
    }

    @JvmStatic
    fun byId(context: Context, inputId: String?): TvInputInfo? {
        if (inputId == null) return null
        for (info in inputs(context)) {
            if (inputId == info.id) return info
        }
        return null
    }

    /** Одна строка описания входа: подпись · тип · состояние · скрыт · id. */
    @JvmStatic
    fun describe(context: Context, info: TvInputInfo): String {
        val sb = StringBuilder()
        sb.append(label(info, context))
            .append(" · ").append(typeName(info.type))
            .append(" · ").append(stateName(state(context, info.id)))
        if (info.isPassthroughInput) {
            sb.append(" · passthrough")
        }
        sb.append(if (hidden(context, info)) " · СКРЫТ" else " · виден")
        sb.append('\n').append("    id: ").append(info.id)
        val service = info.serviceInfo
        if (service != null) {
            sb.append('\n').append("    служба: ").append(service.packageName)
                    .append('/').append(service.name)
        }
        return sb.toString()
    }

    // MARK: - Скрытые входы

    /** Сырое значение ключа скрытых входов (Secure первым, Global — фолбэк). */
    @JvmStatic
    fun hiddenRaw(context: Context): String? {
        val cr = context.contentResolver
        var value: String? = null
        try {
            value = Settings.Secure.getString(cr, HIDDEN_KEY)
        } catch (_: Throwable) {
            // некоторые прошивки держат ключ в Global
        }
        if (value == null) {
            try {
                value = Settings.Global.getString(cr, HIDDEN_KEY)
            } catch (_: Throwable) {
                value = null
            }
        }
        return value
    }

    /** Откуда прочитан ключ: «Secure», «Global» или «нет значения». */
    @JvmStatic
    fun hiddenOrigin(context: Context): String {
        val cr = context.contentResolver
        try {
            if (Settings.Secure.getString(cr, HIDDEN_KEY) != null) return "Secure"
        } catch (_: Throwable) { /* ниже попробуем Global */ }
        try {
            if (Settings.Global.getString(cr, HIDDEN_KEY) != null) return "Global"
        } catch (_: Throwable) { /* нет вовсе */ }
        return "нет значения"
    }

    /** Декодированный набор записей скрытых входов (после URL-декодирования). */
    @JvmStatic
    fun hiddenSet(context: Context): Set<String> {
        val out = LinkedHashSet<String>()
        val raw = hiddenRaw(context) ?: return out
        if (raw.isEmpty()) return out
        for (part in raw.split(":")) {
            if (part.isEmpty()) continue
            val decoded = try {
                URLDecoder.decode(part, "UTF-8")
            } catch (_: Throwable) {
                part
            }
            out.add(decoded)
        }
        return out
    }

    /**
     * Скрыт ли вход: по записи tv_input_hidden_inputs или по
     * TvInputInfo.isHidden(Context).
     */
    @JvmStatic
    fun hidden(context: Context, info: TvInputInfo?): Boolean {
        if (info == null) return false
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                if (info.isHidden(context)) return true
            } catch (_: Throwable) { /* идём по настройке */ }
        }
        for (entry in hiddenSet(context)) {
            if (matchesHidden(component(info), info.id, entry)) return true
        }
        return false
    }

    /** Компонент службы входа или null. */
    @JvmStatic
    fun component(info: TvInputInfo?): ComponentName? {
        if (info == null) return null
        val service = info.serviceInfo ?: return null
        return ComponentName(service.packageName, service.name)
    }

    private fun matchesHidden(
        component: ComponentName?,
        inputId: String?,
        entry: String?
    ): Boolean {
        if (entry.isNullOrEmpty()) return false
        var base = entry.trim()
        var hw = ""
        val slash = base.lastIndexOf('/')
        if (slash > 0 && slash + 1 < base.length && base[slash + 1] == 'H') {
            hw = base.substring(slash + 1)
            base = base.substring(0, slash)
        }
        val pkg = component?.packageName
        val cls = component?.className
        var simple = cls
        if (cls != null) {
            val dot = cls.lastIndexOf('.')
            if (dot >= 0) simple = cls.substring(dot + 1)
        }
        val classSlash = base.indexOf('/')
        if (classSlash < 0) return pkg != null && pkg == base
        if (pkg != null && !base.contains(pkg)) return false
        if (simple != null && !base.contains(simple)) return false
        if (hw.isNotEmpty()) return inputId != null && inputId.endsWith("/$hw")
        return true
    }

    // MARK: - Каналы

    /**
     * Каналы из TvContract. inputId == null — все каналы.
     * SecurityException не глотается: вызывающий обязан показать «нет прав» честно.
     */
    @JvmStatic
    fun channels(context: Context, inputId: String?): List<Channel> {
        return channelsJava(context, inputId)
    }

    /** Чтение каналов из TvContract. */
    private fun channelsJava(context: Context, inputId: String?): List<Channel> {
        val out = mutableListOf<Channel>()
        var cursor = queryChannels(context, CHANNEL_PROJECTION_FULL)
        if (cursor == null) cursor = queryChannels(context, CHANNEL_PROJECTION_STANDARD)
        if (cursor == null) cursor = queryChannels(context, CHANNEL_PROJECTION_MIN)
        if (cursor == null) return out
        try {
            val iId = cursor.getColumnIndex(TvContract.Channels._ID)
            val iNumber = cursor.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NUMBER)
            val iName = cursor.getColumnIndex(TvContract.Channels.COLUMN_DISPLAY_NAME)
            val iInput = cursor.getColumnIndex(TvContract.Channels.COLUMN_INPUT_ID)
            val iService = cursor.getColumnIndex(TvContract.Channels.COLUMN_SERVICE_TYPE)
            val iType = cursor.getColumnIndex(TvContract.Channels.COLUMN_TYPE)
            val iVideoFormat = cursor.getColumnIndex(TvContract.Channels.COLUMN_VIDEO_FORMAT)
            val iVideoResolution =
                cursor.getColumnIndex(TvContract.Channels.COLUMN_VIDEO_RESOLUTION)
            val iBrowsable = cursor.getColumnIndex(TvContract.Channels.COLUMN_BROWSABLE)
            val iLocked = cursor.getColumnIndex(TvContract.Channels.COLUMN_LOCKED)
            val iScrambled = cursor.getColumnIndex(TvContract.Channels.COLUMN_SCRAMBLED)
            val iTransport =
                cursor.getColumnIndex(TvContract.Channels.COLUMN_TRANSPORT_STREAM_ID)
            val iDescription = cursor.getColumnIndex(TvContract.Channels.COLUMN_DESCRIPTION)
            while (cursor.moveToNext() && out.size < MAX_CHANNELS) {
                val channel = Channel(
                    longAt(cursor, iId),
                    textAt(cursor, iNumber),
                    textAt(cursor, iName),
                    textAt(cursor, iInput),
                    textAt(cursor, iService),
                    intAt(cursor, iType),
                    textAt(cursor, iVideoFormat),
                    textAt(cursor, iVideoResolution),
                    flagAt(cursor, iBrowsable, true),
                    flagAt(cursor, iLocked, false),
                    flagAt(cursor, iScrambled, false),
                    intAt(cursor, iTransport),
                    textAt(cursor, iDescription)
                )
                if (inputId.isNullOrEmpty() || inputId == channel.inputId) {
                    out.add(channel)
                }
            }
        } finally {
            cursor.close()
        }
        out.sortWith(CHANNEL_ORDER)
        return out
    }

    /**
     * Запрос списка каналов. SecurityException не глотается.
     * Отказ провайдера из-за незнакомой колонки превращается в null.
     */
    private fun queryChannels(context: Context, projection: Array<String>): Cursor? {
        return try {
            context.contentResolver.query(
                TvContract.Channels.CONTENT_URI,
                projection, null, null,
                TvContract.Channels.COLUMN_DISPLAY_NUMBER + " ASC"
            )
        } catch (e: SecurityException) {
            throw e
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun textAt(cursor: Cursor, index: Int): String =
        if (index < 0 || cursor.isNull(index)) "" else nz(cursor.getString(index))

    private fun longAt(cursor: Cursor, index: Int): Long =
        if (index < 0 || cursor.isNull(index)) -1L else cursor.getLong(index)

    private fun intAt(cursor: Cursor, index: Int): Int =
        if (index < 0 || cursor.isNull(index)) 0 else cursor.getInt(index)

    /**
     * Булева колонка с значением по умолчанию, если её нет в ответе провайдера.
     */
    private fun flagAt(cursor: Cursor, index: Int, missingValue: Boolean): Boolean =
        if (index < 0 || cursor.isNull(index)) missingValue else cursor.getInt(index) != 0

    /** Нумерованные каналы впереди, затем без номера; внутри — по номеру. */
    private val CHANNEL_ORDER = Comparator<Channel> { a, b ->
        val aEmpty = a.number.isEmpty()
        val bEmpty = b.number.isEmpty()
        if (aEmpty != bEmpty) return@Comparator if (aEmpty) 1 else -1
        if (!aEmpty) {
            try {
                val na = a.number.toInt()
                val nb = b.number.toInt()
                if (na != nb) return@Comparator if (na < nb) -1 else 1
            } catch (_: NumberFormatException) {
                val cmp = a.number.compareTo(b.number, ignoreCase = true)
                if (cmp != 0) return@Comparator cmp
            }
        }
        a.name.compareTo(b.name, ignoreCase = true)
    }

    // MARK: - Программы

    /** Программы канала (EPG) из TvContract.Programs. */
    @JvmStatic
    fun programs(context: Context, channelId: Long): List<Program> {
        return programsJava(context, channelId)
    }

    /** Чтение программы из TvContract. */
    private fun programsJava(context: Context, channelId: Long): List<Program> {
        val out = mutableListOf<Program>()
        val seen = LinkedHashSet<String>()
        val cr = context.contentResolver
        val uri = TvContract.buildProgramsUriForChannel(channelId)
        val cursor = cr.query(
            uri, PROGRAM_PROJECTION, null, null,
            TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS + " ASC"
        ) ?: return out
        try {
            while (cursor.moveToNext() && out.size < MAX_PROGRAMS) {
                val program = readProgram(cursor)
                val key = "${program.startMs}|${program.endMs}|${program.title}|${program.episode}"
                if (seen.add(key)) {
                    out.add(program)
                }
            }
        } finally {
            cursor.close()
        }
        return out
    }

    /** Все программы, какие есть в провайдере (одним запросом, без selection). */
    @JvmStatic
    fun allPrograms(context: Context): List<Program> {
        val out = mutableListOf<Program>()
        val cursor = context.contentResolver.query(
            TvContract.Programs.CONTENT_URI, PROGRAM_PROJECTION, null, null,
            TvContract.Programs.COLUMN_START_TIME_UTC_MILLIS + " ASC"
        ) ?: return out
        try {
            while (cursor.moveToNext() && out.size < MAX_PROGRAMS) {
                out.add(readProgram(cursor))
            }
        } finally {
            cursor.close()
        }
        return out
    }

    private fun readProgram(cursor: Cursor): Program = Program(
        cursor.getLong(0),
        cursor.getLong(1),
        nz(cursor.getString(2)),
        nz(cursor.getString(3)),
        cursor.getLong(4),
        cursor.getLong(5),
        nz(cursor.getString(6)),
        nz(cursor.getString(7))
    )

    /**
     * Доступны ли программы (EPG) вообще: пробной запрос к провайдеру.
     */
    @JvmStatic
    fun programsAvailability(context: Context): String {
        return try {
            val cursor = context.contentResolver.query(
                TvContract.Programs.CONTENT_URI,
                arrayOf(TvContract.Programs._ID), null, null, null
            )
            if (cursor == null) {
                return "провайдер программ вернул null (таблицы нет)"
            }
            try {
                val rows = cursor.count
                if (rows > 0)
                    "программы доступны: строк в TvContract.Programs = $rows"
                else
                    "программы доступны (провайдер ответил), но таблица пуста"
            } finally {
                cursor.close()
            }
        } catch (e: SecurityException) {
            "нет прав: программы: ${e.javaClass.simpleName}: ${e.message}"
        } catch (t: Throwable) {
            "TvContract.Programs: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /** Канал по номеру: точное совпадение, затем «содержит». */
    @JvmStatic
    fun byNumber(channels: List<Channel>?, number: String?): Channel? {
        if (channels == null || number.isNullOrEmpty()) return null
        val want = number.trim()
        for (ch in channels) {
            if (ch.number != null && ch.number.trim() == want) return ch
        }
        for (ch in channels) {
            if (ch.number != null && ch.number.trim().startsWith(want)) return ch
        }
        return null
    }

    // MARK: - Вендорские переключатели

    /** Шаг канала вендорским широковещанием. */
    @JvmStatic
    fun vendorChannelStep(context: Context, up: Boolean): String {
        return try {
            val intent = Intent("com.mediatek.tv.channelupdown")
            intent.putExtra("upOrdown", up)
            context.sendBroadcast(intent)
            "broadcast com.mediatek.tv.channelupdown (upOrdown=$up)"
        } catch (t: Throwable) {
            "broadcast не отправлен: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /** Вернуться к предыдущему каналу вендорским broadcast. */
    @JvmStatic
    fun vendorChannelPre(context: Context): String {
        return try {
            context.sendBroadcast(Intent("com.mediatek.tv.channelpre"))
            "broadcast com.mediatek.tv.channelpre"
        } catch (t: Throwable) {
            "broadcast не отправлен: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /** Выбор канала по URI для системного ТВ-приложения. */
    @JvmStatic
    fun vendorSelectChannel(context: Context, inputId: String?, channelUri: Uri?): String {
        if (channelUri == null) return "нет URI канала — selectchannel не отправлен"
        return try {
            val intent = Intent("com.mediatek.tv.selectchannel")
            intent.putExtra("path", inputId ?: "")
            intent.putExtra("channelUriStr", channelUri.toString())
            context.sendBroadcast(intent)
            "broadcast com.mediatek.tv.selectchannel ($channelUri)"
        } catch (t: Throwable) {
            "broadcast не отправлен: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    // MARK: - CEC

    /**
     * Сводка CEC через рефлексию публичного hdmi_control: устройства,
     * логические адреса, порты.
     */
    @JvmStatic
    fun cecSummary(context: Context): String {
        val sb = StringBuilder()
        val manager: Any = try {
            context.getSystemService("hdmi_control")!!
        } catch (t: Throwable) {
            return "getSystemService(hdmi_control): ${t.javaClass.simpleName}: ${t.message}"
        }
        sb.append("сервис: ").append(manager.javaClass.name).append('\n')
        val tvClient = invokeMethod(manager, "getTvClient")
        if (tvClient == null) {
            sb.append("getTvClient(): null — ТВ-клиент CEC недоступен\n")
            return sb.toString()
        }
        sb.append("ТВ-клиент: ").append(tvClient.javaClass.name).append('\n')
        val list = invokeMethod(tvClient, "getDeviceList")
        if (list !is List<*>) {
            sb.append("getDeviceList(): ").append(list).append('\n')
            return sb.toString()
        }
        val devices = list
        sb.append("логических CEC-устройств: ").append(devices.size).append('\n')
        for ((i, device) in devices.withIndex()) {
            sb.append("  #${i + 1}: ").append(device.toString())
            val name = invokeMethod(device, "getDisplayName")
            val logical = invokeMethod(device, "getLogicalAddress")
            val physical = invokeMethod(device, "getPhysicalAddress")
            val port = invokeMethod(device, "getPortId")
            sb.append("\n    display=").append(name.toString())
                .append(" logical=").append(logical.toString())
                .append(" physical=").append(physical.toString())
                .append(" port=").append(port.toString())
            sb.append('\n')
        }
        if (devices.isEmpty()) {
            sb.append("устройств нет: ТВ — единственный логический участник шины")
        }
        return sb.toString()
    }

    /** Вызов метода без аргументов; null, если метода нет. */
    private fun invokeMethod(target: Any?, method: String): Any? {
        if (target == null) return null
        return try {
            target.javaClass.getMethod(method).invoke(target)
        } catch (_: Throwable) {
            null
        }
    }

    // MARK: - Утилиты

    @JvmStatic
    fun time(millis: Long): String {
        if (millis <= 0) return "—"
        return TIME_FORMAT.get()!!.format(Date(millis))
    }

    @JvmStatic
    fun dateTime(millis: Long): String {
        if (millis <= 0) return "—"
        return DATE_TIME_FORMAT.get()!!.format(Date(millis))
    }

    @JvmStatic
    fun nz(value: String?): String = value ?: ""

    /** Человеческая подпись типа службы канала. */
    @JvmStatic
    fun serviceLabel(serviceType: String?): String {
        if (serviceType.isNullOrEmpty()) return "—"
        if (serviceType.endsWith("AUDIO_VIDEO")) return "ТВ"
        if (serviceType.endsWith("AUDIO")) return "радио"
        return serviceType.replace("SERVICE_TYPE_", "")
    }

    // MARK: - Модели

    /** Строка канала для списков и отчёта. */
    data class Channel(
        @JvmField val id: Long,
        @JvmField val number: String,
        @JvmField val name: String,
        @JvmField val inputId: String,
        @JvmField val serviceType: String,
        @JvmField val type: Int,
        @JvmField val videoFormat: String,
        @JvmField val videoResolution: String,
        @JvmField val browsable: Boolean,
        @JvmField val locked: Boolean,
        @JvmField val scrambled: Boolean,
        /**
         * Идентификатор транспортного потока (мультиплекса). Ноль — провайдер
         * не сообщает.
         */
        @JvmField val transportStreamId: Int,
        @JvmField val description: String
    ) {
        fun uri(): Uri = TvContract.buildChannelUri(id)

        fun line(): String {
            val sb = StringBuilder()
            sb.append(
                String.format(
                    Locale.US, "%4s  %-28s  %s",
                    if (number.isEmpty()) "—" else number, name, serviceLabel(serviceType)
                )
            )
            if (videoFormat.isNotEmpty()) sb.append(' ').append(videoFormat)
            if (videoResolution.isNotEmpty()) sb.append(" / ").append(videoResolution)
            if (locked) sb.append(" [ЗАМОК]")
            if (scrambled) sb.append(" [КОД]")
            if (!browsable) sb.append(" [НЕ В СПИСКЕ]")
            sb.append("  id=").append(id)
            return sb.toString()
        }
    }

    /** Строка программы для списков и отчёта. */
    data class Program(
        @JvmField val id: Long,
        @JvmField val channelId: Long,
        @JvmField val title: String,
        @JvmField val episode: String,
        @JvmField val startMs: Long,
        @JvmField val endMs: Long,
        @JvmField val description: String,
        @JvmField val rating: String
    ) {
        fun line(): String {
            val sb = StringBuilder()
            sb.append(time(startMs)).append("–").append(time(endMs)).append("  ")
                .append(title)
            if (episode.isNotEmpty()) {
                sb.append(" · ").append(episode)
            }
            if (rating.isNotEmpty()) {
                sb.append(" [").append(rating).append(']')
            }
            if (description.isNotEmpty()) {
                sb.append('\n').append("    ").append(description)
            }
            return sb.toString()
        }
    }
}
