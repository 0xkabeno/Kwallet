// v3.99.55 (audit W7, expected screen): what the signing sheet SHOWS for fixed inputs, from the page's own functions
// (esc, short, fmt, amtTok lifted from the sign sheet module of web/index.html). Unlimited approvals, odd decimals
// (0 / 6 / 18 / 30), huge and tiny amounts, unknown tokens, the chain's own coin, and hostile token / site names.
// GitHub Actions only.
'use strict';
const fs = require('fs');
const W = fs.readFileSync('web/index.html', 'utf8');
let bad = [], n = 0;
function ok(c, m, got) { n++; if (!c) bad.push(m + (got !== undefined ? ' (got ' + JSON.stringify(got) + ')' : '')); else console.log('ok   ' + m); }
/* the sign sheet module: from its amtTok back to the start of its own (function () { */
const at = W.indexOf('  function amtTok(v, a, native) {');
const modStart = W.lastIndexOf('\n(function () {', at), modEnd = W.indexOf('\n})();', at);
const M = W.slice(modStart, modEnd);
function line(sig) { const i = M.indexOf(sig); if (i < 0) throw new Error('not found in sign module: ' + sig); return M.slice(i, M.indexOf('\n', i)); }   // one-line functions (their regexes hold quotes)
function lift(sig) {
  const i = M.indexOf(sig); if (i < 0) throw new Error('not found in sign module: ' + sig);
  let k = M.indexOf('{', i), d = 0, q = null;
  for (; k < M.length; k++) {
    const c = M[k], c2 = M[k + 1];
    if (q) { if (c === '\\') { k++; continue; } if (c === q) q = null; continue; }
    if (c === '/' && c2 === '*') { k = M.indexOf('*/', k + 2) + 1; continue; }
    if (c === '/' && c2 === '/' && M[k - 1] !== '\\' && M[k - 1] !== ':') { k = M.indexOf('\n', k); continue; }
    if (c === '"' || c === "'" || c === '`') { q = c; continue; }
    if (c === '{') d++; else if (c === '}') { d--; if (d === 0) break; }
  }
  return M.slice(i, k + 1);
}
try {
  ok(at > 0 && modStart > 0 && modEnd > at, 'sign sheet module found');
  const src = [line('function esc(s) {'), line('function short(a) {'), lift('function fmt(raw, dec, max) {'), line('function tokOf(a) {'), lift('function amtTok(v, a, native) {')].join('\n');
  ok(/var MAXU = \(1n << 255n\);/.test(M), 'MAXU is 2^255 in the sign module');
  const f = new Function('DS', 'MAXU', src + '\nreturn { esc: esc, short: short, fmt: fmt, amtTok: amtTok };');
  const USDC = '0x' + 'a0'.repeat(20), NFT = '0x' + 'b1'.repeat(20), WETH = '0x' + 'c2'.repeat(20), BIG = '0x' + 'd3'.repeat(20), EVIL = '0x' + 'e4'.repeat(20), UNK = '0xabcdef0123456789abcdef0123456789abcdef01';
  const DS = { gdec: 18, gsym: 'ETH', R: { tokens: {} } };
  DS.R.tokens[USDC] = { s: 'USDC', d: 6 }; DS.R.tokens[NFT] = { s: 'NFT', d: 0 }; DS.R.tokens[WETH] = { s: 'WETH', d: 18 }; DS.R.tokens[BIG] = { s: 'BIG', d: 30 };
  DS.R.tokens[EVIL] = { s: '<img src=x onerror=alert(1)>', d: 6 };
  const S = f(DS, 1n << 255n);
  let g;
  g = S.amtTok((1n << 256n) - 1n, USDC); ok(g === '<b>Unlimited</b> USDC', 'max uint256 approve shows Unlimited USDC', g);
  g = S.amtTok(1n << 255n, USDC); ok(g === '<b>Unlimited</b> USDC', '2^255 shows Unlimited', g);
  g = S.amtTok((1n << 160n) - 1n, USDC); ok(g === '<b>Unlimited</b> USDC', 'Permit2 max uint160 shows Unlimited', g);
  g = S.amtTok((1n << 256n) - 1n, UNK); ok(g === '<b>Unlimited</b> tokens', 'unlimited on an unknown token says tokens', g);
  g = S.amtTok(1234567n, USDC); ok(g === '1.234567 USDC', '6 decimals', g);
  g = S.amtTok(1234567000000n, USDC); ok(g === '1,234,567 USDC', 'thousands separators', g);
  g = S.amtTok(42n, NFT); ok(g === '42 NFT', '0 decimals', g);
  g = S.amtTok(1500000000000000000n, WETH); ok(g === '1.5 WETH', '18 decimals', g);
  g = S.amtTok(10n ** 30n, BIG); ok(g === '1 BIG', '30 decimals', g);
  g = S.amtTok(1n, WETH); ok(g === '0.000000000000000001 WETH', 'one wei is never shown as 0', g);
  g = S.amtTok(123456789012345678901234567890n, WETH); ok(g === '123,456,789,012.3456789 WETH', 'huge amount keeps every whole digit', g);
  g = S.amtTok(1000n, UNK); ok(g === '1000 <small>raw units of 0xabcdef\u2026cdef01</small>', 'unknown token shows raw units and the contract', g);
  g = S.amtTok(2500000000000000000n, null, true); ok(g === '2.5 ETH', "chain's own coin", g);
  g = S.amtTok(1000000n, EVIL); ok(g === '1 &lt;img src=x onerror=alert(1)&gt;', 'hostile token symbol is escaped', g);
  ok(S.esc('"><script>') === '&quot;&gt;&lt;script&gt;', 'esc escapes quotes and tags');
  ok(W.includes("esc(DS.site) + ' could spend all your '"), 'site name in the unlimited warning is escaped');
} catch (e) { bad.push('exception: ' + (e && e.stack || e)); }
console.log(n + ' checks, ' + bad.length + ' failed');
if (bad.length) { console.log('::error::expected screen check failed: ' + bad.join(' | ')); process.exit(1); }
