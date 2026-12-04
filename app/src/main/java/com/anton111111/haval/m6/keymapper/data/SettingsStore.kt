package com.anton111111.haval.m6.keymapper.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.anton111111.haval.m6.keymapper.service.BootStartupState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "key_mapper_settings")

class SettingsStore(private val context: Context) {
    val settings: Flow<MapperSettings> = context.settingsDataStore.data.map { preferences ->
        MapperSettings(
            serviceEnabled = preferences[ENABLED_KEY] ?: false,
            logCaptureEnabled = preferences[LOG_CAPTURE_ENABLED_KEY] ?: false,
            quietMode = preferences[QUIET_MODE_KEY] ?: false,
            rules = decodeRules(preferences[RULES_KEY]),
        )
    }

    suspend fun setRemapEnabled(button: ButtonDefinition, enabled: Boolean) {
        updateRule(button.value) { current ->
            when {
                current != null -> current.copy(enabled = enabled)
                enabled -> initialRule(button)
                else -> null
            }
        }
    }

    /** [ownerPackage] null edits the button's own actions, otherwise its override for that app. */
    suspend fun updateAction(value: Int, ownerPackage: String?, longPress: Boolean, action: KeyAction) {
        updateRule(value) { rule -> rule?.updateActions(ownerPackage) { it.withAction(longPress, action) } }
    }

    /** Saves the app launch action together with its app, so it never exists without one. */
    suspend fun setAppLaunch(value: Int, ownerPackage: String?, longPress: Boolean, packageName: String) {
        updateRule(value) { rule ->
            rule?.updateActions(ownerPackage) {
                it.withAction(longPress, KeyAction.APP_LAUNCH).withTargetApp(longPress, packageName)
            }
        }
    }

    suspend fun addAppOverride(value: Int, packageName: String) {
        updateRule(value) { it?.withAppOverride(packageName) }
    }

    suspend fun removeAppOverride(value: Int, packageName: String) {
        updateRule(value) { it?.withoutAppOverride(packageName) }
    }

    private suspend fun updateRule(value: Int, transform: (ButtonRule?) -> ButtonRule?) {
        context.settingsDataStore.edit { preferences ->
            val rules = decodeRules(preferences[RULES_KEY]).toMutableMap()
            val updated = transform(rules[value])
            if (updated != null) rules[value] = updated else rules.remove(value)
            preferences[RULES_KEY] = encodeRules(rules)
        }
    }

    suspend fun setServiceEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[ENABLED_KEY] = enabled }
        BootStartupState.setServiceEnabled(context, enabled)
    }

    suspend fun setLogCaptureEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[LOG_CAPTURE_ENABLED_KEY] = enabled }
    }

    suspend fun setQuietMode(enabled: Boolean) {
        context.settingsDataStore.edit { it[QUIET_MODE_KEY] = enabled }
    }

    private companion object {
        val ENABLED_KEY = booleanPreferencesKey("service_enabled")
        val LOG_CAPTURE_ENABLED_KEY = booleanPreferencesKey("service_log_capture_enabled")
        val QUIET_MODE_KEY = booleanPreferencesKey("quiet_mode")
        val RULES_KEY = stringPreferencesKey("button_rules")
    }
}
