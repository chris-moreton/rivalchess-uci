#!/usr/bin/env python3
"""Black-box UCI acceptance. Requires python-chess; usage: python protocol_test.py JAR [JAVA] [--original]."""
import argparse
import queue
import re
import subprocess
import threading
import time

import chess


def start(jar, java, original=False):
    return subprocess.Popen([java, "-XX:ActiveProcessorCount=1", "-XX:+UseSerialGC", "-Xmx512m",
                             "-jar", jar] + (["--original"] if original else []), stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                            text=True, bufsize=1)


class Driver:
    def __init__(self, proc):
        self.p = proc
        self.q = queue.Queue()
        self.board = chess.Board()
        self.bounds = set()
        def reader():
            for line in proc.stdout:
                self.q.put(line.rstrip())
            self.q.put(None)
        threading.Thread(target=reader, daemon=True).start()

    def send(self, text):
        print(">", text, flush=True)
        self.p.stdin.write(text + "\n")
        self.p.stdin.flush()

    def read(self, seconds):
        line = self.q.get(timeout=seconds)
        assert line is not None, "unexpected EOF"
        print("<", line, flush=True)
        if "bound " in line:
            self.bounds.update(re.findall(r"\b(?:upper|lower)bound\b", line))
        if " pv " in line:
            board = self.board.copy()
            for token in line.split(" pv ")[1].split():
                board.push_uci(token)
        if " wdl " in line:
            triple = list(map(int, re.search(r" wdl (\d+ \d+ \d+)", line)[1].split()))
            assert sum(triple) == 1000
        return line

    def until(self, prefix, seconds=12):
        result = []
        end = time.monotonic() + seconds
        while True:
            result.append(self.read(max(.001, end - time.monotonic())))
            if result[-1].startswith(prefix):
                return result

    def held(self, seconds):
        end = time.monotonic() + seconds
        while end > time.monotonic():
            try:
                line = self.read(end - time.monotonic())
            except queue.Empty:
                break
            assert not line.startswith("bestmove"), "early bestmove"

    def pos(self, fen=None, moves=(), chess960=False):
        self.board = chess.Board(fen, chess960=chess960) if fen else chess.Board(chess960=chess960)
        for token in moves:
            self.board.push_uci(token)
        suffix = " moves " + " ".join(moves) if moves else ""
        self.send(("position fen " + fen if fen else "position startpos") + suffix)

    def finish(self, allowed=None, terminal=False):
        lines = self.until("bestmove ")
        tokens = lines[-1].split()
        if terminal:
            assert tokens == ["bestmove", "(none)"] and not any(self.board.legal_moves)
        else:
            board = self.board.copy()
            board.push_uci(tokens[1])
            if allowed:
                assert tokens[1] in allowed
            if len(tokens) > 2:
                assert len(tokens) == 4 and tokens[2] == "ponder"
                board.push_uci(tokens[3])
        return lines

    def option(self, name, value=""):
        self.send(f"setoption name {name}" + (f" value {value}" if value else ""))


