package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.MATE_SCORE_START

internal const val RAZOR_MARGIN = 154

internal fun selectiveWindow(alpha: Int, beta: Int, inCheck: Boolean) =
    !inCheck && alpha > -MATE_SCORE_START && beta < MATE_SCORE_START && beta.toLong() - alpha == 1L

// Rust v1.0.82 uses 113 per ply. Require at least half a ply of margin
// on this classical evaluator, even on an improving depth-one node.
internal fun reverseFutilityMargin(depth: Int, improving: Boolean) =
    (76 * (depth - if (improving) 1 else 0)).coerceAtLeast(38)

// Approximately two thirds of Rust v1.0.82's 81 + 44*(depth-1).
internal fun futileQuiet(depth: Int, eval: Int, alpha: Int) =
    depth in 1..5 && eval + 54 + 29 * (depth - 1) < alpha

// Match Rust's 0.75 + log(d)*log(m)/2.5 table, computed once at startup.
private val logReductions = Array(64) { d -> IntArray(64) { m ->
    if (d < 2 || m < 2) 0 else (0.75 + kotlin.math.ln(d.toDouble()) * kotlin.math.ln(m.toDouble()) / 2.5).toInt()
} }

internal fun lateReduction(depth: Int, moveNumber: Int, pv: Boolean, improving: Boolean,
                           refutation: Boolean, capture: Boolean, history: Int): Int {
    if (depth < 3 || moveNumber < 2) return 0
    val base = logReductions[depth.coerceAtMost(63)][moveNumber.coerceAtMost(63)]
    val divisor = if (capture) 2476 else 3084  // Java's gravity cap is half Rust's
    val reduction = base - (if (pv) 1 else 0) + (if (improving) 0 else 1) -
            (if (refutation) 1 else 0) - (if (capture) 1 else 0) - history / divisor
    return reduction.coerceIn(0, if (capture) 1 else depth - 2)
}

private val quietBudgets = intArrayOf(0, 9, 6, 9, 19, 28)

internal fun tooManyQuiets(depth: Int, searchedQuiets: Int, improving: Boolean): Boolean {
    if (depth !in 1 until quietBudgets.size) return false
    val budget = quietBudgets[depth]
    return searchedQuiets >= if (improving) budget else budget / 2
}

// No accepted Rust history-prune threshold. Start at three or more quiets
// searched and require a combined butterfly/continuation malus.
internal fun poorQuietHistory(depth: Int, history: Int) =
    depth in 1..3 && history < -384 * depth

// Rust SEE uses a 175-unit material pawn; Java uses 100. 23 * 100 / 175 ~ 13.
internal fun losingCapture(depth: Int, see: Int) =
    depth in 1..5 && see < -13 * depth * depth
