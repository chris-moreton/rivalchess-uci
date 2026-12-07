package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.engine.search.Search
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class UciPresentationTest {
    @Test fun advertisesAndSetsTheBook() {
        val s = Search()
        val bytes = ByteArrayOutputStream()
        val uci = UCIController(s, 1, PrintStream(bytes))
        uci.processUCICommand("uci")
        assertTrue(bytes.toString().lines().contains("option name OwnBook type check default true"))
        assertTrue(bytes.toString().lines().contains("option name Hash type spin default 32 min 1 max 256"))
        assertTrue(s.useOpeningBook)
        uci.processUCICommand("setoption name OwnBook value false")
        assertFalse(s.useOpeningBook)
    }

    @Test fun truncatesBrokenContinuationAndPublishesChosenFirstMove() {
        val s = Search()
        val root = s.getFen()
        val moves = listOf("e2e4", "e7e5", "a7a6")
        for ((i, token) in moves.withIndex()) s.currentPath.move[i] = getEngineMoveFromSimpleAlgebraic(token).compact
        s.currentPath.height = moves.size
        val bytes = ByteArrayOutputStream()
        UciSearchInfo.publish(s, PrintStream(bytes), true)
        val lines = bytes.toString().trim().lines()
        assertEquals("e2e4 e7e5", lines.first().substringAfter(" pv "))
        assertEquals("bestmove e2e4", lines.last())
        assertEquals(root, s.getFen())
    }
}
