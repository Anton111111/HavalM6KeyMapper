package com.anton111111.haval.m6.keymapper.service

import android.annotation.SuppressLint
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

enum class MediaCommand(
    val oemKeyValue: Int,
    val oemKeyName: String,
    /** Android key used when hardkey.json is unreadable; null means the adayo.keyEvent.* broadcast. */
    val fallbackAndroidKey: Int?,
) {
    VOLUME_UP(0x05, "K_VOLUME_UP", null),
    VOLUME_DOWN(0x06, "K_VOLUME_DOWN", null),
    PREVIOUS(0x79, "K_PREV", KeyEvent.KEYCODE_MEDIA_PREVIOUS),
    // BT-источник штатного Media понимает только PLAY(126)/PAUSE(127), а не PLAY_PAUSE(85).
    PLAY(0x75, "K_PLAY", KeyEvent.KEYCODE_MEDIA_PLAY),
    PAUSE(0x76, "K_PAUSE", KeyEvent.KEYCODE_MEDIA_PAUSE),
    NEXT(0x78, "K_NEXT", KeyEvent.KEYCODE_MEDIA_NEXT),
    // MODE на руле: KeyEventService только рассылает K_SOURCE, источник переключает его получатель.
    NEXT_SOURCE(0x21, "K_SOURCE", null),
    // Наши действия во время звонка не выполняются, поэтому срабатывает только реакция вне звонка:
    // BtCommandReceiver nFore по onKeyUp открывает телефон, если он не на экране.
    PHONE_CALL(0x61, "K_PHONE_ON", null),
}

/**
 * Sends media commands the same way the stock com.adayo.service.keyevent does
 * (KeyEventServiceControl.sendToApp + KeyBroadcaster): hardkey.json decides between the
 * adayo.keyEvent.* broadcast and an Android key, keyServiceConfig.json decides whether the
 * Android key goes out as ACTION_MEDIA_BUTTON and/or as an injected key event.
 *
 * Requires the app to run as android.uid.system (broadcast flags, INJECT_EVENTS).
 */
class MediaKeyDispatcher(private val context: Context) {
    private val keys = ConcurrentHashMap<MediaCommand, OemKey>()
    @Volatile private var config: OemServiceConfig? = null

    fun dispatch(command: MediaCommand) {
        val key = keys.getOrPut(command) { resolveOemKey(command) }
        val config = config ?: readOemServiceConfig().also { config = it }
        ServiceEventLogStore.add(
            "Media ${command.name}: key=${key.name}, broadcast=${key.broadcast}, " +
                "androidKey=${key.androidKey ?: "—"}, actionmediabutton=${config.actionMediaButton}, " +
                "mediabuttonreceiver=${config.mediaButtonReceiver}"
        )
        val isBoth = key.broadcast.equals("both", ignoreCase = true)
        val isBroadcast = !isBoth && key.broadcast.toBoolean()
        for (down in listOf(true, false)) {
            val adayoAction = if (down) ACTION_KEY_DOWN else ACTION_KEY_UP
            if (isBroadcast) {
                sendAdayoBroadcast(adayoAction, key.name)
            } else {
                val keyCode = checkNotNull(key.androidKey) { "OEM-карта не задаёт androidKey для ${key.name}" }
                val eventAction = if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
                if (isOemMediaKey(keyCode)) {
                    if (config.actionMediaButton) sendMediaButton(eventAction, keyCode)
                    if (config.mediaButtonReceiver) injectKey(eventAction, keyCode)
                    if (!config.actionMediaButton && !config.mediaButtonReceiver) {
                        ServiceEventLogStore.add("Media ${command.name}: both media key paths disabled in OEM config")
                    }
                } else {
                    injectKey(eventAction, keyCode)
                }
                if (isBoth) sendAdayoBroadcast(adayoAction, key.name)
            }
            if (down) SystemClock.sleep(1)
        }
    }

    private data class OemKey(val name: String, val broadcast: String, val androidKey: Int?)

