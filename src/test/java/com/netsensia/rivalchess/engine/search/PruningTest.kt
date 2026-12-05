package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.*
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.engine.eval.evaluate
import com.netsensia.rivalchess.engine.hash.TranspositionTable.Companion.NO_EVAL
import com.netsensia.rivalchess.model.Board
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class PruningTest {
    private fun fresh(fen: String? = null) = Search().apply {
        useOpeningBook = false
        setHashSizeMB(1)
        if (fen != null) setBoard(Board.fromFen(fen))
        setMillisToThink(MAX_SEARCH_MILLIS)
        initSearchVariables()
    }

    @Test fun losingCaptureUsesTheOriginalExchangeScoreAtItsOwnDepth() {
        assertFalse(losingCapture(1, -13))
        assertTrue(losingCapture(1, -14))
        assertFalse(losingCapture(5, -325))
        assertTrue(losingCapture(5, -326))
        assertFalse(losingCapture(6, -8192))
        val s = fresh("6k1/8/4p3/3p4/3Q4/8/8/6K1 w - - 0 1")
        val capture = com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic("d4d5").compact
        val expected = s.staticExchangeEvaluator.staticExchangeEvaluation(s.engineBoard, capture)
        assertTrue(expected < -13)
        val p = FullMovePicker()
        p.reset(0)
        var move = p.next(s, 1)
        while (move != 0 && move != capture) move = p.next(s, 1)
        assertEquals(capture, move)
        assertTrue(p.pickingBadTacticals)
        assertEquals(expected, p.lastCaptureSee)
    }

    @Test fun quietSeeUsesZeroInitialGainAndChecksLegalityOfTheRecapture() {
        fun after(fen: String, move: String): Int {
            val s = fresh(fen)
            val b = s.engineBoard
            val m = com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic(move).compact
            assertTrue(b.makeMove(m))
            val key = b.boardHashObject.key(b)
            val position = b.getFen()
            val score = s.staticExchangeEvaluator.quietSeeAfterMove(b, toSquare(m))
            assertEquals(key, b.boardHashObject.key(b))
            assertEquals(position, b.getFen())
            return score
        }
        assertEquals(-VALUE_KNIGHT, after("6k1/8/4p3/8/8/2N5/8/6K1 w - - 0 1", "c3d5"))
        assertEquals(0, after("4k3/8/4p3/8/8/2N5/8/4R1K1 w - - 0 1", "c3d5"))
        assertEquals(0, after("6k1/8/3p4/8/4PP2/8/8/6K1 w - - 0 1", "e4e5"))
    }

    @Test fun historyPruneNeedsNegativeEvidenceAtTheCurrentDepth() {
        assertFalse(poorQuietHistory(1, 0))
        assertFalse(poorQuietHistory(1, -384))
        assertTrue(poorQuietHistory(1, -385))
        assertFalse(poorQuietHistory(3, -1000))
        assertTrue(poorQuietHistory(3, -1153))
        assertFalse(poorQuietHistory(4, -8192))
    }

    @Test fun quietBudgetCountsPreviouslySearchedQuietsAndProtectsImprovingNodes() {
        assertFalse(tooManyQuiets(1, 0, false))
        assertFalse(tooManyQuiets(1, 3, false))
        assertTrue(tooManyQuiets(1, 4, false))
        assertFalse(tooManyQuiets(1, 8, true))
        assertTrue(tooManyQuiets(1, 9, true))
        assertTrue(tooManyQuiets(5, 14, false))
        assertFalse(tooManyQuiets(6, 99, false))
    }

    @Test fun logarithmicReductionsProtectEarlyTacticalAndPromisingMoves() {
        fun r(d: Int = 8, m: Int = 16, pv: Boolean = false, up: Boolean = false,
              refute: Boolean = false, cap: Boolean = false, hist: Int = 0) =
            lateReduction(d, m, pv, up, refute, cap, hist)
        assertEquals(0, r(m = 1))
        assertEquals(0, r(d = 2))
        assertTrue(r() > r(m = 2))
        assertEquals(r() - 1, r(pv = true))
        assertEquals(r() - 1, r(up = true))
        assertEquals(r() - 1, r(refute = true))
        assertEquals(r() - 1, r(hist = 3084))
        assertEquals(1, r(cap = true))
        assertEquals(0, r(cap = true, hist = 8192))
        assertEquals(1, r(d = 3, m = 100, hist = -24000))
    }

    @Test fun quietFutilityHasStrictDepthAndAlphaEdgesAndSearchesAFirstMove() {
        assertFalse(futileQuiet(1, 0, 54))
        assertTrue(futileQuiet(1, 0, 55))
        assertFalse(futileQuiet(5, 10, 180))
        assertTrue(futileQuiet(5, 10, 181))
        assertFalse(futileQuiet(6, 0, 500))
        val s = fresh()
        val alpha = evaluate(s.engineBoard) + 100  // above futility, below the razor trigger
        val result = s.search(1, 1, alpha, alpha + 1, 0, false)
        assertTrue(s.nodes > 1)
        assertTrue(result.height > 0)
        assertTrue(result.score < alpha)
    }

    @Test fun razorVerifiesWithCapturesBeforeReturningALowScore() {
        val s = fresh()
        val eval = evaluate(s.engineBoard)
        val alpha = eval + RAZOR_MARGIN + 1
        assertEquals(eval, s.search(1, 1, alpha, alpha + 1, 0, false).score)
        assertEquals(2L, s.nodes)
        val tactical = fresh("3q2k1/8/8/8/8/8/8/3R2K1 w - - 0 1")
        assertTrue(evaluate(tactical.engineBoard) + RAZOR_MARGIN < 0)
        assertTrue(tactical.search(1, 1, 0, 1, 0, false).score >= 1)
        assertTrue(tactical.nodes > 2)
    }

    @Test fun reverseFutilityCutsARealScoutButPreservesTerminalAndPv() {
        assertEquals(38, reverseFutilityMargin(1, true))
        assertEquals(152, reverseFutilityMargin(2, false))
        assertFalse(selectiveWindow(-200, 200, false))
        assertFalse(selectiveWindow(10, 11, true))
        assertFalse(selectiveWindow(-9000, -8999, false))
        val s = fresh()
        val value = evaluate(s.engineBoard)
        assertEquals(value - 76, s.search(1, 1, value - 77, value - 76, 0, false).score)
        assertEquals(1L, s.nodes)
        val stalemate = fresh("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1")
        assertEquals(0, stalemate.search(2, 1, -3001, -3000, 0, false).score)
    }

    @Test fun improvingNeedsStrictProgressWithTwoComparableRealPlies() {
        val s = fresh()
        assertFalse(s.isImproving(0))
        s.evalAtPly[2] = 30
        assertFalse(s.isImproving(2))
        s.evalAtPly[0] = 29
        assertTrue(s.isImproving(2))
        s.engineBoard.makeNullMove(1)
        assertFalse(s.isImproving(2))
        s.engineBoard.unMakeNullMove(1)
        s.evalAtPly[0] = 30
        assertFalse(s.isImproving(2))
        s.evalAtPly[2] = NO_EVAL
        assertFalse(s.isImproving(2))
    }

    @Test fun evalBelongsToTheCurrentLineAndSurvivesChildSearches() {
        val s = fresh()
        val eval = evaluate(s.engineBoard)
        s.search(3, 1, -1000, 1000, 0, false)
        assertEquals(eval, s.evalAtPly[1])
        s.initSearchVariables()
        assertTrue(s.evalAtPly.all { it == NO_EVAL })
        s.setBoard(Board.fromFen("4k3/8/8/8/4r3/8/8/4K3 w - - 0 1"))
        s.search(1, 1, -1000, 1000, 0, true)
        assertEquals(NO_EVAL, s.evalAtPly[1])
    }
}
