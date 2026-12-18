package app.kwallet.crypto

import java.math.BigInteger
import java.security.SecureRandom
import kotlin.math.ceil

/**
 * Complete native TON implementation matching TonLib (@ton/core + @ton/crypto + W5R1/V4R2)
 * and KwChains.ton from web/index.html byte-for-byte.
 */
object KwChainsTon {

    private val RNG = SecureRandom()

    // Exact wallet code BOCs from TonLib in web/index.html
    private const val W5R1_CODE_B64 =
        "te6cckECFAEAAoEAART/APSkE/S88sgLAQIBIAINAgFIAwQC3NAg10nBIJFbj2Mg1wsfIIIQZXh0br0hghBzaW50vbCSXwPgghBleHRuuo60gCDXIQHQdNch+kAw+kT4KPpEMFi9kVvg7UTQgQFB1yH0BYMH9A5voTGRMOGAQNchcH/bPOAxINdJgQKAuZEw4HDiEA8CASAFDAIBIAYJAgFuBwgAGa3OdqJoQCDrkOuF/8AAGa8d9qJoQBDrkOuFj8ACAUgKCwAXsyX7UTQcdch1wsfgABGyYvtRNDXCgCAAGb5fD2omhAgKDrkPoCwBAvIOAR4g1wsfghBzaWduuvLgin8PAeaO8O2i7fshgwjXIgKDCNcjIIAg1yHTH9Mf0x/tRNDSANMfINMf0//XCgAK+QFAzPkQmiiUXwrbMeHywIffArNQB7Dy0IRRJbry4IVQNrry4Ib4I7vy0IgikvgA3gGkf8jKAMsfAc8Wye1UIJL4D95w2zzYEAP27aLt+wL0BCFukmwhjkwCIdc5MHCUIccAs44tAdcoIHYeQ2wg10nACPLgkyDXSsAC8uCTINcdBscSwgBSMLDy0InXTNc5MAGk6GwShAe78uCT10rAAPLgk+1V4tIAAcAAkVvg69csCBQgkXCWAdcsCBwS4lIQseMPINdKERITAJYB+kAB+kT4KPpEMFi68uCR7UTQgQFB1xj0BQSdf8jKAEAEgwf0U/Lgi44UA4MH9Fvy4Iwi1woAIW4Bs7Dy0JDiyFADzxYS9ADJ7VQAcjDXLAgkji0h8uCS0gDtRNDSAFETuvLQj1RQMJExnAGBAUDXIdcKAPLgjuLIygBYzxbJ7VST8sCN4gAQk1vbMeHXTNC01sNe"
    private const val V4R2_CODE_B64 =
        "te6cckECFAEAAtQAART/APSkE/S88sgLAQIBIAIPAgFIAwYC5tAB0NMDIXGwkl8E4CLXScEgkl8E4ALTHyGCEHBsdWe9IoIQZHN0cr2wkl8F4AP6QDAg+kQByMoHy//J0O1E0IEBQNch9AQwXIEBCPQKb6Exs5JfB+AF0z/IJYIQcGx1Z7qSODDjDQOCEGRzdHK6kl8G4w0EBQB4AfoA9AQw+CdvIjBQCqEhvvLgUIIQcGx1Z4MesXCAGFAEywUmzxZY+gIZ9ADLaRfLH1Jgyz8gyYBA+wAGAIpQBIEBCPRZMO1E0IEBQNcgyAHPFvQAye1UAXKwjiOCEGRzdHKDHrFwgBhQBcsFUAPPFiP6AhPLassfyz/JgED7AJJfA+ICASAHDgIBIAgNAgFYCQoAPbKd+1E0IEBQNch9AQwAsjKB8v/ydABgQEI9ApvoTGACASALDAAZrc52omhAIGuQ64X/wAAZrx32omhAEGuQ64WPwAARuMl+1E0NcLH4AFm9JCtvaiaECAoGuQ+gIYRw1AgIR6STfSmRDOaQPp/5g3gSgBt4EBSJhxWfMYQE+PKDCNcYINMf0x/THwL4I7vyZO1E0NMf0x/T//QE0VFDuvKhUVG68qIF+QFUEGT5EPKj+AAkpMjLH1JAyx9SMMv/UhD0AMntVPgPAdMHIcAAn2xRkyDXSpbTB9QC+wDoMOAhwAHjACHAAuMAAcADkTDjDQOkyMsfEssfy/8QERITAG7SB/oA1NQi+QAFyMoHFcv/ydB3dIAYyMsFywIizxZQBfoCFMtrEszMyXP7AMhAFIEBCPRR8qcCAHCBAQjXGPoA0z/IVCBHgQEI9FHyp4IQbm90ZXB0gBjIywXLAlAGzxZQBPoCFMtqEssfyz/Jc/sAAgBsgQEI1xj6ANM/MFIkgQEI9Fnyp4IQZHN0cnB0gBjIywXLAlAFzxZQA/oCE8tqyx8Syz/Jc/sAAAr0AMntVAj45Sg="
    private const val V3R1_CODE_B64 =
        "te6cckEBAQEAYgAAwP8AIN0gggFMl7qXMO1E0NcLH+Ck8mCDCNcYINMf0x/TH/gjE7vyY+1E0NMf0x/T/9FRMrryoVFEuvKiBPkBVBBV+RDyo/gAkyDXSpbTB9QC+wDo0QGkyMsfyx/L/8ntVD++buA="
    private const val V3R2_CODE_B64 =
        "te6cckEBAQEAcQAA3v8AIN0gggFMl7ohggEznLqxn3Gw7UTQ0x/THzHXC//jBOCk8mCDCNcYINMf0x/TH/gjE7vyY+1E0NMf0x/T/9FRMrryoVFEuvKiBPkBVBBV+RDyo/gAkyDXSpbTB9QC+wDo0QGkyMsfyx/L/8ntVBC9ba0="

    private val W5R1_CODE_CELL: Cell by lazy { Cell.fromBase64(W5R1_CODE_B64) }
    private val V4R2_CODE_CELL: Cell by lazy { Cell.fromBase64(V4R2_CODE_B64) }
    private val V3R1_CODE_CELL: Cell by lazy { Cell.fromBase64(V3R1_CODE_B64) }
    private val V3R2_CODE_CELL: Cell by lazy { Cell.fromBase64(V3R2_CODE_B64) }

    // W5R1 default walletId: networkGlobalId = -239, context = { workchain: 0, walletVersion: v5r1(0), subwalletNumber: 0 }
    // clientCtx = (1 << 31) | 0 = -2147483648; (-239 xor -2147483648) = 2147483409 = 0x7fffff11
    private const val W5R1_WALLET_ID: Int = 0x7fffff11
    private const val V4R2_WALLET_ID: Long = 698_983_191L

