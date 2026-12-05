package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class MoveOrderingTest {
    private fun move(s: String) = getEngineMoveFromSimpleAlgebraic(s).compact

    @Test fun victimAndAttackerRankInsideSeeBand() {
        val s = Search()
        s.setBoard(Board.fromFen("6k1/8/2q1r3/3P4/8/8/8/6K1 w - - 0 1"))
        val queen = move("d5c6")
        val rook = move("d5e6")
        assertTrue(s.tacticalScore(queen) > s.tacticalScore(rook))
        assertTrue(s.tacticalScore(rook) > 100000)
        val original = s.tacticalScore(rook)
        s.captureHistory[s.captureIndex(rook)] = 300
        assertEquals(original + 300, s.tacticalScore(rook))
    }

    @Test fun enPassantIsACaptureAndQuietPromotionIsTactical() {
        val s = Search()
        s.setBoard(Board.fromFen("6k1/P7/8/3pP3/8/8/8/6K1 w - d6 0 1"))
        assertTrue(s.captureIndex(move("e5d6")) >= 0)
        assertEquals(-1, s.captureIndex(move("a7a8q")))
        assertFalse(s.isQuiet(move("a7a8n")))
        assertTrue(s.isQuiet(move("g1h1")))
    }
}
