// v3.99.58: audit C1, C2, M4 and the v4 wiring, checked in the source (the crypto is run in ci/passkey4_check.sh).
'use strict';
const fs = require('fs');
const W = fs.readFileSync('web/index.html', 'utf8');
const C = fs.readFileSync('app/src/main/java/app/kwallet/KwCredActivity.kt', 'utf8');
let bad = [], n = 0;
function ok(c, m) { n++; if (!c) bad.push(m); }
/* C1: a fixed browser list shipped in the APK, never built from the caller */
let list = null; try { list = JSON.parse(fs.readFileSync('app/src/main/assets/privileged_browsers.json', 'utf8')); } catch (e) {}
ok(list && Array.isArray(list.apps) && list.apps.length >= 50, 'C1: assets/privileged_browsers.json holds the browser list');
ok(list && list.apps.some(a => a.info && a.info.package_name === 'com.android.chrome'), 'C1: Chrome is on the list');
ok(C.includes('assets.open("privileged_browsers.json")') && C.includes('info.getOrigin(list)'), 'C1: getOrigin reads the shipped list');
ok(!C.includes('put("package_name", info.packageName)'), 'C1: the caller-built list is gone');
ok(C.includes('Kwallet\'s browser list is missing'), 'C1: a missing list refuses instead of trusting the caller');
/* C2: a caller's clientDataHash only from a listed browser */
ok(C.includes('val cHash = if (c.native) null else cr.clientDataHash') && C.includes('val cdh = cHash ?: sha256(cdj!!)'), 'C2: create ignores an app\'s clientDataHash');
ok(C.includes('val gHash = if (c.native) null else opt.clientDataHash') && C.includes('val cdh = gHash ?: sha256(cdj!!)'), 'C2: sign-in ignores an app\'s clientDataHash');
ok(!/cr\.clientDataHash \?: sha256|opt\.clientDataHash \?: sha256/.test(C), 'C2: no path signs a raw caller hash');
/* M4: no counter on passkey requests */
ok(W.includes('if (!PKM[m]) pairSeen(R, c, inf, rec);'), 'M4: pairSeen skipped for pk_passkey / pk_pair');
/* v4 wiring */
ok(W.includes("v4 = !k2 && +P.v === 4") && W.includes("var v4g = !k2g && +P.v === 4"), 'v4: TextAuth asks for v4 on create and get');
ok(W.includes("else if (DS.pk4) { r = pk4Sign(pk, P);"), 'v4: sign path goes to pk4Sign');
ok(W.includes("DS.pk4R = KwPasskey.v4.root(getBip39SeedHex(mn4, sec.p || ''))") && W.includes("if (DS.pk4R) { try { DS.pk4R.fill(0); } catch (e) {} DS.pk4R = null; }"), 'v4: root from the BIP-39 seed at Confirm, cleared after');
ok(W.includes("use.v === 4 ? KwPasskey.v4.prf(DS.pk4R"), 'v4: PRF');
ok(W.includes("vaultIdPk: vk.vaultIdPk, pkV: 4 }") && W.includes("DS.pk4Sid = ''"), 'v4: pk_pair says v4; answers carry Kwallet\'s seed ID');
ok(!/localStorage\.setItem\([^)]*pk4/i.test(W), 'v4: nothing stored');
console.log((bad.length ? 'FAIL ' : 'ok   ') + 'audit 3.99.58: ' + (n - bad.length) + '/' + n);
if (bad.length) { bad.forEach(b => console.log('::error::' + b)); process.exit(1); }
