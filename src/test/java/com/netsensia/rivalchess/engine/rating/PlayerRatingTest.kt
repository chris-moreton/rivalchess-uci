package com.netsensia.rivalchess.engine.rating

import org.junit.Assert.*
import org.junit.Test

class PlayerRatingTest {
    @Test fun firstTwentyGamesSettleFasterAndThenKDrops() {
        val p = 1000.0
        assertEquals(1032.0, PlayerRating.update(p, 1000, GameResult.WIN, 0), 0.0)
        assertEquals(968.0, PlayerRating.update(p, 1000, GameResult.LOSS, 19), 0.0)
        assertEquals(1012.0, PlayerRating.update(p, 1000, GameResult.WIN, 20), 0.0)
        assertEquals(p, PlayerRating.update(p, 1000, GameResult.DRAW, 20), 0.0)
    }

    @Test fun twoHundredPointGapAndUnderdogDraw() {
        val expected = 0.7597469266479578
        assertEquals(1200.0 + 24 * (1 - expected),
            PlayerRating.update(1200.0, 1000, GameResult.WIN, 30), 1e-10)
        val draw = PlayerRating.update(1000.0, 1200, GameResult.DRAW, 30)
        assertEquals(1000.0 + 24 * (expected - 0.5), draw, 1e-10)
        assertTrue(draw > 1000.0)
    }

    @Test fun nextOpponentRoundsOnceAndClampsAfterApplyingOffset() {
        assertEquals(600, PlayerRating.opponentElo(PlayerRating.START.toDouble()))
        assertEquals(1251, PlayerRating.opponentElo(1200.5, 50))
        assertEquals(400, PlayerRating.opponentElo(410.0, -150))
        assertEquals(2800, PlayerRating.opponentElo(2800.0, 200))
    }

    @Test fun rejectsInvalidInputs() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY)) {
            assertTrue(runCatching { PlayerRating.update(bad, 600, GameResult.DRAW, 4) }.isFailure)
            assertTrue(runCatching { PlayerRating.opponentElo(bad) }.isFailure)
        }
        assertTrue(runCatching { PlayerRating.update(600.0, 600, GameResult.WIN, -1) }.isFailure)
    }
}
