package looksee.angelll.com.uifiles

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import looksee.angelll.com.models.LookSeeFailure
import looksee.angelll.com.models.NearbyLandmark
import looksee.angelll.com.models.PositiveUploadStage
import looksee.angelll.com.models.UploadFailureDetails
import looksee.angelll.com.models.UploadService
import looksee.angelll.com.viewmodels.AuthViewModel

@Composable
fun QuickUploadView(
    landmark: NearbyLandmark,
    vm: AuthViewModel,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val uploadService = remember(context) { UploadService(context) }

    val isUploading by uploadService.isUploading.collectAsState()
    val uploadStage by uploadService.stage.collectAsState()
    val uploadProgress by uploadService.progress.collectAsState()
    val uploadStatus by uploadService.status.collectAsState()
    val uploadDetail by uploadService.detail.collectAsState()

    var selectedMediaUri by remember { mutableStateOf<Uri?>(null) }
    var isVideo by remember { mutableStateOf(false) }
    var uploadFailure by remember { mutableStateOf<LookSeeFailure?>(null) }
    var showLimitAlert by remember { mutableStateOf(false) }
    var limitAlertTitle by remember { mutableStateOf("") }
    var limitAlertMessage by remember { mutableStateOf("") }

    val accentCyan = Color(0xFF00CCFF)
    val primaryBlue = Color(0xFF1C388C)
    val panelBg = Color(0xFF141418)

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val mime = context.contentResolver.getType(uri).orEmpty()
            selectedMediaUri = uri
            isVideo = mime.startsWith("video/")
            uploadFailure = null
            uploadService.reset()
        }
    }

    fun startRealUpload() {
        val uri = selectedMediaUri ?: return
        if (isUploading) return

        coroutineScope.launch {
            uploadFailure = null
            var tempVideoFile: File? = null
            try {
                vm.fetchUserEmail()
                val idToken = vm.fetchIdToken()

                val videoFiles: List<File>
                val imageBytes: ByteArray?
                if (isVideo) {
                    val copied = withContext(Dispatchers.IO) {
                        val outFile = File(context.cacheDir, "quick_upload_${UUID.randomUUID()}.mp4")
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            outFile.outputStream().use { output -> input.copyTo(output) }
                        } ?: throw LookSeeFailure("Prepare video", "Could not read the selected video.", "UPL-CHECK-FILE")
                        outFile
                    }
                    tempVideoFile = copied
                    videoFiles = listOf(copied)
                    imageBytes = null
                } else {
                    val jpeg = withContext(Dispatchers.IO) {
                        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: throw LookSeeFailure("Prepare photo", "Could not read the selected photo.", "UPL-CHECK-FILE")
                        val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
                            ?: throw LookSeeFailure("Prepare photo", "The selected photo could not be decoded.", "UPL-CHECK-FILE")
                        val out = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
                        bitmap.recycle()
                        out.toByteArray()
                    }
                    videoFiles = emptyList()
                    imageBytes = jpeg
                }

                uploadService.upload(
                    userEmail = vm.userEmail,
                    idToken = idToken,
                    label = landmark.label,
                    landmarkId = landmark.landmarkId,
                    landmarkLabel = landmark.label,
                    shortDescription = landmark.shortDescription,
                    userDescription = null,
                    latitude = landmark.latitude,
                    longitude = landmark.longitude,
                    horizontalAccuracy = 10.0,
                    videoFiles = videoFiles,
                    imageJpegData = imageBytes,
                )

                vm.fetchUserUsageStats(force = true)
                delay(1200L)
                onDismiss()
            } catch (e: Throwable) {
                uploadFailure = if (e is LookSeeFailure) e else LookSeeFailure.local(e, "Quick upload", "QUICK")
            } finally {
                tempVideoFile?.let { runCatching { it.delete() } }
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        shape = RoundedCornerShape(24.dp),
        color = Color(0xFF0A0A0F),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "TARGETING LANDMARK",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = accentCyan,
                    )
                    Text(
                        text = landmark.label,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                    )
                }
                Icon(
                    imageVector = Icons.Default.CloudUpload,
                    contentDescription = null,
                    tint = accentCyan,
                    modifier = Modifier.size(30.dp),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(panelBg)
                    .border(
                        width = if (selectedMediaUri == null) 1.dp else 2.dp,
                        color = if (selectedMediaUri == null) Color.Gray.copy(alpha = 0.35f) else accentCyan.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(20.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val uri = selectedMediaUri
                if (uri != null) {
                    if (isVideo) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Icon(Icons.Default.Videocam, contentDescription = null, tint = accentCyan, modifier = Modifier.size(48.dp))
                            Text("Video Selected", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            Text("Ready to upload to ${landmark.label}", fontSize = 13.sp, color = Color.Gray, textAlign = TextAlign.Center)
                        }
                    } else {
                        AsyncImage(
                            model = uri,
                            contentDescription = "Selected photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    IconButton(
                        enabled = !isUploading,
                        onClick = {
                            selectedMediaUri = null
                            uploadFailure = null
                            uploadService.reset()
                        },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp)
                            .size(34.dp)
                            .background(Color(0xFFFF453A).copy(alpha = 0.85f), CircleShape),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Remove media", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.padding(20.dp),
                    ) {
                        Text(
                            text = "AWAITING TRAINING DATA",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                            color = Color.Gray,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    mediaPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(Icons.Default.Image, contentDescription = null, tint = accentCyan, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Photo", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    mediaPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(Icons.Default.Videocam, contentDescription = null, tint = accentCyan, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Video", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                        Text(
                            text = "Videos must be 30 - 90 seconds.",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color.Gray,
                        )
                    }
                }
            }

            if (uploadStage != PositiveUploadStage.IDLE) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(panelBg)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LinearProgressIndicator(
                        progress = { uploadProgress.toFloat() },
                        modifier = Modifier.fillMaxWidth().height(5.dp),
                        color = if (uploadStage == PositiveUploadStage.FAILED) Color(0xFFFF453A) else accentCyan,
                        trackColor = Color.White.copy(alpha = 0.12f),
                        strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                    )
                    Text(
                        text = uploadStatus,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (uploadStage == PositiveUploadStage.FAILED) Color(0xFFFF453A) else Color.White,
                    )
                    if (uploadDetail.isNotBlank()) {
                        Text(uploadDetail, fontSize = 12.sp, color = Color.Gray)
                    }
                    uploadFailure?.let { failure ->
                        UploadFailureDetails(report = failure.report)
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f).height(48.dp),
                    enabled = !isUploading,
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Abort", color = Color.White)
                }
                Button(
                    onClick = {
                        if (!vm.hasActiveSubscription) {
                            limitAlertTitle = "Subscription Required"
                            limitAlertMessage = "You need an active subscription or Free Trial to upload landmarks."
                            showLimitAlert = true
                        } else if (vm.tokenBalance <= 0) {
                            limitAlertTitle = "Out of Tokens"
                            limitAlertMessage = "You need 1 token to upload a new landmark. Purchase a token pack in Settings."
                            showLimitAlert = true
                        } else {
                            startRealUpload()
                        }
                    },
                    modifier = Modifier.weight(1.4f).height(48.dp),
                    enabled = !isUploading && selectedMediaUri != null,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryBlue,
                        disabledContainerColor = Color.White.copy(alpha = 0.05f),
                    ),
                ) {
                    Text(
                        text = if (isUploading) "Uploading..." else "INITIATE UPLOAD",
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = if (selectedMediaUri == null) Color.Gray else Color.White,
                    )
                }
            }

            if (vm.tokenBalance < 5) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Default.Info, contentDescription = null, tint = Color.Gray, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Upload clear angles to improve detection accuracy for this landmark.", fontSize = 12.sp, color = Color.Gray)
                }
            }
        }
    }

    if (showLimitAlert) {
        AlertDialog(
            onDismissRequest = { showLimitAlert = false },
            containerColor = Color(0xFF1C1C1E),
            title = { Text(limitAlertTitle, color = Color.White, fontWeight = FontWeight.Bold) },
            text = { Text(limitAlertMessage, color = Color.White.copy(alpha = 0.8f)) },
            confirmButton = {
                TextButton(onClick = { showLimitAlert = false }) {
                    Text("OK", color = Color(0xFF387DFF), fontWeight = FontWeight.Bold)
                }
            },
        )
    }
}
