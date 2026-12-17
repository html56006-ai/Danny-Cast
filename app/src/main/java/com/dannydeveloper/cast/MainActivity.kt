package com.dannydeveloper.cast

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var mediaScanner: MediaScanner
    private var pendingAction: (() -> Unit)? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it }
        if (allGranted) {
            pendingAction?.invoke()
        } else {
            showToast("میڈیا تک رسائی کے لیے پرمیشن درکار ہے")
        }
        pendingAction = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        mediaScanner = MediaScanner(this)

        findViewById<ImageButton>(R.id.btnCastTop).setOnClickListener {
            showToast("ٹی وی ڈیوائسز تلاش کی جا رہی ہیں...")
        }

        findViewById<LinearLayout>(R.id.cardVideos).setOnClickListener {
            runWithMediaPermission {
                lifecycleScope.launch {
                    val videos = mediaScanner.getAllVideos()
                    showToast("کل ویڈیوز: ${videos.size}")
                }
            }
        }

        findViewById<LinearLayout>(R.id.cardPhotos).setOnClickListener {
            runWithMediaPermission {
                lifecycleScope.launch {
                    val photos = mediaScanner.getAllPhotos()
                    showToast("کل فوٹوز (تمام فولڈرز): ${photos.size}")
                }
            }
        }

        findViewById<LinearLayout>(R.id.cardAudio).setOnClickListener {
            runWithMediaPermission {
                lifecycleScope.launch {
                    val audios = mediaScanner.getAllAudio()
                    showToast("کل آڈیو فائلیں: ${audios.size}")
                }
            }
        }

        findViewById<LinearLayout>(R.id.cardGallery).setOnClickListener {
            runWithMediaPermission {
                lifecycleScope.launch {
                    val folders = mediaScanner.getGalleryFolders()
                    showToast("گیلری فولڈرز: ${folders.size}")
                }
            }
        }
    }

    private fun runWithMediaPermission(action: () -> Unit) {
        val requiredPermissions = getRequiredMediaPermissions()
        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            action()
        } else {
            pendingAction = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun getRequiredMediaPermissions(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
