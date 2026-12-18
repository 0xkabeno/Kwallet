package app.kwallet.crypto

import java.math.BigInteger
import java.security.SecureRandom

/**
 * Account-based chains: Tron (TRX), XRP Ledger (XRP), Internet Computer (ICP).
 * Exact 1:1 port of KwChains.trx, KwChains.xrp, KwChains.icp, and KwD17.xrpSignMsg from web/index.html.
 */
object KwChainsAccount {

    private val RNG = SecureRandom()

    // =========================================================================
    // TRON (TRX + TRC-20 + Stake 2.0 + TIP-191)
    // =========================================================================

    data class TrxRefBlock(val number: Long, val hash: String, val ts: Long)

    data class TrxRequest(
        val from: String,
        val to: String,
        val amount: String, // decimal sun or "max"
        val token: String = "native", // "native" or T... contract address
        val tokenSym: String = "tokens",
        val kind: String = "transfer", // transfer | trx-freeze | trx-unfreeze | trx-withdraw
        val resource: String = "", // ENERGY | BANDWIDTH
        val refBlock: TrxRefBlock,
        val estFee: BigInteger = BigInteger.ZERO,
        val feeLimit: BigInteger = BigInteger.valueOf(30_000_000L),
        val staked: Map<String, BigInteger> = emptyMap(),
        val withdrawable: BigInteger = BigInteger.ZERO,
        val tokenBalance: BigInteger? = null,
        val gasBalance: BigInteger? = null,
    )

    data class TrxResult(
        val raw: String,
        val rawData: String,
        val sig: String,
        val hash: String,
        val fee: BigInteger,
        val amount: BigInteger,
        val kind: String,
    )

    fun trxAddr(address: String): ByteArray {
        val b = KwBytes.b58CheckDecode(address.trim())
        require(b.size == 21 && b[0] == 0x41.toByte()) { "Not a valid Tron address" }
        return b
    }

    fun trxEnc(b21: ByteArray): String = KwBytes.b58CheckEncode(b21)

