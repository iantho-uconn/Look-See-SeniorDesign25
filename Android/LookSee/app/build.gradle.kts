import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    id("com.google.gms.google-services")
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        load(FileInputStream(localPropertiesFile))
    }
}
val mapsApiKey: String = localProperties.getProperty("MAPS_API_KEY") ?: ""
val sentryDsn: String = localProperties.getProperty("SENTRY_DSN") ?: ""
val sampleAdMobAppId = "ca-app-pub-3940256099942544~3347511713"
val androidAdMobAppId = localProperties.getProperty("ADMOB_ANDROID_APP_ID", "").trim()
val androidAdMobBannerId = localProperties.getProperty("ADMOB_ANDROID_BANNER_ID", "").trim()
val hasReleaseAds = androidAdMobAppId.matches(Regex("ca-app-pub-[0-9]+~[0-9]+")) &&
    androidAdMobBannerId.matches(Regex("ca-app-pub-[0-9]+/[0-9]+")) &&
    androidAdMobAppId != sampleAdMobAppId &&
    androidAdMobAppId.substringBefore('~') == androidAdMobBannerId.substringBefore('/')


android {
    namespace = "looksee.angelll.com"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.informationoutpost.looksee"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Injects the keys into AndroidManifest.xml and BuildConfig
        manifestPlaceholders["MAPS_API_KEY"] = mapsApiKey
        buildConfigField("String", "MAPS_API_KEY", "\"$mapsApiKey\"")
        buildConfigField("String", "SENTRY_DSN", "\"$sentryDsn\"")
    }

    buildTypes {
        debug {
            manifestPlaceholders["ADMOB_APP_ID"] = sampleAdMobAppId
            buildConfigField("String", "ADMOB_BANNER_ID", "\"ca-app-pub-3940256099942544/6300978111\"")
        }
        release {
            manifestPlaceholders["ADMOB_APP_ID"] = if (hasReleaseAds) androidAdMobAppId else sampleAdMobAppId
            val bannerId = if (hasReleaseAds) androidAdMobBannerId else ""
            buildConfigField("String", "ADMOB_BANNER_ID", "\"$bannerId\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)

    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // --------------------------------------------------------
    // Look-See Custom Packages
    // --------------------------------------------------------

    val amplifyVersion = "2.40.0"
    implementation("com.amplifyframework:aws-api:$amplifyVersion")
    implementation("com.amplifyframework:aws-datastore:$amplifyVersion")
    implementation("com.amplifyframework:aws-auth-cognito:$amplifyVersion")
    implementation("com.amplifyframework:aws-storage-s3:$amplifyVersion")
    implementation("com.amplifyframework:core-kotlin:$amplifyVersion")

    implementation("androidx.compose.material:material-icons-extended")

    val cameraXVersion = "1.6.1"
    implementation("androidx.camera:camera-core:$cameraXVersion")
    implementation("androidx.camera:camera-camera2:$cameraXVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraXVersion")
    implementation("androidx.camera:camera-view:$cameraXVersion")
    implementation("androidx.camera:camera-video:$cameraXVersion")

    implementation("com.google.maps.android:maps-compose:8.4.0")
    implementation("com.google.maps.android:maps-compose-utils:8.4.0")
    implementation("com.google.android.gms:play-services-location:21.4.0")
    implementation("com.google.android.ump:user-messaging-platform:2.2.0")
    implementation("com.google.android.gms:play-services-ads:23.0.0")

    implementation("com.google.accompanist:accompanist-permissions:0.37.3")

    val media3Version = "1.11.0"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")
    implementation("androidx.media3:media3-common:$media3Version")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    implementation("com.google.code.gson:gson:2.14.0")

    implementation("androidx.work:work-runtime-ktx:2.11.2")

    // ML Kit Text Recognition for Camera Scanner
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")

    // Security & Play Integrity (Android App Attest)
    implementation("com.google.android.play:integrity:1.6.0")
    implementation("androidx.security:security-crypto-ktx:1.1.0")
    implementation("androidx.localbroadcastmanager:localbroadcastmanager:1.1.0")

    // Firebase Cloud Messaging (Android Push Notifications)
    implementation(platform("com.google.firebase:firebase-bom:35.1.0"))
    implementation("com.google.firebase:firebase-messaging")

    // 🚀 FIXED: Both dependencies are perfectly synced to TensorFlow 2.16.1.
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.16.1")
    implementation("org.tensorflow:tensorflow-lite-gpu-api:2.16.1")

    implementation("com.stripe:stripe-android:23.17.0")
    implementation("io.coil-kt:coil-compose:2.5.0")
    implementation("io.sentry:sentry-android:8.54.0")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
}