package looksee.angelll.com.models

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.gson.JsonParseException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import looksee.angelll.com.BuildConfig
import com.google.gson.JsonParser

class LookSeeFailure(
    val step: String,
    val reason: String,
    val code: String,
    val requestID: String? = null,
    val blocked: Boolean = false,
) : Exception("$step — $reason [$code]") {

    val summary: String get() = "$step — $reason"

    private val displayStage: String
        get() = when {
            code.startsWith("UPL-INIT-") -> "Upload initialization"
            code.startsWith("UPL-SAVE-") -> "Upload confirmation"
            code.startsWith("UPL-SEND-") -> "Media transfer"
            else -> step
        }

    val report: String
        get() {
            val utcFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val lines = mutableListOf(
                reason,
                "Stage: $displayStage",
                "Code: $code",
                "UTC: ${utcFormat.format(Date())}",
                "App: LookSee ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            )
            if (!requestID.isNullOrBlank()) {
                lines.add("Request ID: $requestID")
            }
            return lines.joinToString("\n")
        }

    companion object {
        private const val DELETION_MESSAGE =
            "Landmark deletion has been requested. Uploads are blocked."

        private val REQUEST_ID_16_REGEX = Regex("^[A-Z0-9]{16}$")

        private fun isValidUuid(value: String): Boolean =
            runCatching { UUID.fromString(value) }.isSuccess

        private fun submissionConflict(values: List<String>): Pair<String, String>? {
            for (value in values) {
                when (value) {
                    "STATE_CHANGED", "Upload state changed. Retry with a fresh upload." ->
                        return "STATE_CHANGED" to "The upload changed while LookSee was saving it. Refresh your landmarks and check upload history before starting a new upload."
                    "LANDMARK_GONE", "Landmark no longer exists. Upload completion is blocked." ->
                        return "LANDMARK_GONE" to "This landmark no longer exists. Refresh My Landmarks and choose an available landmark."
                    "OWNER_CHANGED", "Landmark ownership changed. Upload completion is blocked." ->
                        return "OWNER_CHANGED" to "The landmark changed owners. Check who manages it before sending more media."
                    "LEGACY_UPLOAD", "This upload predates the deletion safeguards. Start a fresh upload." ->
                        return "LEGACY_UPLOAD" to "This upload started under an older version of LookSee. Keep your original media and start a new upload."
                    "NO_BINDING", "Submission has no landmark binding. Start a fresh upload." ->
                        return "NO_BINDING" to "This upload has no linked landmark. Keep your media and start a new upload for the intended landmark."
                    "ID_MISMATCH", "landmarkId does not match upload initialization." ->
                        return "ID_MISMATCH" to "The selected landmark differs from the one this upload started with. Check the landmark before starting again."
                    "BUCKET_CHANGED", "Submission bucket changed. Start a fresh upload." ->
                        return "BUCKET_CHANGED" to "The storage destination changed. Keep the original media and start a new upload."
                }
            }
            return null
        }

        private fun uploadReason(status: Int, values: List<String>): Pair<String, String>? {
            for (value in values) {
                if (status == 409) {
                    when (value) {
                        "MODERATION",
                        "This landmark is rejected or under manual review. Please resolve or appeal it before uploading new media.",
                        "This landmark is rejected or under manual review. Upload completion is blocked.",
                        -> return "MODERATION" to "This landmark was rejected or is under review. Open My Landmarks to check its status and appeal options."
                        "RECEIPT_REVIEW", "Upload receipt needs review." ->
                            return "RECEIPT_REVIEW" to "LookSee needs to verify the upload receipt. Keep the original media and share the error details with support before retrying."
                        "PROCESSING_REVIEW", "Upload processing state needs review. Completion was not changed." ->
                            return "PROCESSING_REVIEW" to "LookSee could not confirm the processing status. The completion record is unchanged. Check upload history before retrying."
                        "BINDING_REVIEW", "Upload binding needs review." ->
                            return "BINDING_REVIEW" to "LookSee needs to verify which landmark this upload belongs to. Keep your media and send the error details to support."
                        "MEDIA_REVIEW", "Submission media type requires review" ->
                            return "MEDIA_REVIEW" to "LookSee needs to verify whether this submission is a photo or video. Keep the original and send the error details to support."
                        "AUTH_SNAPSHOT", "Upload authorization snapshot is required." ->
                            return "AUTH_SNAPSHOT" to "LookSee could not verify the saved upload permissions. Refresh your account and check your access to this landmark."
                        "REFERENCE_CHANGED", "Upload changed. Refresh before retrying." ->
                            return "REFERENCE_CHANGED" to "The reference upload changed. Refresh the landmark before retrying."
                    }
                } else if (status == 403) {
                    when (value) {
                        "SUBSCRIPTION", "ERR_SUBSCRIPTION_EXPIRED" ->
                            return "SUBSCRIPTION" to "Your subscription has expired. Check your plan in Settings before retrying."
                        "DEVICE", "Forbidden: Device verification failed." ->
                            return "DEVICE" to "Device verification failed. Reopen LookSee and try again."
                    }
                } else if (status == 400) {
                    when (value) {
                        "EMPTY_FILE", "Uploaded S3 object is empty.", "Uploaded S3 object is empty" ->
                            return "EMPTY_FILE" to "The uploaded file was empty. Check that your original media opens before uploading again."
                        "FILE_MISSING", "Uploaded S3 object was not found" ->
                            return "FILE_MISSING" to "LookSee could not find the transferred file. Keep the original and check upload history before retrying."
                    }
                } else if (status == 404) {
                    when (value) {
                        "SUBMISSION_MISSING", "Submission not found. Start a fresh upload.", "Submission not found" ->
                            return "SUBMISSION_MISSING" to "LookSee could not find this submission. Keep your media and start a new upload."
                    }
                }
            }
            return null
        }

        fun http(
            status: Int,
            body: String,
            step: String,
            prefix: String,
            headers: Map<String, String> = emptyMap(),
        ): LookSeeFailure {
            val json = runCatching {
                val parsed = JsonParser.parseString(body)
                if (parsed.isJsonObject) parsed.asJsonObject else null
            }.getOrNull()
            val fields = listOf("code", "errorCode", "error", "message").mapNotNull { key ->
                val el = json?.get(key)
                if (el != null && el.isJsonPrimitive && el.asJsonPrimitive.isString) {
                    el.asString.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
            val values = fields + body
            val transfer = prefix.endsWith("-SEND")
            val finish = prefix.endsWith("-SAVE")
            val upload = prefix.startsWith("UPL-") || prefix.startsWith("NEG-")

            val duplicateMarkers = setOf("DUPLICATE_SUBMISSION", "Submission already exists", "Submission already exists.")
            val deviceMarkers = listOf(
                "Key ID mismatch",
                "Device not registered",
                "signature missing",
                "Unrecognized device",
                "Invalid hardware counter",
                "Replay attack detected",
            )

            val reason: String
            val tag: String
            val conflictMatch = if (status == 409 && (prefix == "UPL-INIT" || prefix == "UPL-SAVE")) {
                submissionConflict(values)
            } else null
            val uploadMatch = if (upload && !transfer) uploadReason(status, values) else null

            when {
                status == 409 && values.contains(DELETION_MESSAGE) -> {
                    reason = "Deletion was requested for this landmark. New uploads are blocked."
                    tag = "DELETION"
                }
                status == 409 && values.any { it in duplicateMarkers } -> {
                    reason = "This submission already exists. Check upload history before sending it again."
                    tag = "DUPLICATE"
                }
                conflictMatch != null -> {
                    tag = conflictMatch.first
                    reason = conflictMatch.second
                }
                uploadMatch != null -> {
                    tag = uploadMatch.first
                    reason = uploadMatch.second
                }
                status == 403 && deviceMarkers.any { body.contains(it) } -> {
                    reason = "Device verification failed. Reopen LookSee and try again."
                    tag = "DEVICE"
                }
                else -> {
                    tag = "HTTP"
                    reason = when {
                        status == 400 || status == 422 ->
                            if (transfer) "Storage rejected the transfer. Check the file and request a new upload link."
                            else "The service rejected the submitted information. Check the required fields."
                        status == 401 && transfer -> "Storage couldn’t authorize this transfer. Retry to request a new link."
                        status == 401 -> "The service couldn’t verify your sign-in. Sign in again."
                        status == 403 && transfer -> "Storage rejected the upload link. Retry to request a new link."
                        status == 403 && prefix.startsWith("MODEL-") -> "The download was refused. Refresh nearby models to request a new link."
                        status == 403 -> "Access was denied. Check your account permissions."
                        status == 404 -> "The requested item or service couldn’t be found. Refresh and try again."
                        status == 408 || status == 504 -> "The request timed out. Check your connection."
                        status == 409 && upload -> "The server reported a conflict. Check upload history before retrying. Keep your original media."
                        status == 409 -> "The server reported a conflict. Refresh the current information before trying again."
                        status == 413 -> "The request was too large. Reduce the size and try again."
                        status == 415 -> "This format isn’t supported. Choose another file."
                        status == 429 -> "Too many requests. Wait a moment before trying again."
                        status in 500..599 -> "The service hit a problem. Wait a moment before trying again."
                        else -> "The service couldn’t complete this request. Try again later."
                    }
                }
            }

            val invocation = json?.optString("requestId")?.takeIf { isValidUuid(it) }
            val normalizedHeaders = headers.entries.associate { it.key.lowercase(Locale.US) to it.value }
            val headerRef = listOf("x-amzn-requestid", "x-amz-request-id", "x-request-id")
                .mapNotNull { normalizedHeaders[it] }
                .firstOrNull { isValidUuid(it) || REQUEST_ID_16_REGEX.matches(it) }
            val reference = invocation ?: headerRef
            val hint = if (finish && status != 409 && tag == "HTTP") " Check upload history before resending." else ""
            val isBlocked = prefix.startsWith("UPL-") && !transfer && status == 409 &&
                json?.optString("error") == DELETION_MESSAGE

            return LookSeeFailure(
                step = step,
                reason = reason + hint,
                code = "$prefix-$status-$tag",
                requestID = reference,
                blocked = isBlocked,
            )
        }

        fun local(error: Throwable, step: String, prefix: String): LookSeeFailure {
            if (error is LookSeeFailure) return error
            var reason: String
            val tag: String
            when (error) {
                is CancellationException -> {
                    reason = "The request was cancelled."
                    tag = "CANCELLED"
                }
                is UnknownHostException -> {
                    reason = "You’re offline. Reconnect before trying again."
                    tag = "NET-OFFLINE"
                }
                is SocketTimeoutException -> {
                    reason = "The request timed out. Check your connection."
                    tag = "NET-TIMEOUT"
                }
                is ConnectException, is SocketException, is SSLException -> {
                    reason = "The connection dropped. Reconnect before trying again."
                    tag = "NET-CONN"
                }
                is FileNotFoundException -> {
                    reason = "The saved file is missing. Check the original recording."
                    tag = "FILE-MISSING"
                }
                is JsonParseException -> {
                    reason = "LookSee couldn’t read the service response. Report this code if it continues."
                    tag = "DECODE"
                }
                is IOException -> {
                    reason = "Couldn’t reach the service. Check your connection and try again."
                    tag = "NET-IO"
                }
                else -> {
                    reason = "The operation couldn’t finish. Try again and share this code if it continues."
                    tag = "UNKNOWN"
                }
            }
            if (prefix.endsWith("-SAVE")) {
                reason += " Check upload history before resending."
            }
            return LookSeeFailure(step = step, reason = reason, code = "$prefix-$tag")
        }
    }
}

data class UploadReportFields(
    val stage: String,
    val code: String,
    val date: Date,
    val app: String,
    val request: String?,
    val simulated: Boolean,
) {
    val http: String?
        get() {
            val parts = code.split("-")
            if (parts.size < 4) return null
            val value = parts[2].toIntOrNull() ?: return null
            return if (value in 100..599) value.toString() else null
        }

    companion object {
        fun parse(report: String): UploadReportFields? {
            val lines = report.split("\n")
            fun field(prefix: String): String? =
                lines.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)

            val stage = field("Stage: ") ?: return null
            val code = field("Code: ") ?: return null
            val timestamp = field("UTC: ") ?: return null
            val app = field("App: ") ?: return null
            val utcFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val date = runCatching { utcFormat.parse(timestamp) }.getOrNull() ?: return null
            return UploadReportFields(
                stage = stage,
                code = code,
                date = date,
                app = app,
                request = field("Request ID: "),
                simulated = lines.firstOrNull() == "SIMULATED • LOCAL TEST",
            )
        }
    }
}

@Composable
fun UploadFailureDetails(
    report: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var expanded by remember(report) { mutableStateOf(false) }
    var copied by remember(report) { mutableStateOf(false) }
    val info = remember(report) { UploadReportFields.parse(report) }

    LaunchedEffect(report) {
        copied = false
        expanded = false
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            onClick = { expanded = !expanded },
            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
        ) {
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (expanded) "Hide technical details" else "View technical details",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        if (expanded) {
            HorizontalDivider(color = Color.White.copy(alpha = 0.12f))
            if (info != null) {
                if (info.simulated) {
                    Text("SIMULATED • LOCAL TEST", fontSize = 11.sp, color = Color.Gray)
                }
                FailureDetailRow("Stage", info.stage)
                info.http?.let { FailureDetailRow("HTTP status", it) }
                FailureDetailRow("Error code", info.code)
                val localFmt = remember { SimpleDateFormat("MMM d, yyyy h:mm:ss a z", Locale.getDefault()) }
                FailureDetailRow("Local time", localFmt.format(info.date))
                FailureDetailRow("App version", info.app)
                info.request?.let { id ->
                    val shortId = if (id.length > 16) "${id.take(8)}…${id.takeLast(4)}" else id
                    FailureDetailRow("Request ID", shortId)
                }
            } else {
                Text(report, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Color.LightGray)
            }

            TextButton(
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("LookSee Error Details", report))
                    copied = true
                },
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (copied) "Copied" else "Copy error details",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
private fun FailureDetailRow(title: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, fontSize = 11.sp, color = Color.Gray)
        Text(value, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = Color.White)
    }
}

private fun com.google.gson.JsonObject.optString(key: String, fallback: String = ""): String {
    val el = get(key) ?: return fallback
    return if (el.isJsonPrimitive) el.asString else fallback
}