    private const val W5R1_OP_AUTH_SIGNED_EXTERNAL: Long = 1_936_287_598L // 0x7369676e
    private const val OUT_ACTION_SEND_MSG: Long = 247_711_853L // 0x0ec3c86d

    val TON_FEE: BigInteger = BigInteger.valueOf(6_000_000L)
    val TON_JFEE: BigInteger = BigInteger.valueOf(40_000_000L)
    val TON_FWD: BigInteger = BigInteger.valueOf(50_000_000L)

    // =========================================================================
    // CRC32C (Castagnoli, little-endian 4 bytes) & CRC16-XMODEM
    // =========================================================================

    private val CRC32C_TABLE = IntArray(256).also { t ->
        for (i in 0 until 256) {
            var c = i
            for (k in 0 until 8) c = if ((c and 1) != 0) (c ushr 1) xor 0x82F63B78.toInt() else c ushr 1
            t[i] = c
        }
    }

    private fun crc32cLe(data: ByteArray): ByteArray {
        var crc = 0xffffffff.toInt()
        for (b in data) crc = CRC32C_TABLE[(crc xor (b.toInt() and 0xff)) and 0xff] xor (crc ushr 8)
        crc = crc xor 0xffffffff.toInt()
        return byteArrayOf(
            (crc and 0xff).toByte(),
            ((crc ushr 8) and 0xff).toByte(),
            ((crc ushr 16) and 0xff).toByte(),
            ((crc ushr 24) and 0xff).toByte(),
        )
    }

    // =========================================================================
    // BitString, BitBuilder, BitReader, Cell, Slice, BOC
    // =========================================================================

    class BitString(val data: ByteArray, val offset: Int, val bitLen: Int) {
        fun getBit(index: Int): Boolean {
            val pos = offset + index
            return ((data[pos ushr 3].toInt() ushr (7 - (pos and 7))) and 1) != 0
        }

        fun subbits(start: Int, length: Int): BitString = BitString(data, offset + start, length)

        fun toPaddedBuffer(): ByteArray {
            val byteLen = (bitLen + 7) / 8
            val out = ByteArray(byteLen)
            for (i in 0 until bitLen) {
                if (getBit(i)) {
                    out[i ushr 3] = (out[i ushr 3].toInt() or (1 shl (7 - (i and 7)))).toByte()
                }
            }
            if (bitLen % 8 != 0) {
                out[bitLen ushr 3] = (out[bitLen ushr 3].toInt() or (1 shl (7 - (bitLen and 7)))).toByte()
            }
            return out
        }

        companion object {
            val EMPTY = BitString(ByteArray(0), 0, 0)
        }
    }

    class BitBuilder(maxBits: Int = 1023) {
        private var buf = ByteArray((maxBits + 7) / 8)
        var length: Int = 0
            private set

        private fun ensure(extra: Int) {
            val needBytes = (length + extra + 7) / 8
            if (needBytes > buf.size) buf = buf.copyOf(maxOf(needBytes, buf.size * 2))
        }

        fun writeBit(v: Boolean): BitBuilder {
            ensure(1)
            if (v) buf[length ushr 3] = (buf[length ushr 3].toInt() or (1 shl (7 - (length and 7)))).toByte()
            length++
            return this
        }

        fun writeBit(v: Int): BitBuilder = writeBit(v != 0)

        fun writeBits(bs: BitString): BitBuilder {
            ensure(bs.bitLen)
            for (i in 0 until bs.bitLen) writeBit(bs.getBit(i))
            return this
        }

        fun writeBuffer(bytes: ByteArray): BitBuilder {
            ensure(bytes.size * 8)
            if (length % 8 == 0) {
                System.arraycopy(bytes, 0, buf, length ushr 3, bytes.size)
                length += bytes.size * 8
            } else {
                for (b in bytes) {
                    val v = b.toInt() and 0xff
                    for (bit in 7 downTo 0) writeBit(((v ushr bit) and 1) != 0)
                }
            }
            return this
        }

        fun writeUint(value: Long, bits: Int): BitBuilder = writeUint(BigInteger.valueOf(value), bits)

        fun writeUint(value: BigInteger, bits: Int): BitBuilder {
            ensure(bits)
            for (i in bits - 1 downTo 0) writeBit(value.testBit(i))
            return this
        }

        fun writeInt(value: Long, bits: Int): BitBuilder = writeInt(BigInteger.valueOf(value), bits)

        fun writeInt(value: BigInteger, bits: Int): BitBuilder {
            ensure(bits)
            if (bits == 0) return this
            val v = if (value < BigInteger.ZERO) BigInteger.ONE.shiftLeft(bits).add(value) else value
            for (i in bits - 1 downTo 0) writeBit(v.testBit(i))
            return this
        }

        fun writeCoins(amount: BigInteger): BitBuilder {
            require(amount >= BigInteger.ZERO) { "Coins must be non-negative" }
            if (amount == BigInteger.ZERO) {
                writeUint(0L, 4)
            } else {
                val byteLen = (amount.bitLength() + 7) / 8
                writeUint(byteLen.toLong(), 4)
                writeUint(amount, byteLen * 8)
            }
            return this
        }

        fun writeAddress(addr: TonAddress?): BitBuilder {
            if (addr == null) {
                writeUint(0L, 2)
            } else {
                writeUint(2L, 2) // addr_std
                writeBit(false) // anycast = none
                writeInt(addr.workChain.toLong(), 8)
                writeBuffer(addr.hash)
            }
            return this
        }

        fun build(): BitString = BitString(buf.copyOf((length + 7) / 8), 0, length)
        fun buffer(): ByteArray {
            require(length % 8 == 0) { "BitBuilder not byte-aligned ($length bits)" }
            return buf.copyOf(length / 8)
        }
    }

    class BitReader(private val bs: BitString) {
        private var pos = 0
        val remaining: Int get() = bs.bitLen - pos

        fun skip(n: Int) { pos += n }

        fun loadBit(): Boolean {
            require(pos < bs.bitLen) { "BitReader underflow" }
            return bs.getBit(pos++)
        }

        fun loadBits(n: Int): BitString {
            require(pos + n <= bs.bitLen) { "BitReader underflow" }
            val r = bs.subbits(pos, n)
            pos += n
            return r
        }

        fun loadPaddedBits(n: Int): BitString {
            val raw = loadBits(n)
            var len = n
            while (len > 0 && !raw.getBit(len - 1)) len--
            require(len > 0) { "Invalid padded bits" }
            return raw.subbits(0, len - 1)
        }

