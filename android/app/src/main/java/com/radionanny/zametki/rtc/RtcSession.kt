package com.radionanny.zametki.rtc

import com.radionanny.zametki.data.Quality
import com.radionanny.zametki.net.IceConfig
import com.radionanny.zametki.net.IpClassifier
import com.radionanny.zametki.util.Sdp
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.AudioTrackSink
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import kotlin.math.sqrt

enum class Route(val title: String) {
    NONE("нет"), LOCAL("локальная сеть"), DIRECT("прямое (через интернет)"), RELAY("через TURN-сервер (ретрансляция)")
}

data class RtcStatsSnapshot(
    val route: Route = Route.NONE,
    val routeDetail: String = "",
    val rttMs: Int = -1,
    val lossPercent: Double = 0.0,
    val jitterMs: Int = 0,
    val bitrateKbps: Int = 0
)

object RouteClassifier {
    fun classify(localType: String?, remoteType: String?, localIp: String?, remoteIp: String?): Route = when {
        localType == null && remoteType == null -> Route.NONE
        localType == "relay" || remoteType == "relay" -> Route.RELAY
        IpClassifier.isLocalScope(localIp?.let { IpClassifier.classify(it) }) &&
            IpClassifier.isLocalScope(remoteIp?.let { IpClassifier.classify(it) }) -> Route.LOCAL
        else -> Route.DIRECT
    }
}

