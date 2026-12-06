package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.MATE_SCORE_START
import java.security.MessageDigest
import java.util.Random
import kotlin.math.roundToInt

/** One calibration setting. Temperature is in centipawns; zero is greedy. */
data class StrengthParameters(val nodes: Int, val temperature: Int, val candidates: Int) {
    init {
        require(nodes in 256..2_000_000)
        require(temperature in 0..1000)
        require(candidates in 1..32)
    }

    companion object {
        const val MIN_ELO = 400
        const val MAX_ELO = 2800
        const val DEFAULT_ELO = 1600

        // Internal ladder anchor pending an external rating reference.
        private const val PURE_256_ELO = 1200
        private data class Knot(val offset: Int, val profile: StrengthParameters)
        private fun knot(offset: Int, nodes: Int, temperature: Int = 0, candidates: Int = 1) =
            Knot(offset, StrengthParameters(nodes, temperature, candidates))

        // Offsets in self-play Elo relative to pure 256. Report 23 fits the noisy arm.
        private val weak = listOf(knot(-808, 256, 220, 12), knot(-647, 384, 180, 10),
            knot(-496, 640, 140, 8), knot(-374, 1024, 100, 7), knot(-226, 2048, 75, 6),
            knot(-120, 2538, 67, 5), knot(-64, 3174, 59, 5))
        private val pure = listOf(knot(0, 256), knot(200, 512), knot(391, 1024),
            knot(549, 2048), knot(736, 4096), knot(921, 8192), knot(1102, 16384),
            knot(1298, 32768), knot(1482, 65536), knot(1689, 131072))

        /** Resolve a level for a game. The selector seed is independent of the move-error seed.
         * The one-argument form uses seed zero for a reproducible profile preview. */
        @JvmStatic @JvmOverloads fun forElo(elo: Int, selectorSeed: Int = 0): StrengthParameters {
            require(elo in MIN_ELO..MAX_ELO)
            require(selectorSeed >= 0)
            val offset = elo - PURE_256_ELO
            if (offset <= weak.last().offset) return interpolate(offset, weak)
            if (offset >= 0) return interpolate(offset, pure)

            // The 64-point seam uses the high six bits of report 22's unsigned SHA-256 draw.
            val input = "NET-2092/22/seam/$selectorSeed".toByteArray(Charsets.US_ASCII)
            val slot = (MessageDigest.getInstance("SHA-256").digest(input)[0].toInt() and 255) ushr 2
            return if (slot < offset - weak.last().offset) pure.first().profile else weak.last().profile
        }

        private fun interpolate(offset: Int, knots: List<Knot>): StrengthParameters {
            val upper = knots.indexOfFirst { it.offset >= offset }
            if (upper < 0) return knots.last().profile
            val hi = knots[upper]
            if (upper == 0 || hi.offset == offset) return hi.profile
            val lo = knots[upper - 1]
            val t = (offset - lo.offset).toDouble() / (hi.offset - lo.offset)
            val a = lo.profile
            val b = hi.profile
            return StrengthParameters(
                (a.nodes * StrictMath.pow(b.nodes.toDouble() / a.nodes, t)).roundToInt(),
                (a.temperature + t * (b.temperature - a.temperature)).roundToInt(),
                (a.candidates + t * (b.candidates - a.candidates)).roundToInt())
        }
    }
}

internal data class ScoredRoot(val move: Int, val score: Int, val terminal: Boolean = false)

// Stable ordering makes ties independent of hash-map iteration and JVM implementation.
internal val rootRank = compareByDescending<ScoredRoot> { it.score }.thenBy { it.move }

internal fun chooseRoot(ranked: List<ScoredRoot>, level: StrengthParameters, seed: Int, positionKey: Long): ScoredRoot {
    val best = ranked.first()
    if (level.temperature == 0 || level.candidates == 1 || kotlin.math.abs(best.score) >= MATE_SCORE_START) return best
    val pool = ranked.take(level.candidates).takeWhile { best.score - it.score <= 300 && it.score > -MATE_SCORE_START }
    val weights = DoubleArray(pool.size) { StrictMath.exp((pool[it].score - best.score).toDouble() / level.temperature) }
    val random = Random(positionKey xor (seed.toLong() * -7046029254386353131L))
    var draw = random.nextDouble() * weights.sum()
    for (index in weights.indices) {
        draw -= weights[index]
        if (draw < 0.0) return pool[index]
    }
    return pool.last()
}
