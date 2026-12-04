package com.anton111111.haval.m6.keymapper.data

import org.json.JSONArray
import org.json.JSONObject

enum class KeyAction(val title: String, val climate: Boolean = false) {
    DISABLE("Отключить"),
    CLIMATE_TEMP_UP("Климат: температура +", true),
    CLIMATE_TEMP_DOWN("Климат: температура −", true),
    CLIMATE_FAN_UP("Климат: вентилятор +", true),
    CLIMATE_FAN_DOWN("Климат: вентилятор −", true),
    CLIMATE_AC_TOGGLE("Климат: AC вкл/выкл", true),
    CLIMATE_RECIRC_TOGGLE("Климат: рециркуляция", true),
    MEDIA_VOLUME_UP("Медиа: громкость +"),
    MEDIA_VOLUME_DOWN("Медиа: громкость −"),
    MEDIA_PLAY("Медиа: плей"),
    MEDIA_PAUSE("Медиа: пауза"),
    MEDIA_NEXT("Медиа: следующий трек"),
    MEDIA_PREVIOUS("Медиа: предыдущий трек"),
    APP_LAUNCH("Приложение: запустить");

    companion object {
        fun fromStored(value: String?): KeyAction =
            when (value) {
                "APP_TOGGLE" -> APP_LAUNCH
                // Legacy "DEFAULT" on one press type of a remapped button already meant "nothing".
                else -> entries.firstOrNull { it.name == value } ?: DISABLE
            }
    }
}

data class LaunchableApp(
    val packageName: String,
    val label: String,
)

data class ButtonDefinition(
    val value: Int,
    val oemName: String,
    val title: String,
)

/**
 * Remap settings of one button. While [enabled] the stock function of the button is blocked for
 * both press types, so there is no "default" action to choose from. Disabling keeps the chosen
 * actions, so switching the remap back on restores them.
 */
data class ButtonRule(
    val value: Int,
    val enabled: Boolean = false,
    val shortAction: KeyAction = KeyAction.DISABLE,
    val longAction: KeyAction = KeyAction.DISABLE,
    val shortAppPackage: String? = null,
    val longAppPackage: String? = null,
) {
    fun withAction(longPress: Boolean, action: KeyAction): ButtonRule =
        if (longPress) {
            copy(
                longAction = action,
                longAppPackage = if (action.requiresAppSelection()) longAppPackage else null,
            )
        } else {
            copy(
                shortAction = action,
                shortAppPackage = if (action.requiresAppSelection()) shortAppPackage else null,
            )
        }

    fun withTargetApp(longPress: Boolean, packageName: String?): ButtonRule =
        if (longPress) copy(longAppPackage = packageName) else copy(shortAppPackage = packageName)

    fun overridesStock(): Boolean = enabled

    fun action(longPress: Boolean): KeyAction =
        if (longPress) longAction else shortAction

    fun appPackage(longPress: Boolean): String? =
        if (longPress) longAppPackage else shortAppPackage
}

/** Action that reproduces the stock function of [button], if the mapper has one. */
fun stockEquivalentAction(button: ButtonDefinition): KeyAction? =
    when (button.oemName) {
        "K_VOLUME_UP" -> KeyAction.MEDIA_VOLUME_UP
        "K_VOLUME_DOWN" -> KeyAction.MEDIA_VOLUME_DOWN
        "K_NEXT" -> KeyAction.MEDIA_NEXT
        "K_PREV" -> KeyAction.MEDIA_PREVIOUS
        "K_PLAY" -> KeyAction.MEDIA_PLAY
        "K_PAUSE" -> KeyAction.MEDIA_PAUSE
        else -> when (button.value) {
            0x05, 0x13 -> KeyAction.MEDIA_VOLUME_UP
            0x06, 0x12 -> KeyAction.MEDIA_VOLUME_DOWN
            0x78 -> KeyAction.MEDIA_NEXT
            0x79 -> KeyAction.MEDIA_PREVIOUS
            0x75 -> KeyAction.MEDIA_PLAY
            0x76 -> KeyAction.MEDIA_PAUSE
            else -> null
        }
    }

/** Initial rule when the remap of [button] is switched on for the first time. */
fun initialRule(button: ButtonDefinition): ButtonRule {
    val action = stockEquivalentAction(button) ?: KeyAction.DISABLE
    return ButtonRule(value = button.value, enabled = true, shortAction = action, longAction = action)
}

data class MapperSettings(
    val serviceEnabled: Boolean = false,
    val logCaptureEnabled: Boolean = false,
    val quietMode: Boolean = false,
    val rules: Map<Int, ButtonRule> = emptyMap(),
)

data class OemKeyCatalog(
    val buttons: List<ButtonDefinition>,
    val allButtonNames: Set<String>,
    val callingLevel: Int,
    val cameraLevel: Int,
    val powerLevel: Int,
) {
    fun whitelist(settings: MapperSettings): Array<String> {
        val reserved = setOf(callingLevel, cameraLevel, powerLevel)
        require(OVERRIDE_LEVEL !in reserved) {
            "OEM call/camera/power handling already uses key filter level $OVERRIDE_LEVEL"
        }
        val blocked = settings.rules.values
            .filter(ButtonRule::overridesStock)
            .mapNotNull { rule -> buttons.firstOrNull { it.value == rule.value }?.oemName }
            .toSet()
        val allowed = allButtonNames - blocked
        require(allowed.isNotEmpty()) { "OEM whitelist would be empty" }
        return allowed.toTypedArray()
    }

    companion object {
        const val OVERRIDE_LEVEL = 10
    }
}

data class MapperUiState(
    val definitions: List<ButtonDefinition> = emptyList(),
    val launchableApps: List<LaunchableApp> = emptyList(),
    val settings: MapperSettings = MapperSettings(),
    val status: String = "Загрузка конфигурации ГУ…",
    val error: String? = null,
    val lastCrash: String? = null,
    val loading: Boolean = true,
)

val SINGLE_EVENT_BUTTON_KEYS = setOf(0x12, 0x13)

internal fun encodeRules(rules: Map<Int, ButtonRule>): String {
    val array = JSONArray()
    rules.toSortedMap().forEach { (value, rule) ->
        array.put(JSONObject()
            .put("value", value)
            .put("enabled", rule.enabled)
            .put("short", rule.shortAction.name)
            .put("long", rule.longAction.name)
            .put("shortPackage", rule.shortAppPackage)
            .put("longPackage", rule.longAppPackage))
    }
    return array.toString()
}

internal fun decodeRules(json: String?): Map<Int, ButtonRule> {
    if (json.isNullOrBlank()) return emptyMap()
    val result = linkedMapOf<Int, ButtonRule>()
    val array = JSONArray(json)
    for (index in 0 until array.length()) {
        val item = array.getJSONObject(index)
        val value = item.getInt("value")
        require(value in 0..255) { "Invalid saved button value: $value" }
        val shortAction = KeyAction.fromStored(item.optString("short"))
        val longAction = KeyAction.fromStored(item.optString("long"))
        result[value] = ButtonRule(
            value = value,
            // Rules saved before the remap switch existed were stored only while active.
            enabled = item.optBoolean("enabled", true),
            shortAction = shortAction,
            longAction = longAction,
            shortAppPackage = item.optString("shortPackage").takeIf { it.isNotBlank() && shortAction.requiresAppSelection() },
            longAppPackage = item.optString("longPackage").takeIf { it.isNotBlank() && longAction.requiresAppSelection() },
        )
    }
    return result
}

fun KeyAction.requiresAppSelection(): Boolean =
    this == KeyAction.APP_LAUNCH
