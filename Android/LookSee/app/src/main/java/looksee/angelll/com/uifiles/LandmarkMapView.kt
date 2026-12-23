package looksee.angelll.com.uifiles

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.DisposableEffect
import androidx.core.content.ContextCompat
import looksee.angelll.com.services.LookSeeFirebaseMessagingService

import android.util.Log
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.maps.android.compose.*
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import looksee.angelll.com.R
import looksee.angelll.com.detection.*
import looksee.angelll.com.models.*
import looksee.angelll.com.services.*
import looksee.angelll.com.ui.theme.LookSeeBlue
import looksee.angelll.com.ui.theme.AppleOrange
import looksee.angelll.com.viewmodels.*

private fun mapFilterBlockReason(
    landmark: NearbyLandmark,
    inactiveIds: Set<String>,
    hiddenIds: Set<String>,
    infoView: VariableContainer
): String? {
    // 1. Must have a valid trained clusterId and not be processing
    val cluster = landmark.clusterId?.trim().orEmpty()
    if (cluster.isEmpty()) return "missing_clusterId"
    if (landmark.isProcessing == true) return "isProcessing=true"

    val isLocallyModified = infoView.isLocallyModified(landmark.landmarkId)
    val isLocallyInactive = inactiveIds.contains(landmark.landmarkId) ||
            VariableContainer.isLandmarkInactive(landmark.landmarkId)
    val isLocallyHidden = hiddenIds.contains(landmark.landmarkId) ||
            VariableContainer.isLandmarkHiddenOnMap(landmark.landmarkId)

    // 2. Strict allowlist: status must be "ACTIVE" (or "INACTIVE" only if locally re-enabled)
    val normalizedStatus = landmark.status?.trim()?.uppercase().orEmpty()
    val statusAllowed = normalizedStatus == "ACTIVE" ||
            (normalizedStatus == "INACTIVE" && isLocallyModified && !isLocallyInactive)
    if (!statusAllowed) return "status=$normalizedStatus"

    // 3. Must be active and visible on map (respecting immediate local toggles)
    val isActive: Boolean
    val isVisible: Boolean
    if (isLocallyModified) {
        isActive = !isLocallyInactive
        isVisible = !isLocallyHidden
    } else {
        isActive = (landmark.isActive ?: true) && !isLocallyInactive
        isVisible = (landmark.isVisibleOnMap ?: true) && !isLocallyHidden
    }

    if (!isActive) return "inactive(localMod=$isLocallyModified,backend=${landmark.isActive})"
    if (!isVisible) return "hiddenOnMap(localMod=$isLocallyModified,backend=${landmark.isVisibleOnMap})"
    return null
}

