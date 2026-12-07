package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.MAX_SEARCH_MILLIS
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class SearchBudgetTest {
    @Test fun elapsedDeadlineIsPolledAtBoundedIntervals() {
        val s = Search()
        var reads = 0
        var now = 0L
        s.nanoTime = { reads++; now }
        s.setMillisToThink(100)
        s.initSearchVariables()
        repeat(63) { assertFalse(s.enterNode()) }
        assertEquals(2, reads)
        now = 100_000_000
        assertTrue(s.enterNode())
        assertEquals(3, reads)
        assertEquals(64L, s.nodes)
        assertTrue(s.enterNode())
        assertEquals(64L, s.nodes)
    }

    @Test fun nodeLimitIncludesQuiescenceAndRootWithoutOvershoot() {
        val s = Search()
        s.useOpeningBook = false
        s.setMillisToThink(MAX_SEARCH_MILLIS)
        s.setSearchDepth(8)
        for (limit in listOf(1, 3, 6, 17, 200, 1024)) {
            s.newGame()
            s.setNodesToSearch(limit)
            s.go()
            assertEquals(limit.toLong(), s.nodes)
        }
    }
}
