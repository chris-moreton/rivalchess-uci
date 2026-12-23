package com.netsensia.rivalchess.book

import com.netsensia.rivalchess.api.RivalEngine
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Builds small Polyglot books for tests. Each line: moves played from the start, book move (UCI), weight. */
object TestBooks {
    class Line(val moves: List<String>, val bookMove: String, val weight: Int)

    fun line(moves: String, bookMove: String, weight: Int) =
        Line(if (moves.isBlank()) emptyList() else moves.trim().split(" "), bookMove, weight)

    fun fenAfter(moves: List<String>, fen: String = RivalEngine.START_FEN): String =
        RivalEngine().inspectPosition(fen, moves, false).fen

    fun keyAfter(moves: List<String>) = PolyglotPosition.parse(fenAfter(moves)).key()

    /** Raw Polyglot move: castling as king-takes-rook, as Polyglot books store it. */
    fun raw(uci: String): Int {
        val castles = mapOf("e1g1" to "e1h1", "e1c1" to "e1a1", "e8g8" to "e8h8", "e8c8" to "e8a8")
        val m = castles[uci] ?: uci
        fun sq(i: Int) = (m[i] - 'a') + 8 * (m[i + 1] - '1')
        val promotion = if (m.length > 4) "nbrq".indexOf(m[4]) + 1 else 0
        return (promotion shl 12) or (sq(0) shl 6) or sq(2)
    }

    fun bytes(lines: List<Line>): ByteArray {
        val entries = lines.map { Triple(keyAfter(it.moves), raw(it.bookMove), it.weight) }
            .sortedWith(Comparator { a, b -> java.lang.Long.compareUnsigned(a.first, b.first) })
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            for ((key, move, weight) in entries) {
                data.writeLong(key); data.writeShort(move); data.writeShort(weight); data.writeInt(0)
            }
        }
        return out.toByteArray()
    }

    fun book(vararg lines: Line) = PolyglotBook.fromBytes(bytes(lines.toList()))
}
