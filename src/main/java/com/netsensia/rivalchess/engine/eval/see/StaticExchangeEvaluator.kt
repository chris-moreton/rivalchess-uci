package com.netsensia.rivalchess.engine.eval.see

import com.netsensia.rivalchess.consts.BITBOARD_BP
import com.netsensia.rivalchess.consts.BITBOARD_WP
import com.netsensia.rivalchess.engine.board.EngineBoard
import com.netsensia.rivalchess.engine.board.makeMove
import com.netsensia.rivalchess.engine.board.pawnValues
import com.netsensia.rivalchess.engine.board.unMakeMove
import com.netsensia.rivalchess.engine.search.toSquare
import com.netsensia.rivalchess.model.Colour

@kotlin.ExperimentalUnsignedTypes
class StaticExchangeEvaluator internal constructor(private val scratch: SeeBoard?) {
    constructor() : this(null)

    fun staticExchangeEvaluation(board: EngineBoard, compactMove: Int): Int {

        if (board.makeMove(compactMove, false, updateHash = false)) {
            val materialBalance = materialBalanceFromMoverPerspective(board)
            board.unMakeMove(false)
            val seeBoard = scratch?.also { it.reset(board) } ?: SeeBoard(board)
            return -seeSearch(seeBoard, toSquare(compactMove), -(materialBalance + seeBoard.makeMove(compactMove))) - materialBalance
        }
        return -Int.MAX_VALUE
    }

    /** Called with a legal quiet move already made. The opponent can decline
     * the exchange; the moving side starts with zero immediate material gain. */
    internal fun quietSeeAfterMove(board: EngineBoard, square: Int): Int {
        if (!board.engineBitboards.isSquareAttackedBy(square, board.mover)) return 0
        val seeBoard = scratch?.also { it.reset(board) } ?: SeeBoard(board)
        val first = seeBoard.getLvaCaptureMove(square)
        if (first == 0 || !board.makeMove(first, false, updateHash = false)) return 0
        board.unMakeMove(false)
        return -seeSearch(seeBoard, square, 0)
    }

    private fun seeSearch(seeBoard: SeeBoard, captureSquare: Int, materialBalance: Int): Int {
        seeBoard.getLvaCaptureMove(captureSquare).also { captureMove ->
            if (captureMove == 0) return materialBalance
            seeBoard.makeMove(captureMove).also { materialGain ->
                if (materialGain == Int.MAX_VALUE) return Int.MAX_VALUE
                return (-seeSearch(seeBoard, captureSquare, -(materialBalance + materialGain))).coerceAtLeast(materialBalance)
            }
        }
    }

    private fun materialBalanceFromMoverPerspective(board: EngineBoard) =
            if (board.mover == Colour.WHITE)
                (board.whitePieceValues + board.pawnValues(BITBOARD_WP) - board.blackPieceValues - board.pawnValues(BITBOARD_BP)) else
                (board.blackPieceValues + board.pawnValues(BITBOARD_BP) - board.whitePieceValues - board.pawnValues(BITBOARD_WP))

}