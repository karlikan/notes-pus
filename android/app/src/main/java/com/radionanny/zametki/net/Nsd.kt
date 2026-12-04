package com.radionanny.zametki.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.util.concurrent.ConcurrentLinkedQueue

/** Обнаружение устройства в локальной сети через NSD / mDNS (без интернета и без сервера). */
class NsdHelper(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var reg: NsdManager.RegistrationListener? = null
    private var disc: NsdManager.DiscoveryListener? = null
    private val queue = ConcurrentLinkedQueue<NsdServiceInfo>()
    @Volatile private var resolving = false

    fun register(name: String, port: Int, onError: (String) -> Unit) {
        unregister()
        val info = NsdServiceInfo().apply { serviceName = name; serviceType = TYPE; setPort(port) }
        val l = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) = onError("NSD: не удалось опубликовать сервис (код $code)")
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
        }
        reg = l
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { onError("NSD: ${it.message}") }
    }

    fun unregister() {
        reg?.let { runCatching { nsd.unregisterService(it) } }
        reg = null
    }

    fun startDiscovery(namePrefix: String, onFound: (host: String, port: Int) -> Unit, onError: (String) -> Unit) {
        stopDiscovery()
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(t: String, code: Int) = onError("NSD: не удалось начать поиск (код $code)")
            override fun onStopDiscoveryFailed(t: String, code: Int) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onServiceFound(i: NsdServiceInfo) {
                if (i.serviceName.startsWith(namePrefix)) {
                    queue.add(i)
                    resolveNext(onFound)
                }
            }
        }
        disc = l
        runCatching { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { onError("NSD: ${it.message}") }
    }

    fun stopDiscovery() {
        disc?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        disc = null
        queue.clear()
    }

    // NsdManager умеет разрешать только один сервис за раз, поэтому запросы идут по очереди.
    @Suppress("DEPRECATION")
    private fun resolveNext(onFound: (String, Int) -> Unit) {
        if (resolving) return
        val next = queue.poll() ?: return
        resolving = true
        runCatching {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) { resolving = false; resolveNext(onFound) }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    resolving = false
                    i.host?.hostAddress?.let { onFound(it, i.port) }
                    resolveNext(onFound)
                }
            })
        }.onFailure { resolving = false }
    }

    companion object { const val TYPE = "_zametkiplus._tcp." }
}
