package app.kwallet.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kwallet.HarkNative
import app.kwallet.KwCrash
import app.kwallet.KwLinkState
import app.kwallet.KwSecure
import app.kwallet.crypto.KwBytes
import app.kwallet.crypto.KwDerive
import app.kwallet.crypto.KwSeeds
import app.kwallet.crypto.KwVaultCrypto
import app.kwallet.storage.KwStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Full state controller for Kwallet's main wallet screen, settings, vault, pairings,
 * air-gap QR, and modals. Mirrors web/index.html 1:1.
 */
class KwWalletModel(private val appContext: Context) {

    companion object {
        const val PAGE_SIZE = 6

        val CHAINS = listOf(
            ChainMeta("eth", "ETH", "Ethereum / EVM"),
            ChainMeta("sol", "SOL", "Solana"),
            ChainMeta("btc", "BTC", "Bitcoin"),
            ChainMeta("trx", "TRX", "Tron"),
            ChainMeta("sui", "SUI", "Sui"),
            ChainMeta("xrp", "XRP", "XRP Ledger"),
            ChainMeta("ada", "ADA", "Cardano"),
            ChainMeta("near", "NEAR", "NEAR"),
            ChainMeta("icp", "ICP", "Internet Computer"),
            ChainMeta("ton", "TON", "TON"),
            ChainMeta("xmr", "XMR", "Monero"),
        )

        val WORD_COUNTS = listOf(
            WordCountOpt(12, "12 words", "bip39"),
            WordCountOpt(15, "15 words", "bip39"),
            WordCountOpt(18, "18 words", "bip39"),
            WordCountOpt(21, "21 words", "bip39"),
            WordCountOpt(24, "24 words", "bip39"),
            WordCountOpt(16, "16 · POLY", "poly"),
            WordCountOpt(25, "25 · XMR", "xmr"),
        )
    }

    data class ChainMeta(val id: String, val badge: String, val label: String)
    data class WordCountOpt(val count: Int, val label: String, val kind: String)

    data class AddressRow(
        val index: Int,
        val path: String,
        val address: String,
        val privateKey: String,
        val clickOrder: Int? = null,
    )

    data class SavedKeyItem(
        val id: String,
        val label: String,
        val chain: String,
        val address: String,
        val privateKey: String,
        val createdAt: Long,
    )

    data class PairingItem(
        val id: String,
        val label: String,
        val sid: String,
        val seedType: String,
        val mnemonic: String,
        val passphrase: String,
        val addrs: Map<String, String>,
        val tonV4: String = "",
        val createdAt: Long = 0L,
    )

    data class AirGapItem(
        val id: String,
        val label: String,
        val sid: String,
        val xfp: String,
        val seedType: String,
        val mnemonic: String,
        val passphrase: String,
        val addrs: Map<String, String>,
        val tonV4: String = "",
        val createdAt: Long = 0L,
    )

    data class FindHit(
        val index: Int,
        val path: String,
        val address: String,
        val privateKey: String,
    )

    val store: KwStore = KwStore.get(appContext)
    val nativeHelper: HarkNative = HarkNative(appContext)

    // UI settings
    var themePref by mutableStateOf(store.getTheme())
    var uiStyle by mutableStateOf(store.getUiStyle())
    var materialYou by mutableStateOf(store.isMaterialYou())
    var soundMuted by mutableStateOf(store.isSoundMuted())
    var appIcon by mutableStateOf(nativeHelper.appIcon())
    var requirePinToSign by mutableStateOf(store.isRequirePinToSign())
    var lockAfterSec by mutableIntStateOf(store.getLockAfterSec())
    var clipClearSec by mutableIntStateOf(store.getClipClearSec())
    var backupReminderOn by mutableStateOf(store.isBackupReminderOn())
    var passkeyLabel by mutableStateOf(store.getPasskeyLabel())

    // Splash / lock / navigation
    var showSplash by mutableStateOf(true)
    var isLocked by mutableStateOf(store.isLocked())
    var showSettings by mutableStateOf(false)
    var toastMsg by mutableStateOf<String?>(null)
    var crashReport by mutableStateOf(KwCrash.read(appContext).ifEmpty { null })

