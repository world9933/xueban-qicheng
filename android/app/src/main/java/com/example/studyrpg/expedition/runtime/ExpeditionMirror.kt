package com.example.studyrpg.expedition.runtime

import androidx.room.withTransaction
import com.example.studyrpg.core.database.*
import com.example.studyrpg.expedition.core.ExpeditionSnapshot
import com.example.studyrpg.expedition.core.FocusAccounting
import com.example.studyrpg.expedition.core.V5FocusAccounting
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Task DB stores expedition payload under its own key; the legacy world decoder never sees it. */
class ExpeditionMirror(private val db: StudyDatabase, private val profile: String) {
    suspend fun accept(raw: String): ExpeditionSnapshot {
        val root = expeditionJson.parseToJsonElement(raw).jsonObject
        val header = root.getValue("snapshot").jsonObject
        val versions = listOf("rulesVersion", "contentVersion", "snapshotSchemaVersion", "assetVersion").map { header[it]?.jsonPrimitive?.intOrNull }
        val supported = header["gameMode"]?.jsonPrimitive?.content == "EXPEDITION" &&
            versions in listOf(listOf(4, 2, 2, 4), listOf(5, 3, 3, 5), listOf(6, 4, 4, 6)) &&
            header["protocolVersion"]?.jsonPrimitive?.content == "1.1"
        if (!supported) {
            db.dao().putMeta(MetadataEntity("expedition.unsupported.raw", raw))
            error("探索版本不兼容，原始快照已保留，禁止写入")
        }
        val incoming = expeditionJson.decodeFromString<ExpeditionDeviceState>(raw)
        val s = incoming.snapshot
        require(s.profile == profile)
        FocusAccounting.validate(s.focus)
        if (s.rulesVersion >= 5) V5FocusAccounting.validate(s)
        require(s.focus.totalCreditedSeconds == s.focus.reserveSeconds + s.focus.netAllocatedSeconds)
        db.withTransaction {
            val dao = db.dao()
            dao.meta("expedition.snapshot")?.let { previous ->
                val old = expeditionJson.decodeFromString<ExpeditionSnapshot>(previous)
                require(old.worldId == s.worldId && old.worldEpoch == s.worldEpoch && old.controllerId == s.controllerId) { "探索世界身份变化，禁止合并" }
                require(s.revision >= old.revision) { "过期探索快照" }
                if (s.revision == old.revision) require(s == old) { "同一世界修订号内容冲突" }
            }
            val sessions = (incoming.sessions + listOfNotNull(incoming.session)).distinctBy { it.sessionId }
            sessions.forEach { session ->
                require(session.worldId == s.worldId && session.deviceId == s.deviceId && session.rulesVersion in setOf(2, 4, 5, 6))
                require(session.effectiveSeconds == session.committedEffectiveSeconds)
                require(session.verifiedLockSeconds == session.committedVerifiedLockSeconds && session.verifiedLockSeconds in 0..session.effectiveSeconds)
                require(session.verificationSource != "SIMULATED" || profile == "expedition-demo")
                val old = dao.session(session.sessionId)
                require(old == null || session.effectiveSeconds >= old.effectiveSeconds)
                dao.putSession(FocusSessionEntity(session.sessionId, s.deviceId, s.worldId, s.worldEpoch,
                    session.taskId, session.occurrenceId, session.taskTitle, session.listName.orEmpty(),
                    session.taskPath.joinToString(" / "), session.effectiveSeconds, s.revision, expeditionJson.encodeToString(session)))
                session.segments.forEach { segment -> dao.putSegment(FocusSegmentEntity(segment.segmentId, session.sessionId,
                    segment.sequence, segment.effectiveSeconds, segment.localDate, segment.startedAtUtc, segment.endedAtUtc,
                    expeditionJson.encodeToString(segment))) }
                session.occurrenceId?.let { dao.markHistory(it) }
            }
            incoming.journal.forEach { event ->
                if (dao.event(event.actionId) == null) dao.insertEvent(DeviceEventEntity(event.actionId, s.worldId, s.worldEpoch,
                    event.revision, event.revision, event.kind, payload = expeditionJson.encodeToString(event)))
            }
            dao.putMeta(MetadataEntity("expedition.snapshot", expeditionJson.encodeToString(s)))
            dao.putMeta(MetadataEntity("expedition.device.raw", raw))
            dao.putMeta(MetadataEntity("expedition.syncedAt", System.currentTimeMillis().toString()))
        }
        return s
    }
}
