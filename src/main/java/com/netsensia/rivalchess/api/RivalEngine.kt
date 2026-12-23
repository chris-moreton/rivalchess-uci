package com.netsensia.rivalchess.api

import com.netsensia.rivalchess.book.PolyglotBook
import com.netsensia.rivalchess.config.*
import com.netsensia.rivalchess.consts.FEN_START_POS
import com.netsensia.rivalchess.engine.board.*
import com.netsensia.rivalchess.engine.search.Search
import com.netsensia.rivalchess.engine.search.StrengthParameters
import com.netsensia.rivalchess.exception.IllegalFenException
import com.netsensia.rivalchess.util.getSimpleAlgebraicMoveFromCompactMove
import java.util.Collections
import java.util.Random
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/** Java-facing engine boundary. Coordinates are lower-case UCI; Chess960 castles target the rook. */
@OptIn(ExperimentalUnsignedTypes::class)
class RivalEngine {
    companion object {
        const val START_FEN = FEN_START_POS
        /** Limited-strength levels below this Elo do not use the opening book unless the app changes it. */
        const val DEFAULT_OPENING_BOOK_MIN_ELO = 1400
    }

    private val search = Search(initialHashMB = 8).apply { useOpeningBook = false }
    private val buffer = IntArray(MAX_LEGAL_MOVES)
    private var active: Job? = null
    private var book: PolyglotBook? = null
    private var bookEnabled = true
    private var bookSelection = PolyglotBook.Selection.WEIGHTED_RANDOM
    private var bookMinElo = DEFAULT_OPENING_BOOK_MIN_ELO
    private val bookRandom = Random()

    enum class Status { MOVE, STOPPED, NO_LEGAL_MOVE }
    enum class State { PLAYING, CHECK, CHECKMATE, STALEMATE, THREEFOLD, FIFTY_MOVE, INSUFFICIENT_MATERIAL }

    class Result internal constructor(val status: Status, val move: String?, val nodes: Long,
                                      val depth: Int, val elapsedMillis: Long, val score: String?,
                                      /** True when the move came from the opening book rather than a search. */
                                      val isBookMove: Boolean = false)

    class Position internal constructor(val fen: String, val legalMoves: List<String>, val state: State)

    interface Request {
        /** Requests cancellation without joining the worker. A stop after completion has no effect. */
        fun stop()
        fun isDone(): Boolean
        @Throws(InterruptedException::class, ExecutionException::class)
        fun await(): Result
    }

    /** Applies to subsequent searches in this game. */
    @Synchronized fun setStrengthElo(elo: Int) {
        requireIdle()
        search.strengthElo = elo
        search.limitStrength = true
    }

    @Synchronized fun clearStrengthLimit() { requireIdle(); search.limitStrength = false }

    /**
     * Gives the engine a Polyglot opening book, or removes it with null. With a book set and the book enabled
     * (the default), a search in an orthodox position that the book covers returns a legal book move at once
     * instead of searching. Full strength and levels from [setOpeningBookMinElo] upwards use the book; weaker
     * levels and Chess960 games never do.
     * One loaded book can be shared by several engines.
     */
    @Synchronized fun setOpeningBook(book: PolyglotBook?) { requireIdle(); this.book = book }

    /** Turns the opening book on or off without unloading it. Has no effect until a book is set. */
    @Synchronized fun setOpeningBookEnabled(enabled: Boolean) { requireIdle(); bookEnabled = enabled }

    /** True when a book is set and enabled. */
    @Synchronized fun isOpeningBookActive(): Boolean = book != null && bookEnabled

    /**
     * The lowest limited-strength Elo that uses the book, 400 to 2800; [DEFAULT_OPENING_BOOK_MIN_ELO] unless
     * changed. Use 400 to use the book at every level. Full strength always uses the book.
     */
    @Synchronized fun setOpeningBookMinElo(elo: Int) {
        requireIdle()
        require(elo in StrengthParameters.MIN_ELO..StrengthParameters.MAX_ELO) {
            "Elo must be in ${StrengthParameters.MIN_ELO}..${StrengthParameters.MAX_ELO}"
        }
        bookMinElo = elo
    }

    /** How to choose between several book moves. The default is [PolyglotBook.Selection.WEIGHTED_RANDOM]. */
    @Synchronized fun setOpeningBookSelection(selection: PolyglotBook.Selection) { requireIdle(); bookSelection = selection }

    /** Clears game-specific search memory; retains the selected level. */
    @Synchronized fun newGame() { requireIdle(); search.newGame() }

