// v3.99.55 (audit W1): the page's own Argon2id (window.KwArgon2) and the HTML build's App lock that uses it.
//  1. RFC 9106 section 5.3 Argon2id test vector (secret + associated data, 4 lanes).
//  2. Where Node has crypto.argon2Sync: the same tags as Node for several parameter sets.
//  3. KwDB in the HTML build (no HarkNative): a new vault is wrapped with Argon2id; right / wrong passcode; a vault made
//     with PBKDF2 (before 3.99.55) still opens and is re-wrapped with Argon2id on that unlock, then opens again.
// GitHub Actions only.
'use strict';
const fs = require('fs'), vm = require('vm'), nc = require('crypto');
const W = fs.readFileSync('web/index.html', 'utf8');
let bad = [], n = 0;
function ok(c, m) { n++; if (!c) bad.push(m); else console.log('ok   ' + m); }
function block(a, b) { const i = W.indexOf(a), j = W.indexOf(b, i); if (i < 0 || j < 0) throw new Error('not found: ' + a); return W.slice(i, j + b.length); }
const hex = (u) => Buffer.from(u).toString('hex');

(async () => {
  try {
    const ctx = { TextEncoder, TextDecoder, BigInt, Math, Uint8Array, Uint32Array, Error, setTimeout };
    ctx.window = ctx;
    vm.createContext(ctx);
    vm.runInContext(block('window.KwArgon2 = (function () {', '\n})();'), ctx);
    const A = ctx.KwArgon2;
    ok(hex(A.blake2b(64, Buffer.from('abc'))) === 'ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d17d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923', 'BLAKE2b-512("abc") vector');
    const rfc = A.hash({ pass: Buffer.alloc(32, 1), salt: Buffer.alloc(16, 2), secret: Buffer.alloc(8, 3), ad: Buffer.alloc(12, 4), t: 3, m: 32, p: 4, len: 32 });
    ok(hex(rfc) === '0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659', 'RFC 9106 Argon2id vector (' + hex(rfc) + ')');
    if (typeof nc.argon2Sync === 'function') {
      for (const [t, m, p, len] of [[1, 8, 1, 32], [2, 64, 1, 32], [3, 256, 2, 64], [2, 1024, 1, 32], [1, 19456, 1, 32]]) {
        const pass = nc.randomBytes(20), salt = nc.randomBytes(16);
        const mine = hex(A.hash({ pass, salt, t, m, p, len }));
        const node = nc.argon2Sync('argon2id', { message: pass, nonce: salt, parallelism: p, tagLength: len, memory: m, passes: t }).toString('hex');
        ok(mine === node, 'same as Node argon2id t=' + t + ' m=' + m + ' p=' + p);
      }
    } else console.log('note Node has no crypto.argon2Sync here; RFC vector only');
    ok(A.PARAMS.t >= 2 && A.PARAMS.m >= 19456 && A.PARAMS.p === 1, 'App lock parameters at least OWASP (19 MiB, 2 passes)');
    const t0 = Date.now(); A.hash({ pass: 'x'.repeat(12), salt: Buffer.alloc(16, 9), t: A.PARAMS.t, m: A.PARAMS.m, p: A.PARAMS.p, len: 32 });
    console.log('note one App lock derivation in Node: ' + (Date.now() - t0) + ' ms');

    /* ---------- 3: KwDB with Argon2id in the HTML build ---------- */
    function env() {
      const store = {};
      function Storage() {}
      Storage.prototype.getItem = function (k) { return Object.prototype.hasOwnProperty.call(store, k) ? store[k] : null; };
      Storage.prototype.setItem = function (k, v) { store[k] = String(v); };
      Storage.prototype.removeItem = function (k) { delete store[k]; };
      const e = { TextEncoder, TextDecoder, BigInt, Math, Uint8Array, Uint32Array, Error, Promise, JSON, Object, String, Date, setTimeout, console,
        atob: (s) => Buffer.from(s, 'base64').toString('binary'), btoa: (s) => Buffer.from(s, 'binary').toString('base64'),
        crypto: nc.webcrypto, Storage, CustomEvent: function () {}, document: { dispatchEvent() {} }, showToast() {}, store };
      e.window = e; e.localStorage = new Storage(); e.addEventListener = function () {};
      vm.createContext(e);
      vm.runInContext(block('window.KwArgon2 = (function () {', '\n})();'), e);
      vm.runInContext(block('window.KwDB = (function () {', '\n})();'), e);
      return e;
    }
    let e = env();
    e.localStorage.setItem('kw-seed-book', 'SECRET-SEED');
    await e.KwDB.setPin('correct horse battery');
    const meta = JSON.parse(e.store['kw-vault-v1']);
    ok(meta.kdf === 'a2id' && meta.a2 && meta.a2.m === A.PARAMS.m && !('it' in meta) && meta.tee === false, 'HTML build: new vault wrapped with Argon2id');
    ok(!JSON.stringify(e.store).includes('SECRET-SEED'), 'HTML build: data stored encrypted only');
    const kept = Object.assign({}, e.store);
    /* KwDB reads its meta at start, so build the env with the storage filled before the script runs */
    function envWith(s) {
      const store = Object.assign({}, s);
      function Storage() {}
      Storage.prototype.getItem = function (k) { return Object.prototype.hasOwnProperty.call(store, k) ? store[k] : null; };
      Storage.prototype.setItem = function (k, v) { store[k] = String(v); };
      Storage.prototype.removeItem = function (k) { delete store[k]; };
      const g = { TextEncoder, TextDecoder, BigInt, Math, Uint8Array, Uint32Array, Error, Promise, JSON, Object, String, Date, setTimeout, console,
        atob: (q) => Buffer.from(q, 'base64').toString('binary'), btoa: (q) => Buffer.from(q, 'binary').toString('base64'),
        crypto: nc.webcrypto, Storage, CustomEvent: function () {}, document: { dispatchEvent() {} }, showToast() {}, store };
      g.window = g; g.localStorage = new Storage(); g.addEventListener = function () {};
      vm.createContext(g);
      vm.runInContext(block('window.KwArgon2 = (function () {', '\n})();'), g);
      vm.runInContext(block('window.KwDB = (function () {', '\n})();'), g);
      return g;
    }
    let f = envWith(kept);
    ok(f.KwDB.state() === 'locked', 'reload: vault locked');
    ok((await f.KwDB.unlockPin('wrong passcode!!')) === false, 'wrong passcode refused');
    ok((await f.KwDB.unlockPin('correct horse battery')) === true && f.localStorage.getItem('kw-seed-book') === 'SECRET-SEED', 'right passcode opens, data back');

    /* a pre-3.99.55 vault (PBKDF2, 310k) made by the same code with KwArgon2 hidden */
    let o = envWith({}); o.KwArgon2 = undefined;
    o.localStorage.setItem('kw-seed-book', 'OLD-SEED');
    await o.KwDB.setPin('old passcode 12');
    const oldMeta = JSON.parse(o.store['kw-vault-v1']);
    ok(oldMeta.it === 310000 && !oldMeta.kdf, 'old vault is PBKDF2');
    let u = envWith(o.store);
    ok((await u.KwDB.unlockPin('old passcode 12')) === true && u.localStorage.getItem('kw-seed-book') === 'OLD-SEED', 'old PBKDF2 vault still opens');
    await u.KwDB.flush();
    const newMeta = JSON.parse(u.store['kw-vault-v1']);
    ok(newMeta.kdf === 'a2id' && newMeta.salt !== oldMeta.salt, 'old vault re-wrapped with Argon2id on that unlock');
    let u2 = envWith(u.store);
    ok((await u2.KwDB.unlockPin('old passcode 12')) === true && u2.localStorage.getItem('kw-seed-book') === 'OLD-SEED', 're-wrapped vault opens with the same passcode');
    ok((await u2.KwDB.unlockPin('old passcode 13')) === false, 're-wrapped vault refuses a wrong passcode');

    /* the Android app (HarkNative present) keeps PBKDF2 + TEE */
    let a = envWith({}); a.HarkNative = { teeMac: (b) => Buffer.from(nc.createHmac('sha256', 'tee').update(Buffer.from(b, 'base64')).digest()).toString('base64') };
    a.localStorage.setItem('kw-seed-book', 'APP-SEED'); await a.KwDB.setPin('123456');
    const am = JSON.parse(a.store['kw-vault-v1']);
    ok(am.it === 310000 && !am.kdf && am.tee === true, 'app build keeps PBKDF2 + secure chip');
  } catch (err) { bad.push('exception: ' + (err && err.stack || err)); }
  console.log(n + ' checks, ' + bad.length + ' failed');
  if (bad.length) { console.log('::error::Argon2id / App lock check failed: ' + bad.join(' | ')); process.exit(1); }
})();
