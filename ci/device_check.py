#!/usr/bin/env python3
"""Kwallet + Hwallet emulator check (Push 3 P0).

Drives the real apps on an Android emulator: real taps / typing / swipes go through `adb shell input`, and the
WebViews are inspected (and, only where a tap cannot be aimed, poked) over Chrome DevTools, which the debug builds
and the -PkwE2E=true release builds enable (BuildConfig.E2E). Nothing here needs secrets or a seed.

Every step writes a screenshot + a logcat slice into OUT and a line into OUT/results.json. A failing step is a
finding, not a crash: the script only exits non-zero when the harness itself cannot run (no device, no APK).

usage: device_check.py <out_dir> <label>      (env ADB=adb)
"""
import json, os, re, subprocess, sys, time, urllib.request

OUT = sys.argv[1] if len(sys.argv) > 1 else 'device-out'
LABEL = sys.argv[2] if len(sys.argv) > 2 else 'debug'
ADB = os.environ.get('ADB', 'adb')
H, K = 'app.hwallet', 'app.kwallet'
WATCH_ETH = '0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96045'  # a well-known public address (watch only)
os.makedirs(OUT, exist_ok=True)
R = {'label': LABEL, 'steps': []}
T0 = time.time()
SEQ = [0]


def log(*a):
    print('[%6.1fs]' % (time.time() - T0), *a, flush=True)


def sh(cmd, timeout=60, check=False):
    p = subprocess.run(cmd, shell=True, capture_output=True, text=True, timeout=timeout)
    if check and p.returncode:
        raise RuntimeError('%s -> %s %s' % (cmd, p.returncode, p.stderr[-400:]))
    return p.stdout


def adb(args, timeout=60):
    return sh('%s %s' % (ADB, args), timeout)


def shot(name):
    SEQ[0] += 1
    fn = '%02d_%s.png' % (SEQ[0], name)
    try:
        data = subprocess.run([ADB, 'exec-out', 'screencap', '-p'], capture_output=True, timeout=30).stdout
    except subprocess.TimeoutExpired:
        data = b''
    with open(os.path.join(OUT, fn), 'wb') as f:
        f.write(data)
    if not data:
        log('screencap empty for', fn, 'device alive:', alive())
    return fn


def alive():
    try:
        return subprocess.run([ADB, 'shell', 'echo', 'ok'], capture_output=True, text=True, timeout=15).stdout.strip() == 'ok'
    except Exception:
        return False


MARK = ['']


def mark():
    """Guest clock now; the next logcat slice starts here (no `logcat -c`: clearing ended the -b all stream on API 34)."""
    MARK[0] = adb('shell date +%m-%d_%H:%M:%S.000', 15).strip().replace('_', ' ')


STREAM = os.path.join(os.path.dirname(os.path.abspath(OUT)), 'logcat_stream_all.txt')


def logcat(name):
    """Slice of the `logcat -b all` stream (device_check.sh) since the previous slice, by guest timestamp."""
    fn = 'logcat_%02d_%s.txt' % (SEQ[0], name)
    try:
        since = MARK[0] if re.match(r'\d\d-\d\d \d\d:', MARK[0]) else ''
        mark()
        if os.path.exists(STREAM):
            with open(STREAM, errors='replace') as f:
                lines = [l for l in f if len(l) > 18 and l[2] == '-' and (not since or l[:18] >= since[:18])]
            open(os.path.join(OUT, fn), 'w').writelines(lines[-20000:])
        else:
            open(os.path.join(OUT, fn), 'w').write(adb('logcat -d -v threadtime -t 4000', 45))
    except Exception as e:
        open(os.path.join(OUT, fn), 'w').write('logcat failed: %r (device alive: %s)' % (e, alive()))
    return fn


def step(name, ok, **info):
    if not alive():
        info['device_lost'] = True
    info.update(step=name, ok=bool(ok), t=round(time.time() - T0, 1))
    R['steps'].append(info)
    json.dump(R, open(os.path.join(OUT, 'results.json'), 'w'), indent=1)
    if info.get('device_lost'):
        R['harness_error'] = 'emulator stopped responding during ' + name
        json.dump(R, open(os.path.join(OUT, 'results.json'), 'w'), indent=1)
        raise SystemExit(3)
    log('STEP', name, 'OK' if ok else 'FAIL', json.dumps({k: v for k, v in info.items() if k not in ('step', 'ok')})[:600])
    json.dump(R, open(os.path.join(OUT, 'results.json'), 'w'), indent=1)


# ---------------- DevTools ----------------
class Page:
    def __init__(self, ws_url):
        import websocket  # pip install websocket-client
        self.ws = websocket.create_connection(ws_url, timeout=20, suppress_origin=True)
        self.n = 0

    def ev(self, expr, timeout=20):
        self.n += 1
        self.ws.send(json.dumps({'id': self.n, 'method': 'Runtime.evaluate',
                                 'params': {'expression': expr, 'returnByValue': True, 'awaitPromise': True}}))
        end = time.time() + timeout
        while time.time() < end:
            m = json.loads(self.ws.recv())
            if m.get('id') == self.n:
                r = m.get('result', {})
                if 'exceptionDetails' in r:
                    return {'__err': r['exceptionDetails'].get('text', '') + ' ' + str(r['exceptionDetails'].get('exception', {}).get('description', ''))[:300]}
                return r.get('result', {}).get('value')
        return {'__err': 'timeout'}

    def close(self):
        try: self.ws.close()
        except Exception: pass


PORT = {H: 9222, K: 9223}


def devtools_pages(pkg, wait=20):
    """All DevTools targets of pkg's process (the Hwallet page + one per open Browser tab)."""
    end = time.time() + wait
    while time.time() < end:
        pid = adb('shell pidof %s' % pkg).strip().split(' ')[0]
        if pid:
            if 'webview_devtools_remote_%s' % pid in adb('shell cat /proc/net/unix'):
                adb('forward tcp:%d localabstract:webview_devtools_remote_%s' % (PORT[pkg], pid))
                try:
                    return json.load(urllib.request.urlopen('http://127.0.0.1:%d/json' % PORT[pkg], timeout=10))
                except Exception as e:
                    log('devtools list failed', e)
        time.sleep(1)
    return []


