package looksee.angelll.com.models

import android.util.Log
import com.amplifyframework.auth.cognito.AWSCognitoAuthSession
import com.amplifyframework.kotlin.core.Amplify
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonDeserializationContext
import com.google.gson.JsonDeserializer
import com.google.gson.JsonElement
import java.lang.reflect.Type
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class PromotionTitlesEntry(
    val landmarkId: String,
    val titles: List<String> = emptyList()
)

data class PromotionTitlesIndex(
    val entries: List<PromotionTitlesEntry> = emptyList()
) {
    fun containsLandmark(landmarkId: String): Boolean =
        entries.any { it.landmarkId == landmarkId }

    fun titlesFor(landmarkId: String): List<String> =
        entries.firstOrNull { it.landmarkId == landmarkId }?.titles ?: emptyList()

    fun withTitles(landmarkId: String, titles: List<String>): PromotionTitlesIndex =
        PromotionTitlesIndex(
            entries.filterNot { it.landmarkId == landmarkId } + PromotionTitlesEntry(landmarkId, titles)
        )
}

data class ProcessingSnapshot(
    val landmarkId: String,
    val baselineFrames: Int?,
    val baselineSecondsNeeded: Int?,
    val baselineStatus: String?,
    val startedAtMillis: Long = System.currentTimeMillis()
)

data class ProcessingTrackerState(
    val snapshots: List<ProcessingSnapshot> = emptyList()
) {
    val isNotEmpty: Boolean get() = snapshots.isNotEmpty()

    fun find(landmarkId: String): ProcessingSnapshot? =
        snapshots.firstOrNull { it.landmarkId == landmarkId }
}

/**
- Tracks landmarks that just received new positive media uploads so the UI can pin them
- under "PROCESSING NEW DATA" and poll every 15s until the backend updates frame counts.
 */
object BusinessProcessingTracker {
    private const val MAX_PROCESSING_WINDOW_MS = 15 * 60 * 1000L // 15 minutes safety expiry

    private val _state = MutableStateFlow(ProcessingTrackerState())
    val state: StateFlow<ProcessingTrackerState> = _state.asStateFlow()

    fun markProcessingNewData(landmark: BusinessLandmark) {
        val current = _state.value.snapshots.filterNot { it.landmarkId == landmark.landmarkId }
        val added = ProcessingSnapshot(
            landmarkId = landmark.landmarkId,
            baselineFrames = landmark.cleanFrameCount,
            baselineSecondsNeeded = landmark.secondsNeeded,
            baselineStatus = landmark.status
        )
        _state.value = ProcessingTrackerState(current + added)
    }

    fun reconcileWithBackend(landmarks: List<BusinessLandmark>) {
        val currentSnapshots = _state.value.snapshots
        if (currentSnapshots.isEmpty()) return

        val now = System.currentTimeMillis()
        val landmarksById = landmarks.associateBy { it.landmarkId }

        val remaining = currentSnapshots.filter { snapshot ->
            val landmark = landmarksById[snapshot.landmarkId] ?: return@filter true
            val framesChanged = landmark.cleanFrameCount != snapshot.baselineFrames
            val secondsChanged = landmark.secondsNeeded != snapshot.baselineSecondsNeeded
            val movedToPipeline = landmark.status in setOf(
                "PREPARING_DATA",
                "PENDING_TRAINING",
                "TRAINING",
                "TRAINING_MODEL",
                "OPTIMIZING_MODEL",
                "ACTIVE"
            ) && landmark.status != snapshot.baselineStatus
            val expired = (now - snapshot.startedAtMillis) > MAX_PROCESSING_WINDOW_MS

            !(framesChanged || secondsChanged || movedToPipeline || expired)
        }

        if (remaining.size != currentSnapshots.size) {
            _state.value = ProcessingTrackerState(remaining)
        }
    }

    fun clearLandmarkProcessingNewData(landmarkId: String) {
        val current = _state.value.snapshots
        val remaining = current.filterNot { it.landmarkId == landmarkId }
        if (remaining.size != current.size) {
            _state.value = ProcessingTrackerState(remaining)
        }
    }

    fun isLandmarkProcessingNewData(
        landmark: BusinessLandmark,
        trackerState: ProcessingTrackerState = _state.value
    ): Boolean {
        val snapshot = trackerState.find(landmark.landmarkId) ?: return false
        val framesChanged = landmark.cleanFrameCount != snapshot.baselineFrames
        val secondsChanged = landmark.secondsNeeded != snapshot.baselineSecondsNeeded
        return !framesChanged && !secondsChanged
    }
}

