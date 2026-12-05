package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.eval.pieceValue
import com.netsensia.rivalchess.engine.board.getScore
import com.netsensia.rivalchess.engine.board.isCapture
import com.netsensia.rivalchess.enums.MoveOrder
import com.netsensia.rivalchess.model.Colour

@kotlin.ExperimentalUnsignedTypes
fun Search.getHighScoreMove(ply: Int, hashMove: Int): Int {
    if (moveOrderStatus[ply] === MoveOrder.NONE) {
        if (hashMove != 0) {
            var c = 0
            while (orderedMoves[ply][c] != 0) {
                if (orderedMoves[ply][c] == hashMove) {
                    orderedMoves[ply][c] = -1
                    return hashMove
                }
                c++
            }
        }
        var i = 0
        while (orderedMoves[ply][i] != 0) {
            val move = orderedMoves[ply][i]
            if (move != -1) orderingScores[ply][i] =
                if (isQuiet(move)) quietOrderScore(ply, move) else tacticalScore(move)
            ++i
        }
        moveOrderStatus[ply] = MoveOrder.ALL
    }
    return pickRemaining(ply)
}

@kotlin.ExperimentalUnsignedTypes
internal fun Search.captureIndex(move: Int): Int {
    val to = toSquare(move)
    var victim = engineBoard.getBitboardTypeOfPieceOnSquare(to, engineBoard.mover.opponent())
    if (victim == BITBOARD_NONE && (1L shl to) and engineBoard.getBitboard(BITBOARD_ENPASSANTSQUARE) == 0L) return -1
    val attacker = engineBoard.getBitboardTypeOfPieceOnSquare(fromSquare(move), engineBoard.mover)
    if (attacker == BITBOARD_NONE) return -1
    if (victim == BITBOARD_NONE) {
        if (attacker % 6 != BITBOARD_WP) return -1
        victim = BITBOARD_WP
    }
    return (attacker * 64 + to) * 6 + victim % 6
}

@kotlin.ExperimentalUnsignedTypes
internal fun Search.tacticalScore(move: Int): Int {
    val index = captureIndex(move)
    val victim = if (index >= 0) pieceValue(index % 6) else 0
    val attacker = engineBoard.getBitboardTypeOfPieceOnSquare(fromSquare(move), engineBoard.mover)
    val promotion = promotionPiece(move)
    val gain = if (promotion == BITBOARD_NONE) 0 else pieceValue(promotion) - pieceValue(BITBOARD_WP)
    val history = if (index >= 0) captureHistory[index] else 0
    val band = if (staticExchangeEvaluator.staticExchangeEvaluation(engineBoard, move) >= 0) 1000000 else -1000000
    return band + 16 * (victim + gain) - pieceValue(attacker) + history
}

@kotlin.ExperimentalUnsignedTypes
internal fun Search.quietOrderScore(ply: Int, move: Int): Int {
    val killer = scoreKillerMoves(ply, move)
    return if (killer > 0) 100000 + killer else historyScore(engineBoard.mover, fromSquare(move), toSquare(move)) +
            scorePieceSquareValues(fromSquare(move), toSquare(move))
}

@kotlin.ExperimentalUnsignedTypes
fun Search.scoreFullWidthMoves(ply: Int) {
    var i = 0
    while (orderedMoves[ply][i] != 0) {
        if (orderedMoves[ply][i] != -1) {
            val move = moveNoScore(orderedMoves[ply][i])

            val fromSquare = fromSquare(move)
            val toSquare = toSquare(move)

            val killerScore = scoreKillerMoves(ply, move)
            val quietScore = historyScore(engineBoard.mover, fromSquare, toSquare) + scorePieceSquareValues(fromSquare, toSquare)
            orderingScores[ply][i] = if (killerScore > 0) 100000 + killerScore else quietScore
            // Root ordering and check evasions still use the packed score path.
            val packed = if (killerScore > 0) killerScore else (50 + quietScore / 2).coerceIn(1, 104)
            orderedMoves[ply][i] = move or ((127 - packed) shl 24)
        }
        i++
    }
}

@kotlin.ExperimentalUnsignedTypes
internal fun Search.pickRemaining(ply: Int): Int {
    val moves = orderedMoves[ply]
    var best = -1
    var i = 0
    while (moves[i] != 0) {
        if (moves[i] != -1 && (best < 0 || orderingScores[ply][i] > orderingScores[ply][best] ||
                    (orderingScores[ply][i] == orderingScores[ply][best] && moveNoScore(moves[i]) < moveNoScore(moves[best])))) best = i
        ++i
    }
    if (best < 0) return 0
    val move = moveNoScore(moves[best])
    moves[best] = -1
    return move
}

@kotlin.ExperimentalUnsignedTypes
fun Search.scoreKillerMoves(ply: Int, move: Int): Int {
    if (move == killerMoves[ply][0]) return 106
    if (move == killerMoves[ply][1]) return 105
    return 0
}

@kotlin.ExperimentalUnsignedTypes
fun Search.historyScore(mover: Colour, from: Int, to: Int) =
    butterfly[if (mover == Colour.WHITE) 0 else 1][from * 64 + to]

internal fun historyBonus(depth: Int) = (32 * depth * depth).coerceAtMost(2048)
internal fun gravity(old: Int, bonus: Int) = old + bonus - old * kotlin.math.abs(bonus) / 8192

@kotlin.ExperimentalUnsignedTypes
fun Search.scoreQuiesceMoves(ply: Int) {
    var moveCount = 0
    var i = 0
    while (orderedMoves[ply][i] != 0) {
        var move = orderedMoves[ply][i]
        val isCapture = engineBoard.isCapture(move)
        move = moveNoScore(move)
        val score = engineBoard.getScore(move, isCapture, staticExchangeEvaluator)
        if (score > 0) orderedMoves[ply][moveCount++] = move or (127 - score shl 24)
        i++
    }
    orderedMoves[ply][moveCount] = 0
}