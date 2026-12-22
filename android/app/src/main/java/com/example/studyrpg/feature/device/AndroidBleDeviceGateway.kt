@file:Suppress("DEPRECATION")

package com.example.studyrpg.feature.device

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.example.studyrpg.core.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Foreground-only BLE Central. The firmware must require authenticated encryption on RX/TX.
 * BOND_BONDED alone cannot prove peer-side GATT permissions: verify those on physical hardware.
 */
@SuppressLint("MissingPermission")
class AndroidBleDeviceGateway(
    context: Context,
    private val controllerId: String,
    expectedIdentity: DeviceIdentity? = null,
    private val focusAccessory: Boolean = false,
) : DeviceGateway {
    private fun compatible(hello: DeviceHello) = if (focusAccessory) hello.canSyncFocusAccessory else hello.canWriteWorld
    private val app = context.applicationContext
    private val adapter get() = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = MutableStateFlow(DeviceConnection())
    override val connection = state.asStateFlow()
    private val incoming = MutableSharedFlow<ProtocolEnvelope>(extraBufferCapacity = 64)
    override val messages = incoming.asSharedFlow()
    private val lifecycleLock = Mutex()
    private val operationLock = Mutex()
    private val messageLock = Mutex()
    private val scanLock = Mutex()
    private val locators = ConcurrentHashMap<String, String>()
    private val assembler = FragmentReassembler(SystemClock::elapsedRealtime)
    private var acceptedIdentity = expectedIdentity
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var operation: GattOperation? = null
    @Volatile private var pendingResponse: PendingResponse? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var sequence = 0L
    private var mtu = 23
    private data class GattOperation(val kind: String, val result: CompletableDeferred<Int>)
    private data class PendingResponse(val id: String, val response: CompletableDeferred<ProtocolEnvelope>)

    companion object {
        fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun ensurePermissions(scan: Boolean = false) {
        val permissions = if (Build.VERSION.SDK_INT >= 31) {
            if (scan) requiredPermissions() else arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
        } else if (scan) requiredPermissions() else emptyArray()
        if (permissions.any { ContextCompat.checkSelfPermission(app, it) != PackageManager.PERMISSION_GRANTED }) {
            throw ProtocolException("PERMISSION_REQUIRED", "请授予附近设备权限后重试；任务和记录仍可使用。")
        }
        if (adapter == null) throw ProtocolException("BLE_UNAVAILABLE", "当前设备不支持蓝牙。")
        if (adapter?.isEnabled != true) throw ProtocolException("BLUETOOTH_OFF", "请开启系统蓝牙。")
    }

    override suspend fun scan(): List<DiscoveredDevice> = scanLock.withLock {
        ensurePermissions(scan = true)
        if (gatt != null) throw ProtocolException("ALREADY_CONNECTED", "请先断开当前设备再扫描。")
        state.value = DeviceConnection(phase = ConnectionPhase.SCANNING)
        val found = ConcurrentHashMap<String, DiscoveredDevice>()
        val failure = CompletableDeferred<Int>()
        val scanner = adapter?.bluetoothLeScanner ?: throw ProtocolException("BLE_UNAVAILABLE")
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device
                found[device.address] = DiscoveredDevice(device.address, result.scanRecord?.deviceName ?: device.name ?: "学伴设备", result.rssi, device.bondState == BluetoothDevice.BOND_BONDED)
            }
            override fun onScanFailed(errorCode: Int) { failure.complete(errorCode) }
        }
        try {
            scanner.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(UUID.fromString(StudyPalProtocol.SERVICE_UUID))).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            val error = withTimeoutOrNull(4_000) { failure.await() }
            if (error != null) throw ProtocolException("SCAN_FAILED", "扫描失败（$error），请重试。")
            found.values.sortedByDescending { it.rssi }
        } catch (failure: Exception) {
            if (failure !is CancellationException) reportFailure(failure)
            throw failure
        } finally {
            scanner.stopScan(callback)
            if (state.value.phase == ConnectionPhase.SCANNING) state.value = DeviceConnection()
        }
    }

    override suspend fun connect(deviceId: String) = lifecycleLock.withLock {
        ensurePermissions()
        closeGatt()
        try {
            val address = locators[deviceId] ?: deviceId
            if (!BluetoothAdapter.checkBluetoothAddress(address)) throw ProtocolException("DEVICE_NOT_DISCOVERED", "请扫描并选择设备。")
            val device = adapter!!.getRemoteDevice(address)
            state.value = DeviceConnection(phase = ConnectionPhase.BONDING)
            ensureBond(device)
            state.value = DeviceConnection(phase = ConnectionPhase.CONNECTING, bonded = true)
            val connected = CompletableDeferred<Int>()
            operation = GattOperation("connect", connected)
            gatt = device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE)
            checkGattStatus(withTimeout(15_000) { connected.await() })
            operation = null
            state.value = state.value.copy(phase = ConnectionPhase.DISCOVERING)
            perform("services") { it.discoverServices() }
            val service = gatt!!.getService(UUID.fromString(StudyPalProtocol.SERVICE_UUID)) ?: throw ProtocolException("SERVICE_MISSING")
            rx = service.getCharacteristic(UUID.fromString(StudyPalProtocol.RX_UUID)) ?: throw ProtocolException("RX_MISSING")
            tx = service.getCharacteristic(UUID.fromString(StudyPalProtocol.TX_UUID)) ?: throw ProtocolException("TX_MISSING")
            if ((rx!!.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) == 0 || (tx!!.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0) throw ProtocolException("INVALID_GATT_PROPERTIES")
            state.value = state.value.copy(phase = ConnectionPhase.NEGOTIATING)
            // Await negotiation through the same serialized GATT operation queue. At MTU 23,
            // full task pages can exceed the peripheral's fragment assembly timeout.
            perform("mtu") { it.requestMtu(247) }
            if (gatt?.setCharacteristicNotification(tx, true) != true) throw ProtocolException("SUBSCRIBE_FAILED")
            val ccc = tx!!.getDescriptor(UUID.fromString(StudyPalProtocol.CCC_UUID)) ?: throw ProtocolException("CCC_MISSING")
            perform("descriptor") { client ->
                if (Build.VERSION.SDK_INT >= 33) client.writeDescriptor(ccc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                else { ccc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; client.writeDescriptor(ccc) }
            }
            val helloRequest = ProtocolEnvelope(protocol = ProtocolVersion(1, if (focusAccessory) 1 else 0), type = "HELLO", payload = buildJsonObject {
                put("controllerId", controllerId); put("protocolMajor", 1); put("protocolMinor", if (focusAccessory) 1 else 0)
                put("rulesVersion", if (focusAccessory) 6 else 1); put("contentVersion", 1); put("assetVersion", 1)
            })
            val response = exchange(helloRequest)
            if (response.type != "HELLO_RESULT") throw ProtocolException("INVALID_HELLO")
            val hello = StudyPalProtocol.json.decodeFromJsonElement<DeviceHello>(response.payload)
            if (response.deviceId != hello.deviceId || response.worldId != hello.worldId || response.worldEpoch != hello.worldEpoch) throw ProtocolException("IDENTITY_MISMATCH")
            if (hello.worldRevision < 0 || hello.lastEventSeq < 0 || hello.controllerHighWater < 0) throw ProtocolException("INVALID_HELLO")
            if (acceptedIdentity != null && acceptedIdentity != hello.identity) throw ProtocolException("IDENTITY_MISMATCH", "设备世界与已绑定档案不同，未接受或覆盖任何存档。")
            locators[hello.deviceId] = address
            state.value = DeviceConnection(
                phase = if (!compatible(hello)) ConnectionPhase.DIAGNOSTIC else if (acceptedIdentity == null) ConnectionPhase.AWAITING_CONFIRMATION else ConnectionPhase.READY,
                hello = hello, bonded = true, identityConfirmed = acceptedIdentity == hello.identity,
                mtu = mtu, lastMessageAt = System.currentTimeMillis(),
                detail = if (!compatible(hello)) "版本或设备能力不兼容，仅可诊断。" else null,
            )
        } catch (failure: Exception) {
            closeGatt()
            if (failure !is CancellationException) reportFailure(failure)
            throw failure
        }
    }

    override fun confirmIdentity(identity: DeviceIdentity) {
        val hello = state.value.hello ?: throw ProtocolException("NOT_CONNECTED")
        if (hello.identity != identity) throw ProtocolException("IDENTITY_MISMATCH")
        if (!state.value.bonded) throw ProtocolException("UNPAIRED")
        if (acceptedIdentity != null && acceptedIdentity != identity) throw ProtocolException("IDENTITY_MISMATCH")
        acceptedIdentity = identity
        state.value = state.value.copy(identityConfirmed = true, phase = if (compatible(hello)) ConnectionPhase.READY else ConnectionPhase.DIAGNOSTIC)
    }

    override fun clearIdentityConfirmation() {
        acceptedIdentity = null
        state.value = state.value.copy(identityConfirmed = false,
            phase = if (state.value.hello != null && state.value.phase == ConnectionPhase.READY) ConnectionPhase.AWAITING_CONFIRMATION else state.value.phase)
    }

    override suspend fun disconnect() = lifecycleLock.withLock { closeGatt(); state.value = DeviceConnection() }

    override suspend fun exchange(request: ProtocolEnvelope): ProtocolEnvelope = messageLock.withLock {
        ensurePermissions()
        if (focusAccessory && request.type !in FocusAccessoryProtocol.messageMappings.map { it.requestType })
            throw ProtocolException("FOCUS_UNSUPPORTED_MESSAGE")
        val client = gatt ?: throw ProtocolException("NOT_CONNECTED")
        if (client.device.bondState != BluetoothDevice.BOND_BONDED) throw ProtocolException("UNPAIRED")
        if (request.type != "HELLO") {
            val hello = state.value.hello ?: throw ProtocolException("IDENTITY_NOT_VERIFIED")
            if (request.deviceId != hello.deviceId || request.worldId != hello.worldId || request.worldEpoch != hello.worldEpoch) throw ProtocolException("IDENTITY_MISMATCH")
            if (request.type in setOf("WORLD_COMMAND", "ABANDON_COMMAND", "TASK_QUEUE_STAGE", "TASK_QUEUE_COMMIT",
                    "SETTINGS_UPDATE", "TIME_SYNC", "ACK_EVENTS", "SET_CLIENT_CAPABILITIES",
                    "GET_TASK_COMPLETIONS", "ACK_TASK_COMPLETIONS")) {
                if (!state.value.identityConfirmed) throw ProtocolException("IDENTITY_NOT_CONFIRMED")
                if (!compatible(hello)) throw ProtocolException(if (hello.protocolMajor != 1) "UNSUPPORTED_PROTOCOL" else "RULES_MISMATCH")
            }
        }
        val bytes = StudyPalProtocol.encode(request)
        sequence = (sequence + 1) and 0xffff_ffffL
        val frames = FragmentCodec.split(bytes, sequence, mtu)
        val response = CompletableDeferred<ProtocolEnvelope>()
        pendingResponse = PendingResponse(request.messageId, response)
        try {
            repeat(StudyPalProtocol.MAX_ATTEMPTS) {
                for (frame in frames) {
                    perform("write") { connection ->
                        val target = rx ?: throw ProtocolException("NOT_CONNECTED")
                        if (Build.VERSION.SDK_INT >= 33) connection.writeCharacteristic(target, frame, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
                        else { target.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; target.value = frame; connection.writeCharacteristic(target) }
                    }
                }
                val result = withTimeoutOrNull(StudyPalProtocol.RESPONSE_TIMEOUT_MS) { response.await() }
                if (result != null) return@withLock result
            }
            throw ProtocolException("RESULT_UNKNOWN", "设备结果待确认；重连后查询原命令。")
        } finally { pendingResponse = null }
    }

    private suspend fun ensureBond(device: BluetoothDevice) {
        if (device.bondState == BluetoothDevice.BOND_BONDED) return
        val result = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val changed: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) else intent?.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                if (changed?.address != device.address) return
                when (intent?.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                    BluetoothDevice.BOND_BONDED -> result.complete(true)
                    BluetoothDevice.BOND_NONE -> result.complete(false)
                }
            }
        }
        // Bluetooth broadcasts originate from the system Bluetooth application.
        ContextCompat.registerReceiver(app, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        try {
            if (device.bondState == BluetoothDevice.BOND_BONDED) return
            if (device.bondState != BluetoothDevice.BOND_BONDING && !device.createBond()) throw ProtocolException("PAIRING_FAILED")
            if (!withTimeout(60_000) { result.await() }) throw ProtocolException("PAIRING_CANCELLED", "配对被取消；请在设备上重新打开配对窗口。")
        } finally { app.unregisterReceiver(receiver) }
    }

    private suspend fun perform(kind: String, start: (BluetoothGatt) -> Boolean): Int = operationLock.withLock {
        val client = gatt ?: throw ProtocolException("NOT_CONNECTED")
        val completion = CompletableDeferred<Int>()
        operation = GattOperation(kind, completion)
        try {
            if (!start(client)) throw ProtocolException("GATT_START_FAILED", "GATT 操作未启动：$kind")
            val status = withTimeout(StudyPalProtocol.RESPONSE_TIMEOUT_MS) { completion.await() }
            checkGattStatus(status)
            status
        } catch (failure: TimeoutCancellationException) {
            closeGatt()
            reportFailure(ProtocolException("RESULT_UNKNOWN", "蓝牙操作超时，已断开；命令结果需重新确认。"))
            throw ProtocolException("RESULT_UNKNOWN", "蓝牙操作超时，命令结果待确认。", failure)
        } finally { operation = null }
    }

    private fun checkGattStatus(status: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS) throw ProtocolException(if (status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION || status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION) "UNPAIRED" else "GATT_ERROR", "蓝牙返回状态 $status")
    }

    private fun complete(client: BluetoothGatt, kind: String, status: Int) {
        if (client !== gatt) return
        operation?.takeIf { it.kind == kind }?.result?.complete(status)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(client: BluetoothGatt, status: Int, newState: Int) {
            if (client !== gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED) complete(client, "connect", status)
            else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                operation?.result?.completeExceptionally(ProtocolException("DISCONNECTED"))
                pendingResponse?.response?.completeExceptionally(ProtocolException("RESULT_UNKNOWN"))
                closeGatt()
                state.value = state.value.copy(phase = ConnectionPhase.DISCONNECTED, bonded = false, errorCode = "DISCONNECTED", detail = "设备已断开；显示的是最后确认状态。")
            }
        }
        override fun onServicesDiscovered(client: BluetoothGatt, status: Int) { complete(client, "services", status) }
        override fun onDescriptorWrite(client: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) { complete(client, "descriptor", status) }
        override fun onCharacteristicWrite(client: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) { complete(client, "write", status) }
        override fun onMtuChanged(client: BluetoothGatt, value: Int, status: Int) {
            if (client === gatt && status == BluetoothGatt.GATT_SUCCESS) { mtu = value.coerceIn(23, 517); state.value = state.value.copy(mtu = mtu) }
            complete(client, "mtu", status)
        }
        override fun onCharacteristicChanged(client: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) { receive(client, characteristic, value) }
        override fun onCharacteristicChanged(client: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) receive(client, characteristic, characteristic.value ?: return)
        }
    }

    private fun receive(client: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        if (client !== gatt || characteristic.uuid.toString() != StudyPalProtocol.TX_UUID) return
        try {
            val complete = assembler.accept(value.copyOf(), mtu) ?: return
            val message = StudyPalProtocol.decode(complete)
            val hello = state.value.hello
            if (hello != null && (message.deviceId != hello.deviceId || message.worldId != hello.worldId || message.worldEpoch != hello.worldEpoch)) throw ProtocolException("IDENTITY_MISMATCH")
            state.value = state.value.copy(lastMessageAt = System.currentTimeMillis())
            if (hello != null && message.type == "HELLO_RESULT") {
                val refreshed = StudyPalProtocol.json.decodeFromJsonElement<DeviceHello>(message.payload)
                if (refreshed.identity != hello.identity) throw ProtocolException("IDENTITY_MISMATCH")
                state.value = state.value.copy(hello = refreshed)
            }
            val pending = pendingResponse
            if (pending != null && pending.id == message.messageId) pending.response.complete(message)
            scope.launch { incoming.emit(message) }
        } catch (failure: Exception) {
            assembler.reset()
            state.value = state.value.copy(errorCode = (failure as? ProtocolException)?.code ?: "INVALID_FRAME", detail = "收到无效数据，未应用任何记录。")
        }
    }

    private fun closeGatt() {
        val old = gatt
        gatt = null
        runCatching { old?.disconnect(); old?.close() }
        operation?.result?.completeExceptionally(ProtocolException("DISCONNECTED"))
        pendingResponse?.response?.completeExceptionally(ProtocolException("RESULT_UNKNOWN"))
        operation = null; rx = null; tx = null; mtu = 23; assembler.reset()
    }

    private fun reportFailure(failure: Exception) {
        state.value = state.value.copy(phase = ConnectionPhase.ERROR, errorCode = (failure as? ProtocolException)?.code ?: "BLUETOOTH_ERROR", detail = failure.message)
    }
}
