package com.netsensia.rivalchess.engine.board

import com.netsensia.rivalchess.bitboards.EngineBitboards
import com.netsensia.rivalchess.config.*
import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.eval.NnueAccumulator
import com.netsensia.rivalchess.engine.eval.NnueNetwork
import com.netsensia.rivalchess.engine.eval.pieceValue
import com.netsensia.rivalchess.engine.hash.BoardHash
import com.netsensia.rivalchess.engine.hash.ZobristHashCalculator
import com.netsensia.rivalchess.engine.type.MoveDetail
import com.netsensia.rivalchess.model.*
import com.netsensia.rivalchess.model.util.FenUtils.getBoardModel

@ExperimentalUnsignedTypes
class EngineBoard(board: Board, initialHashMB: Int, network: NnueNetwork?) {
    @JvmOverloads constructor(board: Board = getBoardModel(FEN_START_POS), initialHashMB: Int = DEFAULT_HASHTABLE_SIZE_MB)
            : this(board, initialHashMB, null)

    val accumulator = network?.let { NnueAccumulator(it) }

    @JvmField
    val engineBitboards = EngineBitboards()

    @JvmField
    val boardHashObject = BoardHash()

    @JvmField
    var moveHistory = arrayOfNulls<MoveDetail>(MAX_HALFMOVES_IN_GAME)

    @JvmField
    var numMovesMade = 0

    @JvmField
    var halfMoveCount = 0

    @JvmField
    var castlePrivileges = 0

    @JvmField
    var isOnNullMove = BooleanArray(MAX_TREE_DEPTH) { false }

    @JvmField
    var nullMovesMade = 0

    @JvmField
    var mover = Colour.WHITE

    val whitePieceValues: Int
        get() = (getBitboard(BITBOARD_WN)).countOneBits() * pieceValue(BITBOARD_WN) +
                (getBitboard(BITBOARD_WB)).countOneBits() * pieceValue(BITBOARD_WB) +
                (getBitboard(BITBOARD_WR)).countOneBits() * pieceValue(BITBOARD_WR) +
                (getBitboard(BITBOARD_WQ)).countOneBits() * pieceValue(BITBOARD_WQ)

    val blackPieceValues: Int
        get() = (getBitboard(BITBOARD_BN)).countOneBits() * pieceValue(BITBOARD_WN) +
                (getBitboard(BITBOARD_BB)).countOneBits() * pieceValue(BITBOARD_WB) +
                (getBitboard(BITBOARD_BR)).countOneBits() * pieceValue(BITBOARD_WR) +
                (getBitboard(BITBOARD_BQ)).countOneBits() * pieceValue(BITBOARD_WQ)

    val lastMoveMade: MoveDetail?
        get() = moveHistory[numMovesMade]

    val whiteKingSquareCalculated
        get() = getBitboard(BITBOARD_WK).countTrailingZeroBits()

    val blackKingSquareCalculated
        get() = getBitboard(BITBOARD_BK).countTrailingZeroBits()

    internal var castling960: Chess960Castling? = null
        private set
    internal var initialFullmove = 1
        private set
    internal var initiallyBlack = false
        private set

    init {
        boardHashObject.setHashSizeMB(initialHashMB)
        setBoard(board)
    }

    fun setFen(fen: String, chess960: Boolean) {
        if (!chess960) {
            setBoard(Board.fromFen(fen))
            return
        }
        val fields = fen.trim().split(Regex("\\s+")).toMutableList()
        require(fields.size == 4 || fields.size == 6)
        val layout = Chess960Castling.parse(fields[0], fields[2])
        val fullmove = fields.getOrNull(5)?.toInt() ?: 1
        require(fullmove > 0)
        fields[2] = "-" // The orthodox model supplies piece placement and en passant.
        setBoard(Board.fromFen(fields.joinToString(" ")))
        castling960 = layout
        castlePrivileges = layout.initialRights
        initialFullmove = fullmove
        initiallyBlack = mover == Colour.BLACK
    }

    fun setBoard(board: Board) {
        castling960 = null
        initialFullmove = 1
        initiallyBlack = false
        numMovesMade = 0
        halfMoveCount = board.halfMoveCount
        setEngineBoardVars(board)
        accumulator?.sync(engineBitboards.pieceBitboards)
        boardHashObject.initialiseHashCode(this)
    }

    fun getBitboardTypeOfPieceOnSquare(bitRef: Int, colour: Colour): Int {
        for (type in if (colour == Colour.WHITE) whiteBitboardTypes else blackBitboardTypes)
            if (engineBitboards.pieceBitboards[type] and (1L shl bitRef) != 0L) return type
        return BITBOARD_NONE
    }

    fun getBitboardTypeOfPieceOnSquare(bitRef: Int): Int {
        val bitMask = 1L shl bitRef
        for (type in allBitboardTypes)
            if (engineBitboards.pieceBitboards[type] and bitMask != 0L) return type
        return BITBOARD_NONE
    }

    @JvmOverloads
    fun moveGenerator(moves: IntArray = IntArray(MAX_LEGAL_MOVES)) =
        MoveGenerator(engineBitboards, mover, whiteKingSquareCalculated, blackKingSquareCalculated, castlePrivileges, moves).also { it.castling960 = castling960 }

    private fun setEngineBoardVars(board: Board) {
        mover = board.sideToMove
        engineBitboards.reset()
        setSquareContents(board)
        setEnPassantBitboard(board)
        setCastlePrivileges(board)
        calculateSupplementaryBitboards()
    }

