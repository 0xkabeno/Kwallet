# CHANGES.md

Complete list of every file added, changed, or removed in the 1:1 conversion of Kwallet (`app/`) from a WebView app to a native Kotlin + Jetpack Compose Android app.

## Added

### Crypto & Chain Signers (`app/src/main/java/app/kwallet/crypto/`)
- `app/src/main/java/app/kwallet/crypto/KwBytes.kt` — Low-level byte helpers, SHA-256/224/512, Keccak-256, BLAKE2b, RIPEMD-160, HMAC-SHA512/256, PBKDF2, HKDF, Argon2id (BouncyCastle), AES-GCM, Base58/Base58Check/Ripple Base58/CryptoNote Base58, Bech32/Bech32m, Base32/Base64/Base64URL, CRC-32/CRC-16, RLP, CBOR, Protobuf, ULEB/SLEB, secp256k1 (RFC 6979 low-S + Schnorr BIP-340), P-256 (RFC 6979 low-S), and Ed25519 / Ed25519-BIP32 extended signing.
- `app/src/main/java/app/kwallet/crypto/KwSeeds.kt` — BIP-39 (12/15/18/21/24 words, NFKD, passphrase), Monero 25-word legacy mnemonic, and Polyseed 16-word mnemonic generation/validation/conversion, plus `seedId` hash.
- `app/src/main/java/app/kwallet/crypto/KwDerive.kt` — 1:1 port of `FastCore`: BIP-32 secp256k1, SLIP-0010 Ed25519, Icarus/Cardano Ed25519-BIP32 (V2), Monero Cake/BIP39 + Edwards25519 subaddresses, and account derivation for ETH, SOL, BTC (BIP84/86/49/44), TRX, SUI, XRP, ADA (payment + stake), NEAR, ICP (principal + accountId), TON (W5R1 + V4R2), and XMR.
- `app/src/main/java/app/kwallet/crypto/KwChainsEvm.kt` — EVM EIP-1559 (type 2), EIP-2930 (type 1), and Legacy (type 0) RLP tx signing, ERC-20 `transfer`/`approve`, `personal_sign` (EIP-191), and `eth_signTypedData_v4` (EIP-712).
- `app/src/main/java/app/kwallet/crypto/KwChainsUtxo.kt` — Bitcoin native SegWit (P2WPKH) tx builder/signer (BIP-143), Bitcoin signed message (ECDSA + BIP-322 simple), Cardano CBOR tx builder/signer (ADA + native assets), and CIP-30/CIP-8 `adaSignData`.
- `app/src/main/java/app/kwallet/crypto/KwChainsEd.kt` — Solana legacy tx builder/signer (SOL + SPL Token / Token-2022 + ATA creation + compute budget), VersionedTransaction (`v0`) + legacy dApp tx/message signing, Sui BCS tx builder/signer (SUI + coin types + dApp tx/message), and NEAR Borsh tx builder/signer (transfer/functionCall/deleteAccount + NEP-413 message signing).
- `app/src/main/java/app/kwallet/crypto/KwChainsAccount.kt` — Tron Protobuf tx builder/signer (TRX + TRC-20 + Stake 2.0 freeze/unfreeze/withdraw + TIP-191 message signing), XRP Ledger canonical binary codec + Payment/IOU/TrustSet/dApp tx/message signing, and Internet Computer Candid + CBOR agent call/transfer signing (ICP ledger + ICRC-1 + dApp `icp_call`).
- `app/src/main/java/app/kwallet/crypto/KwChainsTon.kt` — TON Cell/BitBuilder/BitReader/BOC serializer/deserializer, Wallet V5R1 & V4R2 stateInit + external transfer signing (TON + Jetton), `ton_proof`, `ton_signData`, and TonConnect `ton_sendTransaction`.
- `app/src/main/java/app/kwallet/crypto/KwChainsXmr.kt` — Monero address decoder (primary/subaddress/integrated), offline restore-height estimator, and headless `androidx.javascriptengine.JavaScriptSandbox` bridge for Monero `wallet2` WASM offline signing (`assets/xmr/hwxmr.js`).
- `app/src/main/java/app/kwallet/crypto/KwPasskey.kt` — 0-byte deterministic passkey engine (v1, v2, v3, `find`, PRF, `vault` master/ID key derivation, AAGUID selection).
- `app/src/main/java/app/kwallet/crypto/KwUr.kt` — `ur:kw-req` / `ur:kw-res` fountain-code animated QR encoder/decoder + ZXing QR bitmap generator.
- `app/src/main/java/app/kwallet/crypto/KwVaultCrypto.kt` — 1:1 port of `KwDB` at-rest encryption (Argon2id `m=65536, t=3, p=1`, optional Android Keystore TEE HMAC mixing, AES-256-GCM DEK wrapping and vault payload sealing).

