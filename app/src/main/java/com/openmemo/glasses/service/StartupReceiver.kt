package com.openmemo.glasses.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Starts the glasses service after a reboot or an app update, so glasses buttons (long-press, shortcuts)
 * work without opening the app. Android allows foreground-service starts from these two broadcasts.
 */
class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            GlassesForegroundService.start(context)
        }
    }
}
