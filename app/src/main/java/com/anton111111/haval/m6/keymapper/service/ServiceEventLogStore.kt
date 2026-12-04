package com.anton111111.haval.m6.keymapper.service

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class ServiceLogEntry(
    val timestamp: String,
    val event: String,
)

object ServiceEventLogStore {
    private val mutableLogs = MutableStateFlow<List<ServiceLogEntry>>(emptyList())
    val logs: StateFlow<List<ServiceLogEntry>> = mutableLogs.asStateFlow()

    @Volatile private var initialized = false
    @Volatile private var prefs: android.content.SharedPreferences? = null
    @Volatile private var captureEnabled = false

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            prefs = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            captureEnabled = prefs?.getBoolean(CAPTURE_ENABLED_KEY, false) ?: false
            mutableLogs.value = decodeLogs(prefs?.getString(LOGS_KEY, null))
            initialized = true
        }
    }

    fun isCaptureEnabled(): Boolean = captureEnabled

    fun setCaptureEnabled(context: Context, enabled: Boolean) {
        initialize(context)
        if (captureEnabled == enabled) return
        captureEnabled = enabled
        prefs?.edit()?.putBoolean(CAPTURE_ENABLED_KEY, enabled)?.apply()
        if (enabled) {
            add("Логирование сервиса включено")
        }
    }

    fun clear() {
        mutableLogs.value = emptyList()
        persistLogs()
    }

    fun add(event: String) {
        if (!captureEnabled) return
        val entry = ServiceLogEntry(
            timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date()),
            event = event,
        )
        synchronized(this) {
            mutableLogs.value = (mutableLogs.value + entry).takeLast(MAX_LOG_MESSAGES)
        }
        persistLogs()
    }

    fun exportText(): String {
        val snapshot = mutableLogs.value
        if (snapshot.isEmpty()) return "Service log is empty."
        return snapshot.joinToString(separator = "\n") { "[${it.timestamp}] ${it.event}" }
    }

    private fun persistLogs() {
        if (!initialized) return
        val encoded = JSONArray().apply {
            mutableLogs.value.forEach { entry ->
                put(
                    JSONObject()
                        .put("ts", entry.timestamp)
                        .put("event", entry.event)
                )
            }
        }.toString()
        prefs?.edit()?.putString(LOGS_KEY, encoded)?.apply()
    }

    private fun decodeLogs(raw: String?): List<ServiceLogEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = JSONArray(raw)
        val decoded = ArrayList<ServiceLogEntry>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val ts = item.optString("ts")
            val event = item.optString("event")
            if (ts.isBlank() || event.isBlank()) continue
            decoded += ServiceLogEntry(timestamp = ts, event = event)
        }
        return decoded.takeLast(MAX_LOG_MESSAGES)
    }

    private const val PREFERENCES = "service_logs"
    private const val LOGS_KEY = "entries_json"
    private const val CAPTURE_ENABLED_KEY = "capture_enabled"
    private const val MAX_LOG_MESSAGES = 200
}
