# Using Rival from an Android chess app

Use `com.netsensia.rivalchess.api.RivalEngine` for play and `com.netsensia.rivalchess.engine.rating.PlayerRating` for player ratings. Keep one engine per active game screen or retained game controller. Construct it and submit positions on a background thread.

```java
RivalEngine engine = new RivalEngine();
engine.newGame();
engine.setStrengthElo(1200);
RivalEngine.Request job = engine.startSearch(RivalEngine.START_FEN,
        Arrays.asList("e2e4", "c7c5"), false, 250);
RivalEngine.Result result = job.await();
if (result.getStatus() == RivalEngine.Status.MOVE) {
    String uciMove = result.getMove();
    // Deliver to the UI if the request still belongs to the displayed position.
}
```

The complete example also checks the move, handles cancellation, plays at full strength, updates a rating and replays a Chess960 castle. Run `examples/check-app-example.sh /absolute/path/to/rival.jar` with a JDK 17 installation. It compiles the Java example against that jar alone, then executes it. [Worked Java example](../examples/RivalAppExample.java)

## Replacing 1.7

The app checkout uses a wildcard dependency on `app/libs/*.jar`, including `RivalChess.jar`. During migration, replace the old engine dependency with **one** NET-2091-approved distribution. For a local jar trial, remove the old jar from the app's compile/runtime inputs, place the candidate in `app/libs`, and in a current Gradle-based Android build depend on it once, for example `implementation files("libs/rival.jar")`. Keep the app's unrelated dependencies. The desktop distribution used for the example is a self-contained jar. If the app already brings Kotlin, coroutines, or Rival model classes, reconcile duplicate classes/resources or use the eventual dependency-based distribution. Retain the classpath resources `rival-h64-sb0688.bin` (the network) and `rival-book.bin` (the opening book) in the packaged artifact; check R8/resource shrinking does not drop them.

A filename swap alone leaves Java source migrations. The 1.7 imports include `model.board.BoardModel`, `BoardRef`, `MoveRef` and legacy history types. Convert the app's position representation at the boundary to an initial FEN plus ordered UCI coordinate moves. The two jars contain overlapping UCI classes. Including both also leaves the app accidentally linked to old engine methods.

