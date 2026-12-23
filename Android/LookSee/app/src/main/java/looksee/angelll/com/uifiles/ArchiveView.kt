package looksee.angelll.com.uifiles

import androidx.compose.runtime.collectAsState
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import looksee.angelll.com.models.ArchivedMedia
import looksee.angelll.com.models.AutoUploadManager
import looksee.angelll.com.models.OfflineMediaManager
import looksee.angelll.com.viewmodels.AuthViewModel
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.interaction.MutableInteractionSource
import looksee.angelll.com.ui.theme.LookSeeBlue
import looksee.angelll.com.models.UploadFailureDetails

// We extract your color palette constants
private val backgroundColor = Color(0xFF14141F)
private val cardColor = Color(0xFF1F1F2E)
private val primaryColor = Color(0xFF387DFF)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArchiveView(vm: AuthViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val offlineManager = remember { OfflineMediaManager.shared(context) }
    val archivedItems by offlineManager.archivedItems.collectAsState()
    
    val autoUploadManager = remember { AutoUploadManager.shared(context) }
    val autoUploadState by autoUploadManager.state.collectAsState()
    val isUploading = autoUploadState.isUploading

    var showInfoSheet by remember { mutableStateOf(false) }
    var selectedMedia by remember { mutableStateOf<ArchivedMedia?>(null) }
    var editingMedia by remember { mutableStateOf<ArchivedMedia?>(null) }
    var showDiscardAllDialog by remember { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(isUploading, archivedItems.size) {
        if (!isUploading && archivedItems.isNotEmpty()) {
            autoUploadManager.startProcessing()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Upload Queue", color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = backgroundColor),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }
                },
                actions = {
                    if (archivedItems.isNotEmpty()) {
                        IconButton(onClick = {
                            if (isUploading) autoUploadManager.stopProcessing()
                            else autoUploadManager.startProcessing()
                        }) {
                            Icon(
                                imageVector = if (isUploading) Icons.Default.PauseCircleFilled else Icons.Default.PlayCircleFilled,
                                contentDescription = "Toggle Upload",
                                tint = if (isUploading) Color(0xFFFFA500) else Color.Green
                            )
                        }
                        IconButton(onClick = { showDiscardAllDialog = true }) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "Discard All", tint = Color.White)
                        }
                    }
                    IconButton(onClick = { showInfoSheet = true }) {
                        Icon(Icons.Default.HelpOutline, contentDescription = "Info", tint = Color.White)
                    }
                }
            )
        },
        containerColor = backgroundColor
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
            Column(modifier = Modifier.fillMaxSize()) {
                StatusHeader(isUploading = isUploading, count = archivedItems.size)

                if (archivedItems.isEmpty()) {
                    EmptyStateView()
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        contentPadding = PaddingValues(top = 16.dp, bottom = 80.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        items(archivedItems) { media ->
                            QueueItemCard(
                                media = media,
                                onClick = { selectedMedia = media }
                            )
                        }
                    }
                }
            }
        }

        // Discard All Dialog
        if (showDiscardAllDialog) {
            AlertDialog(
                onDismissRequest = { showDiscardAllDialog = false },
                title = { Text("Discard All Items?") },
                text = { Text("This will permanently delete all queued media. This action cannot be undone.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            coroutineScope.launch {
                                autoUploadManager.stopProcessing()
                                archivedItems.forEach { offlineManager.deleteArchive(it) }
                                showDiscardAllDialog = false
                            }
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.Red)
                    ) {
                        Text("Discard All")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showDiscardAllDialog = false }) {
                        Text("Cancel")
                    }
                },
                containerColor = cardColor,
                titleContentColor = Color.White,
                textContentColor = Color.Gray
            )
        }

        // Info Sheet
        if (showInfoSheet) {
            ModalBottomSheet(
                onDismissRequest = { showInfoSheet = false },
                containerColor = Color(0xFF1C1C29)
            ) {
                QueueInfoSheet(onDismiss = { showInfoSheet = false })
            }
        }

        // Details Sheet
        if (selectedMedia != null) {
            ModalBottomSheet(
                onDismissRequest = { selectedMedia = null },
                containerColor = Color(0xFF1C1C29)
            ) {
                QueueDetailSheet(
                    media = selectedMedia!!,
                    onDismiss = { selectedMedia = null },
                    onEdit = {
                        val mediaToEdit = selectedMedia
                        selectedMedia = null
                        coroutineScope.launch {
                            delay(300) // DispatchQueue.main.asyncAfter equivalent
                            if (isUploading) autoUploadManager.stopProcessing()
                            editingMedia = mediaToEdit
                        }
                    }
                )
            }
        }

        // Full Screen Edit Cover (LandmarkRecord)
        if (editingMedia != null) {
            // Note: Replace LandmarkRecord with your actual composable when we translate it
            // LandmarkRecord(archivedMedia = editingMedia, onDismiss = { editingMedia = null })
        }
    }
}

@Composable
fun StatusHeader(isUploading: Boolean, count: Int) {
    Column(modifier = Modifier.fillMaxWidth().background(cardColor)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(if (isUploading) LookSeeBlue.copy(alpha = 0.2f) else Color.Gray.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isUploading) Icons.Default.CloudUpload else Icons.Default.CloudOff,
                    contentDescription = null,
                    tint = if (isUploading) LookSeeBlue else Color.Gray,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isUploading) "Syncing to Cloud..." else "Queue Paused",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color.White
                )
                Text(
                    text = "$count items waiting to upload",
                    fontSize = 14.sp,
                    color = Color.Gray
                )
            }

            if (isUploading) {
                CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp).padding(end = 8.dp))
            }
        }
        HorizontalDivider(thickness = 1.dp, color = Color.White.copy(alpha = 0.05f))
    }
}

