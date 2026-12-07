package com.netsensia.rivalchess.engine.eval

import com.netsensia.rivalchess.consts.whiteBitboardTypes
import com.netsensia.rivalchess.model.Colour
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Bullet Chess768, shared feature transform, eight material heads (one score per position). */
class NnueNetwork private constructor(
    val width: Int,
    internal val input: ShortArray,
    internal val biases: ShortArray,
    private val output: ShortArray,
    private val outputBias: ShortArray
) {
    init {
        // The dot product stays in Int even for a hostile input file.
        for (bucket in 0 until 8) {
            var bound = abs(outputBias[bucket].toInt()).toLong()
            for (i in 0 until 2 * width) bound += 255L * abs(output[bucket * 2 * width + i].toInt())
            require(bound <= Int.MAX_VALUE) { "output bucket exceeds integer dot-product range" }
        }
    }

    internal fun score(stm: IntArray, other: IntArray, pieces: Int): Int {
        val bucket = ((pieces - 2) / 4).coerceIn(0, 7)
        val row = bucket * 2 * width
        var sum = outputBias[bucket].toInt()
        for (i in 0 until width) {
            val a = stm[i].coerceIn(0, 255)
            val b = other[i].coerceIn(0, 255)
            sum += a * a / 255 * output[row + i] + b * b / 255 * output[row + width + i]
        }
        return (sum.toLong() * 400 / (255 * 64)).toInt()
    }

    companion object {
        /** The immutable SB0688 weights are shared; each search board owns its accumulators. */
        @JvmStatic val bundled: NnueNetwork by lazy {
            val stream = checkNotNull(NnueNetwork::class.java.getResourceAsStream("/rival-h64-sb0688.bin")) {
                "missing embedded H64 SB0688 network"
            }
            stream.use { read(it, 100544L) }
        }

        private val widths = intArrayOf(64, 128, 256, 512)
        private fun bytes(width: Int) = (785 * width + 8) * 2
        private fun padded(n: Int) = (n + 63) / 64 * 64

        @JvmStatic fun load(file: File): NnueNetwork =
            file.inputStream().buffered().use { read(it, file.length()) }

        /** Also accepts an Android asset stream with its uncompressed length. Caller owns the stream. */
        @JvmStatic fun read(stream: InputStream, length: Long): NnueNetwork {
            val width = widths.singleOrNull { length == bytes(it).toLong() || length == padded(bytes(it)).toLong() }
                ?: throw IllegalArgumentException("unsupported Chess768 OB8 byte length: $length")
            val data = ByteArray(length.toInt())
            DataInputStream(stream).readFully(data)
            require(stream.read() == -1) { "unexpected trailing NNUE data" }
            val end = bytes(width)
            for (i in end until data.size) {
                require(data[i].toInt() == "bullet"[(i - end) % 6].code) { "bad Bullet padding" }
            }
            val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            fun shorts(n: Int) = ShortArray(n).also { buf.get(it) }
            return NnueNetwork(width, shorts(768 * width), shorts(width), shorts(16 * width), shorts(8))
        }
    }
}

/** Mutable, board-local sums. Only the twelve piece bitboards contribute features. */
class NnueAccumulator internal constructor(private val net: NnueNetwork) {
    internal val white = IntArray(net.width) { net.biases[it].toInt() }
    internal val black = white.copyOf()
    private val previous = LongArray(12)
    private var pieces = 0

    fun score(mover: Colour): Int = if (mover == Colour.WHITE) net.score(white, black, pieces)
                                    else net.score(black, white, pieces)

    internal fun sync(boards: LongArray) {
        for (plane in previous.indices) {
            val current = boards[plane]
            val old = previous[plane]
            if (old == current) continue
            previous[plane] = current
            val added = current and old.inv()
            val removed = old and current.inv()
            if (java.lang.Long.bitCount(added) == 1 && java.lang.Long.bitCount(removed) == 1) {
                // Normal moves, including the moving piece of a capture, update each sum just once.
                val from = planeBase[plane] + (removed.countTrailingZeroBits() xor 7)
                val to = planeBase[plane] + (added.countTrailingZeroBits() xor 7)
                val blackOffset = if (plane < 6) 384 else -384
                val wf = from * net.width
                val wt = to * net.width
                val bf = ((from xor 56) + blackOffset) * net.width
                val bt = ((to xor 56) + blackOffset) * net.width
                for (i in white.indices) {
                    white[i] += net.input[wt + i] - net.input[wf + i]
                    black[i] += net.input[bt + i] - net.input[bf + i]
                }
                continue
            }
            var changes = added or removed
            while (changes != 0L) {
                val sq = changes.countTrailingZeroBits()
                val sign = if (current and (1L shl sq) == 0L) -1 else 1
                // Rival numbers h1=0. Convert to a1=0, then swap colours and ranks for Black.
                val feature = planeBase[plane] + (sq xor 7)
                val w = feature * net.width
                val b = ((feature xor 56) + if (plane < 6) 384 else -384) * net.width
                for (i in white.indices) {
                    white[i] += sign * net.input[w + i]
                    black[i] += sign * net.input[b + i]
                }
                pieces += sign
                changes = changes and (changes - 1)
            }
        }
    }

    companion object {
        // whiteBitboardTypes enumerates P,N,B,R,Q,K in Bullet order.
        private val planeBase = IntArray(12) { 384 * (it / 6) + 64 * whiteBitboardTypes.indexOf(it % 6) }
    }
}
