package com.netsensia.rivalchess.api

import com.netsensia.rivalchess.api.RivalEngine.Status
import com.netsensia.rivalchess.book.PolyglotBook
import com.netsensia.rivalchess.book.TestBooks.book
import com.netsensia.rivalchess.book.TestBooks.line
import org.junit.Assert.*
import org.junit.Test

class RivalEngineBookTest {
    private val start = RivalEngine.START_FEN
    private val engine = RivalEngine()
    private val openings = book(line("", "d2d4", 5), line("d2d4", "g8f6", 7), line("d2d4 g8f6", "c2c4", 1),
        line("e2e4", "e7e6", 9))

    private fun play(moves: List<String>, fen: String = start, chess960: Boolean = false) =
        engine.startSearch(fen, moves, chess960, 100).await()

    private fun assertBook(move: String, r: RivalEngine.Result) {
        assertTrue("expected a book move, got ${r.move}", r.isBookMove)
        assertEquals(move, r.move)
    }

    @Test fun noBookUntilOneIsSet() {
        assertFalse(engine.isOpeningBookActive())
        assertFalse(play(emptyList()).isBookMove)
    }

    @Test fun playsBookMovesInstantlyThenSearchesWhenOutOfBook() {
        engine.setOpeningBook(openings)
        assertTrue(engine.isOpeningBookActive())
        for ((moves, expected) in listOf(emptyList<String>() to "d2d4", listOf("d2d4") to "g8f6",
            listOf("d2d4", "g8f6") to "c2c4", listOf("e2e4") to "e7e6")) {
            val r = play(moves)
            assertEquals(Status.MOVE, r.status)
            assertTrue(r.isBookMove)
            assertEquals(expected, r.move)
            assertEquals(0L, r.nodes)
            assertNull(r.score)
        }
        val out = play(listOf("c2c4"))
        assertFalse(out.isBookMove)
        assertTrue(out.nodes > 0)
    }

    @Test fun canBeSwitchedOffAndOnAndRemoved() {
        engine.setOpeningBook(openings)
        engine.setOpeningBookEnabled(false)
        assertFalse(engine.isOpeningBookActive())
        assertFalse(play(emptyList()).isBookMove)
        engine.setOpeningBookEnabled(true)
        assertTrue(play(emptyList()).isBookMove)
        engine.setOpeningBook(null)
        assertFalse(play(emptyList()).isBookMove)
    }

    @Test fun skippedBelowTheMinimumEloUnlessTheThresholdIsLowered() {
        engine.setOpeningBook(openings)
        engine.setStrengthElo(RivalEngine.DEFAULT_OPENING_BOOK_MIN_ELO - 1)
        assertFalse(play(emptyList()).isBookMove)
        engine.setStrengthElo(RivalEngine.DEFAULT_OPENING_BOOK_MIN_ELO)
        assertBook("d2d4", play(emptyList()))
        engine.setStrengthElo(400)
        assertFalse(play(emptyList()).isBookMove)
        engine.setOpeningBookMinElo(400)
        assertBook("d2d4", play(emptyList()))
        engine.clearStrengthLimit()
        engine.setOpeningBookMinElo(2800)
        assertTrue(play(emptyList()).isBookMove)
        assertThrows(IllegalArgumentException::class.java) { engine.setOpeningBookMinElo(399) }
    }

    @Test fun ignoredInChess960AndForIllegalBookMoves() {
        engine.setOpeningBook(openings)
        assertFalse(play(emptyList(), start, chess960 = true).isBookMove)
        val bad = book(line("", "e2e5", 9))
        engine.setOpeningBook(bad)
        val r = play(emptyList())
        assertFalse(r.isBookMove)
        assertTrue(r.move in engine.inspectPosition(start, emptyList(), false).legalMoves)
    }

    @Test fun bestSelectionAlwaysPicksTheHeaviestMove() {
        engine.setOpeningBook(book(line("", "e2e4", 1), line("", "c2c4", 40), line("", "g1f3", 2)))
        engine.setOpeningBookSelection(PolyglotBook.Selection.BEST)
        repeat(20) { assertEquals("c2c4", play(emptyList()).move) }
    }

    @Test fun aStoppedBookRequestReportsStopped() {
        engine.setOpeningBook(openings)
        val request = engine.startSearch(start, emptyList(), false, 100)
        request.stop()
        val r = request.await()
        assertTrue(r.status == Status.STOPPED || r.isBookMove)
        assertEquals(Status.MOVE, play(emptyList()).status)
    }

    @Test fun settingsCannotChangeDuringASearch() {
        engine.clearStrengthLimit()
        val busy = engine.startSearch(start, listOf("c2c4"), false, 30_000)
        assertThrows(IllegalStateException::class.java) { engine.setOpeningBook(openings) }
        assertThrows(IllegalStateException::class.java) { engine.setOpeningBookEnabled(false) }
        busy.stop()
        busy.await()
    }
}
