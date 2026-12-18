package app.kwallet.crypto

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.ceil

/**
 * Exact BC-UR (`ur:bytes/...`) animated QR codec (matching KwUR in web/index.html)
 * plus offline ZXing QR bitmap renderer.
 */
object KwUr {

    // =========================================================================
    // Bytewords minimal alphabet (exact 256 two-letter words from web/index.html KwUR)
    // =========================================================================

    private val MIN_TABLE: Array<String> = arrayOf(
        "ae","ad","ao","ax","aa","ah","am","at","ay","as","bk","bd","bn","bt","ba","bs",
        "be","by","bg","bw","bb","bz","cm","ch","cs","cf","cy","cw","ce","ca","ck","ct",
        "cx","cl","cp","cn","dk","da","ds","di","de","dt","dr","dn","dw","dp","dm","dl",
        "dy","eh","ey","eo","ee","ec","en","em","et","es","ft","fr","fn","fs","fm","fh",
        "fz","fp","fw","fx","fy","fe","fg","fl","fd","ga","ge","gr","gs","gt","gl","gw",
        "gd","gy","gm","gu","gh","go","hf","hg","hd","hk","ht","hp","hb","hh","hl","hy",
        "he","hn","hs","id","ia","ie","ih","iy","io","is","in","im","je","jz","jn","jt",
        "jl","jo","js","jp","jk","jy","kp","ko","kt","ks","kk","kn","kg","ke","ki","kb",
        "lb","la","ly","lf","ls","lr","lp","ln","lt","lo","ld","le","lu","lk","lg","mn",
        "my","mh","me","mo","mu","mw","md","mt","ms","mk","nl","ny","nd","ns","nt","nn",
        "ne","nb","oy","oe","ot","ox","on","ol","os","pd","pt","pk","py","ps","pm","pl",
        "pe","pf","pa","pr","qd","qz","re","rp","rl","ro","rh","rd","rk","rf","ry","rn",
        "rs","rt","se","sa","sr","ss","sk","sw","st","sp","so","sg","sb","sf","sn","to",
        "tk","ti","tt","td","te","ty","tl","tb","ts","tp","ta","tn","uy","uo","ut","ue",
        "ur","vt","vy","vo","vl","ve","vw","va","vd","vs","wl","wd","wm","wp","we","wy",
        "ws","wt","wn","wz","wf","wk","yk","yn","yl","ya","yt","zs","zo","zt","zc","ze","zm",
    )

    // =========================================================================
    // Zlib Deflate / Inflate (matches pako.deflate / pako.inflate in KwUR)
    // =========================================================================

    fun zlibDeflate(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size)
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    fun zlibInflate(input: ByteArray): ByteArray {
        val inflater = Inflater()
        inflater.setInput(input)
        val out = ByteArrayOutputStream(input.size * 2)
        val buf = ByteArray(1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else {
                out.write(buf, 0, n)
            }
        }
        inflater.end()
        return out.toByteArray()
    }

    // =========================================================================
    // Bytewords Minimal Encode / Decode with trailing 4-byte CRC32
    // =========================================================================

    private val MIN_MAP: Map<String, Int> by lazy {
        val m = HashMap<String, Int>(512)
        for (i in MIN_TABLE.indices) m[MIN_TABLE[i]] = i
        m
    }

    fun bytewordsMinimalEncode(payload: ByteArray): String {
        val crc = KwBytes.crc32(payload)
        val full = KwBytes.concat(payload, KwBytes.intToBe(crc.toInt()))
        val sb = StringBuilder(full.size * 2)
        for (b in full) sb.append(MIN_TABLE[b.toInt() and 0xff])
        return sb.toString()
    }

    fun bytewordsMinimalDecode(encoded: String): ByteArray {
        val s = encoded.lowercase()
        require(s.length >= 8 && s.length % 2 == 0) { "Bad bytewords length" }
        val full = ByteArray(s.length / 2)
        for (i in full.indices) {
            val pair = s.substring(i * 2, i * 2 + 2)
            val v = MIN_MAP[pair] ?: throw IllegalArgumentException("Unknown byteword: $pair")
            full[i] = v.toByte()
        }
        val payload = full.copyOfRange(0, full.size - 4)
        val gotCrc = ((full[full.size - 4].toLong() and 0xff) shl 24) or
            ((full[full.size - 3].toLong() and 0xff) shl 16) or
            ((full[full.size - 2].toLong() and 0xff) shl 8) or
            (full[full.size - 1].toLong() and 0xff)
        require(KwBytes.crc32(payload) == gotCrc) { "Bad bytewords checksum" }
        return payload
    }

