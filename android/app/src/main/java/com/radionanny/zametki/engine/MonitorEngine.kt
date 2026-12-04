package com.radionanny.zametki.engine

import android.Manifest
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import com.radionanny.zametki.data.AppDatabase
import com.radionanny.zametki.data.AppSettings
import com.radionanny.zametki.data.EventEntity
import com.radionanny.zametki.data.Role
import com.radionanny.zametki.data.SettingsRepository
import com.radionanny.zametki.net.AttemptLimiter
import com.radionanny.zametki.net.Backoff
import com.radionanny.zametki.net.CommandDeduper
import com.radionanny.zametki.net.IceConfig
import com.radionanny.zametki.net.IpClass
import com.radionanny.zametki.net.Link
import com.radionanny.zametki.net.ManualAddress
import com.radionanny.zametki.net.NatAdvisor
import com.radionanny.zametki.net.NetworkDiag
import com.radionanny.zametki.net.NsdHelper
import com.radionanny.zametki.net.PendingCommands
import com.radionanny.zametki.net.SecureCodec
import com.radionanny.zametki.net.ServerUrl
import com.radionanny.zametki.net.SignalingClient
import com.radionanny.zametki.net.TcpDialer
import com.radionanny.zametki.net.TcpLink
import com.radionanny.zametki.net.TcpListener
import com.radionanny.zametki.pairing.PairInfo
import com.radionanny.zametki.pairing.PairState
import com.radionanny.zametki.pairing.PairStore
import com.radionanny.zametki.rtc.Route
import com.radionanny.zametki.rtc.RtcFactory
import com.radionanny.zametki.rtc.RtcSession
import com.radionanny.zametki.rtc.RtcStatsSnapshot
import com.radionanny.zametki.util.Crypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.File
import java.io.RandomAccessFile
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.math.sqrt

/**
 * Ядро радионяни. Не зависит от Activity: работает внутри процесса приложения, а Foreground Service
 * лишь удерживает процесс живым и показывает уведомление.
 *
 * Каналы: TCP (локальная сеть / прямое подключение по IP) и WebSocket через собственный signaling-сервер.
 * Через канал выполняется авторизация ключом пары, обмен SDP/ICE и команды в режиме готовности.
 * Аудио идёт по WebRTC (Opus), команды во время передачи — по защищённому DataChannel.
 */
