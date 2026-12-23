package looksee.angelll.com.models

import com.google.gson.annotations.SerializedName
import java.util.UUID

/** The media categories accepted by the submissions API. */
enum class MediaKind {
    @SerializedName("video")
    VIDEO,

    @SerializedName("photo")
    PHOTO,
}

/** User-facing upload stages for landmark submissions. Matches iOS SubmissionStage. */
enum class SubmissionStage {
    PENDING,
    UPLOADING,
    STITCHING,
    COMPLETE,
    FAILED,
}

/** Request sent before uploading positive media to the returned URL. */
data class InitSubmissionRequest(
    val userEmail: String,
    val label: String,
    val landmarkId: String? = null,
    val mediaKind: MediaKind,
    val filename: String,
    val contentType: String,
    val nonce: String = UUID.randomUUID().toString(),
)

data class S3PresignedPost(
    val url: String,
    val fields: Map<String, String>,
)

/** Upload destination returned by the submission initialization endpoint. */
data class InitSubmissionResponse(
    val submissionId: String,
    val uploadUrl: S3PresignedPost,
    val s3Key: String,
    val thumbnailUploadUrl: BusinessMediaUploadTarget? = null,
    val thumbnailS3Key: String? = null,
)

/** Request sent to /submissions/complete after the media upload succeeds. */
data class CompleteSubmissionRequest(
    val submissionId: String,
    val s3Key: String,
    val userEmail: String,
    val label: String,
    val landmarkId: String?,
    val landmarkLabel: String?,
    val mediaKind: MediaKind,
    val shortDescription: String?,
    val userDescription: String?,
    val latitude: Double?,
    val longitude: Double?,
    val horizontalAccuracy: Double?,
    val thumbnailS3Key: String? = null,
    val altitude: Double? = null,
    val verticalAccuracy: Double? = null,
    val nonce: String = UUID.randomUUID().toString(),
)

/** Local result returned after a positive submission completes. */
data class PositiveSubmissionResult(
    val submissionId: String,
    val landmarkId: String?,
    val mediaKind: MediaKind,
    val s3Key: String,
)