    // Main generator state
    var currentNetwork by mutableStateOf("eth")
    var wordCount by mutableIntStateOf(12)
    var seedType by mutableStateOf("bip39") // bip39 | xmr | poly
    var currentMnemonic by mutableStateOf("")
    var currentPassphrase by mutableStateOf("")
    var hideMode by mutableStateOf(false) // Hide = locked mode
    var importMode by mutableStateOf(false)
    var importInput by mutableStateOf("")
    var pathTemplate by mutableStateOf(KwDerive.DEFAULT_PATHS["eth"]!!)
    var startIndex by mutableIntStateOf(0)
    var showPathFind by mutableStateOf(false)
    var findQuery by mutableStateOf("")
    var findHits = mutableStateListOf<FindHit>()
    var findBusy by mutableStateOf(false)

    // Seed identity & history
    var seedId by mutableStateOf("")
    var seedName by mutableStateOf("")
    private val history = mutableListOf<HistorySnap>()
    private var historyPos = -1

    data class HistorySnap(val mnemonic: String, val passphrase: String, val seedType: String, val wordCount: Int)

    // Derived rows & reveal state
    var rows = mutableStateListOf<AddressRow>()
    var revealedIndex by mutableStateOf<Int?>(null)
    private val clickOrderMap = HashMap<String, Int>()
    private var clickCounter = 0

    // Saved keys, pairings, air-gap, logs
    var savedKeys = mutableStateListOf<SavedKeyItem>()
    var pairings = mutableStateListOf<PairingItem>()
    var airGapList = mutableStateListOf<AirGapItem>()

    val canUndo: Boolean get() = historyPos > 0
    val canRedo: Boolean get() = historyPos >= 0 && historyPos < history.lastIndex

    init {
        if (!isLocked) {
            loadAfterUnlock()
        }
    }

    fun showToast(msg: String) {
        toastMsg = msg
    }

    fun loadAfterUnlock() {
        isLocked = false
        themePref = store.getTheme()
        uiStyle = store.getUiStyle()
        materialYou = store.isMaterialYou()
        soundMuted = store.isSoundMuted()
        requirePinToSign = store.isRequirePinToSign()
        lockAfterSec = store.getLockAfterSec()
        clipClearSec = store.getClipClearSec()
        backupReminderOn = store.isBackupReminderOn()
        passkeyLabel = store.getPasskeyLabel()
        store.syncPasskeyAaguid()

        val saved = store.loadWalletState()
        if (saved != null) {
            currentNetwork = saved.optString("network", "eth").ifEmpty { "eth" }
            wordCount = saved.optInt("wordCount", 12)
            seedType = saved.optString("seedType", "bip39").ifEmpty { "bip39" }
            currentMnemonic = saved.optString("mnemonic", "")
            currentPassphrase = saved.optString("passphrase", "")
            startIndex = saved.optInt("startIndex", 0).coerceAtLeast(0)
            pathTemplate = saved.optString("pathTpl", "").ifEmpty { KwDerive.defaultPathFor(currentNetwork) }
            if (currentMnemonic.isNotEmpty()) {
                pushHistory(currentMnemonic, currentPassphrase, seedType, wordCount, persist = false)
            }
        }
        reloadCollections()
        if (currentMnemonic.isEmpty()) {
            generateSeed(wordCount, seedType)
        } else {
            refreshDerived()
        }
    }