sealed class BusinessLandmarkServiceError(message: String) : Exception(message) {
    data object NotSignedIn : BusinessLandmarkServiceError("You must be signed in before managing landmarks.")
    data object TokensUnavailable : BusinessLandmarkServiceError("Cognito tokens were unavailable.")
    class BadStatus(
        val code: Int,
        val responseBody: String,
        val headers: Map<String, String> = emptyMap(),
    ) : BusinessLandmarkServiceError(
        LookSeeFailure.http(code, responseBody, "Manage landmarks", "LANDMARK", headers).message
            ?: "API error $code"
    )
    data object InvalidUploadUrl : BusinessLandmarkServiceError("The upload URL returned by the server was invalid.")
    data object NoHardNegativeUploadTarget : BusinessLandmarkServiceError("The hard-negative upload request did not return an upload target.")
    data object InvalidResponse : BusinessLandmarkServiceError("The server returned an invalid response.")
    data object HardNegativeRetryFailed : BusinessLandmarkServiceError("The negative media could not be queued for processing again.")
}

fun interface BusinessLandmarkDataSource {
    suspend fun fetchBusinessLandmarks(): BusinessLandmarkListResponse
    suspend fun dismissDuplicateWarning(landmarkId: String): BusinessLandmark {
        throw UnsupportedOperationException("dismissDuplicateWarning not implemented")
    }
}

fun interface HardNegativeRetryDataSource {
    suspend fun retryHardNegativeProcessing(
        landmarkId: String,
        batchId: String,
        negativeId: String,
    ): BusinessHardNegativeCompleteResponse
}

sealed class BusinessMediaUploadTarget {
    data class Put(val url: String) : BusinessMediaUploadTarget()
    data class Post(val postData: S3PresignedPost) : BusinessMediaUploadTarget()
}

class BusinessMediaUploadTargetDeserializer : JsonDeserializer<BusinessMediaUploadTarget> {
    override fun deserialize(json: JsonElement, typeOfT: Type, context: JsonDeserializationContext): BusinessMediaUploadTarget {
        return if (json.isJsonPrimitive) {
            BusinessMediaUploadTarget.Put(json.asString)
        } else {
            val postData = context.deserialize<S3PresignedPost>(json, S3PresignedPost::class.java)
            BusinessMediaUploadTarget.Post(postData)
        }
    }
}

