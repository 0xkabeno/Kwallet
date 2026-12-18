package app.kwallet.crypto

import java.math.BigInteger
import kotlin.math.ceil

/**
 * Exact 1:1 port of Kwallet's Bitcoin (P2WPKH tx builder + BIP-143, BIP-137 ECDSA msg, BIP-322 simple msg, PSBT)
 * and Cardano (CBOR tx builder, native + multi-asset, CIP-30 signTx, CIP-8 signData).
 */
object KwChainsUtxo {
    // ======================== BITCOIN ========================
    data class BtcScript(val script: ByteArray, val kind: String)

    fun btcScript(addr: String): BtcScript {
        val a = addr.trim()
        if (a.startsWith("bc1", ignoreCase = true)) {
            val x = KwBytes.bech32Decode(a) ?: throw IllegalArgumentException("Not a valid Bitcoin address")
            require(x.hrp == "bc") { "Not a Bitcoin mainnet address" }
            val ver = x.data5[0]
            val conv = KwBytes.convertBits(x.data5.copyOfRange(1, x.data5.size), 5, 8, false)
                ?: throw IllegalArgumentException("Not a valid Bitcoin address")
            val prog = ByteArray(conv.size) { conv[it].toByte() }
            require(ver <= 16) { "Not a valid Bitcoin address" }
            if (ver == 0) require(!x.isBech32m && (prog.size == 20 || prog.size == 32)) { "Not a valid Bitcoin address" }
            else require(x.isBech32m && prog.size in 2..40) { "Not a valid Bitcoin address" }
            require(ver != 1 || prog.size == 32) { "Not a valid Taproot address" }
            val op = if (ver == 0) 0 else 0x50 + ver
            val kind = if (ver == 0) (if (prog.size == 20) "p2wpkh" else "p2wsh") else "p2tr"
            return BtcScript(KwBytes.concat(byteArrayOf(op.toByte(), prog.size.toByte()), prog), kind)
        }
        val b = KwBytes.b58CheckDecode(a)
        require(b.size == 21) { "Not a valid Bitcoin address" }
        return when (b[0].toInt() and 0xff) {
            0x00 -> BtcScript(KwBytes.concat(byteArrayOf(0x76, 0xa9.toByte(), 0x14), b.copyOfRange(1, 21), byteArrayOf(0x88.toByte(), 0xac.toByte())), "p2pkh")
            0x05 -> BtcScript(KwBytes.concat(byteArrayOf(0xa9.toByte(), 0x14), b.copyOfRange(1, 21), byteArrayOf(0x87.toByte())), "p2sh")
            else -> throw IllegalArgumentException("Not a Bitcoin mainnet address")
        }
    }

    private val BTC_OUT_VSIZE = mapOf("p2wpkh" to 31, "p2wsh" to 43, "p2tr" to 43, "p2pkh" to 34, "p2sh" to 32)

    data class BtcUtxo(val txid: String, val vout: Int, val value: BigInteger)
    data class BtcSignedTx(val rawHex: String, val txHash: String, val fee: BigInteger, val amount: BigInteger, val change: BigInteger)

    fun btcWifToPriv(wif: String): ByteArray {
        val k = KwBytes.b58CheckDecode(wif)
        require(k.size == 34 && (k[0].toInt() and 0xff) == 0x80 && (k[33].toInt() and 0xff) == 1) { "Bad key" }
        return k.copyOfRange(1, 33)
    }

