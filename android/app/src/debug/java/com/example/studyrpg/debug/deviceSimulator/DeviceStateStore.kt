package com.example.studyrpg.debug.deviceSimulator

import com.example.studyrpg.core.game.GameContent
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

interface DeviceStateStore { fun read(): SimulatorPersistentState?; fun write(state: SimulatorPersistentState) }
class MemoryDeviceStateStore : DeviceStateStore {
    private var value: SimulatorPersistentState? = null
    override fun read() = value
    override fun write(state: SimulatorPersistentState) { value = state }
}
/** Alternating fsynced generations: a torn write leaves the other complete generation readable. */
class AtomicJsonDeviceStore(private val directory: File, private val name: String = "simulator-v2") : DeviceStateStore {
    @Serializable private data class Record(val generation: Long, val sha256: String, val payload: String)
    private fun slot(index: Int) = File(directory, "$name.slot$index.json")
    private fun checksum(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun records(): List<Record> = (0..1).mapNotNull { index ->
        runCatching { GameContent.json.decodeFromString<Record>(slot(index).readText()).takeIf { checksum(it.payload) == it.sha256 } }.getOrNull()
    }
    @Synchronized override fun read(): SimulatorPersistentState? {
        val valid = records().maxByOrNull { it.generation }
        check(valid != null || (0..1).none { slot(it).exists() }) { "模拟设备存档损坏；保留原文件并停止确认，请从备份恢复。" }
        return valid?.let { GameContent.json.decodeFromString<SimulatorPersistentState>(it.payload) }
    }
    @Synchronized override fun write(state: SimulatorPersistentState) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create simulator store" }
        val generation = (records().maxOfOrNull { it.generation } ?: 0) + 1
        val payload = GameContent.json.encodeToString(state)
        val bytes = GameContent.json.encodeToString(Record(generation, checksum(payload), payload)).toByteArray(Charsets.UTF_8)
        val target = slot((generation % 2).toInt())
        val temporary = File(directory, "$name.pending")
        FileOutputStream(temporary).use { it.write(bytes); it.flush(); it.fd.sync() }
        check(!target.exists() || target.delete()) { "Cannot rotate simulator generation" }
        check(temporary.renameTo(target)) { "Cannot commit simulator generation" }
    }
}
