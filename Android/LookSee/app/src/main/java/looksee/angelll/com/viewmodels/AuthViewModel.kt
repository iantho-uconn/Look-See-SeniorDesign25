package looksee.angelll.com.viewmodels

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

import android.app.Application
import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.amplifyframework.auth.AuthException
import com.amplifyframework.auth.cognito.AWSCognitoAuthSession
import com.amplifyframework.auth.result.step.AuthSignInStep
import com.amplifyframework.kotlin.core.Amplify
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import looksee.angelll.com.models.AppAttestService
import looksee.angelll.com.models.UploadHelper
import looksee.angelll.com.models.normalizeLookSeeMediaUrl
import looksee.angelll.com.services.LookSeeFirebaseMessagingService
import org.json.JSONObject
import looksee.angelll.com.models.SharedPreferencesBusinessLandmarkCache

class AuthViewModel(application: Application) : AndroidViewModel(application) {

    // MARK: - State Properties
    var isSignedIn by mutableStateOf(false)
    var errorMessage by mutableStateOf("")
    var userEmail by mutableStateOf("")
    var userId by mutableStateOf("")

    var requiresNewPassword by mutableStateOf(false)

    // TOKEN / SUB / PROFILE TRACKERS
    var tokenBalance by mutableIntStateOf(0)
    var activeLandmarksCount by mutableIntStateOf(0)
    var hasActiveSubscription by mutableStateOf(false)
    var stripeSubscriptionId by mutableStateOf("")
    private var subscriptionStatusUserId by mutableStateOf<String?>(null)
    val hasVerifiedSubscriptionStatus: Boolean
        get() = isSignedIn && userId.isNotEmpty() && subscriptionStatusUserId == userId

    private var lastStatsFetchTime = 0L

    var activePlanCents by mutableIntStateOf(0)
    var activePlanYears by mutableIntStateOf(0)
    var subscriptionExpiresAt by mutableStateOf(0L)
    var renewalCancellationConfirmed by mutableStateOf(false)
    var isCancellingSubscription by mutableStateOf(false)
    var cancellationError by mutableStateOf("")
    var cancellationMessage by mutableStateOf("")

    // Personal User Identity
    var username by mutableStateOf("")
    var profileImageUrl by mutableStateOf("")

    // Memory variable to carry the username from Signup to Login
    var pendingUsernameToSave by mutableStateOf("")

    // Scan History
    var scanHistory by mutableStateOf<List<ScanHistoryItem>>(emptyList())

    // Website and Address properties
    var storeName by mutableStateOf("")
    var phoneNumber by mutableStateOf("")
    var storeWebsite by mutableStateOf("")
    var storeAddress by mutableStateOf("")
    var storeBio by mutableStateOf("")
    var storeLogoUrl by mutableStateOf("")

    private fun JSONObject.optCleanString(key: String): String {
        if (isNull(key)) return ""
        val value = optString(key, "").trim()
        return if (value.equals("null", ignoreCase = true)) "" else value
    }

    private fun String?.cleanCachedValue(): String {
        val value = this?.trim().orEmpty()
        return if (value.equals("null", ignoreCase = true)) "" else value
    }

    private val statsPrefs by lazy {
        getApplication<Application>().getSharedPreferences("LookSeeUserStatsCache", Context.MODE_PRIVATE)
    }

    // MARK: - Local Stats Cache (Prevents Cold-Start "Free Account" Regression)

    private fun hydrateCachedStats(targetUserId: String) {
        if (targetUserId.isBlank()) return
        val prefix = "user_${targetUserId}_"
        if (!statsPrefs.getBoolean("${prefix}hasCache", false)) return

        tokenBalance = statsPrefs.getInt("${prefix}tokenBalance", tokenBalance)
        activeLandmarksCount = statsPrefs.getInt("${prefix}activeLandmarksCount", activeLandmarksCount)
        hasActiveSubscription = statsPrefs.getBoolean("${prefix}hasActiveSubscription", hasActiveSubscription)
        stripeSubscriptionId = statsPrefs.getString("${prefix}stripeSubscriptionId", stripeSubscriptionId).orEmpty()
        activePlanCents = statsPrefs.getInt("${prefix}activePlanCents", activePlanCents)
        activePlanYears = statsPrefs.getInt("${prefix}activePlanYears", activePlanYears)
        subscriptionExpiresAt = statsPrefs.getLong("${prefix}subscriptionExpiresAt", subscriptionExpiresAt)
        renewalCancellationConfirmed = statsPrefs.getBoolean("${prefix}cancelAtPeriodEnd", renewalCancellationConfirmed)

        statsPrefs.getString("${prefix}username", null)?.takeIf { it.isNotEmpty() }?.let { username = it }
        profileImageUrl = statsPrefs.getString("${prefix}profileImageUrl", null).cleanCachedValue()
        statsPrefs.getString("${prefix}storeName", null)?.takeIf { it.isNotEmpty() }?.let { storeName = it }
        statsPrefs.getString("${prefix}phoneNumber", null)?.takeIf { it.isNotEmpty() }?.let { phoneNumber = it }
        statsPrefs.getString("${prefix}storeWebsite", null)?.takeIf { it.isNotEmpty() }?.let { storeWebsite = it }
        statsPrefs.getString("${prefix}storeAddress", null)?.takeIf { it.isNotEmpty() }?.let { storeAddress = it }
        statsPrefs.getString("${prefix}storeBio", null)?.takeIf { it.isNotEmpty() }?.let { storeBio = it }
        storeLogoUrl = statsPrefs.getString("${prefix}storeLogoUrl", null).cleanCachedValue()
        if (userEmail.isEmpty()) {
            statsPrefs.getString("${prefix}userEmail", null)?.takeIf { it.isNotEmpty() }?.let { userEmail = it }
        }
    }

