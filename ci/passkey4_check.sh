#!/usr/bin/env bash
# v3.99.58: 0-byte passkeys v4 (audit section 4), headless Chrome, in the page's own code:
#  - one root per BIP-39 seed: same seed + site = same main ID and key (wipe + restore); another seed or site = another
#  - seed ID: 10 digits as 1234-5678-90, the same for the same seed, different for another
#  - sealed extras: open to user.id + name + time with their own seed and site only; two extras never share an ID or key;
#    any one-bit change is refused; main and extra keys differ; PRF per passkey
#  - signatures verify (main + extra); v1 and v3 IDs and keys are unchanged against the real 3.99.57 code
#  - pk4Sign (lifted from the page): main first, extra when TextAuth's known IDs hold this seed's main, M1 refuses a listed
#    ID of this seed, sign-in by main / extra / v1 ID, userHandle from an extra, seedId on every answer
set -u
CH=$(command -v google-chrome || command -v chromium || command -v chromium-browser)
[ -n "$CH" ] || { echo "::error::no Chrome on this runner, passkey v4 check cannot run"; exit 1; }
D=$(mktemp -d); T="$D/pk4.html"
lift() {
  local S E
  S=$(grep -n '^  var KwPasskey = (function () {$' "$1" | cut -d: -f1); E=$(grep -n '^  try { window.KwPasskey = KwPasskey; } catch (e) {}$' "$1" | cut -d: -f1)
  [ -n "$S" ] && [ -n "$E" ] || return 1
  sed -n "${S},${E}p" "$1"
}
liftfn() {   # pk4Sign, up to p17Sign
  local S E
  S=$(grep -n '^  function pk4Sign(pk, P) {$' web/index.html | cut -d: -f1); E=$(grep -n '^  function p17Sign(m, pk, P, from) {$' web/index.html | cut -d: -f1)
  [ -n "$S" ] && [ -n "$E" ] || return 1
  sed -n "${S},$((E-1))p" web/index.html
}
git fetch -q --depth=1 origin tag v3.99.57-beta 2>/dev/null || git fetch -q --depth=1 origin "refs/tags/v3.99.57-beta:refs/tags/v3.99.57-beta" || { echo "::error::cannot fetch tag v3.99.57-beta"; exit 1; }
git show v3.99.57-beta:web/index.html > "$D/old.html" || { echo "::error::no 3.99.57 page"; exit 1; }
cp web/index.html "$T"
{ echo '<script>(function () {'; lift "$D/old.html" || { echo "::error::old KwPasskey block not found" >&2; exit 1; }; echo '})(); window.KwPasskeyOld = window.KwPasskey; window.KwPasskey = undefined;</script>'; } >> "$T" || exit 1
{ echo '<script>(function () {'; lift web/index.html || { echo "::error::KwPasskey block not found" >&2; exit 1; }; echo '})();</script>'; } >> "$T" || exit 1
{ echo '<script>window.DS = {}; var DS = window.DS;'; liftfn || { echo "::error::pk4Sign not found" >&2; exit 1; }; echo 'window.pk4SignT = pk4Sign;</script>'; } >> "$T" || exit 1
cat >> "$T" <<'JS'
<script>
(function () {
  function put(v) { var e = document.getElementById('kw-pk4-ci') || document.createElement('pre'); e.id = 'kw-pk4-ci'; e.textContent = v; (document.body || document.documentElement).appendChild(e); }
  function run() {
    var bad = [], info = '';
    function ok(c, m) { if (!c) bad.push(m); }
    try {
      var K = window.KwPasskey, O = window.KwPasskeyOld, V = K.v4, H = K.hex, U = K.ub64, sha = K._t.sha, te = new TextEncoder();
      ok(O && O.v3 && !O.v4 && V, 'old 3.99.57 code loaded, v4 present');
      var seedA = 'a1'.repeat(64), seedB = 'b2'.repeat(64), rp = 'walllet.com';
      var RA = V.root(seedA), RA2 = V.root(seedA), RB = V.root(seedB);
      ok(H(RA) === H(RA2) && H(RA) !== H(RB), 'root per seed, deterministic');
      var sid = V.seedId(RA); ok(/^\d{4}-\d{4}-\d{2}$/.test(sid) && sid === V.seedId(RA2) && sid !== V.seedId(RB), 'seed id format + per seed');
      var m1 = V.mainId(RA, rp); ok(m1.length === 160 && H(m1) === H(V.mainId(RA2, rp)), 'main id 160 bytes, deterministic');
      ok(H(m1) !== H(V.mainId(RB, rp)) && H(m1) !== H(V.mainId(RA, 'other.com')), 'main id per seed and site');
      ok(H(V.mainId(RA, 'ab.c')) !== H(V.mainId(RA, 'a.bc')), 'site names length-prefixed');
      var M = { t: 'main' };
      ok(H(V.pub(RA, rp, M).x) === H(V.pub(RA2, rp, M).x) && H(V.pub(RA, rp, M).x) !== H(V.pub(RB, rp, M).x), 'main key per seed, deterministic');
      info = 'seed=' + sid + ' main=' + H(m1).slice(0, 12);
      var om = V.open(RA, rp, m1); ok(om && om.t === 'main', 'main id opens as main'); ok(V.open(RB, rp, m1) === null && V.open(RA, 'other.com', m1) === null, 'main id bound to seed + site');
      var uid = new Uint8Array([9, 8, 7, 6]), t0 = 1765760000000;
      var e1 = V.seal(RA, rp, { uid: uid, name: 'nabil@x.com', time: t0 }), e2 = V.seal(RA, rp, { uid: uid, name: 'nabil@x.com', time: t0 });
      ok(e1.length === 160 && H(e1) !== H(e2), 'extras 160 bytes, never the same');
      var oe = V.open(RA, rp, e1); ok(oe && oe.t === 'extra' && oe.name === 'nabil@x.com' && H(oe.uid) === H(uid) && oe.time === t0, 'extra opens to user.id + name + time');
      ok(V.open(RB, rp, e1) === null && V.open(RA, 'other.com', e1) === null, 'extra bound to seed + site');
      var w1 = { t: 'extra', nonce: e1.slice(0, 16) }, w2 = { t: 'extra', nonce: e2.slice(0, 16) };
      ok(H(V.pub(RA, rp, w1).x) !== H(V.pub(RA, rp, w2).x) && H(V.pub(RA, rp, w1).x) !== H(V.pub(RA, rp, M).x), 'every passkey its own key');
      var flips = 0, held = 0;
      [e1, m1].forEach(function (id) { for (var b = 0; b < 160; b += 5) { var x = id.slice(); x[b] ^= 1 << (b % 8); flips++; if (V.open(RA, rp, x) !== null) held++; } });
      ok(held === 0, 'one-bit changes refused (' + held + ' of ' + flips + ')');
      ok(K.v3.open('a1'.repeat(32), rp, m1) === null && K.v3.open('a1'.repeat(32), rp, e1) === null, 'v3 reader opens no v4 id');
      [[M, m1], [w1, e1]].forEach(function (c) {
        var mk = V.make({ R: RA, rpId: rp, w: c[0], cred: c[0].t === 'main' ? null : c[1], uv: true });
        ok(H(U(mk.credId)) === H(c[1]), 'v4 make returns the id (' + c[0].t + ')');
        var ad = U(mk.authData); ok(ad[32] === 0x5d && ad[54] === 160, 'v4 create flags + id length');
        var q = { x: U(mk.x), y: U(mk.y) }, aad = new Uint8Array(37); aad.set(sha(te.encode(rp))); aad[32] = 0x1d;
        var cdh = sha(te.encode('chal-' + c[0].t)), as = V.assert({ R: RA, rpId: rp, w: c[0], cred: c[1], authData: aad, cdh: cdh });
        var msg = new Uint8Array(69); msg.set(aad); msg.set(cdh, 37);
        ok(K._t.verify(q, sha(msg), U(as.sig)), 'v4 signature verifies (' + c[0].t + ')');
        ok(!K._t.verify(V.pub(RB, rp, c[0]), sha(msg), U(as.sig)), 'other seed does not verify (' + c[0].t + ')');
      });
      var s0 = sha(te.encode('salt')), pa = V.prf(RA, rp, M, [s0]), pb = V.prf(RA, rp, w1, [s0]), pc = V.prf(RB, rp, M, [s0]);
      ok(pa[0] && pa[0] !== pb[0] && pa[0] !== pc[0] && pa[0] === V.prf(RA2, rp, M, [s0])[0], 'prf per passkey and seed, deterministic');
      /* old passkeys unchanged against the real 3.99.57 code */
      var key = 'c3'.repeat(32);
      ok(H(U(K.makeH({ key: key, rpId: rp, idx: 2 }).credId)) === H(U(O.makeH({ key: key, rpId: rp, idx: 2 }).credId)), 'v1 id unchanged');
      ok(H(K.v3.slotId(key, rp, 1)) === H(O.v3.slotId(key, rp, 1)) && H(K.v3.pub(key, rp, { t: 'slot', n: 1 }).x) === H(O.v3.pub(key, rp, { t: 'slot', n: 1 }).x), 'v3 id + key unchanged');
      /* pk4Sign: K is the master */
      var S = window.pk4SignT, DS = window.DS, aad2 = new Uint8Array(37); aad2.set(sha(te.encode(rp))); aad2[32] = 0x1d;
      function setDS(o) { Object.keys(DS).forEach(function (k) { delete DS[k]; }); Object.assign(DS, { pkRp: rp, pk4R: V.root(seedA), R: { from: 'acct' }, pkAd: aad2, pkCdh: sha(te.encode('c')) }, o); }
      setDS({ pk4: { op: 'create', kind: 'main', ex: [], known: [], uid: uid, name: 'one' } });
      var c1 = S(key, { op: 'create' }); ok(c1.type === 'main' && c1.v === 4 && c1.seedId === sid && H(U(c1.credId)) === H(m1), 'create: main passkey of the seed, seedId sent');
      setDS({ pk4: { op: 'create', kind: 'main', ex: [], known: [c1.credId], uid: uid, name: 'two' } });
      var c2 = S(key, { op: 'create' }); ok(c2.type === 'extra' && U(c2.credId).length === 160 && H(U(c2.credId)) !== H(m1), 'create: second account on the site gets a sealed extra');
      setDS({ pk4: { op: 'create', kind: 'main', ex: [c1.credId], known: [], uid: uid, name: 'x' } });
      var thrown = ''; try { S(key, { op: 'create' }); } catch (e) { thrown = String(e.message); }
      ok(/InvalidStateError/.test(thrown), 'M1: a listed ID of this seed refuses create');
      var v1id = U(K.makeH({ key: key, rpId: rp, idx: 3 }).credId);
      setDS({ pk4: { op: 'create', kind: 'main', ex: [K.b64u(v1id)], known: [], uid: uid, name: 'x' } });
      thrown = ''; try { S(key, { op: 'create' }); } catch (e) { thrown = String(e.message); }
      ok(/InvalidStateError/.test(thrown), 'M1: a listed v1 ID of the paired key refuses create');
      setDS({ pk4: { op: 'create', kind: 'main', ex: [K.b64u(V.mainId(RB, rp))], known: [], uid: uid, name: 'x' } });
      ok(S(key, { op: 'create' }).type === 'main', 'M1: another seed\u2019s ID does not refuse');
      setDS({ pk4: { op: 'get' }, pkTry: [{ i: 0, c: U(c2.credId), pend: true }] });
      var g2 = S(key, { op: 'get' }); ok(g2.type === 'extra' && g2.userHandle === K.b64u(uid) && g2.name === 'two' && g2.seedId === sid, 'get: extra signs, userHandle from the sealed id');
      setDS({ pk4: { op: 'get' }, pkTry: [{ i: 0, c: null, main: true, pend: true }] });
      var g1 = S(key, { op: 'get' }); ok(g1.type === 'main' && H(U(g1.credId)) === H(m1) && g1.userHandle === null, 'get: no id = the main passkey');
      setDS({ pk4: { op: 'get' }, pkTry: [{ i: 3, c: v1id }] });
      var g3 = S(key, { op: 'get' }); ok(g3.type === 'slot' && g3.v === 1 && g3.slot === 3, 'get: v1 passkey still signs in under v4');
      setDS({ pk4: { op: 'get' }, pkTry: [{ i: 0, c: V.mainId(RB, rp), pend: true }] });
      thrown = ''; try { S(key, { op: 'get' }); } catch (e) { thrown = String(e.message); }
      ok(/not from this seed/.test(thrown), 'get: another seed\u2019s passkey is refused');
    } catch (e) { bad.push('ERR ' + (e && e.message)); }
    put('PK4:' + (bad.length ? 'FAIL ' + bad.join(' | ') : 'OK ' + info) + ':END');
  }
  run(); setInterval(run, 1500);
})();
</script>
JS
out=$(timeout 150 "$CH" --headless=new --no-sandbox --disable-gpu --virtual-time-budget=12000 \
  --user-data-dir="$(mktemp -d)" --dump-dom "file://$T" 2>/dev/null | grep -o 'PK4:[^<]*:END' | tail -1)
echo "got: $out"
case "$out" in "PK4:OK "*":END") echo "ok   passkeys v4: per-seed root, main + sealed extras, M1, K-master create, old passkeys unchanged"; exit 0 ;; esac
echo "::error file=web/index.html::passkey v4 check failed: $out"; exit 1
