package com.netsensia.rivalchess.uci

import com.netsensia.rivalchess.config.*
import com.netsensia.rivalchess.consts.FEN_START_POS
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.util.getEngineMoveFromSimpleAlgebraic
import com.netsensia.rivalchess.exception.IllegalFenException
import com.netsensia.rivalchess.engine.search.Search
import com.netsensia.rivalchess.engine.search.StrengthParameters
import com.netsensia.rivalchess.engine.type.EngineMove
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.model.Colour
import com.netsensia.rivalchess.model.util.BoardUtils.getLegalMoves
import com.netsensia.rivalchess.util.getSimpleAlgebraicMoveFromCompactMove
import java.io.PrintStream
import java.util.Locale

@OptIn(ExperimentalUnsignedTypes::class)
open class UCIController(private val search: Search, private val timeMultiple: Int, private val out: PrintStream) : Runnable {
    private var debugging = false
    private var chess960 = false
    private var ponder = false
    private var multiPV = 1
    private var analyse = false
    private var wdl = false
    private var overhead = 50
    private var done = false
    private val verifier by lazy { EngineBoard(initialHashMB = 1) }
    private val moveBuffer = IntArray(MAX_LEGAL_MOVES)

    private val commands = setOf("uci", "isready", "debug", "register", "ucinewgame", "position",
        "setoption", "go", "stop", "ponderhit", "quit", "bench")
    private val numbers = setOf("wtime", "btime", "winc", "binc", "movestogo", "depth", "nodes", "mate", "movetime")
    private val moveToken = Regex("[a-h][1-8][a-h][1-8][qrbn]?")
    private fun diagnostic(s: String) { if (debugging) out.println("info string $s") }
    private fun error(s: String) = out.println("info string $s")
    override fun run() {
        try {
            val reader = System.`in`.bufferedReader()
            while (!done) processUCICommand(reader.readLine() ?: break)
        } finally {
            waitForSearchToComplete()
            search.quit()
        }
    }

    open fun processUCICommand(s: String) {
        val words = s.trim().split(Regex("\\s+"))
        val i = words.indexOfFirst { it in commands }
        if (i < 0) return
        val args = words.drop(i + 1)
        when (words[i]) {
            "uci" -> identify()
            "isready" -> out.println("readyok")
            "register" -> diagnostic("registration is unnecessary")
            "debug" -> {
                if (args.firstOrNull() in listOf("on", "off")) debugging = args.first() == "on"
                diagnostic("debug on")
            }
            "position" -> position(args)
            "go" -> go(args)
            "ponderhit" -> search.uciPonderHit()
            "stop" -> waitForSearchToComplete()
            "quit" -> { waitForSearchToComplete(); done = true; search.quit() }
            "ucinewgame" -> { waitForSearchToComplete(); search.newGame() }
            "bench" -> { waitForSearchToComplete(); EngineDiagnostics.bench(out, search.network) }
            "setoption" -> option(args)
        }
    }

    open fun waitForSearchToComplete() { search.stopAndWait() }

    private fun identify() {
        out.println("id name Rival (build ${BuildInfo.BUILD.value})")
        out.println("id author Chris Moreton")
        for (option in listOf("Hash type spin default $DEFAULT_HASHTABLE_SIZE_MB min 1 max 256", "Clear Hash type button",
            "OwnBook type check default true", "Ponder type check default false", "MultiPV type spin default 1 min 1 max 32",
            "UCI_Chess960 type check default false", "UCI_AnalyseMode type check default false", "UCI_ShowWDL type check default false",
            "UCI_Opponent type string default <empty>", "UCI_EngineAbout type string default Rival Chess by Chris Moreton",
            "Move Overhead type spin default 50 min 0 max 5000", "UCI_LimitStrength type check default false",
            "UCI_Elo type spin default ${StrengthParameters.DEFAULT_ELO} min ${StrengthParameters.MIN_ELO} max ${StrengthParameters.MAX_ELO}",
            "Rival_LimitParams type string default auto", "Rival_LimitSeed type spin default 1 min 0 max 2147483647",
            "Rival_SeamSeed type spin default -1 min -1 max 2147483647",
            "Rival_MinMoveMs type spin default 40 min 0 max 2000")) out.println("option name $option")
        out.println("uciok")
    }

