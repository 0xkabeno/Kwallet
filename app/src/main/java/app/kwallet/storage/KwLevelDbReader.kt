package app.kwallet.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin, strictly READ-ONLY reader for Chromium WebView localStorage (LevelDB + legacy SQLite).
 *
 * Reads:
 *   - <appDataDir>/app_webview/Default/Local Storage/leveldb/  (*.ldb, *.sst, *.log)
 *   - <appDataDir>/app_webview/Local Storage/leveldb/
 *   - <appDataDir>/app_webview/Local Storage/https_appassets.androidplatform.net_0.localstorage (SQLite fallback)
 *
 * NEVER creates, modifies, locks, or deletes any file in app_webview/.
 */
object KwLevelDbReader {

    private const val LEVELDB_FOOTER_MAGIC: Long = -2612334434045855161L // 0xdb4775248b80fb57u
    private const val LEVELDB_FOOTER_SIZE = 48
    private const val LOG_BLOCK_SIZE = 32768
    private const val LOG_HEADER_SIZE = 7

    private const val TARGET_ORIGIN = "https://appassets.androidplatform.net"

    private data class Record(
        val seq: Long,
        val isPut: Boolean,
        val value: ByteArray,
    )

    /**
     * Reads all localStorage key-value pairs for the Kwallet WebView origin from the app's data directory.
     */
    fun readWebViewLocalStorage(context: Context): Map<String, String> {
        val dataDir = context.dataDir
        return readFromDataDir(dataDir)
    }

    /**
     * Testable entrypoint that reads from an arbitrary app data directory.
     */
    fun readFromDataDir(dataDir: File): Map<String, String> {
        val candidates = listOf(
            File(dataDir, "app_webview/Default/Local Storage/leveldb"),
            File(dataDir, "app_webview/Local Storage/leveldb"),
        )
        val merged = LinkedHashMap<String, String>()
        for (dir in candidates) {
            if (dir.isDirectory) {
                val map = readLevelDbDir(dir)
                if (map.isNotEmpty()) {
                    merged.putAll(map)
                    break
                }
            }
        }
        if (merged.isEmpty()) {
            val sqliteCandidates = listOf(
                File(dataDir, "app_webview/Default/Local Storage/https_appassets.androidplatform.net_0.localstorage"),
                File(dataDir, "app_webview/Local Storage/https_appassets.androidplatform.net_0.localstorage"),
            )
            for (dbFile in sqliteCandidates) {
                if (dbFile.isFile) {
                    merged.putAll(readLegacySqlite(dbFile))
                    if (merged.isNotEmpty()) break
                }
            }
        }
        return merged
    }

    /**
     * Reads all Chromium LocalStorage entries from a LevelDB directory without modifying any file.
     */
    fun readLevelDbDir(dir: File): Map<String, String> {
        val files = dir.listFiles() ?: return emptyMap()
        // key bytes (as hex string for Map equality) -> latest Record by highest sequence number
        val latest = HashMap<ByteArrayKey, Record>()

        fun applyEntry(userKey: ByteArray, seq: Long, isPut: Boolean, value: ByteArray) {
            val k = ByteArrayKey(userKey)
            val prev = latest[k]
            if (prev == null || seq >= prev.seq) {
                latest[k] = Record(seq, isPut, value)
            }
        }

        // 1. Read all SSTables (.ldb, .sst) sorted by file number ascending
        val tables = files.filter { it.isFile && (it.name.endsWith(".ldb") || it.name.endsWith(".sst")) }
            .sortedBy { fileNum(it.name) }
        for (f in tables) {
            try {
                readSstTable(f.readBytes(), ::applyEntry)
            } catch (_: Throwable) {
                // Skip unreadable/corrupt table without crashing migration
            }
        }

        // 2. Read all WAL logs (.log) sorted by file number ascending (newer writes override older SSTs)
        val logs = files.filter { it.isFile && it.name.endsWith(".log") }
            .sortedBy { fileNum(it.name) }
        for (f in logs) {
            try {
                readWalLog(f.readBytes(), ::applyEntry)
            } catch (_: Throwable) {
                // Skip truncated/unreadable log tail
            }
        }

        // 3. Extract entries belonging to Kwallet's origin (_https://appassets.androidplatform.net\x00<key>)
        val targetPrefix = "_$TARGET_ORIGIN\u0000".toByteArray(Charsets.UTF_8)
        val out = LinkedHashMap<String, String>()
        val fallbackOut = LinkedHashMap<String, String>()

        for ((k, rec) in latest) {
            if (!rec.isPut) continue
            val rawKey = k.bytes
            if (startsWith(rawKey, targetPrefix)) {
                val keyPayload = rawKey.copyOfRange(targetPrefix.size, rawKey.size)
                val keyStr = decodeChromiumString(keyPayload)
                val valStr = decodeChromiumString(rec.value)
                out[keyStr] = valStr
            } else if (rawKey.isNotEmpty() && rawKey[0] == '_'.code.toByte()) {
                // Fallback: single-origin WebView stored under file:// or another local origin
                val nul = rawKey.indexOf(0.toByte())
                if (nul > 1 && nul < rawKey.size - 1) {
                    val keyPayload = rawKey.copyOfRange(nul + 1, rawKey.size)
                    val keyStr = decodeChromiumString(keyPayload)
                    val valStr = decodeChromiumString(rec.value)
                    fallbackOut[keyStr] = valStr
                }
            }
        }
        return if (out.isNotEmpty()) out else fallbackOut
    }

