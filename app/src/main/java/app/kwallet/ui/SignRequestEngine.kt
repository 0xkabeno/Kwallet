package app.kwallet.ui

import android.content.Context
import android.util.Base64
import app.kwallet.BuildConfig
import app.kwallet.KwEngine
import app.kwallet.KwEngineCore
import app.kwallet.KwLinkState
import app.kwallet.SignActivity
import app.kwallet.crypto.KwBytes
import app.kwallet.crypto.KwChainsAccount
import app.kwallet.crypto.KwChainsEd
import app.kwallet.crypto.KwChainsEvm
import app.kwallet.crypto.KwChainsTon
import app.kwallet.crypto.KwChainsUtxo
import app.kwallet.crypto.KwChainsXmr
import app.kwallet.crypto.KwDerive
import app.kwallet.crypto.KwPasskey
import app.kwallet.crypto.KwSeeds
import app.kwallet.storage.KwStore
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

/**
 * Native 1:1 port of Kwallet's sign-page execution & decoding engine (index.html#sign).
 * Handles:
 *  - Hwallet pairing (`action == "pair"`) and TextAuth pairing (`method == "pk_pair"`, storing keys ONLY in KwEngine)
 *  - All 11 chains send/stake/trustset (`action == "sign"`)
 *  - All dApp signing methods (`action == "dapp"`), including TextAuth 0-byte passkeys (`pk_passkey` v1/v2 + PRF)
 *  - Monero offline key-image sync (`xmr-ki`) and transaction signing (`transfer`) via headless JavaScriptSandbox
 *  - Headless read-only Internet Identity name lookups (`runQuietIcpIiNames`)
 */
object SignRequestEngine {

    const val PK_UPDATE = "Update TextAuth: this Kwallet keeps TextAuth\u2019s keys and does its encryption itself. Install TextAuth 1.0.44 or newer, then pair again."

    data class ChainMeta(val id: String, val name: String, val sym: String, val dec: Int, val net: String)

    val EVM_CHAINS: Map<Long, ChainMeta> = mapOf(
        1L to ChainMeta("ethereum", "Ethereum", "ETH", 18, "eth"),
        10L to ChainMeta("optimism", "Optimism", "ETH", 18, "eth"),
        56L to ChainMeta("bsc", "BNB Chain", "BNB", 18, "eth"),
        137L to ChainMeta("polygon", "Polygon", "POL", 18, "eth"),
        8453L to ChainMeta("base", "Base", "ETH", 18, "eth"),
        42161L to ChainMeta("arbitrum", "Arbitrum", "ETH", 18, "eth"),
        43114L to ChainMeta("avalanche", "Avalanche", "AVAX", 18, "eth"),
        59144L to ChainMeta("linea", "Linea", "ETH", 18, "eth"),
        534352L to ChainMeta("scroll", "Scroll", "ETH", 18, "eth"),
        324L to ChainMeta("zksync", "zkSync Era", "ETH", 18, "eth"),
        100L to ChainMeta("gnosis", "Gnosis", "xDAI", 18, "eth"),
        250L to ChainMeta("fantom", "Fantom", "FTM", 18, "eth"),
        146L to ChainMeta("sonic", "Sonic", "S", 18, "eth"),
        81457L to ChainMeta("blast", "Blast", "ETH", 18, "eth"),
        5000L to ChainMeta("mantle", "Mantle", "MNT", 18, "eth"),
        42220L to ChainMeta("celo", "Celo", "CELO", 18, "eth"),
        130L to ChainMeta("unichain", "Unichain", "ETH", 18, "eth"),
        80094L to ChainMeta("berachain", "Berachain", "BERA", 18, "eth"),
    )

    val NON_EVM_CHAINS: Map<String, ChainMeta> = mapOf(
        "sol" to ChainMeta("sol", "Solana", "SOL", 9, "sol"),
        "btc" to ChainMeta("btc", "Bitcoin", "BTC", 8, "btc"),
        "trx" to ChainMeta("trx", "Tron", "TRX", 6, "trx"),
        "sui" to ChainMeta("sui", "Sui", "SUI", 9, "sui"),
        "xrp" to ChainMeta("xrp", "XRP Ledger", "XRP", 6, "xrp"),
        "ada" to ChainMeta("ada", "Cardano", "ADA", 6, "ada"),
        "xmr" to ChainMeta("xmr", "Monero", "XMR", 12, "xmr"),
        "near" to ChainMeta("near", "NEAR", "NEAR", 24, "near"),
        "icp" to ChainMeta("icp", "Internet Computer", "ICP", 8, "icp"),
        "ton" to ChainMeta("ton", "TON", "TON", 9, "ton"),
    )

    val KIND_TITLES: Map<String, String> = mapOf(
        "transfer" to "Send",
        "trx-freeze" to "Stake TRX",
        "trx-unfreeze" to "Unstake TRX",
        "trx-withdraw" to "Withdraw TRX",
        "xrp-trustset" to "Add token",
        "xmr-ki" to "Sync spent status",
    )

    val DAPP_TITLES: Map<String, String> = mapOf(
        "personal_sign" to "Sign message",
        "eth_signTypedData_v4" to "Sign typed data",
        "eth_sendTransaction" to "Review transaction",
        "solana_signMessage" to "Sign message",
        "solana_signTransaction" to "Review transaction",
        "tron_signMessage" to "Sign message",
        "tron_signTransaction" to "Review transaction",
        "kw_nearAccount" to "Share NEAR account",
        "sui_signPersonalMessage" to "Sign message",
        "sui_signTransaction" to "Review transaction",
        "cardano_signTx" to "Review transaction",
        "cardano_signData" to "Sign data",
        "cardano_getPubKeys" to "Share public keys",
        "xrpl_getPublicKey" to "Share public key",
        "xrpl_signMessage" to "Sign message",
        "xrpl_signTransaction" to "Review transaction",
        "btc_signMessage" to "Sign message",
        "btc_signPsbt" to "Review transaction",
        "btc_getPublicKey" to "Share public key",
        "near_signTransactions" to "Review transaction",
        "near_signMessage" to "Sign message",
        "icp_call" to "Review transaction",
        "icp_signMessage" to "Sign message",
        "ton_sendTransaction" to "Review transaction",
        "ton_signData" to "Sign data",
        "ton_proof" to "Sign in",
        "icp_iiLogin" to "Sign in with Internet Identity",
        "icp_passkey" to "Internet Identity passkey",
        "icp_iiNames" to "Restore identities",
        "pk_passkey" to "Passkey",
        "pk_pair" to "Pair TextAuth",
    )

    val DAPP_CHAIN: Map<String, String> = mapOf(
        "personal_sign" to "evm",
        "eth_signTypedData_v4" to "evm",
        "eth_sendTransaction" to "evm",
        "solana_signMessage" to "sol",
        "solana_signTransaction" to "sol",
        "tron_signMessage" to "trx",
        "tron_signTransaction" to "trx",
        "kw_nearAccount" to "evm",
        "sui_signPersonalMessage" to "sui",
        "sui_signTransaction" to "sui",
        "cardano_signTx" to "ada",
        "cardano_signData" to "ada",
        "cardano_getPubKeys" to "ada",
        "xrpl_getPublicKey" to "xrp",
        "xrpl_signMessage" to "xrp",
        "xrpl_signTransaction" to "xrp",
        "btc_signMessage" to "btc",
        "btc_signPsbt" to "btc",
        "btc_getPublicKey" to "btc",
        "near_signTransactions" to "near",
        "near_signMessage" to "near",
        "icp_call" to "icp",
        "icp_signMessage" to "icp",
        "ton_sendTransaction" to "ton",
        "ton_signData" to "ton",
        "ton_proof" to "ton",
        "icp_iiLogin" to "icp",
        "icp_passkey" to "icp",
        "icp_iiNames" to "icp",
        "pk_passkey" to "icp",
        "pk_pair" to "icp",
    )

    data class SeedCandidate(
        val key: String,
        val sid: String,
        val label: String,
        val mnemonic: String,
        val passphrase: String,
        val seedType: String,
        val wordCount: Int,
        val recs: List<JSONObject>,
    )

    data class ParsedReq(
        val raw: JSONObject,
        val action: String, // pair | pk_pair | sign | dapp | error
        val method: String = "",
        val chain: String = "",
        val chainMeta: ChainMeta? = null,
        val from: String = "",
        val to: String = "",
        val title: String = "",
        val subtitle: String = "",
        val amountDisplay: String = "",
        val feeDisplay: String = "",
        val detailRows: List<Pair<String, String>> = emptyList(),
        val warnings: List<String> = emptyList(),
        val messageText: String? = null,
        val isHexMessage: Boolean = false,
        val pairRec: JSONObject? = null,
        val errorTitle: String? = null,
        val errorBody: String? = null,
        val errorPayload: JSONObject? = null,
        val isShareAction: Boolean = false,
    )

    fun parseAndValidate(
        store: KwStore,
        reqJson: String,
        callerPkg: String,
        feeLevelOverride: String? = null,
    ): ParsedReq {
        val rq = try { JSONObject(reqJson) } catch (_: Exception) {
            return ParsedReq(JSONObject(), "error", errorTitle = "This request could not be read.")
        }
        val v = rq.optInt("v", 0)
        val id = rq.optString("id", "")
        if ((v != 1 && v != 2) || !Regex("^[0-9a-fA-F]{16,64}$").matches(id)) {
            return ParsedReq(rq, "error", errorTitle = "Unknown request format.", errorBody = "Update Hwallet and Kwallet to matching versions.")
        }
        val action = rq.optString("action", "")
        val method = rq.optString("method", "")
        val isTA = callerPkg == SignActivity.TEXTAUTH
        val isPk = action == "dapp" && (method == "pk_passkey" || method == "pk_pair")

        if (isPk && !isTA) {
            return ParsedReq(rq, "error", errorTitle = "Only TextAuth can ask Kwallet for this.", errorBody = "Nothing was signed.")
        }
        val isTaIcp = isTA && action == "sign" && rq.optString("chain") == "icp"
        if (isTA && !isPk && !isTaIcp) {
            return ParsedReq(rq, "error", errorTitle = "TextAuth can only ask Kwallet for passkeys, pairing and ICP payments.", errorBody = "Nothing was signed.")
        }
        if (isTA && rq.has("air")) {
            return ParsedReq(rq, "error", errorTitle = "Bad request.")
        }

        // TextAuth pk_pair
        if (isTA && method == "pk_pair") {
            val pr = rq.optJSONObject("params") ?: JSONObject()
            if (pr.optInt("eng", 0) < 1) {
                return ParsedReq(
                    raw = rq,
                    action = "error",
                    method = "pk_pair",
                    errorTitle = "Update TextAuth to pair it with this Kwallet.",
                    errorBody = "Kwallet now keeps TextAuth\u2019s keys and no longer hands them out. Install TextAuth 1.0.44 or newer, then pair again.",
                    errorPayload = JSONObject().put("status", "error").put("error", PK_UPDATE).put("update", "textauth"),
                )
            }
            return ParsedReq(
                raw = rq,
                action = "pk_pair",
                method = "pk_pair",
                chain = "icp",
                chainMeta = NON_EVM_CHAINS["icp"],
                title = "Pair TextAuth with this seed",
                subtitle = "Request from TextAuth",
            )
        }

        // Hwallet pair
        if (action == "pair") {
            return ParsedReq(
                raw = rq,
                action = "pair",
                title = "Pair with Hwallet",
                subtitle = "Request from Hwallet",
            )
        }

        if (action == "sign") {
            return parseSignReq(store, rq, callerPkg, feeLevelOverride)
        }

        if (action == "dapp") {
            return parseDappReq(store, rq, callerPkg, feeLevelOverride)
        }

        return ParsedReq(rq, "error", errorTitle = "Kwallet only accepts sign, pair and dApp requests.")
    }

