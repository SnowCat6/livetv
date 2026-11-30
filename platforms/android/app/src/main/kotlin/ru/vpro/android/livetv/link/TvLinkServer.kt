// TvLinkServer.kt — HTTP REST- и WebSocket-сервер для локальной связки с телефоном.
// Автор: SnowCat.
//
// Сервер запускается приложением, когда включена настройка «Связка с
// телефоном», и живёт, пока экран телевизора активен: фоновых служб у ТВ-сборки
// нет. Никаких сторонних библиотек: один сокет, небольшой пул обработчиков,
// HTTP/1.1, WebSocket (RFC 6455, текстовые фреймы) и JSON.
//
// HTTP-эндпоинты — для первоначального чтения данных (каналы, программа).
// WebSocket — для мгновенной синхронизации: телевизор сам заявляет об изменении
// состояния, сервер тут же читает его и рассылает подключённым телефонам;
// плановая сверка раз в 2 с остаётся страховкой для перемен без своего события
// (переход «сейчас/далее» по программе). Телефон отправляет команды без
// отдельных HTTP-запросов.
//
// Сопряжение держит реестр устройств ([LinkDevices]): каждый телефон входит по
// своему токену, и сервер сам секреты не помнит — он спрашивает разрешение у
// поставщика данных. Рядом с HTTP-портом работает слушатель опроса сети
// ([LinkDiscovery]): телевизор отвечает, кто он и на каком порту, чтобы
// сопряжённый телефон нашёл его после смены адреса.

package ru.vpro.android.livetv

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Минимальный HTTP REST-сервер для локальной связки с телефоном.
 */
class TvLinkServer {

    // MARK: - Вложенные типы

    /** Поставщик данных для ответов сервера. */
    interface Host {
        fun stateJson(): String
        fun channelsJson(): String
        fun tune(channel: String?): String
        fun command(action: String?): String
        fun guideJson(): String
        fun favouritesJson(): String
        fun favouriteChannel(id: String?): String
        fun favouriteProgram(title: String?): String
        /**
         * Сопрягает телефон по одноразовому коду и выдаёт ему СВОЙ токен.
         * Пустая строка — код не принят; непустая — запись легла в реестр
         * устройств и переживёт перезапуск телевизора.
         */
        fun pairDevice(code: String?, deviceName: String?): String
        /**
         * Пускает ли телевизор этот секрет: по записи реестра устройств или по
         * прежнему общему токену. Сервер сам секреты не хранит.
         */
        fun tokenAllowed(token: String?): Boolean
        /** Отметка входа устройства в реестре: по ней видно, кто ещё живой. */
        fun noteDeviceSeen(token: String?)
        /** Постоянный идентификатор телевизора: по нему телефон узнаёт свой экран в сети. */
        fun serverId(): String
        /** Имя телевизора для ответа на опрос сети (модель устройства). */
        fun serverName(): String
    }

    // MARK: - Свойства

    private val clients: ExecutorService = Executors.newCachedThreadPool()
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var token: String = ""
    private var host: Host? = null
    /** Порт HTTP-связки: на нём же телевизор отвечает на опрос сети. */
    private var httpPort: Int = 0
    /** Слушатель широковещательного опроса «где телевизор» (см. [LinkDiscovery]). */
    private var discoverySocket: DatagramSocket? = null
    private var discoveryThread: Thread? = null
    @Volatile
    private var running: Boolean = false
    private val pairAttempts = HashMap<String, LongArray>()
    private val wsClients = CopyOnWriteArraySet<LinkWebSocket>()
    private var pushThread: Thread? = null
    /**
     * Монитор цикла рассылки: на нём поток спит и от него его будит
     * [notifyStateChanged]. Единственный, кто двигает сроки проверок.
     */
    private val pushWake = Object()
    /** Отметка «состояние телевизора изменилось — проверить сейчас». */
    @Volatile
    private var pushDirty: Boolean = false
    /** Момент ближайшей плановой сверки; меняется только под [pushWake]. */
    private var nextCheckAt: Long = 0L
    /** Момент последней проверки — по нему считаются пороги рассылок. */
    private var lastCheckAt: Long = 0L
    /**
     * Поколение цикла рассылки. `start()` всегда вызывает `stop()`, и старый
     * поток, застрявший в чтении состояния на главном потоке, иначе вернулся бы
     * к уже `running == true` новому серверу и рассылал бы дважды.
     */
    private var pushGeneration: Int = 0
    @Volatile
    private var lastPushedState: String = ""
    @Volatile
    private var lastPushedFavs: String = ""

