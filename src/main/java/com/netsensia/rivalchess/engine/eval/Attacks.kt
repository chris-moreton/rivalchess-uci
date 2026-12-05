package com.netsensia.rivalchess.engine.eval

import com.netsensia.rivalchess.bitboards.FILE_A
import com.netsensia.rivalchess.bitboards.FILE_H
import com.netsensia.rivalchess.bitboards.MagicBitboards
import com.netsensia.rivalchess.bitboards.knightMoves
import com.netsensia.rivalchess.bitboards.util.applyToSquares
import com.netsensia.rivalchess.config.THREAT_SCORE_DIVISOR
import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.board.EngineBoard
import com.netsensia.rivalchess.model.Colour

@kotlin.ExperimentalUnsignedTypes
class Attacks internal constructor() {
    constructor(board: EngineBoard) : this() { refresh(board) }

    var whitePawnsAttackBitboard = 0L
        private set
    var blackPawnsAttackBitboard = 0L
        private set
    var allBitboard = 0L
        private set

    // Two original sliders plus eight promotions and one end marker per list.
    val whiteRooksAttackArray = LongArray(11)
    val whiteBishopsAttackArray = LongArray(11)
    val whiteQueensAttackArray = LongArray(11)
    val blackRooksAttackArray = LongArray(11)
    val blackBishopsAttackArray = LongArray(11)
    val blackQueensAttackArray = LongArray(11)

    @JvmField var blackPieceAttacksBitboard = 0L
    @JvmField var whitePieceAttacksBitboard = 0L

    internal fun refresh(board: EngineBoard) {
        allBitboard = board.getBitboard(BITBOARD_ALL)
        whitePawnsAttackBitboard = whitePawnAttacks(board.getBitboard(BITBOARD_WP))
        blackPawnsAttackBitboard = blackPawnAttacks(board.getBitboard(BITBOARD_BP))
        whitePieceAttacksBitboard = 0L
        blackPieceAttacksBitboard = 0L
        attackList(board.getBitboard(BITBOARD_WR), ::rookAttacks, Colour.WHITE, whiteRooksAttackArray)
        attackList(board.getBitboard(BITBOARD_WB), ::bishopAttacks, Colour.WHITE, whiteBishopsAttackArray)
        attackList(board.getBitboard(BITBOARD_WQ), ::queenAttacks, Colour.WHITE, whiteQueensAttackArray)
        attackList(board.getBitboard(BITBOARD_BR), ::rookAttacks, Colour.BLACK, blackRooksAttackArray)
        attackList(board.getBitboard(BITBOARD_BB), ::bishopAttacks, Colour.BLACK, blackBishopsAttackArray)
        attackList(board.getBitboard(BITBOARD_BQ), ::queenAttacks, Colour.BLACK, blackQueensAttackArray)
        knightAttackList(board.getBitboard(BITBOARD_WN), Colour.WHITE)
        knightAttackList(board.getBitboard(BITBOARD_BN), Colour.BLACK)
    }

    private inline fun attackList(pieces: Long, attacks: (Long, Int) -> Long, colour: Colour, list: LongArray) {
        var count = 0
        applyToSquares(pieces) {
            val mask = attacks(allBitboard, it)
            list[count++] = mask
            if (colour == Colour.WHITE) whitePieceAttacksBitboard = whitePieceAttacksBitboard or mask
            else blackPieceAttacksBitboard = blackPieceAttacksBitboard or mask
        }
        list[count] = -1L
    }

    private fun knightAttackList(squaresBitboard: Long, colour: Colour) {
        applyToSquares(squaresBitboard) {
            if (colour == Colour.WHITE) whitePieceAttacksBitboard = whitePieceAttacksBitboard or knightMoves[it] else
                blackPieceAttacksBitboard = blackPieceAttacksBitboard or knightMoves[it]
        }
    }
}

fun whitePawnAttacks(whitePawns: Long) = whitePawns and FILE_A.inv() shl 9 or (whitePawns and FILE_H.inv() shl 7)
fun blackPawnAttacks(blackPawns: Long) = blackPawns and FILE_A.inv() ushr 7 or (blackPawns and FILE_H.inv() ushr 9)

@kotlin.ExperimentalUnsignedTypes
fun whiteAttackScore(attacks: Attacks, board: EngineBoard): Int {
    var acc = 0
    applyToSquares(whiteAttacksBitboard(board, attacks)) {
        acc += pieceValue(board.getBitboardTypeOfPieceOnSquare(it, Colour.BLACK))
    }
    return acc
}

@kotlin.ExperimentalUnsignedTypes
fun blackAttackScore(attacks: Attacks, board: EngineBoard): Int {
    var acc = 0
    applyToSquares(blackAttacksBitboard(board, attacks)) {
        acc += pieceValue(board.getBitboardTypeOfPieceOnSquare(it, Colour.WHITE))
    }
    return acc
}

@kotlin.ExperimentalUnsignedTypes
fun whiteAttacksBitboard(board: EngineBoard, attacks: Attacks) =
        (attacks.whitePieceAttacksBitboard or attacks.whitePawnsAttackBitboard) and blackPieceBitboard(board)

@kotlin.ExperimentalUnsignedTypes
fun blackAttacksBitboard(board: EngineBoard, attacks: Attacks) =
        (attacks.blackPieceAttacksBitboard or attacks.blackPawnsAttackBitboard) and whitePieceBitboard(board)

@kotlin.ExperimentalUnsignedTypes
fun threatEval(attacks: Attacks, board: EngineBoard) =
        (adjustedAttackScore(whiteAttackScore(attacks, board)) -
                adjustedAttackScore(blackAttackScore(attacks, board))) / THREAT_SCORE_DIVISOR

fun adjustedAttackScore(attackScore: Int) = attackScore + attackScore * (attackScore / pieceValue(BITBOARD_WQ))

fun rookAttacks(allBitboard: Long, sq: Int) : Long =
        MagicBitboards.magicMovesRook[sq][
                ((allBitboard and MagicBitboards.occupancyMaskRook[sq])
                        * MagicBitboards.magicNumberRook[sq] ushr MagicBitboards.magicNumberShiftsRook[sq]).toInt()]

fun bishopAttacks(allBitboard: Long, sq: Int) =
        MagicBitboards.magicMovesBishop[sq][
                ((allBitboard and MagicBitboards.occupancyMaskBishop[sq])
                        * MagicBitboards.magicNumberBishop[sq] ushr MagicBitboards.magicNumberShiftsBishop[sq]).toInt()]

fun queenAttacks(allBitboard: Long, sq: Int) = rookAttacks(allBitboard, sq) or bishopAttacks(allBitboard, sq)
