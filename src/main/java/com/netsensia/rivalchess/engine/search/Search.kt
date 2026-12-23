package com.netsensia.rivalchess.engine.search

import com.netsensia.rivalchess.book.PolyglotBook
import com.netsensia.rivalchess.config.*
import com.netsensia.rivalchess.config.Uci
import com.netsensia.rivalchess.consts.*
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.engine.eval.NnueNetwork
import com.netsensia.rivalchess.engine.eval.Attacks
import com.netsensia.rivalchess.engine.eval.evaluate
import com.netsensia.rivalchess.engine.eval.materialDifferenceEval
import com.netsensia.rivalchess.engine.eval.pieceValue
import com.netsensia.rivalchess.engine.eval.see.SeeBoard
import com.netsensia.rivalchess.engine.eval.see.StaticExchangeEvaluator
import com.netsensia.rivalchess.engine.eval.yCoordOfSquare
import com.netsensia.rivalchess.engine.hash.TranspositionTable
import com.netsensia.rivalchess.engine.type.EngineMove
import com.netsensia.rivalchess.enums.SearchState
import com.netsensia.rivalchess.model.Board
import com.netsensia.rivalchess.model.Colour
import com.netsensia.rivalchess.uci.UciSearchRequest
import com.netsensia.rivalchess.uci.UciSearchInfo
import com.netsensia.rivalchess.util.getSimpleAlgebraicMoveFromCompactMove
import com.netsensia.rivalchess.model.util.FenUtils.getBoardModel
import com.netsensia.rivalchess.openings.OpeningLibrary
import java.io.PrintStream
import java.util.*
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@kotlin.ExperimentalUnsignedTypes
class Search(printStream: PrintStream, board: Board, initialHashMB: Int, val network: NnueNetwork?) : Runnable {
    @JvmOverloads constructor(printStream: PrintStream = System.out, board: Board = getBoardModel(FEN_START_POS),
            initialHashMB: Int = DEFAULT_HASHTABLE_SIZE_MB) : this(printStream, board, initialHashMB, NnueNetwork.bundled)


    private val printStream: PrintStream
    private val evalAttacks = Attacks()
    val staticExchangeEvaluator = StaticExchangeEvaluator(SeeBoard())

    private val pickers = Array(MAX_TREE_DEPTH) { FullMovePicker() }
    private var rootMove = 0
    val mateKiller = IntArray(MAX_TREE_DEPTH)
    val killerMoves: Array<IntArray>
    val butterfly = Array(2) { IntArray(64 * 64) }
    // Attacker (including colour), destination, and the captured piece type.
    // Current piece colour follows from the previous piece colour and distance.
    // 768 previous contexts x 384 current moves, two bytes per entry.
    private val continuations = Array(1) { ShortArray(12 * 64 * 6 * 64) }
    private val counterMoves = IntArray(12 * 64)
    val captureHistory = IntArray(12 * 64 * 6)
    private val searchedCaptures = Array(MAX_TREE_DEPTH) { IntArray(MAX_LEGAL_MOVES) }
    private val searchedQuiets = Array(MAX_TREE_DEPTH) { IntArray(MAX_LEGAL_MOVES) }
    val orderedMoves: Array<IntArray>
    internal val evalAtPly = IntArray(MAX_TREE_DEPTH) { TranspositionTable.NO_EVAL }
    private val terminalMoves = IntArray(MAX_LEGAL_MOVES)
    private val searchPath: Array<SearchPath>

    var depthZeroMoveScores = IntArray(MAX_LEGAL_MOVES)

    @Volatile var engineState: SearchState
        private set
    private val workerLock = ReentrantLock()
    private val stateChanged = workerLock.newCondition()
    private var quit = false
    var nodes = 0L

    private var millisToThink = 0
    private var nodesToSearch = Long.MAX_VALUE
    private var activeNodeLimit = Long.MAX_VALUE
    private var searchUsesClock = true
    @Volatile private var stopRequested = false

    @Volatile var limitStrength = false
    @Volatile var strengthElo = StrengthParameters.DEFAULT_ELO
        set(value) { require(value in StrengthParameters.MIN_ELO..StrengthParameters.MAX_ELO); field = value }
    @Volatile var strengthOverride: StrengthParameters? = null
    @Volatile var strengthSeed = 1
    // Sample once per game, including the first game in clients that omit ucinewgame.
    private val seamRandom = Random()
    @Volatile private var gameSeamSeed = seamRandom.nextInt(Int.MAX_VALUE)
    @Volatile var strengthSeamSeed = -1
        set(value) { require(value >= -1); field = value }
    private fun limitedLevel(): StrengthParameters {
        val seed = strengthSeamSeed
        return strengthOverride ?: StrengthParameters.forEvaluator(
            strengthElo, if (seed >= 0) seed else gameSeamSeed, h64 = network?.width == 64)
    }
    @Volatile var strengthDelayMillis = 40
        set(value) { require(value in 0..2000); field = value }

    @Volatile @JvmField
    var abortingSearch = true
    internal var nanoTime: () -> Long = System::nanoTime
    private var searchStartTime: Long = -1
    private var searchTargetEndTime: Long = 0
    private var searchEndTime: Long = 0
    private var lastInfoMillis = 0L
    private var configuredDepth: Int? = null
    private val finalDepthToSearch: Int
        get() = configuredDepth ?: if (searchUsesClock) 1 else MAX_SEARCH_DEPTH - 2
    var iterativeDeepeningDepth = 1

    var currentDepthZeroMove = 0
    var currentDepthZeroMoveNumber = 0
    var currentPath: SearchPath
    var isUciMode = false
    @get:JvmSynthetic @set:JvmSynthetic internal var uciRequest: UciSearchRequest? = null
    @JvmSynthetic internal fun uciPonderHit() = workerLock.withLock {
        if (isSearching) uciRequest?.hit(nanoTime())
        stateChanged.signalAll()
    }


    val engineBoard = EngineBoard(board, initialHashMB, network)

    var useOpeningBook = USE_INTERNAL_OPENING_BOOK
        set(useOpeningBook) {
            field = USE_INTERNAL_OPENING_BOOK && useOpeningBook
        }