    fun reloadCollections() {
        savedKeys.clear()
        val skArr = store.loadSavedKeys()
        for (i in 0 until skArr.length()) {
            val o = skArr.optJSONObject(i) ?: continue
            savedKeys.add(
                SavedKeyItem(
                    id = o.optString("id", i.toString()),
                    label = o.optString("label", o.optString("name", "Key")),
                    chain = o.optString("chain", "eth"),
                    address = o.optString("address", o.optString("addr", "")),
                    privateKey = o.optString("privateKey", o.optString("pk", "")),
                    createdAt = o.optLong("createdAt", o.optLong("t", 0L)),
                )
            )
        }
        pairings.clear()
        val pArr = store.loadPairings()
        for (i in 0 until pArr.length()) {
            val o = pArr.optJSONObject(i) ?: continue
            val addrsObj = o.optJSONObject("addrs")
            val addrs = mutableMapOf<String, String>()
            if (addrsObj != null) {
                val it = addrsObj.keys()
                while (it.hasNext()) { val k = it.next(); addrs[k] = addrsObj.optString(k, "") }
            }
            pairings.add(
                PairingItem(
                    id = o.optString("id", ""),
                    label = o.optString("label", "Wallet ${i + 1}"),
                    sid = o.optString("sid", ""),
                    seedType = o.optString("seedType", "bip39"),
                    mnemonic = o.optString("m", ""),
                    passphrase = o.optString("p", ""),
                    addrs = addrs,
                    tonV4 = o.optString("tonV4", ""),
                    createdAt = o.optLong("at", 0L),
                )
            )
        }
        airGapList.clear()
        val aArr = store.loadAirGap()
        for (i in 0 until aArr.length()) {
            val o = aArr.optJSONObject(i) ?: continue
            val addrsObj = o.optJSONObject("addrs")
            val addrs = mutableMapOf<String, String>()
            if (addrsObj != null) {
                val it = addrsObj.keys()
                while (it.hasNext()) { val k = it.next(); addrs[k] = addrsObj.optString(k, "") }
            }
            airGapList.add(
                AirGapItem(
                    id = o.optString("id", ""),
                    label = o.optString("label", "Air-gap ${i + 1}"),
                    sid = o.optString("sid", ""),
                    xfp = o.optString("xfp", ""),
                    seedType = o.optString("seedType", "bip39"),
                    mnemonic = o.optString("m", ""),
                    passphrase = o.optString("p", ""),
                    addrs = addrs,
                    tonV4 = o.optString("tonV4", ""),
                    createdAt = o.optLong("at", 0L),
                )
            )
        }
    }

    fun generateSeed(words: Int = wordCount, type: String = seedType) {
        wordCount = words
        seedType = type
        currentPassphrase = ""
        currentMnemonic = when (type) {
            "xmr" -> {
                currentNetwork = "xmr"
                pathTemplate = KwDerive.defaultPathFor("xmr")
                KwSeeds.generateXmr25()
            }
            "poly" -> {
                currentNetwork = "xmr"
                pathTemplate = KwDerive.defaultPathFor("xmr")
                KwSeeds.generatePolyseed16()
            }
            else -> KwSeeds.generateBip39(words)
        }
        importMode = false
        startIndex = 0
        revealedIndex = null
        pushHistory(currentMnemonic, currentPassphrase, seedType, wordCount, persist = true)
        refreshDerived()
        KwSound.play(appContext, "gen", soundMuted)
        nativeHelper.vibrate("[14]")
        store.appendActivityLog("Generate", "$words-word ${type.uppercase()} ($seedId)")
    }

    fun importSeed(raw: String): String? {
        val cleaned = raw.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        val kind = when {
            words.size == 25 && KwSeeds.isValidXmr25(cleaned) -> "xmr"
            words.size == 16 && KwSeeds.isValidPolyseed(cleaned) -> "poly"
            words.size in listOf(12, 15, 18, 21, 24) && KwSeeds.isValidBip39(cleaned) -> "bip39"
            else -> return "Invalid seed phrase (${words.size} words). Check spelling and checksum."
        }
        seedType = kind
        wordCount = words.size
        currentMnemonic = cleaned
        if (kind == "xmr" || kind == "poly") {
            currentNetwork = "xmr"
            pathTemplate = KwDerive.defaultPathFor("xmr")
        }
        importMode = false
        importInput = ""
        startIndex = 0
        revealedIndex = null
        pushHistory(currentMnemonic, currentPassphrase, seedType, wordCount, persist = true)
        refreshDerived()
        KwSound.play(appContext, "ok", soundMuted)
        store.appendActivityLog("Import", "${words.size}-word ${kind.uppercase()} ($seedId)")
        return null
    }

    fun undo() {
        if (!canUndo) return
        historyPos--
        applySnap(history[historyPos])
    }

    fun redo() {
        if (!canRedo) return
        historyPos++
        applySnap(history[historyPos])
    }

