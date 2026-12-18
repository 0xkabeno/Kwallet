package app.kwallet.crypto

import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.text.Normalizer

/**
 * Exact 1:1 port of Kwallet's BIP39, Monero 25-word legacy (XmrMnemonic), Polyseed 16-word,
 * and seedId() functions.
 */
object KwSeeds {
    val BIP39_WORDS: List<String> by lazy { loadWordlist("/app/kwallet/bip39_english.txt", 2048) }
    val BIP39_INDEX: Map<String, Int> by lazy { BIP39_WORDS.withIndex().associate { it.value to it.index } }

    val XMR_WORDS: List<String> by lazy { loadWordlist("/app/kwallet/xmr_english.txt", 1626) }
    val XMR_INDEX: Map<String, Int> by lazy { XMR_WORDS.withIndex().associate { it.value to it.index } }

    private fun loadWordlist(resourcePath: String, expectedSize: Int): List<String> {
        val stream = KwSeeds::class.java.getResourceAsStream(resourcePath)
            ?: throw IllegalStateException("Missing wordlist resource: $resourcePath")
        val list = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { br ->
            br.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        }
        require(list.size == expectedSize) { "Expected $expectedSize words in $resourcePath, got ${list.size}" }
        return list
    }

    /** Exact port of JS seedId(m, pp) in web/index.html line 13201. */
    fun seedId(mnemonic: String?, passphrase: String? = ""): String {
        val norm = (mnemonic ?: "").trim().replace(Regex("\\s+"), " ")
        val str = norm + "\u0000" + (passphrase ?: "")
        var h1 = 0x811c9dc5.toInt()
        var h2 = 0x01000193
        for (i in str.indices) {
            val c = str[i].code
            h1 = (h1 xor c) * 16777619
            h2 = ((h2 xor c) * 2246822519L.toInt()) xor (h2 ushr 13)
        }
        val u1 = h1.toLong() and 0xffffffffL
        val u2 = h2.toLong() and 0xffffffffL
        return u1.toString(36) + u2.toString(36) + str.length.toString(36)
    }

    // ---- BIP39 ----
    fun generateBip39(wordCount: Int = 12): String {
        val entBits = when (wordCount) {
            12 -> 128
            15 -> 160
            18 -> 192
            21 -> 224
            24 -> 256
            else -> throw IllegalArgumentException("Bad BIP39 word count: $wordCount")
        }
        val ent = ByteArray(entBits / 8)
        KwBytes.RNG.nextBytes(ent)
        return entropyToBip39(ent)
    }

    fun entropyToBip39(entropy: ByteArray): String {
        require(entropy.size in setOf(16, 20, 24, 28, 32)) { "Invalid entropy length" }
        val hash = KwBytes.sha256(entropy)
        val csBits = entropy.size / 4
        val totalBits = entropy.size * 8 + csBits
        val wordCount = totalBits / 11
        val words = ArrayList<String>(wordCount)
        var bitPos = 0
        for (w in 0 until wordCount) {
            var idx = 0
            for (b in 0 until 11) {
                val p = bitPos++
                val byteVal = if (p < entropy.size * 8) {
                    entropy[p / 8].toInt() and 0xff
                } else {
                    val cp = p - entropy.size * 8
                    hash[cp / 8].toInt() and 0xff
                }
                val shift = 7 - (p % 8)
                idx = (idx shl 1) or ((byteVal ushr shift) and 1)
            }
            words.add(BIP39_WORDS[idx])
        }
        return words.joinToString(" ")
    }

    fun bip39ToEntropy(mnemonic: String): ByteArray {
        val ws = mnemonic.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        require(ws.size in setOf(12, 15, 18, 21, 24)) { "Invalid BIP39 word count" }
        val totalBits = ws.size * 11
        val csBits = totalBits / 33
        val entBits = totalBits - csBits
        val entBytes = entBits / 8
        val bits = BooleanArray(totalBits)
        for (i in ws.indices) {
            val idx = BIP39_INDEX[ws[i]] ?: throw IllegalArgumentException("Unknown BIP39 word: ${ws[i]}")
            for (b in 0 until 11) {
                bits[i * 11 + b] = ((idx ushr (10 - b)) and 1) == 1
            }
        }
        val ent = ByteArray(entBytes)
        for (i in 0 until entBytes) {
            var v = 0
            for (b in 0 until 8) {
                v = (v shl 1) or (if (bits[i * 8 + b]) 1 else 0)
            }
            ent[i] = v.toByte()
        }
        val hash = KwBytes.sha256(ent)
        for (b in 0 until csBits) {
            val expected = ((hash[b / 8].toInt() ushr (7 - (b % 8))) and 1) == 1
            require(bits[entBits + b] == expected) { "Invalid BIP39 checksum" }
        }
        return ent
    }

