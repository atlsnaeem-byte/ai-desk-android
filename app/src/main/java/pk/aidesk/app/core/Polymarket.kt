package pk.aidesk.app.core

import org.json.JSONArray
import org.json.JSONObject
import org.web3j.crypto.Credentials
import org.web3j.crypto.Hash
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.utils.Numeric
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * Polymarket "Up or Down 5m" PUBLIC data, no key (build #47, 2026-11-29). Checked on the live API that day:
 *  - gamma  GET /events?slug=<coin>-updown-5m-<start unix s>: markets[0] = outcomes ["Up","Down"], clobTokenIds (JSON text), tick 0.01,
 *    feeSchedule {rate 0.01, exponent 1, takerOnly}, closed + outcomePrices ["1","0"] once resolved, version "v1"
 *  - clob   GET /book?token_id=: asks / bids (price, size)
 * Settlement = Polymarket's own result (Chainlink 60 s average at the end >= 60 s average before the start = Up).
 * Taker fee (docs.polymarket.com/trading/fees): fee = shares x rate x (p x (1 - p))^exponent, in USDC, charged ON TOP of a BUY.
 */
object PmPublic {
    const val GAMMA = "https://gamma-api.polymarket.com"
    const val CLOB = "https://clob.polymarket.com"

    class Market(val T: Long, val conditionId: String, val up: String, val down: String, val tick: Double, val minSize: Double,
                 val negRisk: Boolean, val version: String, val feeRate: Double, val feeExp: Double, val accepting: Boolean)

    /** a BUY walked through the asks: usdt = notional paid for the shares, fee on top, worstPx = highest level touched */
    class Fill(val usdt: Double, val shares: Double, val fee: Double, val worstPx: Double) {
        val cost get() = usdt + fee
        val price get() = cost / shares
    }

    fun slug(mk: Btc5mStruct.Mk, T: Long) = "${mk.coin.lowercase()}-updown-${mk.roundMin}m-${T / 1000}"

    fun http(method: String, url: String, body: String? = null, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 8_000; c.readTimeout = 10_000
            c.setRequestProperty("User-Agent", "ai-desk-android/1.0"); c.setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val txt = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to txt
        } finally { c.disconnect() }
    }

    fun event(mk: Btc5mStruct.Mk, T: Long): JSONObject? {
        val (st, txt) = http("GET", "$GAMMA/events?slug=${slug(mk, T)}")
        if (st >= 400) throw IllegalStateException("Polymarket gamma HTTP $st")
        return JSONArray(txt).optJSONObject(0)
    }

    private fun arr(m: JSONObject, k: String): JSONArray =
        m.optJSONArray(k) ?: m.optString(k, "").takeIf { it.startsWith("[") }?.let { JSONArray(it) } ?: JSONArray()

    /** markets[0] of an event -> Market (null = not an Up/Down market). Pure (tested on real responses). */
    fun parse(ev: JSONObject?, T: Long): Market? {
        val m = ev?.optJSONArray("markets")?.optJSONObject(0) ?: return null
        val outs = arr(m, "outcomes"); val version = m.optString("version", "v1")
        // V2 books trade the positionIds, CTF (v1) books the clobTokenIds (docs: migrate/polymarket-v2)
        val toks = if (version == "v2" && arr(m, "positionIds").length() == outs.length()) arr(m, "positionIds") else arr(m, "clobTokenIds")
        var up: String? = null; var dn: String? = null
        for (i in 0 until minOf(outs.length(), toks.length())) {
            val name = outs.optString(i).trim().lowercase()
            if (name == "up") up = toks.optString(i)
            if (name == "down") dn = toks.optString(i)
        }
        if (up.isNullOrBlank() || dn.isNullOrBlank()) return null
        val fs = m.optJSONObject("feeSchedule")
        val rate = if (!m.optBoolean("feesEnabled", fs != null)) 0.0 else fs?.optDouble("rate", 0.0) ?: 0.0
        return Market(T, m.optString("conditionId"), up, dn, m.optDouble("orderPriceMinTickSize", 0.01), m.optDouble("orderMinSize", 0.0),
            m.optBoolean("negRisk", false), version, if (rate.isNaN()) 0.0 else rate, fs?.optDouble("exponent", 1.0) ?: 1.0,
            m.optBoolean("acceptingOrders", true) && !m.optBoolean("closed", false))
    }

    private val markets = ConcurrentHashMap<String, Market>()
    fun market(mk: Btc5mStruct.Mk, T: Long): Market? {
        val k = "${mk.id}:$T"
        markets[k]?.let { return it }
        val m = parse(event(mk, T), T) ?: return null
        markets[k] = m
        if (markets.size > 60) markets.keys.filter { (it.substringAfter(':').toLongOrNull() ?: 0L) < T - 3_600_000L }.forEach { markets.remove(it) }
        return m
    }

    /** Official Polymarket result of an event: 1 = Up, 0 = Down, 2 = 50-50, null = not resolved yet. Pure (tested). */
    fun resultOf(ev: JSONObject?): Int? {
        val m = ev?.optJSONArray("markets")?.optJSONObject(0) ?: return null
        if (!m.optBoolean("closed", false)) return null
        val outs = arr(m, "outcomes"); val px = arr(m, "outcomePrices")
        if (px.length() != outs.length() || px.length() != 2) return null
        val p = (0 until 2).map { px.optString(it).toDoubleOrNull() ?: return null }
        val ui = (0 until 2).firstOrNull { outs.optString(it).equals("Up", true) } ?: return null
        return when { p[ui] >= 0.999 -> 1; p[1 - ui] >= 0.999 -> 0; kotlin.math.abs(p[0] - 0.5) < 1e-6 && kotlin.math.abs(p[1] - 0.5) < 1e-6 -> 2; else -> null }
    }

    fun result(mk: Btc5mStruct.Mk, T: Long): Int? = try { resultOf(event(mk, T)) } catch (e: Exception) { null }

    /** asks of a token, cheapest first: (price, shares) */
    fun asks(token: String): List<Pair<Double, Double>> {
        val (st, txt) = http("GET", "$CLOB/book?token_id=$token")
        if (st >= 400) throw IllegalStateException("Polymarket book HTTP $st: ${txt.take(120)}")
        return asksOf(JSONObject(txt))
    }
    fun asksOf(book: JSONObject): List<Pair<Double, Double>> {
        val a = book.optJSONArray("asks") ?: JSONArray()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull {
            val p = it.optString("price").toDoubleOrNull(); val s = it.optString("size").toDoubleOrNull()
            if (p == null || s == null || s <= 0 || p <= 0 || p >= 1) null else p to s
        }.sortedBy { it.first }
    }

    fun fee(shares: Double, p: Double, rate: Double, exp: Double) = if (rate <= 0) 0.0 else shares * rate * (p * (1 - p)).pow(exp)

    /** Spend [budget] USDC ALL-IN (shares + taker fee) on the cheapest asks. null = the book is too thin. Pure (tested). */
    fun buyFill(asks: List<Pair<Double, Double>>, budget: Double, rate: Double, exp: Double): Fill? {
        var left = budget; var usdt = 0.0; var shares = 0.0; var feeSum = 0.0; var worst = 0.0
        for ((p, size) in asks) {
            if (left <= 1e-9) break
            val per = p + fee(1.0, p, rate, exp)
            val n = minOf(size, left / per)
            usdt += n * p; feeSum += fee(n, p, rate, exp); shares += n; left -= n * per; worst = p
        }
        return if (left > 1e-6 || shares <= 0) null else Fill(usdt, shares, feeSum, worst)
    }
}

