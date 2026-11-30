# Model inventory and evidence

| Asset | Runtime family and target | Features | Embedded evaluation window | Threshold |
|---|---|---:|---|---|
| btc5m.json | Checkpoint tree ensemble, BTC five-minute direction | 17 | 180 days recorded, built 2026-11-20 | Per minute checkpoint |
| btc5m_struct.json | Structure and flow tree models, BTC five-minute TWAP | 50 | 2026-08-07 to 2026-11-25 | 0.60 |
| pred_eth5.json | Structure and flow tree models, ETH five-minute TWAP | 50 | 2026-08-07 to 2026-11-25 | 0.60 |
| pred_eth5s.json | One-second tree models, ETH five-minute TWAP at T+10 s | 19 | 2026-08-07 to 2026-11-25 | 0.60 |
| pred_eth5b.json | ETH five-minute one-second first stage with logistic second stage and venue-price inputs, Binance end vs start | 24 | 2026-11-01 to 2026-11-28 | 0.50 |
| pred_btc15.json | BTC fifteen-minute structure and flow tree models | 48 | 2026-05-28 to 2026-11-23 | 0.56 |
| pred_eth15.json | ETH fifteen-minute structure and flow tree models | 48 | 2026-05-28 to 2026-11-23 | 0.56 |
| model.json | Standardized multifeature directional signal model with separate heads | 46 | Unverified | Runtime strategy dependent |

Training rows, original scripts, exact training periods and synchronized venue quotes are absent. Embedded backtests, confidence bins and calibration values are artifact claims. Independent historical accuracy, calibration and net profitability remain unverified. No model has been promoted.

Btc5m, Btc5mStruct, Btc5mS1 and Features calculate runtime inputs. Reproduce feature parity fixtures before relying on model outputs. For a training audit, record availability at candle close, require right-hand bars to be complete before confirmation of a swing, and purge any label interval crossing a validation boundary. Check that every checkpoint and second-stage feature was received by the corresponding decision timestamp. The Binance second stage uses a venue price and its precise live availability needs measured replay. Inspect missing-value treatment against the unavailable training code.

The checkpoint asset contained a nonstandard NaN in checkpoint_stats/0/threshold. Runtime thresholds come from the separate thresholds field, so the unused metadata value was normalized to JSON null. BTC and ETH five-minute TWAP assets are also selectable against Binance markets whose target uses end versus start. Quant auto-entry blocks this mismatch on Binance. Prediction journal settlement relies on the venue's official result for new bets, with estimates retained for call charts.
