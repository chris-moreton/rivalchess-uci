package com.netsensia.rivalchess.uci;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;

import com.netsensia.rivalchess.config.BuildInfo;
import com.netsensia.rivalchess.config.Uci;
import com.netsensia.rivalchess.model.Colour;
import com.netsensia.rivalchess.engine.search.Search;
import com.netsensia.rivalchess.engine.search.StrengthParameters;
import com.netsensia.rivalchess.exception.IllegalFenException;
import com.netsensia.rivalchess.model.Board;
import com.netsensia.rivalchess.model.util.FenUtils;
import com.netsensia.rivalchess.util.ChessBoardConversionKt;
import org.slf4j.LoggerFactory;
import org.slf4j.Logger;

import static com.netsensia.rivalchess.config.HashKt.DEFAULT_HASHTABLE_SIZE_MB;
import static com.netsensia.rivalchess.config.LimitKt.MAX_SEARCH_DEPTH;
import static com.netsensia.rivalchess.config.LimitKt.MAX_SEARCH_MILLIS;
import static com.netsensia.rivalchess.consts.GameKt.FEN_START_POS;

public class UCIController implements Runnable {

    private static final Logger LOGGER = LoggerFactory.getLogger(UCIController.class);

    private int whiteTime;
    private int blackTime;
    private int whiteInc;
    private int blackInc;
    private int movesToGo;
    private int maxDepth;
    private long maxNodes;
    private int moveTime;
    private boolean isInfinite;

    private final Search search;
    private final int timeMultiple;
    private final PrintStream printStream;

    public UCIController(Search engine, int timeMultiple, PrintStream printStream) {
        search = engine;
        this.timeMultiple = timeMultiple;
        this.printStream = printStream;
    }

    @Override
    public void run() {
        printStream.println("Welcome to Rival Chess UCI (" + BuildInfo.BUILD.getValue() + ")");

        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        String s;

        try {
            while ((s = in.readLine()) != null) {
                processUCICommand(s);
            }
        } catch (IOException | NumberFormatException e) {
            LOGGER.info(e.getMessage());
        }
    }

    public void processUCICommand(String s) {
        if (s.trim().length() != 0) {
            String[] parts = s.trim().split("\\s+");
            if (parts.length > 0) {
                if (parts[0].equals("bench")) {
                    waitForSearchToComplete();
                    EngineDiagnostics.bench(printStream);
                    return;
                }
                handleIfUciCommand(parts);
                handleIfIsReadyCommand(parts);
                handleIfUciNewGameCommand(parts);
                handleIfPositionCommand(s, parts);
                handleIfGoCommand(parts);
                handleIfSetOptionCommand(parts);
                handleIfStopCommand(parts);
                handleIfQuitCommand(parts);
            }
        }
    }

    private void handleIfQuitCommand(String[] parts) {
        if (parts[0].equals("quit")) {
            search.quit();
            System.exit(0);
        }
    }

    private void handleIfStopCommand(String[] parts) {
        if (parts[0].equals("stop")) {
            search.stopSearch();
            waitForSearchToComplete();
        }
    }

    private void handleIfSetOptionCommand(String[] parts) {
        if (parts[0].equals("setoption")) {
            handleIfSetOptionNameCommand(parts);
        }
    }

    private void handleIfSetOptionNameCommand(String[] parts) {
        if (parts.length >= 4 && parts[1].equals("name")) {
            if (parts.length >= 5 && parts[3].equals("value") && setStrengthOption(parts[2], parts[4])) return;
            handleIfSetOptionNameClearHashCommand(parts);
            handleIfSetOptionHashValueCommand(parts);
            handleIfSetOptionOwnBookCommand(parts);
        }
    }