class BusinessLandmarkService internal constructor(
    private val tokenProvider: IdTokenProvider,
    private val httpClient: BusinessHttpClient,
    private val gson: Gson,
) : BusinessLandmarkDataSource, HardNegativeRetryDataSource {

    constructor() : this(
        AmplifyCognitoIdTokenProvider(),
        UrlConnectionBusinessHttpClient(),
        GsonBuilder()
            .registerTypeAdapter(BusinessMediaUploadTarget::class.java, BusinessMediaUploadTargetDeserializer())
            .create()
    )

    internal constructor(
        tokenProvider: IdTokenProvider,
        httpClient: BusinessHttpClient,
    ) : this(
        tokenProvider,
        httpClient,
        GsonBuilder()
            .registerTypeAdapter(BusinessMediaUploadTarget::class.java, BusinessMediaUploadTargetDeserializer())
            .create()
    )

    override suspend fun fetchBusinessLandmarks(): BusinessLandmarkListResponse =
        requestJson(
            method = "GET",
            url = "$LOOKSEE_API_BASE_URL/business/landmarks",
            responseType = BusinessLandmarkListResponse::class.java,
        )

    suspend fun updateDisplayName(landmarkId: String, displayName: String): BusinessLandmark =
        patchBusinessLandmark(
            landmarkId,
            BusinessLandmarkPatchBody(displayName = displayName)
        )

    suspend fun updateLocation(landmarkId: String, latitude: Double, longitude: Double, isVisibleOnMap: Boolean? = null): BusinessLandmark =
        patchBusinessLandmark(
            landmarkId,
            BusinessLandmarkPatchBody(latitude = latitude, longitude = longitude, isVisibleOnMap = isVisibleOnMap)
        )

    suspend fun updateShortDescription(landmarkId: String, shortDescription: String): BusinessLandmark = patchBusinessLandmark(
        landmarkId, BusinessLandmarkPatchBody(shortDescription = shortDescription),
    )

    suspend fun updateLandmarkSettings(
        landmarkId: String,
        isActive: Boolean? = null,
        isVisibleOnMap: Boolean? = null,
        promotionEnabled: Boolean? = null
    ): BusinessLandmark = patchBusinessLandmark(
        landmarkId,
        BusinessLandmarkPatchBody(
            isActive = isActive,
            isVisibleOnMap = isVisibleOnMap,
            promotionEnabled = promotionEnabled
        ),
    )

    suspend fun updateWebsiteUrl(landmarkId: String, websiteUrl: String): BusinessLandmark = patchBusinessLandmark(
        landmarkId, BusinessLandmarkPatchBody(websiteUrl = websiteUrl),
    )

    suspend fun updateThumbnailUrl(landmarkId: String, thumbnailUrl: String): BusinessLandmark = patchBusinessLandmark(
        landmarkId, BusinessLandmarkPatchBody(thumbnailUrl = thumbnailUrl),
    )

    suspend fun uploadLandmarkThumbnail(
        userId: String,
        jpegData: ByteArray,
        contentType: String = "image/jpeg",
    ): String {
        val init = requestJson(
            method = "POST",
            url = "$LOOKSEE_API_BASE_URL/checkout",
            body = ThumbnailImageUploadInitBody(
                userId = userId,
                contentType = contentType,
            ),
            responseType = ThumbnailImageUploadInitResponse::class.java,
        )

        val uploadTarget = init.uploadUrl ?: throw BusinessLandmarkServiceError.InvalidUploadUrl
        val finalUrl = normalizeLookSeeMediaUrl(init.finalImageUrl)
            ?: throw BusinessLandmarkServiceError.InvalidResponse

        uploadToPresignedUrl(
            uploadTarget = uploadTarget,
            contentType = contentType,
            filename = "thumbnail.jpg",
            data = jpegData,
        )
        return finalUrl
    }

    override suspend fun dismissDuplicateWarning(landmarkId: String): BusinessLandmark =
        patchBusinessLandmark(
            landmarkId,
            BusinessLandmarkPatchBody(duplicateWarningDismissed = true),
        )

    suspend fun submitLandmarkAppeal(
        landmarkId: String,
        message: String,
    ): BusinessLandmarkAppealResponse = requestJson(
        method = "POST",
        url = "${businessLandmarkUrl(landmarkId)}/appeal",
        body = BusinessLandmarkAppealRequest(message = message),
        responseType = BusinessLandmarkAppealResponse::class.java,
    )

    suspend fun deleteLandmark(landmarkId: String, confirmation: String): BusinessLandmarkDeleteResponse = requestJson(
        method = "DELETE",
        url = businessLandmarkUrl(landmarkId),
        body = BusinessLandmarkDeleteBody(confirmation),
        responseType = BusinessLandmarkDeleteResponse::class.java,
    )

    suspend fun uploadBusinessMedia(
        landmarkId: String,
        datasetRole: BusinessDatasetRole,
        mediaKind: BusinessMediaKind,
        filename: String,
        contentType: String,
        data: ByteArray,
    ): BusinessMediaUploadCompleteResponse = when (datasetRole) {
        BusinessDatasetRole.POSITIVE -> uploadPositiveBusinessMedia(
            landmarkId = landmarkId,
            datasetRole = datasetRole,
            mediaKind = mediaKind,
            filename = filename,
            contentType = contentType,
            data = data
        )
        BusinessDatasetRole.HARD_NEGATIVE -> uploadHardNegativeMedia(
            landmarkId = landmarkId,
            filename = filename,
            contentType = contentType,
            data = data
        )
    }

    suspend fun uploadGlobalNegativeVideo(file: java.io.File): BusinessMediaUploadCompleteResponse {
        val bytes = withContext(Dispatchers.IO) { file.readBytes() }
        val contentType = if (file.extension.equals("mov", ignoreCase = true)) "video/quicktime" else "video/mp4"

        Log.d("LookSee_Debug_Upload", "[GLOBAL NEGATIVE] Initiating network request for: ${file.name}")
        val init = requestJson(
            method = "POST",
            url = "$LOOKSEE_API_BASE_URL/submissions/init",
            body = GlobalNegativeInitBody(filename = file.name, contentType = contentType),
            responseType = BusinessMediaUploadInitResponse::class.java
        )

        Log.d("LookSee_Debug_Upload", "[GLOBAL NEGATIVE] Got Presigned URL. Uploading payload to S3...")
        uploadToPresignedUrl(init.uploadUrl, contentType, file.name, bytes)

        Log.d("LookSee_Debug_Upload", "[GLOBAL NEGATIVE] S3 Upload Complete. Finalizing submission...")
        return requestJson(
            method = "POST",
            url = "$LOOKSEE_API_BASE_URL/submissions/complete",
            body = GlobalNegativeCompleteBody(submissionId = init.submissionId, s3Key = init.s3Key),
            responseType = BusinessMediaUploadCompleteResponse::class.java
        )
    }

    private suspend fun patchBusinessLandmark(landmarkId: String, body: BusinessLandmarkPatchBody): BusinessLandmark = requestJson(
        method = "PATCH",
        url = businessLandmarkUrl(landmarkId),
        body = body,
        responseType = BusinessLandmarkUpdateResponse::class.java,
    ).item

    private suspend fun uploadPositiveBusinessMedia(
        landmarkId: String,
        datasetRole: BusinessDatasetRole,
        mediaKind: BusinessMediaKind,
        filename: String,
        contentType: String,
        data: ByteArray,
    ): BusinessMediaUploadCompleteResponse {
        Log.d("LookSee_Debug_Upload", "Initiating POSITIVE upload for $filename")
        val init = requestJson(
            method = "POST",
            url = "${businessLandmarkUrl(landmarkId)}/uploads/init",
            body = PositiveUploadInitBody(
                mediaKind = mediaKind.wireValue,
                datasetRole = datasetRole.wireValue,
                filename = filename,
                contentType = contentType
            ),
            responseType = BusinessMediaUploadInitResponse::class.java,
        )

        Log.d("LookSee_Debug_Upload", "Got Presigned URL. Uploading payload to S3...")
        uploadToPresignedUrl(init.uploadUrl, contentType, filename, data)

        Log.d("LookSee_Debug_Upload", "S3 Upload Complete. Finalizing submission...")
        return requestJson(
            method = "POST",
            url = "${businessLandmarkUrl(landmarkId)}/uploads/complete",
            body = PositiveUploadCompleteBody(init.submissionId, init.s3Key),
            responseType = BusinessMediaUploadCompleteResponse::class.java,
        )
    }

    private suspend fun uploadHardNegativeMedia(
        landmarkId: String,
        filename: String,
        contentType: String,
        data: ByteArray,
    ): BusinessMediaUploadCompleteResponse {
        Log.d("LookSee_Debug_Upload", "Initiating NEGATIVE upload for $filename")

        val endpoint = "$LOOKSEE_API_BASE_URL/landmarks/${encodedPathSegment(landmarkId)}/hard-negatives"

        val init = requestJson(
            method = "POST",
            url = "$endpoint/init",
            body = BusinessHardNegativeInitBody(listOf(BusinessHardNegativeFileBody(filename, contentType))),
            responseType = BusinessHardNegativeInitResponse::class.java,
        )

        val uploadTarget = init.uploads.firstOrNull() ?: throw BusinessLandmarkServiceError.NoHardNegativeUploadTarget

        Log.d("LookSee_Debug_Upload", "Got Presigned URL for Negative. Uploading payload to S3...")
        uploadToPresignedUrl(uploadTarget.uploadUrl, uploadTarget.contentType, filename, data)

        Log.d("LookSee_Debug_Upload", "S3 Negative Upload Complete. Finalizing submission...")
        val completed = requestJson(
            method = "POST",
            url = "$endpoint/complete",
            body = BusinessHardNegativeCompleteBody(batchId = init.batchId, negativeIds = listOf(uploadTarget.negativeId)),
            responseType = BusinessHardNegativeCompleteResponse::class.java,
        )
        return BusinessMediaUploadCompleteResponse(
            ok = completed.failedCount == 0,
            submissionId = uploadTarget.negativeId,
            status = if (completed.failedCount == 0) { completed.processed?.firstOrNull()?.status ?: "PROCESSING" } else { "FAILED" },
            datasetRole = BusinessDatasetRole.HARD_NEGATIVE.wireValue,
            landmarkId = landmarkId,
            s3Key = uploadTarget.sourceKey,
        )
    }

    override suspend fun retryHardNegativeProcessing(landmarkId: String, batchId: String, negativeId: String): BusinessHardNegativeCompleteResponse {
        val endpoint = "$LOOKSEE_API_BASE_URL/landmarks/${encodedPathSegment(landmarkId)}/hard-negatives/complete"
        val response = requestJson(
            method = "POST",
            url = endpoint,
            body = BusinessHardNegativeCompleteBody(batchId = batchId, negativeIds = listOf(negativeId), forceRetry = true),
            responseType = BusinessHardNegativeCompleteResponse::class.java,
        )
        if (response.failedCount != 0 || response.processedCount != 1) {
            throw BusinessLandmarkServiceError.HardNegativeRetryFailed
        }
        return response
    }

    private suspend fun uploadToPresignedUrl(
        uploadTarget: BusinessMediaUploadTarget,
        contentType: String,
        filename: String,
        data: ByteArray,
    ) {
        when (uploadTarget) {
            is BusinessMediaUploadTarget.Put -> {
                val response = httpClient.execute(
                    BusinessHttpRequest(
                        method = "PUT",
                        url = uploadTarget.url,
                        contentType = contentType,
                        accept = null,
                        timeoutMillis = MEDIA_UPLOAD_TIMEOUT_MILLIS,
                        body = data
                    )
                )
                if (response.statusCode !in 200..299) {
                    Log.e("LookSee_Debug_Upload", "❌ S3 PUT FAILED! HTTP ${response.statusCode}: ${response.bodyText}")
                    throw LookSeeFailure.http(response.statusCode, "", "Send media", "UPL-SEND", response.headers)
                } else {
                    Log.d("LookSee_Debug_Upload", "✅ S3 PUT SUCCESS! HTTP ${response.statusCode}")
                }
            }
            is BusinessMediaUploadTarget.Post -> {
                val uploadUrl = uploadTarget.postData
                val boundary = "Boundary-${java.util.UUID.randomUUID()}"
                val multipartContentType = "multipart/form-data; boundary=$boundary"

                val bodyStream = java.io.ByteArrayOutputStream()

                for ((key, value) in uploadUrl.fields) {
                    bodyStream.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                    bodyStream.write("Content-Disposition: form-data; name=\"$key\"\r\n\r\n".toByteArray(Charsets.UTF_8))
                    bodyStream.write("$value\r\n".toByteArray(Charsets.UTF_8))
                }

                bodyStream.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                bodyStream.write("Content-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n".toByteArray(Charsets.UTF_8))
                bodyStream.write("Content-Type: $contentType\r\n\r\n".toByteArray(Charsets.UTF_8))
                bodyStream.write(data)
                bodyStream.write("\r\n".toByteArray(Charsets.UTF_8))
                bodyStream.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))

                val finalBytes = bodyStream.toByteArray()
                Log.d("LookSee_Debug_Upload", "Executing S3 POST to ${uploadUrl.url}. Payload size: ${finalBytes.size} bytes.")

                val response = httpClient.execute(
                    BusinessHttpRequest(
                        method = "POST",
                        url = uploadUrl.url,
                        contentType = multipartContentType,
                        accept = null,
                        timeoutMillis = MEDIA_UPLOAD_TIMEOUT_MILLIS,
                        body = finalBytes
                    )
                )

                if (response.statusCode !in 200..299) {
                    Log.e("LookSee_Debug_Upload", "❌ S3 POST FAILED! HTTP ${response.statusCode}: ${response.bodyText}")
                    throw LookSeeFailure.http(response.statusCode, "", "Send media", "UPL-SEND", response.headers)
                } else {
                    Log.d("LookSee_Debug_Upload", "✅ S3 POST SUCCESS! HTTP ${response.statusCode}")
                }
            }
        }
    }

    private suspend fun <T> requestJson(
        method: String,
        url: String,
        body: Any? = null,
        responseType: Class<T>,
    ): T {
        val token = try {
            tokenProvider.idToken()
        } catch (_: BusinessAuthenticationError.NotSignedIn) {
            throw BusinessLandmarkServiceError.NotSignedIn
        } catch (_: BusinessAuthenticationError.TokensUnavailable) {
            throw BusinessLandmarkServiceError.TokensUnavailable
        }
        val response = httpClient.execute(
            BusinessHttpRequest(
                method = method,
                url = url,
                authorization = "Bearer $token",
                body = body?.let { gson.toJson(it).toByteArray(Charsets.UTF_8) },
                contentType = body?.let { "application/json" },
            ),
        )

        if (response.statusCode !in 200..299) {
            Log.e("LookSee_Debug_Network", "❌ API ERROR ($method $url) - HTTP ${response.statusCode}: ${response.bodyText}")
        }

        validate(response)
        return try {
            gson.fromJson(response.bodyText, responseType)
                ?: throw BusinessLandmarkServiceError.InvalidResponse
        } catch (error: BusinessLandmarkServiceError) {
            throw error
        } catch (e: Exception) {
            Log.e("LookSee_Debug_Network", "Gson parse error: ${e.localizedMessage}", e)
            throw BusinessLandmarkServiceError.InvalidResponse
        }
    }

    private fun validate(response: BusinessHttpResponse) {
        if (response.statusCode !in 200..299) {
            throw BusinessLandmarkServiceError.BadStatus(
                response.statusCode,
                response.bodyText,
                response.headers,
            )
        }
    }

    private fun businessLandmarkUrl(landmarkId: String): String =
        "$LOOKSEE_API_BASE_URL/business/landmarks/${encodedPathSegment(landmarkId)}"

    private data class PositiveUploadInitBody(
        val mediaKind: String,
        val datasetRole: String,
        val filename: String,
        val contentType: String,
    )

    private data class PositiveUploadCompleteBody(val submissionId: String, val s3Key: String)

    private data class BusinessLandmarkPatchBody(
        val displayName: String? = null,
        val shortDescription: String? = null,
        val websiteUrl: String? = null,
        val thumbnailUrl: String? = null,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val isActive: Boolean? = null,
        val isVisibleOnMap: Boolean? = null,
        val promotionEnabled: Boolean? = null,
        val duplicateWarningDismissed: Boolean? = null,
    )

    private data class ThumbnailImageUploadInitBody(
        val purchaseType: String = "init_image_upload",
        val userId: String,
        val role: String = "landmark_thumbnail",
        val contentType: String = "image/jpeg",
    )

    private data class ThumbnailImageUploadInitResponse(
        val uploadUrl: BusinessMediaUploadTarget? = null,
        val finalImageUrl: String? = null,
    )

    private data class BusinessLandmarkDeleteBody(val confirmation: String)

    private data class BusinessHardNegativeFileBody(
        val filename: String,
        val contentType: String,
    )

    private data class BusinessHardNegativeInitBody(
        val files: List<BusinessHardNegativeFileBody>,
    )

    private data class BusinessHardNegativeCompleteBody(
        val batchId: String,
        val negativeIds: List<String>,
        val forceRetry: Boolean? = null,
    )

    private data class GlobalNegativeInitBody(
        val filename: String,
        val mediaKind: String = "video",
        val contentType: String,
        val datasetRole: String = "global_negative",
        val label: String = "Global Negative Admin"
    )

    private data class GlobalNegativeCompleteBody(
        val submissionId: String,
        val s3Key: String,
        val datasetRole: String = "global_negative"
    )

    private companion object {
        const val MEDIA_UPLOAD_TIMEOUT_MILLIS = 900_000
    }
}