    private fun fileNum(name: String): Long =
        name.substringBefore('.').toLongOrNull() ?: 0L

    private fun startsWith(data: ByteArray, prefix: ByteArray): Boolean {
        if (data.size < prefix.size) return false
        for (i in prefix.indices) if (data[i] != prefix[i]) return false
        return true
    }

    /**
     * Chromium LocalStorage prefixes string keys/values with:
     *   0x01 -> Latin-1 / UTF-8 single-byte string
     *   0x00 -> UTF-16LE string
     */
    fun decodeChromiumString(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return when (bytes[0].toInt() and 0xff) {
            0x01 -> String(bytes, 1, bytes.size - 1, Charsets.UTF_8)
            0x00 -> {
                val len = bytes.size - 1
                if (len <= 0) "" else String(bytes, 1, len - (len and 1), Charsets.UTF_16LE)
            }
            else -> String(bytes, Charsets.UTF_8)
        }
    }

    fun encodeChromiumUtf8(s: String): ByteArray {
        val u = s.toByteArray(Charsets.UTF_8)
        val out = ByteArray(1 + u.size)
        out[0] = 0x01
        System.arraycopy(u, 0, out, 1, u.size)
        return out
    }

    // =========================================================================
    // LevelDB SSTable (.ldb / .sst) Reader
    // =========================================================================

    private fun readSstTable(file: ByteArray, onEntry: (ByteArray, Long, Boolean, ByteArray) -> Unit) {
        if (file.size < LEVELDB_FOOTER_SIZE) return
        val footerStart = file.size - LEVELDB_FOOTER_SIZE
        val magic = ByteBuffer.wrap(file, file.size - 8, 8).order(ByteOrder.LITTLE_ENDIAN).long
        if (magic != LEVELDB_FOOTER_MAGIC) return

        var pos = footerStart
        // Skip metaindex handle (2 varints)
        pos = readVarint64(file, pos).second
        pos = readVarint64(file, pos).second
        // Read index block handle (offset, size)
        val (idxOff, p1) = readVarint64(file, pos)
        val (idxSize, _) = readVarint64(file, p1)
        val indexBlock = readBlock(file, idxOff.toInt(), idxSize.toInt()) ?: return

        // Iterate index entries; each value is a BlockHandle pointing to a Data Block
        iterateBlock(indexBlock) { _, handleBytes ->
            val (dataOff, dp1) = readVarint64(handleBytes, 0)
            val (dataSize, _) = readVarint64(handleBytes, dp1)
            val dataBlock = readBlock(file, dataOff.toInt(), dataSize.toInt()) ?: return@iterateBlock
            iterateBlock(dataBlock) { internalKey, value ->
                if (internalKey.size >= 8) {
                    val userKey = internalKey.copyOfRange(0, internalKey.size - 8)
                    val tag = ByteBuffer.wrap(internalKey, internalKey.size - 8, 8)
                        .order(ByteOrder.LITTLE_ENDIAN).long
                    val type = (tag and 0xffL).toInt()
                    val seq = tag ushr 8
                    if (type == 1 || type == 0) {
                        onEntry(userKey, seq, type == 1, value)
                    }
                }
            }
        }
    }

