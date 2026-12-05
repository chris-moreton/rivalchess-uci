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