    fun persistCurrentStatsCache() {
        val targetUserId = userId.trim()
        if (targetUserId.isEmpty()) return
        val prefix = "user_${targetUserId}_"
        statsPrefs.edit()
            .putString("lastSignedInUserId", targetUserId)
            .putBoolean("${prefix}hasCache", true)
            .putString("${prefix}userEmail", userEmail)
            .putInt("${prefix}tokenBalance", tokenBalance)
            .putInt("${prefix}activeLandmarksCount", activeLandmarksCount)
            .putBoolean("${prefix}hasActiveSubscription", hasActiveSubscription)
            .putString("${prefix}stripeSubscriptionId", stripeSubscriptionId)
            .putInt("${prefix}activePlanCents", activePlanCents)
            .putInt("${prefix}activePlanYears", activePlanYears)
            .putLong("${prefix}subscriptionExpiresAt", subscriptionExpiresAt)
            .putBoolean("${prefix}cancelAtPeriodEnd", renewalCancellationConfirmed)
            .putString("${prefix}username", username)
            .putString("${prefix}profileImageUrl", profileImageUrl)
            .putString("${prefix}storeName", storeName)
            .putString("${prefix}phoneNumber", phoneNumber)
            .putString("${prefix}storeWebsite", storeWebsite)
            .putString("${prefix}storeAddress", storeAddress)
            .putString("${prefix}storeBio", storeBio)
            .putString("${prefix}storeLogoUrl", storeLogoUrl)
            .apply()
    }

    private fun clearCachedStats(targetUserId: String) {
        val editor = statsPrefs.edit().remove("lastSignedInUserId")
        if (targetUserId.isNotBlank()) {
            val prefix = "user_${targetUserId}_"
            listOf(
                "hasCache", "userEmail", "tokenBalance", "activeLandmarksCount",
                "hasActiveSubscription", "stripeSubscriptionId", "activePlanCents",
                "activePlanYears", "subscriptionExpiresAt", "cancelAtPeriodEnd", "username", "profileImageUrl", "storeName",
                "phoneNumber", "storeWebsite", "storeAddress", "storeBio", "storeLogoUrl"
            ).forEach { editor.remove("$prefix$it") }
        }
        editor.apply()
    }

