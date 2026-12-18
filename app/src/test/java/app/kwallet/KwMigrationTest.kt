package app.kwallet

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.kwallet.crypto.KwBytes
import app.kwallet.crypto.KwVaultCrypto
import app.kwallet.storage.KwLevelDbReader
import app.kwallet.storage.KwMigration
import app.kwallet.storage.KwStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * Verifies one-time first-launch migration from legacy Chromium WebView localStorage
 * (LevelDB .ldb uncompressed + Snappy-compressed SSTables and .log WAL WriteBatches)
 * into native Kwallet storage:
 *  - Encrypted KwDB vault (kw-vault-v1 + kw-vault-data) opens with the user's original PIN.
 *  - Plaintext wallet state (wallet-gen-state-v2) and settings migrate cleanly.
 *  - Old WebView files are NEVER deleted or overwritten (SHA-256 unchanged).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KwMigrationTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        KwMigration.prefs(ctx).edit().clear().commit()
        val store = KwStore.get(ctx)
        store.lockNow()
        store.reloadMeta()
    }

    @Test
    fun `encrypted WebView localStorage migrates, opens with original PIN, and leaves old files untouched`() {
        val dataDir = Files.createTempDirectory("kw_mig_enc").toFile()
        val leveldbDir = File(dataDir, "app_webview/Default/Local Storage/leveldb").apply { mkdirs() }

        val pin = "482910"
        val dek = KwVaultCrypto.randomBytes(32)
        val meta = KwVaultCrypto.wrapDek(pin = pin, dek32 = dek, useTee = false, teeMacFn = null)
        val walletState = JSONObject()
            .put("mnemonic", "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about")
            .put("passphrase", "TREZOR")
            .put("network", "eth")
            .put("seedType", "bip39")
        val pairings = JSONArray().put(JSONObject().put("id", "hw-1").put("name", "Hwallet"))
        val vaultPayload = JSONObject()
            .put("wallet-gen-state-v2", walletState.toString())
            .put("kw-hw-pair", pairings.toString())
            .put("kw-seed-book", JSONObject().put("abc", "Main Seed").toString())
        val encBlob = KwVaultCrypto.encryptVaultMap(dek, vaultPayload.toString())

        // 1. Uncompressed SSTable (.ldb) with older theme + settings
        val sst1Entries = listOf(
            chromiumLsEntry("kw-theme", "dark", seq = 1L),
            chromiumLsEntry("kw-ui", "m3", seq = 2L),
            chromiumLsEntry("kw-pk-label", "standalone", seq = 3L),
            chromiumLsEntry("kw-to-delete", "stale", seq = 4L),
        )
        val sst1File = File(leveldbDir, "000003.ldb").apply {
            writeBytes(buildLevelDbSst(sst1Entries, snappyCompress = false))
        }

        // 2. Snappy-compressed SSTable (.ldb) with encrypted KwDB vault metadata & ciphertext
        val sst2Entries = listOf(
            chromiumLsEntry("kw-vault-v1", meta.toJson().toString(), seq = 5L),
            chromiumLsEntry("kw-vault-data", encBlob, seq = 6L),
        )
        val sst2File = File(leveldbDir, "000005.ldb").apply {
            writeBytes(buildLevelDbSst(sst2Entries, snappyCompress = true))
        }

        // 3. WAL log (.log) overriding kw-theme back to "light", adding UTF-16LE value, and deleting kw-to-delete
        val walOps = listOf(
            WalOp(isPut = true, key = lsKey("kw-theme"), value = encodeUtf16Le("light")),
            WalOp(isPut = true, key = lsKey("kw-lock-after"), value = KwLevelDbReader.encodeChromiumUtf8("120")),
            WalOp(isPut = false, key = lsKey("kw-to-delete"), value = ByteArray(0)),
        )
        val walFile = File(leveldbDir, "000006.log").apply {
            writeBytes(buildLevelDbWal(baseSeq = 10L, ops = walOps))
        }

        // Record SHA-256 of every file in app_webview before migration
        val beforeHashes = mapOf(
            sst1File to KwBytes.hex(KwBytes.sha256(sst1File.readBytes())),
            sst2File to KwBytes.hex(KwBytes.sha256(sst2File.readBytes())),
            walFile to KwBytes.hex(KwBytes.sha256(walFile.readBytes())),
        )

        // Execute migration
        val result = KwMigration.migrateFromDataDir(ctx, dataDir)
        assertTrue("Migration must run", result.ran)
        assertTrue("Migration must verify cleanly: ${result.error}", result.verified)
        assertTrue("Vault must be detected", result.hasVault)
        assertTrue("Migrated keys > 0", result.migratedCount >= 6)

        // Open native KwStore with the user's original PIN
        val store = KwStore.get(ctx)
        store.lockNow()
        store.reloadMeta()
        assertTrue("Store must start locked", store.isLocked())
        assertEquals(KwStore.UnlockResult.WRONG_PIN, store.unlockPin("000000"))
        assertEquals(KwStore.UnlockResult.OK, store.unlockPin(pin))
        assertFalse("Store must be open after correct PIN", store.isLocked())

        // Verify decrypted seed & vault records
        val migratedState = store.loadWalletState()
        assertNotNull(migratedState)
        assertEquals(walletState.getString("mnemonic"), migratedState!!.getString("mnemonic"))
        assertEquals("TREZOR", migratedState.getString("passphrase"))
        assertEquals("hw-1", store.loadPairings().getJSONObject(0).getString("id"))
        assertEquals("Main Seed", store.loadSeedBook().getString("abc"))

        // Verify settings including WAL override, UTF-16LE decoding, and deletion tombstone
        assertEquals("light", store.getTheme())
        assertEquals("m3", store.getUiStyle())
        assertEquals("standalone", store.getPasskeyLabel())
        assertEquals(120, store.getLockAfterSec())
        assertEquals(null, store.getItem("kw-to-delete"))

        // Verify old WebView storage files were NEVER deleted or overwritten
        for ((file, expectedSha) in beforeHashes) {
            assertTrue("Old WebView file must still exist: ${file.name}", file.exists())
            assertEquals("Old WebView file bytes must be untouched: ${file.name}", expectedSha, KwBytes.hex(KwBytes.sha256(file.readBytes())))
        }

        // Verify second launch migration is a no-op
        val second = KwMigration.migrateIfNeeded(ctx)
        assertFalse("Migration must not run twice", second.ran)
        assertTrue(second.verified)

        dataDir.deleteRecursively()
    }

    @Test
    fun `plain unencrypted WebView localStorage migrates and opens directly`() {
        val dataDir = Files.createTempDirectory("kw_mig_plain").toFile()
        val leveldbDir = File(dataDir, "app_webview/Default/Local Storage/leveldb").apply { mkdirs() }

        val plainState = JSONObject()
            .put("mnemonic", "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about")
            .put("passphrase", "")
            .put("network", "btc")
            .toString()

        val sstFile = File(leveldbDir, "000001.ldb").apply {
            writeBytes(
                buildLevelDbSst(
                    listOf(
                        chromiumLsEntry("wallet-gen-state-v2", plainState, seq = 1L),
                        chromiumLsEntry("kw-theme", "light", seq = 2L),
                    ),
                    snappyCompress = false,
                ),
            )
        }
        val beforeHash = KwBytes.hex(KwBytes.sha256(sstFile.readBytes()))

        val result = KwMigration.migrateFromDataDir(ctx, dataDir)
        assertTrue(result.ran)
        assertTrue(result.verified)
        assertTrue(result.hasPlainState)
        assertFalse(result.hasVault)

        val store = KwStore.get(ctx)
        store.lockNow()
        store.reloadMeta()
        assertFalse(store.isLocked())
        assertEquals("btc", store.loadWalletState()?.getString("network"))
        assertEquals(
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about",
            store.loadWalletState()?.getString("mnemonic"),
        )
        assertEquals(beforeHash, KwBytes.hex(KwBytes.sha256(sstFile.readBytes())))

        dataDir.deleteRecursively()
    }

    // =========================================================================
    // Minimal LevelDB SSTable + Snappy + WAL Writers for Testing
    // =========================================================================

    private data class SstEntry(val internalKey: ByteArray, val value: ByteArray)
    private data class WalOp(val isPut: Boolean, val key: ByteArray, val value: ByteArray)

    private fun lsKey(k: String): ByteArray {
        val prefix = "_https://appassets.androidplatform.net\u0000".toByteArray(Charsets.UTF_8)
        return KwBytes.concat(prefix, KwLevelDbReader.encodeChromiumUtf8(k))
    }

    private fun encodeUtf16Le(s: String): ByteArray {
        val u = s.toByteArray(Charsets.UTF_16LE)
        return KwBytes.concat(byteArrayOf(0x00), u)
    }

    private fun chromiumLsEntry(k: String, v: String, seq: Long): SstEntry {
        val userKey = lsKey(k)
        val tag = (seq shl 8) or 1L
        val tagBytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(tag).array()
        return SstEntry(KwBytes.concat(userKey, tagBytes), KwLevelDbReader.encodeChromiumUtf8(v))
    }

    private fun writeVarint64(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while ((v and 0x7fL.inv()) != 0L) {
            out.write(((v and 0x7fL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write((v and 0x7fL).toInt())
    }

    private fun buildBlock(entries: List<Pair<ByteArray, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((k, v) in entries) {
            writeVarint64(out, 0L) // shared
            writeVarint64(out, k.size.toLong())
            writeVarint64(out, v.size.toLong())
            out.write(k)
            out.write(v)
        }
        // 1 restart point at offset 0, num_restarts = 1
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putInt(1).array())
        return out.toByteArray()
    }

    private fun snappyCompressLiterals(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarint64(out, raw.size.toLong())
        var pos = 0
        while (pos < raw.size) {
            val chunk = minOf(60, raw.size - pos)
            out.write(((chunk - 1) shl 2))
            out.write(raw, pos, chunk)
            pos += chunk
        }
        return out.toByteArray()
    }

    private fun buildLevelDbSst(entries: List<SstEntry>, snappyCompress: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        val dataRaw = buildBlock(entries.map { it.internalKey to it.value })
        val dataStored = if (snappyCompress) snappyCompressLiterals(dataRaw) else dataRaw
        val dataOff = out.size().toLong()
        out.write(dataStored)
        out.write(if (snappyCompress) 1 else 0) // compression type
        out.write(ByteArray(4)) // crc placeholder

        // Index block pointing to data block
        val handle = ByteArrayOutputStream()
        writeVarint64(handle, dataOff)
        writeVarint64(handle, dataStored.size.toLong())
        val indexRaw = buildBlock(listOf(entries.last().internalKey to handle.toByteArray()))
        val indexOff = out.size().toLong()
        out.write(indexRaw)
        out.write(0) // uncompressed index
        out.write(ByteArray(4))

        // Footer (48 bytes): metaindex handle (0,0) + index handle + padding + magic
        val footer = ByteArrayOutputStream()
        writeVarint64(footer, 0L)
        writeVarint64(footer, 0L)
        writeVarint64(footer, indexOff)
        writeVarint64(footer, indexRaw.size.toLong())
        while (footer.size() < 40) footer.write(0)
        footer.write(
            ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
                .putLong(-2612334434045855161L) // 0xdb4775248b80fb57u
                .array(),
        )
        out.write(footer.toByteArray())
        return out.toByteArray()
    }

    private fun buildLevelDbWal(baseSeq: Long, ops: List<WalOp>): ByteArray {
        val batch = ByteArrayOutputStream()
        batch.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(baseSeq).array())
        batch.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(ops.size).array())
        for (op in ops) {
            batch.write(if (op.isPut) 1 else 0)
            writeVarint64(batch, op.key.size.toLong())
            batch.write(op.key)
            if (op.isPut) {
                writeVarint64(batch, op.value.size.toLong())
                batch.write(op.value)
            }
        }
        val payload = batch.toByteArray()
        val record = ByteArrayOutputStream()
        record.write(ByteArray(4)) // crc
        record.write(payload.size and 0xff)
        record.write((payload.size ushr 8) and 0xff)
        record.write(1) // FULL record
        record.write(payload)
        return record.toByteArray()
    }
}
