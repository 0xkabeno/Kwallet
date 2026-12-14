package app.kwallet

import android.app.PendingIntent
import android.content.Intent
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import android.util.Base64
import androidx.annotation.RequiresApi
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import androidx.credentials.provider.PublicKeyCredentialEntry
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * v3.99.52 (beta): 0-byte passkeys. Kwallet is its own Credential Manager passkey provider (API 34+), for every app and
 * every browser. It stores nothing: each passkey is the seed's passkey #n for the site (KwPasskey.keyOf: seed ICP key +
 * rpId + n), and its credential ID ("kw" | 1 | n | tag, 21 bytes) carries n, so the site hands back everything Kwallet
 * needs. Restore the seed on any phone and every passkey is back. Same passkeys as the ones Kwallet makes for TextAuth.
 * No network, no database: the lists below are built from the request alone.
 * Off by default: the component is disabled in the manifest and Settings > Passkeys (beta) turns it on.
 */
@RequiresApi(34)
class KwCredService : CredentialProviderService() {

    companion object {
        const val ACTION_CREATE = "app.kwallet.PASSKEY_CREATE"
        const val ACTION_GET = "app.kwallet.PASSKEY_GET"
        const val EXTRA_CRED_ID = "credId"
        const val EXTRA_RP_ID = "rpId"
        const val EXTRA_SLOT = "slot"
        const val PK_N = 20   // same as the sign page's PK_N
        const val V2_LEN = 160   // v3.99.53: every v2 credential ID (slot or name) is 160 random-looking bytes
        private val seq = AtomicInteger((System.currentTimeMillis() and 0xFFFF).toInt())
        fun nextCode(): Int = seq.incrementAndGet() and 0x7FFFFFFF

        fun b64d(s: String): ByteArray? = try {
            Base64.decode(s.trimEnd('='), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        } catch (_: Exception) { null }

        /** v3.99.53: a v2 / v3 ID can only be read with the paired account (v3: only after the unlock), so here it is just
         *  "160 bytes, maybe Kwallet's" */
        fun maybeV2(id: String): Boolean = b64d(id)?.size == V2_LEN

        /** the passkey number inside a Kwallet v1 credential ID, or -1 when the ID is not Kwallet's */
        fun kwSlot(id: String): Int {
            val b = b64d(id) ?: return -1
            if (b.size != 21 || b[0] != 0x6b.toByte() || b[1] != 0x77.toByte() || b[2] != 1.toByte()) return -1
            val n = ((b[3].toInt() and 255) shl 8) or (b[4].toInt() and 255)
            return if (n in 1..PK_N) n else -1
        }
    }

    private fun handoff(action: String, extras: Map<String, String> = emptyMap(), slot: Int? = null): PendingIntent {
        val i = Intent(this, KwCredActivity::class.java).setAction(action).setPackage(packageName)
        extras.forEach { (k, v) -> i.putExtra(k, v) }
        slot?.let { i.putExtra(EXTRA_SLOT, it) }
        return PendingIntent.getActivity(this, nextCode(), i, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        try {
            if (request !is BeginCreatePublicKeyCredentialRequest) {
                callback.onResult(BeginCreateCredentialResponse.Builder().build())
                return
            }
            val rp = try { JSONObject(request.requestJson).optJSONObject("rp")?.optString("id", "") ?: "" } catch (_: Exception) { "" }
            val entry = CreateEntry.Builder("Kwallet", handoff(ACTION_CREATE))
                .setDescription((if (rp.isNotEmpty()) "Passkey for $rp. " else "") + "Rebuilt from your seed, nothing stored (beta)")
                .build()
            callback.onResult(BeginCreateCredentialResponse.Builder().addCreateEntry(entry).build())
        } catch (e: Exception) {
            callback.onError(CreateCredentialUnknownException(e.message))
        }
    }

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>,
    ) {
        try {
            val b = BeginGetCredentialResponse.Builder()
            for (opt in request.beginGetCredentialOptions) {
                if (opt !is BeginGetPublicKeyCredentialOption) continue
                val rj = try { JSONObject(opt.requestJson) } catch (_: Exception) { continue }
                val rpId = rj.optString("rpId", "").lowercase().trim()
                val allow = rj.optJSONArray("allowCredentials")
                val ids = ArrayList<String>()
                if (allow != null) for (k in 0 until allow.length()) allow.optJSONObject(k)?.optString("id", "")?.takeIf { it.isNotEmpty() }?.let { ids.add(it) }
                val ex = if (rpId.isNotEmpty()) mapOf(EXTRA_RP_ID to rpId) else emptyMap()
                if (ids.isEmpty()) {
                    /* v3.99.54: username-less sign-in shows ONE entry. 3.99.53 listed #1..#5 although nothing is stored, so one
                       passkey looked like five. Kwallet's sheet opens on #1 and the number is changed there (+ / -). */
                    b.addCredentialEntry(PublicKeyCredentialEntry.Builder(this, "Kwallet passkey", handoff(ACTION_GET, ex, 1), opt)
                        .setDisplayName(if (rpId.isNotEmpty()) "Kwallet \u00b7 $rpId" else "Kwallet").build())
                    continue
                }
                /* v3.99.53: v2 IDs are read on Kwallet's sheet (slot number or the name inside), after the seed's account is known */
                var v2 = 0
                for (id in ids) {
                    if (!maybeV2(id) || v2 >= PK_N) continue
                    v2++
                    b.addCredentialEntry(PublicKeyCredentialEntry.Builder(this, "Kwallet passkey", handoff(ACTION_GET, ex + (EXTRA_CRED_ID to id)), opt)
                        .setDisplayName(if (rpId.isNotEmpty()) "Kwallet \u00b7 $rpId" else "Kwallet").build())
                }
                /* the site named its passkeys: only Kwallet's own IDs get an entry, each with the number inside it */
                for (id in ids) {
                    val n = kwSlot(id)
                    if (n < 1) continue
                    b.addCredentialEntry(PublicKeyCredentialEntry.Builder(this, "Passkey #$n", handoff(ACTION_GET, ex + (EXTRA_CRED_ID to id), n), opt)
                        .setDisplayName(if (rpId.isNotEmpty()) "Kwallet \u00b7 $rpId" else "Kwallet").build())
                }
            }
            callback.onResult(b.build())
        } catch (e: Exception) {
            callback.onError(GetCredentialUnknownException(e.message))
        }
    }

    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>,
    ) {
        callback.onResult(null)
    }
}
