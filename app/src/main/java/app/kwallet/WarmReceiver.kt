package app.kwallet

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.kwallet.storage.KwStore
import app.kwallet.ui.SignRequestEngine
import java.util.concurrent.Executors

/**
 * Hwallet sends app.kwallet.WARM (explicit component, signature permission) when a dApp connects,
 * a request is coming, or the Send sheet opens.
 * In the native Kotlin/Compose app there is no WebView to pre-parse: KwWarm simply initializes
 * KwStore and handles headless read-only Internet Identity queries (`quiet`) directly in Kotlin.
 */
class WarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        KwWarm.warm(c.applicationContext, "broadcast")
    }
}

object KwWarm {
    @Volatile var host: SignActivity? = null
    @Volatile var loadedAt: Long = 0L
    private val ui = Handler(Looper.getMainLooper())
    private val bg = Executors.newSingleThreadExecutor()

    fun warm(app: Context, why: String) {
        Log.i("KwSign", "warm received ($why) native=true")
        bg.execute {
            try {
                KwStore.get(app.applicationContext)
                loadedAt = SystemClock.uptimeMillis()
            } catch (t: Throwable) {
                Log.w("KwSign", "warm store init failed: $t")
            }
        }
    }

    /** Native Compose signer is always ready without pre-loading a WebView. */
    fun ready(): Boolean = true

    fun release(a: SignActivity) {
        if (host === a) host = null
    }

    fun again(app: Context) {
        ui.postDelayed({ if (host == null) warm(app, "after sign") }, 400)
    }

    /**
     * Headless read-only Internet Identity reads (Hwallet -> KwLinkService SVC_QUIET -> KwWarm.quiet).
     * Never opens an activity, window, or sheet; refuses everything except `icp_iiNames`.
     */
    fun quiet(app: Context, body: String, cb: (String) -> Unit) {
        if (host != null) {
            cb("{\"status\":\"busy\"}")
            return
        }
        bg.execute {
            val out = try {
                SignRequestEngine.runQuietIcpIiNames(app.applicationContext, body)
            } catch (t: Throwable) {
                "{\"status\":\"error\",\"error\":\"${(t.message ?: "error").take(120)}\"}"
            }
            ui.post {
                try { cb(out) } catch (_: Throwable) {}
            }
        }
    }
}