    private fun readBlock(file: ByteArray, offset: Int, size: Int): ByteArray? {
        if (offset < 0 || size < 0 || offset + size + 5 > file.size) return null
        val raw = file.copyOfRange(offset, offset + size)
        val compressionType = file[offset + size].toInt() and 0xff
        return when (compressionType) {
            0 -> raw // kNoCompression
            1 -> snappyDecompress(raw) // kSnappyCompression
            else -> null
        }
    }

    private fun iterateBlock(block: ByteArray, onEntry: (ByteArray, ByteArray) -> Unit) {
        if (block.size < 4) return
        val numRestarts = ByteBuffer.wrap(block, block.size - 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val dataLimit = block.size - 4 - numRestarts * 4
        if (numRestarts < 0 || dataLimit < 0) return

        var pos = 0
        var prevKey = ByteArray(0)
        while (pos < dataLimit) {
            val (sharedL, p1) = readVarint64(block, pos)
            val (nonSharedL, p2) = readVarint64(block, p1)
            val (valLenL, p3) = readVarint64(block, p2)
            val shared = sharedL.toInt()
            val nonShared = nonSharedL.toInt()
            val valLen = valLenL.toInt()
            if (shared < 0 || nonShared < 0 || valLen < 0 || shared > prevKey.size || p3 + nonShared + valLen > dataLimit) break

            val key = ByteArray(shared + nonShared)
            if (shared > 0) System.arraycopy(prevKey, 0, key, 0, shared)
            if (nonShared > 0) System.arraycopy(block, p3, key, shared, nonShared)
            val value = block.copyOfRange(p3 + nonShared, p3 + nonShared + valLen)
            onEntry(key, value)
            prevKey = key
            pos = p3 + nonShared + valLen
        }
    }

    // =========================================================================
    // LevelDB WAL Log (.log) Reader
    // =========================================================================

    private fun readWalLog(file: ByteArray, onEntry: (ByteArray, Long, Boolean, ByteArray) -> Unit) {
        var blockOffset = 0
        val pending = ByteArrayOutputStream()
        var inFragment = false

        while (blockOffset < file.size) {
            val blockEnd = minOf(blockOffset + LOG_BLOCK_SIZE, file.size)
            var pos = blockOffset
            while (pos + LOG_HEADER_SIZE <= blockEnd) {
                val len = (file[pos + 4].toInt() and 0xff) or ((file[pos + 5].toInt() and 0xff) shl 8)
                val type = file[pos + 6].toInt() and 0xff
                pos += LOG_HEADER_SIZE
                if (type == 0) break // zero padding at end of block
                if (pos + len > blockEnd) break
                val frag = file.copyOfRange(pos, pos + len)
                pos += len
                when (type) {
                    1 -> { // FULL
                        pending.reset()
                        inFragment = false
                        parseWriteBatch(frag, onEntry)
                    }
                    2 -> { // FIRST
                        pending.reset()
                        pending.write(frag)
                        inFragment = true
                    }
                    3 -> { // MIDDLE
                        if (inFragment) pending.write(frag)
                    }
                    4 -> { // LAST
                        if (inFragment) {
                            pending.write(frag)
                            inFragment = false
                            parseWriteBatch(pending.toByteArray(), onEntry)
                            pending.reset()
                        }
                    }
                }
            }
            blockOffset += LOG_BLOCK_SIZE
        }
    }

    private fun parseWriteBatch(batch: ByteArray, onEntry: (ByteArray, Long, Boolean, ByteArray) -> Unit) {
        if (batch.size < 12) return
        val bb = ByteBuffer.wrap(batch, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
        var seq = bb.long
        val count = bb.int
        var pos = 12
        for (i in 0 until count) {
            if (pos >= batch.size) break
            val tag = batch[pos++].toInt() and 0xff
            val (kLenL, p1) = readVarint64(batch, pos)
            val kLen = kLenL.toInt()
            if (p1 + kLen > batch.size) break
            val key = batch.copyOfRange(p1, p1 + kLen)
            pos = p1 + kLen
            when (tag) {
                1 -> { // kTypeValue
                    val (vLenL, p2) = readVarint64(batch, pos)
                    val vLen = vLenL.toInt()
                    if (p2 + vLen > batch.size) break
                    val value = batch.copyOfRange(p2, p2 + vLen)
                    pos = p2 + vLen
                    onEntry(key, seq, true, value)
                }
                0 -> { // kTypeDeletion
                    onEntry(key, seq, false, ByteArray(0))
                }
                else -> break
            }
            seq++
        }
    }

    // =========================================================================
    // Snappy Decompressor (RFC / Google Snappy format used by LevelDB)
    // =========================================================================

    fun snappyDecompress(input: ByteArray): ByteArray {
        val (uncompLenL, startPos) = readVarint64(input, 0)
        val uncompLen = uncompLenL.toInt()
        require(uncompLen >= 0 && uncompLen <= 64 * 1024 * 1024) { "Invalid snappy length: $uncompLen" }
        val out = ByteArray(uncompLen)
        var ip = startPos
        var op = 0

        while (ip < input.size && op < uncompLen) {
            val tag = input[ip++].toInt() and 0xff
            when (tag and 0x03) {
                0 -> { // Literal
                    var len = (tag ushr 2) + 1
                    if (len > 60) {
                        val extraBytes = len - 60
                        len = 0
                        for (i in 0 until extraBytes) {
                            len = len or ((input[ip++].toInt() and 0xff) shl (8 * i))
                        }
                        len += 1
                    }
                    System.arraycopy(input, ip, out, op, len)
                    ip += len
                    op += len
                }
                1 -> { // Copy with 1-byte offset
                    val len = ((tag ushr 2) and 0x07) + 4
                    val off = ((tag and 0xe0) shl 3) or (input[ip++].toInt() and 0xff)
                    copyOverlap(out, op, off, len)
                    op += len
                }
                2 -> { // Copy with 2-byte offset
                    val len = (tag ushr 2) + 1
                    val off = (input[ip].toInt() and 0xff) or ((input[ip + 1].toInt() and 0xff) shl 8)
                    ip += 2
                    copyOverlap(out, op, off, len)
                    op += len
                }
                3 -> { // Copy with 4-byte offset
                    val len = (tag ushr 2) + 1
                    val off = (input[ip].toInt() and 0xff) or
                        ((input[ip + 1].toInt() and 0xff) shl 8) or
                        ((input[ip + 2].toInt() and 0xff) shl 16) or
                        ((input[ip + 3].toInt() and 0xff) shl 24)
                    ip += 4
                    copyOverlap(out, op, off, len)
                    op += len
                }
            }
        }
        return if (op == uncompLen) out else out.copyOf(op)
    }

    private fun copyOverlap(out: ByteArray, op: Int, off: Int, len: Int) {
        require(off > 0 && off <= op) { "Bad snappy copy offset" }
        var dst = op
        var src = op - off
        repeat(len) { out[dst++] = out[src++] }
    }

    private fun readVarint64(data: ByteArray, start: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var pos = start
        while (pos < data.size && shift < 64) {
            val b = data[pos++].toInt() and 0xff
            result = result or ((b and 0x7f).toLong() shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        return result to pos
    }

    // =========================================================================
    // Legacy SQLite .localstorage fallback (read-only)
    // =========================================================================

    private fun readLegacySqlite(dbFile: File): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            db.rawQuery("SELECT key, value FROM ItemTable", null).use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(0) ?: continue
                    val blob = c.getBlob(1) ?: continue
                    val value = String(blob, Charsets.UTF_16LE)
                    out[key] = value
                }
            }
        } catch (_: Throwable) {
            // Ignore
        } finally {
            try { db?.close() } catch (_: Throwable) {}
        }
        return out
    }

    private class ByteArrayKey(val bytes: ByteArray) {
        override fun equals(other: Any?): Boolean = other is ByteArrayKey && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }
}
