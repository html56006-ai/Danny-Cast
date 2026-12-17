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
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val controlUrl = resolveAvTransportControlUrl(device.locationUrl)
                ?: return@withContext Result.failure(
                    IllegalStateException("AVTransport control URL not found")
                )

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

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun pausePlayback(device: CastDevice): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val controlUrl = resolveAvTransportControlUrl(device.locationUrl)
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
            val controlUrl = resolveAvTransportControlUrl(device.locationUrl)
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

    private fun resolveAvTransportControlUrl(locationUrl: String): String? {
        return try {
            val baseUrl = URL(locationUrl)
            val xml = baseUrl.openStream().bufferedReader().use { it.readText() }

            val serviceBlockRegex = Regex(
                "<service>.*?<serviceType>.*?AVTransport.*?</serviceType>.*?<controlURL>(.*?)</controlURL>.*?</service>",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
            )
            val rawControlUrl = serviceBlockRegex.find(xml)?.groupValues?.getOrNull(1)?.trim()
                ?: return null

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
