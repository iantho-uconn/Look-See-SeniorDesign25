package looksee.angelll.com.models

import java.io.File

data class RecordedUploadRequest(
    val method: String,
    val url: String,
    val authorization: String? = null,
    val contentType: String? = null,
    val body: String = "",
)

class RecordingUploadHttpClient(
    vararg responses: UploadHttpResponse,
) : UploadHttpClient {
    private val queue = ArrayDeque(responses.toList())
    val calls = mutableListOf<RecordedUploadRequest>()
    val requests: MutableList<RecordedUploadRequest> get() = calls

    private fun nextResponse(): UploadHttpResponse =
        if (queue.isNotEmpty()) queue.removeFirst() else UploadHttpResponse(200, "{}")

    override suspend fun postJson(
        url: String,
        authorization: String,
        jsonBody: String,
        timeoutMillis: Int,
        extraHeaders: Map<String, String>,
    ): UploadHttpResponse {
        calls.add(
            RecordedUploadRequest(
                method = "POST",
                url = url,
                authorization = authorization,
                contentType = "application/json",
                body = jsonBody,
            )
        )
        return nextResponse()
    }

    override suspend fun putFile(
        url: String,
        contentType: String,
        file: File,
        timeoutMillis: Int,
    ): UploadHttpResponse {
        calls.add(
            RecordedUploadRequest(
                method = "PUT",
                url = url,
                contentType = contentType,
                body = file.name,
            )
        )
        return nextResponse()
    }

    override suspend fun putBytes(
        url: String,
        contentType: String,
        bytes: ByteArray,
        timeoutMillis: Int,
    ): UploadHttpResponse {
        calls.add(
            RecordedUploadRequest(
                method = "PUT",
                url = url,
                contentType = contentType,
                body = bytes.size.toString(),
            )
        )
        return nextResponse()
    }

    override suspend fun postMultipartFile(
        presignedPost: S3PresignedPost,
        contentType: String,
        filename: String,
        file: File,
        timeoutMillis: Int,
    ): UploadHttpResponse {
        calls.add(
            RecordedUploadRequest(
                method = "POST",
                url = presignedPost.url,
                contentType = contentType,
                body = filename,
            )
        )
        return nextResponse()
    }

    override suspend fun postMultipartBytes(
        presignedPost: S3PresignedPost,
        contentType: String,
        filename: String,
        bytes: ByteArray,
        timeoutMillis: Int,
    ): UploadHttpResponse {
        calls.add(
            RecordedUploadRequest(
                method = "POST",
                url = presignedPost.url,
                contentType = contentType,
                body = filename,
            )
        )
        return nextResponse()
    }
}
