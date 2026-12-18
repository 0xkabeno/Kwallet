// Hwallet 1.9.61: no FLAG_SECURE / recents block in Hwallet (user's call); K keeps KwSecure.
const fs = require('fs');
const A = fs.readFileSync('hwallet/app/src/main/java/app/hwallet/HwActivity.kt', 'utf8');
const H = fs.readFileSync('hwallet/web/index.html', 'utf8');
const K = fs.readFileSync('app/src/main/java/app/kwallet/KwSecure.kt', 'utf8');
const bad = [];
function ok(c, m) { if (!c) bad.push(m); }
ok(!/FLAG_SECURE/.test(A), 'Hwallet sets no FLAG_SECURE');
ok(!/setRecentsScreenshotEnabled\(false\)/.test(A), 'Hwallet recents thumbnail on');
ok(/var APP_VERSION = '1\.9\.61';/.test(H), 'Hwallet 1.9.61');
ok(/FLAG_SECURE/.test(K), 'K keeps FLAG_SECURE');
console.log((bad.length ? 'FAIL ' : 'ok   ') + 'h61: ' + (4 - bad.length) + '/4' + (bad.length ? ' ' + bad.join('; ') : ''));
if (bad.length) process.exit(1);
