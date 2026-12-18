package app.kwallet

import app.kwallet.crypto.KwBytes
import app.kwallet.crypto.KwChainsAccount
import app.kwallet.crypto.KwChainsEd
import app.kwallet.crypto.KwChainsEvm
import app.kwallet.crypto.KwChainsTon
import app.kwallet.crypto.KwChainsUtxo
import app.kwallet.crypto.KwDerive
import app.kwallet.crypto.KwPasskey
import app.kwallet.crypto.KwSeeds
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.math.BigInteger

/**
 * Byte-for-byte parity test against reference vectors generated from the original web/ JS
 * by ci/vectors.js (stored in app/src/test/resources/vectors.json).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KwVectorsTest {

    private lateinit var root: JSONObject

    private val defaultPaths = mapOf(
        "eth" to "m/44'/60'/0'/0/{i}",
        "sol" to "m/44'/501'/{i}'/0'",
        "btc" to "m/84'/0'/0'/0/{i}",
        "btc86" to "m/86'/0'/0'/0/{i}",
        "btc49" to "m/49'/0'/0'/0/{i}",
        "btc44" to "m/44'/0'/0'/0/{i}",
        "trx" to "m/44'/195'/0'/0/{i}",
        "sui" to "m/44'/784'/{i}'/0'/0'",
        "xrp" to "m/44'/144'/0'/0/{i}",
        "ada" to "m/1852'/1815'/0'/0/{i}",
        "near" to "m/44'/397'/{i}'",
        "icp" to "m/44'/223'/0'/0/{i}",
        "ton" to "m/44'/607'/{i}'",
    )

    @Before
    fun setUp() {
        val stream = javaClass.classLoader!!.getResourceAsStream("vectors.json")
            ?: error("Missing app/src/test/resources/vectors.json — run `node ci/vectors.js`")
        root = JSONObject(stream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        KwPasskey.aaguidProvider = { KwPasskey.AAGUID_GOOGLE }
    }

    @Test
    fun `seed derivation and all chain accounts 0 to 2 match JS byte for byte`() {
        val cases = root.getJSONArray("cases")
        assertEquals(2, cases.length())

        for (ci in 0 until cases.length()) {
            val c = cases.getJSONObject(ci)
            val mnemonic = c.getString("mnemonic")
            val passphrase = c.getString("passphrase")
            val expectedSeedHex = c.getString("seedHex")
            val expectedEntropyHex = c.getString("entropyHex")

            assertTrue("BIP39 must validate", KwSeeds.validateBip39(mnemonic))
            assertEquals("case[$ci] entropy", expectedEntropyHex, KwBytes.hex(KwSeeds.bip39ToEntropy(mnemonic)))
            val seedBytes = KwSeeds.bip39MnemonicToSeed(mnemonic, passphrase)
            assertEquals("case[$ci] seedHex", expectedSeedHex, KwBytes.hex(seedBytes))

            val chains = c.getJSONObject("chains")
            for ((chainKey, tpl) in defaultPaths) {
                val realNet = if (chainKey.startsWith("btc")) "btc" else chainKey
                val arr = chains.getJSONArray(chainKey)
                assertEquals(3, arr.length())

                for (i in 0 until arr.length()) {
                    val v = arr.getJSONObject(i)
                    val derived = KwDerive.derive(
                        net = realNet,
                        seedHex = expectedSeedHex,
                        pathTpl = tpl,
                        index = i,
                        adaEntropyHex = if (realNet == "ada") expectedEntropyHex else null,
                        passphrase = passphrase,
                    )
                    assertEquals("case[$ci] $chainKey[$i] address", v.getString("address"), derived.address)
                    assertEquals("case[$ci] $chainKey[$i] privateKey", v.getString("privateKey"), derived.privateKey)
                    assertEquals("case[$ci] $chainKey[$i] publicKey", v.getString("publicKey"), derived.publicKey)

                    if (realNet == "icp") {
                        assertEquals(
                            "case[$ci] icp[$i] accountId",
                            v.getString("accountId"),
                            derived.acct,
                        )
                    }
                    if (realNet == "ada") {
                        val stakeNode = KwDerive.adaWalk(
                            KwDerive.adaRoot(KwBytes.unhex(expectedEntropyHex), passphrase),
                            "m/1852'/1815'/0'/2/0",
                        )
                        assertEquals("case[$ci] ada[$i] stakePriv", v.getString("stakePrivateKey"), KwDerive.adaXsk(stakeNode))
                        assertEquals("case[$ci] ada[$i] stakePub", v.getString("stakePublicKey"), KwBytes.hex(stakeNode.pub))
                    }
                    if (realNet == "ton") {
                        val pub32 = KwBytes.unhex(derived.publicKey)
                        assertEquals(
                            "case[$ci] ton[$i] addressW5R1",
                            v.getString("addressW5R1"),
                            KwChainsTon.walletAddress(pub32, "w5", bounceable = false),
                        )
                        assertEquals(
                            "case[$ci] ton[$i] addressV4R2",
                            v.getString("addressV4R2"),
                            KwChainsTon.walletAddress(pub32, "v4", bounceable = false),
                        )
                        // Note: ci/vectors.js passes d.privateKey to ton.init for account-level initW5R1/initV4R2
                        assertEquals(
                            "case[$ci] ton[$i] initW5R1",
                            v.getString("initW5R1"),
                            KwChainsTon.tonInitB64(derived.privateKey, "w5r1"),
                        )
                        assertEquals(
                            "case[$ci] ton[$i] initV4R2",
                            v.getString("initV4R2"),
                            KwChainsTon.tonInitB64(derived.privateKey, "v4r2"),
                        )
                    }
                }
            }

            // Monero BIP39 (Cake m/44'/128'/0'/0/0 -> primary + subaddresses 0..2)
            val xmrSsk = KwSeeds.xmrSpendKeyHex(mnemonic, passphrase, "bip39")
            val xmrAcc = KwDerive.xmrAccount(xmrSsk)
            val xmrArr = chains.getJSONArray("xmr")
            assertEquals(3, xmrArr.length())
            for (i in 0 until xmrArr.length()) {
                val xv = xmrArr.getJSONObject(i)
                assertEquals("case[$ci] xmr[$i] spendKey", xv.getString("spendKey"), xmrAcc.spendKey)
                assertEquals("case[$ci] xmr[$i] viewKey", xv.getString("viewKey"), xmrAcc.viewKey)
                assertEquals("case[$ci] xmr[$i] pubSpend", xv.getString("pubSpend"), KwBytes.hex(xmrAcc.encB))
                assertEquals("case[$ci] xmr[$i] pubView", xv.getString("pubView"), KwBytes.hex(xmrAcc.encV))
                assertEquals("case[$ci] xmr[$i] address", xv.getString("address"), KwDerive.xmrAddr(xmrAcc, 0, i))
            }
        }
    }

    @Test
    fun `message and transaction signatures for every chain match JS byte for byte`() {
        val cases = root.getJSONArray("cases")
        for (ci in 0 until cases.length()) {
            val c = cases.getJSONObject(ci)
            val chains = c.getJSONObject("chains")
            val sigs = c.getJSONObject("signatures")

            // 1. ETH / EVM
            run {
                val acc0 = chains.getJSONArray("eth").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val ethV = sigs.getJSONObject("eth")

                val msgObj = ethV.getJSONObject("message")
                val msgSig = KwChainsEvm.signPersonalMessage(priv, msgObj.getString("text").toByteArray(Charsets.UTF_8))
                assertEquals("case[$ci] eth personal_sign", msgObj.getString("signature"), msgSig)

                val tdObj = ethV.getJSONObject("typedData")
                val typedJson = JSONObject()
                    .put("domain", tdObj.getJSONObject("domain"))
                    .put("types", tdObj.getJSONObject("types"))
                    .put("primaryType", "Mail")
                    .put("message", tdObj.getJSONObject("value"))
                    .toString()
                val tdSig = KwChainsEvm.signTypedDataV4(priv, typedJson)
                assertEquals("case[$ci] eth EIP-712", tdObj.getString("signature"), tdSig)

                val eip1559V = ethV.getJSONObject("txEip1559")
                val inp2 = eip1559V.getJSONObject("input")
                val signed2 = KwChainsEvm.signTransaction(
                    priv,
                    KwChainsEvm.EvmTx(
                        type = 2,
                        chainId = inp2.getLong("chainId"),
                        nonce = inp2.getLong("nonce"),
                        to = inp2.getString("to"),
                        value = BigInteger(inp2.getString("value")),
                        gasLimit = BigInteger(inp2.getString("gasLimit")),
                        maxFeePerGas = BigInteger(inp2.getString("maxFeePerGas")),
                        maxPriorityFeePerGas = BigInteger(inp2.getString("maxPriorityFeePerGas")),
                        data = ByteArray(0),
                    ),
                )
                assertEquals("case[$ci] eth EIP-1559 raw", eip1559V.getString("signedHex"), signed2.rawHex)
                assertEquals("case[$ci] eth EIP-1559 hash", eip1559V.getString("hash"), signed2.txHash)

                val legV = ethV.getJSONObject("txLegacy")
                val inp0 = legV.getJSONObject("input")
                val signed0 = KwChainsEvm.signTransaction(
                    priv,
                    KwChainsEvm.EvmTx(
                        type = 0,
                        chainId = inp0.getLong("chainId"),
                        nonce = inp0.getLong("nonce"),
                        to = inp0.getString("to"),
                        value = BigInteger(inp0.getString("value")),
                        gasLimit = BigInteger(inp0.getString("gasLimit")),
                        gasPrice = BigInteger(inp0.getString("gasPrice")),
                        data = ByteArray(0),
                    ),
                )
                assertEquals("case[$ci] eth legacy raw", legV.getString("signedHex"), signed0.rawHex)
                assertEquals("case[$ci] eth legacy hash", legV.getString("hash"), signed0.txHash)
            }

            // 2. SOL
            run {
                val acc0 = chains.getJSONArray("sol").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val solV = sigs.getJSONObject("sol")
                val msgV = solV.getJSONObject("message")
                val sigBytes = KwChainsEd.solSignMessage(priv, msgV.getString("text").toByteArray(Charsets.UTF_8))
                assertEquals("case[$ci] sol msg hex", msgV.getString("signatureHex"), KwBytes.hex(sigBytes))
                assertEquals("case[$ci] sol msg b58", msgV.getString("signatureB58"), KwBytes.base58Encode(sigBytes))

                val txV = solV.getJSONObject("tx")
                val inp = txV.getJSONObject("input")
                val built = KwChainsEd.solBuild(
                    from = inp.getString("from"),
                    to = inp.getString("to"),
                    amountStr = inp.getString("amount"),
                    token = "native",
                    tokenDecimals = 9,
                    blockhash = inp.getString("blockhash"),
                    cuLimit = BigInteger.valueOf(inp.getLong("cuLimit")),
                    cuPrice = BigInteger(inp.getString("cuPrice")),
                    privB58 = priv,
                )
                assertEquals("case[$ci] sol tx rawBase64", txV.getString("rawBase64"), built.rawBase64)
                assertEquals("case[$ci] sol tx hash", txV.getString("txHash"), built.signatureB58)
            }

            // 3. BTC
            run {
                val acc0 = chains.getJSONArray("btc").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val btcV = sigs.getJSONObject("btc")

                val ecdsaV = btcV.getJSONObject("messageEcdsa")
                val ecdsa = KwChainsUtxo.btcSignEcdsa(priv, ecdsaV.getString("text").toByteArray(Charsets.UTF_8))
                assertEquals("case[$ci] btc ecdsa sig", ecdsaV.getString("signature"), ecdsa.signatureB64)
                assertEquals("case[$ci] btc ecdsa hash", ecdsaV.getString("messageHash"), ecdsa.messageHashHex)

                val b322V = btcV.getJSONObject("messageBip322")
                val b322 = KwChainsUtxo.btcSignBip322(priv, b322V.getString("text").toByteArray(Charsets.UTF_8), acc0.getString("address"))
                assertEquals("case[$ci] btc bip322 sig", b322V.getString("signature"), b322.signatureB64)
                assertEquals("case[$ci] btc bip322 hash", b322V.getString("messageHash"), b322.messageHashHex)

                val txV = btcV.getJSONObject("tx")
                val inp = txV.getJSONObject("input")
                val utxosArr = inp.getJSONArray("utxos")
                val utxos = (0 until utxosArr.length()).map { idx ->
                    val u = utxosArr.getJSONObject(idx)
                    KwChainsUtxo.BtcUtxo(u.getString("txid"), u.getInt("vout"), BigInteger(u.getString("value")))
                }
                val built = KwChainsUtxo.btcBuild(
                    from = inp.getString("from"),
                    to = inp.getString("to"),
                    amountStr = inp.getString("amount"),
                    utxos = utxos,
                    feeRateSatVb = inp.getDouble("rate"),
                    wif = priv,
                )
                assertEquals("case[$ci] btc tx rawHex", txV.getString("rawHex"), built.rawHex)
                assertEquals("case[$ci] btc tx hash", txV.getString("txHash"), built.txHash)
                assertEquals("case[$ci] btc tx fee", txV.getString("fee"), built.fee.toString())
            }

            // 4. TRX
            run {
                val acc0 = chains.getJSONArray("trx").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val trxV = sigs.getJSONObject("trx")

                val msgV = trxV.getJSONObject("message")
                val msgSig = KwChainsAccount.trxSignMessage(priv, msgV.getString("text").toByteArray(Charsets.UTF_8))
                assertEquals("case[$ci] trx msg sig", msgV.getString("signatureHex"), msgSig)

                val txV = trxV.getJSONObject("tx")
                val inp = txV.getJSONObject("input")
                val rb = inp.getJSONObject("refBlock")
                val built = KwChainsAccount.trxBuild(
                    KwChainsAccount.TrxRequest(
                        from = inp.getString("from"),
                        to = inp.getString("to"),
                        amount = inp.getString("amount"),
                        token = "native",
                        refBlock = KwChainsAccount.TrxRefBlock(
                            number = rb.getLong("number"),
                            hash = rb.getString("hash"),
                            ts = rb.getLong("ts"),
                        ),
                    ),
                    priv,
                )
                assertEquals("case[$ci] trx tx rawHex", txV.getString("rawHex"), built.raw)
                assertEquals("case[$ci] trx tx rawDataHex", txV.getString("rawDataHex"), built.rawData)
                assertEquals("case[$ci] trx tx sigHex", txV.getString("sigHex"), built.sig)
                assertEquals("case[$ci] trx tx hash", txV.getString("txHash"), built.hash)
            }

            // 5. SUI
            run {
                val acc0 = chains.getJSONArray("sui").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val suiV = sigs.getJSONObject("sui")

                val msgV = suiV.getJSONObject("message")
                val msgSig = KwChainsEd.suiSignMessage(priv, msgV.getString("text").toByteArray(Charsets.UTF_8), acc0.getString("address"))
                assertEquals("case[$ci] sui msg sig", msgV.getString("signature"), msgSig)

                val txV = suiV.getJSONObject("tx")
                val inp = txV.getJSONObject("input")
                val gArr = inp.getJSONArray("gasCoins")
                val gasCoins = (0 until gArr.length()).map { idx ->
                    val g = gArr.getJSONObject(idx)
                    KwChainsEd.SuiObjRef(g.getString("objectId"), g.getString("version"), g.getString("digest"))
                }
                val built = KwChainsEd.suiBuild(
                    from = inp.getString("from"),
                    to = inp.getString("to"),
                    amountStr = inp.getString("amount"),
                    token = "native",
                    gasPrice = BigInteger(inp.getString("gasPrice")),
                    gasBudget = BigInteger(inp.getString("gasBudget")),
                    gasCoins = gasCoins,
                    privBech = priv,
                )
                assertEquals("case[$ci] sui tx rawBase64", txV.getString("rawBase64"), built.rawBase64)
                assertEquals("case[$ci] sui tx sigBase64", txV.getString("sigBase64"), built.sigBase64)
                assertEquals("case[$ci] sui tx hash", txV.getString("txHash"), built.digestB58)
            }

            // 6. XRP
            run {
                val acc0 = chains.getJSONArray("xrp").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val xrpV = sigs.getJSONObject("xrp")

                val msgV = xrpV.getJSONObject("message")
                val (signedMsg, pubKey) = KwChainsAccount.xrpSignMsg(priv, KwBytes.unhex(msgV.getString("msgHex")), acc0.getString("address"))
                assertEquals("case[$ci] xrp msg sig", msgV.getString("signedMessage"), signedMsg)
                assertEquals("case[$ci] xrp msg pub", msgV.getString("publicKey"), pubKey)

                val txV = xrpV.getJSONObject("tx")
                val inp = txV.getJSONObject("input")
                val built = KwChainsAccount.xrpBuild(
                    KwChainsAccount.XrpRequest(
                        from = inp.getString("from"),
                        to = inp.getString("to"),
                        amount = inp.getString("amount"),
                        token = "native",
                        drops = BigInteger(inp.getString("drops")),
                        sequence = inp.getLong("sequence"),
                        lastLedger = inp.getLong("lastLedger"),
                        destinationTag = inp.getLong("destTag"),
                    ),
                    priv,
                )
                assertEquals("case[$ci] xrp tx rawHex", txV.getString("rawHex"), built.raw)
                assertEquals("case[$ci] xrp tx hash", txV.getString("txHash"), built.hash)
            }

            // 7. ADA
            run {
                val acc0 = chains.getJSONArray("ada").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val stakePriv = acc0.getString("stakePrivateKey")
                val adaV = sigs.getJSONObject("ada")

                val msgV = adaV.getJSONObject("message")
                val msgSig = KwChainsUtxo.adaSignData(
                    xskBech = priv,
                    addr = acc0.getString("address"),
                    payloadHex = msgV.getString("payloadHex"),
                    from = acc0.getString("address"),
                    stakeXsk = stakePriv,
                )
                assertEquals("case[$ci] ada msg sig", msgV.getString("signature"), msgSig.signatureHex)
                assertEquals("case[$ci] ada msg key", msgV.getString("key"), msgSig.keyHex)

                val txV = adaV.getJSONObject("tx")
                val inp = txV.getJSONObject("input")
                val uArr = inp.getJSONArray("utxos")
                val utxos = (0 until uArr.length()).map { idx ->
                    val u = uArr.getJSONObject(idx)
                    KwChainsUtxo.AdaUtxo(u.getString("txHash"), u.getInt("index"), BigInteger(u.getString("lovelace")))
                }
                val built = KwChainsUtxo.adaBuild(
                    from = inp.getString("from"),
                    to = inp.getString("to"),
                    amountStr = inp.getString("amount"),
                    token = "native",
                    utxos = utxos,
                    ttl = inp.getLong("ttl"),
                    minFeeA = inp.getLong("feeA"),
                    minFeeB = inp.getLong("feeB"),
                    coinsPerUtxoByte = inp.getLong("coinsPerByte"),
                    xskBech = priv,
                )
                assertEquals("case[$ci] ada tx rawHex", txV.getString("rawHex"), built.rawHex)
                assertEquals("case[$ci] ada tx hash", txV.getString("txHash"), built.txHash)
                assertEquals("case[$ci] ada tx fee", txV.getString("fee"), built.fee.toString())
            }

            // 8. NEAR
            run {
                val acc0 = chains.getJSONArray("near").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val nearV = sigs.getJSONObject("near")

                val msgV = nearV.getJSONObject("message")
                val nepSig = KwChainsEd.nearSignNep413(
                    priv = priv,
                    message = msgV.getString("text"),
                    recipient = msgV.getString("recipient"),
                    nonce32 = KwBytes.unhex(msgV.getString("nonceHex")),
                )
                assertEquals("case[$ci] near msg hex", msgV.getString("signatureHex"), KwBytes.hex(nepSig))
                assertEquals("case[$ci] near msg b64", msgV.getString("signatureB64"), KwBytes.base64Encode(nepSig))

                val txV = nearV.getJSONObject("tx")
                val inp = txV.getJSONObject("input")
                val built = KwChainsEd.nearBuildTransfer(
                    from = inp.getString("from"),
                    to = inp.getString("to"),
                    amount = BigInteger(inp.getString("amount")),
                    currentNonce = BigInteger(inp.getString("nonce")),
                    blockHashB58 = inp.getString("blockHash"),
                    priv = priv,
                )
                assertEquals("case[$ci] near tx rawBase64", txV.getString("rawBase64"), built.rawBase64)
                assertEquals("case[$ci] near tx hash", txV.getString("txHash"), built.txHashB58)
            }

            // 9. ICP
            run {
                val acc0 = chains.getJSONArray("icp").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val icpV = sigs.getJSONObject("icp")

                val msgV = icpV.getJSONObject("message")
                val msgSig = KwChainsAccount.icpSignMessage(priv, msgV.getString("text").toByteArray(Charsets.UTF_8))
                assertEquals("case[$ci] icp msg sig", msgV.getString("signatureHex"), msgSig)

                val txV = icpV.getJSONObject("tx")
                val inp = txV.getJSONObject("input")
                val built = KwChainsAccount.icpBuild(
                    KwChainsAccount.IcpRequest(
                        from = inp.getString("from"),
                        to = inp.getString("to"),
                        amount = inp.getString("amount"),
                        token = "native",
                        fee = BigInteger(inp.getString("fee")),
                        nowMs = inp.getLong("nowMs"),
                        nonce = KwBytes.unhex(inp.getString("nonceHex")),
                    ),
                    priv,
                )
                assertEquals("case[$ci] icp tx rawCborHex", txV.getString("rawCborHex"), built.raw)
                assertEquals("case[$ci] icp tx hash", txV.getString("txHash"), built.hash)
            }

            // 10. TON
            run {
                val acc0 = chains.getJSONArray("ton").getJSONObject(0)
                val priv = acc0.getString("privateKey")
                val tonV = sigs.getJSONObject("ton")

                val proofV = tonV.getJSONObject("proof")
                val pInp = proofV.getJSONObject("input")
                val proof = KwChainsTon.tonProof(
                    seedHex = priv,
                    domain = pInp.getString("domain"),
                    timestamp = pInp.getLong("timestamp"),
                    payload = pInp.getString("payload"),
                    from = acc0.getString("address"),
                    ver = pInp.getString("ver"),
                )
                assertEquals("case[$ci] ton proof sig", proofV.getString("signature"), proof.signature)
                assertEquals("case[$ci] ton proof addr", proofV.getString("address"), proof.address)
                assertEquals(
                    "case[$ci] ton proof stateInit",
                    proofV.getString("stateInit"),
                    KwChainsTon.tonInitB64(acc0.getString("publicKey"), pInp.getString("ver")),
                )

                val sdV = tonV.getJSONObject("signData")
                val sdInp = sdV.getJSONObject("input")
                val sd = KwChainsTon.tonSignData(
                    seedHex = priv,
                    type = sdInp.getString("type"),
                    text = sdInp.getString("text"),
                    domain = sdInp.getString("domain"),
                    timestamp = sdInp.getLong("timestamp"),
                    from = acc0.getString("address"),
                    ver = sdInp.getString("ver"),
                )
                assertEquals("case[$ci] ton signData sig", sdV.getString("signature"), sd.signature)
                assertEquals("case[$ci] ton signData addr", sdV.getString("address"), sd.address)

                val txV = tonV.getJSONObject("tx")
                val tInp = txV.getJSONObject("input")
                val built = KwChainsTon.tonBuild(
                    KwChainsTon.TonRequest(
                        from = tInp.getString("from"),
                        to = tInp.getString("to"),
                        amount = tInp.getString("amount"),
                        token = "native",
                        version = tInp.getString("version"),
                        seqno = tInp.getInt("seqno"),
                        deployed = tInp.getBoolean("deployed"),
                        validUntil = tInp.getLong("validUntil"),
                        memo = tInp.getString("memo"),
                        fee = BigInteger("10000000"),
                    ),
                    priv,
                )
                assertEquals("case[$ci] ton tx rawBase64", txV.getString("rawBase64"), built.raw)
                assertEquals("case[$ci] ton tx hash", txV.getString("txHash"), built.hash)
            }

            // 11. XMR
            run {
                val xmrV = sigs.getJSONObject("xmr")
                val fixedMsg = sigs.getJSONObject("eth").getJSONObject("message").getString("text")
                val msgHash = KwBytes.hex(KwBytes.keccak256(fixedMsg.toByteArray(Charsets.UTF_8)))
                assertEquals("case[$ci] xmr keccak", xmrV.getString("keccakMsgHex"), msgHash)
            }
        }
    }

    @Test
    fun `passkeys v1 v2 v3 for 3 sites match JS byte for byte`() {
        val cases = root.getJSONArray("cases")
        for (ci in 0 until cases.length()) {
            val c = cases.getJSONObject(ci)
            val icp0 = c.getJSONObject("chains").getJSONArray("icp").getJSONObject(0)
            val icpPriv0 = icp0.getString("privateKey")
            val icpAddr0 = icp0.getString("address")
            val pks = c.getJSONObject("passkeys")

            for (rp in listOf("id.ai", "github.com", "example.com")) {
                val pv = pks.getJSONObject(rp)
                val origin = pv.getString("origin")
                val challenge = KwBytes.unhex(pv.getString("challengeHex"))
                val prfSalt = KwBytes.unhex(pv.getString("prfSaltHex"))
                val authData = KwBytes.unhex(pv.getString("authDataHex"))
                val cdh = KwBytes.unhex(pv.getString("cdhHex"))

                // v1
                val v1 = pv.getJSONObject("v1")
                val v1IdsExpected = v1.getJSONArray("ids")
                val v1IdsActual = KwPasskey.ids(icpPriv0, rp, 3)
                assertEquals(v1IdsExpected.length(), v1IdsActual.size)
                for (i in 0 until v1IdsExpected.length()) {
                    assertEquals("case[$ci] $rp v1.ids[$i]", v1IdsExpected.getString(i), v1IdsActual[i])
                }
                assertEquals("case[$ci] $rp v1.cose", v1.getString("coseHex"), KwBytes.hex(KwPasskey.coseOf(icpPriv0, rp, 1)))

                val mk1 = KwPasskey.makeV1(icpPriv0, rp, 1, challenge, origin)
                val mk1V = v1.getJSONObject("make")
                assertEquals("case[$ci] $rp v1.make.id", mk1V.getString("id"), mk1.credId)
                assertEquals("case[$ci] $rp v1.make.attObj", mk1V.getString("attObj"), mk1.attObj)
                assertEquals("case[$ci] $rp v1.make.clientData", mk1V.getString("clientData"), mk1.clientData)

                val mkh1 = KwPasskey.makeH1(icpPriv0, rp, 1, uv = true)
                val mkh1V = v1.getJSONObject("makeH")
                assertEquals("case[$ci] $rp v1.makeH.credId", mkh1V.getString("credId"), mkh1.credId)
                assertEquals("case[$ci] $rp v1.makeH.publicKey", mkh1V.getString("publicKey"), mkh1.publicKey)
                assertEquals("case[$ci] $rp v1.makeH.attObj", mkh1V.getString("attestationObject"), mkh1.attestationObject)

                val as1 = KwPasskey.assertV1(icpPriv0, rp, 1, challenge, origin)!!
                val as1V = v1.getJSONObject("assert")
                assertEquals("case[$ci] $rp v1.assert.id", as1V.getString("id"), as1.credId)
                assertEquals("case[$ci] $rp v1.assert.authData", as1V.getString("authData"), as1.authData)
                assertEquals("case[$ci] $rp v1.assert.sig", as1V.getString("sig"), as1.sig)
                assertEquals("case[$ci] $rp v1.assert.clientData", as1V.getString("clientData"), as1.clientData)

                val prf1 = KwPasskey.prfH1(icpPriv0, rp, 1, listOf(prfSalt))
                assertEquals("case[$ci] $rp v1.prf", v1.getString("prfFirstB64"), prf1[0])

                // v2
                val v2 = pv.getJSONObject("v2")
                val v2Cred = KwPasskey.slotId2(icpAddr0, rp, 1)
                assertEquals("case[$ci] $rp v2.slotCred", v2.getString("slotCredB64"), KwPasskey.b64u(v2Cred))
                val v2Sel = KwPasskey.Selector.Slot(1)
                val mk2 = KwPasskey.makeH2(icpPriv0, rp, v2Sel, v2Cred, uv = true)
                val mk2V = v2.getJSONObject("make")
                assertEquals("case[$ci] $rp v2.make.credId", mk2V.getString("credId"), mk2.credId)
                assertEquals("case[$ci] $rp v2.make.publicKey", mk2V.getString("publicKey"), mk2.publicKey)
                assertEquals("case[$ci] $rp v2.make.attObj", mk2V.getString("attestationObject"), mk2.attestationObject)

                val as2 = KwPasskey.assertH2(icpPriv0, rp, v2Sel, v2Cred, authData, cdh)
                val as2V = v2.getJSONObject("assert")
                assertEquals("case[$ci] $rp v2.assert.credId", as2V.getString("credId"), as2.credId)
                assertEquals("case[$ci] $rp v2.assert.sig", as2V.getString("sig"), as2.sig)

                val prf2 = KwPasskey.prfH2(icpPriv0, rp, v2Sel, listOf(prfSalt))
                assertEquals("case[$ci] $rp v2.prf", v2.getString("prfFirstB64"), prf2[0])

                // v3
                val v3 = pv.getJSONObject("v3")
                val v3Cred = KwPasskey.slotId3(icpPriv0, rp, 1)
                assertEquals("case[$ci] $rp v3.cred", v3.getString("credB64"), KwPasskey.b64u(v3Cred))
                val v3Sel = KwPasskey.Selector.Slot(1)
                val mk3 = KwPasskey.makeH3(icpPriv0, rp, v3Sel, v3Cred, uv = true)
                val mk3V = v3.getJSONObject("make")
                assertEquals("case[$ci] $rp v3.make.credId", mk3V.getString("credId"), mk3.credId)
                assertEquals("case[$ci] $rp v3.make.publicKey", mk3V.getString("publicKey"), mk3.publicKey)
                assertEquals("case[$ci] $rp v3.make.attObj", mk3V.getString("attestationObject"), mk3.attestationObject)

                val as3 = KwPasskey.assertH3(icpPriv0, rp, v3Sel, v3Cred, authData, cdh)
                val as3V = v3.getJSONObject("assert")
                assertEquals("case[$ci] $rp v3.assert.credId", as3V.getString("credId"), as3.credId)
                assertEquals("case[$ci] $rp v3.assert.sig", as3V.getString("sig"), as3.sig)

                val prf3 = KwPasskey.prfH3(icpPriv0, rp, v3Sel, listOf(prfSalt))
                assertEquals("case[$ci] $rp v3.prf", v3.getString("prfFirstB64"), prf3[0])

                // Verify KwPasskey.find locates v3, v2, and v1 credentials from 0 bytes stored
                val keyList = listOf(KwPasskey.KeyEntry(from = icpAddr0, key = icpPriv0))
                assertEquals(3, KwPasskey.find(keyList, rp, v3Cred)?.version)
                assertEquals(2, KwPasskey.find(keyList, rp, v2Cred)?.version)
                assertEquals(1, KwPasskey.find(keyList, rp, KwBytes.unhex(v1IdsActual[0]))?.version)
            }
        }
    }

    @Test
    fun `textAuth vault derivation and KwEngineCore seal open ops match JS byte for byte`() {
        val cases = root.getJSONArray("cases")
        for (ci in 0 until cases.length()) {
            val c = cases.getJSONObject(ci)
            val ta = c.getJSONObject("textAuth")
            val icpPrivHex = ta.getString("icpPrivHex")
            val vaultV = ta.getJSONObject("vault")

            val vault = KwPasskey.vault(icpPrivHex)
            assertEquals("case[$ci] vaultMaster", vaultV.getString("vaultMaster"), vault.vaultMaster)
            assertEquals("case[$ci] vaultIdSk", vaultV.getString("vaultIdSk"), vault.vaultIdSk)
            assertEquals("case[$ci] vaultIdPk", vaultV.getString("vaultIdPk"), vault.vaultIdPk)

            val master = KwPasskey.unb64u(vault.vaultMaster)

            // derive
            val dV = ta.getJSONObject("derive")
            val dActual = KwEngineCore.derive(master, dV.getString("info"), 32)
            assertEquals("case[$ci] ta.derive", dV.getString("outHex"), KwBytes.hex(dActual))

            // mac
            val mV = ta.getJSONObject("mac")
            val mActual = KwEngineCore.mac(master, mV.getString("info"), KwBytes.unhex(mV.getString("dataHex")))
            assertEquals("case[$ci] ta.mac", mV.getString("outHex"), KwBytes.hex(mActual))

            // openRec on JS-sealed v2 record + roundtrip sealRec/openRec
            val recV = ta.getJSONObject("sealRec")
            val jsRecCt = KwBytes.unhex(recV.getString("cipherHex"))
            val expectedRecPlain = KwBytes.unhex(recV.getString("plainHex"))
            val openedRec = KwEngineCore.openRec(
                master = master,
                kind = recV.getInt("kind"),
                idHex = recV.getString("idHex"),
                ver = recV.getString("ver"),
                deleted = recV.getBoolean("deleted"),
                b = jsRecCt,
                migratedAt = null,
            )
            assertEquals(2, openedRec.format)
            assertArrayEquals("case[$ci] ta.openRec(js)", expectedRecPlain, openedRec.pt)

            val kotlinSealedRec = KwEngineCore.sealRec(
                master = master,
                kind = recV.getInt("kind"),
                idHex = recV.getString("idHex"),
                ver = recV.getString("ver"),
                deleted = recV.getBoolean("deleted"),
                pt = expectedRecPlain,
            )
            val reopenedRec = KwEngineCore.openRec(
                master = master,
                kind = recV.getInt("kind"),
                idHex = recV.getString("idHex"),
                ver = recV.getString("ver"),
                deleted = recV.getBoolean("deleted"),
                b = kotlinSealedRec,
                migratedAt = null,
            )
            assertArrayEquals("case[$ci] ta.sealRec roundtrip", expectedRecPlain, reopenedRec.pt)

            // openPart on JS-sealed chunk + roundtrip
            val partV = ta.getJSONObject("sealPart")
            val jsPartCt = KwBytes.unhex(partV.getString("cipherHex"))
            val expectedPartPlain = KwBytes.unhex(partV.getString("plainHex"))
            val openedPart = KwEngineCore.openPart(master, partV.getString("idHex"), partV.getInt("index"), jsPartCt)
            assertArrayEquals("case[$ci] ta.openPart(js)", expectedPartPlain, openedPart)
            val kotlinPart = KwEngineCore.sealPart(master, partV.getString("idHex"), partV.getInt("index"), expectedPartPlain)
            assertArrayEquals("case[$ci] ta.sealPart roundtrip", expectedPartPlain, KwEngineCore.openPart(master, partV.getString("idHex"), partV.getInt("index"), kotlinPart))

            // openKeyed on JS-sealed blob + roundtrip
            val kV = ta.getJSONObject("sealKeyed")
            val jsKeyedCt = KwBytes.unhex(kV.getString("cipherHex"))
            val expectedKeyedPlain = KwBytes.unhex(kV.getString("plainHex"))
            val aad = KwBytes.unhex(kV.getString("aadHex"))
            val openedKeyed = KwEngineCore.openKeyed(master, kV.getString("info"), jsKeyedCt, aad)
            assertArrayEquals("case[$ci] ta.openKeyed(js)", expectedKeyedPlain, openedKeyed)
            val kotlinKeyed = KwEngineCore.sealKeyed(master, kV.getString("info"), expectedKeyedPlain, aad)
            assertArrayEquals("case[$ci] ta.sealKeyed roundtrip", expectedKeyedPlain, KwEngineCore.openKeyed(master, kV.getString("info"), kotlinKeyed, aad))
        }
    }

    @Test
    fun `monero 25-word seed and argon2id match JS byte for byte`() {
        val x25 = root.getJSONObject("xmr25")
        val mnemonic = x25.getString("mnemonic")
        assertTrue(KwSeeds.isMonero25Seed(mnemonic))
        val ssk = KwSeeds.xmrWordsToSpendKeyHex(mnemonic)
        assertEquals("xmr25 spendKey", x25.getString("spendKey"), ssk)
        val acc = KwDerive.xmrAccount(ssk)
        assertEquals("xmr25 viewKey", x25.getString("viewKey"), acc.viewKey)
        assertEquals("xmr25 addr0", x25.getString("address0"), KwDerive.xmrAddr(acc, 0, 0))
        assertEquals("xmr25 addr1", x25.getString("address1"), KwDerive.xmrAddr(acc, 0, 1))

        val a2 = root.getJSONObject("argon2id")
        val hash = KwBytes.argon2id(
            pass = a2.getString("password").toByteArray(Charsets.UTF_8),
            salt = KwBytes.unhex(a2.getString("saltHex")),
            t = a2.getInt("t"),
            mKiB = a2.getInt("m"),
            p = a2.getInt("p"),
            len = a2.getInt("dkLen"),
        )
        assertEquals("argon2id", a2.getString("outHex"), KwBytes.hex(hash))
    }
}