    // =========================================================================
    // BC-UR Encoder & Decoder (single-part and multi-part Fountain codes)
    // =========================================================================

    private fun cborEncodeByteString(bytes: ByteArray): ByteArray = KwBytes.cborBytes(bytes)

    private fun cborDecodeByteString(cbor: ByteArray): ByteArray {
        require(cbor.isNotEmpty()) { "Empty CBOR" }
        val b0 = cbor[0].toInt() and 0xff
        require((b0 ushr 5) == 2) { "Expected CBOR byte string" }
        val ai = b0 and 0x1f
        val (len, off) = when {
            ai < 24 -> ai to 1
            ai == 24 -> (cbor[1].toInt() and 0xff) to 2
            ai == 25 -> (((cbor[1].toInt() and 0xff) shl 8) or (cbor[2].toInt() and 0xff)) to 3
            ai == 26 -> ((((cbor[1].toLong() and 0xff) shl 24) or ((cbor[2].toLong() and 0xff) shl 16) or ((cbor[3].toLong() and 0xff) shl 8) or (cbor[4].toLong() and 0xff)).toInt()) to 5
            else -> throw IllegalArgumentException("Unsupported CBOR byte string length")
        }
        return cbor.copyOfRange(off, off + len)
    }

    /** Xoshiro256** PRNG seeded from SHA-256(uint32be(seqNum) || uint32be(checksum)) per BCR-2020-005. */
    private class Xoshiro256(seedBytes: ByteArray) {
        private val s = LongArray(4)

        init {
            val h = KwBytes.sha256(seedBytes)
            for (i in 0 until 4) {
                var v = 0L
                for (j in 0 until 8) v = (v shl 8) or (h[i * 8 + j].toLong() and 0xff)
                s[i] = v
            }
        }

        private fun rotl(x: Long, k: Int): Long = (x shl k) or (x ushr (64 - k))

        fun nextLong(): Long {
            val result = rotl(s[1] * 5L, 7) * 9L
            val t = s[1] shl 17
            s[2] = s[2] xor s[0]
            s[3] = s[3] xor s[1]
            s[1] = s[1] xor s[2]
            s[0] = s[0] xor s[3]
            s[2] = s[2] xor t
            s[3] = rotl(s[3], 45)
            return result
        }

        fun nextDouble(): Double {
            // Match bc-ur: Number(nextLongUnsigned) / (2^64 - 1)
            val u = nextLong()
            val hi = ((u ushr 32) and 0xffffffffL).toDouble()
            val lo = (u and 0xffffffffL).toDouble()
            return (hi * 4294967296.0 + lo) / 18446744073709551615.0
        }

        fun nextInt(low: Int, high: Int): Int {
            val span = (high - low + 1).toDouble()
            return (nextDouble() * span).toInt() + low
        }
    }

    private fun chooseFragments(seqNum: Int, seqLen: Int, checksum: Long): Set<Int> {
        if (seqNum <= seqLen) return setOf(seqNum - 1)
        val seed = KwBytes.concat(KwBytes.intToBe(seqNum), KwBytes.intToBe(checksum.toInt()))
        val rng = Xoshiro256(seed)
        // RandomSampler degree distribution: weights = [1/1, 1/2, ..., 1/seqLen]
        val probs = DoubleArray(seqLen) { i -> 1.0 / (i + 1) }
        val sum = probs.sum()
        val p = DoubleArray(seqLen) { i -> probs[i] * seqLen / sum }
        val alias = IntArray(seqLen)
        val small = ArrayDeque<Int>()
        val large = ArrayDeque<Int>()
        for (i in seqLen - 1 downTo 0) {
            if (p[i] < 1.0) small.addLast(i) else large.addLast(i)
        }
        val probTable = DoubleArray(seqLen)
        while (small.isNotEmpty() && large.isNotEmpty()) {
            val s = small.removeLast()
            val l = large.removeLast()
            probTable[s] = p[s]
            alias[s] = l
            p[l] = (p[l] + p[s]) - 1.0
            if (p[l] < 1.0) small.addLast(l) else large.addLast(l)
        }
        while (large.isNotEmpty()) probTable[large.removeLast()] = 1.0
        while (small.isNotEmpty()) probTable[small.removeLast()] = 1.0

        val r1 = rng.nextDouble()
        val r2 = rng.nextDouble()
        val col = (r1 * seqLen).toInt().coerceIn(0, seqLen - 1)
        val degree = (if (r2 < probTable[col]) col else alias[col]) + 1

        val remaining = (0 until seqLen).toMutableList()
        val shuffled = mutableListOf<Int>()
        while (remaining.isNotEmpty()) {
            val idx = rng.nextInt(0, remaining.size - 1)
            shuffled.add(remaining.removeAt(idx))
        }
        return shuffled.take(degree).toSet()
    }

