package com.netsensia.rivalchess.engine.hash

import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.board.EngineBoard
import java.util.Random

@kotlin.ExperimentalUnsignedTypes
class BoardHash {
    private val hashTracker = ZobristHashTracker()
    val table = TranspositionTable()
    private var rootEpSalt = 0L

    // The incremental tracker starts with the FEN's generic EP bit and thereafter
    // tracks pieces and the mover. Strip that initial bit before adding rule state.
    internal fun positionKey(board: EngineBoard): Long {
        val ep = board.getBitboard(BITBOARD_ENPASSANTSQUARE)
        val file = if (ep == 0L) 8 else java.lang.Long.numberOfTrailingZeros(ep) and 7
        return trackedHashValue xor rootEpSalt xor CASTLING[board.castlePrivileges] xor EP[file] xor (board.castling960?.hash(board.castlePrivileges) ?: 0L)
    }

    fun key(board: EngineBoard) = positionKey(board) xor RULE50[board.halfMoveCount.coerceIn(0, 100)]

    internal fun moveCastle960(delta: Long) {
        hashTracker.trackedBoardHashValue = hashTracker.trackedBoardHashValue xor delta
        hashTracker.nullMove() // Switch the mover after applying both piece displacements.
    }

    fun probe(board: EngineBoard) = table.probe(key(board))
    fun storeHashMove(move: Int, board: EngineBoard, score: Int, flag: Int, height: Int, staticEval: Int = TranspositionTable.NO_EVAL) =
        table.store(key(board), move, score, flag, height, staticEval)
    fun clearHash() = table.clear()
    fun setHashSizeMB(mb: Int) = table.resize(mb)
    fun incVersion() = table.nextGeneration()

    fun initialiseHashCode(engineBoard: EngineBoard) {
        hashTracker.initHash(engineBoard)
        rootEpSalt = if (engineBoard.getBitboard(BITBOARD_ENPASSANTSQUARE) == 0L) 0 else ZobristHashCalculator.enPassantOnValue
    }

    @kotlin.ExperimentalUnsignedTypes
    fun move(compactMove: Int, movePiece: Int, capturePiece: Int) {
        hashTracker.makeMove(compactMove, movePiece, capturePiece)
    }

    @kotlin.ExperimentalUnsignedTypes
    fun unMove(engineBoard: EngineBoard) = hashTracker.unMakeMove(engineBoard.lastMoveMade!!)

    @kotlin.ExperimentalUnsignedTypes
    fun makeNullMove() = hashTracker.nullMove()

    val trackedHashValue: Long
        get() = hashTracker.trackedBoardHashValue

    private companion object {
        val salts = Random(2081L)
        val CASTLING = LongArray(16) { salts.nextLong() }
        val EP = LongArray(9) { salts.nextLong() }
        val RULE50 = LongArray(101) { salts.nextLong() }
    }
}
