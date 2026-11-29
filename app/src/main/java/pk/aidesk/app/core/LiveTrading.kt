package pk.aidesk.app.core

internal object LiveTrading {
    const val BLOCKED_REASON = "Live trading is disabled pending independent validation and authorization."

    fun requireAuthorized() {
        throw IllegalStateException(BLOCKED_REASON)
    }
}