    class Encoder(jsonObj: JSONObject, maxFragmentLen: Int = 200, minFragmentLen: Int = 10) {
        private val cbor: ByteArray
        private val checksum: Long
        private val fragments: List<ByteArray>
        private var seqNum = 0

        val isSinglePart: Boolean get() = fragments.size == 1
        val seqLen: Int get() = fragments.size

        init {
            val compressed = zlibDeflate(jsonObj.toString().toByteArray(Charsets.UTF_8))
            cbor = cborEncodeByteString(compressed)
            checksum = KwBytes.crc32(cbor)
            val fragLen = findFragmentLength(cbor.size, minFragmentLen, maxFragmentLen)
            val count = ceil(cbor.size.toDouble() / fragLen).toInt().coerceAtLeast(1)
            fragments = (0 until count).map { i ->
                val out = ByteArray(fragLen)
                val start = i * fragLen
                val take = minOf(fragLen, cbor.size - start)
                if (take > 0) System.arraycopy(cbor, start, out, 0, take)
                out
            }
        }

        private fun findFragmentLength(msgLen: Int, minLen: Int, maxLen: Int): Int {
            val maxCount = maxOf(1, msgLen / minLen)
            var fragLen = 0
            for (count in 1..maxCount) {
                fragLen = ceil(msgLen.toDouble() / count).toInt()
                if (fragLen <= maxLen) break
            }
            return fragLen
        }

        fun nextPart(): String {
            if (isSinglePart) {
                return "ur:bytes/${bytewordsMinimalEncode(cbor)}".uppercase()
            }
            seqNum++
            val indices = chooseFragments(seqNum, fragments.size, checksum)
            val mixed = ByteArray(fragments[0].size)
            for (i in indices) {
                val f = fragments[i]
                for (b in mixed.indices) mixed[b] = (mixed[b].toInt() xor f[b].toInt()).toByte()
            }
            val partCbor = KwBytes.concat(
                KwBytes.cborHead(4, 5),
                KwBytes.cborUint(seqNum.toLong()),
                KwBytes.cborUint(fragments.size.toLong()),
                KwBytes.cborUint(cbor.size.toLong()),
                KwBytes.cborUint(checksum),
                KwBytes.cborBytes(mixed),
            )
            return "ur:bytes/$seqNum-${fragments.size}/${bytewordsMinimalEncode(partCbor)}".uppercase()
        }
    }

    class Decoder {
        private var expectedSeqLen = 0
        private var expectedMsgLen = 0
        private var expectedChecksum = 0L
        private val simpleParts = HashMap<Int, ByteArray>()
        private val mixedParts = LinkedHashMap<Set<Int>, ByteArray>()
        private var resultObj: JSONObject? = null

        data class StepResult(
            val done: Boolean = false,
            val value: JSONObject? = null,
            val progress: Double = 0.0,
            val err: String? = null,
        )

