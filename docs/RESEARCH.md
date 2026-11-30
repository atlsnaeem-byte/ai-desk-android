# Historical binary contract replay

Run from the repository root with Python 3.

    py -B research/replay.py opportunities.csv reports

Supply one row per evaluated opportunity, aligned to the selected contract side. Required columns are market_id, decision_ms, features_available_ms, execution_ms, settlement_ms, probability, ask, cost_per_share, available_shares and payout. Times are Unix milliseconds. Payout is the official binary settlement for that side. Execution price and available shares must come from an observed venue snapshot available at the simulated execution time. Cost per share includes estimated fees and price impact beyond the recorded ask. Use a separate run for each strategy and model version. Record upstream datasets, time ranges and label provenance alongside each run.

Binance spot and futures trades, candles and one-second bars can feed upstream feature generation. A prediction exchange order book and official settlement are separate inputs. The CLI requires the joined observations and keeps capital reserved across overlapping trades. It emits JSON and HTML summaries plus a trade CSV. This initial replay supports binary payouts and hold-to-settlement. Independent training, purged walk-forward folds, dedicated comparison baselines and calibration charts remain to be implemented.

Use a forward paper run to collect immutable decision, quote, feature availability, result and model-version records. Set the evaluation period and minimum sample size before inspecting returns. Evaluate probability calibration and net returns after costs on a chronological holdout. Retain quote failures, unfilled opportunities and settlement delays in the dataset. Review sensitivity to fees and latency and require independent review before any activation of real-money trading.