    fun validateBip39(mnemonic: String): Boolean = try {
        bip39ToEntropy(mnemonic)
        true
    } catch (_: Exception) {
        false
    }

    /** Given 11/14/17/20/23 BIP39 words, returns all valid checksum-completing last words. */
    fun validLastWords(prefixWords: List<String>): List<String> {
        val target = prefixWords.size + 1
        if (target !in setOf(12, 15, 18, 21, 24)) return emptyList()
        if (prefixWords.any { BIP39_INDEX[it.lowercase()] == null }) return emptyList()
        val prefix = prefixWords.joinToString(" ") { it.lowercase() }
        val out = ArrayList<String>()
        for (w in BIP39_WORDS) {
            if (validateBip39("$prefix $w")) out.add(w)
        }
        return out
    }

    fun bip39MnemonicToSeed(mnemonic: String, passphrase: String = ""): ByteArray {
        val mNorm = Normalizer.normalize(mnemonic.trim().replace(Regex("\\s+"), " "), Normalizer.Form.NFKD)
        val pNorm = Normalizer.normalize("mnemonic$passphrase", Normalizer.Form.NFKD)
        return KwBytes.pbkdf2Sha512(KwBytes.utf8(mNorm), KwBytes.utf8(pNorm), 2048, 64)
    }

    fun bip39MnemonicToSeedHex(mnemonic: String, passphrase: String = ""): String =
        KwBytes.hex(bip39MnemonicToSeed(mnemonic, passphrase))

    // ---- Monero 25-word Legacy (XmrMnemonic) ----
    private const val XMR_N = 1626L

    private fun xmrCrc32(s: String): Long = KwBytes.crc32(s.toByteArray(StandardCharsets.ISO_8859_1))

    fun xmrGenerate25(): String {
        val rnd = ByteArray(32)
        KwBytes.RNG.nextBytes(rnd)
        return xmrEntropyToWords(rnd)
    }

    fun xmrEntropyToWords(key32: ByteArray): String {
        require(key32.size >= 32) { "need 32 bytes" }
        val out = ArrayList<String>(25)
        val cs = StringBuilder()
        for (i in 0 until 32 step 4) {
            val w0 = (key32[i].toLong() and 0xffL) +
                ((key32[i + 1].toLong() and 0xffL) shl 8) +
                ((key32[i + 2].toLong() and 0xffL) shl 16) +
                ((key32[i + 3].toLong() and 0xffL) shl 24)
            val w1 = (w0 % XMR_N).toInt()
            val w2 = (((w0 / XMR_N) + w1) % XMR_N).toInt()
            val w3 = (((w0 / XMR_N / XMR_N) + w2) % XMR_N).toInt()
            out.add(XMR_WORDS[w1])
            out.add(XMR_WORDS[w2])
            out.add(XMR_WORDS[w3])
            cs.append(XMR_WORDS[w1].take(3)).append(XMR_WORDS[w2].take(3)).append(XMR_WORDS[w3].take(3))
        }
        out.add(out[(xmrCrc32(cs.toString()) % 24L).toInt()])
        return out.joinToString(" ")
    }

    fun xmrWordsToSpendKeyHex(phrase: String): String {
        val ws = phrase.lowercase().trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        require(ws.size == 25) { "need exactly 25 words" }
        val idx = IntArray(25)
        for (i in 0 until 25) {
            val j = XMR_INDEX[ws[i]] ?: throw IllegalArgumentException("word #${i + 1} not in Monero word list")
            idx[i] = j
        }
        val cs = StringBuilder()
        for (i in 0 until 24) cs.append(ws[i].take(3))
        require(idx[24] == idx[(xmrCrc32(cs.toString()) % 24L).toInt()]) { "checksum mismatch" }
        val sb = StringBuilder(64)
        for (i in 0 until 24 step 3) {
            val w1 = idx[i].toLong()
            val w2 = idx[i + 1].toLong()
            val w3 = idx[i + 2].toLong()
            val y = (w2 - w1 + XMR_N) % XMR_N
            val x = (w3 - w2 + XMR_N) % XMR_N
            val w0 = x * XMR_N * XMR_N + y * XMR_N + w1
            require(w0 <= 0xffffffffL) { "decodes out of range" }
            val be = w0.toString(16).padStart(8, '0')
            sb.append(be.substring(6, 8))
            sb.append(be.substring(4, 6))
            sb.append(be.substring(2, 4))
            sb.append(be.substring(0, 2))
        }
        return sb.toString()
    }

    fun isMonero25Seed(phrase: String): Boolean {
        val ws = phrase.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return ws.size == 25 && ws.all { XMR_INDEX.containsKey(it) }
    }

