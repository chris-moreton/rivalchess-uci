package com.netsensia.rivalchess.engine.board

import com.netsensia.rivalchess.consts.FEN_START_POS
import com.netsensia.rivalchess.engine.eval.NnueNetwork
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class Chess960Test {
    private fun board() = EngineBoard(Board.fromFen(FEN_START_POS), 1, NnueNetwork.bundled)
    private fun key(b: EngineBoard) = b.boardHashObject.key(b)
    private fun move(s: String) = getEngineMoveFromSimpleAlgebraic(s).compact

    private fun row(pieces: Map<Int, Char>): String =
        (0..7).map { pieces[it] ?: '.' }.joinToString("").replace(Regex("\\.+")) { it.value.length.toString() }

    @Test fun all112KingRookPairsRoundTripIncludingStationaryAndSwap() {
        val board = board()
        val refresh = board()
        for (white in listOf(true, false)) for (k in 0..7) for (r in 0..7) {
            if (r == k) continue
            val rank = if (white) 1 else 8
            val king = if (white) 'K' else 'k'
            val rook = if (white) 'R' else 'r'
            val side = if (white) "w" else "b"
            fun placement(home: String): String {
                val enemy = row(mapOf(((r + 1) % 8) to if (white) 'k' else 'K'))
                return if (white) "$enemy/8/8/8/8/8/8/$home" else "$home/8/8/8/8/8/8/$enemy"
            }
            val right = (if (white) 'A' else 'a') + r
            val fen = placement(row(mapOf(k to king, r to rook))) + " $side $right - 7 12"
            board.setFen(fen, true)
            val hash = key(board)
            val wire = "${'a' + k}$rank${'a' + r}$rank"
            val castle = move(wire)
            assertTrue(fen, castle in board.legalRootMoves())
            assertFalse(fen, board.isCapture(castle))
            assertTrue(fen, board.makeMove(castle))
            val finalRank = if (k < r) mapOf(6 to king, 5 to rook) else mapOf(2 to king, 3 to rook)
            val expected = placement(row(finalRank)) + if (white) " b - - 8 12" else " w - - 8 13"
            assertEquals(wire, expected, board.getFen())
            refresh.setFen(expected, true)
            assertEquals(wire, key(refresh), key(board))
            assertArrayEquals(refresh.accumulator!!.white, board.accumulator!!.white)
            assertArrayEquals(refresh.accumulator.black, board.accumulator.black)
            board.unMakeMove()
            assertEquals(fen, board.getFen())
            assertEquals(hash, key(board))
            refresh.setFen(fen, true)
            assertArrayEquals(refresh.accumulator.white, board.accumulator.white)
            assertArrayEquals(refresh.accumulator.black, board.accumulator.black)
        }
    }

    @Test fun disallowCheckTransitOccupiedPathsAndRookUncover() {
        val b = board()
        val cases = listOf(
            "k3r3/8/8/8/8/8/8/4K2R w H - 0 1" to "e1h1",
            "k4r2/8/8/8/8/8/8/4K2R w H - 0 1" to "e1h1",
            "k5r1/8/8/8/8/8/8/4K2R w H - 0 1" to "e1h1",
            "7k/8/8/8/8/8/8/rRK5 w B - 0 1" to "c1b1",
            "7k/8/8/8/8/8/8/RB2K3 w A - 0 1" to "e1a1",
            "7k/8/8/8/8/8/8/R2NK3 w A - 0 1" to "e1a1")
        for ((fen, wire) in cases) {
            b.setFen(fen, true)
            assertFalse(fen, move(wire) in b.legalRootMoves())
            assertFalse(fen, b.makeMove(move(wire)))
            assertEquals(fen, b.getFen())
        }
        b.setFen("1r5k/8/8/8/8/8/8/R3K3 w A - 0 1", true) // Only the rook crosses b1 under attack.
        assertTrue(move("e1a1") in b.legalRootMoves())
    }

    @Test fun explicitInnerRookAndXfenOutermostHaveDistinctKeysAndMoves() {
        val b = board()
        fun install(right: String): Long {
            b.setFen("7k/8/8/8/8/8/8/2K1R2R w $right - 0 1", true)
            return key(b)
        }
        val outer = install("K")
        assertEquals('H', b.getFen().split(' ')[2].single())
        assertEquals(outer, install("H"))
        assertFalse(move("c1h1") in b.legalRootMoves())
        assertNotEquals(outer, install("E"))
        assertTrue(move("c1e1") in b.legalRootMoves())
        for (bad in listOf("HE", "Q", "D", "k", "H-", "KK")) {
            assertThrows(IllegalArgumentException::class.java) { install(bad) }
        }
        val fen = "6k1/8/8/8/8/8/8/4K3 w - - 0 1"
        b.setFen(fen, true)
        val variant = key(b)
        b.setFen(fen, false)
        assertNotEquals(variant, key(b))
    }

    @Test fun designatedRookMoveCaptureAndUnmake() {
        val b = board()
        b.setFen("2r1k2r/8/8/8/8/8/8/2R1K2R w HChc - 0 1", true)
        val before = key(b)
        assertTrue(b.makeMove(move("c1c8")))
        assertEquals("Hh", b.getFen().split(' ')[2])
        val refresh = board()
        refresh.setFen(b.getFen(), true)
        assertEquals(key(refresh), key(b))
        b.unMakeMove()
        assertEquals(before, key(b))
        assertTrue(b.makeMove(move("e1d2")))
        assertEquals("hc", b.getFen().split(' ')[2])
    }
}