    private fun parseSignReq(store: KwStore, rq: JSONObject, callerPkg: String, feeLevelOverride: String?): ParsedReq {
        val c = rq.optString("chain", "")
        val meta = if (c == "evm") {
            val cid = rq.optLong("chainId", 1L)
            EVM_CHAINS[cid] ?: ChainMeta("evm-$cid", "Chain $cid", "ETH", 18, "eth")
        } else {
            NON_EVM_CHAINS[c] ?: return ParsedReq(rq, "error", errorTitle = "Kwallet does not sign on this network.")
        }
        val from = rq.optString("from", "")
        val to = rq.optString("to", "")
        val kind = rq.optString("kind", "transfer").ifEmpty { "transfer" }
        var rec = findPairingForAddress(store, rq, from, meta.net)
        if (rec == null && BuildConfig.E2E) {
            rec = JSONObject().put("id", "e2e").put("label", "E2E test wallet").put("index", 0).put("e2e", true)
        }
        if (rec == null) {
            return ParsedReq(
                rq, "error",
                errorTitle = "No paired seed owns ${shortAddr(from)}.",
                errorBody = "Open Kwallet, go to Settings > Hwallet signer and pair the seed that owns this address.",
            )
        }

        val tok = rq.optString("token", "").takeIf { it.isNotEmpty() && it != "native" }
        val dec = if (tok != null) rq.optInt("tokenDec", 0) else meta.dec
        val sym = rq.optString("tokenSym", "").ifEmpty { if (tok != null) "TOKEN" else meta.sym }.take(12)
        val rawAmt = rq.optString("amount", "0")
        val amtText = if (kind == "xmr-ki") {
            "Sync spent status"
        } else if (rawAmt == "max") {
            val xAmt = rq.optJSONObject("xmr")?.optString("amount", "")
            if (!xAmt.isNullOrEmpty()) "${fmtUnits(xAmt.toBigIntegerOrNull() ?: BigInteger.ZERO, dec, 8)} $sym \u00b7 Max" else "Max $sym"
        } else {
            val bi = parseBigInt(rawAmt) ?: BigInteger.ZERO
            "${fmtUnits(bi, dec, 8)} $sym"
        }

        val lvl = feeLevelOverride ?: rq.optJSONObject("fee")?.optString("level", "medium") ?: "medium"
        val feeText = estimateFeeDisplay(rq, c, meta, lvl)

        val details = mutableListOf<Pair<String, String>>()
        details.add("Wallet" to "${rec.optString("label", "Wallet")} \u00b7 #${rec.optInt("index", 0)}")
        details.add("From" to from)
        if (to.isNotEmpty() && kind == "transfer") details.add("To" to to)
        if (tok != null) details.add("Token" to "$sym ($tok)")
        details.add("Network" to meta.name)
        if (c == "evm") details.add("Nonce" to rq.optString("nonce", "0"))
        if (c == "xrp") {
            val dt = rq.optJSONObject("xrp")?.optString("destinationTag", "")
            if (!dt.isNullOrEmpty()) details.add("Destination tag" to dt)
        }
        if (c == "ton") {
            val memo = rq.optJSONObject("ton")?.optString("memo", "")
            if (!memo.isNullOrEmpty()) details.add("Comment" to memo.take(120))
        }

        val warns = mutableListOf<String>()
        if (to.isNotEmpty() && to.equals(from, ignoreCase = true) && kind == "transfer") {
            warns.add("You are sending to your own address.")
        }
        val note = rq.optString("note", "")
        if (note.isNotEmpty()) warns.add(note.take(240))

        return ParsedReq(
            raw = rq,
            action = "sign",
            method = kind,
            chain = c,
            chainMeta = meta,
            from = from,
            to = to,
            title = KIND_TITLES[kind] ?: "Send",
            subtitle = if (callerPkg == SignActivity.TEXTAUTH) "Request from TextAuth" else "Request from Hwallet",
            amountDisplay = amtText,
            feeDisplay = feeText,
            detailRows = details,
            warnings = warns,
            pairRec = rec,
        )
    }

    private fun parseDappReq(store: KwStore, rq: JSONObject, callerPkg: String, feeLevelOverride: String?): ParsedReq {
        val m = rq.optString("method", "")
        val c = DAPP_CHAIN[m] ?: return ParsedReq(rq, "error", errorTitle = "Unknown dApp method: $m")
        val meta = if (c == "evm") {
            val cid = rq.optLong("chainId", 1L)
            EVM_CHAINS[cid] ?: ChainMeta("evm-$cid", "Chain $cid", "ETH", 18, "eth")
        } else {
            NON_EVM_CHAINS[c] ?: ChainMeta(c, c.uppercase(), c.uppercase(), 8, c)
        }

        val from = rq.optString("from", "")
        var rec = findPairingForAddress(store, rq, from, meta.net)
        if (rec == null && BuildConfig.E2E) {
            rec = JSONObject().put("id", "e2e").put("label", "E2E test wallet").put("index", 0).put("e2e", true)
        }
        if (rec == null) {
            return ParsedReq(
                rq, "error",
                errorTitle = "No paired seed owns ${shortAddr(from)}.",
                errorBody = "Pair this seed in Settings > Hwallet signer, then try again.",
            )
        }

        val p = rq.optJSONObject("params") ?: JSONObject()
        val origin = rq.optString("origin", "")
        val siteName = rq.optJSONObject("site")?.optString("name", "")?.ifEmpty { null }
            ?: origin.removePrefix("https://").removePrefix("http://").substringBefore("/")
        val via = when {
            callerPkg == SignActivity.TEXTAUTH -> "TextAuth"
            rq.optString("via") == "walletconnect" -> "WalletConnect"
            rq.optString("via") == "swap" -> "Hwallet Swap"
            else -> "Hwallet"
        }

        val details = mutableListOf<Pair<String, String>>()
        details.add("Wallet" to "${rec.optString("label", "Wallet")} \u00b7 #${rec.optInt("index", 0)}")
        details.add("Account" to from)
        details.add("Network" to meta.name)
        details.add("Via" to via)
        if (origin.isNotEmpty()) details.add("Origin" to origin)

        var msgText: String? = null
        var isHex = false
        var amountDisplay = ""
        var feeDisplay = "Free \u00b7 no funds move"
        var title = DAPP_TITLES[m] ?: "Confirm"
        val warns = mutableListOf<String>()

        when (m) {
            "personal_sign", "solana_signMessage", "tron_signMessage", "sui_signPersonalMessage",
            "xrpl_signMessage", "btc_signMessage", "near_signMessage", "icp_signMessage", "cardano_signData" -> {
                val rawMsg = p.optString("message", p.optString("payload", ""))
                val bytes = decodeMessageBytes(rawMsg, p.optString("encoding", ""), p.optBoolean("isHex", false))
                val utf8 = decodeReadableUtf8(bytes)
                if (utf8 != null) {
                    msgText = utf8
                    if (utf8.contains("wants you to sign in with your")) title = "Sign-in"
                } else {
                    msgText = "0x" + KwBytes.hex(bytes)
                    isHex = true
                    warns.add("This message is not readable text. Only sign it if you trust $siteName.")
                }
            }
            "eth_signTypedData_v4" -> {
                val rawData = p.opt("data")
                val obj = when (rawData) {
                    is JSONObject -> rawData
                    is String -> try { JSONObject(rawData) } catch (_: Exception) { null }
                    else -> null
                }
                val pt = obj?.optString("primaryType", "") ?: ""
                val dom = obj?.optJSONObject("domain")
                title = when (pt) {
                    "Permit" -> "Permit"
                    "PermitSingle", "PermitBatch", "PermitTransferFrom", "PermitBatchTransferFrom" -> "Permit2"
                    "OrderComponents" -> "NFT listing"
                    else -> "Sign typed data"
                }
                if (dom != null) {
                    details.add("App" to dom.optString("name", "\u2014"))
                    if (dom.has("verifyingContract")) details.add("Contract" to dom.optString("verifyingContract"))
                }
                msgText = obj?.optJSONObject("message")?.toString(2) ?: rawData?.toString()
            }
            "eth_sendTransaction" -> {
                val tx = p.optJSONObject("tx") ?: JSONObject()
                val toAddr = tx.optString("to", "")
                val valWei = parseBigInt(tx.optString("value", "0")) ?: BigInteger.ZERO
                val dataHex = tx.optString("data", tx.optString("input", "0x"))
                amountDisplay = "${fmtUnits(valWei, 18, 8)} ${meta.sym}"
                val lvl = feeLevelOverride ?: rq.optJSONObject("fee")?.optString("level", "medium") ?: "medium"
                feeDisplay = estimateFeeDisplay(rq, "evm", meta, lvl)
                if (toAddr.isNotEmpty()) details.add("Contract / To" to toAddr)
                val decoded = KwChainsEvm.decodeCalldataSummary(dataHex)
                if (decoded != null) {
                    title = decoded.first
                    decoded.second.forEach { (k, v) -> details.add(k to v) }
                } else if (dataHex.length > 2) {
                    details.add("Method" to dataHex.take(10))
                }
            }
            "pk_passkey" -> {
                val op = p.optString("op", "get")
                val rpId = p.optString("rpId", "")
                val rpName = p.optString("rpName", rpId)
                val userObj = p.optJSONObject("user")
                val uName = userObj?.optString("name", "")?.ifEmpty { userObj.optString("displayName", "") } ?: ""
                title = if (op == "create") "Create passkey" else "Sign in with passkey"
                details.add("Site" to "$rpName ($rpId)")
                if (uName.isNotEmpty()) details.add("Passkey" to uName)
                details.add("Key" to "P-256 (ES256) \u00b7 Never leaves Kwallet")
            }
            "icp_passkey" -> {
                val op = p.optString("op", "get")
                val rpId = p.optString("rpId", "id.ai")
                title = if (op == "create") "Create Internet Identity passkey" else "Sign in with Internet Identity"
                details.add("Site" to rpId)
            }
            "ton_proof" -> {
                val dom = p.optString("domain", "")
                title = "Sign in to $dom"
                details.add("Format" to "TonConnect ton_proof")
            }
            "ton_signData" -> {
                msgText = p.optString("text", p.optString("bytes", p.optString("cell", "")))
                details.add("Format" to "TonConnect signData (${p.optString("type", "text")})")
            }
            "ton_sendTransaction", "solana_signTransaction", "tron_signTransaction", "sui_signTransaction",
            "cardano_signTx", "xrpl_signTransaction", "near_signTransactions", "icp_call" -> {
                val lvl = feeLevelOverride ?: rq.optJSONObject("fee")?.optString("level", "medium") ?: "medium"
                feeDisplay = estimateFeeDisplay(rq, c, meta, lvl)
                if (m == "icp_call") {
                    details.add("Canister" to p.optString("canisterId", ""))
                    details.add("Method" to p.optString("method", ""))
                }
            }
        }

        val isShare = m == "kw_nearAccount" || m == "xrpl_getPublicKey" || m == "btc_getPublicKey" || m == "cardano_getPubKeys"
        return ParsedReq(
            raw = rq,
            action = "dapp",
            method = m,
            chain = c,
            chainMeta = meta,
            from = from,
            title = title,
            subtitle = if (siteName.isNotEmpty()) "$via \u00b7 $siteName" else via,
            amountDisplay = amountDisplay,
            feeDisplay = feeDisplay,
            detailRows = details,
            warnings = warns,
            messageText = msgText,
            isHexMessage = isHex,
            pairRec = rec,
            isShareAction = isShare,
        )
    }

