package com.example.studyrpg.expedition.runtime

import com.example.studyrpg.core.protocol.StudyPalProtocol
import kotlinx.serialization.Serializable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Missing encoding/decoded fields describe the original identity manifest. */
@Serializable data class ExpeditionSnapshotManifest(
    val bytes: Int,
    val sha256: String,
    val revision: Long,
    val encoding: String = "identity",
    val decodedBytes: Int? = null,
    val decodedSha256: String? = null
)

data class ExpeditionSnapshotPacket(val manifest: ExpeditionSnapshotManifest, val bytes: ByteArray)
data class ExpeditionSnapshotTransferMetrics(val encoding: String, val decodedBytes: Int, val wireBytes: Int, val frames: Long, val mtu: Int)
data class ExpeditionSnapshotLimits(val maxWireBytes: Int = 64 * 1024 * 1024, val maxDecodedBytes: Int = 64 * 1024 * 1024) {
    init { require(maxWireBytes > 0 && maxDecodedBytes > 0) }
}

/** Bounded optional compression. Limits apply independently to encoded and expanded bytes. */
object ExpeditionSnapshotTransport {
    const val CHUNK_BYTES = 2048
    const val RETAINED_ACKNOWLEDGED_JOURNAL = 256
    private val digest = Regex("[0-9a-fA-F]{64}")

    fun pack(raw: String, revision: Long, acceptGzip: Boolean = false, limits: ExpeditionSnapshotLimits = ExpeditionSnapshotLimits()): ExpeditionSnapshotPacket {
        require(revision >= 0)
        val plain = raw.toByteArray(Charsets.UTF_8)
        require(plain.size in 1..limits.maxDecodedBytes) { "探索快照超过 64 MiB 解压上限；原档案保留，请先导出完整备份" }
        val compressed = if (acceptGzip && plain.size >= 1024) ByteArrayOutputStream().use { output ->
            GZIPOutputStream(output).use { it.write(plain) }; output.toByteArray()
        } else null
        val useGzip = compressed != null && compressed.size < plain.size
        val wire = if (useGzip) requireNotNull(compressed) else plain
        require(wire.size in 1..limits.maxWireBytes) { "探索快照超过传输字节上限" }
        val manifest = ExpeditionSnapshotManifest(wire.size, expeditionSha(wire), revision,
            if (useGzip) "gzip" else "identity", if (useGzip) plain.size else null, if (useGzip) expeditionSha(plain) else null)
        return ExpeditionSnapshotPacket(manifest, wire)
    }

    fun validateManifest(manifest: ExpeditionSnapshotManifest, limits: ExpeditionSnapshotLimits = ExpeditionSnapshotLimits()) {
        require(manifest.revision >= 0 && manifest.bytes in 1..limits.maxWireBytes) { "快照传输长度无效" }
        require(digest.matches(manifest.sha256)) { "快照传输校验值无效" }
        require(manifest.encoding in setOf("identity", "gzip")) { "不支持的快照压缩格式" }
        val decoded = manifest.decodedBytes ?: manifest.bytes
        require(decoded in 1..limits.maxDecodedBytes) { "快照解压长度超出上限" }
        if (manifest.encoding == "gzip") {
            require(manifest.decodedBytes != null && manifest.decodedSha256 != null && digest.matches(manifest.decodedSha256)) { "压缩快照缺少解压校验信息" }
        } else {
            require(decoded == manifest.bytes) { "未压缩快照长度不一致" }
            require(manifest.decodedSha256 == null || manifest.decodedSha256.equals(manifest.sha256, ignoreCase = true)) { "未压缩快照校验信息不一致" }
        }
    }

    fun unpack(manifest: ExpeditionSnapshotManifest, bytes: ByteArray, limits: ExpeditionSnapshotLimits = ExpeditionSnapshotLimits()): String {
        validateManifest(manifest, limits)
        require(bytes.size == manifest.bytes && expeditionSha(bytes).equals(manifest.sha256, ignoreCase = true)) { "快照传输校验失败" }
        if (manifest.encoding == "identity") return StudyPalProtocol.decodeUtf8(bytes)
        val expected = requireNotNull(manifest.decodedBytes)
        val output = ByteArrayOutputStream(minOf(expected, 65536))
        GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(count <= expected - output.size() && count <= limits.maxDecodedBytes - output.size()) { "快照实际解压长度超出声明或上限" }
                output.write(buffer, 0, count)
            }
        }
        val decoded = output.toByteArray()
        require(decoded.size == expected && expeditionSha(decoded).equals(manifest.decodedSha256, ignoreCase = true)) { "快照解压校验失败" }
        return StudyPalProtocol.decodeUtf8(decoded)
    }
}

/** Sequential chunks have their own bounds, before the final checksum/decompression operation. */
class ExpeditionSnapshotReceiver(
    private val manifest: ExpeditionSnapshotManifest,
    private val limits: ExpeditionSnapshotLimits = ExpeditionSnapshotLimits()
) {
    private var nextIndex = 0
    private var finished = false
    private val output: ByteArrayOutputStream
    init { ExpeditionSnapshotTransport.validateManifest(manifest, limits); output = ByteArrayOutputStream(minOf(manifest.bytes, 65536)) }
    fun accept(index: Int, bytes: ByteArray) {
        require(!finished && index == nextIndex) { "快照片段顺序不一致" }
        require(bytes.size in 1..ExpeditionSnapshotTransport.CHUNK_BYTES && bytes.size <= manifest.bytes - output.size()) { "快照片段长度无效" }
        output.write(bytes); nextIndex++
    }
    fun finish(): String {
        require(!finished && output.size() == manifest.bytes) { "快照片段尚未完整接收" }
        finished = true
        return ExpeditionSnapshotTransport.unpack(manifest, output.toByteArray(), limits)
    }
}
