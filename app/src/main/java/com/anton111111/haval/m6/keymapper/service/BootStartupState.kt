package com.anton111111.haval.m6.keymapper.service

import android.content.Context

object BootStartupState {
    fun isServiceEnabled(context: Context): Boolean =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(SERVICE_ENABLED_KEY, false)

    fun setServiceEnabled(context: Context, enabled: Boolean) {
        val saved = context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(SERVICE_ENABLED_KEY, enabled)
            .commit()
        check(saved) { "Could not persist boot startup state" }
    }

    private const val PREFERENCES = "boot_startup"
    private const val SERVICE_ENABLED_KEY = "service_enabled"
}