The app snapshot inspected here uses Android Gradle Plugin 1.2.2, Build Tools 22.0.1 and minSdk 15. The candidate engine contains Java 17 class files (major 61). The app developer needs an Android toolchain that can consume that bytecode, and should verify D8/R8, runtime-library desugaring, minimum supported Android version and that the release build loads the net. The example check runs on a JVM. On-device compatibility, cold times and final packaging belong to the app release. [Android JDK guidance](https://developer.android.com/build/jdks) · [Android desugaring guidance](https://developer.android.com/studio/write/java8-support)

## Mapping existing app calls

The call sites below refer to `EngineStubThread.java`, `PlayChessActivity.java` and `render/GamePlayViewGroup.java` in the Android repository at `7224ce6e`.

| Existing call or UI operation | Replacement |
|---|---|
| `new EngineStub()`, `newGame()` | Retain a `new RivalEngine()`. Once the previous request finishes, call `newGame()` once per actual game. This clears the search hash and game-specific history and samples the new game's strength selector. It keeps the selected Elo. |
| `setEngineMode(DEPTH/TIME)`, `setEngineDifficulty(depth/ms)` | Give the level picker an Elo value and call `setStrengthElo(elo)`. For full strength call `clearStrengthLimit()`. Use the move-time argument to budget unrestricted play. |
| `startEngine(initialBoard, moveHistory)` | Call `startSearch(initialFen, moves, chess960, moveTimeMillis)`, keep its `Request`, then call `await()` on the background thread. With a current FEN alone, pass an empty list. An initial FEN plus the entire line preserves earlier repetitions. |
| `cancelThink()`, `wasSearchCancelled()` | Call `request.stop()` on the exact request being cancelled. A cancellation accepted before result publication yields `STOPPED` and a null move. A completed request retains its result. |
| `getCurrentEngineMove()` and the UI completion runnable | Read `result.getMove()` only for status `MOVE`. `NO_LEGAL_MOVE` covers mate and stalemate. Check the current request and game revision again before animating or committing. |
| `isEngineThinking()`, `getSearchPercentComplete()` | Keep the active request and use `isDone()` or a completion notification from the waiting thread. Show an indeterminate indicator during search. |
| `getNodesPerSecond()`, `getCurrentDepthIteration()`, `getCurrentScore()` | On completion read `getNodes()`, `getElapsedMillis()`, `getDepth()` and optional `getScore()`. Compute NPS as `1000.0 * nodes / elapsedMillis` when elapsed is positive. Depth is the iteration reached. The score, when available, is text such as `cp 38` or `mate 2`. Omit missing values. Live score/percentage polling has no equivalent in this API. |
| `getLegalMoves(board, source)` | While idle, call `inspectPosition(initialFen, moves, chess960)`. Filter `getLegalMoves()` by the two-character source coordinate for highlights, keeping the promotion suffix for application. Cache that immutable snapshot for the displayed position. |
| `calcGameState(initialBoard, history)` | Use `Position.getState()`. Map `PLAYING` / `CHECK` to the old not-in-check / in-check indicators. Handle `CHECKMATE`, `STALEMATE`, `INSUFFICIENT_MATERIAL`, `THREEFOLD` and `FIFTY_MOVE` explicitly in the UI. The last two describe a claim available in the supplied current position. The app decides when and how to claim. |

### Position and move conversion

Pass an immutable copy of the app's ordered history, excluding undone plies. Use `RivalEngine.START_FEN` for a normal new game. For custom starts, retain the original FEN string when loading the game. The 1.7 app calls `FenChess.setFromStr` in `RetainedGameState`; its bundled `FenChess.getFen()` returns null. Replaying a saved game therefore needs its known initial FEN and history, or an explicit serializer for its legacy board state. The source and target of each recorded move are available through `MoveHistoryItem.getMoveState().getMoveRef()`. Convert these to lower-case coordinates, e.g. `e2e4` or `a7a8n`. Store the starting FEN, variant and move list together when persisting a game. SAN display strings such as `Nf3` cannot be passed as the history.

For Chess960 use the selected starting FEN and `chess960=true`. Shredder-FEN rook letters work even with multiple rooks on one side. A castle is encoded from the king to its own castling rook. After appending the move, `inspectPosition(...).getFen()` returns the actual king and rook placement for rendering. For instance `f1h1` can castle the king to g1 while `f1g1` can be an ordinary king step in the same position. A legacy orthodox `BoardModel.movePiece()` cannot apply that rule unaided. With `chess960=false` the orthodox castle remains `e1g1` or `e1c1`.

### Level and rating

The calibrated H64 levels run from **400 to 2800 inclusive**. The labels were anchored to Stockfish's limited-strength labels using engine games. Treat them as opponent settings in this app's pool. They are not a FIDE or Lichess rating conversion. The weak end combines deterministic node budgets and seeded move choice. The top of the limited ladder uses pure node budgets. A particular phone can take longer to complete the same budget. At Elo 1200 a normal nonterminal search has a budget of 256 nodes. Forced and terminal positions may finish sooner. Even 2800 is a capped level; `clearStrengthLimit()` selects unrestricted play. Calibration games were orthodox. Chess960 uses the same settings without a separate Chess960 rating fit.

Initialize a new player with `PlayerRating.START` (600) and zero rated games. Choose the opponent **at the start** with `PlayerRating.opponentElo(rating)` or `opponentElo(rating, offset)`, which rounds and clamps the value to 400–2800. Save that chosen Elo with the game. At its final result, pass `WIN`, `DRAW` or `LOSS` from the human player's perspective to `PlayerRating.update(oldRating, opponentElo, result, gamesAlreadyRated)`. The first 20 rated games use K=64, then K=24. Store the returned unrounded double and incremented count together, keyed to a game ID to prevent duplicate updates after an Activity recreation. A stopped search, takeback, or abandoned unrated game does not update the rating.

### Thread ownership, memory and startup

Call `startSearch` off the main thread because FEN validation, history replay and initial legal move generation happen before the method returns. The new request runs its search on a worker. `await()` blocks; capture its result off the UI thread, then post it to the existing `Handler`. On rotation, takeback or a new game, invalidate the screen's game revision before calling `stop()`. If the worker is still preparing the request, mark the revision cancelled and stop the handle as soon as preparation returns. An already-completed old handle cannot stop a newer search. Recheck the revision in the posted runnable even if the result was already available when the screen changed.

One engine accepts one search at a time. Finish or stop and await it before changing level, inspecting another position or starting a new game/search. Idle-only methods throw `IllegalStateException` on overlap. A malformed FEN, move, Elo or time argument is rejected; submit a corrected complete line. An interrupted waiter can stop the request explicitly. An unexpected worker failure is delivered as `ExecutionException`. No permanent engine thread remains after a request completes. Drop the engine reference when the retained game controller is disposed.

The facade uses an 8 MiB search hash plus search tables, board history and JVM overhead. SB0688 has 100,544 bytes of bundled weights and is loaded once per class loader. No external net file, network download or subprocess is needed. The opening book is off until the app turns it on (see Opening book). Construct the engine outside the first move's clock and consider inspecting the initial position while the screen loads. The first search also pays JVM/ART class initialization and JIT costs. A full-strength move time (25 ms through one hour) is an engine search budget, less a margin of 50 ms or half the move time, whichever is smaller (25 ms searches about 13 ms, 1,000 ms about 950 ms); loading, queueing, scheduling and delivering the result add wall time. Limited mode uses its node budget and supports an explicit stop. Profile cold start, cancellation and memory on the lowest supported phone before choosing UI timeouts.

### Opening book

The engine jar contains Rival's own opening book, `rival-book.bin`, in the standard Polyglot format. It was built from games between strong players (both rated 2300+, blitz or slower) in the Lichess database, which is released under CC0, so it can ship in the app with no licence terms or credit required. It covers the first 8 moves for each side. The book is off until the app turns it on.

**Turning it on.** Load the bundled book once, off the main thread, and give it to the engine:

```java
import com.netsensia.rivalchess.book.PolyglotBook;

engine.setOpeningBook(PolyglotBook.loadDefault());  // the book is on from now on
```

`loadDefault()` reads the book on its first call and returns the same shared instance after that (a book is immutable, so every `RivalEngine` can use it). It throws `IOException` only if the resource was stripped from the build.

A different Polyglot book can be used the same way: `PolyglotBook.load(InputStream)` (for example `context.getAssets().open("other.bin")`), `PolyglotBook.load(File)` or `PolyglotBook.fromBytes(byte[])`. These throw `IOException` if the stream fails and `IllegalArgumentException` if the data is not a sorted Polyglot book.

**Turning it off and on.** For a settings switch, keep the book loaded and switch it:

```java
engine.setOpeningBookEnabled(false);   // searches every move
engine.setOpeningBookEnabled(true);    // uses the book again
boolean usingBook = engine.isOpeningBookActive();  // true when a book is set and enabled
engine.setOpeningBook(null);           // removes the book entirely
```

Like the level, these settings are changed only while the engine is idle (they throw `IllegalStateException` during a search) and they stay in force across `newGame()`.

**What happens during play.** When the book is active and the position is an orthodox position in the book, `startSearch` returns a book move at once without searching. The `Result` then has `isBookMove()` true, status `MOVE`, zero nodes, depth and elapsed time, and a null score. Only legal moves are played, so a damaged or mismatched book entry is skipped. When the position is not in the book the engine searches as normal and `isBookMove()` is false. The engine looks the position up afresh on every move, so a game that leaves the book and later transposes back into it gets book moves again.

- **Choosing between book moves.** By default the engine picks at random in proportion to each move's Polyglot weight, so games vary. `engine.setOpeningBookSelection(PolyglotBook.Selection.BEST)` always plays the highest-weighted move instead.
- **Strength levels.** Full strength (`clearStrengthLimit()`) and levels from Elo 1400 upwards use the book. Levels below 1400 search every move, so beginner levels do not open like a master. The engine applies this itself; no app code is needed. `setOpeningBookMinElo(elo)` changes the threshold (400 uses the book at every level) if you are asked to.
- **Chess960.** Never uses the book; Polyglot books describe orthodox positions only.
- **Timing.** A book reply returns at once. If the design asks for a thinking pause before the engine's move appears, add it in the UI.
- **Listing book moves.** `book.movesFor(fen)` lists the book moves for a FEN with their weights, highest first, for any screen that needs them (an opening explorer or hints, for example). Use `inspectPosition(...).getFen()` for the current FEN.

**Memory.** A book is held in memory, about 16 bytes per entry, so it uses roughly its file size in heap, plus a temporary copy while it loads. The bundled book is 115 KB (7,354 moves in 3,333 positions).