def main_page(pkg, wait=25):
    end = time.time() + wait
    while time.time() < end:
        for p in devtools_pages(pkg, 5):
            u = p.get('url', '')
            if p.get('type') == 'page' and 'appassets.androidplatform.net' in u:
                return Page(p['webSocketDebuggerUrl']), p
        time.sleep(1)
    return None, None


SCREEN = {}


def screen_geo(pg):
    m = re.search(r'(\d+)x(\d+)', adb('shell wm size').split('Override')[-1])
    SCREEN['w'], SCREEN['h'] = int(m.group(1)), int(m.group(2))
    g = pg.ev('({dpr: devicePixelRatio, iw: innerWidth, ih: innerHeight})') or {}
    SCREEN.update(g)
    # the Hwallet page is edge to edge: css px * dpr = screen px from the top-left corner
    SCREEN['ox'] = 0
    SCREEN['oy'] = max(0, SCREEN['h'] - round(g.get('ih', 0) * g.get('dpr', 1))) if g.get('ih', 0) * g.get('dpr', 1) < SCREEN['h'] - 4 else 0
    return SCREEN


def rect(pg, sel):
    return pg.ev("(function(){var e=document.querySelector(%s); if(!e) return null; var r=e.getBoundingClientRect(); "
                 "return {x:r.left+r.width/2, y:r.top+r.height/2, w:r.width, h:r.height}})()" % json.dumps(sel))


SYSDLG = []


def clear_sysdlg():
    """A system window over Hwallet (e.g. "Let app always run in background?", which Hwallet asks a few seconds after the
    first Home) eats taps: record it as a finding and dismiss it with Back, like a user who says no."""
    seen = None
    for i in range(3):
        d = adb('shell dumpsys window', 30)
        foc = re.findall(r'mCurrentFocus=Window\{[0-9a-f]+ u\d+ ([^}\s]+)\}', d)
        if foc and not foc[-1].startswith(H) and not foc[-1].startswith(K):
            seen = seen or foc[-1]; adb('shell input keyevent 4'); time.sleep(1.2)
        else:
            break
    if seen:
        SYSDLG.append(seen); R['system_dialogs'] = SYSDLG; log('dismissed system window', seen)
    return seen


def tap(pg, sel):
    clear_sysdlg()
    pg.ev("(function(){var e=document.querySelector(%s); if(e&&e.scrollIntoView){var r=e.getBoundingClientRect(); if(r.top<0||r.bottom>innerHeight) e.scrollIntoView({block:'center'});} return 1})()" % json.dumps(sel))
    time.sleep(0.3)
    r = rect(pg, sel)
    if not r or not r['w']:
        return None
    x = round(SCREEN['ox'] + r['x'] * SCREEN['dpr']); y = round(SCREEN['oy'] + r['y'] * SCREEN['dpr'])
    adb('shell input tap %d %d' % (x, y))
    return [x, y]


def app_text(pg, n=260):
    t = pg.ev("(document.getElementById('app')||document.body).innerText") or ''
    return re.sub(r'\s+', ' ', t if isinstance(t, str) else str(t))[:n]


def toast(pg):
    return pg.ev("(function(){var t=document.getElementById('toast'); return t ? t.textContent : ''})()")


def launch_w(pkg):
    comp = adb("shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER %s" % pkg).strip().splitlines()[-1]
    skip = os.environ.get('SKIP', '').strip()
    out = adb('shell am start -W -n %s%s' % (comp, (' -e kw_e2e_skip ' + skip) if skip else ''), 60)
    tt = re.search(r'TotalTime: (\d+)', out)
    return comp, (int(tt.group(1)) if tt else None), out.strip()[-300:]


# ---------------- Browser (P1) ----------------
def tab_targets():
    return [p for p in devtools_pages(H, 3) if p.get('type') == 'page' and 'appassets.androidplatform.net' not in p.get('url', '')]


def page_info(t):
    """readyState + visible text of a Browser tab page over DevTools (proves the native WebView loaded and is laid out)"""
    try:
        gp = Page(t['webSocketDebuggerUrl'])
        i = gp.ev("({state: document.readyState, title: document.title, url: location.href, len: document.body ? document.body.innerText.length : 0, "
                  "w: innerWidth, h: innerHeight, vis: document.visibilityState, eth: !!(window.ethereum && ethereum.isHwallet), "
                  "sol: !!(window.solana && solana.isHwallet), trx: !!(window.tronWeb && tronWeb.isHwallet)})", 10) or {}
        gp.close(); return i
    except Exception as e:
        return {'__err': repr(e)[:200]}


def address(pg, text):
    """a real tap on the address bar + adb typing + Enter, like a user (falls back to a JS submit if the focus missed)"""
    xy = tap(pg, '#br-in'); time.sleep(1.0)
    if pg.ev("document.activeElement && document.activeElement.id") == 'br-in':
        pg.ev("(function(){var i=document.getElementById('br-in'); i.value=''; return 1})()")
        adb("shell input text %s" % json.dumps(text).replace('&', '\\&')); time.sleep(0.5)
        val = pg.ev("document.getElementById('br-in') && document.getElementById('br-in').value")
        adb('shell input keyevent 66'); return 'adb-input %r' % val
    pg.ev("(function(){var i=document.getElementById('br-in'); i.focus(); i.value=%s; var f=document.getElementById('br-f'); if(f.requestSubmit) f.requestSubmit(); else f.dispatchEvent(new Event('submit',{cancelable:true,bubbles:true})); return 1})()" % json.dumps(text))
    return 'js-submit (tap at %r missed the focus)' % (xy,)


