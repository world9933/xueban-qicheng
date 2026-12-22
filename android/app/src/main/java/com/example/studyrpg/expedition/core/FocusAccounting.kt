package com.example.studyrpg.expedition.core

/** Cumulative checkpoints are the only credit source; all allocation and refund entries retain frozen provenance. */
object FocusAccounting {
    fun credit(ledger: FocusLedger, checkpoint: FocusCheckpoint): FocusLedger {
        require(checkpoint.sessionId.isNotBlank() && checkpoint.committedEffectiveSeconds >= 0) { "INVALID_CHECKPOINT" }
        val previous = ledger.watermarks[checkpoint.sessionId] ?: 0
        val source = ledger.sources[checkpoint.sessionId] ?: checkpoint.source()
        require(source == checkpoint.source()) { "SESSION_SOURCE_CHANGED" }
        if (checkpoint.committedEffectiveSeconds <= previous) return ledger
        val delta = checkpoint.committedEffectiveSeconds - previous
        return ledger.copy(totalCreditedSeconds = Math.addExact(ledger.totalCreditedSeconds, delta),
            reserve = ledger.reserve + FocusLot("${checkpoint.sessionId}:${checkpoint.committedEffectiveSeconds}", source, delta, ledger.nextLotOrder),
            watermarks = ledger.watermarks + (checkpoint.sessionId to checkpoint.committedEffectiveSeconds),
            sources = ledger.sources + (checkpoint.sessionId to source), nextLotOrder = ledger.nextLotOrder + 1).also(::validate)
    }

    fun allocate(ledger: FocusLedger, runId: String, requested: Long): FocusLedger {
        require(requested >= 0)
        var remaining = minOf(requested, ledger.reserveSeconds)
        val additions = mutableListOf<FocusAllocation>()
        val reserve = ledger.reserve.sortedBy { it.order }.mapNotNull { lot ->
            val used = minOf(remaining, lot.seconds)
            if (used > 0) additions += FocusAllocation("$runId:${lot.id}:${ledger.allocations.size + additions.size}", runId, lot.source, used, lot.id, lot.order)
            remaining -= used
            lot.copy(seconds = lot.seconds - used).takeIf { it.seconds > 0 }
        }
        return ledger.copy(reserve = reserve, allocations = ledger.allocations + additions).also(::validate)
    }

    fun refund(ledger: FocusLedger, runId: String): FocusLedger {
        val refunded = ledger.allocations.mapNotNull { it.refundOf }.toSet()
        val eligible = ledger.allocations.filter { it.runId == runId && it.seconds > 0 && it.id !in refunded }
        val reserve = ledger.reserve.toMutableList()
        eligible.forEach { allocation ->
            val index = reserve.indexOfFirst { it.id == allocation.lotId }
            if (index < 0) reserve += FocusLot(allocation.lotId, allocation.source, allocation.seconds, allocation.lotOrder)
            else reserve[index] = reserve[index].copy(seconds = reserve[index].seconds + allocation.seconds)
        }
        return ledger.copy(reserve = reserve.sortedBy { it.order }, allocations = ledger.allocations + eligible.map {
            it.copy(id = "refund:${it.id}", seconds = -it.seconds, refundOf = it.id)
        }).also(::validate)
    }

    fun allocated(ledger: FocusLedger, runId: String) = ledger.allocations.filter { it.runId == runId }.sumOf { it.seconds }
    fun validate(ledger: FocusLedger) {
        require(ledger.reserve.all { it.seconds > 0 } && ledger.netAllocatedSeconds >= 0) { "INVALID_FOCUS_LEDGER" }
        require(ledger.totalCreditedSeconds == Math.addExact(ledger.reserveSeconds, ledger.netAllocatedSeconds)) { "FOCUS_LEDGER_IMBALANCE" }
        require(ledger.totalCreditedSeconds == ledger.watermarks.values.sum()) { "FOCUS_WATERMARK_IMBALANCE" }
    }
}