    fun btcBuild(
        from: String,
        to: String,
        amountStr: String,
        feeRateSatVb: Double,
        utxos: List<BtcUtxo>,
        wif: String
    ): BtcSignedTx {
        val priv = btcWifToPriv(wif)
        val pub = KwBytes.secpPub(priv, true)
        val pkh = KwBytes.hash160(pub)
        val self = btcScript(from)
        require(self.kind == "p2wpkh") { "Kwallet signs native SegWit (bc1q) only" }
        require(KwBytes.ctEquals(self.script.copyOfRange(2, self.script.size), pkh)) { "Key does not match the sending address" }
        val dst = btcScript(to)
        require(feeRateSatVb >= 1.0 && feeRateSatVb <= 2000.0) { "Bad fee rate" }
        require(utxos.isNotEmpty() && utxos.size <= 400) { "Bad UTXO count" }

        val rateScaled = BigInteger.valueOf(ceil(feeRateSatVb * 1000.0).toLong())
        fun vsize(nIn: Int, outs: List<String>): BigInteger =
            BigInteger.valueOf(ceil(10.5 + nIn * 68.0 + outs.sumOf { BTC_OUT_VSIZE[it] ?: 34 }).toLong())
        fun feeOf(v: BigInteger): BigInteger = v.multiply(rateScaled).add(BigInteger.valueOf(999)).divide(BigInteger.valueOf(1000))

        val sel: List<BtcUtxo>
        val amt: BigInteger
        val fee: BigInteger
        var change = BigInteger.ZERO
        if (amountStr == "max") {
            sel = utxos
            val tot = sel.fold(BigInteger.ZERO) { a, u -> a.add(u.value) }
            fee = feeOf(vsize(sel.size, listOf(dst.kind)))
            amt = tot.subtract(fee)
            require(amt >= BigInteger.valueOf(546)) { "Not enough bitcoin to cover the fee" }
        } else {
            amt = BigInteger(amountStr)
            require(amt >= BigInteger.valueOf(546)) { "Amount is below the 546 sat dust limit" }
            val sorted = utxos.sortedByDescending { it.value }
            val picked = ArrayList<BtcUtxo>()
            var sum = BigInteger.ZERO
            var chosenFee: BigInteger? = null
            for (u in sorted) {
                picked.add(u)
                sum = sum.add(u.value)
                val f2 = feeOf(vsize(picked.size, listOf(dst.kind, "p2wpkh")))
                val f1 = feeOf(vsize(picked.size, listOf(dst.kind)))
                if (sum >= amt.add(f2).add(BigInteger.valueOf(546))) {
                    chosenFee = f2
                    change = sum.subtract(amt).subtract(f2)
                    break
                }
                if (sum >= amt.add(f1)) {
                    chosenFee = sum.subtract(amt)
                    change = BigInteger.ZERO
                    break
                }
            }
            fee = chosenFee ?: throw IllegalArgumentException("Not enough bitcoin for this amount plus the fee")
            sel = picked
        }

        val outs = ArrayList<Pair<BigInteger, ByteArray>>()
        outs.add(amt to dst.script)
        if (change > BigInteger.ZERO) outs.add(change to self.script)

        val seq = KwBytes.leBytes(0xfffffffdL, 4)
        val ver = KwBytes.leBytes(2L, 4)
        val lock = KwBytes.leBytes(0L, 4)

        val prevouts = KwBytes.concatList(sel.map { u -> KwBytes.concat(KwBytes.unhex(u.txid).reversedArray(), KwBytes.leBytes(u.vout.toLong(), 4)) })
        val hp = KwBytes.sha256d(prevouts)
        val hs = KwBytes.sha256d(KwBytes.concatList(sel.map { seq }))
        val outB = KwBytes.concatList(outs.map { (v, s) -> KwBytes.concat(KwBytes.leBytes(v, 8), KwBytes.btcVarInt(s.size.toLong()), s) })
        val ho = KwBytes.sha256d(outB)
        val scriptCode = KwBytes.concat(byteArrayOf(0x19, 0x76, 0xa9.toByte(), 0x14), pkh, byteArrayOf(0x88.toByte(), 0xac.toByte()))

        val wits = sel.map { u ->
            val preimage = KwBytes.concat(
                ver, hp, hs,
                KwBytes.unhex(u.txid).reversedArray(), KwBytes.leBytes(u.vout.toLong(), 4),
                scriptCode, KwBytes.leBytes(u.value, 8), seq, ho, lock, KwBytes.leBytes(1L, 4)
            )
            val sg = KwBytes.secpSign(priv, KwBytes.sha256d(preimage))
            val sig = KwBytes.concat(KwBytes.derSig(sg.r, sg.s), byteArrayOf(1))
            KwBytes.concat(byteArrayOf(2), KwBytes.btcVarInt(sig.size.toLong()), sig, KwBytes.btcVarInt(pub.size.toLong()), pub)
        }
        val insB = KwBytes.concatList(sel.map { u ->
            KwBytes.concat(KwBytes.unhex(u.txid).reversedArray(), KwBytes.leBytes(u.vout.toLong(), 4), byteArrayOf(0), seq)
        })
        val base = KwBytes.concat(ver, KwBytes.btcVarInt(sel.size.toLong()), insB, KwBytes.btcVarInt(outs.size.toLong()), outB, lock)
        val full = KwBytes.concat(ver, byteArrayOf(0, 1), KwBytes.btcVarInt(sel.size.toLong()), insB, KwBytes.btcVarInt(outs.size.toLong()), outB, KwBytes.concatList(wits), lock)
        val txid = KwBytes.hex(KwBytes.sha256d(base).reversedArray())
        return BtcSignedTx(KwBytes.hex(full), txid, fee, amt, change)
    }

