package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.uci.UCIController
import com.netsensia.rivalchess.util.getSimpleAlgebraicMoveFromCompactMove
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalUnsignedTypes::class)
class LimitedStrengthTest {
    private fun engine(level: StrengthParameters) = Search().apply {
        setHashSizeMB(1)
        limitStrength = true
        strengthOverride = level
        strengthSeed = 142
        strengthDelayMillis = 0
    }

    @Test fun differentClocksGiveIdenticalLimitedSearchWithBookEnabled() {
        for (level in listOf(StrengthParameters(1536, 130, 8), StrengthParameters(1536, 0, 1))) {
            fun replay(step: Long): List<Any> {
                val s = engine(level)
                var now = 0L
                s.nanoTime = { now += step; now }
                s.setMillisToThink(if (step == 1L) 90000 else 25)
                s.useOpeningBook = true
                val fen = s.getFen()
                s.go()
                assertEquals(level.nodes.toLong(), s.nodes)
                assertEquals(fen, s.getFen())
                assertTrue(s.engineBoard.makeMove(s.currentMove))
                s.engineBoard.unMakeMove()
                return listOf(s.currentMove, s.currentScore, s.iterativeDeepeningDepth, s.nodes)
            }
            assertEquals(replay(1L), replay(2_000_000_000L))
        }
    }

    @Test fun aTightExplicitNodeCapAndModeSwitchRestoreTheConfiguredLimits() {
        val s = engine(StrengthParameters(512, 110, 6))
        s.setSearchDepth(20)
        s.setNodesToSearch(1)
        s.go()
        assertEquals(1L, s.nodes)
        assertTrue(s.engineBoard.makeMove(s.currentMove))
        s.engineBoard.unMakeMove()
        s.setNodesToSearch(1200)
        s.go()
        assertEquals(512L, s.nodes)
        s.limitStrength = false
        s.useOpeningBook = false
        s.setMillisToThink(3600000)
        s.go()
        assertEquals(1200L, s.nodes)
    }

    @Test fun seededGapSamplingHasBoundedSupportAndCorrectWeights() {
        val level = StrengthParameters(256, 100, 4)
        val choices = listOf(ScoredRoot(1, 210), ScoredRoot(2, 110), ScoredRoot(3, -100), ScoredRoot(4, -9998))
        val wins = (0 until 8192).map { chooseRoot(choices, level, it, 12345L).move }
        assertTrue(wins.all { it == 1 || it == 2 })
        // Best probability is 1 / (1 + exp(-1)).
        assertTrue(wins.count { it == 1 } / wins.size.toDouble() in 0.70..0.76)
        assertEquals(choices[0], chooseRoot(choices, level.copy(candidates = 1), 421, 12345L))
        assertEquals(choices[0], chooseRoot(choices, level.copy(temperature = 0), 421, 12345L))
        assertEquals(chooseRoot(choices, level, 421, 88), chooseRoot(choices, level, 421, 88))
    }

    @Test fun mateAndHangingQueenAtFloorAndUpperRung() {
        val levels = listOf(StrengthParameters(256, 220, 12), StrengthParameters(1536, 90, 6),
            StrengthParameters(8192, 0, 1))
        for (params in levels) {
            val s = engine(params)
            for (seed in listOf(1, 75, 8142)) {
                s.strengthSeed = seed
                s.newGame()
                s.setBoard(Board.fromFen("7k/5Q2/6K1/8/8/8/8/8 w - - 0 1"))
                s.go()
                assertTrue(s.engineBoard.makeMove(s.currentMove))
                assertTrue(s.engineBoard.isCheck(s.mover) && s.engineBoard.isGameOver())
                s.engineBoard.unMakeMove()
                s.newGame()
                s.setBoard(Board.fromFen("7k/8/8/8/8/8/q7/R5K1 w - - 0 1"))
                s.go()
                assertEquals("a1a2", getSimpleAlgebraicMoveFromCompactMove(s.currentMove))
            }
        }
    }

    @Test fun terminalPositionAndForcedMove() {
        val s = engine(StrengthParameters(256, 220, 12))
        s.setBoard(Board.fromFen("7k/6Q1/5K2/8/8/8/8/8 b - - 0 1"))
        s.go()
        assertEquals(0, s.currentMove)
        assertEquals(-10000, s.currentScore)
        s.setBoard(Board.fromFen("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1"))
        s.go()
        assertEquals(0, s.currentMove)
        assertEquals(0, s.currentScore)
        s.setBoard(Board.fromFen("7k/7R/8/8/8/8/8/K7 b - - 0 1"))
        s.go()
        assertTrue(s.engineBoard.makeMove(s.currentMove))
        s.engineBoard.unMakeMove()
    }