    private boolean setStrengthOption(String name, String value) {
        try {
            if (name.equalsIgnoreCase("UCI_LimitStrength")) {
                if (!value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false"))
                    throw new IllegalArgumentException();
                search.setLimitStrength(Boolean.parseBoolean(value));
            } else if (name.equalsIgnoreCase("UCI_Elo")) {
                search.setStrengthElo(Integer.parseInt(value));
            } else if (name.equalsIgnoreCase("Rival_LimitParams")) {
                if (value.equalsIgnoreCase("auto")) {
                    search.setStrengthOverride(null);
                } else {
                    String[] fields = value.split(",", -1);
                    if (fields.length != 3) throw new IllegalArgumentException();
                    search.setStrengthOverride(new StrengthParameters(Integer.parseInt(fields[0]),
                            Integer.parseInt(fields[1]), Integer.parseInt(fields[2])));
                }
            } else if (name.equalsIgnoreCase("Rival_LimitSeed")) {
                int seed = Integer.parseInt(value);
                if (seed < 0) throw new IllegalArgumentException();
                search.setStrengthSeed(seed);
            } else if (name.equalsIgnoreCase("Rival_MinMoveMs")) {
                search.setStrengthDelayMillis(Integer.parseInt(value));
            } else {
                return false;
            }
        } catch (IllegalArgumentException ex) {
            printStream.println("info string invalid value for " + name);
        }
        return true;
    }

    private void handleIfSetOptionOwnBookCommand(String[] parts) {
        if (parts.length >= 5 && parts[2].equals("OwnBook") && parts[3].equals("value")) {
            search.setUseOpeningBook(parts[4].equals("true"));
        }
    }

    private void handleIfSetOptionHashValueCommand(String[] parts) {
        if (parts.length >= 5 && parts[2].equals("Hash") && parts[3].equals("value")) {
            search.setHashSizeMB(Integer.parseInt(parts[4]));
        }
    }

    private void handleIfSetOptionNameClearHashCommand(String[] parts) {
        if (parts[2].equals("Clear") && parts[3].equals("Hash")) {
            search.clearHash();
        }
    }

    private void handleIfGoCommand(String[] parts) {

        if (parts[0].equals("go")) {
            whiteTime = -1;
            blackTime = -1;
            whiteInc = -1;
            blackInc = -1;
            movesToGo = 0;
            moveTime = -1;
            isInfinite = false;
            maxDepth = -1;
            maxNodes = -1;
            for (int i = 1; i < parts.length; i++) {
                handleIfGoWtime(parts, i);
                handleIfGoBtime(parts, i);
                handleIfGoWinc(parts, i);
                handleIfGoBinc(parts, i);
                handleIfGoMovesTogo(parts, i);
                handleIfGoDepth(parts, i);
                handleIfGoNodes(parts, i);
                handleIfGoMoveTime(parts, i);
                handleIfGoInfinite(parts, i);
            }

            setSearchOptions();

            search.startSearch();
        }
    }

    private void setSearchOptions() {
        search.setNodesToSearch(maxNodes > 0 ? maxNodes : Long.MAX_VALUE);
        search.setSearchDepth(maxDepth > 0 ? maxDepth : MAX_SEARCH_DEPTH - 2);
        if (isInfinite) {
            search.setMillisToThink(MAX_SEARCH_MILLIS);
        } else if (moveTime != -1 || maxNodes != -1 || maxDepth != -1) {
            search.setMillisToThink(moveTime != -1 ? moveTime : MAX_SEARCH_MILLIS);
        } else if (whiteTime != -1) {
            int calcTime = (search.getMover() == Colour.WHITE ? whiteTime : blackTime) / (movesToGo == 0 ? 120 : movesToGo);
            int guaranteedTime = (search.getMover() == Colour.WHITE ? whiteInc : blackInc);
            int timeToThink = calcTime + guaranteedTime - Uci.UCI_TIMER_SAFTEY_MARGIN_MILLIS.getValue();
            search.setMillisToThink(timeToThink);
        }
    }

    private void handleIfGoInfinite(String[] parts, int i) {
        if (parts[i].equals("infinite")) {
            isInfinite = true;
        }
    }

    private void handleIfGoMoveTime(String[] parts, int i) {
        if (parts[i].equals("movetime")) {
            moveTime = Integer.parseInt(parts[i + 1]) * timeMultiple;
        }
    }

    private void handleIfGoNodes(String[] parts, int i) {
        if (parts[i].equals("nodes")) {
            maxNodes = Long.parseLong(parts[i + 1]);
        }
    }

    private void handleIfGoDepth(String[] parts, int i) {
        if (parts[i].equals("depth")) {
            maxDepth = Integer.parseInt(parts[i + 1]);
        }
    }

    private void handleIfGoMovesTogo(String[] parts, int i) {
        if (parts[i].equals("movestogo")) {
            movesToGo = Integer.parseInt(parts[i + 1]);
        }
    }

    private void handleIfGoBinc(String[] parts, int i) {
        if (parts[i].equals("binc")) {
            blackInc = Integer.parseInt(parts[i + 1]);
        }
    }

    private void handleIfGoWinc(String[] parts, int i) {
        if (parts[i].equals("winc")) {
            whiteInc = Integer.parseInt(parts[i + 1]);
        }
    }

    private void handleIfGoBtime(String[] parts, int i) {
        if (parts[i].equals("btime")) {
            blackTime = Integer.parseInt(parts[i + 1]);
        }
    }

    private void handleIfGoWtime(String[] parts, int i) {
        if (parts[i].equals("wtime")) {
            whiteTime = Integer.parseInt(parts[i + 1]);
        }
    }

    private void handleIfPositionCommand(String s, String[] parts) {

        if (parts[0].equals("position")) {
            waitForSearchToComplete();

            try {
                search.setBoard(getBoardModel(s, parts));

                playMovesFromPosition(parts);

            } catch (IllegalFenException e) {
                this.printStream.println("Illegal fen");
            }

        }
    }

    private void playMovesFromPosition(String[] parts) {
        final int l = parts.length;

        if (l > 2) {
            for (int pos = 2; pos < l; pos++) {
                if (parts[pos].equals("moves")) {
                    for (int i = pos + 1; i < l; i++) {
                        search.makeMove(ChessBoardConversionKt.getEngineMoveFromSimpleAlgebraic(parts[i]).compact);
                    }
                    break;
                }
            }
        }
    }

    private Board getBoardModel(String s, String[] parts) throws IllegalFenException {
        Board board;
        if (parts[1].equals("startpos")) {
            board = FenUtils.getBoardModel(FEN_START_POS);
        } else {
            board = FenUtils.getBoardModel(s.substring(12).trim());
        }
        return board;
    }

    private void handleIfUciNewGameCommand(String[] parts) {
        if (parts[0].equals("ucinewgame")) {
            waitForSearchToComplete();
            search.newGame();
        }
    }

    private void handleIfIsReadyCommand(String[] parts) {
        if (parts[0].equals("isready")) {
            printStream.println("readyok");
        }
    }

    private void handleIfUciCommand(String[] parts) {
        if (parts[0].equals("uci")) {
            printStream.println("id name Rival (build " + BuildInfo.BUILD.getValue() + ")");
            printStream.println("id author Chris Moreton");
            printStream.println("option name Hash type spin default " + DEFAULT_HASHTABLE_SIZE_MB + " min 1 max 256");
            printStream.println("option name OwnBook type check default true");
            printStream.println("option name UCI_LimitStrength type check default false");
            printStream.println("option name UCI_Elo type spin default " + StrengthParameters.DEFAULT_ELO
                    + " min " + StrengthParameters.MIN_ELO + " max " + StrengthParameters.MAX_ELO);
            printStream.println("option name Rival_LimitParams type string default auto");
            printStream.println("option name Rival_LimitSeed type spin default 1 min 0 max 2147483647");
            printStream.println("option name Rival_MinMoveMs type spin default 40 min 0 max 2000");
            printStream.println("uciok");
        }
    }

    public void waitForSearchToComplete() {
        search.stopAndWait();
    }


}
