package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.MAX_SEARCH_MILLIS
import com.netsensia.rivalchess.consts.FEN_START_POS
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class DrawSearchTest {
    private fun search(fen: String) = Search(Board.fromFen(fen)).apply {
        setMillisToThink(MAX_SEARCH_MILLIS)
        initSearchVariables()
    }

    private fun cycle(s: Search) {
        for (m in listOf("g1f3", "g8f6", "f3g1", "f6g8"))
            s.makeMove(getEngineMoveFromSimpleAlgebraic(m).compact)
    }

    // A draw returns from the full-width node before a hash probe or quiescence.
    private fun drawn(s: Search): Boolean {
        s.clearHash()
        val before = s.nodes
        val path = s.search(0, 1, -10000, 10000, 0, false)
        return (s.nodes - before).toLong() == 1L && path.score == 0
    }

    @Test fun repetitionDistinguishesGameHistoryFromSearchLine() {
        val s = search(FEN_START_POS)
        cycle(s)
        assertTrue(drawn(s))
        s.initSearchVariables() // That cycle is now part of the played game.
        assertFalse(drawn(s))
        cycle(s)
        s.initSearchVariables()
        assertTrue(drawn(s))
        cycle(s)
        s.initSearchVariables()
        assertTrue(drawn(s))
    }

    @Test fun aLostCastlingRightMakesTheRepeatedDiagramDifferent() {
        val s = search("4k1n1/7p/8/8/8/8/P7/4K2R w K - 0 1")
        for (m in listOf("h1h2", "g8f6", "h2h1", "f6g8"))
            s.makeMove(getEngineMoveFromSimpleAlgebraic(m).compact)
        assertFalse(drawn(s))
    }

    @Test fun anAvailableEnPassantCaptureDistinguishesTheEarlierPosition() {
        for ((ep, expected) in listOf("d6" to false, "-" to true)) {
            val s = search("4k1n1/8/8/3pP3/8/8/8/4K1N1 w - $ep 0 1")
            cycle(s)
            assertEquals(expected, drawn(s))
        }
    }

    @Test fun anEnPassantCaptureExposingTheKingDoesNotBreakTheCycle() {
        val s = search("k3r1n1/8/8/3pP3/8/8/8/4K1N1 w - d6 0 1")
        cycle(s)
        assertTrue(drawn(s))
    }

    @Test fun checkmateTakesPrecedenceOnTheHundredthHalfmove() {
        val s = search("7k/6Q1/6K1/8/8/8/8/8 b - - 100 60")
        assertEquals(-10000, s.search(1, 1, -10000, 10000, 0, true).score)
    }

    @Test fun deadMinorMaterialAndLiveControls() {
        for ((fen, expected) in listOf(
            "4k3/8/8/8/8/8/8/4K3" to true,
            "4k3/8/8/8/8/8/8/2B1K3" to true,
            "4k3/8/8/8/8/8/8/2N1K3" to true,
            "4kb2/8/8/8/8/8/8/2B1K3" to true,
            "2b1k3/8/8/8/8/8/8/2B1K3" to false,
            "4k3/8/8/8/8/8/8/1NN1K3" to false,
            "4k3/8/8/8/8/8/P7/2B1K3" to false)) {
            assertEquals(fen, expected, drawn(search("$fen w - - 0 1")))
        }
    }
}
