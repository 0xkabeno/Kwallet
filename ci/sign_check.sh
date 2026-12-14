#!/usr/bin/env bash
# v3.99.55 (audit W7): signing fixtures, headless Chrome, with the page's own signing code (ethers + KwChains). Fixed inputs,
# fixed expected bytes from published test vectors, plus round-trips for the cases the audit lists:
#  - EVM legacy EIP-155 (the spec's own example, exact signed bytes)
#  - EVM EIP-1559: signed bytes parse back to the same chain ID, recipient, amount, fee caps, and recover the signer
#  - wrong chain ID: a tx signed for chain 1 does not verify as chain 137
#  - huge numbers (value 2^255, max uint256 approve) survive signing unchanged; odd token decimals (0, 6, 18, 30) format right
#  - unlimited approve() and an unknown call keep their calldata byte for byte
#  - Ed25519 (Solana, NEAR, Sui, TON keys): RFC 8032 vectors 1-3, exact signatures and public keys
set -u
CH=$(command -v google-chrome || command -v chromium || command -v chromium-browser)
[ -n "$CH" ] || { echo "::error::no Chrome on this runner, signing check cannot run"; exit 1; }
D=$(mktemp -d); T="$D/sign.html"
cp web/index.html "$T"
cat >> "$T" <<'JS'
<script>
(function () {
  function put(v) { var e = document.getElementById('kw-sign-ci') || document.createElement('pre'); e.id = 'kw-sign-ci'; e.textContent = v; (document.body || document.documentElement).appendChild(e); }
  var started = false;
  async function run() {
    if (started) return; if (typeof ethers === 'undefined' || !window.KwChains || !KwChains.util || !KwChains.util.edSign) return; started = true;
    var bad = [], n = 0;
    function ok(c, m) { n++; if (!c) bad.push(m); }
    try {
      var E = ethers, H = function (u) { return E.hexlify(u).slice(2); };
      /* EIP-155 example (eips.ethereum.org/EIPS/eip-155) */
      var w = new E.Wallet('0x' + '46'.repeat(32));
      var raw = await w.signTransaction({ type: 0, nonce: 9, gasPrice: 20000000000n, gasLimit: 21000n, to: '0x' + '35'.repeat(20), value: 1000000000000000000n, data: '0x', chainId: 1 });
      ok(raw === '0xf86c098504a817c800825208943535353535353535353535353535353535353535880de0b6b3a76400008025a028ef61340bd939bc2195fe537567866003e1a15d3c71ff63e1590620aa636276a067cbe9d8997f761aecb703304b3800ccf555c9f3dc64214b297fb1966a3b6d83', 'EIP-155 legacy signed bytes');
      /* EIP-1559 round trip */
      var to = '0x' + 'ab'.repeat(20), t2 = { type: 2, chainId: 1, nonce: 7, maxFeePerGas: 30000000000n, maxPriorityFeePerGas: 1500000000n, gasLimit: 60000n, to: E.getAddress(to), value: 123456789n, data: '0x' };
      var r2 = await w.signTransaction(t2), p2 = E.Transaction.from(r2);
      ok(p2.type === 2 && p2.chainId === 1n && p2.to === E.getAddress(to) && p2.value === 123456789n && p2.maxFeePerGas === 30000000000n && p2.maxPriorityFeePerGas === 1500000000n && p2.gasLimit === 60000n && p2.nonce === 7, 'EIP-1559 fields round-trip');
      ok(p2.from === w.address, 'EIP-1559 recovers the signer');
      ok(r2 === await w.signTransaction(t2), 'EIP-1559 deterministic (RFC 6979)');
      /* wrong chain ID */
      var u = E.Transaction.from(r2); var h137 = E.Transaction.from(Object.assign({}, t2, { chainId: 137 })).unsignedHash;
      var rec = E.recoverAddress(h137, u.signature); ok(rec !== w.address, 'signature for chain 1 is not valid for chain 137');
      /* huge numbers + unlimited approve + unknown call */
      var max = (1n << 256n) - 1n, big = 1n << 255n;
      var appr = new E.Interface(['function approve(address,uint256)']).encodeFunctionData('approve', [E.getAddress(to), max]);
      var r3 = await w.signTransaction(Object.assign({}, t2, { value: big, data: appr })), p3 = E.Transaction.from(r3);
      ok(p3.value === big, 'value 2^255 unchanged');
      ok(p3.data === appr && BigInt('0x' + appr.slice(-64)) === max, 'unlimited approve calldata unchanged');
      var unk = '0xdeadbeef' + '00'.repeat(31) + '01';
      ok(E.Transaction.from(await w.signTransaction(Object.assign({}, t2, { data: unk }))).data === unk, 'unknown call calldata unchanged');
      /* odd token decimals */
      var f0 = E.formatUnits(7n, 0), f6 = E.formatUnits(1234567n, 6), f18 = E.formatUnits(10n ** 18n, 18), f30 = E.formatUnits(10n ** 30n + 5n, 30);
      ok(f0 === '7' || f0 === '7.0', 'token decimals 0 (' + f0 + ')');
      ok(f6 === '1.234567', 'token decimals 6 (' + f6 + ')');
      ok(f18 === '1' || f18 === '1.0', 'token decimals 18 (' + f18 + ')');
      ok(f30 === '1.000000000000000000000000000005', 'token decimals 30 (' + f30 + ')');
      ok(E.parseUnits(f0, 0) === 7n && E.parseUnits(f6, 6) === 1234567n && E.parseUnits(f18, 18) === 10n ** 18n, 'decimals round trip');
      ok(E.parseUnits('1.000000000000000000000000000005', 30) === 10n ** 30n + 5n, 'parse 30 decimals');
      /* personal_sign: recovers the signer, and differs per message */
      var m1 = await w.signMessage('Kwallet'), m2 = await w.signMessage('Kwallet!');
      ok(E.verifyMessage('Kwallet', m1) === w.address && m1 !== m2 && E.verifyMessage('Kwallet', m2) !== w.address, 'personal_sign');
      /* Ed25519, RFC 8032 section 7.1 */
      var U = KwChains.util, ux = function (h) { return E.getBytes('0x' + h); };
      [['9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60', 'd75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a', '', 'e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b'],
       ['4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb', '3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c', '72', '92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00'],
       ['c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b4458f7', 'fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025', 'af82', '6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a']
      ].forEach(function (v, i) {
        var s = U.edSign(ux(v[0]), ux(v[2]));
        ok(H(s.pub) === v[1], 'ed25519 vector ' + (i + 1) + ' public key');
        ok(H(s.sig) === v[3], 'ed25519 vector ' + (i + 1) + ' signature');
        ok(H(U.edPub(ux(v[0]))) === v[1], 'ed25519 vector ' + (i + 1) + ' edPub');
      });
    } catch (e) { bad.push('ERR ' + (e && e.message)); }
    put('SIGN:' + (bad.length ? 'FAIL ' + bad.join(' | ') : 'OK ' + n) + ':END');
  }
  setInterval(run, 500);
})();
</script>
JS
out=$(timeout 150 "$CH" --headless=new --no-sandbox --disable-gpu --virtual-time-budget=15000 \
  --user-data-dir="$(mktemp -d)" --dump-dom "file://$T" 2>/dev/null | grep -o 'SIGN:[^<]*:END' | tail -1)
echo "got: $out"
case "$out" in "SIGN:OK "*":END") echo "ok   signing fixtures (EVM legacy + 1559, wrong chain, huge numbers, decimals, Ed25519 RFC 8032)"; exit 0 ;; esac
echo "::error file=web/index.html::signing check failed: $out"; exit 1
