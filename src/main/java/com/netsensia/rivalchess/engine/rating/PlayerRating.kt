package com.netsensia.rivalchess.engine.rating

import com.netsensia.rivalchess.engine.search.StrengthParameters
import kotlin.math.roundToInt

enum class GameResult(val points: Double) { LOSS(0.0), DRAW(0.5), WIN(1.0) }

/** Ratings belong to the app's player pool. Keep the unrounded result between games. */
object PlayerRating {
    const val START = 600
    const val PLACEMENT_GAMES = 20

    @JvmStatic fun update(player: Double, opponent: Int, result: GameResult, gamesAlreadyRated: Int): Double {
        require(player.isFinite() && gamesAlreadyRated >= 0)
        val expected = 1.0 / (1.0 + StrictMath.pow(10.0, (opponent - player) / 400.0))
        val k = if (gamesAlreadyRated < PLACEMENT_GAMES) 64 else 24
        return player + k * (result.points - expected)
    }

    @JvmStatic @JvmOverloads fun opponentElo(player: Double, offset: Int = 0): Int {
        require(player.isFinite())
        return (player + offset).roundToInt().coerceIn(StrengthParameters.MIN_ELO, StrengthParameters.MAX_ELO)
    }
}
