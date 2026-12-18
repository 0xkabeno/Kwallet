package app.kwallet.crypto

import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.crypto.digests.Blake2bDigest
import org.bouncycastle.crypto.digests.KeccakDigest
import org.bouncycastle.crypto.digests.RIPEMD160Digest
import org.bouncycastle.crypto.digests.SHA224Digest
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.signers.HMacDSAKCalculator
import org.bouncycastle.math.ec.ECPoint
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.zip.CRC32

/**
 * Pure Kotlin/BouncyCastle cryptographic primitives, byte codecs, curve math,
 * CBOR/RLP/Protobuf/Base58/Bech32/Base32/Base64 encoders matching Kwallet's web/index.html byte-for-byte.
 */
object KwBytes {
    val RNG: SecureRandom = SecureRandom()

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    const val B58_BTC = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    const val B58_XRP = "rpshnaf39wBUDNEGHJKLM4PQRST7VWXYZ2bcdeCg65jkm8oFqi1tuvAxyz"
    const val BECH32_CHARSET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    const val BASE32_LC = "abcdefghijklmnopqrstuvwxyz234567"

    fun utf8(s: String): ByteArray = s.toByteArray(StandardCharsets.UTF_8)
    fun fromUtf8(b: ByteArray): String = String(b, StandardCharsets.UTF_8)

