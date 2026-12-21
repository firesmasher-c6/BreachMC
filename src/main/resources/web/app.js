(() => {
  'use strict';
  const $ = (id) => document.getElementById(id);
  const MAX = 300000;

  async function api(path, body) {
    const opt = body === undefined ? { credentials: 'same-origin' }
      : { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) };
    const r = await fetch(path, opt);
    const j = await r.json().catch(() => ({}));
    if (r.status === 401 && path !== '/api/login') { showLogin(); throw new Error('Signed out'); }
    if (!r.ok) throw new Error(j.error || 'Request failed');
    return j;
  }

  // ---- ANSI -> DOM ----
  const C256 = (n) => {
    if (n < 16) return null;
    if (n >= 232) { const v = 8 + (n - 232) * 10; return `rgb(${v},${v},${v})`; }
    n -= 16; const f = (x) => (x ? 55 + x * 40 : 0);
    return `rgb(${f(Math.floor(n / 36))},${f(Math.floor(n / 6) % 6)},${f(n % 6)})`;
  };
  class Ansi {
    constructor() { this.s = { fg: '', bg: '', cls: new Set(), fgc: '', bgc: '' }; }
    render(text) {
      const frag = document.createDocumentFragment();
      const re = /\x1b\[([0-9;?]*)([A-Za-z])/g;
      text = text.replace(/\r\n/g, '\n').replace(/\r/g, '');
      let last = 0, m;
      while ((m = re.exec(text))) {
        this.put(frag, text.slice(last, m.index));
        last = re.lastIndex;
        if (m[2] === 'm') this.sgr(m[1] === '' ? [0] : m[1].split(';').map((x) => parseInt(x, 10) || 0));
      }
      this.put(frag, text.slice(last));
      return frag;
    }
    put(frag, t) {
      if (!t) return;
      const s = this.s;
      if (!s.fg && !s.bg && !s.cls.size && !s.fgc && !s.bgc) { frag.appendChild(document.createTextNode(t)); return; }
      const e = document.createElement('span');
      e.className = [s.fg, s.bg, ...s.cls].filter(Boolean).join(' ');
      if (s.fgc) e.style.color = s.fgc;
      if (s.bgc) e.style.background = s.bgc;
      e.textContent = t;
      frag.appendChild(e);
    }
    sgr(a) {
      const s = this.s;
      for (let i = 0; i < a.length; i++) {
        const n = a[i];
        if (n === 0) { s.fg = s.bg = s.fgc = s.bgc = ''; s.cls.clear(); }
        else if (n === 1) s.cls.add('bold'); else if (n === 2) s.cls.add('dim');
        else if (n === 3) s.cls.add('ital'); else if (n === 4) s.cls.add('und');
        else if (n === 22) { s.cls.delete('bold'); s.cls.delete('dim'); }
        else if (n === 23) s.cls.delete('ital'); else if (n === 24) s.cls.delete('und');
        else if ((n >= 30 && n <= 37) || (n >= 90 && n <= 97)) { s.fg = 'a' + n; s.fgc = ''; }
        else if (n >= 40 && n <= 47) { s.bg = 'b' + n; s.bgc = ''; }
        else if (n >= 100 && n <= 107) { s.bg = 'b' + (n - 60); s.bgc = ''; }
        else if (n === 39) { s.fg = ''; s.fgc = ''; } else if (n === 49) { s.bg = ''; s.bgc = ''; }
        else if (n === 38 || n === 48) {
          const fg = n === 38; let col = '';
          if (a[i + 1] === 5) { const v = a[i + 2]; if (v < 8) col = (fg ? 'a' : 'b') + ((fg ? 30 : 40) + v); else if (v < 16) col = (fg ? 'a' : 'b') + ((fg ? 90 : 100) + v - 8 - (fg ? 0 : 60)); else col = C256(v) || ''; i += 2; }
          else if (a[i + 1] === 2) { col = `rgb(${a[i + 2] | 0},${a[i + 3] | 0},${a[i + 4] | 0})`; i += 4; }
          if (col.startsWith('rgb')) { if (fg) { s.fgc = col; s.fg = ''; } else { s.bgc = col; s.bg = ''; } }
          else if (col) { if (fg) { s.fg = col; s.fgc = ''; } else { s.bg = col; s.bgc = ''; } }
        }
      }
    }
  }
  const strip = (t) => t.replace(/\x1b\[[0-9;?]*[A-Za-z]/g, '').replace(/\r\n/g, '\n').replace(/\r/g, '');

  // ---- state ----
  let es = null, ansi = new Ansi(), raw = '', stuck = true, status = 'installing', startedAt = 0, upTimer = 0, ftimer = 0, retry = 0;
  const log = $('log'), flog = $('flog');

  // ---- views ----
  function showLogin() {
    closeStream();
    $('app').hidden = true; $('login').hidden = false; $('pw').value = ''; $('pw').focus();
  }
  function showApp(ver) {
    $('login').hidden = true; $('app').hidden = false; $('ver').textContent = 'v' + ver;
    route(); openStream();
  }
  function route() {
    const p = ['activity', 'resources'].includes(location.hash.slice(1)) ? location.hash.slice(1) : 'console';
    $('page-console').hidden = p !== 'console'; $('page-activity').hidden = p !== 'activity'; $('page-resources').hidden = p !== 'resources';
    document.querySelectorAll('.side-link').forEach((a) => a.classList.toggle('on', a.dataset.page === p));
    closeSide();
    if (p === 'activity') loadActivity();
    if (p === 'resources') loadResources();
    if (p === 'console') requestAnimationFrame(() => { if (stuck) log.scrollTop = log.scrollHeight; });
  }
  const side = (o) => { $('side').classList.toggle('open', o); $('scrim').hidden = !o; };
  const closeSide = () => side(false);
  $('burger').onclick = () => side(true);
  $('scrim').onclick = closeSide;
  window.addEventListener('hashchange', route);

  // ---- login ----
  $('login-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const err = $('login-err'); err.hidden = true;
    try {
      await api('/api/login', { password: $('pw').value });
      const s = await api('/api/session');
      showApp(s.version);
    } catch (ex) { err.textContent = ex.message; err.hidden = false; $('pw').select(); }
  });
  $('logout').onclick = async () => { try { await api('/api/logout', {}); } catch { /* signed out anyway */ } showLogin(); };

  // ---- console stream ----
  function closeStream() { if (es) { es.close(); es = null; } clearInterval(upTimer); }
  function setLive(ok, txt) { $('live-dot').className = ok ? 'ok' : ''; $('live-txt').textContent = txt; }
  function openStream() {
    closeStream();
    setLive(false, 'Connecting…');
    es = new EventSource('/api/console/stream');
    es.onopen = () => { retry = 0; setLive(true, 'Live'); };
    es.addEventListener('history', (e) => {
      ansi = new Ansi(); raw = JSON.parse(e.data); log.textContent = '';
      if (raw) log.appendChild(ansi.render(raw));
      $('empty').hidden = !!raw; log.scrollTop = log.scrollHeight; stuck = true; $('jump').hidden = true; refilter();
    });
    es.addEventListener('log', (e) => {
      const d = JSON.parse(e.data);
      raw = (raw + d).slice(-MAX);
      const stick = log.scrollHeight - log.scrollTop - log.clientHeight < 60;
      log.appendChild(ansi.render(d));
      while (log.textContent.length > MAX * 1.3 && log.childNodes.length > 1) log.removeChild(log.firstChild);
      $('empty').hidden = true;
      if (stick) log.scrollTop = log.scrollHeight;
      if ($('filter').value.trim()) refilterSoon();
    });
    es.addEventListener('status', (e) => { const s = JSON.parse(e.data); setStatus(s.status, s.startedAt); });
    es.addEventListener('stats', (e) => { const s = JSON.parse(e.data); setStats(s); pushSample(s); });
    es.onerror = async () => {
      setLive(false, 'Reconnecting…');
      es.close(); es = null;
      try { const s = await api('/api/session'); if (!s.authed) return showLogin(); } catch { /* retry below */ }
      setTimeout(() => { if (!$('app').hidden) openStream(); }, Math.min(8000, 400 * 2 ** retry++));
    };
  }
  log.addEventListener('scroll', () => {
    stuck = log.scrollHeight - log.scrollTop - log.clientHeight < 40; $('jump').hidden = stuck;
  });
  $('jump').onclick = () => { log.scrollTop = log.scrollHeight; };

  const LABEL = { running: 'Running', starting: 'Starting', stopping: 'Stopping', offline: 'Offline', installing: 'Installing' };
  function setStatus(st, at) {
    status = st; startedAt = at || 0;
    const b = $('badge'); b.dataset.status = st; b.textContent = LABEL[st] || st;
    $('side-dot').className = 'dot ' + (st === 'running' ? 'running' : st === 'offline' ? '' : 'busy');
    const up = st === 'running' || st === 'starting';
    $('b-stop').disabled = !up; $('b-restart').disabled = !up; $('b-kill').disabled = !(up || st === 'stopping');
    $('cmd').disabled = !up; $('b-send').disabled = !up;
    $('cmd').placeholder = up ? 'Type a command and press Enter' : 'Start the server to send commands';
    clearInterval(upTimer);
    if (up && startedAt) { tickUp(); upTimer = setInterval(tickUp, 1000); }
    else { $('s-up').textContent = '—'; if (st === 'offline' || st === 'installing') setStats(null); }
  }
  function tickUp() {
    let s = Math.max(0, Math.floor((Date.now() - startedAt) / 1000));
    const d = Math.floor(s / 86400), h = Math.floor(s / 3600) % 24, m = Math.floor(s / 60) % 60; s %= 60;
    $('s-up').textContent = (d ? d + 'd ' : '') + (h || d ? h + 'h ' : '') + (m || h || d ? m + 'm ' : '') + s + 's';
  }
  const bytes = (n) => { const u = ['B', 'KB', 'MB', 'GB', 'TB']; let i = 0; while (n >= 1024 && i < 4) { n /= 1024; i++; } return (i ? n.toFixed(n >= 100 ? 0 : 1) : n) + ' ' + u[i]; };
  function setStats(s) {
    if (!s) { $('s-cpu').textContent = '—'; $('s-mem').textContent = '—'; $('s-cpu-bar').style.width = '0'; $('s-mem-bar').style.width = '0'; return; }
    $('s-cpu').textContent = s.cpu.toFixed(1) + '%';
    $('s-mem').textContent = bytes(s.mem) + (s.memLimit ? ' of ' + bytes(s.memLimit) : '');
    const cp = Math.min(100, s.cpu), mp = s.memLimit ? Math.min(100, s.mem / s.memLimit * 100) : 0;
    $('s-cpu-bar').style.width = cp + '%'; $('s-cpu-bar').className = cp > 90 ? 'hot' : '';
    $('s-mem-bar').style.width = mp + '%'; $('s-mem-bar').className = mp > 90 ? 'hot' : '';
  }

  // ---- toolbar ----
  const showErr = (m) => { const e = $('err'); e.textContent = m; e.hidden = !m; if (m) setTimeout(() => { e.hidden = true; }, 6000); };
  async function power(a) { try { await api('/api/power', { action: a }); showErr(''); } catch (e) { showErr(e.message); } }
  $('b-restart').onclick = () => confirm('Restart the server?') && power('restart');
  $('b-stop').onclick = () => confirm('Stop the server? The web console goes offline when BreachMC exits.') && power('stop');
  $('b-kill').onclick = () => confirm('Kill the server process? Unsaved world data may be lost.') && power('kill');
  $('b-clear').onclick = () => { log.textContent = ''; $('empty').hidden = false; flog.textContent = ''; };
  $('b-copy').onclick = async () => {
    try { await navigator.clipboard.writeText(strip(raw)); $('copy-txt').textContent = 'Copied'; setTimeout(() => { $('copy-txt').textContent = 'Copy'; }, 1500); }
    catch { showErr('Could not copy. Your browser blocked clipboard access.'); }
  };
  function refilter() {
    const q = $('filter').value.trim().toLowerCase();
    $('log').hidden = !!q; flog.hidden = !q; $('match').hidden = !q;
    if (!q) return;
    const kept = raw.split(/\r?\n/).filter((l) => strip(l).toLowerCase().includes(q));
    flog.textContent = ''; flog.appendChild(new Ansi().render(kept.join('\n')));
    if (!kept.length) flog.textContent = 'No lines match.';
    $('match').textContent = kept.length + (kept.length === 1 ? ' matching line' : ' matching lines');
  }
  function refilterSoon() { if (!ftimer) ftimer = setTimeout(() => { ftimer = 0; refilter(); }, 300); }
  $('filter').addEventListener('input', refilter);

  // ---- command input ----
  const hist = []; let hi = -1;
  $('cmd-form').addEventListener('submit', async (e) => {
    e.preventDefault();
    const v = $('cmd').value.trim(); if (!v) return;
    hist.unshift(v); hist.length = Math.min(hist.length, 50); hi = -1; $('cmd').value = '';
    try { await api('/api/console/command', { command: v }); showErr(''); } catch (ex) { showErr(ex.message); }
  });
  $('cmd').addEventListener('keydown', (e) => {
    if (e.key === 'ArrowUp' && hist.length) { hi = Math.min(hi + 1, hist.length - 1); $('cmd').value = hist[hi]; e.preventDefault(); }
    else if (e.key === 'ArrowDown') { hi = Math.max(hi - 1, -1); $('cmd').value = hi < 0 ? '' : hist[hi]; e.preventDefault(); }
  });


  // ---- resources ----
  let specs = null, samples = [];
  const fb = bytes;
  const rate = (n) => fb(n) + '/s';
  const pct = (n) => n.toFixed(1) + '%';
  async function loadResources() {
    try { const r = await api('/api/resources'); specs = r.specs; samples = r.history; drawSpecs(); drawCharts(); } catch { /* retry on next sample */ }
  }
  function pushSample(s) {
    samples.push(s); if (samples.length > 150) samples.shift();
    if (!$('page-resources').hidden) { drawSpecs(); drawCharts(); }
  }
  function card(title, sub, rows) {
    const d = document.createElement('div'); d.className = 'glass spec';
    const h = document.createElement('h2'); h.textContent = title;
    const s = document.createElement('small'); s.textContent = sub;
    const dl = document.createElement('dl');
    for (const [k, v] of rows) {
      const r = document.createElement('div'), dt = document.createElement('dt'), dd = document.createElement('dd');
      dt.textContent = k; dd.textContent = v; r.append(dt, dd); dl.appendChild(r);
    }
    d.append(h, s, dl); return d;
  }
  function drawSpecs() {
    if (!specs) return;
    const l = samples[samples.length - 1] || {};
    const H = specs.host, C = specs.container, B = specs.breachmc;
    const box = $('specs'); box.textContent = '';
    box.append(
      card('BreachMC', 'The server and BreachMC itself', [
        ['Server CPU', pct(l.srvCpu || 0)], ['Server memory', fb(l.srvMem || 0)],
        ['BreachMC CPU', pct(l.jvmCpu || 0)], ['BreachMC memory', fb(l.jvmMem || 0)],
        ['Java heap limit', fb(B.heapMax)], ['Server folder', l.diskServer >= 0 ? fb(l.diskServer) : '…'],
        ['Java', B.java], ['Location', B.folder]]),
      card('Container', 'What your panel gives this server', [
        ['CPU used', pct(l.ctCpu || 0)], ['CPU limit', C.cpuLimitCores ? C.cpuLimitCores + ' cores' : 'No limit'],
        ['Memory used', fb(l.ctMem || 0)], ['Memory limit', C.memLimit ? fb(C.memLimit) : 'No limit'],
        ['Disk free', C.diskFree != null ? fb(C.diskFree) + ' of ' + fb(C.diskTotal) : '—'], ['Hostname', C.hostname || '—']]),
      card('Host machine', 'Outside the container, shared with others', [
        ['CPU', H.cpuModel], ['Cores', String(H.cores)], ['CPU used', pct(l.hostCpu || 0)],
        ['Memory used', fb(l.hostMemUsed || 0) + ' of ' + fb(H.memTotal)], ['Load average', H.load || '—'],
        ['OS', H.os], ['Kernel', H.kernel], ['Architecture', H.arch]]));
  }
  function legend(id, items) {
    const el = $(id); el.textContent = '';
    for (const it of items) {
      const s = document.createElement('span'), i = document.createElement('i'), b = document.createElement('b');
      i.style.borderTopColor = it.color; if (it.dash) i.style.borderTopStyle = 'dashed';
      b.textContent = it.last; s.append(i, it.name + ' ', b); el.appendChild(s);
    }
  }
  const NS = 'http://www.w3.org/2000/svg';
  const mk = (n, a) => { const e = document.createElementNS(NS, n); for (const k in a) e.setAttribute(k, a[k]); return e; };
  function chart(id, series, fmt, fixedMax) {
    const el = $(id), W = 600, Hh = 200, L = 46, R = 8, T = 8, B = 20;
    el.textContent = '';
    const svg = mk('svg', { viewBox: `0 0 ${W} ${Hh}`, preserveAspectRatio: 'none', role: 'img' });
    let max = fixedMax || 0;
    if (!fixedMax) for (const s of series) for (const p of samples) max = Math.max(max, p[s.key] || 0);
    max = max || 1; max *= 1.1;
    const n = Math.max(samples.length, 2), x = (i) => L + (i / 149) * (W - L - R) + (150 - n) * 0 , y = (v) => T + (1 - Math.min(v, max) / max) * (Hh - T - B);
    const off = 150 - samples.length;
    for (let g = 0; g <= 4; g++) {
      const v = (max / 4) * g, yy = y(v);
      svg.appendChild(mk('line', { x1: L, x2: W - R, y1: yy, y2: yy, stroke: 'rgba(255,255,255,.07)', 'stroke-width': 1, 'vector-effect': 'non-scaling-stroke' }));
      const t = mk('text', { x: L - 6, y: yy + 3, 'text-anchor': 'end' }); t.textContent = fmt(v); svg.appendChild(t);
    }
    for (const s of series) {
      if (!samples.length) break;
      let d = '';
      samples.forEach((p, i) => { d += (i ? 'L' : 'M') + x(i + off).toFixed(1) + ' ' + y(p[s.key] || 0).toFixed(1); });
      if (s.fill) svg.appendChild(mk('path', { d: d + `L${x(149).toFixed(1)} ${Hh - B}L${x(off).toFixed(1)} ${Hh - B}Z`, fill: s.color, 'fill-opacity': .12 }));
      svg.appendChild(mk('path', { d, fill: 'none', stroke: s.color, 'stroke-width': 1.8, 'stroke-linejoin': 'round', 'vector-effect': 'non-scaling-stroke', 'stroke-dasharray': s.dash ? '5 4' : 'none' }));
    }
    const t0 = mk('text', { x: L, y: Hh - 4 }); t0.textContent = '−5 min'; svg.appendChild(t0);
    const t1 = mk('text', { x: W - R, y: Hh - 4, 'text-anchor': 'end' }); t1.textContent = 'now'; svg.appendChild(t1);
    el.appendChild(svg);
    const l = samples[samples.length - 1] || {};
    return l;
  }
  function drawCharts() {
    const l = samples[samples.length - 1] || {};
    const cpu = [{ name: 'BreachMC', key: 'cpu', color: '#c084fc', fill: true }, { name: 'Container', key: 'ctCpu', color: '#fafafa' }];
    chart('ch-cpu', cpu, (v) => v.toFixed(0) + '%');
    legend('lg-cpu', [{ name: 'BreachMC', color: '#c084fc', last: pct(l.cpu || 0) }, { name: 'Container', color: '#fafafa', last: pct(l.ctCpu || 0) }]);
    const mem = [{ name: 'Server', key: 'srvMem', color: '#c084fc', fill: true }, { name: 'BreachMC Java', key: 'jvmMem', color: '#4ade80' }, { name: 'Container', key: 'ctMem', color: '#fafafa' }];
    chart('ch-mem', mem, (v) => fb(v), l.ctMemLimit || 0);
    legend('lg-mem', [{ name: 'Server', color: '#c084fc', last: fb(l.srvMem || 0) }, { name: 'BreachMC Java', color: '#4ade80', last: fb(l.jvmMem || 0) },
      { name: 'Container', color: '#fafafa', last: fb(l.ctMem || 0) + (l.ctMemLimit ? ' / ' + fb(l.ctMemLimit) : '') }]);
    chart('ch-net', [{ name: 'Download', key: 'rx', color: '#60a5fa', fill: true }, { name: 'Upload', key: 'tx', color: '#fbbf24' }], rate);
    legend('lg-net', [{ name: 'Download', color: '#60a5fa', last: rate(l.rx || 0) }, { name: 'Upload', color: '#fbbf24', last: rate(l.tx || 0) }]);
    chart('ch-host', [{ name: 'Host CPU', key: 'hostCpu', color: '#f87171', fill: true }], (v) => v.toFixed(0) + '%', 100);
    legend('lg-host', [{ name: 'Host CPU', color: '#f87171', last: pct(l.hostCpu || 0) },
      { name: 'Host memory', color: '#71717a', last: fb(l.hostMemUsed || 0) + ' / ' + fb(l.hostMemTotal || 0) }]);
  }

  // ---- activity ----
  const KIND = {
    panel: 'Web console started', setup: 'Setup finished', starting: 'Server starting', started: 'Server online', stopped: 'Server stopped',
    login: 'Signed in', login_failed: 'Failed sign-in', logout: 'Signed out', command: 'Command sent', power: 'Power action', password: 'Password changed',
  };
  const DOT = { started: '#4ade80', login: '#4ade80', stopped: '#71717a', logout: '#71717a', login_failed: '#f87171', power: '#fbbf24', starting: '#fbbf24' };
  const dayLabel = (ms) => {
    const d = new Date(ms), t = new Date(), y = new Date(Date.now() - 864e5);
    if (d.toDateString() === t.toDateString()) return 'Today';
    if (d.toDateString() === y.toDateString()) return 'Yesterday';
    return d.toLocaleDateString(undefined, { weekday: 'long', month: 'long', day: 'numeric' });
  };
  let actTimer = 0;
  async function loadActivity() {
    clearTimeout(actTimer);
    if ($('page-activity').hidden || $('app').hidden) return;
    try {
      const rows = await api('/api/activity?limit=200');
      const box = $('act'); box.textContent = '';
      if (!rows.length) { const p = document.createElement('p'); p.className = 'mute'; p.style.marginTop = '1rem'; p.textContent = 'Nothing yet.'; box.appendChild(p); }
      let day = '', ol = null;
      for (const r of rows) {
        const dl = dayLabel(r.at);
        if (dl !== day) { day = dl; const h = document.createElement('h3'); h.textContent = dl; box.appendChild(h); ol = document.createElement('ol'); box.appendChild(ol); }
        const li = document.createElement('li'); li.className = 'ev';
        const av = document.createElement('span'); av.className = 'av'; av.textContent = r.actor ? r.actor[0] : '⚙';
        const dot = document.createElement('i'); dot.style.background = DOT[r.kind] || '#e4e4e7'; av.appendChild(dot);
        const b = document.createElement('div'); b.className = 'evb';
        const t = document.createElement('div'); t.className = 'evt';
        const who = document.createElement('span');
        const n = document.createElement('b'); n.textContent = r.actor || 'System';
        const k = document.createElement('span'); k.className = 'mute'; k.textContent = ' · ' + (KIND[r.kind] || r.kind);
        who.append(n, k);
        const tm = document.createElement('time'); tm.textContent = new Date(r.at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
        t.append(who, tm); b.appendChild(t);
        const note = [r.note, r.ip].filter(Boolean).join(' · ');
        if (note) { const p = document.createElement('p'); p.className = 'evn'; p.textContent = note; b.appendChild(p); }
        li.append(av, b); ol.appendChild(li);
      }
    } catch { /* shown on the next refresh */ }
    actTimer = setTimeout(loadActivity, 10000);
  }

  // ---- boot ----
  setStatus('installing', 0);
  api('/api/session').then((s) => (s.authed ? showApp(s.version) : showLogin())).catch(showLogin);
})();