        fun loadUint(bits: Int): Int = loadUintBig(bits).toInt()

        fun loadUintBig(bits: Int): BigInteger {
            var r = BigInteger.ZERO
            for (i in 0 until bits) {
                r = r.shiftLeft(1)
                if (loadBit()) r = r.setBit(0)
            }
            return r
        }

        fun loadInt(bits: Int): Int {
            val u = loadUintBig(bits)
            val sign = BigInteger.ONE.shiftLeft(bits - 1)
            return if (u >= sign) u.subtract(BigInteger.ONE.shiftLeft(bits)).toInt() else u.toInt()
        }

        fun loadBuffer(bytes: Int): ByteArray {
            val out = ByteArray(bytes)
            for (i in 0 until bytes) out[i] = loadUint(8).toByte()
            return out
        }

        fun loadCoins(): BigInteger {
            val len = loadUint(4)
            return if (len == 0) BigInteger.ZERO else loadUintBig(len * 8)
        }

        fun loadAddress(): TonAddress {
            val tag = loadUint(2)
            require(tag == 2) { "Expected addr_std" }
            require(!loadBit()) { "Anycast unsupported" }
            val wc = loadInt(8)
            val h = loadBuffer(32)
            return TonAddress(wc, h)
        }

        fun loadMaybeAddress(): TonAddress? {
            val tag = loadUint(2)
            if (tag == 0) return null
            require(tag == 2) { "Expected addr_std or addr_none" }
            require(!loadBit()) { "Anycast unsupported" }
            val wc = loadInt(8)
            val h = loadBuffer(32)
            return TonAddress(wc, h)
        }
    }

    class Slice(private val reader: BitReader, private val refs: List<Cell>) {
        private var refIdx = 0
        val remainingBits: Int get() = reader.remaining
        val remainingRefs: Int get() = refs.size - refIdx

        fun loadBit(): Boolean = reader.loadBit()
        fun loadUint(bits: Int): Int = reader.loadUint(bits)
        fun loadUintBig(bits: Int): BigInteger = reader.loadUintBig(bits)
        fun loadInt(bits: Int): Int = reader.loadInt(bits)
        fun loadBuffer(bytes: Int): ByteArray = reader.loadBuffer(bytes)
        fun loadCoins(): BigInteger = reader.loadCoins()
        fun loadAddress(): TonAddress = reader.loadAddress()
        fun loadMaybeAddress(): TonAddress? = reader.loadMaybeAddress()
        fun loadRef(): Cell = refs[refIdx++]
        fun loadMaybeRef(): Cell? = if (loadBit()) loadRef() else null
        fun loadBits(n: Int): BitString = reader.loadBits(n)
        fun loadStringTail(): String {
            val chunks = mutableListOf<ByteArray>()
            var cur: Slice? = this
            while (cur != null) {
                val rb = cur.remainingBits
                require(rb % 8 == 0) { "String tail not byte-aligned" }
                if (rb > 0) chunks.add(cur.loadBuffer(rb / 8))
                cur = if (cur.remainingRefs > 0) cur.loadRef().beginParse() else null
            }
            return String(KwBytes.concat(*chunks.toTypedArray()), Charsets.UTF_8)
        }
    }

    class Cell(
        val bits: BitString = BitString.EMPTY,
        val refs: List<Cell> = emptyList(),
        val isExotic: Boolean = false,
    ) {
        val levelMask: Int
        val depth: Int
        val hashBytes: ByteArray

        init {
            require(refs.size <= 4) { "Invalid number of references" }
            require(bits.bitLen <= 1023) { "Bits overflow: ${bits.bitLen}" }
            var mask = 0
            var d = 0
            for (r in refs) {
                mask = mask or r.levelMask
                if (r.depth + 1 > d) d = r.depth + 1
            }
            levelMask = mask
            depth = d
            val repr = buildRepr()
            hashBytes = KwBytes.sha256(repr)
        }

        private fun buildRepr(): ByteArray {
            val refsDesc = refs.size + (if (isExotic) 8 else 0) + levelMask * 32
            val bitsDesc = ((bits.bitLen + 7) / 8) + (bits.bitLen / 8)
            val padded = bits.toPaddedBuffer()
            val out = ByteArray(2 + padded.size + 34 * refs.size)
            var p = 0
            out[p++] = refsDesc.toByte()
            out[p++] = bitsDesc.toByte()
            System.arraycopy(padded, 0, out, p, padded.size)
            p += padded.size
            for (r in refs) {
                out[p++] = ((r.depth ushr 8) and 0xff).toByte()
                out[p++] = (r.depth and 0xff).toByte()
            }
            for (r in refs) {
                System.arraycopy(r.hashBytes, 0, out, p, 32)
                p += 32
            }
            return out
        }

        fun hash(): ByteArray = hashBytes.copyOf()
        fun hashHex(): String = KwBytes.hex(hashBytes)
        fun beginParse(): Slice = Slice(BitReader(bits), refs)
        fun asBuilder(): CellBuilder = CellBuilder().storeBits(bits).also { b -> refs.forEach { b.storeRef(it) } }

        fun toBoc(idx: Boolean = false, crc32: Boolean = true): ByteArray = serializeBoc(this, idx, crc32)
        fun toBocBase64(idx: Boolean = false, crc32: Boolean = true): String = KwBytes.base64Encode(toBoc(idx, crc32))

        override fun equals(other: Any?): Boolean = other is Cell && hashBytes.contentEquals(other.hashBytes)
        override fun hashCode(): Int = hashBytes.contentHashCode()

        companion object {
            val EMPTY = Cell()
            fun fromBoc(bytes: ByteArray): List<Cell> = deserializeBoc(bytes)
            fun fromBase64(b64: String): Cell {
                val cells = deserializeBoc(KwBytes.base64Decode(b64))
                require(cells.size == 1) { "Expected single root cell" }
                return cells[0]
            }
        }
    }

    class CellBuilder {
        private val bb = BitBuilder()
        private val refs = mutableListOf<Cell>()

        val bits: Int get() = bb.length
        val refCount: Int get() = refs.size
        val availableBits: Int get() = 1023 - bb.length