def load_site(pg, name, text, match, limit=10.0, wait=40):
    """type a site, time it until its page is complete with visible text, screenshot it; ok = loaded within `limit` s"""
    clear_sysdlg()
    how = address(pg, text); t0 = time.time(); found, info, t_ok = None, {}, None
    while time.time() - t0 < wait:
        for t in tab_targets():
            if match in t.get('url', ''):
                found = t; info = page_info(t)
                if match in str(info.get('url', '')) and info.get('state') in ('interactive', 'complete') and info.get('len', 0) > 40 and info.get('h', 0) > 100:
                    t_ok = round(time.time() - t0, 1)
                break
        if t_ok:
            break
        time.sleep(0.5)
    for i in range(10):  # let it finish and paint, then look
        if found and info.get('state') == 'complete': break
        time.sleep(0.5)
        if found: info = page_info(found) or info
    time.sleep(1.5)
    bar = pg.ev("(function(){var p=document.getElementById('br-pr'); var t=hwBrowser.state(); var a=t.tabs.filter(function(x){return x.id===t.act})[0]; "
                "return {progress_on: !!(p && p.classList.contains('on')), width: p && p.firstChild && (p.firstChild.style.transform || p.firstChild.style.width), tab: a && a.url, title: a && a.title, ph: !!document.querySelector('.br-ph')}})()")
    f = shot('h_browser_' + name)
    step('h_browser_' + name, bool(t_ok) and t_ok <= limit, load_s=t_ok, limit_s=limit, typed=how, page=info, bar=bar,
         targets=[t.get('url', '')[:100] for t in tab_targets()], toast=toast(pg), shot=f, logcat=logcat('h_browser_' + name))
    return found, info


def deep_text_js():
    return ("(function(){var o=[];function w(n){if(!n)return;if(n.shadowRoot)w(n.shadowRoot);for(var c=n.firstChild;c;c=c.nextSibling){if(c.nodeType===3)o.push(c.data);else w(c);}}"
            "w(document.body);return o.join(' ').replace(/\\s+/g,' ').slice(0,4000)})()")


def browser(pg):
    # Browser tab: real tap; afterwards no focus ring on the tab button (#B2)
    xy = tap(pg, '[data-tab="browser"]'); time.sleep(2)
    on_br = pg.ev("!!document.getElementById('br-host')")
    how = 'tap'
    if not on_br:
        how = 'js-click (tap missed)'; pg.ev("document.querySelector('[data-tab=\"browser\"]').click()"); time.sleep(2)
        on_br = pg.ev("!!document.getElementById('br-host')")
    ring = pg.ev("(function(){var b=document.activeElement; if(!b||b===document.body) return 'none'; var s=getComputedStyle(b); return s.outlineStyle+' '+s.outlineWidth+' '+s.outlineColor})()")
    icons = pg.ev("(function(){var im=[].slice.call(document.querySelectorAll('.br-start .br-tile img')); return {n: im.length, loaded: im.filter(function(i){return i.complete&&i.naturalWidth>0}).length, letters: document.querySelectorAll('.br-start .br-tile .lt').length}})()") or {}
    f = shot('h_browser_tab')
    step('h_browser_tab', on_br and icons.get('n', 0) >= 16 and icons.get('loaded') == icons.get('n') and (ring == 'none' or ring.startswith('none') or ' 0px' in ring),
         how=how, tap=xy, focus_ring=ring, start_icons=icons, text=app_text(pg), shot=f, logcat=logcat('h_browser_tab'))
    if not on_br:
        return
    R['webview_features'] = pg.ev("(function(){try{return JSON.parse(HwNative.brFeatures())}catch(e){return String(e)}})()")
    log('webview features', R['webview_features'])
    # three real sites, each must show content within 10 s
    load_site(pg, 'google', 'google.com', 'google.')
    gi = None
    for i in range(16):  # the site icon HwBrowser fetches for a non-bundled site (manifest > apple-touch-icon > favicon)
        gi = pg.ev("(function(){try{var d=HwNative.brIcon('google.com');return d?d.length:0}catch(e){return -1}})()")
        if gi and gi > 0: break
        time.sleep(0.5)
    step('h_browser_site_icon', bool(gi and gi > 100), google_icon_data_len=gi)
    load_site(pg, 'uniswap', 'uniswap.org', 'uniswap.org')
    load_site(pg, 'jupiter', 'jup.ag', 'jup.ag')
    # Android Back = page back (jup.ag -> uniswap.org) while the page has history
    clear_sysdlg(); adb('shell input keyevent 4'); time.sleep(4)
    cur = pg.ev("(function(){var t=hwBrowser.state(); var a=t.tabs.filter(function(x){return x.id===t.act})[0]; return a && a.url})()") or ''
    f = shot('h_browser_back')
    step('h_browser_back', 'uniswap' in cur, tab_url=cur, still_in_h=pg.ev("!!document.getElementById('br-host')"), shot=f, logcat=logcat('h_browser_back'))
    # start page with Most visited (tap the address bar), then History
    tap(pg, '#br-in'); time.sleep(1.5)
    mv = pg.ev("(function(){var t=[].slice.call(document.querySelectorAll('.br-mv .br-tile')); return t.map(function(x){return x.getAttribute('data-go')})})()") or []
    f = shot('h_browser_most_visited')
    step('h_browser_most_visited', isinstance(mv, list) and len(mv) >= 3, tiles=mv, shot=f)
    adb('shell input keyevent 4'); time.sleep(0.8)  # keyboard down
    if not rect(pg, '[data-br="hist"]'):
        pg.ev("(function(){var i=document.getElementById('br-in'); if(i) i.focus(); return 1})()"); time.sleep(0.8)
    tap(pg, '[data-br="hist"]'); time.sleep(1.5)
    rows = pg.ev("[].slice.call(document.querySelectorAll('.br-hr')).map(function(r){return r.getAttribute('data-hgo')})") or []
    f = shot('h_browser_history')
    step('h_browser_history', isinstance(rows, list) and len(rows) >= 3, rows=rows[:8], shot=f)
    adb('shell input keyevent 4'); time.sleep(1.2)
    # injected wallet providers in a real dApp: Reown AppKit lab (multichain); connect starts in H without signing anything
    found, info = load_site(pg, 'appkit', 'https://appkit-lab.reown.com/appkit?name=multichain-all', 'reown.com', limit=25.0, wait=45)
    detail = {'providers': {k: info.get(k) for k in ('eth', 'sol', 'trx')}}
    if found:
        try:
            gp = Page(found['webSocketDebuggerUrl'])
            detail['eip6963'] = gp.ev("new Promise(function(r){var g=[];window.addEventListener('eip6963:announceProvider',function(e){g.push(e.detail.info.name)});window.dispatchEvent(new Event('eip6963:requestProvider'));setTimeout(function(){r(g)},400)})", 5)
            gp.ev("(function(){var b=document.querySelector('appkit-button,w3m-button'); if(!b) return 0; var x=b.shadowRoot&&b.shadowRoot.querySelector('button,wui-connect-button,appkit-connect-button'); (x||b).click(); return 1})()", 5)
            time.sleep(4)
            txt = gp.ev(deep_text_js(), 10) or ''
            detail['modal_lists_hwallet'] = 'Hwallet' in txt if isinstance(txt, str) else None
            fm = shot('h_browser_appkit_modal')
            # ask for accounts the way AppKit's injected connector does; H shows its connect sheet over the page
            gp.ev("window.__hwAcc=null; window.ethereum.request({method:'eth_requestAccounts'}).then(function(a){window.__hwAcc=a},function(e){window.__hwAcc='err '+e.code}); 1", 5)
            sheet = None
            for i in range(20):
                sheet = pg.ev("!!document.querySelector('.hp-sheet #hp-ok')")
                if sheet: break
                time.sleep(0.5)
            time.sleep(1.5)
            # P2a: the unified connect popup sits at the bottom with the dim behind it (WebView 83 too: no `inset`)
            vis = pg.ev("(function(){var r=document.querySelector('.hp-sheet');if(!r)return null;var b=r.getBoundingClientRect(),d=document.querySelector('.hp-dim');"
                        "return {top:Math.round(b.top),h:Math.round(b.height),gap_bottom:Math.round(innerHeight-b.bottom),dim:d?+getComputedStyle(d).opacity:null,text:r.innerText.replace(/\\s+/g,' ').slice(0,300)}})()")
            fs = shot('h_browser_appkit_connect_sheet')
            detail['sheet_rect'] = vis
            detail['sheet_at_bottom_dimmed'] = bool(vis and vis.get('top', 0) > 40 and abs(vis.get('gap_bottom', 99)) <= 2 and (vis.get('dim') or 0) > 0.3)
            if sheet:
                tap(pg, '.hp-sheet #hp-ok'); time.sleep(3)
            acc = gp.ev("window.__hwAcc", 5)
            fa = shot('h_browser_appkit_connected')
            gp.close()
            detail.update(connect_sheet=sheet, accounts=acc, shots=[fm, fs, fa])
        except Exception as e:
            detail['__err'] = repr(e)[:300]
    ok = bool(info.get('eth')) and bool(detail.get('connect_sheet')) and isinstance(detail.get('accounts'), list) and WATCH_ETH.lower() in [str(a).lower() for a in detail.get('accounts') or []] and detail.get('sheet_at_bottom_dimmed')
    step('h_browser_dapp_connect', ok, **detail)
    if found and ok:
        k_sign_sheet(pg, found)
    # leave the Browser in a clean state for the next flows
    pg.ev("(function(){var t=hwBrowser.state(); return t.tabs.length})()")


