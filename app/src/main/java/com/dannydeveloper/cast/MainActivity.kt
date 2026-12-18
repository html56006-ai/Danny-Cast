package com.dannydeveloper.cast

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteSelector
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private var pendingAction: (() -> Unit)? = null

    private lateinit var ivMonitorPreview: ImageView
    private lateinit var tvMonitorTitle: TextView
    private lateinit var tvMonitorStatus: TextView
    private lateinit var btnPauseResume: Button
    private lateinit var btnSkipNext: Button

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it }
        if (allGranted) {
            pendingAction?.invoke()
        } else {
            showToast("Media permission is required")
        }
        pendingAction = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        CastSessionManager.ensureServerStarted(this, lifecycleScope)

        ivMonitorPreview = findViewById(R.id.ivMonitorPreview)
        tvMonitorTitle = findViewById(R.id.tvMonitorTitle)
        tvMonitorStatus = findViewById(R.id.tvMonitorStatus)
        btnPauseResume = findViewById(R.id.btnPauseResume)
        btnSkipNext = findViewById(R.id.btnSkipNext)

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

        btnPauseResume.setOnClickListener {
            lifecycleScope.launch {
                val res = CastSessionManager.togglePauseResume()
                res.onSuccess { paused ->
                    btnPauseResume.text = if (paused) getString(R.string.btn_resume) else getString(R.string.btn_pause)
                    refreshMonitorUi()
                }.onFailure { err ->
                    showToast(err.message ?: "Unable to toggle playback")
                }
            }
        }

        btnSkipNext.setOnClickListener {
            lifecycleScope.launch {
                val res = CastSessionManager.skipNext(this@MainActivity, lifecycleScope)
                res.onSuccess { msg ->
                    showToast(msg)
                    refreshMonitorUi()
                }.onFailure { err ->
                    showToast(err.message ?: "Unable to skip")
                }
            }
        }

        refreshMonitorUi()
    }

    override fun onResume() {
        super.onResume()
        refreshMonitorUi()
    }

    private fun refreshMonitorUi() {
        val current = CastSessionManager.currentItem
        val device = CastSessionManager.selectedDevice
        val tvLabel = if (device != null) "${device.name} [${device.protocol.label}]" else "No TV selected"

        if (current == null) {
            tvMonitorTitle.text = getString(R.string.monitor_idle)
            tvMonitorStatus.text = tvLabel
            ivMonitorPreview.setImageResource(R.drawable.ic_launcher_tv)
            btnPauseResume.text = getString(R.string.btn_pause)
            return
        }

        tvMonitorTitle.text = current.title
        val stateLabel = if (CastSessionManager.isPaused) "Paused" else "Casting signal active"
        tvMonitorStatus.text = "$stateLabel • $tvLabel"
        btnPauseResume.text = if (CastSessionManager.isPaused) getString(R.string.btn_resume) else getString(R.string.btn_pause)

        loadPreviewThumbnail(Uri.parse(current.uriString), current.mimeType)
    }

    private fun loadPreviewThumbnail(uri: Uri, mimeType: String) {
        try {
            if (mimeType.startsWith("image/")) {
                ivMonitorPreview.setImageURI(uri)
            } else if (mimeType.startsWith("video/") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val thumb = contentResolver.loadThumbnail(uri, Size(240, 180), null)
                ivMonitorPreview.setImageBitmap(thumb)
            } else {
                ivMonitorPreview.setImageResource(R.drawable.ic_launcher_tv)
            }
        } catch (_: Exception) {
            ivMonitorPreview.setImageResource(R.drawable.ic_launcher_tv)
        }
    }

    private fun openDevicePicker() {
        showToast("Scanning DLNA, Google Cast, DIAL & UPnP...")
        lifecycleScope.launch {
            val devices = CastSessionManager.discoverDevices(this@MainActivity)
            val labels = devices.map { "${it.name} • ${it.protocol.label} (${it.hostIp})" }.toMutableList()
            labels.add("System Cast / MediaRouter Chooser")

            AlertDialog.Builder(this@MainActivity)
                .setTitle("Select Smart TV")
                .setItems(labels.toTypedArray()) { _, which ->
                    if (which == devices.size) {
                        openMediaRouterChooser()
                    } else {
                        val chosen = devices[which]
                        CastSessionManager.selectDevice(chosen)
                        showToast("Selected: ${chosen.name} (${chosen.protocol.label})")
                        refreshMonitorUi()
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun openMediaRouterChooser() {
        try {
            val selector = MediaRouteSelector.Builder()
                .addControlCategory(MediaControlIntent.CATEGORY_REMOTE_PLAYBACK)
                .addControlCategory(MediaControlIntent.CATEGORY_LIVE_VIDEO)
                .build()
            val dialog = MediaRouteChooserDialog(this)
            dialog.routeSelector = selector
            dialog.show()
        } catch (_: Exception) {
            showToast("System Cast dialog unavailable on this device")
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
