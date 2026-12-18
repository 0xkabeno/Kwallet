package app.kwallet.storage

import android.content.Context
import android.content.SharedPreferences
import app.kwallet.KwKeys
import app.kwallet.crypto.KwBytes
import app.kwallet.crypto.KwPasskey
import app.kwallet.crypto.KwVaultCrypto
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native drop-in replacement for WebView localStorage + KwDB at-rest encryption.
 *
 * Exact same key names, dual-copy crash-safe encrypted vault (kw-vault-data + kw-vault-data-prev),
 * and sensitive-key partitioning as web/index.html so migrated user data opens seamlessly.
 */
class KwStore private constructor(private val appContext: Context) {

    companion object {
        private const val META_KEY = "kw-vault-v1"
        private const val DATA_KEY = "kw-vault-data"
        private const val PREV_KEY = "kw-vault-data-prev"

        val SENSITIVE_KEYS: Set<String> = setOf(
            "kw-hw-pair",
            "wallet-gen-state-v2",
            "kw-chambers",
            "kw-pk-vault",
            "kw-seed-book",
        )

        @Volatile
        private var instance: KwStore? = null

        fun get(context: Context): KwStore {
            val app = context.applicationContext
            instance?.takeIf { it.appContext === app }?.let { return it }
            return synchronized(this) {
                instance?.takeIf { it.appContext === app }
                    ?: KwStore(app).also { instance = it }
            }
        }
    }

    private val prefs: SharedPreferences = KwMigration.prefs(appContext)
    private var meta: KwVaultCrypto.VaultMeta? = loadMeta()
    private var dekRaw: ByteArray? = null
    private var vaultMap: MutableMap<String, String>? = null

    init {
        KwMigration.migrateIfNeeded(appContext)
        meta = loadMeta()
        syncPasskeyAaguid()
    }

    private fun loadMeta(): KwVaultCrypto.VaultMeta? =
        prefs.getString(META_KEY, null)?.let { KwVaultCrypto.VaultMeta.fromJson(it) }

    fun reloadMeta() {
        meta = loadMeta()
        syncPasskeyAaguid()
    }

    fun syncPasskeyAaguid() {
        val label = getString("kw-pk-label", "google")
        KwPasskey.aaguidProvider = {
            if (label == "standalone") KwPasskey.AAGUID_STANDALONE else KwPasskey.AAGUID_GOOGLE
        }
    }

    // =========================================================================
    // Vault State ("plain" | "locked" | "open")
    // =========================================================================

    fun state(): String = when {
        meta == null -> "plain"
        vaultMap != null -> "open"
        else -> "locked"
    }

    fun isLocked(): Boolean = meta != null && vaultMap == null
    fun isEncrypted(): Boolean = meta != null
    fun hasHardwareTee(): Boolean = meta?.tee == true
    fun hasBiometric(): Boolean = !meta?.wb.isNullOrEmpty()

    fun lockNow() {
        dekRaw?.fill(0)
        dekRaw = null
        vaultMap = null
    }

    // =========================================================================
    // Key-Value Access (auto-routed through encrypted KwDB map for SENSITIVE_KEYS)
    // =========================================================================

    fun getItem(key: String): String? {
        if (meta != null && key in SENSITIVE_KEYS) {
            return vaultMap?.get(key)
        }
        return prefs.getString(key, null)
    }

    fun getString(key: String, default: String = ""): String = getItem(key) ?: default

    fun setItem(key: String, value: String) {
        if (meta != null && key in SENSITIVE_KEYS) {
            val map = vaultMap ?: return
            map[key] = value
            flushVault()
            return
        }
        prefs.edit().putString(key, value).apply()
        if (key == "kw-pk-label") syncPasskeyAaguid()
    }

    fun removeItem(key: String) {
        if (meta != null && key in SENSITIVE_KEYS) {
            val map = vaultMap ?: return
            map.remove(key)
            flushVault()
            return
        }
        prefs.edit().remove(key).apply()
    }

    // =========================================================================
    // KwDB Lifecycle: setPin, unlockPin, enableBio, unlockBio, disable, wipe
    // =========================================================================