def k_targets():
    """wave A (P2a e): Kwallet's DevTools targets. Every Kwallet pid (ps, then pidof) whose
    localabstract:webview_devtools_remote_<pid> socket exists is forwarded and listed; R['k_dbg'] keeps what was seen."""
    pids = []
    for l in adb('shell ps -A -o PID,NAME').splitlines():
        p = l.split()
        if len(p) >= 2 and p[-1] == K and p[0].isdigit(): pids.append(p[0])
    if not pids: pids = [x for x in adb('shell pidof %s' % K).split() if x.isdigit()]
    socks = adb('shell cat /proc/net/unix')
    out, seen = [], {'pids': pids, 'socks': re.findall(r'webview_devtools_remote_\d+', socks)[-6:]}
    for pid in pids:
        name = 'webview_devtools_remote_%s' % pid
        if name not in socks: continue
        adb('forward tcp:%d localabstract:%s' % (PORT[K], name))
        try:
            lst = json.load(urllib.request.urlopen('http://127.0.0.1:%d/json' % PORT[K], timeout=6))
            out += lst; seen.setdefault('targets', []).extend([(t.get('type'), t.get('url', '')[-40:]) for t in lst])
        except Exception as e:
            seen['err'] = repr(e)[:120]
    R['k_dbg'] = seen
    return out


def k_page(wait=20, back_after=8.0):
    """Kwallet's sign sheet (index.html#sign) over DevTools: the #sign target whose sheet has its Cancel button (a warm
    pre-loaded sign page with no request is skipped). Not found after back_after seconds: one KEYCODE_BACK (= Cancel in
    the sheet) so the following steps are not blocked, and None."""
    t0 = time.time(); end = t0 + wait; backed = False
    while time.time() < end:
        for p in k_targets():
            if p.get('type') == 'page' and '#sign' in p.get('url', ''):
                try:
                    kp = Page(p['webSocketDebuggerUrl'])
                    if kp.ev("!!document.querySelector('#kss .hp-sheet #kss-no')", 5):
                        return kp
                    kp.close()
                except Exception as e:
                    R.setdefault('k_page_err', []).append(repr(e)[:120])
        if not backed and time.time() - t0 > back_after and 'SignActivity' in ''.join(re.findall(r'mCurrentFocus=Window\{[^}]*\}', adb('shell dumpsys window', 30))):
            backed = True
            R.setdefault('k_page_back_fallback', []).append(round(time.time() - T0, 1))
            adb('shell input keyevent 4'); time.sleep(1.5)
            return None
        time.sleep(0.4)
    return None


def k_sheet_info(kp):
    return kp.ev("(function(){var s=document.querySelector('#kss .hp-sheet'),r=s.getBoundingClientRect(),k=document.getElementById('kss'),w=s.querySelector('.hp-wr .hp-w'),f=document.getElementById('kss-foot'),a=f?f.querySelector('.hp-act').getBoundingClientRect():null;"
                 "return {title:(s.querySelector('.hp-title')||{}).textContent, name:(s.querySelector('.hp-name')||{}).textContent, url:(s.querySelector('.hp-url,.hp-sub')||{}).textContent,"
                 "top:Math.round(r.top), gap_bottom:Math.round(innerHeight-r.bottom), under_buttons:a?Math.round(f.getBoundingClientRect().bottom-a.bottom):null, wallet_row_h:w?Math.round(w.getBoundingClientRect().height):null,"
                 "dim:getComputedStyle(k).backgroundColor, sheet_bg:getComputedStyle(s).backgroundColor, confirm_bg:getComputedStyle(document.getElementById('kss-go')).backgroundColor, theme:document.body.getAttribute('data-theme'), text:s.innerText.replace(/\\s+/g,' ').slice(0,400)}})()") or {}


