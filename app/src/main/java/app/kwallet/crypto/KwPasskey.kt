package app.kwallet.crypto

import java.math.BigInteger
import java.security.SecureRandom

/**
 * Exact 1:1 port of KwPasskey (v1, v2, v3, find, vault, AAGUID) from web/index.html.
 * 0-byte passkeys: re-derived deterministically from the seed (ICP account key) and relying party.
 */
object KwPasskey {

    const val AAGUID_GOOGLE = "ea9b8d664d011d213ce4b6b48cb575d4"
    const val AAGUID_STANDALONE = "00000000000000000000000000000000"
    const val PK2_LEN = 160

    private val RNG = SecureRandom()
    private val N = KwBytes.P256_N

    @Volatile
    var aaguidProvider: () -> String = { AAGUID_GOOGLE }

    fun currentAaguidBytes(): ByteArray = KwBytes.unhex(aaguidProvider())

    // =========================================================================
    // Low-level WebAuthn / COSE / SPKI / CBOR encoding (exact match to JS)
    // =========================================================================

    private fun cbBytes(u: ByteArray): ByteArray = when {
        u.size < 24 -> KwBytes.concat(byteArrayOf((0x40 or u.size).toByte()), u)
        u.size < 256 -> KwBytes.concat(byteArrayOf(0x58, u.size.toByte()), u)
        else -> KwBytes.concat(byteArrayOf(0x59, (u.size ushr 8).toByte(), (u.size and 0xff).toByte()), u)
    }

    private fun cbText(s: String): ByteArray {
        val u = s.toByteArray(Charsets.UTF_8)
        return KwBytes.concat(byteArrayOf((0x60 or u.size).toByte()), u)
    }

    private fun cose(x: ByteArray, y: ByteArray): ByteArray = KwBytes.concat(
        byteArrayOf(0xa5.toByte(), 0x01, 0x02, 0x03, 0x26, 0x20, 0x01, 0x21),
        cbBytes(x),
        byteArrayOf(0x22),
        cbBytes(y),
    )

    private fun spki(x: ByteArray, y: ByteArray): ByteArray = KwBytes.concat(
        KwBytes.unhex("3059301306072a8648ce3d020106082a8648ce3d030107034200"),
        byteArrayOf(4),
        x,
        y,
    )

    private fun clientJson(type: String, challenge: ByteArray, origin: String): ByteArray {
        val escOrigin = origin.replace("\\", "\\\\").replace("\"", "\\\"")
        val json = """{"type":"$type","challenge":"${KwBytes.base64UrlEncode(challenge)}","origin":"$escOrigin","crossOrigin":false}"""
        return json.toByteArray(Charsets.UTF_8)
    }

    private fun attestationObject(authData: ByteArray): ByteArray = KwBytes.concat(
        byteArrayOf(0xa3.toByte()),
        cbText("fmt"), cbText("none"),
        cbText("attStmt"), byteArrayOf(0xa0.toByte()),
        cbText("authData"), cbBytes(authData),
    )

    private fun cleanKey(icpKeyHex: String): ByteArray = KwBytes.unhex(icpKeyHex.removePrefix("0x").removePrefix("0X"))

    private fun scalarFromHash(h: ByteArray): BigInteger = BigInteger(1, h).mod(N - BigInteger.ONE) + BigInteger.ONE

    private fun ctEq(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var x = 0
        for (i in a.indices) x = x or ((a[i].toInt() and 0xff) xor (b[i].toInt() and 0xff))
        return x == 0
    }

    private fun utf8Cut(u: ByteArray, maxLen: Int): ByteArray {
        if (u.size <= maxLen) return u
        var e = maxLen
        while (e > 0 && (u[e].toInt() and 0xc0) == 0x80) e--
        return u.copyOfRange(0, e)
    }

    // =========================================================================
    // v1 (Internet Identity & TextAuth legacy)
    // =========================================================================

    fun keyOfV1(icpKeyHex: String, rpId: String, idx: Int): BigInteger {
        val h = KwBytes.sha256(KwBytes.concat("kwallet-passkey-v1|$rpId|$idx|".toByteArray(Charsets.UTF_8), cleanKey(icpKeyHex)))
        return scalarFromHash(h)
    }

    fun keyHexV1(icpKeyHex: String, rpId: String, idx: Int): String =
        KwBytes.hex(KwBytes.bigIntToBe(keyOfV1(icpKeyHex, rpId, idx), 32))