        fun storeBit(v: Boolean): CellBuilder { bb.writeBit(v); return this }
        fun storeBit(v: Int): CellBuilder { bb.writeBit(v); return this }
        fun storeBits(bs: BitString): CellBuilder { bb.writeBits(bs); return this }
        fun storeBuffer(bytes: ByteArray): CellBuilder { bb.writeBuffer(bytes); return this }
        fun storeUint(v: Long, bits: Int): CellBuilder { bb.writeUint(v, bits); return this }
        fun storeUint(v: BigInteger, bits: Int): CellBuilder { bb.writeUint(v, bits); return this }
        fun storeInt(v: Long, bits: Int): CellBuilder { bb.writeInt(v, bits); return this }
        fun storeCoins(v: BigInteger): CellBuilder { bb.writeCoins(v); return this }
        fun storeAddress(a: TonAddress?): CellBuilder { bb.writeAddress(a); return this }
        fun storeRef(c: Cell): CellBuilder { refs.add(c); return this }
        fun storeRef(cb: CellBuilder): CellBuilder { refs.add(cb.endCell()); return this }
        fun storeMaybeRef(c: Cell?): CellBuilder {
            if (c != null) { storeBit(true); storeRef(c) } else storeBit(false)
            return this
        }
        fun storeMaybeRef(cb: CellBuilder?): CellBuilder = storeMaybeRef(cb?.endCell())

        fun storeBuilder(other: CellBuilder): CellBuilder {
            bb.writeBits(other.bb.build())
            for (r in other.refs) refs.add(r)
            return this
        }

        fun storeSlice(s: Slice): CellBuilder {
            val rem = s.remainingBits
            if (rem > 0) storeBits(s.loadBits(rem))
            while (s.remainingRefs > 0) storeRef(s.loadRef())
            return this
        }

        fun storeStringTail(text: String): CellBuilder {
            val bytes = text.toByteArray(Charsets.UTF_8)
            writeStringTailBytes(bytes, 0)
            return this
        }

        private fun writeStringTailBytes(bytes: ByteArray, offset: Int) {
            if (offset >= bytes.size) return
            val cap = availableBits / 8
            val take = minOf(cap, bytes.size - offset)
            if (take > 0) storeBuffer(bytes.copyOfRange(offset, offset + take))
            if (offset + take < bytes.size) {
                val child = CellBuilder()
                child.writeStringTailBytes(bytes, offset + take)
                storeRef(child.endCell())
            }
        }

        fun storeStringRefTail(text: String): CellBuilder {
            storeRef(CellBuilder().storeStringTail(text).endCell())
            return this
        }

        fun endCell(): Cell = Cell(bb.build(), refs.toList())
    }

    fun beginCell(): CellBuilder = CellBuilder()

    fun comment(text: String): Cell = beginCell().storeUint(0L, 32).storeStringTail(text).endCell()

    private fun bitsForUint(n: Int): Int = if (n <= 0) 0 else 32 - Integer.numberOfLeadingZeros(n)

    private data class TopoEntry(val cell: Cell, val refs: List<Int>)

    private fun topologicalSort(root: Cell): List<TopoEntry> {
        val all = LinkedHashMap<String, Pair<Cell, List<String>>>()
        val unvisited = LinkedHashSet<String>()
        var frontier = mutableListOf(root)
        while (frontier.isNotEmpty()) {
            val next = mutableListOf<Cell>()
            for (c in frontier) {
                val h = c.hashHex()
                if (!all.containsKey(h)) {
                    unvisited.add(h)
                    all[h] = c to c.refs.map { it.hashHex() }
                    next.addAll(c.refs)
                }
            }
            frontier = next
        }
        val visiting = HashSet<String>()
        val order = mutableListOf<String>()
        fun dfs(h: String) {
            if (!unvisited.contains(h)) return
            require(!visiting.contains(h)) { "Not a DAG" }
            visiting.add(h)
            val refs = all[h]!!.second
            for (i in refs.size - 1 downTo 0) dfs(refs[i])
            order.add(h)
            visiting.remove(h)
            unvisited.remove(h)
        }
        while (unvisited.isNotEmpty()) dfs(unvisited.first())
        val indexMap = HashMap<String, Int>()
        for (i in order.indices) indexMap[order[order.size - 1 - i]] = i
        val result = ArrayList<TopoEntry>(order.size)
        for (i in order.size - 1 downTo 0) {
            val (cell, refHashes) = all[order[i]]!!
            result.add(TopoEntry(cell, refHashes.map { indexMap[it]!! }))
        }
        return result
    }

    private fun serializeBoc(root: Cell, idx: Boolean, crc32: Boolean): ByteArray {
        val sorted = topologicalSort(root)
        val n = sorted.size
        val sizeBytes = maxOf(ceil(bitsForUint(n) / 8.0).toInt(), 1)
        var totalSize = 0
        val offsets = IntArray(n)
        for (i in 0 until n) {
            val c = sorted[i].cell
            totalSize += 2 + ((c.bits.bitLen + 7) / 8) + c.refs.size * sizeBytes
            offsets[i] = totalSize
        }
        val offBytes = maxOf(ceil(bitsForUint(totalSize) / 8.0).toInt(), 1)
        val totalBytes = 6 + 3 * sizeBytes + offBytes + sizeBytes + (if (idx) n * offBytes else 0) + totalSize + (if (crc32) 4 else 0)
        val bb = BitBuilder(totalBytes * 8)
        bb.writeUint(0xb5ee9c72L, 32)
        bb.writeBit(idx)
        bb.writeBit(crc32)
        bb.writeBit(false) // hasCacheBits
        bb.writeUint(0L, 2) // flags
        bb.writeUint(sizeBytes.toLong(), 3)
        bb.writeUint(offBytes.toLong(), 8)
        bb.writeUint(n.toLong(), sizeBytes * 8)
        bb.writeUint(1L, sizeBytes * 8) // roots
        bb.writeUint(0L, sizeBytes * 8) // absent
        bb.writeUint(totalSize.toLong(), offBytes * 8)
        bb.writeUint(0L, sizeBytes * 8) // root[0] = 0
        if (idx) {
            for (o in offsets) bb.writeUint(o.toLong(), offBytes * 8)
        }
        for (entry in sorted) {
            val c = entry.cell
            val refsDesc = c.refs.size + (if (c.isExotic) 8 else 0) + c.levelMask * 32
            val bitsDesc = ((c.bits.bitLen + 7) / 8) + (c.bits.bitLen / 8)
            bb.writeUint(refsDesc.toLong(), 8)
            bb.writeUint(bitsDesc.toLong(), 8)
            bb.writeBuffer(c.bits.toPaddedBuffer())
            for (r in entry.refs) bb.writeUint(r.toLong(), sizeBytes * 8)
        }
        if (crc32) {
            val crc = crc32cLe(bb.buffer())
            bb.writeBuffer(crc)
        }
        return bb.buffer()
    }