    /** Collect every seed available in Kwallet for pairing sheets. */
    fun collectSeedsForPairing(store: KwStore, bip39Only: Boolean = false, wantSid: String = ""): List<SeedCandidate> {
        val byKey = LinkedHashMap<String, SeedCandidate>()
        val pairings = store.loadPairings()
        val pairingsBySid = HashMap<String, MutableList<JSONObject>>()
        for (i in 0 until pairings.length()) {
            val r = pairings.optJSONObject(i) ?: continue
            val m = r.optString("m", "").trim()
            val p = r.optString("p", "")
            val sid = r.optString("sid", "").ifEmpty { if (m.isNotEmpty()) KwSeeds.seedId(m, p) else "" }
            if (sid.isNotEmpty()) pairingsBySid.getOrPut(sid) { mutableListOf() }.add(r)
        }

        val book = store.loadSeedBook()
        fun addSeed(m: String, p: String, st: String, labelFallback: String) {
            val clean = m.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
            if (clean.isEmpty()) return
            val seedType = st.ifEmpty { KwSeeds.detectSeedType(clean) ?: "bip39" }
            if (bip39Only && seedType != "bip39") return
            val sid = KwSeeds.seedId(clean, p)
            if (wantSid.isNotEmpty() && sid != wantSid) return
            val key = "$seedType|$clean|$p"
            if (byKey.containsKey(key)) return
            val recs = pairingsBySid[sid] ?: emptyList()
            val label = book.optString(sid, "").ifEmpty {
                recs.firstOrNull()?.optString("label", "")?.ifEmpty { null } ?: labelFallback
            }
            byKey[key] = SeedCandidate(
                key = key,
                sid = sid,
                label = label,
                mnemonic = clean,
                passphrase = p,
                seedType = seedType,
                wordCount = clean.split(" ").size,
                recs = recs,
            )
        }

        // 1. Current seed & history from wallet-gen-state-v2
        store.loadWalletState()?.let { st ->
            val curM = st.optString("mnemonic", "")
            val curP = st.optString("passphrase", "")
            val curSt = st.optString("seedType", "")
            if (curM.isNotEmpty()) addSeed(curM, curP, curSt, "Wallet 1")
            val hist = st.optJSONArray("history")
            if (hist != null) {
                for (i in 0 until hist.length()) {
                    val h = hist.optJSONObject(i) ?: continue
                    addSeed(h.optString("m", ""), h.optString("p", ""), h.optString("st", ""), "Seed ${byKey.size + 1}")
                }
            }
        }
        // 2. Existing pairings
        for (i in 0 until pairings.length()) {
            val r = pairings.optJSONObject(i) ?: continue
            addSeed(r.optString("m", ""), r.optString("p", ""), r.optString("seedType", ""), r.optString("label", "Wallet"))
        }
        // 3. Air-gap seeds
        val air = store.loadAirGap()
        for (i in 0 until air.length()) {
            val r = air.optJSONObject(i) ?: continue
            addSeed(r.optString("m", ""), r.optString("p", ""), r.optString("seedType", ""), r.optString("label", "Air-gap wallet"))
        }

        return byKey.values.toList()
    }

    /** Create or reuse a pairing record for (seed, accountIndex) and persist it. */
    fun ensurePairingRecord(
        appContext: Context,
        store: KwStore,
        seed: SeedCandidate,
        accountIndex: Int,
    ): JSONObject {
        val existing = seed.recs.firstOrNull { it.optInt("index", -1) == accountIndex }
        if (existing != null) return existing

        val rec = derivePairingRecord(seed.mnemonic, seed.passphrase, seed.seedType, accountIndex, seed.label)
        val arr = store.loadPairings()
        arr.put(rec)
        store.savePairings(arr)
        syncPublicIndexAndMirror(appContext, store, arr)
        return rec
    }

    /** Build a complete pairing record matching `makePair()` in web/index.html. */
    fun derivePairingRecord(
        mnemonic: String,
        passphrase: String,
        seedType: String,
        accountIndex: Int,
        label: String,
    ): JSONObject {
        val sid = KwSeeds.seedId(mnemonic, passphrase)
        val addrs = JSONObject()
        val rec = JSONObject()
            .put("id", "kw_${sid}_$accountIndex")
            .put("sid", sid)
            .put("label", label.ifEmpty { "Wallet" })
            .put("index", accountIndex)
            .put("m", mnemonic)
            .put("p", passphrase)
            .put("seedType", seedType)
            .put("created", System.currentTimeMillis())

        if (seedType == "xmr" || seedType == "poly") {
            val xmrD = KwDerive.derive("xmr", mnemonic, passphrase, accountIndex, KwDerive.DEFAULT_PATHS["xmr"]!!, seedType)
            addrs.put("xmr", xmrD.address)
            val ssk = KwSeeds.xmrSpendKeyHex(mnemonic, passphrase, seedType)
            val acc = KwDerive.xmrAccount(ssk)
            rec.put("xmrView", acc.viewKey)
            rec.put("xmrPrimary", KwDerive.xmrAddr(acc, 0, 0))
            rec.put("xmrHeight", KwChainsXmr.heightAt(System.currentTimeMillis()))
        } else {
            val chains = listOf("eth", "sol", "btc", "trx", "sui", "xrp", "ada", "xmr", "near", "icp", "ton")
            for (c in chains) {
                val d = KwDerive.derive(c, mnemonic, passphrase, accountIndex, KwDerive.DEFAULT_PATHS[c]!!, "bip39")
                addrs.put(c, d.address)
                when (c) {
                    "sui" -> rec.put("suiPk", d.publicKey)
                    "btc" -> rec.put("btcPk", d.publicKey)
                    "near" -> rec.put("nearPk", d.publicKey)
                    "icp" -> {
                        rec.put("icpPk", d.publicKey)
                        rec.put("icpAcct", d.acct)
                        if (d.privateKey.isNotEmpty()) {
                            val ids = KwPasskey.ids(d.privateKey, "id.ai", 20)
                            rec.put("iiIds", JSONArray(ids as Collection<*>))
                        }
                    }
                    "ton" -> {
                        rec.put("tonPk", d.publicKey)
                        rec.put("tonV4", d.v4Address)
                    }
                    "xmr" -> {
                        val ssk = KwSeeds.xmrSpendKeyHex(mnemonic, passphrase, "bip39")
                        val acc = KwDerive.xmrAccount(ssk)
                        rec.put("xmrView", acc.viewKey)
                        rec.put("xmrPrimary", KwDerive.xmrAddr(acc, 0, 0))
                        rec.put("xmrHeight", KwChainsXmr.heightAt(System.currentTimeMillis()))
                    }
                }
            }
        }
        rec.put("addrs", addrs)
        return rec
    }

    /** Public export matching `publicExport(r)` in web/index.html — ZERO secrets. */
    fun publicExport(appContext: Context, rec: JSONObject): JSONObject {
        val addrs = rec.optJSONObject("addrs") ?: JSONObject()
        val out = JSONObject()
            .put("v", 1)
            .put("src", "kwallet")
            .put("label", rec.optString("label", "Wallet"))
            .put("index", rec.optInt("index", 0))
            .put("addrs", addrs)
        val kid = try { KwLinkState.installId(appContext) } catch (_: Exception) { "" }
        if (kid.isNotEmpty()) out.put("kid", kid)
        val sid = rec.optString("sid", "")
        if (Regex("^\\d{10}$").matches(sid)) out.put("sid", sid)
        if (addrs.has("xmr")) {
            out.put("xmr", JSONObject()
                .put("view", rec.optString("xmrView", ""))
                .put("height", rec.optInt("xmrHeight", 0))
                .put("primary", rec.optString("xmrPrimary", if (rec.optInt("index", 0) == 0) addrs.optString("xmr", "") else "")))
        } else {
            out.put("xmr", JSONObject.NULL)
        }
        val pks = JSONObject()
        if (rec.optString("suiPk").isNotEmpty()) pks.put("sui", rec.optString("suiPk"))
        if (rec.optString("btcPk").isNotEmpty()) pks.put("btc", rec.optString("btcPk"))
        if (rec.optString("nearPk").isNotEmpty()) pks.put("near", rec.optString("nearPk"))
        if (rec.optString("icpPk").isNotEmpty()) pks.put("icp", rec.optString("icpPk"))
        if (rec.optString("icpAcct").isNotEmpty()) pks.put("icpAcct", rec.optString("icpAcct"))
        if (rec.optJSONArray("iiIds") != null) pks.put("iiIds", rec.optJSONArray("iiIds"))
        if (rec.optString("tonPk").isNotEmpty()) {
            val tpk = rec.optString("tonPk")
            pks.put("ton", tpk)
            out.put("tonPk", tpk)
            if (rec.optString("tonV4").isNotEmpty()) out.put("tonV4", rec.optString("tonV4"))
            try { out.put("tonInit", KwChainsTon.tonInitB64(tpk, "w5")) } catch (_: Exception) {}
        }
        if (pks.length() > 0) out.put("pks", pks)
        return out
    }

    /** Execute Hwallet `pair` -> `{ status: "paired", pair: ... }`. */
    fun executeHwalletPair(appContext: Context, store: KwStore, seed: SeedCandidate, accountIndex: Int): JSONObject {
        val rec = ensurePairingRecord(appContext, store, seed, accountIndex)
        val pe = publicExport(appContext, rec)
        val sid = pe.optString("sid", "")
        if (sid.isNotEmpty()) {
            val all = store.loadPairings()
            val accts = JSONArray()
            for (i in 0 until all.length()) {
                val x = all.optJSONObject(i) ?: continue
                if (x.optString("sid") == sid && x.optInt("index", -1) != accountIndex) {
                    val e = publicExport(appContext, x)
                    e.remove("label")
                    accts.put(e)
                }
            }
            pe.put("accts", accts)
        }
        store.appendActivityLog("Hwallet paired", "${seed.label} #$accountIndex")
        return JSONObject().put("status", "paired").put("pair", pe)
    }

    /**
     * Execute TextAuth `pk_pair` (v3.99.50 exact contract):
     * Stores vaultMaster, vaultIdSk, nostrSk ONLY in KwEngine.keep() (guarded by taPairOpen).
     * Response NEVER contains any secret key.
     */
    fun executeTextAuthPair(
        appContext: Context,
        store: KwStore,
        seed: SeedCandidate,
        accountIndex: Int,
        engineKeepFn: (slot: String, vaultMasterB64u: String, vaultIdSkB64u: String, nostrSkHex: String) -> Boolean,
    ): JSONObject {
        val rec = ensurePairingRecord(appContext, store, seed, accountIndex)
        val addrs = rec.optJSONObject("addrs") ?: throw IllegalStateException("This seed has no ICP account")
        val icpAddr = addrs.optString("icp", "")
        if (icpAddr.isEmpty()) throw IllegalStateException("This seed has no ICP account")
        val sid = rec.optString("sid", "")
        if (!Regex("^[0-9A-Za-z_-]{1,40}$").matches(sid)) {
            throw IllegalStateException("This seed has no seed ID yet. Open Kwallet once, then pair again")
        }

        val mn = seed.mnemonic.trim().lowercase().split(Regex("\\s+")).joinToString(" ")
        val pp = seed.passphrase
        val d = KwDerive.derive("icp", mn, pp, accountIndex, KwDerive.DEFAULT_PATHS["icp"]!!, "bip39")
        val nk = KwDerive.nostrKey(KwSeeds.bip39MnemonicToSeed(mn, pp), accountIndex)
        if (d.address != icpAddr || d.privateKey.isEmpty()) {
            throw IllegalStateException("The seed no longer derives ${shortAddr(icpAddr)}.")
        }

        val vk = KwPasskey.vault(d.privateKey)
        val slot = "$sid.$accountIndex"
        val kept = engineKeepFn(slot, vk.vaultMaster, vk.vaultIdSk, nk.sk)
        if (!kept) throw IllegalStateException("Kwallet could not store TextAuth\u2019s keys. Try again")

        val iiIds: List<String> = try { KwPasskey.ids(d.privateKey, "id.ai", 20) } catch (_: Exception) { emptyList() }
        store.appendActivityLog("TextAuth paired", "${seed.label} #$accountIndex")

        val out = JSONObject()
            .put("status", "ok")
            .put("method", "pk_pair")
            .put("eng", 1)
            .put("slot", slot)
            .put("vaultIdPk", vk.vaultIdPk)
            .put("iiIds", JSONArray(iiIds as Collection<*>))
            .put("label", rec.optString("label", "").take(24))
            .put("seedType", rec.optString("seedType", "bip39"))
            .put("icpAccount", icpAddr)
            .put("sid", sid)
            .put("index", accountIndex)
            .put("nostrPk", nk.pk)
        val acctId = rec.optString("icpAcct", "")
        if (acctId.isNotEmpty()) out.put("icpAccountId", acctId)
        return out
    }

    /** Execute a validated `sign` or `dapp` request and return the exact JSON answer. */
    suspend fun executeSignOrDapp(
        appContext: Context,
        store: KwStore,
        parsed: ParsedReq,
        feeLevel: String,
    ): JSONObject {
        val rec = parsed.pairRec ?: throw IllegalStateException("No paired seed")
        if (rec.optBoolean("e2e", false)) {
            return JSONObject().put("status", "rejected").put("error", "The E2E test wallet cannot sign")
        }
        val secretRec = resolveSecretRecord(store, parsed.raw, rec)
            ?: throw IllegalStateException("Kwallet could not open this seed")

        val mn = secretRec.optString("m", "").trim().lowercase().split(Regex("\\s+")).joinToString(" ")
        val pp = secretRec.optString("p", "")
        val st = secretRec.optString("seedType", "bip39").ifEmpty { "bip39" }
        val idx = secretRec.optInt("index", rec.optInt("index", 0))

        return if (parsed.action == "sign") {
            executeTransferSign(appContext, store, parsed.raw, parsed.chain, parsed.chainMeta!!, mn, pp, st, idx, feeLevel)
        } else {
            executeDappSign(store, parsed.raw, parsed.method, parsed.chain, parsed.from, mn, pp, st, idx, feeLevel)
        }
    }

