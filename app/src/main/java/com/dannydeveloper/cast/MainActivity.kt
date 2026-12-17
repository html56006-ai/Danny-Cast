package com.dannydeveloper.cast

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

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

        CastSessionManager.ensureServerStarted(this, lifecycleScope)

        findViewById<ImageButton>(R.id.btnCastTop).setOnClickListener {
            openDevicePicker()
        }

        findViewById<LinearLayout>(R.id.cardVideos).setOnClickListener {
            runWithMediaPermission { openCategory(MediaListActivity.CATEGORY_VIDEOS) }
        }

        findViewById<LinearLayout>(R.id.cardPhotos).setOnClickListener {
            runWithMediaPermission { openCategory(MediaListActivity.CATEGORY_PHOTOS) }
        }

        findViewById<LinearLayout>(R.id.cardAudio).setOnClickListener {
            runWithMediaPermission { openCategory(MediaListActivity.CATEGORY_AUDIO) }
        }

        findViewById<LinearLayout>(R.id.cardGallery).setOnClickListener {
            runWithMediaPermission { openCategory(MediaListActivity.CATEGORY_GALLERY) }
        }
    }

    private fun openDevicePicker() {
        showToast("اسمارٹ ٹی ویز تلاش کیے جا رہے ہیں...")
        lifecycleScope.launch {
            val devices = CastSessionManager.discoverDevices(this@MainActivity)
            if (devices.isEmpty()) {
                showToast("وائی فائی پر کوئی اسمارٹ ٹی وی نہیں ملا")
                return@launch
            }

            val labels = devices.map { "${it.name} (${it.hostIp})" }.toTypedArray()
            AlertDialog.Builder(this@MainActivity)
                .setTitle("اسمارٹ ٹی وی منتخب کریں")
                .setItems(labels) { _, which ->
                    val chosen = devices[which]
                    CastSessionManager.selectDevice(chosen)
                    showToast("منتخب شدہ: ${chosen.name}")
                }
                .setNegativeButton("بند کریں", null)
                .show()
        }
    }

    private fun openCategory(category: String) {
        val intent = Intent(this, MediaListActivity::class.java).apply {
            putExtra(MediaListActivity.EXTRA_CATEGORY, category)
        }
        startActivity(intent)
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
