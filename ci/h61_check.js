// Hwallet 1.9.61: no FLAG_SECURE / recents block in Hwallet (user's call); K keeps KwSecure.
const fs = require('fs');
const A = fs.readFileSync('hwallet/app/src/main/java/app/hwallet/HwActivity.kt', 'utf8');
const H = fs.readFileSync('hwallet/web/index.html', 'utf8');
const K = fs.readFileSync('app/src/main/java/app/kwallet/KwSecure.kt', 'utf8');
const bad = [];
function ok(c, m) { if (!c) bad.push(m); }
ok(!/FLAG_SECURE/.test(A), 'Hwallet sets no FLAG_SECURE');
ok(!/setRecentsScreenshotEnabled\(false\)/.test(A), 'Hwallet recents thumbnail on');
ok(/var APP_VERSION = '1\.9\.6[1-9]';/.test(H), 'Hwallet 1.9.61+');
ok(/\.chh-row \.chh-dots\+\.chh-dots\{margin-left:0\}/.test(H), 'sort button beside the dots (1.9.62)');
ok(/FLAG_SECURE/.test(K), 'K keeps FLAG_SECURE');
console.log((bad.length ? 'FAIL ' : 'ok   ') + 'h61: ' + (5 - bad.length) + '/5' + (bad.length ? ' ' + bad.join('; ') : ''));
if (bad.length) process.exit(1);