    private suspend fun executeTransferSign(
        appContext: Context,
        store: KwStore,
        rq: JSONObject,
        chain: String,
        meta: ChainMeta,
        mn: String,
        pp: String,
        st: String,
        idx: Int,
        lvl: String,
    ): JSONObject {
        val from = rq.optString("from", "")
        val to = rq.optString("to", "")
        val kind = rq.optString("kind", "transfer").ifEmpty { "transfer" }
        val tok = rq.optString("token", "").takeIf { it.isNotEmpty() && it != "native" }
        val levels = rq.optJSONObject("fee")?.optJSONObject("levels") ?: JSONObject()
        val levelObj = levels.optJSONObject(lvl) ?: levels.optJSONObject("medium") ?: JSONObject()

        if (chain == "xmr") {
            return executeXmrSign(appContext, store, rq, kind, mn, pp, st, lvl)
        }

        val derived = KwDerive.derive(meta.net, mn, pp, idx, KwDerive.DEFAULT_PATHS[meta.net]!!, st)
        verifyDerivedAddress(meta.net, derived, from)

        val out: JSONObject = when (chain) {
            "evm" -> {
                val cid = rq.optLong("chainId", 1L)
                val nonce = rq.optLong("nonce", 0L)
                val gas = parseBigInt(rq.optString("gasLimit", "21000")) ?: BigInteger.valueOf(21000)
                val maxFee = parseBigInt(levelObj.optString("maxFee", ""))
                val tip = parseBigInt(levelObj.optString("tip", "0")) ?: BigInteger.ZERO
                val gasPrice = parseBigInt(levelObj.optString("gasPrice", "")) ?: BigInteger.ZERO
                val l1Fee = parseBigInt(rq.optString("l1Fee", "0")) ?: BigInteger.ZERO
                val isLegacy = maxFee == null || maxFee <= BigInteger.ZERO
                val fee = gas.multiply(if (isLegacy) gasPrice else maxFee!!).add(l1Fee)
                val amount = if (rq.optString("amount") == "max") {
                    if (tok != null) parseBigInt(rq.optJSONObject("balance")?.optString("token", "0")) ?: BigInteger.ZERO
                    else ((parseBigInt(rq.optJSONObject("balance")?.optString("gas", "0")) ?: BigInteger.ZERO) - fee).coerceAtLeast(BigInteger.ZERO)
                } else {
                    parseBigInt(rq.optString("amount", "0")) ?: BigInteger.ZERO
                }
                val tx = if (tok == null) {
                    KwChainsEvm.EvmTx(
                        type = if (isLegacy) 0 else 2,
                        chainId = cid,
                        nonce = nonce,
                        gasLimit = gas,
                        gasPrice = if (isLegacy) gasPrice else BigInteger.ZERO,
                        maxFeePerGas = if (isLegacy) BigInteger.ZERO else maxFee!!,
                        maxPriorityFeePerGas = if (isLegacy) BigInteger.ZERO else tip.min(maxFee!!),
                        to = to,
                        value = amount,
                        data = ByteArray(0),
                    )
                } else {
                    KwChainsEvm.EvmTx(
                        type = if (isLegacy) 0 else 2,
                        chainId = cid,
                        nonce = nonce,
                        gasLimit = gas,
                        gasPrice = if (isLegacy) gasPrice else BigInteger.ZERO,
                        maxFeePerGas = if (isLegacy) BigInteger.ZERO else maxFee!!,
                        maxPriorityFeePerGas = if (isLegacy) BigInteger.ZERO else tip.min(maxFee!!),
                        to = tok,
                        value = BigInteger.ZERO,
                        data = KwChainsEvm.encodeErc20Transfer(to, amount),
                    )
                }
                val signed = KwChainsEvm.signTransaction(derived.privateKey, tx)
                JSONObject()
                    .put("status", "signed")
                    .put("chain", "evm")
                    .put("raw", signed.rawHex)
                    .put("enc", "hex")
                    .put("hash", signed.txHash)
                    .put("amount", amount.toString())
                    .put("fee", fee.toString())
                    .put("level", lvl)
            }
            "sol" -> {
                val s = rq.optJSONObject("sol") ?: JSONObject()
                val cuLimit = BigInteger.valueOf(s.optLong("cuLimit", 200000L))
                val cuPrice = parseBigInt(levelObj.optString("cuPrice", "0")) ?: BigInteger.ZERO
                val balGas = parseBigInt(rq.optJSONObject("balance")?.optString("gas", ""))
                val balTok = parseBigInt(rq.optJSONObject("balance")?.optString("token", ""))
                val amtStr = rq.optString("amount", "0")
                val res = KwChainsEd.solBuild(
                    from = from,
                    to = to,
                    amountStr = amtStr,
                    blockhash = s.optString("blockhash", ""),
                    cuPrice = cuPrice,
                    cuLimit = cuLimit,
                    privB58 = derived.privateKey,
                    token = tok ?: "native",
                    tokenProgram = s.optString("tokenProgram", "").ifEmpty { KwChainsEd.SolPrograms.TOKEN },
                    tokenDecimals = rq.optInt("tokenDec", 6),
                    toAtaExists = !s.optBoolean("createAta", false),
                    ataRent = parseBigInt(s.optString("ataRent", "2039280")) ?: BigInteger.valueOf(2039280L),
                    balToken = balTok,
                    balGas = balGas,
                )
                JSONObject()
                    .put("status", "signed").put("chain", "sol").put("raw", res.rawBase64).put("enc", "base64")
                    .put("sig", res.signatureB58).put("hash", res.signatureB58)
                    .put("amount", res.amount.toString()).put("fee", res.fee.toString()).put("level", lvl).put("kind", kind)
            }
            "btc" -> {
                val b = rq.optJSONObject("btc") ?: JSONObject()
                val utxosArr = b.optJSONArray("utxos") ?: JSONArray()
                val utxos = (0 until utxosArr.length()).mapNotNull { i ->
                    val u = utxosArr.optJSONObject(i) ?: return@mapNotNull null
                    KwChainsUtxo.BtcUtxo(u.optString("txid"), u.optInt("vout"), parseBigInt(u.optString("value", "0")) ?: BigInteger.ZERO)
                }
                val rate = levelObj.optDouble("rate", 2.0)
                val amtStr = rq.optString("amount", "0")
                val res = KwChainsUtxo.btcBuild(
                    from = from,
                    to = to,
                    amountStr = amtStr,
                    feeRateSatVb = rate,
                    utxos = utxos,
                    wif = derived.privateKey,
                )
                JSONObject()
                    .put("status", "signed").put("chain", "btc").put("raw", res.rawHex).put("enc", "hex")
                    .put("sig", "").put("hash", res.txHash)
                    .put("amount", res.amount.toString()).put("fee", res.fee.toString()).put("level", lvl).put("kind", kind)
            }
            "trx" -> {
                val t = rq.optJSONObject("trx") ?: JSONObject()
                val rb = t.optJSONObject("refBlock") ?: JSONObject()
                val res = KwChainsAccount.trxBuild(
                    KwChainsAccount.TrxRequest(
                        from = from,
                        to = to,
                        amount = rq.optString("amount", "0"),
                        kind = kind,
                        token = tok ?: "native",
                        resource = rq.optString("resource", "BANDWIDTH"),
                        gasBalance = parseBigInt(rq.optJSONObject("balance")?.optString("gas", "")),
                        tokenBalance = parseBigInt(rq.optJSONObject("balance")?.optString("token", "")),
                        refBlock = KwChainsAccount.TrxRefBlock(rb.optLong("number", 0L), rb.optString("hash", ""), rb.optLong("ts", 0L)),
                        feeLimit = parseBigInt(t.optString("feeLimit", "30000000")) ?: BigInteger.valueOf(30_000_000L),
                        estFee = parseBigInt(t.optString("estFee", "0")) ?: BigInteger.ZERO,
                    ),
                    derived.privateKey,
                )
                JSONObject()
                    .put("status", "signed").put("chain", "trx").put("raw", res.raw).put("enc", "hex")
                    .put("sig", res.sig).put("sigHex", res.sig).put("rawData", res.rawData)
                    .put("hash", res.hash).put("amount", res.amount.toString()).put("fee", res.fee.toString())
                    .put("level", lvl).put("kind", kind)
            }
            "sui" -> {
                val s = rq.optJSONObject("sui") ?: JSONObject()
                fun parseRefs(arr: JSONArray?): List<KwChainsEd.SuiObjRef> {
                    if (arr == null) return emptyList()
                    return (0 until arr.length()).mapNotNull { i ->
                        val o = arr.optJSONObject(i) ?: return@mapNotNull null
                        KwChainsEd.SuiObjRef(o.optString("objectId"), o.optString("version"), o.optString("digest"), o.optString("balance", "").ifEmpty { null })
                    }
                }
                val gasPrice = parseBigInt(levelObj.optString("gasPrice", "750")) ?: BigInteger.valueOf(750)
                val budget = parseBigInt(levelObj.optString("budget", s.optString("gasBudget", "10000000"))) ?: BigInteger.valueOf(10_000_000)
                val amtStr = rq.optString("amount", "0")
                val res = KwChainsEd.suiBuild(
                    from = from,
                    to = to,
                    amountStr = amtStr,
                    gasPrice = gasPrice,
                    gasBudget = budget,
                    gasCoins = parseRefs(s.optJSONArray("gasCoins")),
                    privBech = derived.privateKey,
                    token = tok ?: "native",
                    tokenCoins = parseRefs(s.optJSONArray("tokenCoins")),
                    balGas = parseBigInt(rq.optJSONObject("balance")?.optString("gas", "")),
                )
                JSONObject()
                    .put("status", "signed").put("chain", "sui").put("raw", res.rawBase64).put("enc", "base64")
                    .put("sig", res.sigBase64).put("hash", res.digestB58)
                    .put("amount", res.amount.toString()).put("fee", res.fee.toString()).put("level", lvl).put("kind", kind)
            }
            "xrp" -> {
                val x = rq.optJSONObject("xrp") ?: JSONObject()
                val drops = parseBigInt(levelObj.optString("drops", "12")) ?: BigInteger.valueOf(12)
                val res = KwChainsAccount.xrpBuild(
                    KwChainsAccount.XrpRequest(
                        from = from,
                        to = to,
                        amount = rq.optString("amount", "0"),
                        kind = kind,
                        token = tok ?: "native",
                        drops = drops,
                        sequence = x.optLong("sequence", 0L),
                        lastLedger = x.optLong("lastLedger", x.optLong("lastLedgerSequence", 0L)),
                        destinationTag = if (x.has("destTag") && !x.isNull("destTag")) x.optLong("destTag") else if (x.has("destinationTag") && !x.isNull("destinationTag")) x.optLong("destinationTag") else null,
                        reserve = parseBigInt(x.optString("reserve", "1000000")) ?: BigInteger.valueOf(1_000_000),
                        gasBalance = parseBigInt(rq.optJSONObject("balance")?.optString("gas", "")),
                        tokenBalance = parseBigInt(rq.optJSONObject("balance")?.optString("token", "")),
                    ),
                    derived.privateKey,
                )
                JSONObject()
                    .put("status", "signed").put("chain", "xrp").put("raw", res.raw).put("enc", "hex")
                    .put("sig", "").put("hash", res.hash)
                    .put("amount", res.amount.toString()).put("fee", res.fee.toString()).put("level", lvl).put("kind", kind)
            }
            "ada" -> {
                val a = rq.optJSONObject("ada") ?: JSONObject()
                val utxosArr = a.optJSONArray("utxos") ?: JSONArray()
                val utxos = (0 until utxosArr.length()).mapNotNull { i ->
                    val u = utxosArr.optJSONObject(i) ?: return@mapNotNull null
                    val assetsArr = u.optJSONArray("assets")
                    val assets = mutableListOf<KwChainsUtxo.AdaAsset>()
                    if (assetsArr != null) {
                        for (j in 0 until assetsArr.length()) {
                            val ao = assetsArr.optJSONObject(j) ?: continue
                            assets.add(KwChainsUtxo.AdaAsset(ao.optString("policy"), ao.optString("name"), parseBigInt(ao.optString("qty", "0")) ?: BigInteger.ZERO))
                        }
                    }
                    KwChainsUtxo.AdaUtxo(u.optString("txHash"), u.optInt("index"), parseBigInt(u.optString("lovelace", "0")) ?: BigInteger.ZERO, assets)
                }
                val amtStr = rq.optString("amount", "0")
                val minFeeOverride = parseBigInt(levelObj.optString("adaFee", "")) ?: BigInteger.ZERO
                val res = KwChainsUtxo.adaBuild(
                    from = from,
                    to = to,
                    amountStr = amtStr,
                    ttl = a.optLong("ttl", 0L),
                    minFeeA = a.optLong("minFeeA", 44L),
                    minFeeB = a.optLong("minFeeB", 155381L),
                    coinsPerUtxoByte = a.optLong("coinsPerByte", 4310L),
                    utxos = utxos,
                    xskBech = derived.privateKey,
                    token = tok ?: "native",
                    customFeeLovelace = minFeeOverride,
                )
                JSONObject()
                    .put("status", "signed").put("chain", "ada").put("raw", res.rawHex).put("enc", "hex")
                    .put("sig", "").put("hash", res.txHash)
                    .put("amount", res.amount.toString()).put("fee", res.fee.toString()).put("level", lvl).put("kind", kind)
            }
            "near" -> {
                val n = rq.optJSONObject("near") ?: JSONObject()
                val currentNonce = parseBigInt(n.optString("nonce", "0")) ?: BigInteger.ZERO
                val blockHash = n.optString("blockHash", "")
                val feeEst = parseBigInt(levelObj.optString("fee", "450000000000000000000")) ?: BigInteger("450000000000000000000")
                val balGas = parseBigInt(rq.optJSONObject("balance")?.optString("gas", "0")) ?: BigInteger.ZERO
                val amtStr = rq.optString("amount", "0")
                val amount = if (amtStr == "max") (balGas - feeEst).coerceAtLeast(BigInteger.ZERO) else (parseBigInt(amtStr) ?: BigInteger.ZERO)
                val res = KwChainsEd.nearBuildTransfer(derived.privateKey, from, to, amount, currentNonce, blockHash)
                JSONObject()
                    .put("status", "signed").put("chain", "near").put("raw", res.rawBase64).put("enc", "base64")
                    .put("sig", "").put("hash", res.txHashB58)
                    .put("amount", amount.toString()).put("fee", feeEst.toString()).put("level", lvl).put("kind", kind)
            }
            "icp" -> {
                val ic = rq.optJSONObject("icp") ?: JSONObject()
                val feeVal = parseBigInt(ic.optString("fee", "10000")) ?: BigInteger.valueOf(10_000)
                val res = KwChainsAccount.icpBuild(
                    KwChainsAccount.IcpRequest(
                        from = from,
                        to = to,
                        amount = rq.optString("amount", "0"),
                        token = tok ?: "native",
                        gasBalance = parseBigInt(rq.optJSONObject("balance")?.optString("gas", "")),
                        tokenBalance = parseBigInt(rq.optJSONObject("balance")?.optString("token", "")),
                        fee = feeVal,
                        nowMs = ic.optLong("nowMs", System.currentTimeMillis()),
                    ),
                    derived.privateKey,
                )
                JSONObject()
                    .put("status", "signed").put("chain", "icp").put("raw", res.raw).put("enc", "hex")
                    .put("sig", "").put("hash", res.hash)
                    .put("amount", res.amount.toString()).put("fee", res.fee.toString()).put("level", lvl).put("kind", kind)
            }
            "ton" -> {
                val tn = rq.optJSONObject("ton") ?: JSONObject()
                val res = KwChainsTon.tonBuild(
                    KwChainsTon.TonRequest(
                        from = from,
                        to = to,
                        amount = rq.optString("amount", "0"),
                        token = tok ?: "native",
                        gasBalance = parseBigInt(rq.optJSONObject("balance")?.optString("gas", "")),
                        tokenBalance = parseBigInt(rq.optJSONObject("balance")?.optString("token", "")),
                        seqno = tn.optInt("seqno", 0),
                        version = tn.optString("version", "w5"),
                        deployed = tn.optBoolean("deployed", false),
                        validUntil = tn.optLong("validUntil", 0L),
                        fee = parseBigInt(tn.optString("fee", "10000000")) ?: BigInteger.valueOf(10_000_000),
                        memo = tn.optString("memo", ""),
                        bounce = tn.optBoolean("bounce", false),
                        jettonWallet = tn.optString("jettonWallet", ""),
                        fwd = parseBigInt(tn.optString("jettonAttach", "50000000")) ?: BigInteger.valueOf(50_000_000),
                    ),
                    derived.privateKey,
                )
                JSONObject()
                    .put("status", "signed").put("chain", "ton").put("raw", res.raw).put("enc", "base64")
                    .put("sig", "").put("hash", res.hash)
                    .put("amount", res.amount.toString()).put("fee", res.fee.toString()).put("level", lvl).put("kind", kind)
            }
            else -> throw IllegalStateException("Unsupported chain $chain")
        }

        if (lvl == "custom" && levels.has("custom")) {
            out.put("feeCustom", levels.optJSONObject("custom"))
        }
        store.appendActivityLog("Hwallet ${KIND_TITLES[kind] ?: "Send"}", "${meta.name} ${out.optString("hash").take(14)}")
        return out
    }

