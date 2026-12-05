package com.netsensia.rivalchess.engine.hash

import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class SearchHashTest {
    @Test fun collisionsPackAllMovesAndPreferDepthAndAge() {
        val table = TranspositionTable().apply { resize(1) }
        val stride = table.capacity.toLong()
        for (i in 0..3) table.store(i * stride, 0, -10000+i, EXACT, 3+i)
        table.store(4 * stride, 0, 7, LOWER, 7)
        assertEquals(0L, table.probe(0))
        assertEquals(-9999, TranspositionTable.score(table.probe(stride)))
        repeat(2) { table.nextGeneration() }
        table.store(stride, 0, 0, UPPER, 1)
        table.store(5 * stride, 0, 0, UPPER, 9)
        assertTrue(table.probe(stride) != 0L)
        for (promo in listOf(0, 64, 128, 192, 256)) {
            val move = (63 shl 16) or 55 or promo
            table.store(0, move, 9999, EXACT, 12)
            assertEquals(move, TranspositionTable.move(table.probe(0)))
        }
        table.clear()
        assertEquals(0L, table.probe(0))
    }

    @Test fun staticEvalIsIndependentOfScoreAndNeverLeaksAcrossKeys() {
        val t = TranspositionTable().apply { resize(1) }
        val stride = t.capacity.toLong()
        t.store(0, 0, -9999, LOWER, 1, 0)
        t.store(0, 0, 9999, UPPER, 2)
        assertEquals(0, TranspositionTable.evaluation(t.probe(0)))
        for (i in 1..4) t.store(i * stride, 0, 3, EXACT, 4)
        assertEquals(TranspositionTable.NO_EVAL, TranspositionTable.evaluation(t.probe(4 * stride)))
        t.store(4 * stride, 0, 123, LOWER, 6, -261)
        assertEquals(-261, TranspositionTable.evaluation(t.probe(4 * stride)))
        assertEquals(123, TranspositionTable.score(t.probe(4 * stride)))
    }

    @Test fun positionKeysMatchAcrossMoveOrdersAndRespectRuleState() {
        fun key(vararg moves: String): Long {
            val board = EngineBoard(Board.fromFen(FEN_START_POS))
            for (m in moves) assertTrue(board.makeMove(getEngineMoveFromSimpleAlgebraic(m).compact))
            val fromFen = EngineBoard(Board.fromFen(board.getFen()))
            assertEquals(fromFen.boardHashObject.key(fromFen), board.boardHashObject.key(board))
            return board.boardHashObject.key(board)
        }
        assertEquals(key("g1f3","g8f6","b1c3","b8c6"), key("b1c3","b8c6","g1f3","g8f6"))
        key("e2e4")
        fun fenKey(fen: String) = EngineBoard(Board.fromFen(fen)).let { it.boardHashObject.key(it) }
        assertNotEquals(fenKey(FEN_START_POS), fenKey(FEN_START_POS.replace("KQkq","Kq")))
        assertNotEquals(fenKey(FEN_START_POS), fenKey(FEN_START_POS.replace("0 1","99 1")))
    }
}