    var randomSeed: Int = Random().nextInt()

    /** A Polyglot book used instead of the built-in one while [useOpeningBook] is on; null for the built-in book. */
    @Volatile var polyglotBook: PolyglotBook? = null
    private val polyglotRandom = Random()

    constructor(board: Board) : this(System.out, board)

    init {
        this.printStream = printStream
        currentPath = SearchPath()
        engineState = SearchState.READY
        searchPath = Array(MAX_TREE_DEPTH) { SearchPath() }
        killerMoves = Array(MAX_TREE_DEPTH) { IntArray(2) }
        for (i in 0 until MAX_TREE_DEPTH) killerMoves[i] = IntArray(2)
        orderedMoves = Array(MAX_TREE_DEPTH) { IntArray(MAX_LEGAL_MOVES) }
    }

    fun go() {
        initSearchVariables()
        val request = uciRequest
        if (request?.mate != null) {
            if (limitStrength) activeNodeLimit = minOf(activeNodeLimit,
                limitedLevel().nodes.toLong())
            analyseRoot(request, request.mate)
            setSearchComplete()
            return
        }
        if (limitStrength && request?.analysis != true) {
            val level = limitedLevel()
            activeNodeLimit = minOf(activeNodeLimit, level.nodes.toLong())
            searchUsesClock = false
            if (request != null && request.variations > 1) analyseRoot(request, null, level)
            else limitedRootSearch(level, strengthSeed)
            waitForPresentation(strengthDelayMillis)
            setSearchComplete()
            return
        }
        if (request != null && request.variations > 1) {
            analyseRoot(request)
            setSearchComplete()
            return
        }
        if (isBookMoveAvailable()) return
        if (!engineBoard.isCheck(mover)) evalAtPly[0] = staticEvaluation(engineBoard.boardHashObject.probe(engineBoard))
        determineDrawnPositionsAndGenerateDepthZeroMoves()

        iterativeDeepening(1, Window(-Int.MAX_VALUE, Int.MAX_VALUE))

        setSearchComplete()
    }

    private fun limitedRootSearch(level: StrengthParameters, seed: Int) {
        iterativeDeepeningDepth = 0
        if (!engineBoard.isCheck(mover)) evalAtPly[0] = staticEvaluation(engineBoard.boardHashObject.probe(engineBoard))
        determineDrawnPositionsAndGenerateDepthZeroMoves()
        val initial = mutableListOf<ScoredRoot>()
        for (packed in orderedMoves[0]) {
            if (packed == 0) break
            val move = moveNoScore(packed)
            if (!engineBoard.makeMove(move)) continue
            try {
                // Establish a legal reply even for an immediate stop or an explicit one-node go.
                if (currentPath.height == 0) currentPath.withMoveAndScore(move, 0)
                if (enterNode()) break
                val check = engineBoard.isCheck(mover)
                val noReplies = engineBoard.isGameOver(terminalMoves)
                val drawn = isDraw()
                val score = when {
                    noReplies && check -> VALUE_MATE - 1
                    noReplies || drawn -> 0
                    else -> {
                        val destination = engineBoard.moveHistory[engineBoard.numMovesMade - 1]!!.castle960?.kingTo ?: toSquare(move)
                        -evaluatePosition() + staticExchangeEvaluator.quietSeeAfterMove(engineBoard, destination)
                    }
                }
                initial.add(ScoredRoot(move, score, noReplies || drawn))
            } finally {
                engineBoard.unMakeMove()
            }
        }
        if (initial.isEmpty()) {
            if (currentPath.height == 0) currentPath.score = if (engineBoard.isCheck(mover)) -VALUE_MATE else 0
            return
        }
        var ranked = initial.sortedWith(rootRank)
        currentPath.withMoveAndScore(ranked.first().move, ranked.first().score)
        if (ranked.size == 1 || ranked.first().score == VALUE_MATE - 1 || ranked.all { it.terminal } || abortingSearch) return
        if (level.temperature == 0 || level.candidates == 1) {
            iterativeDeepening(1, Window(-Int.MAX_VALUE, Int.MAX_VALUE))
            return
        }

        // A scout fail-low is a bound. Rank full-window child searches from one completed
        // iteration only, discarding the entire partial iteration when the budget expires.
        var completedDepth = 0
        for (depth in 1..finalDepthToSearch) {
            iterativeDeepeningDepth = depth
            val next = ArrayList<ScoredRoot>(ranked.size)
            for (candidate in ranked) {
                if (candidate.terminal) {
                    next.add(candidate)
                    continue
                }
                check(engineBoard.makeMove(candidate.move))
                try {
                    val inCheck = engineBoard.isCheck(mover)
                    val path = search(depth - 1, 1, -VALUE_MATE, VALUE_MATE, checkExtension(inCheck), inCheck)
                    if (abortingSearch) break
                    next.add(ScoredRoot(candidate.move, adjustedMateScore(-path.score)))
                } finally {
                    engineBoard.unMakeMove()
                }
            }
            if (next.size != ranked.size) break
            ranked = next.sortedWith(rootRank)
            completedDepth = depth
            if (ranked.first().score >= MATE_SCORE_START || ranked.all { it.terminal }) break
        }
        val choice = chooseRoot(ranked, level, seed, engineBoard.boardHashObject.key(engineBoard))
        currentPath.withMoveAndScore(choice.move, choice.score)
        iterativeDeepeningDepth = completedDepth
        uciRequest?.let {
            it.completedDepth = completedDepth
            it.completedMove = choice.move
            it.completedScore = choice.score
        }
    }