    private suspend fun executeXmrSign(
        appContext: Context,
        store: KwStore,
        rq: JSONObject,
        kind: String,
        mn: String,
        pp: String,
        st: String,
        lvl: String,
    ): JSONObject {
        val x = rq.optJSONObject("xmr") ?: throw IllegalStateException("Missing Monero payload")
        val from = rq.optString("from", "")
        val to = rq.optString("to", "")
        val outputs = x.optString("outputs", "")
        val unsigned = x.optString("unsigned", "")
        val ssk = KwSeeds.xmrSpendKeyHex(mn, pp, st)
        val acc = KwDerive.xmrAccount(ssk)
        val primary = KwDerive.xmrAddr(acc, 0, 0)
        if (primary != from) throw IllegalStateException("The paired seed no longer derives ${shortAddr(from)}.")

        if (kind == "xmr-ki") {
            val k = KwChainsXmr.exportKeyImages(appContext, primary, acc.viewKey, acc.spendKey, outputs)
            store.appendActivityLog("Hwallet: Monero spent status synced", "")
            return JSONObject()
                .put("status", "signed")
                .put("chain", "xmr")
                .put("kind", "xmr-ki")
                .put("ki", k.optJSONArray("ki") ?: JSONArray())
                .put("kiOffset", k.optInt("kiOffset", 0))
                .put("n", k.optInt("imported", 0))
        }

        val r = KwChainsXmr.signUnsignedTx(appContext, primary, acc.viewKey, acc.spendKey, outputs, unsigned)
        // Verify wallet2's parsed description matches destination, amount, and fee cap exactly like web/index.html
        val wantKeys = KwChainsXmr.decodeAddress(to).keysHex
        val txs = r.optJSONObject("desc")?.optJSONArray("txs") ?: JSONArray()
        var sum = BigInteger.ZERO
        var feeSum = BigInteger.ZERO
        for (i in 0 until txs.length()) {
            val txObj = txs.optJSONObject(i) ?: continue
            feeSum += parseBigInt(txObj.optString("fee", "0")) ?: BigInteger.ZERO
            val dests = txObj.optJSONArray("dests") ?: JSONArray()
            for (j in 0 until dests.length()) {
                val dObj = dests.optJSONObject(j) ?: continue
                val destAddr = dObj.optString("a", "")
                if (KwChainsXmr.decodeAddress(destAddr).keysHex != wantKeys) {
                    throw IllegalStateException("Not signed: this Monero transaction pays ${shortAddr(destAddr)}, not the address shown.")
                }
                sum += parseBigInt(dObj.optString("v", "0")) ?: BigInteger.ZERO
            }
        }
        val reqAmt = rq.optString("amount", "")
        if (txs.length() == 0 || sum <= BigInteger.ZERO) throw IllegalStateException("Not signed: this Monero transaction sends nothing.")
        if (reqAmt != "max" && sum != (parseBigInt(reqAmt) ?: BigInteger.ZERO)) {
            throw IllegalStateException("Not signed: this Monero transaction sends a different amount than shown.")
        }
        val shownFee = parseBigInt(x.optString("fee", "0")) ?: BigInteger.ZERO
        if (feeSum > shownFee + shownFee.divide(BigInteger.TEN)) {
            throw IllegalStateException("Not signed: this Monero transaction has a higher fee than shown.")
        }
        store.appendActivityLog("Hwallet: Monero send", fmtUnits(sum, 12, 8) + " XMR")
        return JSONObject()
            .put("status", "signed")
            .put("chain", "xmr")
            .put("signed", r.optString("signed", ""))
            .put("hashes", r.optJSONArray("hashes") ?: JSONArray())
            .put("ki", r.optJSONArray("ki") ?: JSONArray())
            .put("kiOffset", r.optInt("kiOffset", 0))
            .put("amount", sum.toString())
            .put("fee", feeSum.toString())
            .put("level", lvl)
            .put("kind", "transfer")
    }

