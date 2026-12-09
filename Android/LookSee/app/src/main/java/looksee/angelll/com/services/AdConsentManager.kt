package looksee.angelll.com.services

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.ads.MobileAds
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import looksee.angelll.com.BuildConfig

class AdConsentManager private constructor(private val context: Context) {
    private val consentInformation = UserMessagingPlatform.getConsentInformation(context)
    private var initializationStarted = false
    private var initialized = false

    var adsReady by mutableStateOf(false)
        private set

    var isPrivacyOptionsRequired by mutableStateOf(false)
        private set

    fun start(activity: Activity) {
        if (BuildConfig.ADMOB_BANNER_ID.isBlank()) return

        consentInformation.requestConsentInfoUpdate(
            activity,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { error ->
                    error?.let { Log.w("AdMob", "Consent form failed: ${it.message}") }
                    refreshConsentState()
                }
            },
            { error ->
                Log.w("AdMob", "Consent update failed: ${error.message}")
                refreshConsentState()
            }
        )
    }

    fun showPrivacyOptions(activity: Activity, onComplete: (Boolean) -> Unit) {
        adsReady = false
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { error ->
            error?.let { Log.w("AdMob", "Privacy options failed: ${it.message}") }
            refreshConsentState()
            onComplete(error == null)
        }
    }

    private fun refreshConsentState() {
        isPrivacyOptionsRequired = consentInformation.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED

        val canRequestAds = consentInformation.canRequestAds()
        adsReady = initialized && canRequestAds
        if (canRequestAds && !initializationStarted) {
            initializationStarted = true
            MobileAds.initialize(context) {
                Handler(Looper.getMainLooper()).post {
                    initialized = true
                    adsReady = consentInformation.canRequestAds()
                }
            }
        }
    }

    companion object {
        private var instance: AdConsentManager? = null

        fun get(context: Context): AdConsentManager =
            instance ?: AdConsentManager(context.applicationContext).also { instance = it }
    }
}