    /** Rank comparable full-window root children. Publish only whole iterations; stop cannot
     * mix a partially searched depth with results from the preceding iteration. */
    private fun analyseRoot(job: UciSearchRequest, mateMoves: Int? = null, level: StrengthParameters? = null) {
        iterativeDeepeningDepth = 0
        if (!engineBoard.isCheck(mover)) evalAtPly[0] = staticEvaluation(engineBoard.boardHashObject.probe(engineBoard))
        determineDrawnPositionsAndGenerateDepthZeroMoves()
        var moves = moveSequence(orderedMoves[0]).map { moveNoScore(it) }.toList()
        val lastDepth = minOf(finalDepthToSearch, mateMoves?.let { it * 2 - 1 } ?: finalDepthToSearch)
        for (depth in 1..lastDepth step (if (mateMoves == null) 1 else 2)) {
            iterativeDeepeningDepth = depth
            val paths = mutableListOf<SearchPath>()
            for (move in moves) {
                if (abortingSearch) break
                if (!engineBoard.makeMove(move)) continue
                try {
                    if (currentPath.move[0] == 0) currentPath.withPath(move).withScore(0)
                    updateCurrentDepthZeroMove(move, paths.size + 1)
                    val checked = engineBoard.isCheck(mover)
                    val child = if (mateMoves != null) solveForMateSearcher(engineBoard, 1, depth) else
                        search(depth - 1, 1, -VALUE_MATE, VALUE_MATE, checkExtension(checked), checked)
                    if (abortingSearch) break
                    val pv = SearchPath()
                    pv.setPath(move, child)
                    pv.score = adjustedMateScore(-child.score)
                    paths.add(pv)
                } finally {
                    engineBoard.unMakeMove()
                }
            }
            if (abortingSearch || paths.isEmpty()) break
            val ranked = paths.sortedWith(compareByDescending<SearchPath> { it.score }.thenBy { it.move[0] })
            job.lines = ranked
            val choice = if (level == null) ranked.first() else {
                val picked = chooseRoot(ranked.map { ScoredRoot(it.move[0], it.score) }, level, strengthSeed,
                    engineBoard.boardHashObject.key(engineBoard))
                ranked.first { it.move[0] == picked.move }
            }
            currentPath.setPath(choice)
            val softStop = job.finishIteration(depth, currentMove, currentPath.score, searchUsesClock, nanoTime)
            if (searchDuration - lastInfoMillis >= Uci.UCI_TIMER_INTERVAL_MILLIS.value) {
                UciSearchInfo.publish(this, printStream, false)
                lastInfoMillis = searchDuration
            }
            if (softStop || ranked.first().score > MATE_SCORE_START) break
            moves = ranked.map { it.move[0] }
        }
        iterativeDeepeningDepth = job.completedDepth
    }

    private fun waitForPresentation(millis: Int) {
        if (millis == 0) return
        val remaining = millis * 1_000_000L - (nanoTime() - searchStartTime)
        workerLock.withLock {
            var left = remaining
            while (left > 0 && !quit && !stopRequested) left = stateChanged.awaitNanos(left)
        }
    }

    private fun iterativeDeepening(depth: Int, aspirationWindow: Window) {
        iterativeDeepeningDepth = depth
        val newWindow = aspirationSearch(depth, aspirationWindow.low, aspirationWindow.high, 1)
        val softStop = !abortingSearch && uciRequest?.finishIteration(
            depth, currentMove, currentPath.score, searchUsesClock, nanoTime) == true
        reorderDepthZeroMoves()
        if (isUciMode && !abortingSearch && searchDuration - lastInfoMillis >= Uci.UCI_TIMER_INTERVAL_MILLIS.value) {
            UciSearchInfo.publish(this, printStream, false)
            lastInfoMillis = searchDuration
        }
        if (softStop) return
        if (!abortingSearch && currentPath.score >= MATE_SCORE_START) {
            val matePath = solveForMate(engineBoard, VALUE_MATE - currentPath.score)
            if (matePath != null) currentPath.setPath(matePath)
        }
        else if (!abortingSearch && depth < finalDepthToSearch) iterativeDeepening(depth + 1, newWindow)

    }

    private fun aspirationSearch(depth: Int, low: Int, high: Int, attempt: Int): Window {
        val path = searchZero(depth, low, high)

        val newLow = if (path.score <= low) low - widenAspiration(attempt) else low
        val newHigh = if (path.score >= high) high + widenAspiration(attempt) else high
        if (!abortingSearch && (newLow != low || newHigh != high)) {
            if (isUciMode) UciSearchInfo.bound(this, printStream, path, if (newLow != low) "upperbound" else "lowerbound")
            return aspirationSearch(depth, newLow, newHigh, attempt + 1)
        }

        if (!abortingSearch) currentPath.setPath(path)
        return Window(currentPath.score - ASPIRATION_RADIUS, currentPath.score + ASPIRATION_RADIUS)

    }

    private fun searchZero(depth: Int, low: Int, high: Int): SearchPath {
        if (enterNode()) return SearchPath()
        var myLow = low
        var numMoves = 0
        var hashEntryType = UPPER
        var bestMoveForHash = 0
        var numLegalMoves = 0
        var useScoutSearch = false
        val bestPath = searchPath[0].reset()

        if (abortingSearch) return SearchPath()

        moveSequence(orderedMoves[0]).forEach {
            val move = moveNoScore(it)

            depthZeroMoveScores[numMoves] = -Int.MAX_VALUE

            if (engineBoard.makeMove(move)) {

                updateCurrentDepthZeroMove(move, ++numLegalMoves)

                val isCheck = engineBoard.isCheck(mover)
                val extensions = checkExtension(isCheck)
                val newPath = scoutSearch(useScoutSearch, depth, 1, myLow, high, extensions, isCheck).also { path ->
                    path.score = adjustedMateScore(-path.score)
                }

                if (abortingSearch) {
                    engineBoard.unMakeMove()
                    return SearchPath()
                }

                if (newPath.score >= high) {
                    engineBoard.unMakeMove()
                    if (uciRequest?.moves == null) engineBoard.boardHashObject.storeHashMove(move, engineBoard, newPath.score, LOWER, depth)
                    depthZeroMoveScores[numMoves] = newPath.score
                    return bestPath.withMoveAndScore(move, newPath.score)
                }

                if (newPath.score > bestPath.score) {
                    bestPath.setPath(move, newPath)
                    if (newPath.score > myLow) {
                        hashEntryType = EXACT
                        bestMoveForHash = move
                        myLow = newPath.score
                        useScoutSearch = useScoutSearch(depth, extensions)
                        currentPath.setPath(bestPath)
                        uciRequest?.let {
                            it.boundMove = move
                            it.boundScore = newPath.score
                            it.boundDepth = depth
                        }
                    }
                }
                depthZeroMoveScores[numMoves] = newPath.score

                engineBoard.unMakeMove()

            }
            numMoves++
        }

        if (abortingSearch) return SearchPath()

        if (numLegalMoves == 0) {
            abortingSearch = true
            return bestPath.withScore(if (engineBoard.isCheck(mover)) -VALUE_MATE else 0)
        }
        abortingSearch = onlyOneMoveAndNotOnFixedTime(numLegalMoves) && uciRequest?.moves == null
        if (abortingSearch && hashEntryType == EXACT) uciRequest?.let {
            // The forced-move shortcut finished the only root child within the window.
            it.completedMove = bestMoveForHash
            it.completedDepth = depth
            it.completedScore = bestPath.score
        }

        if (uciRequest?.moves == null) engineBoard.boardHashObject.storeHashMove(bestMoveForHash, engineBoard, bestPath.score, hashEntryType, depth)
        return bestPath
    }

