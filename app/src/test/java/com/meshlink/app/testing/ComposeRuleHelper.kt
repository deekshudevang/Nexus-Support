package com.meshlink.app.testing

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.Shadows

/**
 * Registers [ComponentActivity] with Robolectric's shadow PackageManager before [composeRule] launches.
 * Required for non-debug variants (`staging`, `release`) where `compose-ui-test-manifest` is not bundled.
 */
fun composeRuleChain(composeRule: ComposeContentTestRule): RuleChain {
    val registerActivityRule = TestRule { base, _ ->
        object : Statement() {
            override fun evaluate() {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val component = ComponentName(app, ComponentActivity::class.java)
                if (runCatching { app.packageManager.getActivityInfo(component, 0) }.isFailure) {
                    Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(component)
                }
                base.evaluate()
            }
        }
    }
    return RuleChain.outerRule(registerActivityRule).around(composeRule)
}
