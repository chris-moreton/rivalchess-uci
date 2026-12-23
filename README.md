Rival Chess Java Engine
=======================

This is a UCI-compatible engine. 

## Build

    ./gradlew build

The JAR file can then be found in the build/libs directtory.
    
## Play

Detailed instructions on the Universal Chess Interface (UCI) can be found [here](http://wbec-ridderkerk.nl/html/UCIProtocol.html).

Here is a brief example of how to use the command line interface.

    Hi
    ucinewgame
    position startpos
    go depth 3
    info currmove g1h3 currmovenumber 20 depth 3 score cp 25 pv g1f3 g8f6 e2e3  time 0 nodes 113 nps 0
    bestmove g1f3
    move e2e3
    go depth 3
    info currmove g1h3 currmovenumber 20 depth 3 score cp 25 pv g1f3 g8f6 e2e3  time 1 nodes 108 nps 108000
    bestmove g1f3


### Opening book

`OwnBook` (default true) turns the opening book on or off. By default the engine uses its small built-in book.
Set `BookFile` to the path of a Polyglot `.bin` book to use that book instead; set it to `<empty>` to go back
to the built-in book. Neither book is used in Chess960, with `UCI_LimitStrength`, in analysis, pondering,
infinite or mate searches, with MultiPV above 1, or with `searchmoves`. Apps using `RivalEngine` load a book
through its own API instead; see [the Android guide](docs/android-integration.md#opening-book).
The jar also bundles a Polyglot book built from Lichess games (`PolyglotBook.loadDefault()`); how it
was built is in [tools/book](tools/book/README.md).

## Tests and releases

Every pull request runs two jobs in GitHub Actions, and both must pass before it can merge:

1. **Build and unit tests**: `./gradlew build` on JDK 17. This runs every JUnit test, including `PerftTest` and `Chess960Test`.
2. **Engine checks on the built jar**: `ci/engine-checks.sh <jar>`. This checks the bench signatures in `ci/bench-signatures.txt`, perft counts in `ci/perft.txt` (standard chess and Chess960), the UCI protocol suite in both evaluation modes, and the app example compiled against the jar alone. It also checks that every class file is Java 8 (major 52) and repeats the bench and perft checks on a Java 8 runtime.

A change to search or evaluation moves the bench signatures. Update `ci/bench-signatures.txt` in the same pull request and say why.

To run the engine checks locally you need JDK 17 and `pip install chess`:

    ./gradlew build
    ci/engine-checks.sh build/libs/rivalchess-*.jar

To release, push a tag such as `v41.0.0` (or `v41.0.0-rc1` for a candidate, which is marked as a pre-release). The release pipeline runs the same tests and checks on the tagged commit, then publishes `rivalchess-<tag>.jar` with its SHA-256, the Android integration guide and the example. The description lists the pull requests merged since the last release. Add `docs/release-notes/<tag>.md` first if you want a hand-written summary at the top.

## Search diagnostics

Run `java -jar build/libs/rivalchess-41.0.0.jar bench` or send `bench` to a UCI session.
The depth-5 signature sums the per-position node counts in `bench.fen`. Each position
starts with an empty 32 MB hash and the opening book disabled. NPS uses search time only.

Run `java -jar build/libs/rivalchess-41.0.0.jar perft 3` for the starting position
(8,902 legal leaves). Append a quoted FEN to select another position. Depth zero counts one leaf.

## Evaluation

The engine uses the bundled scalar Chess768 H64 network by default.
The UCI launcher preloads the weights and runs one silent search capped at
depth four and 1,024 nodes before reporting ready. The live game starts with its own history and hash.
Pass `--original` immediately after the jar name to use the settled handwritten
evaluator, including for `--original bench`. A UCI session uses the evaluator
chosen at startup. The in-session `bench` command uses that same selection.

The Java library also defaults to H64. To use the handwritten evaluator, create
`new Search(out, board, hashMiB, null)`. Weights are shared and read-only.
Each search owns its accumulator and transposition table.

## Limited strength

Enable `UCI_LimitStrength` and set `UCI_Elo` (400–2800), or call
`Search.setLimitStrength(true)` and `Search.setStrengthElo(elo)` in Java.
The handwritten evaluator’s public ratings use Rival self-play spacing, anchored against Stockfish 18
in a 2,100-game comparison. Rival 1400 and 1600 matched Stockfish labels of
about 1396 and 1600 respectively. Farther up the ladder, Rival 2600 matched
about Stockfish 2420 with Stockfish at 0.1 seconds per move. The comparison
covered Rival 1200–2600. In a separate H64 anchor run, Rival 1400, 1600
and 2600 corresponded to Stockfish labels of about 1364, 1672 and 2608.
H64 has its own weak-level calibration for ratings below 1136. The 1136–1200 transition and the pure-node profiles
use the same settings in both evaluators. The unrestricted engine is the default.

Levels from 1200 upward limit search by nodes per move. Below 1200 the engine
can also choose among scored alternatives. Between 1136 and 1200 it chooses
one of two profiles once per game. Send `ucinewgame` or call `Search.newGame()`
between games. For reproducible matches set `Rival_SeamSeed` (library
`setStrengthSeamSeed`) to replay the profile selection and `Rival_LimitSeed`
(`setStrengthSeed`) for move selection. The default seam seed of −1 samples a
fresh selector for each game. `Rival_LimitParams=auto` restores the Elo table
after a raw node/temperature/candidate override.

### Chess960

Set `UCI_Chess960` to `true` before sending the starting FEN. In this mode
castling is the king moving to its own rook's starting square, in both
directions of the UCI protocol. For example, with a king on f1 and rook on h1,
`f1g1` is a king step and `f1h1` is castling. Supply the randomized position
with `position fen`; `startpos` still selects the traditional array.
Shredder-FEN file letters identify each eligible rook. X-FEN K/Q use the
outermost rook on the indicated side of the king. An explicit file selects
an inner rook when needed. The engine emits file letters in Chess960 mode
and bypasses the orthodox opening book. The same H64 evaluation is used.

For a move-generation check, run `java -jar rivalchess.jar perft960 5 "FEN"`
with the desired six-field FEN. The normal `perft` command uses orthodox rules.

For Android game controllers, use the Java-facing `RivalEngine` facade.
The migration guide maps the 1.7 calls, including history replay, cancellation,
Chess960 moves and player ratings. [Android integration guide](docs/android-integration.md)
