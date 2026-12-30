package com.docstudio.app

import android.app.Application
import com.docstudio.core.files.ExpiryCleanupScheduler
import com.google.android.gms.ads.MobileAds
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class DocStudioApplication : Application() {

    @Inject
    lateinit var expiryCleanupScheduler: ExpiryCleanupScheduler

    override fun onCreate() {
        super.onCreate()
        expiryCleanupScheduler.schedule()
        MobileAds.initialize(this)
    }
}
