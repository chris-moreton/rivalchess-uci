package com.netsensia.rivalchess.engine.board

import com.netsensia.rivalchess.config.MAX_TREE_DEPTH
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic

private val coordinateMove = Regex("[a-h][1-8][a-h][1-8][qrbn]?")

@OptIn(ExperimentalUnsignedTypes::class)
internal fun EngineBoard.reserveLineHistory(plies: Int) {
    val needed = plies + MAX_TREE_DEPTH + 2
    if (needed > moveHistory.size) moveHistory = moveHistory.copyOf(needed)
}

@OptIn(ExperimentalUnsignedTypes::class)
internal fun EngineBoard.replayChecked(line: List<String>, buffer: IntArray): List<Int> {
    require(!isCheck(mover.opponent())) { "The non-moving king is in check" }
    reserveLineHistory(line.size)
    return line.mapIndexed { index, token ->
        require(coordinateMove.matches(token)) { "Invalid move at ply ${index + 1}: $token" }
        val move = getEngineMoveFromSimpleAlgebraic(token).compact
        val count = moveGenerator(buffer).generateLegalMoves().moveCount
        require((0 until count).any { buffer[it] == move } && makeMove(move)) {
            "Illegal move at ply ${index + 1}: $token"
        }
        move
    }
}

internal fun checkedFen(f: List<String>, chess960: Boolean): String {
    require(f.size == 4 || f.size == 6)
    val ranks = f[0].split('/')
    require(ranks.size == 8 && f[0].count { it == 'K' } == 1 && f[0].count { it == 'k' } == 1)
    require(ranks.all { rank -> rank.all { it in "prnbqkPRNBQK12345678" } &&
        rank.sumOf { if (it.isDigit()) it.digitToInt() else 1 } == 8 })
    require(ranks.first().none { it == 'p' || it == 'P' } && ranks.last().none { it == 'p' || it == 'P' })
    require(f[0].count { it in "KQRBNP" } <= 16 && f[0].count { it in "kqrbnp" } <= 16)
    require(f[1] in listOf("w", "b") && (chess960 || f[2] == "-" || f[2].matches(Regex("K?Q?k?q?"))))
    val diagram = ranks.map { row -> row.map { if (it.isDigit()) ".".repeat(it.digitToInt()) else it.toString() }.joinToString("") }
    if (!chess960) for (right in f[2].filter { it != '-' }) {
        val row = diagram[if (right.isUpperCase()) 7 else 0]
        val king = if (right.isUpperCase()) 'K' else 'k'
        require(row[4] == king && row[if (right.lowercaseChar() == 'k') 7 else 0] ==
            if (right.isUpperCase()) 'R' else 'r')
    }
    require(f[3] == "-" || f[3].matches(Regex(if (f[1] == "w") "[a-h]6" else "[a-h]3")))
    if (f[3] != "-") {
        val file = f[3][0] - 'a'
        val white = f[1] == "w"
        require(diagram[if (white) 2 else 5][file] == '.' &&
            diagram[if (white) 3 else 4][file] == if (white) 'p' else 'P')
    }
    if (f.size == 6) require(f[4].toInt() in 0..10000 && f[5].toInt() in 1..1000000)
    return (if (f.size == 4) f + listOf("0", "1") else f).joinToString(" ")
}
