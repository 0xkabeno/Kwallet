// v3.99.55: audit fixes P3, P4, W1, W4, W5, W6 checked in the page's own code (functions lifted from web/index.html and run in
// Node with stubs; wiring checked in the source). Every fix has its own named checks.
'use strict';
const fs = require('fs');
const W = fs.readFileSync('web/index.html', 'utf8');
let bad = [], n = 0;
function ok(c, m) { n++; if (!c) bad.push(m); }

/* lift "function name(...) { ... }" (or "async function") with a brace scanner that skips strings and comments */
function lift(sig) {
  const i = W.indexOf(sig); if (i < 0) throw new Error('not found: ' + sig);
  let j = W.indexOf('{', i), d = 0, k = j, q = null;
  for (; k < W.length; k++) {
    const c = W[k], c2 = W[k + 1];
    if (q) { if (c === '\\') { k++; continue; } if (c === q) q = null; continue; }
    if (c === '/' && c2 === '*') { k = W.indexOf('*/', k + 2) + 1; continue; }
    if (c === '/' && c2 === '/') { k = W.indexOf('\n', k); continue; }
    if (c === '"' || c === "'" || c === '`') { q = c; continue; }
    if (c === '{') d++; else if (c === '}') { d--; if (d === 0) break; }
  }
  return W.slice(i, k + 1);
}
function between(a, b) { const i = W.indexOf(a), j = W.indexOf(b, i + 1); if (i < 0 || j < 0) throw new Error('block not found: ' + a); return W.slice(i, j); }