    private fun option(args: List<String>) {
        val start = args.indexOfFirst { it.equals("name", true) }
        if (start < 0) return
        val rest = args.drop(start + 1)
        val name = rest.takeWhile { !it.equals("value", true) }.joinToString(" ")
        val value = rest.dropWhile { !it.equals("value", true) }.drop(1).joinToString(" ")
        fun bool(): Boolean = when (value.lowercase(Locale.ROOT)) {
            "true" -> true
            "false" -> false
            else -> throw IllegalArgumentException()
        }
        fun spin(range: IntRange): Int = value.toInt().also { require(it in range) }
        try {
            when (name.lowercase(Locale.ROOT)) {
                "hash" -> { val mb = spin(1..256); waitForSearchToComplete(); search.setHashSizeMB(mb) }
                "clear hash" -> { waitForSearchToComplete(); search.clearHash() }
                "ownbook" -> { val use = bool(); waitForSearchToComplete(); search.useOpeningBook = use }
                "uci_chess960" -> {
                    val enable = bool()
                    if (chess960 != enable) {
                        waitForSearchToComplete()
                        search.newGame()
                        search.setFen(FEN_START_POS, enable)
                        chess960 = enable
                    }
                }
                "ponder" -> ponder = bool()
                "multipv" -> multiPV = spin(1..32)
                "uci_analysemode" -> analyse = bool()
                "uci_showwdl" -> wdl = bool()
                "move overhead" -> overhead = spin(0..5000)
                "uci_limitstrength" -> { val on = bool(); waitForSearchToComplete(); search.limitStrength = on }
                "uci_elo" -> { val elo = spin(StrengthParameters.MIN_ELO..StrengthParameters.MAX_ELO); waitForSearchToComplete(); search.strengthElo = elo }
                "rival_limitparams" -> {
                    val params = if (value.equals("auto", true)) null else {
                        val fields = value.split(",").map { it.toInt() }
                        require(fields.size == 3)
                        StrengthParameters(fields[0], fields[1], fields[2])
                    }
                    waitForSearchToComplete()
                    search.strengthOverride = params
                }
                "rival_limitseed" -> { val seed = spin(0..Int.MAX_VALUE); waitForSearchToComplete(); search.strengthSeed = seed }
                "rival_seamseed" -> { val seed = spin(-1..Int.MAX_VALUE); waitForSearchToComplete(); search.strengthSeamSeed = seed }
                "rival_minmovems" -> { val ms = spin(0..2000); waitForSearchToComplete(); search.strengthDelayMillis = ms }
                "uci_opponent", "uci_engineabout" -> Unit
                else -> diagnostic("unknown option")
            }
        } catch (_: IllegalArgumentException) { error("invalid value for $name") }
    }

    private fun legal(board: Board) = board.getLegalMoves().map { EngineMove(it).compact }
        .associateBy { getSimpleAlgebraicMoveFromCompactMove(it) }

    private fun position(args: List<String>) {
        val moveIndex = args.indexOf("moves").let { if (it < 0) args.size else it }
        val start = args.take(moveIndex).dropWhile { it != "fen" && it != "startpos" }
        try {
            val fen = when (start.firstOrNull()) {
                "startpos" -> FEN_START_POS
                "fen" -> checkedFen(start.drop(1))
                else -> throw IllegalArgumentException()
            }
            val line = args.drop(moveIndex + 1)
            verifier.setFen(fen, chess960)
            require(!verifier.isCheck(verifier.mover.opponent()))
            fun reserveHistory(board: EngineBoard) {
                val needed = line.size + MAX_TREE_DEPTH + 2
                if (needed > board.moveHistory.size) board.moveHistory = board.moveHistory.copyOf(needed)
            }
            reserveHistory(verifier)
            val moves = line.map { token ->
                require(moveToken.matches(token))
                val move = getEngineMoveFromSimpleAlgebraic(token).compact
                verifier.moveGenerator(moveBuffer).generateLegalMoves()
                var index = 0
                while (moveBuffer[index] != 0 && moveBuffer[index] != move) index++
                require(moveBuffer[index] == move && verifier.makeMove(move))
                move
            }
            waitForSearchToComplete()
            search.setFen(fen, chess960)
            reserveHistory(search.engineBoard)
            moves.forEach(search::makeMove)
        } catch (_: IllegalArgumentException) { error("invalid position") }
          catch (_: IllegalFenException) { error("invalid position") }
    }

