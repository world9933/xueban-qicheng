package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.expedition.core.*

/** Historical V4/V5 regression fixture only. Product constructors and V6 tests use the true default. */
internal fun legacyExpeditionDevice(content: ExpeditionContent, store: ExpeditionStateStore,
    clock: ExpeditionClock, profile: String, controllerId: String, deferBootRecovery: Boolean = false,
    lockCapabilities: LockSensorCapabilities = if (profile == "expedition-demo") LockSensorCapabilities.simulation() else LockSensorCapabilities(),
    chartRules: StarChartRules = V5Content.starChartRules): ExpeditionDevice =
    ExpeditionDevice(content, store, clock, profile, controllerId, deferBootRecovery, lockCapabilities,
        chartRules, enableV6Migration = false)
