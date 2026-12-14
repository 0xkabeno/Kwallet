package app.kwallet

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.graphics.Color
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import org.json.JSONObject
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.WebViewAssetLoader

/**
 * Kwallet shell: one WebView that serves the offline app from the APK's assets.
 * Served from https://appassets.androidplatform.net so the page runs in a secure
 * context (WebCrypto, Clipboard API). Nothing is ever loaded from the network:
 * the app has no INTERNET permission and every non-asset request is refused.
 */
open class KwActivity : FragmentActivity() {
    private var LIME = 0xFFDDF869.toInt()

    protected lateinit var web: WebView

    /** v3.90: the sign page subclass opens index.html#sign and adds its own bridge. */
    protected open fun startUrl(): String = "https://appassets.androidplatform.net/assets/index.html"
    protected open fun onWebReady(w: WebView) {}
    /** v3.97 wave A (P2a f): the sign page may adopt the WebView Kwallet pre-loaded while warm (KwWarm), page already parsed. */
    protected open fun adoptWeb(): WebView? = null
    protected var adopted = false
    /** v3.91: the sign page opens over Hwallet (translucent, no splash) in the page's own colour. */
    protected open val signPage: Boolean = false

    /** v3.99.55 (audit W3): show the full address and open it in the browser only on "Open" */
    private fun confirmOpen(u: Uri) {
        if (isFinishing) return
        val d = android.app.AlertDialog.Builder(this).setTitle("Open in your browser?")
            .setMessage(KwLinks.shown(u.toString()))
            .setPositiveButton("Open") { _, _ -> try { startActivity(Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE)) } catch (_: Exception) {} }
            .setNegativeButton("Cancel", null)
            .create()
        KwSecure.dialog(d); d.show()
    }
    protected open fun bootColor(c: Int): Int = c
    private lateinit var root: FrameLayout
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    @Volatile var insetCss = "{\"t\":0,\"r\":0,\"b\":0,\"l\":0}"

    private fun pushInsets() {
        if (::web.isInitialized) web.evaluateJavascript("window.kwInsets&&kwInsets($insetCss)", null)
    }

    private val pickFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = if (res.resultCode == Activity.RESULT_OK) res.data?.data else null
        fileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        fileCallback = null
    }

    /* ---------- v3.99.14: QR air-gap scanner (main app only; the sign page never gets KwScanN) ----------
       Same design as Hwallet's: CameraX preview behind a transparent WebView/root, the page draws the scanner frame.
       Frames go to window.kwScanHit(text), camera state to window.kwScanState(s). A scanned request opens this app's own
       sign page (SignActivity, extras req + air=true); its answer goes to window.kwAirDone(json) for the kw-res QR. */
    private var scanner: KwScan? = null
    @Volatile private var scanning = false
    private var airSigning = false
    private fun scanJs(f: String, v: String) { if (::web.isInitialized) web.evaluateJavascript("window.$f&&$f(${JSONObject.quote(v)})", null) }
    private val askCam = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scanOpen()
        else scanJs("kwScanState", if (!shouldShowRequestPermissionRationale(android.Manifest.permission.CAMERA)) "denied:forever" else "denied")
    }
    private val signAir = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        airSigning = false
        val out = res.data?.getStringExtra("res") ?: "{\"status\":\"rejected\"}"
        if (::web.isInitialized) web.post { scanJs("kwAirDone", out) }
    }
    private fun scanOpen() {
        if (signPage || isFinishing) return
        try {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                askCam.launch(android.Manifest.permission.CAMERA); return
            }
            val sc = scanner ?: KwScan(this, root) { t -> scanJs("kwScanHit", t) }.also { scanner = it }
            sc.state = { st -> scanJs("kwScanState", st) }
            scanning = true
            barAnim?.cancel()
            web.setBackgroundColor(Color.TRANSPARENT)
            root.setBackgroundColor(Color.BLACK)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 35) { window.statusBarColor = Color.TRANSPARENT; window.navigationBarColor = Color.TRANSPARENT }
            val ic = WindowCompat.getInsetsController(window, window.decorView)
            ic.isAppearanceLightStatusBars = false; ic.isAppearanceLightNavigationBars = false   // white icons over the camera
            sc.start()
        } catch (e: Throwable) { scanning = false; scanJs("kwScanState", "error:" + (e.message ?: "camera")) }
    }
    private fun scanClose(bg: String) {
        try { scanner?.stop() } catch (_: Throwable) {}
        scanning = false
        val c = try { Color.parseColor(bg) } catch (_: Throwable) { curBot }
        try { web.setBackgroundColor(c); root.setBackgroundColor(c) } catch (_: Throwable) {}
        paintBars(curTop, curBot)
    }
    internal fun jsScanStart() = runOnUiThread { scanOpen() }
    internal fun jsScanStop(bg: String) = runOnUiThread { scanClose(bg) }
    internal fun jsScanResume() = runOnUiThread { scanner?.resume() }
    internal fun jsScanTorch(on: Boolean): Boolean {
        var ok = false; val l = java.util.concurrent.CountDownLatch(1)
        runOnUiThread { ok = try { scanner?.torch(on) ?: false } catch (_: Throwable) { false }; l.countDown() }
        try { l.await(800, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Throwable) {}
        return ok
    }
    internal fun jsScanSign(req: String) = runOnUiThread {
        if (signPage || isFinishing) return@runOnUiThread
        if (airSigning) return@runOnUiThread
        if (req.isEmpty() || req.length > 400000) { scanJs("kwAirDone", "{\"status\":\"error\",\"error\":\"This request is too large for the sign page\"}"); return@runOnUiThread }
        if (scanning) scanClose("")
        try {
            airSigning = true
            signAir.launch(Intent(this, SignActivity::class.java).putExtra("req", req).putExtra("air", true).putExtra("t0", android.os.SystemClock.uptimeMillis()))
        } catch (e: Throwable) { airSigning = false; scanJs("kwAirDone", JSONObject().put("status", "error").put("error", "Could not open the sign page: " + (e.message ?: "")).toString()) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        E2eSkip.read(intent)
        // Edge-to-edge: the system draws its own bars (gesture pill, status icons) over the app's surface
        enableEdgeToEdge(
            // launch screen is lime: dark icons from the very first frame, never a flip on start
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        KwSecure.activity(this)   // v3.99.50: no capture, no recents thumbnail, no overlays, in every state (sign page included)
        KwCrash.install(applicationContext)   // v3.98.38: local crash report, offered on the next launch
        if (BuildConfig.DEBUG || BuildConfig.E2E) WebView.setWebContentsDebuggingEnabled(true) // v3.97 P0: emulator check only
        // Material You chosen in Settings: the window behind the page uses the wallpaper colour, never a lime flash
        val kwp = getSharedPreferences("kw", MODE_PRIVATE)
        if (!signPage && Build.VERSION.SDK_INT >= 31 && kwp.getBoolean("md3", false)) {
            LIME = if (kwp.getBoolean("dark", false))
                androidx.core.graphics.ColorUtils.blendARGB(getColor(android.R.color.system_neutral1_900), getColor(android.R.color.system_accent1_800), .28f)
            else getColor(android.R.color.system_accent1_100)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(LIME))
        }
        LIME = bootColor(LIME)
        // Android 12+: the system splash fades into the app instead of cutting
        if (!signPage && Build.VERSION.SDK_INT >= 31) {
            splashScreen.setOnExitAnimationListener { v ->
                v.animate().alpha(0f).setDuration(260).setInterpolator(PathInterpolator(.2f, 0f, 0f, 1f))
                    .withEndAction { v.remove() }.start()
            }
        }
        paintBars(LIME, LIME)
        // no grey/white scrim behind 3-button navigation: the page colour shows through
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }

        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        val pre = if (signPage) adoptWeb() else null
        adopted = pre != null
        web = pre ?: KwWebView(this)   // v3.99.50: keyboards in incognito (no personalized learning)
        KwSecure.view(web)
        web.setBackgroundColor(LIME)
        if (!adopted) kwWebSettings(web)
        if (adopted) pageReady = true

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                assets.shouldInterceptRequest(request.url)?.also { if (request.url.path?.endsWith(".js") == true) it.mimeType = "text/javascript" }  /* v3.98: the Monero engine worker script */
                    ?: if (request.url.scheme == "blob" || request.url.scheme == "data") null
                    else WebResourceResponse("text/plain", "utf-8", 403, "Offline", null, null)

            override fun onPageFinished(view: WebView, url: String) { pushInsets(); pageReady = true; root.invalidate() }
            /* v3.98.22: if the WebView renderer dies, rebuild the screen instead of letting Android close Kwallet */
            @android.annotation.TargetApi(26)
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                try { (view.parent as? android.view.ViewGroup)?.removeView(view); view.destroy() } catch (_: Throwable) {}
                if (view === web) try { recreate() } catch (_: Throwable) {}
                return true
            }
            override fun onPageCommitVisible(view: WebView, url: String) { pageReady = true; root.invalidate() }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.host == "appassets.androidplatform.net") return false
                // v3.99.55 (audit W3): explorer links open outside the app, never inside it, and only after the user saw the
                // whole address. Only https and only the explorers / GitHub in KwLinks; the sign page opens nothing.
                if (!KwLinks.allowed(u.scheme, u.host, u.userInfo, u.port, signPage)) return true
                confirmOpen(u)
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    val types = params.acceptTypes.flatMap { it.split(",") }.map { it.trim() }.filter { it.contains("/") }
                    if (types.isNotEmpty()) putExtra(Intent.EXTRA_MIME_TYPES, (types + "application/octet-stream").distinct().toTypedArray())
                }
                return try { pickFile.launch(i); true } catch (_: Exception) { fileCallback = null; false }
            }
        }

        if (!adopted) web.addJavascriptInterface(kwHarkNative(this) { this }, "HarkNative")
        if (!signPage) web.addJavascriptInterface(KwScanBridge(this), "KwScanN")   // v3.99.14: QR air-gap scanner, main app only
        onWebReady(web)
        tuneWebView(this, web)

        root = FrameLayout(this)
        root.setBackgroundColor(LIME)
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // True edge-to-edge: the page draws under the status and navigation bars, so the bars
        // show the page's own pixels (lime splash, white app, dark app). The page keeps its
        // content clear of them with the --kw-sa* CSS variables pushed from here.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val imeOn = insets.isVisible(WindowInsetsCompat.Type.ime())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // keyboard open: shrink the WebView above it (same as adjustResize)
            v.setPadding(0, 0, 0, if (imeOn) ime.bottom else 0)
            val d = resources.displayMetrics.density
            insetCss = "{\"t\":${bars.top / d},\"r\":${bars.right / d},\"b\":${if (imeOn) 0f else bars.bottom / d},\"l\":${bars.left / d}}"
            pushInsets()
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)
        // v3.92 sign page: fully transparent until the page says it has drawn the transaction (KwSign.ready),
        // so Hwallet stays visible underneath and no Kwallet screen ever flashes. Safety net: 2.5 s.
        if (signPage) { root.alpha = 0f; root.postDelayed({ revealSign() }, 2500) }
        // hold the first frame until the page has painted (max 1.2 s): no blank flash on open
        val t0 = System.currentTimeMillis()
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (pageReady || System.currentTimeMillis() - t0 > 1200) { root.viewTreeObserver.removeOnPreDrawListener(this); return true }
                return false
            }
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // let the page close an open sheet first; otherwise leave the app
                web.evaluateJavascript("(window.kwBack && window.kwBack()) ? 1 : 0") { r ->
                    if (r != "1") moveTaskToBack(true)
                }
            }
        })

        if (adopted) { web.onResume(); web.resumeTimers(); web.invalidate(); pushInsets(); onAdopted() }
        else if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else web.loadUrl(startUrl())
    }
    protected open fun onAdopted() {}

    /* wave A: the bridge calls, reachable from a pre-loaded page's delegating HarkNative (KwWarm) as well as from this activity's own */
    internal fun jsBars(top: Int, bottom: Int) = runOnUiThread { applyBars(top, bottom) }
    internal fun jsInsets(): String = insetCss
    internal fun jsBio(): String = bioStatus()
    internal fun jsBioPrompt(t: String) = runOnUiThread { bioAuth(t) }
    internal fun jsAwake(on: Boolean) = runOnUiThread { if (::web.isInitialized) web.keepScreenOn = on }
    internal fun jsBioCrypt(mode: String, data: String, title: String) = runOnUiThread { bioCrypt(mode, data, title) }
    internal fun jsDevAuth(t: String) = runOnUiThread { devAuth(t) }

    /** v3.92: shows the sign page once it is drawn (quick fade, compositor only). */
    protected fun revealSign() {
        if (!::root.isInitialized || root.alpha >= 1f || isFinishing) return
        root.animate().alpha(1f).setDuration(110).start()
    }

    private val BIO = BiometricManager.Authenticators.BIOMETRIC_STRONG

    private fun bioStatus(): String = when (BiometricManager.from(this).canAuthenticate(BIO)) {
        BiometricManager.BIOMETRIC_SUCCESS -> "ok"
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "unenrolled"
        else -> "none"   // no sensor, broken sensor, or unavailable: the app stays on PIN only
    }

    private fun bioResult(r: String) = web.evaluateJavascript("window.kwBioDone&&kwBioDone(${JSONObject.quote(r)})", null)

    private fun bioAuth(title: String) {
        if (bioStatus() != "ok") { bioResult("fail"); return }
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { bioResult("ok") }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                bioResult(when (code) {
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON -> "pin"
                    BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED -> "cancel"
                    BiometricPrompt.ERROR_LOCKOUT, BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> "lockout"
                    else -> "fail:$msg"
                })
            }
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("Kwallet")
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(BIO)
            .setConfirmationRequired(false)
            .build()
        try { prompt.authenticate(info) } catch (_: Exception) { bioResult("fail") }
    }

    /** v3.90: the phone's own lock for the sign page when Kwallet has no PIN. "ok" | "cancel" | "fail" | "nolock" */
    private fun devResult(r: String) = web.evaluateJavascript("window.kwDevDone&&kwDevDone(${JSONObject.quote(r)})", null)
    private fun devAuth(title: String) {
        val km = getSystemService(KEYGUARD_SERVICE) as android.app.KeyguardManager
        if (!km.isDeviceSecure) { devResult("nolock"); return }
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { devResult("ok") }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                devResult(if (code == BiometricPrompt.ERROR_USER_CANCELED || code == BiometricPrompt.ERROR_CANCELED || code == BiometricPrompt.ERROR_NEGATIVE_BUTTON) "cancel" else "fail")
            }
        })
        val b = BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle("Kwallet").setConfirmationRequired(false)
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        try { prompt.authenticate(b.build()) } catch (_: Exception) { devResult("fail") }
    }

    private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
    private fun ub64(s: String) = android.util.Base64.decode(s, android.util.Base64.NO_WRAP)

    /** v3.84: biometric sheet bound to a Keystore cipher. "enc": data = base64 data key -> "ok:<iv>:<ct>".
     *  "dec": data = "<iv>:<ct>" -> "ok:<base64 data key>". "invalid" when fingerprints changed (key revoked). */
    private fun bioCrypt(mode: String, data: String, title: String) {
        if (bioStatus() != "ok") { bioResult("fail"); return }
        val enc = mode == "enc"
        val parts = data.split(":")
        val cipher = try {
            if (enc) KwKeys.bioCipher(true, null) else KwKeys.bioCipher(false, ub64(parts[0]))
        } catch (_: android.security.keystore.KeyPermanentlyInvalidatedException) { KwKeys.deleteBio(); bioResult("invalid"); return
        } catch (_: Exception) { bioResult(if (enc) "fail" else "invalid"); return }
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                    val c = result.cryptoObject?.cipher ?: throw IllegalStateException()
                    bioResult(if (enc) { val ct = c.doFinal(ub64(data)); "ok:" + b64(c.iv) + ":" + b64(ct) }
                              else "ok:" + b64(c.doFinal(ub64(parts[1]))))
                } catch (_: Exception) { bioResult("fail") }
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                bioResult(when (code) {
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON -> "pin"
                    BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED -> "cancel"
                    BiometricPrompt.ERROR_LOCKOUT, BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> "lockout"
                    else -> "fail:$msg"
                })
            }
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("Kwallet")
            .setNegativeButtonText("Use PIN")
            .setAllowedAuthenticators(BIO)
            .setConfirmationRequired(false)
            .build()
        try { prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher)) } catch (_: Exception) { bioResult("fail") }
    }

    /** Called by the page with the colours under the status bar and the navigation bar.
     *  v3.54: the bars glide to the new colour (same timing as the page's own fade) and the
     *  icons flip at the midpoint, so nothing sticks on lime or snaps on open. */
    @Volatile private var pageReady = false
    private var curTop = LIME; private var curBot = LIME
    private var barAnim: ValueAnimator? = null
    private fun applyBars(top: Int, bottom: Int) {
        if (top == curTop && bottom == curBot && barAnim?.isRunning != true) return
        barAnim?.cancel()
        val fromT = curTop; val fromB = curBot; val ev = ArgbEvaluator()
        barAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            interpolator = PathInterpolator(.22f, 1f, .36f, 1f)
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                paintBars(ev.evaluate(f, fromT, top) as Int, ev.evaluate(f, fromB, bottom) as Int)
            }
            start()
        }
        curTop = top; curBot = bottom
    }
    private fun paintBars(top: Int, bottom: Int) {
        /* wave A: the sign page is a sheet over the live Hwallet screen: window, root, WebView and bars stay transparent */
        if (signPage) {
            val tr = android.graphics.Color.TRANSPARENT
            if (::root.isInitialized) root.setBackgroundColor(tr)
            if (::web.isInitialized) web.setBackgroundColor(tr)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(tr))
            @Suppress("DEPRECATION")
            // v3.98.7: the signer sheet is graphite on every theme; the navigation bar takes the sheet's colour so the
            // wallet behind never shows under Cancel / Confirm (phones that keep a translucent window above the bar)
            if (Build.VERSION.SDK_INT < 35) { window.statusBarColor = tr; window.navigationBarColor = if (android.graphics.Color.alpha(bottom) == 255) bottom else 0xFF1C1D21.toInt() }
            val ic = WindowCompat.getInsetsController(window, window.decorView)
            /* v3.98.32: the PIN page pushes its own colour (K lime in light); nav icons follow it */
            val ltN = android.graphics.Color.alpha(bottom) == 255 && isLight(bottom); if (ic.isAppearanceLightNavigationBars != ltN) ic.isAppearanceLightNavigationBars = ltN
            val ltS = isLight(top); if (ic.isAppearanceLightStatusBars != ltS) ic.isAppearanceLightStatusBars = ltS
            return
        } else if (!scanning) {   // v3.99.14: the camera preview shows through while the scanner is open
            if (::root.isInitialized) root.setBackgroundColor(bottom)
            if (::web.isInitialized) web.setBackgroundColor(top)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 35) { window.statusBarColor = top; window.navigationBarColor = bottom }
        } else return
        val c = WindowCompat.getInsetsController(window, window.decorView)
        val lt = isLight(top); val lb = isLight(bottom)
        if (c.isAppearanceLightStatusBars != lt) c.isAppearanceLightStatusBars = lt
        if (c.isAppearanceLightNavigationBars != lb) c.isAppearanceLightNavigationBars = lb
    }

    private fun isLight(c: Int): Boolean =
        (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0 >= 0.5

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onPause() { super.onPause(); web.onPause() }
    override fun onStart() { super.onStart(); KwSecure.start(this) }   // v3.99.50
    override fun onStop() { KwSecure.stop(this); super.onStop() }
    override fun onResume() { super.onResume(); web.onResume(); if (::web.isInitialized) tuneWebView(this, web) }  // OEMs drop back to 60 Hz after resume
    override fun onDestroy() { try { scanner?.release() } catch (_: Throwable) {}; scanner = null; web.destroy(); super.onDestroy() }
}

