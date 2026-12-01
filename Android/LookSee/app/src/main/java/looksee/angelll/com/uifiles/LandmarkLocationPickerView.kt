package looksee.angelll.com.uifiles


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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.maps.android.compose.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.location.Geocoder
import android.os.Build
import looksee.angelll.com.ui.theme.AppleBlue
import looksee.angelll.com.R

@Composable
fun getAddressFromLatLng(lat: Double, lon: Double): String {
    val context = LocalContext.current
    var addressText by remember { mutableStateOf("Pinned Location") }
    
    LaunchedEffect(lat, lon) {
        withContext(Dispatchers.IO) {
            try {
                val geocoder = Geocoder(context, java.util.Locale.getDefault())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    geocoder.getFromLocation(lat, lon, 1) { addresses ->
                        val address = addresses.firstOrNull()
                        val name = address?.thoroughfare ?: address?.featureName
                        val sub = address?.subThoroughfare ?: ""
                        addressText = if (name != null) {
                            if (sub.isNotEmpty()) "$sub $name" else name
                        } else {
                            "Pinned Location"
                        }
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val addresses = geocoder.getFromLocation(lat, lon, 1)
                    val address = addresses?.firstOrNull()
                    val name = address?.thoroughfare ?: address?.featureName
                    val sub = address?.subThoroughfare ?: ""
                    addressText = if (name != null) {
                        if (sub.isNotEmpty()) "$sub $name" else name
                    } else {
                        "Pinned Location"
                    }
                }
            } catch (e: Exception) {
                addressText = "Pinned Location"
            }
        }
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
        MapStyleOptions.loadRawResourceStyle(context, R.raw.map_style)
    }

    val currentTarget = cameraPositionState.position.target

    val farMoveThresholdMeters = 1609.34
    val distanceMoved = remember(currentTarget, initialLatitude, initialLongitude) {
        if (initialLatitude == null || initialLongitude == null) return@remember 0.0
        val results = FloatArray(1)
        android.location.Location.distanceBetween(
            initialLatitude, initialLongitude, currentTarget.latitude, currentTarget.longitude, results
        )
        results[0].toDouble()
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = !isSaving, dismissOnClickOutside = !isSaving)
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
                        icon = com.google.android.gms.maps.model.BitmapDescriptorFactory.defaultMarker(com.google.android.gms.maps.model.BitmapDescriptorFactory.HUE_AZURE),
                        alpha = 0.6f
                    )
                }
            }

            // Center Pin
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.LocationOn,
                    contentDescription = null,
                    tint = AppleBlue,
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
                Icon(Icons.Default.MyLocation, contentDescription = "My Location", tint = Color.Black)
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
                            .background(AppleBlue.copy(alpha = 0.12f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Place, contentDescription = null, tint = AppleBlue)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        val addressStr = getAddressFromLatLng(currentTarget.latitude, currentTarget.longitude)
                        Text(
                            addressStr,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                String.format(java.util.Locale.US, "%.6f, %.6f", currentTarget.latitude, currentTarget.longitude),
                                fontSize = 12.sp,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                color = Color.Gray
                            )
                            if (distanceMoved >= 5.0) {
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .background(AppleBlue.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    val feet = distanceMoved * 3.28084
                                    val distStr = if (feet < 1000) {
                                        "Moved ${feet.toInt()} ft"
                                    } else {
                                        val miles = distanceMoved / 1609.34
                                        String.format(java.util.Locale.US, "Moved %.2f mi", miles)
                                    }
                                    Text(distStr, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = AppleBlue)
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
                    colors = ButtonDefaults.buttonColors(containerColor = AppleBlue),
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
                    Spacer(Modifier.height(12.dp))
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
                title = { Text("Significant Move Detected", fontWeight = FontWeight.Bold) },
                text = { Text("You've moved this landmark far from its original location. Because it is already trained in the LookSee AI model, it may take 24-48 hours for its new location to correctly register for live camera scanning. Would you like to hide its map pin until the new location is fully trained?") },
                confirmButton = {
                    TextButton(onClick = {
                        showWarningAlert = false
                        onConfirm(currentTarget.latitude, currentTarget.longitude, false)
                    }) { Text("Move & Hide on Map", color = AppleBlue, fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showWarningAlert = false
                        onConfirm(currentTarget.latitude, currentTarget.longitude, true)
                    }) { Text("Keep Map Pin Visible", color = AppleBlue) }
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
        MapStyleOptions.loadRawResourceStyle(context, R.raw.map_style)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.Gray, modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(modifier = Modifier.height(8.dp))
        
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
                )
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
                    tint = AppleBlue,
                    modifier = Modifier.size(36.dp).offset(y = (-18).dp)
                )
            }
            
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(
                        brush = androidx.compose.ui.graphics.Brush.verticalGradient(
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