    fun trxBuild(req: TrxRequest, privHex: String): TrxResult {
        val priv = KwBytes.unhex(privHex)
        require(priv.size == 32) { "Bad key" }
        val owner = trxAddr(req.from)
        val to = trxAddr(req.to)
        val pubUncomp = KwBytes.secp256k1PubUncompressed(priv)
        val own2 = KwBytes.concat(byteArrayOf(0x41), KwBytes.keccak256(pubUncomp.copyOfRange(1, 65)).copyOfRange(12, 32))
        require(own2.contentEquals(owner)) { "Key does not match the sending address" }

        val rb = req.refBlock
        require(rb.number > 0 && Regex("^[0-9a-fA-F]{64}$").matches(rb.hash) && rb.ts > 0) { "Missing recent block" }
        val bh = KwBytes.unhex(rb.hash)
        val num = KwBytes.bigIntToBe(BigInteger.valueOf(rb.number), 8)
        val tok = req.token != "native"
        val fee = req.estFee
        val bal = req.tokenBalance
        val gbal = req.gasBalance
        val kind = req.kind.ifEmpty { "transfer" }

        val amt: BigInteger
        var feeLimit = BigInteger.ZERO
        val contract: ByteArray

        if (kind == "trx-freeze" || kind == "trx-unfreeze" || kind == "trx-withdraw") {
            require(req.to == req.from) { "Staking stays on your own account" }
            val resc = when (req.resource) {
                "ENERGY" -> 1
                "BANDWIDTH" -> 0
                else -> -1
            }
            require(kind == "trx-withdraw" || resc >= 0) { "Pick Energy or Bandwidth" }
            val stakedBal = req.staked[req.resource]
            when (kind) {
                "trx-withdraw" -> {
                    amt = req.withdrawable
                    require(amt > BigInteger.ZERO) { "Nothing to withdraw yet" }
                    require(gbal == null || fee <= gbal) { "Not enough TRX for the network fee" }
                }
                "trx-freeze" -> {
                    amt = amountFor(req.amount, fee, gbal, true)
                    require(amt >= BigInteger.valueOf(1_000_000L)) { "Stake at least 1 TRX" }
                    require(gbal == null || amt + fee <= gbal) { "Not enough TRX for this amount plus the fee" }
                }
                else -> {
                    amt = if (req.amount == "max") stakedBal ?: throw IllegalArgumentException("Bad amount")
                    else parseU(req.amount) ?: throw IllegalArgumentException("Bad amount")
                    require(amt > BigInteger.ZERO) { "Bad amount" }
                    require(stakedBal == null || amt <= stakedBal) { "More than you have staked for ${req.resource.lowercase()}" }
                    require(gbal == null || fee <= gbal) { "Not enough TRX for the network fee" }
                }
            }
            val body2: ByteArray
            val ty: Int
            val nm: String
            if (kind == "trx-withdraw") {
                body2 = KwBytes.pbBytes(1, owner)
                ty = 56
                nm = "WithdrawExpireUnfreezeContract"
            } else {
                body2 = KwBytes.concat(
                    KwBytes.pbBytes(1, owner),
                    KwBytes.pbInt(2, amt),
                    if (resc != 0) KwBytes.pbInt(3, BigInteger.valueOf(resc.toLong())) else ByteArray(0),
                )
                ty = if (kind == "trx-freeze") 54 else 55
                nm = if (kind == "trx-freeze") "FreezeBalanceV2Contract" else "UnfreezeBalanceV2Contract"
            }
            contract = KwBytes.concat(
                KwBytes.pbInt(1, BigInteger.valueOf(ty.toLong())),
                KwBytes.pbBytes(2, KwBytes.concat(
                    KwBytes.pbBytes(1, ("type.googleapis.com/protocol.$nm").toByteArray(Charsets.UTF_8)),
                    KwBytes.pbBytes(2, body2),
                )),
            )
        } else if (!tok) {
            amt = amountFor(req.amount, fee, gbal, true)
            require(gbal == null || amt + fee <= gbal) { "Not enough TRX for this amount plus the fee" }
            val tc = KwBytes.concat(KwBytes.pbBytes(1, owner), KwBytes.pbBytes(2, to), KwBytes.pbInt(3, amt))
            contract = KwBytes.concat(
                KwBytes.pbInt(1, BigInteger.ONE),
                KwBytes.pbBytes(2, KwBytes.concat(
                    KwBytes.pbBytes(1, "type.googleapis.com/protocol.TransferContract".toByteArray(Charsets.UTF_8)),
                    KwBytes.pbBytes(2, tc),
                )),
            )
        } else {
            val ca = trxAddr(req.token)
            amt = amountFor(req.amount, BigInteger.ZERO, bal, false)
            require(bal == null || amt <= bal) { "Not enough ${req.tokenSym}" }
            feeLimit = if (req.feeLimit > BigInteger.ZERO) req.feeLimit else BigInteger.valueOf(30_000_000L)
            require(feeLimit > BigInteger.ZERO && feeLimit <= BigInteger.valueOf(1_000_000_000L)) { "Bad fee limit" }
            require(gbal == null || fee <= gbal) { "Not enough TRX for the network fee" }
            val data = KwBytes.concat(
                KwBytes.unhex("a9059cbb"),
                ByteArray(12),
                to.copyOfRange(1, 21),
                KwBytes.bigIntToBe(amt, 32),
            )
            val ts = KwBytes.concat(KwBytes.pbBytes(1, owner), KwBytes.pbBytes(2, ca), KwBytes.pbBytes(4, data))
            contract = KwBytes.concat(
                KwBytes.pbInt(1, BigInteger.valueOf(31)),
                KwBytes.pbBytes(2, KwBytes.concat(
                    KwBytes.pbBytes(1, "type.googleapis.com/protocol.TriggerSmartContract".toByteArray(Charsets.UTF_8)),
                    KwBytes.pbBytes(2, ts),
                )),
            )
        }

        val exp = BigInteger.valueOf(rb.ts) + BigInteger.valueOf(120_000L)
        val raw = KwBytes.concat(
            KwBytes.pbBytes(1, num.copyOfRange(6, 8)),
            KwBytes.pbBytes(4, bh.copyOfRange(8, 16)),
            KwBytes.pbInt(8, exp),
            KwBytes.pbBytes(11, contract),
            KwBytes.pbInt(14, BigInteger.valueOf(rb.ts)),
            if (feeLimit > BigInteger.ZERO) KwBytes.pbInt(18, feeLimit) else ByteArray(0),
        )
        val txid = KwBytes.sha256(raw)
        val sg = KwBytes.secp256k1Sign(priv, txid)
        val sig = KwBytes.concat(sg.r, sg.s, byteArrayOf((sg.v + 27).toByte()))
        val full = KwBytes.concat(KwBytes.pbBytes(1, raw), KwBytes.pbBytes(2, sig))
        return TrxResult(
            raw = KwBytes.hex(full),
            rawData = KwBytes.hex(raw),
            sig = KwBytes.hex(sig),
            hash = KwBytes.hex(txid),
            fee = fee,
            amount = amt,
            kind = kind,
        )
    }