data class BusinessLandmarkListResponse(val items: List<BusinessLandmark> = emptyList(), val count: Int = 0)
data class BusinessLandmarkUpdateResponse(val ok: Boolean = false, val item: BusinessLandmark = BusinessLandmark())
data class BusinessLandmarkDeleteResponse(val ok: Boolean = false, val message: String? = null, val landmarkId: String = "", val status: String? = null)

data class BusinessLandmarkAppealRequest(val message: String)

data class BusinessLandmarkAppealResponse(
    val ok: Boolean = false,
    val landmarkId: String = "",
    val status: String? = null,
    val appealStatus: String? = null,
    val ticketId: String? = null,
    val tokenHoldStatus: String? = null,
    val message: String? = null,
)

data class BusinessLandmark(
    val landmarkId: String = "",
    val label: String = "",
    val displayName: String? = null,
    val shortDescription: String? = null,
    val websiteUrl: String? = null,
    val thumbnailUrl: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val promotion: String? = null,
    val promotionEnabled: Boolean? = null,
    val isActive: Boolean? = null,
    val isVisibleOnMap: Boolean? = null,
    val isTrained: Boolean? = null,
    val userEmail: String? = null,
    val ownerUserId: String? = null,
    val createdByUserId: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val ownershipUpdatedAt: String? = null,
    val status: String? = null,
    val cleanFrameCount: Int? = null,
    val requiredFrames: Int? = null,
    val secondsNeeded: Int? = null,
    val rejectionReason: String? = null,
    val rejectionCategory: String? = null,
    val rejectedAt: Long? = null,
    val appealStatus: String? = null,
    val appealMessage: String? = null,
    val appealTicketId: String? = null,
    val appealSubmittedAt: Long? = null,
    val tokenHoldStatus: String? = null,
    val altitude: Double? = null,
    val duplicateWarningLandmarkId: String? = null,
    val duplicateWarningLabel: String? = null,
    val duplicateWarningDismissed: Boolean? = null,
    val duplicateWarningAt: Long? = null,
) {
    val id: String get() = landmarkId
    val resolvedThumbnailUrl: String? get() = normalizeLookSeeMediaUrl(thumbnailUrl)
    val effectiveDisplayName: String get() {
        val preferred = displayName?.trim() ?: ""
        if (preferred.isNotEmpty()) return preferred
        val fallback = label.trim()
        return fallback.ifEmpty { "Untitled Landmark" }
    }
    val displayDescription: String get() = shortDescription?.trim()?.takeIf(String::isNotEmpty) ?: "No description available."
    val isRejected: Boolean get() = status?.trim()?.uppercase() == "REJECTED"
    val isAppealPending: Boolean get() = status?.trim()?.uppercase() == "APPEAL_PENDING"
    val isModerationLocked: Boolean get() = isRejected || isAppealPending
    val hasExhaustedAppeal: Boolean get() = appealStatus?.trim()?.uppercase() == "DENIED"
    val isAlreadyTrained: Boolean get() {
        if (isTrained == true) return true
        val normalized = status?.trim()?.uppercase() ?: ""
        return normalized == "ACTIVE" || normalized == "INACTIVE"
    }
    val hasActiveDuplicateWarning: Boolean get() {
        if (duplicateWarningDismissed == true) return false
        val matchedName = duplicateWarningLabel?.trim() ?: ""
        val matchedId = duplicateWarningLandmarkId?.trim() ?: ""
        return matchedName.isNotEmpty() || matchedId.isNotEmpty()
    }
    val duplicateWarningDisplayLabel: String get() {
        val matchedName = duplicateWarningLabel?.trim() ?: ""
        return matchedName.ifEmpty { "an existing landmark" }
    }
    val displayStatus: String get() = when (status) {
        "REJECTED" -> "Rejected"
        "APPEAL_PENDING" -> "Under Review"
        "NEEDS_MORE_MEDIA" -> "Action Needed"
        "PREPARING_DATA" -> "Preparing Data"
        "PENDING_TRAINING" -> "Waiting for Training"
        "TRAINING", "TRAINING_MODEL" -> "In Training"
        "OPTIMIZING_MODEL" -> "Optimizing for Android"
        else -> if (isActive == false) "Inactive" else "Active"
    }
    val isProcessing: Boolean get() = status == "PREPARING_DATA" || status == "PENDING_TRAINING" || status == "TRAINING" || status == "TRAINING_MODEL" || status == "OPTIMIZING_MODEL"
}