    private data class OemServiceConfig(val actionMediaButton: Boolean, val mediaButtonReceiver: Boolean)

    private fun resolveOemKey(command: MediaCommand): OemKey {
        var result = OemKey(
            name = command.oemKeyName,
            broadcast = (command.fallbackAndroidKey == null).toString(),
            androidKey = command.fallbackAndroidKey,
        )
        runCatching {
            val vendor = context.createPackageContext(KEY_SERVICE_PACKAGE, 0)
            val json = vendor.assets.open("hardkey.json").bufferedReader().use { it.readText() }
            findOemKey(json, command.oemKeyValue)?.let { result = it }
        }.onFailure { ServiceEventLogStore.add("Media: cannot read KeyEventService hardkey.json: ${it.message}") }
        runCatching {
            val file = File(OEM_CONFIG_DIR + "hardkey.json")
            if (file.exists()) findOemKey(file.readText(), command.oemKeyValue)?.let { result = it }
        }.onFailure { ServiceEventLogStore.add("Media: cannot read ${OEM_CONFIG_DIR}hardkey.json: ${it.message}") }
        return result
    }

    private fun findOemKey(json: String, value: Int): OemKey? {
        val entries = JSONObject(json).getJSONArray("hardkey")
        for (index in 0 until entries.length()) {
            val item = entries.getJSONObject(index)
            val itemValue = item.optString("KeyValue").removePrefix("0x").removePrefix("0X")
                .toIntOrNull(16) ?: continue
            if (itemValue != value) continue
            return OemKey(
                name = item.getString("KeyName"),
                broadcast = item.optString("broadcast", "true").trim(),
                androidKey = item.optString("androidKey").trim().toIntOrNull(),
            )
        }
        return null
    }

    private fun readOemServiceConfig(): OemServiceConfig {
        var actionMediaButton = true
        var mediaButtonReceiver = false
        runCatching {
            val file = File(OEM_CONFIG_DIR + "keyServiceConfig.json")
            if (file.exists()) {
                val json = JSONObject(file.readText())
                if (!json.isNull("actionmediabutton")) {
                    actionMediaButton = json.getString("actionmediabutton").trim().toBoolean()
                }
                if (!json.isNull("mediabuttonreceiver")) {
                    mediaButtonReceiver = json.getString("mediabuttonreceiver").trim().toBoolean()
                }
            }
        }.onFailure { ServiceEventLogStore.add("Media: cannot read keyServiceConfig.json: ${it.message}") }
        return OemServiceConfig(actionMediaButton, mediaButtonReceiver)
    }

    private fun isOemMediaKey(keyCode: Int): Boolean =
        keyCode == 79 || keyCode == 130 || keyCode in 85..91 || keyCode == 126 || keyCode == 127

    @SuppressLint("WrongConstant")
    private fun sendAdayoBroadcast(action: String, keyName: String) {
        context.sendBroadcast(
            Intent(action)
                .addFlags(FLAG_RECEIVER_INCLUDE_BACKGROUND)
                .putExtra(EXTRA_HARD_KEY, keyName)
        )
    }

    private fun sendMediaButton(action: Int, keyCode: Int) {
        context.sendBroadcast(
            Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, keyCode))
        )
    }

    private fun injectKey(action: Int, keyCode: Int) {
        Instrumentation().sendKeySync(KeyEvent(action, keyCode))
    }

    private companion object {
        const val KEY_SERVICE_PACKAGE = "com.adayo.service.keyevent"
        const val OEM_CONFIG_DIR = "/system/etc/adayo/keyService/"
        const val ACTION_KEY_DOWN = "adayo.keyEvent.onKeyDown"
        const val ACTION_KEY_UP = "adayo.keyEvent.onKeyUp"
        const val EXTRA_HARD_KEY = "hardKey"
        // Intent.FLAG_RECEIVER_INCLUDE_BACKGROUND (hidden), used by the OEM KeyBroadcaster.
        const val FLAG_RECEIVER_INCLUDE_BACKGROUND = 0x01000000
    }
}
