package com.dannydeveloper.cast

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope

data class CastQueueItem(
    val title: String,
    val uriString: String,
    val mimeType: String
)

object CastSessionManager {

    private var mediaServer: LocalMediaServer? = null
    private val castController = DlnaCastController()

    @Volatile
    var selectedDevice: CastDevice? = null
        private set

    @Volatile
    var discoveredDevices: List<CastDevice> = emptyList()
        private set

    @Volatile
    var currentItem: CastQueueItem? = null
        private set

    @Volatile
    var lastStreamUrl: String? = null
        private set

    @Volatile
    var isPaused: Boolean = false
        private set

    @Volatile
    private var lastErrorToastAt: Long = 0L

    private var queue: List<CastQueueItem> = emptyList()
    private var currentIndex: Int = -1

    fun shouldShowErrorToast(cooldownMs: Long = 4000L): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastErrorToastAt < cooldownMs) return false
        lastErrorToastAt = now
        return true
    }

    fun ensureServerStarted(context: Context, scope: CoroutineScope) {
        if (mediaServer == null) {
            mediaServer = LocalMediaServer(context.applicationContext)
        }
        mediaServer?.start(scope)
    }

    fun selectDevice(device: CastDevice) {
        selectedDevice = device
    }

    suspend fun discoverDevices(context: Context, timeoutMs: Int = 3500): List<CastDevice> {
        val list = DlnaDiscovery(context.applicationContext).discoverDevices(timeoutMs)
        discoveredDevices = list
        return list
    }

    fun setQueue(items: List<CastQueueItem>, startIndex: Int) {
        queue = items
        currentIndex = startIndex
    }

    suspend fun castItem(
        context: Context,
        scope: CoroutineScope,
        title: String,
        uriString: String,
        mimeType: String?
    ): Result<String> {
        val primary = selectedDevice
            ?: return Result.failure(IllegalStateException("Select a Smart TV from the top cast icon first"))

        ensureServerStarted(context, scope)
        val safeMime = mimeType?.takeIf { it.isNotBlank() } ?: "video/mp4"
        val parsedUri = Uri.parse(uriString)
        mediaServer?.updateMedia(parsedUri, safeMime)

        val streamUrl = mediaServer?.getStreamUrl()
            ?: return Result.failure(IllegalStateException("No local Wi-Fi IP found"))
        lastStreamUrl = streamUrl

        val candidates = buildList {
            add(primary)
            discoveredDevices
                .filter { it.hostIp == primary.hostIp && it != primary }
                .sortedByDescending { it.protocol.priority }
                .forEach { add(it) }
        }

        var lastError: Throwable? = null
        for (target in candidates) {
            val castResult = castController.castMedia(
                device = target,
                mediaUrl = streamUrl,
                title = title,
                mimeType = safeMime
            )
            if (castResult.isSuccess) {
                selectedDevice = target
                currentItem = CastQueueItem(title, uriString, safeMime)
                isPaused = false
                val route = castResult.getOrNull() ?: target.protocol.label
                return Result.success("Casting to ${target.name} ($route)")
            } else {
                lastError = castResult.exceptionOrNull()
            }
        }

        return Result.failure(lastError ?: IllegalStateException("Cast failed"))
    }

    suspend fun togglePauseResume(): Result<Boolean> {
        val device = selectedDevice
            ?: return Result.failure(IllegalStateException("No TV connected"))
        return if (!isPaused) {
            val res = castController.pausePlayback(device)
            if (res.isSuccess) {
                isPaused = true
                Result.success(true)
            } else {
                Result.failure(res.exceptionOrNull() ?: IllegalStateException("Pause failed"))
            }
        } else {
            val res = castController.resumePlayback(device)
            if (res.isSuccess) {
                isPaused = false
                Result.success(false)
            } else {
                Result.failure(res.exceptionOrNull() ?: IllegalStateException("Resume failed"))
            }
        }
    }

    suspend fun skipForward10Seconds(): Result<String> {
        val device = selectedDevice
            ?: return Result.failure(IllegalStateException("No TV connected"))
        val active = currentItem
            ?: return Result.failure(IllegalStateException("No video is casting"))
        if (!active.mimeType.startsWith("video/")) {
            return Result.failure(IllegalStateException("+10s skip works for videos only"))
        }
        return castController.seekForwardSeconds(device, 10)
    }
}
