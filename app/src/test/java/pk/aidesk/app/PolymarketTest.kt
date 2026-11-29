package pk.aidesk.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.web3j.crypto.Credentials
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.crypto.StructuredDataEncoder
import org.web3j.utils.Numeric
import pk.aidesk.app.core.Btc5mStruct
import pk.aidesk.app.core.Btc5mStructBook
import pk.aidesk.app.core.Eip712
import pk.aidesk.app.core.PmPublic
import pk.aidesk.app.core.PmTrader
import java.math.BigInteger

/**
 * Build #47 Polymarket. pm_fixture.json = real gamma / CLOB replies saved 2026-11-29 (an open ETH 5m round, a round resolved Up, one
 * resolved Down, an order book). The EIP-712 hashes are checked against web3j's own StructuredDataEncoder (independent implementation).
 * Test key = the public EIP-712 example key (keccak("cow")), never a real one.
 */
class PolymarketTest {
    private val fx = JSONObject(javaClass.classLoader!!.getResource("pm_fixture.json")!!.readText())
    private val key = "c85ef7d79691fe79573b1a7064c19c1a9819ebdbd1faaab1a8ec92344438aaf4"
    private val cred = Credentials.create(key)
    /** gamma /events replies are arrays: the event is element 0 */
    private fun ev(n: String) = fx.getJSONArray(n).getJSONObject(0)

    private fun f(n: String, t: String) = JSONObject().put("name", n).put("type", t)
    private val domFields = JSONArray().put(f("name", "string")).put(f("version", "string")).put(f("chainId", "uint256")).put(f("verifyingContract", "address"))
    private val orderFields = JSONArray().put(f("salt", "uint256")).put(f("maker", "address")).put(f("signer", "address")).put(f("tokenId", "uint256"))
        .put(f("makerAmount", "uint256")).put(f("takerAmount", "uint256")).put(f("side", "uint8")).put(f("signatureType", "uint8"))
        .put(f("timestamp", "uint256")).put(f("metadata", "bytes32")).put(f("builder", "bytes32"))
    private val order = Eip712.Order(479249096354L, "0x1111111111111111111111111111111111111111", "0x2222222222222222222222222222222222222222",
        "37876251035261815031536014743572295627225026513626872807907159086119883326977", BigInteger("5200000"), BigInteger("10000000"), 0, 1, 1795958123456L)
    private fun orderMsg() = JSONObject().put("salt", order.salt.toString()).put("maker", order.maker).put("signer", order.signer).put("tokenId", order.tokenId)
        .put("makerAmount", order.makerAmount.toString()).put("takerAmount", order.takerAmount.toString()).put("side", "0").put("signatureType", "1")
        .put("timestamp", order.timestamp.toString()).put("metadata", Eip712.ZERO32).put("builder", Eip712.ZERO32)
    private fun exDomain() = JSONObject().put("name", "Polymarket CTF Exchange").put("version", "2").put("chainId", 137).put("verifyingContract", PmTrader.CTF)

    @Test
    fun orderDigestMatchesWeb3j() {
        val td = JSONObject().put("types", JSONObject().put("EIP712Domain", domFields).put("Order", orderFields))
            .put("primaryType", "Order").put("domain", exDomain()).put("message", orderMsg())
        val want = StructuredDataEncoder(td.toString()).hashStructuredData()
        val got = Eip712.digest(Eip712.domain("Polymarket CTF Exchange", "2", 137, PmTrader.CTF), Eip712.orderHash(order))
        assertArrayEquals(want, got)
    }

    @Test
    fun clobAuthDigestMatchesWeb3j() {
        val dom = JSONArray().put(f("name", "string")).put(f("version", "string")).put(f("chainId", "uint256"))
        val ty = JSONArray().put(f("address", "address")).put(f("timestamp", "string")).put(f("nonce", "uint256")).put(f("message", "string"))
        val td = JSONObject().put("types", JSONObject().put("EIP712Domain", dom).put("ClobAuth", ty)).put("primaryType", "ClobAuth")
            .put("domain", JSONObject().put("name", "ClobAuthDomain").put("version", "1").put("chainId", 137))
            .put("message", JSONObject().put("address", cred.address).put("timestamp", "1795958100").put("nonce", "0")
                .put("message", "This message attests that I control the given wallet"))
        val want = StructuredDataEncoder(td.toString()).hashStructuredData()
        val got = Eip712.digest(Eip712.domain("ClobAuthDomain", "1", 137, null), Eip712.clobAuthHash(cred.address, "1795958100", 0))
        assertArrayEquals(want, got)
    }

