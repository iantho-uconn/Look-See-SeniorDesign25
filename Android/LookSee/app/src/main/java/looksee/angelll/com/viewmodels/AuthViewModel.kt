package looksee.angelll.com.viewmodels

import android.app.Application
import android.content.Context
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
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import looksee.angelll.com.models.UploadHelper
import org.json.JSONObject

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

    private var lastStatsFetchTime = 0L

    var activePlanCents by mutableIntStateOf(0)
    var activePlanYears by mutableIntStateOf(0)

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
                    withContext(Dispatchers.Main) { userId = user.userId }
                } catch (_: Exception) {
                    try {
                        val session = Amplify.Auth.fetchAuthSession() as? AWSCognitoAuthSession
                        val idToken = session?.userPoolTokensResult?.value?.idToken
                        if (idToken != null) {
                            val payload = String(android.util.Base64.decode(idToken.split(".")[1], android.util.Base64.DEFAULT))
                            val sub = JSONObject(payload).optString("sub")
                            if (sub.isNotEmpty()) {
                                withContext(Dispatchers.Main) { userId = sub }
                            }
                        }
                    } catch (_: Exception) {}
                }

                initDatabaseRow(emailToSave = normalizedEmail)

                if (pendingUsernameToSave.isNotEmpty()) {
                    val resultIdentity = updateUserIdentity(
                        newUsername = pendingUsernameToSave,
                        emailToSave = normalizedEmail
                    )
                    if (resultIdentity.first) {
                        withContext(Dispatchers.Main) { pendingUsernameToSave = "" }
                    }
                }

                fetchUserDetails()
                fetchUserUsageStats(force = true)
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
                        withContext(Dispatchers.Main) { userId = user.userId }
                    } catch (_: Exception) {}

                    initDatabaseRow(emailToSave = userEmail)
                    fetchUserDetails()
                    fetchUserUsageStats(force = true)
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
        viewModelScope.launch {
            try {
                Amplify.Auth.signOut()
            } catch (e: Exception) {
                e.printStackTrace()
            }

            withContext(Dispatchers.Main) {
                isSignedIn = false
                requiresNewPassword = false
                lastStatsFetchTime = 0L
                tokenBalance = 0
                activeLandmarksCount = 0
                hasActiveSubscription = false
                stripeSubscriptionId = ""
                activePlanCents = 0
                activePlanYears = 0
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
        try {
            try {
                val user = Amplify.Auth.getCurrentUser()
                withContext(Dispatchers.Main) { userId = user.userId }
            } catch (_: Exception) {
                // Ignore, try attributes fallback
            }

            val attributes = Amplify.Auth.fetchUserAttributes()

            withContext(Dispatchers.Main) {
                val emailAttr = attributes.find { it.key.keyString == "email" }
                if (emailAttr != null) {
                    userEmail = emailAttr.value.trim().lowercase()
                }

                if (userId.isEmpty()) {
                    val subAttr = attributes.find { it.key.keyString == "sub" }
                    if (subAttr != null) {
                        userId = subAttr.value
                    }
                }
            }
        } catch (error: Exception) {
            Log.e("AuthViewModel", "❌ Failed to fetch user details: $error")
            val errString = error.toString().lowercase()
            if (errString.contains("usernotfound") ||
                errString.contains("notauthorizedexception") ||
                errString.contains("deleted")) {

                try { Amplify.Auth.signOut() } catch (_: Exception) {}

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

    suspend fun fetchUserUsageStats(force: Boolean = false) {
        if (userId.isEmpty()) {
            Log.w("UserStats", "⚠️ Skipped fetchUserUsageStats because userId is empty")
            return
        }

        if (!force) {
            val now = System.currentTimeMillis()
            if (now - lastStatsFetchTime < 30_000) return
        }

        val requestedUserId = userId
        val url = "https://d11vl3v9w133rh.cloudfront.net/LookSeeGetUserStats"
        val body = JSONObject().apply { put("userId", requestedUserId) }

        val (code, data) = makePostRequest(url, body)
        Log.i("UserStats", "HTTP $code for userId=$requestedUserId")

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

                if (json.has("isFreeTrial") && userEmail.isNotEmpty()) {
                    val prefs = getApplication<Application>().getSharedPreferences("LookSeePrefs", Context.MODE_PRIVATE)
                    prefs.edit().putBoolean("isFreeTrial_$userEmail", json.optBoolean("isFreeTrial", false)).apply()
                }

                activePlanCents = fetchedPlanCents
                activePlanYears = fetchedPlanYears

                if (fetchedStripeId.isNotEmpty()) {
                    stripeSubscriptionId = fetchedStripeId
                }

                json.optString("username", "").takeIf { it.isNotEmpty() }?.let { username = it }
                json.optString("profileImageUrl", "").takeIf { it.isNotEmpty() }?.let { profileImageUrl = it }

                json.optString("storeName", "").takeIf { it.isNotEmpty() }?.let { storeName = it }
                json.optString("phoneNumber", "").takeIf { it.isNotEmpty() }?.let { phoneNumber = it }
                json.optString("storeWebsite", "").takeIf { it.isNotEmpty() }?.let { storeWebsite = it }
                json.optString("storeAddress", "").takeIf { it.isNotEmpty() }?.let { storeAddress = it }
                json.optString("storeBio", "").takeIf { it.isNotEmpty() }?.let { storeBio = it }
                json.optString("storeLogoUrl", "").takeIf { it.isNotEmpty() }?.let { storeLogoUrl = it }
            }
        } else {
            Log.e("UserStats", "❌ Failed to fetch stats. Code: $code, Body: $data")
        }
    }

    suspend fun cancelSubscription(): Boolean {
        if (userId.isEmpty()) return false
        val url = "https://d11vl3v9w133rh.cloudfront.net/checkout"

        val body = JSONObject().apply {
            put("purchaseType", "cancel_subscription")
            put("userId", userId)
            put("subscriptionId", stripeSubscriptionId)
        }

        val (code, _) = makePostRequest(url, body)
        return if (code == 200) {
            withContext(Dispatchers.Main) {
                hasActiveSubscription = false
                stripeSubscriptionId = ""
                activePlanCents = 0
                activePlanYears = 0

                val prefs = getApplication<Application>().getSharedPreferences("LookSeePrefs", Context.MODE_PRIVATE)
                prefs.edit().putBoolean("isFreeTrial_$userEmail", false).apply()
            }
            fetchUserUsageStats(force = true)
            true
        } else {
            Log.e("AuthViewModel", "❌ Failed to cancel subscription ($code)")
            false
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
                val imageBytes = android.util.Base64.decode(cleanBase64, android.util.Base64.DEFAULT)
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
                json.optString("username", "").takeIf { it.isNotEmpty() }?.let { username = it }
                json.optString("profileImageUrl", "").takeIf { it.isNotEmpty() }?.let { profileImageUrl = it }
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
                val imageBytes = android.util.Base64.decode(cleanBase64, android.util.Base64.DEFAULT)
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
            val newLogoUrl = json?.optString("logoUrl", "")

            withContext(Dispatchers.Main) {
                storeName = storeNameInput
                phoneNumber = phoneNumberInput
                storeWebsite = storeWebsiteInput
                storeAddress = storeAddressInput
                storeBio = storeBioInput
                storeLogoUrl = newLogoUrl?.takeIf { it.isNotEmpty() } ?: storeLogoUrlInput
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
        imageUrl: String = ""
    ) {
        if (userId.isEmpty()) return
        val url = "https://d11vl3v9w133rh.cloudfront.net/history"
        val cleanedDisplayName = displayName?.trim() ?: ""
        val resolvedDisplayName = cleanedDisplayName.ifEmpty { label }

        val body = JSONObject().apply {
            put("userId", userId)
            put("landmarkId", landmarkId)
            put("label", label)
            put("displayName", resolvedDisplayName)
            put("location", location)
            put("latitude", latitude)
            put("longitude", longitude)
            put("imageUrl", imageUrl)
        }
        val (code, data) = makePostRequest(url, body)
        if (code !in 200..299) {
            Log.e("AuthViewModel", "❌ Failed to log scan history ($code): $data")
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
        idToken: String? = null
    ): Pair<Int, String?> = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Content-Type", "application/json")
                if (!idToken.isNullOrEmpty()) {
                    setRequestProperty("Authorization", "Bearer $idToken")
                }
            }

            if (body != null && (method == "POST" || method == "PATCH" || method == "PUT" || method == "DELETE")) {
                conn.doOutput = true
                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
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
    @SerializedName("imageUrl") val imageUrl: String? = null
) {
    val id: String
        get() = scannedAt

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