    // MARK: - Публичный интерфейс

    @Synchronized
    fun start(port: Int, bindHost: String?, token: String?, host: Host): Boolean {
        stop()
        this.token = token ?: ""
        this.host = host
        if (this.token.isEmpty()) {
            Log.w(TAG, "сервер не запущен: пустой токен")
            return false
        }
        return try {
            if (bindHost.isNullOrEmpty() || bindHost == "0.0.0.0") {
                throw IOException("нет локального адреса")
            }
            server = ServerSocket(port, 50, InetAddress.getByName(bindHost))
            httpPort = port
            running = true
            acceptThread = Thread({ acceptLoop() }, "LiveTvLinkAccept").apply {
                isDaemon = true
                start()
            }
            Log.i(TAG, "сервер запущен на порту $port")
            startDiscoveryListener()
            startPushLoop()
            true
        } catch (e: IOException) {
            Log.w(TAG, "сервер не запущен: ${e.message}")
            running = false
            server = null
            false
        }
    }

    @Synchronized
    fun stop() {
        running = false
        for (ws in wsClients) {
            try { ws.close() } catch (_: IOException) {}
        }
        wsClients.clear()
        pushGeneration++
        synchronized(pushWake) { pushWake.notifyAll() }
        pushThread?.interrupt()
        pushThread = null
        discoveryThread?.interrupt()
        discoveryThread = null
        discoverySocket?.let {
            try { it.close() } catch (_: Throwable) {}
            discoverySocket = null
        }
        server?.let {
            try { it.close() } catch (_: IOException) {}
            server = null
        }
        acceptThread = null
        httpPort = 0
        Log.i(TAG, "сервер остановлен")
    }

    fun isRunning(): Boolean = running

    /**
     * Заявляет, что состояние телевизора изменилось: окно открылось или
     * закрылось, настроен канал, поставлена или снята звезда, пропал сигнал.
     * Цикл рассылки просыпается и отправляет телефонам актуальные состояние и
     * избранное сразу, не дожидаясь плановой сверки.
     *
     * Ничего не читает и не отправляет — только будит поток, поэтому вызывается
     * с главного потока свободно. Повторные вызовы одной пачки не плодят
     * рассылки: флаг один, а проверки стоят не ближе [WS_EVENT_FLOOR_MS] друг
     * к другу.
     */
    fun notifyStateChanged() {
        if (!running) return
        synchronized(pushWake) {
            pushDirty = true
            pushWake.notifyAll()
        }
    }

    // MARK: - Опрос сети

    /**
     * Поднимает слушателя опроса «где телевизор LiveTV» на том же порту.
     *
     * Нужен потому, что адрес телевизора даёт роутер: после его перезагрузки
     * прежний адрес может исчезнуть, и сохранённое сопряжение осталось бы
     * нерабочим, хотя токен телефона по-прежнему действителен. По пробе телефон
     * узнаёт постоянный идентификатор своего телевизора и входит на новый адрес
     * тем же токеном.
     *
     * Живёт ровно пока запущена связка: настройки включена, экран активен.
     * Отказ поднять сокет связку не ломает — HTTP-часть работает, и телефон
     * просто не найдёт телевизор по широковещательной пробе.
     */
    private fun startDiscoveryListener() {
        val local = host ?: return
        val port = httpPort
        if (port <= 0) return
        val socket = LinkDiscovery.openListener(port)
        if (socket == null) {
            Log.w(TAG, "опрос сети не обслуживается: сокет не поднят")
            return
        }
        discoverySocket = socket
        discoveryThread = Thread({ discoveryLoop(socket, local) }, "LiveTvLinkFind").apply {
            isDaemon = true
            start()
        }
    }

