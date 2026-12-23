package looksee.angelll.com.uifiles

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.maps.android.compose.*
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import looksee.angelll.com.R
import looksee.angelll.com.ui.theme.LookSeeBlue

private fun formatAddress(address: Address?): String {
    val name = address?.thoroughfare ?: address?.featureName
    val sub = address?.subThoroughfare ?: ""
    return if (!name.isNullOrBlank()) {
        if (sub.isNotBlank()) "$sub $name" else name
    } else {
        "Pinned Location"
    }
}

private suspend fun reverseGeocodeAddress(context: Context, lat: Double, lon: Double): String =
    withContext(Dispatchers.IO) {
        try {
            if (!Geocoder.isPresent()) return@withContext "Pinned Location"
            val geocoder = Geocoder(context, Locale.getDefault())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { continuation ->
                    geocoder.getFromLocation(
                        lat,
                        lon,
                        1,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (continuation.isActive) {
                                    continuation.resume(formatAddress(addresses.firstOrNull()))
                                }
                            }

                            override fun onError(errorMessage: String?) {
                                if (continuation.isActive) {
                                    continuation.resume("Pinned Location")
                                }
                            }
                        }
                    )
                }
            } else {
                @Suppress("DEPRECATION")
                val addresses = geocoder.getFromLocation(lat, lon, 1)
                formatAddress(addresses?.firstOrNull())
            }
        } catch (_: Exception) {
            "Pinned Location"
        }
    }

@Composable
fun getAddressFromLatLng(lat: Double, lon: Double, isMoving: Boolean = false): String {
    val context = LocalContext.current
    var addressText by remember { mutableStateOf("Pinned Location") }

    LaunchedEffect(lat, lon, isMoving) {
        if (isMoving) return@LaunchedEffect
        delay(350)
        addressText = reverseGeocodeAddress(context, lat, lon)
    }
    return addressText
}

enum class LandmarkLocationPickerMode {
    UPLOAD, EDIT_EXISTING_UNTRAINED, EDIT_EXISTING_TRAINED
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LandmarkLocationPickerSheet(
    initialLatitude: Double?,
    initialLongitude: Double?,
    userLatitude: Double?,
    userLongitude: Double?,
    mode: LandmarkLocationPickerMode,
    navigationTitle: String,
    confirmButtonTitle: String,
    isSaving: Boolean,
    saveErrorMessage: String?,
    onConfirm: (Double, Double, Boolean?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val fallbackLat = userLatitude ?: 37.7749
    val fallbackLon = userLongitude ?: -122.4194

    val startLat = initialLatitude ?: fallbackLat
    val startLon = initialLongitude ?: fallbackLon

    var showWarningAlert by remember { mutableStateOf(false) }

    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(startLat, startLon), 18f)
    }

    val mapStyleOptions = remember {
        runCatching { MapStyleOptions.loadRawResourceStyle(context, R.raw.map_style) }.getOrNull()
    }

    val currentTarget = cameraPositionState.position.target
    val isMapMoving = cameraPositionState.isMoving
    val addressStr = getAddressFromLatLng(currentTarget.latitude, currentTarget.longitude, isMoving = isMapMoving)

