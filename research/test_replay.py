import unittest

from research.replay import replay


class ReplayTest(unittest.TestCase):
    def opportunity(self, **changes):
        row = dict(market_id="fixture", decision_ms=100, features_available_ms=100,
                   execution_ms=400, settlement_ms=500, probability=0.8,
                   ask=0.5, cost_per_share=0.1, available_shares=2, payout=1)
        row.update(changes)
        return row

    def test_depth_caps_order_and_cost_is_charged(self):
        report, trades = replay([self.opportunity()], 100, 10, 0.01, 250)
        self.assertEqual(trades[0]["shares"], 2)
        self.assertAlmostEqual(report["net_pnl"], 0.8)

    def test_overlapping_trade_cannot_reuse_reserved_capital(self):
        report, _ = replay([self.opportunity(), self.opportunity(market_id="second")],
                           1.2, 10, 0.01, 250)
        self.assertEqual(report["trades"], 1)

    def test_future_features_are_rejected(self):
        with self.assertRaises(ValueError):
            replay([self.opportunity(features_available_ms=101)], 100, 10, 0.01, 250)

    def test_market_cannot_be_entered_twice(self):
        report, _ = replay([self.opportunity(), self.opportunity(execution_ms=450)],
                           100, 10, 0.01, 250)
        self.assertEqual(report["trades"], 1)
