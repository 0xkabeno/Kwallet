package app.kwallet.crypto

import java.math.BigInteger

/**
 * Exact 1:1 port of Kwallet's Ed25519 chain signers:
 * - Solana (native + SPL/Token-2022 + ATA PDA + ComputeBudget + message + raw tx signing)
 * - Sui (BCS native + coin tx builder + transaction/message signing)
 * - NEAR (Borsh tx builder + NEP-536/642 nearCost + NEP-413 message signing)
 */
object KwChainsEd {
    // ======================== SOLANA ========================
    object SolPrograms {
        const val SYS = "11111111111111111111111111111111"
        const val TOKEN = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA"
        const val TOKEN22 = "TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb"
        const val ATA = "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL"
        const val CB = "ComputeBudget111111111111111111111111111111"
    }

    data class SolAccountMeta(val pubkey: ByteArray, val isSigner: Boolean, val isWritable: Boolean)
    data class SolInstruction(val programId: ByteArray, val keys: List<SolAccountMeta>, val data: ByteArray)
    data class SolSignedTx(val rawBase64: String, val signatureB58: String, val fee: BigInteger, val amount: BigInteger)

    private fun solShortVec(n: Int): ByteArray {
        val out = ArrayList<Byte>()
        var rem = n
        while (true) {
            var b = rem and 0x7f
            rem = rem ushr 7
            if (rem == 0) {
                out.add(b.toByte())
                break
            }
            b = b or 0x80
            out.add(b.toByte())
        }
        return out.toByteArray()
    }

    /** Exact port of PublicKey.findProgramAddressSync (SHA-256 + Ed25519 off-curve check). */
    fun solFindProgramAddress(seeds: List<ByteArray>, programId: ByteArray): Pair<ByteArray, Int> {
        val marker = KwBytes.utf8("ProgramDerivedAddress")
        for (nonce in 255 downTo 0) {
            val h = KwBytes.sha256(KwBytes.concatList(seeds + listOf(byteArrayOf(nonce.toByte()), programId, marker)))
            if (!KwBytes.edIsOnCurve(h)) return h to nonce
        }
        throw IllegalStateException("Unable to find viable program address nonce")
    }

    fun solSignMessage(privB58: String, msg: ByteArray): ByteArray {
        val sk = KwBytes.base58Decode(privB58)
        require(sk.size == 64) { "Bad Solana key" }
        return KwBytes.edSign(sk.copyOfRange(0, 32), msg).sig
    }