private fun isTrainedAndActiveForMap(
    landmark: NearbyLandmark,
    inactiveIds: Set<String>,
    hiddenIds: Set<String>,
    infoView: VariableContainer
): Boolean = mapFilterBlockReason(landmark, inactiveIds, hiddenIds, infoView) == null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LandmarkMapScreen(
    vm: AuthViewModel,
    nearbyService: NearbyLandmarkService,
    locationManager: LocationManager,
    onSwipeToScan: () -> Unit,
    paddingValues: PaddingValues = PaddingValues(0.dp)
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val infoView = remember { VariableContainer.shared }
    val coroutineScope = rememberCoroutineScope()

    val rawLandmarks by nearbyService.items.collectAsState()
    val locationState by locationManager.state.collectAsState()

    var showFilterSheet by remember { mutableStateOf(false) }
    var searchText by remember { mutableStateOf("") }

    var isGlobalSearch by remember { mutableStateOf(false) }
    var searchRadiusMiles by remember { mutableFloatStateOf(10.0f) }
    var myUploadsOnly by remember { mutableStateOf(false) }
    var promotedOnly by remember { mutableStateOf(false) }
    val selectedClusters = remember { mutableStateListOf<String>() }

    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(37.7749, -122.4194), 13f)
    }

    val filterSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hasCompletedInitialFetch by remember { mutableStateOf(false) }

    LaunchedEffect(rawLandmarks) {
        VariableContainer.initialize(context)
        infoView.allLandmarks = rawLandmarks
    }

    // Diagnostic log to pinpoint why any landmark is visible or hidden on the map
    LaunchedEffect(rawLandmarks, infoView.inactiveLandmarkIds, infoView.hiddenMapLandmarkIds) {
        Log.d("LookSee_MapFilter", "Received ${rawLandmarks.size} raw landmarks from /landmarks/map")
        rawLandmarks.forEach { landmark ->
            val reason = mapFilterBlockReason(
                landmark,
                infoView.inactiveLandmarkIds,
                infoView.hiddenMapLandmarkIds,
                infoView
            )
            if (reason != null) {
                Log.d(
                    "LookSee_MapFilter",
                    "HIDDEN '${landmark.label}' (${landmark.landmarkId}): $reason"
                )
            } else {
                Log.d(
                    "LookSee_MapFilter",
                    "VISIBLE '${landmark.label}' (${landmark.landmarkId}) @ ${landmark.latitude},${landmark.longitude}"
                )
            }
        }
    }

    // Base map landmarks independent of searchText so typing never mounts/unmounts MarkerComposables
    val eligibleLandmarks = remember(
        rawLandmarks,
        myUploadsOnly,
        promotedOnly,
        selectedClusters.toList(),
        infoView.inactiveLandmarkIds,
        infoView.hiddenMapLandmarkIds,
        vm.userEmail,
        vm.userId
    ) {
        val prefs = context.getSharedPreferences("LookSeePrefs", android.content.Context.MODE_PRIVATE)
        if (vm.userEmail.isNotEmpty()) {
            prefs.edit().putString("lastKnownEmail", vm.userEmail).apply()
        }
        val currentEmail = vm.userEmail.takeIf { it.isNotEmpty() } ?: prefs.getString("lastKnownEmail", "") ?: ""

        rawLandmarks.filter { landmark ->
            if (!isTrainedAndActiveForMap(landmark, infoView.inactiveLandmarkIds, infoView.hiddenMapLandmarkIds, infoView)) {
                return@filter false
            }

            val cluster = landmark.clusterId?.trim().orEmpty()
            val matchesUser = if (myUploadsOnly) {
                landmark.createdBy.equals(currentEmail, ignoreCase = true) ||
                        (vm.userId.isNotEmpty() && landmark.createdBy == vm.userId)
            } else {
                true
            }
            val matchesPromo = if (promotedOnly) landmark.promotionEnabled else true
            val matchesCluster = if (selectedClusters.isEmpty()) true else cluster in selectedClusters

            matchesUser && matchesPromo && matchesCluster
        }
    }

    val cleanedSearchText = searchText.trim()

    val matchingSearchIds = remember(
        eligibleLandmarks,
        cleanedSearchText,
        infoView.displayNameOverrides
    ) {
        if (cleanedSearchText.isEmpty()) {
            eligibleLandmarks.map { it.landmarkId }.toSet()
        } else {
            eligibleLandmarks
                .filter { landmark ->
                    val resolvedName = infoView.displayNameOverrides[landmark.landmarkId]
                        ?: VariableContainer.getDisplayName(landmark.landmarkId)
                        ?: landmark.label
                    resolvedName.contains(cleanedSearchText, ignoreCase = true) ||
                            landmark.label.contains(cleanedSearchText, ignoreCase = true)
                }
                .map { it.landmarkId }
                .toSet()
        }
    }

    LaunchedEffect(eligibleLandmarks) {
        if (infoView.infoView && infoView.isMapPin && !eligibleLandmarks.any { it.landmarkId == infoView.landmarkId }) {
            infoView.dismissLandmark()
        }
    }

    val availableClusters = remember(
        rawLandmarks,
        infoView.inactiveLandmarkIds,
        infoView.hiddenMapLandmarkIds
    ) {
        rawLandmarks
            .filter { isTrainedAndActiveForMap(it, infoView.inactiveLandmarkIds, infoView.hiddenMapLandmarkIds, infoView) }
            .mapNotNull { it.clusterId?.trim()?.takeIf { c -> c.isNotEmpty() } }
            .distinct()
            .sortedWith { lhs, rhs ->
                val lNum = lhs.toIntOrNull()
                val rNum = rhs.toIntOrNull()
                if (lNum != null && rNum != null) lNum.compareTo(rNum) else lhs.compareTo(rhs)
            }
    }

    val mapStyleOptions = remember {
        runCatching { MapStyleOptions.loadRawResourceStyle(context, R.raw.map_style) }.getOrNull()
    }

    var hasSetInitialCameraPosition by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        VariableContainer.initialize(context)
        val prefs = context.getSharedPreferences("LookSeePrefs", android.content.Context.MODE_PRIVATE)
        if (vm.userEmail.isNotEmpty()) {
            prefs.edit().putString("lastKnownEmail", vm.userEmail).apply()
        }
        vm.fetchUserEmail()
        if (locationManager.hasLocationPermission()) {
            locationManager.start()
        }
        val fallbackTarget = cameraPositionState.position.target
        val meters = (if (isGlobalSearch) 50000.0 else searchRadiusMiles.toDouble()) * 1609.34
        nearbyService.fetchNearby(fallbackTarget.latitude, fallbackTarget.longitude, meters)
        hasCompletedInitialFetch = true
    }

    LaunchedEffect(locationState) {
        if (locationState is LookSeeLocationState.Ready && !hasSetInitialCameraPosition) {
            val fix = (locationState as LookSeeLocationState.Ready).fix
            cameraPositionState.position = CameraPosition.fromLatLngZoom(
                LatLng(fix.latitude, fix.longitude), 13f
            )
            hasSetInitialCameraPosition = true

            val meters = (if (isGlobalSearch) 50000.0 else searchRadiusMiles.toDouble()) * 1609.34
            nearbyService.fetchNearby(fix.latitude, fix.longitude, meters)
            hasCompletedInitialFetch = true
        }
    }

    LaunchedEffect(cameraPositionState.isMoving) {
        if (!cameraPositionState.isMoving) {
            val target = cameraPositionState.position.target
            val meters = (if (isGlobalSearch) 50000.0 else searchRadiusMiles.toDouble()) * 1609.34
            nearbyService.fetchNearby(target.latitude, target.longitude, meters)
        }
    }

    // Re-sync with /landmarks/map after local Active, Map-Visibility, or Coordinate edits so unhidden or moved pins update
    LaunchedEffect(
        infoView.inactiveLandmarkIds,
        infoView.hiddenMapLandmarkIds,
        infoView.coordinateOverrides,
        infoView.displayNameOverrides
    ) {
        if (!hasCompletedInitialFetch) return@LaunchedEffect
        delay(900)
        val target = cameraPositionState.position.target
        val meters = (if (isGlobalSearch) 50000.0 else searchRadiusMiles.toDouble()) * 1609.34
        nearbyService.fetchNearby(target.latitude, target.longitude, meters)
    }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val target = cameraPositionState.position.target
                val meters = (if (isGlobalSearch) 50000.0 else searchRadiusMiles.toDouble()) * 1609.34
                coroutineScope.launch {
                    nearbyService.fetchNearby(target.latitude, target.longitude, meters)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(LookSeeFirebaseMessagingService.ACTION_MODERATION_PUSH_RECEIVED)
            addAction(LookSeeFirebaseMessagingService.ACTION_MODERATION_PUSH_TAPPED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        GoogleMap(
            modifier = Modifier.fillMaxSize(),
            cameraPositionState = cameraPositionState,
            properties = MapProperties(
                isMyLocationEnabled = locationState !is LookSeeLocationState.PermissionRequired,
                mapStyleOptions = mapStyleOptions
            ),
            uiSettings = MapUiSettings(
                myLocationButtonEnabled = false,
                compassEnabled = true,
                zoomControlsEnabled = false,
                scrollGesturesEnabled = true,
                tiltGesturesEnabled = true,
                zoomGesturesEnabled = true,
                rotationGesturesEnabled = true
            ),
            onMapClick = { focusManager.clearFocus() }
        ) {
            eligibleLandmarks.forEach { landmark ->
                key(landmark.landmarkId) {
                    val isSelected = infoView.infoView && infoView.landmarkId == landmark.landmarkId
                    val isSearchVisible = landmark.landmarkId in matchingSearchIds
                    val overrideCoords = infoView.coordinateOverrides[landmark.landmarkId]
                        ?: VariableContainer.getCoordinates(landmark.landmarkId)
                    val markerLat = overrideCoords?.first ?: landmark.latitude
                    val markerLon = overrideCoords?.second ?: landmark.longitude
                    val state = rememberUpdatedMarkerState(
                        position = LatLng(markerLat, markerLon)
                    )

                    MarkerComposable(
                        keys = arrayOf<Any>(landmark.landmarkId, landmark.promotionEnabled, isSelected),
                        state = state,
                        visible = isSearchVisible,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            focusManager.clearFocus()
                            infoView.presentNearbyLandmark(landmark)
                            true
                        }
                    ) {
                        LandmarkMarker(
                            landmark = landmark,
                            isSelected = isSelected
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 80.dp, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Search Bar
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xB32C2C2E),
                shape = RoundedCornerShape(20.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, tint = LookSeeBlue, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchText.isEmpty()) {
                            Text("Search landmarks...", color = Color.Gray, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                        BasicTextField(
                            value = searchText,
                            onValueChange = { searchText = it },
                            singleLine = true,
                            maxLines = 1,
                            textStyle = TextStyle(color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                            modifier = Modifier.fillMaxWidth(),
                            cursorBrush = SolidColor(LookSeeBlue),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    focusManager.clearFocus()
                                    val firstMatch = eligibleLandmarks.firstOrNull { it.landmarkId in matchingSearchIds }
                                    if (firstMatch != null) {
                                        val coords = infoView.coordinateOverrides[firstMatch.landmarkId]
                                            ?: VariableContainer.getCoordinates(firstMatch.landmarkId)
                                        val targetLat = coords?.first ?: firstMatch.latitude
                                        val targetLon = coords?.second ?: firstMatch.longitude
                                        coroutineScope.launch {
                                            cameraPositionState.animate(
                                                CameraUpdateFactory.newLatLngZoom(
                                                    LatLng(targetLat, targetLon), 17f
                                                ),
                                                1000
                                            )
                                        }
                                    }
                                }
                            )
                        )
                    }
                    if (searchText.isNotEmpty()) {
                        Icon(
                            Icons.Default.Cancel,
                            contentDescription = "Clear",
                            tint = Color.Gray,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    searchText = ""
                                }
                        )
                    }
                }
            }

            // Filter FAB
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(Color(0xB32C2C2E))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        focusManager.clearFocus()
                        showFilterSheet = true
                    },
                contentAlignment = Alignment.Center
            ) {
                BadgedBox(badge = {
                    if (myUploadsOnly || promotedOnly || selectedClusters.isNotEmpty()) {
                        Badge(
                            containerColor = AppleOrange,
                            modifier = Modifier.size(14.dp).offset(x = (-2).dp, y = 2.dp)
                        )
                    }
                }) {
                    Icon(Icons.Default.Tune, contentDescription = "Filter", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
        }

        // Left-edge swipe zone back to Scan tab
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxHeight()
                .width(40.dp)
                .background(Color.Transparent)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        if (dragAmount.x > 20f) {
                            change.consume()
                            onSwipeToScan()
                        }
                    }
                }
        )

        if (infoView.infoView) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.35f)
                    .align(Alignment.BottomCenter)
                    .background(Color.Transparent)
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            if (dragAmount.y > 15f) {
                                change.consume()
                                infoView.infoView = false
                            }
                        }
                    }
            )
        }
    }

    if (showFilterSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                showFilterSheet = false
                val target = cameraPositionState.position.target
                val meters = (if (isGlobalSearch) 50000.0 else searchRadiusMiles.toDouble()) * 1609.34
                coroutineScope.launch {
                    nearbyService.fetchNearby(target.latitude, target.longitude, meters)
                }
            },
            sheetState = filterSheetState,
            containerColor = Color(0xFF0F0F1A),
            dragHandle = { BottomSheetDefaults.DragHandle() },
            scrimColor = Color.Black.copy(alpha = 0.5f)
        ) {
            FilterMenuContent(
                isGlobalSearch = isGlobalSearch,
                onGlobalSearchChange = { isGlobalSearch = it },
                searchRadiusMiles = searchRadiusMiles,
                onSearchRadiusChange = { searchRadiusMiles = it },
                myUploadsOnly = myUploadsOnly,
                onMyUploadsChange = { myUploadsOnly = it },
                promotedOnly = promotedOnly,
                onPromotedChange = { promotedOnly = it },
                availableClusters = availableClusters,
                selectedClusters = selectedClusters,
                onToggleCluster = { clusterId ->
                    if (selectedClusters.contains(clusterId)) {
                        selectedClusters.remove(clusterId)
                    } else {
                        selectedClusters.add(clusterId)
                    }
                },
                onClearClusters = { selectedClusters.clear() },
                onApply = {
                    showFilterSheet = false
                    val target = cameraPositionState.position.target
                    val meters = (if (isGlobalSearch) 50000.0 else searchRadiusMiles.toDouble()) * 1609.34
                    coroutineScope.launch {
                        nearbyService.fetchNearby(target.latitude, target.longitude, meters)
                    }
                }
            )
        }
    }
}