@Composable
fun QueueItemCard(media: ArchivedMedia, onClick: () -> Unit) {
    val context = LocalContext.current
    val offlineManager = remember { OfflineMediaManager.shared(context) }
    val autoUploadManager = remember { AutoUploadManager.shared(context) }
    val autoUploadState by autoUploadManager.state.collectAsState()
    val currentlyUploadingId = autoUploadState.currentlyUploadingId
    val progress = autoUploadState.currentUploadProgress
    val isCurrentlyUploading = currentlyUploadingId == media.id
    val coroutineScope = rememberCoroutineScope()

    val borderColor = if (isCurrentlyUploading) Color.Transparent else Color.White.copy(alpha = 0.05f)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(cardColor)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() }
            ) { onClick() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Thumbnail
        Box(
            modifier = Modifier
                .size(70.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            if (media.isVideo) {
                Icon(Icons.Default.Videocam, contentDescription = null, tint = Color.White)
            } else {
                val file = remember(media.id, media.fileName) { offlineManager.getFile(media) }
                val bitmap = remember(file.absolutePath) { BitmapFactory.decodeFile(file.absolutePath) }
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize().background(Color.Gray), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Image, contentDescription = null, tint = Color.White)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(16.dp))

        // Details
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = media.savedLabel ?: "Untitled Landmark",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(6.dp))
            if (isCurrentlyUploading) {
                Text("Syncing...", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = LookSeeBlue)
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { progress.toFloat() },
                    color = LookSeeBlue,
                    trackColor = Color.White.copy(alpha = 0.1f),
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier.fillMaxWidth().height(4.dp)
                )
            } else if (!media.lastUploadError.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFF453A), modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (media.deletionBlocked == true) "Upload blocked" else "Upload failed",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF453A)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(media.lastUploadError, fontSize = 11.sp, color = Color.Gray, maxLines = 3, overflow = TextOverflow.Ellipsis)
                media.uploadReport?.takeIf { it.isNotBlank() }?.let { report ->
                    UploadFailureDetails(report = report, modifier = Modifier.padding(top = 4.dp))
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Schedule, contentDescription = null, tint = Color(0xFFFFA500), modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Queued", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFA500))
                }
            }
        }

        // Delete Button
        if (!isCurrentlyUploading) {
            IconButton(onClick = { coroutineScope.launch { offlineManager.deleteArchive(media) } }) {
                Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color.Red.copy(alpha = 0.8f))
            }
        }
    }
}

@Composable
fun EmptyStateView() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 80.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Box(
            modifier = Modifier.size(100.dp).clip(CircleShape).background(cardColor),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.CloudDone, contentDescription = null, tint = Color.Green, modifier = Modifier.size(44.dp))
        }
        Text("All Caught Up!", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Text(
            "There is no media waiting in the queue.\nEverything is securely synced to LookSee.",
            fontSize = 14.sp,
            color = Color.Gray,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 40.dp)
        )
    }
}

@Composable
fun QueueInfoSheet(onDismiss: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier.size(80.dp).clip(CircleShape).background(LookSeeBlue.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.SyncAlt, contentDescription = null, tint = LookSeeBlue, modifier = Modifier.size(34.dp))
        }
        Spacer(modifier = Modifier.height(24.dp))
        Text("How the Queue Works", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
        Spacer(modifier = Modifier.height(24.dp))

        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            InfoRow(Icons.Default.WifiOff, "Offline Ready", "If you lose connection while recording, your landmarks are securely saved here automatically.")
            InfoRow(Icons.Default.CloudUpload, "Background Sync", "The app actively watches your connection and uploads queued media in the background as soon as service returns.")
            InfoRow(Icons.Default.BatteryChargingFull, "Safe Storage", "Media stays on your device until it is verified by the LookSee cloud, preventing data loss.")
        }

        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = onDismiss,
            colors = ButtonDefaults.buttonColors(containerColor = LookSeeBlue),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Text("Close", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}

@Composable
fun InfoRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, desc: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = LookSeeBlue, modifier = Modifier.size(24.dp))
        Spacer(modifier = Modifier.width(16.dp))
        Column {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color.White)
            Spacer(modifier = Modifier.height(4.dp))
            Text(desc, fontSize = 14.sp, color = Color.Gray)
        }
    }
}

@Composable
fun QueueDetailSheet(media: ArchivedMedia, onDismiss: () -> Unit, onEdit: () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(24.dp)) {
        DetailRow("Label", media.savedLabel ?: "No Label", isTitle = true)
        Spacer(modifier = Modifier.height(24.dp))
        DetailRow("Description", media.savedDescription ?: "No Description")
        Spacer(modifier = Modifier.height(24.dp))
        DetailRow("Location Coordinates", "${media.latitude}, ${media.longitude}")

        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = onEdit,
            colors = ButtonDefaults.buttonColors(containerColor = LookSeeBlue),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Text("Edit Landmark", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
    }
}

@Composable
fun DetailRow(label: String, value: String, isTitle: Boolean = false) {
    Column {
        Text(label, fontSize = 12.sp, color = Color.Gray)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            value,
            fontSize = if (isTitle) 20.sp else 16.sp,
            fontWeight = if (isTitle) FontWeight.Bold else FontWeight.Normal,
            color = Color.White
        )
    }
}
