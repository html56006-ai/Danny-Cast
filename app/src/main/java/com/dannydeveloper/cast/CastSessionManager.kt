package com.dannydeveloper.cast

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CoroutineScope

object CastSessionManager {

    private var mediaServer: LocalMediaServer? = null
    private val discovery = DlnaDiscoveryPlaceholderHolder
    private val castController = DlnaCastController()

    @Volatile
    var selectedDevice: CastDevice? = null
        private set

    fun ensureServerStarted(context: Context, scope: CoroutineScope) {
        if (mediaServer == null) {
            mediaServer = LocalMediaServer(context.applicationContext)
        }
        mediaServer?.start(scope)
    }

    fun selectDevice(device: CastDevice) {
        selectedDevice = device
    }

    suspend fun discoverDevices(context: Context, timeoutMs: Int = 3000): List<CastDevice> {
        return DlnaDiscovery(context.applicationContext).discoverDevices(timeoutMs)
    }

    suspend fun castItem(
        context: Context,
        scope: CoroutineScope,
        title: String,
        uriString: String,
        mimeType: String?
    ): Result<String> {
        val device = selectedDevice
            ?: return Result.failure(IllegalStateException("پہلے ٹاپ کاسٹ بٹن سے اسمارٹ ٹی وی منتخب کریں"))

        ensureServerStarted(context, scope)
        val parsedUri = Uri.parse(uriString)
        mediaServer?.updateMedia(parsedUri, mimeType)

        val streamUrl = mediaServer?.getStreamUrl()
            ?: return Result.failure(IllegalStateException("وائی فائی IP ایڈریس نہیں ملا، وائی فائی چیک کریں"))

        val castResult = castController.castMedia(
            device = device,
            mediaUrl = streamUrl,
            title = title,
            mimeType = mimeType
        )

        return if (castResult.isSuccess) {
            Result.success("${device.name} پر پلے ہو رہا ہے")
        } else {
            Result.failure(castResult.exceptionOrNull() ?: IllegalStateException("کاسٹنگ ناکام رہی"))
        }
    }

    private object DlnaDiscoveryPlaceholderHolder
}
