import com.netsensia.rivalchess.api.RivalEngine;
import com.netsensia.rivalchess.engine.rating.GameResult;
import com.netsensia.rivalchess.engine.rating.PlayerRating;
import java.util.ArrayList;
import java.util.List;

public final class RivalAppExample {
    // Run on the app's background dispatcher, including construction and await().
    public static void main(String[] args) throws Exception {
        RivalEngine engine = new RivalEngine();
        engine.newGame();
        double player = PlayerRating.START;
        int ratedGames = 0;
        int opponent = PlayerRating.opponentElo(player);
        engine.setStrengthElo(opponent);

        String initial = RivalEngine.START_FEN;
        List<String> moves = new ArrayList<>();
        moves.add("e2e4");
        RivalEngine.Position before = engine.inspectPosition(initial, moves, false);
        RivalEngine.Request request = engine.startSearch(initial, moves, false, 250);
        RivalEngine.Result reply = request.await();
        if (reply.getStatus() != RivalEngine.Status.MOVE || !before.getLegalMoves().contains(reply.getMove())) {
            throw new AssertionError("Expected a legal engine move");
        }
        moves.add(reply.getMove());
        System.out.println("Opponent " + opponent + ", reply " + reply.getMove() + ", nodes " + reply.getNodes());
        System.out.println(engine.inspectPosition(initial, moves, false).getFen());

        // In a real game do this once, only after the result is final. Example assumes a draw.
        double updated = PlayerRating.update(player, opponent, GameResult.DRAW, ratedGames);
        System.out.println("Save together: rating " + updated + ", games " + (ratedGames + 1));

        engine.newGame();
        engine.clearStrengthLimit();
        RivalEngine.Request timed = engine.startSearch(initial, moves, false, 750);
        RivalEngine.Result full = timed.await();
        if (full.getDepth() <= 1 || full.getNodes() <= 55) throw new AssertionError("Timed search ended shallow");
        System.out.println("Unrestricted timed search: depth " + full.getDepth() + ", nodes " + full.getNodes());

        RivalEngine.Request cancelled = engine.startSearch(initial, moves, false, 30000);
        cancelled.stop();
        if (cancelled.await().getStatus() != RivalEngine.Status.STOPPED) throw new AssertionError("Expected stop");

        String frc = "4k3/8/8/8/8/8/8/5K1R w H - 0 1";
        moves.clear();
        moves.add("f1h1");
        System.out.println("After Chess960 O-O: " + engine.inspectPosition(frc, moves, true).getFen());
    }
}