    fun search(depth: Int, ply: Int, low: Int, high: Int, extensions: Int, isCheck: Boolean): SearchPath {

        uciRequest?.let { if (ply > it.selDepth) it.selDepth = ply }
        if (enterNode()) return SearchPath()
        val searchPathPly = searchPath[ply].reset()

        if (isDraw()) return searchPathPly.withScore(drawScore(isCheck))

        val depthRemaining = depth + extensions / FRACTIONAL_EXTENSION_FULL

        val entry = engineBoard.boardHashObject.probe(engineBoard)
        val hashProbeResult = hashProbe(entry, depthRemaining, Window(low, high), searchPathPly)
        if (hashProbeResult.bestPath != null) return searchPathPly

        var localLow = hashProbeResult.window.low
        val localHigh = hashProbeResult.window.high

        val staticEval = if (isCheck) TranspositionTable.NO_EVAL else staticEvaluation(entry)
        evalAtPly[ply] = staticEval
        val checkExtend = checkExtension(isCheck)

        var hashFlag = UPPER
        if (depthRemaining <= 0) return finalPath(ply, localLow, localHigh, isCheck, staticEval)

        val scout = selectiveWindow(low, high, isCheck)
        if (scout && depthRemaining in 1..5 && staticEval in (-MATE_SCORE_START + 1) until MATE_SCORE_START &&
                (if (mover == Colour.WHITE) engineBoard.whitePieceValues else engineBoard.blackPieceValues) > 0) {
            val estimate = staticEval - reverseFutilityMargin(depthRemaining, isImproving(ply))
            if (estimate >= localHigh) return searchPathPly.withScore(unlessStalemate(estimate))
        }

        if (scout && depthRemaining == 1 && staticEval + RAZOR_MARGIN < localLow) {
            val verification = quiesce(MAX_QUIESCE_DEPTH - 1, ply, 0, localLow - 1, localLow, false, staticEval)
            if (abortingSearch) return SearchPath()
            if (verification.score < localLow) return searchPathPly.withScore(unlessStalemate(verification.score)).withHeight(0)
            // quiesce and the full search share the same path buffer at this ply.
            searchPathPly.reset()
        }

        val highRankingMove = highRankingMove(hashProbeResult.move, depthRemaining, depth, ply, localLow, localHigh, extensions, isCheck)

        if (abortingSearch) return SearchPath()

        searchPathPly.reset()

        var bestMoveForHash = 0
        var useScoutSearch = false
        var threatExtend = 0

        if (canPerformNullMove(depthRemaining, isCheck, ply)) {
            searchNullMove(depth, nullMoveReduceDepth(depthRemaining), ply + 1, localLow, localHigh, extensions).also {
                if (abortingSearch) return SearchPath()
                if (-it.score >= localHigh) return searchPathPly.withScore(-it.score).withHeight(0)
                threatExtend = threatExtensions(it)
            }
        }

        val plyExtensions = checkExtend + threatExtend

        val improving = isImproving(ply)
        val pv = high.toLong() - low != 1L
        val counter = counterMove(ply)
        val picker = pickers[ply]
        picker.reset(highRankingMove)
        var searchedMoves = 0
        var captureCount = 0
        var quietCount = 0
        var legalMoveCount = 0

        while (true) {
            val move = picker.next(this, ply)
            if (move == 0) break
            val quiet = isQuiet(move)
            val promotion = move and PROMOTION_PIECE_TOSQUARE_MASK_FULL != 0
            val reducible = depth >= 3 && searchedMoves > 0 && !isCheck && !promotion && (quiet || picker.pickingBadTacticals)
            val history = if (!reducible) 0 else if (quiet) quietHistory(ply, move) else {
                val index = captureIndex(move)
                if (index >= 0) captureHistory[index] else 0
            }
            val refutation = move == counter || move == killerMoves[ply][0] || move == killerMoves[ply][1] || move == mateKiller[ply]

            if (engineBoard.makeMove(move)) {
                legalMoveCount ++

                val wasPawnPush = wasPawnPush()
                val moveExtensions = (pawnPushExtension(wasPawnPush) + plyExtensions).coerceAtMost(maxExtensionsForPly(ply))
                val updatedExtensions = (extensions + moveExtensions).coerceAtMost(MAX_FRACTIONAL_EXTENSIONS)

                val moveGivesCheck = engineBoard.isCheck(mover)

                val lateQuiet = scout && searchedMoves > 0 && searchPathPly.score > -MATE_SCORE_START &&
                        quiet && !moveGivesCheck && !wasPawnPush && move != highRankingMove && extensions == updatedExtensions
                if (lateQuiet && (futileQuiet(depthRemaining, staticEval, localLow) ||
                                (!refutation && tooManyQuiets(depthRemaining, quietCount, improving)))) {
                    engineBoard.unMakeMove()
                    continue
                }

                val reduction = if (reducible && !moveGivesCheck && extensions == updatedExtensions)
                    lateReduction(depth, searchedMoves + 1, pv, improving, refutation, !quiet, history) else 0

                val newPath = if (reduction == 0) {
                    scoutSearch(useScoutSearch, depth, ply + 1, localLow, localHigh, updatedExtensions, moveGivesCheck).also {
                        it.score = adjustedMateScore(-it.score)
                    }
                } else {
                    val reduced = search(depth - reduction - 1, ply + 1, -localLow - 1, -localLow,
                            updatedExtensions, moveGivesCheck).also { it.score = adjustedMateScore(-it.score) }
                    if (!abortingSearch && reduced.score > localLow)
                        scoutSearch(useScoutSearch, depth, ply + 1, localLow, localHigh, updatedExtensions, moveGivesCheck).also {
                            it.score = adjustedMateScore(-it.score)
                        } else reduced
                }

                if (abortingSearch) {
                    engineBoard.unMakeMove()
                    return SearchPath()
                }

                searchedMoves++
                if (newPath.score >= localHigh) {
                    engineBoard.unMakeMove()
                    if (quiet) {
                        recordCounter(ply, move)
                        val bonus = historyBonus(depthRemaining)
                        updateQuietHistory(ply, move, bonus)
                        for (i in 0 until quietCount) updateQuietHistory(ply, searchedQuiets[ply][i], -bonus)
                    }
                    val capture = captureIndex(move)
                    if (capture >= 0) {
                        val bonus = historyBonus(depthRemaining)
                        captureHistory[capture] = gravity(captureHistory[capture], bonus)
                        for (i in 0 until captureCount) {
                            val tried = searchedCaptures[ply][i]
                            captureHistory[tried] = gravity(captureHistory[tried], -bonus)
                        }
                    }
                    engineBoard.boardHashObject.storeHashMove(move, engineBoard, newPath.score, LOWER, depthRemaining, staticEval)
                    updateKillerMoves(engineBoard.getBitboard(BITBOARD_ENEMY), move, ply, newPath)
                    return searchPathPly.withMoveAndScore(move, newPath.score)
                }

                if (newPath.score > searchPathPly.score) {
                    searchPathPly.setPath(move, newPath)
                    if (newPath.score > localLow) {
                        hashFlag = EXACT
                        bestMoveForHash = move
                        localLow = newPath.score
                        useScoutSearch = useScoutSearch(depth, updatedExtensions)
                    }
                }

                engineBoard.unMakeMove()
                if (quiet) searchedQuiets[ply][quietCount++] = move
                else {
                    val capture = captureIndex(move)
                    if (capture >= 0) searchedCaptures[ply][captureCount++] = capture
                }
            }
        }
        if (abortingSearch) return SearchPath()
        if (legalMoveCount == 0) {
            searchPathPly.withScore(if (engineBoard.isCheck(mover)) -VALUE_MATE else 0)
            engineBoard.boardHashObject.storeHashMove(0, engineBoard, searchPathPly.score, EXACT, MAX_SEARCH_DEPTH, staticEval)
        } else {
            engineBoard.boardHashObject.storeHashMove(bestMoveForHash, engineBoard, searchPathPly.score, hashFlag, depthRemaining, staticEval)
        }
        return searchPathPly
    }

