package dev.emili.landrop

import android.content.Context
import co.touchlab.kermit.Logger
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Wake ping through FCM. The desktop sends an empty message when something waits for this phone; it only
 * triggers a normal sync with the paired, pinned desktop. Nothing is registered with Google until a paired
 * desktop asks for a token (auto-init is off in the manifest).
 */
object Push {
    private val configured = BuildConfig.FCM_APP_ID.isNotEmpty() && BuildConfig.FCM_API_KEY.isNotEmpty()

    /** Must run in Application.onCreate: an incoming ping can start the process. */
    fun init(context: Context) {
        if (!configured) return
        FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder()
                .setApplicationId(BuildConfig.FCM_APP_ID)
                .setApiKey(BuildConfig.FCM_API_KEY)
                .setProjectId(BuildConfig.FCM_PROJECT_ID)
                .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                .build(),
        )
    }

    /** Null without Play services, offline, or in a build without the Firebase ids. */
    suspend fun token(): String? {
        if (!configured) return null
        return withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { c ->
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    if (!task.isSuccessful) Logger.w { "No push token: ${task.exception?.let { it::class.simpleName }}" }
                    c.resume(if (task.isSuccessful) task.result else null)
                }
            }
        }
    }

    /** After unpairing: the token stops working at Google too. */
    fun forget() {
        if (configured) FirebaseMessaging.getInstance().deleteToken()
    }
}

class PushService : FirebaseMessagingService() {
    /** The content is ignored on purpose. */
    override fun onMessageReceived(message: RemoteMessage) = Sync.now(this, woken = true)

    /** Registered with the desktop as part of the next sync. */
    override fun onNewToken(token: String) = Sync.now(this)
}
