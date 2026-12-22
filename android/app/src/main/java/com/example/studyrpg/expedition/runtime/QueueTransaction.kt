package com.example.studyrpg.expedition.runtime

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable data class QueueTransactionManifest(
    val id: String, val deviceId: String, val worldId: String, val worldEpoch: Long,
    val revision: Long, val taskRevision: Long, val queueDate: String?, val count: Int, val sha256: String
)
@Serializable data class QueueTransactionItem(val transactionId: String, val index: Int, val task: ExpeditionTask)
@Serializable data class QueueTransactionReceipt(val manifest: QueueTransactionManifest)
fun queueDigest(tasks: List<ExpeditionTask>): String = expeditionSha(expeditionJson.encodeToString(tasks).toByteArray(Charsets.UTF_8))

/** Uncommitted pages are volatile. A disconnect or boot can discard them without changing the confirmed queue. */
internal class QueueTransactionBuffer(val manifest: QueueTransactionManifest, val startedMonotonic: Long) {
    val items = mutableMapOf<Int, ExpeditionTask>()
    fun add(item: QueueTransactionItem) {
        require(item.transactionId == manifest.id && item.index in 0 until manifest.count) { "队列分页身份或索引不匹配" }
        items[item.index]?.let { require(it == item.task) { "同一队列分页内容冲突" } }
        items[item.index] = item.task
    }
    fun complete(): List<ExpeditionTask> {
        require(items.size == manifest.count) { "队列尚未接收完整，原列表保留" }
        val tasks = (0 until manifest.count).map { items.getValue(it) }
        require(queueDigest(tasks) == manifest.sha256) { "队列摘要校验失败，原列表保留" }
        require(tasks.map { it.occurrenceId }.distinct().size == tasks.size) { "队列含重复任务实例" }
        return tasks
    }
}
