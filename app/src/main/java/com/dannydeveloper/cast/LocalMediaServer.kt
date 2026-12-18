package com.dannydeveloper.cast

import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale

class LocalMediaServer(
    private val context: Context,
    private val port: Int = 8585
) {
    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null

    @Volatile
    private var currentUri: Uri? = null

    @Volatile
    private var currentMimeType: String = "video/mp4"

    @Volatile
    private var currentFileSize: Long = -1L

    fun updateMedia(uri: Uri, mimeType: String?) {
        currentUri = uri
        currentMimeType = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        currentFileSize = queryFileSize(uri)
    }

    fun getStreamUrl(): String? {
        val ip = getLocalIpAddress() ?: return null
        return "http://$ip:$port/media"
    }

    fun start(scope: CoroutineScope) {
        if (serverJob?.isActive == true) return
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                serverSocket = ServerSocket(port).apply { reuseAddress = true }
                while (isActive) {
                    val client = serverSocket?.accept() ?: break
                    launch(Dispatchers.IO) { handleClient(client) }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        serverJob?.cancel()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val firstLine = reader.readLine() ?: return
            val isHead = firstLine.startsWith("HEAD")
            val isGet = firstLine.startsWith("GET")
            if (!isHead && !isGet) return

            var rangeStart = 0L
            var hasRange = false

            var line: String?
            while (!reader.readLine().also { line = it }.isNullOrEmpty()) {
                val h = line ?: continue
                if (h.lowercase(Locale.US).startsWith("range: bytes=")) {
                    val rangePart = h.substringAfter("bytes=").substringBefore("-").trim()
                    rangeStart = rangePart.toLongOrNull() ?: 0L
                    hasRange = true
                }
            }

            val uri = currentUri ?: run {
                sendNotFound(socket)
                return
            }

            val totalSize = if (currentFileSize > 0L) currentFileSize else queryFileSize(uri)
            val out = BufferedOutputStream(socket.getOutputStream())

            if (isHead) {
                val lenHeader = if (totalSize > 0L) "Content-Length: $totalSize\r\n" else ""
                val headers = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: $currentMimeType\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    "transferMode.DLNA.ORG: Streaming\r\n" +
                    lenHeader +
                    "Connection: close\r\n\r\n"
                out.write(headers.toByteArray(Charsets.UTF_8))
                out.flush()
                return
            }

            val inputStream = context.contentResolver.openInputStream(uri) ?: run {
                sendNotFound(socket)
                return
            }

            inputStream.use { input ->
                if (hasRange && rangeStart > 0L) {
                    input.skip(rangeStart)
                }

                val headers = if (hasRange && totalSize > 0L) {
                    val end = totalSize - 1
                    val contentLen = totalSize - rangeStart
                    "HTTP/1.1 206 Partial Content\r\n" +
                        "Content-Type: $currentMimeType\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "Content-Range: bytes $rangeStart-$end/$totalSize\r\n" +
                        "Content-Length: $contentLen\r\n" +
                        "transferMode.DLNA.ORG: Streaming\r\n" +
                        "Connection: close\r\n\r\n"
                } else {
                    val lenHeader = if (totalSize > 0L) "Content-Length: $totalSize\r\n" else ""
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: $currentMimeType\r\n" +
                        "Accept-Ranges: bytes\r\n" +
                        "transferMode.DLNA.ORG: Streaming\r\n" +
                        lenHeader +
                        "Connection: close\r\n\r\n"
                }

                out.write(headers.toByteArray(Charsets.UTF_8))

                val buffer = ByteArray(32 * 1024)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    out.write(buffer, 0, bytesRead)
                }
                out.flush()
            }
        }
    }

    private fun queryFileSize(uri: Uri): Long {
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private fun sendNotFound(socket: Socket) {
        val out = BufferedOutputStream(socket.getOutputStream())
        val response = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(response.toByteArray(Charsets.UTF_8))
        out.flush()
    }

    private fun getLocalIpAddress(): String? {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ipInt = wifiManager?.connectionInfo?.ipAddress ?: 0
        if (ipInt == 0) return null
        return String.format(
            Locale.US,
            "%d.%d.%d.%d",
            ipInt and 0xff,
            ipInt shr 8 and 0xff,
            ipInt shr 16 and 0xff,
            ipInt shr 24 and 0xff
        )
    }
}
