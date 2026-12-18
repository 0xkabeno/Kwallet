package app.kwallet.crypto

import java.math.BigInteger

/**
 * Exact 1:1 port of FastCore from web/index.html for all 11 chains:
 * ETH, SOL, BTC (BIP84/86/49/44), TRX, SUI, XRP, ADA (Icarus CIP-1852), XMR (Cake + subaddresses),
 * NEAR, ICP, TON (W5R1 / V4R2 / V3R2 / V3R1 / TON-native), plus NIP-06 Nostr and address parser.
 */
object KwDerive {
    data class PathSeg(val n: Int, val hard: Boolean)

    fun parseSegs(path: String): List<PathSeg> {
        val clean = path.trim().removePrefix("m").removePrefix("/")
        if (clean.isEmpty()) return emptyList()
        return clean.split('/').filter { it.isNotEmpty() }.map { p ->
            val hard = p.endsWith("'") || p.endsWith("h") || p.endsWith("H")
            val numStr = if (hard) p.dropLast(1) else p
            val n = numStr.toIntOrNull() ?: throw IllegalArgumentException("bad path segment: $p")
            require(n >= 0) { "bad path segment: $p" }
            PathSeg(n, hard)
        }
    }

    fun pathFromTpl(tpl: String, i: Int, a: Int? = null): String {
        var s = tpl
        if (a != null) s = s.replace("{a}", a.toString())
        return s.replace("{i}", i.toString())
    }

    // ---- BIP32 secp256k1 ----
    data class SecpNode(val k: ByteArray, val c: ByteArray) {
        val pubCompressed: ByteArray by lazy { KwBytes.secpPub(k, true) }
        val pubUncompressed: ByteArray by lazy { KwBytes.secpPub(k, false) }
    }

    fun secpRoot(seed: ByteArray): SecpNode {
        val I = KwBytes.hmacSha512(KwBytes.utf8("Bitcoin seed"), seed)
        return SecpNode(I.copyOfRange(0, 32), I.copyOfRange(32, 64))
    }

    fun secpChild(parent: SecpNode, seg: PathSeg): SecpNode {
        val idx = if (seg.hard) (seg.n.toLong() or 0x80000000L) else seg.n.toLong()
        val data = if (seg.hard) {
            KwBytes.concat(byteArrayOf(0), parent.k, KwBytes.beBytes(idx, 4))
        } else {
            KwBytes.concat(parent.pubCompressed, KwBytes.beBytes(idx, 4))
        }
        val I = KwBytes.hmacSha512(parent.c, data)
        val il = KwBytes.beToBig(I.copyOfRange(0, 32))
        val kp = KwBytes.beToBig(parent.k)
        val childK = il.add(kp).mod(KwBytes.SECP_N)
        require(il < KwBytes.SECP_N && childK != BigInteger.ZERO) { "Invalid BIP32 child key" }
        return SecpNode(KwBytes.beBytes(childK, 32), I.copyOfRange(32, 64))
    }

    fun secpWalk(seed: ByteArray, path: String): SecpNode {
        var node = secpRoot(seed)
        for (s in parseSegs(path)) node = secpChild(node, s)
        return node
    }

    // ---- SLIP-10 Ed25519 ----
    data class EdNode(val k: ByteArray, val c: ByteArray)

    fun edRoot(seed: ByteArray): EdNode {
        val I = KwBytes.hmacSha512(KwBytes.utf8("ed25519 seed"), seed)
        return EdNode(I.copyOfRange(0, 32), I.copyOfRange(32, 64))
    }

    fun edChild(parent: EdNode, seg: PathSeg): EdNode {
        require(seg.hard) { "SLIP-10 Ed25519 requires hardened derivation" }
        val idx = seg.n.toLong() or 0x80000000L
        val data = KwBytes.concat(byteArrayOf(0), parent.k, KwBytes.beBytes(idx, 4))
        val I = KwBytes.hmacSha512(parent.c, data)
        return EdNode(I.copyOfRange(0, 32), I.copyOfRange(32, 64))
    }

    fun edWalk(seed: ByteArray, path: String): EdNode {
        var node = edRoot(seed)
        for (s in parseSegs(path)) node = edChild(node, s)
        return node
    }

