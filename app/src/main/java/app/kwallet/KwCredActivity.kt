package app.kwallet

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.annotation.RequiresApi
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.PendingIntentHandler
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/**
 * v3.99.52 (beta): 0-byte passkeys. The sheet behind every Kwallet entry in Android's passkey picker. It is Kwallet's
 * normal sign sheet (SignActivity, the same pk_passkey cards and unlock as TextAuth's passkeys), fed by a request this
 * activity builds from Credential Manager's, and it answers Credential Manager instead of an app.
 *
 * Every app and every browser may ask (Nabil's rule): Kwallet never checks the caller against a list and never goes
 * online. It only writes the caller's true identity into what it signs:
 *  - a browser's web origin, as Android hands it over for that browser (its package + signing certificate, read by the
 *    system, so no app can pass as another); the origin's host must be the site or a subdomain of it;
 *  - any other app: android:apk-key-hash:<SHA-256 of its signing certificate>, which the site's server accepts or refuses.
 * Nothing is stored: the passkey number travels inside the credential ID, and the key is rebuilt from the seed each time.
 * Adapted from TextAuth's HandoffActivity (1.0.x), minus its vault index and its online assetlinks check.
 */
@RequiresApi(34)
class KwCredActivity : SignActivity() {

    private class Fail(val kind: String, msg: String) : Exception(msg)   // kind: cancel | invalid | security | notallowed | unknown

    private class Caller(val origin: String, val native: Boolean, val pkg: String)

    private var built = ""
    private var create = false
    private var rpId = ""
    private var cdj: ByteArray? = null
    private var allow = JSONArray()
    private var askedId: String? = null
    private var proposedAd: ByteArray? = null
    private var wantsCredProps = false
    private var createType = "slot"   // v3.99.53: slot (username-less) or name (the site said no username-less)
    private var prfExt: JSONObject? = null
    private var refusal: Fail? = null

    // ------------------------------------------------------------------ SignActivity hooks

    override fun callerOk(): Boolean = try {
        create = intent?.action == KwCredService.ACTION_CREATE
        if (!on()) throw Fail("cancel", "Kwallet passkeys are turned off (Kwallet > Settings > Passkeys)")
        built = when (intent?.action) {
            KwCredService.ACTION_CREATE -> buildCreate()
            KwCredService.ACTION_GET -> buildGet()
            else -> throw Fail("cancel", "Unknown request")
        }
        callerPkg = KCM
        true
    } catch (f: Fail) { refusal = f; false } catch (e: Exception) { refusal = Fail("unknown", e.message ?: e.javaClass.simpleName); false }

    override fun readReq(): String = built

    override fun refused() {
        setResult(RESULT_OK, failIntent(refusal ?: Fail("cancel", "Kwallet did not accept this request")))
    }

    override fun deliver(json: String): Boolean {
        val out = try { if (create) createAnswer(answer(json)) else getAnswer(answer(json)) }
            catch (f: Fail) { failIntent(f) }
            catch (e: Exception) { failIntent(Fail("unknown", e.message ?: e.javaClass.simpleName)) }
        setResult(RESULT_OK, out)
        return true
    }