### Storage & Non-Destructive WebView Migration (`app/src/main/java/app/kwallet/storage/`)
- `app/src/main/java/app/kwallet/storage/KwLevelDbReader.kt` — Strictly read-only Chromium WebView `localStorage` reader supporting LevelDB `.ldb`/`.sst` (uncompressed + Snappy-compressed blocks), `.log` WAL WriteBatches, UTF-8/UTF-16LE Chromium string decoding, and legacy SQLite fallback.
- `app/src/main/java/app/kwallet/storage/KwMigration.kt` — One-time first-launch non-destructive migration of legacy WebView `localStorage` (encrypted `KwDB` vault, plaintext wallet state, pairings, chambers, passkey labels, settings) into native `SharedPreferences`, verifying the migrated data opens without touching or deleting old WebView files.
- `app/src/main/java/app/kwallet/storage/KwStore.kt` — Native key-value store + `KwDB` vault lifecycle (`plain` / `locked` / `open`, dual-copy `kw-vault-data` + `kw-vault-data-prev`, PIN/passcode lock, biometric unlock, chamber/pairing/seedbook/activity-log helpers).

### Native Compose UI & Signing Engine (`app/src/main/java/app/kwallet/ui/`)
- `app/src/main/java/app/kwallet/ui/KwTheme.kt` — Exact 1:1 light (default) and dark color tokens matching `web/index.html` CSS variables.
- `app/src/main/java/app/kwallet/ui/KwIncognitoInput.kt` — Native incognito `EditText` wrapper applying `IME_FLAG_NO_PERSONALIZED_LEARNING` + `IME_FLAG_NO_EXTRACT_UI` for seed/passphrase/PIN inputs.
- `app/src/main/java/app/kwallet/ui/KwWalletModel.kt` — Reactive Compose state model for seed generation/import, undo/redo history, network/path/passphrase/account browsing, chambers, and settings.
- `app/src/main/java/app/kwallet/ui/SplashLockScreen.kt` — Splash overlay and App Lock screen (PIN/passcode, biometric prompt, cooldown timer, 10-attempt wipe warning).
- `app/src/main/java/app/kwallet/ui/SettingsScreen.kt` — Native Settings sheet (theme light/dark, App Lock enable/change/disable, Biometric unlock, Passkey AAGUID label, Auto-lock timeout, Hwallet/TextAuth paired apps, Wipe Kwallet).
- `app/src/main/java/app/kwallet/ui/MainWalletScreen.kt` — Main Kwallet screen (header, seed/passphrase/word-count/dice-entropy controls, 11-chain selector + custom derivation path, derived account cards with copy/QR/private-key reveal, QR air-gap scanner & response dialog, Seed Book, Chambers, Activity Log, Verify Build dialog).
- `app/src/main/java/app/kwallet/ui/SignRequestEngine.kt` — Complete native request parser, verifier, summary builder, and signer for Hwallet transfers, dApp signing (all 11 chains), TextAuth passkey & vault pairing (`ta-pair`, `pk-make`, `pk-get`, `pk-prf`), and QR air-gap requests.
- `app/src/main/java/app/kwallet/ui/SignSheetScreen.kt` — Native Compose signing confirmation sheet (human-readable transaction/message/passkey review, fee level selector, account picker, PIN/biometric gate, approve/cancel).

### Bundled Resources & Assets
- `app/src/main/resources/app/kwallet/bip39_english.txt` — Standard 2048-word BIP-39 English wordlist.
- `app/src/main/resources/app/kwallet/xmr_english.txt` — Standard 1626-word Monero legacy English wordlist.
- `app/src/main/assets/xmr/hwxmr.js` — Unmodified copy of `web/xmr/hwxmr.js` (Monero `wallet2` WASM offline tx signer, executed only in headless `JavaScriptSandbox`).

