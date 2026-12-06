package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.engine.search.SearchPath
import com.netsensia.rivalchess.config.MATE_SCORE_START

/** One go command. Only the deadline and the ponder flag are updated by the command thread. */
internal class UciSearchRequest(
    val moves: Set<Int>?, val mate: Int?, val variations: Int, val showWdl: Boolean,
    val suggestPonder: Boolean, val analysis: Boolean, val infinite: Boolean,
    ponder: Boolean, private val budgetMs: Long?, now: Long, private val clock: ClockBudget? = null
) {
    @Volatile var pondering = ponder
        private set
    @Volatile private var start = now
    fun hit(now: Long) {
        if (pondering) {
            start = now
            pondering = false
        }
    }

    fun expired(now: Long): Boolean {
        if (pondering || infinite) return false
        return budgetMs?.let { now - start >= it * 1_000_000L } ?: false
    }

    private var stableDepths = 0

    // Called once per complete iteration by the worker, including full-window MultiPV.
    fun finishIteration(depth: Int, move: Int, score: Int, useClock: Boolean, nanoTime: () -> Long): Boolean {
        val changed = completedMove != 0 && completedMove != move
        val drop = if (completedMove == 0) 0 else completedScore - score
        stableDepths = if (move != 0 && move == completedMove) stableDepths + 1 else 0
        completedDepth = depth
        completedMove = move
        completedScore = score
        if (clock == null || !useClock || pondering || infinite) return false
        return nanoTime() - start >= clock.iterationBudget(stableDepths, changed, drop) * 1_000_000L ||
            score >= MATE_SCORE_START
    }

    // Worker-owned, with no state carried from a preceding position.
    var selDepth = 0
    var nextProgress = now + 1_000_000_000L
    // A finished root child that raised alpha inside the window. Remaining siblings
    // can improve on its score even if a stop prevents a full iteration.
    var boundMove = 0
    var boundDepth = 0
    var boundScore = 0
    var completedMove = 0
    var completedScore = 0
    var completedDepth = 0
    var lines: List<SearchPath> = emptyList()
    val skipBook = analysis || ponder || infinite || moves != null || mate != null || variations > 1
}
