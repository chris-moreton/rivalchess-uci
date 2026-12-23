package com.netsensia.rivalchess.api

import com.netsensia.rivalchess.api.RivalEngine.State
import com.netsensia.rivalchess.api.RivalEngine.Status
import org.junit.Assert.*
import org.junit.Test

class RivalEngineTest {
    private val start = RivalEngine.START_FEN
    private val engine = RivalEngine()

    @Test fun calibratedNodeBudgetAndUnrestrictedTimedDepth() {
        engine.setStrengthElo(1200)
        val short = engine.startSearch(start, emptyList(), false, 25).await()
        val long = engine.startSearch(start, emptyList(), false, 1000).await()
        for (r in listOf(short, long)) {
            assertEquals(Status.MOVE, r.status)
            assertEquals(256L, r.nodes)
            assertTrue(r.move in engine.inspectPosition(start, emptyList(), false).legalMoves)
        }
        engine.newGame()
        assertEquals(256L, engine.startSearch(start, emptyList(), false, 1000).await().nodes)
        engine.clearStrengthLimit()
        val timed = engine.startSearch(start, emptyList(), false, 800).await()
        assertTrue("depth=${timed.depth}, nodes=${timed.nodes}", timed.depth > 1 && timed.nodes > 256)
    }

    @Test fun theShortestMoveTimesStillSearch() {
        // A fixed 50 ms reporting margin used to leave 25-50 ms requests a single node at depth 1.
        engine.clearStrengthLimit()
        // Warm the JVM first: a cold JVM on a slow runner reaches too few nodes in 13 ms to tell
        // a real search from the old one-node result.
        engine.startSearch(start, listOf("a2a3"), false, 250).await()
        for (millis in listOf(25, 50, 60)) {
            val r = engine.startSearch(start, listOf("a2a3"), false, millis).await()
            assertEquals(Status.MOVE, r.status)
            assertTrue("$millis ms: depth=${r.depth}, nodes=${r.nodes}", r.depth > 1 && r.nodes > 100)
        }
    }

    @Test fun stopIsBoundToOneRequestAndDoesNotLeakIntoTheNext() {
        repeat(8) {
            val old = engine.startSearch(start, emptyList(), false, 30_000)
            assertThrows(IllegalStateException::class.java) { engine.startSearch(start, emptyList(), false, 250) }
            assertThrows(IllegalStateException::class.java) { engine.newGame() }
            old.stop()
            assertEquals(Status.STOPPED, old.await().status)
            assertNull(old.await().move)
            assertTrue(old.isDone())
            val next = engine.startSearch(start, listOf("e2e4"), false, 60)
            old.stop()
            val result = next.await()
            assertEquals(Status.MOVE, result.status)
            assertTrue(result.move in engine.inspectPosition(start, listOf("e2e4"), false).legalMoves)
        }
    }

    @Test fun acceptsHistoryForRepetitionAndRejectsAnIllegalPly() {
        val cycle = listOf("g1f3", "g8f6", "f3g1", "f6g8")
        val state = engine.inspectPosition(start, cycle + cycle, false)
        assertEquals(State.THREEFOLD, state.state)
        assertTrue(state.fen.endsWith(" 8 5"))
        assertEquals(State.PLAYING, engine.inspectPosition(state.fen, emptyList(), false).state)
        assertThrows(IllegalArgumentException::class.java) { engine.startSearch(start, cycle + "a1a8", false, 100) }
        assertThrows(IllegalArgumentException::class.java) { engine.inspectPosition("bad fen", emptyList(), false) }
        assertThrows(IllegalArgumentException::class.java) { engine.setStrengthElo(2801) }
        assertThrows(IllegalArgumentException::class.java) { engine.setStrengthElo(399) }
        assertEquals(20, engine.inspectPosition(start, emptyList(), false).legalMoves.size)
    }

    @Test fun terminalPositionsAndClaimableDraws() {
        for ((fen, state) in listOf("7k/6Q1/5K2/8/8/8/8/8 b - - 0 1" to State.CHECKMATE,
                "7k/5Q2/6K1/8/8/8/8/8 b - - 0 1" to State.STALEMATE)) {
            assertEquals(state, engine.inspectPosition(fen, emptyList(), false).state)
            val result = engine.startSearch(fen, emptyList(), false, 100).await()
            assertEquals(Status.NO_LEGAL_MOVE, result.status)
            assertNull(result.move)
        }
        assertEquals(State.INSUFFICIENT_MATERIAL,
            engine.inspectPosition("6k1/8/8/8/8/8/8/4K3 w - - 0 9", emptyList(), false).state)
        val late = engine.inspectPosition("6k1/8/8/8/8/8/8/4K2R b - - 99 42", listOf("g8f7"), false)
        assertEquals(State.FIFTY_MOVE, late.state)
        assertTrue(late.fen.endsWith(" 100 43"))
    }

    @Test fun sameBoardSupportsBothCastlingSpellingsAndPromotionChoices() {
        val frc = "4k3/8/8/8/8/8/8/5K1R w H - 0 1"
        assertTrue(engine.inspectPosition(frc, emptyList(), true).legalMoves.containsAll(listOf("f1g1", "f1h1")))
        val after = engine.inspectPosition(frc, listOf("f1h1"), true)
        assertEquals("4k3/8/8/8/8/8/8/5RK1 b - - 1 1", after.fen)
        assertTrue(engine.startSearch(frc, listOf("f1h1"), true, 100).await().move in after.legalMoves)
        val ortho = "4k3/8/8/8/8/8/8/4K2R w K - 0 1"
        assertTrue("e1g1" in engine.inspectPosition(ortho, emptyList(), false).legalMoves)
        val promoted = engine.inspectPosition("7k/P7/8/8/8/8/8/4K3 w - - 0 1", emptyList(), false)
        assertEquals(setOf("a7a8q","a7a8n","a7a8b","a7a8r"), promoted.legalMoves.filter { it.startsWith("a7a8") }.toSet())
    }
}