    private fun decodeJwtClaims(idToken: String): JSONObject? {
        return try {
            val parts = idToken.split(".")
            if (parts.size < 2) return null
            val decodedBytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            JSONObject(String(decodedBytes, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    // MARK: - Push Notification Token Sync

    fun syncPushToken() {
        viewModelScope.launch {
            if (!isSignedIn) return@launch
            val idToken = fetchIdToken()
            if (idToken.isNotBlank()) {
                LookSeeFirebaseMessagingService.syncTokenToBackend(getApplication(), idToken)
            }
        }
    }

    // MARK: - Core Methods

    fun checkSession() {
        viewModelScope.launch {
            checkSessionSync()
        }
    }

    suspend fun checkSessionSync(): Boolean {
        return try {
            val session = Amplify.Auth.fetchAuthSession()
            withContext(Dispatchers.Main) {
                isSignedIn = session.isSignedIn
            }

            if (session.isSignedIn) {
                fetchUserDetails()
                if (isSignedIn) {
                    fetchUserUsageStats(force = true)
                    syncPushToken()
                }
            }
            isSignedIn
        } catch (e: Exception) {
            Log.e("AuthViewModel", "❌ checkSessionSync failed: ${e.message}")
            withContext(Dispatchers.Main) {
                isSignedIn = false
            }
            false
        }
    }

    suspend fun signInSync(usernameInput: String, passwordInput: String): Boolean {
        val normalizedEmail = usernameInput.trim().lowercase()
        return try {
            val result = Amplify.Auth.signIn(normalizedEmail, passwordInput)
            if (result.isSignedIn) {
                withContext(Dispatchers.Main) {
                    isSignedIn = true
                    requiresNewPassword = false
                    errorMessage = ""
                    userEmail = normalizedEmail
                }

                try {
                    val user = Amplify.Auth.getCurrentUser()
                    withContext(Dispatchers.Main) {
                        userId = user.userId
                        hydrateCachedStats(user.userId)
                    }
                } catch (_: Exception) {
                    try {
                        val idToken = fetchIdToken()
                        val sub = decodeJwtClaims(idToken)?.optString("sub").orEmpty()
                        if (sub.isNotEmpty()) {
                            withContext(Dispatchers.Main) {
                                userId = sub
                                hydrateCachedStats(sub)
                            }
                        }
                    } catch (_: Exception) {}
                }

                coroutineScope {
                    val dbJob = async { initDatabaseRow(emailToSave = normalizedEmail) }
                    val detailsJob = async { fetchUserDetails() }
                    dbJob.await()
                    detailsJob.await()
                }

                if (pendingUsernameToSave.isNotEmpty()) {
                    val resultIdentity = updateUserIdentity(
                        newUsername = pendingUsernameToSave,
                        emailToSave = normalizedEmail
                    )
                    if (resultIdentity.first) {
                        withContext(Dispatchers.Main) { pendingUsernameToSave = "" }
                    }
                }

                fetchUserUsageStats(force = true)
                syncPushToken()
                true
            } else {
                withContext(Dispatchers.Main) {
                    when (result.nextStep.signInStep) {
                        AuthSignInStep.CONFIRM_SIGN_IN_WITH_NEW_PASSWORD -> {
                            requiresNewPassword = true
                            errorMessage = "Please enter a new permanent password."
                        }
                        AuthSignInStep.CONFIRM_SIGN_UP -> {
                            errorMessage = "Account not verified. Please check your email for a confirmation code."
                        }
                        AuthSignInStep.RESET_PASSWORD -> {
                            errorMessage = "Password reset required."
                        }
                        else -> {
                            errorMessage = "Additional verification required."
                        }
                    }
                    isSignedIn = false
                }
                false
            }
        } catch (error: AuthException) {
            withContext(Dispatchers.Main) {
                errorMessage = friendlyMessage(error)
                isSignedIn = false
            }
            false
        } catch (_: Exception) {
            withContext(Dispatchers.Main) {
                errorMessage = "Something went wrong. Please try again."
                isSignedIn = false
            }
            false
        }
    }

    fun signIn(usernameInput: String, passwordInput: String) {
        viewModelScope.launch {
            signInSync(usernameInput, passwordInput)
        }
    }

    fun confirmNewPassword(newPassword: String) {
        viewModelScope.launch {
            try {
                val result = Amplify.Auth.confirmSignIn(newPassword)
                if (result.isSignedIn) {
                    withContext(Dispatchers.Main) {
                        isSignedIn = true
                        requiresNewPassword = false
                        errorMessage = ""
                    }

                    try {
                        val user = Amplify.Auth.getCurrentUser()
                        withContext(Dispatchers.Main) {
                            userId = user.userId
                            hydrateCachedStats(user.userId)
                        }
                    } catch (_: Exception) {}

                    initDatabaseRow(emailToSave = userEmail)
                    fetchUserDetails()
                    fetchUserUsageStats(force = true)
                    syncPushToken()
                } else {
                    withContext(Dispatchers.Main) {
                        errorMessage = "Additional steps required to sign in."
                    }
                }
            } catch (error: AuthException) {
                withContext(Dispatchers.Main) {
                    errorMessage = friendlyMessage(error)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    errorMessage = "Failed to update password. Please try again."
                }
            }
        }
    }

    fun signOut() {
        val previousUserId = userId
        viewModelScope.launch {
            try {
                Amplify.Auth.signOut()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            clearCachedStats(previousUserId)
            runCatching { SharedPreferencesBusinessLandmarkCache(getApplication()).clear() }
            getApplication<Application>()
                .getSharedPreferences("LookSeePrefs", Context.MODE_PRIVATE)
                .edit()
                .remove("lastKnownEmail")
                .apply()

            withContext(Dispatchers.Main) {
                isSignedIn = false
                requiresNewPassword = false
                lastStatsFetchTime = 0L
                tokenBalance = 0
                activeLandmarksCount = 0
                hasActiveSubscription = false
                stripeSubscriptionId = ""
                subscriptionStatusUserId = null
                activePlanCents = 0
                activePlanYears = 0
                subscriptionExpiresAt = 0L
                renewalCancellationConfirmed = false
                cancellationError = ""
                cancellationMessage = ""
                username = ""
                profileImageUrl = ""
                scanHistory = emptyList()
                storeName = ""
                phoneNumber = ""
                storeWebsite = ""
                storeAddress = ""
                storeBio = ""
                storeLogoUrl = ""
                userId = ""
                userEmail = ""
            }
        }
    }

    suspend fun fetchUserDetails() {
        var resolvedId = userId
        var resolvedEmail = userEmail

        // 1. Local Cognito currentUser (fast, offline-safe)
        try {
            val user = Amplify.Auth.getCurrentUser()
            if (user.userId.isNotBlank()) {
                resolvedId = user.userId
            }
        } catch (_: Exception) {
            // Fallback below
        }

        // 2. Local ID token JWT claims fallback (also offline-safe)
        if (resolvedId.isEmpty() || resolvedEmail.isEmpty()) {
            val claims = decodeJwtClaims(fetchIdToken())
            if (claims != null) {
                if (resolvedId.isEmpty()) {
                    claims.optString("sub", "").takeIf { it.isNotEmpty() }?.let { resolvedId = it }
                }
                if (resolvedEmail.isEmpty()) {
                    claims.optString("email", "").trim().lowercase().takeIf { it.isNotEmpty() }?.let { resolvedEmail = it }
                }
            }
        }

        // 3. Apply resolved ID/email and hydrate cached stats immediately before any network call
        if (resolvedId.isNotEmpty() || resolvedEmail.isNotEmpty()) {
            withContext(Dispatchers.Main) {
                if (resolvedId.isNotEmpty()) {
                    userId = resolvedId
                    hydrateCachedStats(resolvedId)
                }
                if (resolvedEmail.isNotEmpty()) {
                    userEmail = resolvedEmail
                }
            }
        }

        // 4. Refresh live Cognito user attributes
        try {
            val attributes = Amplify.Auth.fetchUserAttributes()
            withContext(Dispatchers.Main) {
                val emailAttr = attributes.find { it.key.keyString == "email" }
                if (emailAttr != null && emailAttr.value.isNotBlank()) {
                    userEmail = emailAttr.value.trim().lowercase()
                }
                val subAttr = attributes.find { it.key.keyString == "sub" }
                if (userId.isEmpty() && subAttr != null && subAttr.value.isNotBlank()) {
                    userId = subAttr.value
                    hydrateCachedStats(subAttr.value)
                }
                if (userEmail.isNotEmpty()) {
                    getApplication<Application>()
                        .getSharedPreferences("LookSeePrefs", Context.MODE_PRIVATE)
                        .edit()
                        .putString("lastKnownEmail", userEmail)
                        .apply()
                }
            }
        } catch (error: Exception) {
            Log.e("AuthViewModel", "❌ Failed to fetch user details: $error")
            val errString = error.toString().lowercase()
            if (errString.contains("usernotfound") ||
                errString.contains("notauthorizedexception") ||
                errString.contains("deleted")) {

                val oldUserId = userId
                try { Amplify.Auth.signOut() } catch (_: Exception) {}
                clearCachedStats(oldUserId)

                withContext(Dispatchers.Main) {
                    isSignedIn = false
                    lastStatsFetchTime = 0L
                    userId = ""
                    userEmail = ""
                    username = ""
                    profileImageUrl = ""
                    hasActiveSubscription = false
                    tokenBalance = 0
                    activePlanCents = 0
                    activePlanYears = 0
                    stripeSubscriptionId = ""
                    scanHistory = emptyList()
                }
            }
        }
    }

    fun fetchUserEmail() {
        viewModelScope.launch {
            fetchUserDetails()
        }
    }

    suspend fun fetchIdToken(): String {
        try {
            val session = Amplify.Auth.fetchAuthSession() as? AWSCognitoAuthSession
            return session?.userPoolTokensResult?.value?.idToken ?: ""
        } catch (e: Exception) {
            Log.e("AuthViewModel", "❌ Failed to fetch session token: $e")
        }
        return ""
    }

    // MARK: - Networking & API Calls

    suspend fun fetchUserUsageStats(force: Boolean = false): Boolean {
        if (userId.isEmpty()) {
            val claims = decodeJwtClaims(fetchIdToken())
            val subFromJwt = claims?.optString("sub", "").orEmpty()
            if (subFromJwt.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    userId = subFromJwt
                    hydrateCachedStats(subFromJwt)
                }
            }
        }

        if (userId.isEmpty()) {
            Log.w("UserStats", "⚠️ Skipped fetchUserUsageStats because userId is empty")
            return false
        }

        if (!force) {
            val now = System.currentTimeMillis()
            if (now - lastStatsFetchTime < 30_000) return true
        }

        val requestedUserId = userId
        val url = "https://d11vl3v9w133rh.cloudfront.net/LookSeeGetUserStats"
        val body = JSONObject().apply { put("userId", requestedUserId) }

        var code = 0
        var data: String? = null
        val maxAttempts = 3
        for (attempt in 1..maxAttempts) {
            val result = makePostRequest(url, body)
            code = result.first
            data = result.second
            Log.i("UserStats", "HTTP $code for userId=$requestedUserId (attempt $attempt/$maxAttempts)")
            if (code == 200 && data != null) break
            if (attempt < maxAttempts) {
                delay(attempt * 700L)
            }
        }

        if (code == 200 && data != null) {
            lastStatsFetchTime = System.currentTimeMillis()
            val json = JSONObject(data)
            val responseUserId = json.optString("userId", requestedUserId)

            withContext(Dispatchers.Main) {
                if (!isSignedIn || userId != requestedUserId || responseUserId != requestedUserId) {
                    Log.w("UserStats", "⚠️ Skipped applying stats: session or user changed")
                    return@withContext
                }

                val fetchedBalance = json.optInt("tokenBalance", 0)
                val fetchedLandmarks = json.optInt("activeLandmarksCount", 0)
                val fetchedSub = json.optBoolean("hasActiveSubscription", false)
                val fetchedTier = json.optString("tier", "")
                val fetchedStripeId = json.optString("stripeSubscriptionId", "")

                val fetchedPlanCents = json.optInt("activePlanCents", 0)
                val fetchedPlanYears = json.optInt("activePlanYears", 0)

                tokenBalance = fetchedBalance
                activeLandmarksCount = fetchedLandmarks

                val isSubscribedOnBackend = if (json.has("hasActiveSubscription")) {
                    fetchedSub
                } else {
                    fetchedTier.equals("business", ignoreCase = true) || fetchedStripeId.isNotEmpty()
                }
                hasActiveSubscription = isSubscribedOnBackend
                subscriptionStatusUserId = if (json.has("hasActiveSubscription")) requestedUserId else null

                if (json.has("isFreeTrial") && userEmail.isNotEmpty()) {
                    val prefs = getApplication<Application>().getSharedPreferences("LookSeePrefs", Context.MODE_PRIVATE)
                    prefs.edit().putBoolean("isFreeTrial_$userEmail", json.optBoolean("isFreeTrial", false)).apply()
                }

                activePlanCents = fetchedPlanCents
                activePlanYears = fetchedPlanYears
                if (json.has("subscriptionExpiresAt")) {
                    subscriptionExpiresAt = json.optLong("subscriptionExpiresAt", 0L)
                }
                if (json.has("cancelAtPeriodEnd")) {
                    renewalCancellationConfirmed = json.optBoolean("cancelAtPeriodEnd", false)
                }

                if (fetchedStripeId.isNotEmpty()) {
                    stripeSubscriptionId = fetchedStripeId
                }

                json.optCleanString("username").takeIf { it.isNotEmpty() }?.let { username = it }
                json.optCleanString("profileImageUrl").takeIf { it.isNotEmpty() }?.let { profileImageUrl = it }

                json.optCleanString("storeName").takeIf { it.isNotEmpty() }?.let { storeName = it }
                json.optCleanString("phoneNumber").takeIf { it.isNotEmpty() }?.let { phoneNumber = it }
                json.optCleanString("storeWebsite").takeIf { it.isNotEmpty() }?.let { storeWebsite = it }
                json.optCleanString("storeAddress").takeIf { it.isNotEmpty() }?.let { storeAddress = it }
                json.optCleanString("storeBio").takeIf { it.isNotEmpty() }?.let { storeBio = it }
                if (json.has("storeLogoUrl")) { storeLogoUrl = json.optCleanString("storeLogoUrl") }

                persistCurrentStatsCache()
            }
            return true
        } else {
            Log.e("UserStats", "❌ Failed to fetch stats after $maxAttempts attempts. Code: $code, Body: $data")
            return false
        }
    }

    suspend fun deleteAccount(): Pair<Boolean, String?> {
        val idToken = fetchIdToken()
        if (idToken.isBlank()) {
            return Pair(false, "Your session expired. Please sign in again and retry.")
        }
        val (code, data) = makeHttpRequest(
            method = "POST",
            urlStr = "https://d11vl3v9w133rh.cloudfront.net/account/delete",
            body = JSONObject(),
            idToken = idToken,
            readTimeoutMillis = 60_000,
        )
        if (code in 200..299) {
            return Pair(true, null)
        }
        val serverMsg = runCatching {
            val json = JSONObject(data.orEmpty())
            json.optString("error").takeIf { it.isNotBlank() }
                ?: json.optString("message").takeIf { it.isNotBlank() }
        }.getOrNull()
        if (!serverMsg.isNullOrBlank()) {
            return Pair(false, serverMsg)
        }
        val fallback = if (code > 0) {
            "Could not delete account (HTTP $code). Please try again."
        } else {
            "Network error while deleting account. Please check your connection and try again."
        }
        return Pair(false, fallback)
    }

    suspend fun cancelSubscription(): Boolean {
        if (isCancellingSubscription) return false
        withContext(Dispatchers.Main) {
            cancellationError = ""
            cancellationMessage = ""
        }
        val requestedUserId = userId
        if (!isSignedIn || requestedUserId.isEmpty()) {
            withContext(Dispatchers.Main) {
                cancellationError = "Please sign in again before canceling renewal."
            }
            return false
        }

        withContext(Dispatchers.Main) { isCancellingSubscription = true }
        try {
            val url = "https://d11vl3v9w133rh.cloudfront.net/checkout"
            val body = JSONObject().apply {
                put("purchaseType", "cancel_subscription")
                put("userId", requestedUserId)
            }
            val (code, data) = makeHttpRequest(
                method = "POST",
                urlStr = url,
                body = body,
                idToken = fetchIdToken(),
                readTimeoutMillis = 45_000,
            )
            if (!isSignedIn || userId != requestedUserId) return false

            val json = runCatching { JSONObject(data.orEmpty()) }.getOrNull()
            if (code != 200) {
                val detail = json?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: json?.optString("message")?.takeIf { it.isNotBlank() }
                withContext(Dispatchers.Main) {
                    cancellationError = detail ?: if (code > 0) {
                        "Cancellation was not confirmed (HTTP $code). Please try again."
                    } else {
                        "We couldn't confirm cancellation. Check your connection and retry; the first request may already have reached billing."
                    }
                }
                Log.e("AuthViewModel", "❌ Failed to cancel subscription ($code): $data")
                return false
            }

            val success = json?.optBoolean("success", false) == true
            val hasExpiry = json != null && json.has("subscriptionExpiresAt")
            val message = json?.optString("message", "").orEmpty()
            if (!success || !hasExpiry || message.isBlank()) {
                withContext(Dispatchers.Main) {
                    cancellationError = "The server did not confirm the cancellation result. Please refresh and try again."
                }
                return false
            }

            val cancelAtEnd = json!!.optBoolean("cancelAtPeriodEnd", true)
            val expiry = json.optLong("subscriptionExpiresAt", 0L)
            withContext(Dispatchers.Main) {
                subscriptionExpiresAt = expiry
                renewalCancellationConfirmed = cancelAtEnd
                cancellationMessage = message
                persistCurrentStatsCache()
            }
            fetchUserUsageStats(force = true)
            return isSignedIn && userId == requestedUserId
        } catch (e: Exception) {
            if (isSignedIn && userId == requestedUserId) {
                withContext(Dispatchers.Main) {
                    cancellationError = "We couldn't confirm cancellation. Check your connection and retry; the first request may already have reached billing."
                }
            }
            return false
        } finally {
            withContext(Dispatchers.Main) { isCancellingSubscription = false }
        }
    }

    private suspend fun uploadImageToS3(imageBytes: ByteArray, role: String): String? {
        val url = "https://d11vl3v9w133rh.cloudfront.net/checkout"
        val initPayload = JSONObject().apply {
            put("purchaseType", "init_image_upload")
            put("userId", userId)
            put("role", role)
            put("contentType", "image/jpeg")
        }
        val (code, data) = makePostRequest(url, initPayload)
        if (code !in 200..299 || data == null) {
            Log.e("AuthViewModel", "❌ API Gateway Initialization Failed ($code)")
            return null
        }

        try {
            val json = JSONObject(data)
            val uploadUrlDict = json.getJSONObject("uploadUrl")
            val urlString = uploadUrlDict.getString("url")
            val fields = uploadUrlDict.getJSONObject("fields")
            val finalImageUrl = json.getString("finalImageUrl")

            val success = UploadHelper.uploadToS3(fields, urlString, imageBytes)
            if (success) {
                Log.i("AuthViewModel", "✅ S3 Image Upload Successful: $finalImageUrl")
                return finalImageUrl
            } else {
                Log.e("AuthViewModel", "❌ S3 UPLOAD DIRECTLY FAILED!")
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e("AuthViewModel", "❌ NETWORK CRASH DURING LAMBDA SAVE: ${e.localizedMessage}")
        }
        return null
    }

    suspend fun updateUserIdentity(newUsername: String, emailToSave: String, profileBase64: String? = null): Pair<Boolean, String?> {
        if (userId.isEmpty()) return Pair(false, "User not found")
        val url = "https://d11vl3v9w133rh.cloudfront.net/checkout"

        var uploadedImageUrl: String? = null
        if (profileBase64 != null) {
            try {
                val cleanBase64 = if (profileBase64.contains(",")) profileBase64.split(",")[1] else profileBase64
                val imageBytes = Base64.decode(cleanBase64, Base64.DEFAULT)
                uploadedImageUrl = uploadImageToS3(imageBytes, "user_profile")
                if (uploadedImageUrl == null) {
                    Log.e("AuthViewModel", "❌ S3 Method execution failed for profile image.")
                    return Pair(false, "Failed to upload image securely.")
                }
            } catch (_: Exception) {
                Log.e("AuthViewModel", "❌ ERROR: Could not decode Base64 string into Image Data.")
            }
        }

        val body = JSONObject().apply {
            put("purchaseType", "update_user_identity")
            put("userId", userId)
            put("userEmail", emailToSave)
            put("username", newUsername)
            put("currentUsername", username)
            put("profileImageUrl", uploadedImageUrl ?: profileImageUrl)
        }

        val (code, data) = makePostRequest(url, body)
        return if (code in 200..299 && data != null) {
            val json = JSONObject(data)
            withContext(Dispatchers.Main) {
                json.optCleanString("username").takeIf { it.isNotEmpty() }?.let { username = it }
                json.optCleanString("profileImageUrl").takeIf { it.isNotEmpty() }?.let { profileImageUrl = it }
                persistCurrentStatsCache()
            }
            Log.i("AuthViewModel", "✅ Lambda Successfully Saved Profile Data!")
            Pair(true, null)
        } else {
            val errStr = data ?: "Unknown Error"
            Log.e("AuthViewModel", "❌ LAMBDA REJECTED SAVE ($code): $errStr")
            if (errStr.contains("ERR_USERNAME_TAKEN")) {
                Pair(false, "That username is already taken.")
            } else {
                Pair(false, "Server Error: $errStr")
            }
        }
    }

    suspend fun updateBusinessProfile(
        storeNameInput: String,
        phoneNumberInput: String,
        storeWebsiteInput: String,
        storeAddressInput: String,
        storeBioInput: String,
        storeLogoUrlInput: String,
        storeLogoBase64Input: String? = null
    ): Boolean {
        if (userId.isEmpty()) return false
        val url = "https://d11vl3v9w133rh.cloudfront.net/checkout"

        var uploadedLogoUrl: String? = null
        if (storeLogoBase64Input != null) {
            try {
                val cleanBase64 = if (storeLogoBase64Input.contains(",")) storeLogoBase64Input.split(",")[1] else storeLogoBase64Input
                val imageBytes = Base64.decode(cleanBase64, Base64.DEFAULT)
                uploadedLogoUrl = uploadImageToS3(imageBytes, "business_logo")
                if (uploadedLogoUrl == null) {
                    Log.e("AuthViewModel", "❌ S3 Method execution failed for business logo.")
                    return false
                }
            } catch (_: Exception) {
                Log.e("AuthViewModel", "❌ ERROR: Could not decode Business Logo Base64 string into Data.")
            }
        }

        val body = JSONObject().apply {
            put("purchaseType", "update_profile")
            put("userId", userId)
            put("storeName", storeNameInput)
            put("phoneNumber", phoneNumberInput)
            put("storeWebsite", storeWebsiteInput)
            put("storeAddress", storeAddressInput)
            put("storeBio", storeBioInput)
            put("storeLogoUrl", uploadedLogoUrl ?: storeLogoUrlInput)
        }

        val (code, data) = makePostRequest(url, body)
        return if (code in 200..299) {
            val json = data?.let { JSONObject(it) }
            val newLogoUrl = json?.optCleanString("logoUrl")

            withContext(Dispatchers.Main) {
                storeName = storeNameInput
                phoneNumber = phoneNumberInput
                storeWebsite = storeWebsiteInput
                storeAddress = storeAddressInput
                storeBio = storeBioInput
                storeLogoUrl = newLogoUrl?.takeIf { it.isNotEmpty() } ?: storeLogoUrlInput
                persistCurrentStatsCache()
            }
            Log.i("AuthViewModel", "✅ Lambda Successfully Saved Business Profile Data!")
            true
        } else {
            val errStr = data ?: "Unknown Error"
            Log.e("AuthViewModel", "❌ LAMBDA REJECTED SAVE ($code): $errStr")
            false
        }
    }

    suspend fun initDatabaseRow(emailToSave: String) {
        if (userId.isEmpty()) return
        val url = "https://d11vl3v9w133rh.cloudfront.net/checkout"

        val body = JSONObject().apply {
            put("purchaseType", "init_user")
            put("userId", userId)
            put("userEmail", emailToSave)
        }
        makePostRequest(url, body)
    }

    // MARK: - Scan History APIs

    suspend fun logScanHistory(
        landmarkId: String,
        label: String,
        displayName: String?,
        location: String,
        latitude: Double,
        longitude: Double,
        imageUrl: String = "",
        thumbnailUrl: String? = null
    ) {
        if (userId.isEmpty()) return
        val url = "https://d11vl3v9w133rh.cloudfront.net/history"
        val cleanedDisplayName = displayName?.trim() ?: ""
        val resolvedDisplayName = cleanedDisplayName.ifEmpty { label }
        val normalizedThumb = normalizeLookSeeMediaUrl(thumbnailUrl)
        val normalizedImage = normalizeLookSeeMediaUrl(imageUrl) ?: normalizedThumb ?: ""

        val body = JSONObject().apply {
            put("userId", userId)
            put("landmarkId", landmarkId)
            put("label", label)
            put("displayName", resolvedDisplayName)
            put("location", location)
            put("latitude", latitude)
            put("longitude", longitude)
            put("imageUrl", normalizedImage)
            if (!normalizedThumb.isNullOrEmpty()) {
                put("thumbnailUrl", normalizedThumb)
            }
        }
        val (code, data) = makePostRequest(url, body)
        if (code !in 200..299) {
            Log.e("AuthViewModel", "❌ Failed to log scan history ($code): $data")
        }
    }

    fun updateScanHistoryThumbnail(landmarkId: String, thumbnailUrl: String) {
        val normalized = normalizeLookSeeMediaUrl(thumbnailUrl) ?: return
        if (scanHistory.none { it.landmarkId == landmarkId }) return
        scanHistory = scanHistory.map { item ->
            if (item.landmarkId == landmarkId) {
                item.copy(thumbnailUrl = normalized, imageUrl = normalized)
            } else {
                item
            }
        }
    }

    suspend fun fetchScanHistory() {
        if (userId.isEmpty()) return
        val url = "https://d11vl3v9w133rh.cloudfront.net/history?userId=$userId"
        val (code, data) = makeGetRequest(url)
        if (code == 200 && data != null) {
            try {
                val listType = object : TypeToken<List<ScanHistoryItem>>() {}.type
                val items: List<ScanHistoryItem> = Gson().fromJson(data, listType) ?: emptyList()
                withContext(Dispatchers.Main) {
                    scanHistory = items
                }
            } catch (e: Exception) {
                Log.e("AuthViewModel", "❌ Failed to parse scan history: ${e.message}")
            }
        } else {
            Log.e("AuthViewModel", "❌ Failed to fetch scan history ($code): $data")
        }
    }

    suspend fun deleteScanHistory(scannedAt: String) {
        if (userId.isEmpty()) return
        withContext(Dispatchers.Main) {
            scanHistory = scanHistory.filterNot { it.scannedAt == scannedAt }
        }
        val url = "https://d11vl3v9w133rh.cloudfront.net/history"
        val body = JSONObject().apply {
            put("userId", userId)
            put("scannedAt", scannedAt)
        }
        val (code, data) = makeHttpRequest("DELETE", url, body, fetchIdToken())
        if (code !in 200..299) {
            Log.e("AuthViewModel", "❌ Failed to delete scan history ($code): $data")
        }
    }

    // MARK: - Force Train Landmark API

    suspend fun forceTrainLandmark(landmarkId: String): Boolean {
        if (userId.isEmpty()) return false
        val token = fetchIdToken()
        val url = "https://d11vl3v9w133rh.cloudfront.net/business/landmarks/$landmarkId"
        val body = JSONObject().apply {
            put("forceTrainEnabled", true)
        }
        val (code, data) = makeHttpRequest("PATCH", url, body, idToken = token)
        return if (code == 200) {
            Log.i("AuthViewModel", "✅ Force Train API Success!")
            true
        } else {
            Log.e("AuthViewModel", "❌ Force Train Failed ($code): $data")
            false
        }
    }

    private fun friendlyMessage(error: AuthException): String {
        val fullMessage = "${error.message} ${error.recoverySuggestion}".lowercase()

        return when {
            fullMessage.contains("incorrect username or password") -> "Incorrect email or password. Please try again."
            fullMessage.contains("usernotfound") -> "No account found with that email."
            fullMessage.contains("usernotconfirmed") -> "Please verify your email."
            else -> "Something went wrong. Please try again."
        }
    }

    // MARK: - Native Android Network Helper
    private suspend fun makePostRequest(urlStr: String, body: JSONObject): Pair<Int, String?> =
        makeHttpRequest("POST", urlStr, body, fetchIdToken())

    private suspend fun makeGetRequest(urlStr: String): Pair<Int, String?> =
        makeHttpRequest("GET", urlStr, null, fetchIdToken())

    private suspend fun makeHttpRequest(
        method: String,
        urlStr: String,
        body: JSONObject? = null,
        idToken: String? = null,
        readTimeoutMillis: Int = 20_000
    ): Pair<Int, String?> = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val hasBody = body != null && (method == "POST" || method == "PATCH" || method == "PUT" || method == "DELETE")
            val payloadBytes = if (hasBody) body.toString().toByteArray(Charsets.UTF_8) else ByteArray(0)
            val securityHeaders = AppAttestService.buildSecurityHeaders(getApplication(), payloadBytes)

            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = readTimeoutMillis
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                if (!idToken.isNullOrEmpty()) {
                    setRequestProperty("Authorization", "Bearer $idToken")
                }
                securityHeaders.forEach { (key, value) ->
                    setRequestProperty(key, value)
                }
            }

            if (hasBody) {
                conn.doOutput = true
                conn.outputStream.use { it.write(payloadBytes) }
            }

            val responseCode = conn.responseCode
            val responseData = if (responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                conn.errorStream?.bufferedReader()?.use { it.readText() }
            }
            Pair(responseCode, responseData)
        } catch (e: Exception) {
            e.printStackTrace()
            Pair(500, e.localizedMessage)
        } finally {
            conn?.disconnect()
        }
    }
}

// --- Merged from ScanHistoryModels.kt ---
data class ScanHistoryItem(
    @SerializedName("scannedAt") val scannedAt: String = "",
    @SerializedName("landmarkId") val landmarkId: String = "",
    @SerializedName("landmarkLabel") val landmarkLabel: String = "",
    @SerializedName("displayName") val displayName: String? = null,
    @SerializedName("locationString") val locationString: String = "",
    @SerializedName("latitude") val latitude: String? = null,
    @SerializedName("longitude") val longitude: String? = null,
    @SerializedName("imageUrl") val imageUrl: String? = null,
    @SerializedName("thumbnailUrl") val thumbnailUrl: String? = null
) {
    val id: String
        get() = scannedAt

    val resolvedThumbnailUrl: String?
        get() = normalizeLookSeeMediaUrl(thumbnailUrl) ?: normalizeLookSeeMediaUrl(imageUrl)

    val effectiveDisplayName: String get() {
        val preferred = displayName?.trim() ?: ""
        if (preferred.isNotEmpty()) return preferred
        val fallback = landmarkLabel.trim()
        return fallback.ifEmpty { "Untitled Landmark" }
    }

    val latAsDouble: Double?
        get() = latitude?.toDoubleOrNull()

    val lonAsDouble: Double?
        get() = longitude?.toDoubleOrNull()
}
