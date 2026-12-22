package com.example.studyrpg.feature.device

import com.example.studyrpg.core.protocol.DeviceHello
import com.example.studyrpg.core.protocol.DeviceIdentity
import com.example.studyrpg.core.protocol.ProtocolEnvelope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class ConnectionPhase { DISCONNECTED, SCANNING, BONDING, CONNECTING, DISCOVERING, NEGOTIATING, AWAITING_CONFIRMATION, READY, DIAGNOSTIC, ERROR }

data class DeviceConnection(
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val hello: DeviceHello? = null,
    val bonded: Boolean = false,
    val identityConfirmed: Boolean = false,
    val mtu: Int = 23,
    val errorCode: String? = null,
    val detail: String? = null,
    val lastMessageAt: Long? = null,
)

data class DiscoveredDevice(val id: String, val name: String, val rssi: Int, val bonded: Boolean)

interface DeviceGateway {
    val connection: StateFlow<DeviceConnection>
    val messages: Flow<ProtocolEnvelope>
    suspend fun scan(): List<DiscoveredDevice>
    suspend fun connect(deviceId: String)
    suspend fun disconnect()
    /** Call only after the user accepts the displayed device world, or with a persisted binding. */
    fun confirmIdentity(identity: DeviceIdentity)
    /** Forget only this app's accepted world identity; does not change device data or OS bonds. */
    fun clearIdentityConfirmation()
    suspend fun exchange(request: ProtocolEnvelope): ProtocolEnvelope
}