/** v3.99.14: window.KwScanN (main app only): the QR air-gap scanner and the hand-off of a scanned request to the sign page */
class KwScanBridge(private val a: KwActivity) {
    @JavascriptInterface fun start() = a.jsScanStart()
    @JavascriptInterface fun stop(bg: String) = a.jsScanStop(bg)
    @JavascriptInterface fun resume() = a.jsScanResume()
    @JavascriptInterface fun torch(on: Boolean): Boolean = a.jsScanTorch(on)
    @JavascriptInterface fun sign(req: String) = a.jsScanSign(req)
}

/** The one WebView setup (main app, sign page, and the sign page Kwallet pre-loads while warm). */
fun kwWebSettings(web: WebView) {
    web.isHapticFeedbackEnabled = true
    with(web.settings) {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        allowFileAccess = false
        allowContentAccess = true
        mediaPlaybackRequiresUserGesture = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        // Same layout rules as Chrome: honour the page's <meta viewport> and the
        // phone's system font size, so the app sizes exactly like the HTML in a browser.
        useWideViewPort = true
        loadWithOverviewMode = false
        textZoom = 100
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
        if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = false
    }
}

/** window.HarkNative whose activity-bound calls go to whichever activity hosts the page now (null = none yet: no-ops). */
fun kwHarkNative(ctx: android.content.Context, host: () -> KwActivity?) = HarkNative(ctx,
    onBars = { top, bottom -> host()?.jsBars(top, bottom) },
    insetsJson = { host()?.jsInsets() ?: "{\"t\":0,\"r\":0,\"b\":0,\"l\":0}" },
    bio = { host()?.jsBio() ?: "none" },
    bioPrompt = { t -> host()?.jsBioPrompt(t) },
    onAwake = { on -> host()?.jsAwake(on) },
    bioCryptCb = { mode, data, title -> host()?.jsBioCrypt(mode, data, title) },
    devAuthCb = { t -> host()?.jsDevAuth(t) })

