package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.board.EngineBoard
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
        moveOrderStatus[ply] = MoveOrder.CAPTURES
        if (scoreFullWidthCaptures(ply) == 0) {
            // no captures, so move to next stage
            scoreFullWidthMoves(ply)
            moveOrderStatus[ply] = MoveOrder.ALL
        }
    }
    val move = if (moveOrderStatus[ply] == MoveOrder.ALL) pickRemaining(ply) else getHighestScoringMoveFromArray(orderedMoves[ply])
    return if (move == 0 && moveOrderStatus[ply] === MoveOrder.CAPTURES) {
        // if we had some captures but they are now used up...
        scoreFullWidthMoves(ply)
        moveOrderStatus[ply] = MoveOrder.ALL
        pickRemaining(ply)
    } else move
}

@kotlin.ExperimentalUnsignedTypes
fun Search.scoreFullWidthCaptures(ply: Int): Int {
    var movesScored = 0
    var i = -1
    while (orderedMoves[ply][++i] != 0) {
        if (orderedMoves[ply][i] != -1 && scoreCaptureMove(ply, i) > 0) movesScored++
    }
    return movesScored
}

@kotlin.ExperimentalUnsignedTypes
fun Search.scoreCaptureMove(ply: Int, i: Int): Int {
    var score = 0
    val toSquare = toSquare(orderedMoves[ply][i])
    val move = moveNoScore(orderedMoves[ply][i])

    if (move == mateKiller[ply]) score = 126
    else if (isCapture(engineBoard, move)) staticExchangeEvaluator.staticExchangeEvaluation(engineBoard, move).also {
        score = if (it > 0) (110 + (it / 100)) else if (it == 0) 107 else scoreLosingCapturesWithWinningHistory(engineBoard, ply, move, toSquare)
    }
    else if (orderedMoves[ply][i] and PROMOTION_PIECE_TOSQUARE_MASK_FULL == PROMOTION_PIECE_TOSQUARE_MASK_QUEEN) score = 108

    orderedMoves[ply][i] = move or ((127 - score).coerceAtLeast(0) shl 24)
    return score
}

@kotlin.ExperimentalUnsignedTypes
private fun isCapture(board: EngineBoard, move: Int): Boolean {
    val toSquare = toSquare(move)
    return board.getBitboardTypeOfPieceOnSquare(toSquare, board.mover.opponent()) != BITBOARD_NONE ||
            (1L shl toSquare and board.getBitboard(BITBOARD_ENPASSANTSQUARE) != 0L &&
                    board.getBitboardTypeOfPieceOnSquare(fromSquare(move), board.mover) in arrayOf(BITBOARD_WP, BITBOARD_BP))
}

@kotlin.ExperimentalUnsignedTypes
fun Search.scoreLosingCapturesWithWinningHistory(board: EngineBoard, ply: Int, move: Int, toSquare: Int): Int {
    val historyScore = historyScore(board.mover, fromSquare(move), toSquare)
    return if (historyScore > 0) 1 else scoreKillerMoves(ply, move)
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