    private fun on(): Boolean = try {
        packageManager.getComponentEnabledSetting(ComponentName(packageName, KwCredService::class.java.name)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    } catch (_: Exception) { false }

    // ------------------------------------------------------------------ caller

    private fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    private fun b64u(b: ByteArray): String =
        android.util.Base64.encodeToString(b, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    private fun certs(info: CallingAppInfo): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        try {
            val si = info.signingInfo
            (if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory)?.forEach { out.add(it.toByteArray()) }
            if (out.isEmpty()) si.apkContentsSigners?.forEach { out.add(it.toByteArray()) }
        } catch (_: Exception) {}
        return out
    }

    /**
     * v3.99.58 (audit C1): the browser's origin as Android hands it over, checked against a FIXED list of browsers shipped in the
     * APK (assets/privileged_browsers.json: Google's Credential Manager list, package + certificate SHA-256). The list is never
     * built from the request. Any caller not on it is an app: android:apk-key-hash, and Kwallet builds the clientData itself (C2).
     */
    private fun allowlist(): String = try { assets.open("privileged_browsers.json").bufferedReader().use { it.readText() } } catch (_: Exception) { "" }

    private fun caller(info: CallingAppInfo): Caller {
        val cs = certs(info)
        if (cs.isEmpty()) throw Fail("security", "Could not read the calling app's signing certificate")
        val list = allowlist()
        if (list.isEmpty()) throw Fail("security", "Kwallet's browser list is missing")
        val web = try { info.getOrigin(list) } catch (_: Exception) { null }
        if (!web.isNullOrEmpty()) return Caller(web.trimEnd('/'), false, info.packageName)
        return Caller("android:apk-key-hash:" + b64u(sha256(cs[0])), true, info.packageName)
    }

    /** Web: the origin's host must be the site or a subdomain of it (https, or http on localhost). App: the site's server decides. */
    private fun checkRp(c: Caller, rpIn: String): String {
        if (!c.native) {
            val u = Uri.parse(c.origin)
            val host = (u.host ?: "").lowercase()
            val secure = u.scheme == "https" || (u.scheme == "http" && (host == "localhost" || host.endsWith(".localhost")))
            if (!secure || host.isEmpty()) throw Fail("security", "Insecure origin ${c.origin}")
            val rp = rpIn.lowercase().ifEmpty { host }
            if (host != rp && !host.endsWith(".$rp")) throw Fail("security", "$rp is not valid for ${c.origin}")
            return rp
        }
        val rp = rpIn.lowercase()
        if (rp.isEmpty()) throw Fail("security", "Missing site")
        return rp
    }

    private fun jstr(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) when {
            ch == '"' -> sb.append("\\\"")
            ch == '\\' -> sb.append("\\\\")
            ch < ' ' -> sb.append(String.format("\\u%04x", ch.code))
            else -> sb.append(ch)
        }
        return sb.append('"').toString()
    }

    /** clientDataJSON in the WebAuthn order, for an app that sent no clientDataHash (a browser builds its own) */
    private fun clientData(type: String, challenge: String, c: Caller): ByteArray {
        var s = "{\"type\":${jstr(type)},\"challenge\":${jstr(challenge)},\"origin\":${jstr(c.origin)},\"crossOrigin\":false"
        if (c.native) s += ",\"androidPackageName\":${jstr(c.pkg)}"
        return "$s}".toByteArray(Charsets.UTF_8)
    }

    private fun idList(arr: JSONArray?): JSONArray {
        val out = JSONArray()
        if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.optString("id", "")?.takeIf { it.isNotEmpty() }?.let { out.put(it.trimEnd('=')) }
        return out
    }

    private fun prfSalt(v: Any?): String? {
        val s = v as? String ?: return null
        val inp = KwCredService.b64d(s) ?: return null
        return b64u(sha256("WebAuthn PRF".toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + inp))
    }

    private fun prfPair(o: JSONObject?): JSONObject? {
        if (o == null) return null
        val f = prfSalt(o.opt("first")) ?: return null
        val r = JSONObject().put("first", f)
        if (o.has("second") && !o.isNull("second")) r.put("second", prfSalt(o.opt("second")) ?: return null)
        return r
    }

    /** the same request shape TextAuth sends; "from" is left out: the sign page picks the paired seed */
    private fun request(params: JSONObject, origin: String): String {
        val now = System.currentTimeMillis()
        return JSONObject()
            .put("v", 2)
            .put("id", UUID.randomUUID().toString().replace("-", "").take(24))
            .put("action", "dapp")
            .put("method", "pk_passkey")
            .put("chain", "icp")
            .put("origin", origin)
            .put("site", JSONObject().put("name", "Kwallet passkeys"))
            .put("created", now)
            .put("expires", now + 120_000L)
            .put("params", params)
            .put("caller", JSONObject().put("pkg", packageName).put("app", "Kwallet").put("kind", "passkey"))
            .toString()
    }

