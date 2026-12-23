package looksee.angelll.com.uifiles

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

sealed class VideoMergeError(message: String) : Exception(message) {
    object NoClips : VideoMergeError("No video clips were provided to merge.")
    object ExportSessionCreationFailed : VideoMergeError("Could not start merging the video clips.")
    class ExportFailed(reason: String) : VideoMergeError("Merging the video clips failed: $reason")
    class TooShort(val actual: Double, val minimum: Double) : VideoMergeError(
        "The combined video is only ${String.format("%.1f", actual)}s long. It must be at least ${String.format("%.0f", minimum)}s."
    )
}

object VideoMerger {

    private const val MAX_UNCOMPRESSED_BYTES = 20L * 1024L * 1024L

    suspend fun mergeAndValidate(
        context: Context,
        clipUris: List<Uri>,
        minimumDuration: Double = 1.0
    ): Uri {
        if (clipUris.isEmpty()) {
            throw VideoMergeError.NoClips
        }

        if (clipUris.size == 1) {
            val uri = clipUris[0]
            val durationSeconds = getVideoDurationInSeconds(context, uri)
            if (durationSeconds < minimumDuration) {
                throw VideoMergeError.TooShort(durationSeconds, minimumDuration)
            }

            val fileSize = getFileSizeBytes(context, uri)
            if (fileSize <= MAX_UNCOMPRESSED_BYTES) {
                return uri
            }

            return runCatching {
                compressSingleClip720p(context, uri)
            }.onFailure { err ->
                Log.w("LookSee_VideoMerger", "Single-clip 720p compression failed; using original clip: ${err.message}")
            }.getOrDefault(uri)
        }

        val outputFile = File(context.cacheDir, "${UUID.randomUUID()}_merged.mp4")
        if (outputFile.exists()) outputFile.delete()

        val editedMediaItems = clipUris.map { uri ->
            EditedMediaItem.Builder(MediaItem.fromUri(uri)).build()
        }
        val sequence = EditedMediaItemSequence.withVideoFrom(editedMediaItems)
        val composition = Composition.Builder(listOf(sequence)).build()

        val outputUri = runTransformer(context, composition, outputFile)
        val totalSeconds = getVideoDurationInSeconds(context, outputUri)

        if (totalSeconds < minimumDuration) {
            outputFile.delete()
            throw VideoMergeError.TooShort(totalSeconds, minimumDuration)
        }

        return outputUri
    }

    private suspend fun compressSingleClip720p(context: Context, uri: Uri): Uri {
        val outputFile = File(context.cacheDir, "${UUID.randomUUID()}_compressed.mp4")
        if (outputFile.exists()) outputFile.delete()

        val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(720))))
            .build()
        val sequence = EditedMediaItemSequence.withVideoFrom(listOf(editedItem))
        val composition = Composition.Builder(listOf(sequence)).build()

        return runTransformer(context, composition, outputFile)
    }

    private suspend fun runTransformer(
        context: Context,
        composition: Composition,
        outputFile: File,
    ): Uri = withContext(Dispatchers.Main) {
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .build()

        suspendCancellableCoroutine { continuation ->
            transformer.addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    if (continuation.isActive) {
                        continuation.resume(Uri.fromFile(outputFile))
                    }
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    if (outputFile.exists()) outputFile.delete()
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            VideoMergeError.ExportFailed(exportException.localizedMessage ?: "Unknown error")
                        )
                    }
                }
            })

            transformer.start(composition, outputFile.absolutePath)

            continuation.invokeOnCancellation {
                transformer.cancel()
                if (outputFile.exists()) outputFile.delete()
            }
        }
    }

    private suspend fun getFileSizeBytes(context: Context, uri: Uri): Long = withContext(Dispatchers.IO) {
        if (uri.scheme == "file" || uri.scheme == null) {
            val path = uri.path ?: return@withContext 0L
            return@withContext File(path).length()
        }
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0L
        }.getOrDefault(0L)
    }

    private suspend fun getVideoDurationInSeconds(context: Context, uri: Uri): Double = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val timeStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            val millis = timeStr?.toLongOrNull() ?: 0L
            millis / 1000.0
        } catch (_: Exception) {
            0.0
        } finally {
            retriever.release()
        }
    }
}
