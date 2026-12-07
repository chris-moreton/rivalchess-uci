package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.config.DEFAULT_HASHTABLE_SIZE_MB
import com.netsensia.rivalchess.config.MAX_SEARCH_MILLIS
import com.netsensia.rivalchess.engine.eval.NnueNetwork
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.engine.search.Search
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.consts.FEN_START_POS
import java.io.OutputStream
import java.io.PrintStream

object EngineDiagnostics {
    private const val BENCH_DEPTH = 5

    /** Exercise the first search and its final UCI line before the GUI starts the clock.
     * The disposable worker has its own board, history and 1 MiB hash and starts no thread. */
    @JvmStatic
    @JvmOverloads
    fun prepareUci(network: NnueNetwork? = NnueNetwork.bundled) {
        val sink = object : OutputStream() {
            override fun write(b: Int) {}
            override fun write(b: ByteArray, off: Int, len: Int) {}
        }
        PrintStream(sink).use { silent ->
            val warm = Search(silent, Board.fromFen(FEN_START_POS), initialHashMB = 1, network = network)
            warm.isUciMode = true
            warm.useOpeningBook = false
            if (network == null) {
                warm.setSearchDepth(4)
                warm.setNodesToSearch(1024)
                warm.setMillisToThink(MAX_SEARCH_MILLIS)
                warm.go()
                return
            }
            // Exercise NNUE deltas, the timed request, and final legal PV before readyok.
            // The node cap bounds each pass. The controller queues work on this disposable
            // search and go() services it synchronously without touching the live worker.
            val controller = UCIController(warm, 1, silent)
            for (position in listOf("position startpos moves e2e4 e7e5 g1f3",
                    "position fen r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1")) {
                controller.processUCICommand(position)
                controller.processUCICommand("go depth 10 nodes 16384 movetime 10000")
                warm.go()
            }
        }
    }

    @JvmStatic
    @JvmOverloads
    fun bench(out: PrintStream, network: NnueNetwork? = NnueNetwork.bundled) {
        val positions = checkNotNull(javaClass.getResourceAsStream("/bench.fen"))
            .bufferedReader().use { it.readLines() }
        val search = Search(out, Board.fromFen(FEN_START_POS), DEFAULT_HASHTABLE_SIZE_MB, network)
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
