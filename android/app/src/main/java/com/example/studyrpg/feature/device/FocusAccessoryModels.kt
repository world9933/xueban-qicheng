package com.example.studyrpg.feature.device

import com.example.studyrpg.core.protocol.FocusAccessorySessionState
import com.example.studyrpg.core.protocol.DeviceHello

data class TaskQueueSyncResult(val revision: Long, val itemCount: Int, val deferred: Boolean, val taskIds: Set<String> = emptySet())
data class EventSyncResult(val receivedCount: Int, val creditedCount: Int, val acknowledgedThrough: Long, val pendingCount: Int)
data class TaskCompletionSyncResult(val supported: Boolean, val receivedCount: Int = 0, val acknowledgedCount: Int = 0)
data class FocusAccessoryCompletionPollResult(val completions: TaskCompletionSyncResult, val requiresFullSync: Boolean = false)
data class FocusAccessorySyncResult(val queue: TaskQueueSyncResult, val session: FocusAccessorySessionState,
    val events: EventSyncResult, val completedAt: Long, val completions: TaskCompletionSyncResult = TaskCompletionSyncResult(false))

internal object FocusAccessoryPollingPolicy {
    fun requiresFullSync(hello: DeviceHello, appliedEventSeq: Long, syncedQueueRevision: Long?,
        localTaskRevision: Long): Boolean =
        hello.lastEventSeq > appliedEventSeq || hello.firstAvailableEventSeq <= appliedEventSeq ||
            syncedQueueRevision != localTaskRevision

    fun shouldPollTaskCompletions(hello: DeviceHello): Boolean = hello.capabilities.taskCompletionRequests
}
