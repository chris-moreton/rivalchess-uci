package com.netsensia.rivalchess.book

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.Random

/**
 * An opening book in the standard Polyglot `.bin` format, held in memory.
 *
 * Load it once, off the main thread, with [load] (from an Android asset stream or a file) and share it
 * between engines: a loaded book is immutable and safe to use from several threads.
 * Only orthodox chess is covered; Polyglot keys do not describe Chess960 positions.
 */
class PolyglotBook private constructor(
    private val keys: LongArray,
    private val moves: IntArray,
    private val weights: IntArray,
) {
    /** How a move is picked when a position has several book moves. */
    enum class Selection {
        /** Random, in proportion to each move's weight (the usual Polyglot behaviour). */
        WEIGHTED_RANDOM,
        /** Always the move with the highest weight. */
        BEST,
    }

    /** One book move: a lower-case UCI move such as `e2e4`, `e1g1` or `a7a8q`, and its Polyglot weight. */
    class Entry internal constructor(val move: String, val weight: Int) {
        override fun toString() = "$move ($weight)"
    }

    /** Number of entries in the book file. */
    val size: Int get() = keys.size

    /**
     * The book moves for an orthodox position given as a FEN, highest weight first. Entries with weight 0
     * are left out because Polyglot books use weight 0 for moves not to be played. The moves are not
     * checked for legality here; the engine checks them before playing one.
     */
    fun movesFor(fen: String): List<Entry> {
        val position = PolyglotPosition.parse(fen)
        return Collections.unmodifiableList(entriesFor(position))
    }

    internal fun entriesFor(position: PolyglotPosition): List<Entry> {
        val key = position.key()
        var index = firstIndex(key)
        val found = ArrayList<Entry>()
        while (index < keys.size && keys[index] == key) {
            if (weights[index] > 0) found.add(Entry(position.uciMove(moves[index]), weights[index]))
            index++
        }
        found.sortWith(Comparator { a, b -> b.weight - a.weight })
        return found
    }

    /**
     * Picks a move for [fen] among those [isLegal] accepts, or null when the book has none.
     */
    internal fun choose(fen: String, selection: Selection, random: Random, isLegal: (String) -> Boolean): String? {
        val position = try { PolyglotPosition.parse(fen) } catch (e: IllegalArgumentException) { return null }
        val candidates = entriesFor(position).filter { isLegal(it.move) }
        if (candidates.isEmpty()) return null
        if (selection == Selection.BEST) return candidates.first().move
        // A Long total cannot overflow: at most 65,535 per entry. Random.nextLong(bound) needs Java 17.
        val total = candidates.sumOf { it.weight.toLong() }
        var pick = minOf((random.nextDouble() * total).toLong(), total - 1)
        for (entry in candidates) {
            pick -= entry.weight
            if (pick < 0) return entry.move
        }
        return candidates.last().move
    }

    private fun firstIndex(key: Long): Int {
        var low = 0
        var high = keys.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (unsignedLess(keys[mid], key)) low = mid + 1 else high = mid
        }
        return low
    }

    companion object {
        private const val ENTRY_BYTES = 16
        private const val BUNDLED_RESOURCE = "/rival-book.bin"
        @Volatile private var bundled: PolyglotBook? = null

        /**
         * Rival's own book, bundled in the jar: built from strong players' games in the Lichess database
         * (CC0), the first 8 moves for each side. Loaded on the first call and shared after that.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun loadDefault(): PolyglotBook {
            bundled?.let { return it }
            synchronized(this) {
                bundled?.let { return it }
                val stream = PolyglotBook::class.java.getResourceAsStream(BUNDLED_RESOURCE)
                    ?: throw IOException("The bundled opening book $BUNDLED_RESOURCE is missing from the jar")
                return load(stream).also { bundled = it }
            }
        }

        /**
         * Reads a whole Polyglot book from [input] and closes it. Throws [IOException] if the stream fails and
         * [IllegalArgumentException] if the data is not a sorted Polyglot book.
         */
        @JvmStatic
        @Throws(IOException::class)
        fun load(input: InputStream): PolyglotBook = input.use { fromBytes(readAll(it)) }

        /** Reads a Polyglot book file. */
        @JvmStatic
        @Throws(IOException::class)
        fun load(file: File): PolyglotBook = load(FileInputStream(file))

        /** Builds a book from the bytes of a Polyglot `.bin` file. */
        @JvmStatic
        fun fromBytes(data: ByteArray): PolyglotBook {
            require(data.isNotEmpty() && data.size % ENTRY_BYTES == 0) {
                "A Polyglot book is a non-empty sequence of 16-byte entries; got ${data.size} bytes"
            }
            val count = data.size / ENTRY_BYTES
            val keys = LongArray(count)
            val moves = IntArray(count)
            val weights = IntArray(count)
            for (i in 0 until count) {
                val at = i * ENTRY_BYTES
                var key = 0L
                for (b in 0 until 8) key = (key shl 8) or (data[at + b].toLong() and 0xFF)
                keys[i] = key
                moves[i] = ((data[at + 8].toInt() and 0xFF) shl 8) or (data[at + 9].toInt() and 0xFF)
                weights[i] = ((data[at + 10].toInt() and 0xFF) shl 8) or (data[at + 11].toInt() and 0xFF)
                require(i == 0 || !unsignedLess(key, keys[i - 1])) {
                    "Polyglot book entries must be sorted by key (entry $i is out of order)"
                }
            }
            return PolyglotBook(keys, moves, weights)
        }

        private fun readAll(input: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }
}

