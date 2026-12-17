package com.dannydeveloper.cast

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.util.Locale

data class CastDevice(
    val name: String,
    val locationUrl: String,
    val hostIp: String
)

class DlnaDiscovery(private val context: Context) {

    private companion object {
        const val SSDP_ADDRESS = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val SEARCH_TARGET = "urn:schemas-upnp-org:device:MediaRenderer:1"
    }

    suspend fun discoverDevices(timeoutMs: Int = 3000): List<CastDevice> = withContext(Dispatchers.IO) {
        val foundMap = linkedMapOf<String, CastDevice>()
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("DannyCastSsdpLock")?.apply {
            setReferenceCounted(true)
            acquire()
        }

        try {
            val message = buildMSearchMessage()
            val sendData = message.toByteArray(Charsets.UTF_8)
            val group = InetAddress.getByName(SSDP_ADDRESS)

            MulticastSocket().use { socket ->
                socket.soTimeout = 600
                val sendPacket = DatagramPacket(sendData, sendData.size, group, SSDP_PORT)
                socket.send(sendPacket)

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
                        val friendlyName = fetchFriendlyName(location) ?: extractHost(location)
                        val hostIp = receivePacket.address?.hostAddress ?: extractHost(location)

                        if (!foundMap.containsKey(location)) {
                            foundMap[location] = CastDevice(
                                name = friendlyName,
                                locationUrl = location,
                                hostIp = hostIp
                            )
                        }
                    } catch (_: SocketTimeoutException) {
                        // باقی وقت کے لیے لوپ جاری رکھیں
                    } catch (_: Exception) {
                        // کسی ایک ڈیوائس کا رسپانس خراب ہو تو باقی تلاش جاری رہے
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

        foundMap.values.toList()
    }

    private fun buildMSearchMessage(): String {
        return "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: $SEARCH_TARGET\r\n\r\n"
    }

    private fun extractLocationHeader(response: String): String? {
        return response.lineSequence()
            .firstOrNull { it.lowercase(Locale.US).startsWith("location:") }
            ?.substringAfter(":")
            ?.trim()
    }

    private fun fetchFriendlyName(locationUrl: String): String? {
        return try {
            val xml = URL(locationUrl).openStream().bufferedReader().use { it.readText() }
            val match = Regex("<friendlyName>(.*?)</friendlyName>", RegexOption.DOT_MATCHES_ALL)
                .find(xml)
            match?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractHost(urlString: String): String {
        return try {
            URL(urlString).host ?: urlString
        } catch (_: Exception) {
            urlString
        }
    }
}