    // ---- Polyseed 16-word (Monero) ----
    private const val POLY_NUM_WORDS = 16
    private const val POLY_SHARE_BITS = 10
    private const val POLY_SECRET_BITS = 150
    private const val POLY_SECRET_SIZE = 19
    private const val POLY_SECRET_BUFFER = 32
    private const val POLY_FEATURE_BITS = 5
    private const val POLY_DATE_BITS = 10
    private const val POLY_CLEAR_MASK = 0x3f
    private val POLY_MUL2 = intArrayOf(5, 7, 1, 3, 13, 15, 9, 11)
    private const val POLY_COIN_MONERO = 0
    private const val POLY_EPOCH = 1635768000L
    private const val POLY_TIME_STEP = 2629746L

    private fun polyMul2(xIn: Int): Int {
        val x = xIn and 2047
        if (x < 1024) return (2 * x) and 2047
        return (POLY_MUL2[x % 8] + 16 * ((x - 1024) / 8)) and 2047
    }

    private fun polyEval(coeff: IntArray): Int {
        var r = coeff[POLY_NUM_WORDS - 1] and 2047
        for (i in POLY_NUM_WORDS - 2 downTo 0) r = polyMul2(r) xor (coeff[i] and 2047)
        return r and 2047
    }

    private fun polyBirthdayEncode(unixSec: Long): Int {
        if (unixSec < POLY_EPOCH) return 0
        return (((unixSec - POLY_EPOCH) / POLY_TIME_STEP) and 1023L).toInt()
    }

    private fun polyDataToCoeff(secret: ByteArray, features: Int, birthday: Int): IntArray {
        val coeff = IntArray(POLY_NUM_WORDS)
        val extraVal = ((features and 31) shl POLY_DATE_BITS) or (birthday and 1023)
        var extraBits = POLY_FEATURE_BITS + POLY_DATE_BITS
        var secretIdx = 0
        var secretVal = secret[0].toInt() and 0xff
        var secretBits = 8
        var seedRemBits = POLY_SECRET_BITS - 8
        for (i in 0 until POLY_NUM_WORDS - 1) {
            var wordBits = 0
            var wordVal = 0
            while (wordBits < POLY_SHARE_BITS) {
                if (secretBits == 0) {
                    secretIdx++
                    secretBits = minOf(seedRemBits, 8)
                    secretVal = secret[secretIdx].toInt() and 0xff
                    seedRemBits -= secretBits
                }
                val chunkBits = minOf(secretBits, POLY_SHARE_BITS - wordBits)
                secretBits -= chunkBits
                wordBits += chunkBits
                wordVal = wordVal shl chunkBits
                wordVal = wordVal or ((secretVal ushr secretBits) and ((1 shl chunkBits) - 1))
            }
            wordVal = wordVal shl 1
            extraBits--
            wordVal = wordVal or ((extraVal ushr extraBits) and 1)
            coeff[1 + i] = wordVal and 2047
        }
        coeff[0] = polyEval(coeff)
        return coeff
    }

    data class PolyDecoded(val secret: ByteArray, val birthday: Int, val features: Int, val spendKeyHex: String)

    fun polyGenerate(): String {
        val secret = ByteArray(POLY_SECRET_BUFFER)
        val rnd = ByteArray(POLY_SECRET_SIZE)
        KwBytes.RNG.nextBytes(rnd)
        System.arraycopy(rnd, 0, secret, 0, POLY_SECRET_SIZE)
        secret[POLY_SECRET_SIZE - 1] = (secret[POLY_SECRET_SIZE - 1].toInt() and POLY_CLEAR_MASK).toByte()
        val birthday = polyBirthdayEncode(System.currentTimeMillis() / 1000L)
        val coeff = polyDataToCoeff(secret, 0, birthday)
        coeff[1] = (coeff[1] xor (POLY_COIN_MONERO and 2047)) and 2047
        return coeff.joinToString(" ") { BIP39_WORDS[it and 2047] }
    }