    fun credOfV1(rpId: String, idx: Int, x: ByteArray, y: ByteArray): ByteArray {
        val t = KwBytes.sha256(KwBytes.concat("kwallet-passkey-id|$rpId|$idx|".toByteArray(Charsets.UTF_8), x, y)).copyOfRange(0, 16)
        return KwBytes.concat(byteArrayOf(0x6b, 0x77, 1, ((idx ushr 8) and 0xff).toByte(), (idx and 0xff).toByte()), t)
    }

    fun idxOfV1(cred: ByteArray): Int =
        if (cred.size == 21 && cred[0] == 0x6b.toByte() && cred[1] == 0x77.toByte() && cred[2] == 1.toByte()) {
            ((cred[3].toInt() and 0xff) shl 8) or (cred[4].toInt() and 0xff)
        } else -1

    fun coseOfV1(icpKeyHex: String, rpId: String, idx: Int): ByteArray {
        val d = keyOfV1(icpKeyHex, rpId, idx)
        val (x, y) = KwBytes.p256Pub(d)
        return cose(x, y)
    }

    fun idsV1(icpKeyHex: String, rpId: String, count: Int): List<String> = (0 until count).map { i ->
        val d = keyOfV1(icpKeyHex, rpId, i)
        val (x, y) = KwBytes.p256Pub(d)
        KwBytes.hex(credOfV1(rpId, i, x, y))
    }

    data class V1MakeResult(
        val credId: String,
        val clientData: String,
        val authData: String,
        val attObj: String,
        val spki: String,
        val sig: String,
    )

