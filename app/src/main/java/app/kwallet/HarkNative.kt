package app.kwallet

import android.content.ContentValues
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONArray
import java.io.File

/**
 * Native device helper layer (previously exposed to WebView as window.HarkNative).
 * Now called directly from Kotlin/Compose with zero WebView bridge overhead.
 */
class HarkNative(
    private val ctx: Context,
    private val onBars: (Int, Int) -> Unit = { _, _ -> },
    private val insetsJson: () -> String = { "{}" },
    private val bio: () -> String = { "none" },
    private val bioPrompt: (String) -> Unit = { },
    private val onAwake: (Boolean) -> Unit = { },
    private val bioCryptCb: (String, String, String) -> Unit = { _, _, _ -> },
    private val devAuthCb: (String) -> Unit = { },
) {

    /** Copy out of Kwallet: marked sensitive (API 33+) and cleared after ms if still our copy. */
    fun copySecret(text: String, ms: Long): Boolean =
        KwSecure.copySecret(ctx.applicationContext, text.take(200000), ms)

    /** PIN retry counter and delay, kept natively (KwPinTries). */
    fun pinGate(): String = try { KwPinTries.gateJson(ctx.applicationContext) } catch (_: Exception) { "{\"n\":0,\"wait\":0}" }

    fun pinTry(): Boolean = try { KwPinTries.begin(ctx.applicationContext) } catch (_: Exception) { false }

    fun pinOk(): Boolean = try { KwPinTries.reset(ctx.applicationContext) } catch (_: Exception) { false }

    fun devAuth(title: String) { devAuthCb(title) }

    /** Launcher icon: "lime" or "navy" (two activity-aliases; one enabled at a time). */
    fun appIcon(): String = try {
        val pm = ctx.packageManager
        val st = pm.getComponentEnabledSetting(android.content.ComponentName(ctx.packageName, "app.kwallet.IconNavy"))
        if (st == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED) "navy" else "lime"
    } catch (_: Exception) { "lime" }

    fun setAppIcon(name: String): Boolean = try {
        val pm = ctx.packageManager
        val on = android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val off = android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val keep = android.content.pm.PackageManager.DONT_KILL_APP
        val lime = android.content.ComponentName(ctx.packageName, "app.kwallet.MainActivity")
        val navy = android.content.ComponentName(ctx.packageName, "app.kwallet.IconNavy")
        val (show, hide) = if (name == "navy") navy to lime else lime to navy
        pm.setComponentEnabledSetting(show, on, keep)
        pm.setComponentEnabledSetting(hide, off, keep)
        true
    } catch (_: Exception) { false }

    /** v3.99.59: Kwallet is not a passkey provider. */
    fun pkProvider(): String = "na"

    fun setPkProvider(@Suppress("UNUSED_PARAMETER") on: Boolean): Boolean = false

    fun openPkSettings(): Boolean {
        val pkg = android.net.Uri.parse("package:" + ctx.packageName)
        for (i in listOf(
            android.content.Intent("android.settings.CREDENTIAL_PROVIDER").setData(pkg),
            android.content.Intent(android.provider.Settings.ACTION_SETTINGS),
        )) {
            try { ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: Exception) {}
        }
        return false
    }

    /** HMAC-SHA256 with a non-exportable Keystore key (base64 in, base64 out; "" if unavailable). */
    fun teeMac(b64: String): String = try { KwKeys.mac(Base64.decode(b64, Base64.NO_WRAP)) } catch (_: Exception) { "" }

    fun bioCrypt(mode: String, data: String, title: String) { bioCryptCb(mode, data, title) }

    fun bioClear() { KwKeys.deleteBio() }

    fun kwInstallId(): String = try { KwLinkState.installId(ctx) } catch (_: Exception) { "" }

    fun kwMirror(json: String) { try { KwLinkState.setMirror(ctx, json) } catch (_: Exception) {} }

    fun kwWiped() { try { KwLinkState.wiped(ctx) } catch (_: Exception) {} }

    fun kwTaEvent(ev: String?, @Suppress("UNUSED_PARAMETER") json: String? = null) {
        val e = ev.orEmpty()
        if (e != "lock" && e != "unlock") return
        try { KwTaLinkService.emit(e) } catch (_: Exception) {}
    }

    fun keepAwake(on: Boolean) { onAwake(on) }

    fun setBars(top: String, bottom: String) {
        try { onBars(android.graphics.Color.parseColor(top), android.graphics.Color.parseColor(bottom)) } catch (_: Exception) {}
    }

    fun bioStatus(): String = try { bio() } catch (_: Exception) { "none" }

    fun bioAuth(title: String) { bioPrompt(title) }

    /** Material You wallpaper tonal palettes (Android 12+), JSON {"a1":{...},...}. */
    fun dynamicColors(): String {
        if (Build.VERSION.SDK_INT < 31) return "{}"
        return try {
            val out = org.json.JSONObject()
            val tones = intArrayOf(0, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000)
            for ((key, name) in listOf("a1" to "accent1", "a2" to "accent2", "a3" to "accent3", "n1" to "neutral1", "n2" to "neutral2")) {
                val o = org.json.JSONObject()
                for (tn in tones) {
                    val id = ctx.resources.getIdentifier("system_${name}_$tn", "color", "android")
                    if (id != 0) o.put(tn.toString(), String.format("#%06X", 0xFFFFFF and ctx.getColor(id)))
                }
                out.put(key, o)
            }
            out.toString()
        } catch (_: Exception) { "{}" }
    }

    fun setMd3(on: Boolean) {
        try { ctx.getSharedPreferences("kw", Context.MODE_PRIVATE).edit().putBoolean("md3", on).apply() } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= 33 && ctx is android.app.Activity) {
            try { ctx.splashScreen.setSplashScreenTheme(splashTheme()) } catch (_: Exception) {}
        }
    }

    private fun splashTheme(): Int {
        val p = ctx.getSharedPreferences("kw", Context.MODE_PRIVATE)
        return if (!p.getBoolean("md3", false)) 0 else if (p.getBoolean("dark", false)) R.style.Theme_Kwallet_Md3Dark else R.style.Theme_Kwallet_Md3
    }

    fun setDark(dark: Boolean) {
        val p = ctx.getSharedPreferences("kw", Context.MODE_PRIVATE)
        if (p.getBoolean("dark", false) == dark) return
        try { p.edit().putBoolean("dark", dark).apply() } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= 33 && ctx is android.app.Activity) {
            try { ctx.splashScreen.setSplashScreenTheme(splashTheme()) } catch (_: Exception) {}
        }
    }

    fun systemDark(): Boolean =
        (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES

    fun crashLog(): String = KwCrash.read(ctx)

    fun crashClear() { KwCrash.clear(ctx) }

    fun insets(): String = insetsJson()

    fun ringerMode(): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (am.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> "normal"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            else -> "silent"
        }
    }

    fun vibrate(patternJson: String) {
        try {
            val arr = JSONArray(patternJson)
            val timings = LongArray(arr.length() + 1)
            for (i in 0 until arr.length()) timings[i + 1] = arr.getLong(i)
            val vib: Vibrator = if (Build.VERSION.SDK_INT >= 31)
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            else @Suppress("DEPRECATION") (ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
            if (!vib.hasVibrator()) return
            val effect = if (vib.hasAmplitudeControl()) {
                val amps = IntArray(timings.size) { i -> if (i % 2 == 1) 255 else 0 }
                VibrationEffect.createWaveform(timings, amps, -1)
            } else VibrationEffect.createWaveform(timings, -1)
            if (Build.VERSION.SDK_INT >= 33) {
                vib.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            }
        } catch (_: Exception) {}
    }

    /** Saves an export/backup into Download/Kwallet. Returns the folder shown to the user, or "" on failure. */
    fun saveFile(name: String, mime: String, base64: String): String {
        return try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
            if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safe)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Kwallet")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val r = ctx.contentResolver
                val uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return ""
                r.openOutputStream(uri)?.use { it.write(bytes) } ?: return ""
                cv.clear(); cv.put(MediaStore.Downloads.IS_PENDING, 0)
                r.update(uri, cv, null, null)
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Kwallet")
                dir.mkdirs()
                File(dir, safe).writeBytes(bytes)
            }
            "Download/Kwallet"
        } catch (_: Exception) { "" }
    }
}
