package com.radionanny.zametki.pairing

import com.radionanny.zametki.data.Role
import com.radionanny.zametki.security.SecureKv
import com.radionanny.zametki.util.Crypto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class PairState { PENDING, TRUSTED }

/** Локальное состояние пары. Секрет хранится только в зашифрованном SecureKv. */
data class PairInfo(
    val pairId: String,
    val secret: String,
    val selfId: String,
    val selfName: String,
    val selfRole: Role,
    val isCreator: Boolean,
    val state: PairState,
    val peerId: String?,
    val peerName: String?,
    val peerRole: Role?,
    val createdAt: Long,
    val expiresAt: Long,
    val peerHosts: List<String>,
    val peerPort: Int,
    val server: String
) {
    val keys: PairKeys by lazy { PairKeys(Crypto.fromB64(secret), pairId) }
    val shortSelfId: String get() = selfId.take(8)
}

/** Рабочие ключи, выводимые из общего секрета; разные метки → независимые ключи. */
class PairKeys(secret: ByteArray, val pairId: String) {
    val sig: ByteArray = Crypto.hkdf(secret, "zp/sig/v1")
    val room: String = Crypto.b64(Crypto.hkdf(secret, "zp/room/v1"))
    val sas: ByteArray = Crypto.hkdf(secret, "zp/sas/v1")
    val aad: ByteArray = pairId.toByteArray(Charsets.UTF_8)

    /** Имя NSD-сервиса не раскрывает идентификатор пары. */
    val nsdName: String = "zp-" + Crypto.sha256(pairId.toByteArray()).take(4).joinToString("") { "%02x".format(it) }
}

/** Данные подключения для QR-кода / копирования текстом. */
data class PairPayload(
    val pairId: String,
    val secret: String,
    val creatorId: String,
    val creatorName: String,
    val creatorRole: Role,
    val hosts: List<String>,
    val port: Int,
    val server: String,
    val expiresAt: Long
) {
    fun encode(): String {
        val j = JSONObject().put("v", 1).put("pid", pairId).put("sec", secret).put("did", creatorId)
            .put("dn", creatorName).put("role", creatorRole.name).put("h", JSONArray(hosts))
            .put("p", port).put("s", server).put("exp", expiresAt)
        return PREFIX + Crypto.b64(j.toString().toByteArray(Charsets.UTF_8))
    }

    companion object {
        const val PREFIX = "ZPLUS1:"
        const val VALIDITY_MS = 10 * 60_000L

        fun decode(text: String): PairPayload? = try {
            val clean = text.filter { !it.isWhitespace() }
            require(clean.startsWith(PREFIX))
            val j = JSONObject(String(Crypto.fromB64(clean.removePrefix(PREFIX)), Charsets.UTF_8))
            require(j.getInt("v") == 1)
            val hosts = j.getJSONArray("h").let { a -> (0 until a.length()).map { a.getString(it) } }
            val secret = j.getString("sec")
            require(Crypto.fromB64(secret).size == 32)
            PairPayload(
                j.getString("pid"), secret, j.getString("did"), j.getString("dn"),
                Role.valueOf(j.getString("role")), hosts, j.getInt("p"), j.optString("s", ""), j.getLong("exp")
            )
        } catch (_: Exception) {
            null
        }
    }
}

class PairStore(private val kv: SecureKv) {
    private val _pair = MutableStateFlow(load())
    val pair: StateFlow<PairInfo?> = _pair

    /** Постоянный идентификатор устройства (не меняется при смене пары). */
    fun deviceId(): String = kv.get(DEVICE_KEY) ?: Crypto.randomId(8).also { kv.put(DEVICE_KEY, it) }

    fun create(name: String, role: Role, port: Int, server: String, now: Long = System.currentTimeMillis()): PairInfo {
        val p = PairInfo(
            pairId = Crypto.randomId(16), secret = Crypto.b64(Crypto.randomBytes(32)), selfId = deviceId(),
            selfName = name, selfRole = role, isCreator = true, state = PairState.PENDING,
            peerId = null, peerName = null, peerRole = null, createdAt = now,
            expiresAt = now + PairPayload.VALIDITY_MS, peerHosts = emptyList(), peerPort = port, server = server
        )
        save(p)
        return p
    }

    fun join(payload: PairPayload, name: String, now: Long = System.currentTimeMillis()): PairInfo {
        val role = if (payload.creatorRole == Role.SENDER) Role.RECEIVER else Role.SENDER
        val p = PairInfo(
            pairId = payload.pairId, secret = payload.secret, selfId = deviceId(), selfName = name,
            selfRole = role, isCreator = false, state = PairState.PENDING, peerId = payload.creatorId,
            peerName = payload.creatorName, peerRole = payload.creatorRole, createdAt = now,
            expiresAt = payload.expiresAt, peerHosts = payload.hosts, peerPort = payload.port, server = payload.server
        )
        save(p)
        return p
    }

    fun markTrusted(peerId: String, peerName: String, peerRole: Role) {
        _pair.value?.let { save(it.copy(state = PairState.TRUSTED, peerId = peerId, peerName = peerName, peerRole = peerRole)) }
    }

    fun updatePeerAddress(hosts: List<String>, port: Int) {
        _pair.value?.let { if (it.peerHosts != hosts || it.peerPort != port) save(it.copy(peerHosts = hosts, peerPort = port)) }
    }

    fun updateSelf(name: String? = null, role: Role? = null, server: String? = null) {
        _pair.value?.let { save(it.copy(selfName = name ?: it.selfName, selfRole = role ?: it.selfRole, server = server ?: it.server)) }
    }

    /** Удаление пары = отзыв ключей: секрет стирается, старый QR больше не работает. */
    fun clear() {
        kv.remove(PAIR_KEY)
        _pair.value = null
    }

    private fun save(p: PairInfo) {
        val j = JSONObject().put("pid", p.pairId).put("sec", p.secret).put("sid", p.selfId).put("sn", p.selfName)
            .put("sr", p.selfRole.name).put("cr", p.isCreator).put("st", p.state.name)
            .put("peid", p.peerId ?: JSONObject.NULL).put("pen", p.peerName ?: JSONObject.NULL)
            .put("per", p.peerRole?.name ?: JSONObject.NULL).put("ca", p.createdAt).put("ea", p.expiresAt)
            .put("ph", JSONArray(p.peerHosts)).put("pp", p.peerPort).put("srv", p.server)
        kv.put(PAIR_KEY, j.toString())
        _pair.value = p
    }

    private fun load(): PairInfo? = try {
        kv.get(PAIR_KEY)?.let { s ->
            val j = JSONObject(s)
            PairInfo(
                j.getString("pid"), j.getString("sec"), j.getString("sid"), j.getString("sn"),
                Role.valueOf(j.getString("sr")), j.getBoolean("cr"), PairState.valueOf(j.getString("st")),
                j.optString("peid").takeIf { !j.isNull("peid") && it.isNotEmpty() },
                j.optString("pen").takeIf { !j.isNull("pen") && it.isNotEmpty() },
                if (j.isNull("per")) null else Role.valueOf(j.getString("per")),
                j.getLong("ca"), j.getLong("ea"),
                j.getJSONArray("ph").let { a -> (0 until a.length()).map { a.getString(it) } },
                j.getInt("pp"), j.optString("srv", "")
            )
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val PAIR_KEY = "pair_info"
        private const val DEVICE_KEY = "device_id"
    }
}
