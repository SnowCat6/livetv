// TvLinkActivity.kt — пульт связки с телевизором: нарисованный пульт в стиле
// приложения, подключение по локальной сети. Адрес и код приходят из QR-кода на ТВ.
// Автор: SnowCat.

package ru.vpro.android.livetv

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Пульт связки с телевизором: нарисованный пульт в стиле приложения,
 * подключение по локальной сети.
 */
class TvLinkActivity : Activity() {

    // MARK: - Константы

    companion object {
        private const val TAG = "LiveTvPult"
        private const val PREFS = "livetv-link"
        private const val KEY_HOST = "host"
        private const val KEY_PORT = "port"
        private const val KEY_TOKEN = "token"
        private const val REQ_SCAN = 100
        private const val MAX_ATTEMPTS = 5
        private const val RETRY_MS = 1200L

        private fun parse(value: String?, fallback: Int): Int =
            try { value!!.trim().toInt() } catch (_: Throwable) { fallback }
    }

    // MARK: - Свойства

    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /**
     * Буфер цифр пульта и правило, когда набранное уходит на телевизор:
     * пауза в наборе применяет номер сама, как на настоящем пульте ТВ.
     */
    private val dial = PhoneDial()

    /** Ставится на каждую цифру; снимается явным TUNE/CLR и новым цифрой. */
    private val commitDial = Runnable { commitDial() }

    private var hostView: EditText? = null
    private var portView: EditText? = null
    private var tokenView: EditText? = null
    private var statusDot: View? = null
    private var statusText: TextView? = null
    private var connectionCard: LinearLayout? = null
    private var remote: RemoteControlView? = null

    private val retryConnect = Runnable { attemptConnect() }

    private var client: TvLinkClient? = null
    private var connectAttempt = 0
    private var channelNumber = "—"
    private var channelName = "НЕТ СВЯЗИ"
    /** Передача, которая идёт сейчас: её показывает индикатор пульта. */
    private var channelProgram = ""
    private var window = "live"
    private var connected = false

    // MARK: - Жизненный цикл

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        var host = intent.getStringExtra("host")
        var port = intent.getIntExtra("port", 0)
        val address = intent.getStringExtra("address")
        if ((host.isNullOrEmpty()) && !address.isNullOrEmpty()) {
            val colon = address.lastIndexOf(':')
            if (colon > 0) {
                host = address.substring(0, colon)
                port = parse(address.substring(colon + 1), 0)
            } else {
                host = address
            }
        }
        if (host.isNullOrEmpty()) {
            host = prefs.getString(KEY_HOST, "") ?: ""
        }
        if (port <= 0) {
            port = prefs.getInt(KEY_PORT, 8765)
        }
        var token = intent.getStringExtra("token")
        if (token.isNullOrEmpty()) {
            token = prefs.getString(KEY_TOKEN, "") ?: ""
        }