    private val teeMacFn: (ByteArray) -> ByteArray? = { raw ->
        try {
            val b64 = KwKeys.mac(raw)
            if (b64.isEmpty()) null else KwBytes.base64Decode(b64)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Enables App Lock (creating the vault from plain keys) or changes the PIN/passcode.
     * Matches KwDB.setPin in web/index.html.
     */
    fun setPin(pin: String, requireTee: Boolean = true) {
        val currentMeta = meta
        if (currentMeta != null && dekRaw == null) throw IllegalStateException("locked")
        val first = currentMeta == null
        val raw = dekRaw ?: KwVaultCrypto.randomBytes(32)
        val teeOk = teeMacFn(ByteArray(32)) != null
        if (requireTee && !teeOk) throw IllegalStateException("tee")

        val newMeta = KwVaultCrypto.wrapDek(
            pin = pin,
            dek32 = raw,
            useTee = teeOk,
            teeMacFn = if (teeOk) teeMacFn else null,
            existingWb = currentMeta?.wb,
        )

        if (!first) {
            prefs.edit().putString(META_KEY, newMeta.toJson().toString()).commit()
            meta = newMeta
            return
        }

        // First-time encryption: move sensitive keys into encrypted blob
        val mm = LinkedHashMap<String, String>()
        for (k in SENSITIVE_KEYS) {
            val v = prefs.getString(k, null)
            if (v != null) mm[k] = v
        }
        val jsonStr = JSONObject(mm as Map<*, *>).toString()
        val encBlob = KwVaultCrypto.encryptVaultMap(raw, jsonStr)
        val ed = prefs.edit()
        ed.putString(DATA_KEY, encBlob)
        ed.putString(META_KEY, newMeta.toJson().toString())
        for (k in SENSITIVE_KEYS) ed.remove(k)
        ed.commit()

        meta = newMeta
        dekRaw = raw
        vaultMap = mm
    }

    enum class UnlockResult { OK, WRONG_PIN, TEE_ERROR, DATA_CORRUPT }

    /**
     * Opens the vault using PIN/passcode (or verifies PIN if already open).
     */
    fun unlockPin(pin: String): UnlockResult {
        val m = meta ?: return UnlockResult.OK
        val raw = try {
            KwVaultCrypto.unwrapDek(pin, m, if (m.tee) teeMacFn else null)
        } catch (e: IllegalStateException) {
            if (e.message == "tee") return UnlockResult.TEE_ERROR
            return UnlockResult.WRONG_PIN
        } catch (_: Throwable) {
            return UnlockResult.WRONG_PIN
        }
        if (vaultMap != null) {
            raw.fill(0)
            return UnlockResult.OK
        }
        return if (openWithDek(raw)) UnlockResult.OK else UnlockResult.DATA_CORRUPT
    }

    fun openWithDek(raw: ByteArray): Boolean {
        val d = prefs.getString(DATA_KEY, null)
        val pv = prefs.getString(PREV_KEY, null)
        if (d == null && pv == null) {
            dekRaw = raw.copyOf()
            vaultMap = LinkedHashMap()
            return true
        }
        val decoded: Pair<JSONObject, Boolean>? = tryDecrypt(raw, d)?.let { it to false }
            ?: tryDecrypt(raw, pv)?.let { it to true }
        if (decoded == null) return false

        val (obj, recovered) = decoded
        val mm = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            mm[k] = obj.getString(k)
        }
        dekRaw = raw.copyOf()
        vaultMap = mm
        if (recovered) flushVault()
        return true
    }

    private fun tryDecrypt(raw: ByteArray, blob: String?): JSONObject? {
        if (blob.isNullOrEmpty()) return null
        return try {
            KwVaultCrypto.decryptVaultMap(raw, blob)
        } catch (_: Throwable) {
            null
        }
    }

    fun getDekBase64ForBio(): String? = dekRaw?.let { KwBytes.base64Encode(it) }

    fun saveBiometricWrappedDek(wrappedB64: String) {
        val m = meta ?: return
        val updated = m.copy(wb = wrappedB64)
        prefs.edit().putString(META_KEY, updated.toJson().toString()).commit()
        meta = updated
    }

    fun clearBiometric() {
        val m = meta
        if (m != null && m.wb != null) {
            val updated = m.copy(wb = null)
            prefs.edit().putString(META_KEY, updated.toJson().toString()).commit()
            meta = updated
        }
        KwKeys.deleteBio()
    }

    fun disableEncryption(): Boolean {
        val m = meta ?: return true
        val map = vaultMap ?: return false
        val ed = prefs.edit()
        for ((k, v) in map) ed.putString(k, v)
        ed.remove(DATA_KEY).remove(PREV_KEY).remove(META_KEY)
        if (!ed.commit()) return false
        dekRaw?.fill(0)
        dekRaw = null
        vaultMap = null
        meta = null
        KwKeys.deleteBio()
        return true
    }

    fun wipeAll() {
        dekRaw?.fill(0)
        dekRaw = null
        vaultMap = null
        meta = null
        val ed = prefs.edit()
        for (k in SENSITIVE_KEYS) ed.remove(k)
        ed.remove(DATA_KEY).remove(PREV_KEY).remove(META_KEY)
            .remove("kw-pin-v1").remove("kw-air-v1").remove("kw-log")
        ed.commit()
        KwKeys.deleteBio()
    }

    private fun flushVault() {
        val raw = dekRaw ?: return
        val map = vaultMap ?: return
        val jsonStr = JSONObject(map as Map<*, *>).toString()
        val encBlob = KwVaultCrypto.encryptVaultMap(raw, jsonStr)
        val cur = prefs.getString(DATA_KEY, null)
        val ed = prefs.edit()
        if (cur != null && cur != encBlob) {
            ed.putString(PREV_KEY, cur)
        }
        ed.putString(DATA_KEY, encBlob)
        ed.commit()
    }

    // =========================================================================
    // Typed Convenience Accessors (Settings, Pairings, Saved Keys, Logs, Backup)
    // =========================================================================

    fun getTheme(): String = getString("kw-theme", "light") // light mode by default!
    fun setTheme(theme: String) = setItem("kw-theme", theme)

    fun getUiStyle(): String = getString("kw-ui", "og") // og | m3 | miuix
    fun setUiStyle(style: String) = setItem("kw-ui", style)

    fun isMaterialYou(): Boolean = getString("kw-myou", "0") == "1"
    fun setMaterialYou(on: Boolean) = setItem("kw-myou", if (on) "1" else "0")

    fun getSoundSet(): String = getString("kw-snd-set", "orig") // orig | off | ...
    fun setSoundSet(set: String) = setItem("kw-snd-set", set)

    fun isSoundMuted(): Boolean = getString("kw-sound", "1") == "0"
    fun setSoundMuted(muted: Boolean) = setItem("kw-sound", if (muted) "0" else "1")

    fun getAppIcon(): String = getString("kw-icon", "lime") // lime | navy
    fun setAppIcon(icon: String) = setItem("kw-icon", icon)

    fun isRequirePinToSign(): Boolean = getString("kw-hw-pin", "0") == "1"
    fun setRequirePinToSign(on: Boolean) = setItem("kw-hw-pin", if (on) "1" else "0")

    fun getLockAfterSec(): Int = getString("kw-lock-after", "60").toIntOrNull() ?: 60
    fun setLockAfterSec(sec: Int) = setItem("kw-lock-after", sec.toString())

    fun isBackupReminderOn(): Boolean = getString("kw-bak-rem", "1") != "0"
    fun setBackupReminderOn(on: Boolean) = setItem("kw-bak-rem", if (on) "1" else "0")

    fun getPasskeyLabel(): String = getString("kw-pk-label", "google") // google | standalone
    fun setPasskeyLabel(label: String) {
        setItem("kw-pk-label", label)
        syncPasskeyAaguid()
    }

    fun getClipClearSec(): Int = getString("kw-clip-sec", "60").toIntOrNull() ?: 60
    fun setClipClearSec(sec: Int) = setItem("kw-clip-sec", sec.toString())

    // Saved private keys vault ("kw-pk-vault")
    fun loadSavedKeys(): JSONArray = try {
        JSONArray(getItem("kw-pk-vault") ?: "[]")
    } catch (_: Throwable) {
        JSONArray()
    }

    fun saveSavedKeys(arr: JSONArray) = setItem("kw-pk-vault", arr.toString())

    // Hwallet pairings ("kw-hw-pair")
    fun loadPairings(): JSONArray = try {
        val raw = getItem("kw-hw-pair") ?: "[]"
        if (raw.trimStart().startsWith("[")) JSONArray(raw)
        else JSONObject(raw).optJSONArray("list") ?: JSONArray()
    } catch (_: Throwable) {
        JSONArray()
    }

    fun savePairings(arr: JSONArray) = setItem("kw-hw-pair", arr.toString())

    // Air-gap QR pairings ("kw-air-v1")
    fun loadAirGap(): JSONArray = try {
        JSONArray(getItem("kw-air-v1") ?: "[]")
    } catch (_: Throwable) {
        JSONArray()
    }

    fun saveAirGap(arr: JSONArray) = setItem("kw-air-v1", arr.toString())

    // Seed book / names ("kw-seed-book")
    fun loadSeedBook(): JSONObject = try {
        JSONObject(getItem("kw-seed-book") ?: "{}")
    } catch (_: Throwable) {
        JSONObject()
    }

    fun saveSeedBook(obj: JSONObject) = setItem("kw-seed-book", obj.toString())

    // Activity log ("kw-log")
    fun loadActivityLog(): JSONArray = try {
        JSONArray(getItem("kw-log") ?: "[]")
    } catch (_: Throwable) {
        JSONArray()
    }

    fun appendActivityLog(action: String, detail: String = "") {
        val arr = loadActivityLog()
        val entry = JSONObject()
            .put("t", System.currentTimeMillis())
            .put("a", action)
            .put("d", detail)
        val out = JSONArray()
        out.put(entry)
        val limit = minOf(arr.length(), 199)
        for (i in 0 until limit) out.put(arr.get(i))
        setItem("kw-log", out.toString())
    }

    fun clearActivityLog() = removeItem("kw-log")

    // Main wallet generator state ("wallet-gen-state-v2")
    fun loadWalletState(): JSONObject? = try {
        getItem("wallet-gen-state-v2")?.let { JSONObject(it) }
    } catch (_: Throwable) {
        null
    }

    fun saveWalletState(obj: JSONObject) = setItem("wallet-gen-state-v2", obj.toString())
}
