package app.kwallet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import app.kwallet.storage.KwStore
import app.kwallet.ui.KwLockScreen
import app.kwallet.ui.KwTheme
import app.kwallet.ui.SignSheetScreen
import org.json.JSONObject

/**
 * Hwallet / TextAuth / QR air-gap sign page (pure native Jetpack Compose, zero WebView).
 * Not in the launcher, not in recents. Opens only for verified callers (same-key Hwallet,
 * cert-pinned TextAuth, or Kwallet itself for QR air-gap), runs one request, and returns
 * signed / paired / ok / rejected / error. Still zero INTERNET permission.
 * Preserves all IPC contracts: live Binder link (`kwlink`), `SIGN_FEED` broadcast + `KwLinkService`,
 * `reqUri`/`resUri` handoff files, `KwTaLinkService.emit`, and `KwEngine.keep` gated on `taPairOpen()`.
 */
open class SignActivity : KwActivity() {
    private var req = ""
    private var reqId = ""
    @Volatile internal var callerPkg = ""
    private var resUri: android.net.Uri? = null
    private var rid = ""
    private var replied = false
    private var taMethod = ""
    private var feedOn = false
    private var tAsk = 0L
    private var tCreate = 0L
    @Volatile private var sheetShown = false
    private val dogH = android.os.Handler(android.os.Looper.getMainLooper())
    private val dogReveal = Runnable {
        if (!sheetShown && !replied && !isFinishing) {
            Log.w("KwSign", "sheet not ready after 10 s, revealing")
            revealSign()
        }
    }
    @Volatile private var lastStage = ""

    // Live Compose state for feeds & in-sheet PIN unlock prompt
    private var feedTick by mutableIntStateOf(0)
    private var latestFeedJson by mutableStateOf<String?>(null)
    private var pinPromptCallback by mutableStateOf<((Boolean) -> Unit)?>(null)

    private var hLink: android.os.IBinder? = null
    private val hDeath = android.os.IBinder.DeathRecipient {
        Log.w("KwSign", "Hwallet's process died; closing the sheet")
        hLink = null
        runOnUiThread {
            if (!replied && !isFinishing) reply("{\"status\":\"rejected\",\"error\":\"Hwallet closed\"}")
        }
    }
    private val kLink = object : android.os.Binder() {
        override fun onTransact(code: Int, data: android.os.Parcel, rp: android.os.Parcel?, flags: Int): Boolean {
            if (code != LINK_CANCEL && code != LINK_PING) return super.onTransact(code, data, rp, flags)
            if (!uidIsCaller(android.os.Binder.getCallingUid())) return false
            if (code == LINK_CANCEL) {
                val id = try { data.readString() ?: "" } catch (_: Exception) { "" }
                if (id.isEmpty() || id == reqId) runOnUiThread {
                    if (!replied && !isFinishing) {
                        Log.i("KwSign", "Hwallet cancelled the request")
                        this@SignActivity.reply("{\"status\":\"rejected\",\"error\":\"Cancelled in Hwallet\"}")
                    }
                }
            }
            return true
        }
    }

    private fun uidIsHwallet(uid: Int): Boolean = try {
        (packageManager.getPackagesForUid(uid) ?: emptyArray()).any { it == HWALLET } &&
            packageManager.checkSignatures(packageName, HWALLET) == PackageManager.SIGNATURE_MATCH
    } catch (_: Exception) { false }

    private fun uidIsCaller(uid: Int): Boolean = if (callerPkg == TEXTAUTH) try {
        (packageManager.getPackagesForUid(uid) ?: emptyArray()).any { it == TEXTAUTH } && textAuthPinned(packageManager)
    } catch (_: Exception) { false } else uidIsHwallet(uid)

    private var linkSentSelf = false
    internal fun linkSend(st: String, detail: String = "") {
        val b = hLink ?: return
        val d = android.os.Parcel.obtain()
        try {
            d.writeString(reqId); d.writeString(st.take(24)); d.writeString(detail.take(200))
            d.writeStrongBinder(if (!linkSentSelf) kLink else null)
            b.transact(LINK_STATUS, d, null, android.os.IBinder.FLAG_ONEWAY)
            linkSentSelf = true
        } catch (e: Exception) { Log.w("KwSign", "link send failed: $e") } finally { d.recycle() }
    }

    internal fun onStage(s: String) {
        lastStage = s.take(160)
        Log.i("KwSign", "stage +${SystemClock.uptimeMillis() - tCreate}ms $lastStage")
        runOnUiThread { linkSend("stage", lastStage) }
    }

