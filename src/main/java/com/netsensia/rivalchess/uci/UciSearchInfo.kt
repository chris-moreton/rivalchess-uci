package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.engine.search.Search
import com.netsensia.rivalchess.engine.type.EngineMove
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.model.util.BoardUtils.getLegalMoves
import com.netsensia.rivalchess.util.getMoveRefFromCompactMove
import com.netsensia.rivalchess.util.getSimpleAlgebraicMoveFromCompactMove
import java.io.PrintStream

@OptIn(ExperimentalUnsignedTypes::class)
internal object UciSearchInfo {
    // Called by the search owner only, with all moves unmade. Validate on a separate
    // model board and stop at the first unplayable continuation.
    fun publish(search: Search, out: PrintStream, final: Boolean) {
        var board = Board.fromFen(search.getFen())
        val rootMoves = board.getLegalMoves()
        val preferred = search.currentMove
        val pvAvailable = preferred != 0 && getMoveRefFromCompactMove(preferred) in rootMoves
        val first = when {
            pvAvailable -> preferred
            !final -> return
            rootMoves.isEmpty() -> {
                out.println("info string no legal moves")
                out.println("bestmove 0000")
                return
            }
            else -> EngineMove(rootMoves.first()).compact
        }
        val bestmove = getSimpleAlgebraicMoveFromCompactMove(first)
        val pv = StringBuilder(bestmove)
        if (pvAvailable && search.currentPath.height > 1) {
            board = Board.fromMove(board, getMoveRefFromCompactMove(first))
            for (i in 1 until search.currentPath.height) {
                val compact = search.currentPath.move[i]
                if (compact == 0) break
                val move = getMoveRefFromCompactMove(compact)
                if (move !in board.getLegalMoves()) break
                pv.append(' ').append(getSimpleAlgebraicMoveFromCompactMove(compact))
                board = Board.fromMove(board, move)
            }
        }
        val evaluation = if (pvAvailable) " score ${search.currentScoreHuman}" else ""
        out.println("info depth ${search.iterativeDeepeningDepth}$evaluation time ${search.searchDuration}" +
                " nodes ${search.nodes} nps ${search.nodesPerSecond} pv $pv")
        if (final) out.println("bestmove $bestmove")
    }
}