    fun polyDecode(phrase: String): PolyDecoded {
        val ws = phrase.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        require(ws.size == 16) { "need 16 words" }
        val coeff = IntArray(16) { i ->
            BIP39_INDEX[ws[i]] ?: throw IllegalArgumentException("unknown word: ${ws[i]}")
        }
        coeff[1] = (coeff[1] xor (POLY_COIN_MONERO and 2047)) and 2047
        require(polyEval(coeff) == 0) { "polyseed checksum" }

        val secret = ByteArray(POLY_SECRET_BUFFER)
        var extraVal = 0
        var secretIdx = 0
        var secretBits = 0
        for (i in 1 until POLY_NUM_WORDS) {
            var wordVal = coeff[i] and 2047
            extraVal = (extraVal shl 1) or (wordVal and 1)
            wordVal = wordVal ushr 1
            var wordBits = 10
            while (wordBits > 0) {
                if (secretBits == 8) {
                    secretIdx++
                    secretBits = 0
                }
                val chunkBits = minOf(wordBits, 8 - secretBits)
                wordBits -= chunkBits
                val chunkMask = (1 shl chunkBits) - 1
                var cur = secret[secretIdx].toInt() and 0xff
                if (chunkBits < 8) cur = (cur shl chunkBits) and 0xff
                cur = cur or ((wordVal ushr wordBits) and chunkMask)
                secret[secretIdx] = cur.toByte()
                secretBits += chunkBits
            }
        }
        secret[POLY_SECRET_SIZE - 1] = (secret[POLY_SECRET_SIZE - 1].toInt() and POLY_CLEAR_MASK).toByte()
        val birthday = extraVal and 1023
        val features = (extraVal ushr POLY_DATE_BITS) and 31

        val salt = ByteArray(32)
        val tag = KwBytes.utf8("POLYSEED key")
        System.arraycopy(tag, 0, salt, 0, tag.size)
        salt[13] = 0xff.toByte()
        salt[14] = 0xff.toByte()
        salt[15] = 0xff.toByte()
        fun store32(off: Int, v: Int) {
            salt[off] = (v and 0xff).toByte()
            salt[off + 1] = ((v ushr 8) and 0xff).toByte()
            salt[off + 2] = ((v ushr 16) and 0xff).toByte()
            salt[off + 3] = ((v ushr 24) and 0xff).toByte()
        }
        store32(16, POLY_COIN_MONERO)
        store32(20, birthday)
        store32(24, features)
        val rawKey = KwBytes.pbkdf2Sha256(secret, salt, 10000, 32)
        val reduced = KwBytes.leBytes(KwBytes.leToBig(rawKey).mod(KwBytes.ED_L), 32)
        return PolyDecoded(secret, birthday, features, KwBytes.hex(reduced))
    }

    fun isPolyseed(phrase: String): Boolean = try {
        polyDecode(phrase)
        true
    } catch (_: Exception) {
        false
    }

    /** Detects seed type: "bip39", "polyseed", "xmr", or null. */
    fun detectSeedType(phrase: String): String? {
        val ws = phrase.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when {
            ws.size == 16 && isPolyseed(phrase) -> "polyseed"
            ws.size == 25 && isMonero25Seed(phrase) -> "xmr"
            ws.size in setOf(12, 15, 18, 21, 24) && validateBip39(phrase) -> "bip39"
            else -> null
        }
    }

    /** Cake-compatible Monero spend key hex for any seed type (bip39, polyseed, xmr). */
    fun xmrSpendKeyHex(mnemonic: String, passphrase: String = "", seedType: String = "bip39"): String {
        return when (seedType) {
            "xmr" -> xmrWordsToSpendKeyHex(mnemonic)
            "polyseed" -> polyDecode(mnemonic).spendKeyHex
            else -> {
                val seed = bip39MnemonicToSeed(mnemonic, passphrase)
                val node = KwDerive.secpWalk(seed, "m/44'/128'/0'/0/0")
                val reduced = KwBytes.leBytes(KwBytes.leToBig(node.k).mod(KwBytes.ED_L), 32)
                KwBytes.hex(reduced)
            }
        }
    }

    // ---- Compatibility helper aliases ----
    val bip39Wordlist: List<String> get() = BIP39_WORDS
    fun seedId(mnemonic: String?, passphrase: String?, seedType: String): String =
        if (seedType == "bip39") seedId(mnemonic, passphrase) else seedId(mnemonic, "")

    fun generateXmr25(): String = xmrGenerate25()
    fun generatePolyseed16(): String = polyGenerate()
    fun isValidBip39(mnemonic: String): Boolean = validateBip39(mnemonic)
    fun isValidXmr25(phrase: String): Boolean = isMonero25Seed(phrase)
    fun isValidPolyseed(phrase: String): Boolean = isPolyseed(phrase)
    fun bip39ToSeed(mnemonic: String, passphrase: String = ""): ByteArray = bip39MnemonicToSeed(mnemonic, passphrase)
    fun bip39ToSeedHex(mnemonic: String, passphrase: String = ""): String = bip39MnemonicToSeedHex(mnemonic, passphrase)
    fun xmr25ToSpendKeyHex(phrase: String): String = xmrWordsToSpendKeyHex(phrase)
    fun polyseedToSpendKeyHex(phrase: String): String = polyDecode(phrase).spendKeyHex
    fun bip39ToXmrSpendKeyHex(seedHex: String): String {
        val node = KwDerive.secpWalk(KwBytes.unhex(seedHex), "m/44'/128'/0'/0/0")
        val reduced = KwBytes.leBytes(KwBytes.leToBig(node.k).mod(KwBytes.ED_L), 32)
        return KwBytes.hex(reduced)
    }
}
