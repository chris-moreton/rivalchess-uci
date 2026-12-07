package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.*
import com.netsensia.rivalchess.uci.UCIController
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class UciLimitsTest {
    @Test fun handlesLongNodeBudgetAndResetsItOnNextGo() {
        val s = Search()
        s.useOpeningBook = false
        val uci = UCIController(s, 1, System.out)
        uci.processUCICommand("go nodes 3000000000")
        s.initSearchVariables()
        val nodes = Search::class.java.getDeclaredField("nodes")
        nodes.isAccessible = true
        nodes.setLong(s, Int.MAX_VALUE.toLong())
        s.search(0, 1, -500, 500, 0, false)
        assertFalse(s.abortingSearch)
        assertTrue(s.nodes.toLong() > Int.MAX_VALUE.toLong())
        s.setSearchComplete() // Finish the manually driven search before submitting its successor.
        uci.processUCICommand("go nodes 2")
        s.go()
        uci.processUCICommand("go depth 2")
        s.go()
        assertFalse(s.abortingSearch)
        assertEquals(2, s.iterativeDeepeningDepth)
    }
}
