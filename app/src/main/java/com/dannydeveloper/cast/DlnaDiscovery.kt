package com.dannydeveloper.cast

import android.content.Context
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

data class CastDevice(
    val name: String,
    val locationUrl: String,
    val hostIp: String,
    val protocol: String = "DLNA"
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
    }

    suspend fun discoverDevices(timeoutMs: Int = 3500): List<CastDevice> = withContext(Dispatchers.IO) {
        val foundByIp = linkedMapOf<String, CastDevice>()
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
                        val info = fetchDeviceInfo(location)
                        val serverHeader = extractHeader(response, "server:")

                        val friendlyName = info.friendlyName
                            ?: info.modelName
                            ?: cleanServerName(serverHeader)
                            ?: "Smart TV ($hostIp)"

                        val protocol = when {
                            info.hasAvTransport -> "DLNA"
                            response.contains("dial", ignoreCase = true) -> "DIAL/TV"
                            else -> "UPnP"
                        }

                        val candidate = CastDevice(
                            name = friendlyName,
                            locationUrl = location,
                            hostIp = hostIp,
                            protocol = protocol
                        )

                        val existing = foundByIp[hostIp]
                        if (existing == null || (existing.protocol != "DLNA" && candidate.protocol == "DLNA")) {
                            foundByIp[hostIp] = candidate
                        }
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

        foundByIp.values.toList()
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
            ?.substringAfter(":")
            ?.trim()
    }

    private fun extractLocationHeader(response: String): String? {
        return response.lineSequence()
            .firstOrNull { it.lowercase(Locale.US).startsWith("location:") }
            ?.substringAfter(":", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private data class DeviceXmlInfo(
        val friendlyName: String?,
        val modelName: String?,
        val hasAvTransport: Boolean
    )

    private fun fetchDeviceInfo(locationUrl: String): DeviceXmlInfo {
        return try {
            val conn = (URL(locationUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2500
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