        fun receive(partStr: String): StepResult {
            return try {
                if (resultObj != null) return StepResult(done = true, value = resultObj, progress = 1.0)
                val clean = partStr.trim().lowercase()
                require(clean.startsWith("ur:bytes/")) { "Not a ur:bytes frame" }
                val rest = clean.removePrefix("ur:bytes/")
                val segs = rest.split('/')
                if (segs.size == 1) {
                    val cbor = bytewordsMinimalDecode(segs[0])
                    val raw = zlibInflate(cborDecodeByteString(cbor))
                    resultObj = JSONObject(String(raw, Charsets.UTF_8))
                    return StepResult(done = true, value = resultObj, progress = 1.0)
                }
                require(segs.size == 2) { "Bad ur:bytes frame" }
                val cborPart = bytewordsMinimalDecode(segs[1])
                val (seqNum, seqLen, msgLen, crc, data) = parseFountainPart(cborPart)
                if (expectedSeqLen == 0) {
                    expectedSeqLen = seqLen
                    expectedMsgLen = msgLen
                    expectedChecksum = crc
                } else {
                    require(seqLen == expectedSeqLen && msgLen == expectedMsgLen && crc == expectedChecksum) {
                        "Mismatched multi-part QR"
                    }
                }
                val idxs = chooseFragments(seqNum, seqLen, crc)
                processPart(idxs, data)
                if (simpleParts.size == expectedSeqLen) {
                    val assembled = ByteArrayOutputStream(expectedMsgLen)
                    for (i in 0 until expectedSeqLen) assembled.write(simpleParts[i]!!)
                    val fullCbor = assembled.toByteArray().copyOfRange(0, expectedMsgLen)
                    require(KwBytes.crc32(fullCbor) == expectedChecksum) { "Assembled QR checksum mismatch" }
                    val raw = zlibInflate(cborDecodeByteString(fullCbor))
                    resultObj = JSONObject(String(raw, Charsets.UTF_8))
                    return StepResult(done = true, value = resultObj, progress = 1.0)
                }
                val pct = if (expectedSeqLen > 0) simpleParts.size.toDouble() / expectedSeqLen else 0.0
                StepResult(done = false, progress = pct.coerceIn(0.0, 0.99))
            } catch (e: Exception) {
                StepResult(err = e.message ?: "Bad QR part")
            }
        }

        private fun processPart(indices: Set<Int>, data: ByteArray) {
            val queue = ArrayDeque<Pair<Set<Int>, ByteArray>>()
            queue.addLast(indices to data)
            while (queue.isNotEmpty()) {
                var (idxs, buf) = queue.removeFirst()
                val rem = idxs.toMutableSet()
                val cur = buf.copyOf()
                for (i in idxs) {
                    val known = simpleParts[i]
                    if (known != null) {
                        for (b in cur.indices) cur[b] = (cur[b].toInt() xor known[b].toInt()).toByte()
                        rem.remove(i)
                    }
                }
                if (rem.isEmpty()) continue
                if (rem.size == 1) {
                    val idx = rem.first()
                    if (!simpleParts.containsKey(idx)) {
                        simpleParts[idx] = cur
                        val iter = mixedParts.entries.iterator()
                        while (iter.hasNext()) {
                            val e = iter.next()
                            if (e.key.contains(idx)) {
                                iter.remove()
                                queue.addLast(e.key to e.value)
                            }
                        }
                    }
                } else {
                    mixedParts[rem] = cur
                }
            }
        }

        private data class FountainPart(val seqNum: Int, val seqLen: Int, val msgLen: Int, val crc: Long, val data: ByteArray)

        private fun parseFountainPart(cbor: ByteArray): FountainPart {
            var pos = 0
            fun readHead(): Pair<Int, Long> {
                val b0 = cbor[pos++].toInt() and 0xff
                val mt = b0 ushr 5
                val ai = b0 and 0x1f
                val v: Long = when {
                    ai < 24 -> ai.toLong()
                    ai == 24 -> (cbor[pos++].toInt() and 0xff).toLong()
                    ai == 25 -> {
                        val r = ((cbor[pos].toLong() and 0xff) shl 8) or (cbor[pos + 1].toLong() and 0xff)
                        pos += 2; r
                    }
                    ai == 26 -> {
                        val r = ((cbor[pos].toLong() and 0xff) shl 24) or ((cbor[pos + 1].toLong() and 0xff) shl 16) or
                            ((cbor[pos + 2].toLong() and 0xff) shl 8) or (cbor[pos + 3].toLong() and 0xff)
                        pos += 4; r
                    }
                    else -> throw IllegalArgumentException("Unsupported CBOR int")
                }
                return mt to v
            }
            val (arrMt, arrLen) = readHead()
            require(arrMt == 4 && arrLen == 5L) { "Bad fountain CBOR array" }
            val seqNum = readHead().second.toInt()
            val seqLen = readHead().second.toInt()
            val msgLen = readHead().second.toInt()
            val crc = readHead().second
            val (bMt, bLen) = readHead()
            require(bMt == 2) { "Bad fountain data bytes" }
            val data = cbor.copyOfRange(pos, pos + bLen.toInt())
            return FountainPart(seqNum, seqLen, msgLen, crc, data)
        }
    }

    // =========================================================================
    // Offline ZXing QR Bitmap Generator
    // =========================================================================

    fun makeQrBitmap(text: String, sizePx: Int = 512, ecc: ErrorCorrectionLevel = ErrorCorrectionLevel.M): Bitmap {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ecc,
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8",
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                pixels[rowOff + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }
}