    data class BtcMsgSig(val signatureB64: String, val messageHashHex: String)

    /** BIP-137 legacy Bitcoin Signed Message (header 31 + recovery id). */
    fun btcSignEcdsa(wif: String, msg: ByteArray): BtcMsgSig {
        val priv = btcWifToPriv(wif)
        val pre = KwBytes.utf8("\u0018Bitcoin Signed Message:\n")
        val buf = KwBytes.concat(pre, KwBytes.btcVarInt(msg.size.toLong()), msg)
        val h = KwBytes.sha256d(buf)
        val sg = KwBytes.secpSign(priv, h)
        val out = KwBytes.concat(byteArrayOf((31 + sg.v).toByte()), sg.r, sg.s)
        return BtcMsgSig(KwBytes.b64Encode(out), KwBytes.hex(h))
    }

    /** BIP-322 "simple" signature for a P2WPKH address. */
    fun btcSignBip322(wif: String, msg: ByteArray, addr: String): BtcMsgSig {
        val priv = btcWifToPriv(wif)
        val pub = KwBytes.secpPub(priv, true)
        val pkh = KwBytes.hash160(pub)
        val expectedAddr = KwBytes.segwitEncode("bc", 0, pkh)
        require(expectedAddr == addr) { "BIP-322 signing works for your native SegWit address only" }
        val spk = btcScript(addr).script

        val tag = KwBytes.sha256(KwBytes.utf8("BIP0322-signed-message"))
        val mh = KwBytes.sha256(KwBytes.concat(tag, tag, msg))

        // Virtual to_spend tx: ver=0, 1 input (prevout=32*0, vout=0xffffffff, scriptSig=00 20 <mh>, seq=0), 1 output (val=0, spk), locktime=0
        val toSpendScriptSig = KwBytes.concat(byteArrayOf(0x00, 0x20), mh)
        val toSpend = KwBytes.concat(
            KwBytes.leBytes(0L, 4),
            byteArrayOf(1),
            ByteArray(32),
            KwBytes.leBytes(0xffffffffL, 4),
            KwBytes.btcVarInt(toSpendScriptSig.size.toLong()),
            toSpendScriptSig,
            KwBytes.leBytes(0L, 4),
            byteArrayOf(1),
            KwBytes.leBytes(0L, 8),
            KwBytes.btcVarInt(spk.size.toLong()),
            spk,
            KwBytes.leBytes(0L, 4)
        )
        val toSpendHash = KwBytes.sha256d(toSpend) // internal byte order

        // Virtual to_sign tx: ver=0, 1 input (prevout=toSpendHash, vout=0, seq=0), 1 output (val=0, script=0x6a), locktime=0
        val ver0 = KwBytes.leBytes(0L, 4)
        val seq0 = KwBytes.leBytes(0L, 4)
        val lock0 = KwBytes.leBytes(0L, 4)
        val prevout = KwBytes.concat(toSpendHash, KwBytes.leBytes(0L, 4))
        val hp = KwBytes.sha256d(prevout)
        val hs = KwBytes.sha256d(seq0)
        val outOpRet = KwBytes.concat(KwBytes.leBytes(0L, 8), byteArrayOf(1, 0x6a))
        val ho = KwBytes.sha256d(outOpRet)
        val scriptCode = KwBytes.concat(byteArrayOf(0x19, 0x76, 0xa9.toByte(), 0x14), pkh, byteArrayOf(0x88.toByte(), 0xac.toByte()))
        val preimage = KwBytes.concat(ver0, hp, hs, prevout, scriptCode, KwBytes.leBytes(0L, 8), seq0, ho, lock0, KwBytes.leBytes(1L, 4))
        val sg = KwBytes.secpSign(priv, KwBytes.sha256d(preimage))
        val sig = KwBytes.concat(KwBytes.derSig(sg.r, sg.s), byteArrayOf(1))
        val witness = KwBytes.concat(byteArrayOf(2), KwBytes.btcVarInt(sig.size.toLong()), sig, KwBytes.btcVarInt(pub.size.toLong()), pub)
        return BtcMsgSig(KwBytes.b64Encode(witness), KwBytes.hex(mh))
    }

