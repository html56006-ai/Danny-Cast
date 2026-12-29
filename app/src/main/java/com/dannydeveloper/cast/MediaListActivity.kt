package com.dannydeveloper.cast

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.lifecycle.lifecycleScope
import androidx.mediarouter.app.MediaRouteChooserDialog
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteSelector
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MediaListActivity : AppCompatActivity() {

    private lateinit var mediaScanner: MediaScanner
    private lateinit var tvTitle: TextView
    private lateinit var recyclerView: RecyclerView

    private var galleryFolders: List<GalleryFolder> = emptyList()
    private var isInsideGalleryFolder: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_media_list)

        CastSessionManager.ensureServerStarted(this, lifecycleScope)
        mediaScanner = MediaScanner(this)
        tvTitle = findViewById(R.id.tvMediaTitle)
        recyclerView = findViewById(R.id.rvMediaList)
        recyclerView.layoutManager = LinearLayoutManager(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isInsideGalleryFolder) {
                    showGalleryFolders()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        val category = intent.getStringExtra(EXTRA_CATEGORY) ?: CATEGORY_PHOTOS
        loadCategory(category)
    }

    private fun loadCategory(category: String) {
        isInsideGalleryFolder = false
        lifecycleScope.launch {
            when (category) {
                CATEGORY_VIDEOS -> {
                    tvTitle.text = getString(R.string.btn_videos)
                    val items = mediaScanner.getAllVideos().map {
                        RowData(it.title, it.folderName, it.uri.toString(), it.mimeType ?: "video/mp4")
                    }
                    bindMediaRows(items)
                }
                CATEGORY_PHOTOS -> {
                    tvTitle.text = getString(R.string.btn_photos)
                    val items = mediaScanner.getAllPhotos().map {
                        RowData(it.title, it.folderName, it.uri.toString(), it.mimeType ?: "image/jpeg")
                    }
                    bindMediaRows(items)
                }
                CATEGORY_AUDIO -> {
                    tvTitle.text = getString(R.string.btn_audio)
                    val items = mediaScanner.getAllAudio().map {
                        RowData(it.title, it.folderName, it.uri.toString(), it.mimeType ?: "audio/mpeg")
                    }
                    bindMediaRows(items)
                }
                CATEGORY_GALLERY -> {
                    galleryFolders = mediaScanner.getGalleryFolders()
                    showGalleryFolders()
                }
            }
        }
    }

    private fun showGalleryFolders() {
        isInsideGalleryFolder = false
        tvTitle.text = getString(R.string.btn_gallery)
        val folderRows = galleryFolders.mapIndexed { index, folder ->
            RowData(
                title = folder.name,
                subtitle = "${folder.count} items",
                uriString = folder.coverUri?.toString() ?: "",
                mimeType = "folder",
                folderIndex = index
            )
        }
        recyclerView.adapter = MediaRowAdapter(folderRows, lifecycleScope) { row ->
            val folder = galleryFolders.getOrNull(row.folderIndex) ?: return@MediaRowAdapter
            openGalleryFolder(folder)
        }
    }

    private fun openGalleryFolder(folder: GalleryFolder) {
        isInsideGalleryFolder = true
        tvTitle.text = folder.name
        val items = folder.items.map {
            RowData(it.title, it.folderName, it.uri.toString(), it.mimeType ?: "image/jpeg")
        }
        bindMediaRows(items)
    }

    private fun bindMediaRows(rows: List<RowData>) {
        val queueItems = rows.filter { it.uriString.isNotBlank() }.map {
            CastQueueItem(it.title, it.uriString, it.mimeType)
        }
        recyclerView.adapter = MediaRowAdapter(rows, lifecycleScope) { row ->
            if (row.uriString.isBlank()) {
                Toast.makeText(this, "No media in folder", Toast.LENGTH_SHORT).show()
                return@MediaRowAdapter
            }
            val clickedIndex = queueItems.indexOfFirst { it.uriString == row.uriString }.coerceAtLeast(0)
            CastSessionManager.setQueue(queueItems, clickedIndex)
            lifecycleScope.launch {
                val result = CastSessionManager.castItem(
                    context = this@MediaListActivity,
                    scope = lifecycleScope,
                    title = row.title,
                    uriString = row.uriString,
                    mimeType = row.mimeType
                )
                result.onSuccess { msg ->
                    Toast.makeText(this@MediaListActivity, msg, Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    if (CastSessionManager.shouldShowErrorToast()) {
                        promptSystemCastFallback(
                            reason = err.message ?: "Cast failed",
                            mediaUriString = row.uriString,
                            mimeType = row.mimeType
                        )
                    }
                }
            }
        }
    }

    private fun promptSystemCastFallback(reason: String, mediaUriString: String, mimeType: String) {
        val streamInfo = CastSessionManager.lastStreamUrl?.let { "\nStream URL: $it" } ?: ""
        AlertDialog.Builder(this)
            .setTitle("DLNA Unavailable")
            .setMessage("$reason$streamInfo")
            .setPositiveButton("System Cast") { _, _ ->
                try {
                    val selector = MediaRouteSelector.Builder()
                        .addControlCategory(MediaControlIntent.CATEGORY_REMOTE_PLAYBACK)
                        .addControlCategory(MediaControlIntent.CATEGORY_LIVE_VIDEO)
                        .build()
                    val dialog = MediaRouteChooserDialog(this)
                    dialog.routeSelector = selector
                    dialog.show()
                } catch (_: Exception) {
                    Toast.makeText(this, "System Cast unavailable", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("Share Media") { _, _ ->
                try {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = if (mimeType == "folder") "*/*" else mimeType
                        putExtra(Intent.EXTRA_STREAM, Uri.parse(mediaUriString))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(shareIntent, "Send to TV / App"))
                } catch (_: Exception) {
                    Toast.makeText(this, "Unable to share file", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private data class RowData(
        val title: String,
        val subtitle: String,
        val uriString: String,
        val mimeType: String,
        val folderIndex: Int = -1
    )

    private class MediaRowAdapter(
        private val items: List<RowData>,
        private val scope: LifecycleCoroutineScope,
        private val onClick: (RowData) -> Unit
    ) : RecyclerView.Adapter<MediaRowAdapter.RowHolder>() {

        class RowHolder(view: View) : RecyclerView.ViewHolder(view) {
            val ivThumb: ImageView = view.findViewById(R.id.ivItemThumb)
            val tvTitle: TextView = view.findViewById(R.id.tvItemTitle)
            val tvSubtitle: TextView = view.findViewById(R.id.tvItemSubtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_media_row, parent, false)
            return RowHolder(view)
        }

        override fun onBindViewHolder(holder: RowHolder, position: Int) {
            val item = items[position]
            holder.tvTitle.text = item.title
            holder.tvSubtitle.text = item.subtitle
            holder.itemView.setOnClickListener { onClick(item) }

            holder.ivThumb.tag = item.uriString
            holder.ivThumb.setImageResource(R.drawable.ic_launcher_tv)

            if (item.uriString.isBlank()) return
            val context = holder.itemView.context.applicationContext
            val uri = Uri.parse(item.uriString)
            val mime = item.mimeType

            scope.launch {
                val bitmap = withContext(Dispatchers.IO) {
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            (mime.startsWith("image/") || mime.startsWith("video/") || mime == "folder")
                        ) {
                            context.contentResolver.loadThumbnail(uri, Size(160, 128), null)
                        } else {
                            null
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
                if (holder.ivThumb.tag == item.uriString && bitmap != null) {
                    holder.ivThumb.setImageBitmap(bitmap)
                }
            }
        }

        override fun getItemCount(): Int = items.size
    }

    companion object {
        const val EXTRA_CATEGORY = "extra_category"
        const val CATEGORY_VIDEOS = "videos"
        const val CATEGORY_PHOTOS = "photos"
        const val CATEGORY_AUDIO = "audio"
        const val CATEGORY_GALLERY = "gallery"
    }
}
