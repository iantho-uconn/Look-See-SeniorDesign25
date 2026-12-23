package looksee.angelll.com.services

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import looksee.angelll.com.MainActivity
import looksee.angelll.com.R
import looksee.angelll.com.models.AppAttestService
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

class LookSeeFirebaseMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.i(TAG, "📱 New FCM Device Token received")
        cacheToken(applicationContext, token)
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val notificationType = remoteMessage.data[EXTRA_NOTIFICATION_TYPE]
        val landmarkId = remoteMessage.data[EXTRA_LANDMARK_ID]

        if (notificationType in MODERATION_AND_DUPLICATE_TYPES) {
            val broadcast = Intent(ACTION_MODERATION_PUSH_RECEIVED).apply {
                setPackage(packageName)
                putExtra(EXTRA_NOTIFICATION_TYPE, notificationType)
                if (!landmarkId.isNullOrBlank()) {
                    putExtra(EXTRA_LANDMARK_ID, landmarkId)
                }
            }
            sendBroadcast(broadcast)
        }

        val title = remoteMessage.notification?.title
            ?: remoteMessage.data["title"]
            ?: "LookSee"
        val body = remoteMessage.notification?.body
            ?: remoteMessage.data["body"]
            ?: return

        showNotification(title, body, notificationType, landmarkId)
    }

    private fun showNotification(
        title: String,
        body: String,
        notificationType: String? = null,
        landmarkId: String? = null,
    ) {
        ensureNotificationChannel(applicationContext)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "POST_NOTIFICATIONS permission not granted; skipping foreground notification.")
            return
        }

        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (!notificationType.isNullOrBlank()) putExtra(EXTRA_NOTIFICATION_TYPE, notificationType)
            if (!landmarkId.isNullOrBlank()) putExtra(EXTRA_LANDMARK_ID, landmarkId)
        }
        val requestCode = (System.currentTimeMillis() and 0xFFFFFF).toInt()
        val pendingIntent = PendingIntent.getActivity(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(this).notify(System.currentTimeMillis().toInt(), notification)
    }

    companion object {
        private const val TAG = "LookSee_FCM"
        private const val PREFS_NAME = "LookSeePushPrefs"
        private const val KEY_CACHED_TOKEN = "LookSee_CachedFCMDeviceToken"
        const val CHANNEL_ID = "looksee_push_notifications"
        private const val PUSH_TOKEN_URL = "https://d11vl3v9w133rh.cloudfront.net/users/push-token"
        const val ACTION_MODERATION_PUSH_RECEIVED = "looksee.action.MODERATION_PUSH_RECEIVED"
        const val ACTION_MODERATION_PUSH_TAPPED = "looksee.action.MODERATION_PUSH_TAPPED"
        const val ACTION_DUPLICATE_WARNING_PUSH_TAPPED = "looksee.action.DUPLICATE_WARNING_PUSH_TAPPED"
        const val EXTRA_NOTIFICATION_TYPE = "notificationType"
        const val EXTRA_LANDMARK_ID = "landmarkId"

        private val MODERATION_TYPES = setOf("LANDMARK_REJECTED", "APPEAL_APPROVED", "APPEAL_DENIED")
        private val MODERATION_AND_DUPLICATE_TYPES = MODERATION_TYPES + "DUPLICATE_WARNING"

        @Volatile
        var pendingDuplicateWarningLandmarkId: String? = null

        @Volatile
        var pendingModerationNavigation: Boolean = false

        @Volatile
        var isBusinessLandmarksVisible: Boolean = false

        fun handleNotificationIntent(context: Context, intent: Intent?) {
            val type = intent?.getStringExtra(EXTRA_NOTIFICATION_TYPE) ?: return
            val landmarkId = intent.getStringExtra(EXTRA_LANDMARK_ID)
            if (type == "DUPLICATE_WARNING") {
                pendingDuplicateWarningLandmarkId = landmarkId
                val tapIntent = Intent(ACTION_DUPLICATE_WARNING_PUSH_TAPPED).apply {
                    setPackage(context.packageName)
                    if (!landmarkId.isNullOrBlank()) putExtra(EXTRA_LANDMARK_ID, landmarkId)
                }
                context.sendBroadcast(tapIntent)
            } else if (type in MODERATION_TYPES) {
                pendingModerationNavigation = true
                val tapIntent = Intent(ACTION_MODERATION_PUSH_TAPPED).apply {
                    setPackage(context.packageName)
                    if (!landmarkId.isNullOrBlank()) putExtra(EXTRA_LANDMARK_ID, landmarkId)
                }
                context.sendBroadcast(tapIntent)
            }
        }

        fun ensureNotificationChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "LookSee Notifications",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Alerts and updates from LookSee"
                }
                manager.createNotificationChannel(channel)
            }
        }

        fun cacheToken(context: Context, token: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CACHED_TOKEN, token)
                .apply()
        }

        fun getCachedToken(context: Context): String? {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_CACHED_TOKEN, null)
        }

        /**
         * Fetches the current FCM token (or uses cached) and syncs it to AWS for the signed-in user.
         */
        suspend fun syncTokenToBackend(context: Context, idToken: String) = withContext(Dispatchers.IO) {
            if (idToken.isBlank()) return@withContext

            val fcmToken = try {
                val fresh = FirebaseMessaging.getInstance().token.await()
                if (!fresh.isNullOrBlank()) {
                    cacheToken(context, fresh)
                    fresh
                } else {
                    getCachedToken(context)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to fetch live FCM token, falling back to cache: ${e.message}")
                getCachedToken(context)
            }

            if (fcmToken.isNullOrBlank()) {
                Log.w(TAG, "No FCM token available yet; skipping push token sync.")
                return@withContext
            }

            val cleanToken = idToken.removePrefix("Bearer ").trim()
            val payloadJson = JSONObject().apply {
                put("deviceToken", fcmToken)
                put("platform", "android")
                put("nonce", UUID.randomUUID().toString())
            }.toString()
            val payloadBytes = payloadJson.toByteArray(Charsets.UTF_8)

            val securityHeaders = AppAttestService.buildSecurityHeaders(context, payloadBytes)

            var connection: HttpURLConnection? = null
            try {
                connection = (URL(PUSH_TOKEN_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 15_000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $cleanToken")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    securityHeaders.forEach { (key, value) ->
                        setRequestProperty(key, value)
                    }
                }

                connection.outputStream.use { it.write(payloadBytes) }

                val code = connection.responseCode
                if (code in 200..299) {
                    Log.i(TAG, "✅ Successfully synced Android FCM push token to AWS backend.")
                } else {
                    val err = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    Log.e(TAG, "❌ Failed to sync push token (HTTP $code): $err")
                }
            } catch (e: Exception) {
                Log.e(TAG, "❌ Network error syncing push token: ${e.message}", e)
            } finally {
                connection?.disconnect()
            }
        }
    }
}