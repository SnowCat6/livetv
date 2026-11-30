// LinkQrPanel.kt — диалог связки с телефоном: QR-код на GL-слое поверх эфира.
// Автор: SnowCat.
//
// Матрица QR строится в фоновом потоке собственным кодером, текстура
// загружается в GL-потоке. Диалог не является отдельной Activity: TvView и звук
// продолжают работать, а BACK возвращает в правую панель настроек.

package ru.vpro.android.livetv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Диалог связки с телефоном: QR-код на GL-слое поверх эфира.
 */
class LinkQrPanel(private val host: Host, private val context: Context) : RemotePanel {

    // MARK: - Вложенные типы

    /** Хост диалога: закрытие, обновление кода, отключение связки. */
    interface Host {
        fun closeLinkQr()
        fun newLinkCode()
        fun revokeLinkDevices()
        fun disableLink()
        /** Сколько телефонов телевизор помнит как сопряжённые. */
        fun pairedDeviceCount(): Int
        /** Имена сопряжённых телефонов, свежие входы первыми. */
        fun pairedDeviceNames(limit: Int): List<String>
    }

    // MARK: - Свойства

    private val root: FrameLayout
    private val card: LinearLayout
    private val scroll: ScrollView
    private val qrView: QrGlView
    private val status: TextView
    private val addressView: TextView
    private val tokenView: TextView
    private val devicesView: TextView
    private val actionRows = ArrayList<TextView>()
    private var selectedAction = 0
    private var requestId = 0
    private var open = false
    private var lastPayload: String? = null
    private var lastMatrix: QrEncoder.Matrix? = null

    // MARK: - Инициализация