    // ---- Cardano Icarus BIP32-Ed25519 ----
    data class AdaNode(val kl: ByteArray, val kr: ByteArray, val c: ByteArray) {
        val pub: ByteArray by lazy { KwBytes.edEncode(KwBytes.edMulG(KwBytes.leToBig(kl).mod(KwBytes.ED_L))) }
    }

    fun adaRoot(entropy: ByteArray, passphrase: String = ""): AdaNode {
        val d = KwBytes.pbkdf2Sha512(KwBytes.utf8(passphrase), entropy, 4096, 96)
        d[0] = (d[0].toInt() and 0xf8).toByte()
        d[31] = (d[31].toInt() and 0x1f).toByte()
        d[31] = (d[31].toInt() or 0x40).toByte()
        return AdaNode(d.copyOfRange(0, 32), d.copyOfRange(32, 64), d.copyOfRange(64, 96))
    }

    fun adaChild(n: AdaNode, seg: PathSeg): AdaNode {
        val idx = if (seg.hard) (seg.n.toLong() or 0x80000000L) else seg.n.toLong()
        val ie = KwBytes.leBytes(idx, 4)
        val z: ByteArray
        val cc: ByteArray
        if (seg.hard) {
            z = KwBytes.hmacSha512(n.c, KwBytes.concat(byteArrayOf(0), n.kl, n.kr, ie))
            cc = KwBytes.hmacSha512(n.c, KwBytes.concat(byteArrayOf(1), n.kl, n.kr, ie))
        } else {
            val a = n.pub
            z = KwBytes.hmacSha512(n.c, KwBytes.concat(byteArrayOf(2), a, ie))
            cc = KwBytes.hmacSha512(n.c, KwBytes.concat(byteArrayOf(3), a, ie))
        }
        val kl = KwBytes.leBytes(KwBytes.leToBig(z.copyOfRange(0, 28)).multiply(BigInteger.valueOf(8)).add(KwBytes.leToBig(n.kl)), 32)
        val mask256 = BigInteger.ONE.shiftLeft(256).subtract(BigInteger.ONE)
        val kr = KwBytes.leBytes(KwBytes.leToBig(z.copyOfRange(32, 64)).add(KwBytes.leToBig(n.kr)).and(mask256), 32)
        return AdaNode(kl, kr, cc.copyOfRange(32, 64))
    }

    fun adaWalk(root: AdaNode, path: String): AdaNode {
        var node = root
        for (s in parseSegs(path)) node = adaChild(node, s)
        return node
    }

    fun adaStakePath(path: String): String {
        val parts = path.split('/')
        return (if (parts.size >= 4) parts.take(4).joinToString("/") else "m/1852'/1815'/0'") + "/2/0"
    }

    fun adaRaw(pay: AdaNode, stake: AdaNode): ByteArray =
        KwBytes.concat(byteArrayOf(0x01), KwBytes.blake2b(pay.pub, 28), KwBytes.blake2b(stake.pub, 28))

    fun adaAddr(pay: AdaNode, stake: AdaNode): String = KwBytes.bech32EncodeBytes("addr", adaRaw(pay, stake))

    fun adaXsk(node: AdaNode): String = KwBytes.bech32EncodeBytes("addr_xsk", KwBytes.concat(node.kl, node.kr, node.c))

    // ---- Monero (Edwards25519 + subaddresses) ----
    data class XmrAccount(
        val b: BigInteger,
        val svk: BigInteger,
        val svkBytes: ByteArray,
        val spendKey: String,
        val viewKey: String,
        val encB: ByteArray,
        val encV: ByteArray,
        val bPt: KwBytes.EdPoint,
        val sb: BigInteger
    )

    private fun xmrHs(u: ByteArray): BigInteger = KwBytes.leToBig(KwBytes.keccak256(u)).mod(KwBytes.ED_L)

