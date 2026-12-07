package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.engine.search.Search
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class ClockBudgetTest {
    @Test fun allocationsAndCaps() {
        val b = ClockBudget.allocate(10_000,100,0)
        assertEquals(518L,b.soft)
        assertEquals(1554L,b.hard)
        assertEquals(777L,b.iterationBudget(0,true,0))
        assertEquals(777L,b.iterationBudget(0,false,35))
        assertEquals(388L,b.iterationBudget(3,false,0))
        assertEquals(12L,ClockBudget.allocate(60,Int.MAX_VALUE,1).hard)
        assertEquals(0L,ClockBudget.allocate(5,5000,1).hard)
        assertEquals(975L,ClockBudget.allocate(1000,0,1).soft)
        assertTrue(ClockBudget.allocate(Int.MAX_VALUE,Int.MAX_VALUE,0).hard < Int.MAX_VALUE)
    }
    @Test fun expiredBeforeWorkerStartsAndFixedDepthResets() {
        val s = Search()
        s.useOpeningBook = false
        var n = 0L
        s.nanoTime = { n }
        val u = UCIController(s,1,System.out)
        u.processUCICommand("go wtime 1000 btime 5000 depth 8")
        n += 999_000_000L
        s.go()
        assertTrue(s.abortingSearch)
        u.processUCICommand("go depth 2")
        s.go()
        assertFalse(s.abortingSearch)
        assertEquals(2,s.iterativeDeepeningDepth)
    }

    @Test fun ponderHitRestartsSoftAndHardBudgets() {
        val b = ClockBudget.allocate(10_000, 100, 0)
        val job = UciSearchRequest(null, null, 1, false, false, false, false, true, b.hard, 0L, b)
        val hit = 2_000_000_000L
        assertFalse(job.expired(hit))
        assertFalse(job.finishIteration(1, 1, 0, true) { hit })
        job.hit(hit)
        assertFalse(job.finishIteration(2, 1, 0, true) { hit + 100_000_000L })
        assertTrue(job.finishIteration(3, 1, 0, true) { hit + 520_000_000L })
        assertFalse(job.expired(hit + 1_553_999_999L))
        assertTrue(job.expired(hit + 1_554_000_000L))
    }

    @Test fun nodeLimitedSearchIgnoresSoftBudget() {
        val b = ClockBudget(1, 3)
        val job = UciSearchRequest(null, null, 1, false, false, false, false, false, b.hard, 0L, b)
        assertFalse(job.finishIteration(1, 1, 5, false) { 50_000_000L })
    }
}