data class BusinessPromotionListResponse(val items: List<BusinessPromotion> = emptyList(), val count: Int = 0)
data class BusinessPromotionMutationResponse(val ok: Boolean = false, val item: BusinessPromotion = BusinessPromotion())
data class BusinessPromotionDeleteResponse(val ok: Boolean = false, val promotionId: String = "", val message: String? = null)
data class BusinessPromotion(
    val promotionId: String = "", val userEmail: String = "", val ownerUserId: String = "", val landmarkId: String = "",
    val landmarkLabel: String = "", val name: String = "", val description: String = "", val imageUrl: String = "",
    val startDate: String = "", val endDate: String = "", val enabled: Boolean = false, val createdAt: Long? = null, val updatedAt: Long? = null,
) { val id: String get() = promotionId }

enum class BusinessDatasetRole(val wireValue: String, val displayName: String, val successMessage: String, val filenameComponent: String) {
    POSITIVE("positive", "Positive Media", "Positive media uploaded successfully.", "positive"),
    HARD_NEGATIVE("hard-negative", "Negative Examples", "Negative example uploaded successfully.", "hard_negative"),
}

enum class BusinessMediaKind(val wireValue: String) { PHOTO("photo"), VIDEO("video") }

data class BusinessMediaUploadInitResponse(val submissionId: String = "", val uploadUrl: BusinessMediaUploadTarget, val s3Key: String = "", val bucket: String? = null, val datasetRole: String = "", val mediaKind: String = "", val landmarkId: String = "")
data class BusinessMediaUploadCompleteResponse(val ok: Boolean = false, val submissionId: String = "", val status: String? = null, val datasetRole: String? = null, val mediaKind: String? = null, val landmarkId: String? = null, val s3Key: String? = null)
internal data class BusinessHardNegativeInitResponse(val message: String? = null, val batchId: String = "", val landmarkId: String = "", val landmarkLabel: String? = null, val landmarkFolder: String? = null, val expiresInSeconds: Int? = null, val uploads: List<BusinessHardNegativeUploadTarget> = emptyList())
internal data class BusinessHardNegativeUploadTarget(val negativeId: String = "", val uploadUrl: BusinessMediaUploadTarget, val sourceBucket: String? = null, val sourceKey: String = "", val contentType: String = "")
data class BusinessHardNegativeCompleteResponse(val message: String? = null, val landmarkId: String = "", val batchId: String = "", val processedCount: Int = 0, val failedCount: Int = 0, val processed: List<BusinessHardNegativeProcessedItem>? = null)
data class BusinessHardNegativeProcessedItem(val negativeId: String = "", val status: String = "")