/** Smooth rendering like Chrome: highest refresh rate, no overscroll glow. */
fun tuneWebView(activity: Activity, webView: WebView) {
    // WebView is already GPU-composited; forcing a View hardware layer adds an extra
    // full-screen texture copy every frame (the main cause of scroll jank) - so don't.
    if (Build.VERSION.SDK_INT >= 26 && !E2eSkip.has("prio")) webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
    // No offscreen pre-raster: Chrome doesn't do it, and on long pages it rasterises
    // everything up front (memory spikes, slower first paint, dropped frames).
    webView.settings.offscreenPreRaster = false
    webView.isVerticalScrollBarEnabled = false
    webView.overScrollMode = View.OVER_SCROLL_NEVER
    if (Build.VERSION.SDK_INT >= 23 && !E2eSkip.has("mode")) {
        @Suppress("DEPRECATION")
        val display = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
        val best = display?.supportedModes?.filter { it.physicalWidth == display.mode.physicalWidth }?.maxByOrNull { it.refreshRate }
        if (best != null) {
            val lp = activity.window.attributes
            lp.preferredDisplayModeId = best.modeId
            lp.preferredRefreshRate = best.refreshRate   // some OEM skins (MIUI, One UI) read this one instead
            activity.window.attributes = lp
        }
    }
    if (Build.VERSION.SDK_INT >= 29) {
        @Suppress("DEPRECATION")
        webView.isForceDarkAllowed = false
    }
}

/** v3.97 P0b: CI emulator bisect switches. `am start -e kw_e2e_skip mode,perf,prio` skips those window/WebView tunings so
 *  the device check can find which one takes the API 34 emulator down. Read only in debug or -PkwE2E=true builds;
 *  store builds ignore the extra. */
object E2eSkip {
    private var skip: Set<String> = emptySet()
    fun read(i: android.content.Intent?) {
        if (!(BuildConfig.DEBUG || BuildConfig.E2E)) return
        skip = (i?.getStringExtra("kw_e2e_skip") ?: return).split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }
    fun has(k: String) = k in skip
}