    fun makeV1(icpKeyHex: String, rpId: String, idx: Int, challenge: ByteArray, origin: String): V1MakeResult {
        val d = keyOfV1(icpKeyHex, rpId, idx)
        val (x, y) = KwBytes.p256Pub(d)
        val cred = credOfV1(rpId, idx, x, y)
        val rph = KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8))
        val ad = KwBytes.concat(rph, byteArrayOf(0x5d, 0, 0, 0, 0), ByteArray(16), byteArrayOf(0, cred.size.toByte()), cred, cose(x, y))
        val cd = clientJson("webauthn.create", challenge, origin)
        val att = attestationObject(ad)
        val sg = KwBytes.p256SignDer(d, KwBytes.sha256(KwBytes.concat(ad, KwBytes.sha256(cd))))
        return V1MakeResult(
            credId = KwBytes.hex(cred),
            clientData = KwBytes.hex(cd),
            authData = KwBytes.hex(ad),
            attObj = KwBytes.hex(att),
            spki = KwBytes.hex(spki(x, y)),
            sig = KwBytes.hex(sg),
        )
    }

    data class V1AssertResult(
        val credId: String,
        val clientData: String,
        val authData: String,
        val sig: String,
        val cose: String,
    )

    fun assertV1(icpKeyHex: String, rpId: String, idx: Int, challenge: ByteArray, origin: String, credExpected: ByteArray? = null): V1AssertResult? {
        val d = keyOfV1(icpKeyHex, rpId, idx)
        val (x, y) = KwBytes.p256Pub(d)
        val cred = credOfV1(rpId, idx, x, y)
        if (credExpected != null && !ctEq(credExpected, cred)) return null
        val ad = KwBytes.concat(KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8)), byteArrayOf(0x1d, 0, 0, 0, 0))
        val cd = clientJson("webauthn.get", challenge, origin)
        val sg = KwBytes.p256SignDer(d, KwBytes.sha256(KwBytes.concat(ad, KwBytes.sha256(cd))))
        return V1AssertResult(
            credId = KwBytes.hex(cred),
            clientData = KwBytes.hex(cd),
            authData = KwBytes.hex(ad),
            sig = KwBytes.hex(sg),
            cose = KwBytes.hex(cose(x, y)),
        )
    }

    fun assertFromScalarHex(dHex: String, rpId: String, idx: Int, challenge: ByteArray, origin: String): V1AssertResult {
        val d = BigInteger(1, KwBytes.unhex(dHex))
        require(d > BigInteger.ZERO && d < N) { "bad key" }
        val (x, y) = KwBytes.p256Pub(d)
        val cred = credOfV1(rpId, idx, x, y)
        val ad = KwBytes.concat(KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8)), byteArrayOf(0x1d, 0, 0, 0, 0))
        val cd = clientJson("webauthn.get", challenge, origin)
        val sg = KwBytes.p256SignDer(d, KwBytes.sha256(KwBytes.concat(ad, KwBytes.sha256(cd))))
        return V1AssertResult(
            credId = KwBytes.hex(cred),
            clientData = KwBytes.hex(cd),
            authData = KwBytes.hex(ad),
            sig = KwBytes.hex(sg),
            cose = KwBytes.hex(cose(x, y)),
        )
    }

    data class HostMakeResult(
        val credId: String,
        val x: String,
        val y: String,
        val publicKey: String,
        val cose: String,
        val authData: String,
        val attestationObject: String,
    )

    data class HostAssertResult(
        val credId: String,
        val authData: String,
        val sig: String,
    )

    fun makeH1(icpKeyHex: String, rpId: String, idx: Int, uv: Boolean = true): HostMakeResult {
        val d = keyOfV1(icpKeyHex, rpId, idx)
        val (x, y) = KwBytes.p256Pub(d)
        val cred = credOfV1(rpId, idx, x, y)
        val flags: Byte = if (!uv) 0x59 else 0x5d
        val ad = KwBytes.concat(KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8)), byteArrayOf(flags, 0, 0, 0, 0), ByteArray(16), byteArrayOf(0, cred.size.toByte()), cred, cose(x, y))
        val att = attestationObject(ad)
        return HostMakeResult(
            credId = KwBytes.base64UrlEncode(cred),
            x = KwBytes.base64UrlEncode(x),
            y = KwBytes.base64UrlEncode(y),
            publicKey = KwBytes.base64UrlEncode(spki(x, y)),
            cose = KwBytes.base64UrlEncode(cose(x, y)),
            authData = KwBytes.base64UrlEncode(ad),
            attestationObject = KwBytes.base64UrlEncode(att),
        )
    }

    fun assertH1(icpKeyHex: String, rpId: String, idx: Int, authData: ByteArray, cdh: ByteArray, credExpected: ByteArray? = null): HostAssertResult? {
        val d = keyOfV1(icpKeyHex, rpId, idx)
        val (x, y) = KwBytes.p256Pub(d)
        val cred = credOfV1(rpId, idx, x, y)
        if (credExpected != null && !ctEq(credExpected, cred)) return null
        require(authData.size == 37 && authData.copyOfRange(0, 32).contentEquals(KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8))) && cdh.size == 32) {
            "Bad passkey request"
        }
        val sg = KwBytes.p256SignDer(d, KwBytes.sha256(KwBytes.concat(authData, cdh)))
        return HostAssertResult(KwBytes.base64UrlEncode(cred), KwBytes.base64UrlEncode(authData), KwBytes.base64UrlEncode(sg))
    }

    fun prfH1(icpKeyHex: String, rpId: String, idx: Int, salts: List<ByteArray>): List<String> {
        val cr = KwBytes.sha256(KwBytes.concat("kwallet-passkey-prf-v1|$rpId|$idx|".toByteArray(Charsets.UTF_8), cleanKey(icpKeyHex)))
        val out = salts.map { sl -> KwBytes.base64UrlEncode(KwBytes.hmacSha256(cr, sl)) }
        cr.fill(0)
        return out
    }

    // =========================================================================
    // TextAuth Vault Root Keys
    // =========================================================================

    data class TextAuthVaultKeys(val vaultMaster: String, val vaultIdSk: String, val vaultIdPk: String)

    fun vault(icpKeyHex: String): TextAuthVaultKeys {
        val k = cleanKey(icpKeyHex)
        val ikm = KwBytes.sha256(KwBytes.concat("textauth-vault-master|".toByteArray(Charsets.UTF_8), k))
        val vm = KwBytes.hkdfSha256(ikm, "textauth-v1".toByteArray(Charsets.UTF_8), "vault-master".toByteArray(Charsets.UTF_8), 32)
        val sk = KwBytes.sha256(KwBytes.concat("textauth-vault-id|".toByteArray(Charsets.UTF_8), k))
        val pk = KwBytes.ed25519Pub(sk)
        val res = TextAuthVaultKeys(
            vaultMaster = KwBytes.base64UrlEncode(vm),
            vaultIdSk = KwBytes.base64UrlEncode(sk),
            vaultIdPk = KwBytes.base64UrlEncode(pk),
        )
        k.fill(0); ikm.fill(0); vm.fill(0); sk.fill(0)
        return res
    }

    // =========================================================================
    // Passkey v2 & v3 shared selector + sealed credential ID structures
    // =========================================================================

    sealed class Selector {
        data class Slot(val n: Int) : Selector()
        data class Name(val nonce: ByteArray) : Selector()
    }

    sealed class OpenedId {
        data class Slot(val n: Int) : OpenedId()
        data class Name(val nonce: ByteArray, val uid: ByteArray, val name: String, val time: Long) : OpenedId()
    }

    private fun kx2(w: Selector): ByteArray = when (w) {
        is Selector.Slot -> "slot|${w.n}".toByteArray(Charsets.UTF_8)
        is Selector.Name -> KwBytes.concat("name|".toByteArray(Charsets.UTF_8), w.nonce)
    }

    private fun wOf(o: OpenedId): Selector = when (o) {
        is OpenedId.Slot -> Selector.Slot(o.n)
        is OpenedId.Name -> Selector.Name(o.nonce)
    }

    // =========================================================================
    // v2 (public-root 160-byte IDs)
    // =========================================================================

    private fun lroot2(from: String, rpId: String): ByteArray =
        KwBytes.sha256("kw-pk2-label|$from|$rpId".toByteArray(Charsets.UTF_8))

    fun slotId2(from: String, rpId: String, n: Int): ByteArray =
        KwBytes.hkdfSha256(lroot2(from, rpId), "kw-pk2-slot".toByteArray(Charsets.UTF_8), n.toString().toByteArray(Charsets.UTF_8), PK2_LEN)

    private fun nameMac2(L: ByteArray, nonce: ByteArray, ct: ByteArray): ByteArray =
        KwBytes.hmacSha256(KwBytes.hkdfSha256(L, nonce, "kw-pk2-mac".toByteArray(Charsets.UTF_8), 32), KwBytes.concat(nonce, ct)).copyOfRange(0, 16)

    fun sealName2(from: String, rpId: String, name: String, uid: ByteArray = ByteArray(0), time: Long = System.currentTimeMillis(), nonce: ByteArray? = null): ByteArray {
        require(uid.size <= 64) { "user id too long" }
        val L = lroot2(from, rpId)
        val n = nonce ?: ByteArray(16).also { RNG.nextBytes(it) }
        val nm = utf8Cut(name.toByteArray(Charsets.UTF_8), 55)
        var t = maxOf(0L, time)
        val pt = ByteArray(128)
        pt[0] = 2
        for (i in 6 downTo 1) { pt[i] = (t and 0xff).toByte(); t = t ushr 8 }
        pt[7] = uid.size.toByte()
        System.arraycopy(uid, 0, pt, 8, uid.size)
        pt[72] = nm.size.toByte()
        System.arraycopy(nm, 0, pt, 73, nm.size)
        val ks = KwBytes.hkdfSha256(L, n, "kw-pk2-enc".toByteArray(Charsets.UTF_8), 128)
        val ct = ByteArray(128) { j -> (pt[j].toInt() xor ks[j].toInt()).toByte() }
        return KwBytes.concat(n, ct, nameMac2(L, n, ct))
    }

    fun openId2(from: String, rpId: String, id: ByteArray): OpenedId? {
        if (id.size != PK2_LEN) return null
        val L = lroot2(from, rpId)
        val nonce = id.copyOfRange(0, 16)
        val ct = id.copyOfRange(16, 144)
        if (ctEq(nameMac2(L, nonce, ct), id.copyOfRange(144, 160))) {
            val ks = KwBytes.hkdfSha256(L, nonce, "kw-pk2-enc".toByteArray(Charsets.UTF_8), 128)
            val pt = ByteArray(128) { j -> (ct[j].toInt() xor ks[j].toInt()).toByte() }
            val uidLen = pt[7].toInt() and 0xff
            val nmLen = pt[72].toInt() and 0xff
            if (pt[0] != 2.toByte() || uidLen > 64 || nmLen > 55) return null
            var t = 0L
            for (i in 1..6) t = (t shl 8) or (pt[i].toLong() and 0xff)
            return OpenedId.Name(nonce, pt.copyOfRange(8, 8 + uidLen), String(pt.copyOfRange(73, 73 + nmLen), Charsets.UTF_8), t)
        }
        for (n in 1..64) if (ctEq(slotId2(from, rpId, n), id)) return OpenedId.Slot(n)
        return null
    }

    fun key2(icpKeyHex: String, rpId: String, w: Selector): BigInteger {
        val h = KwBytes.sha256(KwBytes.concat(
            "kwallet-passkey-v2|$rpId|".toByteArray(Charsets.UTF_8),
            kx2(w),
            "|".toByteArray(Charsets.UTF_8),
            cleanKey(icpKeyHex),
        ))
        return scalarFromHash(h)
    }

    fun makeH2(icpKeyHex: String, rpId: String, w: Selector, cred: ByteArray, uv: Boolean = true): HostMakeResult {
        require(cred.size == PK2_LEN) { "bad credential id" }
        val d = key2(icpKeyHex, rpId, w)
        val (x, y) = KwBytes.p256Pub(d)
        val flags: Byte = if (!uv) 0x59 else 0x5d
        val ad = KwBytes.concat(KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8)), byteArrayOf(flags, 0, 0, 0, 0), currentAaguidBytes(), byteArrayOf(0, cred.size.toByte()), cred, cose(x, y))
        val att = attestationObject(ad)
        return HostMakeResult(
            credId = KwBytes.base64UrlEncode(cred),
            x = KwBytes.base64UrlEncode(x),
            y = KwBytes.base64UrlEncode(y),
            publicKey = KwBytes.base64UrlEncode(spki(x, y)),
            cose = KwBytes.base64UrlEncode(cose(x, y)),
            authData = KwBytes.base64UrlEncode(ad),
            attestationObject = KwBytes.base64UrlEncode(att),
        )
    }

    fun assertH2(icpKeyHex: String, rpId: String, w: Selector, cred: ByteArray, authData: ByteArray, cdh: ByteArray): HostAssertResult {
        require(authData.size == 37 && authData.copyOfRange(0, 32).contentEquals(KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8))) && cdh.size == 32) {
            "Bad passkey request"
        }
        val d = key2(icpKeyHex, rpId, w)
        val sg = KwBytes.p256SignDer(d, KwBytes.sha256(KwBytes.concat(authData, cdh)))
        return HostAssertResult(KwBytes.base64UrlEncode(cred), KwBytes.base64UrlEncode(authData), KwBytes.base64UrlEncode(sg))
    }

    fun prfH2(icpKeyHex: String, rpId: String, w: Selector, salts: List<ByteArray>): List<String> {
        val cr = KwBytes.sha256(KwBytes.concat(
            "kwallet-passkey-prf-v2|$rpId|".toByteArray(Charsets.UTF_8),
            kx2(w),
            "|".toByteArray(Charsets.UTF_8),
            cleanKey(icpKeyHex),
        ))
        val out = salts.map { sl -> KwBytes.base64UrlEncode(KwBytes.hmacSha256(cr, sl)) }
        cr.fill(0)
        return out
    }

    // =========================================================================
    // v3 (secret-root 160-byte IDs, audit P2 + P1)
    // =========================================================================

    private fun lp3(s: String): ByteArray {
        val u = s.toByteArray(Charsets.UTF_8)
        return KwBytes.concat("${u.size}|".toByteArray(Charsets.UTF_8), u)
    }

    private fun lroot3(icpKeyHex: String, rpId: String): ByteArray {
        val kb = cleanKey(icpKeyHex)
        val r = KwBytes.sha256(KwBytes.concat("kw-pk3-root|".toByteArray(Charsets.UTF_8), kb))
        val L = KwBytes.hmacSha256(r, KwBytes.concat("kw-pk3-label|".toByteArray(Charsets.UTF_8), lp3(rpId)))
        kb.fill(0); r.fill(0)
        return L
    }

    private fun slotOf3(L: ByteArray, n: Int): ByteArray =
        KwBytes.hkdfSha256(L, "kw-pk3-slot".toByteArray(Charsets.UTF_8), n.toString().toByteArray(Charsets.UTF_8), PK2_LEN)

    fun slotId3(icpKeyHex: String, rpId: String, n: Int): ByteArray = slotOf3(lroot3(icpKeyHex, rpId), n)

    private fun mac3(L: ByteArray, nonce: ByteArray, ct: ByteArray): ByteArray =
        KwBytes.hmacSha256(KwBytes.hkdfSha256(L, nonce, "kw-pk3-mac".toByteArray(Charsets.UTF_8), 32), KwBytes.concat(nonce, ct)).copyOfRange(0, 16)

    fun seal3(icpKeyHex: String, rpId: String, name: String, uid: ByteArray = ByteArray(0), time: Long = System.currentTimeMillis(), nonce: ByteArray? = null): ByteArray {
        require(uid.size <= 64) { "user id too long" }
        val L = lroot3(icpKeyHex, rpId)
        val n = nonce ?: ByteArray(16).also { RNG.nextBytes(it) }
        val nm = utf8Cut(name.toByteArray(Charsets.UTF_8), 55)
        var t = maxOf(0L, time)
        val pt = ByteArray(128)
        pt[0] = 3
        for (i in 6 downTo 1) { pt[i] = (t and 0xff).toByte(); t = t ushr 8 }
        pt[7] = uid.size.toByte()
        System.arraycopy(uid, 0, pt, 8, uid.size)
        pt[72] = nm.size.toByte()
        System.arraycopy(nm, 0, pt, 73, nm.size)
        val ks = KwBytes.hkdfSha256(L, n, "kw-pk3-enc".toByteArray(Charsets.UTF_8), 128)
        val ct = ByteArray(128) { j -> (pt[j].toInt() xor ks[j].toInt()).toByte() }
        pt.fill(0); ks.fill(0)
        return KwBytes.concat(n, ct, mac3(L, n, ct))
    }

    fun open3(icpKeyHex: String, rpId: String, id: ByteArray): OpenedId? {
        if (id.size != PK2_LEN) return null
        val L = lroot3(icpKeyHex, rpId)
        val nonce = id.copyOfRange(0, 16)
        val ct = id.copyOfRange(16, 144)
        if (ctEq(mac3(L, nonce, ct), id.copyOfRange(144, 160))) {
            val ks = KwBytes.hkdfSha256(L, nonce, "kw-pk3-enc".toByteArray(Charsets.UTF_8), 128)
            val pt = ByteArray(128) { j -> (ct[j].toInt() xor ks[j].toInt()).toByte() }
            val uidLen = pt[7].toInt() and 0xff
            val nmLen = pt[72].toInt() and 0xff
            if (pt[0] != 3.toByte() || uidLen > 64 || nmLen > 55) return null
            var t = 0L
            for (i in 1..6) t = (t shl 8) or (pt[i].toLong() and 0xff)
            return OpenedId.Name(nonce, pt.copyOfRange(8, 8 + uidLen), String(pt.copyOfRange(73, 73 + nmLen), Charsets.UTF_8), t)
        }
        for (n in 1..64) if (ctEq(slotOf3(L, n), id)) return OpenedId.Slot(n)
        return null
    }

    fun key3(icpKeyHex: String, rpId: String, w: Selector): BigInteger {
        val kb = cleanKey(icpKeyHex)
        val h = KwBytes.sha256(KwBytes.concat(
            "kwallet-passkey-v3|".toByteArray(Charsets.UTF_8),
            lp3(rpId),
            "|".toByteArray(Charsets.UTF_8),
            kx2(w),
            "|".toByteArray(Charsets.UTF_8),
            kb,
        ))
        kb.fill(0)
        return scalarFromHash(h)
    }

    fun makeH3(icpKeyHex: String, rpId: String, w: Selector, cred: ByteArray, uv: Boolean = true): HostMakeResult {
        require(cred.size == PK2_LEN) { "bad credential id" }
        val d = key3(icpKeyHex, rpId, w)
        val (x, y) = KwBytes.p256Pub(d)
        val flags: Byte = if (!uv) 0x59 else 0x5d
        val ad = KwBytes.concat(KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8)), byteArrayOf(flags, 0, 0, 0, 0), currentAaguidBytes(), byteArrayOf(0, cred.size.toByte()), cred, cose(x, y))
        val att = attestationObject(ad)
        return HostMakeResult(
            credId = KwBytes.base64UrlEncode(cred),
            x = KwBytes.base64UrlEncode(x),
            y = KwBytes.base64UrlEncode(y),
            publicKey = KwBytes.base64UrlEncode(spki(x, y)),
            cose = KwBytes.base64UrlEncode(cose(x, y)),
            authData = KwBytes.base64UrlEncode(ad),
            attestationObject = KwBytes.base64UrlEncode(att),
        )
    }

    fun assertH3(icpKeyHex: String, rpId: String, w: Selector, cred: ByteArray, authData: ByteArray, cdh: ByteArray): HostAssertResult {
        require(authData.size == 37 && authData.copyOfRange(0, 32).contentEquals(KwBytes.sha256(rpId.toByteArray(Charsets.UTF_8))) && cdh.size == 32) {
            "Bad passkey request"
        }
        val d = key3(icpKeyHex, rpId, w)
        val sg = KwBytes.p256SignDer(d, KwBytes.sha256(KwBytes.concat(authData, cdh)))
        return HostAssertResult(KwBytes.base64UrlEncode(cred), KwBytes.base64UrlEncode(authData), KwBytes.base64UrlEncode(sg))
    }

    fun prfH3(icpKeyHex: String, rpId: String, w: Selector, salts: List<ByteArray>): List<String> {
        val kb = cleanKey(icpKeyHex)
        val cr = KwBytes.sha256(KwBytes.concat(
            "kwallet-passkey-prf-v3|".toByteArray(Charsets.UTF_8),
            lp3(rpId),
            "|".toByteArray(Charsets.UTF_8),
            kx2(w),
            "|".toByteArray(Charsets.UTF_8),
            kb,
        ))
        kb.fill(0)
        val out = salts.map { sl -> KwBytes.base64UrlEncode(KwBytes.hmacSha256(cr, sl)) }
        cr.fill(0)
        return out
    }

    // =========================================================================
    // Unified find() across paired accounts (v3 -> v2 -> v1)
    // =========================================================================

    data class KeyEntry(val from: String, val key: String, val tag: String = "")

    data class FoundPasskey(
        val version: Int,
        val entry: KeyEntry,
        val opened: OpenedId,
        val selector: Selector?,
        val idx: Int?,
    )

    fun find(keys: List<KeyEntry>, rpId: String, credBytes: ByteArray): FoundPasskey? {
        for (k in keys) {
            if (k.key.isEmpty()) continue
            if (credBytes.size == PK2_LEN) {
                val o3 = open3(k.key, rpId, credBytes)
                if (o3 != null) return FoundPasskey(3, k, o3, wOf(o3), null)
                if (k.from.isNotEmpty()) {
                    val o2 = openId2(k.from, rpId, credBytes)
                    if (o2 != null) return FoundPasskey(2, k, o2, wOf(o2), null)
                }
            } else if (credBytes.size == 21) {
                val n = idxOfV1(credBytes)
                if (n !in 0..64) return null
                val d = keyOfV1(k.key, rpId, n)
                val (x, y) = KwBytes.p256Pub(d)
                val c = credOfV1(rpId, n, x, y)
                if (ctEq(c, credBytes)) return FoundPasskey(1, k, OpenedId.Slot(n), null, n)
            }
        }
        return null
    }

    // ---- Compatibility helper aliases matching JS KwPasskey API ----
    val V1MakeResult.id: String get() = credId
    val V1AssertResult.id: String get() = credId

    fun b64u(b: ByteArray): String = KwBytes.b64uEncode(b)
    fun unb64u(s: String): ByteArray = KwBytes.b64Decode(s)
    fun randomNonce16(): ByteArray = ByteArray(16).also { KwBytes.RNG.nextBytes(it) }

    fun ids(icpKeyHex: String, rpId: String, count: Int): List<String> = idsV1(icpKeyHex, rpId, count)
    fun coseOf(icpKeyHex: String, rpId: String, idx: Int): ByteArray = coseOfV1(icpKeyHex, rpId, idx)
    fun idxOf(cred: ByteArray): Int = idxOfV1(cred)
    fun make(icpKeyHex: String, rpId: String, idx: Int, challenge: ByteArray, origin: String): V1MakeResult =
        makeV1(icpKeyHex, rpId, idx, challenge, origin)
    fun assert(icpKeyHex: String, rpId: String, idx: Int, challenge: ByteArray, origin: String, credExpected: ByteArray? = null): V1AssertResult? =
        assertV1(icpKeyHex, rpId, idx, challenge, origin, credExpected)
    fun makeH(icpKeyHex: String, rpId: String, idx: Int, uv: Boolean = true): HostMakeResult =
        makeH1(icpKeyHex, rpId, idx, uv)
    fun assertH(icpKeyHex: String, rpId: String, idx: Int, authData: ByteArray, cdh: ByteArray, credExpected: ByteArray? = null): HostAssertResult? =
        assertH1(icpKeyHex, rpId, idx, authData, cdh, credExpected)
    fun prfH(icpKeyHex: String, rpId: String, idx: Int, salts: List<ByteArray>): List<String> =
        prfH1(icpKeyHex, rpId, idx, salts)
}
