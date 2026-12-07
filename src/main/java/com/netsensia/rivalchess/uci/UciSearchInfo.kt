package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.config.MATE_SCORE_START
import com.netsensia.rivalchess.config.VALUE_MATE
import com.netsensia.rivalchess.engine.search.Search
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.config.MAX_LEGAL_MOVES
import com.netsensia.rivalchess.engine.search.SearchPath
import com.netsensia.rivalchess.engine.type.EngineMove
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.model.util.BoardUtils.getLegalMoves
import com.netsensia.rivalchess.util.getMoveRefFromCompactMove
import com.netsensia.rivalchess.util.getSimpleAlgebraicMoveFromCompactMove
import java.io.PrintStream
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalUnsignedTypes::class)
internal object UciSearchInfo {
    private class Root(search: Search) {
        private val orthodox: Board?
        private val variant: EngineBoard?
        init {
            val fen = search.getFen()
            if (search.engineBoard.castling960 != null) {
                orthodox = null
                variant = search.chess960PvBoard.apply { setFen(fen, true) }
            } else {
                orthodox = Board.fromFen(fen)
                variant = null
            }
        }

        fun moves(): Sequence<Int> = variant?.legalRootMoves()?.asSequence()
            ?: orthodox!!.getLegalMoves().asSequence().map { EngineMove(it).compact }

        fun pv(path: SearchPath): List<String> {
            val board = variant ?: return orthodoxPv(orthodox!!, path)
            val line = mutableListOf<String>()
            val buffer = IntArray(MAX_LEGAL_MOVES)
            try {
                for (i in 0 until path.height.coerceAtLeast(1)) {
                    val move = path.move[i]
                    if (move == 0) break
                    val count = board.moveGenerator(buffer).generateLegalMoves().moveCount
                    if ((0 until count).none { buffer[it] == move } || !board.makeMove(move)) break
                    line.add(getSimpleAlgebraicMoveFromCompactMove(move))
                }
            } finally {
                while (board.numMovesMade > 0) board.unMakeMove()
            }
            return line
        }
    }

    private fun orthodoxPv(root: Board, path: SearchPath): List<String> {
        var board = root
        val line = mutableListOf<String>()
        // Several search/TT paths carry just move[0], with height zero.
        for (i in 0 until path.height.coerceAtLeast(1)) {
            val compact = path.move[i]
            if (compact == 0) break
            val move = getMoveRefFromCompactMove(compact)
            if (move !in board.getLegalMoves()) break
            line.add(getSimpleAlgebraicMoveFromCompactMove(compact))
            if (i + 1 < path.height) board = Board.fromMove(board, move)
        }
        return line
    }

    private fun score(value: Int): String {
        if (abs(value) <= MATE_SCORE_START) return "cp $value"
        val distance = (VALUE_MATE - abs(value) + 1) / 2
        return "mate ${if (value < 0) -distance else distance}"
    }

    // Symmetric presentation estimate. There is no fitted game-outcome model yet.
    private fun wdl(value: Int): String {
        if (abs(value) > MATE_SCORE_START) return if (value > 0) "1000 0 0" else "0 0 1000"
        fun wins(cp: Int) = (1000 / (1 + StrictMath.exp((100.0 - cp) / 110.0))).roundToInt()
        val w = wins(value)
        val l = wins(-value)
        return "$w ${1000 - w - l} $l"
    }

    private fun emit(search: Search, out: PrintStream, path: SearchPath, pv: List<String>,
                     depth: Int, index: Int, bound: String = "", scored: Boolean = true) {
        val job = search.uciRequest
        val full = search.engineBoard.boardHashObject.table.hashfull()
        val fields = StringBuilder("info depth $depth seldepth ${job?.selDepth ?: depth}")
        if ((job?.variations ?: 1) > 1) fields.append(" multipv $index")
        if (scored) {
            fields.append(" score ").append(score(path.score))
            if (bound.isNotEmpty()) fields.append(' ').append(bound)
            if (job?.showWdl == true) fields.append(" wdl ").append(wdl(path.score))
        }
        fields.append(" time ${search.searchDuration} nodes ${search.nodes} nps ${search.nodesPerSecond} hashfull $full")
        fields.append(" pv ").append(pv.joinToString(" "))
        out.println(fields)
    }

    fun bound(search: Search, out: PrintStream, path: SearchPath, kind: String) {
        val pv = Root(search).pv(path)
        if (pv.isNotEmpty()) emit(search, out, path, pv, search.iterativeDeepeningDepth, 1, kind)
    }

    /** Called by the worker after all root moves have been unmade. */
    fun publish(search: Search, out: PrintStream, final: Boolean) {
        val root = Root(search)
        val job = search.uciRequest
        if (job != null && job.lines.isNotEmpty()) {
            val shown = job.lines.take(job.variations)
            for ((index, path) in shown.withIndex()) {
                emit(search, out, path, root.pv(path), job.completedDepth, index + 1,
                    scored = job.mate == null || abs(path.score) > MATE_SCORE_START)
            }
            if (final) best(out, root.pv(search.currentPath), job.suggestPonder)
            return
        }
        var pv = root.pv(search.currentPath)
        var scored = pv.isNotEmpty()
        if (pv.isEmpty() || job?.moves?.contains(search.currentMove) == false) {
            if (!final) return
            val fallback = root.moves()
                .firstOrNull { job?.moves?.contains(it) != false }
            if (fallback == null) {
                out.println("bestmove (none)")
                return
            }
            scored = false
            pv = listOf(getSimpleAlgebraicMoveFromCompactMove(fallback))
        }
        var depth = search.iterativeDeepeningDepth
        var path = search.currentPath
        var bound = ""
        if (final && search.abortingSearch && job != null) {
            when {
                scored && job.completedMove == search.currentMove -> {
                    depth = job.completedDepth
                    path = SearchPath().withScore(job.completedScore)
                }
                scored && job.boundMove != 0 && job.boundMove == search.currentMove -> {
                    // This child finished; another root move might have done better.
                    depth = job.boundDepth
                    path = SearchPath().withScore(job.boundScore)
                    bound = "lowerbound"
                }
                else -> {
                    depth = job.completedDepth
                    scored = false
                }
            }
        } else if (final && job != null && depth == 0 && search.nodes == 0L) {
            scored = false // Opening book has no search score.
        }
        emit(search, out, path, pv, depth, 1, bound = bound, scored = scored)
        if (final) best(out, pv, job?.suggestPonder == true)
    }

    private fun best(out: PrintStream, pv: List<String>, ponder: Boolean) {
        val suffix = if (ponder && pv.size > 1) " ponder ${pv[1]}" else ""
        out.println("bestmove ${pv.first()}$suffix")
    }
}