/** Одно WebRTC-соединение: аудио (Opus 48 кГц, моно) + защищённый канал данных для команд. */
class RtcSession(
    private val rtc: RtcFactory,
    private val isSender: Boolean,
    ice: IceConfig?,
    private val quality: Quality,
    agc: Boolean,
    private val cb: Callback
) {
    interface Callback {
        fun onSignal(msg: JSONObject)
        fun onControlText(text: String)
        fun onDataChannelState(open: Boolean)
        fun onConnectionState(state: PeerConnection.PeerConnectionState)
        fun onRemoteLevel(level: Float)
    }

    private var pc: PeerConnection? = null
    private var dc: DataChannel? = null
    private var sender: RtpSender? = null
    private var localTrack: AudioTrack? = null
    private var remoteTrack: AudioTrack? = null
    private val pendingIce = ArrayList<IceCandidate>()
    private var remoteSet = false
    private var prevBytes = 0L
    private var prevTs = 0L
    @Volatile var currentBitrate: Int = quality.maxBps
        private set
    private var goodStreak = 0
    @Volatile private var closed = false
    private var volume = 1.0

    private val sink = AudioTrackSink { audioData, bits, _, _, frames, _ ->
        if (bits == 16 && frames > 0) {
            val bb = audioData.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var sum = 0.0
            val n = minOf(frames, bb.remaining() / 2)
            for (i in 0 until n) { val s = bb.getShort(i * 2).toDouble(); sum += s * s }
            if (n > 0) cb.onRemoteLevel((sqrt(sum / n) / 32768.0).toFloat().coerceIn(0f, 1f))
        }
    }

    init {
        val servers = ArrayList<PeerConnection.IceServer>()
        if (ice != null) {
            if (ice.stunUrls.isNotEmpty()) servers.add(PeerConnection.IceServer.builder(ice.stunUrls).createIceServer())
            if (ice.turnUrls.isNotEmpty()) servers.add(
                PeerConnection.IceServer.builder(ice.turnUrls).setUsername(ice.username).setPassword(ice.credential).createIceServer()
            )
        }
        val cfg = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            iceTransportsType = PeerConnection.IceTransportsType.ALL
        }
        pc = rtc.factory.createPeerConnection(cfg, object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
            override fun onAddStream(s: MediaStream?) {}
            override fun onRemoveStream(s: MediaStream?) {}
            override fun onRenegotiationNeeded() {}
            override fun onIceCandidate(c: IceCandidate) {
                cb.onSignal(
                    JSONObject().put("type", "ice").put("mid", c.sdpMid).put("idx", c.sdpMLineIndex).put("cand", c.sdp)
                )
            }
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) { cb.onConnectionState(s) }
            override fun onDataChannel(ch: DataChannel) { attachChannel(ch) }
            override fun onTrack(t: RtpTransceiver) { attachRemote(t.receiver) }
            override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
        })
        if (isSender) {
            val c = MediaConstraints()
            c.optional.add(MediaConstraints.KeyValuePair("googAutoGainControl", agc.toString()))
            c.optional.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            c.optional.add(MediaConstraints.KeyValuePair("googHighpassFilter", "true"))
            val src = rtc.factory.createAudioSource(c)
            localTrack = rtc.factory.createAudioTrack("zp-mic", src)
            sender = pc?.addTrack(localTrack, listOf("zp"))
            attachChannel(pc?.createDataChannel("ctl", DataChannel.Init().apply { ordered = true }))
            applyBitrate(currentBitrate)
        }
    }

    private fun attachChannel(ch: DataChannel?) {
        if (ch == null) return
        dc = ch
        ch.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(prev: Long) {}
            override fun onStateChange() { cb.onDataChannelState(ch.state() == DataChannel.State.OPEN) }
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                cb.onControlText(String(bytes, Charsets.UTF_8))
            }
        })
    }

    private fun attachRemote(r: RtpReceiver) {
        val t = r.track()
        if (t is AudioTrack) {
            remoteTrack = t
            t.setEnabled(true)
            t.setVolume(volume)
            t.addSink(sink)
        }
    }

    fun createOffer() {
        val p = pc ?: return
        p.createOffer(object : Sdp1() {
            override fun onCreateSuccess(d: SessionDescription) {
                val tuned = SessionDescription(d.type, Sdp.tuneOpus(d.description, currentBitrate, quality.dtx))
                p.setLocalDescription(Sdp1(), tuned)
                cb.onSignal(JSONObject().put("type", "offer").put("sdp", tuned.description))
            }
        }, MediaConstraints())
    }

    fun handleSignal(m: JSONObject) {
        val p = pc ?: return
        when (m.optString("type")) {
            "offer" -> p.setRemoteDescription(object : Sdp1() {
                override fun onSetSuccess() {
                    remoteSet = true
                    flushIce()
                    p.createAnswer(object : Sdp1() {
                        override fun onCreateSuccess(d: SessionDescription) {
                            val tuned = SessionDescription(d.type, Sdp.tuneOpus(d.description, quality.maxBps, quality.dtx))
                            p.setLocalDescription(Sdp1(), tuned)
                            cb.onSignal(JSONObject().put("type", "answer").put("sdp", tuned.description))
                        }
                    }, MediaConstraints())
                }
            }, SessionDescription(SessionDescription.Type.OFFER, m.getString("sdp")))
            "answer" -> p.setRemoteDescription(object : Sdp1() {
                override fun onSetSuccess() { remoteSet = true; flushIce() }
            }, SessionDescription(SessionDescription.Type.ANSWER, m.getString("sdp")))
            "ice" -> {
                val c = IceCandidate(m.optString("mid"), m.optInt("idx"), m.getString("cand"))
                if (remoteSet) p.addIceCandidate(c) else pendingIce.add(c)
            }
        }
    }

    private fun flushIce() {
        pc?.let { p -> pendingIce.forEach { p.addIceCandidate(it) } }
        pendingIce.clear()
    }

    fun sendControl(text: String): Boolean {
        val ch = dc ?: return false
        if (ch.state() != DataChannel.State.OPEN) return false
        return ch.send(DataChannel.Buffer(ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)), false))
    }

    fun bufferedAmount(): Long = dc?.bufferedAmount() ?: 0L

    fun setVolume(v: Double) { volume = v; remoteTrack?.setVolume(v) }

    fun setMuted(muted: Boolean) { remoteTrack?.setEnabled(!muted) }

    fun applyBitrate(bps: Int) {
        currentBitrate = bps
        val s = sender ?: return
        runCatching {
            val params = s.parameters
            if (params.encodings.isNotEmpty()) {
                params.encodings[0].maxBitrateBps = bps
                s.setParameters(params)
            }
        }
    }

    /** Сбор статистики: маршрут (локальный/прямой/TURN), RTT, потери, джиттер, битрейт; адаптация битрейта на отправителе. */
    fun pollStats(onResult: (RtcStatsSnapshot) -> Unit) {
        val p = pc ?: return
        if (closed) return
        p.getStats { report ->
            if (closed) return@getStats
            val all = report.statsMap
            fun num(m: Map<String, Any>, k: String) = (m[k] as? Number)?.toDouble()
            val transport = all.values.firstOrNull { it.type == "transport" && it.members["selectedCandidatePairId"] != null }
            val pairId = transport?.members?.get("selectedCandidatePairId") as? String
            val pair = pairId?.let { all[it] } ?: all.values.firstOrNull {
                it.type == "candidate-pair" && it.members["nominated"] == true && it.members["state"] == "succeeded"
            }
            val local = (pair?.members?.get("localCandidateId") as? String)?.let { all[it] }
            val remote = (pair?.members?.get("remoteCandidateId") as? String)?.let { all[it] }
            fun ip(s: org.webrtc.RTCStats?) = (s?.members?.get("address") ?: s?.members?.get("ip")) as? String
            val route = RouteClassifier.classify(
                local?.members?.get("candidateType") as? String, remote?.members?.get("candidateType") as? String, ip(local), ip(remote)
            )
            val proto = (local?.members?.get("relayProtocol") ?: local?.members?.get("protocol")) as? String
            val url = local?.members?.get("url") as? String
            val detail = buildString {
                append(route.title)
                if (proto != null) append(", ").append(proto.uppercase())
                if (route == Route.RELAY && url != null) append(", ").append(url.substringAfter(':').substringBefore('?'))
            }
            var rtt = pair?.members?.let { num(it, "currentRoundTripTime") }?.let { (it * 1000).toInt() } ?: -1
            var loss = 0.0
            var jitter = 0
            var bytes = 0L
            for (s in all.values) {
                val m = s.members
                if (isSender && s.type == "remote-inbound-rtp") {
                    loss = (num(m, "fractionLost") ?: 0.0) * 100
                    jitter = ((num(m, "jitter") ?: 0.0) * 1000).toInt()
                    if (rtt < 0) rtt = ((num(m, "roundTripTime") ?: -0.001) * 1000).toInt()
                } else if (isSender && s.type == "outbound-rtp") {
                    bytes = (m["bytesSent"] as? Number)?.toLong() ?: bytes
                } else if (!isSender && s.type == "inbound-rtp") {
                    val lost = num(m, "packetsLost") ?: 0.0
                    val recv = num(m, "packetsReceived") ?: 0.0
                    loss = if (lost + recv > 0) lost * 100 / (lost + recv) else 0.0
                    jitter = ((num(m, "jitter") ?: 0.0) * 1000).toInt()
                    bytes = (m["bytesReceived"] as? Number)?.toLong() ?: bytes
                }
            }
            val nowMs = System.currentTimeMillis()
            val kbps = if (prevTs > 0 && nowMs > prevTs && bytes >= prevBytes) ((bytes - prevBytes) * 8 / (nowMs - prevTs)).toInt() else 0
            prevBytes = bytes; prevTs = nowMs
            if (isSender && route != Route.NONE) {
                val step = AdaptiveBitrate.next(currentBitrate, quality.maxBps, loss, rtt, goodStreak)
                goodStreak = step.goodStreak
                if (step.bitrate != currentBitrate) applyBitrate(step.bitrate)
            }
            onResult(RtcStatsSnapshot(route, detail, rtt, loss, jitter, kbps))
        }
    }

    fun restartIce() { pc?.restartIce() }

    fun close() {
        if (closed) return
        closed = true
        runCatching { remoteTrack?.removeSink(sink) }
        runCatching { dc?.unregisterObserver(); dc?.close() }
        runCatching { pc?.close() }
        runCatching { dc?.dispose() }
        runCatching { localTrack?.dispose() }
        runCatching { pc?.dispose() }
        pc = null; dc = null; sender = null; localTrack = null; remoteTrack = null
    }

    private open class Sdp1 : SdpObserver {
        override fun onCreateSuccess(d: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(e: String?) {}
        override fun onSetFailure(e: String?) {}
    }
}
