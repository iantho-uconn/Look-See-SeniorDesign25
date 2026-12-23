package looksee.angelll.com

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.amplifyframework.AmplifyException
import com.amplifyframework.auth.cognito.AWSCognitoAuthPlugin
import com.amplifyframework.core.Amplify
import com.amplifyframework.storage.s3.AWSS3StoragePlugin
import io.sentry.android.core.SentryAndroid
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import looksee.angelll.com.models.AppAttestService
import looksee.angelll.com.models.BusinessLandmark
import looksee.angelll.com.services.AdConsentManager
import looksee.angelll.com.services.LookSeeFirebaseMessagingService
import looksee.angelll.com.ui.theme.LookSeeTheme
import looksee.angelll.com.uifiles.*
import looksee.angelll.com.viewmodels.AuthState
import looksee.angelll.com.viewmodels.AuthViewModel
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.platform.LocalContext

class MainActivity : ComponentActivity() {

    private val authViewModel: AuthViewModel by viewModels()
    private val authState: AuthState by viewModels()

    private val requestNotificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            if (isGranted) {
                Log.i("LookSee_FCM", "✅ POST_NOTIFICATIONS permission granted.")
                authViewModel.syncPushToken()
            } else {
                Log.w("LookSee_FCM", "⚠️ POST_NOTIFICATIONS permission denied.")
            }
        }

    companion object {
        @Volatile
        private var isAmplifyConfigured = false

        @Volatile
        private var isSentryConfigured = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        System.setProperty("java.net.preferIPv4Stack", "true")
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)

        configureAmplify()
        configureSentry()
        AppAttestService.init(applicationContext)
        LookSeeFirebaseMessagingService.ensureNotificationChannel(applicationContext)
        LookSeeFirebaseMessagingService.handleNotificationIntent(applicationContext, intent)
        requestNotificationPermissionIfNeeded()

        AdConsentManager.get(this).start(this)

        setContent {
            LookSeeTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    RootView(vm = authViewModel, authState = authState)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        LookSeeFirebaseMessagingService.handleNotificationIntent(applicationContext, intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun configureAmplify() {
        if (isAmplifyConfigured) return
        try {
            Amplify.addPlugin(AWSCognitoAuthPlugin())
            Amplify.addPlugin(AWSS3StoragePlugin())
            Amplify.configure(applicationContext)
            isAmplifyConfigured = true
            Log.i("AmplifyEngine", "✅ Amplify configured")
        } catch (error: AmplifyException) {
            isAmplifyConfigured = true
            Log.i("AmplifyEngine", "ℹ️ Amplify was already configured.")
        } catch (error: Exception) {
            Log.e("AmplifyEngine", "❌ Failed to configure Amplify", error)
        }
    }

    private fun configureSentry() {
        if (isSentryConfigured) return
        try {
            SentryAndroid.init(applicationContext) { options ->
                options.dsn = BuildConfig.SENTRY_DSN
                options.tracesSampleRate = 1.0
                options.profilesSampleRate = 1.0
            }
            isSentryConfigured = true
            Log.i("SentryEngine", "✅ Sentry configured")
        } catch (error: Exception) {
            Log.e("SentryEngine", "❌ Failed to configure Sentry", error)
        }
    }
}

enum class AppState {
    LoadingModel,
    Login,
    Signup,
    ForgotPassword,
    Main,
    Settings,
    DeepSettings,
    Archive,
    ReportIssue,
    Help,
    PrivacyPolicy,
    TermsOfService,
    ModelSelection,
    BusinessLandmarks,
    BusinessLandmarkDetail,
    AccountSecurity,
    BusinessProfile,
    GuestSignUp,
    ScanHistory,
    BusinessAnalytics,
    BusinessMediaHistory,
    TransactionHistory
}

@Composable
fun RootView(vm: AuthViewModel, authState: AuthState) {
    var appState by rememberSaveable { mutableStateOf(AppState.LoadingModel) }
    val didSignOut by authState.didSignOut.collectAsState(initial = false)
    var selectedLandmark by remember { mutableStateOf<BusinessLandmark?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val context = LocalContext.current

    DisposableEffect(context) {
        val pushReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    LookSeeFirebaseMessagingService.ACTION_DUPLICATE_WARNING_PUSH_TAPPED,
                    LookSeeFirebaseMessagingService.ACTION_MODERATION_PUSH_TAPPED -> {
                        if (appState != AppState.LoadingModel && !LookSeeFirebaseMessagingService.isBusinessLandmarksVisible) {
                            appState = AppState.BusinessLandmarks
                        }
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(LookSeeFirebaseMessagingService.ACTION_DUPLICATE_WARNING_PUSH_TAPPED)
            addAction(LookSeeFirebaseMessagingService.ACTION_MODERATION_PUSH_TAPPED)
        }
        ContextCompat.registerReceiver(context, pushReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            runCatching { context.unregisterReceiver(pushReceiver) }
        }
    }

    LaunchedEffect(appState) {
        if (appState == AppState.Main && !LookSeeFirebaseMessagingService.isBusinessLandmarksVisible) {
            if (LookSeeFirebaseMessagingService.pendingDuplicateWarningLandmarkId != null ||
                LookSeeFirebaseMessagingService.pendingModerationNavigation
            ) {
                appState = AppState.BusinessLandmarks
            }
        }
    }

    LaunchedEffect(didSignOut) {
        if (didSignOut) {
            authState.consumeSignOut()
            appState = AppState.LoadingModel
        }
    }

    var settingsStartWithSubscriptions by rememberSaveable { mutableStateOf(false) }
    var presentBusinessPlansAfterLoad by rememberSaveable { mutableStateOf(false) }
    var isModelLoadingDone by remember { mutableStateOf(false) }
    var isAuthResolutionDone by remember { mutableStateOf(false) }

    fun advanceFromLoadingIfReady() {
        if (!isModelLoadingDone || !isAuthResolutionDone) return
        isModelLoadingDone = false
        isAuthResolutionDone = false
        if (presentBusinessPlansAfterLoad) {
            presentBusinessPlansAfterLoad = false
            settingsStartWithSubscriptions = true
            appState = AppState.Settings
        } else {
            appState = AppState.Main
        }
    }

    LaunchedEffect(appState, vm.isSignedIn) {
        if (appState != AppState.Main) return@LaunchedEffect
        while (true) {
            if (vm.isSignedIn) {
                vm.fetchUserUsageStats()
                if (vm.hasVerifiedSubscriptionStatus) {
                    authState.syncVerifiedTier(vm.isSignedIn, vm.hasActiveSubscription)
                }
            }
            delay(60_000L)
        }
    }

    when (appState) {
        AppState.LoadingModel -> {
            LaunchedEffect(Unit) {
                isModelLoadingDone = false
                isAuthResolutionDone = false
                val signedIn = vm.checkSessionSync()
                authState.resolveTierSync(hasActiveSubscription = signedIn && vm.hasActiveSubscription)
                if (vm.hasVerifiedSubscriptionStatus) {
                    authState.syncVerifiedTier(vm.isSignedIn, vm.hasActiveSubscription)
                }
                Log.i("RootView", "✅ Startup auth resolved (signedIn=$signedIn, sub=${vm.hasActiveSubscription})")
                isAuthResolutionDone = true
                advanceFromLoadingIfReady()
            }

            ModelLoadingScreen(
                onComplete = {
                    Log.i("RootView", "🧠 Model loading finished/bypassed")
                    isModelLoadingDone = true
                    advanceFromLoadingIfReady()
                }
            )
        }

        AppState.Main -> {
            ButtonsScreen(
                vm = vm,
                authState = authState,
                onNavigate = { route ->
                    when (route) {
                        "Settings" -> {
                            settingsStartWithSubscriptions = false
                            appState = AppState.Settings
                        }
                        "BusinessPlans" -> {
                            settingsStartWithSubscriptions = true
                            appState = AppState.Settings
                        }
                        "login" -> appState = AppState.Login
                        "guest_signup" -> appState = AppState.GuestSignUp
                        "BusinessLandmarksView" -> appState = AppState.BusinessLandmarks
                    }
                }
            )
        }

        AppState.Settings -> {
            SettingsScreen(
                vm = vm,
                authState = authState,
                startWithSubscriptions = settingsStartWithSubscriptions,
                onDismiss = { appState = AppState.Main },
                onNavigate = { route ->
                    when (route) {
                        "BusinessLandmarksView" -> appState = AppState.BusinessLandmarks
                        "AccountSecurityView" -> appState = AppState.AccountSecurity
                        "ArchiveView" -> appState = AppState.Archive
                        "ReportIssueView" -> appState = AppState.ReportIssue
                        "Help" -> appState = AppState.Help
                        "PrivacyPolicy" -> appState = AppState.PrivacyPolicy
                        "TermsOfService" -> appState = AppState.TermsOfService
                        "DeepSettings" -> appState = AppState.DeepSettings
                        "BusinessProfileView" -> appState = AppState.BusinessProfile
                        "login" -> appState = AppState.Login
                        "signup" -> appState = AppState.Signup
                        "guest_signup" -> appState = AppState.GuestSignUp
                        "HistoryView" -> appState = AppState.ScanHistory
                        "BusinessAnalyticsView" -> appState = AppState.BusinessAnalytics
                        "TransactionHistoryView" -> appState = AppState.TransactionHistory
                    }
                }
            )
        }

        AppState.BusinessLandmarks -> {
            BusinessLandmarksView(
                vm = vm,
                onNavigate = { route, payload ->
                    if (route == "BusinessLandmarkDetailView" && payload is BusinessLandmark) {
                        selectedLandmark = payload
                        appState = AppState.BusinessLandmarkDetail
                    } else if (route == "back" || route == "Dismiss") {
                        appState = AppState.Settings
                    }
                }
            )
        }

        AppState.BusinessLandmarkDetail -> {
            val landmark = selectedLandmark
            if (landmark != null) {
                BusinessLandmarkDetailView(
                    vm = vm,
                    initialLandmark = landmark,
                    onLandmarkUpdated = { updated -> selectedLandmark = updated },
                    onNavigate = { route, _ ->
                        if (route == "BusinessMediaHistoryView") {
                            appState = AppState.BusinessMediaHistory
                        }
                    },
                    onLandmarkDeleted = { appState = AppState.BusinessLandmarks },
                    onDismiss = { appState = AppState.BusinessLandmarks }
                )
            } else {
                LaunchedEffect(Unit) {
                    appState = AppState.BusinessLandmarks
                }
            }
        }

        AppState.BusinessMediaHistory -> {
            val landmark = selectedLandmark
            if (landmark != null) {
                BusinessMediaHistoryView(
                    landmarkId = landmark.landmarkId,
                    landmarkLabel = landmark.label,
                    onBack = { appState = AppState.BusinessLandmarkDetail }
                )
            } else {
                LaunchedEffect(Unit) {
                    appState = AppState.BusinessLandmarks
                }
            }
        }

        AppState.TransactionHistory -> {
            TransactionHistoryView(
                vm = vm,
                onDismiss = { appState = AppState.Settings }
            )
        }

        AppState.AccountSecurity -> {
            AccountSecurityView(
                vm = vm,
                authState = authState,
                onDismiss = { appState = AppState.Settings }
            )
        }

        AppState.BusinessProfile -> {
            BusinessProfileScreen(
                vm = vm,
                onDismiss = { appState = AppState.Settings }
            )
        }

        AppState.GuestSignUp -> {
            GuestSignUpView(
                vm = vm,
                initialBusinessAccount = false,
                onSignupSuccess = { _, wantsBusiness ->
                    presentBusinessPlansAfterLoad = wantsBusiness
                    appState = AppState.LoadingModel
                },
                onGoToLogin = { appState = AppState.Login },
                onDismiss = { appState = AppState.Main }
            )
        }

        AppState.DeepSettings -> {
            DeepSettingsView(
                vm = vm,
                authState = authState,
                onBack = { appState = AppState.Settings },
                onNavigate = { route ->
                    if (route == "ModelSelectionView") appState = AppState.ModelSelection
                }
            )
        }

        AppState.ModelSelection -> {
            ModelSelectionView(onBack = { appState = AppState.DeepSettings })
        }

        AppState.Archive -> {
            ArchiveView(vm = vm, onBack = { appState = AppState.Settings })
        }

        AppState.ScanHistory -> {
            HistoryView(vm = vm, onBack = { appState = AppState.Settings })
        }

        AppState.BusinessAnalytics -> {
            BusinessAnalyticsView(vm = vm, onBack = { appState = AppState.Settings })
        }

        AppState.ReportIssue -> {
            ReportIssueView(vm = vm, onDismiss = { appState = AppState.Settings })
        }

        AppState.Help -> {
            HelpScreen(onBack = { appState = AppState.Settings })
        }

        AppState.PrivacyPolicy -> {
            PrivacyPolicy(onDismiss = { appState = AppState.Settings })
        }

        AppState.TermsOfService -> {
            TermsOfService(onDismiss = { appState = AppState.Settings })
        }

        AppState.Login -> {
            LoginScreen(
                vm = vm,
                authState = authState,
                onNavigate = { route ->
                    when (route) {
                        "main" -> {
                            coroutineScope.launch {
                                authState.resolveTierSync(hasActiveSubscription = vm.hasActiveSubscription)
                                appState = AppState.Main
                            }
                        }
                        "signup" -> appState = AppState.Signup
                        "forgot_password" -> appState = AppState.ForgotPassword
                    }
                }
            )
        }

        AppState.Signup -> {
            SignupScreen(
                vm = vm,
                initialBusinessAccount = false,
                onSignupSuccess = { _, wantsBusiness ->
                    presentBusinessPlansAfterLoad = wantsBusiness
                    appState = AppState.LoadingModel
                },
                onNavigate = { route ->
                    if (route == "login") appState = AppState.Login
                }
            )
        }

        AppState.ForgotPassword -> {
            ForgotPasswordView(onDismiss = { appState = AppState.Login })
        }
    }
}