    /** TIP-191 personal message signature (65-byte hex r||s||v where v is 0x1b/0x1c). */
    fun trxSignMessage(privHex: String, msgBytes: ByteArray): String {
        val priv = KwBytes.unhex(privHex)
        val prefix = "\u0019TRON Signed Message:\n${msgBytes.size}".toByteArray(Charsets.UTF_8)
        val hash = KwBytes.keccak256(KwBytes.concat(prefix, msgBytes))
        val sg = KwBytes.secp256k1Sign(priv, hash)
        return KwBytes.hex(KwBytes.concat(sg.r, sg.s, byteArrayOf((sg.v + 27).toByte())))
    }

    // =========================================================================
    // XRP LEDGER (XRP + IOU + TrustSet + Message)
    // =========================================================================

    data class XrpToken(val cur: ByteArray, val code: String, val issuer: ByteArray, val issuerAddr: String)

    data class XrpRequest(
        val from: String,
        val to: String,
        val amount: String,
        val token: String = "native",
        val tokenSym: String = "tokens",
        val tokenDec: Int = 6,
        val kind: String = "transfer", // transfer | xrp-trustset
        val drops: BigInteger,
        val sequence: Long,
        val lastLedger: Long,
        val reserve: BigInteger = BigInteger.ZERO,
        val sendMax: BigInteger? = null,
        val destinationTag: Long? = null,
        val tokenBalance: BigInteger? = null,
        val gasBalance: BigInteger? = null,
    )

    data class XrpResult(
        val raw: String,
        val hash: String,
        val fee: BigInteger,
        val amount: BigInteger,
        val kind: String,
        val sendMax: BigInteger?,
    )

    fun xrpAcct(address: String): ByteArray {
        val raw = KwBytes.b58Decode(address.trim(), KwBytes.RIPPLE_ALPHABET)
        require(raw.size == 25 && raw[0] == 0.toByte()) { "Not a valid XRP address" }
        val payload = raw.copyOfRange(0, 21)
        val chk = KwBytes.doubleSha256(payload)
        for (i in 0 until 4) require(raw[21 + i] == chk[i]) { "Bad XRP address checksum" }
        return payload.copyOfRange(1, 21)
    }

    fun xrpCur(code: String): ByteArray {
        if (Regex("^[0-9A-Fa-f]{40}$").matches(code)) return KwBytes.unhex(code)
        require(code.length == 3 && !code.equals("XRP", ignoreCase = true)) { "Bad currency code" }
        val o = ByteArray(20)
        for (i in 0 until 3) o[12 + i] = code[i].code.toByte()
        return o
    }

    fun xrpTok(token: String): XrpToken {
        val m = Regex("^([^.]{3}|[0-9A-Fa-f]{40})\\.(r[1-9A-HJ-NP-Za-km-z]{24,34})$").matchEntire(token)
            ?: throw IllegalArgumentException("Bad XRP token")
        val code = m.groupValues[1]
        val issuerAddr = m.groupValues[2]
        return XrpToken(xrpCur(code), code, xrpAcct(issuerAddr), issuerAddr)
    }

    fun xrpIou(units: BigInteger, tk: XrpToken): ByteArray {
        var m = units
        var e = -15
        require(m >= BigInteger.ZERO) { "Bad amount" }
        val head = if (m == BigInteger.ZERO) {
            KwBytes.bigIntToBe(BigInteger("8000000000000000", 16), 8)
        } else {
            val ten16 = BigInteger.TEN.pow(16)
            val ten15 = BigInteger.TEN.pow(15)
            while (m >= ten16) {
                require(m.mod(BigInteger.TEN) == BigInteger.ZERO) { "Amount has more than 16 significant digits" }
                m = m.divide(BigInteger.TEN)
                e++
            }
            while (m < ten15) {
                m = m.multiply(BigInteger.TEN)
                e--
            }
            require(e in -96..80) { "Amount out of range" }
            val top = BigInteger("C000000000000000", 16)
                .or(BigInteger.valueOf((e + 97).toLong()).shiftLeft(54))
                .or(m)
            KwBytes.bigIntToBe(top, 8)
        }
        return KwBytes.concat(head, tk.cur, tk.issuer)
    }

