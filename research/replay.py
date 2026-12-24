"""Replay timestamped binary contract opportunities with observed executable prices."""
import argparse
import csv
import html
import json
import math
from pathlib import Path


def replay(rows, capital, stake, threshold, latency):
    cash = capital
    pending = []
    trades = []
    scores = []
    seen = set()

    def settle(until):
        nonlocal cash, pending
        for close, trade, payout in sorted(pending, key=lambda item: item[0]):
            if close <= until:
                cash += payout
                trade["cash_after_settlement"] = cash
                trades.append(trade)
        pending = [item for item in pending if item[0] > until]

    ordered = sorted(rows, key=lambda row: int(row["execution_ms"]))
    for row in ordered:
        decision, available, execution, close = (
            int(row[field]) for field in
            ("decision_ms", "features_available_ms", "execution_ms", "settlement_ms")
        )
        p, ask, costs, depth, outcome = (
            float(row[field]) for field in
            ("probability", "ask", "cost_per_share", "available_shares", "payout")
        )
        if not all(math.isfinite(value) for value in (p, ask, costs, depth, outcome)):
            raise ValueError("Non-finite market data")
        if not (0 <= p <= 1 and 0 < ask < 1 and costs >= 0 and depth >= 0 and outcome in (0, 1)):
            raise ValueError("Invalid probability, quote, depth, or payout")
        if not (available <= decision and decision + latency <= execution < close):
            raise ValueError("Feature, execution, or settlement timestamp violates replay ordering")
        settle(execution)
        scores.append(((p - outcome) ** 2, -math.log(max(1e-15, p if outcome else 1 - p))))
        price = ask + costs
        shares = min(depth, stake / price, cash / price)
        if row["market_id"] in seen or shares <= 0 or p - price < threshold:
            continue
        seen.add(row["market_id"])
        cash -= shares * price
        trade = {**row, "shares": shares, "net_ev": p - price, "pnl": shares * (outcome - price)}
        pending.append((close, trade, shares * outcome))
    settle(math.inf)
    winnings = sum(max(0, trade["pnl"]) for trade in trades)
    losses = -sum(min(0, trade["pnl"]) for trade in trades)
    report = {
        "opportunities": len(ordered), "trades": len(trades), "starting_capital": capital,
        "net_pnl": cash - capital, "roi": cash / capital - 1,
        "profit_factor": winnings / losses if losses else None,
        "win_rate": sum(trade["pnl"] > 0 for trade in trades) / len(trades) if trades else None,
        "brier": sum(score[0] for score in scores) / len(scores) if scores else None,
        "log_loss": sum(score[1] for score in scores) / len(scores) if scores else None,
    }
    return report, trades


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("opportunities", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--capital", type=float, default=1000)
    parser.add_argument("--stake", type=float, default=10)
    parser.add_argument("--ev", type=float, default=0.01)
    parser.add_argument("--latency-ms", type=int, default=250)
    args = parser.parse_args()
    if not all(math.isfinite(value) and value > 0 for value in (args.capital, args.stake, args.ev)):
        parser.error("capital, stake and minimum EV must be finite and positive")
    if args.latency_ms < 0:
        parser.error("latency must be nonnegative")
    with args.opportunities.open(newline="", encoding="utf-8") as source:
        reader = csv.DictReader(source)
        rows = list(reader)
        fields = reader.fieldnames or []
    if not rows:
        parser.error("No historical opportunities supplied")
    report, trades = replay(rows, args.capital, args.stake, args.ev, args.latency_ms)
    args.output.mkdir(parents=True, exist_ok=True)
    payload = json.dumps(report, indent=2, allow_nan=False)
    (args.output / "report.json").write_text(payload, encoding="utf-8")
    (args.output / "report.html").write_text(
        "<!doctype html><meta charset=utf-8><title>Replay report</title><h1>Replay report</h1><pre>"
        + html.escape(payload) + "</pre>", encoding="utf-8"
    )
    with (args.output / "trades.csv").open("w", newline="", encoding="utf-8") as target:
        writer = csv.DictWriter(target, fields + ["shares", "net_ev", "pnl", "cash_after_settlement"])
        writer.writeheader()
        writer.writerows(trades)


if __name__ == "__main__":
    main()
