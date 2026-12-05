package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.config.MAX_SEARCH_MILLIS
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.engine.search.Search
import com.netsensia.rivalchess.model.Board
import java.io.PrintStream

object EngineDiagnostics {
    private const val BENCH_DEPTH = 5

    @JvmStatic
    fun bench(out: PrintStream) {
        val positions = checkNotNull(javaClass.getResourceAsStream("/bench.fen"))
            .bufferedReader().use { it.readLines() }
        val search = Search(out)
        search.useOpeningBook = false
        search.setHashSizeMB(32)
        search.setSearchDepth(BENCH_DEPTH)
        search.setMillisToThink(MAX_SEARCH_MILLIS)
        var nodes = 0L
        var elapsed = 0L
        for ((index, fen) in positions.withIndex()) {
            search.newGame()
            search.setBoard(Board.fromFen(fen))
            search.currentPath.reset()
            val start = System.nanoTime()
            search.go()
            elapsed += System.nanoTime() - start
            nodes += search.nodes
            out.println("bench position ${index + 1} nodes ${search.nodes}")
        }
        val nps = (nodes * 1e9 / elapsed.coerceAtLeast(1)).toLong()
        out.println("bench depth $BENCH_DEPTH positions ${positions.size} nodes $nodes nps $nps")
    }

    @JvmStatic
    fun perft(board: EngineBoard, depth: Int): Long {
        require(depth >= 0) { "Depth must be nonnegative" }
        if (depth == 0) return 1
        var nodes = 0L
        for (move in board.moveGenerator().generateLegalMoves().moves) {
            if (move == 0) break
            if (board.makeMove(move, false, true)) {
                nodes += perft(board, depth - 1)
                board.unMakeMove(true)
            }
        }
        return nodes
    }
}