    fun xrpBuild(req: XrpRequest, privHex: String): XrpResult {
        val priv = KwBytes.unhex(privHex)
        require(priv.size == 32) { "Bad key" }
        val pub = KwBytes.secp256k1PubCompressed(priv)
        val acc = KwBytes.hash160(pub)
        require(acc.contentEquals(xrpAcct(req.from))) { "Key does not match the sending address" }

        val fee = req.drops
        require(fee >= BigInteger.TEN && fee <= BigInteger.valueOf(2_000_000L)) { "Bad fee" }
        require(req.sequence > 0) { "Bad sequence" }
        require(req.lastLedger > 0) { "Missing ledger index" }

        val dest = xrpAcct(req.to)
        val gbal = req.gasBalance
        val bal = req.tokenBalance
        val spend = if (gbal != null) gbal - req.reserve else null
        val kind = req.kind.ifEmpty { "transfer" }
        val tok = req.token.isNotEmpty() && req.token != "native"
        val tk = if (tok) xrpTok(req.token) else null

        val amt: BigInteger = when {
            kind == "xrp-trustset" -> {
                require(tk != null) { "Missing token" }
                require(req.to == req.from) { "A trust line is set on your own account" }
                val a = parseU(req.amount) ?: BigInteger.ZERO
                require(a >= BigInteger.ZERO) { "Bad limit" }
                require(spend == null || fee <= spend) { "Not enough XRP above the reserve for the fee" }
                a
            }
            tok -> {
                require(req.tokenDec == 15) { "Bad token decimals" }
                val a = amountFor(req.amount, BigInteger.ZERO, bal, false)
                require(bal == null || a <= bal) { "Not enough ${req.tokenSym}" }
                require(spend == null || fee <= spend) { "Not enough XRP above the reserve for the fee" }
                a
            }
            else -> {
                val a = amountFor(req.amount, fee, spend, true)
                require(spend == null || a + fee <= spend) { "Not enough XRP above the reserve for this amount plus the fee" }
                require(a <= BigInteger("100000000000000000")) { "Amount too large" }
                a
            }
        }

        val sendMax = if (tok && kind != "xrp-trustset" && req.sendMax != null && req.sendMax > BigInteger.ZERO) {
            require(req.sendMax >= amt && req.sendMax <= amt.multiply(BigInteger.TWO)) { "Bad SendMax" }
            req.sendMax
        } else null

        val tag = req.destinationTag
        if (tag != null) require(tag in 0L..4294967295L) { "Bad destination tag" }

        fun amtF(code: Int, v: BigInteger): ByteArray =
            KwBytes.concat(byteArrayOf((0x60 or code).toByte()), KwBytes.bigIntToBe(BigInteger("4000000000000000", 16).or(v), 8))

        fun fields(sig: ByteArray?): ByteArray {
            val sigPart = if (sig != null) KwBytes.concat(byteArrayOf(0x74, sig.size.toByte()), sig) else ByteArray(0)
            if (kind == "xrp-trustset") {
                return KwBytes.concat(
                    byteArrayOf(0x12), KwBytes.bigIntToBe(BigInteger.valueOf(20), 2),
                    byteArrayOf(0x22), KwBytes.bigIntToBe(BigInteger.valueOf(0x00020000L), 4),
                    byteArrayOf(0x24), KwBytes.bigIntToBe(BigInteger.valueOf(req.sequence), 4),
                    byteArrayOf(0x20, 0x1b), KwBytes.bigIntToBe(BigInteger.valueOf(req.lastLedger), 4),
                    byteArrayOf(0x63), xrpIou(amt, tk!!),
                    amtF(8, fee),
                    byteArrayOf(0x73, pub.size.toByte()), pub,
                    sigPart,
                    byteArrayOf(0x81.toByte(), 20), acc,
                )
            }
            return KwBytes.concat(
                byteArrayOf(0x12), KwBytes.bigIntToBe(BigInteger.ZERO, 2),
                byteArrayOf(0x22), KwBytes.bigIntToBe(BigInteger.ZERO, 4),
                byteArrayOf(0x24), KwBytes.bigIntToBe(BigInteger.valueOf(req.sequence), 4),
                if (tag != null) KwBytes.concat(byteArrayOf(0x2e), KwBytes.bigIntToBe(BigInteger.valueOf(tag), 4)) else ByteArray(0),
                byteArrayOf(0x20, 0x1b), KwBytes.bigIntToBe(BigInteger.valueOf(req.lastLedger), 4),
                if (tok) KwBytes.concat(byteArrayOf(0x61), xrpIou(amt, tk!!)) else amtF(1, amt),
                amtF(8, fee),
                if (sendMax != null) KwBytes.concat(byteArrayOf(0x69), xrpIou(sendMax, tk!!)) else ByteArray(0),
                byteArrayOf(0x73, pub.size.toByte()), pub,
                sigPart,
                byteArrayOf(0x81.toByte(), 20), acc,
                byteArrayOf(0x83.toByte(), 20), dest,
            )
        }

        val digest = KwBytes.sha512(KwBytes.concat(KwBytes.unhex("53545800"), fields(null))).copyOfRange(0, 32)
        val sg = KwBytes.secp256k1Sign(priv, digest)
        val sig = KwBytes.derEncode(sg.r, sg.s)
        val full = fields(sig)
        val h = KwBytes.sha512(KwBytes.concat(KwBytes.unhex("54584e00"), full)).copyOfRange(0, 32)
        return XrpResult(
            raw = KwBytes.hex(full).uppercase(),
            hash = KwBytes.hex(h).uppercase(),
            fee = fee,
            amount = amt,
            kind = kind,
            sendMax = sendMax,
        )
    }