    // ======================== CARDANO ========================
    data class AdaAsset(val policyHex: String, val nameHex: String, val qty: BigInteger)
    data class AdaUtxo(val txHash: String, val index: Int, val lovelace: BigInteger, val assets: List<AdaAsset> = emptyList())
    data class AdaSignedTx(val rawHex: String, val txHash: String, val fee: BigInteger, val amount: BigInteger, val change: BigInteger)

    data class AdaKey(val kl: ByteArray, val kr: ByteArray, val pub: ByteArray)

    fun adaDecodeKey(xskBech: String): AdaKey {
        val x = KwBytes.bech32Decode(xskBech) ?: throw IllegalArgumentException("Bad key")
        require(x.hrp == "addr_xsk") { "Bad key" }
        val kx = x.toBytes() ?: throw IllegalArgumentException("Bad key")
        require(kx.size == 96) { "Bad key" }
        val kl = kx.copyOfRange(0, 32)
        val kr = kx.copyOfRange(32, 64)
        val pub = KwBytes.edEncode(KwBytes.edMulG(KwBytes.leToBig(kl).mod(KwBytes.ED_L)))
        return AdaKey(kl, kr, pub)
    }

    fun adaAddrBytes(addr: String): ByteArray {
        if (Regex("^[0-9a-fA-F]+$").matches(addr)) return KwBytes.unhex(addr)
        val x = KwBytes.bech32Decode(addr) ?: throw IllegalArgumentException("Not a valid Cardano address")
        return x.toBytes() ?: throw IllegalArgumentException("Not a valid Cardano address")
    }

    private fun maCbor(ma: Map<String, BigInteger>): ByteArray? {
        val byPolicy = HashMap<String, HashMap<String, BigInteger>>()
        for ((k, q) in ma) {
            if (q <= BigInteger.ZERO) continue
            val dot = k.indexOf('.')
            val pol = k.substring(0, dot)
            val name = k.substring(dot + 1)
            byPolicy.getOrPut(pol) { HashMap() }[name] = q
        }
        if (byPolicy.isEmpty()) return null
        val sortedPols = byPolicy.keys.sorted()
        val entries = sortedPols.map { pol ->
            val innerMap = byPolicy[pol]!!
            val sortedNames = innerMap.keys.sortedWith(compareBy<String> { it.length }.thenBy { it })
            val innerEntries = sortedNames.map { n ->
                val nb = if (n.isEmpty()) ByteArray(0) else KwBytes.unhex(n)
                KwBytes.cborBytes(nb) to KwBytes.cborUint(innerMap[n]!!)
            }
            KwBytes.cborBytes(KwBytes.unhex(pol)) to KwBytes.cborMap(innerEntries)
        }
        return KwBytes.cborMap(entries)
    }