def exercise(d, original=False):
    d.send("   ignored\tuci    ")
    ids = d.until("uciok")
    opts = {line[12:].split(" type ")[0]: line for line in ids if line.startswith("option name ")}
    assert set(opts) == {"Hash", "Clear Hash", "OwnBook", "BookFile", "Ponder", "MultiPV", "UCI_Chess960", "UCI_AnalyseMode",
                         "UCI_ShowWDL", "Move Overhead", "UCI_LimitStrength", "UCI_Elo", "UCI_Opponent",
                         "UCI_EngineAbout", "Rival_LimitParams", "Rival_LimitSeed", "Rival_SeamSeed", "Rival_MinMoveMs"}
    d.send("debug on")
    d.until("info string debug")
    d.send("register name Chris code ignored")
    d.until("info string")
    d.send("debug off")
    d.send("register later")
    d.send("ignored isready")
    assert d.until("readyok") == ["readyok"]
    d.option("UCI_Opponent", "GM 2500 human Example Player")
    d.option("UCI_EngineAbout", "ignored")
    d.option("Hash", "1")
    d.option("Clear Hash")
    d.option("OwnBook", "false")
    d.option("MultiPV", "99")
    d.until("info string invalid")
    d.option("Unknown option with spaces", "ignored")
    d.option("Move  Overhead", "0")
    d.option("Ponder", "true")
    d.option("UCI_ShowWDL", "true")
    d.send("ucinewgame")
    d.pos()
    d.send("go nodes 1")
    line = d.finish()[-2]
    assert " score " not in line and " nodes 1 " in line and " time " in line and " nps " in line
    d.send("ucinewgame")
    d.pos()
    d.send("go nodes 32")
    lines = d.finish()
    assert re.search(r" score cp -?\d+ lowerbound ", lines[-2])
    assert " nodes 32 " in lines[-2] and lines[-2].split(" pv ")[1].split()[0] == lines[-1].split()[1]
    d.send("ucinewgame")
    d.pos(moves=["e2e4", "e7e5"])
    for bad in ("position fen x", "position fen 8/8/8/8/8/8/8/8 w - - 0 1",
                "position startpos moves d2d4 a9a1", "position startpos moves d2d4 e2e4"):
        d.send(bad)
        d.until("info string invalid position")
    d.send("go searchmoves g1f3 f1c4 unknown depth 4 stray nodes invalid")
    first = d.finish({"g1f3", "f1c4"})
    assert " ponder " in first[-1]
    assert all(k in first[-2] for k in ("seldepth", "time", "nodes", "nps", "hashfull", "score", "wdl", "pv"))
    d.send("go searchmoves a1a8 depth 2")
    d.until("info string searchmoves")
    d.send("go nodes 1 searchmoves b1c3")
    d.finish({"b1c3"})
    d.option("MultiPV", "3")
    d.option("UCI_AnalyseMode", "true")
    d.option("OwnBook", "true")
    d.pos()
    d.send("go depth 3 searchmoves e2e4 d2d4 g1f3 c2c4")
    lines = d.finish()
    last = lines[-4:-1]
    assert [int(re.search(r"multipv (\d+)", x)[1]) for x in last] == [1, 2, 3]
    scores = [int(re.search(r"score cp (-?\d+)", x)[1]) for x in last]
    moves = [x.split(" pv ")[1].split()[0] for x in last]
    assert scores == sorted(scores, reverse=True) and len(set(moves)) == 3
    assert set(moves) <= {"e2e4", "d2d4", "g1f3", "c2c4"} and moves[0] == lines[-1].split()[1]
    d.send("go depth 2 searchmoves h2h4")
    assert len([x for x in d.finish({"h2h4"})[-2:] if " multipv 1 " in x]) == 1
    d.option("MultiPV", "1")
    d.option("UCI_AnalyseMode", "false")
    d.option("OwnBook", "false")
    d.option("Rival_LimitParams", "256,100,4")
    d.option("Rival_LimitSeed", "17")
    d.option("Rival_MinMoveMs", "0")
    d.option("UCI_Elo", "900")
    d.option("UCI_LimitStrength", "true")
    d.send("go searchmoves h2h4 a2a4")
    limited = d.finish({"h2h4", "a2a4"})
    assert re.search(r" nodes 256 ", limited[-2])
    d.option("Rival_LimitParams", "auto")
    noisy = [(400, 261), (600, 450), (800, 926), (968, 1645), (1000, 1830)] if original else [
        (400, 376), (600, 608), (800, 1125), (968, 2155), (1000, 2222)]
    for elo, budget in noisy + [(1200, 256), (1400, 512), (1600, 1065), (2600, 48120)]:
        d.option("UCI_Elo", str(elo))
        d.send("ucinewgame")
        d.pos()
        d.send("go nodes 262144")
        assert f" nodes {budget} " in d.finish()[-2]
    d.option("UCI_LimitStrength", "false")
    d.pos("7k/8/5KQ1/8/8/8/8/8 w - - 0 1")
    d.send("go mate 1")
    line = d.finish()
    b = d.board.copy()
    b.push_uci(line[-1].split()[1])
    assert b.is_checkmate() and "score mate 1" in line[-2]
    d.send("go searchmoves g6g1 mate 1")
    assert "score mate 1" not in d.finish({"g6g1"})[-2]
    d.pos("7k/8/5K2/8/8/8/3Q4/8 w - - 0 1")
    d.send("go mate 1")
    assert "score mate" not in d.finish()[-2]
    d.send("go mate 2")
    solved = d.finish()
    assert "score mate 2 " in solved[-2]
    b = d.board.copy()
    for move in solved[-2].split(" pv ")[1].split():
        b.push_uci(move)
    assert b.is_checkmate() and len(b.move_stack) == 3
    for fen in ("7k/6Q1/5K2/8/8/8/8/8 b - - 0 1", "7k/5Q2/6K1/8/8/8/8/8 b - - 0 1"):
        d.pos(fen)
        d.send("go ponder depth 1")
        d.held(.12)
        d.send("isready")
        assert d.until("readyok")[-1] == "readyok"
        d.send("ponderhit")
        d.finish(terminal=True)
    d.pos()
    d.send("go ponder movetime 120")
    d.held(.28)
    d.send("isready")
    assert "bestmove" not in " ".join(d.until("readyok"))
    t = time.monotonic()
    d.send("ponderhit")
    hit = d.finish()
    assert .055 < time.monotonic() - t < 2.0 and int(re.search(r" nodes (\d+)", hit[-2])[1]) > 100
    d.send("go ponder depth 1")
    d.held(.1)
    d.send("stop")
    d.finish()
    d.send("go infinite depth 1")
    d.held(.12)
    d.send("stop")
    d.finish()
    d.send("go infinite")
    d.until("info depth", seconds=8)
    end = time.monotonic() + 6
    while True:
        if " currmovenumber " in d.read(end - time.monotonic()):
            break
    d.send("stop")
    d.finish()
    d.send("go infinite")
    d.send("go depth 1 searchmoves a2a3")
    d.finish()
    d.finish({"a2a3"})
    d.send("go infinite")
    d.option("Clear Hash")
    d.finish()
    d.send("go infinite")
    d.send("position startpos moves g1f3")
    d.finish()
    d.board.push_uci("g1f3")
    d.send("go btime 1000 wtime 1000 binc 5 winc 5 movestogo 3")
    d.finish()
    d.option("Move Overhead", "500")
    d.pos()
    d.send("go movetime 200")
    shortened = d.finish()
    assert int(re.search(r" time (\d+)", shortened[-2])[1]) < 110
    d.option("Move Overhead", "0")
    d.send("go movetime 200")
    full = d.finish()
    assert 150 <= int(re.search(r" time (\d+)", full[-2])[1]) < 1500
    d.option("UCI_ShowWDL", "false")
    d.pos("8/P7/8/8/8/8/1k6/7K w - - 0 1")
    d.send("go depth 3 searchmoves a7a8n")
    assert " wdl " not in d.finish({"a7a8n"})[-2]
    # H64 fails low on this endgame at depth two. A fixed depth avoids relying on a timed search.
    d.send("ucinewgame")
    d.pos("5k2/5p1p/p3B1p1/P5P1/3K1P1P/8/8/8 b - - 0 1")
    d.send("go depth 5")
    d.finish()
    assert d.bounds == {"lowerbound", "upperbound"}, d.bounds
    # Every PV, ponder and best move is replayed on the independent variant board.
    d.option("UCI_Chess960", "true")
    d.option("Ponder", "true")
    d.send("ucinewgame")
    for fen, castle in [
        ("4k3/8/8/8/8/8/8/6KR w K - 0 1", "g1h1"),  # stationary king
        ("4k3/8/8/8/8/8/8/4KR2 w F - 0 1", "e1f1"),  # stationary rook
        ("4k3/8/8/8/8/8/8/2RK4 w C - 0 1", "d1c1"),  # swap
        ("1rk5/8/8/8/8/8/8/4K3 b q - 0 14", "c8b8"),
    ]:
        d.pos(fen, chess960=True)
        d.send("go depth 3 searchmoves " + castle)
        lines = d.finish({castle})
        assert lines[-2].split(" pv ")[1].split()[0] == castle
        d.pos(fen, [castle], chess960=True)
        d.send("go depth 3")
        d.finish()
    fen = "4k3/8/8/8/8/8/8/5K1R w H - 0 1"
    d.pos(fen, chess960=True)
    d.option("MultiPV", "2")
    d.send("go depth 3 searchmoves f1g1 f1h1")
    lines = d.finish({"f1g1", "f1h1"})
    assert {s.split(" pv ")[1].split()[0] for s in lines[-3:-1]} == {"f1g1", "f1h1"}
    d.send("position fen " + fen.replace(" w H ", " w A "))
    d.until("info string invalid position")
    d.send("go depth 2 searchmoves f1h1")
    d.finish({"f1h1"})
    d.option("UCI_Chess960", "false")
    d.option("MultiPV", "1")
    d.pos("4k3/8/8/8/8/8/8/4K2R w K - 0 1")
    d.send("go depth 2 searchmoves e1g1")
    d.finish({"e1g1"})
    d.send("quit")
    assert d.p.wait(timeout=5) == 0
    print("PASS all protocol cases; independent python-chess replay of every emitted PV and ponder.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("jar")
    parser.add_argument("java", nargs="?", default="java")
    parser.add_argument("--original", action="store_true")
    args = parser.parse_args()
    proc = start(args.jar, args.java, args.original)
    try:
        exercise(Driver(proc), args.original)
    finally:
        if proc.poll() is None:
            proc.kill()
        proc.wait()