    /** GemWallet signMessage: secp256k1 over sha512half(message bytes), DER uppercase hex. */
    fun xrpSignMsg(privHex: String, msgBytes: ByteArray, from: String): Pair<String, String> {
        val priv = KwBytes.unhex(privHex)
        val pub = KwBytes.secp256k1PubCompressed(priv)
        val acc = KwBytes.hash160(pub)
        require(acc.contentEquals(xrpAcct(from))) { "Key does not match the account" }
        val digest = KwBytes.sha512(msgBytes).copyOfRange(0, 32)
        val sg = KwBytes.secp256k1Sign(priv, digest)
        val derHex = KwBytes.hex(KwBytes.derEncode(sg.r, sg.s)).uppercase()
        return derHex to KwBytes.hex(pub).uppercase()
    }

    // =========================================================================
    // INTERNET COMPUTER (ICP Ledger + ICRC-1 + CBOR ic-request + WebAuthn call)
    // =========================================================================

    const val ICP_LEDGER = "ryjl3-tyaaa-aaaaa-aaaba-cai"

    data class IcpRequest(
        val from: String,
        val to: String,
        val amount: String,
        val token: String = "native",
        val tokenSym: String = "ICP",
        val tokenDec: Int = 8,
        val fee: BigInteger = BigInteger.valueOf(10_000L),
        val nowMs: Long = System.currentTimeMillis(),
        val tokenBalance: BigInteger? = null,
        val gasBalance: BigInteger? = null,
        val nonce: ByteArray? = null, // optional deterministic 8-byte nonce for tests
    )

    data class IcpCallResult(
        val raw: String,
        val hash: String,
        val content: String = "",
        val sender: String = "",
    )

    data class IcpBuildResult(
        val raw: String,
        val hash: String,
        val amount: BigInteger,
        val fee: BigInteger,
        val canister: String,
    )

    fun icpIdHash(s: String): Long {
        var h = 0L
        for (ch in s) {
            h = (h * 223L + ch.code.toLong()) and 0xffffffffL
        }
        return h
    }

    fun icpPrinBytes(text: String): ByteArray {
        val q = text.lowercase().replace("-", "")
        require(q.isNotEmpty() && Regex("^[a-z2-7]+$").matches(q)) { "Not a valid ICP principal" }
        val ob = KwBytes.base32Decode(q)
        require(ob.size >= 4) { "Not a valid ICP principal" }
        val pb = ob.copyOfRange(4, ob.size)
        val crc = KwBytes.crc32(pb)
        val got = ((ob[0].toLong() and 0xff) shl 24) or
            ((ob[1].toLong() and 0xff) shl 16) or
            ((ob[2].toLong() and 0xff) shl 8) or
            (ob[3].toLong() and 0xff)
        require(pb.size <= 29 && crc == got) { "Bad ICP principal checksum" }
        require(KwDerive.icpPrincipalText(pb) == text.lowercase()) { "Not a valid ICP principal" }
        return pb
    }

    fun icpAcctId(text: String): ByteArray {
        val s = text.lowercase()
        require(Regex("^[0-9a-f]{64}$").matches(s)) { "Not a valid ICP account ID" }
        val b = KwBytes.unhex(s)
        val crc = KwBytes.crc32(b.copyOfRange(4, b.size))
        val got = ((b[0].toLong() and 0xff) shl 24) or
            ((b[1].toLong() and 0xff) shl 16) or
            ((b[2].toLong() and 0xff) shl 8) or
            (b[3].toLong() and 0xff)
        require(crc == got) { "Bad ICP account ID checksum" }
        return b
    }