sealed class BusinessPromotionEditorContext {
    abstract val navigationTitle: String
    abstract val saveButtonTitle: String
    abstract val existingPromotion: BusinessPromotion?
    data class Create(override val navigationTitle: String = "Add Promotion", override val saveButtonTitle: String = "Create", override val existingPromotion: BusinessPromotion? = null) : BusinessPromotionEditorContext()
    data class Edit(val promotion: BusinessPromotion, override val navigationTitle: String = "Edit Promotion", override val saveButtonTitle: String = "Save", override val existingPromotion: BusinessPromotion? = promotion) : BusinessPromotionEditorContext()
}

internal const val LOOKSEE_API_BASE_URL = "https://d11vl3v9w133rh.cloudfront.net"
internal const val LOOKSEE_MEDIA_CDN_BASE_URL = "https://d1fjsmhmay9z6x.cloudfront.net"

fun normalizeLookSeeMediaUrl(rawUrl: String?): String? {
    val trimmed = rawUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
        return trimmed
            .replace("looksee-app-uploads.s3.us-east-1.amazonaws.com", "d1fjsmhmay9z6x.cloudfront.net")
            .replace("looksee-app-uploads.s3.amazonaws.com", "d1fjsmhmay9z6x.cloudfront.net")
    }
    if (trimmed.startsWith("s3://", ignoreCase = true)) {
        val withoutScheme = trimmed.removePrefix("s3://")
        val slashIndex = withoutScheme.indexOf('/')
        if (slashIndex in 1 until withoutScheme.length - 1) {
            val key = withoutScheme.substring(slashIndex + 1).trimStart('/')
            return "$LOOKSEE_MEDIA_CDN_BASE_URL/$key"
        }
        return null
    }
    val cleanedKey = trimmed.trimStart('/')
    return "$LOOKSEE_MEDIA_CDN_BASE_URL/$cleanedKey"
}