    internal fun onState(st: String, detail: String) {
        runOnUiThread { linkSend(st, detail) }
    }

    override val signPage: Boolean = true
    override fun bootColor(c: Int): Int {
        val dark = getSharedPreferences("kw", MODE_PRIVATE).getBoolean("dark", false)
        return if (dark) 0xFF0E1117.toInt() else 0xFFF8F9FA.toInt()
    }

    protected open fun callerOk(): Boolean {
        val caller = callingActivity?.packageName ?: return false
        if (caller == packageName && intent.getBooleanExtra("air", false)) { callerPkg = packageName; return true }
        if (caller == TEXTAUTH) { if (!textAuthPinned(packageManager)) return false; callerPkg = TEXTAUTH; return true }
        if (caller != HWALLET) return false
        val ok = try { packageManager.checkSignatures(packageName, caller) == PackageManager.SIGNATURE_MATCH } catch (_: Exception) { false }
        if (ok) callerPkg = HWALLET
        return ok
    }

    internal fun callerPkgOf(): String = callerPkg
    internal fun taPairOpen(): Boolean = callerPkg == TEXTAUTH && taMethod == "pk_pair" && !replied
    internal fun reqJson(): String = req

    private var callerChecked = false

    private val feedRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val id = i.getStringExtra("id") ?: return
            val f = i.getStringExtra("feed") ?: return
            onFeed(id, f)
        }
    }

    internal fun onFeed(id: String, f: String) {
        if (replied || id.isEmpty() || id != reqId || f.length > 262144) return
        runOnUiThread {
            latestFeedJson = f
            feedTick += 1
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        tCreate = SystemClock.uptimeMillis()
        tAsk = intent.getLongExtra("t0", 0L)
        KwSecure.window(window)

        var ok = callerOk()
        callerChecked = ok
        req = if (ok) readReq() else ""
        val rq = try { JSONObject(req) } catch (_: Exception) { null }
        reqId = rq?.optString("id", "") ?: ""

        val airIntent = callingActivity?.packageName == packageName
        if (ok && (if (rq == null) airIntent else rq.has("air") != airIntent)) { ok = false; callerChecked = false; req = "" }
        if (ok && callerPkg == TEXTAUTH && (rq == null || !((rq.optString("action") == "dapp" && rq.optString("method") in TEXTAUTH_METHODS) ||
                (rq.optString("action") == "sign" && rq.optString("chain") == "icp")))) {
            ok = false; callerChecked = false; req = ""
        }
        if (ok && callerPkg == KCM && (rq == null || rq.optString("action") != "dapp" || rq.optString("method") != "pk_passkey")) {
            ok = false; callerChecked = false; req = ""
        }
        if (!ok) callerPkg = ""
        setResult(
            RESULT_CANCELED,
            Intent().putExtra(
                "res",
                if (ok) "{\"status\":\"rejected\"}"
                else "{\"status\":\"refused\",\"error\":\"Kwallet did not accept this request. Update Kwallet and TextAuth, then try again.\"}",
            ),
        )
        if (!ok) refused()
        super.onCreate(null)
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
        if (!ok) { replied = true; finish(); return }

        open = this
        KwWarm.host = this
        dogH.postDelayed(dogReveal, 10000)
        try {
            hLink = intent.extras?.getBinder("kwlink")
            hLink?.linkToDeath(hDeath, 0)
        } catch (e: Exception) { Log.w("KwSign", "no live link: $e"); hLink = null }
        linkSend("received")
        if (callerPkg == TEXTAUTH) try {
            taMethod = if (rq != null) rq.optString("method", rq.optString("action", "")) else ""
            KwTaLinkService.emit("sign", JSONObject().put("st", "start").put("method", taMethod))
        } catch (_: Exception) {}
        try {
            ContextCompat.registerReceiver(this, feedRx, IntentFilter(FEED_ACTION), FEED_PERM, null, ContextCompat.RECEIVER_EXPORTED)
            feedOn = true
        } catch (_: Exception) {}
    }

    override fun onComposeReady(view: ComposeView) {
        view.filterTouchesWhenObscured = true
        val store = KwStore.get(applicationContext)
        view.setContent {
            KwTheme(themePref = "dark", uiStyle = store.getUiStyle(), materialYou = store.isMaterialYou()) {
                Box(Modifier.fillMaxSize()) {
                    SignSheetScreen(
                        reqJson = req,
                        callerPkg = callerPkg,
                        feedTick = feedTick,
                        latestFeedJson = latestFeedJson,
                        onSheetReady = { onSheetReady() },
                        onStage = { s -> onStage(s) },
                        onState = { st, d -> onState(st, d) },
                        onEngineKeep = { slot, m, i, n -> engineKeep(slot, m, i, n) },
                        onRequestAuth = { title, cb -> runAuthGate(store, title, cb) },
                        onFinish = { json -> reply(json) },
                    )

                    val pinCb = pinPromptCallback
                    if (pinCb != null) {
                        KwLockScreen(
                            store = store,
                            bioAvailable = store.hasBiometric() && bioStatus() == "ok",
                            onUnlocked = {
                                pinPromptCallback = null
                                pinCb(true)
                            },
                            onRequestBioUnlock = { onBioResult ->
                                val wb = store.getItem("kw-vault-v1")?.let {
                                    try { JSONObject(it).optString("wb", "") } catch (_: Exception) { "" }
                                }.orEmpty()
                                if (wb.isEmpty()) {
                                    onBioResult(false, "Biometric not enrolled")
                                } else {
                                    bioCrypt("dec", wb, "Confirm to sign") { r ->
                                        if (r.startsWith("ok:")) {
                                            val raw = try { Base64.decode(r.removePrefix("ok:"), Base64.NO_WRAP) } catch (_: Exception) { null }
                                            if (raw != null && store.openWithDek(raw)) {
                                                KwPinTries.reset(applicationContext)
                                                onBioResult(true, null)
                                            } else onBioResult(false, "Could not unlock vault")
                                        } else {
                                            if (r == "invalid") store.clearBiometric()
                                            onBioResult(false, r)
                                        }
                                    }
                                }
                            },
                            onWipeAll = {
                                pinPromptCallback = null
                                pinCb(false)
                            },
                        )
                    }
                }
            }
        }
    }

    private fun runAuthGate(store: KwStore, title: String, onResult: (Boolean) -> Unit) {
        if (store.isEncrypted()) {
            val wb = store.getItem("kw-vault-v1")?.let {
                try { JSONObject(it).optString("wb", "") } catch (_: Exception) { "" }
            }.orEmpty()
            if (store.hasBiometric() && bioStatus() == "ok" && wb.isNotEmpty()) {
                bioCrypt("dec", wb, title) { r ->
                    if (r.startsWith("ok:")) {
                        val raw = try { Base64.decode(r.removePrefix("ok:"), Base64.NO_WRAP) } catch (_: Exception) { null }
                        if (raw != null && store.openWithDek(raw)) {
                            KwPinTries.reset(applicationContext)
                            onResult(true)
                        } else {
                            pinPromptCallback = onResult
                        }
                    } else if (r == "cancel") {
                        onResult(false)
                    } else {
                        if (r == "invalid") store.clearBiometric()
                        pinPromptCallback = onResult
                    }
                }
            } else {
                pinPromptCallback = onResult
            }
        } else {
            devAuth(title) { r ->
                onResult(r == "ok" || r == "nolock")
            }
        }
    }

    /** Store TextAuth keys in KwEngine ONLY while a verified TextAuth pk_pair request is open. */
    private fun engineKeep(slot: String, m: String, i: String, n: String): Boolean {
        if (!taPairOpen()) return false
        val f = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        val mb = try { Base64.decode(m, f) } catch (_: Exception) { return false }
        val ib = try { Base64.decode(i, f) } catch (_: Exception) { mb.fill(0); return false }
        val nb = if (Regex("^[0-9a-fA-F]{64}$").matches(n)) KwEngineCore.unhex(n.lowercase()) else null
        return try {
            KwEngine.keep(applicationContext, slot, mb, ib, nb)
        } finally {
            mb.fill(0); ib.fill(0); nb?.fill(0)
        }
    }

    internal fun onSheetReady() {
        sheetShown = true
        dogH.removeCallbacks(dogReveal)
        revealSign()
        linkSend("sheet", lastStage)
        val now = SystemClock.uptimeMillis()
        Log.i("KwSign", "sheet ready create+${now - tCreate}ms" + (if (tAsk > 0) " ask+${now - tAsk}ms" else "") + " native")
    }

    protected open fun refused() {}
    protected open fun deliver(json: String): Boolean = false

    protected open fun readReq(): String {
        rid = (intent.getStringExtra("rid") ?: "").take(64)
        val ru = intent.getStringExtra("resUri")
        val qu = intent.getStringExtra("reqUri")
        val hx = if (callerPkg == TEXTAUTH) "content://app.textauth.kwx/" else "content://app.hwallet.kwx/"
        resUri = try { if (ru != null && ru.startsWith(hx + "res/")) android.net.Uri.parse(ru) else null } catch (_: Exception) { null }
        if (qu != null && qu.startsWith(hx + "req/")) {
            try {
                contentResolver.openInputStream(android.net.Uri.parse(qu))?.use { st ->
                    val b = st.readBytes()
                    if (b.size in 2..(24 * 1024 * 1024)) return String(b, Charsets.UTF_8)
                }
            } catch (e: Exception) { Log.w("KwSign", "handoff read failed: $e") }
        }
        return (intent.getStringExtra("req") ?: "").take(400000)
    }

    private fun reply(json: String) {
        if (replied) return
        replied = true
        try {
            val o = JSONObject(json)
            val st = o.optString("status", "rejected")
            linkSend(
                if (st == "signed" || st == "paired" || st == "ok") "signed" else if (st == "error") "error" else "rejected",
                o.optString("error", o.optString("stage", "")),
            )
            if (callerPkg == TEXTAUTH) {
                KwTaLinkService.emit("sign", JSONObject().put("st", "done").put("method", taMethod).put("status", st))
                if (taMethod == "pk_pair" && st == "ok") KwTaLinkService.emit("pair")
            }
        } catch (_: Exception) { linkSend("error", "unreadable answer") }
        if (deliver(json)) { finish(); return }

        var out = Intent().putExtra("res", "{\"status\":\"error\",\"error\":\"Kwallet could not hand the answer back. Try again\"}")
        val ru = resUri
        if (json.length <= 120000) out = Intent().putExtra("res", json)
        else if (ru != null) {
            try {
                contentResolver.openOutputStream(ru, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                out = Intent().putExtra("resf", true).putExtra("rid", rid)
            } catch (e: Exception) { Log.w("KwSign", "handoff write failed: $e") }
        } else if (json.length <= 400000) out = Intent().putExtra("res", json)
        setResult(RESULT_OK, out)
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        dogH.removeCallbacksAndMessages(null)
        try { hLink?.unlinkToDeath(hDeath, 0) } catch (_: Exception) {}
        if (!replied) linkSend("rejected", "Kwallet closed the sheet")
        if (!replied && callerPkg == TEXTAUTH) try {
            KwTaLinkService.emit("sign", JSONObject().put("st", "done").put("method", taMethod).put("status", "rejected"))
        } catch (_: Exception) {}
        hLink = null
        if (open === this) open = null
        if (feedOn) { try { unregisterReceiver(feedRx) } catch (_: Exception) {}; feedOn = false }
        KwWarm.release(this)
        super.onDestroy()
        if (callerChecked) KwWarm.again(applicationContext)
    }

    companion object {
        const val HWALLET = "app.hwallet"
        const val TEXTAUTH = "app.textauth"
        const val TEXTAUTH_CERT = "44D6BB326CD174943D0B8297F8551F5DA79EDA6E6AB539FA7B72EB6179F74C9A"
        val TEXTAUTH_METHODS = setOf("pk_passkey", "pk_pair")
        const val KCM = "app.kwallet.passkeys"
        private fun hexBytes(h: String): ByteArray = ByteArray(h.length / 2) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        fun textAuthPinned(pm: PackageManager): Boolean = try {
            if (Build.VERSION.SDK_INT >= 28) {
                pm.hasSigningCertificate(TEXTAUTH, hexBytes(TEXTAUTH_CERT), PackageManager.CERT_INPUT_SHA256)
            } else {
                @Suppress("DEPRECATION") val sigs = pm.getPackageInfo(TEXTAUTH, PackageManager.GET_SIGNATURES).signatures ?: emptyArray()
                sigs.size == 1 && java.security.MessageDigest.getInstance("SHA-256").digest(sigs[0].toByteArray()).contentEquals(hexBytes(TEXTAUTH_CERT))
            }
        } catch (_: Exception) { false }
        const val FEED_ACTION = "app.kwallet.SIGN_FEED"
        const val FEED_PERM = "app.kwallet.permission.SIGN_FEED"
        const val LINK_STATUS = android.os.IBinder.FIRST_CALL_TRANSACTION + 1
        const val LINK_CANCEL = android.os.IBinder.FIRST_CALL_TRANSACTION + 2
        const val LINK_PING = android.os.IBinder.FIRST_CALL_TRANSACTION + 3
        @Volatile var open: SignActivity? = null
    }
}