    @Test fun rawUciValidationAndRestoringAutomaticElo() {
        val s = engine(StrengthParameters(256, 50, 5))
        val bytes = ByteArrayOutputStream()
        val uci = UCIController(s, 1, PrintStream(bytes))
        uci.processUCICommand("uci")
        assertTrue(bytes.toString().contains("option name UCI_LimitStrength type check default false"))
        uci.processUCICommand("setoption name Rival_LimitParams value 4096,50,3")
        assertEquals(StrengthParameters(4096, 50, 3), s.strengthOverride)
        for (bad in listOf("255,50,3", "4096,-1,3", "4096,50,33", "oops"))
            uci.processUCICommand("setoption name Rival_LimitParams value " + bad)
        assertEquals(4, bytes.toString().lines().count { it.contains("invalid value") })
        assertEquals(StrengthParameters(4096, 50, 3), s.strengthOverride)
        uci.processUCICommand("setoption name Rival_LimitParams value auto")
        assertNull(s.strengthOverride)
        uci.processUCICommand("setoption name UCI_Elo value 900")
        assertEquals(900, s.strengthElo)
        uci.processUCICommand("setoption name UCI_LimitStrength value false")
        assertFalse(s.limitStrength)
    }

    @Test fun calibratedKnotsAndInterpolationRespectBothSearchModes() {
        val levels = mapOf(
            400 to StrengthParameters(261, 218, 12), 553 to StrengthParameters(384, 180, 10),
            600 to StrengthParameters(450, 168, 9), 704 to StrengthParameters(640, 140, 8),
            800 to StrengthParameters(926, 109, 7), 826 to StrengthParameters(1024, 100, 7),
            1000 to StrengthParameters(1830, 79, 6), 1015 to StrengthParameters(2048, 75, 6),
            1080 to StrengthParameters(2538, 67, 5), 1136 to StrengthParameters(3174, 59, 5),
            1200 to StrengthParameters(256, 0, 1), 1400 to StrengthParameters(512, 0, 1),
            1591 to StrengthParameters(1024, 0, 1), 1600 to StrengthParameters(1065, 0, 1),
            2800 to StrengthParameters(97293, 0, 1))
        for ((elo, expected) in levels)
            assertEquals(expected, StrengthParameters.forEvaluator(elo, 0, h64 = false))
        val h64 = mapOf(796 to StrengthParameters(1024, 100, 7), 938 to StrengthParameters(1830, 79, 6),
            948 to StrengthParameters(2048, 75, 6), 968 to StrengthParameters(2155, 73, 6),
            1000 to StrengthParameters(2339, 70, 5), 1032 to StrengthParameters(2538, 67, 5))
        for ((elo, expected) in h64) assertEquals(expected, StrengthParameters.forElo(elo))
        for (elo in (400..704) + (1136..2800)) {
            for (seed in listOf(0, 2))
                assertEquals(StrengthParameters.forEvaluator(elo, seed, h64 = false), StrengthParameters.forElo(elo, seed))
        }
        for (band in listOf(400..1136, 1200..2800)) {
            val profiles = band.map { StrengthParameters.forElo(it) }
            assertTrue(profiles.zipWithNext().all { (a,b) ->
                a.nodes <= b.nodes && a.temperature >= b.temperature && a.candidates >= b.candidates })
        }
    }

    @Test fun seamDrawIsNestedAndMatchesTheReferencePerGameSelector() {
        val weak = StrengthParameters(3174, 59, 5)
        val pure = StrengthParameters(256, 0, 1)
        // First six SHA-256 bits from the independent report-22 selector.
        for ((seed, slot) in listOf(0 to 37, 2 to 16, 8 to 7, 9 to 1, 6 to 55)) {
            for (elo in 1136..1200) {
                val expected = if (elo - 1136 > slot) pure else weak
                assertEquals(expected, StrengthParameters.forElo(elo, seed))
            }
        }
    }

    @Test fun automaticGameKeepsItsProfileAndExplicitSelectorReplaysAcrossGames() {
        val s = engine(StrengthParameters(256, 0, 1))
        s.strengthOverride = null
        s.strengthElo = 1168
        fun nodes(): Long {
            s.go()
            return s.nodes
        }
        val original = nodes()
        assertTrue(original in setOf(256L, 3174L))
        s.strengthSeed = 908
        assertEquals(original, nodes())
        for (seed in listOf(2, 0)) {
            s.strengthSeamSeed = seed
            val expected = if (seed == 2) 256L else 3174L
            assertEquals(expected, nodes())
            s.strengthSeamSeed = -1
            assertEquals(original, nodes())
        }
        s.strengthSeamSeed = 2
        s.newGame()
        assertEquals(256L, nodes())
    }

    @Test fun presentationWaitCanBeStoppedWithoutRepeatingTheMove() {
        val s = engine(StrengthParameters(256, 120, 6))
        s.strengthDelayMillis = 2000
        val worker = Thread(s).apply { isDaemon = true; start() }
        try {
            s.startSearch()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (worker.state != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.sleep(2)
            assertEquals(Thread.State.TIMED_WAITING, worker.state)
            val begin = System.nanoTime()
            s.stopAndWait()
            assertTrue(System.nanoTime() - begin < TimeUnit.SECONDS.toNanos(1))
            assertFalse(s.isSearching)
            assertTrue(s.engineBoard.makeMove(s.currentMove))
            s.engineBoard.unMakeMove()
        } finally {
            s.quit()
            worker.join(2000)
        }
    }
}
