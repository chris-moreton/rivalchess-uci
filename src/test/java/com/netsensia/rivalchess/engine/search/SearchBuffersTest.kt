package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.MAX_LEGAL_MOVES
import com.netsensia.rivalchess.consts.FEN_START_POS
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.engine.eval.*
import com.netsensia.rivalchess.model.Board
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class SearchBuffersTest {
    @Test fun shorterListsAndEvaluationsIgnoreEarlierPositions() {
        val board = EngineBoard()
        val moves = IntArray(MAX_LEGAL_MOVES) { -1 }
        val attacks = Attacks()
        for (fen in listOf(FEN_START_POS, "7k/8/8/8/8/8/4P3/4K3 w - - 0 1",
                "8/7p/p5pb/4k3/P1pPn3/8/P5PP/1rB2RK1 b - d3 0 28", FEN_START_POS)) {
            board.setBoard(Board.fromFen(fen))
            assertEquals(evaluate(board), evaluate(board, attacks))
            for (quiet in listOf(false, true)) {
                fun fill(g: MoveGenerator) = if (quiet) g.generateLegalQuiesceMoves() else g.generateLegalMoves()
                val fresh = fill(board.moveGenerator())
                val reused = fill(board.moveGenerator(moves))
                assertSame(moves, reused.moves)
                assertEquals(fresh.moveCount, reused.moveCount)
                assertArrayEquals(fresh.moves.copyOf(fresh.moveCount + 1), moves.copyOf(reused.moveCount + 1))
            }
        }
    }
}
