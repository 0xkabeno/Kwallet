#!/usr/bin/env bash
# v3.99.54: 0-byte passkeys v3 (audit P2 + P1), headless Chrome, in the page's own code. Checks the audit's tests 1-7:
#  1/3 a fixed key + site + number always gives the same public key and ID (wipe + restore = same passkey)
#  2   another key, site or number gives another key and ID
#  4   find() picks the right paired account whatever other seeds are added, removed or reordered
#  5   knowing every public address does not open or recognise a v3 ID (the v2 reader and other accounts get nothing)
#  6   any one-bit change to a v3 ID is refused
#  7   passkeys made by the REAL 3.99.53 code (v1 + v2, slot and name) still open, are found and sign in with this code
set -u
CH=$(command -v google-chrome || command -v chromium || command -v chromium-browser)
[ -n "$CH" ] || { echo "::error::no Chrome on this runner, passkey v3 check cannot run"; exit 1; }
D=$(mktemp -d); T="$D/pk3.html"
lift() {   # $1 = page file: print its KwPasskey block
  local S E
  S=$(grep -n '^  var KwPasskey = (function () {$' "$1" | cut -d: -f1); E=$(grep -n '^  try { window.KwPasskey = KwPasskey; } catch (e) {}$' "$1" | cut -d: -f1)
  [ -n "$S" ] && [ -n "$E" ] || return 1
  sed -n "${S},${E}p" "$1"
}
# the real 3.99.53 page (the tagged release), for test 7
git fetch -q --depth=1 origin tag v3.99.53-beta 2>/dev/null || git fetch -q --depth=1 origin "refs/tags/v3.99.53-beta:refs/tags/v3.99.53-beta" || { echo "::error::cannot fetch tag v3.99.53-beta"; exit 1; }
git show v3.99.53-beta:web/index.html > "$D/old.html" || { echo "::error::no 3.99.53 page"; exit 1; }
cp web/index.html "$T"
{ echo '<script>(function () {'; lift "$D/old.html" || { echo "::error::old KwPasskey block not found" >&2; exit 1; }; echo '})(); window.KwPasskeyOld = window.KwPasskey; window.KwPasskey = undefined;</script>'; } >> "$T" || exit 1
{ echo '<script>(function () {'; lift web/index.html || { echo "::error::KwPasskey block not found" >&2; exit 1; }; echo '})();</script>'; } >> "$T" || exit 1
cat >> "$T" <<'JS'
<script>
(function () {
  function put(v) { var e = document.getElementById('kw-pk3-ci') || document.createElement('pre'); e.id = 'kw-pk3-ci'; e.textContent = v; (document.body || document.documentElement).appendChild(e); }
  function run() {
    var bad = [], info = '';
    function ok(c, m) { if (!c) bad.push(m); }
    try {
      var K = window.KwPasskey, O = window.KwPasskeyOld, V3 = K.v3, V2 = K.v2, H = K.hex, U = K.ub64, sha = K._t.sha, te = new TextEncoder();
      ok(O && O.v2 && !O.v3, 'old 3.99.53 code loaded');
      var key = 'a1'.repeat(32), key2 = 'b2'.repeat(32), from = 'acct-one-public', from2 = 'acct-two-public', rp = 'example.com';
      var me = { from: from, key: key }, other = { from: from2, key: key2 };
      /* 1 / 3: deterministic */
      var s1 = V3.slotId(key, rp, 1), w1 = { t: 'slot', n: 1 };
      ok(s1.length === 160, 'v3 slot id length');
      ok(H(s1) === H(V3.slotId(key, rp, 1)), 'v3 slot id deterministic');
      ok(H(V3.pub(key, rp, w1).x) === H(V3.pub(key, rp, w1).x), 'v3 key deterministic');
      info = 'slot1=' + H(s1).slice(0, 16) + ' pub1=' + H(V3.pub(key, rp, w1).x).slice(0, 16);
      /* 2: everything matters */
      ok(H(s1) !== H(V3.slotId(key, rp, 2)) && H(s1) !== H(V3.slotId(key, 'other.com', 1)) && H(s1) !== H(V3.slotId(key2, rp, 1)), 'v3 slot ids distinct');
      ok(H(V3.pub(key, rp, w1).x) !== H(V3.pub(key2, rp, w1).x) && H(V3.pub(key, rp, w1).x) !== H(V3.pub(key, 'other.com', w1).x) && H(V3.pub(key, rp, w1).x) !== H(V3.pub(key, rp, { t: 'slot', n: 2 }).x), 'v3 keys distinct');
      ok(H(V3.pub(key, rp, w1).x) !== H(V2.pub(key, rp, w1).x), 'v3 key differs from v2 key');
      ok(H(s1) !== H(V2.slotId(from, rp, 1)), 'v3 slot id differs from v2');
      ok(H(V3.slotId(key, 'ab.c', 1)) !== H(V3.slotId(key, 'a.bc', 1)), 'site names are length-prefixed');
      /* name passkeys */
      var uid = new Uint8Array([1, 2, 3, 250, 99]), t0 = 1765590000000;
      var n1 = V3.seal(key, rp, { uid: uid, name: 'nabil@example.com', time: t0 });
      ok(n1.length === 160, 'v3 name id length');
      var on = V3.open(key, rp, n1);
      ok(on && on.t === 'name' && on.name === 'nabil@example.com' && H(on.uid) === H(uid) && on.time === t0, 'v3 open name');
      ok(H(n1) !== H(V3.seal(key, rp, { uid: uid, name: 'nabil@example.com', time: t0 })), 'two v3 name ids differ');
      var os = V3.open(key, rp, V3.slotId(key, rp, 7)); ok(os && os.t === 'slot' && os.n === 7, 'v3 open slot');
      /* 5: public addresses open nothing */
      [s1, n1].forEach(function (id, i) {
        ok(V2.open(from, rp, id) === null && V2.open(from2, rp, id) === null, 'v2 reader with public address opens nothing (' + i + ')');
        ok(V3.open(key2, rp, id) === null && V3.open(key, 'other.com', id) === null, 'v3 id bound to its account and site (' + i + ')');
        ok(K.find([{ from: from, key: key2 }], rp, id) === null, 'find with only the public address of the owner finds nothing (' + i + ')');
      });
      /* 6: any one-bit change is refused */
      var flips = 0, held = 0;
      [n1, s1].forEach(function (id) { for (var b = 0; b < 160; b += 7) { var x = id.slice(); x[b] ^= 1 << (b % 8); flips++; if (V3.open(key, rp, x) !== null) held++; } });
      ok(held === 0, 'one-bit changes refused (' + held + ' of ' + flips + ' opened)');
      /* 4: every paired account, any order */
      var n2 = V3.seal(key2, rp, { uid: uid, name: 'second@example.com', time: t0 });
      [[me], [other, me], [me, other], [{ from: 'x', key: 'c3'.repeat(32) }, other, me]].forEach(function (ks, i) {
        var f = K.find(ks, rp, n1); ok(f && f.v === 3 && f.k.key === key && f.o.name === 'nabil@example.com', 'find v3 name in key list ' + i);
        var g = K.find(ks, rp, s1); ok(g && g.v === 3 && g.k.key === key && g.o.n === 1, 'find v3 slot in key list ' + i);
      });
      var f2 = K.find([me, other], rp, n2); ok(f2 && f2.k.key === key2 && f2.o.name === 'second@example.com', 'find picks the second seed');
      ok(K.find([me], rp, n2) === null, 'a removed seed is simply not found (no wrong match)');
      /* signatures, v3 */
      [[w1, s1], [{ t: 'name', nonce: n1.slice(0, 16) }, n1]].forEach(function (c) {
        var mk = V3.make({ key: key, rpId: rp, w: c[0], cred: c[1], uv: true });
        ok(H(U(mk.credId)) === H(c[1]), 'v3 make returns the id');
        var ad = U(mk.authData); ok(ad[32] === 0x5d && ad[53] === 0 && ad[54] === 160, 'v3 create flags + id length'); ok(H(ad.slice(37, 53)) === '00000000000000000000000000000000', 'v3 aaguid all zeros (audit P3)');
        var q = { x: U(mk.x), y: U(mk.y) }, aad = new Uint8Array(37); aad.set(sha(te.encode(rp))); aad[32] = 0x1d;
        var cdh = sha(te.encode('challenge-v3-' + c[0].t)), as = V3.assert({ key: key, rpId: rp, w: c[0], cred: c[1], authData: aad, cdh: cdh });
        var msg = new Uint8Array(69); msg.set(aad); msg.set(cdh, 37);
        ok(K._t.verify(q, sha(msg), U(as.sig)), 'v3 signature verifies (' + c[0].t + ')');
        ok(!K._t.verify(V3.pub(key2, rp, c[0]), sha(msg), U(as.sig)), 'v3 other seed does not verify (' + c[0].t + ')');
      });
      var pa = V3.prf(key, rp, w1, [sha(te.encode('salt'))]), pb = V3.prf(key, rp, { t: 'slot', n: 2 }, [sha(te.encode('salt'))]), pc = V2.prf(key, rp, w1, [sha(te.encode('salt'))]);
      ok(pa[0] && pa[0] !== pb[0] && pa[0] !== pc[0], 'v3 prf per passkey, separate from v2');
      /* 7: the real 3.99.53 code made these */
      var oS = O.v2.slotId(from, rp, 3), oN = O.v2.seal(from, rp, { uid: uid, name: 'old@example.com', time: t0 }), o1 = U(O.makeH({ key: key, rpId: rp, idx: 2 }).credId);
      ok(H(V2.slotId(from, rp, 3)) === H(oS), 'v2 slot id unchanged (username-less 3.99.53 passkeys)');
      var on2 = V2.open(from, rp, oN); ok(on2 && on2.name === 'old@example.com' && on2.time === t0, 'v2 name id from 3.99.53 opens');
      ok(H(U(K.makeH({ key: key, rpId: rp, idx: 2 }).credId)) === H(o1), 'v1 id unchanged');
      [[oS, 2, 'slot'], [oN, 2, 'name'], [o1, 1, 'v1']].forEach(function (c) {
        var f = K.find([other, me], rp, c[0]); ok(f && f.v === c[1] && f.k.key === key, 'find 3.99.53 ' + c[2] + ' passkey with another seed paired first');
      });
      [[{ t: 'slot', n: 3 }, oS], [{ t: 'name', nonce: oN.slice(0, 16) }, oN]].forEach(function (c) {
        var om = O.v2.make({ key: key, rpId: rp, w: c[0], cred: c[1], uv: true }), q = { x: U(om.x), y: U(om.y) };
        var aad = new Uint8Array(37); aad.set(sha(te.encode(rp))); aad[32] = 0x1d;
        var cdh = sha(te.encode('challenge-old-' + c[0].t)), as = V2.assert({ key: key, rpId: rp, w: c[0], cred: c[1], authData: aad, cdh: cdh });
        var msg = new Uint8Array(69); msg.set(aad); msg.set(cdh, 37);
        ok(K._t.verify(q, sha(msg), U(as.sig)), '3.99.53 ' + c[0].t + ' passkey still signs in (key the site stored)');
      });
      var om1 = O.makeH({ key: key, rpId: rp, idx: 2 }), q1 = { x: U(om1.x), y: U(om1.y) }, aad1 = new Uint8Array(37); aad1.set(sha(te.encode(rp))); aad1[32] = 0x1d;
      var cdh1 = sha(te.encode('challenge-v1')), as1 = K.assertH({ key: key, rpId: rp, idx: 2, cred: o1, authData: aad1, cdh: cdh1 }), m1 = new Uint8Array(69); m1.set(aad1); m1.set(cdh1, 37);
      ok(as1 && K._t.verify(q1, sha(m1), U(as1.sig)), '3.99.52 v1 passkey still signs in');
    } catch (e) { bad.push('ERR ' + (e && e.message)); }
    put('PK3:' + (bad.length ? 'FAIL ' + bad.join(' | ') : 'OK ' + info) + ':END');
  }
  run(); setInterval(run, 1500);
})();
</script>
JS
out=$(timeout 150 "$CH" --headless=new --no-sandbox --disable-gpu --virtual-time-budget=12000 \
  --user-data-dir="$(mktemp -d)" --dump-dom "file://$T" 2>/dev/null | grep -o 'PK3:[^<]*:END' | tail -1)
echo "got: $out"
case "$out" in "PK3:OK "*":END") echo "ok   passkeys v3: audit tests 1-7 (P1 + P2), 3.99.52/3.99.53 passkeys still sign in"; exit 0 ;; esac
echo "::error file=web/index.html::passkey v3 check failed: $out"; exit 1
