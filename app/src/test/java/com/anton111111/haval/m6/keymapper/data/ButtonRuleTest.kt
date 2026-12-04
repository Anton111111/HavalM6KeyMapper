package com.anton111111.haval.m6.keymapper.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ButtonRuleTest {
    @Test
    fun settingShortActionKeepsLongActionDisabled() {
        val result = ButtonRule(0x21, enabled = true).withAction(false, KeyAction.MEDIA_NEXT)

        assertEquals(KeyAction.MEDIA_NEXT, result.shortAction)
        assertEquals(KeyAction.DISABLE, result.longAction)
    }

    @Test
    fun stockFunctionIsBlockedOnlyWhileRemapEnabled() {
        val rule = ButtonRule(0x21, shortAction = KeyAction.MEDIA_NEXT)

        assertFalse(rule.overridesStock())
        assertTrue(rule.copy(enabled = true).overridesStock())
    }

    @Test
    fun initialRuleUsesStockEquivalentAction() {
        val rule = initialRule(ButtonDefinition(0x05, "K_VOLUME_UP", "Громкость +"))

        assertTrue(rule.enabled)
        assertEquals(KeyAction.MEDIA_VOLUME_UP, rule.shortAction)
        assertEquals(KeyAction.MEDIA_VOLUME_UP, rule.longAction)
    }

    @Test
    fun initialRuleDisablesButtonWithoutStockEquivalent() {
        val rule = initialRule(ButtonDefinition(0x21, "K_SOURCE", "MODE"))

        assertEquals(KeyAction.DISABLE, rule.shortAction)
        assertEquals(KeyAction.DISABLE, rule.longAction)
    }

    @Test
    fun selectingNonAppActionClearsSelectedAppPackage() {
        val configured = ButtonRule(0x21)
            .withAction(false, KeyAction.APP_LAUNCH)
            .withTargetApp(false, "com.example.music")
            .withAction(false, KeyAction.MEDIA_NEXT)

        assertNull(configured.shortAppPackage)
    }

    @Test
    fun selectingAppActionKeepsChosenPackage() {
        val configured = ButtonRule(0x21)
            .withAction(true, KeyAction.APP_LAUNCH)
            .withTargetApp(true, "com.example.music")

        assertEquals("com.example.music", configured.longAppPackage)
    }
}
