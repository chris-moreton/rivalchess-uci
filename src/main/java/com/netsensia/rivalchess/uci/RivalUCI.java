package com.netsensia.rivalchess.uci;

import com.netsensia.rivalchess.config.Uci;
import com.netsensia.rivalchess.engine.search.Search;

import com.netsensia.rivalchess.engine.board.EngineBoard;
import com.netsensia.rivalchess.model.Board;
import java.util.Timer;

public final class RivalUCI {
    private RivalUCI() {}

    public static void startEngineTimer(Search rivalSearch) {
        rivalSearch.setUciMode(true);
        EngineMonitor monitor = new EngineMonitor(rivalSearch);
        new Timer().schedule(monitor, Uci.UCI_TIMER_INTERVAL_MILLIS.getValue(), Uci.UCI_TIMER_INTERVAL_MILLIS.getValue());
    }

    public static void main(String[] args) {

        if (args.length == 1 && args[0].equals("bench")) {
            EngineDiagnostics.bench(System.out);
            return;
        }
        if (args.length >= 1 && args[0].equals("perft")) {
            if (args.length < 2) throw new IllegalArgumentException("usage: perft DEPTH [FEN]");
            StringBuilder fen = new StringBuilder();
            for (int i = 2; i < args.length; i++) {
                if (i > 2) fen.append(' ');
                fen.append(args[i]);
            }
            EngineBoard board = args.length == 2 ? new EngineBoard() : new EngineBoard(Board.fromFen(fen.toString()));
            int depth = Integer.parseInt(args[1]);
            System.out.println("perft depth " + depth + " nodes " + EngineDiagnostics.perft(board, depth));
            return;
        }
        Search rivalSearch = new Search(System.out);
        int timeMultiple;
        if (args.length > 1 && args[0].equals("tm")) {
            timeMultiple = Integer.parseInt(args[1]);
        } else {
            timeMultiple = 1;
        }

        startEngineTimer(rivalSearch);
        rivalSearch.setHashSizeMB(32);

        new Thread(rivalSearch).start();

        @SuppressWarnings("squid:S106")
        UCIController uciController = new UCIController(
                rivalSearch,
                timeMultiple,
                System.out);

        new Thread(uciController).start();
    }
}
