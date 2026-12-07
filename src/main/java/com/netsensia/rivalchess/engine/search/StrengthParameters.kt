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

        private data class Knot(val elo: Int, val profile: StrengthParameters)
        private fun knot(elo: Int, nodes: Int, temperature: Int = 0, candidates: Int = 1) =
            Knot(elo, StrengthParameters(nodes, temperature, candidates))

        // Public Rival Elo, anchored against Stockfish 18 at 1400–1600 (NET-2092).
        // The two outer knots bracket the supported 400–2800 interval for interpolation.
        // Both evaluators use the same measured noisy profiles. H64 reaches four of them earlier.
        private fun weakCurve(at1024: Int, at1830: Int, at2048: Int, at2538: Int) = listOf(knot(392, 256, 220, 12), knot(553, 384, 180, 10),
            knot(704, 640, 140, 8), knot(at1024, 1024, 100, 7), knot(at1830, 1830, 79, 6),
            knot(at2048, 2048, 75, 6), knot(at2538, 2538, 67, 5), knot(1136, 3174, 59, 5))
        private val handwrittenWeak = weakCurve(826, 1000, 1015, 1080)
        private val h64Weak = weakCurve(796, 938, 948, 1032)
        private val pure = listOf(knot(1200, 256), knot(1400, 512), knot(1591, 1024),
            knot(1749, 2048), knot(1936, 4096), knot(2121, 8192), knot(2302, 16384),
            knot(2498, 32768), knot(2682, 65536), knot(2889, 131072))

        /** Resolve a level for a game. The selector seed is independent of the move-error seed.
         * The one-argument form uses seed zero for a reproducible profile preview. */
        @JvmStatic @JvmOverloads fun forElo(elo: Int, selectorSeed: Int = 0): StrengthParameters =
            forEvaluator(elo, selectorSeed, h64 = true)

        internal fun forEvaluator(elo: Int, selectorSeed: Int, h64: Boolean): StrengthParameters {
            require(elo in MIN_ELO..MAX_ELO)
            require(selectorSeed >= 0)
            val weak = if (h64) h64Weak else handwrittenWeak
            if (elo <= weak.last().elo) return interpolate(elo, weak)
            if (elo >= pure.first().elo) return interpolate(elo, pure)

            // The 64-point seam uses the high six bits of report 22's unsigned SHA-256 draw.
            val input = "NET-2092/22/seam/$selectorSeed".toByteArray(Charsets.US_ASCII)
            val slot = (MessageDigest.getInstance("SHA-256").digest(input)[0].toInt() and 255) ushr 2
            return if (slot < elo - weak.last().elo) pure.first().profile else weak.last().profile
        }

        private fun interpolate(elo: Int, knots: List<Knot>): StrengthParameters {
            val upper = knots.indexOfFirst { it.elo >= elo }
            if (upper < 0) return knots.last().profile
            val hi = knots[upper]
            if (upper == 0 || hi.elo == elo) return hi.profile
            val lo = knots[upper - 1]
            val t = (elo - lo.elo).toDouble() / (hi.elo - lo.elo)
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
