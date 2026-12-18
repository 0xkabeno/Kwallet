// v3.99.59 / Hwallet 1.9.59: no own passkey provider, no amber banner on signing sheets, M4, and Hwallet's per-seed,
// per-address isolation (audit F1-F6), checked in the source; isoFp is lifted and run.
'use strict';
const fs = require('fs');
const K = fs.readFileSync('web/index.html', 'utf8'), H = fs.readFileSync('hwallet/web/index.html', 'utf8');
const M = fs.readFileSync('app/src/main/AndroidManifest.xml', 'utf8'), N = fs.readFileSync('app/src/main/java/app/kwallet/HarkNative.kt', 'utf8');
let bad = [], n = 0; function ok(c, m) { n++; if (!c) bad.push(m); }
/* Kwallet */
ok(!M.includes('KwCredService') && !M.includes('KwCredActivity') && !M.includes('CredentialProviderService'), 'K: no passkey provider in the manifest');
ok(!fs.existsSync('app/src/main/java/app/kwallet/KwCredService.kt') && !fs.existsSync('app/src/main/java/app/kwallet/KwCredActivity.kt'), 'K: provider classes removed');
ok(N.includes('fun pkProvider(): String = "na"'), 'K: Settings > Passkeys never shows');
ok(K.includes("if (!PKM[m]) pairSeen(R, c, inf, rec);"), 'K: M4 no counter on passkey requests');
ok(K.includes("var wTop = wBad ? HWP.warns(warnsL, true) : '';") && K.includes("var wTop = c.err ? HWP.warns(warnsL, true) : '';"), 'K: amber banners moved into Details, red ones stay');
ok(!/HWP\.warns\(warnsL, (tl ===|!!c\.err\))/.test(K), 'K: no amber warns() left on the two signing sheets');
ok(/const APP_VERSION = '3\.99\.(59|[6-9]\d)';/.test(K) && /var APP_VERSION = '1\.9\.(59|[6-9]\d)';/.test(H), 'versions 3.99.59+ / 1.9.59+');
/* Hwallet isolation */
ok(H.includes("jset('hw-isofix59', 1)") && H.includes("k59.indexOf('hw-xmr-st:') === 0"), 'H: one-time purge of cached balances + Monero state');
ok(H.includes('if (w) isoCheck(wk(), w.A);') && H.includes('isoCheck(wk(w), w.A); return jget') && H.includes("    isoCheck(wk(w), w.A);   /* v1.9.59 */"), 'H: every store checked against its addresses (open wallet + list)');
ok(H.includes("if (WID === w0 && wk() === k0 && C.b === b0) jset('hw-bal:' + k0, b0);"), 'H: saveCache writes to the key it was read for');
ok(H.includes('window.hwSwapping = 1;') && H.includes('if (window.hwSwapping) return;'), 'H: F6 swap guard');
ok(H.includes('&& hitSeed(hit, na)) na.sid = hit.A.sid;'), 'H: F4 seed ID kept only for the same seed');
ok(H.includes('delete C.b.xmr;') && H.includes('function xmrShown(st)') && H.includes('var sh = xmrShown(st);'), 'H: F1/F3 Monero per address, stale cleared');
ok(H.includes('if (!p0 || XS.key !== p0) return;') && H.includes('if ((XS.gen | 0) !== g0 || XS.key !== k0) { res(null); return; }') && H.includes('XS.gen = (XS.gen | 0) + 1;   /* v1.9.59 (F2)'), 'H: F2 generation counter + key check');
/* run isoFp */
const i = H.indexOf('  function isoFp(a) {'), j = H.indexOf('  var ISO_STORES', i);
const isoFp = new Function(H.slice(i, j) + '; return isoFp;')();
const a = { eth: '0xAbc', btc: 'bc1q1', xmr: '4abc', index: 0, label: 'Main', xmrView: 'secret' };
ok(isoFp(a) === isoFp(Object.assign({}, a, { label: 'Renamed', xmrView: 'other' })), 'isoFp ignores names and the view key');
ok(isoFp(a) !== isoFp(Object.assign({}, a, { eth: '0xDef' })) && isoFp(a) !== isoFp(Object.assign({}, a, { index: 1 })) && isoFp(a) !== isoFp(Object.assign({}, a, { xmr: '4def' })), 'isoFp changes with any address or the address number');
console.log((bad.length ? 'FAIL ' : 'ok   ') + 'iso 3.99.59: ' + (n - bad.length) + '/' + n);
if (bad.length) { bad.forEach(b => console.log('::error::' + b)); process.exit(1); }
