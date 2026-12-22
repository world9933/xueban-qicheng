package com.example.studyrpg.expedition.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.studyrpg.expedition.core.*
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

/** Synthetic UI-only states, never written to the real phone profile. */
class V6ChartNavigationUiTest {
    @get:Rule val compose = createComposeRule()
    private val empty = V6UniverseState()
    private fun mount(content: @Composable () -> Unit) { compose.setContent { MaterialTheme(colorScheme = darkColorScheme()) { Surface { content() } } } }
    @Test fun selectorAndCanvasNavigateDirectlyAndOldEntriesAreGone() {
        mount { V6StarChartPage(empty, true, {}, {}) }
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals("太阳系")
        compose.onNodeWithText("查看启程旧航图").assertDoesNotExist()
        compose.onNodeWithContentDescription("返回上一级").assertDoesNotExist()
        compose.onNodeWithTag("V6ChartSwitch").performClick()
        compose.onNodeWithTag("V6Choose-g0:s0:y1").assertDoesNotExist()
        compose.onNodeWithTag("V6ChooseOverview").performClick()
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals("群星总览")
        compose.onNodeWithTag("V6UniverseCanvas").performTouchInput { click(center) }
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals("太阳系")
        compose.onNodeWithTag("V6ChartSheet").assertDoesNotExist()
    }
    @Test fun liveCreditsDoNotStealViewButReenteringLocatesCurrentRegion() {
        val state = mutableStateOf(empty)
        val visible = mutableStateOf(true)
        val next = V6Universe.system(empty, 0, 0, 1)
        mount { if (visible.value) V6StarChartPage(state.value, true, {}, {}) }
        compose.onNodeWithTag("V6ChartSwitch").performClick()
        compose.onNodeWithTag("V6ChooseOverview").performClick()
        compose.runOnIdle { state.value = empty.copy(surveyUnits = next.startUnit + 1) }
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals("群星总览")
        compose.onNodeWithTag("V6ChartSwitch").performClick()
        compose.onNodeWithTag("V6Choose-${next.id}").performClick()
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals(next.name)
        compose.onNodeWithTag("V6ChartSwitch").performClick()
        compose.onNodeWithTag("V6Choose-g0:s0:y0").performClick()
        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals(next.name)
    }
    @Test fun secondaryToolsAndPlanetDetailsRemainReachable() {
        mount { V6StarChartPage(empty, false, {}, {}) }
        compose.onNodeWithTag("V6ChartMore").performClick()
        compose.onNodeWithTag("V6LowMotion").performClick().assertIsOn()
        compose.onNodeWithTag("V6ChartDirectory").performClick()
        compose.onNodeWithTag("V6Body-g0:s0:y0:p0").performClick()
        compose.onNodeWithText("水星").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.onNodeWithTag("V6ChartMore").performClick()
        compose.onNodeWithTag("V6ChartFilter").performClick()
        compose.onNodeWithText("追溯每一份投入").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.onNodeWithTag("V6ChartMore").performClick()
        compose.onNodeWithText("最近成果").performClick()
        compose.onNodeWithText("每段专注都有自己的航迹").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.onNodeWithTag("V6ChartMore").performClick()
        compose.onNodeWithText("测绘阵列").performClick()
        compose.onNodeWithTag("V6SurveyUpgrade").assertExists()
    }
    @Test fun smallScreenLargeFontScrollsToStartAndSwitchControls() {
        var opened = false
        mount {
            CompositionLocalProvider(LocalDensity provides Density(2f, 1.3f)) {
                Box(Modifier.size(320.dp, 480.dp)) { V6StarChartPage(empty, true, { opened = true }, {}) }
            }
        }
        compose.onNodeWithTag("V6StarChartPage").performScrollToNode(hasTestTag("V6ChartOpenVoyage"))
        compose.onNodeWithTag("V6ChartOpenVoyage").assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(opened) }
        compose.onNodeWithTag("V6StarChartPage").performScrollToIndex(1)
        compose.onNodeWithTag("V6ChartSwitch").performClick()
        compose.onNodeWithTag("V6ChooseOverview").performClick()
        compose.onNodeWithTag("V6ChartRegion").assertTextEquals("群星总览")
    }
}