    /** Exact Legacy Solana Transaction compiler matching @solana/web3.js Transaction.serialize(). */
    fun solBuild(
        from: String,
        to: String,
        amountStr: String,
        blockhash: String,
        cuPrice: BigInteger,
        cuLimit: BigInteger,
        privB58: String,
        token: String = "native",
        tokenProgram: String = SolPrograms.TOKEN,
        tokenDecimals: Int = 6,
        toAtaExists: Boolean = true,
        ataRent: BigInteger = BigInteger.valueOf(2039280L),
        balToken: BigInteger? = null,
        balGas: BigInteger? = null
    ): SolSignedTx {
        val sk = KwBytes.base58Decode(privB58)
        require(sk.size == 64) { "Bad Solana key" }
        val seed32 = sk.copyOfRange(0, 32)
        val pubFrom = KwBytes.edPub(seed32)
        require(KwBytes.base58Encode(pubFrom) == from) { "Key does not match the sending address" }
        val pubTo = KwBytes.base58Decode(to)
        require(pubTo.size == 32) { "Not a valid Solana address" }
        val bh = KwBytes.base58Decode(blockhash)
        require(bh.size == 32) { "Missing recent blockhash" }

        val ixs = ArrayList<SolInstruction>()
        if (cuLimit > BigInteger.ZERO) {
            val cbProg = KwBytes.base58Decode(SolPrograms.CB)
            ixs.add(SolInstruction(cbProg, emptyList(), KwBytes.concat(byteArrayOf(2), KwBytes.leBytes(cuLimit, 4))))
            ixs.add(SolInstruction(cbProg, emptyList(), KwBytes.concat(byteArrayOf(3), KwBytes.leBytes(cuPrice, 8))))
        }
        val fee = BigInteger.valueOf(5000L).add(cuPrice.multiply(cuLimit).add(BigInteger.valueOf(999999L)).divide(BigInteger.valueOf(1000000L)))
        val amt: BigInteger
        if (token == "native") {
            amt = if (amountStr == "max") {
                require(balGas != null && balGas > fee) { "Not enough SOL" }
                balGas.subtract(fee)
            } else BigInteger(amountStr)
            ixs.add(
                SolInstruction(
                    programId = KwBytes.base58Decode(SolPrograms.SYS),
                    keys = listOf(
                        SolAccountMeta(pubFrom, isSigner = true, isWritable = true),
                        SolAccountMeta(pubTo, isSigner = false, isWritable = true)
                    ),
                    data = KwBytes.concat(KwBytes.leBytes(2L, 4), KwBytes.leBytes(amt, 8))
                )
            )
        } else {
            val mint = KwBytes.base58Decode(token)
            val tp = KwBytes.base58Decode(if (tokenProgram == SolPrograms.TOKEN22) SolPrograms.TOKEN22 else SolPrograms.TOKEN)
            val ap = KwBytes.base58Decode(SolPrograms.ATA)
            val src = solFindProgramAddress(listOf(pubFrom, tp, mint), ap).first
            val dst = solFindProgramAddress(listOf(pubTo, tp, mint), ap).first
            amt = if (amountStr == "max") balToken ?: throw IllegalArgumentException("Balance unknown") else BigInteger(amountStr)
            if (!toAtaExists) {
                ixs.add(
                    SolInstruction(
                        programId = ap,
                        keys = listOf(
                            SolAccountMeta(pubFrom, true, true),
                            SolAccountMeta(dst, false, true),
                            SolAccountMeta(pubTo, false, false),
                            SolAccountMeta(mint, false, false),
                            SolAccountMeta(KwBytes.base58Decode(SolPrograms.SYS), false, false),
                            SolAccountMeta(tp, false, false)
                        ),
                        data = byteArrayOf(1)
                    )
                )
            }
            ixs.add(
                SolInstruction(
                    programId = tp,
                    keys = listOf(
                        SolAccountMeta(src, false, true),
                        SolAccountMeta(mint, false, false),
                        SolAccountMeta(dst, false, true),
                        SolAccountMeta(pubFrom, true, false)
                    ),
                    data = KwBytes.concat(byteArrayOf(12), KwBytes.leBytes(amt, 8), byteArrayOf(tokenDecimals.toByte()))
                )
            )
        }

        // Compile legacy message matching @solana/web3.js Transaction.compileMessage()
        data class KeyEntry(val key: ByteArray, val keyStr: String, var isSigner: Boolean, var isWritable: Boolean)
        val map = LinkedHashMap<String, KeyEntry>()
        fun addMeta(pk: ByteArray, signer: Boolean, writable: Boolean) {
            val ks = KwBytes.base58Encode(pk)
            val existing = map[ks]
            if (existing != null) {
                if (signer) existing.isSigner = true
                if (writable) existing.isWritable = true
            } else {
                map[ks] = KeyEntry(pk, ks, signer, writable)
            }
        }
        // @solana/web3.js collects instruction account metas first, then programIds, then ensures feePayer is first
        for (ix in ixs) {
            for (k in ix.keys) addMeta(k.pubkey, k.isSigner, k.isWritable)
            addMeta(ix.programId, signer = false, writable = false)
        }
        addMeta(pubFrom, signer = true, writable = true)

        // Sort: feePayer first, then signer-writable, signer-readonly, nonsigner-writable, nonsigner-readonly,
        // ties broken lexicographically by base58 pubkey (matching web3.js Buffer/localeCompare sort)
        val fromB58 = KwBytes.base58Encode(pubFrom)
        val sorted = map.values.sortedWith(Comparator { a, b ->
            if (a.keyStr == fromB58 && b.keyStr != fromB58) return@Comparator -1
            if (b.keyStr == fromB58 && a.keyStr != fromB58) return@Comparator 1
            if (a.isSigner != b.isSigner) return@Comparator if (a.isSigner) -1 else 1
            if (a.isWritable != b.isWritable) return@Comparator if (a.isWritable) -1 else 1
            a.keyStr.compareTo(b.keyStr)
        })

        val numReqSigs = sorted.count { it.isSigner }
        val numRoSigned = sorted.count { it.isSigner && !it.isWritable }
        val numRoUnsigned = sorted.count { !it.isSigner && !it.isWritable }
        val idxByStr = sorted.withIndex().associate { it.value.keyStr to it.index }

        val compiledIxs = ixs.map { ix ->
            val pidIdx = idxByStr[KwBytes.base58Encode(ix.programId)]!!
            val acctIdxs = ByteArray(ix.keys.size) { i -> idxByStr[KwBytes.base58Encode(ix.keys[i].pubkey)]!!.toByte() }
            KwBytes.concat(
                byteArrayOf(pidIdx.toByte()),
                solShortVec(acctIdxs.size),
                acctIdxs,
                solShortVec(ix.data.size),
                ix.data
            )
        }
        val msg = KwBytes.concat(
            byteArrayOf(numReqSigs.toByte(), numRoSigned.toByte(), numRoUnsigned.toByte()),
            solShortVec(sorted.size),
            KwBytes.concatList(sorted.map { it.key }),
            bh,
            solShortVec(compiledIxs.size),
            KwBytes.concatList(compiledIxs)
        )
        val sig = KwBytes.edSign(seed32, msg).sig
        val raw = KwBytes.concat(solShortVec(1), sig, msg)
        return SolSignedTx(KwBytes.b64Encode(raw), KwBytes.base58Encode(sig), fee, amt)
    }