    /** Submit on a background thread. Loading and validating the history happens before return. */
    @Synchronized fun startSearch(initialFen: String, moves: List<String>, chess960: Boolean, moveTimeMillis: Int): Request {
        requireIdle()
        require(moveTimeMillis in MIN_SEARCH_MILLIS..MAX_SEARCH_MILLIS) {
            "Move time must be in $MIN_SEARCH_MILLIS..$MAX_SEARCH_MILLIS milliseconds"
        }
        load(initialFen, moves, chess960)
        search.engineBoard.boardHashObject.incVersion()
        val legal = search.engineBoard.legalRootMoves()
        val job = Job(legal, bookMove(chess960, legal))
        search.setSearchDepth(MAX_SEARCH_DEPTH - 2)
        search.setMillisToThink(moveTimeMillis)
        // Arm before publishing the request so an immediate stop survives worker initialisation.
        if (job.legal.isNotEmpty() && job.bookMove == null) search.startSearch()
        active = job
        try {
            Thread(job.task, "Rival move search").start()
        } catch (e: Throwable) {
            active = null
            throw e
        }
        return job
    }

    /** Inspect a complete line using the same variant and legality rules as the move search. */
    @Synchronized fun inspectPosition(initialFen: String, moves: List<String>, chess960: Boolean): Position {
        requireIdle()
        val fen = load(initialFen, moves, chess960)
        val board = search.engineBoard
        val legal = board.legalRootMoves().map(::getSimpleAlgebraicMoveFromCompactMove)
        val check = board.isCheck(board.mover)
        val state = when {
            legal.isEmpty() -> if (check) State.CHECKMATE else State.STALEMATE
            board.hasInsufficientMaterial() -> State.INSUFFICIENT_MATERIAL
            board.halfMoveCount >= 100 -> State.FIFTY_MOVE
            board.previousOccurrencesOfThisPosition() >= 2 -> State.THREEFOLD
            check -> State.CHECK
            else -> State.PLAYING
        }
        val fields = fen.split(' ')
        val fullmove = fields[5].toInt() + (moves.size + if (fields[1] == "b") 1 else 0) / 2
        val currentFen = board.getFen().substringBeforeLast(' ') + " " + fullmove
        return Position(currentFen, Collections.unmodifiableList(legal), state)
    }

    private fun bookMove(chess960: Boolean, legal: List<Int>): String? {
        val book = book
        if (book == null || !bookEnabled || chess960 || legal.isEmpty()) return null
        if (search.limitStrength && search.strengthElo < bookMinElo) return null
        val legalMoves = legal.map(::getSimpleAlgebraicMoveFromCompactMove).toSet()
        return book.choose(search.engineBoard.getFen(), bookSelection, bookRandom) { it in legalMoves }
    }

    private fun requireIdle() = check(active == null) { "Wait for the previous request to finish first" }

    private fun load(initialFen: String, moves: List<String>, chess960: Boolean): String {
        val fen = checkedFen(initialFen.trim().split(Regex("\\s+")), chess960)
        try {
            search.engineBoard.setFen(fen, chess960)
        } catch (e: IllegalFenException) {
            throw IllegalArgumentException("Invalid initial FEN", e)
        }
        search.engineBoard.replayChecked(moves, buffer)
        return fen
    }

    private inner class Job(val legal: List<Int>, val bookMove: String?) : Request {
        private var stopped = false // Protected by the engine monitor.
        val task = FutureTask {
            try {
                if (legal.isNotEmpty() && bookMove == null) search.go()
                synchronized(this@RivalEngine) {
                    val result = when {
                        stopped -> Result(Status.STOPPED, null, 0, 0, 0, null)
                        legal.isEmpty() -> Result(Status.NO_LEGAL_MOVE, null, 0, 0, 0, null)
                        bookMove != null -> Result(Status.MOVE, bookMove, 0, 0, 0, null, true)
                        else -> {
                            val best = search.currentMove.takeIf { it in legal }
                            Result(Status.MOVE, getSimpleAlgebraicMoveFromCompactMove(best ?: legal.first()),
                                search.nodes, search.iterativeDeepeningDepth, search.searchDuration,
                                if (best != null && !search.abortingSearch) search.currentScoreHuman else null)
                        }
                    }
                    active = null
                    result
                }
            } finally {
                synchronized(this@RivalEngine) { if (active === this) active = null }
            }
        }

        override fun stop() {
            synchronized(this@RivalEngine) {
                if (active === this) {
                    stopped = true
                    search.stopSearch()
                }
            }
        }

        override fun isDone() = task.isDone
        override fun await(): Result = task.get()
    }
}
