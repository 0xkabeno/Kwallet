#!/usr/bin/env bash
# v3.99.53: 0-byte passkeys v2 (KwPasskey.v2) in the page's own code, headless Chrome: slot IDs rebuild with no input but
# account + site + n, name IDs carry name / user ID / time and refuse tampering or another account, every ID is 160 bytes,
# keys differ per passkey, and the signatures verify against the public key the site stored at creation.
set -u
CH=$(command -v google-chrome || command -v chromium || command -v chromium-browser)
[ -n "$CH" ] || { echo "::error::no Chrome on this runner, passkey v2 check cannot run"; exit 1; }
D=$(mktemp -d); T="$D/pk2.html"
cp web/index.html "$T"
# KwPasskey lives inside the sign page's closure (only runs on the sign sheet), so its block is lifted out as-is
S=$(grep -n '^  var KwPasskey = (function () {$' web/index.html | cut -d: -f1); E=$(grep -n '^  try { window.KwPasskey = KwPasskey; } catch (e) {}$' web/index.html | cut -d: -f1)
[ -n "$S" ] && [ -n "$E" ] || { echo "::error::KwPasskey block not found"; exit 1; }
{ echo '<script>(function () {'; sed -n "${S},${E}p" web/index.html; echo '})();</script>'; } >> "$T"
cat >> "$T" <<'JS'
<script>
(function () {
  function put(v) { var e = document.getElementById('kw-pk2-ci') || document.createElement('pre'); e.id = 'kw-pk2-ci'; e.textContent = v; (document.body || document.documentElement).appendChild(e); }
  function run() {
    var bad = [];
    function ok(c, m) { if (!c) bad.push(m); }
    try {
      var K = window.KwPasskey, V = K.v2, H = K.hex, U = K.ub64, sha = K._t.sha, te = new TextEncoder();
      var key = 'a1'.repeat(32), key2 = 'b2'.repeat(32), from = 'acct-one', rp = 'example.com';
      var s1 = V.slotId(from, rp, 1), s2 = V.slotId(from, rp, 2);
      ok(s1.length === 160 && s2.length === 160, 'slot id length');
      ok(H(s1) === H(V.slotId(from, rp, 1)), 'slot id deterministic');
      ok(H(s1) !== H(s2) && H(s1) !== H(V.slotId(from, 'other.com', 1)) && H(s1) !== H(V.slotId('acct-two', rp, 1)), 'slot ids distinct');
      var o1 = V.open(from, rp, s2); ok(o1 && o1.t === 'slot' && o1.n === 2, 'open slot');
      ok(V.open('acct-two', rp, s2) === null && V.open(from, 'other.com', s2) === null, 'slot id bound to account and site');
      var uid = new Uint8Array([1, 2, 3, 250, 99]), t0 = 1765590000000;
      var n1 = V.seal(from, rp, { uid: uid, name: 'nabil@example.com', time: t0 });
      ok(n1.length === 160, 'name id length');
      var on = V.open(from, rp, n1);
      ok(on && on.t === 'name' && on.name === 'nabil@example.com' && H(on.uid) === H(uid) && on.time === t0, 'open name');
      var n2 = V.seal(from, rp, { uid: uid, name: 'nabil@example.com', time: t0 });
      ok(H(n1) !== H(n2), 'two name ids differ');
      var tm = n1.slice(); tm[40] ^= 1; ok(V.open(from, rp, tm) === null, 'tampered name id refused');
      ok(V.open('acct-two', rp, n1) === null && V.open(from, 'other.com', n1) === null, 'name id bound to account and site');
      var lng = V.open(from, rp, V.seal(from, rp, { uid: new Uint8Array(64), name: '\u00e9'.repeat(60), time: t0 }));
      ok(lng && lng.uid.length === 64 && lng.name.length > 0 && lng.name.length <= 27, 'long name cut at a character');
      var ws = { t: 'slot', n: 1 }, wn = { t: 'name', nonce: n1.slice(0, 16) };
      ok(H(V.pub(key, rp, ws).x) !== H(V.pub(key, rp, { t: 'slot', n: 2 }).x), 'slot keys differ');
      ok(H(V.pub(key, rp, wn).x) !== H(V.pub(key, rp, ws).x), 'name key differs from slot key');
      ok(H(V.pub(key, rp, ws).x) !== H(V.pub(key2, rp, ws).x), 'keys depend on the seed');
      [[ws, s1], [wn, n1]].forEach(function (c) {
        var mk = V.make({ key: key, rpId: rp, w: c[0], cred: c[1], uv: true });
        ok(H(U(mk.credId)) === H(c[1]), 'make returns the id');
        var ad = U(mk.authData); ok(ad[32] === 0x5d && ad[53] === 0 && ad[54] === 160, 'create flags + id length'); ok(H(ad.slice(37, 53)) === '00000000000000000000000000000000', 'aaguid all zeros (3.99.55, audit P3)');
        var q = { x: U(mk.x), y: U(mk.y) }, aad = new Uint8Array(37); aad.set(sha(te.encode(rp))); aad[32] = 0x1d;
        var cdh = sha(te.encode('challenge-' + c[0].t)), as = V.assert({ key: key, rpId: rp, w: c[0], cred: c[1], authData: aad, cdh: cdh });
        var msg = new Uint8Array(69); msg.set(aad); msg.set(cdh, 37);
        ok(K._t.verify(q, sha(msg), U(as.sig)), 'signature verifies (' + c[0].t + ')');
        ok(!K._t.verify(V.pub(key2, rp, c[0]), sha(msg), U(as.sig)), 'other seed does not verify (' + c[0].t + ')');
      });
      var p1 = V.prf(key, rp, ws, [sha(te.encode('salt'))]), p2 = V.prf(key, rp, { t: 'slot', n: 2 }, [sha(te.encode('salt'))]);
      ok(p1[0] && p1[0] !== p2[0], 'prf per passkey');
      var v1 = K.makeH({ key: key, rpId: rp, idx: 1 }); ok(U(v1.credId).length === 21 && K.idxOf(U(v1.credId)) === 1, 'v1 unchanged');
    } catch (e) { bad.push('ERR ' + (e && e.message)); }
    put('PK2:' + (bad.length ? 'FAIL ' + bad.join(' | ') : 'OK') + ':END');
  }
  run(); setInterval(run, 1500);
})();
</script>
JS
out=$(timeout 120 "$CH" --headless=new --no-sandbox --disable-gpu --virtual-time-budget=8000 \
  --user-data-dir="$(mktemp -d)" --dump-dom "file://$T" 2>/dev/null | grep -o 'PK2:[^<]*:END' | tail -1)
echo "got: $out"
if [ "$out" = "PK2:OK:END" ]; then echo "ok   passkeys v2: slot + name IDs, keys, signatures"; exit 0; fi
echo "::error file=web/index.html::passkey v2 check failed: $out"; exit 1
