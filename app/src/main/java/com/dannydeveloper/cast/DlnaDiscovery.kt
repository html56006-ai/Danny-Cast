package com.dannydeveloper.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class CastProtocol(val label: String, val priority: Int) {
    DLNA("DLNA/AVTransport", 4),
    GOOGLE_CAST("Google Cast", 3),
    DIAL_TV("DIAL/TV", 2),
    UPNP("UPnP", 1)
}

data class CastDevice(
    val name: String,
    val locationUrl: String,
    val hostIp: String,
    val protocol: CastProtocol = CastProtocol.UPNP,
    val dialAppUrl: String? = null
)

class DlnaDiscovery(private val context: Context) {

    private companion object {
        const val SSDP_ADDRESS = "239.255.255.250"
        const val SSDP_PORT = 1900
        val SEARCH_TARGETS = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "upnp:rootdevice",
            "urn:dial-multiscreen-org:service:dial:1"
        )
        val MDSA_TYPES = listOf(
            "_googlecast._tcp.",
            "_androidtvremote2._tcp.",
            "_companion-link._tcp."
        )
    }

    suspend fun discoverDevices(timeoutMs: Int = 3500): List<CastDevice> = withContext(Dispatchers.IO) {
        val devicesByKey = ConcurrentHashMap<String, CastDevice>()

        // 1) mDNS / NSD (Google TV, Android TV, Cast receivers)
        discoverViaNsd(devicesByKey, timeoutMs = 1500)

        // 2) SSDP (DLNA AVTransport, DIAL, UPnP)
        discoverViaSsdp(devicesByKey, timeoutMs = timeoutMs)

        devicesByKey.values.sortedWith(
            compareByDescending<CastDevice> { it.protocol.priority }.thenBy { it.name }
        )
    }

    private fun discoverViaNsd(outMap: ConcurrentHashMap<String, CastDevice>, timeoutMs: Int) {
        val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return

        val listeners = mutableListOf<NsdManager.DiscoveryListener>()

        for (serviceType in MDSA_TYPES) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    val resolveListener = object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val host = info.host?.hostAddress ?: return
                            val proto = if (serviceType.contains("googlecast")) {
                                CastProtocol.GOOGLE_CAST
                            } else {
                                CastProtocol.UPNP
                            }
                            val name = info.serviceName?.trim().takeUnless { it.isNullOrEmpty() }
                                ?: "Cast TV ($host)"
                            val location = "http://$host:${info.port}/"
                            mergeDevice(
                                outMap,
                                CastDevice(
                                    name = name,
                                    locationUrl = location,
                                    hostIp = host,
                                    protocol = proto
                                )
                            )
                        }
                    }
                    try {
                        nsdManager.resolveService(serviceInfo, resolveListener)
                    } catch (_: Exception) {
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            }

            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                listeners.add(listener)
            } catch (_: Exception) {
            }
        }

        try {
            Thread.sleep(timeoutMs.toLong())
        } catch (_: InterruptedException) {
        }

        for (listener in listeners) {
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
    }

    private fun discoverViaSsdp(outMap: ConcurrentHashMap<String, CastDevice>, timeoutMs: Int) {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("DannyCastSsdpLock")?.apply {
            setReferenceCounted(true)
            acquire()
        }

        try {
            val group = InetAddress.getByName(SSDP_ADDRESS)

            MulticastSocket().use { socket ->
                socket.soTimeout = 500
                socket.broadcast = true

                for (st in SEARCH_TARGETS) {
                    val sendData = buildMSearchMessage(st).toByteArray(Charsets.UTF_8)
                    val sendPacket = DatagramPacket(sendData, sendData.size, group, SSDP_PORT)
                    socket.send(sendPacket)
                }

                val endTime = System.currentTimeMillis() + timeoutMs
                val buffer = ByteArray(4096)

                while (System.currentTimeMillis() < endTime) {
                    try {
                        val receivePacket = DatagramPacket(buffer, buffer.size)
                        socket.receive(receivePacket)
                        val response = String(
                            receivePacket.data,
                            0,
                            receivePacket.length,
                            Charsets.UTF_8
                        )
                        val location = extractLocationHeader(response) ?: continue
                        val hostIp = receivePacket.address?.hostAddress ?: extractHost(location)
                        val dialUrl = extractHeader(response, "application-url:")
                        val serverHeader = extractHeader(response, "server:")

                        val info = fetchDeviceInfo(location)
                        val friendlyName = info.friendlyName
                            ?: info.modelName
                            ?: cleanServerName(serverHeader)
                            ?: "Smart TV ($hostIp)"

                        val protocol = when {
                            info.hasAvTransport -> CastProtocol.DLNA
                            dialUrl != null || response.contains("dial", ignoreCase = true) -> CastProtocol.DIAL_TV
                            else -> CastProtocol.UPNP
                        }

                        mergeDevice(
                            outMap,
                            CastDevice(
                                name = friendlyName,
                                locationUrl = location,
                                hostIp = hostIp,
                                protocol = protocol,
                                dialAppUrl = dialUrl
                            )
                        )
                    } catch (_: SocketTimeoutException) {
                    } catch (_: Exception) {
                    }
                }
            }
        } finally {
            try {
                if (multicastLock?.isHeld == true) {
                    multicastLock.release()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun mergeDevice(outMap: ConcurrentHashMap<String, CastDevice>, candidate: CastDevice) {
        val key = candidate.hostIp
        val existing = outMap[key]
        if (existing == null || candidate.protocol.priority > existing.protocol.priority) {
            outMap[key] = candidate
        }
    }

    private fun buildMSearchMessage(searchTarget: String): String {
        return "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: $searchTarget\r\n\r\n"
    }

    private fun extractHeader(response: String, prefix: String): String? {
        return response.lineSequence()
            .firstOrNull { it.lowercase(Locale.US).startsWith(prefix) }
            ?.substringAfter(":", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun extractLocationHeader(response: String): String? = extractHeader(response, "location:")

    private data class DeviceXmlInfo(
        val friendlyName: String?,
        val modelName: String?,
        val hasAvTransport: Boolean
    )

    private fun fetchDeviceInfo(locationUrl: String): DeviceXmlInfo {
        return try {
            val conn = (URL(locationUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 2200
                instanceFollowRedirects = true
            }
            val xml = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val friendlyName = extractTag(xml, "friendlyName")
            val modelName = extractTag(xml, "modelName") ?: extractTag(xml, "modelDescription")
            val hasAvTransport = xml.contains("AVTransport", ignoreCase = true)

            DeviceXmlInfo(friendlyName, modelName, hasAvTransport)
        } catch (_: Exception) {
            DeviceXmlInfo(null, null, false)
        }
    }

    private fun extractTag(xml: String, tag: String): String? {
        val match = Regex("<$tag>(.*?)</$tag>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(xml)
        return match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun cleanServerName(server: String?): String? {
        if (server.isNullOrBlank()) return null
        return server.substringBefore("/").trim().takeIf { it.isNotEmpty() }
    }

    private fun extractHost(urlString: String): String {
        return try {
            URL(urlString).host ?: urlString
        } catch (_: Exception) {
            urlString
        }
    }
}