def k_tap(kp, sel):
    g = kp.ev("({dpr: devicePixelRatio, ih: innerHeight, iw: innerWidth})") or {}
    nb = kp.ev("(function(){var b=document.querySelector(%s).getBoundingClientRect(); return {x:b.left+b.width/2, y:b.top+b.height/2}})()" % json.dumps(sel)) or {}
    oy = max(0, SCREEN['h'] - round(g.get('ih', 0) * g.get('dpr', 1))) if g.get('ih', 0) * g.get('dpr', 1) < SCREEN['h'] - 4 else 0
    x, y = round(nb.get('x', 0) * g.get('dpr', 1)), round(oy + nb.get('y', 0) * g.get('dpr', 1))
    adb('shell input tap %d %d' % (x, y)); return [x, y]


def sheet_ready_line(lc):
    try:
        m = re.findall(r'KwSign.*(?:sheet ready|adopted|warm received|warm sign page).*', open(os.path.join(OUT, lc), errors='ignore').read()) if lc else []
        return [x[-110:] for x in m[-4:]] or None
    except Exception:
        return None


def flush_gap(ks):
    """the sheet sits on the bottom edge or flush on top of the navigation bar (P2a: release/17 is flush at 48 px)"""
    g = ks.get('gap_bottom', 99)
    return isinstance(g, (int, float)) and -2 <= g <= 64


def k_sign_sheet(pg, tab):
    """P2a (#97a/#95): personal_sign from the dApp tab -> Kwallet's sheet over the dimmed Hwallet (no Hwallet step in between)
    -> a real tap on Cancel -> the page gets 4001 and Hwallet is still on the same tab. The E2E build of Kwallet shows the request
    with a display-only 'E2E test wallet' (no seed on the emulator; it cannot sign)."""
    detail = {}
    try:
        gp = Page(tab['webSocketDebuggerUrl'])
        url0 = gp.ev("location.href", 5)
        msg = '0x' + 'Hwallet E2E: sign-in test. No funds move.'.encode().hex()
        mark(); t0 = time.time()
        gp.ev("window.__hwPs=null; window.ethereum.request({method:'personal_sign',params:[%s,%s]}).then(function(r){window.__hwPs=r},function(e){window.__hwPs='err '+e.code}); 1" % (json.dumps(msg), json.dumps(WATCH_ETH)), 5)
        kp = k_page(20)
        t_vis = round(time.time() - t0, 2) if kp else None
        detail['sheet_visible_s'] = t_vis
        if kp:
            time.sleep(1.2)
            info = k_sheet_info(kp)
            detail['k_sheet'] = info
            fk = shot('k_sign_sheet_over_h')
            detail['cancel_tap'] = k_tap(kp, '#kss-no')
            kp.close()
            time.sleep(2.5)
        res = None
        for i in range(10):
            res = gp.ev("window.__hwPs", 5)
            if res: break
            time.sleep(0.5)
        url1 = gp.ev("location.href", 5)
        gp.close()
        fa = shot('k_sign_cancelled_back_in_tab')
        front = re.findall(r'mCurrentFocus=Window\{[0-9a-f]+ u\d+ ([^}\s]+)\}', adb('shell dumpsys window', 30))
        detail.update(page_result=res, same_url=url0 == url1, url=url1, still_browser=pg.ev("!!document.getElementById('br-host') && !document.getElementById('br').hidden"),
                      focus=front[-1:] if front else None, shots=[locals().get('fk'), fa])
        lc = logcat('k_sign_sheet')
        detail['kwsign_timing'] = sheet_ready_line(lc)
        detail['k_dbg'] = R.get('k_dbg')
        detail['logcat'] = lc
    except Exception as e:
        detail['__err'] = repr(e)[:300]
    ks = detail.get('k_sheet') or {}
    ok = bool(ks) and flush_gap(ks) and ks.get('top', 0) > 40 and ks.get('title') in ('Sign message', 'Sign-in') and detail.get('page_result') == 'err 4001' and detail.get('same_url') and bool(detail.get('still_browser'))
    step('k_sign_sheet_over_h', ok, **detail)


def h_send(pg):
    """wave A (#103/#106): Hwallet's Send sheet (over the coin screen) -> Continue (a real tap) -> Kwallet's send sheet over
    Hwallet (E2E display-only wallet, it cannot sign) -> a real tap on Cancel -> Hwallet's Send sheet is still there."""
    detail = {}
    try:
        pg.ev("document.querySelector('[data-tab=home]').click()"); time.sleep(2)
        pg.ev("(function(){var r=[...document.querySelectorAll('#alist button.ar')].filter(function(e){var n=e.querySelector('.an');return n&&/^Ethereum/.test(n.textContent)})[0]; if(r) r.click(); return !!r})()"); time.sleep(2)
        tap(pg, '[data-act="send"]'); time.sleep(1.5)
        if pg.ev("!!document.querySelector('.sheet-ov [data-n=ethereum]')"):
            tap(pg, '.sheet-ov [data-n="ethereum"]'); time.sleep(1.5)
        detail['h_sheet'] = pg.ev("(function(){var o=document.getElementById('sndov'); if(!o) return null; var s=o.querySelector('.hp-sheet'),r=s.getBoundingClientRect(); return {top:Math.round(r.top), gap_bottom:Math.round(innerHeight-r.bottom), title:(s.querySelector('.hp-title')||{}).textContent, qr:!!s.querySelector('[data-qr]'), usd:!!s.querySelector('[data-usd]'), chip:!!s.querySelector('#feechip'), old:/Review in Kwallet/.test(s.innerText)}})()")
        pg.ev("(function(){var t=document.getElementById('to'); t.value='0x000000000000000000000000000000000000dEaD'; t.dispatchEvent(new Event('input')); var a=document.getElementById('amt'); a.value='0.0001'; a.dispatchEvent(new Event('input')); return 1})()")
        go = False
        for i in range(40):
            go = pg.ev("!!document.getElementById('go') && !document.getElementById('go').disabled")
            if go: break
            time.sleep(0.5)
        detail['fee'] = pg.ev("(document.getElementById('fee')||{}).textContent")
        fh = shot('h_send_sheet')
        mark(); t0 = time.time()
        detail['continue_tap'] = tap(pg, '#go') if go else None
        kp = k_page(20) if go else None
        detail['k_visible_s'] = round(time.time() - t0, 2) if kp else None
        fk = fc = None
        if kp:
            time.sleep(1.2)
            detail['k_sheet'] = k_sheet_info(kp)
            fk = shot('k_send_sheet_over_h')
            kp.ev("(function(){var f=document.getElementById('kss-feer'); if(f) f.click(); return 1})()"); time.sleep(0.6)
            detail['fee_levels'] = kp.ev("[...document.querySelectorAll('#kss-fed [data-lv]')].map(function(b){return b.textContent})")
            shot('k_send_sheet_fee_open')
            detail['cancel_tap'] = k_tap(kp, '#kss-no'); kp.close(); time.sleep(2.5)
        detail['h_after'] = pg.ev("({sheet:!!document.getElementById('sndov'), go:(document.getElementById('go')||{}).textContent, amt:(document.getElementById('amt')||{}).value, toast:(document.getElementById('toast')||{}).textContent})")
        fc = shot('h_send_after_cancel')
        lc = logcat('h_send')
        detail.update(kwsign_timing=sheet_ready_line(lc), k_dbg=R.get('k_dbg'), shots=[fh, fk, fc], logcat=lc)
        pg.ev("window.kwBack&&kwBack(); 1"); time.sleep(1)
    except Exception as e:
        detail['__err'] = repr(e)[:300]
    hs, ks, ha = detail.get('h_sheet') or {}, detail.get('k_sheet') or {}, detail.get('h_after') or {}
    ok = (hs.get('title') == 'Send' and not hs.get('old') and hs.get('chip') and ks.get('title') == 'Send' and flush_gap(ks) and ks.get('top', 0) > 40
          and '\u2212' in (ks.get('text') or '') and 'Network fee' in (ks.get('text') or '') and bool(ha.get('sheet')) and ha.get('go') == 'Continue')
    step('h_send_k_sheet', ok, **detail)


