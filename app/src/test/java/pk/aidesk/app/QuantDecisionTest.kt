package pk.aidesk.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import pk.aidesk.app.core.LiveTrading
import pk.aidesk.app.core.QuantDecision

class QuantDecisionTest {
    @Test fun feesAndSlippageAreIncludedInExecutableCost() {
        val result = QuantDecision.evaluate(0.65, 0.60, 20.0, 100.0, 200, 30_000, true)
        assertNull(result.rejection)
        assertEquals(0.05, result.netPerShare!!, 1e-9)
        assertEquals(1.0, result.expectedProfit!!, 1e-9)
    }

    @Test fun rejectsStaleQuotesAndOverallocatedCapital() {
        assertEquals(QuantDecision.Rejection.STALE_QUOTE,
            QuantDecision.evaluate(0.65, 0.60, 20.0, 100.0, 3001, 30_000, true).rejection)
        assertEquals(QuantDecision.Rejection.RISK_LIMIT,
            QuantDecision.evaluate(0.65, 0.60, 20.0, 10.0, 200, 30_000, true).rejection)
    }

    @Test fun productionExecutionIsLocked() {
        assertThrows(IllegalStateException::class.java) { LiveTrading.requireAuthorized() }
    }
}
