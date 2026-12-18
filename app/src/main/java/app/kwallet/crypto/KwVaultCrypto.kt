package app.kwallet.crypto

import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Exact 1:1 port of KwDB at-rest AES-256-GCM encryption + KDFs (PBKDF2-SHA256 310k + Argon2id + TEE HMAC)
 * and export/backup AES-256-GCM encryption (PBKDF2-SHA256 120k).
 */
object KwVaultCrypto {

    const val VAULT_PBKDF2_ITERS = 310_000
    const val EXPORT_PBKDF2_ITERS = 120_000
    private val RNG = SecureRandom()

    data class VaultMeta(
        val v: Int = 1,
        val saltB64: String,
        val it: Int = VAULT_PBKDF2_ITERS,
        val tee: Boolean = false,
        val kdf: String? = null, // "a2id" or null (PBKDF2)
        val a2T: Int = 3,
        val a2M: Int = 65536,
        val a2P: Int = 1,
        val wp: String = "", // wrapped DEK "ivB64.ctB64"
        val wb: String? = null, // biometric-wrapped DEK from KwKeys.bioEncrypt
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("v", v)
            put("salt", saltB64)
            if (kdf == "a2id") {
                put("kdf", "a2id")
                put("a2", JSONObject().put("t", a2T).put("m", a2M).put("p", a2P))
            } else {
                put("it", it)
            }
            put("tee", tee)
            put("wp", wp)
            if (!wb.isNullOrEmpty()) put("wb", wb)
        }

        companion object {
            fun fromJson(s: String): VaultMeta? = try {
                val j = JSONObject(s)
                val a2 = j.optJSONObject("a2")
                VaultMeta(
                    v = j.optInt("v", 1),
                    saltB64 = j.getString("salt"),
                    it = j.optInt("it", VAULT_PBKDF2_ITERS),
                    tee = j.optBoolean("tee", false),
                    kdf = j.optString("kdf", "").ifEmpty { null },
                    a2T = a2?.optInt("t", 3) ?: 3,
                    a2M = a2?.optInt("m", 65536) ?: 65536,
                    a2P = a2?.optInt("p", 1) ?: 1,
                    wp = j.optString("wp", ""),
                    wb = j.optString("wb", "").ifEmpty { null },
                )
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun aesGcmEncrypt(key32: ByteArray, plain: ByteArray, aad: String? = null): String {
        val iv = ByteArray(12).also { RNG.nextBytes(it) }
        val ct = aesGcmEncryptRaw(key32, iv, plain, aad?.toByteArray(Charsets.UTF_8))
        return "${KwBytes.base64Encode(iv)}.${KwBytes.base64Encode(ct)}"
    }

    fun aesGcmDecrypt(key32: ByteArray, blob: String, aad: String? = null): ByteArray {
        val parts = blob.split('.')
        require(parts.size == 2) { "Bad ciphertext format" }
        val iv = KwBytes.base64Decode(parts[0])
        val ct = KwBytes.base64Decode(parts[1])
        return aesGcmDecryptRaw(key32, iv, ct, aad?.toByteArray(Charsets.UTF_8))
    }

    fun aesGcmEncryptRaw(key32: ByteArray, iv: ByteArray, plain: ByteArray, aad: ByteArray?): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(128, iv))
        if (aad != null) c.updateAAD(aad)
        return c.doFinal(plain)
    }