    /** Sign a pre-built Solana Legacy or VersionedTransaction (v0) serialized wire bytes. */
    fun solSignSerializedTx(privB58: String, rawBytes: ByteArray): Pair<ByteArray, ByteArray> {
        val sk = KwBytes.base58Decode(privB58)
        require(sk.size == 64) { "Bad Solana key" }
        val seed32 = sk.copyOfRange(0, 32)
        val pub = KwBytes.edPub(seed32)
        // Parse compact-u16 signature count
        var off = 0
        var nSig = 0
        var shift = 0
        while (true) {
            val b = rawBytes[off++].toInt() and 0xff
            nSig = nSig or ((b and 0x7f) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        val sigsStart = off
        val msgStart = sigsStart + nSig * 64
        val msg = rawBytes.copyOfRange(msgStart, rawBytes.size)
        // Find signer index in message account keys
        var mo = 0
        if ((msg[mo].toInt() and 0x80) != 0) mo++ // version prefix byte
        val reqSigs = msg[mo].toInt() and 0xff
        mo += 3 // header
        var nKeys = 0
        var ks = 0
        while (true) {
            val b = msg[mo++].toInt() and 0xff
            nKeys = nKeys or ((b and 0x7f) shl ks)
            if ((b and 0x80) == 0) break
            ks += 7
        }
        var signerSlot = -1
        for (i in 0 until minOf(reqSigs, nKeys)) {
            val key = msg.copyOfRange(mo + i * 32, mo + (i + 1) * 32)
            if (KwBytes.ctEquals(key, pub)) {
                signerSlot = i
                break
            }
        }
        require(signerSlot >= 0) { "Account is not a required signer of this Solana transaction" }
        val sig = KwBytes.edSign(seed32, msg).sig
        val out = rawBytes.copyOf()
        System.arraycopy(sig, 0, out, sigsStart + signerSlot * 64, 64)
        return out to sig
    }

    // ======================== SUI ========================
    data class SuiObjRef(val objectId: String, val version: String, val digest: String, val balance: String? = null)
    data class SuiSignedTx(val rawBase64: String, val sigBase64: String, val digestB58: String, val fee: BigInteger, val amount: BigInteger)

    fun suiDecodeKey(privBech: String): Pair<ByteArray, ByteArray> {
        val x = KwBytes.bech32Decode(privBech) ?: throw IllegalArgumentException("Bad Sui key")
        require(x.hrp == "suiprivkey") { "Bad Sui key" }
        val kb = x.toBytes() ?: throw IllegalArgumentException("Bad Sui key")
        require(kb.size == 33 && kb[0].toInt() == 0) { "Bad Sui key" }
        val seed = kb.copyOfRange(1, 33)
        return seed to KwBytes.edPub(seed)
    }

    fun suiId(s: String): ByteArray {
        val h = s.lowercase().removePrefix("0x").padStart(64, '0')
        return KwBytes.unhex(h)
    }

    private fun suiRef(o: SuiObjRef): ByteArray {
        val dg = KwBytes.base58Decode(o.digest)
        require(dg.size == 32) { "Bad object digest" }
        return KwBytes.concat(suiId(o.objectId), KwBytes.leBytes(BigInteger(o.version), 8), KwBytes.uleb(32), dg)
    }

    private fun suiVec(items: List<ByteArray>): ByteArray = KwBytes.concat(KwBytes.uleb(items.size), KwBytes.concatList(items))

    fun suiSignMessage(privBech: String, msg: ByteArray, from: String): String {
        val (seed, pub) = suiDecodeKey(privBech)
        require(KwDerive.suiAddr(pub) == from.lowercase()) { "Key does not match the account" }
        val digest = KwBytes.blake2b(KwBytes.concat(byteArrayOf(3, 0, 0), KwBytes.uleb(msg.size), msg), 32)
        val sg = KwBytes.edSign(seed, digest)
        return KwBytes.b64Encode(KwBytes.concat(byteArrayOf(0), sg.sig, pub))
    }

    fun suiSignTxBytes(privBech: String, bcsBytes: ByteArray, from: String): String {
        val (seed, pub) = suiDecodeKey(privBech)
        require(KwDerive.suiAddr(pub) == from.lowercase()) { "Key does not match the account" }
        val digest = KwBytes.blake2b(KwBytes.concat(byteArrayOf(0, 0, 0), bcsBytes), 32)
        val sg = KwBytes.edSign(seed, digest)
        return KwBytes.b64Encode(KwBytes.concat(byteArrayOf(0), sg.sig, pub))
    }

    fun suiBuild(
        from: String,
        to: String,
        amountStr: String,
        gasPrice: BigInteger,
        gasBudget: BigInteger,
        gasCoins: List<SuiObjRef>,
        privBech: String,
        token: String = "native",
        tokenCoins: List<SuiObjRef> = emptyList(),
        balGas: BigInteger? = null
    ): SuiSignedTx {
        val (seed, pub) = suiDecodeKey(privBech)
        require(KwDerive.suiAddr(pub) == from.lowercase()) { "Key does not match the sending address" }
        require(gasCoins.isNotEmpty()) { "No SUI to pay gas" }
        val toB = suiId(to)
        val inputs = ArrayList<ByteArray>()
        val cmds = ArrayList<ByteArray>()
        fun pure(b: ByteArray): Int {
            inputs.add(KwBytes.concat(byteArrayOf(0), KwBytes.uleb(b.size), b))
            return inputs.size - 1
        }
        fun obj(o: SuiObjRef): Int {
            inputs.add(KwBytes.concat(byteArrayOf(1, 0), suiRef(o)))
            return inputs.size - 1
        }
        fun argIn(i: Int): ByteArray = KwBytes.concat(byteArrayOf(1), KwBytes.leBytes(i.toLong(), 2))
        val gasArg = byteArrayOf(0)

        val amt: BigInteger
        if (token == "native") {
            if (amountStr == "max") {
                require(balGas != null && balGas > gasBudget) { "Not enough SUI" }
                amt = balGas.subtract(gasBudget)
                val ti = pure(toB)
                cmds.add(KwBytes.concat(byteArrayOf(1), KwBytes.uleb(1), gasArg, argIn(ti)))
            } else {
                amt = BigInteger(amountStr)
                val ai = pure(KwBytes.leBytes(amt, 8))
                val ti = pure(toB)
                cmds.add(KwBytes.concat(byteArrayOf(2), gasArg, KwBytes.uleb(1), argIn(ai)))
                cmds.add(KwBytes.concat(byteArrayOf(1), KwBytes.uleb(1), KwBytes.concat(byteArrayOf(3), KwBytes.leBytes(0L, 2), KwBytes.leBytes(0L, 2)), argIn(ti)))
            }
        } else {
            val idxs = tokenCoins.map { obj(it) }
            val sum = tokenCoins.fold(BigInteger.ZERO) { s, c -> s.add(BigInteger(c.balance ?: "0")) }
            if (idxs.size > 1) {
                cmds.add(KwBytes.concat(byteArrayOf(3), argIn(idxs[0]), suiVec(idxs.drop(1).map { argIn(it) })))
            }
            if (amountStr == "max") {
                amt = sum
                val ti = pure(toB)
                cmds.add(KwBytes.concat(byteArrayOf(1), KwBytes.uleb(1), argIn(idxs[0]), argIn(ti)))
            } else {
                amt = BigInteger(amountStr)
                val ai = pure(KwBytes.leBytes(amt, 8))
                val ti = pure(toB)
                val si = cmds.size
                cmds.add(KwBytes.concat(byteArrayOf(2), argIn(idxs[0]), KwBytes.uleb(1), argIn(ai)))
                cmds.add(KwBytes.concat(byteArrayOf(1), KwBytes.uleb(1), KwBytes.concat(byteArrayOf(3), KwBytes.leBytes(si.toLong(), 2), KwBytes.leBytes(0L, 2)), argIn(ti)))
            }
        }
        val sender = suiId(from)
        val bcs = KwBytes.concat(
            byteArrayOf(0, 0),
            suiVec(inputs),
            suiVec(cmds),
            sender,
            suiVec(gasCoins.take(200).map { suiRef(it) }),
            sender,
            KwBytes.leBytes(gasPrice, 8),
            KwBytes.leBytes(gasBudget, 8),
            byteArrayOf(0)
        )
        val sg = KwBytes.edSign(seed, KwBytes.blake2b(KwBytes.concat(byteArrayOf(0, 0, 0), bcs), 32))
        val digest = KwBytes.base58Encode(KwBytes.blake2b(KwBytes.concat(KwBytes.utf8("TransactionData::"), bcs), 32))
        return SuiSignedTx(KwBytes.b64Encode(bcs), KwBytes.b64Encode(KwBytes.concat(byteArrayOf(0), sg.sig, pub)), digest, gasBudget, amt)
    }

    // ======================== NEAR ========================
    private fun borshStr(s: String): ByteArray {
        val u = KwBytes.utf8(s)
        return KwBytes.concat(KwBytes.leBytes(u.size.toLong(), 4), u)
    }

    private fun borshBytes(u: ByteArray): ByteArray = KwBytes.concat(KwBytes.leBytes(u.size.toLong(), 4), u)

    sealed class NearAction {
        class Transfer(val deposit: BigInteger) : NearAction()
        class FunctionCall(val method: String, val args: ByteArray, val gas: BigInteger, val deposit: BigInteger) : NearAction()
        class DeleteAccount(val beneficiary: String) : NearAction()
    }

    private fun encodeNearAction(a: NearAction): ByteArray = when (a) {
        is NearAction.Transfer -> KwBytes.concat(byteArrayOf(3), KwBytes.leBytes(a.deposit, 16))
        is NearAction.FunctionCall -> KwBytes.concat(byteArrayOf(2), borshStr(a.method), borshBytes(a.args), KwBytes.leBytes(a.gas, 8), KwBytes.leBytes(a.deposit, 16))
        is NearAction.DeleteAccount -> KwBytes.concat(byteArrayOf(7), borshStr(a.beneficiary))
    }

    data class NearSignedTx(val rawBase64: String, val txHashB58: String, val pubStr: String)

    fun nearDecodeKey(priv: String): Pair<ByteArray, ByteArray> {
        require(priv.startsWith("ed25519:")) { "Bad NEAR key" }
        val b = KwBytes.base58Decode(priv.removePrefix("ed25519:"))
        require(b.size == 64) { "Bad NEAR key" }
        val seed = b.copyOfRange(0, 32)
        val pub = KwBytes.edPub(seed)
        require(KwBytes.ctEquals(pub, b.copyOfRange(32, 64))) { "Bad NEAR key" }
        return seed to pub
    }

    fun nearSignTx(
        priv: String,
        signer: String,
        receiver: String,
        nonce: BigInteger,
        blockHashB58: String,
        actions: List<NearAction>
    ): NearSignedTx {
        val (seed, pub) = nearDecodeKey(priv)
        val bh = KwBytes.base58Decode(blockHashB58)
        require(bh.size == 32 && actions.isNotEmpty()) { "Bad NEAR tx params" }
        val body = KwBytes.concat(
            borshStr(signer),
            byteArrayOf(0),
            pub,
            KwBytes.leBytes(nonce, 8),
            borshStr(receiver),
            bh,
            KwBytes.leBytes(actions.size.toLong(), 4),
            KwBytes.concatList(actions.map { encodeNearAction(it) })
        )
        val h = KwBytes.sha256(body)
        val sg = KwBytes.edSign(seed, h).sig
        return NearSignedTx(
            rawBase64 = KwBytes.b64Encode(KwBytes.concat(body, byteArrayOf(0), sg)),
            txHashB58 = KwBytes.base58Encode(h),
            pubStr = "ed25519:" + KwBytes.base58Encode(pub)
        )
    }

    /** Exact port of KwChains.near.build (adds 1 to current nonce!). */
    fun nearBuildTransfer(
        priv: String,
        from: String,
        to: String,
        amount: BigInteger,
        currentNonce: BigInteger,
        blockHashB58: String
    ): NearSignedTx = nearSignTx(
        priv = priv,
        signer = from,
        receiver = to,
        nonce = currentNonce.add(BigInteger.ONE),
        blockHashB58 = blockHashB58,
        actions = listOf(NearAction.Transfer(amount))
    )

    /** NEP-413 NEAR message signing. */
    fun nearSignNep413(priv: String, message: String, recipient: String, nonce32: ByteArray, callbackUrl: String? = null): ByteArray {
        val (seed, _) = nearDecodeKey(priv)
        val tag = KwBytes.leBytes(2147484061L, 4)
        val cb = if (callbackUrl != null) KwBytes.concat(byteArrayOf(1), borshStr(callbackUrl)) else byteArrayOf(0)
        val payload = KwBytes.concat(tag, borshStr(message), nonce32, borshStr(recipient), cb)
        val hash = KwBytes.sha256(payload)
        return KwBytes.edSign(seed, hash).sig
    }
}