    @Test
    fun depositWalletWrapperMatchesWeb3j() {
        val wallet = "0x3333333333333333333333333333333333333333"
        val tds = JSONArray().put(f("contents", "Order")).put(f("name", "string")).put(f("version", "string")).put(f("chainId", "uint256"))
            .put(f("verifyingContract", "address")).put(f("salt", "bytes32"))
        val td = JSONObject().put("types", JSONObject().put("EIP712Domain", domFields).put("TypedDataSign", tds).put("Order", orderFields))
            .put("primaryType", "TypedDataSign").put("domain", exDomain())
            .put("message", JSONObject().put("contents", orderMsg()).put("name", "DepositWallet").put("version", "1").put("chainId", 137)
                .put("verifyingContract", wallet).put("salt", Eip712.ZERO32))
        val want = StructuredDataEncoder(td.toString()).hashStructuredData()
        val dom = Eip712.domain("Polymarket CTF Exchange", "2", 137, PmTrader.CTF)
        val sig = Numeric.hexStringToByteArray(Eip712.depositWalletSignature(order, dom, wallet, cred))
        // layout: 65-byte signature || app domain separator || contents hash || type string || uint16 length
        val t = Eip712.ORDER_TYPE.toByteArray()
        assertEquals(65 + 32 + 32 + t.size + 2, sig.size)
        assertArrayEquals(dom, sig.copyOfRange(65, 97))
        assertArrayEquals(Eip712.orderHash(order), sig.copyOfRange(97, 129))
        assertEquals(t.size, ((sig[sig.size - 2].toInt() and 0xff) shl 8) or (sig[sig.size - 1].toInt() and 0xff))
        // the inner signature signs web3j's TypedDataSign digest and recovers to the signer
        val sd = Sign.SignatureData(sig[64], sig.copyOfRange(0, 32), sig.copyOfRange(32, 64))
        assertEquals(cred.address, "0x" + Keys.getAddress(Sign.signedMessageHashToKey(want, sd)))
    }

    @Test
    fun signatureRecoversToSigner() {
        val d = Eip712.digest(Eip712.domain("Polymarket CTF Exchange", "2", 137, PmTrader.CTF), Eip712.orderHash(order))
        val b = Numeric.hexStringToByteArray(Eip712.sign(d, cred))
        assertEquals(65, b.size)
        assertTrue(b[64].toInt() == 27 || b[64].toInt() == 28)
        assertEquals(cred.address, "0x" + Keys.getAddress(Sign.signedMessageHashToKey(d, Sign.SignatureData(b[64], b.copyOfRange(0, 32), b.copyOfRange(32, 64)))))
    }

    @Test
    fun signedOrderJsonShape() {
        val m = PmPublic.parse(ev("open"), 0L)!!
        val t = PmTrader(key, "0x3333333333333333333333333333333333333333", 1, null)
        val o = t.signedOrder(m, m.up, 2.0, 0.55, 12345L, 1795958123456L)
        assertEquals("BUY", o.getString("side")); assertEquals(1, o.getInt("signatureType")); assertEquals(12345L, o.getLong("salt"))
        assertEquals("2000000", o.getString("makerAmount")); assertEquals("3636300", o.getString("takerAmount"))
        assertEquals(Keys.toChecksumAddress(cred.address), o.getString("signer")); assertEquals("0x3333333333333333333333333333333333333333", o.getString("maker").lowercase())
        assertEquals("0", o.getString("expiration")); assertEquals(m.up, o.getString("tokenId"))
        assertEquals(132, o.getString("signature").length)
    }

