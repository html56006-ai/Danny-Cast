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
        val controlUrl = resolveAvTransportControlUrl(device)
        if (controlUrl != null) {
            return@withContext try {
                val escapedUrl = escapeXml(mediaUrl)
                val escapedTitle = escapeXml(title)
                val safeMime = escapeXml(mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4")

                val metadata = "&lt;DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
                    "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
                    "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"&gt;" +
                    "&lt;item id=\"0\" parentID=\"-1\" restricted=\"1\"&gt;" +
                    "&lt;dc:title&gt;$escapedTitle&lt;/dc:title&gt;" +
                    "&lt;res protocolInfo=\"http-get:*:$safeMime:*\"&gt;$escapedUrl&lt;/res&gt;" +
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

                Result.success("DLNA/AVTransport")
            } catch (e: Exception) {
                tryDialFallback(device) ?: Result.failure(e)
            }
        }

        // Fallback: اگر AVTransport نہ ہو تو DIAL wake/launch آزمائیں
        tryDialFallback(device) ?: Result.failure(
            IllegalStateException(
                "${device.name} (${device.protocol.label}) does not expose DLNA AVTransport. Use system Cast/Mirror or TV media app."
            )
        )
    }

    private fun tryDialFallback(device: CastDevice): Result<String>? {
        val dialBase = device.dialAppUrl?.trimEnd('/') ?: return null
        return try {
            val url = URL("$dialBase/YouTube")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2000
                readTimeout = 2000
                doOutput = true
            }
            val code = conn.responseCode
            conn.disconnect()
            if (code in 200..299 || code == 201) {
                Result.success("DIAL/TV")
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    suspend fun pausePlayback(device: CastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val controlUrl = resolveAvTransportControlUrl(device)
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
            val controlUrl = resolveAvTransportControlUrl(device)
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
                ?: Regex("<controlURL[^>]*>([^<]*AVTransport[^<]*)</controlURL>", RegexOption.IGNORE_CASE)
                    .find(xml)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.trim()

            if (rawControlUrl.isNullOrBlank()) {
                return null
            }

            if (rawControlUrl.lowercase(Locale.US).startsWith("http://") ||
                rawControlUrl.lowercase(Locale.US).startsWith("https://")
            ) {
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
            connectTimeout = 4500
            readTimeout = 4500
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