    private fun unlessStalemate(score: Int) = if (engineBoard.isGameOver(terminalMoves)) 0 else score

    internal fun isImproving(ply: Int): Boolean {
        if (ply < 2 || engineBoard.isOnNullMove[ply] || engineBoard.isOnNullMove[ply - 1]) return false
        val before = evalAtPly[ply - 2]
        val now = evalAtPly[ply]
        return before != TranspositionTable.NO_EVAL && now != TranspositionTable.NO_EVAL && now > before
    }

    private fun evaluatePosition(): Int =
        engineBoard.accumulator?.score(mover)?.coerceIn(1 - MATE_SCORE_START, MATE_SCORE_START - 1)
            ?: evaluate(engineBoard, evalAttacks)

    private fun staticEvaluation(entry: Long): Int {
        val cached = TranspositionTable.evaluation(entry)
        return if (cached != TranspositionTable.NO_EVAL) cached else evaluatePosition()
    }

    private fun quietHistory(ply: Int, move: Int) =
        historyScore(mover, fromSquare(move), toSquare(move)) + continuationScore(ply, move)

    private fun wasPawnPush(): Boolean {
        val lastMove = engineBoard.moveHistory[engineBoard.numMovesMade - 1]!!
        val lastMoveTo = toSquare(lastMove.move)
        return (engineBoard.mover == Colour.WHITE && lastMove.movePiece == BITBOARD_BP && lastMoveTo <= 15) ||
                (engineBoard.mover == Colour.BLACK && lastMove.movePiece == BITBOARD_WP && lastMoveTo >= 48)
    }

    private fun isDraw() = engineBoard.halfMoveCount >= 100 || engineBoard.hasInsufficientMaterial() || engineBoard.isSearchRepetition(rootMove)

    private fun drawScore(isCheck: Boolean) =
        if (isCheck && engineBoard.isGameOver()) -VALUE_MATE else 0

    private fun onlyOneMoveAndNotOnFixedTime(numLegalMoves: Int) = numLegalMoves == 1 && millisToThink < MAX_SEARCH_MILLIS

    private fun maxExtensionsForPly(ply: Int) = maxNewExtensionsTreePart[(ply / iterativeDeepeningDepth).coerceAtMost(LAST_EXTENSION_LAYER)]

    private fun updateKillerMoves(enemyBitboard: Long, move: Int, ply: Int, newPath: SearchPath) {
        if (enemyBitboard and toSquare(move).toLong() == 0L || move and PROMOTION_PIECE_TOSQUARE_MASK_FULL == 0) {
            killerMoves[ply][1] = killerMoves[ply][0]
            killerMoves[ply][0] = move
            if (USE_MATE_HISTORY_KILLERS && newPath.score > MATE_SCORE_START) mateKiller[ply] = move
        }
    }

    private fun scoutSearch(useScoutSearch: Boolean, depth: Int, ply: Int, low: Int, high: Int, newExtensions: Int, isCheck: Boolean) =
        if (useScoutSearch) {
            val scoutPath = search((depth - 1), ply, -low - 1, -low, newExtensions, isCheck)
            if (!abortingSearch && -scoutPath.score > low) {
                search((depth - 1), ply, -high, -low, newExtensions, isCheck)
            } else scoutPath
        } else {
            search(depth - 1, ply, -high, -low, newExtensions, isCheck)
        }

