package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.protocol.*
import com.example.studyrpg.feature.device.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.util.Base64

/** Keeps the legacy world coordinator disconnected in the isolated task-only host. */
class ExpeditionTaskGateway : DeviceGateway {
    override val connection = MutableStateFlow(DeviceConnection(detail = "探索模拟硬件由独立面板管理"))
    override val messages = emptyFlow<ProtocolEnvelope>()
    override suspend fun scan() = emptyList<DiscoveredDevice>()
    override suspend fun connect(deviceId: String) = throw ProtocolException("EXPEDITION_PANEL_REQUIRED")
    override suspend fun disconnect() = Unit
    override fun confirmIdentity(identity: DeviceIdentity) = throw ProtocolException("EXPEDITION_PANEL_REQUIRED")
    override fun clearIdentityConfirmation() = Unit
    override suspend fun exchange(request: ProtocolEnvelope): ProtocolEnvelope = throw ProtocolException("EXPEDITION_PANEL_REQUIRED")
}

/** Debug transport uses the production 12-byte frame format at MTU 23 in both directions.
 * Transfers freeze an entire committed state; chunks never mix revisions. Game inputs have no App opcode. */
class ExpeditionLink(private val device: ExpeditionDevice, val mtu: Int = 23, private val supportsSnapshotGzip: Boolean = true) {
    var connected = true; private set
    var dropNextResponse = false
    var dropNextProposalResponse = false
    var dropNextQueueCommitResponse = false
    private var sequence = 0L
    private var transferredFrames = 0L
    var lastSnapshotTransfer: ExpeditionSnapshotTransferMetrics? = null; private set
    fun disconnect() { connected = false }
    fun connect() { connected = true }
    private fun roundTrip(message: ProtocolEnvelope): ProtocolEnvelope {
        check(connected) { "模拟连接已断开" }
        val bytes = StudyPalProtocol.encode(message.copy(protocol = ProtocolVersion(1, 1)))
        val receiver = FragmentReassembler { 0L }
        var output: ByteArray? = null
        val frames = FragmentCodec.split(bytes, (++sequence) and 0xffff_ffffL, mtu)
        transferredFrames += frames.size
        frames.forEach { receiver.accept(it, mtu)?.let { body -> output = body } }
        val decoded = StudyPalProtocol.decode(requireNotNull(output))
        if (dropNextResponse) { dropNextResponse = false; throw ProtocolException("RESPONSE_TIMEOUT", "已丢弃本次模拟响应，请重新同步") }
        return decoded
    }
    fun hello(frozen: ExpeditionDeviceState = device.durableState()): DeviceHello {
        val s = frozen.snapshot
        val caps = device.lockCapabilities
        val hello = DeviceHello(protocolMinor = 1, firmwareVersion = "expedition-simulator-6.0", rulesVersion = s.rulesVersion,
            contentVersion = s.contentVersion, assetVersion = s.assetVersion, deviceId = s.deviceId, worldId = s.worldId,
            worldEpoch = s.worldEpoch, worldRevision = s.revision, lastEventSeq = s.eventSeq, worldMode = s.gameMode,
            capabilities = DeviceCapabilities(timer = true, screen = true, worldEngine = true,
                maxTaskItems = 50, displayWidth = 800, displayHeight = 480, expedition = true,
                lockControl = caps.actuator, drawerSensor = caps.drawer, lockFeedback = caps.boltFeedback,
                slotOccupancySensor = caps.occupancy, sensorSequence = caps.complete, sensorSampleTimestamp = caps.complete,
                sensorSource = if (caps.simulated) "SIMULATED" else if (caps.complete) "HARDWARE" else "UNKNOWN",
                transactionalTaskQueue = true))
        return expeditionJson.decodeFromJsonElement(roundTrip(ProtocolEnvelope(type = "HELLO_RESULT", payload = expeditionJson.encodeToJsonElement(hello).jsonObject)).payload)
    }
    fun fetchRaw(acceptGzip: Boolean = true): String {
        val frameStart = transferredFrames
        val frozen = device.durableState()
        val hello = hello(frozen)
        require(hello.supportsMode("EXPEDITION", frozen.snapshot.rulesVersion)) { "探索协议或规则版本不兼容" }
        // Compression is explicitly requested. An old receiver/no request gets identity bytes.
        val request = if (acceptGzip) roundTrip(ProtocolEnvelope(type = "EXPEDITION_SNAPSHOT_REQUEST", payload = buildJsonObject {
            putJsonArray("acceptedEncodings") { add("identity"); add("gzip") }
        }).addressedTo(hello.identity)) else null
        val gzipRequested = request?.payload?.get("acceptedEncodings")?.jsonArray?.any { it.jsonPrimitive.content == "gzip" } == true
        val transfer = ExpeditionSnapshotTransport.pack(expeditionJson.encodeToString(frozen), hello.worldRevision, supportsSnapshotGzip && gzipRequested)
        val manifestPayload = if (transfer.manifest.encoding == "identity") buildJsonObject {
            // Preserve the original three-field manifest for an identity transfer.
            put("bytes", transfer.manifest.bytes); put("sha256", transfer.manifest.sha256); put("revision", transfer.manifest.revision)
        } else expeditionJson.encodeToJsonElement(transfer.manifest).jsonObject
        val manifestPacket = roundTrip(ProtocolEnvelope(type = "EXPEDITION_MANIFEST", payload = manifestPayload).addressedTo(hello.identity))
        require(manifestPacket.deviceId == hello.deviceId && manifestPacket.worldId == hello.worldId && manifestPacket.worldEpoch == hello.worldEpoch)
        val manifest = expeditionJson.decodeFromJsonElement<ExpeditionSnapshotManifest>(manifestPacket.payload)
        require(manifest.revision == hello.worldRevision && (manifest.encoding != "gzip" || acceptGzip)) { "快照版本或压缩协商不一致" }
        val output = ExpeditionSnapshotReceiver(manifest)
        val bytes = transfer.bytes
        (bytes.indices step ExpeditionSnapshotTransport.CHUNK_BYTES).forEachIndexed { index, offset ->
            val packet = roundTrip(ProtocolEnvelope(type = "EXPEDITION_CHUNK", payload = buildJsonObject {
                put("index", index); put("data", Base64.getEncoder().encodeToString(bytes.copyOfRange(offset, minOf(offset + ExpeditionSnapshotTransport.CHUNK_BYTES, bytes.size))))
            }).addressedTo(hello.identity))
            require(packet.deviceId == hello.deviceId && packet.worldId == hello.worldId && packet.worldEpoch == hello.worldEpoch)
            require(packet.payload.getValue("index").jsonPrimitive.int == index)
            output.accept(index, Base64.getDecoder().decode(packet.payload.getValue("data").jsonPrimitive.content))
        }
        return output.finish().also {
            lastSnapshotTransfer = ExpeditionSnapshotTransferMetrics(manifest.encoding, manifest.decodedBytes ?: manifest.bytes,
                manifest.bytes, transferredFrames - frameStart, mtu)
        }
    }
    fun sendQueue(tasks: List<ExpeditionTask>, revision: Long, taskRevision: Long = revision, queueDate: String? = null) {
        val hello = hello()
        require(hello.capabilities.transactionalTaskQueue) { "设备不支持完整任务队列事务，原列表保留" }
        val digest = queueDigest(tasks)
        val manifest = QueueTransactionManifest("queue:${hello.worldId}:${hello.worldEpoch}:$revision:$digest", hello.deviceId, hello.worldId, hello.worldEpoch,
            revision, taskRevision, queueDate, tasks.size, digest)
        val begin = roundTrip(ProtocolEnvelope(type = "EXPEDITION_QUEUE_BEGIN", payload = expeditionJson.encodeToJsonElement(manifest).jsonObject).addressedTo(hello.identity))
        device.beginQueueTransaction(expeditionJson.decodeFromJsonElement(begin.payload))
        tasks.forEachIndexed { index, task ->
            val item = QueueTransactionItem(manifest.id, index, task)
            val packet = roundTrip(ProtocolEnvelope(type = "EXPEDITION_QUEUE_ITEM", payload = expeditionJson.encodeToJsonElement(item).jsonObject).addressedTo(hello.identity))
            device.receiveQueueItem(expeditionJson.decodeFromJsonElement(packet.payload))
        }
        val commit = roundTrip(ProtocolEnvelope(type = "EXPEDITION_QUEUE_COMMIT", payload = buildJsonObject { put("transactionId", manifest.id) }).addressedTo(hello.identity))
        val receipt = device.commitQueueTransaction(commit.payload.getValue("transactionId").jsonPrimitive.content)
        if (dropNextQueueCommitResponse) { dropNextQueueCommitResponse = false; dropNextResponse = true }
        val confirmation = roundTrip(ProtocolEnvelope(type = "EXPEDITION_QUEUE_RESULT", payload = expeditionJson.encodeToJsonElement(receipt).jsonObject).addressedTo(hello.identity))
        require(expeditionJson.decodeFromJsonElement<QueueTransactionReceipt>(confirmation.payload).manifest == manifest)
    }
    fun acknowledgeTaskCompletion(result: TaskCompletionEvent) {
        val hello = hello()
        val packet = roundTrip(ProtocolEnvelope(type = "EXPEDITION_TASK_COMPLETION_RESULT",
            payload = expeditionJson.encodeToJsonElement(result).jsonObject).addressedTo(hello.identity))
        device.acknowledgeTaskCompletion(expeditionJson.decodeFromJsonElement(packet.payload))
    }
    fun applyBaseProposal(proposal: BaseProposal): BaseProposal {
        val hello = hello()
        val request = roundTrip(ProtocolEnvelope(type = "EXPEDITION_BASE_PROPOSAL",
            payload = expeditionJson.encodeToJsonElement(proposal).jsonObject).addressedTo(hello.identity))
        val result = device.applyBaseProposal(expeditionJson.decodeFromJsonElement(request.payload))
        if (dropNextProposalResponse) { dropNextProposalResponse = false; dropNextResponse = true }
        val response = roundTrip(ProtocolEnvelope(type = "EXPEDITION_BASE_PROPOSAL_RESULT",
            payload = expeditionJson.encodeToJsonElement(result).jsonObject).addressedTo(hello.identity))
        return expeditionJson.decodeFromJsonElement(response.payload)
    }
    /** Call only after the complete snapshot and its sessions commit to Room. */
    fun acknowledge(revision: Long) {
        val hello = hello()
        val ack = roundTrip(ProtocolEnvelope(type = "EXPEDITION_ACK", payload = buildJsonObject { put("revision", revision) }).addressedTo(hello.identity))
        device.acknowledge(ack.payload.getValue("revision").jsonPrimitive.long)
    }
}
