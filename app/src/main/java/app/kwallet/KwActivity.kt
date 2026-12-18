package app.kwallet

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import app.kwallet.crypto.KwUr
import app.kwallet.storage.KwMigration
import app.kwallet.storage.KwStore
import app.kwallet.ui.KwLockScreen
import app.kwallet.ui.KwSplashOverlay
import app.kwallet.ui.KwTheme
import app.kwallet.ui.KwWalletModel
import app.kwallet.ui.LocalKwColors
import app.kwallet.ui.MainWalletScreen
import app.kwallet.ui.SettingsScreen
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * Native Jetpack Compose shell for Kwallet (zero WebView).
 * Keeps all security guarantees: FLAG_SECURE, overlay filtering, no INTERNET permission,
 * explorer confirmation dialog via KwLinks.allowed + confirmOpen, CameraX QR air-gap scanner,
 * BiometricPrompt / Keystore bioCrypt / device-credential auth, and first-launch WebView migration.
 */
open class KwActivity : FragmentActivity() {
    private var LIME = 0xFFDDF869.toInt()
    protected open val signPage: Boolean = false
    protected open fun bootColor(c: Int): Int = c

    protected lateinit var root: FrameLayout
    protected lateinit var composeView: ComposeView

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

    /** Public helper for opening allowed explorer/GitHub links through the confirmation dialog. */
    fun openExternalUrl(url: String) {
        val u = try { Uri.parse(url) } catch (_: Exception) { return }
        if (!KwLinks.allowed(u.scheme, u.host, u.userInfo, u.port, signPage)) return
        confirmOpen(u)
    }

    // ---- Native state for main activity UI ----
    private var walletModel: KwWalletModel? = null
    private var showSplash by mutableStateOf(true)
    private var showSettings by mutableStateOf(false)
    private var pendingRestoreJson by mutableStateOf<String?>(null)
    private var airGapResponseJson by mutableStateOf<String?>(null)

    // ---- QR Air-gap scanner state ----
    private var scanner: KwScan? = null
    private var scanning by mutableStateOf(false)
    private var scanStatus by mutableStateOf("Point at Hwallet\u2019s QR code")
    private var torchOn by mutableStateOf(false)
    private var airSigning = false
    private var urDecoder = KwUr.Decoder()

