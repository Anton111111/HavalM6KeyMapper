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
    CLIMATE_AUTO_ON("Климат: включить AUTO", true),
    CLIMATE_AIRFLOW_CYCLE("Климат: смена направление обдува", true),
    CLIMATE_FRONT_DEFROST_TOGGLE("Климат: обогрев лобового стекла", true),
    MEDIA_VOLUME_UP("Медиа: громкость +"),
    MEDIA_VOLUME_DOWN("Медиа: громкость −"),
    MEDIA_PLAY("Медиа: плей"),
    MEDIA_PAUSE("Медиа: пауза"),
    MEDIA_NEXT("Медиа: следующий трек"),
    MEDIA_PREVIOUS("Медиа: предыдущий трек"),
    MEDIA_NEXT_SOURCE("Медиа: следующий источник"),
    PHONE_CALL("Телефония: Вызов"),
    APP_LAUNCH("Приложение: запустить");

    companion object {
        fun fromStored(value: String?): KeyAction =
            when (value) {
                "APP_TOGGLE" -> APP_LAUNCH
                // Removed: remaps are ignored during calls, so it could never end one.
                "PHONE_HANG_UP" -> DISABLE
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

/** Actions for the short and long press of a button. */
data class PressActions(
    val shortAction: KeyAction = KeyAction.DISABLE,
    val longAction: KeyAction = KeyAction.DISABLE,
    val shortAppPackage: String? = null,
    val longAppPackage: String? = null,
) {
    fun withAction(longPress: Boolean, action: KeyAction): PressActions =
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

    fun withTargetApp(longPress: Boolean, packageName: String?): PressActions =
        if (longPress) copy(longAppPackage = packageName) else copy(shortAppPackage = packageName)

    fun action(longPress: Boolean): KeyAction =
        if (longPress) longAction else shortAction

    fun appPackage(longPress: Boolean): String? =
        if (longPress) longAppPackage else shortAppPackage

    fun appMissing(longPress: Boolean): Boolean =
        action(longPress).requiresAppSelection() && appPackage(longPress).isNullOrBlank()
}

/** Actions that replace the button's own actions while [packageName] is in the foreground. */
data class AppOverride(
    val packageName: String,
    val actions: PressActions,
)

/**
 * Remap settings of one button. While [enabled] the stock function of the button is blocked for
 * both press types, so there is no "default" action to choose from. Disabling keeps the chosen
 * actions, so switching the remap back on restores them.
 */
data class ButtonRule(
    val value: Int,
    val enabled: Boolean = false,
    val actions: PressActions = PressActions(),
    val appOverrides: List<AppOverride> = emptyList(),
) {
    fun overridesStock(): Boolean = enabled

    /** Whether executing a gesture needs the foreground app to pick the actions. */
    fun dependsOnForegroundApp(): Boolean = appOverrides.isNotEmpty()

    fun actionsFor(foregroundPackage: String?): PressActions =
        appOverride(foregroundPackage)?.actions ?: actions

    fun appOverride(packageName: String?): AppOverride? =
        appOverrides.firstOrNull { it.packageName == packageName }

    /** Updates the button's own actions ([ownerPackage] null) or those of an app override. */
    fun updateActions(ownerPackage: String?, transform: (PressActions) -> PressActions): ButtonRule =
        if (ownerPackage == null) {
            copy(actions = transform(actions))
        } else {
            copy(appOverrides = appOverrides.map {
                if (it.packageName == ownerPackage) it.copy(actions = transform(it.actions)) else it
            })
        }

    /** Adds an override for [packageName], starting from the button's own actions. */
    fun withAppOverride(packageName: String): ButtonRule =
        if (appOverride(packageName) != null) this
        else copy(appOverrides = appOverrides + AppOverride(packageName, actions))

    fun withoutAppOverride(packageName: String): ButtonRule =
        copy(appOverrides = appOverrides.filterNot { it.packageName == packageName })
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
        "K_SOURCE" -> KeyAction.MEDIA_NEXT_SOURCE
        "K_PHONE_ON" -> KeyAction.PHONE_CALL
        else -> when (button.value) {
            0x05, 0x13 -> KeyAction.MEDIA_VOLUME_UP
            0x06, 0x12 -> KeyAction.MEDIA_VOLUME_DOWN
            0x78 -> KeyAction.MEDIA_NEXT
            0x79 -> KeyAction.MEDIA_PREVIOUS
            0x75 -> KeyAction.MEDIA_PLAY
            0x76 -> KeyAction.MEDIA_PAUSE
            0x21 -> KeyAction.MEDIA_NEXT_SOURCE
            0x61 -> KeyAction.PHONE_CALL
            else -> null
        }
    }

/** Initial rule when the remap of [button] is switched on for the first time. */
fun initialRule(button: ButtonDefinition): ButtonRule {
    val action = stockEquivalentAction(button) ?: KeyAction.DISABLE
    return ButtonRule(
        value = button.value,
        enabled = true,
        actions = PressActions(shortAction = action, longAction = action),
    )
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
        val overrides = JSONArray()
        rule.appOverrides.forEach { override ->
            overrides.put(putActions(JSONObject().put("package", override.packageName), override.actions))
        }
        array.put(
            putActions(JSONObject().put("value", value).put("enabled", rule.enabled), rule.actions)
                .put("appOverrides", overrides)
        )
    }
    return array.toString()
}

private fun putActions(json: JSONObject, actions: PressActions): JSONObject =
    json.put("short", actions.shortAction.name)
        .put("long", actions.longAction.name)
        .put("shortPackage", actions.shortAppPackage)
        .put("longPackage", actions.longAppPackage)

private fun readActions(json: JSONObject): PressActions {
    val shortAction = KeyAction.fromStored(json.optString("short"))
    val longAction = KeyAction.fromStored(json.optString("long"))
    return PressActions(
        shortAction = shortAction,
        longAction = longAction,
        shortAppPackage = json.optString("shortPackage")
            .takeIf { it.isNotBlank() && shortAction.requiresAppSelection() },
        longAppPackage = json.optString("longPackage")
            .takeIf { it.isNotBlank() && longAction.requiresAppSelection() },
    )
}

internal fun decodeRules(json: String?): Map<Int, ButtonRule> {
    if (json.isNullOrBlank()) return emptyMap()
    val result = linkedMapOf<Int, ButtonRule>()
    val array = JSONArray(json)
    for (index in 0 until array.length()) {
        val item = array.getJSONObject(index)
        val value = item.getInt("value")
        require(value in 0..255) { "Invalid saved button value: $value" }
        val overrides = item.optJSONArray("appOverrides")
        result[value] = ButtonRule(
            value = value,
            // Rules saved before the remap switch existed were stored only while active.
            enabled = item.optBoolean("enabled", true),
            actions = readActions(item),
            appOverrides = (0 until (overrides?.length() ?: 0)).mapNotNull { overrideIndex ->
                val override = overrides!!.getJSONObject(overrideIndex)
                val packageName = override.optString("package").takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                AppOverride(packageName, readActions(override))
            }.distinctBy { it.packageName },
        )
    }
    return result
}

fun KeyAction.requiresAppSelection(): Boolean =
    this == KeyAction.APP_LAUNCH
