package com.example.studyrpg.expedition.runtime

import androidx.room.withTransaction
import com.example.studyrpg.core.database.MetadataEntity
import com.example.studyrpg.core.database.StudyDatabase
import com.example.studyrpg.expedition.core.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable enum class BaseProposalStatus { PENDING, APPLIED, REJECTED }
@Serializable data class BaseProposal(val id: String, val worldId: String, val worldEpoch: Long,
    val kind: ExpeditionActionKind, val equipment: Equipment? = null, val slot: Int? = null, val itemId: String? = null,
    val status: BaseProposalStatus = BaseProposalStatus.PENDING, val message: String = "方案已保存，等待设备确认")

val baseProposalKinds = setOf(ExpeditionActionKind.CRAFT, ExpeditionActionKind.EQUIP, ExpeditionActionKind.PLANT,
    ExpeditionActionKind.HARVEST, ExpeditionActionKind.APPLY_COSMETIC, ExpeditionActionKind.BUILD,
    ExpeditionActionKind.ACCELERATE_BUILD, ExpeditionActionKind.ACK_UNVEILING, ExpeditionActionKind.SELECT_SUPPORT,
    ExpeditionActionKind.SELECT_COMPANION, ExpeditionActionKind.TRAIN_COMPANION, ExpeditionActionKind.EQUIP_TOOL,
    ExpeditionActionKind.UNLOCK_LANDING)

/** Phone-side plans do not reserve resources. Only the device response changes the displayed confirmed world. */
class ExpeditionBaseProposalStore(private val db: StudyDatabase) {
    private val key = "expedition.base-proposals"
    suspend fun all(): List<BaseProposal> = db.dao().meta(key)?.let { expeditionJson.decodeFromString(it) } ?: emptyList()
    suspend fun put(proposal: BaseProposal) = db.withTransaction {
        require(proposal.kind in baseProposalKinds)
        val old = all()
        val previous = old.find { it.id == proposal.id }
        if (previous != null) {
            require(previous.copy(status = proposal.status, message = proposal.message) == proposal) { "基地方案身份冲突" }
            require(previous.status == BaseProposalStatus.PENDING || previous == proposal) { "已确认方案不能覆盖" }
        }
        db.dao().putMeta(MetadataEntity(key, expeditionJson.encodeToString(old.filterNot { it.id == proposal.id } + proposal)))
    }
}
