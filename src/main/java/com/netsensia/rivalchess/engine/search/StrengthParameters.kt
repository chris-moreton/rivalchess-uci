package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.config.MATE_SCORE_START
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

        /** Continuous pre-calibration controls. The Mac ladder will supply the fitted mapping. */
        @JvmStatic fun forElo(elo: Int): StrengthParameters {
            require(elo in MIN_ELO..MAX_ELO)
            val fraction = (elo - MIN_ELO).toDouble() / (MAX_ELO - MIN_ELO)
            val noise = (1.0 - 1.5 * fraction).coerceAtLeast(0.0)
            return StrengthParameters((256 * StrictMath.pow(1024.0, fraction)).roundToInt(),
                (220 * noise * noise).roundToInt(), 1 + (11 * noise).roundToInt())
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
