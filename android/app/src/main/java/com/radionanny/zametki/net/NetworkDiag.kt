package com.radionanny.zametki.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

data class LocalAddr(val iface: String, val ip: String, val cls: IpClass)

object NetworkDiag {
    fun localAddresses(): List<LocalAddr> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { ni ->
            ni.inetAddresses.toList().mapNotNull { a ->
                val cls = IpClassifier.classify(a)
                if (cls == IpClass.LINK_LOCAL || cls == IpClass.LOOPBACK || cls == IpClass.OTHER) null
                else LocalAddr(ni.name, a.hostAddress?.substringBefore('%') ?: return@mapNotNull null, cls)
            }
        }
    } catch (_: Exception) {
        emptyList()
    }

    fun transport(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "нет сети"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная сеть"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "другая сеть"
        }
    }

    fun hasInternet(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** Уровень сигнала активной сети в дБм, если система его сообщает. */
    fun signalDbm(context: Context): Int? {
        if (android.os.Build.VERSION.SDK_INT < 29) return null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val s = cm.getNetworkCapabilities(cm.activeNetwork)?.signalStrength ?: return null
        return if (s == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED) null else s
    }

    /** Публичный адрес определяется ТОЛЬКО через собственный сервер пользователя (/whoami). */
    suspend fun publicIp(serverWss: String?): String? {
        val base = serverWss?.let { ServerUrl.normalize(it) } ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val c = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).build()
                c.newCall(Request.Builder().url(ServerUrl.httpBase(base) + "/whoami").build()).execute().use { r ->
                    if (!r.isSuccessful) null else JSONObject(r.body.string()).optString("ip").takeIf { it.isNotEmpty() }
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

/** Объяснение пользователю, почему прямое соединение возможно или невозможно, и что делать. */
object NatAdvisor {
    fun advise(addrs: List<LocalAddr>, publicIp: String?, port: Int): List<String> {
        if (addrs.isEmpty()) return listOf("Нет активного сетевого адреса: проверьте Wi-Fi или мобильный интернет.")
        val out = ArrayList<String>()
        val v6 = addrs.any { it.cls == IpClass.GLOBAL_V6 }
        val pubV4 = addrs.any { it.cls == IpClass.PUBLIC_V4 }
        val cgnat = addrs.any { it.cls == IpClass.CGNAT }
        val privV4 = addrs.any { it.cls == IpClass.PRIVATE_V4 }
        if (v6) out += "Есть глобальный IPv6: прямое соединение возможно, если брандмауэр роутера/оператора пропускает входящие подключения на порт $port (TCP/UDP)."
        if (pubV4) out += "Публичный IPv4 назначен прямо устройству: входящие подключения на порт $port возможны."
        if (cgnat) out += "Обнаружен адрес CGNAT (100.64.0.0/10): оператор использует общий NAT, входящие подключения на это устройство невозможны. Варианты: IPv6, подключение второго телефона к той же Wi-Fi сети, собственный TURN-сервер (маршрут будет показан как «через TURN»)."
        if (privV4 && !cgnat) {
            if (publicIp != null && !pubV4) out += "Устройство за NAT роутера (внешний адрес $publicIp). Для прямого соединения пробросьте на роутере порт $port (TCP и UDP) на адрес этого телефона либо используйте IPv6."
            else if (publicIp == null) out += "Устройство в частной сети (Wi-Fi). Внешний адрес не определён: укажите свой сервер в настройках, чтобы определить публичный IP и CGNAT."
        }
        if (!v6 && !pubV4) out += "Глобальный IPv6 не обнаружен."
        return out
    }
}
