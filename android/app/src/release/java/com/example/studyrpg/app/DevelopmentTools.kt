package com.example.studyrpg.app

import android.content.Context
import androidx.compose.runtime.Composable
import com.example.studyrpg.core.game.GameContent
import com.example.studyrpg.feature.device.AndroidBleDeviceGateway

fun createRuntime(context: Context, profile: String, content: GameContent, controllerId: String): DeviceRuntime {
    if (profile == "expedition-first") return DeviceRuntime(AndroidBleDeviceGateway(context, controllerId, focusAccessory = profile == "expedition-first"))
    if (profile == "expedition-simulator") return DeviceRuntime(com.example.studyrpg.expedition.runtime.ExpeditionTaskGateway())
    require(profile == "real")
    return DeviceRuntime(AndroidBleDeviceGateway(context, controllerId, focusAccessory = profile == "expedition-first"))
}
@Composable fun DevelopmentTools(controller: AppController, onProfile: (String) -> Unit) { androidx.compose.material3.OutlinedButton(onClick={onProfile("expedition-simulator")}) { androidx.compose.material3.Text("回到学伴·启程 V6") } }