    private fun deserializeBoc(bytes: ByteArray): List<Cell> {
        val r = BitReader(BitString(bytes, 0, bytes.size * 8))
        val magic = r.loadUintBig(32).toLong()
        val sizeBytes: Int
        val offBytes: Int
        val cellCount: Int
        val rootCount: Int
        val roots: IntArray
        val cellData: ByteArray
        when (magic) {
            0x68ff65f3L -> {
                sizeBytes = r.loadUint(8); offBytes = r.loadUint(8)
                cellCount = r.loadUint(sizeBytes * 8); rootCount = r.loadUint(sizeBytes * 8)
                r.loadUint(sizeBytes * 8) // absent
                val totalCellSize = r.loadUint(offBytes * 8)
                r.loadBuffer(cellCount * offBytes) // index
                cellData = r.loadBuffer(totalCellSize)
                roots = intArrayOf(0)
            }
            0xacc3a728L -> {
                sizeBytes = r.loadUint(8); offBytes = r.loadUint(8)
                cellCount = r.loadUint(sizeBytes * 8); rootCount = r.loadUint(sizeBytes * 8)
                r.loadUint(sizeBytes * 8)
                val totalCellSize = r.loadUint(offBytes * 8)
                r.loadBuffer(cellCount * offBytes)
                cellData = r.loadBuffer(totalCellSize)
                val crc = r.loadBuffer(4)
                require(crc32cLe(bytes.copyOfRange(0, bytes.size - 4)).contentEquals(crc)) { "Invalid CRC32C" }
                roots = intArrayOf(0)
            }
            0xb5ee9c72L -> {
                val hasIdx = r.loadBit()
                val hasCrc = r.loadBit()
                r.loadBit() // hasCacheBits
                r.loadUint(2) // flags
                sizeBytes = r.loadUint(3)
                offBytes = r.loadUint(8)
                cellCount = r.loadUint(sizeBytes * 8)
                rootCount = r.loadUint(sizeBytes * 8)
                r.loadUint(sizeBytes * 8) // absent
                val totalCellSize = r.loadUint(offBytes * 8)
                roots = IntArray(rootCount) { r.loadUint(sizeBytes * 8) }
                if (hasIdx) r.loadBuffer(cellCount * offBytes)
                cellData = r.loadBuffer(totalCellSize)
                if (hasCrc) {
                    val crc = r.loadBuffer(4)
                    require(crc32cLe(bytes.copyOfRange(0, bytes.size - 4)).contentEquals(crc)) { "Invalid CRC32C" }
                }
            }
            else -> throw IllegalArgumentException("Invalid BOC magic")
        }

        val cr = BitReader(BitString(cellData, 0, cellData.size * 8))
        val rawBits = Array(cellCount) { BitString.EMPTY }
        val rawRefs = Array(cellCount) { IntArray(0) }
        val rawExotic = BooleanArray(cellCount)
        for (i in 0 until cellCount) {
            val d1 = cr.loadUint(8)
            val refsCnt = d1 and 7
            val exotic = (d1 and 8) != 0
            val hasHashes = (d1 and 16) != 0
            val levelMask = d1 ushr 5
            val d2 = cr.loadUint(8)
            val dataBytes = (d2 + 1) / 2
            val padded = (d2 and 1) != 0
            if (hasHashes) {
                var hc = 1
                var m = levelMask and 7
                repeat(3) { hc += m and 1; m = m ushr 1 }
                cr.skip(hc * 32 * 8)
                cr.skip(hc * 2 * 8)
            }
            rawBits[i] = if (dataBytes > 0) {
                if (padded) cr.loadPaddedBits(dataBytes * 8) else cr.loadBits(dataBytes * 8)
            } else BitString.EMPTY
            rawRefs[i] = IntArray(refsCnt) { cr.loadUint(sizeBytes * 8) }
            rawExotic[i] = exotic
        }
        val built = arrayOfNulls<Cell>(cellCount)
        for (i in cellCount - 1 downTo 0) {
            val childCells = rawRefs[i].map { built[it] ?: throw IllegalArgumentException("Invalid BOC ref order") }
            built[i] = Cell(rawBits[i], childCells, rawExotic[i])
        }
        return roots.map { built[it]!! }
    }

    // =========================================================================
    // TON Address
    // =========================================================================

    data class TonAddress(val workChain: Int, val hash: ByteArray) {
        fun toRawString(): String = "$workChain:${KwBytes.hex(hash)}"

        fun toFriendly(bounceable: Boolean = true, testOnly: Boolean = false, urlSafe: Boolean = true): String {
            var tag = if (bounceable) 0x11 else 0x51
            if (testOnly) tag = tag or 0x80
            val payload = ByteArray(34)
            payload[0] = tag.toByte()
            payload[1] = (workChain and 0xff).toByte()
            System.arraycopy(hash, 0, payload, 2, 32)
            val crc = KwBytes.crc16Xmodem(payload)
            val full = ByteArray(36)
            System.arraycopy(payload, 0, full, 0, 34)
            full[34] = ((crc ushr 8) and 0xff).toByte()
            full[35] = (crc and 0xff).toByte()
            return if (urlSafe) {
                KwBytes.base64Encode(full).replace('+', '-').replace('/', '_')
            } else {
                KwBytes.base64Encode(full)
            }
        }

        override fun equals(other: Any?): Boolean =
            other is TonAddress && workChain == other.workChain && hash.contentEquals(other.hash)

        override fun hashCode(): Int = 31 * workChain + hash.contentHashCode()

        companion object {
            fun isFriendly(s: String): Boolean = Regex("^[EUk0]Q[A-Za-z0-9_+/-]{46}$").matches(s.trim())

            fun parseFriendly(s: String): Triple<TonAddress, Boolean, Boolean> {
                val clean = s.trim().replace('-', '+').replace('_', '/')
                val raw = KwBytes.base64Decode(clean)
                require(raw.size == 36) { "Not a valid TON address" }
                val crc = KwBytes.crc16Xmodem(raw.copyOfRange(0, 34))
                val got = ((raw[34].toInt() and 0xff) shl 8) or (raw[35].toInt() and 0xff)
                require(crc == got) { "Bad TON address checksum" }
                var tag = raw[0].toInt() and 0xff
                val testOnly = (tag and 0x80) != 0
                if (testOnly) tag = tag xor 0x80
                val bounceable = when (tag) {
                    0x11 -> true
                    0x51 -> false
                    else -> throw IllegalArgumentException("Bad TON address tag")
                }
                val wc = raw[1].toInt() // signed byte: 0 or -1
                return Triple(TonAddress(wc, raw.copyOfRange(2, 34)), bounceable, testOnly)
            }

            fun parse(s: String): TonAddress {
                val t = s.trim()
                if (t.contains(':')) {
                    val parts = t.split(':')
                    require(parts.size == 2) { "Not a valid TON address" }
                    val wc = parts[0].toInt()
                    val h = KwBytes.unhex(parts[1])
                    require(h.size == 32) { "Not a valid TON address" }
                    return TonAddress(wc, h)
                }
                return parseFriendly(t).first
            }
        }
    }