    fun adaBuild(
        from: String,
        to: String,
        amountStr: String,
        ttl: Long,
        minFeeA: Long,
        minFeeB: Long,
        coinsPerUtxoByte: Long,
        utxos: List<AdaUtxo>,
        xskBech: String,
        token: String = "native",
        customFeeLovelace: BigInteger = BigInteger.ZERO
    ): AdaSignedTx {
        val k = adaDecodeKey(xskBech)
        val fromB = adaAddrBytes(from)
        val toB = adaAddrBytes(to)
        require(KwBytes.ctEquals(fromB.copyOfRange(1, 29), KwBytes.blake2b(k.pub, 28))) { "Key does not match the sending address" }

        val a = BigInteger.valueOf(minFeeA)
        val b = BigInteger.valueOf(minFeeB)
        val cpb = BigInteger.valueOf(coinsPerUtxoByte)

        data class Out(val addr: ByteArray, var v: BigInteger, val ma: Map<String, BigInteger>? = null)

        fun valCbor(o: Out): ByteArray {
            val m = o.ma?.let { maCbor(it) }
            return if (m != null) KwBytes.cborArray(listOf(KwBytes.cborUint(o.v), m)) else KwBytes.cborUint(o.v)
        }
        fun outCbor(o: Out): ByteArray = KwBytes.cborArray(listOf(KwBytes.cborBytes(o.addr), valCbor(o)))
        fun minOut(o: Out): BigInteger {
            val t = Out(o.addr, BigInteger("ffffffffff", 16), o.ma)
            return BigInteger.valueOf(160L + outCbor(t).size.toLong()).multiply(cpb)
        }
        fun bodyCbor(sel: List<AdaUtxo>, outs: List<Out>, fee: BigInteger): ByteArray = KwBytes.cborMap(
            listOf(
                KwBytes.cborUint(0) to KwBytes.cborArray(sel.map { u ->
                    KwBytes.cborArray(listOf(KwBytes.cborBytes(KwBytes.unhex(u.txHash)), KwBytes.cborUint(u.index.toLong())))
                }),
                KwBytes.cborUint(1) to KwBytes.cborArray(outs.map { outCbor(it) }),
                KwBytes.cborUint(2) to KwBytes.cborUint(fee),
                KwBytes.cborUint(3) to KwBytes.cborUint(ttl)
            )
        )
        fun txCbor(bd: ByteArray, pub: ByteArray, sig: ByteArray): ByteArray = KwBytes.cborArray(
            listOf(
                bd,
                KwBytes.cborMap(listOf(KwBytes.cborUint(0) to KwBytes.cborArray(listOf(KwBytes.cborArray(listOf(KwBytes.cborBytes(pub), KwBytes.cborBytes(sig))))))),
                byteArrayOf(0xf5.toByte()),
                byteArrayOf(0xf6.toByte())
            )
        )
        val z32 = ByteArray(32)
        val z64 = ByteArray(64)
        fun feeFor(sel: List<AdaUtxo>, outs: List<Out>): BigInteger {
            var f = BigInteger.valueOf(200000L)
            for (step in 0 until 4) {
                val sz = BigInteger.valueOf(txCbor(bodyCbor(sel, outs, f), z32, z64).size.toLong())
                var nf = a.multiply(sz).add(b)
                if (customFeeLovelace > nf) nf = customFeeLovelace
                if (nf == f) break
                f = nf
            }
            return f
        }

        val plainUtxos = utxos.filter { it.assets.isEmpty() }
        val sel: List<AdaUtxo>
        val outs: List<Out>
        val amt: BigInteger
        val fee: BigInteger

        if (token != "native") {
            val tokKey = token.lowercase()
            val tokUtxos = utxos.filter { u -> u.assets.any { "${it.policyHex.lowercase()}.${it.nameHex.lowercase()}" == tokKey && it.qty > BigInteger.ZERO } }
                .sortedByDescending { u -> u.assets.filter { "${it.policyHex.lowercase()}.${it.nameHex.lowercase()}" == tokKey }.fold(BigInteger.ZERO) { s, x -> s.add(x.qty) } }
            val have = tokUtxos.fold(BigInteger.ZERO) { s, u -> s.add(u.assets.filter { "${it.policyHex.lowercase()}.${it.nameHex.lowercase()}" == tokKey }.fold(BigInteger.ZERO) { ss, x -> ss.add(x.qty) }) }
            val tokAmt = if (amountStr == "max") have else BigInteger(amountStr)
            require(tokAmt > BigInteger.ZERO && tokAmt <= have) { "Not enough tokens" }
            val picked = ArrayList<AdaUtxo>()
            var got = BigInteger.ZERO
            for (u in tokUtxos) {
                if (got >= tokAmt) break
                picked.add(u)
                got = got.add(u.assets.filter { "${it.policyHex.lowercase()}.${it.nameHex.lowercase()}" == tokKey }.fold(BigInteger.ZERO) { ss, x -> ss.add(x.qty) })
            }
            val rest = plainUtxos.sortedByDescending { it.lovelace }
            var ri = 0
            val sendMa = mapOf(tokKey to tokAmt)
            val toOut = Out(toB, BigInteger.ZERO, sendMa)
            val minTo = minOut(toOut)
            toOut.v = minTo
            var chosenFee: BigInteger? = null
            var chosenOuts: List<Out>? = null
            while (true) {
                val sumV = picked.fold(BigInteger.ZERO) { s, u -> s.add(u.lovelace) }
                val left = HashMap<String, BigInteger>()
                for (u in picked) for (asst in u.assets) {
                    val kk = "${asst.policyHex.lowercase()}.${asst.nameHex.lowercase()}"
                    left[kk] = (left[kk] ?: BigInteger.ZERO).add(asst.qty)
                }
                left[tokKey] = (left[tokKey] ?: BigInteger.ZERO).subtract(tokAmt)
                val ch = Out(fromB, BigInteger.ZERO, left)
                val f = feeFor(picked, listOf(toOut, Out(fromB, sumV, left)))
                val mc = minOut(ch)
                if (sumV >= minTo.add(f).add(mc)) {
                    chosenFee = f
                    ch.v = sumV.subtract(minTo).subtract(f)
                    chosenOuts = listOf(toOut, ch)
                    break
                }
                require(ri < rest.size) { "Not enough ADA to carry tokens" }
                picked.add(rest[ri++])
            }
            sel = picked
            outs = chosenOuts!!
            amt = tokAmt
            fee = chosenFee!!
        } else if (amountStr == "max") {
            require(plainUtxos.isNotEmpty()) { "No spendable ADA" }
            sel = plainUtxos
            val tot = sel.fold(BigInteger.ZERO) { s, u -> s.add(u.lovelace) }
            fee = feeFor(sel, listOf(Out(toB, tot)))
            amt = tot.subtract(fee)
            outs = listOf(Out(toB, amt))
            require(amt >= minOut(Out(toB, BigInteger.ZERO))) { "Not enough ADA to cover the fee" }
        } else {
            require(plainUtxos.isNotEmpty()) { "No spendable ADA" }
            amt = BigInteger(amountStr)
            require(amt >= minOut(Out(toB, BigInteger.ZERO))) { "Amount below min ADA" }
            val sorted = plainUtxos.sortedByDescending { it.lovelace }
            val picked = ArrayList<AdaUtxo>()
            var sum = BigInteger.ZERO
            var chosenFee: BigInteger? = null
            var chosenOuts: List<Out>? = null
            for (u in sorted) {
                picked.add(u)
                sum = sum.add(u.lovelace)
                val f2 = feeFor(picked, listOf(Out(toB, amt), Out(fromB, sum)))
                if (sum >= amt.add(f2).add(minOut(Out(fromB, BigInteger.ZERO)))) {
                    chosenFee = f2
                    chosenOuts = listOf(Out(toB, amt), Out(fromB, sum.subtract(amt).subtract(f2)))
                    break
                } else {
                    val f1 = feeFor(picked, listOf(Out(toB, amt)))
                    if (sum >= amt.add(f1) && sum.subtract(amt).subtract(f1) < minOut(Out(fromB, BigInteger.ZERO))) {
                        chosenFee = sum.subtract(amt)
                        chosenOuts = listOf(Out(toB, amt))
                        break
                    }
                }
            }
            fee = chosenFee ?: throw IllegalArgumentException("Not enough ADA for this amount plus the fee")
            sel = picked
            outs = chosenOuts!!
        }

        val bd = bodyCbor(sel, outs, fee)
        val h = KwBytes.blake2b(bd, 32)
        val sg = KwBytes.edSignX(k.kl, k.kr, h)
        val change = if (outs.size > 1) outs[1].v else BigInteger.ZERO
        return AdaSignedTx(KwBytes.hex(txCbor(bd, k.pub, sg.sig)), KwBytes.hex(h), fee, amt, change)
    }