class MonitorEngine(
    private val context: Context,
    private val settingsRepo: SettingsRepository,
    private val pairStore: PairStore,
    private val db: AppDatabase,
    private val recStore: RecordingStore,
    private val notifier: Notifier
) {
    private val dispatcher = Executors.newSingleThreadExecutor { Thread(it, "zp-engine") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state.asStateFlow()
    private val prefs = context.getSharedPreferences("zp_engine", Context.MODE_PRIVATE)

    private var running = false
    private var runScope: CoroutineScope? = null
    private var settings = AppSettings()
    private var codec: SecureCodec? = null
    private val limiter = AttemptLimiter()
    private val links = CopyOnWriteArrayList<Link>()
    private val hsMap = ConcurrentHashMap<Link, Hs>()
    @Volatile private var primary: Link? = null
    private var listener: TcpListener? = null
    private val accepted = HashSet<Link>()
    private var nsd: NsdHelper? = null
    private var nsdRegistered = false
    private var nsdDiscovering = false
    private var nsdHost: Pair<String, Int>? = null
    private var ws: SignalingClient? = null
    private var wsJoined = false
    private var iceConfig: IceConfig? = null
    private var rtcFactory: RtcFactory? = null
    private var session: RtcSession? = null
    private var dcOpen = false
    private val pending = PendingCommands()
    private val deduper = CommandDeduper()
    private val recorder = Recorder()
    private val locationSharer = LocationSharer(context)
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val wsKick = Channel<Unit>(Channel.CONFLATED)
    private val dialing = HashSet<String>()
    private var everConnected = false
    private var lastPeerActivity = 0L
    private var streamWanted = false
    private var sessionRetries = 0
    private var sendingRecordings = false
    private var recId = ""
    private var recStartedAt = 0L
    private var lastLevelUpdate = 0L
    private var lastBatteryWarn = 0L
    private val pingSent = ConcurrentHashMap<String, Long>()
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val incoming = HashMap<String, Incoming>()
    private var cachedPublicIp: String? = null

    private class Hs(
        val myNonce: String,
        var peerNonce: String? = null,
        var peerId: String = "",
        var peerName: String = "",
        var peerRole: Role = Role.SENDER,
        var peerHosts: List<String> = emptyList(),
        var peerPort: Int = 0,
        var myConfirm: Boolean = false,
        var peerConfirm: Boolean = false
    )

    private class Incoming(
        val id: String, val createdAt: Long, val durationMs: Long, val chunks: Int, val file: File,
        val got: HashSet<Int> = HashSet(), var lastTs: Long = System.currentTimeMillis()
    )

    private val pair: PairInfo? get() = pairStore.pair.value

    init {
        // Если прошлый сеанс детской не был остановлен пользователем, значит процесс убила система,
        // устройство перезагрузилось или приложение остановили принудительно — сообщим об этом честно.
        if (prefs.getBoolean(KEY_EXPECTED, false)) {
            prefs.edit().putBoolean(KEY_EXPECTED, false).putBoolean(KEY_UNEXPECTED, true).apply()
        }
        _state.value = _state.value.copy(unexpectedStop = prefs.getBoolean(KEY_UNEXPECTED, false))
    }

    fun hasUnexpectedStopNotice() = prefs.getBoolean(KEY_UNEXPECTED, false)

    fun acknowledgeUnexpectedStop() {
        prefs.edit().putBoolean(KEY_UNEXPECTED, false).apply()
        update { it.copy(unexpectedStop = false) }
    }

    // ------------------------------------------------------------------ жизненный цикл

    /** [fromService] = true, когда запуск инициирован Foreground Service (пользователь нажал «Запустить»). */
    fun start(fromService: Boolean = false) {
        scope.launch { doStart(fromService) }
    }

    fun stop(byUser: Boolean = true) {
        scope.launch { doStop(byUser) }
    }

    private suspend fun doStart(fromService: Boolean) {
        val p0 = pair
        if (fromService && p0 != null && p0.state == PairState.TRUSTED && p0.selfRole == Role.SENDER) {
            prefs.edit().putBoolean(KEY_EXPECTED, true).putBoolean(KEY_UNEXPECTED, false).apply()
        }
        if (running) return
        val p = p0 ?: run {
            update { it.copy(error = "Сначала создайте пару или подключитесь к устройству") }
            return
        }
        settings = settingsRepo.current()
        running = true
        codec = SecureCodec(p.keys.sig, p.keys.aad)
        val rs = CoroutineScope(SupervisorJob() + dispatcher)
        runScope = rs
        val serverOn = ServerUrl.normalize(settings.serverUrl) != null
        update {
            EngineState(
                running = true, role = p.selfRole, link = LinkState.WAITING, maxAttempts = settings.maxReconnectAttempts,
                netTransport = NetworkDiag.transport(context), serverState = if (serverOn) "подключение…" else "не настроен",
                unexpectedStop = prefs.getBoolean(KEY_UNEXPECTED, false)
            )
        }
        registerNetworkCallback()
        configureTransports()
        startWs(rs)
        startDial(rs)
        startHousekeeping(rs)
        rs.launch(Dispatchers.IO) { runCatching { recStore.cleanup(settings.retentionDays) } }
        logEvent("info", "Запущено (роль: ${if (p.selfRole == Role.SENDER) "Детская" else "Родитель"})")
    }

    private suspend fun doStop(byUser: Boolean) {
        if (byUser) prefs.edit().putBoolean(KEY_EXPECTED, false).apply()
        if (!running) return
        running = false
        stopRecordingInternal()
        locationSharer.stop()
        closeSession()
        runCatching { netCallback?.let { (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it) } }
        netCallback = null
        ws?.close(); ws = null
        listener?.stop(); listener = null
        nsd?.unregister(); nsd?.stopDiscovery(); nsdRegistered = false; nsdDiscovering = false
        links.forEach { it.close() }
        links.clear(); hsMap.clear(); accepted.clear(); primary = null; dialing.clear()
        runScope?.cancel(); runScope = null
        streamWanted = false; dcOpen = false; everConnected = false; wsJoined = false
        rtcFactory?.onSamples = null
        rtcFactory?.dispose(); rtcFactory = null
        notifier.recording(false)
        update { EngineState(unexpectedStop = prefs.getBoolean(KEY_UNEXPECTED, false)) }
    }

    private inline fun update(crossinline f: (EngineState) -> EngineState) = _state.update { f(it) }

    private fun logEvent(kind: String, text: String) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                db.events().insert(EventEntity(ts = System.currentTimeMillis(), kind = kind, text = text))
                db.events().trim()
            }
        }
    }

    // ------------------------------------------------------------------ транспорты

    private fun isInitiator(): Boolean {
        val p = pair ?: return false
        return if (p.state == PairState.PENDING) !p.isCreator else p.selfRole == Role.RECEIVER
    }

    private fun configureTransports() {
        val p = pair ?: return
        val rs = runScope ?: return
        val needListen = p.selfRole == Role.SENDER || (p.state == PairState.PENDING && p.isCreator)
        if (needListen && listener == null) {
            val l = TcpListener(rs, settings.listenPort, limiter) { sock -> scope.launch { onAccepted(sock) } }
            val err = l.start()
            if (err != null) {
                update { it.copy(error = err) }
                logEvent("error", err)
            } else {
                listener = l
                val n = nsd ?: NsdHelper(context).also { nsd = it }
                n.register(p.keys.nsdName, settings.listenPort) { e -> logEvent("error", e) }
                nsdRegistered = true
            }
        }
        if (!needListen && listener != null) {
            listener?.stop(); listener = null
            nsd?.unregister(); nsdRegistered = false
        }
        val initiator = isInitiator()
        if (initiator && !nsdDiscovering) {
            val n = nsd ?: NsdHelper(context).also { nsd = it }
            n.startDiscovery(p.keys.nsdName, { h, port ->
                scope.launch {
                    nsdHost = h to port
                    update { it.copy(nsdFound = "$h:$port") }
                    kick.trySend(Unit)
                }
            }, { e -> logEvent("error", e) })
            nsdDiscovering = true
        } else if (!initiator && nsdDiscovering) {
            nsd?.stopDiscovery(); nsdDiscovering = false
        }
    }

    private fun registerNetworkCallback() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { scope.launch { networkChanged() } }
            override fun onLost(network: Network) { scope.launch { networkChanged() } }
        }
        netCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    /** Смена сети (Wi-Fi ↔ мобильная): сбрасываем счётчики и пробуем подключиться заново. */
    private fun networkChanged() {
        if (!running) return
        update { it.copy(netTransport = NetworkDiag.transport(context)) }
        kick.trySend(Unit)
        wsKick.trySend(Unit)
        logEvent("info", "Сеть изменилась: ${NetworkDiag.transport(context)}")
    }

    /** Ручной повтор подключения (кнопка «Переподключить»). */
    fun retryNow() {
        scope.launch {
            update { it.copy(error = null) }
            kick.trySend(Unit)
            wsKick.trySend(Unit)
        }
    }

    private fun ownHosts(): List<String> = NetworkDiag.localAddresses()
        .filter { it.cls == IpClass.PRIVATE_V4 || it.cls == IpClass.PUBLIC_V4 || it.cls == IpClass.GLOBAL_V6 }
        .map { it.ip }

    // ---- TCP

    private fun onAccepted(sock: Socket) {
        val rs = runScope ?: run { runCatching { sock.close() }; return }
        val c = codec ?: return
        val key = sock.inetAddress?.hostAddress ?: "?"
        val link = TcpLink(sock, "прямое TCP-подключение от $key", key, c)
        links.add(link); accepted.add(link)
        link.startReading(rs, { l, t -> scope.launch { onMessage(l, t) } }, { l -> scope.launch { onLinkClosed(l) } })
        rs.launch { delay(10_000); if (!link.authed) link.close() }
    }

    private fun startDial(rs: CoroutineScope) {
        rs.launch {
            var attempt = 0
            while (isActive) {
                if (!isInitiator()) { delay(1000); continue }
                if (links.any { it.authed }) { everConnected = true; attempt = 0; delay(1000); continue }
                val max = if (everConnected && !settings.autoReconnect) 0 else settings.maxReconnectAttempts.coerceAtLeast(1)
                if (attempt >= max) {
                    val msg = failureDiagnosis()
                    update { it.copy(link = LinkState.FAILED, error = msg, reconnectAttempt = attempt) }
                    logEvent("error", msg)
                    kick.receive()
                    attempt = 0
                    continue
                }
                attempt++
                update {
                    it.copy(link = if (everConnected) LinkState.RECONNECTING else LinkState.CONNECTING, reconnectAttempt = attempt, maxAttempts = max)
                }
                dialRound(rs)
                var waited = 0
                while (!links.any { it.authed } && waited < 8000) { delay(250); waited += 250 }
                if (!links.any { it.authed }) withTimeoutOrNull(Backoff.delayMs(attempt)) { kick.receive() }
            }
        }
    }

    private fun dialRound(rs: CoroutineScope) {
        val p = pair ?: return
        val own = NetworkDiag.localAddresses().map { it.ip }.toSet()
        val targets = LinkedHashSet<Pair<String, Int>>()
        nsdHost?.let { targets.add(it) }
        p.peerHosts.forEach { targets.add(it to p.peerPort) }
        ManualAddress.parse(settings.manualHost, p.peerPort)?.let { targets.add(it) }
        for ((h, port) in targets) {
            if (h in own) continue
            val key = "$h:$port"
            if (!dialing.add(key)) continue
            rs.launch {
                try { dialOne(h, port) } finally { scope.launch { dialing.remove(key) } }
            }
        }
    }

    private suspend fun dialOne(host: String, port: Int) {
        val sock = TcpDialer.dial(host, port) ?: return
        val c = codec ?: run { runCatching { sock.close() }; return }
        val rs = runScope ?: return
        val link = TcpLink(sock, "прямое TCP-подключение $host:$port", host, c)
        links.add(link)
        link.startReading(rs, { l, t -> scope.launch { onMessage(l, t) } }, { l -> scope.launch { onLinkClosed(l) } })
        sendHello(link)
        rs.launch { delay(8_000); if (!link.authed) link.close() }
    }

    // ---- WebSocket / signaling-сервер

    private fun startWs(rs: CoroutineScope) {
        rs.launch {
            var attempt = 0
            while (isActive) {
                val url = ServerUrl.normalize(settings.serverUrl)
                val p = pair
                if (url == null || p == null) { delay(2000); continue }
                if (ws != null) { delay(1000); if (wsJoined) attempt = 0; continue }
                if (attempt >= settings.maxReconnectAttempts.coerceAtLeast(1)) {
                    update { it.copy(serverState = "сервер недоступен (попытки исчерпаны)") }
                    wsKick.receive()
                    attempt = 0
                    continue
                }
                attempt++
                update { it.copy(serverState = "подключение… ($attempt)") }
                val c = codec ?: return@launch
                val client = SignalingClient(url, p.pairId, p.keys.room, p.selfId, c, wsListener)
                ws = client
                client.connect()
                withTimeoutOrNull(Backoff.delayMs(attempt) + 8000) { wsKick.receive() }
            }
        }
    }

    private val wsListener = object : SignalingClient.Listener {
        override fun onJoined(link: Link, peersPresent: Int) {
            scope.launch {
                wsJoined = true
                if (!links.contains(link)) links.add(link)
                update { it.copy(serverState = "подключён") }
                if (peersPresent > 0 && isInitiator() && !link.authed) sendHello(link)
            }
        }
        override fun onPeerState(link: Link, up: Boolean) {
            scope.launch {
                if (up && isInitiator() && !link.authed) sendHello(link)
            }
        }
        override fun onIce(config: IceConfig) { scope.launch { iceConfig = config } }
        override fun onMessage(link: Link, text: String) { scope.launch { this@MonitorEngine.onMessage(link, text) } }
        override fun onClosed(link: Link, reason: String) {
            scope.launch {
                ws = null; wsJoined = false
                update { it.copy(serverState = reason) }
                logEvent("error", "Сервер: $reason")
                onLinkClosed(link)
            }
        }
    }

    private suspend fun failureDiagnosis(): String {
        val addrs = NetworkDiag.localAddresses()
        if (cachedPublicIp == null) cachedPublicIp = NetworkDiag.publicIp(settings.serverUrl)
        val advice = NatAdvisor.advise(addrs, cachedPublicIp, settings.listenPort).joinToString(" ")
        val server = if (ServerUrl.normalize(settings.serverUrl) == null) " Сервер не настроен — удалённый режим недоступен."
        else " Состояние сервера: ${_state.value.serverState}."
        return "Не удалось подключиться к устройству «Детская». Убедитесь, что на нём запущена радионяня.$server $advice"
    }

    // ------------------------------------------------------------------ рукопожатие и сообщения

    private fun sendHello(link: Link) {
        val p = pair ?: return
        val c = codec ?: return
        val nonce = Crypto.randomId(12)
        hsMap[link] = Hs(nonce)
        link.send(
            c.encode(
                JSONObject().put("type", "hello").put("dev", p.selfId).put("name", p.selfName).put("role", p.selfRole.name)
                    .put("pairing", p.state == PairState.PENDING).put("chal", nonce)
                    .put("hosts", JSONArray(ownHosts())).put("port", settings.listenPort)
            )
        )
    }

    private fun onMessage(link: Link, text: String) {
        if (!running) return
        val c = codec ?: return
        when (val d = c.decode(text)) {
            is SecureCodec.Decoded.Ok -> handle(link, d.msg)
            SecureCodec.Decoded.Invalid -> if (!link.authed) {
                limiter.registerFailure(link.remoteKey)
                logEvent("error", "Отклонено подключение с неверным ключом: ${link.remoteKey}")
                link.close()
            }
            SecureCodec.Decoded.Replay -> logEvent("error", "Повторное сообщение отклонено")
            SecureCodec.Decoded.Stale -> logEvent("error", "Устаревшее сообщение отклонено (проверьте время на телефонах)")
        }
    }

    private fun onControlText(text: String) {
        if (!running) return
        val c = codec ?: return
        val d = c.decode(text)
        if (d is SecureCodec.Decoded.Ok && pair?.state == PairState.TRUSTED) handle(null, d.msg)
    }

    private fun handle(link: Link?, m: JSONObject) {
        val p = pair ?: return
        val type = m.optString("type")
        if (link != null && !link.authed) {
            when (type) {
                "hello" -> onHello(link, m, p)
                "hello_ack" -> onHelloAck(link, m)
                else -> { /* до авторизации принимаются только hello/hello_ack */ }
            }
            return
        }
        lastPeerActivity = System.currentTimeMillis()
        update { it.copy(lastActivity = lastPeerActivity) }
        when (type) {
            "ping" -> sendControl(JSONObject().put("type", "pong").put("ref", m.optString("ref")))
            "pong" -> pingSent.remove(m.optString("ref"))?.let { t0 ->
                val rtt = (System.currentTimeMillis() - t0).toInt()
                update { it.copy(commandStatus = "Соединение работает, задержка $rtt мс") }
            }
            "pair_confirm" -> link?.let { hsMap[it]?.let { hs -> hs.peerConfirm = true; maybeFinishPairing(it, hs) } }
            "pair_reject" -> onPairRejected()
            "error" -> update { it.copy(error = m.optString("msg")) }
            else -> if (p.state == PairState.TRUSTED) handleTrusted(type, m)
        }
    }

    private fun onHello(link: Link, m: JSONObject, p: PairInfo) {
        val dev = m.optString("dev")
        val role = runCatching { Role.valueOf(m.optString("role")) }.getOrNull()
        fun reject(msg: String) {
            limiter.registerFailure(link.remoteKey)
            link.send(codec!!.encode(JSONObject().put("type", "error").put("msg", msg)))
            logEvent("error", "Отклонено подключение: $msg")
            link.close()
        }
        if (dev.isEmpty() || role == null) return reject("Некорректное приветствие")
        if (limiter.isBlocked(link.remoteKey)) return link.close()
        if (p.state == PairState.PENDING) {
            if (!p.isCreator || !m.optBoolean("pairing")) return reject("Пара ещё не подтверждена")
            if (System.currentTimeMillis() > p.expiresAt) return reject("Срок действия кода подключения истёк. Создайте новый.")
            if (hsMap.values.any { it.peerId.isNotEmpty() && it.peerId != dev }) return reject("Уже идёт подключение другого устройства")
        } else if (dev != p.peerId) {
            return reject("Устройство не входит в пару")
        }
        if (role == p.selfRole) return reject("У обоих устройств одинаковая роль. Назначьте разные роли.")
        val nonce = Crypto.randomId(12)
        val hs = Hs(nonce, peerNonce = m.optString("chal"), peerId = dev, peerName = m.optString("name"), peerRole = role,
            peerHosts = m.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            peerPort = m.optInt("port"))
        hsMap[link] = hs
        link.send(
            codec!!.encode(
                JSONObject().put("type", "hello_ack").put("dev", p.selfId).put("name", p.selfName).put("role", p.selfRole.name)
                    .put("chal", m.optString("chal")).put("nonce", nonce)
                    .put("hosts", JSONArray(ownHosts())).put("port", settings.listenPort)
            )
        )
        onAuthed(link, hs, p)
    }

    private fun onHelloAck(link: Link, m: JSONObject) {
        val p = pair ?: return
        val hs = hsMap[link] ?: return
        val role = runCatching { Role.valueOf(m.optString("role")) }.getOrNull()
        val dev = m.optString("dev")
        if (m.optString("chal") != hs.myNonce || role == null || dev.isEmpty()) {
            limiter.registerFailure(link.remoteKey); link.close(); return
        }
        if (p.state == PairState.TRUSTED && dev != p.peerId) {
            logEvent("error", "Ответило устройство, не входящее в пару"); link.close(); return
        }
        if (p.state == PairState.PENDING && p.peerId != null && dev != p.peerId) {
            logEvent("error", "Ответило не то устройство, которое указано в коде подключения"); link.close(); return
        }
        if (role == p.selfRole) {
            update { it.copy(error = "У обоих устройств одинаковая роль. Назначьте разные роли.") }
            link.close(); return
        }
        hs.peerNonce = m.optString("nonce"); hs.peerId = dev; hs.peerName = m.optString("name"); hs.peerRole = role
        hs.peerHosts = m.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        hs.peerPort = m.optInt("port")
        onAuthed(link, hs, p)
    }

    private fun onAuthed(link: Link, hs: Hs, p: PairInfo) {
        link.authed = true
        limiter.registerSuccess(link.remoteKey)
        lastPeerActivity = System.currentTimeMillis()
        if (p.state == PairState.PENDING) {
            val a = if (hs.myNonce <= (hs.peerNonce ?: "")) hs.myNonce else hs.peerNonce!!
            val b = if (a == hs.myNonce) hs.peerNonce!! else hs.myNonce
            val sas = Crypto.sas(p.keys.sas, a, b)
            update { it.copy(pairSas = sas, pairSasConfirmedByMe = false, pairMessage = "Сверьте код на обоих телефонах", error = null) }
            runScope?.launch {
                delay(120_000)
                if (pair?.state == PairState.PENDING && _state.value.pairSas != null) {
                    rejectPairing("Время подтверждения истекло")
                }
            }
            return
        }
        if (primary == null) primary = link
        // Родитель запоминает актуальные адреса детской для следующих подключений.
        if (p.selfRole == Role.RECEIVER && hs.peerHosts.isNotEmpty()) pairStore.updatePeerAddress(hs.peerHosts, hs.peerPort.takeIf { it > 0 } ?: p.peerPort)
        val wasLost = everConnected && _state.value.link != LinkState.CONNECTED
        everConnected = true
        sessionRetries = 0
        update {
            it.copy(link = LinkState.CONNECTED, linkDetail = link.label, viaServer = link.viaServer, error = null,
                reconnectAttempt = 0, lastActivity = lastPeerActivity)
        }
        logEvent("connect", "Подключено: ${link.label}")
        if (wasLost) notifier.event(Notifier.ID_LINK, "Связь восстановлена", "Соединение с устройством восстановлено")
        if (p.selfRole == Role.SENDER) {
            sendStatus()
            runScope?.launch { sendPendingRecordings() }
            ensureStreaming()
        }
    }

    private fun onLinkClosed(link: Link) {
        links.remove(link)
        hsMap.remove(link)
        if (accepted.remove(link)) listener?.connectionClosed()
        if (primary === link) primary = links.firstOrNull { it.authed }
        if (!running) return
        val p = pair
        if (link.authed && p != null && p.state == PairState.PENDING && _state.value.pairSas != null) {
            update { it.copy(pairSas = null, pairMessage = "Соединение прервано до подтверждения. Начните заново.") }
        }
        if (link.authed) refreshLink("Канал закрыт: ${link.label}")
    }

    private fun refreshLink(reason: String) {
        val connected = links.any { it.authed } && pair?.state == PairState.TRUSTED || dcOpen
        if (!connected && _state.value.link == LinkState.CONNECTED) {
            update { it.copy(link = if (isInitiator()) LinkState.RECONNECTING else LinkState.WAITING, linkDetail = "") }
            logEvent("disconnect", reason)
            notifier.event(Notifier.ID_LINK, "Связь потеряна", "Нет соединения с устройством. Приложение пытается восстановить его.")
            kick.trySend(Unit)
        }
    }

    // ------------------------------------------------------------------ сопряжение

    fun confirmPairing(accept: Boolean) {
        scope.launch {
            if (!accept) { rejectPairing("Вы отклонили подключение"); return@launch }
            val link = links.firstOrNull { it.authed && hsMap[it] != null } ?: return@launch
            val hs = hsMap[link] ?: return@launch
            hs.myConfirm = true
            update { it.copy(pairSasConfirmedByMe = true, pairMessage = "Ожидание подтверждения на втором устройстве…") }
            link.send(codec!!.encode(JSONObject().put("type", "pair_confirm")))
            maybeFinishPairing(link, hs)
        }
    }

    private fun maybeFinishPairing(link: Link, hs: Hs) {
        if (!hs.myConfirm || !hs.peerConfirm) return
        pairStore.markTrusted(hs.peerId, hs.peerName, hs.peerRole)
        update { it.copy(pairSas = null, pairMessage = "Пара создана: ${hs.peerName}") }
        logEvent("pair", "Устройство «${hs.peerName}» добавлено в пару")
        configureTransports()
        val p = pair ?: return
        onAuthed(link, hs, p)
    }

    private fun rejectPairing(reason: String) {
        links.filter { it.authed }.forEach { it.send(codec!!.encode(JSONObject().put("type", "pair_reject"))) }
        onPairRejected(reason)
    }

    private fun onPairRejected(reason: String = "Собеседник отклонил подключение") {
        pairStore.clear()
        links.forEach { it.close() }
        update { it.copy(pairSas = null, pairMessage = reason, link = LinkState.WAITING) }
        logEvent("pair", "Сопряжение отменено: $reason")
    }

    // ------------------------------------------------------------------ отправка

    private fun sendControl(msg: JSONObject): Boolean {
        val c = codec ?: return false
        val text = c.encode(msg)
        if (session?.sendControl(text) == true) return true
        val l = primary ?: links.firstOrNull { it.authed } ?: return false
        return l.send(text)
    }

    private fun sendSignal(msg: JSONObject) {
        val c = codec ?: return
        val l = primary ?: links.firstOrNull { it.authed } ?: return
        l.send(c.encode(msg.put("sig", true)))
    }

    // ------------------------------------------------------------------ доверенные сообщения

    private fun handleTrusted(type: String, m: JSONObject) {
        val p = pair ?: return
        when (type) {
            "offer", "answer", "ice" -> {
                if (type == "offer" && p.selfRole == Role.RECEIVER) startReceiverSession()
                session?.handleSignal(m)
            }
            "cmd" -> if (p.selfRole == Role.SENDER) scope.launch { handleCommand(m) }
            "ack" -> pending.ack(m.optString("cid"))
            "done" -> {
                val cp = pending.done(m.optString("cid"))
                val ok = m.optBoolean("ok")
                val text = m.optString("msg")
                update { it.copy(commandStatus = (if (ok) "✓ " else "✗ ") + (cp?.let { c -> commandTitle(c.name) + ": " } ?: "") + text) }
                if (!ok) logEvent("error", "Команда не выполнена: $text")
            }
            "status" -> onPeerStatus(m)
            "loc" -> update {
                it.copy(location = LocationFix(m.getDouble("lat"), m.getDouble("lon"), m.optDouble("acc", 0.0).toFloat(), m.optLong("t"), m.optString("prov")))
            }
            "rec_meta", "rec_chunk", "rec_end" -> if (p.selfRole == Role.RECEIVER) onIncomingRecording(type, m)
            "rec_ack" -> if (p.selfRole == Role.SENDER) recStore.deletePending(m.optString("rid"))
        }
    }

    private fun onPeerStatus(m: JSONObject) {
        val st = PeerStatus(
            streaming = m.optBoolean("streaming"), micOk = m.optBoolean("mic", true), recording = m.optBoolean("rec"),
            locationSharing = m.optBoolean("loc"), battery = m.optInt("bat", -1), charging = m.optBoolean("chg"),
            permissionsOk = m.optBoolean("perm", true), note = m.optString("note"), receivedAt = System.currentTimeMillis()
        )
        update { it.copy(peer = st, recording = st.recording, locationSharing = st.locationSharing, micActive = st.streaming && st.micOk) }
        if (!st.streaming && session != null) { closeSession(); update { it.copy(streaming = false, level = 0f) } }
        val warn = settings.lowBatteryWarnPct
        if (st.battery in 0..warn && !st.charging && System.currentTimeMillis() - lastBatteryWarn > 600_000) {
            lastBatteryWarn = System.currentTimeMillis()
            notifier.event(Notifier.ID_BATTERY, "Низкий заряд устройства «Детская»", "Заряд ${st.battery}%. Подключите зарядное устройство.")
            logEvent("error", "Низкий заряд детской: ${st.battery}%")
        }
    }

    // ---- родитель: команды

    fun sendCommand(name: String, params: JSONObject = JSONObject()) {
        scope.launch {
            if (links.none { it.authed } && !dcOpen) {
                update { it.copy(commandStatus = "✗ ${commandTitle(name)}: нет соединения с устройством «Детская». Команда не отправлена.") }
                return@launch
            }
            val cid = Crypto.randomId(8)
            val cp = pending.add(cid, name)
            update { it.copy(commandStatus = "Отправка: ${commandTitle(name)}…") }
            transmitCommand(cp, params)
            commandParams[cid] = params
        }
    }

    private val commandParams = ConcurrentHashMap<String, JSONObject>()

    private fun transmitCommand(cp: PendingCommands.Pending, params: JSONObject) {
        sendControl(JSONObject().put("type", "cmd").put("cid", cp.id).put("name", cp.name).put("sent", cp.sentAt).put("p", params))
    }

    fun checkConnection() {
        scope.launch {
            val ref = Crypto.randomId(6)
            pingSent[ref] = System.currentTimeMillis()
            if (!sendControl(JSONObject().put("type", "ping").put("ref", ref))) {
                update { it.copy(commandStatus = "✗ Нет соединения с устройством") }
            } else update { it.copy(commandStatus = "Проверка соединения…") }
            delay(6000)
            if (pingSent.remove(ref) != null) update { it.copy(commandStatus = "✗ Ответ не получен за 6 секунд: связь нестабильна") }
        }
    }

    private fun commandTitle(name: String) = when (name) {
        "START_STREAM" -> "запуск передачи"
        "STOP_STREAM" -> "остановка передачи"
        "REC_START" -> "начало записи"
        "REC_STOP" -> "остановка записи"
        "LOC_START" -> "включение местоположения"
        "LOC_STOP" -> "отключение местоположения"
        "STATUS" -> "проверка состояния"
        "MIC_CHECK" -> "проверка микрофона"
        else -> name
    }

    fun setMuted(muted: Boolean) { scope.launch { session?.setMuted(muted); update { it.copy(muted = muted) } } }

    fun setVolume(v: Float) { scope.launch { session?.setVolume(v.toDouble()); settingsRepo.update { it.copy(volume = v) } } }

    // ---- детская: исполнение команд

    private suspend fun handleCommand(m: JSONObject) {
        val cid = m.optString("cid")
        val name = m.optString("name")
        val sent = m.optLong("sent")
        sendControl(JSONObject().put("type", "ack").put("cid", cid))
        when (val v = deduper.check(cid, sent)) {
            CommandDeduper.Verdict.Stale -> {
                sendControl(JSONObject().put("type", "done").put("cid", cid).put("ok", false).put("msg", "Команда устарела и не выполнена (проверьте время на телефонах)"))
            }
            is CommandDeduper.Verdict.Duplicate -> v.result?.let {
                sendControl(JSONObject().put("type", "done").put("cid", cid).put("ok", it.ok).put("msg", it.message))
            }
            CommandDeduper.Verdict.Execute -> {
                val res = try {
                    execute(name, m.optJSONObject("p") ?: JSONObject())
                } catch (e: Exception) {
                    CommandDeduper.Result(false, "Ошибка выполнения: ${e.message}")
                }
                deduper.complete(cid, res)
                sendControl(JSONObject().put("type", "done").put("cid", cid).put("ok", res.ok).put("msg", res.message))
                sendStatus()
            }
        }
    }

    private suspend fun execute(name: String, p: JSONObject): CommandDeduper.Result {
        fun ok(msg: String) = CommandDeduper.Result(true, msg)
        fun fail(msg: String) = CommandDeduper.Result(false, msg)
        return when (name) {
            "START_STREAM" -> startStreamInternal()?.let { fail(it) } ?: ok("Передача звука запущена")
            "STOP_STREAM" -> { stopStreamInternal(); ok("Передача остановлена") }
            "REC_START" -> startRecordingInternal()?.let { fail(it) } ?: ok("Запись начата")
            "REC_STOP" -> if (!recorder.isRecording()) fail("Запись не ведётся") else stopRecordingInternal() ?: ok("Запись остановлена и отправляется на родительское устройство")
            "LOC_START" -> startLocationInternal(p.optInt("interval", settings.locationIntervalSec))?.let { fail(it) } ?: ok("Передача местоположения включена")
            "LOC_STOP" -> { stopLocationInternal(); ok("Передача местоположения остановлена") }
            "STATUS" -> ok("Состояние обновлено")
            "MIC_CHECK" -> micCheck()
            else -> fail("Неизвестная команда: $name")
        }
    }

    private fun micGranted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun micCheck(): CommandDeduper.Result {
        if (!micGranted()) return CommandDeduper.Result(false, "Разрешение на микрофон отозвано на устройстве «Детская». Откройте приложение на нём и выдайте разрешение.")
        if (_state.value.streaming) {
            val err = _state.value.micError
            return if (err == null && _state.value.micActive) CommandDeduper.Result(true, "Микрофон работает, звук передаётся")
            else CommandDeduper.Result(false, err ?: "Микрофон не отдаёт звук")
        }
        val rate = 16000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return CommandDeduper.Result(false, "Микрофон недоступен: аудиосистема не поддерживает параметры записи")
        return try {
            @Suppress("MissingPermission")
            val r = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 2)
            val okInit = r.state == AudioRecord.STATE_INITIALIZED
            r.release()
            if (okInit) CommandDeduper.Result(true, "Микрофон доступен") else CommandDeduper.Result(false, "Микрофон занят другим приложением или недоступен")
        } catch (e: Exception) {
            CommandDeduper.Result(false, "Микрофон недоступен: ${e.message}")
        }
    }

    // ---- детская: передача звука

    /** Локальный запуск передачи на детском устройстве (кнопка «Начать передачу»). */
    fun startStreamLocal(onResult: (String?) -> Unit = {}) { scope.launch { onResult(startStreamInternal()) } }

    fun stopStreamLocal() { scope.launch { stopStreamInternal(); sendStatus() } }

    private fun startStreamInternal(): String? {
        if (pair?.selfRole != Role.SENDER) return "Это устройство не в роли «Детская»"
        if (!running) return "Радионяня не запущена на устройстве «Детская»"
        if (!micGranted()) return "Нет разрешения на микрофон на устройстве «Детская». Откройте приложение на нём и разрешите доступ."
        val (bat, chg) = battery()
        if (settings.stopAtBatteryPct > 0 && bat in 0..settings.stopAtBatteryPct && !chg) {
            return "Заряд детского устройства критически низкий ($bat%): передача не запускается"
        }
        streamWanted = true
        sessionRetries = 0
        ensureStreaming()
        return null
    }

    private fun stopStreamInternal() {
        streamWanted = false
        stopRecordingInternal()
        closeSession()
        update { it.copy(streaming = false, micActive = false, level = 0f, route = Route.NONE, routeDetail = "") }
    }

    private fun ensureStreaming() {
        if (!streamWanted || session != null || pair?.selfRole != Role.SENDER || pair?.state != PairState.TRUSTED) return
        if (links.none { it.authed }) return
        val f = rtcFactory ?: RtcFactory(context).also { rtcFactory = it }
        f.onSamples = { s -> onSamples(s) }
        f.onMicState = { on -> scope.launch { update { it.copy(micActive = on) } } }
        f.onMicError = { e -> scope.launch { update { it.copy(micError = e) }; logEvent("error", e) } }
        update { it.copy(micError = null) }
        try {
            val s = RtcSession(f, true, iceConfig, settings.quality, settings.agc, rtcCallback)
            session = s
            s.createOffer()
            update { it.copy(link = it.link) }
        } catch (e: Exception) {
            session = null
            update { it.copy(error = "Не удалось запустить аудио: ${e.message}") }
            logEvent("error", "Аудио: ${e.message}")
        }
    }

    private fun startReceiverSession() {
        closeSession()
        val f = rtcFactory ?: RtcFactory(context).also { rtcFactory = it }
        val s = RtcSession(f, false, iceConfig, settings.quality, settings.agc, rtcCallback)
        s.setVolume(settings.volume.toDouble())
        session = s
    }

    private fun closeSession() {
        session?.close()
        session = null
        dcOpen = false
        rtcFactory?.onSamples = null
    }

    private val rtcCallback = object : RtcSession.Callback {
        override fun onSignal(msg: JSONObject) { scope.launch { sendSignal(msg) } }
        override fun onControlText(text: String) { scope.launch { onControlText(text) } }
        override fun onDataChannelState(open: Boolean) {
            scope.launch {
                dcOpen = open
                if (open) {
                    update { it.copy(lastActivity = System.currentTimeMillis()) }
                    if (pair?.selfRole == Role.SENDER) sendStatus()
                }
            }
        }
        override fun onConnectionState(state: PeerConnection.PeerConnectionState) { scope.launch { onRtcState(state) } }
        override fun onRemoteLevel(level: Float) {
            val now = System.currentTimeMillis()
            if (now - lastLevelUpdate > 100) { lastLevelUpdate = now; _state.update { it.copy(level = level) } }
        }
    }

    private fun onRtcState(st: PeerConnection.PeerConnectionState) {
        val sender = pair?.selfRole == Role.SENDER
        when (st) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                update { it.copy(streaming = true, sessionStart = if (it.streaming) it.sessionStart else System.currentTimeMillis(), error = null) }
                logEvent("connect", "Аудиосоединение установлено")
                if (sender) sendStatus()
            }
            PeerConnection.PeerConnectionState.FAILED, PeerConnection.PeerConnectionState.CLOSED -> {
                if (session == null) return
                closeSession()
                update { it.copy(streaming = false, level = 0f, route = Route.NONE) }
                logEvent("error", "Аудиосоединение потеряно")
                if (sender && streamWanted && sessionRetries < 3 && running) {
                    sessionRetries++
                    runScope?.launch { delay(Backoff.delayMs(sessionRetries)); ensureStreaming() }
                } else if (sender && streamWanted) {
                    update { it.copy(error = "Не удалось восстановить аудиосоединение. Нажмите «Переподключить».") }
                } else if (!sender) {
                    notifier.event(Notifier.ID_LINK, "Звук прервался", "Аудиосоединение потеряно, ожидание восстановления")
                }
            }
            else -> {}
        }
    }

    private fun onSamples(s: JavaAudioDeviceModule.AudioSamples) {
        val data = s.data
        if (recorder.isRecording()) recorder.feed(data, s.sampleRate, s.channelCount)
        val now = System.currentTimeMillis()
        if (now - lastLevelUpdate > 100) {
            lastLevelUpdate = now
            var sum = 0.0
            val n = data.size / 2
            for (i in 0 until n) {
                val v = ((data[2 * i + 1].toInt() shl 8) or (data[2 * i].toInt() and 0xff)).toShort().toDouble()
                sum += v * v
            }
            val lvl = if (n > 0) (sqrt(sum / n) / 32768.0).toFloat().coerceIn(0f, 1f) else 0f
            _state.update { it.copy(level = lvl) }
        }
    }

    // ---- детская: запись

    fun startRecordingLocal(onResult: (String?) -> Unit = {}) { scope.launch { onResult(startRecordingInternal()); sendStatus() } }

    fun stopRecordingLocal() { scope.launch { stopRecordingInternal(); sendStatus() } }

    private fun startRecordingInternal(): String? {
        if (session == null || !_state.value.streaming) {
            return "Запись возможна только во время передачи звука. Сначала запустите передачу."
        }
        if (recorder.isRecording()) return "Запись уже идёт"
        recId = Crypto.randomId(8)
        recStartedAt = System.currentTimeMillis()
        recorder.start(File(recStore.tmpDir, "$recId.m4a"))
        update { it.copy(recording = true) }
        notifier.recording(true)
        logEvent("info", "Запись начата")
        return null
    }

    /** Возвращает текст ошибки либо null при успехе (для результата команды). */
    private fun stopRecordingInternal(): CommandDeduper.Result? {
        if (!recorder.isRecording()) return null
        val r = recorder.stop()
        update { it.copy(recording = false) }
        notifier.recording(false)
        if (r == null) {
            logEvent("error", "Запись пуста")
            return CommandDeduper.Result(false, "Запись пуста: звук не поступал")
        }
        val id = recId
        val created = recStartedAt
        runScope?.launch(Dispatchers.IO) {
            try {
                recStore.sealPending(id, r.file, created, r.durationMs)
                sendPendingRecordings()
            } catch (e: Exception) {
                logEvent("error", "Не удалось сохранить запись: ${e.message}")
            }
        }
        logEvent("info", "Запись остановлена (${r.durationMs / 1000} с)")
        return null
    }

    /** Отправка сохранённых записей на родительское устройство (повтор до подтверждения rec_ack). */
    private suspend fun sendPendingRecordings() {
        if (sendingRecordings) return
        sendingRecordings = true
        try {
            for (rec in withContext(Dispatchers.IO) { recStore.pending() }) {
                val plain = withContext(Dispatchers.IO) { recStore.openPendingPlain(rec.id) }
                try {
                    val total = ((plain.length() + CHUNK - 1) / CHUNK).toInt()
                    if (!sendControl(JSONObject().put("type", "rec_meta").put("rid", rec.id).put("createdAt", rec.createdAt)
                            .put("durationMs", rec.durationMs).put("chunks", total))) return
                    plain.inputStream().use { input ->
                        val buf = ByteArray(CHUNK)
                        var i = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            while ((session?.bufferedAmount() ?: 0L) > 512 * 1024) delay(20)
                            if (!sendControl(JSONObject().put("type", "rec_chunk").put("rid", rec.id).put("i", i++)
                                    .put("d", Crypto.b64(buf.copyOf(n))))) return
                            delay(3)
                        }
                    }
                    sendControl(JSONObject().put("type", "rec_end").put("rid", rec.id).put("chunks", total))
                } finally {
                    plain.delete()
                }
            }
        } finally {
            sendingRecordings = false
        }
    }

    // ---- родитель: приём записи

    private fun onIncomingRecording(type: String, m: JSONObject) {
        val rid = m.optString("rid")
        if (rid.isEmpty() || !rid.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return
        when (type) {
            "rec_meta" -> runScope?.launch {
                if (withContext(Dispatchers.IO) { recStore.has(rid) }) { sendControl(JSONObject().put("type", "rec_ack").put("rid", rid)); return@launch }
                val f = File(recStore.incomingDir, "$rid.part")
                withContext(Dispatchers.IO) { f.delete() }
                incoming[rid] = Incoming(rid, m.optLong("createdAt"), m.optLong("durationMs"), m.optInt("chunks"), f)
                update { it.copy(recordingsNote = "Получение записи…") }
            }
            "rec_chunk" -> {
                val inc = incoming[rid] ?: return
                val i = m.optInt("i", -1)
                if (i < 0 || i >= inc.chunks) return
                val bytes = try { Crypto.fromB64(m.optString("d")) } catch (_: Exception) { return }
                try {
                    RandomAccessFile(inc.file, "rw").use { it.seek(i.toLong() * CHUNK); it.write(bytes) }
                    inc.got.add(i); inc.lastTs = System.currentTimeMillis()
                } catch (e: Exception) { logEvent("error", "Ошибка записи файла: ${e.message}") }
                tryFinalize(inc)
            }
            "rec_end" -> incoming[rid]?.let { tryFinalize(it) }
        }
    }

    private fun tryFinalize(inc: Incoming) {
        if (inc.got.size != inc.chunks || incoming.remove(inc.id) == null) return
        runScope?.launch(Dispatchers.IO) {
            try {
                recStore.saveReceived(inc.id, inc.createdAt, inc.durationMs, inc.file)
                sendControl(JSONObject().put("type", "rec_ack").put("rid", inc.id))
                update { it.copy(recordingsNote = "Получена новая запись") }
                notifier.event(Notifier.ID_LINK + 10, "Новая запись", "Запись звука сохранена в защищённом хранилище")
                logEvent("info", "Получена запись (${inc.durationMs / 1000} с)")
            } catch (e: Exception) {
                logEvent("error", "Не удалось сохранить запись: ${e.message}")
            }
        }
    }

    // ---- детская: геолокация

    fun startLocationLocal(onResult: (String?) -> Unit = {}) { scope.launch { onResult(startLocationInternal(settings.locationIntervalSec)); sendStatus() } }

    fun stopLocationLocal() { scope.launch { stopLocationInternal(); sendStatus() } }

    private fun startLocationInternal(intervalSec: Int): String? {
        val err = locationSharer.start(intervalSec) { fix ->
            scope.launch {
                sendControl(JSONObject().put("type", "loc").put("lat", fix.lat).put("lon", fix.lon).put("acc", fix.accuracy.toDouble())
                    .put("t", fix.ts).put("prov", fix.provider))
            }
        }
        if (err == null) {
            update { it.copy(locationSharing = true) }
            logEvent("info", "Передача местоположения включена")
        }
        return err
    }

    private fun stopLocationInternal() {
        locationSharer.stop()
        update { it.copy(locationSharing = false) }
        logEvent("info", "Передача местоположения остановлена")
    }

    // ---- статус детской

    private fun battery(): Pair<Int, Boolean> {
        val i = context.registerReceiver(null, IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return (if (level >= 0 && scale > 0) level * 100 / scale else -1) to charging
    }

    private fun sendStatus() {
        if (pair?.selfRole != Role.SENDER || links.none { it.authed } && !dcOpen) return
        val st = _state.value
        val (bat, chg) = battery()
        val note = when {
            prefs.getBoolean(KEY_UNEXPECTED, false) -> "Прошлый сеанс завершился неожиданно (перезагрузка, остановка системой или принудительная остановка)."
            st.micError != null -> st.micError
            else -> st.error ?: ""
        }
        sendControl(
            JSONObject().put("type", "status").put("streaming", st.streaming).put("mic", micGranted() && st.micError == null)
                .put("rec", recorder.isRecording()).put("loc", locationSharer.isActive()).put("bat", bat).put("chg", chg)
                .put("perm", micGranted()).put("note", note)
        )
    }

    // ------------------------------------------------------------------ фоновые задачи

    private fun startHousekeeping(rs: CoroutineScope) {
        rs.launch {
            var tick = 0
            while (isActive) {
                delay(1000)
                tick++
                val (resend, expired) = pending.tick()
                resend.forEach { cp -> transmitCommand(cp, commandParams[cp.id] ?: JSONObject()) }
                expired.forEach { cp ->
                    commandParams.remove(cp.id)
                    update { it.copy(commandStatus = "✗ ${commandTitle(cp.name)}: нет ответа от устройства (тайм-аут). Проверьте связь.") }
                    logEvent("error", "Тайм-аут команды ${cp.name}")
                }
                if (_state.value.level > 0 && System.currentTimeMillis() - lastLevelUpdate > 600) update { it.copy(level = 0f) }
                if (tick % 3 == 0) pollStats()
                if (tick % 10 == 0) heartbeat()
                if (tick % 15 == 0) { sendStatus(); batteryGuard() }
                incoming.values.filter { System.currentTimeMillis() - it.lastTs > 60_000 }.forEach { incoming.remove(it.id)?.file?.delete() }
            }
        }
    }

    private fun pollStats() {
        session?.pollStats { snap -> scope.launch { applyStats(snap) } }
    }

    private fun applyStats(s: RtcStatsSnapshot) {
        val weak = s.lossPercent > 8.0 || s.rttMs > 800
        update {
            it.copy(route = s.route, routeDetail = s.routeDetail, rttMs = s.rttMs, lossPercent = s.lossPercent, jitterMs = s.jitterMs,
                bitrateKbps = s.bitrateKbps, weakNetwork = weak && it.streaming)
        }
    }

    private fun heartbeat() {
        val p = pair ?: return
        if (p.state != PairState.TRUSTED) return
        if (links.any { it.authed } || dcOpen) {
            sendControl(JSONObject().put("type", "ping").put("ref", Crypto.randomId(4)))
            if (lastPeerActivity > 0 && System.currentTimeMillis() - lastPeerActivity > DEAD_MS) {
                logEvent("disconnect", "Нет ответа от устройства более 35 секунд")
                links.filter { it.authed }.forEach { it.close() }
                if (p.selfRole == Role.RECEIVER) closeSession()
                lastPeerActivity = 0
            }
        }
    }

    private fun batteryGuard() {
        if (pair?.selfRole != Role.SENDER || settings.stopAtBatteryPct <= 0) return
        val (bat, chg) = battery()
        if (streamWanted && bat in 0..settings.stopAtBatteryPct && !chg) {
            stopStreamInternal()
            update { it.copy(error = "Передача остановлена: критически низкий заряд ($bat%)") }
            notifier.event(Notifier.ID_BATTERY, "Передача остановлена", "Заряд $bat% — радионяня выключила микрофон, чтобы сохранить заряд")
            logEvent("error", "Остановка передачи из-за низкого заряда ($bat%)")
            sendStatus()
        }
    }

    companion object {
        private const val KEY_EXPECTED = "expected_running"
        private const val KEY_UNEXPECTED = "unexpected_stop"
        private const val CHUNK = 8192
        private const val DEAD_MS = 35_000L
    }
}