    private fun executeDappSign(
        store: KwStore,
        rq: JSONObject,
        m: String,
        c: String,
        from: String,
        mn: String,
        pp: String,
        st: String,
        idx: Int,
        lvl: String,
    ): JSONObject {
        val p = rq.optJSONObject("params") ?: JSONObject()
        val out = JSONObject().put("status", "signed").put("method", m)

        if (m == "kw_nearAccount") {
            val seedBytes = KwSeeds.bip39MnemonicToSeed(mn, pp)
            val node = KwDerive.edWalk(seedBytes, "m/44'/397'/0'")
            val pub = KwBytes.ed25519PublicKey(node.k)
            out.put("result", JSONObject()
                .put("account", KwBytes.hex(pub))
                .put("publicKey", "ed25519:" + KwBytes.base58Encode(pub)))
            return out
        }

        val net = if (c == "evm") "eth" else c
        val derived = KwDerive.derive(net, mn, pp, idx, KwDerive.DEFAULT_PATHS[net]!!, st)
        verifyDerivedAddress(net, derived, from)

        when (m) {
            "personal_sign" -> {
                val bytes = decodeMessageBytes(p.optString("message", ""), p.optString("encoding", ""), p.optBoolean("isHex", false))
                out.put("result", KwChainsEvm.signPersonalMessage(derived.privateKey, bytes))
            }
            "eth_signTypedData_v4" -> {
                val raw = p.opt("data")
                val json = if (raw is JSONObject) raw.toString() else raw?.toString() ?: "{}"
                out.put("result", KwChainsEvm.signTypedDataV4(derived.privateKey, json))
            }
            "eth_sendTransaction" -> {
                val tx = p.optJSONObject("tx") ?: JSONObject()
                val levels = rq.optJSONObject("fee")?.optJSONObject("levels") ?: JSONObject()
                val lObj = levels.optJSONObject(lvl) ?: levels.optJSONObject("medium") ?: JSONObject()
                val gas = parseBigInt(tx.optString("gas", tx.optString("gasLimit", rq.optString("gasLimit", "21000")))) ?: BigInteger.valueOf(21000)
                val maxFee = parseBigInt(lObj.optString("maxFee", ""))
                val tip = parseBigInt(lObj.optString("tip", "0")) ?: BigInteger.ZERO
                val gasPrice = parseBigInt(lObj.optString("gasPrice", "")) ?: BigInteger.ZERO
                val isLegacy = maxFee == null || maxFee <= BigInteger.ZERO
                val value = parseBigInt(tx.optString("value", "0")) ?: BigInteger.ZERO
                val dataHex = tx.optString("data", tx.optString("input", "0x"))
                val evmTx = KwChainsEvm.EvmTx(
                    type = if (isLegacy) 0 else 2,
                    chainId = rq.optLong("chainId", 1L),
                    nonce = rq.optLong("nonce", 0L),
                    gasLimit = gas,
                    gasPrice = if (isLegacy) gasPrice else BigInteger.ZERO,
                    maxFeePerGas = if (isLegacy) BigInteger.ZERO else maxFee!!,
                    maxPriorityFeePerGas = if (isLegacy) BigInteger.ZERO else tip.min(maxFee!!),
                    to = tx.optString("to", ""),
                    value = value,
                    data = if (dataHex.removePrefix("0x").isEmpty()) ByteArray(0) else KwBytes.unhex(dataHex),
                )
                val signed = KwChainsEvm.signTransaction(derived.privateKey, evmTx)
                val fee = gas.multiply(if (isLegacy) gasPrice else maxFee!!)
                out.put("result", JSONObject().put("raw", signed.rawHex).put("hash", signed.txHash))
                out.put("fee", fee.toString())
                out.put("level", lvl)
            }
            "solana_signMessage" -> {
                val bytes = decodeMessageBytes(p.optString("message", ""), p.optString("encoding", ""), p.optBoolean("isHex", false))
                val sig = KwChainsEd.solSignMessage(derived.privateKey, bytes)
                out.put("result", JSONObject().put("signature", KwBytes.base58Encode(sig)))
            }
            "solana_signTransaction" -> {
                val rawTx = KwBytes.base64Decode(p.optString("tx", ""))
                val (sig, signedBytes) = KwChainsEd.solSignSerializedTx(derived.privateKey, rawTx)
                out.put("result", JSONObject()
                    .put("signature", KwBytes.base58Encode(sig))
                    .put("transaction", KwBytes.base64Encode(signedBytes)))
            }
            "tron_signMessage" -> {
                val bytes = decodeMessageBytes(p.optString("message", ""), p.optString("encoding", ""), p.optBoolean("isHex", false))
                val sigHex = KwChainsAccount.trxSignMessage(derived.privateKey, bytes)
                out.put("result", JSONObject().put("signature", "0x$sigHex"))
            }
            "tron_signTransaction" -> {
                val rawHex = p.optString("raw_data_hex", p.optJSONObject("tx")?.optString("raw_data_hex", "") ?: "")
                val rawBytes = KwBytes.unhex(rawHex)
                val txId = KwBytes.sha256(rawBytes)
                val priv = KwBytes.unhex(derived.privateKey)
                val sig = KwBytes.secp256k1Sign(priv, txId)
                val hx = KwBytes.hex(sig.r) + KwBytes.hex(sig.s) + if (sig.v == 1) "1c" else "1b"
                out.put("result", JSONObject().put("signature", hx).put("txID", KwBytes.hex(txId)))
            }
            "sui_signPersonalMessage" -> {
                val bytes = decodeMessageBytes(p.optString("message", ""), p.optString("encoding", "base64"), p.optBoolean("isHex", false))
                val sig = KwChainsEd.suiSignMessage(derived.privateKey, bytes, from)
                val (_, pub) = KwChainsEd.suiDecodeKey(derived.privateKey)
                out.put("result", JSONObject().put("signature", sig).put("publicKey", KwBytes.base64Encode(pub)))
            }
            "sui_signTransaction" -> {
                val bcs = KwBytes.base64Decode(p.optString("tx", ""))
                val sig = KwChainsEd.suiSignTxBytes(derived.privateKey, bcs, from)
                val (_, pub) = KwChainsEd.suiDecodeKey(derived.privateKey)
                val digest = KwBytes.base58Encode(KwBytes.blake2b(KwBytes.concat("TransactionData::".toByteArray(), bcs), 32))
                out.put("result", JSONObject().put("signature", sig).put("digest", digest).put("publicKey", KwBytes.base64Encode(pub)))
            }
            "cardano_getPubKeys" -> {
                val drepPub = KwChainsUtxo.adaDecodeKey(derived.drepKey).pub
                val stakePub = KwChainsUtxo.adaDecodeKey(derived.stakeKey).pub
                out.put("result", JSONObject().put("drepPub", KwBytes.hex(drepPub)).put("stakePub", KwBytes.hex(stakePub)))
            }
            "cardano_signData" -> {
                val payloadHex = p.optString("payload", "")
                val targetAddr = p.optString("address", from)
                val res = KwChainsUtxo.adaSignData(derived.privateKey, targetAddr, payloadHex, from, derived.stakeKey, derived.drepKey)
                out.put("result", JSONObject().put("signature", res.signatureHex).put("key", res.keyHex))
            }
            "cardano_signTx" -> {
                val txHex = p.optString("tx", "")
                val (witHex, txHash) = KwChainsUtxo.adaSignTx(derived.privateKey, txHex, from, derived.stakeKey, derived.drepKey)
                out.put("result", JSONObject().put("witness", witHex).put("txHash", txHash))
            }
            "xrpl_getPublicKey" -> {
                out.put("result", JSONObject().put("publicKey", derived.publicKey.uppercase()).put("address", from))
            }
            "xrpl_signMessage" -> {
                val bytes = decodeMessageBytes(p.optString("message", ""), p.optString("encoding", ""), p.optBoolean("isHex", false))
                val (sig, pub) = KwChainsAccount.xrpSignMsg(derived.privateKey, bytes, from)
                out.put("result", JSONObject().put("signature", sig).put("publicKey", pub))
            }
            "btc_getPublicKey" -> {
                out.put("result", JSONObject().put("publicKey", derived.publicKey).put("address", from))
            }
            "btc_signMessage" -> {
                val bytes = decodeMessageBytes(p.optString("message", ""), p.optString("encoding", ""), p.optBoolean("isHex", false))
                val proto = p.optString("protocol", "ecdsa").lowercase()
                val res = if (proto == "bip322") KwChainsUtxo.btcSignBip322(derived.privateKey, bytes, from) else KwChainsUtxo.btcSignEcdsa(derived.privateKey, bytes)
                out.put("result", JSONObject()
                    .put("signature", res.signatureB64)
                    .put("messageHash", res.messageHashHex)
                    .put("address", from)
                    .put("protocol", proto))
            }
            "near_signMessage" -> {
                val nonceBytes = KwBytes.base64Decode(p.optString("nonce", ""))
                val sig = KwChainsEd.nearSignNep413(
                    derived.privateKey,
                    p.optString("message", ""),
                    p.optString("recipient", ""),
                    nonceBytes,
                    p.optString("callbackUrl", "").ifEmpty { null },
                )
                val (_, pub) = KwChainsEd.nearDecodeKey(derived.privateKey)
                out.put("result", JSONObject()
                    .put("accountId", from)
                    .put("publicKey", "ed25519:" + KwBytes.base58Encode(pub))
                    .put("signature", KwBytes.base64Encode(sig)))
            }
            "near_signTransactions" -> {
                val nd = rq.optJSONObject("near") ?: JSONObject()
                var nonce = (parseBigInt(nd.optString("nonce", "0")) ?: BigInteger.ZERO).toLong()
                val blockHash = nd.optString("blockHash", "")
                val txs = p.optJSONArray("txs") ?: JSONArray()
                val signedArr = JSONArray()
                val hashesArr = JSONArray()
                var pubStr = ""
                for (i in 0 until txs.length()) {
                    val t = txs.optJSONObject(i) ?: continue
                    nonce += 1L
                    val receiver = t.optString("receiverId", "")
                    val actions = t.optJSONArray("actions") ?: JSONArray()
                    val encodedActions = buildNearActions(actions)
                    val sg = KwChainsEd.nearSignTx(derived.privateKey, from, receiver, BigInteger.valueOf(nonce), blockHash, encodedActions)
                    signedArr.put(sg.rawBase64)
                    hashesArr.put(sg.txHashB58)
                    pubStr = sg.pubStr
                }
                out.put("result", JSONObject().put("signed", signedArr).put("hashes", hashesArr).put("publicKey", pubStr))
            }
            "icp_call" -> {
                val me = KwChainsAccount.icpPrinBytes(from)
                val nowMs = rq.optJSONObject("icp")?.optLong("nowMs", 0L)?.takeIf { it > 1_600_000_000_000L } ?: System.currentTimeMillis()
                val cl = KwChainsAccount.icpCall(
                    derived.privateKey,
                    p.optString("canisterId", ""),
                    p.optString("method", ""),
                    KwBytes.unhex(p.optString("arg", "")),
                    me,
                    nowMs,
                )
                out.put("result", JSONObject().put("envelope", cl.raw).put("requestId", cl.hash).put("content", cl.content))
            }
            "icp_signMessage" -> {
                val bytes = decodeMessageBytes(p.optString("message", ""), p.optString("encoding", ""), p.optBoolean("isHex", false))
                val sig = KwChainsAccount.icpSignMessage(derived.privateKey, bytes)
                out.put("result", JSONObject().put("signature", sig).put("publicKey", derived.publicKey))
            }
            "icp_passkey" -> {
                val rpId = p.optString("rpId", "id.ai")
                val op = p.optString("op", "get")
                val chal = KwBytes.unhex(p.optString("challenge", ""))
                val origin = p.optString("origin", "https://$rpId")
                val rObj = JSONObject()
                if (op == "create") {
                    val slotIdx = p.optInt("idx", 0)
                    val r = KwPasskey.make(derived.privateKey, rpId, slotIdx, chal, origin)
                    rObj.put("credId", r.credId).put("clientData", r.clientData).put("authData", r.authData)
                        .put("attObj", r.attObj).put("spki", r.spki).put("sig", r.sig).put("idx", slotIdx)
                } else {
                    val allow = p.optJSONArray("allow")
                    var res: KwPasskey.V1AssertResult? = null
                    var pickedIdx = p.optInt("idx", 0)
                    if (allow != null && allow.length() > 0) {
                        for (i in 0 until allow.length()) {
                            val ch = allow.optString(i, "")
                            val cb = try { KwBytes.unhex(ch) } catch (_: Exception) { continue }
                            val ix = KwPasskey.idxOf(cb)
                            if (ix >= 0) {
                                res = KwPasskey.assert(derived.privateKey, rpId, ix, chal, origin, cb)
                                if (res != null) { pickedIdx = ix; break }
                            }
                        }
                    } else {
                        res = KwPasskey.assert(derived.privateKey, rpId, pickedIdx, chal, origin)
                    }
                    if (res == null) throw IllegalStateException("This passkey belongs to another seed. Pair Hwallet with that seed in Kwallet and try again.")
                    rObj.put("credId", res.credId).put("clientData", res.clientData).put("authData", res.authData)
                        .put("sig", res.sig).put("idx", pickedIdx).put("userHandle", "")
                }
                val idList = KwPasskey.ids(derived.privateKey, rpId, 20)
                rObj.put("ids", JSONObject().put("rp", rpId).put("ids", JSONArray(idList as Collection<*>)))
                out.put("result", rObj)
            }
            "icp_iiNames" -> {
                val rpId = p.optString("rpId", "id.ai")
                val nowMs = p.optLong("nowMs", System.currentTimeMillis())
                val list = p.optJSONArray("list") ?: JSONArray()
                val calls = buildIcpIiNameCalls(derived.privateKey, rpId, nowMs, list)
                val idList = KwPasskey.ids(derived.privateKey, rpId, 20)
                out.put("result", JSONObject().put("calls", calls).put("ids", JSONObject().put("rp", rpId).put("ids", JSONArray(idList as Collection<*>))))
            }
            "pk_passkey" -> {
                return executeTextAuthPasskey(derived.privateKey, from, p)
            }
            "ton_proof" -> {
                val ver = rq.optJSONObject("ton")?.optString("version", "w5") ?: "w5"
                val res = KwChainsTon.tonProof(
                    seedHex = derived.privateKey,
                    domain = p.optString("domain", ""),
                    timestamp = p.optLong("timestamp", System.currentTimeMillis() / 1000L),
                    payload = p.optString("payload", ""),
                    from = from,
                    ver = ver,
                )
                val domBytes = res.domain.toByteArray(Charsets.UTF_8)
                out.put("result", JSONObject()
                    .put("signature", res.signature)
                    .put("timestamp", res.timestamp)
                    .put("domain", JSONObject().put("lengthBytes", domBytes.size).put("value", res.domain))
                    .put("payload", res.payload)
                    .put("address", res.address)
                    .put("stateInit", KwChainsTon.tonInitB64(derived.publicKey, ver))
                    .put("publicKey", derived.publicKey))
            }
            "ton_signData" -> {
                val res = KwChainsTon.tonSignData(
                    seedHex = derived.privateKey,
                    type = p.optString("type", "text"),
                    domain = p.optString("domain", ""),
                    timestamp = p.optLong("timestamp", System.currentTimeMillis() / 1000L),
                    from = from,
                    ver = rq.optJSONObject("ton")?.optString("version", "w5") ?: "w5",
                    text = p.optString("text", ""),
                    bytesB64 = p.optString("bytes", ""),
                    schema = p.optString("schema", ""),
                    cellB64 = p.optString("cell", ""),
                )
                out.put("result", JSONObject()
                    .put("signature", res.signature)
                    .put("address", res.address)
                    .put("timestamp", res.timestamp)
                    .put("domain", res.domain)
                    .put("payload", p))
            }
            "ton_sendTransaction" -> {
                val tn = rq.optJSONObject("ton") ?: JSONObject()
                val msgsArr = p.optJSONArray("messages") ?: JSONArray()
                val msgs = (0 until msgsArr.length()).mapNotNull { i ->
                    val mo = msgsArr.optJSONObject(i) ?: return@mapNotNull null
                    val bodyCell = mo.optString("payload", "").takeIf { it.isNotEmpty() }?.let { KwChainsTon.Cell.fromBoc(KwBytes.base64Decode(it)).firstOrNull() } ?: KwChainsTon.Cell.EMPTY
                    val siCell = mo.optString("stateInit", "").takeIf { it.isNotEmpty() }?.let { KwChainsTon.Cell.fromBoc(KwBytes.base64Decode(it)).firstOrNull() }
                    val siObj = siCell?.let {
                        val sl = it.beginParse()
                        val hasSplit = sl.loadBit()
                        if (hasSplit) sl.loadUint(5)
                        val hasSpecial = sl.loadBit()
                        if (hasSpecial) sl.loadUint(2)
                        val code = sl.loadMaybeRef() ?: KwChainsTon.Cell.EMPTY
                        val data = sl.loadMaybeRef() ?: KwChainsTon.Cell.EMPTY
                        KwChainsTon.StateInit(code, data)
                    }
                    val dest = KwChainsTon.tonOk(mo.optString("address", ""))
                    val amt = parseBigInt(mo.optString("amount", "0")) ?: BigInteger.ZERO
                    KwChainsTon.InternalMsg(dest, amt, bounce = true, init = siObj, body = bodyCell)
                }
                val ver = tn.optString("version", "w5")
                val seqno = tn.optInt("seqno", 0)
                val deployed = tn.optBoolean("deployed", false)
                val validUntil = p.optLong("validUntil", System.currentTimeMillis() / 1000L + 300L)
                val seed32 = KwBytes.unhex(derived.privateKey)
                val stateInit = KwChainsTon.walletStateInit(KwBytes.ed25519Pub(seed32), ver)
                val (bocB64, hashHex) = KwChainsTon.signExternal(seed32, ver, stateInit, seqno, deployed, validUntil, msgs)
                out.put("result", JSONObject().put("boc", bocB64).put("hash", hashHex))
            }
            else -> throw IllegalStateException("Unsupported dApp method: $m")
        }

        store.appendActivityLog("Hwallet ${DAPP_TITLES[m] ?: m}", rq.optString("origin", "").take(40))
        return out
    }