    private fun highRankingMove(hashMove: Int, depthRemaining: Int, depth: Int, ply: Int, low: Int, high: Int, extensions: Int, isCheck: Boolean): Int {
        if (hashMove == 0 && USE_INTERNAL_ITERATIVE_DEEPENING && depthRemaining >= IID_MIN_DEPTH) {
            val iidDepth = depth - IID_REDUCE_DEPTH
            if (iidDepth > 0) search(iidDepth, ply, low, high, extensions, isCheck).also {
                if (it.height > 0) return it.move[0]
            }
        }
        return hashMove
    }

    internal fun isQuiet(move: Int) =
        move and PROMOTION_PIECE_TOSQUARE_MASK_FULL == 0 && !engineBoard.isCapture(move)

    // Null moves change the mover without adding a MoveDetail.
    internal fun previousContext(ply: Int, distance: Int): Int {
        if (engineBoard.numMovesMade < distance) return -1
        for (offset in 0 until distance) {
            if (ply >= offset && engineBoard.isOnNullMove[ply - offset]) return -1
        }
        val prior = engineBoard.moveHistory[engineBoard.numMovesMade - distance] ?: return -1
        return prior.movePiece * 64 + toSquare(prior.move)
    }

    internal fun recordCounter(ply: Int, move: Int) {
        val previous = previousContext(ply, 1)
        if (previous >= 0) counterMoves[previous] = move
    }

    internal fun counterMove(ply: Int): Int {
        val previous = previousContext(ply, 1)
        return if (previous >= 0) counterMoves[previous] else 0
    }

    private fun continuationMove(move: Int): Int {
        val piece = engineBoard.getBitboardTypeOfPieceOnSquare(fromSquare(move), mover)
        return (piece % 6) * 64 + toSquare(move)
    }

    internal fun continuationScore(ply: Int, move: Int): Int {
        val next = continuationMove(move)
        var score = 0
        for (i in continuations.indices) {
            val prior = previousContext(ply, i + 1)
            if (prior >= 0) score += continuations[i][prior * 384 + next].toInt()
        }
        return score
    }

    internal fun updateQuietHistory(ply: Int, move: Int, bonus: Int) {
        val next = continuationMove(move)
        for (i in continuations.indices) {
            val prior = previousContext(ply, i + 1)
            if (prior < 0) continue
            val index = prior * 384 + next
            val row = continuations[i]
            row[index] = gravity(row[index].toInt(), bonus).toShort()
        }
        val key = fromSquare(move) * 64 + toSquare(move)
        val row = butterfly[if (mover == Colour.WHITE) 0 else 1]
        row[key] = gravity(row[key], bonus)
    }

    private fun updateCurrentDepthZeroMove(move: Int, arrayIndex: Int) {
        currentDepthZeroMove = move
        currentDepthZeroMoveNumber = arrayIndex
    }

    private fun verifyMove(move: Int): Boolean {
        val to = toSquare(move)
        val noKingCapture = to != engineBoard.whiteKingSquareCalculated && to != engineBoard.blackKingSquareCalculated
        val correctSideToMove = (1L shl fromSquare(move)) and engineBoard.getBitboard(BITBOARD_FRIENDLY) != 0L
        return noKingCapture && correctSideToMove
    }

    private fun hashProbe(entry: Long, depthRemaining: Int, window: Window, bestPath: SearchPath): HashProbeResult {
        var hashMove = TranspositionTable.move(entry)
        if (ADDITIONAL_HASHENTRY_VERIFICATION && hashMove != 0 && !verifyMove(hashMove)) hashMove = 0
        if (entry != 0L && TranspositionTable.depth(entry) >= depthRemaining) {
            val score = TranspositionTable.score(entry)
            if (hashProbeResult(TranspositionTable.bound(entry), score, window))
                return HashProbeResult(hashMove, window, bestPath.withScore(score).withPath(hashMove))
        }
        return HashProbeResult(hashMove, window, null)
    }

    private fun hashProbeResult(flag: Int, score: Int, window: Window): Boolean {
        when (flag) {
            EXACT -> return true
            LOWER -> if (score > window.low) window.low = score
            UPPER -> if (score < window.high) window.high = score
        }
        return window.low >= window.high
    }

    private fun finalPath(ply: Int, low: Int, high: Int, isCheck: Boolean, staticEval: Int): SearchPath {
        val bestPath = quiesce(MAX_QUIESCE_DEPTH - 1, ply, 0, low, high, isCheck, staticEval)
        if (abortingSearch) return bestPath
        val hashFlag = if (bestPath.score <= low) UPPER else if (bestPath.score >= high) LOWER else EXACT
        engineBoard.boardHashObject.storeHashMove(0, engineBoard, bestPath.score, hashFlag, 0, staticEval)
        return bestPath
    }

    fun abortIfTimeIsUp(): Boolean {
        val job = uciRequest
        if (job == null) {
            if (nodes >= activeNodeLimit || (searchUsesClock && nanoTime() - searchTargetEndTime >= 0)) abortingSearch = true
        } else {
            val now = nanoTime()
            if (nodes >= activeNodeLimit || (searchUsesClock && job.expired(now))) abortingSearch = true
            if (now - job.nextProgress >= 0 && currentDepthZeroMoveNumber > 0) {
                printStream.println("info depth $iterativeDeepeningDepth currmove " +
                    getSimpleAlgebraicMoveFromCompactMove(currentDepthZeroMove) + " currmovenumber $currentDepthZeroMoveNumber")
                job.nextProgress = now + 1_000_000_000L
            }
        }
        return abortingSearch
    }

    // Charge all search kinds to the same budget. Poll the volatile stop flag and node
    // limit every node, but only read the clock on the first and every 64th node.
    internal fun enterNode(): Boolean {
        if (abortingSearch) return true
        nodes++
        if (nodes >= activeNodeLimit) abortingSearch = true
        else if (nodes == 1L || nodes and 63L == 0L) abortIfTimeIsUp()
        return abortingSearch
    }

