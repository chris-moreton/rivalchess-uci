package com.netsensia.rivalchess.engine.board

import com.netsensia.rivalchess.bitboards.EngineBitboards
import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.hash.ZobristHashCalculator
import com.netsensia.rivalchess.model.Colour
import java.util.Random

/** Square numbers increase from h to a on each rank. */
internal class Castle960(val colour: Colour, val kingFrom: Int, val rookFrom: Int) {
    private val white = colour == Colour.WHITE
    private val rank = if (white) 0 else 56
    private val short = rookFrom < kingFrom
    val right = if (white) {
        if (short) CASTLEPRIV_WK else CASTLEPRIV_WQ
    } else if (short) CASTLEPRIV_BK else CASTLEPRIV_BQ
    val kingTo = rank + if (short) 1 else 5
    val rookTo = rank + if (short) 2 else 4
    val move = (kingFrom shl 16) or rookFrom
    private val king = if (white) BITBOARD_WK else BITBOARD_BK
    private val rook = if (white) BITBOARD_WR else BITBOARD_BR
    private val origins = bit(kingFrom) or bit(rookFrom)
    private val kingToggle = bit(kingFrom) xor bit(kingTo)
    private val rookToggle = bit(rookFrom) xor bit(rookTo)
    private val kingPath = path(kingFrom, kingTo)
    private val empty = (kingPath or path(rookFrom, rookTo)) and origins.inv()
    private val transit = (kingPath and bit(kingTo).inv()) or bit(kingFrom)
    val pieceHashDelta = with(ZobristHashCalculator.pieceHashValues) {
        this[king][kingFrom] xor this[king][kingTo] xor this[rook][rookFrom] xor this[rook][rookTo]
    }

    fun legal(board: EngineBitboards): Boolean {
        val pieces = board.pieceBitboards
        val occupied = pieces[BITBOARD_ALL]
        if (occupied and empty != 0L || pieces[king] and bit(kingFrom) == 0L ||
            pieces[rook] and bit(rookFrom) == 0L) return false
        val enemy = colour.opponent()
        var squares = transit
        while (squares != 0L) {
            if (board.isSquareAttackedBy(squares.countTrailingZeroBits(), enemy, occupied xor bit(kingFrom))) return false
            squares = squares and (squares - 1)
        }
        // Moving the rook can uncover a slider even when the king stays on its square.
        return !board.isSquareAttackedBy(kingTo, enemy, (occupied and origins.inv()) or bit(rookTo))
    }

    fun toggle(board: EngineBitboards) {
        board.xorPieceBitboard(king, kingToggle)
        board.xorPieceBitboard(rook, rookToggle)
    }

    private fun bit(square: Int) = 1L shl square
    private fun path(a: Int, b: Int): Long {
        var mask = 0L
        for (square in minOf(a, b)..maxOf(a, b)) mask = mask or bit(square)
        return mask
    }
}

internal class Chess960Castling private constructor(val castles: Array<Castle960>) {
    val initialRights = castles.fold(0) { rights, c -> rights or c.right }
    private val byRook = arrayOfNulls<Castle960>(64).apply { for (c in castles) this[c.rookFrom] = c }
    private val salts = LongArray(16) { rights ->
        castles.fold(variantSalt) { salt, c ->
            if (rights and c.right == 0) salt else salt xor rookSalts[c.right.countTrailingZeroBits()][c.rookFrom % 8]
        }
    }

    fun at(square: Int) = byRook[square]
    fun hash(rights: Int) = salts[rights]
    fun fen(rights: Int): String = buildString {
        for (c in castles) if (rights and c.right != 0)
            append((if (c.colour == Colour.WHITE) 'H' else 'h') - (c.rookFrom % 8))
        if (isEmpty()) append('-')
    }

    companion object {
        private val random = Random(960L)
        private val variantSalt = random.nextLong()
        private val rookSalts = Array(4) { LongArray(8) { random.nextLong() } }

        fun parse(placement: String, rights: String): Chess960Castling {
            if (rights == "-") return Chess960Castling(emptyArray())
            require(rights.length in 1..4 && rights.all { it in "ABCDEFGHKQabcdefghkq" })
            val ranks = placement.split('/')
            require(ranks.size == 8)
            val castles = rights.map { symbol ->
                val white = symbol.isUpperCase()
                val home = if (white) ranks.last() else ranks.first()
                val row = buildString {
                    for (ch in home) if (ch in '1'..'8') repeat(ch - '0') { append('.') } else append(ch)
                }
                require(row.length == 8)
                val king = row.indexOf(if (white) 'K' else 'k')
                val rook = if (white) 'R' else 'r'
                require(king >= 0)
                val file = when (symbol.uppercaseChar()) {
                    'K' -> row.lastIndexOf(rook).also { require(it > king) }
                    'Q' -> row.indexOf(rook).also { require(it in 0 until king) }
                    else -> symbol.uppercaseChar() - 'A'
                }
                require(row[file] == rook)
                val h = if (white) 7 else 63
                Castle960(if (white) Colour.WHITE else Colour.BLACK, h - king, h - file)
            }.sortedBy { it.right }
            require(castles.distinctBy { it.right }.size == castles.size)
            return Chess960Castling(castles.toTypedArray())
        }
    }
}