    private fun applySnap(s: HistorySnap) {
        currentMnemonic = s.mnemonic
        currentPassphrase = s.passphrase
        seedType = s.seedType
        wordCount = s.wordCount
        if (seedType != "bip39") currentNetwork = "xmr"
        startIndex = 0
        revealedIndex = null
        persistWalletState()
        refreshDerived()
    }

    private fun pushHistory(m: String, p: String, t: String, wc: Int, persist: Boolean) {
        while (history.size > historyPos + 1) history.removeAt(history.lastIndex)
        history.add(HistorySnap(m, p, t, wc))
        if (history.size > 200) history.removeAt(0)
        historyPos = history.lastIndex
        if (persist) persistWalletState()
    }

    fun selectChain(net: String) {
        if (seedType != "bip39" && net != "xmr") {
            showToast("25-word / Polyseed seeds derive Monero only")
            return
        }
        currentNetwork = net
        pathTemplate = KwDerive.defaultPathFor(net)
        startIndex = 0
        revealedIndex = null
        findHits.clear()
        persistWalletState()
        refreshDerived()
        KwSound.play(appContext, "tap", soundMuted)
    }

    fun updatePassphrase(pp: String) {
        currentPassphrase = pp
        startIndex = 0
        revealedIndex = null
        pushHistory(currentMnemonic, currentPassphrase, seedType, wordCount, persist = true)
        refreshDerived()
    }

    fun updatePathTemplate(tpl: String) {
        pathTemplate = tpl.trim().ifEmpty { KwDerive.defaultPathFor(currentNetwork) }
        startIndex = 0
        revealedIndex = null
        persistWalletState()
        refreshDerived()
    }

    fun setSeedNameForCurrent(name: String) {
        if (seedId.isEmpty()) return
        val book = store.loadSeedBook()
        val trimmed = name.trim()
        if (trimmed.isEmpty()) book.remove(seedId) else book.put(seedId, trimmed)
        store.saveSeedBook(book)
        seedName = trimmed
    }

    fun prevPage() {
        if (startIndex >= PAGE_SIZE) {
            startIndex -= PAGE_SIZE
            revealedIndex = null
            persistWalletState()
            refreshDerived()
        }
    }

    fun nextPage() {
        startIndex += PAGE_SIZE
        revealedIndex = null
        persistWalletState()
        refreshDerived()
    }

    fun refreshDerived() {
        rows.clear()
        if (currentMnemonic.isEmpty()) {
            seedId = ""
            seedName = ""
            return
        }
        try {
            seedId = KwSeeds.seedId(currentMnemonic, currentPassphrase, seedType)
            seedName = store.loadSeedBook().optString(seedId, "")
            val ctx = buildDeriveContext(currentNetwork, pathTemplate) ?: return
            for (offset in 0 until PAGE_SIZE) {
                val idx = startIndex + offset
                val d = KwDerive.derive(ctx, idx, includePrivateKey = true)
                val key = "$currentNetwork:$idx:${d.address}"
                rows.add(
                    AddressRow(
                        index = idx,
                        path = d.path,
                        address = d.address,
                        privateKey = d.privateKey,
                        clickOrder = clickOrderMap[key],
                    )
                )
            }
        } catch (e: Throwable) {
            showToast(e.message ?: "Derivation error")
        }
    }

    private fun buildDeriveContext(net: String, tpl: String): KwDerive.DeriveContext? {
        return when (seedType) {
            "xmr" -> {
                val ssk = KwSeeds.xmr25ToSpendKeyHex(currentMnemonic)
                KwDerive.makeContext("xmr", "", tpl, xmrSskHex = ssk)
            }
            "poly" -> {
                val ssk = KwSeeds.polyseedToSpendKeyHex(currentMnemonic)
                KwDerive.makeContext("xmr", "", tpl, xmrSskHex = ssk)
            }
            else -> {
                val seedHex = KwSeeds.bip39ToSeedHex(currentMnemonic, currentPassphrase)
                val entHex = if (net == "ada") KwBytes.hex(KwSeeds.bip39ToEntropy(currentMnemonic)) else null
                val ssk = if (net == "xmr") KwSeeds.bip39ToXmrSpendKeyHex(seedHex) else null
                KwDerive.makeContext(net, seedHex, tpl, adaEntropyHex = entHex, passphrase = currentPassphrase, xmrSskHex = ssk)
            }
        }
    }

