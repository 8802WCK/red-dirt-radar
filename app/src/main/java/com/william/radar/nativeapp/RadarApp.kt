package com.william.radar.nativeapp

import android.app.Application
import androidx.work.Configuration

class RadarApp : Application(), Configuration.Provider {
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        AlertBg.createChannels(this)
        Caches.init(cacheDir)   // v0.7.0: loop backfill + forecast disk caches (r1: clean-up on a background thread)
        Prefs.seedPlaces(Prefs.get(this))   // 0.8.1: one-time default places (0.8.0 did it inside every Prefs.places read)
        if (Prefs.warnAlertsOn(Prefs.get(this))) runCatching { AlertBg.ensure(this) }
    }
}
