package com.customcursor.app

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.customcursor.app.ui.screens.isAccOn
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class AccessibilityStatusTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private var previousServices = ""

    private fun shell(command: String): String = instrumentation.uiAutomation
        .executeShellCommand(command).use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                .bufferedReader().use { it.readText().trim() }
        }

    private fun setServices(value: String) {
        if (value.isEmpty() || value == "null") {
            shell("settings delete secure enabled_accessibility_services")
        } else {
            shell("settings put secure enabled_accessibility_services $value")
        }
    }

    @Before
    fun rememberSettings() {
        previousServices = shell("settings get secure enabled_accessibility_services")
    }

    @After
    fun restoreSettings() = setServices(previousServices)

    @Test
    fun recognizesBothComponentFormatsAndRejectsOtherServices() {
        val context = instrumentation.targetContext
        setServices("com.customcursor.app/.accessibility.CursorAccessibilityService")
        assertTrue(isAccOn(context))
        setServices("com.customcursor.app/com.customcursor.app.accessibility.CursorAccessibilityService")
        assertTrue(isAccOn(context))
        setServices("com.example/.OtherService")
        assertFalse(isAccOn(context))
        setServices("")
        assertFalse(isAccOn(context))
    }

    @Test
    fun refreshesStatusWhenReturningFromSettings() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        setServices("")
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Service: Off", substring = true).assertExists()

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        setServices("com.customcursor.app/com.customcursor.app.accessibility.CursorAccessibilityService")
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Service: Active").assertExists()

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        setServices("")
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.onNodeWithText("Service: Off", substring = true).assertExists()
    }
}