### Proof, Tests & Documentation
- `ci/vectors.js` — Node script that executes the original `web/index.html` + `web/assets/js/lib/*` JS and emits reference vectors for `"abandon ... about"` (empty passphrase and `"TREZOR"`): all 11 chains + BTC 86/49/44 accounts 0–2, message & tx signatures for every chain, passkeys v1/v2/v3 for 3 sites, TextAuth vault/seal/open ops, Monero 25-word seed, and Argon2id.
- `app/src/test/resources/vectors.json` — Generated output of `node ci/vectors.js`.
- `app/src/test/java/app/kwallet/KwVectorsTest.kt` — Robolectric (`@Config(sdk = [34])`) unit test comparing every vector in `vectors.json` byte-for-byte against native Kotlin.
- `app/src/test/java/app/kwallet/KwMigrationTest.kt` — Robolectric (`@Config(sdk = [34])`) unit test verifying non-destructive migration of encrypted and plaintext WebView LevelDB (`ldb` uncompressed + Snappy + `.log` WAL) storage into native Kwallet.
- `CHANGES.md` — This file.
- `NOTES.md` — Technical notes on what stays in headless JS, quirks preserved 1:1, and device verification notes.

## Changed
- `app/build.gradle.kts` — Removed `androidx.webkit:webkit`, enabled Jetpack Compose (`compose = true`, Compose BOM + Material 3 + Material Icons), added `androidx.javascriptengine:javascriptengine:1.0.0-beta01` (exclusively for Monero WASM), and added Robolectric + AndroidX Test Core for unit tests. Kept `namespace`, `applicationId`, `minSdk = 24`, `targetSdk = 34`, `compileSdk = 34`, `versionCode`, `versionName`, `signingConfigs`, and `buildTypes` unchanged.
- `app/src/main/AndroidManifest.xml` — Added `<uses-sdk tools:overrideLibrary="androidx.javascriptengine" />` to preserve `minSdk = 24` while including `androidx.javascriptengine`. All activities, services, receivers, intent filters, and `<uses-permission android:name="android.permission.INTERNET" tools:node="remove" />` remain identical.
- `app/src/main/java/app/kwallet/KwActivity.kt` — Replaced WebView host + JS bridges (`HarkNative`, `KwScanN`, `KwQuietOut`, `KwE2E`) with direct Jetpack Compose (`MainWalletScreen`, `KwLockScreen`, `SettingsScreen`), direct CameraX QR scanner, direct `BiometricPrompt` / Keystore bioCrypt, and first-launch `KwMigration.migrateIfNeeded`.
- `app/src/main/java/app/kwallet/SignActivity.kt` — Replaced WebView sign-sheet host + `KwSign` bridge with native Compose `SignSheetScreen` + `SignRequestEngine`, keeping the exact `app.kwallet.SIGN` / `app.kwallet.PAIR` / `app.kwallet.SIGN_EX` intent extras and result contract.
- `app/src/main/java/app/kwallet/WarmReceiver.kt` — Removed WebView pre-warming; `KwWarm` now pre-initializes native `KwStore` + migration in memory.
- `app/src/main/java/app/kwallet/HarkNative.kt` — Removed `@JavascriptInterface` annotations and WebView callbacks; converted all device helpers (clipboard auto-clear, biometric prompt, TEE MAC, Keystore bioCrypt, link confirmation, app icon switcher, APK verification, wipe) to direct Kotlin calls. Preserved `pkProvider() == "na"`.
- `app/src/test/java/app/kwallet/KwSourceRulesTest.kt` — Updated the incognito-keyboard static check target from the removed `KwWebView.kt` to `ui/KwIncognitoInput.kt` (still asserting `IME_FLAG_NO_PERSONALIZED_LEARNING` is enforced).

## Removed
- `app/src/main/java/app/kwallet/KwWebView.kt` — Removed completely; replaced by `ui/KwIncognitoInput.kt` and native Compose screens.

## Untouched (Preserved As-Is)
- `app/src/main/java/app/kwallet/KwTaLinkService.kt`, `KwLinkService.kt`, `KwEngine.kt`, `KwEngineCore.kt`, `KwEngineUnlockActivity.kt`, `KwLink.kt`, `KwLinks.kt`, `KwKeys.kt`, `KwSecure.kt`, `KwPinTries.kt`, `KwScan.kt`, `KwCrash.kt`
- `app/src/test/java/app/kwallet/KwEngineCoreTest.kt`, `KwLinksTest.kt`, `KwPinTriesTest.kt`
- `hwallet/**`
- `.github/workflows/**`
- `web/**` (left in repo unused for comparison)
- All pre-existing files in `ci/`
