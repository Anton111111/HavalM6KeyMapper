package com.anton111111.haval.m6.keymapper.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        if (BootStartupState.isServiceEnabled(appContext)) {
            appContext.startForegroundService(Intent(appContext, KeyMapperService::class.java))
            pendingResult.finish()
            return
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val enabled = com.anton111111.haval.m6.keymapper.data.SettingsStore(appContext)
                    .settings.first().serviceEnabled
                BootStartupState.setServiceEnabled(appContext, enabled)
                if (enabled) {
                    appContext.startForegroundService(
                        Intent(appContext, KeyMapperService::class.java),
                    )
                }
            } catch (exception: Exception) {
                Log.e("HavalKeyMapper", "Failed restoring key mapper after boot", exception)
            } finally {
                pendingResult.finish()
                scope.cancel()
            }
        }
    }

    private companion object {
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            ACTION_QUICKBOOT_POWERON,
        )
    }
}
