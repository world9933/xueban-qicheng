package com.example.studyrpg

import android.content.Intent
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule

/** Keep historical-home regression tests independent of the V4 development default. */
fun legacyProfileRule(): AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity> {
    val intent = Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
        .putExtra("expeditionProfile", "real")
    return AndroidComposeTestRule(ActivityScenarioRule<MainActivity>(intent)) { rule ->
        var activity: MainActivity? = null
        rule.scenario.onActivity { activity = it }
        requireNotNull(activity)
    }
}
