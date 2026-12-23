package looksee.angelll.com.uifiles

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import looksee.angelll.com.models.*
import java.net.HttpURLConnection
import org.json.JSONObject

@Composable
fun PopUp(userEmail: String? = null) {
    val infoView = remember { VariableContainer.shared }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current

    var selectedPromotionImage by remember { mutableStateOf<String?>(null) }

    val purpleStart = Color(red = 0.25f, green = 0.10f, blue = 0.90f)
    val purpleEnd = Color(red = 0.50f, green = 0.15f, blue = 0.95f)
    val promotionOrange = Color(red = 1.00f, green = 0.58f, blue = 0.18f)

    val displayName = infoView.landmarkName.trim().ifEmpty { "Unknown Landmark" }
    val displayDescription = infoView.landmarkDescription.trim().ifEmpty { "No description is available for this landmark." }
    val cleanedPromoDescription = infoView.promoDescription.trim()
    val cleanedPromoName = infoView.promoName.trim()
    val shouldShowPromotion = cleanedPromoName.isNotEmpty() &&
            cleanedPromoName != "No active promotion" &&
            cleanedPromoName != "Checking promotions..."

    val resolvedUserEmail = remember(userEmail) {
        userEmail?.trim()?.takeIf { it.isNotEmpty() }
            ?: context.getSharedPreferences("LookSeePrefs", Context.MODE_PRIVATE)
                .getString("lastKnownEmail", null)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: "unknown@user.com"
    }

    var showReportSheet by remember { mutableStateOf(false) }

    LaunchedEffect(infoView.landmarkId, infoView.isOwnerPreview) {
        val currentLandmarkId = infoView.landmarkId.trim()
        if (infoView.isOwnerPreview || currentLandmarkId.isEmpty()) return@LaunchedEffect
        val currentOwnerId = infoView.reportedOwnerId?.trim()?.takeIf { it.isNotEmpty() } ?: "unknown"
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                val payload = JSONObject().apply {
                    put("landmarkId", currentLandmarkId)
                    put("ownerUserId", currentOwnerId)
                }.toString().toByteArray(Charsets.UTF_8)
                val securityHeaders = AppAttestService.buildSecurityHeaders(context, payload)
                conn = (URL("https://d11vl3v9w133rh.cloudfront.net/analytics/click").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    securityHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                }
                conn.outputStream.use { it.write(payload) }
                conn.responseCode
            } catch (_: Exception) {
                // Fire-and-forget analytics ping
            } finally {
                conn?.disconnect()
            }
        }
    }

    fun normalizedURL(rawValue: String): String? {
        val cleaned = rawValue.trim()
            .replace("looksee-app-uploads.s3.us-east-1.amazonaws.com", "d1fjsmhmay9z6x.cloudfront.net")
            .replace("looksee-app-uploads.s3.amazonaws.com", "d1fjsmhmay9z6x.cloudfront.net")
        if (cleaned.isEmpty()) return null
        return if (cleaned.lowercase().startsWith("http://") || cleaned.lowercase().startsWith("https://")) {
            cleaned
        } else {
            "https://$cleaned"
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { infoView.dismissLandmark() } },
        contentAlignment = Alignment.Center
    ) {
        val popupWidth = (maxWidth - 56.dp).coerceAtLeast(1.dp).coerceAtMost(620.dp)
        val maximumPopupHeight = maxHeight * 0.80f

        Surface(
            modifier = Modifier
                .width(popupWidth)
                .heightIn(max = maximumPopupHeight)
                .wrapContentHeight()
                .shadow(
                    elevation = 30.dp,
                    shape = RoundedCornerShape(30.dp),
                    spotColor = Color.Black.copy(alpha = 0.30f)
                )
                .pointerInput(Unit) { detectTapGestures { } },
            color = Color(0xFF1C1C1E).copy(alpha = 0.95f),
            shape = RoundedCornerShape(30.dp),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.20f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 20.dp, end = 20.dp, top = 26.dp, bottom = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            text = displayName,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Black,
                            color = Color.White,
                            lineHeight = 40.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        SelectionContainer {
                            Text(
                                text = displayDescription,
                                fontSize = 16.sp,
                                color = Color.White.copy(alpha = 0.7f),
                                lineHeight = 24.sp
                            )
                        }
                    }

                    val websiteUrl = normalizedURL(infoView.landmarkWebsiteUrl)
                    if (websiteUrl != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Brush.horizontalGradient(listOf(purpleStart, purpleEnd)), RoundedCornerShape(16.dp))
                                .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(16.dp))
                                .clip(RoundedCornerShape(16.dp))
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(websiteUrl)))
                                }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Public, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text("Visit Website", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                val host = remember(websiteUrl) {
                                    runCatching { Uri.parse(websiteUrl).host }.getOrNull()
                                }
                                if (host != null) {
                                    Text(host, fontSize = 12.sp, color = Color.White.copy(alpha = 0.75f), maxLines = 1)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            Icon(Icons.Default.NorthEast, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }

                    if (shouldShowPromotion) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(promotionOrange.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
                                .border(1.dp, promotionOrange.copy(alpha = 0.30f), RoundedCornerShape(16.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(cleanedPromoName, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            if (cleanedPromoDescription.isNotEmpty()) {
                                Text(cleanedPromoDescription, fontSize = 14.sp, color = Color.White.copy(alpha = 0.7f))
                            }

                            val promoImg = normalizedURL(infoView.promoImageUrl)
                            if (promoImg != null) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(160.dp)
                                        .background(Color.Black.copy(alpha = 0.22f), RoundedCornerShape(14.dp))
                                        .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            selectedPromotionImage = promoImg
                                        },
                                    contentAlignment = Alignment.BottomEnd
                                ) {
                                    PromoImageLoader(url = promoImg)
                                    Row(
                                        modifier = Modifier
                                            .padding(10.dp)
                                            .background(Color.Black.copy(alpha = 0.60f), CircleShape)
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(Icons.Default.OpenInFull, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                                        Text("View", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }
                            }
                        }
                    }

                    MerchantCardView()

                    if (infoView.isMapPin) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                            Button(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    val lat = infoView.mapLatitude
                                    val lon = infoView.mapLongitude
                                    if (lat != null && lon != null) {
                                        val uri = Uri.parse("google.navigation:q=$lat,$lon")
                                        val intent = Intent(Intent.ACTION_VIEW, uri)
                                        intent.setPackage("com.google.android.apps.maps")
                                        if (intent.resolveActivity(context.packageManager) != null) {
                                            context.startActivity(intent)
                                        } else {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://maps.google.com/?q=$lat,$lon")))
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f).height(56.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(0.1f), contentColor = Color(0xFF387DFF)),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Icon(Icons.Default.LocationOn, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Directions", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }

                            Button(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    showReportSheet = true
                                },
                                modifier = Modifier.size(56.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color.Red.copy(0.15f), contentColor = Color.Red),
                                shape = RoundedCornerShape(16.dp),
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Icon(Icons.Default.Flag, contentDescription = null, modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                }

                HorizontalDivider(color = Color.White.copy(alpha = 0.18f))

                Box(modifier = Modifier.padding(start = 20.dp, top = 14.dp, end = 20.dp, bottom = 18.dp)) {
                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            infoView.dismissLandmark()
                        },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text("Close", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (selectedPromotionImage != null) {
        Dialog(
            onDismissRequest = { selectedPromotionImage = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Spacer(Modifier.width(48.dp))
                        Text("Promotion Image", color = Color.White, fontWeight = FontWeight.Bold)
                        TextButton(onClick = { selectedPromotionImage = null }) {
                            Text("Done", color = Color(0xFF387DFF), fontWeight = FontWeight.Bold)
                        }
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PromoImageLoader(url = selectedPromotionImage!!, contentScale = ContentScale.Fit, failureLabel = "Could not load image")
                    }
                }
            }
        }
    }

    if (showReportSheet) {
        MapReportSheet(
            landmarkId = infoView.landmarkId,
            landmarkLabel = infoView.landmarkName,
            reportedOwnerId = infoView.reportedOwnerId ?: "unknown",
            userEmail = resolvedUserEmail,
            onDismiss = { showReportSheet = false }
        )
    }
}

@Composable
fun PromoImageLoader(
    url: String,
    contentScale: ContentScale = ContentScale.Fit,
    failureLabel: String = "Promotion image unavailable",
) {
    var bitmap by remember(url) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(url) { mutableStateOf(true) }

    LaunchedEffect(url) {
        isLoading = true
        bitmap = null
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                URL(url).openStream().use { stream -> BitmapFactory.decodeStream(stream) }
            }.getOrNull()
        }
        bitmap = decoded
        isLoading = false
    }

    if (isLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
        }
    } else if (bitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale
        )
    } else {
        Box(modifier = Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.06f)), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(Icons.Default.Image, contentDescription = null, tint = Color.White.copy(alpha = 0.65f), modifier = Modifier.size(28.dp))
                Text(failureLabel, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.65f))
            }
        }
    }
}