    fun icrc1Arg(toPrin: ByteArray, amount: BigInteger, fee: BigInteger, nowNs: BigInteger): ByteArray {
        val OPT_BLOB = 1L; val BLOB = 2L; val ACCT = 3L; val OPT_NAT = 4L; val OPT_N64 = 5L
        fun rec(fields: List<Pair<Long, Long>>): ByteArray {
            val sorted = fields.sortedBy { it.first }
            val parts = mutableListOf(KwBytes.sleb(-20L), KwBytes.uleb(sorted.size.toLong()))
            for ((fid, fty) in sorted) {
                parts.add(KwBytes.uleb(fid))
                parts.add(KwBytes.sleb(fty))
            }
            return KwBytes.concat(*parts.toTypedArray())
        }
        val top = listOf(
            icpIdHash("from_subaccount") to OPT_BLOB,
            icpIdHash("to") to ACCT,
            icpIdHash("amount") to -3L,
            icpIdHash("fee") to OPT_NAT,
            icpIdHash("memo") to OPT_BLOB,
            icpIdHash("created_at_time") to OPT_N64,
        )
        val types = listOf(
            rec(top),
            KwBytes.concat(KwBytes.sleb(-18L), KwBytes.sleb(BLOB)),
            KwBytes.concat(KwBytes.sleb(-19L), KwBytes.sleb(-5L)),
            rec(listOf(icpIdHash("owner") to -24L, icpIdHash("subaccount") to OPT_BLOB)),
            KwBytes.concat(KwBytes.sleb(-18L), KwBytes.sleb(-3L)),
            KwBytes.concat(KwBytes.sleb(-18L), KwBytes.sleb(-8L)),
        )
        val acctMap = mapOf(
            icpIdHash("owner") to KwBytes.concat(byteArrayOf(1), KwBytes.uleb(toPrin.size.toLong()), toPrin),
            icpIdHash("subaccount") to byteArrayOf(0),
        )
        val acctBytes = KwBytes.concat(*acctMap.keys.sorted().map { acctMap[it]!! }.toTypedArray())
        val vals = mapOf(
            icpIdHash("from_subaccount") to byteArrayOf(0),
            icpIdHash("to") to acctBytes,
            icpIdHash("amount") to KwBytes.uleb(amount),
            icpIdHash("fee") to KwBytes.concat(byteArrayOf(1), KwBytes.uleb(fee)),
            icpIdHash("memo") to byteArrayOf(0),
            icpIdHash("created_at_time") to KwBytes.concat(byteArrayOf(1), KwBytes.bigIntToLe(nowNs, 8)),
        )
        val body = KwBytes.concat(*top.map { it.first }.sorted().map { vals[it]!! }.toTypedArray())
        return KwBytes.concat(
            "DIDL".toByteArray(Charsets.UTF_8),
            KwBytes.uleb(types.size.toLong()),
            KwBytes.concat(*types.toTypedArray()),
            KwBytes.uleb(1L),
            KwBytes.sleb(0L),
            body,
        )
    }

    fun icpLegacyArg(toAcct: ByteArray, amount: BigInteger, fee: BigInteger, nowNs: BigInteger): ByteArray {
        val TOK = 1L; val OPT_BLOB = 2L; val BLOB = 3L; val OPT_TS = 4L; val TS = 5L
        val e8 = icpIdHash("e8s"); val ts = icpIdHash("timestamp_nanos")
        fun rec(fields: List<Pair<Long, Long>>): ByteArray {
            val sorted = fields.sortedBy { it.first }
            val parts = mutableListOf(KwBytes.sleb(-20L), KwBytes.uleb(sorted.size.toLong()))
            for ((fid, fty) in sorted) {
                parts.add(KwBytes.uleb(fid))
                parts.add(KwBytes.sleb(fty))
            }
            return KwBytes.concat(*parts.toTypedArray())
        }
        val top = listOf(
            icpIdHash("memo") to -8L,
            icpIdHash("amount") to TOK,
            icpIdHash("fee") to TOK,
            icpIdHash("from_subaccount") to OPT_BLOB,
            icpIdHash("to") to BLOB,
            icpIdHash("created_at_time") to OPT_TS,
        )
        val types = listOf(
            rec(top),
            rec(listOf(e8 to -8L)),
            KwBytes.concat(KwBytes.sleb(-18L), KwBytes.sleb(BLOB)),
            KwBytes.concat(KwBytes.sleb(-19L), KwBytes.sleb(-5L)),
            KwBytes.concat(KwBytes.sleb(-18L), KwBytes.sleb(TS)),
            rec(listOf(ts to -8L)),
        )
        val vals = mapOf(
            icpIdHash("memo") to KwBytes.bigIntToLe(BigInteger.ZERO, 8),
            icpIdHash("amount") to KwBytes.bigIntToLe(amount, 8),
            icpIdHash("fee") to KwBytes.bigIntToLe(fee, 8),
            icpIdHash("from_subaccount") to byteArrayOf(0),
            icpIdHash("to") to KwBytes.concat(KwBytes.uleb(toAcct.size.toLong()), toAcct),
            icpIdHash("created_at_time") to KwBytes.concat(byteArrayOf(1), KwBytes.bigIntToLe(nowNs, 8)),
        )
        val body = KwBytes.concat(*top.map { it.first }.sorted().map { vals[it]!! }.toTypedArray())
        return KwBytes.concat(
            "DIDL".toByteArray(Charsets.UTF_8),
            KwBytes.uleb(types.size.toLong()),
            KwBytes.concat(*types.toTypedArray()),
            KwBytes.uleb(1L),
            KwBytes.sleb(0L),
            body,
        )
    }