/**
 * EIP-712 hashing for Polymarket (keccak-256, secp256k1 via web3j). Type strings from docs.polymarket.com (Protocol V2, Nov 2026).
 * Checked in PolymarketTest against web3j's own StructuredDataEncoder.
 */
object Eip712 {
    const val ORDER_TYPE = "Order(uint256 salt,address maker,address signer,uint256 tokenId,uint256 makerAmount,uint256 takerAmount," +
        "uint8 side,uint8 signatureType,uint256 timestamp,bytes32 metadata,bytes32 builder)"
    const val CLOB_AUTH_TYPE = "ClobAuth(address address,string timestamp,uint256 nonce,string message)"
    const val TDS_TYPE = "TypedDataSign(Order contents,string name,string version,uint256 chainId,address verifyingContract,bytes32 salt)$ORDER_TYPE"
    const val CHAIN = 137L
    const val ZERO32 = "0x0000000000000000000000000000000000000000000000000000000000000000"

    fun keccak(b: ByteArray): ByteArray = Hash.sha3(b)
    fun th(s: String) = keccak(s.toByteArray(Charsets.UTF_8))
    fun u(x: BigInteger): ByteArray = Numeric.toBytesPadded(x, 32)
    fun u(x: Long) = u(BigInteger.valueOf(x))
    fun addr(a: String): ByteArray = Numeric.toBytesPadded(Numeric.toBigInt(a), 32)
    fun b32(h: String): ByteArray = Numeric.hexStringToByteArray(h).also { require(it.size == 32) { "bytes32 expected" } }
    fun str(s: String) = th(s)
    fun cat(vararg p: ByteArray): ByteArray { val o = java.io.ByteArrayOutputStream(); p.forEach { o.write(it) }; return o.toByteArray() }