    /** TextAuth `pk_passkey` (v1 & v2 + PRF) — 0-byte, re-derived on demand, never stored. */
    private fun executeTextAuthPasskey(icpPrivHex: String, from: String, p: JSONObject): JSONObject {
        val op = p.optString("op", "get")
        val rpId = p.optString("rpId", "")
        val uv = p.optBoolean("uv", true)
        val resObj = JSONObject()
            .put("status", "ok")
            .put("method", "pk_passkey")
            .put("op", op)

        var usedSlot = p.optInt("slot", 0)
        var usedV2: KwPasskey.Selector? = null
        var credIdOut = ""

        if (op == "create") {
            val useV2 = p.optInt("v", 1) == 2
            if (useV2) {
                val uObj = p.optJSONObject("user")
                val uName = uObj?.optString("name", "") ?: ""
                val uIdBytes = uObj?.optString("id", "")?.takeIf { it.isNotEmpty() }?.let { KwBytes.base64UrlDecode(it) } ?: ByteArray(0)
                val w = if (uName.isNotEmpty()) {
                    val nonce = KwPasskey.randomNonce16()
                    val cred = KwPasskey.sealName2(from, rpId, uName, uIdBytes, System.currentTimeMillis() / 1000L, nonce)
                    usedV2 = KwPasskey.Selector.Name(nonce)
                    Pair(usedV2!!, cred)
                } else {
                    val n = p.optInt("slot", 1).coerceAtLeast(1)
                    usedSlot = n
                    usedV2 = KwPasskey.Selector.Slot(n)
                    Pair(usedV2!!, KwPasskey.slotId2(from, rpId, n))
                }
                val r = KwPasskey.makeH2(icpPrivHex, rpId, w.first, w.second, uv)
                credIdOut = r.credId
                resObj.put("credId", r.credId).put("x", r.x).put("y", r.y)
                    .put("publicKey", r.publicKey).put("cose", r.cose)
                    .put("authData", r.authData).put("attestationObject", r.attestationObject)
                    .put("slot", if (w.first is KwPasskey.Selector.Slot) usedSlot else 0)
                    .put("type", if (w.first is KwPasskey.Selector.Slot) "slot" else "name")
            } else {
                val r = KwPasskey.makeH(icpPrivHex, rpId, usedSlot, uv)
                credIdOut = r.credId
                resObj.put("credId", r.credId).put("x", r.x).put("y", r.y)
                    .put("publicKey", r.publicKey).put("cose", r.cose)
                    .put("authData", r.authData).put("attestationObject", r.attestationObject)
                    .put("slot", usedSlot)
            }
        } else {
            val adBytes = KwBytes.base64UrlDecode(p.optString("authData", ""))
            val cdhBytes = KwBytes.base64UrlDecode(p.optString("clientDataHash", ""))
            val allowArr = p.optJSONArray("allow")
            var asserted: KwPasskey.HostAssertResult? = null
            var userHandle: String? = null

            if (allowArr != null && allowArr.length() > 0) {
                for (i in 0 until allowArr.length()) {
                    val credB64u = allowArr.optString(i, "")
                    val credBytes = try { KwBytes.base64UrlDecode(credB64u) } catch (_: Exception) { continue }
                    // Try v2/v3 first if 160 bytes
                    if (credBytes.size == KwPasskey.PK2_LEN) {
                        val found = KwPasskey.find(listOf(KwPasskey.KeyEntry(from, icpPrivHex)), rpId, credBytes)
                        if (found != null && found.selector != null) {
                            val r = if (found.version == 3) {
                                KwPasskey.assertH3(icpPrivHex, rpId, found.selector, credBytes, adBytes, cdhBytes)
                            } else {
                                KwPasskey.assertH2(icpPrivHex, rpId, found.selector, credBytes, adBytes, cdhBytes)
                            }
                            usedV2 = found.selector
                            val opened = found.opened
                            if (opened is KwPasskey.OpenedId.Name && opened.uid.isNotEmpty()) {
                                userHandle = KwBytes.base64UrlEncode(opened.uid)
                            }
                            usedSlot = (found.selector as? KwPasskey.Selector.Slot)?.n ?: 0
                            asserted = r
                            break
                        }
                    }
                    // Try v1
                    val ix = KwPasskey.idxOf(credBytes)
                    if (ix >= 0) {
                        val r = KwPasskey.assertH(icpPrivHex, rpId, ix, adBytes, cdhBytes, credBytes)
                        if (r != null) {
                            usedSlot = ix
                            asserted = r
                            break
                        }
                    }
                }
            } else {
                // Single slot fallback
                asserted = KwPasskey.assertH(icpPrivHex, rpId, usedSlot, adBytes, cdhBytes, null)
            }

            if (asserted == null) {
                throw IllegalStateException("This passkey belongs to another seed. Pair TextAuth with that seed in Kwallet and try again.")
            }
            credIdOut = asserted.credId
            resObj.put("credId", asserted.credId)
                .put("authData", asserted.authData)
                .put("sig", asserted.sig)
                .put("slot", usedSlot)
                .put("userHandle", userHandle ?: JSONObject.NULL)
            if (usedV2 != null) {
                resObj.put("type", if (usedV2 is KwPasskey.Selector.Slot) "slot" else "name")
            }
        }

        // PRF extension (v3.99.45)
        val prfObj = p.optJSONObject("prf")
        val prfSalts = mutableListOf<ByteArray>()
        if (prfObj != null) {
            val byCred = prfObj.optJSONObject("byCredential")?.optJSONObject(credIdOut)
            val src = byCred ?: prfObj
            src.optString("first", "").takeIf { it.isNotEmpty() }?.let { prfSalts.add(KwBytes.base64UrlDecode(it)) }
            src.optString("second", "").takeIf { it.isNotEmpty() }?.let { prfSalts.add(KwBytes.base64UrlDecode(it)) }
        }
        if (prfSalts.isNotEmpty()) {
            val outputs = if (usedV2 != null) KwPasskey.prfH2(icpPrivHex, rpId, usedV2!!, prfSalts) else KwPasskey.prfH(icpPrivHex, rpId, usedSlot, prfSalts)
            val po = JSONObject().put("first", outputs[0])
            if (outputs.size > 1) po.put("second", outputs[1])
            resObj.put("prf", po).put("prfOn", true)
        } else if (p.optBoolean("prfOn", false)) {
            resObj.put("prfOn", true)
        }

        return resObj
    }

    /**
     * Headless read-only Internet Identity names lookup (`kwQuiet` in web/index.html).
     * Never opens a window or signs funds; refuses everything except `icp_iiNames`.
     */
    fun runQuietIcpIiNames(appContext: Context, bodyJson: String): String {
        return try {
            val rq = JSONObject(bodyJson)
            if (rq.optString("method") != "icp_iiNames" || rq.optString("chain") != "icp") {
                return JSONObject().put("status", "error").put("error", "refused").toString()
            }
            val from = rq.optString("from", "")
            val p = rq.optJSONObject("params") ?: JSONObject()
            val rpId = p.optString("rpId", "")
            val nowMs = p.optLong("nowMs", 0L)
            if (!Regex("^(identity\\.ic0\\.app|identity\\.internetcomputer\\.org|id\\.ai)$").matches(rpId) || nowMs <= 1_600_000_000_000L) {
                return JSONObject().put("status", "error").put("error", "bad request").toString()
            }
            val store = KwStore.get(appContext)
            if (store.isLocked() || store.isRequirePinToSign()) {
                return JSONObject().put("status", "locked").toString()
            }
            val rec = findPairingForAddress(store, rq, from, "icp")
                ?: return JSONObject().put("status", "error").put("error", "not paired").toString()
            if (rec.optString("seedType", "bip39") != "bip39") {
                return JSONObject().put("status", "error").put("error", "seed type").toString()
            }
            val sec = resolveSecretRecord(store, rq, rec)
                ?: return JSONObject().put("status", "locked").toString()
            val mn = sec.optString("m", "")
            val pp = sec.optString("p", "")
            val idx = sec.optInt("index", 0)
            val derived = KwDerive.derive("icp", mn, pp, idx, KwDerive.DEFAULT_PATHS["icp"]!!, "bip39")
            if (derived.address != from) {
                return JSONObject().put("status", "error").put("error", "address mismatch").toString()
            }
            val list = p.optJSONArray("list") ?: JSONArray()
            val calls = buildIcpIiNameCalls(derived.privateKey, rpId, nowMs, list)
            val ids = KwPasskey.ids(derived.privateKey, rpId, 20)
            JSONObject()
                .put("status", "signed")
                .put("method", "icp_iiNames")
                .put("result", JSONObject().put("calls", calls).put("ids", JSONObject().put("rp", rpId).put("ids", JSONArray(ids as Collection<*>))))
                .toString()
        } catch (e: Exception) {
            JSONObject().put("status", "error").put("error", (e.message ?: "error").take(160)).toString()
        }
    }