    private fun canPerformNullMove(depthRemaining: Int, isCheck: Boolean, ply: Int) =
            ((USE_NULL_MOVE_PRUNING && !isCheck && !engineBoard.isOnNullMove[ply - 1] && engineBoard.nullMovesMade < 2 && depthRemaining > 1) &&
                    ((if (engineBoard.mover == Colour.WHITE) engineBoard.whitePieceValues else engineBoard.blackPieceValues) >= NULLMOVE_MINIMUM_FRIENDLY_PIECEVALUES &&
                            (if (engineBoard.mover == Colour.WHITE) engineBoard.getBitboard(BITBOARD_WP) else engineBoard.getBitboard(BITBOARD_BP)) > 0))

    private fun searchNullMove(depth: Int, nullMoveReduceDepth: Int, ply: Int, low: Int, high: Int, extensions: Int): SearchPath {
        engineBoard.makeNullMove(ply)
        val newPath = search((depth - nullMoveReduceDepth - 1), ply, -high, -low, extensions, false)
        engineBoard.unMakeNullMove(ply)
        return newPath
    }

    private fun threatExtensions(newPath: SearchPath) = if (newPath.score > MATE_SCORE_START) FRACTIONAL_EXTENSION_THREAT else 0
    private fun checkExtension(isCheck: Boolean) = if (isCheck) FRACTIONAL_EXTENSION_CHECK else 0
    private fun pawnPushExtension(wasPawnPush: Boolean) = if (wasPawnPush) FRACTIONAL_EXTENSION_PAWNPUSH else 0

    private fun reorderDepthZeroMoves() {
        val moveCount = moveCount(orderedMoves[0])
        for (pass in 1 until moveCount) {
            for (i in 0 until moveCount - pass) {
                if (depthZeroMoveScores[i] < depthZeroMoveScores[i + 1]) {
                    swapElements(depthZeroMoveScores, i, i + 1)
                    swapElements(orderedMoves[0], i, i + 1)
                }
            }
        }
    }

    fun determineDrawnPositionsAndGenerateDepthZeroMoves() {
        engineBoard.moveGenerator(orderedMoves[0]).generateLegalMoves()
        uciRequest?.moves?.let { allowed ->
            val moves = orderedMoves[0]
            var count = 0
            for (packed in moves) {
                if (packed == 0) break
                if (moveNoScore(packed) in allowed) moves[count++] = packed
            }
            moves[count] = 0
        }
        scoreFullWidthMoves(0)
    }

    private fun isBookMoveAvailable(): Boolean {
        if (useOpeningBook && engineBoard.castling960 == null && uciRequest?.skipBook != true) {
            val book = polyglotBook
            if (book != null) {
                val legal = engineBoard.legalRootMoves()
                val byName = legal.associateBy(::getSimpleAlgebraicMoveFromCompactMove)
                val move = book.choose(getFen(), PolyglotBook.Selection.WEIGHTED_RANDOM, polyglotRandom) { it in byName }
                    ?: return false
                currentPath = SearchPath().withPath(byName.getValue(move))
                setSearchComplete()
                return true
            }
            val libraryMove = OpeningLibrary.getMove(randomSeed, getFen())
            if (libraryMove != null) {
                currentPath = SearchPath().withPath(EngineMove(libraryMove).compact)
                setSearchComplete()
                return true
            }
        }
        return false
    }

    fun setHashSizeMB(hashSizeMB: Int) {
        engineBoard.boardHashObject.setHashSizeMB(hashSizeMB)
    }

    internal val chess960PvBoard by lazy { EngineBoard(initialHashMB = 1) }

    fun setFen(fen: String, chess960: Boolean) {
        engineBoard.setFen(fen, chess960)
        engineBoard.boardHashObject.incVersion()
    }

    fun setBoard(board: Board) {
        engineBoard.setBoard(board)
        engineBoard.boardHashObject.incVersion()
    }

    fun clearHash() {
        engineBoard.boardHashObject.clearHash()
    }

    fun newGame() {
        gameSeamSeed = seamRandom.nextInt(Int.MAX_VALUE)
        counterMoves.fill(0)
        for (table in continuations) table.fill(0)
        engineBoard.boardHashObject.clearHash()
    }

    private fun quiesce(depth: Int, ply: Int, quiescePly: Int, low: Int, high: Int, isCheck: Boolean, staticEval: Int = TranspositionTable.NO_EVAL): SearchPath {
        uciRequest?.let { if (ply > it.selDepth) it.selDepth = ply }
        if (enterNode()) return SearchPath()

        searchPath[ply].height = 0
        if (quiescePly > 0 && isDraw()) return searchPath[ply].withScore(drawScore(isCheck))
        val eval = if (isCheck) TranspositionTable.NO_EVAL else if (staticEval != TranspositionTable.NO_EVAL)
            staticEval else evaluatePosition()
        evalAtPly[ply] = eval
        searchPath[ply].score = if (isCheck) low else eval

        if (depth == 0 || searchPath[ply].score >= high) return searchPath[ply]

        var newLow = searchPath[ply].score.coerceAtLeast(low)

        setOrderedMovesArrayForQuiesce(isCheck, ply)
        var move = getHighestScoringMoveFromArray(orderedMoves[ply])
        var legalMoveCount = 0

        var newPath: SearchPath

        while (move != 0) {

            val movePiece = engineBoard.getBitboardTypeOfPieceOnSquare(move ushr 16, mover)

            if (!deltaPrune(isCheck, movePiece, move, searchPath[ply].score)) {
                if (engineBoard.makeMove(move)) {
                    legalMoveCount++

                    newPath = quiesce(depth - 1, ply + 1, quiescePly + 1, -high, -newLow, engineBoard.isCheck(mover)).also {
                        it.score = adjustedMateScore(-it.score)
                    }

                    engineBoard.unMakeMove()
                    if (abortingSearch) return searchPath[ply]
                    if (newPath.score > searchPath[ply].score) {
                        searchPath[ply].setPath(move, newPath)
                        if (newPath.score >= high) return searchPath[ply]
                        newLow = newLow.coerceAtLeast(newPath.score)
                    }
                }
            }
            move = getHighestScoringMoveFromArray(orderedMoves[ply])
        }

        if (isCheck && legalMoveCount == 0) searchPath[ply].score = -VALUE_MATE

        return searchPath[ply]
    }