    fun domain(name: String, version: String, chainId: Long, verifyingContract: String?): ByteArray =
        if (verifyingContract == null) keccak(cat(th("EIP712Domain(string name,string version,uint256 chainId)"), str(name), str(version), u(chainId)))
        else keccak(cat(th("EIP712Domain(string name,string version,uint256 chainId,address verifyingContract)"), str(name), str(version), u(chainId), addr(verifyingContract)))

    fun digest(domainSep: ByteArray, structHash: ByteArray) = keccak(cat(byteArrayOf(0x19, 0x01), domainSep, structHash))

    class Order(val salt: Long, val maker: String, val signer: String, val tokenId: String, val makerAmount: BigInteger, val takerAmount: BigInteger,
                val side: Int, val signatureType: Int, val timestamp: Long, val metadata: String = ZERO32, val builder: String = ZERO32)

    fun orderHash(o: Order) = keccak(cat(th(ORDER_TYPE), u(o.salt), addr(o.maker), addr(o.signer), u(BigInteger(o.tokenId)), u(o.makerAmount),
        u(o.takerAmount), u(o.side.toLong()), u(o.signatureType.toLong()), u(o.timestamp), b32(o.metadata), b32(o.builder)))

    fun clobAuthHash(address: String, timestamp: String, nonce: Long) =
        keccak(cat(th(CLOB_AUTH_TYPE), addr(address), str(timestamp), u(nonce), str("This message attests that I control the given wallet")))

    /** 65-byte r || s || v (v = 27 / 28) as 0x hex */
    fun sign(digest: ByteArray, c: Credentials): String {
        val s = Sign.signMessage(digest, c.ecKeyPair, false)
        return Numeric.toHexString(cat(s.r, s.s, s.v))
    }

    /** Deposit Wallet (signatureType 3): ERC-7739 TypedDataSign wrapper, layout from docs.polymarket.com/trading/place-orders */
    fun depositWalletSignature(o: Order, exchangeDomain: ByteArray, wallet: String, c: Credentials): String {
        val contents = orderHash(o)
        val sh = keccak(cat(th(TDS_TYPE), contents, str("DepositWallet"), str("1"), u(CHAIN), addr(wallet), b32(ZERO32)))
        val inner = Numeric.hexStringToByteArray(sign(digest(exchangeDomain, sh), c))
        val t = ORDER_TYPE.toByteArray(Charsets.UTF_8)
        return Numeric.toHexString(cat(inner, exchangeDomain, contents, t, byteArrayOf((t.size shr 8).toByte(), t.size.toByte())))
    }
}

/**
 * Polymarket trading (CLOB). The private key of the account's signer stays encrypted on the phone (Store "polymarket").
 * wallet = the Polymarket account wallet address that holds the money (profile menu on polymarket.com); sigType:
 * 3 = Deposit Wallet (accounts made since May 2026), 1 = Proxy (older email / Google accounts), 2 = Safe (older MetaMask), 0 = plain EOA.
 * API credentials are derived once with an L1 (EIP-712 ClobAuth) signature and cached (Store "polymarket_api").
 * Orders: Protocol V2 Order struct, FOK market BUY: makerAmount = USDC, takerAmount = USDC / max price (6 decimals).
 * NOT tested against a real account yet (2026-11-29): every rejection is shown in the Positions log.
 */
class PmTrader(privateKey: String, wallet: String, val sigType: Int, private val store: Store?) {
    private val cred = Credentials.create(privateKey.trim().removePrefix("0x"))
    val eoa: String = Keys.toChecksumAddress(cred.address)
    val maker: String = if (sigType == 0 || wallet.isBlank()) eoa else Keys.toChecksumAddress(wallet.trim())
    val signer: String = if (sigType == 3) maker else eoa

    class Creds(val key: String, val secret: String, val pass: String)
    class OrderRes(val success: Boolean, val orderId: String, val status: String, val error: String, val making: Double?, val taking: Double?, val raw: String)