    fun tonOk(s: String): TonAddress {
        val t = s.trim()
        require(Regex("^[EUk0]Q[A-Za-z0-9_+/-]{46}$").matches(t) || Regex("^-?[01]:[0-9a-fA-F]{64}$").matches(t)) {
            "Not a valid TON address"
        }
        return TonAddress.parse(t)
    }

    // =========================================================================
    // StateInit & Wallet Contracts (W5R1, V4R2, V3R1, V3R2)
    // =========================================================================

    data class StateInit(val code: Cell, val data: Cell) {
        fun toCell(): Cell = beginCell()
            .storeBit(false) // splitDepth = null
            .storeBit(false) // special = null
            .storeMaybeRef(code)
            .storeMaybeRef(data)
            .storeBit(false) // libraries = empty dict
            .endCell()

        fun contractAddress(workChain: Int = 0): TonAddress = TonAddress(workChain, toCell().hash())
    }

    fun walletStateInit(pubKey32: ByteArray, version: String = "w5"): StateInit {
        require(pubKey32.size == 32) { "Bad TON public key" }
        return when (version) {
            "v4", "v4r2" -> StateInit(
                code = V4R2_CODE_CELL,
                data = beginCell()
                    .storeUint(0L, 32) // seqno
                    .storeUint(V4R2_WALLET_ID, 32)
                    .storeBuffer(pubKey32)
                    .storeBit(false) // empty plugins dict
                    .endCell(),
            )
            "v3r1" -> StateInit(
                code = V3R1_CODE_CELL,
                data = beginCell().storeUint(0L, 32).storeUint(V4R2_WALLET_ID, 32).storeBuffer(pubKey32).endCell(),
            )
            "v3r2" -> StateInit(
                code = V3R2_CODE_CELL,
                data = beginCell().storeUint(0L, 32).storeUint(V4R2_WALLET_ID, 32).storeBuffer(pubKey32).endCell(),
            )
            else -> StateInit(
                code = W5R1_CODE_CELL,
                data = beginCell()
                    .storeBit(true) // isSignatureAllowed
                    .storeUint(0L, 32) // seqno
                    .storeInt(W5R1_WALLET_ID.toLong(), 32)
                    .storeBuffer(pubKey32)
                    .storeBit(false) // empty extensions dict
                    .endCell(),
            )
        }
    }

    fun walletAddress(pubKey32: ByteArray, version: String = "w5", bounceable: Boolean = false): String =
        walletStateInit(pubKey32, version).contractAddress(0).toFriendly(bounceable = bounceable, urlSafe = true)

    /** Matches KwChains.ton.init(pubHex, ver): note exact JS rule `ver === 'v4' ? 'v4' : 'w5'`. */
    fun tonInitB64(pubHex: String, ver: String = "w5"): String {
        val pub = KwBytes.unhex(pubHex)
        val normVer = if (ver == "v4") "v4" else "w5"
        return walletStateInit(pub, normVer).toCell().toBocBase64()
    }

    // =========================================================================
    // Messages & Transfers (W5R1 + V4R2)
    // =========================================================================

    data class InternalMsg(
        val to: TonAddress,
        val value: BigInteger,
        val bounce: Boolean = true,
        val init: StateInit? = null,
        val body: Cell = Cell.EMPTY,
    )

    private fun storeInternalRelaxed(m: InternalMsg): Cell {
        val b = beginCell()
            .storeBit(false) // internal
            .storeBit(true) // ihrDisabled = true
            .storeBit(m.bounce)
            .storeBit(false) // bounced = false
            .storeAddress(null) // src = addr_none
            .storeAddress(m.to)
            .storeCoins(m.value)
            .storeBit(false) // extra currencies = empty
            .storeCoins(BigInteger.ZERO) // ihrFee
            .storeCoins(BigInteger.ZERO) // forwardFee
            .storeUint(0L, 64) // createdLt
            .storeUint(0L, 32) // createdAt
        if (m.init != null) {
            b.storeBit(true)
            val initCell = m.init.toCell()
            val needRef = b.availableBits - 2 < initCell.bits.bitLen
            if (needRef) { b.storeBit(true); b.storeRef(initCell) }
            else { b.storeBit(false); b.storeBuilder(initCell.asBuilder()) }
        } else {
            b.storeBit(false)
        }
        val bodyNeedRef = b.availableBits - 1 < m.body.bits.bitLen || b.refCount + m.body.refs.size > 4 || m.body.isExotic
        if (bodyNeedRef) { b.storeBit(true); b.storeRef(m.body) }
        else { b.storeBit(false); b.storeBuilder(m.body.asBuilder()) }
        return b.endCell()
    }

    private fun storeExternalIn(to: TonAddress, init: StateInit?, body: Cell): Cell {
        val b = beginCell()
            .storeUint(2L, 2) // external-in (10)
            .storeUint(0L, 2) // src = addr_none
            .storeAddress(to)
            .storeCoins(BigInteger.ZERO) // importFee
        if (init != null) {
            b.storeBit(true)
            val initCell = init.toCell()
            val needRef = b.availableBits - 2 < initCell.bits.bitLen + body.bits.bitLen
            if (needRef) { b.storeBit(true); b.storeRef(initCell) }
            else { b.storeBit(false); b.storeBuilder(initCell.asBuilder()) }
        } else {
            b.storeBit(false)
        }
        val bodyNeedRef = b.availableBits - 1 < body.bits.bitLen || b.refCount + body.refs.size > 4
        if (bodyNeedRef) { b.storeBit(true); b.storeRef(body) }
        else { b.storeBit(false); b.storeBuilder(body.asBuilder()) }
        return b.endCell()
    }