    data class AdaDataSig(val signatureHex: String, val keyHex: String)

    /** CIP-30 / CIP-8 COSE_Sign1 message signing. */
    fun adaSignData(
        xskBech: String,
        addr: String,
        payloadHex: String,
        from: String,
        stakeXsk: String? = null,
        drepXsk: String? = null
    ): AdaDataSig {
        var k = adaDecodeKey(xskBech)
        val me = adaAddrBytes(from)
        val ab = adaAddrBytes(addr)
        require(KwBytes.ctEquals(KwBytes.blake2b(k.pub, 28), me.copyOfRange(1, 29))) { "Key does not match the account" }
        if (!KwBytes.ctEquals(ab, me)) {
            val kh = if (ab.size == 28) ab else if (ab.size == 29) ab.copyOfRange(1, 29) else null
            var picked: AdaKey? = null
            if (kh != null) {
                for (cand in listOfNotNull(drepXsk, stakeXsk)) {
                    val kk = adaDecodeKey(cand)
                    if (KwBytes.ctEquals(KwBytes.blake2b(kk.pub, 28), kh)) {
                        picked = kk
                        break
                    }
                }
            }
            k = picked ?: throw IllegalArgumentException("Kwallet signs data only with this account's address, stake key or DRep key")
        }
        val payload = KwBytes.unhex(payloadHex)
        val prot = KwBytes.cborMap(
            listOf(
                KwBytes.cborUint(1) to KwBytes.cborInt(-8),
                KwBytes.cborText("address") to KwBytes.cborBytes(ab)
            )
        )
        val sigStruct = KwBytes.cborArray(
            listOf(
                KwBytes.cborText("Signature1"),
                KwBytes.cborBytes(prot),
                KwBytes.cborBytes(ByteArray(0)),
                KwBytes.cborBytes(payload)
            )
        )
        val sg = KwBytes.edSignX(k.kl, k.kr, sigStruct)
        val sign1 = KwBytes.cborArray(
            listOf(
                KwBytes.cborBytes(prot),
                KwBytes.cborMap(listOf(KwBytes.cborText("hashed") to byteArrayOf(0xf4.toByte()))),
                KwBytes.cborBytes(payload),
                KwBytes.cborBytes(sg.sig)
            )
        )
        val keyCbor = KwBytes.cborMap(
            listOf(
                KwBytes.cborUint(1) to KwBytes.cborUint(1),
                KwBytes.cborUint(3) to KwBytes.cborInt(-8),
                KwBytes.cborInt(-1) to KwBytes.cborUint(6),
                KwBytes.cborInt(-2) to KwBytes.cborBytes(k.pub)
            )
        )
        return AdaDataSig(KwBytes.hex(sign1), KwBytes.hex(keyCbor))
    }

