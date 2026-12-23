package com.netsensia.rivalchess.book

import com.netsensia.rivalchess.book.TestBooks.book
import com.netsensia.rivalchess.book.TestBooks.fenAfter
import com.netsensia.rivalchess.book.TestBooks.keyAfter
import com.netsensia.rivalchess.book.TestBooks.line
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.Random

class PolyglotBookTest {
    // The test positions published with the Polyglot book format.
    @Test fun keysMatchThePublishedPolyglotTestPositions() {
        val cases = listOf(
            "" to "463b96181691fc9c",
            "e2e4" to "823c9b50fd114196",
            "e2e4 d7d5" to "0756b94461c50fb0",
            "e2e4 d7d5 e4e5" to "662fafb965db29d4",
            "e2e4 d7d5 e4e5 f7f5" to "22a48b5a8e47ff78",
            "e2e4 d7d5 e4e5 f7f5 e1e2" to "652a607ca3f242c1",
            "e2e4 d7d5 e4e5 f7f5 e1e2 e8f7" to "00fdd303c946bdd9",
            "a2a4 b7b5 h2h4 b5b4 c2c4" to "3c8123ea7b067637",
            "a2a4 b7b5 h2h4 b5b4 c2c4 b4c3 a1a3" to "5c3f9b829b279560",
        )
        for ((moves, key) in cases) {
            val played = if (moves.isEmpty()) emptyList() else moves.split(" ")
            assertEquals(moves, key, String.format("%016x", keyAfter(played)))
        }
    }

    @Test fun listsMovesByWeightAndLeavesOutZeroWeights() {
        val b = book(line("", "e2e4", 10), line("", "d2d4", 30), line("", "g1f3", 0), line("e2e4", "c7c5", 5))
        assertEquals(4, b.size)
        assertEquals(listOf("d2d4", "e2e4"), b.movesFor(fenAfter(emptyList())).map { it.move })
        assertEquals(listOf(30, 10), b.movesFor(fenAfter(emptyList())).map { it.weight })
        assertEquals(listOf("c7c5"), b.movesFor(fenAfter(listOf("e2e4"))).map { it.move })
        assertTrue(b.movesFor(fenAfter(listOf("d2d4"))).isEmpty())
    }

    @Test fun convertsCastlingAndPromotion() {
        val castle = "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5"
        val promo = "4k3/1P6/8/8/8/8/8/4K3 w - - 0 1"
        val castling = book(line(castle, "e1g1", 1), line(castle.replace("g1f3", "g1h3"), "e1g1", 1))
        assertEquals(listOf("e1g1"), castling.movesFor(fenAfter(castle.split(" "))).map { it.move })
        val promotion = PolyglotBook.fromBytes(promotionEntry(promo, "b7b8q"))
        assertEquals(listOf("b7b8q"), promotion.movesFor(promo).map { it.move })
    }

    @Test fun choosesOnlyLegalMovesByWeightOrBest() {
        val b = book(line("", "e2e4", 3), line("", "d2d4", 1), line("", "e2e5", 50))
        val fen = fenAfter(emptyList())
        val legal = setOf("e2e4", "d2d4")
        val random = Random(1)
        val picks = (1..400).map { b.choose(fen, PolyglotBook.Selection.WEIGHTED_RANDOM, random) { it in legal } }
        assertTrue(picks.all { it in legal })
        val e4 = picks.count { it == "e2e4" }
        assertTrue("e2e4 picked $e4 of 400", e4 in 240..360)
        assertEquals("e2e4", b.choose(fen, PolyglotBook.Selection.BEST, random) { it in legal })
        assertNull(b.choose(fen, PolyglotBook.Selection.BEST, random) { false })
    }

    @Test fun weightsBeyondIntRangeDoNotOverflow() {
        // 40,000 entries of weight 65,535 total about 2.6 billion, more than Int.MAX_VALUE.
        val fen = fenAfter(emptyList())
        val one = promotionEntry(fen, "e2e4").also { it[10] = 0xFF.toByte(); it[11] = 0xFF.toByte() }
        val data = ByteArray(one.size * 40_000)
        for (i in 0 until 40_000) System.arraycopy(one, 0, data, i * one.size, one.size)
        val b = PolyglotBook.fromBytes(data)
        val random = Random(3)
        repeat(20) { assertEquals("e2e4", b.choose(fen, PolyglotBook.Selection.WEIGHTED_RANDOM, random) { true }) }
    }

    @Test fun bundledBookCoversMainLinesAndIsShared() {
        val b = PolyglotBook.loadDefault()
        assertSame(b, PolyglotBook.loadDefault())
        assertTrue(b.size > 1000)
        assertEquals(setOf("e2e4", "d2d4"), b.movesFor(fenAfter(emptyList())).take(2).map { it.move }.toSet())
        for (line in listOf("e2e4", "d2d4", "e2e4 c7c5", "e2e4 e7e5 g1f3 b8c6", "d2d4 g8f6 c2c4")) {
            val fen = fenAfter(line.split(" "))
            val legal = com.netsensia.rivalchess.api.RivalEngine().inspectPosition(fen, emptyList(), false).legalMoves
            val moves = b.movesFor(fen)
            assertTrue(line, moves.isNotEmpty() && moves.all { it.move in legal })
        }
    }

    @Test fun everyBundledEntryIsALegalMoveReachableFromTheStart() {
        val b = PolyglotBook.loadDefault()
        val engine = com.netsensia.rivalchess.api.RivalEngine()
        val seen = HashSet<Long>()
        val queue = ArrayDeque<String>().apply { add(engine.inspectPosition(com.netsensia.rivalchess.api.RivalEngine.START_FEN, emptyList(), false).fen) }
        var reached = 0
        while (queue.isNotEmpty()) {
            val fen = queue.removeFirst()
            if (!seen.add(PolyglotPosition.parse(fen).key())) continue
            val moves = b.movesFor(fen)
            if (moves.isEmpty()) continue
            val legal = engine.inspectPosition(fen, emptyList(), false).legalMoves
            for (m in moves) {
                assertTrue("${m.move} in $fen", m.move in legal)
                queue.add(engine.inspectPosition(fen, listOf(m.move), false).fen)
            }
            reached += moves.size
        }
        assertEquals("entries reachable from the start", b.size, reached)
    }

    @Test fun rejectsDataThatIsNotAPolyglotBook() {
        assertThrows(IllegalArgumentException::class.java) { PolyglotBook.fromBytes(ByteArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { PolyglotBook.fromBytes(ByteArray(17)) }
        val sorted = TestBooks.bytes(listOf(line("", "e2e4", 1), line("e2e4", "e7e5", 1)))
        val reversed = sorted.copyOfRange(16, 32) + sorted.copyOfRange(0, 16)
        assertThrows(IllegalArgumentException::class.java) { PolyglotBook.fromBytes(reversed) }
        assertEquals(2, PolyglotBook.load(ByteArrayInputStream(sorted)).size)
    }

    private fun promotionEntry(fen: String, move: String): ByteArray {
        val key = PolyglotPosition.parse(fen).key()
        val out = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(out).use { it.writeLong(key); it.writeShort(TestBooks.raw(move)); it.writeShort(1); it.writeInt(0) }
        return out.toByteArray()
    }
}
