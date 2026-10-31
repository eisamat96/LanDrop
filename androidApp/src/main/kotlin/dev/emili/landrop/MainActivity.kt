package dev.emili.landrop

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.emili.landrop.core.PingResponse
import dev.emili.landrop.core.Protocol
import dev.emili.landrop.core.net.pinnedHttpClient
import dev.emili.landrop.ui.LanDropTheme
import dev.emili.landrop.ui.StatusScreen
import io.ktor.client.call.body
import io.ktor.client.request.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Phase 1 spike: ping the desktop over pinned TLS. Replaced by pairing + History in phase 4. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LanDropTheme {
                var host by remember { mutableStateOf("10.0.2.2:${Protocol.DEFAULT_PORT}") }
                var pin by remember { mutableStateOf("") }
                var result by remember { mutableStateOf("") }
                val scope = rememberCoroutineScope()
                StatusScreen(listOf(result), Modifier.safeDrawingPadding()) {
                    OutlinedTextField(host, { host = it }, Modifier.fillMaxWidth(), label = { Text("host:port") })
                    OutlinedTextField(pin, { pin = it.trim() }, Modifier.fillMaxWidth(), label = { Text("SHA-256 fingerprint") })
                    Button(onClick = {
                        scope.launch {
                            result = try {
                                val ping = withContext(Dispatchers.IO) {
                                    pinnedHttpClient(pin).use { it.get("https://$host/ping").body<PingResponse>() }
                                }
                                "OK: ${ping.name} (protocol v${ping.version})"
                            } catch (e: Exception) {
                                "Failed: ${generateSequence<Throwable>(e) { it.cause }.last().message}"
                            }
                        }
                    }) { Text("Ping") }
                }
            }
        }
    }
}
