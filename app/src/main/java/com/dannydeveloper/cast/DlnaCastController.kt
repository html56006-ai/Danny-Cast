package com.dannydeveloper.cast

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Locale

class DlnaCastController {

    private companion object {
        val PROBE_PATHS = listOf(
            "/dmr/control/AVTransport",
            "/upnp/control/AVTransport1",
            "/AVTransport/ctrl",
            "/control/AVTransport",
            "/MediaRenderer/AVTransport/Control",
            "/dms/control/AVTransport",
            "/upnp/control/AVTransport"
        )
        val PROBE_PORTS = listOf(9197, 7676, 52235, 55000, 2869, 49152, 49153, 9080, 8001, 8002, 1400)
    }

    suspend fun castMedia(
        device: CastDevice,
        mediaUrl: String,
        title: String,
        mimeType: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        val controlUrl = resolveOrProbeControlUrl(device)
            ?: return@withContext Result.failure(
                IllegalStateException(
                    "${device.name} (${device.hostIp}) does not expose DLNA AVTransport. Stream URL ready: $mediaUrl"
                )
            )

        return@withContext try {
            val escapedUrl = escapeXml(mediaUrl)
            val escapedTitle = escapeXml(title)
            val safeMime = (mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4").lowercase(Locale.US)
            val dlnaFlags = when {
                safeMime.startsWith("image/") -> "DLNA.ORG_PN=JPEG_LRG;DLNA.ORG_OP=01;DLNA.ORG_FLAGS=00900000000000000000000000000000"
                safeMime.startsWith("audio/") -> "DLNA.ORG_PN=MP3;DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
                else -> "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
            }
            val upnpClass = when {
                safeMime.startsWith("image/") -> "object.item.imageItem.photo"
                safeMime.startsWith("audio/") -> "object.item.audioItem.musicTrack"
                else -> "object.item.videoItem.movie"
            }

            val metadata = "&lt;DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
                "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
                "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"&gt;" +
                "&lt;item id=\"0\" parentID=\"-1\" restricted=\"1\"&gt;" +
                "&lt;dc:title&gt;$escapedTitle&lt;/dc:title&gt;" +
                "&lt;upnp:class&gt;$upnpClass&lt;/upnp:class&gt;" +
                "&lt;res protocolInfo=\"http-get:*:${escapeXml(safeMime)}:$dlnaFlags\"&gt;$escapedUrl&lt;/res&gt;" +
                "&lt;/item&gt;&lt;/DIDL-Lite&gt;"

            val setUriBody = """
                <?xml version="1.0" encoding="utf-8"?>
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                    <s:Body>
                        <u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                            <InstanceID>0</InstanceID>
                            <CurrentURI>$escapedUrl</CurrentURI>
                            <CurrentURIMetaData>$metadata</CurrentURIMetaData>
                        </u:SetAVTransportURI>
                    </s:Body>
                </s:Envelope>
            """.trimIndent()

            sendSoapAction(
                controlUrl = controlUrl,
                soapAction = "\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"",
                xmlBody = setUriBody
            )

            val playBody = """
                <?xml version="1.0" encoding="utf-8"?>
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                    <s:Body>
                        <u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                            <InstanceID>0</InstanceID>
                            <Speed>1</Speed>
                        </u:Play>
                    </s:Body>
                </s:Envelope>
            """.trimIndent()

            sendSoapAction(
                controlUrl = controlUrl,
                soapAction = "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"",
                xmlBody = playBody
            )

            Result.success("DLNA")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun pausePlayback(device: CastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val controlUrl = resolveOrProbeControlUrl(device)
                ?: return@withContext Result.failure(IllegalStateException("AVTransport control URL not found"))
            val body = """
                <?xml version="1.0" encoding="utf-8"?>
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                    <s:Body>
                        <u:Pause xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                            <InstanceID>0</InstanceID>
                        </u:Pause>
                    </s:Body>
                </s:Envelope>
            """.trimIndent()
            sendSoapAction(controlUrl, "\"urn:schemas-upnp-org:service:AVTransport:1#Pause\"", body)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun resumePlayback(device: CastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val controlUrl = resolveOrProbeControlUrl(device)
                ?: return@withContext Result.failure(IllegalStateException("AVTransport control URL not found"))
            val body = """
                <?xml version="1.0" encoding="utf-8"?>
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                    <s:Body>
                        <u:Play xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                            <InstanceID>0</InstanceID>
                            <Speed>1</Speed>
                        </u:Play>
                    </s:Body>
                </s:Envelope>
            """.trimIndent()
            sendSoapAction(controlUrl, "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"", body)
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun seekForwardSeconds(device: CastDevice, seconds: Int = 10): Result<String> = withContext(Dispatchers.IO) {
        try {
            val controlUrl = resolveOrProbeControlUrl(device)
                ?: return@withContext Result.failure(IllegalStateException("AVTransport control URL not found"))
            val currentPos = fetchPositionSeconds(controlUrl)
            val targetSeconds = currentPos + seconds
            val targetFormatted = formatHms(targetSeconds)

            val body = """
                <?xml version="1.0" encoding="utf-8"?>
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                    <s:Body>
                        <u:Seek xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                            <InstanceID>0</InstanceID>
                            <Unit>REL_TIME</Unit>
                            <Target>$targetFormatted</Target>
                        </u:Seek>
                    </s:Body>
                </s:Envelope>
            """.trimIndent()

            sendSoapAction(controlUrl, "\"urn:schemas-upnp-org:service:AVTransport:1#Seek\"", body)
            Result.success("Skipped +${seconds}s ($targetFormatted)")
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun fetchPositionSeconds(controlUrl: String): Int {
        return try {
            val body = """
                <?xml version="1.0" encoding="utf-8"?>
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                    <s:Body>
                        <u:GetPositionInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                            <InstanceID>0</InstanceID>
                        </u:GetPositionInfo>
                    </s:Body>
                </s:Envelope>
            """.trimIndent()
            val response = sendSoapAction(controlUrl, "\"urn:schemas-upnp-org:service:AVTransport:1#GetPositionInfo\"", body)
            val relTime = Regex("<RelTime>(.*?)</RelTime>", RegexOption.IGNORE_CASE)
                .find(response)?.groupValues?.getOrNull(1)?.trim() ?: return 0
            parseHmsToSeconds(relTime)
        } catch (_: Exception) {
            0
        }
    }

    private fun parseHmsToSeconds(hms: String): Int {
        val parts = hms.split(":")
        if (parts.size != 3) return 0
        val h = parts[0].toIntOrNull() ?: 0
        val m = parts[1].toIntOrNull() ?: 0
        val s = parts[2].substringBefore(".").toIntOrNull() ?: 0
        return h * 3600 + m * 60 + s
    }

    private fun formatHms(totalSeconds: Int): String {
        val safe = totalSeconds.coerceAtLeast(0)
        val h = safe / 3600
        val m = (safe % 3600) / 60
        val s = safe % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    private fun resolveOrProbeControlUrl(device: CastDevice): String? {
        device.avTransportUrl?.let { return it }

        val fromXml = resolveFromXml(device.locationUrl)
        if (fromXml != null) return fromXml

        val ip = device.hostIp
        for (port in PROBE_PORTS) {
            if (!isPortOpen(ip, port, 280)) continue
            for (path in PROBE_PATHS) {
                val candidate = "http://$ip:$port$path"
                if (testControlEndpoint(candidate)) return candidate
            }
        }
        return null
    }

    private fun resolveFromXml(locationUrl: String): String? {
        return try {
            val baseUrl = URL(locationUrl)
            val conn = (baseUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 2200
                instanceFollowRedirects = true
            }
            val xml = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val serviceBlocks = Regex(
                "<service\\b[^>]*>(.*?)</service>",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            ).findAll(xml)

            val rawControlUrl = serviceBlocks
                .map { it.groupValues[1] }
                .firstOrNull { it.contains("AVTransport", ignoreCase = true) }
                ?.let { block ->
                    Regex("<controlURL>(.*?)</controlURL>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                        .find(block)?.groupValues?.getOrNull(1)?.trim()
                } ?: return null

            if (rawControlUrl.startsWith("http://", true) || rawControlUrl.startsWith("https://", true)) {
                rawControlUrl
            } else {
                URL(baseUrl, rawControlUrl).toString()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isPortOpen(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun testControlEndpoint(urlStr: String): Boolean {
        return try {
            val probeBody = """
                <?xml version="1.0" encoding="utf-8"?>
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                    <s:Body>
                        <u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                            <InstanceID>0</InstanceID>
                        </u:GetTransportInfo>
                    </s:Body>
                </s:Envelope>
            """.trimIndent()
            sendSoapAction(urlStr, "\"urn:schemas-upnp-org:service:AVTransport:1#GetTransportInfo\"", probeBody)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun sendSoapAction(controlUrl: String, soapAction: String, xmlBody: String): String {
        val url = URL(controlUrl)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3500
            readTimeout = 3500
            setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
            setRequestProperty("SOAPACTION", soapAction)
        }

        try {
            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(xmlBody)
                writer.flush()
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                val errorText = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw IllegalStateException("HTTP $code: $errorText")
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun escapeXml(input: String): String {
        return input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }
}
