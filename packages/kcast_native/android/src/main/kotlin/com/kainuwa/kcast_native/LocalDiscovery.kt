package com.kainuwa.kcast_native

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address
import java.util.ArrayDeque

private const val SERVICE_TYPE = "_kcast._tcp."

/** Announces this phone's broadcast on the local network (mDNS / NSD). */
class ServiceAnnouncer(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var listener: NsdManager.RegistrationListener? = null

    fun register(name: String, port: Int, pinRequired: Boolean) {
        val info = NsdServiceInfo()
        info.serviceName = name
        info.serviceType = SERVICE_TYPE
        info.port = port
        info.setAttribute("pin", if (pinRequired) "1" else "0")

        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            listener = l
        } catch (e: Exception) {
            listener = null
        }
    }

    fun unregister() {
        val l = listener ?: return
        listener = null
        try {
            nsd.unregisterService(l)
        } catch (e: Exception) {
            // Already unregistered.
        }
    }
}

/** Finds K-Cast broadcasts on the local network. */
class ServiceBrowser(
    context: Context,
    private val onFound: (name: String, host: String, port: Int, pinRequired: Boolean) -> Unit,
    private val onLost: (name: String) -> Unit
) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val handler = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var active = false

    fun start() {
        stop()
        active = true
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType.contains("_kcast")) {
                    handler.post {
                        if (active) {
                            queue.add(serviceInfo)
                            resolveNext()
                        }
                    }
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName
                handler.post { if (active) onLost(name) }
            }
        }
        listener = l
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
        } catch (e: Exception) {
            listener = null
            active = false
        }
    }

    fun stop() {
        active = false
        queue.clear()
        resolving = false
        val l = listener ?: return
        listener = null
        try {
            nsd.stopServiceDiscovery(l)
        } catch (e: Exception) {
            // Not running.
        }
    }

    // Android resolves one service at a time, so keep a queue.
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val next = queue.poll() ?: return
        resolving = true
        try {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    handler.post {
                        resolving = false
                        resolveNext()
                    }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val address = serviceInfo.host
                    val pinAttr = serviceInfo.attributes["pin"]
                    val pinRequired = pinAttr != null && String(pinAttr) == "1"
                    val name = serviceInfo.serviceName
                    val port = serviceInfo.port
                    handler.post {
                        if (active && address is Inet4Address) {
                            val host = address.hostAddress
                            if (host != null) onFound(name, host, port, pinRequired)
                        }
                        resolving = false
                        resolveNext()
                    }
                }
            })
        } catch (e: Exception) {
            resolving = false
        }
    }
}