    fun concat(vararg parts: ByteArray): ByteArray {
        var total = 0
        for (p in parts) total += p.size
        val out = ByteArray(total)
        var off = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, off, p.size)
            off += p.size
        }
        return out
    }

    fun concatList(parts: List<ByteArray>): ByteArray {
        var total = 0
        for (p in parts) total += p.size
        val out = ByteArray(total)
        var off = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, off, p.size)
            off += p.size
        }
        return out
    }

    fun ctEquals(a: ByteArray?, b: ByteArray?): Boolean {
        if (a == null || b == null || a.size != b.size) return false
        var d = 0
        for (i in a.indices) d = d or (a[i].toInt() xor b[i].toInt())
        return d == 0
    }

    fun hex(b: ByteArray): String {
        val c = CharArray(b.size * 2)
        for (i in b.indices) {
            val v = b[i].toInt() and 0xff
            c[i * 2] = HEX_CHARS[v ushr 4]
            c[i * 2 + 1] = HEX_CHARS[v and 0x0f]
        }
        return String(c)
    }

    fun unhex(s: String): ByteArray {
        val h = s.trim().removePrefix("0x").removePrefix("0X")
        require(h.length % 2 == 0) { "Odd hex length" }
        val out = ByteArray(h.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(h[i * 2], 16)
            val lo = Character.digit(h[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Bad hex char" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun beBytes(n: BigInteger, len: Int): ByteArray {
        val out = ByteArray(len)
        var v = n
        for (i in len - 1 downTo 0) {
            out[i] = v.and(BigInteger.valueOf(255)).toByte()
            v = v.shiftRight(8)
        }
        return out
    }

    fun beBytes(n: Long, len: Int): ByteArray = beBytes(BigInteger.valueOf(n), len)

    fun leBytes(n: BigInteger, len: Int): ByteArray {
        val out = ByteArray(len)
        var v = n
        for (i in 0 until len) {
            out[i] = v.and(BigInteger.valueOf(255)).toByte()
            v = v.shiftRight(8)
        }
        return out
    }

    fun leBytes(n: Long, len: Int): ByteArray {
        val out = ByteArray(len)
        var v = n
        for (i in 0 until len) {
            out[i] = (v and 0xffL).toByte()
            v = v ushr 8
        }
        return out
    }

    fun beToBig(b: ByteArray): BigInteger = if (b.isEmpty()) BigInteger.ZERO else BigInteger(1, b)

    fun leToBig(b: ByteArray): BigInteger {
        if (b.isEmpty()) return BigInteger.ZERO
        val rev = ByteArray(b.size)
        for (i in b.indices) rev[i] = b[b.size - 1 - i]
        return BigInteger(1, rev)
    }

    // ---- Base64 & Base64URL (pure Kotlin, API 24+ and JVM compatible) ----
    private const val B64_STD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val B64_URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun b64Encode(data: ByteArray, url: Boolean = false, pad: Boolean = !url): String {
        val alpha = if (url) B64_URL else B64_STD
        val sb = StringBuilder((data.size * 4 + 2) / 3 + 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xff
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xff else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xff else 0
            val rem = data.size - i
            sb.append(alpha[b0 ushr 2])
            sb.append(alpha[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (rem > 1) sb.append(alpha[((b1 and 0x0f) shl 2) or (b2 ushr 6)]) else if (pad) sb.append('=')
            if (rem > 2) sb.append(alpha[b2 and 0x3f]) else if (pad) sb.append('=')
            i += 3
        }
        return sb.toString()
    }

    fun b64uEncode(data: ByteArray): String = b64Encode(data, url = true, pad = false)

    fun b64Decode(input: String): ByteArray {
        val clean = input.trim().replace("\r", "").replace("\n", "").replace('-', '+').replace('_', '/').trimEnd('=')
        val out = ByteArrayOutputStream((clean.length * 3) / 4)
        var buf = 0
        var bits = 0
        for (ch in clean) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+' -> 62
                '/' -> 63
                else -> throw IllegalArgumentException("Bad base64 char: $ch")
            }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buf ushr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }

    fun b64uDecodeOrNull(input: String?): ByteArray? {
        if (input == null) return null
        val s = input.trim()
        if (!Regex("^[A-Za-z0-9_-]*={0,2}$").matches(s)) return null
        return try { b64Decode(s) } catch (_: Exception) { null }
    }

    // ---- Digests & KDFs ----
    fun sha224(data: ByteArray): ByteArray {
        val d = SHA224Digest()
        d.update(data, 0, data.size)
        val out = ByteArray(28)
        d.doFinal(out, 0)
        return out
    }

    fun sha256(data: ByteArray): ByteArray {
        val d = SHA256Digest()
        d.update(data, 0, data.size)
        val out = ByteArray(32)
        d.doFinal(out, 0)
        return out
    }

    fun sha256d(data: ByteArray): ByteArray = sha256(sha256(data))

    fun sha512(data: ByteArray): ByteArray {
        val d = SHA512Digest()
        d.update(data, 0, data.size)
        val out = ByteArray(64)
        d.doFinal(out, 0)
        return out
    }

    fun keccak256(data: ByteArray): ByteArray {
        val d = KeccakDigest(256)
        d.update(data, 0, data.size)
        val out = ByteArray(32)
        d.doFinal(out, 0)
        return out
    }

    fun ripemd160(data: ByteArray): ByteArray {
        val d = RIPEMD160Digest()
        d.update(data, 0, data.size)
        val out = ByteArray(20)
        d.doFinal(out, 0)
        return out
    }

    fun hash160(data: ByteArray): ByteArray = ripemd160(sha256(data))

    fun blake2b(data: ByteArray, outLen: Int = 32): ByteArray {
        val d = Blake2bDigest(outLen * 8)
        d.update(data, 0, data.size)
        val out = ByteArray(outLen)
        d.doFinal(out, 0)
        return out
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = HMac(SHA256Digest())
        mac.init(KeyParameter(key))
        mac.update(data, 0, data.size)
        val out = ByteArray(32)
        mac.doFinal(out, 0)
        return out
    }

    fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray {
        val mac = HMac(SHA512Digest())
        mac.init(KeyParameter(key))
        mac.update(data, 0, data.size)
        val out = ByteArray(64)
        mac.doFinal(out, 0)
        return out
    }

    fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int, len: Int): ByteArray {
        val gen = PKCS5S2ParametersGenerator(SHA256Digest())
        gen.init(password, salt, iterations)
        return (gen.generateDerivedMacParameters(len * 8) as KeyParameter).key
    }

    fun pbkdf2Sha512(password: ByteArray, salt: ByteArray, iterations: Int, len: Int): ByteArray {
        val gen = PKCS5S2ParametersGenerator(SHA512Digest())
        gen.init(password, salt, iterations)
        return (gen.generateDerivedMacParameters(len * 8) as KeyParameter).key
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, ikm)
        var t = ByteArray(0)
        val out = ByteArrayOutputStream(len + 32)
        var counter = 1
        while (out.size() < len) {
            t = hmacSha256(prk, concat(t, info, byteArrayOf(counter.toByte())))
            out.write(t)
            counter++
        }
        return out.toByteArray().copyOf(len)
    }

    fun argon2id(
        pass: ByteArray,
        salt: ByteArray,
        t: Int,
        mKiB: Int,
        p: Int,
        len: Int,
        secret: ByteArray? = null,
        ad: ByteArray? = null
    ): ByteArray {
        val builder = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withIterations(t)
            .withMemoryAsKB(mKiB)
            .withParallelism(p)
            .withSalt(salt)
        if (secret != null && secret.isNotEmpty()) builder.withSecret(secret)
        if (ad != null && ad.isNotEmpty()) builder.withAdditional(ad)
        val gen = Argon2BytesGenerator()
        gen.init(builder.build())
        val out = ByteArray(len)
        gen.generateBytes(pass, out, 0, len)
        return out
    }

    fun crc32(data: ByteArray): Long {
        val c = CRC32()
        c.update(data)
        return c.value and 0xffffffffL
    }

    fun crc16Xmodem(data: ByteArray): Int {
        var reg = 0
        for (byte in data) {
            var mask = 0x80
            val b = byte.toInt() and 0xff
            while (mask > 0) {
                reg = reg shl 1
                if ((b and mask) != 0) reg += 1
                mask = mask ushr 1
                if (reg > 0xffff) {
                    reg = (reg and 0xffff) xor 0x1021
                }
            }
        }
        for (i in 0 until 16) {
            reg = reg shl 1
            if (reg > 0xffff) reg = (reg and 0xffff) xor 0x1021
        }
        return reg and 0xffff
    }

    // ---- Base58 / Base58Check / Ripple / Monero ----
    fun base58Encode(data: ByteArray, alphabet: String = B58_BTC): String {
        var v = beToBig(data)
        val sb = StringBuilder()
        val base = BigInteger.valueOf(58)
        while (v > BigInteger.ZERO) {
            val dr = v.divideAndRemainder(base)
            sb.append(alphabet[dr[1].toInt()])
            v = dr[0]
        }
        var zeros = 0
        while (zeros < data.size && data[zeros].toInt() == 0) {
            sb.append(alphabet[0])
            zeros++
        }
        return sb.reverse().toString()
    }

    fun base58Decode(s: String, alphabet: String = B58_BTC): ByteArray {
        var v = BigInteger.ZERO
        val base = BigInteger.valueOf(58)
        for (ch in s) {
            val idx = alphabet.indexOf(ch)
            require(idx >= 0) { "bad base58 char" }
            v = v.multiply(base).add(BigInteger.valueOf(idx.toLong()))
        }
        val raw = if (v == BigInteger.ZERO) ByteArray(0) else v.toByteArray().let {
            if (it.isNotEmpty() && it[0].toInt() == 0) it.copyOfRange(1, it.size) else it
        }
        var zeros = 0
        while (zeros < s.length && s[zeros] == alphabet[0]) zeros++
        return concat(ByteArray(zeros), raw)
    }

    fun b58CheckEncode(payload: ByteArray, alphabet: String = B58_BTC): String {
        val chk = sha256d(payload).copyOfRange(0, 4)
        return base58Encode(concat(payload, chk), alphabet)
    }

    fun b58CheckDecode(s: String, alphabet: String = B58_BTC): ByteArray {
        val b = base58Decode(s, alphabet)
        require(b.size > 4) { "bad base58check" }
        val payload = b.copyOfRange(0, b.size - 4)
        val chk = sha256d(payload).copyOfRange(0, 4)
        require(ctEquals(chk, b.copyOfRange(b.size - 4, b.size))) { "bad address checksum" }
        return payload
    }

    private val CN_ENC_SIZES = intArrayOf(0, 2, 3, 5, 6, 7, 9, 10, 11)

    fun cnBase58Encode(data: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        val base = BigInteger.valueOf(58)
        while (i < data.size) {
            val sz = minOf(8, data.size - i)
            var n = beToBig(data.copyOfRange(i, i + sz))
            val len = CN_ENC_SIZES[sz]
            val buf = CharArray(len)
            for (k in len - 1 downTo 0) {
                val dr = n.divideAndRemainder(base)
                buf[k] = B58_BTC[dr[1].toInt()]
                n = dr[0]
            }
            sb.append(buf)
            i += 8
        }
        return sb.toString()
    }

    fun cnBase58Decode(s: String): ByteArray? {
        val out = ByteArrayOutputStream()
        var i = 0
        val base = BigInteger.valueOf(58)
        while (i < s.length) {
            val end = minOf(i + 11, s.length)
            val blk = s.substring(i, end)
            val sz = CN_ENC_SIZES.indexOf(blk.length)
            if (sz < 0) return null
            var n = BigInteger.ZERO
            for (ch in blk) {
                val v = B58_BTC.indexOf(ch)
                if (v < 0) return null
                n = n.multiply(base).add(BigInteger.valueOf(v.toLong()))
            }
            val tmp = ByteArray(sz)
            for (k in sz - 1 downTo 0) {
                tmp[k] = n.and(BigInteger.valueOf(255)).toByte()
                n = n.shiftRight(8)
            }
            if (n != BigInteger.ZERO) return null
            out.write(tmp)
            i += 11
        }
        return out.toByteArray()
    }

    // ---- Bech32 / Bech32m ----
    private val BECH32_GEN = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    private fun bech32Polymod(values: IntArray): Int {
        var chk = 1
        for (v in values) {
            val top = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor v
            for (j in 0 until 5) {
                if (((top ushr j) and 1) != 0) chk = chk xor BECH32_GEN[j]
            }
        }
        return chk
    }

    private fun bech32HrpExpand(hrp: String): IntArray {
        val out = IntArray(hrp.length * 2 + 1)
        for (i in hrp.indices) {
            val c = hrp[i].code
            out[i] = c ushr 5
            out[hrp.length + 1 + i] = c and 31
        }
        return out
    }

    fun convertBits(data: IntArray, fromBits: Int, toBits: Int, pad: Boolean): IntArray? {
        var acc = 0
        var bits = 0
        val maxv = (1 shl toBits) - 1
        val out = ArrayList<Int>()
        for (v in data) {
            if (v < 0 || (v ushr fromBits) != 0) return null
            acc = (acc shl fromBits) or v
            bits += fromBits
            while (bits >= toBits) {
                bits -= toBits
                out.add((acc ushr bits) and maxv)
            }
        }
        if (pad) {
            if (bits > 0) out.add((acc shl (toBits - bits)) and maxv)
        } else if (bits >= fromBits || ((acc shl (toBits - bits)) and maxv) != 0) {
            return null
        }
        return out.toIntArray()
    }

    fun bech32Encode(hrp: String, data5: IntArray, bech32m: Boolean = false): String {
        val const = if (bech32m) 0x2bc830a3 else 1
        val hrpEx = bech32HrpExpand(hrp)
        val combined = IntArray(hrpEx.size + data5.size + 6)
        System.arraycopy(hrpEx, 0, combined, 0, hrpEx.size)
        System.arraycopy(data5, 0, combined, hrpEx.size, data5.size)
        val pm = bech32Polymod(combined) xor const
        val sb = StringBuilder(hrp.length + 1 + data5.size + 6)
        sb.append(hrp).append('1')
        for (d in data5) sb.append(BECH32_CHARSET[d])
        for (j in 0 until 6) sb.append(BECH32_CHARSET[(pm ushr (5 * (5 - j))) and 31])
        return sb.toString()
    }

    fun bech32EncodeBytes(hrp: String, bytes: ByteArray, bech32m: Boolean = false): String {
        val ints = IntArray(bytes.size) { bytes[it].toInt() and 0xff }
        val data5 = convertBits(ints, 8, 5, true)!!
        return bech32Encode(hrp, data5, bech32m)
    }

    data class Bech32Decoded(val hrp: String, val data5: IntArray, val isBech32m: Boolean) {
        fun toBytes(): ByteArray? {
            val ints = convertBits(data5, 5, 8, false) ?: return null
            return ByteArray(ints.size) { ints[it].toByte() }
        }
    }

    fun bech32Decode(str: String): Bech32Decoded? {
        if (str != str.lowercase() && str != str.uppercase()) return null
        val a = str.lowercase()
        val pos = a.lastIndexOf('1')
        if (pos < 1 || pos + 7 > a.length) return null
        val hrp = a.substring(0, pos)
        val data = IntArray(a.length - pos - 1)
        for (i in data.indices) {
            val v = BECH32_CHARSET.indexOf(a[pos + 1 + i])
            if (v < 0) return null
            data[i] = v
        }
        val hrpEx = bech32HrpExpand(hrp)
        val combined = IntArray(hrpEx.size + data.size)
        System.arraycopy(hrpEx, 0, combined, 0, hrpEx.size)
        System.arraycopy(data, 0, combined, hrpEx.size, data.size)
        val pm = bech32Polymod(combined)
        if (pm != 1 && pm != 0x2bc830a3) return null
        return Bech32Decoded(hrp, data.copyOfRange(0, data.size - 6), pm == 0x2bc830a3)
    }

    fun segwitEncode(hrp: String, ver: Int, prog: ByteArray): String {
        val ints = IntArray(prog.size) { prog[it].toInt() and 0xff }
        val conv = convertBits(ints, 8, 5, true)!!
        val data5 = IntArray(1 + conv.size)
        data5[0] = ver
        System.arraycopy(conv, 0, data5, 1, conv.size)
        return bech32Encode(hrp, data5, bech32m = ver != 0)
    }

    data class SegwitDecoded(val hrp: String, val ver: Int, val prog: ByteArray)

    fun segwitDecode(str: String): SegwitDecoded? {
        val dec = bech32Decode(str) ?: return null
        if (dec.data5.isEmpty()) return null
        val ver = dec.data5[0]
        if (ver > 16) return null
        if (ver == 0 && dec.isBech32m) return null
        if (ver > 0 && !dec.isBech32m) return null
        val conv = convertBits(dec.data5.copyOfRange(1, dec.data5.size), 5, 8, false) ?: return null
        val prog = ByteArray(conv.size) { conv[it].toByte() }
        if (prog.size < 2 || prog.size > 40) return null
        if (ver == 0 && prog.size != 20 && prog.size != 32) return null
        return SegwitDecoded(dec.hrp, ver, prog)
    }

    // ---- Base32 (RFC 4648 lowercase no-pad for ICP) ----
    fun base32EncodeLower(data: ByteArray): String {
        val sb = StringBuilder()
        var bits = 0
        var v = 0
        for (b in data) {
            v = (v shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                sb.append(BASE32_LC[(v ushr bits) and 31])
            }
        }
        if (bits > 0) sb.append(BASE32_LC[(v shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun base32DecodeLower(s: String): ByteArray {
        val out = ByteArrayOutputStream()
        var bits = 0
        var v = 0
        for (ch in s.lowercase()) {
            val idx = BASE32_LC.indexOf(ch)
            require(idx >= 0) { "Bad base32 char" }
            v = ((v shl 5) or idx) and 0xffff
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((v ushr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }

    // ---- ULEB128 / SLEB128 / Protobuf / VarInt ----
    fun uleb(value: BigInteger): ByteArray {
        var n = value
        val out = ByteArrayOutputStream()
        do {
            var b = n.and(BigInteger.valueOf(0x7f)).toInt()
            n = n.shiftRight(7)
            if (n > BigInteger.ZERO) b = b or 0x80
            out.write(b)
        } while (n > BigInteger.ZERO)
        return out.toByteArray()
    }

    fun uleb(n: Long): ByteArray = uleb(BigInteger.valueOf(n))
    fun uleb(n: Int): ByteArray = uleb(BigInteger.valueOf(n.toLong()))

    fun sleb(value: BigInteger): ByteArray {
        var n = value
        val out = ByteArrayOutputStream()
        while (true) {
            val b = n.and(BigInteger.valueOf(0x7f)).toInt()
            n = n.shiftRight(7)
            if ((n == BigInteger.ZERO && (b and 0x40) == 0) || (n == BigInteger.valueOf(-1) && (b and 0x40) != 0)) {
                out.write(b)
                break
            }
            out.write(b or 0x80)
        }
        return out.toByteArray()
    }

    fun sleb(n: Long): ByteArray = sleb(BigInteger.valueOf(n))

    fun btcVarInt(n: Long): ByteArray = when {
        n < 0xfdL -> byteArrayOf(n.toByte())
        n <= 0xffffL -> concat(byteArrayOf(0xfd.toByte()), leBytes(n, 2))
        else -> concat(byteArrayOf(0xfe.toByte()), leBytes(n, 4))
    }

    fun pbVar(v: BigInteger): ByteArray = uleb(v)
    fun pbVar(v: Long): ByteArray = uleb(v)
    fun pbKey(field: Int, wire: Int): ByteArray = pbVar(((field shl 3) or wire).toLong())
    fun pbInt(field: Int, v: BigInteger): ByteArray = concat(pbKey(field, 0), pbVar(v))
    fun pbInt(field: Int, v: Long): ByteArray = concat(pbKey(field, 0), pbVar(v))
    fun pbBytes(field: Int, b: ByteArray): ByteArray = concat(pbKey(field, 2), pbVar(b.size.toLong()), b)

    // ---- RLP (Ethereum) ----
    fun rlpEncode(item: Any): ByteArray = when (item) {
        is ByteArray -> {
            if (item.size == 1 && (item[0].toInt() and 0xff) < 0x80) item
            else if (item.size < 56) concat(byteArrayOf((0x80 + item.size).toByte()), item)
            else {
                val lb = minimalBe(BigInteger.valueOf(item.size.toLong()))
                concat(byteArrayOf((0xb7 + lb.size).toByte()), lb, item)
            }
        }
        is List<*> -> {
            val payload = concatList(item.map { rlpEncode(it!!) })
            if (payload.size < 56) concat(byteArrayOf((0xc0 + payload.size).toByte()), payload)
            else {
                val lb = minimalBe(BigInteger.valueOf(payload.size.toLong()))
                concat(byteArrayOf((0xf7 + lb.size).toByte()), lb, payload)
            }
        }
        else -> throw IllegalArgumentException("Unsupported RLP type: ${item::class.java}")
    }

    fun minimalBe(n: BigInteger): ByteArray {
        if (n == BigInteger.ZERO) return ByteArray(0)
        val raw = n.toByteArray()
        return if (raw.isNotEmpty() && raw[0].toInt() == 0) raw.copyOfRange(1, raw.size) else raw
    }

    // ---- CBOR Encoder / Decoder ----
    fun cborHead(mt: Int, n: BigInteger): ByteArray {
        val m = mt shl 5
        return when {
            n < BigInteger.valueOf(24) -> byteArrayOf((m or n.toInt()).toByte())
            n < BigInteger.valueOf(256) -> byteArrayOf((m or 24).toByte(), n.toByte())
            n < BigInteger.valueOf(65536) -> concat(byteArrayOf((m or 25).toByte()), beBytes(n, 2))
            n < BigInteger.valueOf(4294967296L) -> concat(byteArrayOf((m or 26).toByte()), beBytes(n, 4))
            else -> concat(byteArrayOf((m or 27).toByte()), beBytes(n, 8))
        }
    }

    fun cborUint(n: BigInteger): ByteArray = cborHead(0, n)
    fun cborUint(n: Long): ByteArray = cborHead(0, BigInteger.valueOf(n))
    fun cborInt(n: BigInteger): ByteArray = if (n >= BigInteger.ZERO) cborHead(0, n) else cborHead(1, BigInteger.valueOf(-1).subtract(n))
    fun cborInt(n: Long): ByteArray = cborInt(BigInteger.valueOf(n))
    fun cborBytes(b: ByteArray): ByteArray = concat(cborHead(2, BigInteger.valueOf(b.size.toLong())), b)
    fun cborText(s: String): ByteArray {
        val b = utf8(s)
        return concat(cborHead(3, BigInteger.valueOf(b.size.toLong())), b)
    }
    fun cborArray(items: List<ByteArray>): ByteArray =
        concat(cborHead(4, BigInteger.valueOf(items.size.toLong())), concatList(items))
    fun cborMap(entries: List<Pair<ByteArray, ByteArray>>): ByteArray {
        val parts = ArrayList<ByteArray>(1 + entries.size * 2)
        parts.add(cborHead(5, BigInteger.valueOf(entries.size.toLong())))
        for ((k, v) in entries) {
            parts.add(k)
            parts.add(v)
        }
        return concatList(parts)
    }

    sealed class CborItem(val start: Int, val end: Int) {
        class Uint(val v: BigInteger, s: Int, e: Int) : CborItem(s, e)
        class Nint(val v: BigInteger, s: Int, e: Int) : CborItem(s, e)
        class Bytes(val v: ByteArray, s: Int, e: Int) : CborItem(s, e)
        class Text(val v: String, s: Int, e: Int) : CborItem(s, e)
        class Arr(val v: List<CborItem>, s: Int, e: Int) : CborItem(s, e)
        class Map(val v: List<Pair<CborItem, CborItem>>, s: Int, e: Int) : CborItem(s, e)
        class Tag(val tag: BigInteger, val inner: CborItem, s: Int, e: Int) : CborItem(s, e)
        class Bool(val v: Boolean, s: Int, e: Int) : CborItem(s, e)
        class Null(s: Int, e: Int) : CborItem(s, e)
        class Simple(val v: Int, s: Int, e: Int) : CborItem(s, e)
    }

    fun cborDecode(u: ByteArray, start: Int = 0): CborItem {
        var o = start
        require(o < u.size) { "Short CBOR" }
        val ib = u[o++].toInt() and 0xff
        val mt = ib ushr 5
        val ai = ib and 31
        fun readLen(): BigInteger = when {
            ai < 24 -> BigInteger.valueOf(ai.toLong())
            ai == 24 -> BigInteger.valueOf((u[o++].toInt() and 0xff).toLong())
            ai in 25..27 -> {
                val k = when (ai) { 25 -> 2; 26 -> 4; else -> 8 }
                require(o + k <= u.size) { "Short CBOR" }
                var v = BigInteger.ZERO
                for (i in 0 until k) v = v.shiftLeft(8).or(BigInteger.valueOf((u[o++].toInt() and 0xff).toLong()))
                v
            }
            else -> throw IllegalArgumentException("Bad CBOR ai=$ai")
        }
        return when (mt) {
            0 -> CborItem.Uint(readLen(), start, o)
            1 -> CborItem.Nint(BigInteger.valueOf(-1).subtract(readLen()), start, o)
            2, 3 -> {
                if (ai == 31) {
                    val out = ByteArrayOutputStream()
                    while ((u[o].toInt() and 0xff) != 0xff) {
                        val c = cborDecode(u, o)
                        when (c) {
                            is CborItem.Bytes -> out.write(c.v)
                            is CborItem.Text -> out.write(utf8(c.v))
                            else -> throw IllegalArgumentException("Bad indefinite CBOR")
                        }
                        o = c.end
                    }
                    o++
                    val bytes = out.toByteArray()
                    if (mt == 2) CborItem.Bytes(bytes, start, o) else CborItem.Text(fromUtf8(bytes), start, o)
                } else {
                    val n = readLen().toInt()
                    require(o + n <= u.size) { "Short CBOR" }
                    val by = u.copyOfRange(o, o + n)
                    o += n
                    if (mt == 2) CborItem.Bytes(by, start, o) else CborItem.Text(fromUtf8(by), start, o)
                }
            }
            4 -> {
                val arr = ArrayList<CborItem>()
                if (ai == 31) {
                    while ((u[o].toInt() and 0xff) != 0xff) {
                        val it = cborDecode(u, o)
                        arr.add(it)
                        o = it.end
                    }
                    o++
                } else {
                    val n = readLen().toInt()
                    for (i in 0 until n) {
                        val it = cborDecode(u, o)
                        arr.add(it)
                        o = it.end
                    }
                }
                CborItem.Arr(arr, start, o)
            }
            5 -> {
                val mp = ArrayList<Pair<CborItem, CborItem>>()
                if (ai == 31) {
                    while ((u[o].toInt() and 0xff) != 0xff) {
                        val k = cborDecode(u, o)
                        val v = cborDecode(u, k.end)
                        mp.add(k to v)
                        o = v.end
                    }
                    o++
                } else {
                    val n = readLen().toInt()
                    for (i in 0 until n) {
                        val k = cborDecode(u, o)
                        val v = cborDecode(u, k.end)
                        mp.add(k to v)
                        o = v.end
                    }
                }
                CborItem.Map(mp, start, o)
            }
            6 -> {
                val tg = readLen()
                val inner = cborDecode(u, o)
                CborItem.Tag(tg, inner, start, inner.end)
            }
            else -> when (ai) {
                20 -> CborItem.Bool(false, start, o)
                21 -> CborItem.Bool(true, start, o)
                22, 23 -> CborItem.Null(start, o)
                25 -> CborItem.Simple(0, start, o + 2)
                26 -> CborItem.Simple(0, start, o + 4)
                27 -> CborItem.Simple(0, start, o + 8)
                else -> CborItem.Simple(ai, start, o)
            }
        }
    }

    // ---- secp256k1 (BouncyCastle) ----
    private val SECP_PARAMS = SECNamedCurves.getByName("secp256k1")
    val SECP_DOMAIN = ECDomainParameters(SECP_PARAMS.curve, SECP_PARAMS.g, SECP_PARAMS.n, SECP_PARAMS.h)
    val SECP_N: BigInteger = SECP_PARAMS.n
    val SECP_HALF_N: BigInteger = SECP_N.shiftRight(1)

    fun secpPub(priv32: ByteArray, compressed: Boolean): ByteArray {
        val d = beToBig(priv32)
        val q = SECP_PARAMS.g.multiply(d).normalize()
        return q.getEncoded(compressed)
    }

    fun secpPubPoint(priv32: ByteArray): ECPoint = SECP_PARAMS.g.multiply(beToBig(priv32)).normalize()

    fun secpTaprootKey(pc33: ByteArray): ByteArray {
        val x = pc33.copyOfRange(1, 33)
        val tag = sha256(utf8("TapTweak"))
        val t = beToBig(sha256(concat(tag, tag, x)))
        require(t < SECP_N) { "taproot tweak out of range" }
        val liftEven = SECP_PARAMS.curve.decodePoint(concat(byteArrayOf(2), x))
        val tweaked = liftEven.add(SECP_PARAMS.g.multiply(t)).normalize()
        return tweaked.getEncoded(true).copyOfRange(1, 33)
    }

    data class EcSig(val r: ByteArray, val s: ByteArray, val v: Int)

    fun secpSign(priv32: ByteArray, digest32: ByteArray): EcSig {
        val d = beToBig(priv32)
        val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(d, SECP_DOMAIN))
        val sig = signer.generateSignature(digest32)
        val r = sig[0]
        var s = sig[1]
        if (s > SECP_HALF_N) s = SECP_N.subtract(s)
        val expectedPub = SECP_PARAMS.g.multiply(d).normalize().getEncoded(true)
        var recId = -1
        for (i in 0..3) {
            val rec = recoverSecpPubKey(i, r, s, digest32)
            if (rec != null && ctEquals(rec.getEncoded(true), expectedPub)) {
                recId = i
                break
            }
        }
        require(recId >= 0) { "Failed to compute recovery id" }
        return EcSig(beBytes(r, 32), beBytes(s, 32), recId)
    }

    private fun recoverSecpPubKey(recId: Int, r: BigInteger, s: BigInteger, msgHash: ByteArray): ECPoint? {
        val n = SECP_N
        val i = BigInteger.valueOf((recId / 2).toLong())
        val x = r.add(i.multiply(n))
        val prime = SECP_PARAMS.curve.field.characteristic
        if (x >= prime) return null
        val comp = ByteArray(33)
        comp[0] = if ((recId and 1) == 1) 3 else 2
        val xb = beBytes(x, 32)
        System.arraycopy(xb, 0, comp, 1, 32)
        val R = try { SECP_PARAMS.curve.decodePoint(comp) } catch (_: Exception) { return null }
        if (!R.multiply(n).isInfinity) return null
        val e = beToBig(msgHash)
        val eInv = BigInteger.ZERO.subtract(e).mod(n)
        val rInv = r.modInverse(n)
        val srInv = rInv.multiply(s).mod(n)
        val eInvrInv = rInv.multiply(eInv).mod(n)
        val q = R.multiply(srInv).add(SECP_PARAMS.g.multiply(eInvrInv)).normalize()
        return if (q.isInfinity) null else q
    }

    fun derSig(r: ByteArray, s: ByteArray): ByteArray {
        fun encInt(x: ByteArray): ByteArray {
            var i = 0
            while (i < x.size - 1 && x[i].toInt() == 0) i++
            var slice = x.copyOfRange(i, x.size)
            if ((slice[0].toInt() and 0x80) != 0) slice = concat(byteArrayOf(0), slice)
            return concat(byteArrayOf(2, slice.size.toByte()), slice)
        }
        val body = concat(encInt(r), encInt(s))
        return concat(byteArrayOf(0x30, body.size.toByte()), body)
    }

    // ---- P-256 (secp256r1) for Passkeys ----
    private val P256_PARAMS = SECNamedCurves.getByName("secp256r1")
    val P256_DOMAIN = ECDomainParameters(P256_PARAMS.curve, P256_PARAMS.g, P256_PARAMS.n, P256_PARAMS.h)
    val P256_N: BigInteger = P256_PARAMS.n
    val P256_HALF_N: BigInteger = P256_N.shiftRight(1)

    data class P256Pub(val x: ByteArray, val y: ByteArray)

    fun p256Pub(d: BigInteger): P256Pub {
        val q = P256_PARAMS.g.multiply(d).normalize()
        return P256Pub(
            beBytes(q.affineXCoord.toBigInteger(), 32),
            beBytes(q.affineYCoord.toBigInteger(), 32)
        )
    }

    fun p256SignDer(d: BigInteger, hash32: ByteArray): ByteArray {
        val signer = ECDSASigner(HMacDSAKCalculator(SHA256Digest()))
        signer.init(true, ECPrivateKeyParameters(d, P256_DOMAIN))
        val sig = signer.generateSignature(hash32)
        val r = sig[0]
        var s = sig[1]
        if (s > P256_HALF_N) s = P256_N.subtract(s)
        return derSig(beBytes(r, 32), beBytes(s, 32))
    }

    // ---- Ed25519 / Edwards25519 (extended coordinates for Monero, Cardano BIP32-Ed25519, SOL/SUI/NEAR/TON) ----
    val ED_P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    val ED_L: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    val ED_D: BigInteger = BigInteger("37095705934669439343138083508754565189542113879843219016388785533085940283555")
    private val ED_D2: BigInteger = ED_D.shiftLeft(1).mod(ED_P)
    val ED_GX: BigInteger = BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202")
    val ED_GY: BigInteger = BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960")

    data class EdPoint(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    val ED_ZERO = EdPoint(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    val ED_BASE = EdPoint(ED_GX, ED_GY, BigInteger.ONE, ED_GX.multiply(ED_GY).mod(ED_P))

    private val ED_BASE_TABLE: Array<Array<EdPoint>> by lazy {
        var base = ED_BASE
        Array(64) {
            val row = ArrayList<EdPoint>(16)
            row.add(ED_ZERO)
            row.add(base)
            for (d in 2 until 16) row.add(edAdd(row[d - 1], base))
            for (k in 0 until 4) base = edDbl(base)
            row.toTypedArray()
        }
    }

    fun edAdd(p: EdPoint, q: EdPoint): EdPoint {
        val a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(ED_P)
        val b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(ED_P)
        val c = p.t.multiply(ED_D2).mod(ED_P).multiply(q.t).mod(ED_P)
        val d = p.z.shiftLeft(1).multiply(q.z).mod(ED_P)
        val e = b.subtract(a).mod(ED_P)
        val f = d.subtract(c).mod(ED_P)
        val g = d.add(c).mod(ED_P)
        val h = b.add(a).mod(ED_P)
        return EdPoint(e.multiply(f).mod(ED_P), g.multiply(h).mod(ED_P), f.multiply(g).mod(ED_P), e.multiply(h).mod(ED_P))
    }

    fun edDbl(p: EdPoint): EdPoint {
        val a = p.x.multiply(p.x).mod(ED_P)
        val b = p.y.multiply(p.y).mod(ED_P)
        val c = p.z.multiply(p.z).shiftLeft(1).mod(ED_P)
        val d = ED_P.subtract(a)
        val s = p.x.add(p.y)
        val e = s.multiply(s).subtract(a).subtract(b).mod(ED_P)
        val g = d.add(b).mod(ED_P)
        val f = g.subtract(c).mod(ED_P)
        val h = d.subtract(b).mod(ED_P)
        return EdPoint(e.multiply(f).mod(ED_P), g.multiply(h).mod(ED_P), f.multiply(g).mod(ED_P), e.multiply(h).mod(ED_P))
    }

    fun edMulG(scalar: BigInteger): EdPoint {
        var k = scalar.mod(ED_L)
        var acc = ED_ZERO
        var w = 0
        while (w < 64 && k > BigInteger.ZERO) {
            val d = k.and(BigInteger.valueOf(15)).toInt()
            if (d != 0) acc = edAdd(acc, ED_BASE_TABLE[w][d])
            k = k.shiftRight(4)
            w++
        }
        return acc
    }

    fun edEncode(p: EdPoint): ByteArray {
        val zi = p.z.modInverse(ED_P)
        val x = p.x.multiply(zi).mod(ED_P)
        val y = p.y.multiply(zi).mod(ED_P)
        val out = leBytes(y, 32)
        if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    fun edPub(seed32: ByteArray): ByteArray {
        val h = sha512(seed32)
        val a = h.copyOfRange(0, 32)
        a[0] = (a[0].toInt() and 248).toByte()
        a[31] = (a[31].toInt() and 127).toByte()
        a[31] = (a[31].toInt() or 64).toByte()
        return edEncode(edMulG(leToBig(a)))
    }

    data class EdSig(val sig: ByteArray, val pub: ByteArray)

    fun edSign(seed32: ByteArray, msg: ByteArray): EdSig {
        val h = sha512(seed32)
        val a = h.copyOfRange(0, 32)
        a[0] = (a[0].toInt() and 248).toByte()
        a[31] = (a[31].toInt() and 127).toByte()
        a[31] = (a[31].toInt() or 64).toByte()
        val s = leToBig(a)
        val pubA = edEncode(edMulG(s))
        val r = leToBig(sha512(concat(h.copyOfRange(32, 64), msg))).mod(ED_L)
        val bigR = edEncode(edMulG(r))
        val k = leToBig(sha512(concat(bigR, pubA, msg))).mod(ED_L)
        val sigS = leBytes(r.add(k.multiply(s)).mod(ED_L), 32)
        return EdSig(concat(bigR, sigS), pubA)
    }

    /** BIP32-Ed25519 extended key signing (Cardano CIP-1852). */
    fun edSignX(kl32: ByteArray, kr32: ByteArray, msg: ByteArray): EdSig {
        val s = leToBig(kl32)
        val pubA = edEncode(edMulG(s))
        val r = leToBig(sha512(concat(kr32, msg))).mod(ED_L)
        val bigR = edEncode(edMulG(r))
        val k = leToBig(sha512(concat(bigR, pubA, msg))).mod(ED_L)
        val sigS = leBytes(r.add(k.multiply(s)).mod(ED_L), 32)
        return EdSig(concat(bigR, sigS), pubA)
    }

    /** Checks if 32 bytes decode to a point on Ed25519 (used for Solana PDA off-curve check). */
    fun edIsOnCurve(bytes32: ByteArray): Boolean {
        if (bytes32.size != 32) return false
        val copy = bytes32.copyOf()
        val signBit = (copy[31].toInt() ushr 7) and 1
        copy[31] = (copy[31].toInt() and 0x7f).toByte()
        val y = leToBig(copy)
        if (y >= ED_P) return false
        val y2 = y.multiply(y).mod(ED_P)
        val u = y2.subtract(BigInteger.ONE).mod(ED_P)
        val v = ED_D.multiply(y2).add(BigInteger.ONE).mod(ED_P)
        if (v == BigInteger.ZERO) return false
        val vInv = v.modInverse(ED_P)
        val x2 = u.multiply(vInv).mod(ED_P)
        if (x2 == BigInteger.ZERO) return signBit == 0
        // Candidate square root: x = x2^((p+3)/8) mod p
        val exp = ED_P.add(BigInteger.valueOf(3)).shiftRight(3)
        var x = x2.modPow(exp, ED_P)
        if (x.multiply(x).mod(ED_P) != x2) {
            val sqrtM1 = BigInteger.valueOf(2).modPow(ED_P.subtract(BigInteger.ONE).shiftRight(2), ED_P)
            x = x.multiply(sqrtM1).mod(ED_P)
            if (x.multiply(x).mod(ED_P) != x2) return false
        }
        return true
    }

    /** EIP-55 mixed-case Ethereum address checksum. */
    fun eip55Address(addr20: ByteArray): String {
        val h = hex(addr20).lowercase()
        val hash = hex(keccak256(utf8(h)))
        val sb = StringBuilder(42)
        sb.append("0x")
        for (i in 0 until 40) {
            val ch = h[i]
            val nib = Character.digit(hash[i], 16)
            sb.append(if (ch in 'a'..'f' && nib >= 8) ch.uppercaseChar() else ch)
        }
        return sb.toString()
    }

    // ---- Compatibility helper aliases used across chain modules ----
    const val RIPPLE_ALPHABET = B58_XRP

    fun base64Encode(data: ByteArray): String = b64Encode(data, url = false, pad = true)
    fun base64Decode(input: String): ByteArray = b64Decode(input)
    fun base64UrlEncode(data: ByteArray): String = b64uEncode(data)
    fun base64UrlDecode(input: String): ByteArray = b64Decode(input)

    fun doubleSha256(data: ByteArray): ByteArray = sha256d(data)
    fun b58Decode(s: String, alphabet: String = B58_BTC): ByteArray = base58Decode(s, alphabet)
    fun base32Decode(s: String): ByteArray = base32DecodeLower(s)

    fun intToBe(n: Int): ByteArray = beBytes(n.toLong() and 0xffffffffL, 4)
    fun intToLe(n: Int): ByteArray = leBytes(n.toLong() and 0xffffffffL, 4)
    fun longToBe(n: Long): ByteArray = beBytes(n, 8)
    fun longToLe(n: Long): ByteArray = leBytes(n, 8)
    fun bigIntToBe(n: BigInteger, len: Int): ByteArray = beBytes(n, len)
    fun bigIntToLe(n: BigInteger, len: Int): ByteArray = leBytes(n, len)

    fun cborHead(mt: Int, n: Long): ByteArray = cborHead(mt, BigInteger.valueOf(n))
    fun cborHead(mt: Int, n: Int): ByteArray = cborHead(mt, BigInteger.valueOf(n.toLong()))

    fun secp256k1PubCompressed(priv32: ByteArray): ByteArray = secpPub(priv32, true)
    fun secp256k1PubUncompressed(priv32: ByteArray): ByteArray = secpPub(priv32, false)
    fun secp256k1Sign(priv32: ByteArray, digest32: ByteArray): EcSig = secpSign(priv32, digest32)
    fun derEncode(r: ByteArray, s: ByteArray): ByteArray = derSig(r, s)

    fun ed25519Pub(seed32: ByteArray): ByteArray = edPub(seed32)
    fun ed25519PublicKey(seed32: ByteArray): ByteArray = edPub(seed32)
    fun ed25519Sign(seed32: ByteArray, msg: ByteArray): ByteArray = edSign(seed32, msg).sig
}