    private fun cbEncode(v: Any): ByteArray = when (v) {
        is ByteArray -> KwBytes.cborBytes(v)
        is String -> KwBytes.cborText(v)
        is BigInteger -> KwBytes.cborUint(v)
        is Map<*, *> -> {
            val parts = mutableListOf(KwBytes.cborHead(5, v.size.toLong()))
            for ((k, value) in v) {
                parts.add(cbEncode(k as String))
                parts.add(cbEncode(value!!))
            }
            KwBytes.concat(*parts.toTypedArray())
        }
        else -> throw IllegalArgumentException("Unsupported CBOR value: $v")
    }

    fun icpReqId(content: Map<String, Any>): ByteArray {
        val parts = content.map { (k, v) ->
            val hv = when (v) {
                is ByteArray -> KwBytes.sha256(v)
                is String -> KwBytes.sha256(v.toByteArray(Charsets.UTF_8))
                is BigInteger -> KwBytes.sha256(KwBytes.uleb(v))
                else -> throw IllegalArgumentException("Bad ICP content value")
            }
            KwBytes.concat(KwBytes.sha256(k.toByteArray(Charsets.UTF_8)), hv)
        }.sortedWith { a, b ->
            var cmp = 0
            for (i in 0 until minOf(a.size, b.size)) {
                val da = a[i].toInt() and 0xff
                val db = b[i].toInt() and 0xff
                if (da != db) { cmp = da - db; break }
            }
            cmp
        }
        return KwBytes.sha256(KwBytes.concat(*parts.toTypedArray()))
    }

    fun icpCall(
        privHex: String,
        canister: String,
        method: String,
        arg: ByteArray,
        senderExpected: ByteArray,
        nowMs: Long,
        nonceOverride: ByteArray? = null,
    ): IcpCallResult {
        val priv = KwBytes.unhex(privHex)
        val pu = KwBytes.secp256k1PubUncompressed(priv)
        val sender = KwDerive.icpPrincipalFromSecp256k1Uncompressed(pu)
        require(sender.contentEquals(senderExpected)) { "Key does not match the account" }

        val exp = BigInteger.valueOf(nowMs + 240_000L).multiply(BigInteger.valueOf(1_000_000L))
        val nonce = nonceOverride ?: ByteArray(8).also { RNG.nextBytes(it) }
        val content = linkedMapOf<String, Any>(
            "request_type" to "call",
            "sender" to sender,
            "ingress_expiry" to exp,
            "canister_id" to icpPrinBytes(canister),
            "method_name" to method,
            "arg" to arg,
            "nonce" to nonce,
        )
        val rid = icpReqId(content)
        val dig = KwBytes.sha256(KwBytes.concat(byteArrayOf(10), "ic-request".toByteArray(Charsets.UTF_8), rid))
        val sg = KwBytes.secp256k1Sign(priv, dig)
        val sig = KwBytes.concat(sg.r, sg.s)
        val der = KwBytes.concat(KwBytes.unhex("3056301006072a8648ce3d020106052b8104000a034200"), pu)
        val env = KwBytes.concat(
            byteArrayOf(0xd9.toByte(), 0xd9.toByte(), 0xf7.toByte()),
            cbEncode(linkedMapOf("content" to content, "sender_pubkey" to der, "sender_sig" to sig)),
        )
        return IcpCallResult(
            raw = KwBytes.hex(env),
            hash = KwBytes.hex(rid),
            content = KwBytes.hex(cbEncode(content)),
            sender = KwDerive.icpPrincipalText(sender),
        )
    }

    data class WebAuthnSig(val authDataHex: String, val clientDataHex: String, val sigHex: String)

