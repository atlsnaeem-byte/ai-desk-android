package pk.aidesk.app.core

/** Binary contract paying one unit per winning share, held to settlement. */
internal object QuantDecision {
    enum class Rejection(val description: String) {
        INVALID_PROBABILITY("Calibrated probability is unavailable"),
        INVALID_EXECUTION("Executable price, cost or depth is invalid"),
        UNVERIFIED_SETTLEMENT("Settlement source is unverified"),
        STALE_QUOTE("Executable quote is stale"),
        INSUFFICIENT_TIME("Insufficient time remains for execution"),
        RISK_LIMIT("Position exceeds the available paper budget"),
        INSUFFICIENT_VALUE("Net expected value is below the minimum")
    }

    data class Result(val netPerShare: Double?, val expectedProfit: Double?, val rejection: Rejection?)

    fun evaluate(
        probability: Double?, allInPrice: Double, shares: Double, available: Double,
        quoteAgeMs: Long, remainingMs: Long, settlementVerified: Boolean, minimum: Double = 0.01
    ): Result {
        if (probability == null || probability !in 0.0..1.0) return Result(null, null, Rejection.INVALID_PROBABILITY)
        if (allInPrice !in 0.0..1.0 || allInPrice == 0.0 || !shares.isFinite() || shares <= 0.0) {
            return Result(null, null, Rejection.INVALID_EXECUTION)
        }
        val net = probability - allInPrice
        val rejection = when {
            !settlementVerified -> Rejection.UNVERIFIED_SETTLEMENT
            quoteAgeMs !in 0..3_000 -> Rejection.STALE_QUOTE
            remainingMs < 20_000 -> Rejection.INSUFFICIENT_TIME
            !available.isFinite() || allInPrice * shares > available + 1e-8 -> Rejection.RISK_LIMIT
            net < minimum -> Rejection.INSUFFICIENT_VALUE
            else -> null
        }
        return Result(net, net * shares, rejection)
    }
}
