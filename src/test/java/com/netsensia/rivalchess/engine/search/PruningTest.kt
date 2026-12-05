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
