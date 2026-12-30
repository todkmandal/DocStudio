package com.docstudio.core.ads

import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView

/**
 * Small native advanced ad for empty spaces. Clearly labeled "Ad" and does not
 * cover or replace app content.
 */
@Composable
fun DocStudioNativeAd(
    modifier: Modifier = Modifier,
    adUnitId: String = DOCSTUDIO_NATIVE_AD_UNIT_ID,
) {
    if (LocalInspectionMode.current) return
    val context = LocalContext.current
    var nativeAd by remember(adUnitId) { mutableStateOf<NativeAd?>(null) }
    var loaded by remember(adUnitId) { mutableStateOf(false) }

    DisposableEffect(adUnitId) {
        val loader = AdLoader.Builder(context, adUnitId)
            .forNativeAd { ad ->
                nativeAd?.destroy()
                nativeAd = ad
                loaded = true
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    loaded = false
                }
            })
            .build()
        loader.loadAd(AdRequest.Builder().build())
        onDispose {
            nativeAd?.destroy()
            nativeAd = null
        }
    }

    val ad = nativeAd
    if (!loaded || ad == null) return

    Card(
        modifier = modifier.fillMaxWidth().padding(horizontal = 0.dp, vertical = 4.dp),
        colors = CardDefaults.cardColors(),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                val view = LayoutInflater.from(ctx).inflate(R.layout.docstudio_native_ad, null) as NativeAdView
                bindNativeAd(view, ad)
                view
            },
            update = { view -> bindNativeAd(view, ad) },
        )
    }
}

private fun bindNativeAd(adView: NativeAdView, ad: NativeAd) {
    val headline = adView.findViewById<TextView>(R.id.ad_headline)
    val body = adView.findViewById<TextView>(R.id.ad_body)
    val advertiser = adView.findViewById<TextView>(R.id.ad_advertiser)
    val icon = adView.findViewById<ImageView>(R.id.ad_icon)
    val cta = adView.findViewById<Button>(R.id.ad_call_to_action)
    val media = adView.findViewById<MediaView>(R.id.ad_media)

    adView.headlineView = headline
    adView.bodyView = body
    adView.advertiserView = advertiser
    adView.iconView = icon
    adView.callToActionView = cta
    adView.mediaView = media

    headline.text = ad.headline
    adView.mediaView?.mediaContent = ad.mediaContent

    if (ad.body.isNullOrBlank()) {
        body.visibility = View.GONE
    } else {
        body.visibility = View.VISIBLE
        body.text = ad.body
    }

    if (ad.advertiser.isNullOrBlank()) {
        advertiser.visibility = View.GONE
    } else {
        advertiser.visibility = View.VISIBLE
        advertiser.text = ad.advertiser
    }

    val iconDrawable = ad.icon?.drawable
    if (iconDrawable == null) {
        icon.visibility = View.GONE
    } else {
        icon.visibility = View.VISIBLE
        icon.setImageDrawable(iconDrawable)
    }

    if (ad.callToAction.isNullOrBlank()) {
        cta.visibility = View.GONE
    } else {
        cta.visibility = View.VISIBLE
        cta.text = ad.callToAction
    }

    media.visibility = if (ad.mediaContent != null) View.VISIBLE else View.GONE
    adView.setNativeAd(ad)
}