    private fun createTransferBodyV5R1(
        seed32: ByteArray,
        seqno: Int,
        timeout: Long,
        messages: List<InternalMsg>,
        sendMode: Int,
    ): Cell {
        // patchV5R1ActionsSendMode: OR IGNORE_ERRORS (2) for signed_external
        val safeMode = sendMode or 2
        // storeOutList: reduce from empty cell
        var outList = Cell.EMPTY
        for (m in messages) {
            outList = beginCell()
                .storeRef(outList)
                .storeUint(OUT_ACTION_SEND_MSG, 32)
                .storeUint(safeMode.toLong(), 8)
                .storeRef(storeInternalRelaxed(m))
                .endCell()
        }
        val signing = beginCell()
            .storeUint(W5R1_OP_AUTH_SIGNED_EXTERNAL, 32)
            .storeInt(W5R1_WALLET_ID.toLong(), 32)
            .storeUint(timeout, 32)
            .storeUint(seqno.toLong(), 32)
            .storeMaybeRef(if (messages.isNotEmpty()) outList else null)
            .storeBit(false) // no extended actions
        val sig = KwBytes.ed25519Sign(seed32, signing.endCell().hash())
        return beginCell().storeBuilder(signing).storeBuffer(sig).endCell()
    }

    private fun createTransferBodyV4R2(
        seed32: ByteArray,
        seqno: Int,
        timeout: Long,
        messages: List<InternalMsg>,
        sendMode: Int,
    ): Cell {
        val signing = beginCell()
            .storeUint(V4R2_WALLET_ID, 32)
            .storeUint(timeout, 32)
            .storeUint(seqno.toLong(), 32)
            .storeUint(0L, 8) // op = sendMsg
        for (m in messages) {
            signing.storeUint(sendMode.toLong(), 8)
            signing.storeRef(storeInternalRelaxed(m))
        }
        val sig = KwBytes.ed25519Sign(seed32, signing.endCell().hash())
        return beginCell().storeBuffer(sig).storeBuilder(signing).endCell()
    }

    data class TonRequest(
        val from: String,
        val to: String,
        val amount: String,
        val token: String = "native",
        val tokenSym: String = "tokens",
        val tokenDec: Int = 9,
        val version: String = "w5",
        val seqno: Int = 0,
        val deployed: Boolean = false,
        val validUntil: Long = 0,
        val memo: String = "",
        val bounce: Boolean = false,
        val jettonWallet: String = "",
        val fee: BigInteger? = null,
        val fwd: BigInteger? = null,
        val tokenBalance: BigInteger? = null,
        val gasBalance: BigInteger? = null,
    )

    data class TonBuildResult(
        val raw: String,
        val hash: String,
        val amount: BigInteger,
        val fee: BigInteger,
    )

    fun tonJetBody(
        amount: BigInteger,
        dest: TonAddress,
        resp: TonAddress,
        memo: String = "",
        fwdTon: BigInteger = BigInteger.ONE,
        queryId: BigInteger = BigInteger.valueOf(System.currentTimeMillis()).multiply(BigInteger.valueOf(1000L))
            .add(BigInteger.valueOf(RNG.nextInt(1000).toLong())),
    ): Cell {
        val b = beginCell()
            .storeUint(0x0f8a7ea5L, 32)
            .storeUint(queryId, 64)
            .storeCoins(amount)
            .storeAddress(dest)
            .storeAddress(resp)
            .storeBit(false) // custom_payload = null
            .storeCoins(fwdTon)
        if (memo.isNotEmpty()) b.storeBit(true).storeRef(comment(memo)) else b.storeBit(false)
        return b.endCell()
    }

    private fun resolveWallet(seed32: ByteArray, from: String, ver: String?): Pair<String, StateInit> {
        val pub = KwBytes.ed25519Pub(seed32)
        val fa = TonAddress.parse(from)
        val normVer = if (ver == "v4") "v4" else "w5"
        val si = walletStateInit(pub, normVer)
        if (ver != "v4" && ver != "w5" && si.contractAddress(0) != fa) {
            val si4 = walletStateInit(pub, "v4")
            if (si4.contractAddress(0) == fa) return "v4" to si4
        }
        require(si.contractAddress(0) == fa) {
            "The paired seed does not own ${from.take(10)}\u2026 as a ${if (normVer == "v4") "v4R2" else "W5"} wallet"
        }
        return normVer to si
    }

    fun tonBuild(req: TonRequest, seedHex: String): TonBuildResult {
        val seed32 = KwBytes.unhex(seedHex)
        require(seed32.size == 32) { "Bad TON key" }
        val tok = req.token != "native"
        val fee = req.fee ?: if (tok) TON_JFEE else TON_FEE
        val extra = if (tok) (req.fwd ?: TON_FWD) else BigInteger.ZERO
        val bal = req.tokenBalance
        val gbal = req.gasBalance

        val amt: BigInteger = if (!tok) {
            if (req.amount == "max") {
                require(gbal != null && gbal > fee) { "Not enough TON for the fee" }
                gbal - fee
            } else {
                val a = BigInteger(req.amount)
                require(a > BigInteger.ZERO) { "Bad amount" }
                require(gbal == null || a + fee <= gbal) { "Not enough TON for this amount plus the fee" }
                a
            }
        } else {
            val a = if (req.amount == "max") {
                require(bal != null && bal > BigInteger.ZERO) { "Not enough ${req.tokenSym}" }
                bal
            } else {
                BigInteger(req.amount).also { require(it > BigInteger.ZERO) { "Bad amount" } }
            }
            require(bal == null || a <= bal) { "Not enough ${req.tokenSym}" }
            require(gbal == null || fee + extra <= gbal) { "Not enough TON for the network fee" }
            a
        }

        val toAddr = tonOk(req.to)
        val (ver, stateInit) = resolveWallet(seed32, req.from, req.version)
        val myAddr = stateInit.contractAddress(0)
        val memo = req.memo.take(120)

        val (msgs, mode) = if (!tok) {
            val isMax = req.amount == "max"
            val m = InternalMsg(
                to = toAddr,
                value = if (isMax) BigInteger.ZERO else amt,
                bounce = req.bounce,
                body = if (memo.isNotEmpty()) comment(memo) else Cell.EMPTY,
            )
            listOf(m) to (if (isMax) 128 else 3)
        } else {
            require(req.jettonWallet.isNotEmpty()) { "Missing the jetton wallet" }
            tonOk(req.token)
            val m = InternalMsg(
                to = tonOk(req.jettonWallet),
                value = extra,
                bounce = true,
                body = tonJetBody(amt, toAddr, myAddr, memo, BigInteger.ONE),
            )
            listOf(m) to 3
        }

        val (bocB64, hashHex) = signExternal(seed32, ver, stateInit, req.seqno, req.deployed, req.validUntil, msgs, mode)
        return TonBuildResult(raw = bocB64, hash = hashHex, amount = amt, fee = fee)
    }

