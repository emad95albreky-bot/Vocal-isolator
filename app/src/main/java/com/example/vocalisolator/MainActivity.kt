package com.example.vocalisolator

import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar

    private val picker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> if (uri != null) process(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)
        findViewById<Button>(R.id.pick).setOnClickListener {
            picker.launch(arrayOf("audio/*", "video/*"))
        }
    }

    private fun process(uri: Uri) {
        lifecycleScope.launch {
            try {
                val isVideo = contentResolver.getType(uri)?.startsWith("video") == true
                val out = withContext(Dispatchers.Default) {
                    VocalPipeline(this@MainActivity).run(uri, isVideo) { p, msg ->
                        runOnUiThread { progress.progress = p; status.text = msg }
                    }
                }
                status.text = "Done: ${out.absolutePath}"
            } catch (e: Exception) {
                status.text = "Error: ${e.message}"
            }
        }
    }
}