@Composable
fun LandmarkMarker(landmark: NearbyLandmark, isSelected: Boolean) {
    val scale by animateFloatAsState(targetValue = if (isSelected) 1.3f else 1.0f, label = "marker_scale")

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(60.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.scale(scale)
        ) {
            if (landmark.promotionEnabled) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .shadow(4.dp, CircleShape)
                        .background(AppleOrange, CircleShape)
                        .border(2.dp, Color.White, CircleShape)
                ) {
                    Text("👑", fontSize = 18.sp)
                }
                Icon(
                    Icons.Default.ArrowDropDown,
                    contentDescription = null,
                    tint = AppleOrange,
                    modifier = Modifier
                        .size(24.dp)
                        .offset(y = (-10).dp)
                )
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .shadow(4.dp, CircleShape)
                        .background(LookSeeBlue, CircleShape)
                        .border(2.dp, Color.White, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Icon(
                    Icons.Default.ArrowDropDown,
                    contentDescription = null,
                    tint = LookSeeBlue,
                    modifier = Modifier
                        .size(24.dp)
                        .offset(y = (-10).dp)
                )
            }
        }
    }
}

@Composable
fun FilterMenuContent(
    isGlobalSearch: Boolean,
    onGlobalSearchChange: (Boolean) -> Unit,
    searchRadiusMiles: Float,
    onSearchRadiusChange: (Float) -> Unit,
    myUploadsOnly: Boolean,
    onMyUploadsChange: (Boolean) -> Unit,
    promotedOnly: Boolean,
    onPromotedChange: (Boolean) -> Unit,
    availableClusters: List<String>,
    selectedClusters: List<String>,
    onToggleCluster: (String) -> Unit,
    onClearClusters: () -> Unit,
    onApply: () -> Unit
) {
    val focusManager = LocalFocusManager.current
    val haptic = LocalHapticFeedback.current
    val iOSLightBackground = Color(0xFF0F0F1A)
    val iOSCardBackground = Color(0xFF1C1C1E)
    val iOSTextPrimary = Color.White
    val iOSTextSecondary = Color(0xFF8E8E93)

    var radiusText by remember(searchRadiusMiles) { mutableStateOf(searchRadiusMiles.roundToInt().toString()) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(iOSLightBackground)
            .pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text(
                "Map Filters",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = iOSTextPrimary,
                modifier = Modifier.align(Alignment.Center)
            )

            Button(
                onClick = onApply,
                modifier = Modifier.align(Alignment.CenterEnd).height(32.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = LookSeeBlue.copy(alpha = 0.12f),
                    contentColor = LookSeeBlue
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Apply", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            // 1. SEARCH RADIUS
            FilterSection(title = "SEARCH RADIUS", cardColor = iOSCardBackground, titleColor = iOSTextSecondary) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(16.dp)) {
                    Text(
                        "Global Search (Everywhere)",
                        color = iOSTextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = isGlobalSearch,
                        onCheckedChange = onGlobalSearchChange,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = LookSeeBlue)
                    )
                }
                if (!isGlobalSearch) {
                    HorizontalDivider(color = Color.White.copy(alpha = 0.12f), modifier = Modifier.padding(start = 16.dp))
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Distance:",
                                color = iOSTextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = radiusText,
                                onValueChange = { input ->
                                    val digits = input.filter { it.isDigit() }.take(3)
                                    radiusText = digits
                                    digits.toFloatOrNull()?.let { parsed ->
                                        onSearchRadiusChange(parsed.coerceIn(1f, 100f))
                                    }
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                textStyle = TextStyle(
                                    color = iOSTextPrimary,
                                    fontSize = 15.sp,
                                    textAlign = TextAlign.End,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                modifier = Modifier.width(76.dp).heightIn(min = 52.dp),
                                shape = RoundedCornerShape(8.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("mi", color = iOSTextSecondary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = searchRadiusMiles,
                            onValueChange = { onSearchRadiusChange(it.roundToInt().toFloat()) },
                            valueRange = 1f..100f,
                            steps = 98,
                            colors = SliderDefaults.colors(
                                thumbColor = LookSeeBlue,
                                activeTrackColor = LookSeeBlue,
                                inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                            )
                        )
                    }
                }
            }

            // 2. VISIBILITY
            FilterSection(title = "VISIBILITY", cardColor = iOSCardBackground, titleColor = iOSTextSecondary) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        "My Uploads Only",
                        color = iOSTextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = myUploadsOnly,
                        onCheckedChange = onMyUploadsChange,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = LookSeeBlue)
                    )
                }
                HorizontalDivider(color = Color.White.copy(alpha = 0.12f), modifier = Modifier.padding(start = 16.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text(
                        "Promotions Only",
                        color = iOSTextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = promotedOnly,
                        onCheckedChange = onPromotedChange,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = AppleOrange,
                            uncheckedTrackColor = Color.White.copy(alpha = 0.2f)
                        )
                    )
                }
            }

            // 3. FILTER BY CLUSTER
            if (availableClusters.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "FILTER BY CLUSTER",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = iOSTextSecondary
                        )
                        if (selectedClusters.isNotEmpty()) {
                            Text(
                                "Clear",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = AppleOrange,
                                modifier = Modifier.clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onClearClusters()
                                }
                            )
                        }
                    }

                    Surface(
                        color = iOSCardBackground,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            availableClusters.forEachIndexed { index, clusterId ->
                                val isSelected = selectedClusters.contains(clusterId)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onToggleCluster(clusterId)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "Cluster $clusterId",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = iOSTextPrimary
                                    )
                                    Icon(
                                        imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                        contentDescription = null,
                                        tint = if (isSelected) LookSeeBlue else Color.Gray
                                    )
                                }
                                if (index < availableClusters.size - 1) {
                                    HorizontalDivider(
                                        color = Color.White.copy(alpha = 0.12f),
                                        modifier = Modifier.padding(start = 16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
fun FilterSection(
    title: String,
    cardColor: Color = Color.White.copy(alpha = 0.05f),
    titleColor: Color = Color.Gray,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title.uppercase(),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = titleColor,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        Surface(
            color = cardColor,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                content()
            }
        }
    }
}