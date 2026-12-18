// Hwallet 1.9.60: chain switches per seed AND address, the home sort button, script errors in the crash log.
// The chain-switch and sort functions are lifted from the page and run.
'use strict';
const fs = require('fs');
const H = fs.readFileSync('hwallet/web/index.html', 'utf8'), A = fs.readFileSync('hwallet/app/src/main/java/app/hwallet/HwActivity.kt', 'utf8');
let bad = [], n = 0; function ok(c, m) { n++; if (!c) bad.push(m); }
function cut(name) { const i = H.indexOf('\n  function ' + name + '('); if (i < 0) throw new Error('missing ' + name); let d = 0, j = H.indexOf('{', i); for (; j < H.length; j++) { if (H[j] === '{') d++; else if (H[j] === '}' && --d === 0) break; } return H.slice(i, j + 1); }
/* chain switches: run chOffSave / chOffLoad / chOffDrop with a fake store */
const store = {};
const env = new Function('store', `
  var CHOFF = {}, CHOFF_G = { sol: true }, WID = '', W = [];
  function jget(k, d) { return k in store ? JSON.parse(store[k]) : d; }
  function jset(k, v) { store[k] = JSON.stringify(v); }
  function curW() { for (var i = 0; i < W.length; i++) if (W[i].id === WID) return W[i]; return null; }
  function chainOfKey() { return ''; } function chainView(a) { return a; } function chainsFilter() {}
  var EVMID = {}, EVM = [], NCFG = null;
  ${cut('wk')} ${cut('chOffMap')} ${cut('chOffSave')} ${cut('chOffDrop')} ${cut('chOffLoad')}
  return { set: function (w, id) { W = w; WID = id; }, CHOFF: CHOFF, save: chOffSave, load: chOffLoad, drop: chOffDrop, map: chOffMap, wk: wk };`);
const t = env(store);
const s1 = { id: 'S1', ai: '0', b0: '0', X: { 0: {}, 1: {} }, A: {} }, s2 = { id: 'S2', A: {} };
t.set([s1, s2], 'S1'); t.load(s1); ok(!t.CHOFF.sol, 'a new seed starts all on (never the old app-wide switches)');
t.CHOFF.btc = true; t.save(); ok(JSON.stringify(t.map()['S1']) === '{"btc":true}', 'address 0 saved under the seed id');
s1.ai = '1'; t.load(s1); ok(t.wk(s1) === 'S1~1' && t.CHOFF.btc === true, 'address 1 with no entry takes its seed\u2019s switches once');
delete t.CHOFF.btc; t.CHOFF.eth = true; t.save(); ok(JSON.stringify(t.map()['S1~1']) === '{"eth":true}', 'address 1 saved on its own');
s1.ai = '0'; t.load(s1); ok(t.CHOFF.btc === true && !t.CHOFF.eth, 'address 0 keeps its own switches');
t.set([s1, s2], 'S2'); t.load(s2); ok(!t.CHOFF.btc && !t.CHOFF.eth, 'another seed is untouched');
const m = t.map(); t.drop(m, 'S1'); ok(!('S1' in m) && !('S1~1' in m), 'removing a seed drops every address entry');
/* sort */
const srt = new Function(`
  var MODE = 'val'; function hsortMode() { return MODE; } function usdOf(r) { return r.u; } function pct(cg) { return { a: 5, b: -2 }[cg]; } function coinName(ch) { return ch.toUpperCase(); }
  ${cut('hsortName')} ${cut('hsortRows')}
  return function (mode, L) { MODE = mode; return hsortRows(L); };`)();
const L = [{ ch: 'xmr', r: { gas: 1, u: 2 } }, { ch: 'btc', r: { gas: 1, u: 9, cg: 'b' } }, { ch: 'ada', r: { gas: 1, u: 2, cg: 'a' } }];
const ids = (x) => x.map((y) => y.ch).join(',');
ok(ids(srt('def', L)) === 'xmr,btc,ada', 'default keeps the order');
ok(ids(srt('val', L)) === 'btc,xmr,ada', 'value: highest first, ties stable');
ok(ids(srt('name', L)) === 'ada,btc,xmr', 'name: A to Z');
ok(ids(srt('chg', L)) === 'ada,btc,xmr', '24h change: gainers first, no price last');
ok(H.includes("hsortBtn() + tcDots()") && H.includes("if (a === 'hsort') { hsortMenu(); return; }"), 'sort button beside the menu on the Chains header');
ok(H.includes("var m = hsortMap(); m[wk()] = b.getAttribute('data-hs')"), 'sort saved per seed + address');
/* script errors */
ok(H.includes("window.addEventListener('unhandledrejection'") && H.includes('HwNative.jsError(String(t).slice(0, 4000))'), 'script errors sent to the crash log');
ok(A.includes('fun jsError(msg: String?)') && A.includes('HwApp.write(this@HwActivity, "note: script error", m)'), 'native keeps them as notes');
ok(/var APP_VERSION = '1\.9\.6\d';/.test(H), 'Hwallet 1.9.60+');
bad.forEach((b) => console.log('FAIL ' + b));
console.log((bad.length ? 'FAIL ' : 'ok   ') + 'h60: ' + (n - bad.length) + '/' + n);
process.exit(bad.length ? 1 : 0);
