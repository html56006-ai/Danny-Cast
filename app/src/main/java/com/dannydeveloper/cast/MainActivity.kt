package com.dannydeveloper.cast

import android.os.Bundle
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        findViewById<ImageButton>(R.id.btnCastTop).setOnClickListener {
            showToast("ٹی وی ڈیوائسز تلاش کی جا رہی ہیں...")
        }

        findViewById<LinearLayout>(R.id.cardVideos).setOnClickListener {
            showToast("ویڈیوز لوڈ ہو رہی ہیں")
        }

        findViewById<LinearLayout>(R.id.cardPhotos).setOnClickListener {
            showToast("تمام فوٹوز لوڈ ہو رہی ہیں")
        }

        findViewById<LinearLayout>(R.id.cardAudio).setOnClickListener {
            showToast("آڈیو فائلیں لوڈ ہو رہی ہیں")
        }

        findViewById<LinearLayout>(R.id.cardGallery).setOnClickListener {
            showToast("گیلری فولڈرز کھل رہے ہیں")
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