# ---------------- flows ----------------
def ui_text():
    """every text on screen, read with uiautomator (FLAG_SECURE does not hide it from uiautomator on API 30)"""
    adb('shell uiautomator dump /sdcard/kw_ui.xml', 30)
    x = adb('shell cat /sdcard/kw_ui.xml', 30)
    return ' | '.join(t for t in re.findall(r'text="([^"]*)"', x) if t)


def focus_pkg():
    d = adb('shell dumpsys window', 30)
    foc = re.findall(r'mCurrentFocus=Window\{[0-9a-f]+ u\d+ ([^}\s]+)\}', d)
    return foc[-1] if foc else ''


def k_audit55(kp):
    """v3.99.55 audit fixes on the real app. Each is its own step; device_check.sh fails the job if any k_audit55_* fails."""
    # W4: native PIN retry counter (committed before the check, delay after 5 tries, reset only by pinOk)
    r = kp.ev("""(function(){var r={}; try{ r.has=!!(window.HarkNative&&HarkNative.pinGate&&HarkNative.pinTry&&HarkNative.pinOk);
      HarkNative.pinOk(); r.g0=JSON.parse(HarkNative.pinGate()); r.t=[]; for(var i=0;i<5;i++) r.t.push(HarkNative.pinTry());
      r.g5=JSON.parse(HarkNative.pinGate()); r.t6=HarkNative.pinTry(); r.ls=localStorage.getItem('kw-pin-lock');
      HarkNative.pinOk(); r.g=JSON.parse(HarkNative.pinGate()); }catch(e){r.err=String(e)} return r})()""") or {}
    g0, g5, g = r.get('g0') or {}, r.get('g5') or {}, r.get('g') or {}
    okw4 = bool(r.get('has')) and g0.get('n') == 0 and r.get('t') == [True] * 5 and g5.get('n') == 5 and int(g5.get('wait', 0)) > 25000 \
        and r.get('t6') is False and g.get('n') == 0 and int(g.get('wait', 1)) == 0
    step('k_audit55_w4_pin_counter', okw4, r=r)
    # W1 / P4: the app keeps its PIN rule (HTML-build rule off), the user-check gate is in the page
    r1 = kp.ev("(function(){var p=window.__kwPassRule||{}; return {html: p.htmlBuild, min: p.min}})()") or {}
    step('k_audit55_w1_app_rule', r1.get('html') is False and r1.get('min') == 8, r=r1)
    # W3: links. Not allowed: nothing opens. Allowed: the full address is shown first; Cancel opens nothing.
    res = {}
    for name, url, want in (('evil', 'https://evil.example/steal?x=1', False), ('http', 'http://etherscan.io/address/0x1', False),
                            ('etherscan', 'https://etherscan.io/address/0xd8dA6BF26964aF9D7eEd9e03E53415D37aA96045', True)):
        kp.ev("location.href = %s; 1" % json.dumps(url), 5)
        time.sleep(3)
        t = ui_text(); fp = focus_pkg()
        dlg = 'Open in your browser?' in t
        res[name] = {'dialog': dlg, 'url_shown': url in t, 'focus': fp}
        if dlg:
            shot('k_link_confirm_' + name)
            adb('shell input keyevent 4'); time.sleep(2)
            res[name]['after_cancel'] = focus_pkg()
        res[name]['ok'] = (dlg == want) and (not want or url in t) and fp.startswith('app.kwallet') and res[name].get('after_cancel', 'app.kwallet').startswith('app.kwallet')
    step('k_audit55_w3_links', all(v['ok'] for v in res.values()), r=res, shot=shot('k_links'), logcat=logcat('k_links'))


