package com.netsensia.rivalchess.uci;

import com.netsensia.rivalchess.engine.search.Search;
import com.netsensia.rivalchess.engine.eval.NnueNetwork;
import java.util.Arrays;
import static com.netsensia.rivalchess.config.HashKt.DEFAULT_HASHTABLE_SIZE_MB;
import static com.netsensia.rivalchess.consts.GameKt.FEN_START_POS;

import com.netsensia.rivalchess.engine.board.EngineBoard;
import com.netsensia.rivalchess.model.Board;

public final class RivalUCI {
    private RivalUCI() {}

    /** Compatibility entry point. UCI output is now published by the search thread at the root. */
    @Deprecated
    public static void startEngineTimer(Search rivalSearch) {
        rivalSearch.setUciMode(true);
    }

    public static void main(String[] args) {

        boolean handwritten = args.length > 0 && args[0].equals("--original");
        if (handwritten) args = Arrays.copyOfRange(args, 1, args.length);
        if (args.length == 1 && args[0].equals("bench")) {
            EngineDiagnostics.bench(System.out, handwritten ? null : NnueNetwork.getBundled());
            return;
        }
        if (args.length >= 1 && (args[0].equals("perft") || args[0].equals("perft960"))) {
            if (args.length < 2) throw new IllegalArgumentException("usage: perft DEPTH [FEN]");
            StringBuilder fen = new StringBuilder();
            for (int i = 2; i < args.length; i++) {
                if (i > 2) fen.append(' ');
                fen.append(args[i]);
            }
            EngineBoard board = new EngineBoard();
            board.setFen(args.length == 2 ? FEN_START_POS : fen.toString(), args[0].equals("perft960"));
            int depth = Integer.parseInt(args[1]);
            System.out.println("perft depth " + depth + " nodes " + EngineDiagnostics.perft(board, depth));
            return;
        }
        NnueNetwork network = handwritten ? null : NnueNetwork.getBundled();
        EngineDiagnostics.prepareUci(network);
        Search rivalSearch = new Search(System.out, Board.fromFen(FEN_START_POS), DEFAULT_HASHTABLE_SIZE_MB, network);
        int timeMultiple;
        if (args.length > 1 && args[0].equals("tm")) {
            timeMultiple = Integer.parseInt(args[1]);
        } else {
            timeMultiple = 1;
        }

        rivalSearch.setUciMode(true);

        new Thread(rivalSearch).start();

        @SuppressWarnings("squid:S106")
        UCIController uciController = new UCIController(
                rivalSearch,
                timeMultiple,
                System.out);

        new Thread(uciController).start();
    }
}
