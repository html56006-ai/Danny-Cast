package com.dannydeveloper.cast

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class DlnaCastController {

    suspend fun castMedia(
        device: CastDevice,
        mediaUrl: String,
        title: String,
        mimeType: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        val controlUrl = device.avTransportUrl ?: resolveAvTransportControlUrl(device)
        if (controlUrl != null) {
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

        Result.failure(
            IllegalStateException(
                "${device.name} (${device.protocol.label}) does not expose DLNA AVTransport. Select a [TV] DLNA device or use System Cast."
            )
        )
    }

    suspend fun pausePlayback(device: CastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val controlUrl = device.avTransportUrl ?: resolveAvTransportControlUrl(device)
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
            val controlUrl = device.avTransportUrl ?: resolveAvTransportControlUrl(device)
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

    private fun resolveAvTransportControlUrl(device: CastDevice): String? {
        return try {
            val baseUrl = URL(device.locationUrl)
            val conn = (baseUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2500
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
                        .find(block)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.trim()
                }

            if (rawControlUrl.isNullOrBlank()) return null

            if (rawControlUrl.startsWith("http://", true) || rawControlUrl.startsWith("https://", true)) {
                rawControlUrl
            } else {
                URL(baseUrl, rawControlUrl).toString()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sendSoapAction(controlUrl: String, soapAction: String, xmlBody: String) {
        val url = URL(controlUrl)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 5000
            readTimeout = 5000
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