/** An orthodox position read from a FEN, with just what Polyglot needs. Square 0 is a1, 63 is h8. */
internal class PolyglotPosition private constructor(
    private val pieces: CharArray,
    private val whiteToMove: Boolean,
    private val castling: String,
    private val epFile: Int,
) {
    fun key(): Long {
        val random = PolyglotRandom.KEYS
        var key = 0L
        for (square in 0 until 64) {
            val piece = pieces[square]
            if (piece == ' ') continue
            val kind = "pnbrqk".indexOf(piece.lowercaseChar())
            val white = if (piece.isUpperCase()) 1 else 0
            key = key xor random[64 * (kind * 2 + white) + square]
        }
        if ('K' in castling) key = key xor random[768]
        if ('Q' in castling) key = key xor random[769]
        if ('k' in castling) key = key xor random[770]
        if ('q' in castling) key = key xor random[771]
        if (epFile >= 0 && pawnCanTakeEnPassant()) key = key xor random[772 + epFile]
        if (whiteToMove) key = key xor random[780]
        return key
    }

    // Polyglot hashes the en passant file only when a pawn of the side to move stands beside the pawn that
    // has just moved two squares, whether or not the capture would be legal.
    private fun pawnCanTakeEnPassant(): Boolean {
        val rank = if (whiteToMove) 4 else 3
        val pawn = if (whiteToMove) 'P' else 'p'
        return (epFile > 0 && pieces[rank * 8 + epFile - 1] == pawn) ||
            (epFile < 7 && pieces[rank * 8 + epFile + 1] == pawn)
    }

    /** Converts a raw Polyglot move to UCI. Polyglot writes castling as the king taking its own rook. */
    fun uciMove(raw: Int): String {
        val to = raw and 63
        val from = (raw shr 6) and 63
        val promotion = (raw shr 12) and 7
        var target = to
        if (from == 4 && pieces[4] == 'K' && (to == 7 || to == 0)) target = if (to == 7) 6 else 2
        if (from == 60 && pieces[60] == 'k' && (to == 63 || to == 56)) target = if (to == 63) 62 else 58
        val suffix = if (promotion in 1..4) "nbrq"[promotion - 1].toString() else ""
        return square(from) + square(target) + suffix
    }

    private fun square(index: Int) = "${'a' + index % 8}${'1' + index / 8}"

    companion object {
        fun parse(fen: String): PolyglotPosition {
            val fields = fen.trim().split(Regex("\\s+"))
            require(fields.size >= 2) { "Invalid FEN" }
            val ranks = fields[0].split('/')
            require(ranks.size == 8) { "Invalid FEN" }
            val pieces = CharArray(64) { ' ' }
            for ((row, text) in ranks.withIndex()) {
                var file = 0
                for (c in text) {
                    if (c in '1'..'8') file += c - '0'
                    else {
                        require(file < 8 && c.lowercaseChar() in "pnbrqk") { "Invalid FEN" }
                        pieces[(7 - row) * 8 + file++] = c
                    }
                }
                require(file == 8) { "Invalid FEN" }
            }
            require(fields[1] == "w" || fields[1] == "b") { "Invalid FEN" }
            val castling = fields.getOrElse(2) { "-" }
            val ep = fields.getOrElse(3) { "-" }
            val epFile = if (ep.length == 2 && ep[0] in 'a'..'h') ep[0] - 'a' else -1
            return PolyglotPosition(pieces, fields[1] == "w", castling, epFile)
        }
    }
}

// Long.compareUnsigned needs Android 8; flipping the sign bit gives the same order on every version.
private fun unsignedLess(a: Long, b: Long) = (a xor Long.MIN_VALUE) < (b xor Long.MIN_VALUE)