        // Пульт занимает экран целиком: шапки и журнала нет, под ним только
        // одна служебная строка состояния. Карточка подключения — накладка,
        // которая появляется лишь когда нужно ввести адрес и код.
        val screen = FrameLayout(this).apply {
            setBackgroundColor(UiTheme.Surface.screen)
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        column.addView(remoteArea(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        column.addView(statusRow(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        screen.addView(column, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        val card = connectionPanel(host, port, token)
        val cardParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        cardParams.leftMargin = dp(14f)
        cardParams.rightMargin = dp(14f)
        cardParams.bottomMargin = dp(14f)
        screen.addView(card, cardParams)
        setContentView(screen)
        if (host.isEmpty()) {
            main.post { openScanner() }
        } else {
            connect()
        }

        val autoAction = intent.getStringExtra("auto_action")
        if (!autoAction.isNullOrEmpty()) {
            val autoChannel = intent.getStringExtra("auto_channel")
            if (autoChannel != null) {
                dial.clear()
                for (symbol in autoChannel) dial.append(symbol)
            }
            onRemoteAction(autoAction)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SCAN || resultCode != RESULT_OK || data == null) return
        val addr = data.getStringExtra("address") ?: return
        val tok = data.getStringExtra("token") ?: return
        val colon = addr.lastIndexOf(':')
        if (colon > 0) {
            hostView?.setText(addr.substring(0, colon))
            portView?.setText(addr.substring(colon + 1))
        } else {
            hostView?.setText(addr)
        }
        tokenView?.setText(tok)
        connect()
    }

    /**
     * Экран ушёл с глаз: повторные попытки связи останавливаются. Раньше
     * цепочка «подключение…» продолжалась и в фоне — телефон стучался в
     * выключенный телевизор, пока экран не закроют.
     *
     * Набранный номер при этом доезжает: человек его уже набрал, и пауза в
     * наборе — как раз то, что применяет номер. Это одна команда, а не фоновый
     * опрос.
     */
    override fun onPause() {
        main.removeCallbacks(retryConnect)
        commitDial.run()
        super.onPause()
    }

    /** Экран снова на виду: если связи нет, попытка повторяется один раз. */
    override fun onResume() {
        super.onResume()
        main.removeCallbacks(retryConnect)
        if (!connected) {
            connectAttempt = 0
            main.postDelayed(retryConnect, RETRY_MS)
        }
    }

    override fun onDestroy() {
        // Экран умирает: ни повторов связи, ни отсчёта набора ему не нужно.
        main.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    // MARK: - Строка состояния

    /**
     * Одна служебная строка под пультом: точка связи, её состояние и вход в
     * карточку подключения. Журнала и заголовка-украшения здесь намеренно нет:
     * место отдано крестовине и цифрам, которыми пользуются.
     */
    private fun statusRow(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(4f), dp(12f), dp(10f))
        }
        statusDot = PhoneUi.circle(this, 8f, PhoneUi.DIM)
        row.addView(statusDot, PhoneUi.linear(dp(8f), dp(8f)))
        statusText = PhoneUi.text(this, "нет связи", 11f, PhoneUi.MUTED, false)
        val statusParams = PhoneUi.linear(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = dp(7f) }
        row.addView(statusText, statusParams)
        row.addView(View(this), PhoneUi.linear(0, 0, 1f))

        val connection = PhoneUi.chip(this, "Связь", PhoneUi.INK,
            PhoneUi.PANEL_SOFT, 11f).apply {
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            setOnClickListener {
                connectionCard?.let {
                    it.visibility = if (it.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
            }
        }
        row.addView(connection)
        return row
    }

    // MARK: - Карточка подключения

    private fun connectionPanel(host: String, port: Int, token: String): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = PhoneUi.rounded(this@TvLinkActivity, PhoneUi.PANEL, 16f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            visibility = View.GONE
        }
        connectionCard = card

        card.addView(PhoneUi.label(this, "ПОДКЛЮЧЕНИЕ", PhoneUi.MUTED))
        hostView = field("Адрес телевизора", host, InputType.TYPE_CLASS_TEXT)
        portView = field("Порт", port.toString(), InputType.TYPE_CLASS_NUMBER)
        tokenView = field("Код или токен", token, InputType.TYPE_CLASS_TEXT)
        card.addView(hostView)
        card.addView(portView)
        card.addView(tokenView)

        val scan = PhoneUi.chip(this, getString(R.string.link_scan_qr),
            PhoneUi.INK, PhoneUi.PANEL_SOFT, 12f).apply {
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            setOnClickListener { openScanner() }
        }
        val scanParams = PhoneUi.linear(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8f) }
        card.addView(scan, scanParams)

        val connectBtn = PhoneUi.chip(this, "Подключить", UiTheme.Surface.cardDeep,
            PhoneUi.ACCENT, 12f).apply {
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            setOnClickListener { connect() }
        }
        val params = PhoneUi.linear(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(6f)
            gravity = Gravity.END
        }
        card.addView(connectBtn, params)
        return card
    }

    private fun field(hint: String, value: String, inputType: Int): EditText {
        val field = EditText(this).apply {
            this.hint = hint
            setText(value)
            isSingleLine = true
            setTextColor(PhoneUi.INK)
            setHintTextColor(PhoneUi.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            this.inputType = inputType
            background = PhoneUi.rounded(this@TvLinkActivity, PhoneUi.PANEL_SOFT, 10f)
            setPadding(dp(10f), dp(7f), dp(10f), dp(7f))
        }
        val params = PhoneUi.linear(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6f) }
        field.layoutParams = params
        return field
    }

    // MARK: - Пульт

    /**
     * Пульт на всё отведённое место. Прокрутки нет: раскладка считается от
     * размера экрана, поэтому крестовина и цифры всегда помещаются целиком.
     */
    private fun remoteArea(): View {
        remote = RemoteControlView(this).apply {
            setListener(object : RemoteControlView.Listener {
                override fun onRemoteAction(action: String) {
                    this@TvLinkActivity.onRemoteAction(action)
                }
            })
        }
        val frame = FrameLayout(this)
        frame.addView(remote, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))
        return frame
    }

    // MARK: - Действия

    private fun openScanner() {
        startActivityForResult(Intent(this, QrScannerActivity::class.java), REQ_SCAN)
    }

    /**
     * Действие пульта. Цифры копятся в [dial], а набранное применяется само по
     * паузе — так же, как на настоящем пульте телевизора; TUNE и OK ускоряют
     * это, CLR снимает набор.
     */
    private fun onRemoteAction(action: String?) {
        if (action == null) return
        val outcome = dial.onAction(action)
        if (action.startsWith("digit:")) {
            log("набор: ${dial.digits}")
            updateDisplay()
            main.removeCallbacks(commitDial)
            main.postDelayed(commitDial, PhoneDial.COMMIT_PAUSE_MS)
            return
        }
        if (outcome.send) {
            sendDialNumber(outcome.number)
            return
        }
        if (action == "clr") {
            main.removeCallbacks(commitDial)
            updateDisplay()
            return
        }
        if (action == "tune") {
            // TUNE без цифр — то же, что OK на пульте телевизора: молчащая
            // клавиша читалась бы как неисправный пульт.
            send("ok")
            return
        }
        // «ok» при пустом наборе — обычное OK телевизора; прочие клавиши
        // уходят как есть.
        send(action)
    }

    /** Отправляет набранный номер: цифры уже сняты с индикатора, отсчёт погашен. */
    private fun sendDialNumber(number: String) {
        main.removeCallbacks(commitDial)
        updateDisplay()
        if (client == null) {
            connect()
            return
        }
        // Набор уходит на телевизор цифрами и OK — как с пульта: экран ТВ
        // показывает ввод и сам применяет номер. Отдельного «перейти на номер»
        // пути нет, иначе телефон и пульт вели бы себя по-разному.
        log("→ keys $number")
        io.execute {
            val result = client!!.command(PhoneDial.numberCommand(number))
            val st = client!!.state()
            main.post {
                log("← $result")
                applyState(st)
            }
        }
    }

    /** Пауза в наборе кончилась: человек закончил набирать — применяем номер. */
    private fun commitDial() {
        val outcome = dial.commit()
        if (!outcome.send) return
        sendDialNumber(outcome.number)
    }

    private fun send(action: String) {
        if (client == null) {
            connect()
            return
        }
        log("→ $action")
        io.execute {
            val result = client!!.command(action)
            val st = client!!.state()
            main.post {
                log("← $result")
                applyState(st)
            }
        }
    }

    private fun connect() {
        main.removeCallbacks(retryConnect)
        connectAttempt = 0
        attemptConnect()
    }

    private fun attemptConnect() {
        val host = hostView?.text?.toString()?.trim() ?: ""
        if (host.isEmpty()) {
            openScanner()
            return
        }
        val port = parse(portView?.text?.toString(), 8765)
        val token = tokenView?.text?.toString()?.trim() ?: ""
        // Адрес пишем сразу, токен — только если это уже токен сессии.
        // Одноразовый код (≤8 символов) сохранялся в тот же ключ до обмена и
        // при неудаче оставался в хранилище: TvLink подхватывал его как токен,
        // и пульт навсегда показывал «нет связи» без сообщения об ошибке.
        val sessionToken = token.length > TvLink.PAIRING_CODE_LENGTH
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_HOST, host)
            .putInt(KEY_PORT, port)
        if (sessionToken) prefs.putString(KEY_TOKEN, token)
        prefs.apply()
        client = TvLinkClient(host, port, token)
        connected = false
        statusDot?.background = PhoneUi.circle(this, 8f, PhoneUi.FAVOURITE).background
        statusText?.text = "подключение…"
        remote?.setConnected(false)
        log("connect $host:$port")
        io.execute {
            var actualToken = token
            if (token.isNotEmpty() && token.length <= 8) {
                val answer = TvLinkClient(host, port, "", true)
                    .pair(token, Build.MODEL ?: "phone")
                try {
                    actualToken = JSONObject(answer).optString("token", "")
                } catch (_: Throwable) { actualToken = "" }
                if (actualToken.isEmpty()) {
                    main.post {
                        connectionCard?.visibility = View.VISIBLE
                        statusDot?.background = PhoneUi.circle(
                            this@TvLinkActivity, 8f, PhoneUi.LIVE
                        ).background
                        statusText?.text = getString(R.string.phone_pairing_code_failed)
                    }
                    return@execute
                }
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString(KEY_TOKEN, actualToken)
                    .apply()
            }
            val activeToken = actualToken
            val active = TvLinkClient(host, port, activeToken)
            val stateJson = active.state()
            val channelsJson = active.channels()
            main.post {
                client = active
                tokenView?.setText(activeToken)
                applyState(stateJson)
                if (stateJson.contains("\"error\"")) {
                    connected = false
                    remote?.setConnected(false)
                    if (connectAttempt < MAX_ATTEMPTS && !isFinishing) {
                        connectAttempt++
                        statusText?.text = "подключение…"
                        connectionCard?.visibility = View.GONE
                        log("retry $connectAttempt")
                        main.postDelayed(retryConnect, RETRY_MS)
                    } else {
                        connectionCard?.visibility = View.VISIBLE
                        statusDot?.background = PhoneUi.circle(
                            this@TvLinkActivity, 8f, PhoneUi.LIVE
                        ).background
                        statusText?.text =
                            "нет связи: проверьте адрес и токен"
                    }
                } else {
                    connected = true
                    connectAttempt = 0
                    connectionCard?.visibility = View.GONE
                    statusDot?.background = PhoneUi.circle(
                        this@TvLinkActivity, 8f, PhoneUi.SIGNAL
                    ).background
                    statusText?.text = "на связи"
                    remote?.setConnected(true)
                }
                log("channels ${countChannels(channelsJson)}")
            }
        }
    }

    private fun applyState(state: String?) {
        if (state.isNullOrEmpty()) return
        try {
            val obj = JSONObject(state)
            if (obj.has("error")) {
                connected = false
                remote?.setConnected(false)
                statusText?.text = "нет связи"
                return
            }
            window = JsonText.value(obj.optString("window", ""), "live")
            val channel = obj.optJSONObject("channel")
            if (channel != null) {
                // Поля читаются через [JsonText]: отсутствующее значение Android
                // отдаёт словом «null», и оно оказывалось бы в индикаторе пульта
                // вместо настоящих данных.
                channelNumber = JsonText.value(channel.optString("number", ""), "—")
                channelName = JsonText.value(channel.optString("name", ""), "ЭФИР")
            }
            // Передачу показывает сам индикатор пульта: отдельной строки
            // состояния для неё больше нет.
            channelProgram = JsonText.value(obj.optString("now", ""))
            connected = true
            connectAttempt = 0
            remote?.setConnected(true)
            connectionCard?.visibility = View.GONE
            statusDot?.background = PhoneUi.circle(this, 8f, PhoneUi.SIGNAL).background
            statusText?.text = "на связи"
            updateDisplay()
        } catch (e: Throwable) {
            statusText?.text = "нет связи"
        }
    }

    private fun updateDisplay() {
        val r = remote ?: return
        if (!dial.isEmpty) {
            // Набранный номер показываем крупно: индикатор подсказывает, что
            // именно уйдёт на телевизор — по паузе в наборе или по TUNE.
            r.setDisplay(dial.digits, "НАБОР НОМЕРА", "")
        } else {
            r.setDisplay(channelNumber, channelName, channelProgram)
        }
    }

    private fun windowName(value: String): String = when (value) {
        "info" -> "ИНФОРМАЦИЯ"
        "guide" -> "ПРОГРАММА"
        "list" -> "СПИСОК"
        "favourites" -> "ИЗБРАННОЕ"
        "settings" -> "НАСТРОЙКИ"
        "diagnostics" -> "ДИАГНОСТИКА"
        else -> "ЭФИР"
    }

    private fun countChannels(json: String): String {
        return try {
            val obj = JSONObject(json)
            val arr = obj.optJSONArray("channels")
            (arr?.length() ?: 0).toString()
        } catch (_: Throwable) { "?" }
    }

    /**
     * Журнал ушёл из интерфейса в logcat: экран отдан пульту. Строки остаются
     * для разбора командой adb logcat -s LiveTvPult.
     */
    private fun log(line: String) {
        Log.i(TAG, line)
    }


    private fun dp(value: Float): Int = PhoneUi.dp(this, value)
}
