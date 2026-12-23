package looksee.angelll.com.models

import kotlinx.coroutines.withTimeoutOrNull

import android.content.Context
import android.util.Base64
import android.util.Log
import com.google.android.play.core.integrity.IntegrityManagerFactory
import com.google.android.play.core.integrity.IntegrityServiceException
import com.google.android.play.core.integrity.IntegrityTokenRequest
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest

object AppAttestService {
    private const val TAG = "LookSee_Security"
    private const val CLOUD_PROJECT_NUMBER = 1046817213498L
    private const val ANDROID_KEY_ID = "android-play-integrity"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var isBypassed = false

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun resetBypass() {
        isBypassed = false
    }

    suspend fun generateAssertionHeader(context: Context, payload: ByteArray): String? {
        appContext = context.applicationContext
        if (isBypassed) {
            Log.w(TAG, "Play Integrity is bypassed due to previous unrecoverable failure.")
            return null
        }

        return try {
            val hashBytes = sha256(payload)
            val nonce = Base64.encodeToString(
                hashBytes,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )

            val integrityManager = IntegrityManagerFactory.create(context.applicationContext)
            val tokenRequest = IntegrityTokenRequest.builder()
                .setCloudProjectNumber(CLOUD_PROJECT_NUMBER)
                .setNonce(nonce)
                .build()

            val response = withTimeoutOrNull(4_000L) {
                integrityManager.requestIntegrityToken(tokenRequest).await()
            }
            if (response == null) {
                Log.w(TAG, "Play Integrity token request timed out after 4s.")
            }
            response?.token()
        } catch (e: IntegrityServiceException) {
            Log.e(TAG, "Play Integrity API error (code=${e.errorCode}): ${e.message}", e)
            if (e.errorCode !in setOf(-3, -12, -17)) {
                isBypassed = true
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Play Integrity token generation failed: ${e.message}", e)
            null
        }
    }

    suspend fun buildSecurityHeaders(payload: ByteArray): Map<String, String> {
        val ctx = appContext ?: return mapOf("X-LookSee-Client-Platform" to "android")
        return buildSecurityHeaders(ctx, payload)
    }

    suspend fun buildSecurityHeaders(context: Context, payload: ByteArray): Map<String, String> {
        appContext = context.applicationContext
        val headers = mutableMapOf(
            "X-LookSee-Client-Platform" to "android"
        )

        val token = generateAssertionHeader(context, payload) ?: return headers
        val payloadHash = Base64.encodeToString(sha256(payload), Base64.NO_WRAP)

        headers["X-LookSee-App-Attest-KeyId"] = ANDROID_KEY_ID
        headers["X-LookSee-App-Attest"] = token
        headers["X-LookSee-App-Attest-Payload-Hash"] = payloadHash
        return headers
    }

    private fun sha256(data: ByteArray): ByteArray {
        return MessageDigest.getInstance("SHA-256").digest(data)
    }
}