    private fun setSquareContents(board: Board) {
        for (y in 0..7) {
            for (x in 0..7) {
                val bitNum = (63 - 8 * y - x)
                val squareOccupant = board.getSquareOccupant(Square.fromCoords(x, y))
                if (squareOccupant != SquareOccupant.NONE) {
                    engineBitboards.orPieceBitboard(squareOccupant.index, 1L shl bitNum)
                }
            }
        }
    }

    private fun setEnPassantBitboard(board: Board) {
        val ep = board.enPassantFile
        if (ep == -1) engineBitboards.setPieceBitboard(BITBOARD_ENPASSANTSQUARE, 0) else
            if (board.sideToMove == Colour.WHITE)
                engineBitboards.setPieceBitboard(BITBOARD_ENPASSANTSQUARE, 1L shl 40 + (7 - ep))
            else
                engineBitboards.setPieceBitboard(BITBOARD_ENPASSANTSQUARE, 1L shl 16 + (7 - ep))
    }

    private fun setCastlePrivileges(board: Board) {
        castlePrivileges = (if (board.isKingSideCastleAvailable(Colour.WHITE)) CASTLEPRIV_WK else 0) or
                (if (board.isQueenSideCastleAvailable(Colour.WHITE)) CASTLEPRIV_WQ else 0) or
                (if (board.isKingSideCastleAvailable(Colour.BLACK)) CASTLEPRIV_BK else 0) or
                (if (board.isQueenSideCastleAvailable(Colour.BLACK)) CASTLEPRIV_BQ else 0)
    }

    fun calculateSupplementaryBitboards() {
        val white = engineBitboards.pieceBitboards[BITBOARD_WP] or engineBitboards.pieceBitboards[BITBOARD_WN] or
                engineBitboards.pieceBitboards[BITBOARD_WB] or engineBitboards.pieceBitboards[BITBOARD_WQ] or
                engineBitboards.pieceBitboards[BITBOARD_WK] or engineBitboards.pieceBitboards[BITBOARD_WR]

        val black = engineBitboards.pieceBitboards[BITBOARD_BP] or engineBitboards.pieceBitboards[BITBOARD_BN] or
                engineBitboards.pieceBitboards[BITBOARD_BB] or engineBitboards.pieceBitboards[BITBOARD_BQ] or
                engineBitboards.pieceBitboards[BITBOARD_BK] or engineBitboards.pieceBitboards[BITBOARD_BR]

        if (mover == Colour.WHITE) {
            engineBitboards.setPieceBitboard(BITBOARD_FRIENDLY, white)
            engineBitboards.setPieceBitboard(BITBOARD_ENEMY, black)
        } else {
            engineBitboards.setPieceBitboard(BITBOARD_FRIENDLY, black)
            engineBitboards.setPieceBitboard(BITBOARD_ENEMY, white)
        }
        engineBitboards.setPieceBitboard(BITBOARD_ALL, white or black)
    }

    fun getBitboard(bitboardType: Int) = engineBitboards.pieceBitboards[bitboardType]

    fun previousOccurrencesOfThisPosition(): Int = previousOccurrences(Int.MAX_VALUE)

    fun isSearchRepetition(rootMove: Int): Boolean =
        nullMovesMade == 0 && previousOccurrences(rootMove) >= 2

    private fun previousOccurrences(rootMove: Int): Int {
        val hash = boardHashObject.trackedHashValue
        var count = 0
        var i = numMovesMade - 2
        while (i >= 0 && i >= numMovesMade - halfMoveCount) {
            val prior = moveHistory[i]!!
            if (prior.hashValue == hash && prior.castlePrivileges == castlePrivileges &&
                sameEnPassantRights(prior.enPassantBitboard)) {
                if (i >= rootMove) return 2 // One reversible cycle on this search line.
                count++
            }
            i -= 2
        }
        return count
    }

    private fun sameEnPassantRights(previous: Long): Boolean {
        val current = getBitboard(BITBOARD_ENPASSANTSQUARE)
        if (current == previous) return true
        // In the matching diagram only a legal en-passant capture changes the move set.
        return !hasLegalEnPassant(current) && !hasLegalEnPassant(previous)
    }

    private fun hasLegalEnPassant(target: Long): Boolean {
        if (target == 0L) return false
        val saved = getBitboard(BITBOARD_ENPASSANTSQUARE)
        val to = target.countTrailingZeroBits()
        val behind = to + if (mover == Colour.WHITE) -8 else 8
        val pawns = getBitboard(if (mover == Colour.WHITE) BITBOARD_WP else BITBOARD_BP)
        engineBitboards.setPieceBitboard(BITBOARD_ENPASSANTSQUARE, target)
        try {
            for (from in behind - 1..behind + 1 step 2) {
                if (from !in 0..63 || kotlin.math.abs(from % 8 - to % 8) != 1) continue
                if (pawns and (1L shl from) != 0L && makeMove((from shl 16) or to, updateHash = false)) {
                    unMakeMove(false)
                    return true
                }
            }
            return false
        } finally {
            engineBitboards.setPieceBitboard(BITBOARD_ENPASSANTSQUARE, saved)
        }
    }

    fun boardHashCode() =
        if (castling960 != null) boardHashObject.positionKey(this)
        else if (getBitboard(BITBOARD_ENPASSANTSQUARE) == 0L)
            boardHashObject.trackedHashValue
        else
            boardHashObject.trackedHashValue xor ZobristHashCalculator.enPassantOnValue

    override fun toString() = this.getFen()
}