    private fun checkedFen(f: List<String>): String {
        require(f.size == 4 || f.size == 6)
        val ranks = f[0].split('/')
        require(ranks.size == 8 && f[0].count { it == 'K' } == 1 && f[0].count { it == 'k' } == 1)
        require(ranks.all { rank -> rank.all { it in "prnbqkPRNBQK12345678" } &&
            rank.sumOf { if (it.isDigit()) it.digitToInt() else 1 } == 8 })
        require(ranks.first().none { it == 'p' || it == 'P' } && ranks.last().none { it == 'p' || it == 'P' })
        require(f[0].count { it in "KQRBNP" } <= 16 && f[0].count { it in "kqrbnp" } <= 16)
        require(f[1] in listOf("w", "b") && (chess960 || f[2] == "-" || f[2].matches(Regex("K?Q?k?q?"))))
        val diagram = ranks.map { row -> row.map { if (it.isDigit()) ".".repeat(it.digitToInt()) else it.toString() }.joinToString("") }
        if (!chess960) for (right in f[2].filter { it != '-' }) {
            val row = diagram[if (right.isUpperCase()) 7 else 0]
            val king = if (right.isUpperCase()) 'K' else 'k'
            require(row[4] == king && row[if (right.lowercaseChar() == 'k') 7 else 0] ==
                if (right.isUpperCase()) 'R' else 'r')
        }
        require(f[3] == "-" || f[3].matches(Regex(if (f[1] == "w") "[a-h]6" else "[a-h]3")))
        if (f[3] != "-") {
            val file = f[3][0] - 'a'
            val white = f[1] == "w"
            require(diagram[if (white) 2 else 5][file] == '.' &&
                diagram[if (white) 3 else 4][file] == if (white) 'p' else 'P')
        }
        if (f.size == 6) require(f[4].toInt() in 0..10000 && f[5].toInt() in 1..1000000)
        return (if (f.size == 4) f + listOf("0", "1") else f).joinToString(" ")
    }

    private fun go(args: List<String>) {
        val receivedAt = search.nanoTime()
        val values = mutableMapOf<String, Long>()
        var filter: MutableSet<String>? = null
        var i = 0
        while (i < args.size) {
            val word = args[i++]
            if (word in numbers) {
                val n = args.getOrNull(i)?.toLongOrNull()
                if (n != null) { i++; if (n >= 0) values[word] = n }
            } else if (word == "searchmoves") {
                filter = linkedSetOf()
                while (i < args.size && args[i] !in numbers && args[i] !in listOf("infinite", "ponder", "searchmoves")) {
                    val token = args[i++]
                    if (moveToken.matches(token)) filter.add(token)
                }
            }
        }
        waitForSearchToComplete()
        val allowed = filter?.let { names ->
            val root = if (chess960) search.engineBoard.legalRootMoves().associateBy { getSimpleAlgebraicMoveFromCompactMove(it) }
                else legal(Board.fromFen(search.getFen()))
            val selected = names.mapNotNull(root::get).toSet()
            if (root.isNotEmpty() && selected.isEmpty()) { error("searchmoves contains no legal root move"); return }
            selected
        }
        val depth = values["depth"]?.coerceIn(1, (MAX_SEARCH_DEPTH - 2).toLong())?.toInt() ?: (MAX_SEARCH_DEPTH - 2)
        val mate = values["mate"]?.coerceIn(1, (MAX_SEARCH_DEPTH / 2).toLong())?.toInt()
        val side = if (search.mover == Colour.WHITE) "w" else "b"
        val remaining = values["${side}time"]?.coerceAtMost(Int.MAX_VALUE.toLong())
        val moveMs = values["movetime"]?.coerceAtMost(Int.MAX_VALUE.toLong())?.times(timeMultiple.coerceAtLeast(1))
        val infinite = "infinite" in args
        val clock = if (moveMs == null && remaining != null && !infinite) {
            val increment = (values["${side}inc"] ?: 0).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val horizon = (values["movestogo"] ?: 0).coerceAtMost(50).toInt()
            ClockBudget.allocate(remaining.toInt(), increment, horizon)
        } else null
        val allowance = moveMs?.coerceAtMost(Int.MAX_VALUE.toLong()) ?: clock?.hard
        val hardMs = when {
            remaining != null && clock != null -> minOf(clock.hard, (remaining - overhead).coerceAtLeast(0))
            else -> allowance?.let { (it - overhead).coerceAtLeast(1) }
        }
        val job = UciSearchRequest(allowed, mate, multiPV, wdl, ponder, analyse, infinite, "ponder" in args,
            hardMs, if (clock != null) receivedAt else search.nanoTime(), clock)
        search.setSearchDepth(depth)
        search.setNodesToSearch(values["nodes"]?.coerceAtLeast(1) ?: Long.MAX_VALUE)
        search.setMillisToThink(if (infinite || allowance == null) MAX_SEARCH_MILLIS else allowance.coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
        search.uciRequest = job
        diagnostic("go accepted")
        search.startSearch()
    }
}