    init {
        root = FrameLayout(context).apply {
            visibility = View.GONE
            setBackgroundColor(UiTokens.TRANSPARENT)
            isClickable = true
        }

        card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28f), dp(18f), dp(28f), dp(14f))
            background = UiTokens.dialogSurface(context)
        }

        scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val scrollParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            leftMargin = dp(48f)
            rightMargin = dp(48f)
            topMargin = dp(20f)
            bottomMargin = dp(20f)
        }
        root.addView(scroll, scrollParams)

        val scrollContent = FrameLayout(context)
        scroll.addView(scrollContent, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val cardParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            topMargin = dp(4f)
            bottomMargin = dp(4f)
        }
        scrollContent.addView(card, cardParams)

        val debug = TextView(context).apply {
            setText(R.string.link_qr_debug)
            setTextColor(UiTokens.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.16f
            gravity = Gravity.CENTER
        }
        card.addView(debug, wrapParams(0))

        val title = TextView(context).apply {
            setText(R.string.link_qr_title)
            setTextColor(UiTokens.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        card.addView(title, wrapParams(4))

        val hint = TextView(context).apply {
            setText(R.string.link_qr_scan)
            setTextColor(UiTokens.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
        }
        card.addView(hint, wrapParams(4))

        val side = (minOf(context.resources.displayMetrics.widthPixels,
            context.resources.displayMetrics.heightPixels) * 0.32f).toInt()
        val qrFrame = FrameLayout(context).apply {
            val white = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(18f).toFloat()
            }
            background = white
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
        }
        val qrParams = LinearLayout.LayoutParams(side + dp(20f), side + dp(20f)).apply {
            topMargin = dp(14f)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        card.addView(qrFrame, qrParams)

        qrView = QrGlView(context)
        qrFrame.addView(qrView, FrameLayout.LayoutParams(side, side, Gravity.CENTER))

        status = TextView(context).apply {
            setText(R.string.link_qr_preparing)
            setTextColor(UiTokens.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            minHeight = dp(18f)
        }
        card.addView(status, wrapParams(6))

        addressView = TextView(context).apply {
            setTextColor(UiTokens.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER
        }
        card.addView(addressView, wrapParams(2))

        tokenView = TextView(context).apply {
            setTextColor(UiTokens.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        card.addView(tokenView, wrapParams(2))

        val codeHint = TextView(context).apply {
            setText(R.string.link_qr_code_hint)
            setTextColor(UiTokens.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
        }
        card.addView(codeHint, wrapParams(2))

        // Сопряжённые телефоны: без этой строки экран говорил только «ждём QR»,
        // и человек не видел, помнит ли телевизор его устройство вообще.
        devicesView = TextView(context).apply {
            setTextColor(UiTokens.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
        }
        card.addView(devicesView, wrapParams(6))

        addAction(R.string.link_qr_new_code, 10)
        addAction(R.string.link_qr_revoke, 4)
        addAction(R.string.link_qr_disable, 4)

        val back = TextView(context).apply {
            setText(R.string.link_qr_back)
            setTextColor(UiTokens.DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
        }
        card.addView(back, wrapParams(12))
    }

    // MARK: - Публичный интерфейс

    fun view(): View = root

    override fun isOpen(): Boolean = open

    fun open(address: String, code: String) {
        open = true
        selectedAction = 0
        styleActions()
        root.visibility = View.VISIBLE
        root.bringToFront()
        addressView.text = context.getString(R.string.link_qr_address, address)
        tokenView.text = context.getString(R.string.link_qr_token, code)
        refreshDevices()
        status.setText(R.string.link_qr_preparing)
        qrView.start()

        val payload = "LTV1|$address|$code"
        if (payload == lastPayload && lastMatrix != null) {
            status.text = ""
            qrView.show(lastMatrix)
            return
        }
        lastPayload = payload
        lastMatrix = null
        val id = ++requestId
        Thread({
            val matrix = QrEncoder.encode(payload)
            root.post {
                if (!open || id != requestId) return@post
                lastMatrix = matrix
                if (matrix == null) {
                    status.setText(R.string.link_qr_error)
                } else {
                    status.text = ""
                    qrView.show(matrix)
                }
            }
        }, "livetv-qr").start()
    }

    /**
     * Строка о сопряжённых телефонах. Вызывается при открытии диалога и когда
     * телефон подошёл по коду: человек видит, что телевизор его помнит, а не
     * только то, что код на экране.
     */
    fun refreshDevices() {
        val count = host.pairedDeviceCount()
        if (count <= 0) {
            devicesView.setText(R.string.link_qr_devices_none)
            return
        }
        devicesView.text = context.getString(
            R.string.link_qr_devices, count, host.pairedDeviceNames(2).joinToString(", ")
        )
    }

    fun close() {
        open = false
        requestId++
        root.visibility = View.GONE
        qrView.stop()
    }

    override fun handleKey(keyCode: Int, repeatCount: Int): Boolean {
        if (!open) return false
        if (keyCode == KeyEvent.KEYCODE_BACK && repeatCount == 0) {
            host.closeLinkQr()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
            selectedAction = if (selectedAction <= 0) actionRows.size - 1 else selectedAction - 1
            styleActions()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            selectedAction = if (selectedAction >= actionRows.size - 1) 0 else selectedAction + 1
            styleActions()
            return true
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER) && repeatCount == 0) {
            activateAction(selectedAction)
            return true
        }
        // Клавишу панель связи не обслуживает — пусть её получит система.
        return false
    }

    // MARK: - Приватные методы

    private fun addAction(textRes: Int, topMarginDp: Int) {
        val row = TextView(context).apply {
            setText(textRes)
            setTextColor(UiTokens.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            minHeight = dp(36f)
            isFocusable = false
        }
        card.addView(row, wrapParams(topMarginDp))
        actionRows.add(row)
    }

    private fun styleActions() {
        for (i in actionRows.indices) {
            val row = actionRows[i]
            val active = i == selectedAction
            row.background = if (active)
                UiTokens.plate(context, UiTokens.SELECTED, UiTokens.RADIUS_ROW)
            else null
            row.isSelected = active
            row.setTextColor(if (active) UiTokens.INK else UiTokens.ACCENT)
            row.contentDescription = row.text
            if (active) {
                row.post {
                    val top = row.top + card.top
                    val bottom = row.bottom + card.top
                    val viewTop = scroll.scrollY
                    val viewBottom = viewTop + scroll.height
                    when {
                        top < viewTop -> scroll.smoothScrollTo(0, top)
                        bottom > viewBottom -> scroll.smoothScrollTo(0, bottom - scroll.height)
                    }
                }
            }
        }
    }

    private fun activateAction(index: Int) {
        when (index) {
            0 -> host.newLinkCode()
            1 -> host.revokeLinkDevices()
            2 -> host.disableLink()
        }
    }

    private fun wrapParams(topMarginDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            this.topMargin = dp(topMarginDp.toFloat())
        }

    private fun dp(value: Float): Int = UiTokens.dp(context, value)
}
