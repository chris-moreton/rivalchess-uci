package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class MoveOrderingTest {
    private fun move(s: String) = getEngineMoveFromSimpleAlgebraic(s).compact

    @Test fun validatedMateHintPrecedesOrdinaryMovesAndCannotRepeat() {
        val s = Search()
        val hint = move("a2a3")
        val hash = move("d2d4")
        s.mateKiller[1] = hint
        val picker = FullMovePicker()
        picker.reset(hash)
        assertEquals(hash, picker.next(s, 1))
        assertEquals(hint, picker.next(s, 1))
        val rest = generateSequence { picker.next(s, 1).takeIf { it != 0 } }.toList()
        assertEquals(18, rest.size)
        assertFalse(rest.contains(hint))
        picker.reset(hint)
        assertEquals(hint, picker.next(s, 1))
        assertNotEquals(hint, picker.next(s, 1))
    }

    @Test fun twoPlyContributionSeparatesHistoriesAndDoesNotCrossNull() {
        val s = Search()
        val b = s.engineBoard
        val next = move("g1f3")
        assertTrue(b.makeMove(move("e2e4")))
        assertTrue(b.makeMove(move("e7e5")))
        s.updateQuietHistory(2, next, 256)
        assertEquals(512, s.continuationScore(2, next))
        b.unMakeMove()
        b.unMakeMove()
        assertTrue(b.makeMove(move("d2d4")))
        assertTrue(b.makeMove(move("e7e5")))
        assertEquals(256, s.continuationScore(2, next))
        b.makeNullMove(3)
        assertEquals(-1, s.previousContext(3, 2))
        assertTrue(b.makeMove(move("b8c6")))
        assertTrue(s.previousContext(4, 1) >= 0)
        assertEquals(-1, s.previousContext(4, 2))
        b.unMakeMove()
        b.unMakeNullMove(3)
    }

    @Test fun onePlyContinuationRewardsOnlyTheLearnedContext() {
        val s = Search()
        val b = s.engineBoard
        val reply = move("e7e5")
        assertTrue(b.makeMove(move("e2e4")))
        s.updateQuietHistory(1, reply, 512)
        assertEquals(512, s.continuationScore(1, reply))
        assertEquals(0, s.continuationScore(1, move("e7e6")))
        s.updateQuietHistory(1, reply, -512)
        assertTrue(s.continuationScore(1, reply) < 0)
        b.unMakeMove()
        assertTrue(b.makeMove(move("d2d4")))
        assertEquals(0, s.continuationScore(1, reply))
        b.unMakeMove()
        assertTrue(b.makeMove(move("e2e4")))
        s.newGame()
        assertEquals(0, s.continuationScore(1, reply))
    }

    @Test fun counterMoveIsContextualDeduplicatedAndClearedForNewGame() {
        val s = Search()
        val board = s.engineBoard
        val response = move("e7e5")
        assertTrue(board.makeMove(move("e2e4")))
        s.recordCounter(1, response)
        val picker = FullMovePicker()
        picker.reset(0)
        assertEquals(response, picker.next(s, 1))
        picker.reset(response)
        val sequence = generateSequence { picker.next(s, 1).takeIf { it != 0 } }.toList()
        assertEquals(1, sequence.count { it == response })
        board.makeNullMove(2)
        assertEquals(0, s.counterMove(2))
        board.unMakeNullMove(2)
        board.unMakeMove()
        assertTrue(board.makeMove(move("d2d4")))
        assertEquals(0, s.counterMove(1))
        board.unMakeMove()
        assertTrue(board.makeMove(move("e2e4")))
        assertEquals(response, s.counterMove(1))
        s.newGame()
        assertEquals(0, s.counterMove(1))
    }

    @Test fun splitGenerationAndPickerPreserveAllMovesExactlyOnce() {
        val s = Search()
        val fens = javaClass.getResourceAsStream("/bench.fen")!!.bufferedReader().use { it.readLines() } +
                "r3k2r/1P4P1/8/3pP3/8/8/p5p1/R3K2R w KQkq d6 0 1"
        for (fen in fens) {
            s.setBoard(Board.fromFen(fen))
            fun moves(group: MoveGroup) = s.engineBoard.moveGenerator().generateMoves(group).moves.takeWhile { it != 0 }
            val all = moves(MoveGroup.ALL)
            val quiets = moves(MoveGroup.QUIET)
            val tacticals = moves(MoveGroup.TACTICAL)
            assertTrue(quiets.all { s.isQuiet(it) })
            assertTrue(tacticals.none { s.isQuiet(it) })
            assertEquals(all.sorted(), (quiets + tacticals).sorted())
            val hint = tacticals.firstOrNull() ?: quiets.firstOrNull() ?: 0
            val picker = FullMovePicker()
            picker.reset(hint)
            s.killerMoves[1][0] = quiets.firstOrNull() ?: 0
            s.killerMoves[1][1] = s.killerMoves[1][0]
            val picked = generateSequence { picker.next(s, 1).takeIf { it != 0 } }.take(all.size + 1).toList()
            assertEquals(all.sorted(), picked.sorted())
            if (hint != 0) assertEquals(hint, picked.first())
        }
    }

    @Test fun victimAndAttackerRankInsideSeeBand() {
        val s = Search()
        s.setBoard(Board.fromFen("6k1/8/2q1r3/3P4/8/8/8/6K1 w - - 0 1"))
        val queen = move("d5c6")
        val rook = move("d5e6")
        assertTrue(s.tacticalScore(queen) > s.tacticalScore(rook))
        assertTrue(s.tacticalScore(rook) > 100000)
        val original = s.tacticalScore(rook)
        s.captureHistory[s.captureIndex(rook)] = 300
        assertEquals(original + 300, s.tacticalScore(rook))
    }

    @Test fun enPassantIsACaptureAndQuietPromotionIsTactical() {
        val s = Search()
        s.setBoard(Board.fromFen("6k1/P7/8/3pP3/8/8/8/6K1 w - d6 0 1"))
        assertTrue(s.captureIndex(move("e5d6")) >= 0)
        assertEquals(-1, s.captureIndex(move("a7a8q")))
        assertFalse(s.isQuiet(move("a7a8n")))
        assertTrue(s.isQuiet(move("g1h1")))
    }
}