    private val askCam = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) scanOpen()
        else {
            scanning = false
            walletModel?.showToast("Camera permission is required to scan QR codes")
        }
    }

    private val signAir = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        airSigning = false
        val out = res.data?.getStringExtra("res") ?: "{\"status\":\"rejected\"}"
        try {
            val obj = JSONObject(out)
            if (obj.optString("status") == "signed" || obj.optString("status") == "paired") {
                airGapResponseJson = out
            } else {
                walletModel?.showToast(obj.optString("error", "Cancelled"))
            }
        } catch (_: Exception) {
            walletModel?.showToast("Cancelled")
        }
    }

    private val pickBackupFile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val uri = if (res.resultCode == Activity.RESULT_OK) res.data?.data else null
        if (uri != null) {
            try {
                val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                if (!text.isNullOrBlank()) pendingRestoreJson = text
                else walletModel?.showToast("Selected file is empty")
            } catch (_: Exception) {
                walletModel?.showToast("Could not read backup file")
            }
        }
    }

    private fun launchBackupPicker() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        try { pickBackupFile.launch(i) } catch (_: Exception) { walletModel?.showToast("No file picker available") }
    }

    private fun scanOpen() {
        if (signPage || isFinishing) return
        try {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                askCam.launch(android.Manifest.permission.CAMERA)
                return
            }
            urDecoder = KwUr.Decoder()
            scanStatus = "Point at Hwallet\u2019s QR code"
            val sc = scanner ?: KwScan(this, root) { text -> handleQrScanned(text) }.also { scanner = it }
            sc.state = { st ->
                runOnUiThread {
                    if (st.startsWith("error:")) {
                        walletModel?.showToast(st.removePrefix("error:"))
                        scanClose()
                    }
                }
            }
            scanning = true
            torchOn = false
            barAnim?.cancel()
            composeView.setBackgroundColor(Color.TRANSPARENT)
            root.setBackgroundColor(Color.BLACK)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 35) {
                window.statusBarColor = Color.TRANSPARENT
                window.navigationBarColor = Color.TRANSPARENT
            }
            val ic = WindowCompat.getInsetsController(window, window.decorView)
            ic.isAppearanceLightStatusBars = false
            ic.isAppearanceLightNavigationBars = false
            sc.start()
        } catch (e: Throwable) {
            scanning = false
            walletModel?.showToast("Camera error: ${e.message ?: "unavailable"}")
        }
    }

    private fun scanClose() {
        try { scanner?.stop() } catch (_: Throwable) {}
        scanning = false
        torchOn = false
        paintBars(curTop, curBot)
    }

    private fun handleQrScanned(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        // Multi-part UR (ur:bytes/...)
        if (text.startsWith("ur:", ignoreCase = true)) {
            val step = urDecoder.receive(text)
            if (step.err != null) {
                scanStatus = step.err
                scanner?.resume()
                return
            }
            if (!step.done) {
                val pct = (step.progress * 100).toInt().coerceIn(1, 99)
                scanStatus = "Scanning animated QR\u2026 $pct%"
                scanner?.resume()
                return
            }
            val payload = step.value?.toString()
            if (payload != null) {
                dispatchAirGapRequest(payload)
                return
            }
        }
        // Single-part JSON request
        if (text.startsWith("{")) {
            dispatchAirGapRequest(text)
            return
        }
        scanStatus = "Not a Kwallet signing request"
        scanner?.resume()
    }

    private fun dispatchAirGapRequest(reqJson: String) {
        if (signPage || isFinishing || airSigning) return
        if (reqJson.isEmpty() || reqJson.length > 400_000) {
            walletModel?.showToast("This request is too large for the sign page")
            scanClose()
            return
        }
        scanClose()
        try {
            airSigning = true
            signAir.launch(
                Intent(this, SignActivity::class.java)
                    .putExtra("req", reqJson)
                    .putExtra("air", true)
                    .putExtra("t0", SystemClock.uptimeMillis()),
            )
        } catch (e: Throwable) {
            airSigning = false
            walletModel?.showToast("Could not open the sign page: ${e.message ?: ""}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        E2eSkip.read(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        KwSecure.activity(this)
        KwCrash.install(applicationContext)

        // First-launch migration from legacy WebView localStorage (non-destructive)
        KwMigration.migrateIfNeeded(applicationContext)

        val kwp = getSharedPreferences("kw", MODE_PRIVATE)
        if (!signPage && Build.VERSION.SDK_INT >= 31 && kwp.getBoolean("md3", false)) {
            LIME = if (kwp.getBoolean("dark", false))
                androidx.core.graphics.ColorUtils.blendARGB(getColor(android.R.color.system_neutral1_900), getColor(android.R.color.system_accent1_800), .28f)
            else getColor(android.R.color.system_accent1_100)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(LIME))
        }
        LIME = bootColor(LIME)
        if (!signPage && Build.VERSION.SDK_INT >= 31) {
            splashScreen.setOnExitAnimationListener { v ->
                v.animate().alpha(0f).setDuration(260).setInterpolator(PathInterpolator(.2f, 0f, 0f, 1f))
                    .withEndAction { v.remove() }.start()
            }
        }
        paintBars(LIME, LIME)
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }

        tuneRefreshRate(this)

        root = FrameLayout(this)
        root.setBackgroundColor(if (signPage) Color.TRANSPARENT else LIME)
        composeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setBackgroundColor(if (signPage) Color.TRANSPARENT else LIME)
        }
        KwSecure.view(composeView)
        root.addView(composeView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)

        if (signPage) {
            root.alpha = 0f
            root.postDelayed({ revealSign() }, 2500)
            onComposeReady(composeView)
        } else {
            val model = KwWalletModel(applicationContext)
            walletModel = model
            composeView.setContent {
                MainAppContent(model)
            }
            onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        scanning -> scanClose()
                        showSettings -> showSettings = false
                        else -> moveTaskToBack(true)
                    }
                }
            })
        }
    }

    protected open fun onComposeReady(view: ComposeView) {}

    @Composable
    private fun MainAppContent(model: KwWalletModel) {
        KwTheme(
            themePref = model.themePref,
            uiStyle = model.uiStyle,
            materialYou = model.materialYou,
        ) {
            val colors = LocalKwColors.current

            // Sync system bars with current surface / splash color
            LaunchedEffect(showSplash, scanning, colors.bg, model.isLocked) {
                if (!scanning) {
                    val c = if (showSplash) colors.brandLime.toArgb() else colors.bg.toArgb()
                    applyBars(c, c)
                }
            }

            Box(Modifier.fillMaxSize()) {
                when {
                    scanning -> {
                        QrScannerOverlay(
                            status = scanStatus,
                            torchOn = torchOn,
                            onToggleTorch = {
                                val next = !torchOn
                                torchOn = try { scanner?.torch(next) ?: false } catch (_: Throwable) { false }
                            },
                            onClose = { scanClose() },
                        )
                    }
                    showSplash -> {
                        KwSplashOverlay(onFinished = { showSplash = false })
                    }
                    model.isLocked -> {
                        KwLockScreen(
                            store = model.store,
                            bioAvailable = model.store.hasBiometric() && bioStatus() == "ok",
                            onUnlocked = { model.loadAfterUnlock() },
                            onRequestBioUnlock = { onBioResult ->
                                val wb = model.store.getItem("kw-vault-v1")?.let {
                                    try { JSONObject(it).optString("wb", "") } catch (_: Exception) { "" }
                                }.orEmpty()
                                if (wb.isEmpty()) {
                                    onBioResult(false, "Biometric not enrolled")
                                } else {
                                    bioCrypt("dec", wb, "Unlock Kwallet") { r ->
                                        if (r.startsWith("ok:")) {
                                            val raw = try { android.util.Base64.decode(r.removePrefix("ok:"), android.util.Base64.NO_WRAP) } catch (_: Exception) { null }
                                            if (raw != null && model.store.openWithDek(raw)) {
                                                KwPinTries.reset(applicationContext)
                                                onBioResult(true, null)
                                            } else {
                                                onBioResult(false, "Could not unlock vault")
                                            }
                                        } else {
                                            if (r == "invalid") model.store.clearBiometric()
                                            onBioResult(false, r)
                                        }
                                    }
                                }
                            },
                            onWipeAll = {
                                model.clearEverything()
                            },
                        )
                    }
                    showSettings -> {
                        SettingsScreen(
                            model = model,
                            bioAvailable = bioStatus() == "ok",
                            onEnableBio = { dekB64, cb ->
                                bioCrypt("enc", dekB64, "Enable biometric unlock") { r ->
                                    if (r.startsWith("ok:")) {
                                        model.store.saveBiometricWrappedDek(r.removePrefix("ok:"))
                                        cb(true, null)
                                    } else {
                                        cb(false, r)
                                    }
                                }
                            },
                            onReplaySplash = {
                                showSettings = false
                                showSplash = true
                            },
                            onOpenVerify = {
                                val certSha = try {
                                    @Suppress("DEPRECATION")
                                    val pi = if (Build.VERSION.SDK_INT >= 28) {
                                        packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                                    } else {
                                        packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                                    }
                                    @Suppress("DEPRECATION")
                                    val sigBytes = if (Build.VERSION.SDK_INT >= 28) {
                                        pi.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
                                    } else {
                                        pi.signatures?.firstOrNull()?.toByteArray()
                                    }
                                    if (sigBytes != null) app.kwallet.crypto.KwBytes.hex(app.kwallet.crypto.KwBytes.sha256(sigBytes)) else ""
                                } catch (_: Exception) { "" }
                                val msg = "Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
                                    "Package: $packageName\n" +
                                    "Signing SHA-256:\n$certSha"
                                val d = android.app.AlertDialog.Builder(this@KwActivity)
                                    .setTitle("Verify build")
                                    .setMessage(msg)
                                    .setPositiveButton("Copy") { _, _ ->
                                        KwSecure.copySecret(applicationContext, msg, 60_000L)
                                        model.showToast("Build info copied")
                                    }
                                    .setNegativeButton("Close", null)
                                    .create()
                                KwSecure.dialog(d); d.show()
                            },
                            onOpenExternalLink = { url -> openExternalUrl(url) },
                            onBack = { showSettings = false },
                        )
                    }
                    else -> {
                        MainWalletScreen(
                            model = model,
                            onOpenSettings = { showSettings = true },
                            onStartQrScan = { scanOpen() },
                            onPickRestoreFile = { launchBackupPicker() },
                            pendingRestoreJson = pendingRestoreJson,
                            onClearPendingRestore = { pendingRestoreJson = null },
                            airGapResponseJson = airGapResponseJson,
                            onClearAirGapResponse = { airGapResponseJson = null },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun QrScannerOverlay(
        status: String,
        torchOn: Boolean,
        onToggleTorch: () -> Unit,
        onClose: () -> Unit,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Top bar over camera preview
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose, modifier = Modifier.testTag("qr_scan_close")) {
                    Icon(Icons.Default.Close, contentDescription = "Close scanner", tint = androidx.compose.ui.graphics.Color.White)
                }
                Text("Scan QR", color = androidx.compose.ui.graphics.Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                IconButton(onClick = onToggleTorch, modifier = Modifier.testTag("qr_scan_torch")) {
                    Icon(
                        if (torchOn) Icons.Default.FlashlightOff else Icons.Default.FlashlightOn,
                        contentDescription = "Toggle flashlight",
                        tint = androidx.compose.ui.graphics.Color.White,
                    )
                }
            }

            // Viewfinder frame
            Box(
                modifier = Modifier
                    .size(260.dp)
                    .align(Alignment.Center)
                    .border(2.5.dp, androidx.compose.ui.graphics.Color(0xFFDDF869), RoundedCornerShape(20.dp)),
            )

            // Bottom status pill
            Surface(
                color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 32.dp),
            ) {
                Text(
                    status,
                    color = androidx.compose.ui.graphics.Color.White,
                    fontSize = 13.5.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
    }

    // ---- Biometric / Device-Credential Auth Helpers ----
    private val BIO = BiometricManager.Authenticators.BIOMETRIC_STRONG

    protected fun bioStatus(): String = when (BiometricManager.from(this).canAuthenticate(BIO)) {
        BiometricManager.BIOMETRIC_SUCCESS -> "ok"
        BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> "unenrolled"
        else -> "none"
    }

    protected fun bioCrypt(mode: String, data: String, title: String, onDone: (String) -> Unit) {
        if (bioStatus() != "ok") { onDone("fail"); return }
        val enc = mode == "enc"
        val parts = data.split(":")
        val cipher = try {
            if (enc) KwKeys.bioCipher(true, null) else KwKeys.bioCipher(false, ub64(parts[0]))
        } catch (_: android.security.keystore.KeyPermanentlyInvalidatedException) {
            KwKeys.deleteBio(); onDone("invalid"); return
        } catch (_: Exception) {
            onDone(if (enc) "fail" else "invalid"); return
        }
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                    val c = result.cryptoObject?.cipher ?: throw IllegalStateException()
                    onDone(if (enc) {
                        val ct = c.doFinal(ub64(data))
                        "ok:" + b64(c.iv) + ":" + b64(ct)
                    } else {
                        "ok:" + b64(c.doFinal(ub64(parts[1])))
                    })
                } catch (_: Exception) { onDone("fail") }
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                onDone(when (code) {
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
        try { prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher)) } catch (_: Exception) { onDone("fail") }
    }

    protected fun devAuth(title: String, onDone: (String) -> Unit) {
        val km = getSystemService(KEYGUARD_SERVICE) as android.app.KeyguardManager
        if (!km.isDeviceSecure) { onDone("nolock"); return }
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { onDone("ok") }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                onDone(if (code == BiometricPrompt.ERROR_USER_CANCELED || code == BiometricPrompt.ERROR_CANCELED || code == BiometricPrompt.ERROR_NEGATIVE_BUTTON) "cancel" else "fail")
            }
        })
        val b = BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle("Kwallet").setConfirmationRequired(false)
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        else @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        try { prompt.authenticate(b.build()) } catch (_: Exception) { onDone("fail") }
    }

    private fun b64(b: ByteArray) = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP)
    private fun ub64(s: String) = android.util.Base64.decode(s, android.util.Base64.NO_WRAP)

    /** Reveal the sign page once Compose has mounted (quick fade, compositor only). */
    protected fun revealSign() {
        if (!::root.isInitialized || root.alpha >= 1f || isFinishing) return
        root.animate().alpha(1f).setDuration(110).start()
    }

    // ---- Smooth System Bar Coloring ----
    private var curTop = LIME
    private var curBot = LIME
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
        if (signPage) {
            val tr = Color.TRANSPARENT
            if (::root.isInitialized) root.setBackgroundColor(tr)
            if (::composeView.isInitialized) composeView.setBackgroundColor(tr)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(tr))
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 35) {
                window.statusBarColor = tr
                window.navigationBarColor = if (Color.alpha(bottom) == 255) bottom else 0xFF1C1D21.toInt()
            }
            val ic = WindowCompat.getInsetsController(window, window.decorView)
            val ltN = Color.alpha(bottom) == 255 && isLight(bottom)
            if (ic.isAppearanceLightNavigationBars != ltN) ic.isAppearanceLightNavigationBars = ltN
            val ltS = isLight(top)
            if (ic.isAppearanceLightStatusBars != ltS) ic.isAppearanceLightStatusBars = ltS
            return
        } else if (!scanning) {
            if (::root.isInitialized) root.setBackgroundColor(bottom)
            if (::composeView.isInitialized) composeView.setBackgroundColor(top)
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 35) {
                window.statusBarColor = top
                window.navigationBarColor = bottom
            }
        } else return
        val c = WindowCompat.getInsetsController(window, window.decorView)
        val lt = isLight(top); val lb = isLight(bottom)
        if (c.isAppearanceLightStatusBars != lt) c.isAppearanceLightStatusBars = lt
        if (c.isAppearanceLightNavigationBars != lb) c.isAppearanceLightNavigationBars = lb
    }

    private fun isLight(c: Int): Boolean =
        (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0 >= 0.5

    private var pausedAtMs = 0L

    override fun onStart() {
        super.onStart()
        KwSecure.start(this)
    }

    override fun onStop() {
        KwSecure.stop(this)
        super.onStop()
    }

    override fun onPause() {
        super.onPause()
        pausedAtMs = SystemClock.uptimeMillis()
    }

    override fun onResume() {
        super.onResume()
        tuneRefreshRate(this)
        if (!signPage) {
            val m = walletModel ?: return
            if (pausedAtMs > 0L && m.store.isEncrypted() && !m.store.isLocked()) {
                val lockSec = m.store.getLockAfterSec()
                if (lockSec == 0 || (lockSec > 0 && SystemClock.uptimeMillis() - pausedAtMs >= lockSec * 1000L)) {
                    m.store.lockNow()
                    m.isLocked = true
                }
            }
        }
    }

    override fun onDestroy() {
        try { scanner?.release() } catch (_: Throwable) {}
        scanner = null
        barAnim?.cancel()
        super.onDestroy()
    }
}

private fun tuneRefreshRate(activity: Activity) {
    if (Build.VERSION.SDK_INT >= 23 && !E2eSkip.has("mode")) {
        @Suppress("DEPRECATION")
        val display = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
        val best = display?.supportedModes?.filter { it.physicalWidth == display.mode.physicalWidth }?.maxByOrNull { it.refreshRate }
        if (best != null) {
            val lp = activity.window.attributes
            lp.preferredDisplayModeId = best.modeId
            lp.preferredRefreshRate = best.refreshRate
            activity.window.attributes = lp
        }
    }
}

/** CI emulator bisect switches. Store builds ignore the extra. */
object E2eSkip {
    private var skip: Set<String> = emptySet()
    fun read(i: Intent?) {
        if (!(BuildConfig.DEBUG || BuildConfig.E2E)) return
        skip = (i?.getStringExtra("kw_e2e_skip") ?: return).split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }
    fun has(k: String) = k in skip
}