    private fun buildIcpIiNameCalls(icpPrivHex: String, rpId: String, nowMs: Long, list: JSONArray): JSONArray {
        val out = JSONArray()
        val iiCanister = "rdmx6-jaaaa-aaaaa-aaadq-cai"
        for (idxItem in 0 until minOf(list.length(), 20)) {
            val item = list.optJSONObject(idxItem) ?: continue
            val i = item.optInt("i", -1)
            val aStr = item.optString("a", "")
            if (i !in 0..3999 || !Regex("^\\d{1,20}$").matches(aStr)) continue
            var v = aStr.toBigInteger()
            val le8 = ByteArray(8) { k -> val b = v.and(BigInteger.valueOf(255)).toByte(); v = v.shiftRight(8); b }
            val arg = KwBytes.concat(KwBytes.unhex("4449444c000178"), le8)
            val coseHex = KwBytes.hex(KwPasskey.coseOf(icpPrivHex, rpId, i))
            val call = KwChainsAccount.icpPkCall(
                coseHex = coseHex,
                canister = iiCanister,
                method = "identity_info",
                arg = arg,
                nowMs = nowMs,
                signFn = { msg ->
                    val asrt = KwPasskey.assert(icpPrivHex, rpId, i, msg, "https://$rpId")!!
                    KwChainsAccount.WebAuthnSig(asrt.authData, asrt.clientData, asrt.sig)
                },
            )
            out.put(JSONObject().put("i", i).put("a", aStr).put("envelope", call.raw).put("requestId", call.hash))
        }
        return out
    }

    private fun buildNearActions(actions: JSONArray): List<KwChainsEd.NearAction> {
        val out = mutableListOf<KwChainsEd.NearAction>()
        for (i in 0 until actions.length()) {
            val a = actions.optJSONObject(i) ?: continue
            val type = a.optString("type", "")
            val params = a.optJSONObject("params") ?: a
            when (type) {
                "Transfer" -> {
                    val dep = parseBigInt(params.optString("deposit", "0")) ?: BigInteger.ZERO
                    out.add(KwChainsEd.NearAction.Transfer(dep))
                }
                "FunctionCall" -> {
                    val method = params.optString("methodName", "")
                    val argsRaw = params.opt("args")
                    val argsBytes = when (argsRaw) {
                        is String -> argsRaw.toByteArray(Charsets.UTF_8)
                        is JSONObject -> argsRaw.toString().toByteArray(Charsets.UTF_8)
                        else -> "{}".toByteArray(Charsets.UTF_8)
                    }
                    val gas = parseBigInt(params.optString("gas", "30000000000000")) ?: BigInteger.valueOf(30_000_000_000_000L)
                    val dep = parseBigInt(params.optString("deposit", "0")) ?: BigInteger.ZERO
                    out.add(KwChainsEd.NearAction.FunctionCall(method, argsBytes, gas, dep))
                }
                "DeleteAccount" -> {
                    out.add(KwChainsEd.NearAction.DeleteAccount(params.optString("beneficiaryId", "")))
                }
            }
        }
        return out
    }

    private fun verifyDerivedAddress(net: String, derived: KwDerive.DerivedAccount, want: String) {
        if (want.isEmpty()) return
        val ok = when (net) {
            "eth", "sui" -> derived.address.equals(want, ignoreCase = true)
            "ton" -> {
                val wid = try { KwChainsTon.tonOk(want).toRawString() } catch (_: Exception) { "" }
                val g1 = try { KwChainsTon.tonOk(derived.address).toRawString() } catch (_: Exception) { "" }
                val g2 = try { KwChainsTon.tonOk(derived.v4Address).toRawString() } catch (_: Exception) { "" }
                wid.isNotEmpty() && (wid == g1 || wid == g2)
            }
            else -> derived.address == want
        }
        if (!ok) throw IllegalStateException("The paired seed no longer derives ${shortAddr(want)}.")
    }

    private fun findPairingForAddress(store: KwStore, rq: JSONObject, addr: String, net: String): JSONObject? {
        val air = rq.optJSONObject("air")
        if (air != null) {
            val rid = air.optString("rid", "")
            val arr = store.loadAirGap()
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                if (r.optString("id") == rid || matchesAddress(r, addr, net)) return r
            }
            return null
        }
        // Check public index first (works even while vault is locked), then full pairings
        val pubJson = store.getItem("kw-hw-pub")
        if (!pubJson.isNullOrEmpty()) {
            try {
                val arr = JSONArray(pubJson)
                for (i in 0 until arr.length()) {
                    val r = arr.optJSONObject(i) ?: continue
                    if (matchesAddress(r, addr, net)) return r
                }
            } catch (_: Exception) {}
        }
        val pairings = store.loadPairings()
        for (i in 0 until pairings.length()) {
            val r = pairings.optJSONObject(i) ?: continue
            if (matchesAddress(r, addr, net)) return r
        }
        return null
    }

    private fun matchesAddress(r: JSONObject, addr: String, net: String): Boolean {
        if (addr.isEmpty()) return false
        val addrs = r.optJSONObject("addrs") ?: return false
        val a = addrs.optString(net, "")
        if (a.isEmpty()) return false
        return when (net) {
            "eth", "sui" -> a.equals(addr, ignoreCase = true)
            "ton" -> {
                val w = try { KwChainsTon.tonOk(addr).toRawString() } catch (_: Exception) { "" }
                val g1 = try { KwChainsTon.tonOk(a).toRawString() } catch (_: Exception) { "" }
                val g2 = try { KwChainsTon.tonOk(r.optString("tonV4", "")).toRawString() } catch (_: Exception) { "" }
                w.isNotEmpty() && (w == g1 || w == g2)
            }
            "xmr" -> a == addr || r.optString("xmrPrimary", "") == addr
            else -> a == addr
        }
    }

    private fun resolveSecretRecord(store: KwStore, rq: JSONObject, pubRec: JSONObject): JSONObject? {
        if (pubRec.optString("m", "").isNotEmpty()) return pubRec
        val id = pubRec.optString("id", "")
        val sid = pubRec.optString("sid", "")
        val lists = listOf(store.loadPairings(), store.loadAirGap())
        for (arr in lists) {
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                if (r.optString("m", "").isEmpty()) continue
                if ((id.isNotEmpty() && r.optString("id") == id) || (sid.isNotEmpty() && r.optString("sid") == sid)) {
                    return r
                }
            }
        }
        // Fallback: current seed in wallet-gen-state-v2
        store.loadWalletState()?.let { st ->
            val m = st.optString("mnemonic", "")
            val p = st.optString("passphrase", "")
            if (m.isNotEmpty() && sid.isNotEmpty() && KwSeeds.seedId(m, p) == sid) {
                return JSONObject().put("m", m).put("p", p).put("seedType", st.optString("seedType", "bip39")).put("index", pubRec.optInt("index", 0))
            }
        }
        return null
    }

    private fun syncPublicIndexAndMirror(appContext: Context, store: KwStore, pairings: JSONArray) {
        val pubArr = JSONArray()
        val sids = JSONArray()
        val seenSids = HashSet<String>()
        for (i in 0 until pairings.length()) {
            val r = pairings.optJSONObject(i) ?: continue
            val pub = JSONObject()
                .put("id", r.optString("id"))
                .put("sid", r.optString("sid"))
                .put("label", r.optString("label"))
                .put("index", r.optInt("index", 0))
                .put("seedType", r.optString("seedType", "bip39"))
                .put("addrs", r.optJSONObject("addrs") ?: JSONObject())
            if (r.has("tonV4")) pub.put("tonV4", r.optString("tonV4"))
            if (r.has("xmrPrimary")) pub.put("xmrPrimary", r.optString("xmrPrimary"))
            pubArr.put(pub)
            val sid = r.optString("sid", "")
            if (sid.isNotEmpty() && seenSids.add(sid)) sids.put(sid)
        }
        store.setItem("kw-hw-pub", pubArr.toString())
        try { KwLinkState.setMirror(appContext, sids.toString()) } catch (_: Exception) {}
    }

    private fun estimateFeeDisplay(rq: JSONObject, chain: String, meta: ChainMeta, lvl: String): String {
        val levels = rq.optJSONObject("fee")?.optJSONObject("levels")
        val lObj = levels?.optJSONObject(lvl) ?: levels?.optJSONObject("medium")
        return when (chain) {
            "evm" -> {
                val gas = parseBigInt(rq.optString("gasLimit", "21000")) ?: BigInteger.valueOf(21000)
                val mf = parseBigInt(lObj?.optString("maxFee", "") ?: "")
                val gp = parseBigInt(lObj?.optString("gasPrice", "") ?: "")
                val l1 = parseBigInt(rq.optString("l1Fee", "0")) ?: BigInteger.ZERO
                val perGas = if (mf != null && mf > BigInteger.ZERO) mf else (gp ?: BigInteger.ZERO)
                val fee = gas.multiply(perGas).add(l1)
                "${fmtUnits(fee, 18, 8)} ${meta.sym}"
            }
            "sol" -> {
                val cu = rq.optJSONObject("sol")?.optLong("cuLimit", 200000L) ?: 200000L
                val price = lObj?.optLong("cuPrice", 0L) ?: 0L
                val fee = BigInteger.valueOf(5000L + (price * cu + 999_999L) / 1_000_000L)
                "${fmtUnits(fee, 9, 8)} SOL"
            }
            "btc" -> {
                val rate = lObj?.optDouble("rate", 2.0) ?: 2.0
                "$rate sat/vB"
            }
            "trx" -> {
                val est = parseBigInt(rq.optJSONObject("trx")?.optString("estFee", "0") ?: "0") ?: BigInteger.ZERO
                if (est == BigInteger.ZERO) "Free (covered by bandwidth)" else "${fmtUnits(est, 6, 6)} TRX"
            }
            "xrp" -> {
                val d = parseBigInt(lObj?.optString("drops", "12") ?: "12") ?: BigInteger.valueOf(12)
                "${fmtUnits(d, 6, 6)} XRP"
            }
            "sui" -> {
                val b = parseBigInt(rq.optJSONObject("sui")?.optString("gasBudget", "10000000") ?: "10000000") ?: BigInteger.valueOf(10_000_000)
                "Up to ${fmtUnits(b, 9, 6)} SUI"
            }
            "xmr" -> {
                val f = parseBigInt(rq.optJSONObject("xmr")?.optString("fee", "0") ?: "0") ?: BigInteger.ZERO
                "${fmtUnits(f, 12, 8)} XMR"
            }
            "icp" -> {
                val f = parseBigInt(rq.optJSONObject("icp")?.optString("fee", "10000") ?: "10000") ?: BigInteger.valueOf(10_000)
                "${fmtUnits(f, 8, 8)} ICP"
            }
            "ton" -> {
                val f = parseBigInt(rq.optJSONObject("ton")?.optString("fee", "10000000") ?: "10000000") ?: BigInteger.valueOf(10_000_000)
                "\u2248 ${fmtUnits(f, 9, 6)} TON"
            }
            else -> "Network fee"
        }
    }

    fun decodeMessageBytes(raw: String, encoding: String, isHex: Boolean): ByteArray {
        if (encoding == "base64") return try { Base64.decode(raw, Base64.DEFAULT) } catch (_: Exception) { raw.toByteArray(Charsets.UTF_8) }
        if (isHex || encoding == "hex" || (raw.startsWith("0x") && raw.length >= 4 && raw.length % 2 == 0 && Regex("^0x[0-9a-fA-F]+$").matches(raw))) {
            return KwBytes.unhex(raw)
        }
        return raw.toByteArray(Charsets.UTF_8)
    }

    private fun decodeReadableUtf8(bytes: ByteArray): String? {
        return try {
            val s = String(bytes, Charsets.UTF_8)
            if (s.toByteArray(Charsets.UTF_8).contentEquals(bytes) && s.all { it == '\n' || it == '\r' || it == '\t' || it.code >= 0x20 }) s else null
        } catch (_: Exception) { null }
    }

    fun parseBigInt(s: String?): BigInteger? {
        val t = s?.trim().orEmpty()
        if (t.isEmpty()) return null
        return try {
            if (t.startsWith("0x", ignoreCase = true)) BigInteger(t.substring(2).ifEmpty { "0" }, 16)
            else BigInteger(t)
        } catch (_: Exception) { null }
    }

    fun fmtUnits(v: BigInteger, decimals: Int, maxFrac: Int = 8): String {
        if (decimals <= 0) return v.toString()
        val bd = BigDecimal(v).movePointLeft(decimals).setScale(minOf(decimals, maxFrac), RoundingMode.DOWN).stripTrailingZeros()
        return bd.toPlainString()
    }

    fun shortAddr(a: String): String = if (a.length <= 14) a else "${a.take(6)}\u2026${a.takeLast(4)}"
}