    companion object {
        const val CTF = "0xE111180000d2663C0091e4f400237545B87B996B"
        const val CTF_NEG = "0xe2222d279d744050d28e00520010520000310F59"
        const val EXCHANGE_V3 = "0xe3333700cA9d93003F00f0F71f8515005F6c00Aa"
        fun fromStore(s: Store): PmTrader? = s.keys("polymarket")?.let { (pk, meta) ->
            val parts = meta.split("|"); runCatching { PmTrader(pk, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "3" }.toIntOrNull() ?: 3, s) }.getOrNull()
        }
        /** the exchange a market's orders are signed for: (domain version, contract) */
        fun exchangeOf(m: PmPublic.Market) = when {
            m.version == "v2" -> "3" to EXCHANGE_V3
            m.negRisk -> "2" to CTF_NEG
            else -> "2" to CTF
        }
        /** FOK BUY amounts in 6-decimal units for [usdt] at max price [px] (tick 0.01 rules: USDC 2 dp, shares 4 dp, rounded down). */
        fun buyAmounts(usdt: Double, px: Double): Pair<BigInteger, BigInteger> = buyAmounts(usdt, px, 0.01)
        /** price decimals of a tick (0.1 -> 1, 0.01 -> 2, 0.001 -> 3, 0.0001 -> 4); amounts get price dp + 2 (py-clob-client rounding config) */
        fun tickDp(tick: Double) = when { tick >= 0.1 -> 1; tick >= 0.01 -> 2; tick >= 0.001 -> 3; else -> 4 }
        /** FOK BUY for any tick size: USDC 2 dp, shares (price dp + 2) dp, rounded down; price rounded to the tick. */
        fun buyAmounts(usdt: Double, px: Double, tick: Double): Pair<BigInteger, BigInteger> {
            val pd = tickDp(tick)
            val maker = BigDecimal.valueOf(usdt).setScale(2, RoundingMode.DOWN)
            val price = BigDecimal.valueOf(px).setScale(pd, RoundingMode.HALF_UP)
            val taker = maker.divide(price, pd + 2, RoundingMode.DOWN)
            return maker.movePointRight(6).toBigIntegerExact() to taker.movePointRight(6).toBigIntegerExact()
        }
        /** FOK SELL of [shares] at least [minPx] each: maker = shares (2 dp), taker = USDC (price dp + 2), rounded down. */
        fun sellAmounts(shares: Double, minPx: Double, tick: Double): Pair<BigInteger, BigInteger> {
            val pd = tickDp(tick)
            val maker = BigDecimal.valueOf(shares).setScale(2, RoundingMode.DOWN)
            val price = BigDecimal.valueOf(minPx).setScale(pd, RoundingMode.DOWN)
            val taker = maker.multiply(price).setScale(pd + 2, RoundingMode.DOWN)
            return maker.movePointRight(6).toBigIntegerExact() to taker.movePointRight(6).toBigIntegerExact()
        }
        /** "12.5" or 6-decimal "12500000" -> 12.5 */
        fun amt(s: String?): Double? {
            if (s.isNullOrBlank()) return null
            val v = s.toDoubleOrNull() ?: return null
            return if (s.contains('.') || v < 100_000) v else v / 1e6
        }
    }

    private fun l1(): Map<String, String> {
        val ts = (System.currentTimeMillis() / 1000).toString()
        val sig = Eip712.sign(Eip712.digest(Eip712.domain("ClobAuthDomain", "1", Eip712.CHAIN, null), Eip712.clobAuthHash(eoa, ts, 0)), cred)
        return mapOf("POLY_ADDRESS" to eoa, "POLY_SIGNATURE" to sig, "POLY_TIMESTAMP" to ts, "POLY_NONCE" to "0")
    }

    @Volatile private var creds: Creds? = null
    fun creds(): Creds {
        creds?.let { return it }
        store?.keys("polymarket_api")?.let { (k, s) ->
            val p = s.split("|")
            if (p.size == 3 && p[2] == eoa) return Creds(k, p[0], p[1]).also { creds = it }
        }
        fun parse(txt: String) = runCatching { JSONObject(txt) }.getOrNull()?.takeIf { it.optString("apiKey").isNotBlank() }
            ?.let { Creds(it.getString("apiKey"), it.getString("secret"), it.getString("passphrase")) }
        val (st1, t1) = PmPublic.http("GET", "${PmPublic.CLOB}/auth/derive-api-key", headers = l1())
        val c = (if (st1 < 400) parse(t1) else null) ?: run {
            val (st2, t2) = PmPublic.http("POST", "${PmPublic.CLOB}/auth/api-key", headers = l1())
            if (st2 >= 400) throw IllegalStateException("Polymarket API key: HTTP $st2 ${t2.take(160)} (derive: HTTP $st1 ${t1.take(80)})")
            parse(t2) ?: throw IllegalStateException("Polymarket API key: unexpected reply ${t2.take(160)}")
        }
        store?.saveKeys("polymarket_api", c.key, "${c.secret}|${c.pass}|$eoa")
        creds = c
        return c
    }

    private fun l2(method: String, path: String, body: String?): Map<String, String> {
        val c = creds()
        val ts = (System.currentTimeMillis() / 1000).toString()
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(java.util.Base64.getUrlDecoder().decode(c.secret), "HmacSHA256"))
        val sig = java.util.Base64.getUrlEncoder().encodeToString(mac.doFinal((ts + method + path + (body ?: "")).toByteArray(Charsets.UTF_8)))
        return mapOf("POLY_ADDRESS" to eoa, "POLY_SIGNATURE" to sig, "POLY_TIMESTAMP" to ts, "POLY_API_KEY" to c.key, "POLY_PASSPHRASE" to c.pass)
    }

    /** spendable collateral (pUSD, 6 decimals) or null if the reply has no balance field */
    fun balance(): Double? {
        val path = "/balance-allowance"
        val (st, txt) = PmPublic.http("GET", "${PmPublic.CLOB}$path?asset_type=COLLATERAL&signature_type=$sigType", headers = l2("GET", path, null))
        if (st >= 400) throw IllegalStateException("Polymarket balance: HTTP $st ${txt.take(160)}")
        val o = JSONObject(txt)
        return o.optString("balance").toBigDecimalOrNull()?.movePointLeft(6)?.toDouble()
    }

    fun signedOrder(m: PmPublic.Market, token: String, usdt: Double, maxPx: Double, salt: Long, nowMs: Long): JSONObject =
        signed(m, token, buyAmounts(usdt, maxPx), 0, salt, nowMs)

    /** side 0 = BUY (amounts from buyAmounts), 1 = SELL (amounts from sellAmounts) */
    fun signed(m: PmPublic.Market, token: String, amounts: Pair<BigInteger, BigInteger>, side: Int, salt: Long, nowMs: Long): JSONObject {
        val (mA, tA) = amounts
        val o = Eip712.Order(salt, maker, signer, token, mA, tA, side, sigType, nowMs)
        val (ver, ex) = exchangeOf(m)
        val dom = Eip712.domain("Polymarket CTF Exchange", ver, Eip712.CHAIN, ex)
        val sig = if (sigType == 3) Eip712.depositWalletSignature(o, dom, maker, cred) else Eip712.sign(Eip712.digest(dom, Eip712.orderHash(o)), cred)
        return JSONObject().put("salt", salt).put("maker", maker).put("signer", signer).put("tokenId", token)
            .put("makerAmount", mA.toString()).put("takerAmount", tA.toString()).put("side", if (side == 1) "SELL" else "BUY").put("signatureType", sigType)
            .put("timestamp", nowMs.toString()).put("metadata", Eip712.ZERO32).put("builder", Eip712.ZERO32).put("expiration", "0").put("signature", sig)
    }

    /** FOK market BUY of [usdt] notional at most [maxPx] per share. Never retried here (the caller decides). */
    fun buy(m: PmPublic.Market, token: String, usdt: Double, maxPx: Double): OrderRes =
        post(signed(m, token, buyAmounts(usdt, maxPx, m.tick), 0, (Math.random() * 1e12).toLong(), System.currentTimeMillis()))

    /** FOK market SELL of [shares] at no less than [minPx] (copy bot exits). Never retried here. */
    fun sell(m: PmPublic.Market, token: String, shares: Double, minPx: Double): OrderRes =
        post(signed(m, token, sellAmounts(shares, minPx, m.tick), 1, (Math.random() * 1e12).toLong(), System.currentTimeMillis()))

    private fun post(order: JSONObject): OrderRes {
        val body = JSONObject().put("order", order)
            .put("owner", creds().key).put("orderType", "FOK").put("deferExec", false).toString()
        val path = "/order"
        val (st, txt) = PmPublic.http("POST", "${PmPublic.CLOB}$path", body, l2("POST", path, body))
        val o = runCatching { JSONObject(txt) }.getOrNull() ?: return OrderRes(false, "", "", "HTTP $st ${txt.take(200)}", null, null, txt)
        val err = o.optString("errorMsg").ifBlank { o.optString("error") }
        return OrderRes(st < 400 && o.optBoolean("success", false), o.optString("orderID"), o.optString("status"),
            if (st >= 400 && err.isBlank()) "HTTP $st" else err, amt(o.optString("makingAmount")), amt(o.optString("takingAmount")), txt)
    }
}
