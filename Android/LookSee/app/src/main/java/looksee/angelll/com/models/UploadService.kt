package looksee.angelll.com.models

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import looksee.angelll.com.uifiles.VideoMergeError
import looksee.angelll.com.uifiles.VideoMerger
import org.json.JSONObject

enum class PositiveUploadStage {
    IDLE,
    VALIDATING,
    PREPARING_UPLOAD,
    UPLOADING_MEDIA,
    FINALIZING,
    COMPLETE,
    FAILED,
}

sealed class PositiveUploadError(message: String) : Exception(message) {
    data object UploadAlreadyInProgress :
        PositiveUploadError("An upload is already in progress.")

    data object MissingLabel :
        PositiveUploadError("Please enter a landmark label before uploading.")

    data object MissingUserEmail :
        PositiveUploadError("We could not verify your account. Please sign in again and retry.")

    data object NotSignedIn :
        PositiveUploadError("You must be signed in before uploading.")

    data object TokensUnavailable :
        PositiveUploadError(
            "We could not access your secure login token. " +
                    "Please sign out, sign back in, and try again.",
        )

    data object NoMediaSelected :
        PositiveUploadError(
            "Please record one or more videos (totaling at least 30 seconds) " +
                    "or take one landmark photo.",
        )

    data object MultipleMediaSelected :
        PositiveUploadError("Please select either video(s) or a photo, not both.")

    data object InvalidUrl :
        PositiveUploadError("The server returned an invalid upload link. Please try again.")

    data object InvalidResponse :
        PositiveUploadError("The server returned an unexpected response. Please try again.")

    data object MissingImageData :
        PositiveUploadError("The selected photo could not be prepared for upload.")

    data class BadStatus(val code: Int, val responseBody: String) :
        PositiveUploadError(messageForStatus(code, responseBody))

    companion object {
        fun messageForStatus(code: Int, body: String = ""): String = when {
            code == 401 || code == 403 ->
                if (body.isNotBlank()) "Backend Error ($code): $body"
                else "Your session is no longer authorized. Please sign in again."
            code == 404 -> "The upload service could not find the requested resource."
            code == 408 -> "The upload request timed out. Please try again."
            code == 413 -> "The selected media file is too large to upload."
            code == 429 ->
                "Too many upload attempts were made. Please wait a moment and try again."
            code >= 500 ->
                "The LookSee service is temporarily unavailable. Please try again shortly."
            else -> "The upload could not be completed. Server error $code."
        }
    }
}

object LandmarkThumbnailProcessor {
    private const val MAX_DIMENSION_PX = 720
    private const val JPEG_QUALITY = 82

    suspend fun extractVideoFrameZeroThumbnail(videoFile: File): ByteArray? =
        withContext(Dispatchers.IO) {
            if (!videoFile.isFile) return@withContext null
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(videoFile.absolutePath)
                val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L)
                    ?: return@withContext null
                try {
                    encodeResizedJpeg(frame)
                } finally {
                    frame.recycle()
                }
            } catch (e: Exception) {
                Log.w("LookSee_Thumbnail", "Failed to extract video frame 0: ${e.message}")
                null
            } finally {
                runCatching { retriever.release() }
            }
        }

    suspend fun prepareJpegThumbnail(context: Context, uri: Uri): ByteArray? =
        withContext(Dispatchers.IO) {
            val rawBytes = try {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: Exception) {
                Log.w("LookSee_Thumbnail", "Failed to read image URI: ${e.message}")
                null
            } ?: return@withContext null
            prepareJpegThumbnail(rawBytes)
        }

    suspend fun prepareJpegThumbnail(imageBytes: ByteArray): ByteArray? =
        withContext(Dispatchers.IO) {
            if (imageBytes.isEmpty()) return@withContext null
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

                var sampleSize = 1
                var width = bounds.outWidth
                var height = bounds.outHeight
                while (max(width / 2, height / 2) >= MAX_DIMENSION_PX) {
                    sampleSize *= 2
                    width /= 2
                    height /= 2
                }

                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                }
                val decoded = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOptions)
                    ?: return@withContext null

                val orientation = runCatching {
                    ExifInterface(ByteArrayInputStream(imageBytes)).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

                val oriented = applyExifOrientation(decoded, orientation)
                if (oriented !== decoded) decoded.recycle()

                try {
                    encodeResizedJpeg(oriented)
                } finally {
                    oriented.recycle()
                }
            } catch (e: Exception) {
                Log.w("LookSee_Thumbnail", "Failed to prepare JPEG thumbnail: ${e.message}")
                null
            }
        }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun encodeResizedJpeg(source: Bitmap): ByteArray {
        val longestSide = max(source.width, source.height)
        val bitmapToEncode = if (longestSide > MAX_DIMENSION_PX) {
            val scale = MAX_DIMENSION_PX.toFloat() / longestSide.toFloat()
            val targetWidth = (source.width * scale).roundToInt().coerceAtLeast(1)
            val targetHeight = (source.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
        } else {
            source
        }

        return try {
            ByteArrayOutputStream().use { out ->
                bitmapToEncode.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.toByteArray()
            }
        } finally {
            if (bitmapToEncode !== source) {
                bitmapToEncode.recycle()
            }
        }
    }
}

