package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.enums.SearchState
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class WorkerWaitTest {
    private fun await(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (!predicate() && System.nanoTime() < deadline) Thread.sleep(1)
        assertTrue(predicate())
    }

    @Test fun idleWaitsWakesStopsAndQuits() {
        val s = Search().apply { useOpeningBook = false; setSearchDepth(2) }
        val worker = Thread(s).apply { isDaemon = true; start() }
        try {
            await { worker.state == Thread.State.WAITING }
            repeat(3) {
                s.startSearch()
                await { s.engineState == SearchState.COMPLETE && worker.state == Thread.State.WAITING }
            }
            s.setSearchDepth(40)
            s.startSearch()
            s.stopAndWait()
            assertEquals(SearchState.COMPLETE, s.engineState)
            await { worker.state == Thread.State.WAITING }
        } finally {
            s.quit()
            worker.join(2000)
        }
        assertFalse(worker.isAlive)
    }

    @Test fun requestBeforeWorkerStartIsRemembered() {
        val s = Search().apply { useOpeningBook = false; setSearchDepth(1); startSearch() }
        val worker = Thread(s).apply { isDaemon = true; start() }
        try {
            await { s.engineState == SearchState.COMPLETE }
        } finally {
            s.quit()
            worker.join(2000)
        }
        assertFalse(worker.isAlive)
    }
}
