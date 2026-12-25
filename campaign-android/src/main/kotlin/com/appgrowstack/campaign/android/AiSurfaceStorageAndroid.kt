package com.appgrowstack.campaign.android

import android.content.Context
import com.appgrowstack.campaign.AiSurfaceStorage
import com.appgrowstack.campaign.FileAiSurfaceStorage

public fun Context.aiSurfaceStorage(): AiSurfaceStorage = FileAiSurfaceStorage(noBackupFilesDir)