    private fun deltaPrune(isCheck: Boolean, movePiece: Int, move: Int, low: Int): Boolean {
        if (isCheck || (engineBoard.whitePieceValues + engineBoard.blackPieceValues) < (VALUE_ROOK * 6)) return false

        val toSquare = toSquare(move)
        val delta = (if ((movePiece == BITBOARD_WP || movePiece == BITBOARD_BP) &&
                yCoordOfSquare(toSquare) in arrayOf(0, 7))
            (VALUE_QUEEN - VALUE_PAWN) else 0) +
            pieceValue(engineBoard.getBitboardTypeOfPieceOnSquare(toSquare, mover.opponent()))

        return (delta + DELTA_PRUNING_MARGIN < low)
    }

    private fun setOrderedMovesArrayForQuiesce(isCheck: Boolean, ply: Int) {
        if (isCheck) {
            engineBoard.moveGenerator(orderedMoves[ply]).generateLegalMoves()
            scoreFullWidthMoves(ply)
        } else {
            engineBoard.moveGenerator(orderedMoves[ply]).generateLegalQuiesceMoves()
            scoreQuiesceMoves(ply)
        }
    }

    val mover: Colour
        inline get() = engineBoard.mover

    @Synchronized fun initSearchVariables() {
        if (engineState != SearchState.REQUESTED) {
            abortingSearch = false
            stopRequested = false
        }
        if (uciRequest != null) {
            currentDepthZeroMoveNumber = 0
            iterativeDeepeningDepth = 0
        }
        activeNodeLimit = nodesToSearch
        searchUsesClock = true
        lastInfoMillis = 0L
        currentPath.reset()
        currentPath.move[0] = 0
        evalAtPly.fill(TranspositionTable.NO_EVAL)
        rootMove = engineBoard.numMovesMade
        engineState = SearchState.SEARCHING
        engineBoard.boardHashObject.incVersion()
        searchStartTime = nanoTime()
        searchEndTime = 0
        // Keep a margin for reporting the move, but never more than half the budget, so short move
        // times (25 to 99 ms) still search. Budgets of 100 ms and over are unchanged.
        val margin = minOf(Uci.UCI_TIMER_INTERVAL_MILLIS.value, millisToThink / 2)
        searchTargetEndTime = searchStartTime + (millisToThink - margin).coerceAtLeast(0) * 1_000_000L
        nodes = 0
        setupMateAndKillerMoveTables()
        setupHistoryMoveTable()
    }

    private fun setupMateAndKillerMoveTables() {
        for (i in 0 until MAX_TREE_DEPTH) {
            mateKiller[i] = -1
            killerMoves[i][0] = -1
            killerMoves[i][1] = -1
        }
    }

    private fun setupHistoryMoveTable() {
        for (row in butterfly) row.fill(0)
        captureHistory.fill(0)
    }

    fun setMillisToThink(millisToThink: Int) {
        this.millisToThink = if (millisToThink < MIN_SEARCH_MILLIS) MIN_SEARCH_MILLIS else millisToThink
    }

    fun setNodesToSearch(nodesToSearch: Int) = setNodesToSearch(nodesToSearch.toLong())

    fun setNodesToSearch(nodesToSearch: Long) {
        this.nodesToSearch = nodesToSearch
    }

    fun setSearchDepth(searchDepth: Int) {
        configuredDepth = if (searchDepth < 0) 1 else searchDepth
    }

    val isSearching: Boolean
        get() = engineState === SearchState.SEARCHING || engineState === SearchState.REQUESTED

    val currentScoreHuman: String
        get() {
            val score = currentPath.score
            val abs = Math.abs(score)
            if (abs > MATE_SCORE_START) {
                val mateIn = (VALUE_MATE - abs + 1) / 2
                return "mate " + (if (score < 0) "-" else "") + mateIn
            }
            return "cp $score"
        }

    val currentScore: Int
        get() = currentPath.score

    val searchDuration: Long
        get() {
            return when (engineState) {
                SearchState.READY -> 0
                SearchState.SEARCHING -> (nanoTime() - searchStartTime) / 1_000_000L
                SearchState.COMPLETE -> (searchEndTime - searchStartTime) / 1_000_000L
                SearchState.REQUESTED -> 0
            }
        }

    val nodesPerSecond: Int
        get() {
            val timePassed = searchDuration
            return if (timePassed == 0L) 0 else (nodes.toDouble() / timePassed.toDouble() * 1000.0).toInt()
        }

    val currentMove: Int
        get() = currentPath.move[0]

    fun startSearch() = workerLock.withLock {
        if (!quit) {
            stopRequested = false
            abortingSearch = false
            engineState = SearchState.REQUESTED
            stateChanged.signalAll()
        }
    }

    fun stopSearch() = workerLock.withLock {
        stopRequested = true
        abortingSearch = true
        stateChanged.signalAll()
    }

    fun stopAndWait() = workerLock.withLock {
        stopSearch()
        while (isSearching) stateChanged.awaitUninterruptibly()
    }

    fun setSearchComplete() {
        searchEndTime = nanoTime()
        if (isUciMode) {
            workerLock.withLock {
                while (!stopRequested && !quit && (uciRequest?.pondering == true || uciRequest?.infinite == true))
                    stateChanged.awaitUninterruptibly()
            }
            UciSearchInfo.publish(this, printStream, true)
        }
        workerLock.withLock {
            uciRequest = null
            engineState = SearchState.COMPLETE
            stateChanged.signalAll()
        }
    }

    fun quit() = workerLock.withLock {
        quit = true
        stateChanged.signalAll()
    }

    override fun run() {
        while (true) {
            workerLock.withLock {
                while (!quit && engineState != SearchState.REQUESTED) stateChanged.awaitUninterruptibly()
                if (engineState != SearchState.REQUESTED) return
            }
            go()
        }
    }

    fun isOkToSendInfo() = engineState == SearchState.SEARCHING && iterativeDeepeningDepth > 1 && !abortingSearch

    fun getFen() = engineBoard.getFen()

    fun makeMove(compactMove: Int) {
        engineBoard.makeMove(compactMove)
    }

}