sealed class BusinessAuthenticationError(message: String) : Exception(message) {
    data object NotSignedIn : BusinessAuthenticationError("You must be signed in to use this feature.")
    data object TokensUnavailable : BusinessAuthenticationError("Cognito tokens were unavailable.")
}

fun interface IdTokenProvider { suspend fun idToken(): String }
class AmplifyCognitoIdTokenProvider : IdTokenProvider {
    override suspend fun idToken(): String {
        val session = Amplify.Auth.fetchAuthSession() as? AWSCognitoAuthSession ?: throw BusinessAuthenticationError.TokensUnavailable
        if (!session.isSignedIn) throw BusinessAuthenticationError.NotSignedIn
        return session.userPoolTokensResult.value?.idToken?.takeIf(String::isNotBlank) ?: throw BusinessAuthenticationError.TokensUnavailable
    }
}

internal data class BusinessHttpRequest(
    val method: String,
    val url: String,
    val authorization: String? = null,
    val body: ByteArray? = null,
    val fileBody: java.io.File? = null,
    val contentType: String? = null,
    val accept: String? = "application/json",
    val timeoutMillis: Int = 30_000,
    val headers: Map<String, String>? = null
)

internal data class BusinessHttpResponse(val statusCode: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap()) { val bodyText: String get() = body.toString(Charsets.UTF_8) }

