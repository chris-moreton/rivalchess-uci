package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.MAX_SEARCH_MILLIS
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.util.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class LegalRootTest {
    @Test fun promotionsUseLowercaseForEitherSide() {
        for (squares in listOf("c7c8", "c2c1")) for (piece in "qrbn") {
            val move = squares + piece
            assertEquals(move, getSimpleAlgebraicMoveFromCompactMove(getEngineMoveFromSimpleAlgebraic(move).compact))
        }
    }

    @Test fun interruptedSearchRestoresRootForNextGo() {
        val s = Search()
        val fen = s.getFen()
        val hash = s.engineBoard.boardHashCode()
        s.useOpeningBook = false
        s.setMillisToThink(MAX_SEARCH_MILLIS)
        s.setSearchDepth(9)
        for (limit in listOf(2, 85, 750, 1)) {
            s.setNodesToSearch(limit)
            s.go()
            assertEquals(fen, s.getFen())
            assertEquals(hash, s.engineBoard.boardHashCode())
            assertEquals(0, s.engineBoard.numMovesMade)
        }
    }

    @Test fun staleMoveCannotEscapeOnImmediateStop() {
        val s = Search()
        val oldBlackMove = getEngineMoveFromSimpleAlgebraic("a7a6").compact
        s.currentPath.withPath(oldBlackMove)
        s.setNodesToSearch(1)
        s.setMillisToThink(MAX_SEARCH_MILLIS)
        s.useOpeningBook = false
        s.go()
        assertNotEquals(oldBlackMove, s.currentMove)
    }

    @Test fun interruptedMateVerificationRestoresItsBoard() {
        val s = Search()
        s.setMillisToThink(MAX_SEARCH_MILLIS)
        s.setNodesToSearch(2)
        s.initSearchVariables()
        val board = EngineBoard(Board.fromFen("8/8/8/8/1q6/4k3/8/2K5 b - - 0 1"))
        val before = board.getFen()
        s.solveForMateSearcher(board, 0, 3)
        assertEquals(before, board.getFen())
    }
}