(async () => {
  try {
    /* ---------- P3 (3.99.56): Google Password Manager AAGUID again, Nabil's choice 2026-12-14 ---------- */
    ok(/var AAGUID = 'ea9b8d664d011d213ce4b6b48cb575d4';/.test(W) && (W.match(/unhex\(kwPkAaguid\(\)\)/g) || []).length === 3, 'P3: Google PM AAGUID (via the switch) used by v2, v3 and v4 (3.99.58) create');
    /* 3.99.57: one Google / Standalone switch in the Passkeys card; standalone = zeros; default Google */
    ok(/var AAGUID_STANDALONE = '0{32}';/.test(W) && W.includes("function kwPkAaguid() { var v = 'google';") && W.includes("return v === 'standalone' ? AAGUID_STANDALONE : AAGUID; }"), '3.99.57: switch picks Google PM by default, zeros when standalone');
    ok(W.includes("row('kws-pkg'") && W.includes("$('kws-pkg').onclick") && W.includes("localStorage.setItem('kw-pk-label'"), '3.99.57: switch row in the Passkeys card');

    /* ---------- P4: a real user check before every Kwallet passkey signature ---------- */
    const src = lift('  function authOnce() {') + '\n' + lift('  async function pkUserCheck() {');
    const mk = new Function('env', 'with (env) { ' + src + '; return { authOnce: authOnce, pkUserCheck: pkUserCheck }; }');
    async function scen(o) {
      const window = {};
      if (o.dev) window.HarkNative = { devAuth: function () { setTimeout(function () { window.kwDevDone(o.dev); }, 1); } };
      if (o.hasPinLock === false) window.KwLock = { hasPin: function () { return false; } };
      const env = {
        window: window,
        hasKPin: function () { return !!o.pin; },
        KwDB: { state: function () { return o.pin ? 'open' : 'plain'; }, unlockBio: function (t, cb) { setTimeout(function () { cb(o.bio); }, 1); } },
        kBioOn: function () { return !!o.bio; },
        pinSheet: function (res) { setTimeout(function () { res(!!o.pinOk); }, 1); }
      };
      env.HarkNative = window.HarkNative; env.KwLock = window.KwLock; window.KwDB = env.KwDB;
      return mk(env).pkUserCheck();
    }
    ok(await scen({ dev: 'nolock' }) === 'nolock', 'P4: phone with no screen lock is not a user check');
    ok(await scen({ dev: 'ok' }) === 'ok', 'P4: screen lock passed = user check');
    ok(await scen({ dev: 'cancel' }) === 'cancel', 'P4: screen lock cancelled');
    ok(await scen({}) === 'nolock', 'P4: no native bridge = no user check');
    ok(await scen({ pin: 1, bio: 'ok' }) === 'ok', 'P4: biometrics passed = user check');
    ok(await scen({ pin: 1, bio: 'cancel' }) === 'cancel', 'P4: biometrics cancelled');
    ok(await scen({ pin: 1, pinOk: true }) === 'ok', 'P4: Kwallet PIN passed = user check');
    ok(await scen({ pin: 1, pinOk: false }) === 'cancel', 'P4: wrong / cancelled PIN');
    ok(await scen({ pin: 1, pinOk: true, hasPinLock: false }) === 'nolock', 'P4: a PIN sheet that skipped (no PIN) is not a user check');
    const dp = lift('  async function dappProceed(snap) {');
    const g = dp.indexOf('pkUserCheck()'), gs = dp.indexOf('getSecret(');
    ok(g > 0 && g < gs, 'P4: dappProceed checks the user before it opens the seed');
    ok(/if \(DS\.m === 'pk_passkey' && kwCaller\(\) === KCM && !DS\.uvDone\)/.test(dp), 'P4: gate applies to every Kwallet passkey request');
    ok(dp.includes("if (uc !== 'ok') return finish({ status: 'refused'"), 'P4: no real check = refused, nothing signed');

    /* ---------- W1: HTML build passcode ---------- */
    ok(W.includes("var HTMLB = !window.HarkNative && !window.__kwSign;") && W.includes("PASS_MIN = HTMLB ? 12 : 8"), 'W1: 12 characters in the HTML build, 8 in the app');
    const wf = lift('  function weakForHtml(kind, len) {');
    const weak = (h) => new Function('HTMLB', wf + '; return weakForHtml;')(h);
    ok(weak(true)('pin', 6) && weak(true)('pass', 11) && !weak(true)('pass', 12) && !weak(true)('pass', 40), 'W1: HTML build: PIN or short passcode is weak, 12+ is fine');
    ok(!weak(false)('pin', 6), 'W1: Android app keeps its PIN');
    ok(lift('  function setupPin0() {').includes("if (mode === 'create' && HTMLB) newKind = 'pass';"), 'W1: HTML build never offers a numeric PIN');
    const cp = lift('  function complete() {');
    ok(cp.includes('weakForHtml(curKind(), entLen)') && cp.includes('setTimeout(upgradePass'), 'W1: weak PIN replaced right after unlock');
    ok(lift('  function upgradePass() {').includes("lockNow({ purpose: 'create', kind: 'pass' })"), 'W1: upgrade asks for a new passcode (not cancelable)');

    /* ---------- W4: native retry counter ---------- */
    ok(W.includes('var NPIN = !!(window.HarkNative && HarkNative.pinGate && HarkNative.pinTry && HarkNative.pinOk);'), 'W4: native counter used in the app');
    const pt = cp.indexOf('HarkNative.pinTry()'), ck = cp.indexOf('KwDB.unlockPin(entry)');
    ok(pt > 0 && pt < ck, 'W4: try counted before the PIN is checked');
    ok(lift('  function lockState() {').includes('HarkNative.pinGate()') && lift('  function setLock(s) {').includes('HarkNative.pinOk()'), 'W4: delay read natively, only a reset written');
    ok(cp.includes('if (!NPIN) { L.n = (L.n || 0) + 1;'), 'W4: localStorage counter only in a browser');

    /* ---------- W5: secure chip required on Android ---------- */
    const sp = between('    setPin: function (pin) {', '    unlockPin: function (pin) {');
    ok(sp.includes("if (window.HarkNative && !teeOk) return Promise.reject(new Error('tee'));"), 'W5: no silent downgrade when the secure chip fails');
    ok(cp.includes("e && e.message === 'tee' ? 'Secure chip did not answer. Nothing was changed'"), 'W5: user sees the error');

    /* ---------- W6: App lock off ---------- */
    const sm = between('  function setMode(m) {', '  /* v3.99.14: small dialogs');
    ok(sm.includes("askOk('Store seeds unencrypted?'") && sm.indexOf('askOk(') < sm.lastIndexOf('go();') && sm.includes('KwLock.verify(apply, sync)'), 'W6: clear confirmation, then the PIN');
  } catch (e) { bad.push('ERR ' + (e && e.message)); }
  if (bad.length) { console.log('::error file=web/index.html::audit 3.99.55 check failed: ' + bad.join(' | ')); process.exit(1); }
  console.log('ok   audit 3.99.55: P3 P4 W1 W4 W5 W6 (' + n + ' checks)');
})();
