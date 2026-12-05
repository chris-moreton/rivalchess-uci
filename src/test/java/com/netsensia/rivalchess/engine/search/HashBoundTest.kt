package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.*
import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.engine.eval.evaluate
import com.netsensia.rivalchess.model.Board
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class HashBoundTest {
    private fun newSearch(): Search = Search().apply {
        setMillisToThink(MAX_SEARCH_MILLIS)
        setHashSizeMB(1)
        initSearchVariables()
    }

    @Test fun quiescenceWindowEdgesAreBounds() {
        for (flag in listOf(LOWER, UPPER, EXACT)) {
            val s = newSearch()
            val standPat = evaluate(s.engineBoard)
            val low = if (flag == UPPER) standPat else standPat - 1
            val high = if (flag == LOWER) standPat else standPat + 1
            val result = s.search(0, 1, low, high, 0, false)
            assertEquals(standPat, result.score)
            val hash = s.engineBoard.boardHashObject
            assertEquals(flag, com.netsensia.rivalchess.engine.hash.TranspositionTable.bound(hash.probe(s.engineBoard)))
        }
    }

    @Test fun recursiveQuiescenceRequiresItsOwnHorizonAndUsableBound() {
        val s = newSearch()
        val table = s.engineBoard.boardHashObject
        val eval = evaluate(s.engineBoard)
        fun q(depth: Int) = s.quiesce(depth, 2, 1, -10000, 10000, false).score
        table.storeHashMove(0, s.engineBoard, 777, EXACT, -2)
        assertEquals(777, q(MAX_QUIESCE_DEPTH - 2))
        assertEquals(eval, q(MAX_QUIESCE_DEPTH - 3))
        s.clearHash()
        table.storeHashMove(0, s.engineBoard, 777, LOWER, -2)
        assertEquals(eval, q(MAX_QUIESCE_DEPTH - 2))
        s.clearHash()
        q(MAX_QUIESCE_DEPTH - 2)
        assertEquals(-2, com.netsensia.rivalchess.engine.hash.TranspositionTable.depth(table.probe(s.engineBoard)))
        assertEquals(eval, s.search(0, 1, -10000, 10000, 0, false).score)
    }

    @Test fun mateInOneFromHashRetainsDistanceAtAnotherPly() {
        val s = newSearch()
        s.setBoard(Board.fromFen("8/8/8/8/1q6/3k4/8/3K4 b - - 0 1"))
        fun score(ply: Int) = s.search(2, ply, -VALUE_MATE, VALUE_MATE, 0, false).score
        assertEquals(VALUE_MATE - 1, score(1))
        val before = s.nodes
        assertEquals(VALUE_MATE - 1, score(5))
        assertEquals(1L, (s.nodes - before).toLong())
        s.clearHash()
        assertEquals(VALUE_MATE - 1, score(5))
    }

    @Test fun historyCreditBelongsToTheMovingSide() {
        for (white in listOf(true, false)) {
            val s = newSearch()
            if (!white) s.setBoard(Board.fromFen(FEN_START_POS.replace(" w ", " b ")))
            s.search(1, 1, -9000, -8999, 0, false)
            val side = if (white) 0 else 1
            assertTrue(s.butterfly[side].any { it > 0 })
            assertTrue(s.butterfly[1-side].all { it == 0 })
        }
        var value = 0
        repeat(200) { value = gravity(value, historyBonus(8)) }
        assertTrue(value in 8000..8192)
        repeat(200) { value = gravity(value, -historyBonus(8)) }
        assertTrue(value in -8192..-8000)
    }
}
