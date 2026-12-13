package com.congge.musewrite

import android.app.Application
import com.congge.musewrite.core.MwErrors
import com.congge.musewrite.ui.AppCtxHolder

class MuseWriteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCtxHolder.ctx = this
        MwErrors.ensure(this)
    }
}
