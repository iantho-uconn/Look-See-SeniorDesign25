package looksee.angelll.com.uifiles

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import kotlinx.coroutines.delay
import looksee.angelll.com.BuildConfig

@Composable
fun AdBannerView(onLoadStateChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val reportLoadState by rememberUpdatedState(onLoadStateChanged)

    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (maxWidth >= 320.dp) {
            var loaded by remember { mutableStateOf(false) }
            var failedRequests by remember { mutableIntStateOf(0) }
            val banner = remember(context) {
                AdView(context).apply {
                    setAdSize(AdSize.BANNER)
                    adUnitId = BuildConfig.ADMOB_BANNER_ID
                }
            }

            DisposableEffect(banner) {
                banner.adListener = object : AdListener() {
                    override fun onAdLoaded() {
                        loaded = true
                        reportLoadState(true)
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        loaded = false
                        reportLoadState(false)
                        failedRequests++
                        Log.w("AdMob", "Banner failed to load: $error")
                    }
                }
                onDispose {
                    banner.adListener = object : AdListener () {}
                    banner.destroy()
                    reportLoadState(false)
                }
            }

            LaunchedEffect(banner, failedRequests) {
                if (failedRequests > 0) delay(30_000)
                if (!loaded) banner.loadAd(AdRequest.Builder().build())
            }

            AndroidView(
                factory = { banner },
                modifier = Modifier
                    .width(320.dp)
                    .height(if (loaded) 50.dp else 0.dp)
                    .clipToBounds()
                    .background(if (loaded) Color.White else Color.Transparent)
            )
        }
    }
}
