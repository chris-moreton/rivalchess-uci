package com.netsensia.rivalchess.engine.hash

import com.netsensia.rivalchess.consts.EXACT

/** Four full-key entries per 64-byte bucket. A zero payload marks an empty slot. */
class TranspositionTable {
    private var slots = LongArray(0)
    private var mask = 0
    private var generation = 0
    val capacity: Int get() = slots.size / 2

    fun resize(mb: Int) {
        val buckets = Integer.highestOneBit(mb.coerceIn(1, 256)) * 16384
        if (buckets * 8 == slots.size) return
        slots = LongArray(buckets * 8)
        mask = buckets - 1
    }

    /** Current-generation occupancy in per mille, sampling up to 1,000 entries. */
    @JvmSynthetic internal fun hashfull(): Int {
        val n = minOf(1000, capacity)
        if (n == 0) return 0
        var occupied = 0
        for (i in 0 until n) {
            val entry = slots[i * 2 + 1]
            if (entry != 0L && (entry ushr 58).toInt() == generation) occupied++
        }
        return occupied * 1000 / n
    }

    fun nextGeneration() { generation = (generation + 1) and 63 }
    fun clear() { slots.fill(0L) }
    private fun bucket(key: Long) = (key.toInt() and mask) * 8

    fun probe(key: Long): Long {
        val base = bucket(key)
        for (i in base until base + 8 step 2) {
            if (slots[i] == key && slots[i + 1] != 0L) return slots[i + 1]
        }
        return 0L
    }

    fun store(key: Long, move: Int, score: Int, flag: Int, depth: Int, staticEval: Int = NO_EVAL) {
        val base = bucket(key)
        var target = base
        var weakest = Int.MAX_VALUE
        for (i in base until base + 8 step 2) {
            val old = slots[i + 1]
            if (old == 0L) { target = i; break }
            val age = (generation - (old ushr 58).toInt()) and 63
            if (slots[i] == key) {
                if (age == 0 && depth < depth(old) && (flag != EXACT || depth + 2 < depth(old))) return
                target = i
                break
            }
            val quality = depth(old) + (if (bound(old) == EXACT) 2 else 0) - age * 4
            if (quality < weakest) {
                weakest = quality
                target = i
            }
        }
        val eval = if (staticEval == NO_EVAL && slots[target] == key && slots[target + 1] != 0L)
            evaluation(slots[target + 1]) else staticEval
        val compact = ((move ushr 16 and 63) shl 9) or (move and 511)
        slots[target] = key
        slots[target + 1] = compact.toLong() or ((score.toLong() and 65535) shl 16) or
                ((eval.toLong() and 65535) shl 32) or ((depth.toLong() and 255) shl 48) or ((flag + 1).toLong() shl 56) or (generation.toLong() shl 58)
    }

    companion object {
        const val NO_EVAL = -32768
        fun evaluation(entry: Long) = if (entry == 0L) NO_EVAL else (entry ushr 32).toShort().toInt()
        fun move(entry: Long) = (((entry ushr 9).toInt() and 63) shl 16) or (entry.toInt() and 511)
        fun score(entry: Long) = (entry ushr 16).toShort().toInt()
        fun depth(entry: Long) = (entry ushr 48).toByte().toInt()
        fun bound(entry: Long) = ((entry ushr 56).toInt() and 3) - 1
    }
}
