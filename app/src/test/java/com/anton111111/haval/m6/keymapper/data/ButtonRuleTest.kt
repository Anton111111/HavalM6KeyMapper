package com.anton111111.haval.m6.keymapper.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonRuleTest {
    @Test
    fun settingShortActionKeepsLongActionDisabled() {
        val result = PressActions().withAction(false, KeyAction.MEDIA_NEXT)

        assertEquals(KeyAction.MEDIA_NEXT, result.shortAction)
        assertEquals(KeyAction.DISABLE, result.longAction)
    }

    @Test
    fun stockFunctionIsBlockedOnlyWhileRemapEnabled() {
        val rule = ButtonRule(0x21, actions = PressActions(shortAction = KeyAction.MEDIA_NEXT))

        assertFalse(rule.overridesStock())
        assertTrue(rule.copy(enabled = true).overridesStock())
    }

    @Test
    fun initialRuleUsesStockEquivalentAction() {
        val rule = initialRule(ButtonDefinition(0x05, "K_VOLUME_UP", "Громкость +"))

        assertTrue(rule.enabled)
        assertEquals(KeyAction.MEDIA_VOLUME_UP, rule.actions.shortAction)
        assertEquals(KeyAction.MEDIA_VOLUME_UP, rule.actions.longAction)
    }

    @Test
    fun initialRuleForModeSwitchesToNextSource() {
        val rule = initialRule(ButtonDefinition(0x21, "K_SOURCE", "MODE"))

        assertEquals(KeyAction.MEDIA_NEXT_SOURCE, rule.actions.shortAction)
        assertEquals(KeyAction.MEDIA_NEXT_SOURCE, rule.actions.longAction)
    }

    @Test
    fun initialRuleForCallButtons() {
        assertEquals(
            KeyAction.PHONE_CALL,
            initialRule(ButtonDefinition(0x61, "K_PHONE_ON", "Вызов")).actions.shortAction,
        )
        assertEquals(
            KeyAction.DISABLE,
            initialRule(ButtonDefinition(0x62, "K_PHONE_OFF", "Завершить вызов")).actions.shortAction,
        )
    }

    @Test
    fun storedHangUpActionBecomesDisabled() {
        assertEquals(KeyAction.DISABLE, KeyAction.fromStored("PHONE_HANG_UP"))
    }

    @Test
    fun initialRuleDisablesButtonWithoutStockEquivalent() {
        val rule = initialRule(ButtonDefinition(0x2E, "K_NAVI", "Навигация"))

        assertEquals(KeyAction.DISABLE, rule.actions.shortAction)
        assertEquals(KeyAction.DISABLE, rule.actions.longAction)
    }

    @Test
    fun selectingNonAppActionClearsSelectedAppPackage() {
        val configured = PressActions()
            .withAction(false, KeyAction.APP_LAUNCH)
            .withTargetApp(false, "com.example.music")
            .withAction(false, KeyAction.MEDIA_NEXT)

        assertNull(configured.shortAppPackage)
    }

    @Test
    fun selectingAppActionKeepsChosenPackage() {
        val configured = PressActions()
            .withAction(true, KeyAction.APP_LAUNCH)
            .withTargetApp(true, "com.example.music")

        assertEquals("com.example.music", configured.longAppPackage)
    }

    @Test
    fun foregroundAppOverrideReplacesButtonActions() {
        val rule = ButtonRule(0x78, enabled = true, actions = PressActions(KeyAction.MEDIA_NEXT))
            .withAppOverride("com.example.navi")
            .updateActions("com.example.navi") { it.withAction(false, KeyAction.MEDIA_PAUSE) }

        assertTrue(rule.dependsOnForegroundApp())
        assertEquals(KeyAction.MEDIA_PAUSE, rule.actionsFor("com.example.navi").shortAction)
        assertEquals(KeyAction.MEDIA_NEXT, rule.actionsFor("com.example.other").shortAction)
        assertEquals(KeyAction.MEDIA_NEXT, rule.actionsFor(null).shortAction)
        assertEquals(KeyAction.MEDIA_NEXT, rule.actions.shortAction)
    }

    @Test
    fun newAppOverrideStartsFromButtonActionsAndIsNotDuplicated() {
        val rule = ButtonRule(0x78, enabled = true, actions = PressActions(KeyAction.MEDIA_NEXT))
            .withAppOverride("com.example.navi")
            .withAppOverride("com.example.navi")

        assertEquals(1, rule.appOverrides.size)
        assertEquals(rule.actions, rule.appOverrides.single().actions)
    }

    @Test
    fun removingAppOverrideStopsForegroundLookup() {
        val rule = ButtonRule(0x78, enabled = true)
            .withAppOverride("com.example.navi")
            .withoutAppOverride("com.example.navi")

        assertFalse(rule.dependsOnForegroundApp())
    }
}
