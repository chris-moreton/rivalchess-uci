package com.netsensia.rivalchess.engine.eval

import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.engine.search.Search
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.model.Colour
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

@OptIn(ExperimentalUnsignedTypes::class)
class NnueTest {
    private fun fixture(width: Int): ByteArray {
        val rng = Random(2089)
        val out = ByteBuffer.allocate(2 * (785 * width + 8)).order(ByteOrder.LITTLE_ENDIAN)
        while (out.hasRemaining()) out.putShort((rng.nextInt(151) - 55).toShort())
        return out.array()
    }

    // Separate oracle: enumerate every square in Bullet order, rebuild from biases,
    // and decode the exported L1 bytes independently of the engine's dot product.
    private fun verify(b: EngineBoard, net: NnueNetwork, bytes: ByteArray) {
        val h = net.width
        val a = Array(2) { IntArray(h) { net.biases[it].toInt() } }
        val order = intArrayOf(BITBOARD_WP, BITBOARD_WN, BITBOARD_WB, BITBOARD_WR, BITBOARD_WQ, BITBOARD_WK,
            BITBOARD_BP, BITBOARD_BN, BITBOARD_BB, BITBOARD_BR, BITBOARD_BQ, BITBOARD_BK)
        var pieces = 0
        for ((plane, bb) in order.withIndex()) for (sq in 0..63) {
            if (b.getBitboard(bb) and (1L shl ((sq / 8) * 8 + 7 - sq % 8)) == 0L) continue
            pieces++
            val white = plane * 64 + sq
            val black = ((plane + 6) % 12) * 64 + (7 - sq / 8) * 8 + sq % 8
            for (j in 0 until h) {
                a[0][j] += net.input[white * h + j].toInt()
                a[1][j] += net.input[black * h + j].toInt()
            }
        }
        val actual = b.accumulator!!
        assertArrayEquals(a[0], actual.white)
        assertArrayEquals(a[1], actual.black)
        val bucket = (pieces - 2) / 4
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var sum = buf[785 * h + bucket].toLong()
        val stm = if (b.mover == Colour.WHITE) 0 else 1
        for (half in 0..1) for (j in 0 until h) {
            val x = a[stm xor half][j].coerceIn(0, 255)
            sum += (x * x / 255) * buf[(769 + 2 * bucket + half) * h + j].toInt()
        }
        assertEquals((sum * 400 / 16320).toInt(), actual.score(b.mover))
    }

    @Test fun defaultSearchMatchesBundledPilotScores() {
        // Side-to-move scores recorded from the shipped sb0688 pilot jar.
        val positions = listOf(
            "2r2rk1/3q3p/p3pbp1/1p1pp3/4P3/2P5/PPN1QPPP/3R1RK1 b - - 0 1" to 25,
            "r7/4bpk1/p5p1/1p1RP2p/8/2r1B1PP/P4P2/3R2K1 w - - 0 1" to 13
        )
        val search = Search(System.out, Board.fromFen(FEN_START_POS), 1)
        for ((fen, score) in positions) {
            search.setBoard(Board.fromFen(fen))
            val board = search.engineBoard
            assertEquals(score, board.accumulator!!.score(board.mover))
        }
        assertNull(Search(System.out, Board.fromFen(FEN_START_POS), 1, null).engineBoard.accumulator)
    }

    @Test fun randomWalksAndEveryUndoMatchFullRefresh() {
        for (width in intArrayOf(64, 128)) {
            val bytes = fixture(width)
            val net = NnueNetwork.read(bytes.inputStream(), bytes.size.toLong())
            val b = EngineBoard(Board.fromFen(FEN_START_POS), 1, net)
            val rng = Random(72089)
            var total = 0
            repeat(12) {
                var n = 0
                while (n < 150) {
                    val moves = b.moveGenerator().generateLegalMoves().moves.takeWhile { it != 0 }.shuffled(rng)
                    if (moves.none {
                        val made = b.makeMove(it)
                        verify(b, net, bytes)
                        made
                    }) break
                    n++
                }
                repeat(n) {
                    b.unMakeMove()
                    verify(b, net, bytes)
                }
                total += n
            }
            assertTrue("insufficient plies: $total", total >= 1000)
            println("NNUE H=$width random legal makes=$total, undos=$total")
        }
    }

    @Test fun specialsBothColoursAndRejectedEp() {
        val bytes = fixture(64)
        val net = NnueNetwork.read(bytes.inputStream(), bytes.size.toLong())
        val b = EngineBoard(Board.fromFen(FEN_START_POS), 1, net)
        fun check(fen: String, uci: String, expected: Boolean = true) {
            b.setBoard(Board.fromFen(fen))
            verify(b, net, bytes)
            val move = getEngineMoveFromSimpleAlgebraic(uci).compact
            assertEquals(uci, expected, b.makeMove(move, updateHash = false))
            verify(b, net, bytes)
            if (expected) {
                b.unMakeMove(false)
                verify(b, net, bytes)
            }
        }
        for (side in listOf("w", "b")) {
            val rank = if (side == "w") "1" else "8"
            for (dest in listOf("g", "c")) check("r3k2r/8/8/8/8/8/8/R3K2R $side KQkq - 0 1", "e$rank$dest$rank")
        }
        for (promo in "qrbn") {
            for (dest in listOf("a8", "b8")) check("1r2k3/P7/8/8/8/8/8/4K3 w - - 0 1", "a7$dest$promo")
            for (dest in listOf("a1", "b1")) check("4k3/8/8/8/8/8/p7/1R2K3 b - - 0 1", "a2$dest$promo")
        }
        check("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1", "e5d6")
        check("4k3/8/8/8/3Pp3/8/8/4K3 b - d3 0 1", "e4d3")
        check("k3r3/8/8/3pP3/8/8/8/4K3 w - d6 0 1", "e5d6", false)
        b.makeNullMove(1)
        verify(b, net, bytes)
        b.unMakeNullMove(1)
        verify(b, net, bytes)
    }

    @Test fun oversizedDotProductRejectedAtLoad() {
        val data = ByteArray(2 * (785 * 512 + 8))
        val coeff = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 769 * 512 until 771 * 512) coeff.put(i, Short.MIN_VALUE)
        try { NnueNetwork.read(data.inputStream(), data.size.toLong()); fail("unsafe dot product accepted") }
        catch (e: IllegalArgumentException) { assertTrue(e.message!!.contains("dot-product")) }
    }

    @Test fun exactLengthAndPaddingCheckedBeforeUse() {
        val raw = fixture(64)
        val padded = raw.copyOf(((raw.size + 63) / 64) * 64)
        for (i in raw.size until padded.size) padded[i] = "bullet"[(i-raw.size)%6].code.toByte()
        assertEquals(64, NnueNetwork.read(padded.inputStream(), padded.size.toLong()).width)
        fun refuse(data: ByteArray, declared: Long) {
            try { NnueNetwork.read(data.inputStream(), declared); fail("bad format accepted") }
            catch (_: IllegalArgumentException) { }
            catch (_: java.io.EOFException) { }
        }
        padded[padded.lastIndex] = 0
        refuse(padded, padded.size.toLong())
        refuse(raw, raw.size.toLong()-2)
        refuse(raw.copyOf(raw.size-1), raw.size.toLong())
        refuse(raw.copyOf(raw.size+1), raw.size.toLong())
    }
}
