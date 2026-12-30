package com.koyshare.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import com.koyshare.core.model.DiscoveredDevice
import com.koyshare.core.protocol.KspConstants
import java.net.Inet4Address
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android NSD (mDNS / DNS-SD) publisher and browser for _koyshare._tcp.
 */
class NsdDiscoveryService(
    context: Context,
    private val localDeviceId: String,
    private val onDeviceFound: (DiscoveredDevice) -> Unit,
    private val onDeviceRemoved: (String) -> Unit,
) {
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val resolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val resolving = AtomicBoolean(false)
    private val serviceNameToId = mutableMapOf<String, String>()
    private var started = false

    fun start(
        deviceName: String,
        deviceType: String,
        osVersion: String,
        tcpPort: Int,
        fingerprintPreview: String,
    ) {
        stop()
        started = true
        registerService(deviceName, deviceType, osVersion, tcpPort, fingerprintPreview)
        startDiscovery()
    }

    private fun registerService(
        deviceName: String,
        deviceType: String,
        osVersion: String,
        tcpPort: Int,
        fingerprintPreview: String,
    ) {
        val shortId = localDeviceId.replace("-", "").take(12)
        val info = NsdServiceInfo().apply {
            serviceName = "KOY-$shortId"
            serviceType = KspConstants.MDNS_SERVICE_TYPE_NSD
            port = tcpPort
            setAttribute("v", "1")
            setAttribute("id", localDeviceId)
            setAttribute("name", deviceName.take(60))
            setAttribute("type", deviceType)
            setAttribute("os", "android")
            setAttribute("osv", osVersion)
            setAttribute("fp", fingerprintPreview.take(16))
            setAttribute("caps", "tcp,tls13,resume,folder,multidevice")
            setAttribute("qport", "0")
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Log.i(TAG, "NSD registered as ${serviceInfo.serviceName}")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD registration failed: $errorCode")
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = listener
        try {
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register NSD service", e)
        }
    }

    private fun startDiscovery() {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "NSD discovery start failed: $errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {
                Log.i(TAG, "NSD discovery started for $serviceType")
            }

            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("_koyshare")) return
                resolveQueue.add(serviceInfo)
                drainResolveQueue()
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val id = synchronized(serviceNameToId) {
                    serviceNameToId.remove(serviceInfo.serviceName)
                }
                if (id != null && id != localDeviceId) {
                    onDeviceRemoved(id)
                }
            }
        }
        discoveryListener = listener
        try {
            nsdManager.discoverServices(
                KspConstants.MDNS_SERVICE_TYPE_NSD,
                NsdManager.PROTOCOL_DNS_SD,
                listener,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start NSD discovery", e)
        }
    }

    private fun drainResolveQueue() {
        if (!started || !resolving.compareAndSet(false, true)) return
        val next = resolveQueue.poll() ?: run {
            resolving.set(false)
            return
        }
        try {
            @Suppress("DEPRECATION")
            nsdManager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    resolving.set(false)
                    drainResolveQueue()
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    try {
                        val attrs = info.attributes.mapValues { (_, v) ->
                            v?.toString(Charsets.UTF_8).orEmpty()
                        }
                        val devId = attrs["id"].orEmpty()
                        val preferredHost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            val addrs = info.hostAddresses
                            addrs.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
                                ?: addrs.firstOrNull { !it.isLoopbackAddress }?.hostAddress
                                ?: ""
                        } else {
                            @Suppress("DEPRECATION")
                            info.host?.hostAddress.orEmpty()
                        }
                        val host = preferredHost.substringBefore('%')
                        if (devId.isNotBlank() && devId != localDeviceId && host.isNotBlank()) {
                            synchronized(serviceNameToId) {
                                serviceNameToId[info.serviceName] = devId
                            }
                            onDeviceFound(
                                DiscoveredDevice(
                                    id = devId,
                                    name = attrs["name"].orEmpty().ifBlank { "Device-${devId.take(6)}" },
                                    deviceType = attrs["type"].orEmpty().ifBlank { "unknown" },
                                    os = attrs["os"].orEmpty().ifBlank { "unknown" },
                                    osVersion = attrs["osv"].orEmpty(),
                                    host = host,
                                    port = info.port.takeIf { it > 0 } ?: KspConstants.DEFAULT_TCP_PORT,
                                    quicPort = attrs["qport"]?.toIntOrNull() ?: 0,
                                    fingerprintPreview = attrs["fp"].orEmpty(),
                                    lastSeenMs = System.currentTimeMillis(),
                                    online = true,
                                    source = "nsd",
                                ),
                            )
                        }
                    } finally {
                        resolving.set(false)
                        drainResolveQueue()
                    }
                }
            })
        } catch (_: Exception) {
            resolving.set(false)
            drainResolveQueue()
        }
    }

    fun stop() {
        started = false
        resolveQueue.clear()
        discoveryListener?.let {
            try {
                nsdManager.stopServiceDiscovery(it)
            } catch (_: Exception) {
            }
        }
        discoveryListener = null
        registrationListener?.let {
            try {
                nsdManager.unregisterService(it)
            } catch (_: Exception) {
            }
        }
        registrationListener = null
        synchronized(serviceNameToId) { serviceNameToId.clear() }
    }

    companion object {
        private const val TAG = "KoyNsd"
    }
}