internal fun interface BusinessHttpClient { suspend fun execute(request: BusinessHttpRequest): BusinessHttpResponse }

internal class UrlConnectionBusinessHttpClient : BusinessHttpClient {
    override suspend fun execute(request: BusinessHttpRequest): BusinessHttpResponse =
        withContext(Dispatchers.IO) {
            val securityHeaders = if (request.url.startsWith(LOOKSEE_API_BASE_URL) && request.fileBody == null) {
                AppAttestService.buildSecurityHeaders(request.body ?: ByteArray(0))
            } else {
                emptyMap()
            }

            val connection = (URL(request.url).openConnection() as? HttpURLConnection) ?: error("The URL did not create an HTTP connection.")
            try {
                connection.requestMethod = request.method
                connection.connectTimeout = request.timeoutMillis
                connection.readTimeout = request.timeoutMillis
                connection.instanceFollowRedirects = true

                request.accept?.let { connection.setRequestProperty("Accept", it) }
                request.authorization?.let { connection.setRequestProperty("Authorization", it) }
                request.contentType?.let { connection.setRequestProperty("Content-Type", it) }

                securityHeaders.forEach { (key, value) ->
                    connection.setRequestProperty(key, value)
                }

                request.headers?.forEach { (key, value) ->
                    connection.setRequestProperty(key, value)
                }

                if (request.fileBody != null) {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(request.fileBody.length())
                    connection.outputStream.use { out ->
                        request.fileBody.inputStream().use { it.copyTo(out) }
                    }
                } else if (request.body != null) {
                    connection.doOutput = true
                    connection.outputStream.use { it.write(request.body) }
                }

                val status = connection.responseCode
                val stream = if (status in 200..299) { connection.inputStream } else { connection.errorStream }

                val responseHeaders = connection.headerFields
                    .filterKeys { it != null }
                    .mapValues { (_, values) -> values.firstOrNull().orEmpty() }
                BusinessHttpResponse(statusCode = status, body = stream?.use { it.readBytes() } ?: ByteArray(0), headers = responseHeaders)
            } finally {
                // Keep stream open for OS connection pooling
            }
        }
}

fun urlWithQuery(baseUrl: String, parameters: Map<String, String>): String {
    val query = parameters.entries.joinToString("&") { (name, value) ->
        "${encodedQueryComponent(name)}=${encodedQueryComponent(value)}"
    }
    return URI.create("$baseUrl?$query").toASCIIString()
}

fun encodedQueryComponent(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
fun encodedPathSegment(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")