    fun xmrAccount(sskHex: String): XmrAccount {
        val b = KwBytes.leToBig(KwBytes.unhex(sskHex)).mod(KwBytes.ED_L)
        val sskBytes = KwBytes.leBytes(b, 32)
        val svk = xmrHs(sskBytes)
        val svkBytes = KwBytes.leBytes(svk, 32)
        val bPt = KwBytes.edMulG(b)
        val vPt = KwBytes.edMulG(svk)
        return XmrAccount(
            b = b,
            svk = svk,
            svkBytes = svkBytes,
            spendKey = KwBytes.hex(sskBytes),
            viewKey = KwBytes.hex(svkBytes),
            encB = KwBytes.edEncode(bPt),
            encV = KwBytes.edEncode(vPt),
            bPt = bPt,
            sb = svk.multiply(b).mod(KwBytes.ED_L)
        )
    }

    private val XMR_SUB_PREFIX = byteArrayOf(0x53, 0x75, 0x62, 0x41, 0x64, 0x64, 0x72, 0x00) // "SubAddr\0"

    private fun xmrM(acc: XmrAccount, major: Int, minor: Int): BigInteger =
        xmrHs(KwBytes.concat(XMR_SUB_PREFIX, acc.svkBytes, KwBytes.leBytes(major.toLong(), 4), KwBytes.leBytes(minor.toLong(), 4)))

    fun xmrSpendPub(acc: XmrAccount, major: Int, minor: Int): ByteArray {
        if (major == 0 && minor == 0) return acc.encB
        return KwBytes.edEncode(KwBytes.edAdd(acc.bPt, KwBytes.edMulG(xmrM(acc, major, minor))))
    }

    fun xmrAddr(acc: XmrAccount, major: Int, minor: Int): String {
        val pubS: ByteArray
        val pubV: ByteArray
        val net: Byte
        if (major == 0 && minor == 0) {
            pubS = acc.encB
            pubV = acc.encV
            net = 0x12
        } else {
            val m = xmrM(acc, major, minor)
            pubS = KwBytes.edEncode(KwBytes.edAdd(acc.bPt, KwBytes.edMulG(m)))
            pubV = KwBytes.edEncode(KwBytes.edMulG(acc.sb.add(acc.svk.multiply(m))))
            net = 0x2a
        }
        val body = KwBytes.concat(byteArrayOf(net), pubS, pubV)
        val chk = KwBytes.keccak256(body).copyOfRange(0, 4)
        return KwBytes.cnBase58Encode(KwBytes.concat(body, chk))
    }

    // ---- ICP helpers ----
    private val ICP_SECP_DER_PREFIX = KwBytes.unhex("3056301006072a8648ce3d020106052b8104000a034200")

    fun icpPrin(pubUncompressed65: ByteArray): ByteArray =
        KwBytes.concat(KwBytes.sha224(KwBytes.concat(ICP_SECP_DER_PREFIX, pubUncompressed65)), byteArrayOf(2))

    fun icpText(prinBytes: ByteArray): String {
        val crc = KwBytes.beBytes(KwBytes.crc32(prinBytes), 4)
        val b32 = KwBytes.base32EncodeLower(KwBytes.concat(crc, prinBytes))
        return b32.chunked(5).joinToString("-")
    }

    fun icpAcct(prinBytes: ByteArray, subaccount: ByteArray = ByteArray(32)): String {
        val h = KwBytes.sha224(KwBytes.concat(byteArrayOf(10), KwBytes.utf8("account-id"), prinBytes, subaccount))
        return KwBytes.hex(KwBytes.concat(KwBytes.beBytes(KwBytes.crc32(h), 4), h))
    }

    fun icpPem(priv32: ByteArray, pubUncompressed65: ByteArray): String {
        val der = KwBytes.concat(
            KwBytes.unhex("30740201010420"),
            priv32,
            KwBytes.unhex("a00706052b8104000aa144034200"),
            pubUncompressed65
        )
        val b64 = KwBytes.b64Encode(der).chunked(64).joinToString("\n")
        return "-----BEGIN EC PRIVATE KEY-----\n$b64\n-----END EC PRIVATE KEY-----"
    }

    // ---- BTC helpers ----
    fun btcKindForPath(path: String): String {
        val m = Regex("^m/(\\d+)'").find(path)
        return when (m?.groupValues?.get(1)?.toIntOrNull() ?: 84) {
            86 -> "p2tr"
            49 -> "p2sh"
            44 -> "p2pkh"
            else -> "p2wpkh"
        }
    }

