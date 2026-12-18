package app.kwallet.crypto

import android.content.Context
import android.os.Build
import androidx.javascriptengine.JavaScriptSandbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Monero utilities and offline transaction signer.
 *
 * Address derivation, subaddresses, 25-word seeds, and Polyseed are 100% native Kotlin
 * (KwSeeds + KwDerive). Full Monero wallet2 WASM CLSAG + Bulletproofs+ offline signing
 * runs the original web/xmr/hwxmr.js (packaged in assets/xmr/hwxmr.js) inside Android's
 * headless isolated androidx.javascriptengine.JavaScriptSandbox (zero WebView, zero network).
 */
object KwChainsXmr {

    data class XmrAddressInfo(
        val kind: String, // "primary" | "subaddress" | "integrated"
        val pubSpendHex: String,
        val pubViewHex: String,
        val paymentIdHex: String? = null,
    ) {
        val keysHex: String get() = pubSpendHex + pubViewHex
    }

    fun decodeAddress(address: String): XmrAddressInfo {
        val raw = KwBytes.cnBase58Decode(address.trim())
            ?: throw IllegalArgumentException("Not a valid Monero address")
        val tag = raw[0].toInt() and 0xff
        val expectedLen = when (tag) {
            18, 42 -> 69
            19 -> 77
            else -> throw IllegalArgumentException("Not a Monero mainnet address")
        }
        require(raw.size == expectedLen) { "Not a valid Monero address" }
        val payload = raw.copyOfRange(0, raw.size - 4)
        val chk = KwBytes.keccak256(payload).copyOfRange(0, 4)
        for (i in 0 until 4) {
            require(raw[raw.size - 4 + i] == chk[i]) { "Bad Monero address checksum" }
        }
        val pubSpend = raw.copyOfRange(1, 33)
        val pubView = raw.copyOfRange(33, 65)
        val paymentId = if (tag == 19) KwBytes.hex(raw.copyOfRange(65, 73)) else null
        val kind = when (tag) {
            18 -> "primary"
            42 -> "subaddress"
            else -> "integrated"
        }
        return XmrAddressInfo(kind, KwBytes.hex(pubSpend), KwBytes.hex(pubView), paymentId)
    }

    /** Exact block height estimate for a timestamp in ms (offline formula from web/index.html). */
    fun heightAt(ms: Long): Long {
        val t = (if (ms > 0) ms else System.currentTimeMillis()) / 1000L
        if (t <= 1397818193L) return 0L
        if (t < 1458748658L) return maxOf(0L, (t - 1397818193L) / 60L)
        return maxOf(1009827L, (3783000.0 + (t - 1791875075L) / 120.13).toLong())
    }

    /**
     * Executes a single command against assets/xmr/hwxmr.js (`kKeyImages` or `kSign`)
     * inside an isolated, network-free JavaScriptSandbox isolate, then closes the isolate.
     *
     * Note: Requires API 26+ and androidx.javascriptengine support on device.
     */
    suspend fun runOfflineEngine(
        context: Context,
        op: String,
        params: JSONObject,
        timeoutSec: Long = 110L,
    ): JSONObject = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !JavaScriptSandbox.isSupported()) {
            throw IllegalStateException("Headless JavaScriptSandbox is not available on this device for Monero WASM signing")
        }
        val script = context.assets.open("xmr/hwxmr.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val sandbox = JavaScriptSandbox.createConnectedInstanceAsync(context).get(15, TimeUnit.SECONDS)
        try {
            val isolate = sandbox.createIsolate()
            try {
                // Shim a worker-like self.onmessage / postMessage harness around hwxmr.js
                val reqJson = JSONObject().put("id", 1).put("op", op).put("p", params).toString()
                val harness = """
                    var __kwRes = null;
                    var __kwErr = null;
                    var __kwReady = false;
                    var self = globalThis;
                    self.postMessage = function(m) {
                        if (!m) return;
                        if (m.ev === 'ready') { __kwReady = true; return; }
                        if (m.ev === 'http') {
                            if (typeof self.onmessage === 'function') {
                                self.onmessage({ data: { hid: m.hid, st: 0, err: 'Kwallet is offline' } });
                            }
                            return;
                        }
                        if (m.id === 1) {
                            if (m.ok) __kwRes = JSON.stringify(m.r);
                            else __kwErr = String(m.e || 'Monero engine error');
                        }
                    };
                    $script
                    (async function() {
                        var tries = 0;
                        while (!__kwReady && tries < 400) {
                            await new Promise(function(r){ r(); });
                            tries++;
                        }
                        if (typeof self.onmessage !== 'function') throw new Error('Monero worker missing handler');
                        self.onmessage({ data: $reqJson });
                        var wait = 0;
                        while (__kwRes === null && __kwErr === null && wait < 50000) {
                            await new Promise(function(r){ r(); });
                            wait++;
                        }
                        if (__kwErr !== null) throw new Error(__kwErr);
                        if (__kwRes === null) throw new Error('Monero engine timed out');
                        return __kwRes;
                    })();
                """.trimIndent()
                val out = isolate.evaluateJavaScriptAsync(harness).get(timeoutSec, TimeUnit.SECONDS)
                JSONObject(out)
            } finally {
                try { isolate.close() } catch (_: Throwable) {}
            }
        } finally {
            try { sandbox.close() } catch (_: Throwable) {}
        }
    }

    suspend fun exportKeyImages(
        context: Context,
        address: String,
        viewKey: String,
        spendKey: String,
        outputsHex: String,
    ): JSONObject = runOfflineEngine(
        context,
        "kKeyImages",
        JSONObject()
            .put("address", address)
            .put("viewKey", viewKey)
            .put("spendKey", spendKey)
            .put("outputs", outputsHex),
    )

    suspend fun signUnsignedTx(
        context: Context,
        address: String,
        viewKey: String,
        spendKey: String,
        outputsHex: String,
        unsignedHex: String,
    ): JSONObject = runOfflineEngine(
        context,
        "kSign",
        JSONObject()
            .put("address", address)
            .put("viewKey", viewKey)
            .put("spendKey", spendKey)
            .put("outputs", outputsHex)
            .put("unsigned", unsignedHex),
    )
}
