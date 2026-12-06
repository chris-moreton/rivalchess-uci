package com.netsensia.rivalchess.engine.eval.see

import com.netsensia.rivalchess.bitboards.*
import com.netsensia.rivalchess.bitboards.util.applyToSquares
import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.board.EngineBoard
import com.netsensia.rivalchess.engine.eval.bishopAttacks
import com.netsensia.rivalchess.engine.eval.rookAttacks
import com.netsensia.rivalchess.engine.eval.pieceValue
import com.netsensia.rivalchess.engine.search.fromSquare
import com.netsensia.rivalchess.engine.search.toSquare
import com.netsensia.rivalchess.model.Colour
import java.lang.Long.numberOfTrailingZeros

val VALUE_PAWN_PROMOTION_TO_QUEEN = pieceValue(BITBOARD_WQ) - pieceValue(BITBOARD_WP)

@kotlin.ExperimentalUnsignedTypes
class SeeBoard internal constructor() {
    constructor(board: EngineBoard) : this() { reset(board) }

    val bitboards = EngineBitboards()
    @JvmField
    var mover = Colour.WHITE
    
    var capturedPieceBitboardType: Int = BITBOARD_NONE

    internal fun reset(board: EngineBoard) {
        board.engineBitboards.pieceBitboards.copyInto(bitboards.pieceBitboards)
        mover = board.mover
        capturedPieceBitboardType = BITBOARD_NONE
    }

    fun makeMove(move: Int): Int {

        val moveFrom = fromSquare(move)
        val moveTo = toSquare(move)
        val fromBit = 1L shl moveFrom
        val toBit = 1L shl moveTo

        capturedPieceBitboardType = removeFromRelevantBitboard(toBit, if (mover == Colour.BLACK) whiteBitboardIndexes else blackBitboardIndexes)
        if (capturedPieceBitboardType == BITBOARD_WK || capturedPieceBitboardType == BITBOARD_BK) return Int.MAX_VALUE

        val movedPieceBitboardType = removeFromRelevantBitboard(fromBit, if (mover == Colour.BLACK) blackBitboardIndexes else whiteBitboardIndexes)

        var materialGain = if (capturedPieceBitboardType == BITBOARD_NONE) {
            if ((moveTo - moveFrom) % 2 != 0) {
                if (movedPieceBitboardType == BITBOARD_WP)
                    bitboards.xorPieceBitboard(BITBOARD_BP, 1L shl (moveTo - 8))
                else if (movedPieceBitboardType == BITBOARD_BP) 
                    bitboards.xorPieceBitboard(BITBOARD_WP, 1L shl (moveTo + 8))
            }
            pieceValue(BITBOARD_WP)
        } else {
            pieceValue(capturedPieceBitboardType)
        }

        bitboards.xorPieceBitboard(movedPieceBitboardType, toBit)
        bitboards.setPieceBitboard(BITBOARD_ENPASSANTSQUARE, 0)

        if (movedPieceBitboardType == BITBOARD_WP) {
            if (moveTo - moveFrom == 16)
                bitboards.setPieceBitboard(BITBOARD_ENPASSANTSQUARE, toBit shr 8)
            else if (moveTo >= 56) {
                val moveToBit = 1L shl moveTo
                bitboards.xorPieceBitboard(BITBOARD_WP, moveToBit)
                bitboards.xorPieceBitboard(BITBOARD_WQ, moveToBit)
                materialGain += VALUE_PAWN_PROMOTION_TO_QUEEN
            }
        } else if (movedPieceBitboardType == BITBOARD_BP) {
            if (moveFrom - moveTo == 16)
                bitboards.setPieceBitboard(BITBOARD_ENPASSANTSQUARE, toBit shl 8)
            else if (moveTo <= 7) {
                val moveToBit = 1L shl moveTo
                bitboards.xorPieceBitboard(BITBOARD_BP, moveToBit)
                bitboards.xorPieceBitboard(BITBOARD_BQ, moveToBit)
                materialGain += VALUE_PAWN_PROMOTION_TO_QUEEN
            }
        }

        mover = mover.opponent()
        return materialGain
    }

    private fun removeFromRelevantBitboard(squareBit: Long, bitboardList: IntArray): Int {
        for (bitboard in bitboardList) {
            if (bitboards.pieceBitboards[bitboard] and squareBit == squareBit) {
                bitboards.xorPieceBitboard(bitboard, squareBit)
                return bitboard
            }
        }
        return BITBOARD_NONE
    }
    
    fun getLvaCaptureMove(square: Int): Int {
        val pieces = bitboards.pieceBitboards
        val white = mover == Colour.WHITE
        val own = if (white) BITBOARD_WP else BITBOARD_BP
        val enemy = if (white) BITBOARD_BP else BITBOARD_WP
        val occupied = bitboards.getWhitePieces() or bitboards.getBlackPieces()
        val king = numberOfTrailingZeros(pieces[own + BITBOARD_WK])
        val target = 1L shl square

        fun firstLegal(attackers: Long, promotion: Int = 0): Int {
            applyToSquares(attackers) { from ->
                val kingAfter = if (from == king) square else king
                val after = (occupied xor (1L shl from)) or target
                if (!kingAttackedAfter(kingAfter, after, enemy, target))
                    return (from shl 16) or square or promotion
            }
            return 0
        }

        val pawns = if (white) blackPawnMovesCapture[square] else whitePawnMovesCapture[square]
        val promotion = if (square < 8 || square >= 56) PROMOTION_PIECE_TOSQUARE_MASK_QUEEN else 0
        firstLegal(pawns and pieces[own + BITBOARD_WP], promotion).also { if (it != 0) return it }
        firstLegal(knightMoves[square] and pieces[own + BITBOARD_WN]).also { if (it != 0) return it }
        val bishopRay = bishopAttacks(occupied, square)
        firstLegal(bishopRay and pieces[own + BITBOARD_WB]).also { if (it != 0) return it }
        val rookRay = rookAttacks(occupied, square)
        firstLegal(rookRay and pieces[own + BITBOARD_WR]).also { if (it != 0) return it }
        val queens = pieces[own + BITBOARD_WQ]
        firstLegal(rookRay and queens).also { if (it != 0) return it }
        firstLegal(bishopRay and queens).also { if (it != 0) return it }
        return firstLegal(kingMoves[square] and pieces[own + BITBOARD_WK])
    }

    // Use the current exchange position. The source is vacant, the target remains
    // occupied by our recapturer, and the captured enemy piece cannot give check.
    private fun kingAttackedAfter(king: Int, occupied: Long, enemy: Int, captured: Long): Boolean {
        val p = bitboards.pieceBitboards
        val alive = captured.inv()
        val pawns = if (enemy == BITBOARD_WP) blackPawnMovesCapture[king] else whitePawnMovesCapture[king]
        if ((pawns and p[enemy + BITBOARD_WP] or
                (knightMoves[king] and p[enemy + BITBOARD_WN]) or
                (kingMoves[king] and p[enemy + BITBOARD_WK])) and alive != 0L) return true
        val queens = p[enemy + BITBOARD_WQ]
        return bishopAttacks(occupied, king) and (p[enemy + BITBOARD_WB] or queens) and alive != 0L ||
               rookAttacks(occupied, king) and (p[enemy + BITBOARD_WR] or queens) and alive != 0L
    }
}
