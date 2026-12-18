# NOTES.md

Notes from the 1:1 conversion of Kwallet (`app/`) from WebView to native Kotlin + Jetpack Compose.

## 1. What Remains in JavaScript (Headless Runtime, Zero WebView)

- **Monero `wallet2` WASM offline transaction signing (`app/src/main/assets/xmr/hwxmr.js`)**:
  - `web/xmr/hwxmr.js` is a ~1.5 MB Emscripten-compiled Monero `wallet2` WASM bundle implementing full CLSAG ring signatures, Bulletproofs+ range proofs, key-image export (`kKeyImages`), and unsigned transaction set signing (`kSign`).
  - Rather than re-implementing Monero's `wallet2` C++ binary serialization and Bulletproofs+ prover from scratch, `KwChainsXmr.runOfflineEngine` runs the unmodified `assets/xmr/hwxmr.js` inside Android's isolated headless `androidx.javascriptengine.JavaScriptSandbox` (no `WebView`, no DOM, no network; any `http` worker event is immediately rejected with `'Kwallet is offline'`).
  - **All other Monero cryptography** (BIP-39 Cake `m/44'/128'/0'/0/0` spend key derivation, 25-word legacy mnemonic, Polyseed 16-word mnemonic, Edwards25519 scalar/point math, primary & subaddress generation, address decoding/checksum validation, and offline restore height estimation) is **100% pure native Kotlin** and verified byte-for-byte against `web/` in `KwVectorsTest`.
  - **API level note**: `androidx.javascriptengine:javascriptengine:1.0.0-beta01` declares `minSdkVersion 26`. To preserve Kwallet's `minSdk = 24`, `AndroidManifest.xml` uses `<uses-sdk tools:overrideLibrary="androidx.javascriptengine" />` and `KwChainsXmr.runOfflineEngine` checks `Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && JavaScriptSandbox.isSupported()` at runtime, surfacing a clear error on API 24–25 devices or devices without a Chromium JS sandbox provider.

## 2. Quirks & Original Behaviors Converted 1:1 As-Is

Per the strict 1:1 conversion rule, the following existing behaviors from `web/index.html` were preserved unchanged rather than "fixed" or redesigned:

- **Light mode is the default theme**: When `kw-theme` is unset in storage, Kwallet starts in light mode (`#F0F4F8` background, `#0F172A` text, `#2563EB` accent), matching `web/index.html`.
- **Passkey provider status (`HarkNative.pkProvider() == "na"`)**: Kwallet is not an Android Credential Manager passkey provider; passkeys remain 0-byte re-derived from seed + RP ID (`KwPasskey`), never stored.
- **Passkey AAGUID default (`kw-pk-label`)**: Defaults to `"google"` (`ea9b8d664d011d213ce4b6b48cb575d4`), with `"standalone"` (`00000000000000000000000000000000`) selectable in Settings, matching `web/index.html`.
- **Passkey v1 `ids()` indexing vs `make`/`assert`**: In `web/index.html`, `KwPasskey.ids(key, rpId, n)` iterates `0 ..< n` while v1 passkey creation uses 1-based slot index `idx = 1` by default, and `KwPasskey.find()` scans `0..64` so both 0-based and 1-based v1 credential IDs resolve cleanly.
- **TON `ton.init()` input quirk**: In `web/index.html`, `KwChains.ton.init(hexKey, ver)` hashes/derives the public key when given a 32-byte seed OR uses a 32-byte public key depending on caller (`ci/vectors.js` tests both patterns as used in `web/index.html`). `KwChainsTon.tonInitB64` preserves the exact behavior.
- **NEAR transfer nonce auto-increment**: `KwChains.near.build` takes the account's *current* on-chain nonce from the request (`rq.near.nonce`) and adds `1` inside the builder. `KwChainsEd.nearBuildTransfer` preserves this exact convention.
- **Monero offline restore height formula**: `KwChainsXmr.heightAt(ms)` uses the exact anchor constants from `web/index.html`: `max(1009827, floor(3783000 + (t - 1791875075) / 120.13))` for timestamps `>= 1458748658`.
- **Seed ID hash (`KwSeeds.seedId`)**: Preserves the exact 32-bit `Math.imul`-style hash over `mnemonic + "\u0000" + passphrase` from `web/index.html` so migrated Hwallet pairings (`kw-hw-pair` / `kw-hw-pub`) match their existing `sid` values without re-pairing.
- **XRP DestinationTag field name**: `web/index.html` reads `rq.xrp.destinationTag` (not `destTag`). `KwChainsAccount.XrpRequest` and `SignRequestEngine` preserve `destinationTag`.
- **Existing Android manifest & services**: `KwTaLinkService`, `KwLinkService`, `KwEngine`, `KwEngineCore`, `KwEngineUnlockActivity`, `KwKeys`, `KwSecure`, `KwPinTries`, `KwLink`, `KwLinks`, `KwScan`, and `KwCrash` were not modified; all TextAuth ops, inputs, outputs, and error codes remain identical.
- **`KwDB` dual-copy vault format**: `KwStore` preserves the exact JSON envelope (`kw-vault-v1`), Argon2id parameters (`m=65536 KiB, t=3, p=1`), optional Keystore TEE HMAC mixing, AES-256-GCM DEK wrap, dual-copy `kw-vault-data` + `kw-vault-data-prev`, and exact sensitive key set (`kw-hw-pair`, `wallet-gen-state-v2`, `kw-chambers`, `kw-pk-vault`, `kw-seed-book`).

