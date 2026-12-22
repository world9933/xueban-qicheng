package com.example.studyrpg.expedition.ui

import androidx.compose.runtime.Composable
import com.example.studyrpg.expedition.runtime.ExpeditionController

@Composable fun V6ChartEntry(controller: ExpeditionController, onDevice: () -> Unit) {
    val universe = controller.deviceState?.snapshot?.v6?.universe ?: return
    V6StarChartPage(universe, controller.deviceState?.lowMotion == true, onDevice,
        onUpgrade = { controller.v6("surveyUpgrade") })
}