    fun icpPkCall(
        coseHex: String,
        canister: String,
        method: String,
        arg: ByteArray,
        nowMs: Long,
        signFn: (ByteArray) -> WebAuthnSig,
        nonceOverride: ByteArray? = null,
    ): IcpCallResult {
        val der = KwBytes.concat(KwBytes.unhex("305e300c060a2b0601040183b8430101034e00"), KwBytes.unhex(coseHex))
        require(der.size == 96) { "Bad passkey key" }
        val sender = KwBytes.concat(KwBytes.sha224(der), byteArrayOf(2))
        val exp = BigInteger.valueOf(nowMs + 240_000L).multiply(BigInteger.valueOf(1_000_000L))
        val nonce = nonceOverride ?: ByteArray(8).also { RNG.nextBytes(it) }
        val content = linkedMapOf<String, Any>(
            "request_type" to "call",
            "sender" to sender,
            "ingress_expiry" to exp,
            "canister_id" to icpPrinBytes(canister),
            "method_name" to method,
            "arg" to arg,
            "nonce" to nonce,
        )
        val rid = icpReqId(content)
        val w = signFn(KwBytes.concat(byteArrayOf(10), "ic-request".toByteArray(Charsets.UTF_8), rid))
        val ss = KwBytes.concat(
            byteArrayOf(0xd9.toByte(), 0xd9.toByte(), 0xf7.toByte()),
            cbEncode(linkedMapOf(
                "authenticator_data" to KwBytes.unhex(w.authDataHex),
                "client_data_json" to String(KwBytes.unhex(w.clientDataHex), Charsets.UTF_8),
                "signature" to KwBytes.unhex(w.sigHex),
            )),
        )
        val env = KwBytes.concat(
            byteArrayOf(0xd9.toByte(), 0xd9.toByte(), 0xf7.toByte()),
            cbEncode(linkedMapOf("content" to content, "sender_pubkey" to der, "sender_sig" to ss)),
        )
        return IcpCallResult(
            raw = KwBytes.hex(env),
            hash = KwBytes.hex(rid),
            sender = KwDerive.icpPrincipalText(sender),
        )
    }

    fun icpBuild(req: IcpRequest, privHex: String): IcpBuildResult {
        val tok = req.token != "native"
        val fee = req.fee
        val ledger = if (tok) req.token else ICP_LEDGER
        icpPrinBytes(ledger)

        val isAcct = Regex("^[0-9a-fA-F]{64}$").matches(req.to)
        if (isAcct) require(!tok) { "ICRC tokens go to a principal, not an account ID" }

        val gbal = if (tok) req.tokenBalance else req.gasBalance
        val amt = amountFor(req.amount, fee, gbal, true)
        require(gbal == null || amt + fee <= gbal) { "Not enough ${if (tok) req.tokenSym else "ICP"} for this amount plus the fee" }

        val now = if (req.nowMs > 1_600_000_000_000L) req.nowMs else System.currentTimeMillis()
        val ns = BigInteger.valueOf(now).multiply(BigInteger.valueOf(1_000_000L))
        val me = icpPrinBytes(req.from)
        val (arg, method) = if (isAcct) {
            icpLegacyArg(icpAcctId(req.to), amt, fee, ns) to "transfer"
        } else {
            icrc1Arg(icpPrinBytes(req.to), amt, fee, ns) to "icrc1_transfer"
        }
        val s = icpCall(privHex, ledger, method, arg, me, now, req.nonce)
        return IcpBuildResult(raw = s.raw, hash = s.hash, amount = amt, fee = fee, canister = ledger)
    }

    fun icpSignMessage(privHex: String, msgBytes: ByteArray): String {
        val priv = KwBytes.unhex(privHex)
        val digest = KwBytes.sha256(msgBytes)
        val sg = KwBytes.secp256k1Sign(priv, digest)
        return KwBytes.hex(KwBytes.concat(sg.r, sg.s))
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun parseU(s: String?): BigInteger? {
        if (s == null || !Regex("^[0-9]+$").matches(s.trim())) return null
        return BigInteger(s.trim())
    }

    private fun amountFor(amountStr: String, fee: BigInteger, bal: BigInteger?, subFee: Boolean): BigInteger {
        if (amountStr == "max") {
            require(bal != null) { "Missing balance" }
            val v = if (subFee) bal - fee else bal
            require(v > BigInteger.ZERO) { "Not enough balance to cover the fee" }
            return v
        }
        val a = parseU(amountStr) ?: throw IllegalArgumentException("Bad amount")
        require(a > BigInteger.ZERO) { "Bad amount" }
        return a
    }
}