    /** CIP-30 signTx: signs an unsigned Cardano CBOR transaction and returns witness set CBOR hex + txHash. */
    fun adaSignTx(
        xskBech: String,
        txHex: String,
        from: String,
        stakeXsk: String? = null,
        drepXsk: String? = null
    ): Pair<String, String> {
        val k = adaDecodeKey(xskBech)
        val me = adaAddrBytes(from)
        require(KwBytes.ctEquals(KwBytes.blake2b(k.pub, 28), me.copyOfRange(1, 29))) { "Key does not match the account" }
        val u = KwBytes.unhex(txHex)
        val tx = KwBytes.cborDecode(u, 0) as? KwBytes.CborItem.Arr ?: throw IllegalArgumentException("Bad Cardano tx")
        require(tx.v.size >= 3) { "Bad Cardano tx" }
        val body = tx.v[0]
        val bodyBytes = u.copyOfRange(body.start, body.end)
        val bodyHash = KwBytes.blake2b(bodyBytes, 32)
        val ws = ArrayList<ByteArray>()
        ws.add(KwBytes.cborArray(listOf(KwBytes.cborBytes(k.pub), KwBytes.cborBytes(KwBytes.edSignX(k.kl, k.kr, bodyHash).sig))))
        val bodyMap = (if (body is KwBytes.CborItem.Tag) body.inner else body) as? KwBytes.CborItem.Map
        val govSpans = listOf(4L, 5L, 19L).mapNotNull { key ->
            bodyMap?.v?.firstOrNull { (kk, _) -> kk is KwBytes.CborItem.Uint && kk.v == BigInteger.valueOf(key) }
                ?.second?.let { u.copyOfRange(it.start, it.end) }
        }
        fun containsSub(hay: ByteArray, needle: ByteArray): Boolean {
            outer@ for (i in 0..(hay.size - needle.size)) {
                for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
                return true
            }
            return false
        }
        for (extra in listOfNotNull(stakeXsk, drepXsk)) {
            val kk = adaDecodeKey(extra)
            val kh = KwBytes.blake2b(kk.pub, 28)
            if (govSpans.any { containsSub(it, kh) }) {
                ws.add(KwBytes.cborArray(listOf(KwBytes.cborBytes(kk.pub), KwBytes.cborBytes(KwBytes.edSignX(kk.kl, kk.kr, bodyHash).sig))))
            }
        }
        val witness = KwBytes.cborMap(listOf(KwBytes.cborUint(0) to KwBytes.cborArray(ws)))
        return KwBytes.hex(witness) to KwBytes.hex(bodyHash)
    }
}