    val farMoveThresholdMeters = 1609.34
    val distanceMoved = remember(currentTarget, initialLatitude, initialLongitude) {
        if (initialLatitude == null || initialLongitude == null) return@remember 0.0
        val results = FloatArray(1)
        android.location.Location.distanceBetween(
            initialLatitude, initialLongitude, currentTarget.latitude, currentTarget.longitude, results
        )
        results[0].toDouble()
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !isSaving,
            dismissOnClickOutside = !isSaving
        )
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(navigationTitle, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF14141F)),
                    navigationIcon = {
                        IconButton(onClick = onDismiss, enabled = !isSaving) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                        }
                    }
                )
            },
            containerColor = Color(0xFF14141F)
        ) { paddingValues ->
            Box(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
                GoogleMap(
                    modifier = Modifier.fillMaxSize(),
                    cameraPositionState = cameraPositionState,
                    properties = MapProperties(mapStyleOptions = mapStyleOptions, isMyLocationEnabled = false),
                    uiSettings = MapUiSettings(
                        myLocationButtonEnabled = false,
                        compassEnabled = true,
                        zoomControlsEnabled = false
                    )
                ) {
                    if (initialLatitude != null && initialLongitude != null && distanceMoved > 15.0) {
                        Marker(
                            state = rememberUpdatedMarkerState(position = LatLng(initialLatitude, initialLongitude)),
                            title = "Original",
                            icon = BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE),
                            alpha = 0.6f
                        )
                    }
                }

                // Center Pin + Exact Ground Dot
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                    )
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = LookSeeBlue,
                        modifier = Modifier.size(48.dp).offset(y = (-24).dp)
                    )
                }

                // Re-center button
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.9f))
                        .clickable {
                            coroutineScope.launch {
                                val target = if (userLatitude != null && userLongitude != null) {
                                    LatLng(userLatitude, userLongitude)
                                } else {
                                    LatLng(startLat, startLon)
                                }
                                cameraPositionState.animate(CameraUpdateFactory.newLatLngZoom(target, 18f))
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = "Re-center", tint = Color.Black)
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 24.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFF1C1C1E))
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(24.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Address/Coordinate Header
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .background(LookSeeBlue.copy(alpha = 0.12f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Place, contentDescription = null, tint = LookSeeBlue)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isMapMoving) "Moving pin..." else addressStr,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    String.format(Locale.US, "%.6f, %.6f", currentTarget.latitude, currentTarget.longitude),
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color.Gray
                                )
                                if (distanceMoved >= 5.0) {
                                    Spacer(Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .background(LookSeeBlue.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        val feet = distanceMoved * 3.28084
                                        val distStr = if (feet < 1000) {
                                            "Moved ${feet.toInt()} ft"
                                        } else {
                                            val miles = distanceMoved / 1609.34
                                            String.format(Locale.US, "Moved %.2f mi", miles)
                                        }
                                        Text(distStr, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = LookSeeBlue)
                                    }
                                }
                            }
                        }
                    }

                    if (mode == LandmarkLocationPickerMode.EDIT_EXISTING_TRAINED && distanceMoved > farMoveThresholdMeters) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFFFFA500).copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFFA500), modifier = Modifier.size(16.dp))
                            Text(
                                "Moving over 1 mile may place this landmark in a new cluster and require overnight AR retraining.",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.Gray,
                                lineHeight = 16.sp
                            )
                        }
                    }

                    Button(
                        onClick = {
                            if (mode == LandmarkLocationPickerMode.EDIT_EXISTING_TRAINED && distanceMoved > farMoveThresholdMeters) {
                                showWarningAlert = true
                            } else {
                                onConfirm(currentTarget.latitude, currentTarget.longitude, null)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        enabled = !isSaving,
                        colors = ButtonDefaults.buttonColors(containerColor = LookSeeBlue),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        if (isSaving) CircularProgressIndicator(color = Color.White, modifier = Modifier.size(24.dp))
                        else {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(confirmButtonTitle, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }

                    saveErrorMessage?.let {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = Color.Red, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(it, color = Color.Red, fontSize = 13.sp)
                        }
                    }
                    Spacer(modifier = Modifier.navigationBarsPadding())
                }
            }

            if (showWarningAlert) {
                AlertDialog(
                    onDismissRequest = { if (!isSaving) showWarningAlert = false },
                    containerColor = Color(0xFF1C1C1E),
                    titleContentColor = Color.White,
                    textContentColor = Color.LightGray,
                    title = { Text("Significant Move Detected", fontWeight = FontWeight.Bold) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "You've moved this landmark more than 1 mile from its original location. Because it is already trained in the LookSee AI model, it may take 24-48 hours for its new location to register for live camera scanning. Would you like to hide its map pin until the new location is fully trained?"
                            )
                            Button(
                                onClick = {
                                    showWarningAlert = false
                                    onConfirm(currentTarget.latitude, currentTarget.longitude, false)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = LookSeeBlue)
                            ) {
                                Text("Move & Hide on Map", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                            Button(
                                onClick = {
                                    showWarningAlert = false
                                    onConfirm(currentTarget.latitude, currentTarget.longitude, true)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.1f))
                            ) {
                                Text("Keep Map Pin Visible", color = Color.White, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = {
                        TextButton(onClick = { showWarningAlert = false }) {
                            Text("Cancel", color = Color.Gray, fontWeight = FontWeight.SemiBold)
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun LandmarkLocationPreviewCard(
    latitude: Double,
    longitude: Double,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val mapStyleOptions = remember {
        runCatching { MapStyleOptions.loadRawResourceStyle(context, R.raw.map_style) }.getOrNull()
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (title.isNotBlank()) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.Gray, modifier = Modifier.padding(horizontal = 16.dp))
            Spacer(modifier = Modifier.height(8.dp))
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .height(140.dp)
                .clip(RoundedCornerShape(16.dp))
                .border(1.dp, Color.White.copy(alpha = 0.1f), RoundedCornerShape(16.dp))
        ) {
            val cameraPositionState = rememberCameraPositionState {
                position = CameraPosition.fromLatLngZoom(LatLng(latitude, longitude), 16f)
            }

            LaunchedEffect(latitude, longitude) {
                cameraPositionState.position = CameraPosition.fromLatLngZoom(LatLng(latitude, longitude), 16f)
            }

            GoogleMap(
                modifier = Modifier.fillMaxSize(),
                cameraPositionState = cameraPositionState,
                properties = MapProperties(mapStyleOptions = mapStyleOptions),
                uiSettings = MapUiSettings(
                    zoomControlsEnabled = false,
                    scrollGesturesEnabled = false,
                    zoomGesturesEnabled = false,
                    tiltGesturesEnabled = false,
                    rotationGesturesEnabled = false,
                    compassEnabled = false
                ),
                onMapClick = { onClick() }
            )

            // Map Overlay
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.2f))
                    .clickable { onClick() }
            )

            // Center Pin
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.LocationOn,
                    contentDescription = null,
                    tint = LookSeeBlue,
                    modifier = Modifier.size(36.dp).offset(y = (-18).dp)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))
                        )
                    )
                    .padding(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Place, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(subtitle, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}