package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.engine.search.SearchPath

/** One go command. Only the deadline and the ponder flag are updated by the command thread. */
internal class UciSearchRequest(
    val moves: Set<Int>?, val mate: Int?, val variations: Int, val showWdl: Boolean,
    val suggestPonder: Boolean, val analysis: Boolean, val infinite: Boolean,
    ponder: Boolean, private val budgetMs: Long?, now: Long
) {
    @Volatile var pondering = ponder
        private set
    @Volatile private var deadline = deadlineFrom(now)
    private fun deadlineFrom(now: Long) = budgetMs?.let { now + it * 1_000_000L }
    fun hit(now: Long) {
        if (pondering) {
            deadline = deadlineFrom(now)
            pondering = false
        }
    }

    fun expired(now: Long): Boolean {
        if (pondering || infinite) return false
        return deadline?.let { now - it >= 0 } ?: false
    }

    // Worker-owned, with no state carried from a preceding position.
    var selDepth = 0
    var nextProgress = now + 1_000_000_000L
    var completedMove = 0
    var completedScore = 0
    var completedDepth = 0
    var lines: List<SearchPath> = emptyList()
    val skipBook = analysis || ponder || infinite || moves != null || mate != null || variations > 1
}
