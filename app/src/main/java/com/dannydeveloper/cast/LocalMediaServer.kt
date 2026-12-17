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

    fun updateMedia(uri: Uri, mimeType: String?) {
        currentUri = uri
        currentMimeType = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
    }

    fun getStreamUrl(): String? {
        val ip = getLocalIpAddress() ?: return null
        return "http://$ip:$port/media"
    }

    fun start(scope: CoroutineScope) {
        if (serverJob?.isActive == true) return
        serverJob = scope.launch(Dispatchers.IO) {
            try {
                serverSocket = ServerSocket(port)
                while (isActive) {
                    val client = serverSocket?.accept() ?: break
                    launch(Dispatchers.IO) { handleClient(client) }
                }
            } catch (_: Exception) {
                // ساکٹ بند ہونے پر محفوظ خروج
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
            if (!firstLine.startsWith("GET")) return

            var line: String?
            while (!reader.readLine().also { line = it }.isNullOrEmpty()) {
                // ہیڈرز پڑھ کر مکمل کیے
            }

            val uri = currentUri ?: run {
                sendNotFound(socket)
                return
            }

            val inputStream = context.contentResolver.openInputStream(uri) ?: run {
                sendNotFound(socket)
                return
            }

            inputStream.use { input ->
                val out = BufferedOutputStream(socket.getOutputStream())
                val headers = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: $currentMimeType\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(headers.toByteArray(Charsets.UTF_8))

                val buffer = ByteArray(16 * 1024)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    out.write(buffer, 0, bytesRead)
                }
                out.flush()
            }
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