    fun signExternal(
        seed32: ByteArray,
        ver: String,
        stateInit: StateInit,
        seqno: Int,
        deployed: Boolean,
        validUntil: Long,
        msgs: List<InternalMsg>,
        sendMode: Int = 3,
    ): Pair<String, String> {
        require(seqno >= 0) { "Missing TON seqno" }
        val maxMsgs = if (ver == "v4") 4 else 255
        require(msgs.isNotEmpty() && msgs.size <= maxMsgs) { "Too many TON messages" }
        val timeout = if (validUntil > 1_600_000_000L) validUntil else (System.currentTimeMillis() / 1000L) + 600L
        val body = if (ver == "v4") {
            createTransferBodyV4R2(seed32, seqno, timeout, msgs, sendMode)
        } else {
            createTransferBodyV5R1(seed32, seqno, timeout, msgs, sendMode)
        }
        val ext = storeExternalIn(stateInit.contractAddress(0), if (seqno == 0 && !deployed) stateInit else null, body)
        return ext.toBocBase64() to ext.hashHex()
    }

    // =========================================================================
    // TonConnect: ton_proof v2, signData (text / binary / cell), sendTransaction
    // =========================================================================

    data class TonProofResult(
        val signature: String,
        val timestamp: Long,
        val domain: String,
        val payload: String,
        val address: String,
    )

    fun tonProof(seedHex: String, domain: String, timestamp: Long, payload: String, from: String, ver: String? = "w5"): TonProofResult {
        val seed32 = KwBytes.unhex(seedHex)
        val (_, stateInit) = resolveWallet(seed32, from, ver)
        val a = stateInit.contractAddress(0)
        val dom = domain.toByteArray(Charsets.UTF_8)
        require(dom.isNotEmpty() && dom.size <= 255) { "Bad app domain" }
        val ts = if (timestamp > 0) timestamp else System.currentTimeMillis() / 1000L
        val msg = KwBytes.concat(
            "ton-proof-item-v2/".toByteArray(Charsets.UTF_8),
            KwBytes.intToBe(a.workChain),
            a.hash,
            KwBytes.intToLe(dom.size),
            dom,
            KwBytes.longToLe(ts),
            payload.toByteArray(Charsets.UTF_8),
        )
        val full = KwBytes.concat(
            byteArrayOf(0xff.toByte(), 0xff.toByte()),
            "ton-connect".toByteArray(Charsets.UTF_8),
            KwBytes.sha256(msg),
        )
        val sig = KwBytes.ed25519Sign(seed32, KwBytes.sha256(full))
        return TonProofResult(
            signature = KwBytes.base64Encode(sig),
            timestamp = ts,
            domain = domain,
            payload = payload,
            address = a.toRawString(),
        )
    }

    data class TonSignDataResult(
        val signature: String,
        val address: String,
        val timestamp: Long,
        val domain: String,
    )

    fun tonSignData(
        seedHex: String,
        type: String, // "text" | "binary" | "cell"
        domain: String,
        timestamp: Long,
        from: String,
        ver: String? = "w5",
        text: String = "",
        bytesB64: String = "",
        schema: String = "",
        cellB64: String = "",
    ): TonSignDataResult {
        require(domain.isNotEmpty()) { "Missing app domain" }
        val seed32 = KwBytes.unhex(seedHex)
        val (_, stateInit) = resolveWallet(seed32, from, ver)
        val a = stateInit.contractAddress(0)
        val ts = if (timestamp > 0) timestamp else System.currentTimeMillis() / 1000L

        val h: ByteArray = if (type == "cell") {
            require(schema.isNotEmpty() && cellB64.isNotEmpty()) { "Bad cell payload" }
            val enc = domain.split('.').reversed().joinToString("") { "$it\u0000" }
            val cell = beginCell()
                .storeUint(0x75569022L, 32)
                .storeUint(KwBytes.crc32(schema.toByteArray(Charsets.UTF_8)), 32)
                .storeUint(ts, 64)
                .storeAddress(a)
                .storeStringRefTail(enc)
                .storeRef(Cell.fromBase64(cellB64))
                .endCell()
            cell.hash()
        } else {
            val data = if (type == "binary") KwBytes.base64Decode(bytesB64) else text.toByteArray(Charsets.UTF_8)
            val db = domain.toByteArray(Charsets.UTF_8)
            val m2 = KwBytes.concat(
                byteArrayOf(0xff.toByte(), 0xff.toByte()),
                "ton-connect/sign-data/".toByteArray(Charsets.UTF_8),
                KwBytes.intToBe(a.workChain),
                a.hash,
                KwBytes.intToBe(db.size),
                db,
                KwBytes.longToBe(ts),
                (if (type == "binary") "bin" else "txt").toByteArray(Charsets.UTF_8),
                KwBytes.intToBe(data.size),
                data,
            )
            KwBytes.sha256(m2)
        }
        val sig = KwBytes.ed25519Sign(seed32, h)
        return TonSignDataResult(
            signature = KwBytes.base64Encode(sig),
            address = a.toRawString(),
            timestamp = ts,
            domain = domain,
        )
    }

    data class DecodedTonBody(
        val kind: String,
        val op: Long? = null,
        val text: String = "",
        val amount: BigInteger? = null,
        val dest: TonAddress? = null,
    )

    fun decodeBody(body: Cell?): DecodedTonBody {
        if (body == null) return DecodedTonBody("plain")
        return try {
            val s = body.beginParse()
            if (s.remainingBits < 32) {
                return DecodedTonBody(if (s.remainingBits > 0 || s.remainingRefs > 0) "data" else "plain")
            }
            val op = s.loadUintBig(32).toLong()
            when (op) {
                0L -> DecodedTonBody("comment", op, text = s.loadStringTail())
                0x0f8a7ea5L -> {
                    s.loadUintBig(64)
                    val amt = s.loadCoins()
                    val dest = s.loadAddress()
                    s.loadMaybeAddress()
                    if (s.loadBit()) s.loadRef()
                    s.loadCoins()
                    val txt = try {
                        val fp = if (s.loadBit()) s.loadRef().beginParse() else s
                        if (fp.remainingBits >= 32 && fp.loadUintBig(32).toLong() == 0L) fp.loadStringTail() else ""
                    } catch (_: Exception) { "" }
                    DecodedTonBody("jetton", op, text = txt, amount = amt, dest = dest)
                }
                0x5fcc3d14L -> {
                    s.loadUintBig(64)
                    val dest = s.loadAddress()
                    DecodedTonBody("nft", op, dest = dest)
                }
                0x595f07bcL -> {
                    s.loadUintBig(64)
                    DecodedTonBody("burn", op, amount = s.loadCoins())
                }
                else -> DecodedTonBody("call", op)
            }
        } catch (_: Exception) {
            DecodedTonBody("data")
        }
    }
}