## 3. Existing User Data Migration

- On first launch after upgrading from the WebView version, `KwMigration.migrateIfNeeded(context)` scans Chromium WebView's `localStorage` under `app_webview/Default/Local Storage/leveldb/` (reading uncompressed `.ldb`/`.sst` SSTables, Snappy-compressed SSTables, `.log` WAL WriteBatches, and legacy SQLite `localstorage` fallback).
- Every key-value pair for the Kwallet origin (`https://appassets.androidplatform.net`) is copied into native `SharedPreferences` (`kw_native_store`), verified that the migrated vault metadata or plaintext wallet JSON parses and opens, and marked migrated (`kw_native_migrated_v1`).
- **Non-destructive guarantee**: Old WebView files are opened read-only and are never modified, overwritten, or deleted (verified by SHA-256 comparison before and after migration in `KwMigrationTest`). Native files (`KwSecure`, `KwKeys`, `KwPinTries`) remain in place and are used directly.

## 4. Verification & On-Device Caveats

- **Verified automatically in this build**:
  - `node ci/vectors.js` generated `app/src/test/resources/vectors.json` directly from the unmodified `web/` JS.
  - `./gradlew :app:testDebugUnitTest` passed **31/31 tests** (Robolectric `@Config(sdk = [34])`), proving byte-for-byte parity for all 11 chains (plus BTC BIP86/49/44) across accounts 0–2 and both passphrases (`""` and `"TREZOR"`), message & transaction signatures on every chain, passkeys v1/v2/v3 across 3 sites (`id.ai`, `github.com`, `example.com`), TextAuth vault/derive/mac/seal/open ops, Monero 25-word seeds, Argon2id, legacy WebView LevelDB migration, and all pre-existing unit tests (`KwEngineCoreTest`, `KwLinksTest`, `KwPinTriesTest`, `KwSourceRulesTest`).
  - Full Android APK compilation (`compile_applet`) succeeded cleanly with zero `android.webkit` / `WebView` references in `app/src/main/` and `INTERNET` permission explicitly removed (`tools:node="remove"`).
- **Requires physical device / emulator verification** (cannot run on headless JVM):
  - CameraX live QR air-gap scanning (`KwScan`), Android `BiometricPrompt` + hardware Keystore TEE MAC (`KwKeys` / `KwSecure`), Monero `wallet2` WASM signing inside Chromium `JavaScriptSandbox`, and inter-app IPC with Hwallet (`SignActivity`) and TextAuth (`KwTaLinkService`).
  - `SignRequestEngine` supports all Hwallet send, dApp sign, TextAuth passkey/pairing, and QR air-gap flows; complex multi-instruction dApp edge cases (e.g., unusual SPL/TonConnect/Cardano partial-sign payloads) should be smoke-tested end-to-end against Hwallet and TextAuth on a device.
