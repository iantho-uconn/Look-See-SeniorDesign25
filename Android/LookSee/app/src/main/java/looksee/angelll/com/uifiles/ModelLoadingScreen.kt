package looksee.angelll.com.uifiles

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CancellationException

import looksee.angelll.com.models.ModelAutoRefreshService

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import looksee.angelll.com.detection.*
import looksee.angelll.com.models.*

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun ModelLoadingScreen(
    onComplete: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val modelService = remember { ModelService.shared(context) }
    val locationManager = remember { LocationManager(context) }

    val opacity = remember { Animatable(0f) }
    var statusMessage by remember { mutableStateOf("Getting your location…") }
    var failed by remember { mutableStateOf(false) }
    var showLoadingUI by remember { mutableStateOf(false) }
    var hasCompleted by remember { mutableStateOf(false) }
    var isLoadingModels by remember { mutableStateOf(false) }

    fun finishAndContinue(fadeOut: Boolean) {
        if (hasCompleted) return
        hasCompleted = true
        coroutineScope.launch {
            if (fadeOut) {
                opacity.animateTo(0f, tween(300))
            }
            onComplete()
        }
    }

    suspend fun startLoading() {
        if (hasCompleted || isLoadingModels) return
        if (!locationManager.hasLocationPermission()) {
            failed = true
            statusMessage = "Location access is required to load nearby models. Tap Retry to enable location."
            return
        }
        isLoadingModels = true
        try {
            failed = false
            statusMessage = "Getting your location…"
            locationManager.start()

            var attempts = 0
            while (!hasCompleted && locationManager.state.value !is LookSeeLocationState.Ready) {
                val current = locationManager.state.value
                if (current is LookSeeLocationState.Unavailable) {
                    failed = true
                    statusMessage = current.message
                    return
                }
                delay(250)
                attempts++
                if (attempts > 40) {
                    failed = true
                    statusMessage = "Could not get your location. Make sure location access is enabled."
                    return
                }
            }

            if (hasCompleted) return

            val readyState = locationManager.state.value as? LookSeeLocationState.Ready
            val fix = readyState?.fix
            if (fix == null) {
                failed = true
                statusMessage = "Location unavailable. Please try again."
                return
            }

            ModelAutoRefreshService.shared(context).updateLocation(fix.latitude, fix.longitude)
            statusMessage = "Finding models for your area…"
            modelService.loadModels(latitude = fix.latitude, longitude = fix.longitude)

            if (hasCompleted) return

            val finalState = modelService.state.value
            if (finalState is ModelState.Failed) {
                if (finalState.message.contains("coroutine", ignoreCase = true) ||
                    finalState.message.contains("cancel", ignoreCase = true)) {
                    return
                }
                failed = true
                statusMessage = finalState.message
            } else if (finalState is ModelState.Loaded) {
                val models = finalState.models
                when (val reason = modelService.pullReason.value) {
                    is ModelPullReason.None -> {
                        finishAndContinue(fadeOut = true)
                    }
                    is ModelPullReason.Single -> {
                        val model = models[0]
                        statusMessage = "Loaded ${model.name} · Cluster ${model.clusterId}\n${reason.reason}"
                        delay(500)
                        finishAndContinue(fadeOut = true)
                    }
                    is ModelPullReason.Multiple -> {
                        val names = models.joinToString { it.name }
                        val clusterIds = models.map { it.clusterId }.distinct().sorted().joinToString()
                        statusMessage = "Loaded ${models.size} models: $names\nClusters: $clusterIds"
                        delay(500)
                        finishAndContinue(fadeOut = true)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            isLoadingModels = false
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            locationManager.hasLocationPermission()
        if (granted) {
            failed = false
            statusMessage = "Getting your location…"
            coroutineScope.launch { startLoading() }
        } else {
            failed = true
            statusMessage = "Location access is required to load nearby models. Tap Retry to allow access."
        }
    }

    DisposableEffect(locationManager) {
        onDispose { locationManager.close() }
    }

    LaunchedEffect(Unit) {
        opacity.animateTo(1f, tween(300))
        if (locationManager.hasLocationPermission()) {
            startLoading()
        } else {
            statusMessage = "Requesting location access…"
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D0F17))
            .alpha(opacity.value)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AnimatedBackground(showLoadingUI = showLoadingUI)
        }

        // Center Glow
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(300.dp)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF387DFF).copy(alpha = 0.12f), Color.Transparent)
                    ),
                    shape = CircleShape
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.weight(1f))

            LoadingAnimationScreen(
                animationFinished = true,
                onFinished = {
                    showLoadingUI = true
                }
            )

            Spacer(modifier = Modifier.weight(1f))

            Column(
                modifier = Modifier.padding(bottom = 44.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (failed) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = Color(0xFFFFA500),
                        modifier = Modifier.size(28.dp)
                    )

                    Text(
                        text = statusMessage,
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 40.dp)
                    )

                    Button(
                        onClick = {
                            if (locationManager.hasLocationPermission()) {
                                coroutineScope.launch { startLoading() }
                            } else {
                                failed = false
                                statusMessage = "Requesting location access…"
                                locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                    )
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF387DFF)),
                        contentPadding = PaddingValues(horizontal = 32.dp, vertical = 12.dp)
                    ) {
                        Text("Retry", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Text(
                        text = statusMessage,
                        color = Color.White.copy(alpha = 0.5f),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 40.dp)
                    )
                }

                OutlinedButton(
                    onClick = { finishAndContinue(fadeOut = false) },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color.White.copy(alpha = 0.05f),
                        contentColor = Color.White.copy(alpha = 0.7f)
                    ),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = "Continue without model",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Text(
                text = "Copyright © 2026 Information Outpost, LLC. All rights reserved.",
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.9f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp, start = 20.dp, end = 20.dp)
            )
        }
    }
}