def run():
    if not alive():
        print('no device'); sys.exit(2)
    for p in (H, K):
        if p not in adb('shell pm list packages %s' % p):
            print('missing package', p); sys.exit(2)
    adb('shell pm grant %s android.permission.POST_NOTIFICATIONS' % H)
    adb('shell settings put system screen_off_timeout 1800000')
    adb('shell svc power stayon true')
    adb('shell input keyevent 82')
    mark()
    R['sanity_shot'] = shot('sanity_launcher')  # proves screencap works before any of our apps runs
    R['sanity_bytes'] = os.path.getsize(os.path.join(OUT, R['sanity_shot']))
    R['device'] = {'sdk': adb('shell getprop ro.build.version.sdk').strip(), 'model': adb('shell getprop ro.product.model').strip(),
                   'webview': re.sub(r'\s+', ' ', adb('shell dumpsys webviewupdate | grep -i -m2 "Current WebView package\\|versionName"'))[:200],
                   'h_version': re.findall(r'versionName=(\S+)', adb('shell dumpsys package %s' % H))[:1],
                   'k_version': re.findall(r'versionName=(\S+)', adb('shell dumpsys package %s' % K))[:1]}
    log('device', R['device'])

    # 1. launch Hwallet
    R['vibrate'] = os.environ.get('VIB', 'block'); R['e2e_skip'] = os.environ.get('SKIP', '')
    R['ringer'] = re.sub(r'\s+', ' ', adb('shell dumpsys audio | grep -m3 -i "ringer mode"'))[:200]
    R['appops_vibrate'] = {p: adb('shell appops get %s VIBRATE' % p).strip() for p in (H, K)}
    comp, tt, raw = launch_w(H)
    for i in range(12):  # watch the first 6 s closely: the emulator used to die ~2 s after launch
        time.sleep(0.5)
        if not alive():
            R['died_after_launch_s'] = round((i + 1) * 0.5, 1)
            step('h_launch', False, why='emulator died %.1fs after am start -W (see logcat_stream_all.txt, host/dmesg.txt)' % ((i + 1) * 0.5), comp=comp, am_total_ms=tt)
    shot('h_launch_6s')
    R['h_proc'] = adb('shell pidof %s' % H).strip()
    log('h launched', comp, tt, 'pid', R['h_proc'], 'alive', alive())
    pg, meta = main_page(H, 30)
    if not pg:
        time.sleep(8); f = shot('h_launch'); step('h_launch', False, why='no DevTools page for Hwallet (WebView debugging off or app crashed)', comp=comp, total_ms=tt, shot=f, logcat=logcat('h_launch'))
        return
    t_ready = None
    for i in range(40):
        st = pg.ev("({app: !!document.getElementById('app') && document.getElementById('app').children.length, opening: !!document.getElementById('kl-root')})") or {}
        if st.get('app') and not st.get('opening'):
            t_ready = round(time.time() - T0, 1); break
        time.sleep(0.5)
    screen_geo(pg)
    R['screen'] = dict(SCREEN)
    f = shot('h_launch')
    step('h_launch', bool(t_ready), comp=comp, am_total_ms=tt, page_url=meta.get('url'), ui_ready_at=t_ready, text=app_text(pg), shot=f, logcat=logcat('h_launch'))

    # 2. watch-only setup (public address) so Home, Swap and the Browser are reachable
    if pg.ev("!!document.querySelector('[data-msave]') && !document.querySelector('.hbar')"):
        pg.ev("(function(){var d=document.querySelector('details.man'); if(d) d.open=true; var i=document.querySelector('.mi[data-k=eth]'); i.value=%s; i.dispatchEvent(new Event('input',{bubbles:true})); document.querySelector('[data-msave]').click(); return 1})()" % json.dumps(WATCH_ETH))
        for i in range(20):
            if pg.ev("!!document.querySelector('.hbar')"): break
            time.sleep(0.5)
    time.sleep(5)  # let balances/prices load
    home = pg.ev("!!document.querySelector('.hbar')")
    f = shot('h_home')
    # a system dialog over Hwallet (e.g. "Let app always run in background?", asked on first Home) eats the next taps:
    # record it as a finding, then dismiss it with Back so the flows continue like a user who said no
    time.sleep(3); sysdlg = clear_sysdlg()
    step('h_home_watch_setup', home, text=app_text(pg), toast=toast(pg), system_dialog=sysdlg, shot=f, logcat=logcat('h_home'))

    # 2b. P1: the system battery-optimization dialog must never appear unasked (it used to pop up ~3-15 s after setup)
    time.sleep(8)
    d = adb('shell dumpsys window', 30)
    foc = re.findall(r'mCurrentFocus=Window\{[0-9a-f]+ u\d+ ([^}\s]+)\}', d)
    batt = [x for x in SYSDLG] + ([foc[-1]] if foc and not foc[-1].startswith(H) else [])
    f = shot('h_no_battery_dialog')
    step('h_no_battery_dialog', not batt, focus=foc[-1:] if foc else None, system_windows=batt, shot=f, logcat=logcat('h_no_batt'))
    clear_sysdlg()

    # P2a: mark the watch-only wallet as paired for EVM (harness only), so dApp requests go on to Kwallet's sheet
    pg.ev("(function(){var w=JSON.parse(localStorage.getItem('hw-wallets')||'[]'); w.forEach(function(x){x.A.paired=x.A.paired||{}; x.A.paired.eth=1}); localStorage.setItem('hw-wallets',JSON.stringify(w)); return w.length})()")
    pg.ev("location.reload(); 1", 5); time.sleep(4)
    for i in range(30):
        st = pg.ev("({bar: !!document.querySelector('.hbar'), opening: !!document.getElementById('kl-root')})") or {}
        if st.get('bar') and not st.get('opening'): break
        time.sleep(0.5)
    clear_sysdlg()

    browser(pg)

    # 3b. wave A: Hwallet Send sheet -> Kwallet send sheet -> Cancel
    h_send(pg)

    # 4. Swap screen (from Home)
    tap(pg, '[data-tab="home"]'); time.sleep(2)
    if not pg.ev("!!document.querySelector('.hbar')"):
        pg.ev("document.querySelector('[data-tab=\"home\"]').click()"); time.sleep(2)
    xy = tap(pg, '[data-act="swap"]'); time.sleep(5)
    sw = pg.ev("!!document.getElementById('swp')")
    f = shot('h_swap')
    step('h_swap', sw, tap=xy, text=app_text(pg, 400), toast=toast(pg), shot=f, logcat=logcat('h_swap'))
    f2 = None
    if sw:  # token picker (where #84 says the chain chips are clipped)
        pk = pg.ev("(function(){var b=document.querySelector('#swp .sw-tok'); if(!b) return null; var r=b.getBoundingClientRect(); return {x:r.left+r.width/2,y:r.top+r.height/2,w:r.width}})()")
        if pk and pk.get('w'):
            adb('shell input tap %d %d' % (round(pk['x'] * SCREEN['dpr']), round(SCREEN['oy'] + pk['y'] * SCREEN['dpr']))); time.sleep(2.5)
            f2 = shot('h_swap_picker'); step('h_swap_picker', True, text=app_text(pg, 300), shot=f2, logcat=logcat('h_swap_picker'))
            adb('shell input keyevent 4'); time.sleep(1.5)

    # 4b. freeze probe (1.9.19 report: Swap / Receive / a token open, then the wallet stops answering)
    def jsalive(tag):
        t0 = time.time(); r = None
        try: r = pg.ev("(function(){var o=document.querySelectorAll('.sheet-ov.show,.kwd-ov.show,.hw-subpg.show,.hp-ov,.ptr3,.ptr-m3,.ptr-mx').length;var e=document.elementFromPoint(innerWidth/2,innerHeight/2);return {v:(window.V||{}).v,ov:o,top:e?(e.tagName+'.'+String(e.className).slice(0,60)+'#'+e.id):null,stack:(typeof stack!=='undefined'?stack.length:-1)}})()", 8)
        except Exception as x: r = 'ERR ' + str(x)[:120]
        return {'tag': tag, 'ms': round((time.time() - t0) * 1000), 'r': r}
    probes = [jsalive('after_swap')]
    for i in range(3):
        if pg.ev("!!document.querySelector('.hbar')"): break
        adb('shell input keyevent 4'); time.sleep(1.5)
    probes.append(jsalive('back_home'))
    xy = tap(pg, '[data-act="recv"]'); time.sleep(4); probes.append(jsalive('after_recv')); fr = shot('h_recv')
    adb('shell input keyevent 4'); time.sleep(1.5); probes.append(jsalive('recv_back'))
    tok = pg.ev("(function(){var b=document.querySelector('.hbar ~ * [data-i], [data-coin], .coin, .tk'); if(!b) return null; var r=b.getBoundingClientRect(); return {x:r.left+r.width/2,y:r.top+r.height/2,c:String(b.className).slice(0,40)}})()")
    if tok:
        adb('shell input tap %d %d' % (round(tok['x'] * SCREEN['dpr']), round(SCREEN['oy'] + tok['y'] * SCREEN['dpr']))); time.sleep(4)
        probes.append(jsalive('after_token')); ft = shot('h_token')
        adb('shell input tap %d %d' % (SCREEN['w'] // 2, SCREEN['h'] // 2)); time.sleep(1); probes.append(jsalive('token_tap'))
        adb('shell input keyevent 4'); time.sleep(1.5); probes.append(jsalive('token_back'))
    step('h_freeze_probe', all(isinstance(p['r'], dict) for p in probes), probes=probes, token=tok, shot=fr, logcat=logcat('h_freeze'))

    # 5. pull to refresh on Home: a real finger swipe, sampled every 250 ms for 12 s
    for i in range(3):
        if pg.ev("!!document.querySelector('.hbar')"): break
        adb('shell input keyevent 4'); time.sleep(1.5)
    if not pg.ev("!!document.querySelector('.hbar')"):
        pg.ev("document.querySelector('[data-tab=\"home\"]').click()"); time.sleep(2)
    w, h = SCREEN['w'], SCREEN['h']
    pg.ev("window.__ptrS=[];window.__ptrT0=performance.now();window.__ptrI=setInterval(function(){var r=document.querySelector('.ptr');window.__ptrS.push([Math.round(performance.now()-__ptrT0), r?r.style.height:'-', r?r.style.opacity:'-', document.querySelector('.ptr-on')?1:0, r&&r.firstChild?r.firstChild.style.transform:''])},250);1")
    subprocess.Popen([ADB, 'shell', 'input', 'swipe', str(w // 2), str(int(h * 0.30)), str(w // 2), str(int(h * 0.62)), '700'])
    time.sleep(0.5); fa = shot('h_ptr_pulling')
    time.sleep(1.0); fb = shot('h_ptr_released')
    time.sleep(4.0); fc = shot('h_ptr_after5s')
    time.sleep(6.5); fd = shot('h_ptr_after12s')
    samples = pg.ev("clearInterval(window.__ptrI); window.__ptrS") or []
    end = samples[-1] if samples and isinstance(samples, list) else None
    shown = any(s[1] not in ('-', '0px', '') for s in samples) if isinstance(samples, list) else False
    done = bool(end) and end[1] in ('-', '0px', '') and not end[3]
    step('h_pull_to_refresh', shown and done, ring_shown=shown, finished_and_hidden=done, samples=samples[::4] if isinstance(samples, list) else samples,
         shots=[fa, fb, fc, fd], logcat=logcat('h_ptr'))
    pg.close()

    # 6. launch Kwallet
    comp, tt, raw = launch_w(K)
    time.sleep(6)
    kp, km = main_page(K, 15)
    kt = None
    if kp:
        kt = kp.ev("document.body.innerText.slice(0,200)"); kv = kp.ev("typeof APP_VERSION !== 'undefined' ? APP_VERSION : null")
    else:
        kv = None
    f = shot('k_launch')
    step('k_launch', bool(kp), comp=comp, am_total_ms=tt, version=kv, text=re.sub(r'\s+', ' ', kt or '')[:200], shot=f, logcat=logcat('k_launch'))
    if kp:
        k_audit55(kp)
        kp.close()

    crash = adb('logcat -d -b crash')
    open(os.path.join(OUT, 'logcat_crash.txt'), 'w').write(crash)
    R['crashes'] = len(re.findall(r'FATAL EXCEPTION', crash))
    R['total_s'] = round(time.time() - T0, 1)
    json.dump(R, open(os.path.join(OUT, 'results.json'), 'w'), indent=1)


if __name__ == '__main__':
    try:
        run()
    except SystemExit:
        raise
    except Exception as e:
        import traceback; traceback.print_exc()
        R['harness_error'] = repr(e)[:500]
        try: shot('harness_error'); logcat('harness_error')
        except Exception: pass
        json.dump(R, open(os.path.join(OUT, 'results.json'), 'w'), indent=1)
    finally:
        ok = sum(1 for s in R['steps'] if s['ok'])
        print('SUMMARY %s: %d/%d steps ok%s' % (LABEL, ok, len(R['steps']), ' (harness error)' if R.get('harness_error') else ''))
