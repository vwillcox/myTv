package com.vwillcox.mytv.music.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.Inet4Address

data class FoundServer(val name: String, val url: String)

/** Music Assistant servers that announce themselves on the network, as they're found. */
@Suppress("DEPRECATION") // resolveService's replacement needs Android 14.
fun findServers(context: Context): Flow<List<FoundServer>> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val found = LinkedHashMap<String, FoundServer>()
    // Android resolves one at a time and fails the rest.
    val waiting = ArrayDeque<NsdServiceInfo>()
    var busy = false

    fun next() {
        if (busy) return
        val service = waiting.removeFirstOrNull() ?: return
        busy = true
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) = synchronized(found) { busy = false; next() }
            override fun onServiceResolved(info: NsdServiceInfo) = synchronized(found) {
                val host = info.host
                if (host != null) {
                    val address = host.hostAddress.orEmpty().substringBefore('%')
                    val base = if (host is Inet4Address) "http://$address:${info.port}" else "http://[$address]:${info.port}"
                    found[info.serviceName] = FoundServer(info.attributes["name"]?.decodeToString()?.ifBlank { null } ?: "Music Assistant", base)
                    trySend(found.values.distinctBy { it.url })
                }
                busy = false
                next()
            }
        })
    }

    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(info: NsdServiceInfo) = synchronized(found) { waiting.addLast(info); next() }
        override fun onServiceLost(info: NsdServiceInfo) = synchronized(found) { if (found.remove(info.serviceName) != null) trySend(found.values.toList()); Unit }
        override fun onDiscoveryStarted(type: String) {}
        override fun onDiscoveryStopped(type: String) {}
        override fun onStartDiscoveryFailed(type: String, code: Int) {}
        override fun onStopDiscoveryFailed(type: String, code: Int) {}
    }
    runCatching { nsd.discoverServices("_mass._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }
    awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}