    private fun discoveryLoop(socket: DatagramSocket, local: Host) {
        val buffer = ByteArray(256)
        while (running) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: Throwable) {
                // Таймаут чтения штатный: сокет поднимается с сроком в 2 с, и
                // на каждой паузе поток сверяет признак работы.
                continue
            }
            if (!running) break
            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
            if (!LinkDiscovery.isProbe(text)) continue
            val answer = LinkDiscovery.encodeAnswer(
                local.serverId(), local.serverName(), httpPort
            ).toByteArray(Charsets.UTF_8)
            try {
                socket.send(DatagramPacket(answer, answer.size, packet.address, packet.port))
            } catch (e: Throwable) {
                Log.w(TAG, "ответ на опрос не ушёл: ${e.message}")
            }
        }
        try { socket.close() } catch (_: Throwable) {}
    }

    // MARK: - Приём запросов

    private fun acceptLoop() {
        while (running) {
            try {
                val local = server ?: return
                val socket = local.accept()
                clients.execute { handle(socket) }
            } catch (e: IOException) {
                if (running) Log.w(TAG, "accept: ${e.message}")
                return
            }
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 5000
            // keepalive нужен WebSocket-у: телефон, ушедший из сети без RST,
            // иначе остаётся в списке клиентов и в потоке чтения навсегда.
            try { socket.keepAlive = true } catch (_: IOException) {}
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val requestLine = readLine(input) ?: return
            if (requestLine.isEmpty()) return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                respond(output, 400, "{\"error\":\"bad request\"}")
                return
            }
            val method = parts[0]
            val target = parts[1]
            val headers = readHeaders(input)
            val length = parseInt(headers["content-length"], 0)
            val body = if (length > 0) readBody(input, minOf(length, MAX_BODY)) else ""
            // WebSocket-апгрейд: переключаем соединение с HTTP на WS.
            if (headers["upgrade"]?.equals("websocket", ignoreCase = true) == true) {
                handleWebSocket(socket, input, headers)
                return
            }
            var path = target
            var query = ""
            val q = target.indexOf('?')
            if (q >= 0) {
                path = target.substring(0, q)
                query = target.substring(q + 1)
            }
            if (method == "POST" && path == "/api/v1/pair") {
                if (!allowPair(socket)) {
                    respond(output, 429, "{\"error\":\"too many attempts\"}")
                    return
                }
                val code = jsonValue(body, "code")
                val device = jsonValue(body, "device")
                // Код гасится и токен выдаётся одним шагом поставщика данных:
                // устройство получает СВОЙ секрет и остаётся в реестре, поэтому
                // перезапуск телевизора вход не отменяет.
                val issued = host!!.pairDevice(code, device)
                if (issued.isNotEmpty()) {
                    Log.i(TAG, "сопряжение: ${device ?: ""}")
                    respond(output, 200,
                        "{\"ok\":true,\"token\":\"$issued\",\"server\":\"livetv\"," +
                            "\"id\":\"${host!!.serverId()}\"}")
                } else {
                    respond(output, 401, "{\"error\":\"invalid code\"}")
                }
                return
            }
            val presented = presentedToken(headers, query)
            if (!authorized(presented)) {
                respond(output, 401, "{\"error\":\"unauthorized\"}")
                return
            }
            host!!.noteDeviceSeen(presented)
            when {
                method == "GET" && path == "/api/v1/state" ->
                    respond(output, 200, host!!.stateJson())
                method == "GET" && path == "/api/v1/channels" ->
                    respond(output, 200, host!!.channelsJson())
                method == "GET" && path == "/api/v1/guide" ->
                    respond(output, 200, host!!.guideJson())
                method == "GET" && path == "/api/v1/favourites" ->
                    respond(output, 200, host!!.favouritesJson())
                method == "GET" && path == "/api/v1/status" ->
                    respond(output, 200, "{\"ok\":true,\"server\":\"livetv\"}")
                method == "POST" && path == "/api/v1/tune" -> {
                    // «channel» — готовая ссылка с видом (см. LinkTune). Старые
                    // поля «id» и «number» тоже принимаются, но без догадок: в
                    // «id» лежит идентификатор строки TvProvider, в «number» —
                    // номер канала. Раньше оба читались одним словом, и номер
                    // «04» мог сойти за id 4 чужого канала.
                    var channel = jsonValue(body, "channel")
                    if (channel.isEmpty())
                        channel = LinkTune.encodeId(jsonValue(body, "id").toLongOrNull() ?: -1L)
                    if (channel.isEmpty()) channel = LinkTune.encodeNumber(jsonValue(body, "number"))
                    if (channel.isEmpty()) channel = queryParam(query, "channel")
                    respond(output, 200, host!!.tune(channel))
                }
                method == "POST" && path == "/api/v1/favourite_channel" -> {
                    // Вид ссылки задаёт имя поля: «id» — строка TvProvider,
                    // «number» — номер канала (см. LinkTune).
                    var id = LinkTune.encodeId(jsonValue(body, "id").toLongOrNull() ?: -1L)
                    if (id.isEmpty()) id = LinkTune.encodeNumber(jsonValue(body, "number"))
                    if (id.isEmpty()) id = queryParam(query, "id")
                    respond(output, 200, host!!.favouriteChannel(id))
                }
                method == "POST" && path == "/api/v1/favourite_program" -> {
                    var title = jsonValue(body, "title")
                    if (title.isEmpty()) title = queryParam(query, "title")
                    respond(output, 200, host!!.favouriteProgram(title))
                }
                method == "POST" && path == "/api/v1/command" -> {
                    var action = jsonValue(body, "action")
                    if (action.isEmpty()) action = queryParam(query, "action")
                    respond(output, 200, host!!.command(action))
                }
                else -> respond(output, 404, "{\"error\":\"not found\"}")
            }
        } catch (e: Throwable) {
            Log.w(TAG, "запрос не обработан: ${e.message}")
        } finally {
            try { socket.close() } catch (_: IOException) {}
        }
    }

    // MARK: - Приватные методы

    /**
     * Обработка WebSocket-соединения: проверка токена, рукопожатие, приём
     * команд от телефона. Блокирует поток до закрытия соединения.
     *
     * Запрос Upgrade и его заголовки уже прочитаны [handle], поэтому кодек
     * получает тот же буферизованный поток и рукопожатие строится по готовым
     * заголовкам: второе чтение запроса с сокета только заглушило бы поток до
     * таймаута.
     */
    private fun handleWebSocket(
        socket: Socket,
        input: InputStream,
        headers: Map<String, String>
    ) {
        val ws = LinkWebSocket(socket, serverSide = true, source = input)
        // Проверка токена в заголовке рукопожатия — тот же вход, что у HTTP:
        // реестр сопряжённых устройств решает, пускать ли этот секрет.
        val authHeader = headers["authorization"] ?: ""
        val bearerToken = if (authHeader.startsWith("Bearer ")) {
            authHeader.substring(7).trim()
        } else {
            ""
        }
        if (!authorized(bearerToken)) {
            Log.w(TAG, "ws: отказ в сопряжении")
            respond(socket.getOutputStream(), 401, "{\"error\":\"unauthorized\"}")
            try { socket.close() } catch (_: IOException) {}
            return
        }
        host?.noteDeviceSeen(bearerToken)
        if (!ws.serverHandshake(headers)) {
            Log.w(TAG, "ws: рукопожатие не удалось (нет ключа)")
            try { socket.close() } catch (_: IOException) {}
            return
        }
        // HTTP-таймаут чтения в 5 с убран: в WebSocket телефон молчит, пока не
        // нажмёт клавишу, и блокирующее чтение здесь — норма, а не зависание.
        try { socket.soTimeout = 0 } catch (_: IOException) {}
        wsClients.add(ws)
        Log.i(TAG, "ws: клиент подключён (${wsClients.size})")
        // Сразу отправляем текущее состояние и избранное — телефон получает
        // актуальные данные без ожидания следующего цикла push.
        try {
            ws.send("{\"type\":\"state\",\"data\":${host!!.stateJson()}}")
            ws.send("{\"type\":\"favourites\",\"data\":${host!!.favouritesJson()}}")
        } catch (e: IOException) {
            Log.w(TAG, "ws: отправка начального состояния: ${e.message}")
        }
        ws.listener = object : LinkWebSocket.Listener {
            override fun onMessage(text: String) {
                handleWsMessage(ws, text)
            }
            override fun onClose(reason: String) {
                wsClients.remove(ws)
                Log.i(TAG, "ws: клиент отключён ($reason, осталось ${wsClients.size})")
            }
        }
        ws.receiveLoop()
    }

    /** Разбор входящего WebSocket-сообщения от телефона. */
    private fun handleWsMessage(ws: LinkWebSocket, text: String) {
        try {
            val type = jsonValue(text, "type")
            when (type) {
                "command" -> {
                    val action = jsonValue(text, "action")
                    val result = host!!.command(action)
                    ws.send("{\"type\":\"ack\",\"data\":$result}")
                }
                "tune" -> {
                    // «channel» — готовая ссылка телефона с видом ссылки;
                    // «id»/«number» — тот же разбор, что и в HTTP-ветке: чем
                    // канал назван, тем он и разрешается (см. LinkTune).
                    var channel = jsonValue(text, "channel")
                    if (channel.isEmpty())
                        channel = LinkTune.encodeId(jsonValue(text, "id").toLongOrNull() ?: -1L)
                    if (channel.isEmpty()) channel = LinkTune.encodeNumber(jsonValue(text, "number"))
                    val result = host!!.tune(channel)
                    ws.send("{\"type\":\"ack\",\"data\":$result}")
                }
                "favourite_channel" -> {
                    // На проводе всегда id строки TvProvider — отмечаем его
                    // явно, чтобы номер канала не был принят за id.
                    var id = LinkTune.encodeId(jsonValue(text, "id").toLongOrNull() ?: -1L)
                    if (id.isEmpty()) id = LinkTune.encodeNumber(jsonValue(text, "number"))
                    val result = host!!.favouriteChannel(id)
                    ws.send("{\"type\":\"ack\",\"data\":$result}")
                }
                "favourite_program" -> {
                    val title = jsonValue(text, "title")
                    val result = host!!.favouriteProgram(title)
                    ws.send("{\"type\":\"ack\",\"data\":$result}")
                }
                "ping" -> {
                    ws.send("{\"type\":\"pong\"}")
                }
                else -> {
                    Log.w(TAG, "ws: неизвестное сообщение: $type")
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "ws: обработка сообщения: ${e.message}")
        }
    }

    /**
     * Цикл рассылки: поток спит на мониторе [pushWake], пока телевизор не
     * заявит об изменении ([notifyStateChanged]) или не придёт срок плановой
     * сверки. Плановая сверка нужна переменам без собственного события —
     * переходу «сейчас/далее» по программе передач.
     *
     * После события состояние перечитывается ещё раз через [WS_SETTLE_MS]:
     * настройка канала, объявление сигнала и список дорожек приходят на главный
     * поток не в том же кадре, что нажатие. Чаще [WS_EVENT_FLOOR_MS] проверки не
     * идут, поэтому удержание стрелки на пульте остаётся серией редких сверок, а
     * не чтением состояния каждый кадр.
     */
    private fun startPushLoop() {
        val generation = ++pushGeneration
        pushThread = Thread({
            synchronized(pushWake) {
                val start = System.currentTimeMillis()
                nextCheckAt = start + WS_PLAN_CHECK_MS
                lastCheckAt = start
            }
            while (isCurrentLoop(generation)) {
                try {
                    val byEvent = awaitPushCheck(generation)
                    if (!isCurrentLoop(generation)) break
                    if (!wsClients.isEmpty()) broadcastState()
                    val pause = if (byEvent) WS_SETTLE_MS else WS_PLAN_CHECK_MS
                    synchronized(pushWake) {
                        lastCheckAt = System.currentTimeMillis()
                        nextCheckAt = lastCheckAt + pause
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (e: Throwable) {
                    Log.w(TAG, "push: ${e.message}")
                }
            }
        }, "LiveTvLinkPush").apply {
            isDaemon = true
            start()
        }
    }

    /** Жив ли ещё этот цикл: сервер мог быть перезапущен, пока поток читал состояние. */
    private fun isCurrentLoop(generation: Int): Boolean =
        running && generation == pushGeneration

    /**
     * Ждёт очередной проверки: события от телевизора или срока плановой сверки.
     * Возвращает true, если проснулись по событию.
     *
     * Событие не ускоряет рассылку ближе [WS_EVENT_FLOOR_MS] к завершённой
     * проверке: до порога поток досиждает на мониторе. Состояние читается с
     * главного потока ([TvLinkServer.Host.stateJson]), поэтому само чтение
     * происходит вне монитора — вызов с главного потока не должен ждать сеть.
     */
    private fun awaitPushCheck(generation: Int): Boolean {
        synchronized(pushWake) {
            while (isCurrentLoop(generation)) {
                val now = System.currentTimeMillis()
                if (pushDirty) {
                    val sinceLast = now - lastCheckAt
                    if (sinceLast >= WS_EVENT_FLOOR_MS) {
                        pushDirty = false
                        return true
                    }
                    pushWake.wait(WS_EVENT_FLOOR_MS - sinceLast)
                    continue
                }
                val untilPlan = nextCheckAt - now
                if (untilPlan <= 0L) return false
                pushWake.wait(untilPlan)
            }
            return false
        }
    }

    /** Рассылает состояние и избранное, если они изменились. */
    private fun broadcastState() {
        val stateJson = host?.stateJson() ?: return
        if (stateJson != lastPushedState) {
            lastPushedState = stateJson
            val msg = "{\"type\":\"state\",\"data\":$stateJson}"
            for (ws in wsClients) {
                try { ws.send(msg) } catch (_: IOException) {}
            }
        }
        val favsJson = host?.favouritesJson() ?: return
        if (favsJson != lastPushedFavs) {
            lastPushedFavs = favsJson
            val msg = "{\"type\":\"favourites\",\"data\":$favsJson}"
            for (ws in wsClients) {
                try { ws.send(msg) } catch (_: IOException) {}
            }
        }
    }

    /** Секрет, который предъявил телефон: заголовок Bearer или параметр `token`. */
    private fun presentedToken(headers: Map<String, String>, query: String): String {
        val auth = headers["authorization"]
        if (auth != null && auth.startsWith("Bearer ")) return auth.substring(7).trim()
        return queryParam(query, "token") ?: ""
    }

    /**
     * Пускает ли телевизор предъявленный секрет. Решение не здесь: у сервера
     * нет своего списка, реестр сопряжённых устройств и прежний общий токен
     * знает поставщик данных.
     */
    private fun authorized(presented: String): Boolean {
        if (token.isEmpty() || presented.isEmpty()) return false
        return host?.tokenAllowed(presented) == true
    }

    /** Не больше 10 попыток сопряжения в минуту с одного адреса. */
    private fun allowPair(socket: Socket): Boolean {
        val ip = socket.inetAddress?.hostAddress ?: "?"
        val now = System.currentTimeMillis()
        synchronized(pairAttempts) {
            val window = pairAttempts[ip]
            if (window == null || now - window[1] >= PAIR_WINDOW_MS) {
                pairAttempts[ip] = longArrayOf(1L, now)
                return true
            }
            if (window[0] >= PAIR_ATTEMPTS) return false
            window[0]++
            return true
        }
    }

    companion object {
        private const val TAG = "LiveTvLink"
        private const val MAX_BODY = 64 * 1024
        private const val PAIR_WINDOW_MS = 60_000L
        private const val PAIR_ATTEMPTS = 10
        /** Плановая сверка состояния: страховка для перемен без своего события. */
        private const val WS_PLAN_CHECK_MS = 2000L
        /** Дополнительная проверка после события: тюнер и дорожки договариваются кадром позже. */
        private const val WS_SETTLE_MS = 400L
        /** Порог между событийными проверками: палец на стрелке не должен дёргать сеть каждый кадр. */
        private const val WS_EVENT_FLOOR_MS = 120L

        private fun respond(out: OutputStream, code: Int, json: String?) {
            val body = (json ?: "{}").toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 $code ${reason(code)}\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Connection: close\r\n" +
                "Cache-Control: no-store\r\n\r\n"
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(body)
            out.flush()
        }

        private fun reason(code: Int): String = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "Error"
        }

        private fun readLine(input: InputStream): String? {
            val line = ByteArrayOutputStream()
            var c: Int
            while (input.read().also { c = it } >= 0) {
                if (c == '\n'.code) break
                if (c != '\r'.code) line.write(c)
                if (line.size() > 8192) break
            }
            return if (line.size() == 0) null
            else String(line.toByteArray(), Charsets.UTF_8)
        }

        private fun readHeaders(input: InputStream): Map<String, String> {
            val headers = HashMap<String, String>()
            var line: String?
            while (readLine(input).also { line = it } != null && line!!.isNotEmpty()) {
                val colon = line!!.indexOf(':')
                if (colon > 0) {
                    headers[line!!.substring(0, colon).trim().lowercase()] =
                        line!!.substring(colon + 1).trim()
                }
            }
            return headers
        }

        private fun readBody(input: InputStream, length: Int): String {
            val data = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = input.read(data, offset, length - offset)
                if (read < 0) break
                offset += read
            }
            return String(data, 0, offset, Charsets.UTF_8)
        }

        private fun parseInt(value: String?, fallback: Int): Int =
            try { value!!.toInt() } catch (_: Throwable) { fallback }

        private fun jsonValue(body: String, key: String): String {
            if (body.isEmpty()) return ""
            val index = body.indexOf("\"$key\"")
            if (index < 0) return ""
            val colon = body.indexOf(':', index + key.length + 2)
            if (colon < 0) return ""
            var start = colon + 1
            while (start < body.length && body[start].isWhitespace()) start++
            if (start >= body.length) return ""
            if (body[start] == '"') {
                val end = body.indexOf('"', start + 1)
                return if (end > start) body.substring(start + 1, end) else ""
            }
            var end = start
            while (end < body.length
                && body[end] != ','
                && body[end] != '}'
                && !body[end].isWhitespace()
            ) end++
            return body.substring(start, end)
        }

        private fun queryParam(query: String?, key: String): String {
            if (query.isNullOrEmpty()) return ""
            return try {
                for (pair in query.split("&")) {
                    val eq = pair.indexOf('=')
                    if (eq > 0 && key == pair.substring(0, eq)) {
                        return URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    }
                }
                ""
            } catch (_: Throwable) { "" }
        }
    }
}