class UploadService(
    val context: Context,
    val httpClient: UploadHttpClient,
    val gson: Gson,
) {
    constructor(context: Context) : this(
        context = context,
        httpClient = UrlConnectionUploadHttpClient(),
        gson = defaultUploadGson(),
    )

    internal constructor(
        context: Context,
        httpClient: UploadHttpClient,
    ) : this(context, httpClient, defaultUploadGson())

    private val uploadGuard = AtomicBoolean(false)

    private val _status = MutableStateFlow("Ready to upload")
    val status: StateFlow<String> = _status.asStateFlow()

    private val _detail = MutableStateFlow("Your landmark media has not been uploaded yet.")
    val detail: StateFlow<String> = _detail.asStateFlow()

    private val _progress = MutableStateFlow(0.0)
    val progress: StateFlow<Double> = _progress.asStateFlow()

    private val _isUploading = MutableStateFlow(false)
    val isUploading: StateFlow<Boolean> = _isUploading.asStateFlow()

    private val _stage = MutableStateFlow(PositiveUploadStage.IDLE)
    val stage: StateFlow<PositiveUploadStage> = _stage.asStateFlow()

    suspend fun upload(
        userEmail: String,
        idToken: String,
        label: String,
        landmarkId: String? = null,
        landmarkLabel: String? = null,
        shortDescription: String?,
        userDescription: String?,
        latitude: Double?,
        longitude: Double?,
        horizontalAccuracy: Double?,
        videoFiles: List<File>,
        imageJpegData: ByteArray?,
        altitude: Double? = null,
        verticalAccuracy: Double? = null,
    ): PositiveSubmissionResult {
        if (!uploadGuard.compareAndSet(false, true)) {
            throw PositiveUploadError.UploadAlreadyInProgress
        }
        _isUploading.value = true

        try {
            updateStage(
                PositiveUploadStage.VALIDATING,
                0.05,
                "Checking your landmark details",
                "Making sure the required information and media are ready.",
            )

            val trimmedLabel = label.trim()
            if (trimmedLabel.isEmpty()) throw PositiveUploadError.MissingLabel

            val trimmedUserEmail = userEmail.trim()
            if (trimmedUserEmail.isEmpty()) throw PositiveUploadError.MissingUserEmail

            val hasVideo = videoFiles.isNotEmpty()
            val hasImage = imageJpegData != null
            if (!hasVideo && !hasImage) throw PositiveUploadError.NoMediaSelected
            if (hasVideo && hasImage) throw PositiveUploadError.MultipleMediaSelected

            val normalizedShortDescription = shortDescription.normalizedOptionalText()
            val normalizedUserDescription = userDescription.normalizedOptionalText()

            return if (imageJpegData != null) {
                uploadPhoto(
                    userEmail = trimmedUserEmail,
                    idToken = idToken,
                    label = trimmedLabel,
                    landmarkId = landmarkId,
                    landmarkLabel = landmarkLabel,
                    shortDescription = normalizedShortDescription,
                    userDescription = normalizedUserDescription,
                    latitude = latitude,
                    longitude = longitude,
                    horizontalAccuracy = horizontalAccuracy,
                    imageJpegData = imageJpegData,
                    altitude = altitude,
                    verticalAccuracy = verticalAccuracy,
                )
            } else {
                uploadVideo(
                    userEmail = trimmedUserEmail,
                    idToken = idToken,
                    label = trimmedLabel,
                    landmarkId = landmarkId,
                    landmarkLabel = landmarkLabel,
                    shortDescription = normalizedShortDescription,
                    userDescription = normalizedUserDescription,
                    latitude = latitude,
                    longitude = longitude,
                    horizontalAccuracy = horizontalAccuracy,
                    videoFiles = videoFiles,
                    altitude = altitude,
                    verticalAccuracy = verticalAccuracy,
                )
            }
        } catch (error: Throwable) {
            val failure = when (error) {
                is LookSeeFailure -> error
                is VideoMergeError -> LookSeeFailure("Prepare video", error.message.orEmpty(), "UPL-MERGE-VALIDATION")
                is PositiveUploadError -> LookSeeFailure("Check upload details", error.message.orEmpty(), "UPL-CHECK-VALIDATION")
                else -> LookSeeFailure.local(error, "Upload media", "UPL")
            }
            Log.e("LookSee_UploadService", "Upload failed: ${failure.message}", error)
            updateStage(
                PositiveUploadStage.FAILED,
                _progress.value,
                "Upload couldn’t be completed",
                failure.message ?: userFriendlyMessage(error),
            )
            throw failure
        } finally {
            _isUploading.value = false
            uploadGuard.set(false)
        }
    }

    fun reset() {
        if (_isUploading.value) return
        updateStage(
            PositiveUploadStage.IDLE,
            0.0,
            "Ready to upload",
            "Your landmark media has not been uploaded yet.",
        )
    }

    private suspend fun uploadPhoto(
        userEmail: String,
        idToken: String,
        label: String,
        landmarkId: String?,
        landmarkLabel: String?,
        shortDescription: String?,
        userDescription: String?,
        latitude: Double?,
        longitude: Double?,
        horizontalAccuracy: Double?,
        imageJpegData: ByteArray,
        altitude: Double? = null,
        verticalAccuracy: Double? = null,
    ): PositiveSubmissionResult {
        if (imageJpegData.isEmpty()) throw PositiveUploadError.MissingImageData

        val mediaKind = MediaKind.PHOTO
        val filename = "photo.jpg"
        val contentType = "image/jpeg"

        updateStage(
            PositiveUploadStage.PREPARING_UPLOAD,
            0.12,
            "Preparing a secure upload",
            "This should only take a moment.",
        )
        val initResponse = initSubmission(
            InitSubmissionRequest(
                userEmail = userEmail,
                label = label,
                landmarkId = landmarkId,
                mediaKind = mediaKind,
                filename = filename,
                contentType = contentType,
            ),
            idToken,
        )

        updateStage(
            PositiveUploadStage.UPLOADING_MEDIA,
            0.20,
            "Uploading your landmark photo",
            "Keep LookSee open while your photo is uploaded.",
        )
        validateS3Response(
            httpClient.postMultipartBytes(
                presignedPost = initResponse.uploadUrl,
                contentType = contentType,
                filename = "photo.jpg",
                bytes = imageJpegData,
                timeoutMillis = MEDIA_UPLOAD_TIMEOUT_MILLIS,
            ),
        )

        val uploadedThumbnailS3Key = uploadOptionalThumbnail(
            initResponse = initResponse,
            thumbnailBytesProvider = { LandmarkThumbnailProcessor.prepareJpegThumbnail(imageJpegData) },
        )

        val completeRequest = CompleteSubmissionRequest(
            submissionId = initResponse.submissionId,
            s3Key = initResponse.s3Key,
            userEmail = userEmail,
            label = label,
            landmarkId = landmarkId,
            landmarkLabel = landmarkLabel,
            mediaKind = mediaKind,
            shortDescription = shortDescription,
            userDescription = userDescription,
            latitude = latitude,
            longitude = longitude,
            horizontalAccuracy = horizontalAccuracy,
            thumbnailS3Key = uploadedThumbnailS3Key,
            altitude = altitude,
            verticalAccuracy = verticalAccuracy,
        )
        finalizeSubmission(completeRequest, idToken)

        updateStage(
            PositiveUploadStage.COMPLETE,
            1.0,
            "Landmark media uploaded",
            "Your positive landmark media was saved successfully.",
        )
        return PositiveSubmissionResult(
            submissionId = initResponse.submissionId,
            landmarkId = landmarkId,
            mediaKind = mediaKind,
            s3Key = initResponse.s3Key,
        )
    }

    private suspend fun uploadVideo(
        userEmail: String,
        idToken: String,
        label: String,
        landmarkId: String?,
        landmarkLabel: String?,
        shortDescription: String?,
        userDescription: String?,
        latitude: Double?,
        longitude: Double?,
        horizontalAccuracy: Double?,
        videoFiles: List<File>,
        altitude: Double? = null,
        verticalAccuracy: Double? = null,
    ): PositiveSubmissionResult {
        val mergedFile: File
        val deleteAfterUpload: Boolean

        if (videoFiles.size == 1 && videoFiles.first().length() <= 20L * 1024L * 1024L) {
            mergedFile = videoFiles.first()
            deleteAfterUpload = false
        } else {
            updateStage(
                PositiveUploadStage.PREPARING_UPLOAD,
                0.08,
                if (videoFiles.size == 1) "Optimizing your video" else "Combining your clips",
                if (videoFiles.size == 1) "Compressing your video for faster upload." else "Stitching ${videoFiles.size} clip(s) into one video.",
            )
            val mergedUri = VideoMerger.mergeAndValidate(
                context,
                videoFiles.map { Uri.fromFile(it) },
                MINIMUM_COMBINED_VIDEO_DURATION_SECONDS,
            )
            mergedFile = File(mergedUri.path!!)
            deleteAfterUpload = mergedFile.absolutePath != videoFiles.first().absolutePath
        }

        try {
            val descriptor = videoDescriptor(mergedFile)
            val mediaKind = MediaKind.VIDEO

            updateStage(
                PositiveUploadStage.PREPARING_UPLOAD,
                0.15,
                "Preparing a secure upload",
                "This should only take a moment.",
            )
            val initResponse = initSubmission(
                InitSubmissionRequest(
                    userEmail = userEmail,
                    label = label,
                    landmarkId = landmarkId,
                    mediaKind = mediaKind,
                    filename = descriptor.uploadFilename,
                    contentType = descriptor.contentType,
                ),
                idToken,
            )

            updateStage(
                PositiveUploadStage.UPLOADING_MEDIA,
                0.20,
                "Uploading your landmark video",
                "Videos can take a little longer. Keep LookSee open until the upload finishes.",
            )
            validateS3Response(
                httpClient.postMultipartFile(
                    presignedPost = initResponse.uploadUrl,
                    contentType = descriptor.contentType,
                    filename = descriptor.uploadFilename,
                    file = mergedFile,
                    timeoutMillis = MEDIA_UPLOAD_TIMEOUT_MILLIS,
                ),
            )

            val uploadedThumbnailS3Key = uploadOptionalThumbnail(
                initResponse = initResponse,
                thumbnailBytesProvider = {
                    LandmarkThumbnailProcessor.extractVideoFrameZeroThumbnail(mergedFile)
                },
            )

            val completeRequest = CompleteSubmissionRequest(
                submissionId = initResponse.submissionId,
                s3Key = initResponse.s3Key,
                userEmail = userEmail,
                label = label,
                landmarkId = landmarkId,
                landmarkLabel = landmarkLabel,
                mediaKind = mediaKind,
                shortDescription = shortDescription,
                userDescription = userDescription,
                latitude = latitude,
                longitude = longitude,
                horizontalAccuracy = horizontalAccuracy,
                thumbnailS3Key = uploadedThumbnailS3Key,
                altitude = altitude,
                verticalAccuracy = verticalAccuracy,
            )
            finalizeSubmission(completeRequest, idToken)

            updateStage(
                PositiveUploadStage.COMPLETE,
                1.0,
                "Landmark media uploaded",
                "Your combined video was saved successfully.",
            )
            return PositiveSubmissionResult(
                submissionId = initResponse.submissionId,
                landmarkId = landmarkId,
                mediaKind = mediaKind,
                s3Key = initResponse.s3Key,
            )
        } finally {
            if (deleteAfterUpload) mergedFile.delete()
        }
    }

    private suspend fun uploadOptionalThumbnail(
        initResponse: InitSubmissionResponse,
        thumbnailBytesProvider: suspend () -> ByteArray?,
    ): String? {
        val uploadTarget = initResponse.thumbnailUploadUrl ?: return null
        val thumbnailKey = initResponse.thumbnailS3Key?.trim().orEmpty()
        if (thumbnailKey.isEmpty()) return null

        return try {
            val thumbnailBytes = thumbnailBytesProvider()
            if (thumbnailBytes == null || thumbnailBytes.isEmpty()) {
                Log.w("LookSee_UploadService", "Thumbnail bytes unavailable; skipping auto-thumbnail.")
                return null
            }

            val response = when (uploadTarget) {
                is BusinessMediaUploadTarget.Put -> httpClient.putBytes(
                    url = uploadTarget.url,
                    contentType = "image/jpeg",
                    bytes = thumbnailBytes,
                    timeoutMillis = API_TIMEOUT_MILLIS,
                )
                is BusinessMediaUploadTarget.Post -> httpClient.postMultipartBytes(
                    presignedPost = uploadTarget.postData,
                    contentType = "image/jpeg",
                    filename = "thumbnail.jpg",
                    bytes = thumbnailBytes,
                    timeoutMillis = API_TIMEOUT_MILLIS,
                )
            }

            if (response.statusCode in 200..299) {
                Log.d("LookSee_UploadService", "Uploaded auto-thumbnail to $thumbnailKey")
                thumbnailKey
            } else {
                Log.w(
                    "LookSee_UploadService",
                    "Auto-thumbnail S3 upload returned HTTP ${response.statusCode}; continuing without thumbnail.",
                )
                null
            }
        } catch (e: Exception) {
            Log.w("LookSee_UploadService", "Auto-thumbnail upload failed; continuing without thumbnail: ${e.message}")
            null
        }
    }

    private suspend fun initSubmission(
        request: InitSubmissionRequest,
        token: String,
    ): InitSubmissionResponse {
        val response = httpClient.postJson(
            url = "$BASE_URL/submissions/init",
            authorization = normalizeAuthHeader(token),
            jsonBody = gson.toJson(request),
            timeoutMillis = API_TIMEOUT_MILLIS,
            extraHeaders = mapOf("x-looksee-client-platform" to "android"),
        )
        validateApiResponse(response, "Start upload", "UPL-INIT")
        return try {
            gson.fromJson(response.body, InitSubmissionResponse::class.java)
                ?: throw PositiveUploadError.InvalidResponse
        } catch (error: PositiveUploadError) {
            throw error
        } catch (_: Exception) {
            throw PositiveUploadError.InvalidResponse
        }
    }

    private suspend fun finalizeSubmission(
        request: CompleteSubmissionRequest,
        token: String,
    ) {
        updateStage(
            PositiveUploadStage.FINALIZING,
            0.88,
            "Saving your landmark",
            "Your media is uploaded. We’re attaching its information and location.",
        )
        validateApiResponse(
            httpClient.postJson(
                url = "$BASE_URL/submissions/complete",
                authorization = normalizeAuthHeader(token),
                jsonBody = gson.toJson(request),
                timeoutMillis = API_TIMEOUT_MILLIS,
                extraHeaders = mapOf("x-looksee-client-platform" to "android"),
            ),
            "Finish upload",
            "UPL-SAVE",
        )
    }

    private fun normalizeAuthHeader(token: String): String {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("Bearer ", ignoreCase = true)) trimmed else "Bearer $trimmed"
    }

    private fun validateApiResponse(response: UploadHttpResponse, step: String, code: String) {
        if (response.statusCode !in 200..299) {
            Log.e("LookSee_UploadService", "API Error HTTP ${response.statusCode}: ${response.body}")
            throw LookSeeFailure.http(response.statusCode, response.body, step, code, response.headers)
        }
    }

    private fun validateS3Response(response: UploadHttpResponse) {
        if (response.statusCode !in 200..299) {
            Log.e("LookSee_UploadService", "S3 Error HTTP ${response.statusCode}: ${response.body}")
            throw LookSeeFailure.http(response.statusCode, "", "Upload media", "UPL-SEND", response.headers)
        }
    }

    private fun updateStage(
        stage: PositiveUploadStage,
        progress: Double,
        status: String,
        detail: String,
    ) {
        _stage.value = stage
        _progress.value = progress.coerceIn(0.0, 1.0)
        _status.value = status
        _detail.value = detail
    }

    private fun userFriendlyMessage(error: Throwable): String = when (error) {
        is VideoMergeError -> error.message.orEmpty()
        is PositiveUploadError -> error.message.orEmpty()
        is UnknownHostException ->
            "No internet connection was found. Your information is still on this screen, " +
                    "so reconnect and try again."
        is SocketTimeoutException ->
            "The upload took too long. Check your connection and try again."
        is ConnectException ->
            "LookSee could not connect to the upload service. " +
                    "Please check your connection and try again."
        is SocketException ->
            "The connection was interrupted. Your information is still on this screen, " +
                    "so you can retry."
        else -> error.message ?: "The upload could not be completed."
    }

    private data class VideoDescriptor(
        val uploadFilename: String,
        val contentType: String,
    )

    private fun videoDescriptor(file: File): VideoDescriptor =
        if (file.extension.equals("mov", ignoreCase = true)) {
            VideoDescriptor("video.mov", "video/quicktime")
        } else {
            VideoDescriptor("video.mp4", "video/mp4")
        }

    companion object {
        private const val BASE_URL =
            "https://d11vl3v9w133rh.cloudfront.net"
        private const val API_TIMEOUT_MILLIS = 60_000
        private const val MEDIA_UPLOAD_TIMEOUT_MILLIS = 900_000
        private const val MINIMUM_COMBINED_VIDEO_DURATION_SECONDS = 1.0

        private fun defaultUploadGson(): Gson =
            GsonBuilder()
                .registerTypeAdapter(
                    BusinessMediaUploadTarget::class.java,
                    BusinessMediaUploadTargetDeserializer(),
                )
                .create()
    }
}

