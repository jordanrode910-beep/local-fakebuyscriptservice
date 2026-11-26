package de.atvremote.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque

data class AtvDevice(
    val name: String,
    val host: String,
    val port: Int,
    val model: String = "",
) {
    val key: String get() = name
    val isAppleTv: Boolean get() = model.startsWith("AppleTV", ignoreCase = true)
    val modelLabel: String
        get() = when {
            model.isBlank() -> "Apple Gerät"
            model.startsWith("AppleTV14") -> "Apple TV 4K (3. Gen)"
            model.startsWith("AppleTV11") -> "Apple TV 4K (2. Gen)"
            model.startsWith("AppleTV6") -> "Apple TV 4K"
            model.startsWith("AppleTV5") -> "Apple TV HD"
            model.startsWith("AppleTV") -> "Apple TV"
            model.startsWith("AudioAccessory") -> "HomePod"
            model.startsWith("Mac") -> "Mac"
            model.startsWith("iPad") -> "iPad"
            model.startsWith("iPhone") -> "iPhone"
            else -> model
        }
}

/** Finds Apple TVs in the local network via Bonjour (_companion-link._tcp). */
class Discovery(context: Context, private val onChange: (List<AtvDevice>) -> Unit) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val main = Handler(Looper.getMainLooper())
    private var lock: WifiManager.MulticastLock? = null
    private var listener: NsdManager.DiscoveryListener? = null
    private val devices = LinkedHashMap<String, AtvDevice>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    fun start() {
        stop()
        lock = wifi.createMulticastLock("atv-remote").apply { setReferenceCounted(false); acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { queue.add(info); resolveNext() }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    if (devices.remove(info.serviceName) != null) publish()
                }
            }
        }
        listener = l
        try {
            nsd.discoverServices("_companion-link._tcp", NsdManager.PROTOCOL_DNS_SD, l)
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val next = queue.pollFirst() ?: return
        resolving = true
        try {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                    main.post { resolving = false; resolveNext() }
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = info.host?.hostAddress
                    val model = info.attributes["rpMd"]?.let { String(it) } ?: ""
                    main.post {
                        if (host != null) {
                            devices[info.serviceName] = AtvDevice(info.serviceName, host.substringBefore('%'), info.port, model)
                            publish()
                        }
                        resolving = false
                        resolveNext()
                    }
                }
            })
        } catch (_: Exception) {
            resolving = false
        }
    }

    private fun publish() {
        onChange(devices.values.sortedWith(compareByDescending<AtvDevice> { it.isAppleTv }.thenBy { it.name }))
    }

    fun stop() {
        listener?.let { try { nsd.stopServiceDiscovery(it) } catch (_: Exception) {} }
        listener = null
        queue.clear()
        resolving = false
        lock?.let { try { it.release() } catch (_: Exception) {} }
        lock = null
    }
}