    fun btcAddr(kind: String, n: SecpNode): String = when (kind) {
        "p2wpkh" -> KwBytes.segwitEncode("bc", 0, KwBytes.hash160(n.pubCompressed))
        "p2tr" -> KwBytes.segwitEncode("bc", 1, KwBytes.secpTaprootKey(n.pubCompressed))
        "p2sh" -> {
            val inner = KwBytes.hash160(KwBytes.concat(byteArrayOf(0x00, 0x14), KwBytes.hash160(n.pubCompressed)))
            KwBytes.b58CheckEncode(KwBytes.concat(byteArrayOf(0x05), inner))
        }
        "p2pkh" -> KwBytes.b58CheckEncode(KwBytes.concat(byteArrayOf(0x00), KwBytes.hash160(n.pubCompressed)))
        else -> throw IllegalArgumentException("Unknown BTC kind: $kind")
    }

    fun btcWif(priv32: ByteArray): String =
        KwBytes.b58CheckEncode(KwBytes.concat(byteArrayOf(0x80.toByte()), priv32, byteArrayOf(1)))

    // ---- Other Chain Address Helpers ----
    fun evm20(n: SecpNode): ByteArray = KwBytes.keccak256(n.pubUncompressed.copyOfRange(1, 65)).copyOfRange(12, 32)
    fun evmAddr(n: SecpNode): String = KwBytes.eip55Address(evm20(n))
    fun trxAddr(n: SecpNode): String = KwBytes.b58CheckEncode(KwBytes.concat(byteArrayOf(0x41), evm20(n)))
    fun xrpAddr(pc: ByteArray): String = KwBytes.b58CheckEncode(KwBytes.concat(byteArrayOf(0x00), KwBytes.hash160(pc)), KwBytes.B58_XRP)
    fun suiRaw(edPub32: ByteArray): ByteArray = KwBytes.blake2b(KwBytes.concat(byteArrayOf(0x00), edPub32), 32)
    fun suiAddr(edPub32: ByteArray): String = "0x" + KwBytes.hex(suiRaw(edPub32))
    fun suiPriv(edSeed32: ByteArray): String = KwBytes.bech32EncodeBytes("suiprivkey", KwBytes.concat(byteArrayOf(0x00), edSeed32))
    fun nearAddr(edPub32: ByteArray): String = KwBytes.hex(edPub32)
    fun nearPriv(edSeed32: ByteArray, edPub32: ByteArray): String = "ed25519:" + KwBytes.base58Encode(KwBytes.concat(edSeed32, edPub32))

    /** TON-native seed (Tonkeeper / Tonhub style). */
    fun tonNativeSeed(phrase: String, passphrase: String = ""): ByteArray {
        val w = phrase.trim().lowercase().split(Regex("\\s+")).joinToString(" ")
        val ent = KwBytes.hmacSha512(KwBytes.utf8(w), KwBytes.utf8(passphrase))
        return KwBytes.pbkdf2Sha512(ent, KwBytes.utf8("TON default seed"), 100000, 64).copyOfRange(0, 32)
    }

    /** NIP-06 Nostr key: m/44'/1237'/<account>'/0/0 */
    data class NostrKey(val sk: String, val pk: String)

    fun nostrKey(seed: ByteArray, account: Int = 0): NostrKey {
        require(account >= 0) { "bad Nostr account" }
        val n = secpWalk(seed, "m/44'/1237'/${account}'/0/0")
        return NostrKey(
            sk = KwBytes.hex(n.k).lowercase(),
            pk = KwBytes.hex(n.pubCompressed.copyOfRange(1, 33)).lowercase()
        )
    }

    // ---- Unified Derived Account Result ----
    data class DerivedAccount(
        val net: String,
        val index: Int,
        val path: String,
        val address: String,
        val privateKey: String = "",
        val publicKey: String = "",
        val kind: String = "",
        val acct: String = "",      // ICP ledger account ID
        val pem: String = "",       // ICP PEM
        val v4Address: String = "", // TON v4R2 address
        val stakeKey: String = "",  // ADA stake xsk
        val drepKey: String = "",   // ADA drep xsk
        val spendKey: String = "",  // XMR spend key
        val viewKey: String = "",   // XMR view key
        val pubSpend: String = "",  // XMR pub spend
        val pubView: String = ""    // XMR pub view
    )