    fun aesGcmDecryptRaw(key32: ByteArray, iv: ByteArray, cipher: ByteArray, aad: ByteArray?): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key32, "AES"), GCMParameterSpec(128, iv))
        if (aad != null) c.updateAAD(aad)
        return c.doFinal(cipher)
    }

    /**
     * Derives the 32-byte KEK for a KwDB VaultMeta.
     * Matches KwDB.kek(pin, m) in web/index.html byte-for-byte.
     */
    fun deriveKek(
        pin: String,
        meta: VaultMeta,
        teeMacFn: ((ByteArray) -> ByteArray?)? = null,
    ): ByteArray {
        val salt = KwBytes.base64Decode(meta.saltB64)
        var raw = if (meta.kdf == "a2id") {
            KwBytes.argon2id(pin.toByteArray(Charsets.UTF_8), salt, meta.a2T, meta.a2M, meta.a2P, 32)
        } else {
            KwBytes.pbkdf2Sha256(pin.toByteArray(Charsets.UTF_8), salt, meta.it, 32)
        }
        if (meta.tee) {
            val h = teeMacFn?.invoke(raw) ?: throw IllegalStateException("tee")
            raw.fill(0)
            raw = h
        }
        return raw
    }

    /** Wraps a 32-byte DEK under PIN + optional TEE HMAC, verifying round-trip before returning. */
    fun wrapDek(
        pin: String,
        dek32: ByteArray,
        useTee: Boolean,
        teeMacFn: ((ByteArray) -> ByteArray?)? = null,
        existingWb: String? = null,
    ): VaultMeta {
        if (useTee) {
            require(teeMacFn?.invoke(ByteArray(32)) != null) { "tee" }
        }
        val salt = ByteArray(16).also { RNG.nextBytes(it) }
        val base = VaultMeta(
            v = 1,
            saltB64 = KwBytes.base64Encode(salt),
            it = VAULT_PBKDF2_ITERS,
            tee = useTee,
            wb = existingWb,
        )
        val kek = deriveKek(pin, base, teeMacFn)
        val wp = aesGcmEncrypt(kek, dek32, "dek")
        val meta = base.copy(wp = wp)
        // Prove the new PIN opens the key before anything is replaced
        val kek2 = deriveKek(pin, meta, teeMacFn)
        val check = aesGcmDecrypt(kek2, wp, "dek")
        kek.fill(0); kek2.fill(0)
        require(check.contentEquals(dek32)) { "verify" }
        check.fill(0)
        return meta
    }

    /** Unwraps the 32-byte DEK from VaultMeta using PIN (and TEE HMAC if meta.tee == true). */
    fun unwrapDek(
        pin: String,
        meta: VaultMeta,
        teeMacFn: ((ByteArray) -> ByteArray?)? = null,
    ): ByteArray {
        val kek = deriveKek(pin, meta, teeMacFn)
        return try {
            aesGcmDecrypt(kek, meta.wp, "dek")
        } finally {
            kek.fill(0)
        }
    }

    fun encryptVaultMap(dek32: ByteArray, mapJson: String): String =
        aesGcmEncrypt(dek32, mapJson.toByteArray(Charsets.UTF_8), "data")

    fun decryptVaultMap(dek32: ByteArray, blob: String): JSONObject {
        val bytes = aesGcmDecrypt(dek32, blob, "data")
        return JSONObject(String(bytes, Charsets.UTF_8))
    }

    // =========================================================================
    // Encrypted Export / Backup File (matches encryptExportPayload in web/index.html)
    // =========================================================================

    fun encryptExportPayload(plainText: String, password: String): String {
        val salt = ByteArray(16).also { RNG.nextBytes(it) }
        val iv = ByteArray(12).also { RNG.nextBytes(it) }
        val key = KwBytes.pbkdf2Sha256(password.toByteArray(Charsets.UTF_8), salt, EXPORT_PBKDF2_ITERS, 32)
        val ct = aesGcmEncryptRaw(key, iv, plainText.toByteArray(Charsets.UTF_8), null)
        key.fill(0)
        return JSONObject().apply {
            put("v", 1)
            put("alg", "AES-256-GCM")
            put("kdf", "PBKDF2-SHA256")
            put("iter", EXPORT_PBKDF2_ITERS)
            put("salt", KwBytes.base64Encode(salt))
            put("iv", KwBytes.base64Encode(iv))
            put("data", KwBytes.base64Encode(ct))
        }.toString(2)
    }

    fun decryptExportPayload(jsonEnvelope: String, password: String): String {
        val j = JSONObject(jsonEnvelope)
        val iter = j.optInt("iter", EXPORT_PBKDF2_ITERS)
        val salt = KwBytes.base64Decode(j.getString("salt"))
        val iv = KwBytes.base64Decode(j.getString("iv"))
        val ct = KwBytes.base64Decode(j.getString("data"))
        val key = KwBytes.pbkdf2Sha256(password.toByteArray(Charsets.UTF_8), salt, iter, 32)
        val pt = try {
            aesGcmDecryptRaw(key, iv, ct, null)
        } finally {
            key.fill(0)
        }
        return String(pt, Charsets.UTF_8)
    }

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { RNG.nextBytes(it) }
}
