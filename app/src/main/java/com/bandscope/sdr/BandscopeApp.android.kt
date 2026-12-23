package com.bandscope.sdr

import android.app.Application
import com.bandscope.sdr.platform.AndroidSdrPlatform
import com.bandscope.sdr.service.SdrController

class BandscopeApp : Application() {
    lateinit var controller: SdrController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = AndroidSdrPlatform.controller(this)
    }
}