fun String?.normalizedOptionalText(): String? = this?.trim()?.takeIf(String::isNotEmpty)

data class UploadHttpResponse(
    val statusCode: Int,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
)

interface UploadHttpClient {
    suspend fun postJson(
        url: String,
        authorization: String,
        jsonBody: String,
        timeoutMillis: Int,
        extraHeaders: Map<String, String> = emptyMap(),
    ): UploadHttpResponse

    suspend fun putFile(
        url: String,
        contentType: String,
        file: File,
        timeoutMillis: Int,
    ): UploadHttpResponse

    suspend fun putBytes(
        url: String,
        contentType: String,
        bytes: ByteArray,
        timeoutMillis: Int,
    ): UploadHttpResponse

    suspend fun postMultipartFile(
        presignedPost: S3PresignedPost,
        contentType: String,
        filename: String,
        file: File,
        timeoutMillis: Int,
    ): UploadHttpResponse

    suspend fun postMultipartBytes(
        presignedPost: S3PresignedPost,
        contentType: String,
        filename: String,
        bytes: ByteArray,
        timeoutMillis: Int,
    ): UploadHttpResponse
}

class UrlConnectionUploadHttpClient : UploadHttpClient {
    override suspend fun postJson(
        url: String,
        authorization: String,
        jsonBody: String,
        timeoutMillis: Int,
        extraHeaders: Map<String, String>,
    ): UploadHttpResponse = withContext(Dispatchers.IO) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val securityHeaders = AppAttestService.buildSecurityHeaders(bytes)
        execute(url, "POST", timeoutMillis) { connection ->
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", authorization)
            securityHeaders.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            extraHeaders.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
    }