    // ------------------------------------------------------------------ create

    private fun buildCreate(): String {
        val preq = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent) ?: throw Fail("unknown", "No create request")
        val cr = preq.callingRequest as? CreatePublicKeyCredentialRequest ?: throw Fail("unknown", "Not a passkey request")
        val rj = JSONObject(cr.requestJson)
        val c = caller(preq.callingAppInfo)
        val rpObj = rj.optJSONObject("rp") ?: JSONObject()
        rpId = checkRp(c, rpObj.optString("id", ""))
        val user = rj.optJSONObject("user") ?: throw Fail("unknown", "Missing user")
        val challenge = rj.optString("challenge", "").ifEmpty { throw Fail("unknown", "Missing challenge") }
        val algs = rj.optJSONArray("pubKeyCredParams")
        if (algs != null && algs.length() > 0 && (0 until algs.length()).none { algs.optJSONObject(it)?.optInt("alg") == -7 })
            throw Fail("notallowed", "Only ES256 (-7) passkeys are supported")
        /* v3.99.58 (audit C2): a caller's clientDataHash is used only from a listed browser that gave an origin */
        val cHash = if (c.native) null else cr.clientDataHash
        cdj = if (cHash == null) clientData("webauthn.create", challenge, c) else null
        val cdh = cHash ?: sha256(cdj!!)
        val userName = user.optString("name", "")
        val sel = rj.optJSONObject("authenticatorSelection") ?: JSONObject()
        val ext = rj.optJSONObject("extensions")
        wantsCredProps = ext?.optBoolean("credProps", false) == true
        prfExt = ext?.optJSONObject("prf")
        val params = JSONObject()
            .put("op", "create")
            .put("rpId", rpId)
            .put("rpName", rpObj.optString("name", rpId))
            .put("origin", c.origin)
            .put("callerPkg", c.pkg)
            .put("clientDataHash", b64u(cdh))
            .put("userId", user.optString("id", ""))
            .put("userName", userName)
            .put("userDisplayName", user.optString("displayName", userName))
            .put("exclude", idList(rj.optJSONArray("excludeCredentials")))   // the site's own passkeys: their numbers are skipped
            .put("usedSlots", JSONArray())                                    // 0 bytes: nothing remembered here
            .put("uv", sel.optString("userVerification", "preferred") != "discouraged")
            /* v3.99.53: the site's hint picks the passkey type; only an explicit "discouraged" gives a name passkey */
            .put("rk", sel.optString("residentKey", "").ifEmpty { if (sel.optBoolean("requireResidentKey", false)) "required" else "" })
        prfExt?.let { p -> params.put("prfOn", true); prfPair(p.optJSONObject("eval"))?.let { params.put("prf", it) } }
        return request(params, c.origin)
    }

    private fun createAnswer(a: JSONObject): Intent {
        val credIdS = a.optString("credId", "").ifEmpty { throw Fail("unknown", "Kwallet returned no credential id") }
        if (KwCredService.kwSlot(credIdS) < 1 && !KwCredService.maybeV2(credIdS)) throw Fail("unknown", "Bad credential id")
        createType = if (a.optString("type", "slot") == "name") "name" else "slot"
        val authData = KwCredService.b64d(a.optString("authData", "")) ?: throw Fail("unknown", "Kwallet returned no authenticator data")
        if (authData.size < 56 || !authData.copyOfRange(0, 32).contentEquals(sha256(rpId.toByteArray(Charsets.UTF_8))) || (authData[32].toInt() and 0x41) != 0x41)
            throw Fail("unknown", "Kwallet returned bad authenticator data")
        val att = a.optString("attestationObject", "").ifEmpty { throw Fail("unknown", "Kwallet returned no attestation") }
        val resp = JSONObject()
            .put("clientDataJSON", b64u(cdj ?: "{}".toByteArray()))
            .put("attestationObject", att)
            .put("transports", JSONArray().put("internal").put("hybrid"))
            .put("publicKeyAlgorithm", -7)
            .put("authenticatorData", b64u(authData))
        a.optString("publicKey", "").takeIf { it.isNotEmpty() && !a.isNull("publicKey") }?.let { resp.put("publicKey", it) }
        val ext = JSONObject()
        if (wantsCredProps) ext.put("credProps", JSONObject().put("rk", createType == "slot"))
        if (prfExt != null) {
            val res = prfResults(a)
            val pr = JSONObject().put("enabled", res != null || a.optBoolean("prfOn", false))
            if (res != null) pr.put("results", res)
            ext.put("prf", pr)
        }
        val json = JSONObject()
            .put("id", credIdS).put("rawId", credIdS).put("type", "public-key")
            .put("response", resp)
            .put("authenticatorAttachment", "platform")
            .put("clientExtensionResults", ext)
            .toString()
        val out = Intent()
        PendingIntentHandler.setCreateCredentialResponse(out, CreatePublicKeyCredentialResponse(json))
        return out
    }

    // ------------------------------------------------------------------ get

    private fun buildGet(): String {
        val preq = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent) ?: throw Fail("unknown", "No sign-in request")
        val opt = preq.credentialOptions.filterIsInstance<GetPublicKeyCredentialOption>().firstOrNull()
            ?: throw Fail("unknown", "Not a passkey request")
        val rj = JSONObject(opt.requestJson)
        val c = caller(preq.callingAppInfo)
        rpId = checkRp(c, rj.optString("rpId", "").ifEmpty { intent.getStringExtra(KwCredService.EXTRA_RP_ID) ?: "" })
        val challenge = rj.optString("challenge", "").ifEmpty { throw Fail("unknown", "Missing challenge") }
        val gHash = if (c.native) null else opt.clientDataHash   /* v3.99.58 (audit C2) */
        cdj = if (gHash == null) clientData("webauthn.get", challenge, c) else null
        val cdh = gHash ?: sha256(cdj!!)
        allow = idList(rj.optJSONArray("allowCredentials"))
        askedId = intent.getStringExtra(KwCredService.EXTRA_CRED_ID)?.trimEnd('=')
        val id = askedId
        if (id != null && allow.length() > 0 && (0 until allow.length()).none { allow.optString(it) == id })
            throw Fail("notallowed", "The site did not ask for this passkey")
        /* the only bytes Kwallet signs besides the clientDataHash: SHA-256(rpId) | UP UV BE BS | sign count 0 */
        val ad = sha256(rpId.toByteArray(Charsets.UTF_8)) + byteArrayOf(0x1d, 0, 0, 0, 0)
        proposedAd = ad
        val params = JSONObject()
            .put("op", "get")
            .put("rpId", rpId)
            .put("origin", c.origin)
            .put("callerPkg", c.pkg)
            .put("clientDataHash", b64u(cdh))
            .put("allow", allow)
            .put("authData", b64u(ad))
        if (id != null) params.put("credId", id)
        val slot = intent.getIntExtra(KwCredService.EXTRA_SLOT, -1)
        if (id == null && allow.length() == 0) params.put("slot", if (slot in 1..KwCredService.PK_N) slot else 1)
        prfExt = rj.optJSONObject("extensions")?.optJSONObject("prf")
        prfExt?.let { p ->
            prfPair(p.optJSONObject("eval"))?.let { params.put("prf", it) }
            p.optJSONObject("evalByCredential")?.let { m ->
                val by = JSONObject(); val ks = m.keys()
                while (ks.hasNext()) { val k = ks.next(); prfPair(m.optJSONObject(k))?.let { by.put(k.trimEnd('='), it) } }
                if (by.length() > 0) params.put("prfByCred", by)
            }
        }
        return request(params, c.origin)
    }

    private fun getAnswer(a: JSONObject): Intent {
        val usedId = a.optString("credId", "").ifEmpty { askedId ?: throw Fail("unknown", "Kwallet returned no credential id") }
        if (allow.length() > 0 && (0 until allow.length()).none { allow.optString(it) == usedId })
            throw Fail("notallowed", "Kwallet used a passkey the site did not ask for")
        val sig = KwCredService.b64d(a.optString("sig", ""))?.takeIf { it.size in 8..80 && it[0] == 0x30.toByte() }
            ?: throw Fail("unknown", "Kwallet returned no signature")
        val ad = KwCredService.b64d(a.optString("authData", "")) ?: proposedAd!!
        if (!ad.contentEquals(proposedAd!!)) throw Fail("unknown", "Kwallet signed different authenticator data")
        val resp = JSONObject()
            .put("clientDataJSON", b64u(cdj ?: "{}".toByteArray()))
            .put("authenticatorData", b64u(ad))
            .put("signature", b64u(sig))
        /* v3.99.53: a name passkey carries the site's user ID inside its ID, so it is handed back; a slot passkey has none */
        a.optString("userHandle", "").takeIf { it.isNotEmpty() && !a.isNull("userHandle") && KwCredService.b64d(it) != null }?.let { resp.put("userHandle", it) }
        val json = JSONObject()
            .put("id", usedId).put("rawId", usedId).put("type", "public-key")
            .put("response", resp)
            .put("authenticatorAttachment", "platform")
            .put("clientExtensionResults", JSONObject().apply { prfResults(a)?.let { put("prf", JSONObject().put("results", it)) } })
            .toString()
        val out = Intent()
        PendingIntentHandler.setGetCredentialResponse(out, GetCredentialResponse(PublicKeyCredential(json)))
        return out
    }

    // ------------------------------------------------------------------ answers

    /** the sign page's answer -> its fields, or a Fail */
    private fun answer(res: String): JSONObject {
        val o = try { JSONObject(res) } catch (_: Exception) { throw Fail("unknown", "Unreadable answer") }
        when (o.optString("status", "").lowercase()) {
            "ok", "signed" -> {}
            "rejected", "cancelled", "canceled" -> throw Fail("cancel", o.optString("error", "Cancelled in Kwallet"))
            "refused" -> throw Fail("notallowed", o.optString("error", "Kwallet did not accept this request"))
            else -> throw Fail("unknown", o.optString("error", "Kwallet error"))
        }
        val r = o.optJSONObject("result") ?: return o
        val keys = o.keys(); while (keys.hasNext()) { val k = keys.next(); if (k != "result" && !r.has(k)) r.put(k, o.get(k)) }
        return r
    }

    private fun prfResults(a: JSONObject): JSONObject? {
        val p = a.optJSONObject("prf") ?: return null
        val f = KwCredService.b64d(p.optString("first", ""))?.takeIf { it.size == 32 } ?: return null
        val r = JSONObject().put("first", b64u(f))
        KwCredService.b64d(p.optString("second", ""))?.takeIf { it.size == 32 }?.let { r.put("second", b64u(it)) }
        return r
    }

    private fun failIntent(f: Fail): Intent {
        val out = Intent()
        if (create) {
            val e: CreateCredentialException = when (f.kind) {
                "cancel" -> CreateCredentialCancellationException(f.message)
                "invalid" -> CreatePublicKeyCredentialDomException(InvalidStateError(), f.message)
                "security" -> CreatePublicKeyCredentialDomException(SecurityError(), f.message)
                "notallowed" -> CreatePublicKeyCredentialDomException(NotAllowedError(), f.message)
                else -> CreateCredentialUnknownException(f.message)
            }
            PendingIntentHandler.setCreateCredentialException(out, e)
        } else {
            val e: GetCredentialException = when (f.kind) {
                "cancel" -> GetCredentialCancellationException(f.message)
                "security" -> GetPublicKeyCredentialDomException(SecurityError(), f.message)
                "notallowed", "invalid" -> GetPublicKeyCredentialDomException(NotAllowedError(), f.message)
                else -> GetCredentialUnknownException(f.message)
            }
            PendingIntentHandler.setGetCredentialException(out, e)
        }
        return out
    }
}