    fun markClicked(row: AddressRow) {
        val key = "$currentNetwork:${row.index}:${row.address}"
        if (!clickOrderMap.containsKey(key)) {
            clickOrderMap[key] = ++clickCounter
        }
        val idxInRows = rows.indexOfFirst { it.index == row.index }
        if (idxInRows >= 0) {
            rows[idxInRows] = rows[idxInRows].copy(clickOrder = clickOrderMap[key])
        }
    }

    fun copySensitive(text: String, label: String) {
        val ms = clipClearSec.toLong() * 1000L
        KwSecure.copySecret(appContext, text, ms)
        KwSound.play(appContext, "copy", soundMuted)
        nativeHelper.vibrate("[12]")
        showToast("Copied $label (clears in ${clipClearSec}s)")
    }

    fun runFindAddress(query: String, scanLimit: Int = 50) {
        val q = query.trim().lowercase()
        findHits.clear()
        if (q.isEmpty() || currentMnemonic.isEmpty()) return
        findBusy = true
        try {
            val templates = when (currentNetwork) {
                "btc" -> listOf("m/84'/0'/0'/0/{i}", "m/86'/0'/0'/0/{i}", "m/49'/0'/0'/0/{i}", "m/44'/0'/0'/0/{i}")
                "sol" -> listOf("m/44'/501'/{i}'/0'", "m/44'/501'/{i}'", "m/44'/501'/0'/{i}'")
                "eth" -> listOf("m/44'/60'/0'/0/{i}", "m/44'/60'/{i}'/0/0")
                else -> listOf(pathTemplate)
            }
            for (tpl in templates) {
                val ctx = buildDeriveContext(currentNetwork, tpl) ?: continue
                for (i in 0 until scanLimit) {
                    val d = KwDerive.derive(ctx, i, includePrivateKey = true)
                    if (d.address.lowercase().contains(q)) {
                        findHits.add(FindHit(i, d.path, d.address, d.privateKey))
                        if (findHits.size >= 10) return
                    }
                }
            }
        } finally {
            findBusy = false
        }
    }

    fun addSavedKey(label: String, chain: String, address: String, privateKey: String) {
        val arr = store.loadSavedKeys()
        arr.put(
            JSONObject()
                .put("id", "sk_${System.currentTimeMillis()}")
                .put("label", label.trim().ifEmpty { "Key ${arr.length() + 1}" })
                .put("chain", chain)
                .put("address", address.trim())
                .put("privateKey", privateKey.trim())
                .put("createdAt", System.currentTimeMillis())
        )
        store.saveSavedKeys(arr)
        reloadCollections()
        showToast("Saved key")
    }