    override suspend fun putFile(
        url: String,
        contentType: String,
        file: File,
        timeoutMillis: Int,
    ): UploadHttpResponse = withContext(Dispatchers.IO) {
        if (!file.isFile) throw PositiveUploadError.NoMediaSelected
        execute(url, "PUT", timeoutMillis) { connection ->
            connection.setRequestProperty("Content-Type", contentType)
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(file.length())
            connection.outputStream.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            }
        }
    }

    override suspend fun putBytes(
        url: String,
        contentType: String,
        bytes: ByteArray,
        timeoutMillis: Int,
    ): UploadHttpResponse = withContext(Dispatchers.IO) {
        execute(url, "PUT", timeoutMillis) { connection ->
            connection.setRequestProperty("Content-Type", contentType)
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
    }

    override suspend fun postMultipartFile(
        presignedPost: S3PresignedPost,
        contentType: String,
        filename: String,
        file: File,
        timeoutMillis: Int,
    ): UploadHttpResponse = withContext(Dispatchers.IO) {
        if (!file.isFile) throw PositiveUploadError.NoMediaSelected
        execute(presignedPost.url, "POST", timeoutMillis) { connection ->
            val boundary = "Boundary-${UUID.randomUUID()}"
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

            val prefixStream = ByteArrayOutputStream()
            for ((key, value) in presignedPost.fields) {
                prefixStream.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                prefixStream.write("Content-Disposition: form-data; name=\"$key\"\r\n\r\n".toByteArray(Charsets.UTF_8))
                prefixStream.write("$value\r\n".toByteArray(Charsets.UTF_8))
            }
            prefixStream.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
            prefixStream.write("Content-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n".toByteArray(Charsets.UTF_8))
            prefixStream.write("Content-Type: $contentType\r\n\r\n".toByteArray(Charsets.UTF_8))
            val prefixBytes = prefixStream.toByteArray()
            val suffixBytes = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)

            val totalBytes = prefixBytes.size.toLong() + file.length() + suffixBytes.size.toLong()
            connection.setFixedLengthStreamingMode(totalBytes)
            connection.doOutput = true

            connection.outputStream.use { output ->
                output.write(prefixBytes)
                file.inputStream().use { input -> input.copyTo(output) }
                output.write(suffixBytes)
                output.flush()
            }
        }
    }

    override suspend fun postMultipartBytes(
        presignedPost: S3PresignedPost,
        contentType: String,
        filename: String,
        bytes: ByteArray,
        timeoutMillis: Int,
    ): UploadHttpResponse = withContext(Dispatchers.IO) {
        execute(presignedPost.url, "POST", timeoutMillis) { connection ->
            val boundary = "Boundary-${UUID.randomUUID()}"
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

            val bodyStream = ByteArrayOutputStream()
            for ((key, value) in presignedPost.fields) {
                bodyStream.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
                bodyStream.write("Content-Disposition: form-data; name=\"$key\"\r\n\r\n".toByteArray(Charsets.UTF_8))
                bodyStream.write("$value\r\n".toByteArray(Charsets.UTF_8))
            }
            bodyStream.write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
            bodyStream.write("Content-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n".toByteArray(Charsets.UTF_8))
            bodyStream.write("Content-Type: $contentType\r\n\r\n".toByteArray(Charsets.UTF_8))
            bodyStream.write(bytes)
            bodyStream.write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))

            val payload = bodyStream.toByteArray()
            connection.setFixedLengthStreamingMode(payload.size)
            connection.doOutput = true

            connection.outputStream.use { output ->
                output.write(payload)
                output.flush()
            }
        }
    }

    private fun execute(
        urlString: String,
        method: String,
        timeoutMillis: Int,
        configureAndWrite: (HttpURLConnection) -> Unit,
    ): UploadHttpResponse {
        val url = try {
            URL(urlString)
        } catch (_: Exception) {
            throw PositiveUploadError.InvalidUrl
        }
        val connection = (url.openConnection() as? HttpURLConnection)
            ?: throw PositiveUploadError.InvalidResponse
        return try {
            connection.requestMethod = method
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            connection.instanceFollowRedirects = true
            configureAndWrite(connection)
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            UploadHttpResponse(status, body)
        } finally {
            connection.disconnect()
        }
    }
}

object UploadHelper {
    suspend fun uploadToS3(fields: JSONObject, urlString: String, fileBytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        try {
            val boundary = "Boundary-${UUID.randomUUID()}"
            val url = URL(urlString)
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")

            DataOutputStream(connection.outputStream).use { dos ->
                fields.keys().forEach { key ->
                    val value = fields.getString(key)
                    dos.writeBytes("--$boundary\r\n")
                    dos.writeBytes("Content-Disposition: form-data; name=\"$key\"\r\n\r\n")
                    dos.writeBytes("$value\r\n")
                }
                dos.writeBytes("--$boundary\r\n")
                dos.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"profile.jpg\"\r\n")
                dos.writeBytes("Content-Type: image/jpeg\r\n\r\n")
                dos.write(fileBytes)
                dos.writeBytes("\r\n")
                dos.writeBytes("--$boundary--\r\n")
                dos.flush()
            }
            connection.responseCode in 200..299
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}