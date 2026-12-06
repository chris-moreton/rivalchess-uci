package com.netsensia.rivalchess.uci

/** Wall-clock budgets in milliseconds, counting from receipt of go. */
internal data class ClockBudget(val soft: Long, val hard: Long) {
    fun iterationBudget(stableDepths: Int, changed: Boolean, scoreDrop: Int): Long {
        val percent = when {
            changed || scoreDrop >= 35 -> 150
            stableDepths >= 3 -> 75
            else -> 100
        }
        return (soft * percent / 100).coerceIn(0, hard)
    }

    companion object {
        fun allocate(clock: Int, increment: Int, movesToGo: Int): ClockBudget {
            val remaining = clock.toLong().coerceAtLeast(0)
            val reserve = (remaining / 40).coerceIn(10L, 1000L)
            val spendable = (remaining - reserve).coerceAtLeast(0)
            val horizon = if (movesToGo > 0) movesToGo.coerceAtMost(50) else 22
            val base = spendable / horizon + increment.toLong().coerceAtLeast(0) * 3 / 4
            // The increment arrives after the move. Never borrow against it.
            val hardCap = if (remaining <= 250) spendable / 4 else spendable
            val hard = (base * 3).coerceIn(0, hardCap)
            return ClockBudget(base.coerceAtMost(hard), hard)
        }
    }
}
