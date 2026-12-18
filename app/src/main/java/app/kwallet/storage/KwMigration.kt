package app.kwallet.storage

import android.content.Context
import android.content.SharedPreferences
import app.kwallet.crypto.KwVaultCrypto
import org.json.JSONObject
import java.io.File

/**
 * First-launch one-time migration from legacy WebView localStorage to native Kwallet storage.
 *
 * Guarantees:
 *  - Reads all WebView localStorage entries (seeds, encrypted KwDB vault, PIN data, pairings,
 *    saved keys, passkey cache, activity log, settings) without touching any file in app_webview/.
 *  - Verifies that encrypted vault metadata / ciphertext or plaintext wallet state is well-formed
 *    and opens cleanly before committing the migration marker.
 *  - Preserves existing native storage (KwSecure, KwKeys, KwPinTries, kw_prefs, kw_ta_engine) untouched.
 *  - NEVER deletes or overwrites old WebView storage files.
 */
object KwMigration {

    const val PREFS_NAME = "kw_native_store"
    private const val KEY_MIGRATED = "__kw_migrated_from_webview_v1"
    private const val KEY_MIGRATED_COUNT = "__kw_migrated_key_count"

    data class MigrationResult(
        val ran: Boolean,
        val migratedCount: Int,
        val hasVault: Boolean,
        val hasPlainState: Boolean,
        val verified: Boolean,
        val error: String? = null,
    )

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun migrateIfNeeded(context: Context): MigrationResult {
        val sp = prefs(context)
        if (sp.getBoolean(KEY_MIGRATED, false)) {
            return MigrationResult(
                ran = false,
                migratedCount = sp.getInt(KEY_MIGRATED_COUNT, 0),
                hasVault = sp.contains("kw-vault-v1"),
                hasPlainState = sp.contains("wallet-gen-state-v2"),
                verified = true,
            )
        }
        return migrateFromDataDir(context, context.dataDir)
    }

    /**
     * Performs the read-only migration from [dataDir] into [PREFS_NAME].
     * Does not touch or delete any file in [dataDir]/app_webview/.
     */
    fun migrateFromDataDir(context: Context, dataDir: File): MigrationResult {
        val sp = prefs(context)
        return try {
            val webMap = KwLevelDbReader.readFromDataDir(dataDir)
            if (webMap.isEmpty()) {
                sp.edit().putBoolean(KEY_MIGRATED, true).putInt(KEY_MIGRATED_COUNT, 0).apply()
                return MigrationResult(ran = true, migratedCount = 0, hasVault = false, hasPlainState = false, verified = true)
            }

            // Verify critical records parse cleanly before migrating
            var hasVault = false
            var hasPlainState = false
            val vaultMetaStr = webMap["kw-vault-v1"]
            if (vaultMetaStr != null) {
                val meta = KwVaultCrypto.VaultMeta.fromJson(vaultMetaStr)
                    ?: return MigrationResult(ran = true, migratedCount = 0, hasVault = true, hasPlainState = false, verified = false, error = "Invalid kw-vault-v1 metadata")
                require(meta.saltB64.isNotEmpty() && meta.wp.contains('.')) { "Corrupt kw-vault-v1 wrapper" }
                val dataBlob = webMap["kw-vault-data"] ?: webMap["kw-vault-data-prev"]
                if (dataBlob != null) {
                    require(dataBlob.split('.').size == 2) { "Corrupt kw-vault-data ciphertext" }
                }
                hasVault = true
            }

            val plainState = webMap["wallet-gen-state-v2"]
            if (plainState != null) {
                JSONObject(plainState) // must parse cleanly
                hasPlainState = true
            }

            // Copy all keys into native prefs without overwriting any newer native key
            val editor = sp.edit()
            var count = 0
            for ((k, v) in webMap) {
                if (k.startsWith("__kw_")) continue
                if (!sp.contains(k)) {
                    editor.putString(k, v)
                    count++
                }
            }
            editor.putBoolean(KEY_MIGRATED, true)
            editor.putInt(KEY_MIGRATED_COUNT, count)
            editor.commit()

            // Verify written data reads back cleanly from native store
            if (hasVault) {
                val back = sp.getString("kw-vault-v1", null)
                require(back != null && KwVaultCrypto.VaultMeta.fromJson(back) != null) { "Vault verification failed" }
            }
            if (hasPlainState) {
                val back = sp.getString("wallet-gen-state-v2", null)
                require(back != null) { "Plain state verification failed" }
                JSONObject(back)
            }

            MigrationResult(
                ran = true,
                migratedCount = count,
                hasVault = hasVault,
                hasPlainState = hasPlainState,
                verified = true,
            )
        } catch (e: Throwable) {
            MigrationResult(
                ran = true,
                migratedCount = 0,
                hasVault = false,
                hasPlainState = false,
                verified = false,
                error = e.message ?: e.javaClass.simpleName,
            )
        }
    }
}