    val DEFAULT_PATHS = mapOf(
        "eth" to "m/44'/60'/0'/0/{i}",
        "sol" to "m/44'/501'/{i}'/0'",
        "btc" to "m/84'/0'/0'/0/{i}",
        "trx" to "m/44'/195'/0'/0/{i}",
        "sui" to "m/44'/784'/{i}'/0'/0'",
        "xrp" to "m/44'/144'/0'/0/{i}",
        "ada" to "m/1852'/1815'/0'/0/{i}",
        "xmr" to "m/44'/128'/0'/0/{i}",
        "near" to "m/44'/397'/{i}'",
        "icp" to "m/44'/223'/0'/0/{i}",
        "ton" to "m/44'/607'/{i}'"
    )

    fun derive(
        net: String,
        mnemonic: String,
        passphrase: String = "",
        index: Int = 0,
        pathTpl: String = DEFAULT_PATHS[net] ?: throw IllegalArgumentException("Unknown chain: $net"),
        seedType: String = "bip39",
        major: Int = 0
    ): DerivedAccount {
        val path = pathFromTpl(pathTpl, index, major)
        if (net == "xmr") {
            val ssk = KwSeeds.xmrSpendKeyHex(mnemonic, passphrase, seedType)
            val acc = xmrAccount(ssk)
            val addr = xmrAddr(acc, major, index)
            return DerivedAccount(
                net = net,
                index = index,
                path = if (seedType == "bip39") "Subaddress $major/$index" else "Subaddress $major/$index",
                address = addr,
                privateKey = acc.spendKey,
                publicKey = KwBytes.hex(xmrSpendPub(acc, major, index)),
                spendKey = acc.spendKey,
                viewKey = acc.viewKey,
                pubSpend = KwBytes.hex(acc.encB),
                pubView = KwBytes.hex(acc.encV)
            )
        }
        val seed = KwSeeds.bip39MnemonicToSeed(mnemonic, passphrase)
        return when (net) {
            "eth" -> {
                val n = secpWalk(seed, path)
                DerivedAccount(net, index, path, evmAddr(n), "0x" + KwBytes.hex(n.k), KwBytes.hex(n.pubCompressed))
            }
            "trx" -> {
                val n = secpWalk(seed, path)
                DerivedAccount(net, index, path, trxAddr(n), "0x" + KwBytes.hex(n.k), KwBytes.hex(n.pubCompressed))
            }
            "btc" -> {
                val n = secpWalk(seed, path)
                val kind = btcKindForPath(path)
                DerivedAccount(net, index, path, btcAddr(kind, n), btcWif(n.k), KwBytes.hex(n.pubCompressed), kind = kind)
            }
            "xrp" -> {
                val n = secpWalk(seed, path)
                DerivedAccount(net, index, path, xrpAddr(n.pubCompressed), KwBytes.hex(n.k).uppercase(), KwBytes.hex(n.pubCompressed))
            }
            "icp" -> {
                val n = secpWalk(seed, path)
                val pb = icpPrin(n.pubUncompressed)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = icpText(pb),
                    privateKey = KwBytes.hex(n.k),
                    publicKey = KwBytes.hex(n.pubUncompressed),
                    acct = icpAcct(pb),
                    pem = icpPem(n.k, n.pubUncompressed)
                )
            }
            "sol" -> {
                val n = edWalk(seed, path)
                val pub = KwBytes.edPub(n.k)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = KwBytes.base58Encode(pub),
                    privateKey = KwBytes.base58Encode(KwBytes.concat(n.k, pub)),
                    publicKey = KwBytes.base58Encode(pub)
                )
            }
            "sui" -> {
                val n = edWalk(seed, path)
                val pub = KwBytes.edPub(n.k)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = suiAddr(pub),
                    privateKey = suiPriv(n.k),
                    publicKey = KwBytes.b64Encode(pub)
                )
            }
            "near" -> {
                val n = edWalk(seed, path)
                val pub = KwBytes.edPub(n.k)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = nearAddr(pub),
                    privateKey = nearPriv(n.k, pub),
                    publicKey = "ed25519:" + KwBytes.base58Encode(pub)
                )
            }
            "ton" -> {
                val n = edWalk(seed, path)
                val pub = KwBytes.edPub(n.k)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = KwChainsTon.walletAddress(pub, "w5", bounceable = false),
                    privateKey = KwBytes.hex(n.k),
                    publicKey = KwBytes.hex(pub),
                    v4Address = KwChainsTon.walletAddress(pub, "v4", bounceable = false)
                )
            }
            "ada" -> {
                val ent = KwSeeds.bip39ToEntropy(mnemonic)
                val root = adaRoot(ent, passphrase)
                val pay = adaWalk(root, path)
                val sp = adaStakePath(path)
                val stake = adaWalk(root, sp)
                val accPrefix = sp.removeSuffix("/2/0")
                val drep = adaWalk(root, "$accPrefix/3/0")
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = adaAddr(pay, stake),
                    privateKey = adaXsk(pay),
                    publicKey = KwBytes.hex(pay.pub),
                    stakeKey = adaXsk(stake),
                    drepKey = adaXsk(drep)
                )
            }
            else -> throw IllegalArgumentException("Unknown chain: $net")
        }
    }

    // ---- Compatibility helpers for FastCore-style DeriveContext and ICP/XMR aliases ----
    fun defaultPathFor(net: String): String = DEFAULT_PATHS[net] ?: "m/44'/60'/0'/0/{i}"
    fun icpPrincipalText(prinBytes: ByteArray): String = icpText(prinBytes)
    fun icpPrincipalFromSecp256k1Uncompressed(pub65: ByteArray): ByteArray = icpPrin(pub65)

    val XmrAccount.spendKeyHex: String get() = spendKey
    val XmrAccount.viewKeyHex: String get() = viewKey
    val XmrAccount.pubSpend: ByteArray get() = encB
    val XmrAccount.pubView: ByteArray get() = encV

    val DerivedAccount.accountId: String get() = acct
    val DerivedAccount.tonV4: String get() = v4Address

    data class DeriveContext(
        val net: String,
        val seedHex: String = "",
        val pathTpl: String = defaultPathFor(net),
        val adaEntropyHex: String? = null,
        val passphrase: String = "",
        val xmrSskHex: String? = null,
        val major: Int = 0,
    )

    fun makeContext(
        net: String,
        seedHex: String = "",
        pathTpl: String = defaultPathFor(net),
        adaEntropyHex: String? = null,
        passphrase: String = "",
        xmrSskHex: String? = null,
        major: Int = 0,
    ): DeriveContext = DeriveContext(net, seedHex, pathTpl, adaEntropyHex, passphrase, xmrSskHex, major)

    fun derive(ctx: DeriveContext, index: Int, includePrivateKey: Boolean = true): DerivedAccount =
        derive(
            net = ctx.net,
            seedHex = ctx.seedHex,
            pathTpl = ctx.pathTpl,
            index = index,
            adaEntropyHex = ctx.adaEntropyHex,
            passphrase = ctx.passphrase,
            xmrSskHex = ctx.xmrSskHex,
            major = ctx.major,
            includePrivateKey = includePrivateKey,
        )

    fun derive(
        net: String,
        seedHex: String,
        pathTpl: String,
        index: Int,
        adaEntropyHex: String? = null,
        passphrase: String = "",
        xmrSskHex: String? = null,
        major: Int = 0,
        includePrivateKey: Boolean = true,
    ): DerivedAccount {
        val path = pathFromTpl(pathTpl, index, major)
        if (net == "xmr") {
            val ssk = xmrSskHex ?: KwSeeds.bip39ToXmrSpendKeyHex(seedHex)
            val acc = xmrAccount(ssk)
            val addr = xmrAddr(acc, major, index)
            return DerivedAccount(
                net = net,
                index = index,
                path = "Subaddress $major/$index",
                address = addr,
                privateKey = if (includePrivateKey) acc.spendKey else "",
                publicKey = KwBytes.hex(xmrSpendPub(acc, major, index)),
                spendKey = if (includePrivateKey) acc.spendKey else "",
                viewKey = acc.viewKey,
                pubSpend = KwBytes.hex(acc.encB),
                pubView = KwBytes.hex(acc.encV),
            )
        }
        val seed = KwBytes.unhex(seedHex)
        return when (net) {
            "eth" -> {
                val n = secpWalk(seed, path)
                DerivedAccount(net, index, path, evmAddr(n), if (includePrivateKey) "0x" + KwBytes.hex(n.k) else "", KwBytes.hex(n.pubCompressed))
            }
            "trx" -> {
                val n = secpWalk(seed, path)
                DerivedAccount(net, index, path, trxAddr(n), if (includePrivateKey) "0x" + KwBytes.hex(n.k) else "", KwBytes.hex(n.pubCompressed))
            }
            "btc" -> {
                val n = secpWalk(seed, path)
                val kind = btcKindForPath(path)
                DerivedAccount(net, index, path, btcAddr(kind, n), if (includePrivateKey) btcWif(n.k) else "", KwBytes.hex(n.pubCompressed), kind = kind)
            }
            "xrp" -> {
                val n = secpWalk(seed, path)
                DerivedAccount(net, index, path, xrpAddr(n.pubCompressed), if (includePrivateKey) KwBytes.hex(n.k).uppercase() else "", KwBytes.hex(n.pubCompressed))
            }
            "icp" -> {
                val n = secpWalk(seed, path)
                val pb = icpPrin(n.pubUncompressed)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = icpText(pb),
                    privateKey = if (includePrivateKey) KwBytes.hex(n.k) else "",
                    publicKey = KwBytes.hex(n.pubCompressed),
                    acct = icpAcct(pb),
                    pem = if (includePrivateKey) icpPem(n.k, n.pubUncompressed) else "",
                )
            }
            "sol" -> {
                val n = edWalk(seed, path)
                val pub = KwBytes.edPub(n.k)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = KwBytes.base58Encode(pub),
                    privateKey = if (includePrivateKey) KwBytes.base58Encode(KwBytes.concat(n.k, pub)) else "",
                    publicKey = KwBytes.hex(pub),
                )
            }
            "sui" -> {
                val n = edWalk(seed, path)
                val pub = KwBytes.edPub(n.k)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = suiAddr(pub),
                    privateKey = if (includePrivateKey) suiPriv(n.k) else "",
                    publicKey = KwBytes.hex(pub),
                )
            }
            "near" -> {
                val n = edWalk(seed, path)
                val pub = KwBytes.edPub(n.k)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = nearAddr(pub),
                    privateKey = if (includePrivateKey) nearPriv(n.k, pub) else "",
                    publicKey = "ed25519:" + KwBytes.base58Encode(pub),
                )
            }
            "ton" -> {
                val n = edWalk(seed, path)
                val pub = KwBytes.edPub(n.k)
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = KwChainsTon.walletAddress(pub, "w5", bounceable = false),
                    privateKey = if (includePrivateKey) KwBytes.hex(n.k) else "",
                    publicKey = KwBytes.hex(pub),
                    v4Address = KwChainsTon.walletAddress(pub, "v4", bounceable = false),
                )
            }
            "ada" -> {
                val ent = KwBytes.unhex(adaEntropyHex ?: throw IllegalArgumentException("Missing ADA entropy"))
                val root = adaRoot(ent, passphrase)
                val pay = adaWalk(root, path)
                val sp = adaStakePath(path)
                val stake = adaWalk(root, sp)
                val accPrefix = sp.removeSuffix("/2/0")
                val drep = adaWalk(root, "$accPrefix/3/0")
                DerivedAccount(
                    net = net,
                    index = index,
                    path = path,
                    address = adaAddr(pay, stake),
                    privateKey = if (includePrivateKey) adaXsk(pay) else "",
                    publicKey = KwBytes.hex(pay.pub),
                    stakeKey = if (includePrivateKey) adaXsk(stake) else "",
                    drepKey = if (includePrivateKey) adaXsk(drep) else "",
                )
            }
            else -> throw IllegalArgumentException("Unknown chain: $net")
        }
    }
}
