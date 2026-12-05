package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.MAX_LEGAL_MOVES
import com.netsensia.rivalchess.engine.board.MoveGroup

/** A ply owns its two lists until its last move is returned. Generated-list
 * membership validates hash and killer hints before search tries makeMove. */
@OptIn(ExperimentalUnsignedTypes::class)
internal class FullMovePicker {
    private enum class Stage { HASH, MATE_HINT, SCORE_CAPTURES, GOOD, FIRST_KILLER, SECOND_KILLER, COUNTER, SCORE_QUIETS, QUIETS, BAD }
    private var stage = Stage.HASH
    val pickingBadTacticals: Boolean get() = stage == Stage.BAD
    val lastCaptureSee: Int get() = captures.see[captures.lastIndex]
    private var hash = 0
    private val captures = ListBuffer(MoveGroup.TACTICAL)
    private val quiets = ListBuffer(MoveGroup.QUIET)

    fun reset(hashMove: Int) {
        stage = Stage.HASH
        hash = hashMove
        captures.count = -1
        quiets.count = -1
    }

    fun next(s: Search, ply: Int): Int {
        while (true) {
            when (stage) {
                Stage.HASH -> {
                    stage = Stage.MATE_HINT
                    if (hash != 0) {
                        val list = if (s.isQuiet(hash)) quiets else captures
                        if (list.generate(s).take(hash)) return hash
                    }
                }
                Stage.MATE_HINT -> {
                    stage = Stage.SCORE_CAPTURES
                    val move = s.mateKiller[ply]
                    if (move > 0) {
                        val list = if (s.isQuiet(move)) quiets else captures
                        if (list.generate(s).take(move)) return move
                    }
                }
                Stage.SCORE_CAPTURES -> {
                    captures.generate(s).score(s, ply)
                    stage = Stage.GOOD
                }
                Stage.GOOD -> {
                    val move = captures.best(0)
                    if (move != 0) return move
                    stage = Stage.FIRST_KILLER
                }
                Stage.FIRST_KILLER, Stage.SECOND_KILLER -> {
                    val first = stage == Stage.FIRST_KILLER
                    val move = s.killerMoves[ply][if (first) 0 else 1]
                    stage = if (first) Stage.SECOND_KILLER else Stage.COUNTER
                    if (move > 0 && quiets.generate(s).take(move)) return move
                }
                Stage.COUNTER -> {
                    stage = Stage.SCORE_QUIETS
                    val move = s.counterMove(ply)
                    if (move != 0 && quiets.generate(s).take(move)) return move
                }
                Stage.SCORE_QUIETS -> {
                    quiets.generate(s).score(s, ply)
                    stage = Stage.QUIETS
                }
                Stage.QUIETS -> {
                    val move = quiets.best(Int.MIN_VALUE)
                    if (move != 0) return move
                    stage = Stage.BAD
                }
                Stage.BAD -> return captures.best(Int.MIN_VALUE)
            }
        }
    }

    private class ListBuffer(val group: MoveGroup) {
        val moves = IntArray(MAX_LEGAL_MOVES)
        val scores = IntArray(MAX_LEGAL_MOVES)
        val see = if (group == MoveGroup.TACTICAL) IntArray(MAX_LEGAL_MOVES) else IntArray(0)
        var lastIndex = -1
        var count = -1

        fun generate(s: Search): ListBuffer {
            if (count < 0) count = s.engineBoard.moveGenerator(moves).generateMoves(group).moveCount
            return this
        }

        fun score(s: Search, ply: Int) {
            for (i in 0 until count) {
                val move = moves[i]
                if (move == 0) continue
                if (group == MoveGroup.TACTICAL) {
                    see[i] = s.staticExchangeEvaluator.staticExchangeEvaluation(s.engineBoard, move)
                    scores[i] = s.tacticalScore(move, see[i])
                } else scores[i] = s.quietOrderScore(ply, move)
            }
        }

        fun take(move: Int): Boolean {
            for (i in 0 until count) if (moves[i] == move) {
                moves[i] = 0
                return true
            }
            return false
        }

        fun best(minimum: Int): Int {
            var best = -1
            for (i in 0 until count) {
                if (moves[i] == 0 || scores[i] < minimum) continue
                if (best < 0 || scores[i] > scores[best] || (scores[i] == scores[best] && moves[i] < moves[best])) best = i
            }
            if (best < 0) return 0
            lastIndex = best
            val move = moves[best]
            moves[best] = 0
            return move
        }
    }
}
