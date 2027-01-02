package haven.mobile.feature.watch
internal data class TradeUnits(val pay: String, val receive: String) {
    fun shortfall(network: String): String =
        "Not enough $pay on $network. Lower the amount or add $pay to this wallet."
}
internal fun tradeUnits(isBuy: Boolean, symbol: String): TradeUnits {
    val token = symbol.ifBlank { "tokens" }
    return if (isBuy) TradeUnits("ETH", token) else TradeUnits(token, "ETH")
}