    @Test
    fun marketBuyAmountsFollowTheDocsExample() {
        // docs: a 10 USD BUY at max price 0.52 -> makerAmount 10000000, takerAmount 19230700
        val (m, t) = PmTrader.buyAmounts(10.0, 0.52)
        assertEquals(BigInteger("10000000"), m); assertEquals(BigInteger("19230700"), t)
        assertEquals(BigInteger("1990000"), PmTrader.buyAmounts(1.999, 0.5).first)        // USDC rounded down to cents
        assertEquals(12.5, PmTrader.amt("12.5")!!, 0.0); assertEquals(12.5, PmTrader.amt("12500000")!!, 0.0); assertNull(PmTrader.amt(""))
    }

    @Test
    fun realGammaRepliesParse() {
        val open = ev("open")
        val m = PmPublic.parse(open, 1L)!!
        assertTrue(m.up.length > 20 && m.down.length > 20 && m.up != m.down)
        assertEquals(0.01, m.tick, 0.0); assertEquals(0.01, m.feeRate, 1e-12); assertEquals(1.0, m.feeExp, 0.0)
        assertEquals("v1", m.version); assertTrue(m.accepting); assertTrue(!m.negRisk)
        assertEquals(PmTrader.CTF, PmTrader.exchangeOf(m).second)
        assertNull(PmPublic.resultOf(open))
        assertEquals(1, PmPublic.resultOf(ev("closedA")))
        assertEquals(0, PmPublic.resultOf(ev("closedB")))
        assertNull(PmPublic.resultOf(null))
        assertEquals("eth-updown-5m-1795958100", PmPublic.slug(Btc5mStruct.mk("eth5p"), 1_795_958_100_000L))
    }

    @Test
    fun bookWalkPaysTheFeeOnTop() {
        val asks = PmPublic.asksOf(fx.getJSONObject("book"))
        assertTrue(asks.isNotEmpty())
        for (i in 1 until asks.size) assertTrue(asks[i].first >= asks[i - 1].first)     // cheapest first
        val f = PmPublic.buyFill(listOf(0.5 to 10.0, 0.6 to 100.0), 10.0, 0.01, 1.0)!!
        // 10 shares at 0.50 (+0.0025 fee each) = 5.025, then 4.975 / (0.60 + 0.0024) = 8.2586 shares at 0.60
        assertEquals(10.0, f.cost, 1e-9)
        assertEquals(10.0 + 4.975 / 0.6024, f.shares, 1e-9)
        assertEquals(0.6, f.worstPx, 0.0)
        assertEquals(10 * 0.0025 + (4.975 / 0.6024) * 0.0024, f.fee, 1e-9)
        assertNull(PmPublic.buyFill(listOf(0.5 to 1.0), 10.0, 0.01, 1.0))                    // book too thin
    }

    @Test
    fun sixMarketsTwoVenues() {
        val ids = Btc5mStruct.MARKETS.map { it.id }
        assertEquals(listOf("btc5", "eth5", "eth5b", "btc5p", "eth5p", "eth5sp"), ids)
        assertEquals(3, Btc5mStruct.MARKETS.count { it.pm })
        assertEquals("ETH 5m 1s · Binance", Btc5mStruct.mk("eth5b").label)
        assertEquals("ETH 5m 1s · Polymarket", Btc5mStruct.mk("eth5sp").label)
        assertEquals("eth5b", Btc5mStruct.mk("eth5s").id)                 // old saved choice
        assertEquals(Btc5mStruct.MARKETS.size, Btc5mStruct.MARKETS.map { it.prefix }.toSet().size)   // own record files
        assertTrue(Btc5mStructBook.replaceResult(true, "polymarket estimate", Btc5mStructBook.PM_OFFICIAL))
        assertTrue(!Btc5mStructBook.replaceResult(true, Btc5mStructBook.PM_OFFICIAL, Btc5mStructBook.PM_OFFICIAL))
        assertTrue(!Btc5mStructBook.replaceResult(true, Btc5mStructBook.PM_OFFICIAL, "polymarket estimate"))
    }
}