    fun deleteSavedKey(id: String) {
        val arr = store.loadSavedKeys()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != id) out.put(o)
        }
        store.saveSavedKeys(out)
        reloadCollections()
    }

    fun addAirGapSeed(label: String): AirGapItem? {
        if (currentMnemonic.isEmpty()) return null
        val addrs = deriveAllChainAddresses(currentMnemonic, currentPassphrase, seedType)
        val tonV4 = if (seedType == "bip39") {
            val seedHex = KwSeeds.bip39ToSeedHex(currentMnemonic, currentPassphrase)
            val c = KwDerive.makeContext("ton", seedHex, KwDerive.defaultPathFor("ton"))
            val pk = KwDerive.derive(c, 0, true).privateKey
            app.kwallet.crypto.KwChainsTon.walletAddress(KwBytes.ed25519Pub(KwBytes.unhex(pk)), "v4", false)
        } else ""
        val xfp = computeXfp(currentMnemonic, currentPassphrase, seedType)
        val sid = KwSeeds.seedId(currentMnemonic, currentPassphrase, seedType)
        val item = AirGapItem(
            id = "air_${System.currentTimeMillis()}",
            label = label.trim().ifEmpty { "Wallet ${airGapList.size + 1}" },
            sid = sid,
            xfp = xfp,
            seedType = seedType,
            mnemonic = currentMnemonic,
            passphrase = currentPassphrase,
            addrs = addrs,
            tonV4 = tonV4,
            createdAt = System.currentTimeMillis(),
        )
        val arr = store.loadAirGap()
        arr.put(
            JSONObject()
                .put("id", item.id)
                .put("label", item.label)
                .put("sid", item.sid)
                .put("xfp", item.xfp)
                .put("seedType", item.seedType)
                .put("m", item.mnemonic)
                .put("p", item.passphrase)
                .put("addrs", JSONObject(item.addrs as Map<*, *>))
                .put("tonV4", item.tonV4)
                .put("at", item.createdAt)
        )
        store.saveAirGap(arr)
        reloadCollections()
        return item
    }

    fun deleteAirGap(id: String) {
        val arr = store.loadAirGap()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != id) out.put(o)
        }
        store.saveAirGap(out)
        reloadCollections()
    }

    fun deletePairing(id: String) {
        val arr = store.loadPairings()
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("id") != id) out.put(o)
        }
        store.savePairings(out)
        syncMirrorToHwallet()
        reloadCollections()
    }

    fun syncMirrorToHwallet() {
        val pArr = store.loadPairings()
        val sids = JSONArray()
        for (i in 0 until pArr.length()) {
            val sid = pArr.optJSONObject(i)?.optString("sid", "") ?: ""
            if (sid.isNotEmpty()) sids.put(sid)
        }
        KwLinkState.setMirror(appContext, sids.toString())
    }

    fun clearEverything() {
        store.wipeAll()
        KwLinkState.wiped(appContext)
        currentMnemonic = ""
        currentPassphrase = ""
        seedId = ""
        seedName = ""
        history.clear()
        historyPos = -1
        rows.clear()
        savedKeys.clear()
        pairings.clear()
        airGapList.clear()
        isLocked = false
        showToast("All wallet data cleared")
    }

    fun buildExportCsv(): String {
        val sb = StringBuilder()
        sb.appendLine("index,path,address,private_key")
        for (r in rows) {
            sb.appendLine("${r.index},\"${r.path}\",\"${r.address}\",\"${r.privateKey}\"")
        }
        return sb.toString()
    }

    fun buildExportJson(): String {
        val rowsArr = JSONArray()
        for (r in rows) {
            rowsArr.put(
                JSONObject()
                    .put("index", r.index)
                    .put("path", r.path)
                    .put("address", r.address)
                    .put("private_key", r.privateKey)
            )
        }
        return JSONObject()
            .put("format", "offline-wallet-export-v2")
            .put("exported_at", System.currentTimeMillis())
            .put("network", currentNetwork)
            .put("seed_type", seedType)
            .put("seed_id", seedId)
            .put("seed_name", seedName)
            .put("mnemonic", currentMnemonic)
            .put("passphrase", currentPassphrase)
            .put("path", pathTemplate)
            .put("rows", rowsArr)
            .toString(2)
    }

    fun saveBackupFile(password: String?): String {
        val plain = buildExportJson()
        val body = if (!password.isNullOrEmpty()) KwVaultCrypto.encryptExportPayload(plain, password) else plain
        val suffix = if (!password.isNullOrEmpty()) "encrypted" else "plain"
        val name = "kwallet-${seedId.ifEmpty { "backup" }}-$suffix.json"
        val b64 = KwBytes.base64Encode(body.toByteArray(Charsets.UTF_8))
        return nativeHelper.saveFile(name, "application/json", b64)
    }

    fun restoreBackupJson(content: String, password: String?): String? {
        return try {
            val raw = if (content.contains("\"alg\"") && content.contains("AES-256-GCM")) {
                if (password.isNullOrEmpty()) return "Enter the backup password"
                KwVaultCrypto.decryptExportPayload(content, password)
            } else content
            val obj = JSONObject(raw)
            val mn = obj.optString("mnemonic", "")
            if (mn.isEmpty()) return "Backup has no mnemonic"
            val pp = obj.optString("passphrase", "")
            val err = importSeed(mn)
            if (err != null) return err
            if (pp.isNotEmpty()) updatePassphrase(pp)
            val nm = obj.optString("seed_name", "")
            if (nm.isNotEmpty()) setSeedNameForCurrent(nm)
            showToast("Backup restored")
            null
        } catch (e: Throwable) {
            "Could not open backup: ${e.message ?: "wrong password or invalid file"}"
        }
    }

    fun updateTheme(t: String) {
        themePref = t
        store.setTheme(t)
        val dark = t == "dark" || (t == "system" && nativeHelper.systemDark())
        nativeHelper.setDark(dark)
    }

    fun updateMaterialYou(on: Boolean) {
        materialYou = on
        store.setMaterialYou(on)
        nativeHelper.setMd3(on)
    }

    fun updateUiStyle(style: String) {
        uiStyle = style
        store.setUiStyle(style)
    }

    fun updateSoundMuted(muted: Boolean) {
        soundMuted = muted
        store.setSoundMuted(muted)
    }

    fun updateAppIcon(icon: String) {
        if (nativeHelper.setAppIcon(icon)) {
            appIcon = icon
            store.setAppIcon(icon)
        }
    }

    fun updateRequirePinToSign(on: Boolean) {
        requirePinToSign = on
        store.setRequirePinToSign(on)
    }

    fun updateLockAfterSec(sec: Int) {
        lockAfterSec = sec
        store.setLockAfterSec(sec)
    }

    fun updateClipClearSec(sec: Int) {
        clipClearSec = sec
        store.setClipClearSec(sec)
    }

    fun updateBackupReminder(on: Boolean) {
        backupReminderOn = on
        store.setBackupReminderOn(on)
    }

    fun updatePasskeyLabel(label: String) {
        passkeyLabel = label
        store.setPasskeyLabel(label)
    }

    private fun persistWalletState() {
        val obj = JSONObject()
            .put("network", currentNetwork)
            .put("wordCount", wordCount)
            .put("seedType", seedType)
            .put("mnemonic", currentMnemonic)
            .put("passphrase", currentPassphrase)
            .put("startIndex", startIndex)
            .put("pathTpl", pathTemplate)
        store.saveWalletState(obj)
    }

    fun deriveAllChainAddresses(mnemonic: String, passphrase: String, kind: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (kind == "xmr" || kind == "poly") {
            val ssk = if (kind == "poly") KwSeeds.polyseedToSpendKeyHex(mnemonic) else KwSeeds.xmr25ToSpendKeyHex(mnemonic)
            val ctx = KwDerive.makeContext("xmr", "", KwDerive.defaultPathFor("xmr"), xmrSskHex = ssk)
            out["xmr"] = KwDerive.derive(ctx, 0, false).address
            return out
        }
        val seedHex = KwSeeds.bip39ToSeedHex(mnemonic, passphrase)
        val entHex = KwBytes.hex(KwSeeds.bip39ToEntropy(mnemonic))
        val ssk = KwSeeds.bip39ToXmrSpendKeyHex(seedHex)
        for (c in CHAINS) {
            val ctx = KwDerive.makeContext(
                c.id,
                seedHex,
                KwDerive.defaultPathFor(c.id),
                adaEntropyHex = if (c.id == "ada") entHex else null,
                passphrase = passphrase,
                xmrSskHex = if (c.id == "xmr") ssk else null,
            )
            out[c.id] = KwDerive.derive(ctx, 0, false).address
        }
        return out
    }

    fun computeXfp(mnemonic: String, passphrase: String, kind: String): String {
        if (kind == "xmr" || kind == "poly") {
            val ssk = if (kind == "poly") KwSeeds.polyseedToSpendKeyHex(mnemonic) else KwSeeds.xmr25ToSpendKeyHex(mnemonic)
            val acc = KwDerive.xmrAccount(ssk)
            return KwBytes.hex(KwBytes.sha256(acc.encB)).take(8)
        }
        val seedBytes = KwSeeds.bip39ToSeed(mnemonic, passphrase)
        val i = KwBytes.hmacSha512("Bitcoin seed".toByteArray(Charsets.UTF_8), seedBytes)
        val pub = KwBytes.secp256k1PubCompressed(i.copyOfRange(0, 32))
        return KwBytes.hex(KwBytes.hash160(pub)).take(8)
    }
}
