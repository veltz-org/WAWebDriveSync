package com.veltz_org.wadrivesync

import android.app.Application
import com.veltz_org.wadrivesync.data.repository.WADriveSyncRepository
import com.veltz_org.wadrivesync.sync.DriveLinkerScript
import com.veltz_org.wadrivesync.util.CrashLogger

class WADriveSyncApp : Application() {
    override fun onCreate() {
        CrashLogger.install(this)
        DriveLinkerScript.init(this)
        super.onCreate()
        WADriveSyncRepository.getInstance(this)
    }
}
