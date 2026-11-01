package dev.emili.landrop

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** Share target: copies what was shared into the outbox, kicks a sync and closes. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = landrop
        lifecycleScope.launch {
            val desktop = app.engine.desktop()
            if (desktop == null) {
                Toast.makeText(this@ShareActivity, "Pair LanDrop with your desktop first", Toast.LENGTH_LONG).show()
                startActivity(Intent(this@ShareActivity, MainActivity::class.java))
                return@launch finish()
            }
            val uris = streams(intent)
            val queued = if (uris.isNotEmpty()) {
                Outgoing.uris(app, uris)
            } else {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                if (text.isNullOrBlank()) 0 else { Outgoing.text(app, text); 1 }
            }
            if (queued > 0) {
                ShareShortcut.used(app)
                Sync.now(app, manual = true)
                Toast.makeText(app, "Sending to ${desktop.name}…", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(app, "Nothing to send", Toast.LENGTH_SHORT).show()
            }
            finish()
        }
    }

    @Suppress("DEPRECATION")
    private fun streams(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }
}
