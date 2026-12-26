(() => {
  'use strict';

  const STORAGE = {
    pin: 'flippad_web_pin',
    deviceId: 'flippad_web_device_id',
    authToken: 'flippad_web_auth_token',
    authHostId: 'flippad_web_auth_host_id',
    layout: 'flippad_web_layout_v2',
    customLayouts: 'flippad_web_custom_layouts_v2',
    glyph: 'flippad_web_glyph',
    macros: 'flippad_web_macros_v2',
    quickChips: 'flippad_web_quick_chips_v2',
    settings: 'flippad_web_settings_v2',
  };

  function getOrCreateDeviceId() {
    try {
      const existing = localStorage.getItem(STORAGE.deviceId);
      if (existing && /^[a-z0-9_-]{8,64}$/i.test(existing)) return existing;
    } catch {}
    let hex = '';
    if (window.crypto && typeof window.crypto.getRandomValues === 'function') {
      const bytes = new Uint8Array(8);
      window.crypto.getRandomValues(bytes);
      hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
    } else {
      hex = `${Date.now().toString(16)}${Math.floor(Math.random() * 1e9).toString(16)}`;
    }
    const id = `web-${hex}`;
    try { localStorage.setItem(STORAGE.deviceId, id); } catch {}
    return id;
  }

  let memoryAuthToken = '';
  let memoryAuthHostId = '';

  function getSavedAuthToken() {
    let tok = memoryAuthToken;
    let host = memoryAuthHostId;
    try {
      const storedTok = localStorage.getItem(STORAGE.authToken) || '';
      const storedHost = localStorage.getItem(STORAGE.authHostId) || '';
      if (storedTok) {
        tok = storedTok;
        host = storedHost;
      }
    } catch {}
    if (!tok) return '';
    if (activeHostInfo && activeHostInfo.hostId && host && host !== activeHostInfo.hostId) {
      clearAuthToken();
      return '';
    }
    return tok;
  }

  function saveAuthToken(hostId, token) {
    if (!token) return;
    memoryAuthToken = token;
    const cleanHost = typeof hostId === 'string' ? hostId.trim() : '';
    memoryAuthHostId = cleanHost;
    try {
      localStorage.setItem(STORAGE.authToken, token);
      if (cleanHost) localStorage.setItem(STORAGE.authHostId, cleanHost);
      else localStorage.removeItem(STORAGE.authHostId);
    } catch {}
  }

  function clearAuthToken() {
    memoryAuthToken = '';
    memoryAuthHostId = '';
    try {
      localStorage.removeItem(STORAGE.authToken);
      localStorage.removeItem(STORAGE.authHostId);
    } catch {}
  }

  function clearSavedPin() {
    try { sessionStorage.removeItem(STORAGE.pin); } catch {}
  }

  // Extract one-time HTTPS pairing handoff ticket from URL fragment immediately
  // and remove it from the address bar before any requests or connect().
  let pendingPairTicket = '';
  function consumeHashPairTicket() {
    try {
      const rawHash = location.hash || '';
      if (!rawHash || !rawHash.includes('pair=')) return;
      const m = /(?:^#|&)pair=([^&]+)/.exec(rawHash);
      if (m && m[1]) {
        pendingPairTicket = decodeURIComponent(m[1]).trim();
      }
      history.replaceState(null, '', location.pathname + location.search);
    } catch {}
  }
  consumeHashPairTicket();

  const webDeviceId = getOrCreateDeviceId();

  const $ = (id) => document.getElementById(id);

  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function svgEl(tag, attrs) {
    const node = document.createElementNS('http://www.w3.org/2000/svg', tag);
    for (const [k, v] of Object.entries(attrs || {})) {
      node.setAttribute(k, String(v));
    }
    return node;
  }

  function loadJson(storage, key, fallback) {
    try {
      const raw = storage.getItem(key);
      if (!raw) return fallback;
      const parsed = JSON.parse(raw);
      return parsed ?? fallback;
    } catch {
      return fallback;
    }
  }

  function saveJson(storage, key, val) {
    try { storage.setItem(key, JSON.stringify(val)); } catch {}
  }

  // ===== Settings & Feedback =====
  const defaultSettings = { sens: 1.6, scrollSens: 1.0, haptics: true, sound: 'off' };
  const settings = Object.assign({}, defaultSettings, loadJson(localStorage, STORAGE.settings, {}));
  function persistSettings() { saveJson(localStorage, STORAGE.settings, settings); }

  let audioCtx = null;
  function unlockAudio() {
    try {
      const AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return;
      if (!audioCtx) audioCtx = new AC();
      if (audioCtx.state === 'suspended') audioCtx.resume().catch(() => {});
    } catch {}
  }
  document.addEventListener('pointerdown', unlockAudio, { once: true, passive: true });

  function playKeySound(profile) {
    const mode = profile || settings.sound;
    if (!mode || mode === 'off') return;
    try {
      const AC = window.AudioContext || window.webkitAudioContext;
      if (!AC) return;
      if (!audioCtx) audioCtx = new AC();
      if (audioCtx.state === 'suspended') audioCtx.resume().catch(() => {});
      const now = audioCtx.currentTime;
      const osc = audioCtx.createOscillator();
      const gain = audioCtx.createGain();
      const cfg = {
        blue:  { type: 'square',   f0: 2100, f1: 680, dur: 0.022, vol: 0.06 },
        brown: { type: 'triangle', f0: 950,  f1: 310, dur: 0.028, vol: 0.07 },
        red:   { type: 'sine',     f0: 420,  f1: 160, dur: 0.025, vol: 0.05 },
        thock: { type: 'triangle', f0: 360,  f1: 110, dur: 0.042, vol: 0.11 },
      }[mode] || { type: 'triangle', f0: 600, f1: 200, dur: 0.025, vol: 0.05 };
      osc.type = cfg.type;
      osc.frequency.setValueAtTime(cfg.f0, now);
      osc.frequency.exponentialRampToValueAtTime(cfg.f1, now + cfg.dur);
      gain.gain.setValueAtTime(cfg.vol, now);
      gain.gain.exponentialRampToValueAtTime(0.001, now + cfg.dur);
      osc.connect(gain);
      gain.connect(audioCtx.destination);
      osc.start(now);
      osc.stop(now + cfg.dur + 0.005);
    } catch {}
  }

  function tick(withSound) {
    if (settings.haptics && navigator.vibrate) {
      try { navigator.vibrate(10); } catch {}
    }
    if (withSound) playKeySound();
  }

  async function copyToClipboard(text) {
    const val = String(text ?? '');
    if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
      try {
        await navigator.clipboard.writeText(val);
        return true;
      } catch {}
    }
    try {
      const ta = document.createElement('textarea');
      ta.value = val;
      ta.setAttribute('readonly', '');
      ta.style.position = 'fixed';
      ta.style.left = '-9999px';
      document.body.appendChild(ta);
      ta.select();
      ta.setSelectionRange(0, val.length);
      const ok = document.execCommand('copy');
      ta.remove();
      return ok;
    } catch {
      return false;
    }
  }

  let toastTimer = null;
  function showToast(msg, durationMs) {
    const t = $('toast');
    if (!t) return;
    t.textContent = msg;
    t.classList.remove('hidden');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => t.classList.add('hidden'), durationMs || 2400);
  }

  // ===== Wake Lock (Secure Context only) =====
  let wakeLockSentinel = null;
  async function acquireWakeLock() {
    if (!window.isSecureContext || !('wakeLock' in navigator) || document.hidden) return;
    if (wakeLockSentinel && !wakeLockSentinel.released) return;
    try {
      wakeLockSentinel = await navigator.wakeLock.request('screen');
      wakeLockSentinel.addEventListener('release', () => { wakeLockSentinel = null; });
    } catch {}
  }
  function releaseWakeLock() {
    if (wakeLockSentinel) {
      try { wakeLockSentinel.release().catch(() => {}); } catch {}
      wakeLockSentinel = null;
    }
  }

  // ===== Diagnostics Log =====
  const diagLines = [];
  function logDiag(tag, msg) {
    const d = new Date();
    const hh = String(d.getHours()).padStart(2, '0');
    const mm = String(d.getMinutes()).padStart(2, '0');
    const ss = String(d.getSeconds()).padStart(2, '0');
    diagLines.push(`${hh}:${mm}:${ss} [${tag}] ${msg}`);
    if (diagLines.length > 80) diagLines.shift();
    const box = $('diagLog');
    if (box) {
      box.textContent = diagLines.join('\n');
      box.scrollTop = box.scrollHeight;
    }
  }

  // ===== Connection & State =====
  let ws = null;
  let reconnectTimer = null;
  let reconnectAttempts = 0;
  let pingTimer = null;
  let lastPongAt = 0;
  let pendingCountdownTimer = null;
  let pendingExpiresAt = 0;
  let isPairPending = false;
  let authenticated = false;
  let suppressReconnect = false;
  let lastHelloSentAuthToken = false;
  let lastHelloUsedPin = false;
  let lastHelloUsedTicket = false;
  let handoffTimer = null;
  let httpsBannerDismissed = false;
  let eventCount = 0;
  let activeHostInfo = null;
  let activeForegroundApp = '';

  let mouseButtons = 0;
  let latchedMod = 0;
  let keyTapSeq = 0;
  let gpSeq = 0;
  let gpState = { lx: 0, ly: 0, rx: 0, ry: 0, lt: 0, rt: 0, dx: 0, dy: 0, btn: 0 };
  let gpTimer = null;
  let pinchRestoreTimer = null;
  let dpadBtnX = 0, dpadBtnY = 0, padDpadX = 0, padDpadY = 0;
  const activePaddleKeys = new Map();
  const activePaddleMouse = new Map();
  const activeDpadPointers = new Map();
  const activeRemapKeys = new Map();

  function send(obj) {
    if (!ws || ws.readyState !== WebSocket.OPEN) return false;
    try {
      ws.send(JSON.stringify(obj));
      if (obj.t !== 'ping' && obj.t !== 'telemetry') {
        eventCount += 1;
        const ev = $('infoEvents');
        if (ev) ev.textContent = String(eventCount);
      }
      return true;
    } catch {
      return false;
    }
  }

  function setStatus(state, text) {
    const pill = $('transportPill');
    const badge = $('hostBadge');
    const linkBadge = $('linkStateBadge');
    if (pill) pill.className = 'transport-pill' + (state === 'ok' ? ' ok' : state === 'warn' ? ' warn' : ' err');
    if (badge) badge.textContent = state === 'ok' ? 'WEB' : text;
    if (linkBadge) {
      linkBadge.textContent = state === 'ok' ? 'CONNECTED' : text;
      linkBadge.className = 'micro-badge ' + (state === 'ok' ? 'green' : state === 'warn' ? 'amber' : '');
    }
  }

  function showAlert(msg) {
    const b = $('alertBanner');
    const t = $('alertText');
    if (t) t.textContent = msg;
    if (b) b.classList.remove('hidden');
  }
  function clearAlert() {
    const b = $('alertBanner');
    if (b) b.classList.add('hidden');
  }
  $('alertClose')?.addEventListener('click', clearAlert);

  function httpsBaseUrl() {
    if (!activeHostInfo || !activeHostInfo.httpsEnabled || !activeHostInfo.httpsPort) return '';
    return `https://${location.hostname}:${activeHostInfo.httpsPort}/`;
  }

  function updateHttpsBanner() {
    const banner = $('httpsBanner');
    if (!banner) return;
    if (window.isSecureContext || httpsBannerDismissed) {
      banner.classList.add('hidden');
      return;
    }
    const base = httpsBaseUrl();
    const title = $('httpsTitle');
    const hint = $('httpsHint');
    const switchBtn = $('httpsSwitchBtn');
    const certLink = $('httpsCertLink');
    if (base) {
      if (title) title.textContent = 'Switch to HTTPS for Gyro & Wake Lock';
      if (hint) hint.textContent = 'Install FlipPad CA once via CA Setup (or Android Chrome: chrome://flags/#unsafely-treat-insecure-origin-as-secure).';
      if (switchBtn) switchBtn.classList.remove('hidden');
      if (certLink) certLink.classList.remove('hidden');
      banner.classList.remove('hidden');
    } else {
      if (title) title.textContent = 'Plain HTTP blocks Gyro & Wake Lock';
      if (hint) hint.textContent = 'Start FlipPad with HTTPS enabled, or test on Chrome Android via chrome://flags/#unsafely-treat-insecure-origin-as-secure.';
      if (switchBtn) switchBtn.classList.add('hidden');
      if (certLink) certLink.classList.add('hidden');
      banner.classList.add('hidden');
    }
  }

  function openHttpsHandoff() {
    const base = httpsBaseUrl();
    if (!base) {
      showToast('HTTPS is not enabled on this PC.');
      return;
    }
    if (ws && ws.readyState === WebSocket.OPEN && authenticated) {
      if (handoffTimer) clearTimeout(handoffTimer);
      showToast('Opening HTTPS controller…');
      send({ t: 'handoff_req' });
      handoffTimer = setTimeout(() => {
        handoffTimer = null;
        location.href = base;
      }, 1500);
    } else {
      location.href = base;
    }
  }

  $('httpsSwitchBtn')?.addEventListener('click', openHttpsHandoff);
  $('httpsCloseBtn')?.addEventListener('click', () => {
    httpsBannerDismissed = true;
    $('httpsBanner')?.classList.add('hidden');
  });

  function showHttpsNeeded(featureLabel) {
    httpsBannerDismissed = false;
    updateHttpsBanner();
    const banner = $('httpsBanner');
    const base = httpsBaseUrl();
    if (banner && !base) banner.classList.remove('hidden');
    showToast(
      base
        ? `${featureLabel} needs HTTPS. Tap Switch to HTTPS or open /cert for CA setup.`
        : `${featureLabel} needs HTTPS (blocked on plain HTTP).`,
      3600
    );
  }

  function setPairButtonsBusy(busy) {
    const pb = $('pairBtn');
    const qb = $('quickPinBtn');
    if (pb) pb.disabled = busy;
    if (qb) qb.disabled = busy;
  }

  function clearPending() {
    isPairPending = false;
    if (pendingCountdownTimer) { clearInterval(pendingCountdownTimer); pendingCountdownTimer = null; }
    $('pendingBanner')?.classList.add('hidden');
    setPairButtonsBusy(false);
  }

  function showPending(code, timeoutSec) {
    isPairPending = true;
    clearAlert();
    $('authBanner')?.classList.add('hidden');
    $('pendingBanner')?.classList.remove('hidden');
    setPairButtonsBusy(true);
    if ($('pendingCode')) $('pendingCode').textContent = code || '----';
    pendingExpiresAt = Date.now() + ((typeof timeoutSec === 'number' && timeoutSec > 0 ? timeoutSec : 30) * 1000);
    const update = () => {
      const rem = Math.max(0, Math.ceil((pendingExpiresAt - Date.now()) / 1000));
      const msg = $('pendingMsg');
      if (msg) msg.textContent = rem > 0 ? `Match this code on your PC and click Allow (${rem}s left).` : 'Waiting for approval…';
    };
    update();
    if (pendingCountdownTimer) clearInterval(pendingCountdownTimer);
    pendingCountdownTimer = setInterval(update, 1000);
    setStatus('warn', 'APPROVE');
    if ($('pairStatus')) $('pairStatus').textContent = `Verify code ${code || '----'} on your PC and click Allow.`;
    logDiag('PAIR', `Pending approval code ${code || '----'}`);
  }

  function rejectedMessage(reason) {
    if (reason === 'blocked') return 'This browser is blocked on the PC. Unblock it in the PC Control Window.';
    if (reason === 'revoked') return 'Access was revoked on the PC. Remove the revoked entry in the PC Control Window, then re-pair.';
    if (reason === 'timeout') return 'Pairing request expired. Tap Connect to try again.';
    if (reason === 'replaced') return 'Pairing moved to another tab.';
    if (reason === 'invalid_ticket') return 'HTTPS pairing link expired. Pair again or use the HTTP page.';
    return 'Pairing request was denied on the PC.';
  }

  function sendHello(pinOverride, explicitPinSubmit) {
    if (explicitPinSubmit) suppressReconnect = false;
    const inputPin = ($('pinInput')?.value || '').trim();
    const pin = (pinOverride !== undefined ? String(pinOverride) : (explicitPinSubmit ? inputPin : '')).trim();
    if (explicitPinSubmit) {
      try { sessionStorage.setItem(STORAGE.pin, pin); } catch {}
      if ($('pinInput')) $('pinInput').value = pin;
      if ($('quickPinInput')) $('quickPinInput').value = pin;
    }
    clearAlert();
    const payload = {
      t: 'hello',
      name: 'FlipPad Web',
      proto: 1,
      deviceId: webDeviceId,
    };
    const tok = getSavedAuthToken();
    const useTicket = Boolean(pendingPairTicket) && !explicitPinSubmit;
    lastHelloUsedTicket = useTicket;
    lastHelloSentAuthToken = false;
    lastHelloUsedPin = false;

    if (useTicket) {
      payload.pairTicket = pendingPairTicket;
      pendingPairTicket = '';
    } else if (tok && !explicitPinSubmit) {
      payload.authToken = tok;
      lastHelloSentAuthToken = true;
    } else if (pin) {
      payload.pin = pin;
      lastHelloUsedPin = true;
    }
    send(payload);
  }

  function scheduleReconnect() {
    if (suppressReconnect || reconnectTimer) return;
    const base = Math.min(10000, 2000 * Math.pow(1.5, Math.min(reconnectAttempts, 5)));
    const delay = Math.round(base + Math.random() * 600);
    reconnectAttempts += 1;
    if ($('pairStatus')) $('pairStatus').textContent = `Disconnected. Reconnecting in ${Math.round(delay / 1000)}s…`;
    reconnectTimer = setTimeout(() => {
      reconnectTimer = null;
      connect(false);
    }, delay);
  }

  function connect(forceManual) {
    if (forceManual) {
      suppressReconnect = false;
      reconnectAttempts = 0;
    }
    if (reconnectTimer) { clearTimeout(reconnectTimer); reconnectTimer = null; }
    if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) {
      const old = ws;
      ws = null;
      old.close();
    }
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const myWs = new WebSocket(`${proto}//${location.host}/ws`);
    ws = myWs;
    lastPongAt = Date.now();
    setStatus('warn', 'WAIT');
    clearPending();
    if ($('pairStatus')) $('pairStatus').textContent = 'Connecting to PC…';
    logDiag('WS', `Connecting ${proto}//${location.host}/ws`);

    myWs.onopen = () => {
      if (ws !== myWs) return;
      lastPongAt = Date.now();
      clearAlert();
      sendHello(undefined, false);
      if (pingTimer) clearInterval(pingTimer);
      pingTimer = setInterval(() => {
        if (ws !== myWs) return;
        if (Date.now() - lastPongAt > 12000) {
          logDiag('WS', 'Ping timeout — closing stale socket');
          myWs.close();
          return;
        }
        send({ t: 'ping', ts: Date.now() });
        if (authenticated) send({ t: 'telemetry' });
      }, 2500);
    };

    myWs.onmessage = (ev) => {
      if (ws !== myWs) return;
      let msg;
      try { msg = JSON.parse(ev.data); } catch { return; }

      if (msg.t === 'welcome') {
        authenticated = Boolean(msg.pinOk);
        suppressReconnect = false;
        clearPending();
        if (msg.pinOk) {
          reconnectAttempts = 0;
          clearSavedPin();
          if (msg.authToken) {
            saveAuthToken(msg.hostId || (activeHostInfo && activeHostInfo.hostId) || '', msg.authToken);
            logDiag('PAIR', 'Saved persistent browser pairing token');
          }
          clearAlert();
          setStatus('ok', 'WEB');
          $('authBanner')?.classList.add('hidden');
          const status = `Connected to ${msg.hostName || 'PC'} (v${msg.version || '1.0.5'})`;
          if ($('pairStatus')) $('pairStatus').textContent = status;
          logDiag('WS', status);
          send({ t: 'telemetry' });
          acquireWakeLock();
        } else {
          if (lastHelloSentAuthToken) {
            clearAuthToken();
            logDiag('PAIR', 'Cleared rejected browser pairing token');
          }
          if (lastHelloUsedPin) {
            clearSavedPin();
            if ($('pinInput')) $('pinInput').value = '';
            if ($('quickPinInput')) $('quickPinInput').value = '';
            showAlert('Incorrect pairing code. Enter the current 4-digit code shown on your PC.');
          }
          lastHelloSentAuthToken = false;
          lastHelloUsedPin = false;
          setStatus('warn', 'PIN');
          $('authBanner')?.classList.remove('hidden');
          if ($('pairStatus')) $('pairStatus').textContent = 'Enter the 4-digit pairing code shown on your PC.';
        }
        refreshInfo();
      } else if (msg.t === 'pair_pending') {
        authenticated = false;
        showPending(msg.verifyCode, msg.timeoutSec);
      } else if (msg.t === 'pair_rejected') {
        authenticated = false;
        suppressReconnect = true;
        if (msg.reason === 'revoked' || msg.reason === 'blocked') {
          clearAuthToken();
        }
        clearPending();
        $('authBanner')?.classList.add('hidden');
        const txt = rejectedMessage(msg.reason);
        const tag = msg.reason === 'blocked' ? 'BLOCKED' : msg.reason === 'revoked' ? 'REVOKED' : 'DENIED';
        setStatus('err', tag);
        if ($('pairStatus')) $('pairStatus').textContent = txt;
        showAlert(txt);
        logDiag('PAIR', txt);
        if (myWs.readyState === WebSocket.OPEN || myWs.readyState === WebSocket.CONNECTING) {
          myWs.close();
        }
      } else if (msg.t === 'handoff_ticket' && msg.ticket) {
        if (handoffTimer) { clearTimeout(handoffTimer); handoffTimer = null; }
        const port = msg.httpsPort || (activeHostInfo && activeHostInfo.httpsPort);
        if (port) {
          location.href = `https://${location.hostname}:${port}/#pair=${encodeURIComponent(msg.ticket)}`;
        }
      } else if (msg.t === 'pong' && typeof msg.ts === 'number') {
        lastPongAt = Date.now();
        const rtt = Math.max(0, Date.now() - msg.ts);
        if ($('rttBadge')) $('rttBadge').textContent = `${rtt}ms`;
      } else if (msg.t === 'telemetry') {
        if ($('infoCpuRam')) $('infoCpuRam').textContent = `${msg.cpu ?? '-'}% CPU / ${msg.ram ?? '-'}% RAM`;
        if ($('infoPcBat')) $('infoPcBat').textContent = msg.bat >= 0 ? `${msg.bat}%${msg.ac ? ' (AC)' : ''}` : 'Desktop (AC)';
        if ($('infoActiveApp')) $('infoActiveApp').textContent = (msg.app || '-') + (msg.elevated ? ' (Elevated)' : '');
        const appName = (msg.app || '').trim();
        if (appName !== activeForegroundApp) {
          activeForegroundApp = appName;
          renderAppProfiles();
        }
      } else if (msg.t === 'clipboard') {
        handleIncomingClipboard(msg.text || '');
      } else if (msg.t === 'clip_ack') {
        if ($('clipStatus')) $('clipStatus').textContent = msg.ok ? 'Pushed to PC clipboard' : 'Clipboard write blocked';
        showToast(msg.ok ? 'Pushed to PC clipboard' : 'Clipboard write blocked');
      } else if (msg.t === 'error') {
        if (msg.code === 'AUTH_REQUIRED') {
          clearPending();
          $('authBanner')?.classList.remove('hidden');
          setStatus('warn', 'PIN');
          showAlert('Enter the 4-digit pairing code shown on your PC.');
        } else if (msg.code === 'RATE_LIMITED') {
          suppressReconnect = true;
          setStatus('warn', 'WAIT');
          showAlert('Too many wrong codes. Wait a moment and tap Connect to try again.');
        } else if (msg.msg || msg.code) {
          showAlert(msg.msg || `Request rejected (${msg.code}).`);
        }
        logDiag('ERR', msg.code || msg.msg || 'error');
      }
    };

    myWs.onclose = () => {
      if (ws !== myWs) return;
      authenticated = false;
      releaseAllInputs();
      stopGyroAir(true);
      stopTilt(true);
      clearPending();
      if (pingTimer) { clearInterval(pingTimer); pingTimer = null; }
      setStatus('err', 'OFF');
      if ($('rttBadge')) $('rttBadge').textContent = '--ms';
      if (suppressReconnect) {
        if ($('pairStatus') && !$('pairStatus').textContent) {
          $('pairStatus').textContent = 'Tap Connect to pair again.';
        }
        return;
      }
      scheduleReconnect();
    };

    myWs.onerror = () => {
      if (ws !== myWs) return;
      setStatus('err', 'ERR');
    };
  }

  async function refreshInfo() {
    const ctrl = typeof AbortController !== 'undefined' ? new AbortController() : null;
    const timer = ctrl ? setTimeout(() => ctrl.abort(), 4000) : null;
    try {
      const res = await fetch('/api/info', ctrl ? { signal: ctrl.signal } : undefined);
      if (!res.ok) return;
      const info = await res.json();
      activeHostInfo = info;
      if ($('infoHost')) $('infoHost').textContent = info.hostName || '-';
      if ($('infoOs')) $('infoOs').textContent = `${info.os || 'windows'} v${info.version || '1.0.5'}`;
      if ($('infoLan')) $('infoLan').textContent = (info.lanIps && info.lanIps.length) ? info.lanIps.join(', ') : '-';
      if ($('infoTs')) $('infoTs').textContent = info.tailscaleIp || 'Not detected';
      if ($('infoGamepad')) $('infoGamepad').textContent = info.vigem ? `ViGEmBus (${info.gamepadMode})` : `Keyboard (${info.gamepadMode})`;
      if ($('gameNote')) $('gameNote').textContent = info.vigem ? 'ViGEmBus ready.' : 'Keyboard mapping active when ViGEmBus is not installed.';
      updateHttpsBanner();
    } catch {}
    finally {
      if (timer) clearTimeout(timer);
    }
  }

  // ===== Safety Release-All =====
  function emitHeldKeys(extraMod) {
    let mod = extraMod || 0;
    const keys = [];
    for (const k of [...activePaddleKeys.values(), ...activeRemapKeys.values()]) {
      mod |= k.mod || 0;
      if (k.hid && !keys.includes(k.hid) && keys.length < 6) keys.push(k.hid);
    }
    if (keys.length > 0 || mod !== 0 || latchedMod !== 0) mod |= latchedMod;
    send({ t: 'key', mod, keys });
  }

  function releaseAllInputs() {
    stopGyroAir(true);
    stopTilt(true);
    stopMomentum();
    if (pinchRestoreTimer) { clearTimeout(pinchRestoreTimer); pinchRestoreTimer = null; }
    if (gpTimer) { clearInterval(gpTimer); gpTimer = null; }
    padPointers.clear();
    padPrevPinch = null;
    padDragLock = false;
    padMaxFingers = 0;
    edgePid = null;
    if (touchpad) touchpad.classList.remove('active', 'drag');
    if (scrollStrip) scrollStrip.classList.remove('active');
    if (scrollThumb) scrollThumb.classList.add('hidden');
    if (reticleLayer) reticleLayer.replaceChildren();
    document.querySelectorAll('.tp-glow').forEach((g) => { g.style.opacity = '0'; });
    document.querySelectorAll('.steam-trackpad.active').forEach((p) => p.classList.remove('active'));
    activeDpadPointers.clear();
    dpadBtnX = 0; dpadBtnY = 0; padDpadX = 0; padDpadY = 0;
    activePaddleMouse.clear();
    if (mouseButtons !== 0) {
      mouseButtons = 0;
      send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: 0 });
    }
    document.querySelectorAll('.hold-btn.pressed').forEach((b) => b.classList.remove('pressed'));
    if (activePaddleKeys.size > 0 || activeRemapKeys.size > 0 || latchedMod !== 0) {
      activePaddleKeys.clear();
      activeRemapKeys.clear();
      latchedMod = 0;
      send({ t: 'key', mod: 0, keys: [] });
    }
    syncModButtons();
    if (gpState.btn || gpState.lx || gpState.ly || gpState.rx || gpState.ry || gpState.lt || gpState.rt || gpState.dx || gpState.dy) {
      gpState = { lx: 0, ly: 0, rx: 0, ry: 0, lt: 0, rt: 0, dx: 0, dy: 0, btn: 0 };
      gpSeq += 1;
      send({ t: 'gamepad', seq: gpSeq, ...gpState });
    }
    document.querySelectorAll('.pressed').forEach((b) => b.classList.remove('pressed'));
    document.querySelectorAll('.stick-knob').forEach((k) => { k.style.transform = ''; });
    updatePadHud('READY', 0);
  }

  // ===== Tab Navigation =====
  function switchTab(name) {
    releaseAllInputs();
    document.querySelectorAll('.tab').forEach((t) => {
      const on = t.dataset.tab === name;
      t.classList.toggle('active', on);
      t.setAttribute('aria-selected', on ? 'true' : 'false');
    });
    document.querySelectorAll('.panel').forEach((p) => {
      p.classList.toggle('active', p.id === `panel-${name}`);
    });
    tick(false);
  }
  document.querySelectorAll('.tab').forEach((t) => t.addEventListener('click', () => switchTab(t.dataset.tab)));
  $('transportPill')?.addEventListener('click', () => switchTab('link'));
  $('brandBadge')?.addEventListener('click', () => switchTab('pad'));

  // ===== OLED Dim & Battery =====
  function toggleOled(force) {
    const scrim = $('oledScrim');
    const btn = $('oledBtn');
    const active = force !== undefined ? force : scrim.classList.contains('hidden');
    scrim.classList.toggle('hidden', !active);
    btn.setAttribute('aria-pressed', active ? 'true' : 'false');
  }
  $('oledBtn')?.addEventListener('click', () => toggleOled());
  $('oledScrim')?.addEventListener('click', () => toggleOled(false));
  $('oledScrim')?.addEventListener('keydown', (e) => { if (e.key === 'Enter' || e.key === ' ') toggleOled(false); });

  if (navigator.getBattery) {
    navigator.getBattery().then((bat) => {
      const upd = () => {
        const pct = Math.round(bat.level * 100);
        const pill = $('battPill');
        if ($('battText')) $('battText').textContent = `${pct}%`;
        if (pill) {
          pill.classList.toggle('low', pct <= 15);
          pill.classList.toggle('mid', pct > 15 && pct <= 35);
        }
      };
      upd();
      bat.addEventListener('levelchange', upd);
      bat.addEventListener('chargingchange', upd);
    }).catch(() => {});
  }

  // ===== Reusable Modal Sheet =====
  function openModal(title, bodyBuilder, footButtons) {
    $('modalTitle').textContent = title;
    const body = $('modalBody');
    const foot = $('modalFoot');
    body.replaceChildren();
    foot.replaceChildren();
    bodyBuilder(body);
    for (const btn of footButtons) {
      const b = el('button', `hw-btn sm ${btn.cls || ''}`, btn.label);
      b.type = 'button';
      b.addEventListener('click', btn.onClick);
      foot.appendChild(b);
    }
    $('modalBackdrop').classList.remove('hidden');
  }
  function closeModal() { $('modalBackdrop').classList.add('hidden'); }
  $('modalCloseBtn')?.addEventListener('click', closeModal);
  $('modalBackdrop')?.addEventListener('click', (e) => {
    if (e.target === $('modalBackdrop')) closeModal();
  });

  // ===== Key / Chord Helpers (Matches Android HidCharMap + ActionSequenceParser) =====
  const NAMED_KEYS = {
    esc: 0x29, escape: 0x29, enter: 0x28, return: 0x28, tab: 0x2B,
    backspace: 0x2A, bksp: 0x2A, space: 0x2C, spc: 0x2C, del: 0x4C, delete: 0x4C,
    insert: 0x49, ins: 0x49, home: 0x4A, end: 0x4D, pgup: 0x4B, pageup: 0x4B,
    pgdn: 0x4E, pagedown: 0x4E, right: 0x4F, left: 0x50, down: 0x51, up: 0x52,
    prtscr: 0x46, printscreen: 0x46, psc: 0x46,
    '-': 0x2D, '=': 0x2E, '+': 0x2E, '[': 0x2F, ']': 0x30, '\\': 0x31, ';': 0x33, "'": 0x34,
    '`': 0x35, ',': 0x36, '.': 0x37, '/': 0x38,
  };
  for (let i = 0; i < 26; i++) NAMED_KEYS[String.fromCharCode(97 + i)] = 0x04 + i;
  for (let i = 1; i <= 9; i++) NAMED_KEYS[String(i)] = 0x1E + (i - 1);
  NAMED_KEYS['0'] = 0x27;
  for (let i = 1; i <= 12; i++) NAMED_KEYS[`f${i}`] = 0x3A + (i - 1);

  const MOD_NAMES = { ctrl: 1, control: 1, lctrl: 1, mod: 1, shift: 2, shf: 2, lshift: 2, alt: 4, lalt: 4, win: 8, super: 8, meta: 8, gui: 8, cmd: 8 };
  const CONSUMER_MAP = {
    MUTE: 226, VOL_MUTE: 226, VOL_DOWN: 234, VOLUME_DOWN: 234, VOLDN: 234,
    VOL_UP: 233, VOLUME_UP: 233, VOLUP: 233, PREV: 182, PREV_TRACK: 182,
    PLAY_PAUSE: 205, PLAYPAUSE: 205, PLAY: 205, NEXT: 181, NEXT_TRACK: 181,
    BRIGHT_DOWN: 112, BRIGHTNESS_DOWN: 112, BRIGHT_UP: 111, BRIGHTNESS_UP: 111,
  };
  const MOUSE_ALIAS = { CLICK_LEFT: 1, LCLICK: 1, CLICK_RIGHT: 2, RCLICK: 2, CLICK_MIDDLE: 4, MCLICK: 4, CLICK_BACK: 8, CLICK_FWD: 16 };

  function tapHidKey(hid, mod, keepLatch) {
    const useMod = (mod || 0) | latchedMod;
    const seq = ++keyTapSeq;
    const heldMod = () => {
      let m = latchedMod;
      for (const k of [...activePaddleKeys.values(), ...activeRemapKeys.values()]) m |= k.mod || 0;
      return m;
    };
    const heldKeys = () => {
      const ks = [];
      for (const k of [...activePaddleKeys.values(), ...activeRemapKeys.values()]) {
        if (k.hid && !ks.includes(k.hid) && ks.length < 6) ks.push(k.hid);
      }
      return ks;
    };
    const downKeys = heldKeys();
    if (hid && !downKeys.includes(hid) && downKeys.length < 6) downKeys.push(hid);
    send({ t: 'key', mod: heldMod() | useMod, keys: downKeys });
    setTimeout(() => {
      if (seq === keyTapSeq) {
        send({ t: 'key', mod: heldMod(), keys: heldKeys() });
      }
    }, 32);
    if (!keepLatch && latchedMod !== 0) {
      latchedMod = 0;
      syncModButtons();
    }
    tick(true);
  }

  function parseToken(raw) {
    const t = raw.trim();
    if (!t) return null;
    const dm = /^(?:(?:delay|wait):)?(\d+)(ms|s)$/i.exec(t);
    if (dm) return { kind: 'delay', ms: Math.min(60000, Number(dm[1]) * (dm[2].toLowerCase() === 's' ? 1000 : 1)) };
    const up = t.toUpperCase().replace(/[-\s]+/g, '_');
    if (up === 'SLEEP') return { kind: 'system', cmd: 'sleep' };
    if (CONSUMER_MAP[up]) return { kind: 'consumer', id: CONSUMER_MAP[up] };
    if (MOUSE_ALIAS[up]) return { kind: 'click', btn: MOUSE_ALIAS[up] };

    let parts;
    if (t === '+') {
      parts = ['+'];
    } else if (t.endsWith('++')) {
      parts = t.slice(0, -2).split('+').map((s) => s.trim()).filter(Boolean).concat('+');
    } else {
      parts = t.split('+').map((s) => s.trim()).filter(Boolean);
    }
    let mod = 0;
    const keys = [];
    for (const p of parts) {
      const low = p.toLowerCase();
      if (MOD_NAMES[low]) { mod |= MOD_NAMES[low]; continue; }
      const h = NAMED_KEYS[low];
      if (h !== undefined) {
        if (low === '+') mod |= 2;
        if (!keys.includes(h) && keys.length < 6) keys.push(h);
      } else {
        return null;
      }
    }
    if (!mod && keys.length === 0) return null;
    return { kind: 'key', mod, keys };
  }

  function parseMacroSequence(raw) {
    const steps = [];
    let buf = '';
    const flush = () => { if (buf) { steps.push({ kind: 'text', text: buf }); buf = ''; } };
    for (let i = 0; i < raw.length; i++) {
      const ch = raw[i];
      if (ch === '{') {
        if (raw[i + 1] === '{') { buf += '{'; i++; continue; }
        const close = raw.indexOf('}', i + 1);
        if (close === -1) { buf += raw.slice(i); break; }
        const tok = raw.slice(i + 1, close);
        const step = parseToken(tok);
        if (step) { flush(); steps.push(step); }
        else buf += `{${tok}}`;
        i = close;
      } else if (ch === '}' && raw[i + 1] === '}') {
        buf += '}'; i++;
      } else {
        buf += ch;
      }
    }
    flush();
    return steps;
  }

  const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
  let macroRunSeq = 0;
  function cancelRunningMacro() {
    macroRunSeq += 1;
  }
  async function runMacroSequence(raw, label) {
    const steps = parseMacroSequence(raw);
    if (steps.length === 0) return;
    const runId = ++macroRunSeq;
    tick(false);
    logDiag('MACRO', `${label || 'Run'}: ${raw}`);
    for (const s of steps) {
      if (runId !== macroRunSeq) return;
      if (s.kind === 'text') send({ t: 'text', s: s.text });
      else if (s.kind === 'system') send({ t: 'system', cmd: s.cmd });
      else if (s.kind === 'consumer') send({ t: 'consumer', id: s.id });
      else if (s.kind === 'click') {
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons | s.btn });
        await sleep(30);
        if (runId !== macroRunSeq) {
          send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
          return;
        }
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
      } else if (s.kind === 'key') {
        send({ t: 'key', mod: s.mod, keys: s.keys });
        await sleep(45);
        send({ t: 'key', mod: 0, keys: [] });
        await sleep(25);
      } else if (s.kind === 'delay') {
        let remaining = Math.min(60000, Math.max(0, s.ms));
        while (remaining > 0) {
          if (runId !== macroRunSeq) return;
          const chunk = Math.min(100, remaining);
          await sleep(chunk);
          remaining -= chunk;
        }
      }
    }
  }

  function runChipToken(chip) {
    const wrapped = chip.startsWith('{') ? chip : `{${chip}}`;
    runMacroSequence(wrapped, chip);
  }

  // ===== 1. PAD TAB (TouchpadScreen.kt) =====
  const touchpad = $('touchpad');
  const gestureBadge = $('gestureBadge');
  const pointerBadge = $('pointerBadge');
  const reticleLayer = $('reticleLayer');
  const padHint = $('padHint');

  function updatePadHud(label, count) {
    if (gestureBadge) gestureBadge.textContent = label;
    if (pointerBadge) {
      pointerBadge.textContent = `${count}F`;
      pointerBadge.classList.toggle('hidden', count === 0);
    }
    if (padHint) padHint.style.opacity = count > 0 ? '0.18' : '1';
  }

  const padPointers = new Map();
  let padMaxFingers = 0;
  let padStartTime = 0;
  let padTravel = 0;
  let padAccX = 0, padAccY = 0, padScrollX = 0, padScrollY = 0, padPinch = 0;
  let padPrevPinch = null;
  let padDragLock = false;
  let padLastTapTime = 0;
  let padLastTapPos = { x: 0, y: 0 };
  let pad3Dx = 0, pad3Dy = 0, pad3Fired = false;
  let padMomentumTimer = null;
  let padLastVelY = 0, padLastScrollTs = 0;

  function renderReticles() {
    if (!reticleLayer) return;
    reticleLayer.replaceChildren();
    const rect = touchpad.getBoundingClientRect();
    for (const p of padPointers.values()) {
      const ring = el('div', 'touch-reticle');
      ring.style.left = `${p.x - rect.left}px`;
      ring.style.top = `${p.y - rect.top}px`;
      reticleLayer.appendChild(ring);
    }
  }

  function stopMomentum() {
    if (padMomentumTimer) { clearInterval(padMomentumTimer); padMomentumTimer = null; }
  }

  touchpad.addEventListener('pointerdown', (e) => {
    stopMomentum();
    touchpad.setPointerCapture(e.pointerId);
    const now = Date.now();
    if (padPointers.size === 0) {
      padMaxFingers = 1;
      padStartTime = now;
      padTravel = 0;
      padAccX = padAccY = padScrollX = padScrollY = padPinch = pad3Dx = pad3Dy = 0;
      padPrevPinch = null;
      pad3Fired = false;
      padLastVelY = 0;
      if (now - padLastTapTime < 260 && Math.hypot(e.clientX - padLastTapPos.x, e.clientY - padLastTapPos.y) < 42) {
        padDragLock = true;
        mouseButtons |= 1;
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
        touchpad.classList.add('drag');
        updatePadHud('DRAG HOLD', 1);
        tick(false);
      } else {
        updatePadHud('1F MOVE', 1);
      }
    } else {
      padMaxFingers = Math.max(padMaxFingers, padPointers.size + 1);
      if (padDragLock) {
        padDragLock = false;
        mouseButtons &= ~1;
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
        touchpad.classList.remove('drag');
      }
      padPrevPinch = null;
      updatePadHud(padMaxFingers >= 3 ? '3F SWIPE' : '2F SCROLL', padPointers.size + 1);
    }
    padPointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    touchpad.classList.add('active');
    renderReticles();
  });

  touchpad.addEventListener('pointermove', (e) => {
    const prev = padPointers.get(e.pointerId);
    if (!prev) return;
    const rawDx = e.clientX - prev.x;
    const rawDy = e.clientY - prev.y;
    padPointers.set(e.pointerId, { x: e.clientX, y: e.clientY });
    const count = padPointers.size;

    if (count === 1 && padMaxFingers < 3) {
      padTravel += Math.hypot(rawDx, rawDy);
      padAccX += rawDx * settings.sens * 1.15;
      padAccY += rawDy * settings.sens * 1.15;
      const dx = Math.trunc(padAccX);
      const dy = Math.trunc(padAccY);
      if (dx || dy) {
        padAccX -= dx; padAccY -= dy;
        send({ t: 'mouse', dx, dy, wheel: 0, pan: 0, btn: mouseButtons });
      }
    } else if (count >= 3) {
      pad3Dx += rawDx / count;
      pad3Dy += rawDy / count;
      if (!pad3Fired && Math.hypot(pad3Dx, pad3Dy) > 56) {
        pad3Fired = true;
        if (Math.abs(pad3Dy) > Math.abs(pad3Dx)) {
          runMacroSequence(pad3Dy < 0 ? '{Win+Tab}' : '{Win+D}', pad3Dy < 0 ? 'Task View' : 'Desktop');
        } else {
          runMacroSequence(pad3Dx < 0 ? '{Ctrl+Win+Right}' : '{Ctrl+Win+Left}', 'Switch Desktop');
        }
        updatePadHud('3F SWIPE', count);
      }
    } else if (count === 2) {
      const pts = [...padPointers.values()];
      const dist = Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
      if (padPrevPinch !== null) {
        const dDist = dist - padPrevPinch;
        if (Math.abs(dDist) > 1.5) {
          padPinch += dDist * 0.04;
          const step = Math.trunc(padPinch);
          if (step) {
            padPinch -= step;
            emitHeldKeys(1 | latchedMod);
            send({ t: 'mouse', dx: 0, dy: 0, wheel: step, pan: 0, btn: mouseButtons });
            if (pinchRestoreTimer) clearTimeout(pinchRestoreTimer);
            pinchRestoreTimer = setTimeout(() => {
              pinchRestoreTimer = null;
              emitHeldKeys(0);
            }, 60);
            updatePadHud('PINCH ZOOM', 2);
          }
        }
      }
      padPrevPinch = dist;
      padScrollY += (-rawDy) * settings.scrollSens * 0.06;
      padScrollX += (rawDx) * settings.scrollSens * 0.05;
      const wheel = Math.trunc(padScrollY);
      const pan = Math.trunc(padScrollX);
      if (wheel || pan) {
        padScrollY -= wheel; padScrollX -= pan;
        send({ t: 'mouse', dx: 0, dy: 0, wheel, pan, btn: mouseButtons });
        padLastVelY = wheel;
        padLastScrollTs = Date.now();
        updatePadHud('2F SCROLL', 2);
      }
    }
    renderReticles();
  });

  function endPadPointer(e) {
    if (!padPointers.has(e.pointerId)) return;
    padPointers.delete(e.pointerId);
    renderReticles();
    if (padPointers.size > 0) return;

    if (pinchRestoreTimer) {
      clearTimeout(pinchRestoreTimer);
      pinchRestoreTimer = null;
      emitHeldKeys(0);
    }
    touchpad.classList.remove('active');
    const dur = Date.now() - padStartTime;
    if (padDragLock) {
      padDragLock = false;
      mouseButtons &= ~1;
      send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
      touchpad.classList.remove('drag');
    } else if (e.type === 'pointerup' && dur < 220 && padTravel < 12) {
      if (padMaxFingers === 2) {
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons | 2 });
        setTimeout(() => send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons }), 28);
        tick(false);
      } else if (padMaxFingers === 1) {
        padLastTapTime = Date.now();
        padLastTapPos = { x: e.clientX, y: e.clientY };
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons | 1 });
        setTimeout(() => send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons }), 28);
      }
    } else if (padMaxFingers === 2 && Math.abs(padLastVelY) >= 1 && Date.now() - padLastScrollTs < 120) {
      let vel = padLastVelY * 0.9;
      padMomentumTimer = setInterval(() => {
        if (Math.abs(vel) < 0.35) { stopMomentum(); return; }
        const step = Math.round(vel);
        if (step !== 0) send({ t: 'mouse', dx: 0, dy: 0, wheel: step, pan: 0, btn: mouseButtons });
        vel *= 0.82;
      }, 32);
    }
    updatePadHud(gyroAirActive ? 'GYRO AIR' : 'READY', 0);
  }
  touchpad.addEventListener('pointerup', endPadPointer);
  touchpad.addEventListener('pointercancel', endPadPointer);
  touchpad.addEventListener('lostpointercapture', endPadPointer);

  // Right-edge scroll strip
  const scrollStrip = $('scrollStrip');
  const scrollThumb = $('scrollThumb');
  let edgePid = null, edgePrevY = 0, edgeAcc = 0;
  scrollStrip.addEventListener('pointerdown', (e) => {
    if (edgePid !== null) return;
    edgePid = e.pointerId;
    edgePrevY = e.clientY;
    edgeAcc = 0;
    scrollStrip.setPointerCapture(e.pointerId);
    scrollStrip.classList.add('active');
    scrollThumb.classList.remove('hidden');
    const r = scrollStrip.getBoundingClientRect();
    scrollThumb.style.top = `${Math.max(4, Math.min(r.height - 28, e.clientY - r.top - 12))}px`;
    updatePadHud('EDGE SCROLL', 1);
    tick(false);
  });
  scrollStrip.addEventListener('pointermove', (e) => {
    if (e.pointerId !== edgePid) return;
    const dy = edgePrevY - e.clientY;
    edgePrevY = e.clientY;
    const r = scrollStrip.getBoundingClientRect();
    scrollThumb.style.top = `${Math.max(4, Math.min(r.height - 28, e.clientY - r.top - 12))}px`;
    edgeAcc += dy * settings.scrollSens * 0.08;
    const wheel = Math.trunc(edgeAcc);
    if (wheel) {
      edgeAcc -= wheel;
      send({ t: 'mouse', dx: 0, dy: 0, wheel, pan: 0, btn: mouseButtons });
    }
  });
  const endEdge = (e) => {
    if (e.pointerId !== edgePid) return;
    edgePid = null;
    scrollStrip.classList.remove('active');
    scrollThumb.classList.add('hidden');
    updatePadHud(gyroAirActive ? 'GYRO AIR' : 'READY', 0);
  };
  scrollStrip.addEventListener('pointerup', endEdge);
  scrollStrip.addEventListener('pointercancel', endEdge);
  scrollStrip.addEventListener('lostpointercapture', endEdge);

  // Primary hold mouse buttons [L][M][R]
  document.querySelectorAll('.hold-btn[data-btn]').forEach((btn) => {
    const bit = Number(btn.dataset.btn);
    let pid = null;
    btn.addEventListener('pointerdown', (e) => {
      if (pid !== null) return;
      pid = e.pointerId;
      btn.setPointerCapture(e.pointerId);
      btn.classList.add('pressed');
      mouseButtons |= bit;
      send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
      tick(false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      btn.classList.remove('pressed');
      mouseButtons &= ~bit;
      send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
    };
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  document.querySelectorAll('[data-quick-btn]').forEach((btn) => {
    const bit = Number(btn.dataset.quickBtn);
    btn.addEventListener('click', () => {
      send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons | bit });
      setTimeout(() => send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons }), 28);
      tick(false);
    });
  });

  // Sensitivity controls synced between PAD and LINK tabs
  function applySensUI() {
    if ($('sensSlider')) $('sensSlider').value = String(settings.sens);
    if ($('sensVal')) $('sensVal').textContent = `${settings.sens.toFixed(1)}×`;
    if ($('linkSensSlider')) $('linkSensSlider').value = String(settings.sens);
    if ($('linkSensVal')) $('linkSensVal').textContent = `${settings.sens.toFixed(1)}×`;
    if ($('scrollSensSlider')) $('scrollSensSlider').value = String(settings.scrollSens);
    if ($('scrollSensVal')) $('scrollSensVal').textContent = `${settings.scrollSens.toFixed(1)}×`;
  }
  applySensUI();
  ['sensSlider', 'linkSensSlider'].forEach((id) => {
    $(id)?.addEventListener('input', (e) => {
      settings.sens = Number(e.target.value);
      applySensUI();
      persistSettings();
    });
  });
  $('scrollSensSlider')?.addEventListener('input', (e) => {
    settings.scrollSens = Number(e.target.value);
    applySensUI();
    persistSettings();
  });
  $('padSensToggle')?.addEventListener('click', () => {
    const d = $('padSensDrawer');
    const open = d.classList.toggle('hidden');
    $('padSensToggle').setAttribute('aria-expanded', open ? 'false' : 'true');
  });

  // ===== Gyro Air-Mouse & Tilt Steering (Secure Context + Orientation-aware + Watchdog) =====
  let gyroAirActive = false;
  let gyroBiasSamples = [];
  let gyroBiasX = 0, gyroBiasY = 0;
  let gyroAccX = 0, gyroAccY = 0;
  let gyroLastTs = 0;
  let gyroValidCount = 0;
  let gyroWatchdog = null;

  let tiltActive = false;
  let tiltZero = 0, tiltHasZero = false;
  let tiltRefQuat = null;
  let tiltLastUnwrapped = 0, tiltHasUnwrapped = false;
  let tiltLastNorm = 0;
  let tiltValidCount = 0;
  let tiltWatchdog = null;

  function createOneEuroFilter(minCutoff = 1.2, beta = 0.03, dCutoff = 1.0) {
    let xPrev = 0, dxPrev = 0, lastTs = 0, init = false;
    const alpha = (fc, dt) => {
      const tau = 1 / (2 * Math.PI * Math.max(1e-3, fc));
      return 1 / (1 + tau / dt);
    };
    return {
      reset(v = 0) { xPrev = v; dxPrev = 0; lastTs = 0; init = false; },
      filter(val, tsMs) {
        if (!Number.isFinite(val)) return xPrev;
        if (!init) { xPrev = val; dxPrev = 0; lastTs = tsMs; init = true; return val; }
        if (tsMs <= lastTs) return xPrev;
        const dt = Math.min(0.2, (tsMs - lastTs) / 1000);
        if (dt <= 0) return xPrev;
        lastTs = tsMs;
        const dx = (val - xPrev) / dt;
        const aD = alpha(dCutoff, dt);
        const edx = aD * dx + (1 - aD) * dxPrev;
        dxPrev = edx;
        const fc = Math.max(1e-3, minCutoff + beta * Math.abs(edx));
        const a = alpha(fc, dt);
        xPrev = a * val + (1 - a) * xPrev;
        return xPrev;
      },
    };
  }

  const tiltFilter = createOneEuroFilter(1.2, 0.03, 1.0);

  function screenAngle() {
    if (screen.orientation && Number.isFinite(screen.orientation.angle)) {
      return ((screen.orientation.angle % 360) + 360) % 360;
    }
    if (typeof window.orientation === 'number' && Number.isFinite(window.orientation)) {
      return ((window.orientation % 360) + 360) % 360;
    }
    return 0;
  }

  function wrapDeg180(deg) {
    let d = ((deg + 180) % 360 + 360) % 360 - 180;
    if (d === -180 && deg > 0) d = 180;
    return d;
  }

  // W3C Z-X'-Y'' Euler (deg) -> unit quaternion [w, x, y, z] + screen orientation correction
  function eulerToScreenQuat(alphaDeg, betaDeg, gammaDeg, screenDeg) {
    const D2R = Math.PI / 180;
    const x = (Number.isFinite(betaDeg) ? betaDeg : 0) * D2R * 0.5;
    const y = (Number.isFinite(gammaDeg) ? gammaDeg : 0) * D2R * 0.5;
    const z = (Number.isFinite(alphaDeg) ? alphaDeg : 0) * D2R * 0.5;
    const cX = Math.cos(x), sX = Math.sin(x);
    const cY = Math.cos(y), sY = Math.sin(y);
    const cZ = Math.cos(z), sZ = Math.sin(z);
    const qw = cX * cY * cZ - sX * sY * sZ;
    const qx = sX * cY * cZ - cX * sY * sZ;
    const qy = cX * sY * cZ + sX * cY * sZ;
    const qz = cX * cY * sZ + sX * sY * cZ;
    // Post-multiply by Z(-screenDeg) so screen-normal Z aligns across portrait/landscape
    const halfS = -screenDeg * D2R * 0.5;
    const cs = Math.cos(halfS), ss = Math.sin(halfS);
    return [
      qw * cs - qz * ss,
      qx * cs + qy * ss,
      qy * cs - qx * ss,
      qz * cs + qw * ss,
    ];
  }

  // Gimbal-lock-free Swing-Twist angle (deg) around screen-normal Z relative to qRef
  function extractZTwistDeg(qRef, qCurr) {
    const rw = qRef[0], rx = -qRef[1], ry = -qRef[2], rz = -qRef[3];
    const cw = qCurr[0], cx = qCurr[1], cy = qCurr[2], cz = qCurr[3];
    let w = rw * cw - rx * cx - ry * cy - rz * cz;
    let z = rw * cz + rx * cy - ry * cx + rz * cw;
    if (w < 0) { w = -w; z = -z; }
    const norm = Math.hypot(w, z);
    if (norm < 1e-6) return 0;
    return -2 * Math.atan2(z / norm, w / norm) * (180 / Math.PI);
  }

  // Step-free deadzone + curve + game anti-deadzone compensation (matches MotionFilter.kt)
  function applySteeringCurveWeb(angleDeg, maxAngleDeg = 38, deadzoneDeg = 1.5, exponent = 1.15, antiDeadzone = 0.22, blendWidth = 0.03) {
    if (!Number.isFinite(angleDeg)) return 0;
    const v = Math.max(-1, Math.min(1, angleDeg / maxAngleDeg));
    const mag = Math.abs(v);
    const dz = deadzoneDeg / maxAngleDeg;
    if (mag <= dz) return 0;
    const u = Math.max(0, Math.min(1, (mag - dz) / (1 - dz)));
    const curved = Math.pow(u, exponent);
    let shaped = curved;
    if (antiDeadzone > 0) {
      const lifted = antiDeadzone + (1 - antiDeadzone) * curved;
      if (blendWidth > 1e-4 && u < blendWidth) {
        const t = u / blendWidth;
        shaped = (t * t * (3 - 2 * t)) * lifted;
      } else {
        shaped = lifted;
      }
    }
    return +(Math.sign(v) * Math.max(0, Math.min(1, shaped))).toFixed(3);
  }

  function mapAirRates(beta, gamma, angle) {
    // Returns [yawScreenRight, pitchScreenDown] in deg/s
    if (angle === 90) return [beta, -gamma];
    if (angle === 270) return [-beta, gamma];
    if (angle === 180) return [-gamma, -beta];
    return [gamma, beta];
  }

  function stopGyroAir(silent) {
    if (gyroWatchdog) { clearTimeout(gyroWatchdog); gyroWatchdog = null; }
    const wasActive = gyroAirActive;
    gyroAirActive = false;
    gyroBiasSamples = [];
    gyroAccX = 0;
    gyroAccY = 0;
    gyroLastTs = 0;
    gyroValidCount = 0;
    window.removeEventListener('devicemotion', onMotionEvent);
    if (touchpad) touchpad.classList.remove('gyro');
    if ($('padGyroBtn')) $('padGyroBtn').setAttribute('aria-pressed', 'false');
    if ($('padGyroLabel')) $('padGyroLabel').textContent = 'GYRO AIR';
    if ($('padGyroLed')) $('padGyroLed').classList.add('hidden');
    if ($('padGyroCalBtn')) $('padGyroCalBtn').classList.add('hidden');
    if (wasActive && !silent) updatePadHud('READY', padPointers.size);
  }

  function stopTilt(silent) {
    if (tiltWatchdog) { clearTimeout(tiltWatchdog); tiltWatchdog = null; }
    const wasActive = tiltActive;
    tiltActive = false;
    tiltHasZero = false;
    tiltZero = 0;
    tiltRefQuat = null;
    tiltLastUnwrapped = 0;
    tiltHasUnwrapped = false;
    tiltFilter.reset(0);
    tiltValidCount = 0;
    window.removeEventListener('deviceorientation', onOrientEvent);
    if ($('gameGyroBtn')) $('gameGyroBtn').setAttribute('aria-pressed', 'false');
    if ($('tiltHud')) $('tiltHud').classList.add('hidden');
    if (wasActive || tiltLastNorm !== 0) {
      tiltLastNorm = 0;
      gpState.lx = 0;
      if (!silent) {
        pushGamepad();
        ensureGamepadLoop();
      }
    }
  }

  function onMotionEvent(ev) {
    if (!gyroAirActive) return;
    const rr = ev.rotationRate;
    if (!rr || !Number.isFinite(rr.beta) || !Number.isFinite(rr.gamma)) return;
    const [rx, ry] = mapAirRates(rr.beta, rr.gamma, screenAngle());
    if (!Number.isFinite(rx) || !Number.isFinite(ry)) return;

    gyroValidCount += 1;
    if (gyroWatchdog) { clearTimeout(gyroWatchdog); gyroWatchdog = null; }

    const now = performance.now();
    let dtSec = 0.016;
    if (Number.isFinite(ev.interval) && ev.interval > 0) {
      dtSec = ev.interval > 1 ? ev.interval / 1000 : ev.interval;
    } else if (gyroLastTs > 0) {
      dtSec = (now - gyroLastTs) / 1000;
    }
    gyroLastTs = now;
    dtSec = Math.max(0.004, Math.min(0.05, dtSec));

    if (gyroBiasSamples.length < 10) {
      gyroBiasSamples.push([rx, ry]);
      if (gyroBiasSamples.length === 10) {
        let sx = 0, sy = 0;
        for (const [bx, by] of gyroBiasSamples) { sx += bx; sy += by; }
        gyroBiasX = sx / 10;
        gyroBiasY = sy / 10;
        gyroAccX = 0;
        gyroAccY = 0;
        updatePadHud('GYRO AIR', padPointers.size);
      }
      return;
    }

    let rateX = rx - gyroBiasX;
    let rateY = ry - gyroBiasY;
    // Jibb Smart tightening threshold (smoothly scales tremor without hard dead stop)
    const tighten = 1.6;
    const mag = Math.hypot(rateX, rateY);
    if (mag < 1e-4) return;
    if (mag < tighten) {
      const s = mag / tighten;
      rateX *= s;
      rateY *= s;
    }

    const scale = 6.2 * settings.sens * dtSec;
    gyroAccX += rateX * scale;
    gyroAccY -= rateY * scale;
    const dx = Math.trunc(gyroAccX);
    const dy = Math.trunc(gyroAccY);
    if (dx || dy) {
      gyroAccX -= dx;
      gyroAccY -= dy;
      send({ t: 'mouse', dx, dy, wheel: 0, pan: 0, btn: mouseButtons });
    }
  }

  function onOrientEvent(ev) {
    if (!tiltActive) return;
    if (!Number.isFinite(ev.beta) || !Number.isFinite(ev.gamma)) return;
    const angle = screenAngle();
    const qCurr = eulerToScreenQuat(ev.alpha ?? 0, ev.beta, ev.gamma, angle);

    tiltValidCount += 1;
    if (tiltWatchdog) { clearTimeout(tiltWatchdog); tiltWatchdog = null; }

    const now = performance.now();
    if (!tiltHasZero || !tiltRefQuat) {
      tiltRefQuat = qCurr;
      tiltHasZero = true;
      tiltLastUnwrapped = 0;
      tiltHasUnwrapped = true;
      tiltFilter.reset(0);
      tiltLastNorm = 0;
      if ($('tiltAngleText')) $('tiltAngleText').textContent = 'STEER 0° • 0%';
      return;
    }
    const rawDeg = extractZTwistDeg(tiltRefQuat, qCurr);
    const unwrapped = tiltHasUnwrapped ? tiltLastUnwrapped + wrapDeg180(rawDeg - tiltLastUnwrapped) : rawDeg;
    tiltLastUnwrapped = unwrapped;
    tiltHasUnwrapped = true;
    const filteredDeg = wrapDeg180(tiltFilter.filter(unwrapped, now));
    const norm = applySteeringCurveWeb(filteredDeg, 38, 1.5, 1.15, 0.22, 0.03);
    if ($('tiltAngleText')) {
      const sDeg = Math.round(filteredDeg);
      const sPct = Math.round(norm * 100);
      $('tiltAngleText').textContent = `STEER ${sDeg >= 0 ? '+' : ''}${sDeg}° • ${sPct >= 0 ? '+' : ''}${sPct}%`;
    }
    if (Math.abs(norm - tiltLastNorm) >= 0.012 || (norm === 0 && tiltLastNorm !== 0)) {
      tiltLastNorm = norm;
      gpState.lx = norm;
      pushGamepad();
      ensureGamepadLoop();
    }
  }

  async function requestDeviceMotionPermission() {
    if (typeof DeviceMotionEvent !== 'undefined' && typeof DeviceMotionEvent.requestPermission === 'function') {
      const r = await DeviceMotionEvent.requestPermission();
      return r === 'granted';
    }
    return true;
  }

  async function requestDeviceOrientationPermission() {
    if (typeof DeviceOrientationEvent !== 'undefined' && typeof DeviceOrientationEvent.requestPermission === 'function') {
      const r = await DeviceOrientationEvent.requestPermission();
      return r === 'granted';
    }
    return true;
  }

  $('padGyroBtn')?.addEventListener('click', async () => {
    if (gyroAirActive) {
      stopGyroAir(false);
      return;
    }
    if (!window.isSecureContext) {
      showHttpsNeeded('Gyro air-mouse');
      return;
    }
    if (typeof DeviceMotionEvent === 'undefined') {
      showToast('This browser does not expose motion sensors.');
      return;
    }
    const ok = await requestDeviceMotionPermission().catch(() => false);
    if (!ok) {
      showToast('Motion permission denied. On iOS: Settings → Safari → Motion & Orientation Access.', 4200);
      return;
    }
    gyroAirActive = true;
    gyroBiasSamples = [];
    gyroBiasX = 0;
    gyroBiasY = 0;
    gyroAccX = 0;
    gyroAccY = 0;
    gyroLastTs = 0;
    gyroValidCount = 0;
    window.addEventListener('devicemotion', onMotionEvent);
    touchpad.classList.add('gyro');
    $('padGyroBtn').setAttribute('aria-pressed', 'true');
    $('padGyroLabel').textContent = 'AIR ON';
    $('padGyroLed').classList.remove('hidden');
    $('padGyroCalBtn').classList.remove('hidden');
    updatePadHud('CALIBRATING', 0);
    gyroWatchdog = setTimeout(() => {
      if (gyroAirActive && gyroValidCount === 0) {
        stopGyroAir(false);
        showToast('No gyro sensor data received. Check HTTPS/CA setup or Safari → Motion & Orientation Access.', 4500);
      }
    }, 1500);
  });

  $('padGyroCalBtn')?.addEventListener('click', () => {
    gyroBiasSamples = [];
    gyroAccX = 0;
    gyroAccY = 0;
    updatePadHud('CALIBRATING', padPointers.size);
    showToast('Hold steady — recentering gyro.');
  });

  $('gameGyroBtn')?.addEventListener('click', async () => {
    if (tiltActive) {
      stopTilt(false);
      return;
    }
    if (!window.isSecureContext) {
      showHttpsNeeded('Tilt steering');
      return;
    }
    if (typeof DeviceOrientationEvent === 'undefined') {
      showToast('This browser does not expose orientation sensors.');
      return;
    }
    const ok = await requestDeviceOrientationPermission().catch(() => false);
    if (!ok) {
      showToast('Orientation permission denied. On iOS: Settings → Safari → Motion & Orientation Access.', 4200);
      return;
    }
    tiltActive = true;
    tiltHasZero = false;
    tiltLastNorm = 0;
    tiltValidCount = 0;
    window.addEventListener('deviceorientation', onOrientEvent);
    $('gameGyroBtn').setAttribute('aria-pressed', 'true');
    $('tiltHud').classList.remove('hidden');
    if ($('tiltAngleText')) $('tiltAngleText').textContent = 'STEER 0°';
    tiltWatchdog = setTimeout(() => {
      if (tiltActive && tiltValidCount === 0) {
        stopTilt(false);
        showToast('No orientation data received. Check HTTPS/CA setup or Safari → Motion & Orientation Access.', 4500);
      }
    }, 1500);
  });
  $('tiltCalBtn')?.addEventListener('click', () => {
    tiltHasZero = false;
    tiltRefQuat = null;
    tiltLastUnwrapped = 0;
    tiltHasUnwrapped = false;
    tiltFilter.reset(0);
    tiltLastNorm = 0;
    gpState.lx = 0;
    pushGamepad();
    showToast('Tilt centered.');
  });

  // ===== 2. GAME TAB (GamepadScreen.kt) =====
  const REMAP_OPTS = [
    { label: 'Default', kind: 'def', value: '' },
    { label: 'Space', kind: 'key', value: 'Space', hid: 0x2C, mod: 0, short: 'SPC' },
    { label: 'Shift', kind: 'key', value: 'Shift', hid: 0, mod: 2, short: 'SHF' },
    { label: 'Ctrl', kind: 'key', value: 'Ctrl', hid: 0, mod: 1, short: 'CTL' },
    { label: 'E', kind: 'key', value: 'E', hid: 0x08, mod: 0, short: 'E' },
    { label: 'R', kind: 'key', value: 'R', hid: 0x15, mod: 0, short: 'R' },
    { label: 'Q', kind: 'key', value: 'Q', hid: 0x14, mod: 0, short: 'Q' },
    { label: 'F', kind: 'key', value: 'F', hid: 0x09, mod: 0, short: 'F' },
    { label: 'C', kind: 'key', value: 'C', hid: 0x06, mod: 0, short: 'C' },
    { label: 'Tab', kind: 'key', value: 'Tab', hid: 0x2B, mod: 0, short: 'TAB' },
    { label: 'Esc', kind: 'key', value: 'Esc', hid: 0x29, mod: 0, short: 'ESC' },
    { label: 'F5', kind: 'key', value: 'F5', hid: 0x3E, mod: 0, short: 'F5' },
    { label: 'LMB', kind: 'mouse', value: 'LMB', btn: 1, short: 'LMB' },
    { label: 'RMB', kind: 'mouse', value: 'RMB', btn: 2, short: 'RMB' },
    { label: 'MMB', kind: 'mouse', value: 'MMB', btn: 4, short: 'MMB' },
  ];

  const PADDLE_DEFAULTS = { l4: 'Space', l5: 'Shift', r5: 'R', r4: 'E' };

  function makePreset(id) {
    const base = {
      l2: { x: 12, y: 6.5, s: 0.94, v: true },
      l1: { x: 31, y: 6.5, s: 0.94, v: true },
      r1: { x: 69, y: 6.5, s: 0.94, v: true },
      r2: { x: 88, y: 6.5, s: 0.94, v: true },
      back: { x: 24, y: 15, s: 0.9, v: true },
      home: { x: 43, y: 15, s: 0.92, v: true },
      start: { x: 61, y: 15, s: 0.9, v: true },
      quick: { x: 78, y: 15, s: 0.9, v: true },
      dpad: { x: 19, y: 31, s: 0.96, v: true },
      abxy: { x: 81, y: 31, s: 0.96, v: true },
      lstick: { x: 22, y: 53, s: 0.92, v: true },
      rstick: { x: 78, y: 53, s: 0.92, v: true },
      lpad: { x: 24, y: 75, s: 0.9, v: true, padMode: 'scroll' },
      rpad: { x: 76, y: 75, s: 0.9, v: true, padMode: 'look' },
      l4: { x: 14, y: 92.5, s: 0.92, v: true, remap: 'Space' },
      l5: { x: 36, y: 92.5, s: 0.92, v: true, remap: 'Shift' },
      r5: { x: 64, y: 92.5, s: 0.92, v: true, remap: 'R' },
      r4: { x: 86, y: 92.5, s: 0.92, v: true, remap: 'E' },
    };
    if (id === 'standard') {
      base.lpad.v = false; base.rpad.v = false;
      base.l4.v = false; base.l5.v = false; base.r4.v = false; base.r5.v = false; base.quick.v = false;
      base.lstick.y = 36; base.dpad.y = 66;
      base.abxy.y = 36; base.rstick.y = 66;
    } else if (id === 'racing') {
      base.lpad.v = false; base.rpad.v = false; base.rstick.v = false;
      base.lstick.x = 24; base.lstick.y = 58; base.lstick.s = 1.25;
      base.dpad.x = 20; base.dpad.y = 26;
      base.abxy.x = 80; base.abxy.y = 56; base.abxy.s = 1.1;
      base.l2.x = 16; base.l2.y = 84; base.l2.s = 1.25;
      base.r2.x = 84; base.r2.y = 84; base.r2.s = 1.25;
    } else if (id === 'fps') {
      base.lpad.v = false;
      base.rpad.x = 76; base.rpad.y = 54; base.rpad.s = 1.2; base.rpad.padMode = 'look';
      base.rstick.v = false;
      base.lstick.x = 22; base.lstick.y = 54; base.lstick.s = 1.1;
      base.dpad.x = 20; base.dpad.y = 26;
      base.abxy.x = 80; base.abxy.y = 26;
    } else if (id === 'minimal') {
      base.lpad.v = false; base.rpad.v = false; base.dpad.v = false;
      base.l4.v = false; base.l5.v = false; base.r4.v = false; base.r5.v = false;
      base.l1.v = false; base.r1.v = false; base.quick.v = false;
      base.lstick.x = 24; base.lstick.y = 58; base.lstick.s = 1.15;
      base.abxy.x = 76; base.abxy.y = 58; base.abxy.s = 1.15;
    }
    return { preset: id, snap: true, slots: base };
  }

  let gameLayout = loadJson(localStorage, STORAGE.layout, null);
  if (!gameLayout || typeof gameLayout !== 'object' || !gameLayout.slots) gameLayout = makePreset('steam');
  const rawCustomLayouts = loadJson(localStorage, STORAGE.customLayouts, []);
  let customLayouts = Array.isArray(rawCustomLayouts) ? rawCustomLayouts : [];
  let glyphStyle = loadJson(localStorage, STORAGE.glyph, 'xbox');
  let editMode = false;
  let selectedCtrl = null;

  function saveGameLayout() { saveJson(localStorage, STORAGE.layout, gameLayout); }

  function renderGlyphs() {
    $('glyphBtn').textContent = glyphStyle === 'ps' ? 'PS5' : glyphStyle === 'switch' ? 'NSW' : 'XBOX';
    const specs = {
      xbox: { Y: ['Y', 'c-yellow'], X: ['X', 'c-cyan'], B: ['B', 'c-red'], A: ['A', 'c-green'] },
      switch: { Y: ['X', 'c-amber'], X: ['Y', 'c-amber'], B: ['A', 'c-orange'], A: ['B', 'c-orange'] },
      ps: { Y: ['tri', 'c-green'], X: ['sq', 'c-pink'], B: ['cir', 'c-red'], A: ['crs', 'c-cyan'] },
    }[glyphStyle] || {};
    const ctrlLabels = {
      xbox: { l1: 'LB', r1: 'RB', l2: 'LT', r2: 'RT', back: 'VIEW', start: 'MENU', ls: 'LS', rs: 'RS' },
      ps: { l1: 'L1', r1: 'R1', l2: 'L2', r2: 'R2', back: 'CREATE', start: 'OPTS', ls: 'L3', rs: 'R3' },
      switch: { l1: 'L', r1: 'R', l2: 'ZL', r2: 'ZR', back: '−', start: '+', ls: 'L3', rs: 'R3' },
    }[glyphStyle] || {};
    for (const key of ['l1', 'r1', 'l2', 'r2', 'back', 'start']) {
      const txt = document.querySelector(`.ctrl-slot[data-ctrl="${key}"] .ctrl-txt`);
      if (txt && ctrlLabels[key]) txt.textContent = ctrlLabels[key];
    }
    const lsBtn = document.querySelector('.dpad [data-gbtn="1024"]');
    if (lsBtn && ctrlLabels.ls) lsBtn.textContent = ctrlLabels.ls;
    const rsBtn = $('rsClickBtn');
    if (rsBtn && ctrlLabels.rs) rsBtn.textContent = ctrlLabels.rs;
    document.querySelectorAll('.face[data-face]').forEach((btn) => {
      const f = btn.dataset.face;
      const [label, cls] = specs[f] || [f, 'c-green'];
      btn.className = `gbtn face ${cls}`;
      btn.replaceChildren();
      if (glyphStyle === 'ps') {
        const svg = svgEl('svg', { viewBox: '0 0 24 24', width: 15, height: 15, fill: 'none', stroke: 'currentColor', 'stroke-width': 2.5 });
        if (label === 'tri') svg.appendChild(svgEl('polygon', { points: '12,4 20,19 4,19' }));
        else if (label === 'sq') svg.appendChild(svgEl('rect', { x: 5, y: 5, width: 14, height: 14, rx: 1 }));
        else if (label === 'cir') svg.appendChild(svgEl('circle', { cx: 12, cy: 12, r: 7 }));
        else {
          svg.appendChild(svgEl('path', { d: 'M6 6l12 12M18 6L6 18' }));
        }
        btn.appendChild(svg);
      } else {
        btn.textContent = label;
      }
    });
  }

  function applyGameLayout() {
    document.querySelectorAll('.chip[data-preset]').forEach((c) => {
      c.classList.toggle('active', c.dataset.preset === gameLayout.preset);
    });
    document.querySelectorAll('.ctrl-slot[data-ctrl]').forEach((slot) => {
      const id = slot.dataset.ctrl;
      const cfg = gameLayout.slots[id];
      if (!cfg) return;
      slot.style.left = `${cfg.x}%`;
      slot.style.top = `${cfg.y}%`;
      slot.style.setProperty('--s', String(cfg.s || 1));
      slot.classList.toggle('hidden-ctrl', cfg.v === false);
      slot.classList.toggle('selected', editMode && selectedCtrl === id);
      if (id === 'lpad' && $('leftTpModeLabel')) $('leftTpModeLabel').textContent = (cfg.padMode || 'scroll').toUpperCase();
      if (id === 'rpad' && $('rightTpModeLabel')) $('rightTpModeLabel').textContent = (cfg.padMode || 'look').toUpperCase();
      if (['l4', 'l5', 'r4', 'r5'].includes(id)) {
        const opt = REMAP_OPTS.find((o) => o.value === (cfg.remap || PADDLE_DEFAULTS[id])) || REMAP_OPTS[1];
        const lbl = $(`keyLabel-${id}`);
        if (lbl) lbl.textContent = opt.short || opt.label;
      }
      const tag = slot.querySelector('.remap-tag');
      if (tag) {
        const val = (cfg.remap || '').trim();
        const opt = val ? REMAP_OPTS.find((o) => o.value === val && o.kind !== 'def') : null;
        if (opt) {
          tag.textContent = opt.short || opt.label;
          tag.classList.remove('hidden');
        } else {
          tag.textContent = '';
          tag.classList.add('hidden');
        }
      }
    });
    $('editSnapBtn').setAttribute('aria-pressed', gameLayout.snap ? 'true' : 'false');
    renderCustomLayoutBar();
    updateEditInspector();
  }

  function updateEditInspector() {
    const selLbl = $('editSelLabel');
    const slider = $('editScaleSlider');
    const valLbl = $('editScaleVal');
    const remapSel = $('editRemapSelect');
    const padSel = $('editPadModeSelect');
    const hideBtn = $('editHideBtn');
    if (!selectedCtrl || !gameLayout.slots[selectedCtrl]) {
      selLbl.textContent = 'TAP A CONTROL';
      remapSel.classList.add('hidden');
      padSel.classList.add('hidden');
      hideBtn.textContent = 'HIDE';
      return;
    }
    const cfg = gameLayout.slots[selectedCtrl];
    const slot = document.querySelector(`.ctrl-slot[data-ctrl="${selectedCtrl}"]`);
    selLbl.textContent = slot?.dataset.name || selectedCtrl.toUpperCase();
    slider.value = String(cfg.s || 1);
    valLbl.textContent = `${(cfg.s || 1).toFixed(2)}×`;
    hideBtn.textContent = cfg.v === false ? 'SHOW' : 'HIDE';

    if (['l4', 'l5', 'r4', 'r5'].includes(selectedCtrl)) {
      remapSel.classList.remove('hidden');
      remapSel.replaceChildren();
      for (const opt of REMAP_OPTS.filter((o) => o.kind === 'key' || o.kind === 'mouse')) {
        const o = el('option', '', opt.label);
        o.value = opt.value;
        remapSel.appendChild(o);
      }
      remapSel.value = cfg.remap || PADDLE_DEFAULTS[selectedCtrl];
    } else {
      remapSel.classList.add('hidden');
    }

    if (selectedCtrl === 'lpad' || selectedCtrl === 'rpad') {
      padSel.classList.remove('hidden');
      padSel.value = cfg.padMode || (selectedCtrl === 'lpad' ? 'scroll' : 'look');
    } else {
      padSel.classList.add('hidden');
    }
  }

  function renderCustomLayoutBar() {
    const bar = $('customLayoutBar');
    bar.replaceChildren();
    if (!editMode || !Array.isArray(customLayouts) || customLayouts.length === 0) {
      bar.classList.add('hidden');
      return;
    }
    bar.classList.remove('hidden');
    customLayouts.forEach((cl, idx) => {
      const wrap = el('div', 'inline-row');
      const loadBtn = el('button', 'chip', cl.name);
      loadBtn.type = 'button';
      loadBtn.addEventListener('click', () => {
        gameLayout = JSON.parse(JSON.stringify(cl.layout));
        gameLayout.preset = 'custom';
        saveGameLayout();
        applyGameLayout();
        showToast(`Loaded "${cl.name}"`);
      });
      const delBtn = el('button', 'text-action', '×');
      delBtn.type = 'button';
      delBtn.addEventListener('click', () => {
        customLayouts.splice(idx, 1);
        saveJson(localStorage, STORAGE.customLayouts, customLayouts);
        renderCustomLayoutBar();
      });
      wrap.append(loadBtn, delBtn);
      bar.appendChild(wrap);
    });
  }

  document.querySelectorAll('.chip[data-preset]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const p = btn.dataset.preset;
      if (p === 'custom') {
        if (customLayouts.length > 0) {
          gameLayout = JSON.parse(JSON.stringify(customLayouts[0].layout));
          gameLayout.preset = 'custom';
          saveGameLayout();
          applyGameLayout();
        } else {
          showToast('Use EDIT → SAVE to create a custom layout.');
        }
        return;
      }
      gameLayout = makePreset(p);
      saveGameLayout();
      applyGameLayout();
      tick(false);
    });
  });

  $('glyphBtn')?.addEventListener('click', () => {
    const order = ['xbox', 'ps', 'switch'];
    glyphStyle = order[(order.indexOf(glyphStyle) + 1) % order.length];
    saveJson(localStorage, STORAGE.glyph, glyphStyle);
    renderGlyphs();
    tick(false);
  });

  $('gameFullBtn')?.addEventListener('click', async () => {
    try {
      const root = document.documentElement;
      const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
      if (!fsEl) {
        const req = root.requestFullscreen || root.webkitRequestFullscreen;
        if (!req) { showToast('Fullscreen not supported on this browser.'); return; }
        await req.call(root);
        if (screen.orientation && typeof screen.orientation.lock === 'function') {
          screen.orientation.lock('landscape').catch(() => {});
        }
      } else {
        const exit = document.exitFullscreen || document.webkitExitFullscreen;
        if (exit) await exit.call(document);
        if (screen.orientation && typeof screen.orientation.unlock === 'function') {
          try { screen.orientation.unlock(); } catch {}
        }
      }
    } catch {
      showToast('Fullscreen not supported on this browser.');
    }
  });

  $('steamEditBtn')?.addEventListener('click', () => {
    editMode = !editMode;
    $('steamEditBtn').setAttribute('aria-pressed', editMode ? 'true' : 'false');
    $('gameCanvas').classList.toggle('editing', editMode);
    $('steamEditBar').classList.toggle('hidden', !editMode);
    $('editGridOverlay').classList.toggle('hidden', !editMode);
    if (editMode) releaseAllInputs();
    else selectedCtrl = null;
    applyGameLayout();
  });

  $('editSnapBtn')?.addEventListener('click', () => { gameLayout.snap = !gameLayout.snap; saveGameLayout(); applyGameLayout(); });
  $('editMirrorBtn')?.addEventListener('click', () => {
    const pairs = [['l1', 'r1'], ['l2', 'r2'], ['l4', 'r4'], ['l5', 'r5'], ['lstick', 'rstick'], ['lpad', 'rpad'], ['dpad', 'abxy'], ['back', 'start']];
    for (const [a, b] of pairs) {
      const ca = gameLayout.slots[a], cb = gameLayout.slots[b];
      if (!ca || !cb) continue;
      const ax = ca.x, ay = ca.y;
      ca.x = 100 - cb.x; ca.y = cb.y;
      cb.x = 100 - ax; cb.y = ay;
    }
    saveGameLayout();
    applyGameLayout();
    showToast('Layout mirrored horizontally.');
  });
  $('editHideBtn')?.addEventListener('click', () => {
    if (!selectedCtrl) return;
    gameLayout.slots[selectedCtrl].v = gameLayout.slots[selectedCtrl].v === false;
    saveGameLayout();
    applyGameLayout();
  });
  $('editScaleSlider')?.addEventListener('input', (e) => {
    if (!selectedCtrl) return;
    gameLayout.slots[selectedCtrl].s = Number(e.target.value);
    saveGameLayout();
    applyGameLayout();
  });
  $('editRemapSelect')?.addEventListener('change', (e) => {
    if (!selectedCtrl) return;
    gameLayout.slots[selectedCtrl].remap = e.target.value;
    saveGameLayout();
    applyGameLayout();
  });
  $('editPadModeSelect')?.addEventListener('change', (e) => {
    if (!selectedCtrl) return;
    gameLayout.slots[selectedCtrl].padMode = e.target.value;
    saveGameLayout();
    applyGameLayout();
  });
  $('editResetBtn')?.addEventListener('click', () => {
    const keep = gameLayout.preset === 'custom' ? 'steam' : gameLayout.preset;
    gameLayout = makePreset(keep);
    saveGameLayout();
    applyGameLayout();
    showToast('Layout reset.');
  });
  $('editSaveBtn')?.addEventListener('click', () => {
    const inp = el('input', '', '');
    inp.placeholder = 'Layout name (e.g. Elden Ring)';
    openModal('SAVE CUSTOM LAYOUT', (body) => { body.appendChild(inp); }, [
      { label: 'CANCEL', onClick: closeModal },
      { label: 'SAVE', cls: 'primary', onClick: () => {
        const name = inp.value.trim();
        if (!name) return;
        customLayouts.unshift({ name, layout: JSON.parse(JSON.stringify(gameLayout)) });
        if (customLayouts.length > 8) customLayouts.pop();
        saveJson(localStorage, STORAGE.customLayouts, customLayouts);
        gameLayout.preset = 'custom';
        saveGameLayout();
        applyGameLayout();
        closeModal();
        showToast(`Saved "${name}"`);
      }},
    ]);
  });

  // Drag-to-move in Edit Mode
  document.querySelectorAll('.ctrl-slot[data-ctrl]').forEach((slot) => {
    const id = slot.dataset.ctrl;
    let dragging = false, dPid = null, rect = null;
    slot.addEventListener('pointerdown', (e) => {
      if (!editMode) return;
      e.stopPropagation();
      e.preventDefault();
      selectedCtrl = id;
      dragging = true;
      dPid = e.pointerId;
      rect = $('gameCanvas').getBoundingClientRect();
      slot.setPointerCapture(e.pointerId);
      applyGameLayout();
    });
    slot.addEventListener('pointermove', (e) => {
      if (!dragging || e.pointerId !== dPid || !rect) return;
      let px = ((e.clientX - rect.left) / rect.width) * 100;
      let py = ((e.clientY - rect.top) / rect.height) * 100;
      if (gameLayout.snap) { px = Math.round(px / 2) * 2; py = Math.round(py / 2) * 2; }
      gameLayout.slots[id].x = Math.max(7, Math.min(93, px));
      gameLayout.slots[id].y = Math.max(6, Math.min(94, py));
      applyGameLayout();
    });
    const endDrag = (e) => {
      if (!dragging || e.pointerId !== dPid) return;
      dragging = false; dPid = null; rect = null;
      saveGameLayout();
    };
    slot.addEventListener('pointerup', endDrag);
    slot.addEventListener('pointercancel', endDrag);
    slot.addEventListener('lostpointercapture', endDrag);
  });

  function pushGamepad() {
    gpSeq += 1;
    send({ t: 'gamepad', seq: gpSeq, ...gpState });
  }
  function isGpActive() {
    return gpState.btn !== 0 || gpState.lx !== 0 || gpState.ly !== 0 || gpState.rx !== 0 || gpState.ry !== 0 ||
           gpState.lt !== 0 || gpState.rt !== 0 || gpState.dx !== 0 || gpState.dy !== 0;
  }
  function ensureGamepadLoop() {
    if (isGpActive()) {
      if (!gpTimer) gpTimer = setInterval(pushGamepad, 8); // 125 Hz active cadence
    } else if (gpTimer) {
      clearInterval(gpTimer);
      gpTimer = null;
    }
  }

  document.querySelectorAll('[data-gbtn]').forEach((btn) => {
    const bit = Number(btn.dataset.gbtn);
    const trig = btn.dataset.trigger;
    let pid = null;
    btn.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      pid = e.pointerId;
      btn.setPointerCapture(e.pointerId);
      btn.classList.add('pressed');
      gpState.btn |= bit;
      if (trig === 'lt') gpState.lt = 1;
      if (trig === 'rt') gpState.rt = 1;
      pushGamepad();
      ensureGamepadLoop();
      tick(false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      btn.classList.remove('pressed');
      gpState.btn &= ~bit;
      if (trig === 'lt') gpState.lt = 0;
      if (trig === 'rt') gpState.rt = 0;
      pushGamepad();
      ensureGamepadLoop();
    };
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  $('quickMenuBtn')?.addEventListener('click', () => {
    if (editMode) return;
    openModal('QUICK MENU', (body) => {
      const mk = (lbl, fn) => {
        const b = el('button', 'hw-btn sm', lbl);
        b.type = 'button';
        b.addEventListener('click', () => { closeModal(); fn(); });
        body.appendChild(b);
      };
      mk('Show Desktop (Win+D)', () => send({ t: 'system', cmd: 'desktop' }));
      mk('Task Manager', () => send({ t: 'system', cmd: 'taskmgr' }));
      mk('Screenshot (Snip)', () => send({ t: 'system', cmd: 'screenshot' }));
      mk('Reset Stuck Inputs', () => { releaseAllInputs(); showToast('Inputs reset.'); });
      mk('Toggle OLED Dim', () => toggleOled());
    }, [{ label: 'CLOSE', onClick: closeModal }]);
  });

  function applyCombinedDpad() {
    gpState.dx = Math.max(-1, Math.min(1, dpadBtnX + padDpadX));
    gpState.dy = Math.max(-1, Math.min(1, dpadBtnY + padDpadY));
    pushGamepad();
    ensureGamepadLoop();
  }
  function updateDpadState() {
    // Tournament SOCD cleaning: Left+Right -> Neutral, Up+Down -> Neutral
    let hasL = false, hasR = false, hasU = false, hasD = false;
    for (const d of activeDpadPointers.values()) {
      if (d.x < 0) hasL = true;
      if (d.x > 0) hasR = true;
      if (d.y < 0) hasU = true;
      if (d.y > 0) hasD = true;
    }
    dpadBtnX = (hasL && hasR) ? 0 : hasL ? -1 : hasR ? 1 : 0;
    dpadBtnY = (hasU && hasD) ? 0 : hasU ? -1 : hasD ? 1 : 0;
    applyCombinedDpad();
  }
  document.querySelectorAll('.dbtn[data-dpad]').forEach((btn) => {
    const [dx, dy] = btn.dataset.dpad.split(',').map(Number);
    let pid = null;
    btn.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      pid = e.pointerId;
      btn.setPointerCapture(e.pointerId);
      btn.classList.add('pressed');
      activeDpadPointers.set(pid, { x: dx, y: dy });
      updateDpadState();
      tick(false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      activeDpadPointers.delete(pid);
      pid = null;
      btn.classList.remove('pressed');
      updateDpadState();
    };
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  document.querySelectorAll('.paddle-btn[data-paddle]').forEach((btn) => {
    const id = btn.dataset.paddle;
    let pid = null;
    btn.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      pid = e.pointerId;
      btn.setPointerCapture(e.pointerId);
      btn.classList.add('pressed');
      const keyName = gameLayout.slots[id]?.remap || PADDLE_DEFAULTS[id];
      const opt = REMAP_OPTS.find((o) => o.value === keyName);
      if (opt && opt.kind === 'key') {
        activePaddleKeys.set(id, { hid: opt.hid, mod: opt.mod });
        emitHeldKeys();
      } else if (opt && opt.kind === 'mouse') {
        activePaddleMouse.set(id, opt.btn);
        mouseButtons |= opt.btn;
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
      }
      tick(false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      btn.classList.remove('pressed');
      if (activePaddleKeys.delete(id)) emitHeldKeys();
      const mb = activePaddleMouse.get(id);
      if (mb) {
        activePaddleMouse.delete(id);
        let next = 0;
        for (const b of activePaddleMouse.values()) next |= b;
        document.querySelectorAll('.hold-btn.pressed[data-btn]').forEach((h) => { next |= Number(h.dataset.btn); });
        mouseButtons = next;
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
      }
    };
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  function bindStick(padId, knobId, axisX, axisY) {
    const pad = $(padId), knob = $(knobId);
    let pid = null;
    const move = (e) => {
      const r = pad.getBoundingClientRect();
      const maxR = r.width * 0.34;
      let dx = e.clientX - (r.left + r.width / 2);
      let dy = e.clientY - (r.top + r.height / 2);
      const dist = Math.hypot(dx, dy);
      if (dist > maxR) { dx = (dx / dist) * maxR; dy = (dy / dist) * maxR; }
      knob.style.transform = `translate(${dx}px, ${dy}px)`;
      const rawX = dx / maxR, rawY = dy / maxR;
      const mag = Math.hypot(rawX, rawY);
      const innerDz = 0.08, outerDz = 0.04;
      if (mag <= innerDz || mag <= 1e-5) {
        gpState[axisX] = 0;
        gpState[axisY] = 0;
      } else {
        const scaled = Math.min(1, (Math.min(1, mag) - innerDz) / (1 - innerDz - outerDz));
        gpState[axisX] = +((rawX / mag) * scaled).toFixed(3);
        gpState[axisY] = +((rawY / mag) * scaled).toFixed(3);
      }
      pushGamepad();
      ensureGamepadLoop();
    };
    pad.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      pid = e.pointerId;
      pad.setPointerCapture(e.pointerId);
      move(e);
    });
    pad.addEventListener('pointermove', (e) => { if (e.pointerId === pid) move(e); });
    const end = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      knob.style.transform = '';
      gpState[axisX] = 0; gpState[axisY] = 0;
      pushGamepad();
      ensureGamepadLoop();
    };
    pad.addEventListener('pointerup', end);
    pad.addEventListener('pointercancel', end);
    pad.addEventListener('lostpointercapture', end);
  }
  bindStick('leftStick', 'leftKnob', 'lx', 'ly');
  bindStick('rightStick', 'rightKnob', 'rx', 'ry');

  function bindSteamPad(padId, glowId, slotId) {
    const pad = $(padId), glow = $(glowId);
    let pid = null, lx = 0, ly = 0, sx = 0, sy = 0, st = 0, moved = 0, ax = 0, ay = 0, dx0 = 0, dy0 = 0;
    pad.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      pid = e.pointerId;
      sx = lx = e.clientX; sy = ly = e.clientY;
      st = Date.now(); moved = ax = ay = dx0 = dy0 = 0;
      pad.setPointerCapture(e.pointerId);
      pad.classList.add('active');
      glow.style.opacity = '1';
    });
    pad.addEventListener('pointermove', (e) => {
      if (e.pointerId !== pid) return;
      const r = pad.getBoundingClientRect();
      glow.style.left = `${e.clientX - r.left}px`;
      glow.style.top = `${e.clientY - r.top}px`;
      const rdx = e.clientX - lx, rdy = e.clientY - ly;
      lx = e.clientX; ly = e.clientY;
      moved += Math.hypot(rdx, rdy);
      const mode = gameLayout.slots[slotId].padMode || 'look';
      if (mode === 'look') {
        ax += rdx * settings.sens * 1.1; ay += rdy * settings.sens * 1.1;
        const dx = Math.trunc(ax), dy = Math.trunc(ay);
        if (dx || dy) { ax -= dx; ay -= dy; send({ t: 'mouse', dx, dy, wheel: 0, pan: 0, btn: mouseButtons }); }
      } else if (mode === 'scroll') {
        ay += (-rdy) * settings.scrollSens / 18; ax += rdx * settings.scrollSens / 24;
        const wheel = Math.trunc(ay), pan = Math.trunc(ax);
        if (wheel || pan) { ay -= wheel; ax -= pan; send({ t: 'mouse', dx: 0, dy: 0, wheel, pan, btn: mouseButtons }); }
      } else if (mode === 'dpad') {
        const ox = e.clientX - sx, oy = e.clientY - sy;
        const nx = ox > 14 ? 1 : ox < -14 ? -1 : 0;
        const ny = oy > 14 ? 1 : oy < -14 ? -1 : 0;
        if (nx !== dx0 || ny !== dy0) {
          dx0 = nx; dy0 = ny; padDpadX = nx; padDpadY = ny;
          applyCombinedDpad();
        }
      }
    });
    const end = (e) => {
      if (e.pointerId !== pid) return;
      const mode = gameLayout.slots[slotId].padMode || 'look';
      pid = null;
      pad.classList.remove('active');
      glow.style.opacity = '0';
      if (e.type === 'pointerup' && mode === 'look' && Date.now() - st < 220 && moved < 10) {
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons | 1 });
        setTimeout(() => send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons }), 25);
      } else if (mode === 'dpad' && (dx0 || dy0)) {
        dx0 = dy0 = 0; padDpadX = 0; padDpadY = 0; applyCombinedDpad();
      }
    };
    pad.addEventListener('pointerup', end);
    pad.addEventListener('pointercancel', end);
    pad.addEventListener('lostpointercapture', end);
  }
  bindSteamPad('leftTrackpad', 'leftTpGlow', 'lpad');
  bindSteamPad('rightTrackpad', 'rightTpGlow', 'rpad');
  renderGlyphs();
  applyGameLayout();

  // ===== 3. KEY TAB (65% | IME | NUM) =====
  document.querySelectorAll('.seg-tab[data-kmode]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const m = btn.dataset.kmode;
      document.querySelectorAll('.seg-tab[data-kmode]').forEach((b) => {
        const on = b.dataset.kmode === m;
        b.classList.toggle('active', on);
        b.setAttribute('aria-selected', on ? 'true' : 'false');
      });
      document.querySelectorAll('.kview').forEach((v) => v.classList.toggle('active', v.id === `kview-${m}`));
      tick(false);
    });
  });

  function syncModButtons() {
    document.querySelectorAll('.kbtn.mod[data-mod]').forEach((b) => {
      const bit = Number(b.dataset.mod);
      b.setAttribute('aria-pressed', (latchedMod & bit) !== 0 ? 'true' : 'false');
    });
    const shiftOn = (latchedMod & 2) !== 0;
    document.querySelectorAll('[data-base][data-shift]').forEach((b) => {
      const main = b.querySelector('.main');
      if (main) main.textContent = shiftOn ? b.dataset.shift : b.dataset.base;
    });
  }

  function buildKeyRow(container, keys) {
    container.replaceChildren();
    for (const [base, shifted, hid] of keys) {
      const btn = el('button', 'kbtn');
      btn.type = 'button';
      btn.dataset.hid = String(hid);
      btn.dataset.base = base;
      btn.dataset.shift = shifted;
      if (shifted && shifted !== base && shifted !== base.toUpperCase()) {
        btn.appendChild(el('span', 'sub', shifted));
      }
      btn.appendChild(el('span', 'main', base));
      btn.addEventListener('click', () => tapHidKey(hid, 0));
      container.appendChild(btn);
    }
  }

  buildKeyRow($('kbNumRow'), [
    ['1', '!', 0x1E], ['2', '@', 0x1F], ['3', '#', 0x20], ['4', '$', 0x21], ['5', '%', 0x22],
    ['6', '^', 0x23], ['7', '&', 0x24], ['8', '*', 0x25], ['9', '(', 0x26], ['0', ')', 0x27],
  ]);
  buildKeyRow($('kbQwertyRow'), [
    ['q', 'Q', 0x14], ['w', 'W', 0x1A], ['e', 'E', 0x08], ['r', 'R', 0x15], ['t', 'T', 0x17],
    ['y', 'Y', 0x1C], ['u', 'U', 0x18], ['i', 'I', 0x0C], ['o', 'O', 0x12], ['p', 'P', 0x13],
  ]);
  buildKeyRow($('kbHomeRow'), [
    ['a', 'A', 0x04], ['s', 'S', 0x16], ['d', 'D', 0x07], ['f', 'F', 0x09], ['g', 'G', 0x0A],
    ['h', 'H', 0x0B], ['j', 'J', 0x0D], ['k', 'K', 0x0E], ['l', 'L', 0x0F], [';', ':', 0x33],
  ]);
  buildKeyRow($('kbBottomRow'), [
    ['z', 'Z', 0x1D], ['x', 'X', 0x1B], ['c', 'C', 0x06], ['v', 'V', 0x19], ['b', 'B', 0x05],
    ['n', 'N', 0x11], ['m', 'M', 0x10], [',', '<', 0x36], ['.', '>', 0x37], ['/', '?', 0x38],
  ]);
  buildKeyRow($('kbSymRow'), [
    ['`', '~', 0x35], ['-', '_', 0x2D], ['=', '+', 0x2E], ['[', '{', 0x2F], [']', '}', 0x30],
    ['\\', '|', 0x31], ["'", '"', 0x34], ['INS', 'INS', 0x49], ['PSC', 'PSC', 0x46],
  ]);
  const fKeys = Array.from({ length: 12 }, (_, i) => [`F${i + 1}`, `F${i + 1}`, 0x3A + i]);
  buildKeyRow($('kbFRow'), fKeys);
  buildKeyRow($('imeFRow'), fKeys);

  document.querySelectorAll('.kbtn[data-hid]').forEach((btn) => {
    btn.addEventListener('click', () => tapHidKey(Number(btn.dataset.hid), 0));
  });
  document.querySelectorAll('.kbtn.mod[data-mod]').forEach((btn) => {
    btn.addEventListener('click', () => {
      latchedMod ^= Number(btn.dataset.mod);
      syncModButtons();
      tick(true);
    });
  });
  $('toggleFRow')?.addEventListener('click', () => {
    const on = !$('kbFRow').classList.toggle('hidden');
    $('toggleFRow').setAttribute('aria-pressed', on ? 'true' : 'false');
  });
  $('toggleSymRow')?.addEventListener('click', () => {
    const on = !$('kbSymRow').classList.toggle('hidden');
    $('toggleSymRow').setAttribute('aria-pressed', on ? 'true' : 'false');
  });

  // IME Stream Mode
  let liveIme = false, lastImeVal = '', imeComposing = false;
  let imeBkspQueue = Promise.resolve();
  const textInput = $('textInput');
  function queueImeDiff(cur) {
    if (cur.startsWith(lastImeVal)) {
      const added = cur.slice(lastImeVal.length);
      if (added) send({ t: 'text', s: added });
    } else {
      let i = 0;
      while (i < cur.length && i < lastImeVal.length && cur[i] === lastImeVal[i]) i++;
      const delCount = lastImeVal.length - i;
      const added = cur.slice(i);
      imeBkspQueue = imeBkspQueue.then(async () => {
        for (let b = 0; b < delCount; b++) {
          send({ t: 'key', mod: 0, keys: [0x2A] });
          await sleep(14);
          send({ t: 'key', mod: 0, keys: [] });
          await sleep(12);
        }
        if (added) send({ t: 'text', s: added });
      });
    }
    lastImeVal = cur;
  }
  $('imeLiveBtn')?.addEventListener('click', () => {
    liveIme = !liveIme;
    lastImeVal = textInput.value;
    $('imeLiveBtn').setAttribute('aria-pressed', liveIme ? 'true' : 'false');
    $('imeModeBadge').textContent = liveIme ? 'LIVE' : 'BATCH';
    $('imeModeBadge').className = liveIme ? 'micro-badge green' : 'micro-badge';
  });
  textInput?.addEventListener('compositionstart', () => { imeComposing = true; });
  textInput?.addEventListener('compositionend', () => {
    imeComposing = false;
    if (liveIme) queueImeDiff(textInput.value);
  });
  textInput?.addEventListener('input', () => {
    if (!liveIme || imeComposing) return;
    queueImeDiff(textInput.value);
  });
  $('sendTextBtn')?.addEventListener('click', () => {
    const val = textInput.value;
    if (!val) return;
    send({ t: 'text', s: val });
    $('imeLastSent').textContent = `LAST: ${val.slice(0, 40)}`;
    textInput.value = '';
    lastImeVal = '';
    tick(true);
  });
  textInput?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !liveIme) { e.preventDefault(); $('sendTextBtn').click(); }
  });
  $('imeClearBtn')?.addEventListener('click', () => { textInput.value = ''; lastImeVal = ''; });

  const defaultQuickChips = ['Ctrl+C', 'Ctrl+V', 'Ctrl+Z', 'Alt+Tab', 'Win+D', 'Ctrl+Shift+Esc', 'Tab', 'Esc', 'Enter', 'Win+L'];
  const rawQuickChips = loadJson(localStorage, STORAGE.quickChips, defaultQuickChips);
  let quickChips = Array.isArray(rawQuickChips) ? rawQuickChips : defaultQuickChips.slice();
  function renderQuickChips() {
    const bar = $('imeChipBar');
    bar.replaceChildren();
    quickChips.forEach((chip, idx) => {
      const b = el('button', 'chip', chip);
      b.type = 'button';
      b.addEventListener('click', () => runChipToken(chip));
      b.addEventListener('contextmenu', (e) => {
        e.preventDefault();
        quickChips.splice(idx, 1);
        saveJson(localStorage, STORAGE.quickChips, quickChips);
        renderQuickChips();
      });
      bar.appendChild(b);
    });
  }
  renderQuickChips();
  $('addChipBtn')?.addEventListener('click', () => {
    const inp = el('input');
    inp.placeholder = 'e.g. Ctrl+Shift+T or Win+E';
    openModal('ADD SHORTCUT CHIP', (body) => body.appendChild(inp), [
      { label: 'CANCEL', onClick: closeModal },
      { label: 'ADD', cls: 'primary', onClick: () => {
        const val = inp.value.trim();
        if (val && !quickChips.includes(val)) {
          quickChips.push(val);
          saveJson(localStorage, STORAGE.quickChips, quickChips);
          renderQuickChips();
        }
        closeModal();
      }},
    ]);
  });

  // ===== 4. DECK TAB (DeckScreen.kt) =====
  const DECK_TILES = [
    { label: 'VOL-', color: 'orange', svg: '<path d="M11 5L6 9H3v6h3l5 4V5z"/><path d="M15.5 9.5a4 4 0 0 1 0 5"/>', run: () => send({ t: 'consumer', id: 234 }) },
    { label: 'VOL+', color: 'orange', svg: '<path d="M11 5L6 9H3v6h3l5 4V5z"/><path d="M15.5 9.5a4 4 0 0 1 0 5"/><path d="M18.5 6.5a8 8 0 0 1 0 11"/>', run: () => send({ t: 'consumer', id: 233 }) },
    { label: 'MUTE', color: 'amber', svg: '<path d="M11 5L6 9H3v6h3l5 4V5z"/><path d="M16 9l5 6M21 9l-5 6"/>', run: () => send({ t: 'consumer', id: 226 }) },
    { label: 'PREV', color: 'orange', svg: '<path d="M6 6v12M18 6l-9 6 9 6V6z"/>', run: () => send({ t: 'consumer', id: 182 }) },
    { label: 'PLAY', color: 'green', svg: '<path d="M6 6l8 6-8 6V6zM17 6v12"/>', run: () => send({ t: 'consumer', id: 205 }) },
    { label: 'NEXT', color: 'orange', svg: '<path d="M18 6v12M6 6l9 6-9 6V6z"/>', run: () => send({ t: 'consumer', id: 181 }) },
    { label: 'BRI-', color: 'orange', svg: '<circle cx="12" cy="12" r="4"/><path d="M12 4v1.5M12 18.5V20M4 12h1.5M18.5 12H20"/>', run: () => send({ t: 'consumer', id: 112 }) },
    { label: 'BRI+', color: 'orange', svg: '<circle cx="12" cy="12" r="4"/><path d="M12 2.5v2.5M12 19v2.5M2.5 12H5M19 12h2.5"/>', run: () => send({ t: 'consumer', id: 111 }) },
    { label: 'LOCK', color: 'red', svg: '<rect x="4" y="11" width="16" height="10" rx="2"/><path d="M8 11V7a4 4 0 0 1 8 0v4"/>', run: () => send({ t: 'system', cmd: 'lock' }) },
    { label: 'DESK', color: 'orange', svg: '<rect x="3" y="4" width="18" height="12" rx="2"/><path d="M8 20h8M12 16v4"/>', run: () => send({ t: 'system', cmd: 'desktop' }) },
    { label: 'TASK', color: 'orange', svg: '<path d="M3 12h4l2.5-6 4 12 2.5-6H21"/>', run: () => send({ t: 'system', cmd: 'taskmgr' }) },
    { label: 'ALT+TB', color: 'orange', svg: '<path d="M7 7h12l-3-3M17 17H5l3 3"/>', run: () => send({ t: 'system', cmd: 'alttab' }) },
    { label: 'SHOT', color: 'cyan', svg: '<path d="M4 8V5a1 1 0 0 1 1-1h3M16 4h3a1 1 0 0 1 1 1v3M20 16v3a1 1 0 0 1-1 1h-3M8 20H5a1 1 0 0 1-1-1v-3"/><rect x="8" y="8" width="8" height="8" rx="1"/>', run: () => send({ t: 'system', cmd: 'screenshot' }) },
    { label: 'CLOSE', color: 'amber', svg: '<path d="M18 6L6 18M6 6l12 12"/>', run: () => runMacroSequence('{Ctrl+W}', 'Close Tab') },
    { label: 'NEWTAB', color: 'orange', svg: '<path d="M12 5v14M5 12h14"/>', run: () => runMacroSequence('{Ctrl+T}', 'New Tab') },
    { label: 'SLEEP', color: 'red', svg: '<path d="M20 14.5A8.5 8.5 0 0 1 9.5 4a7 7 0 1 0 10.5 10.5z"/>', run: () => send({ t: 'system', cmd: 'sleep' }) },
  ];

  const deckGrid = $('deckGrid');
  for (const tile of DECK_TILES) {
    const b = el('button', `deck-tile ${tile.color}`);
    b.type = 'button';
    const ico = svgEl('svg', { viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', 'stroke-width': 1.9, 'stroke-linecap': 'round', 'stroke-linejoin': 'round', 'aria-hidden': 'true' });
    ico.innerHTML = tile.svg; // static hardcoded SVG literal only
    b.append(ico, el('span', '', tile.label));
    b.addEventListener('click', () => { tick(false); tile.run(); });
    deckGrid.appendChild(b);
  }

  // Clipboard & Presenter
  let clipDirty = false, clipOverwriteConfirm = false;
  const clipInput = $('clipInput');
  clipInput?.addEventListener('input', () => { clipDirty = true; clipOverwriteConfirm = false; });

  function handleIncomingClipboard(incoming) {
    if (clipInput && clipDirty && clipInput.value && clipInput.value !== incoming && !clipOverwriteConfirm) {
      clipOverwriteConfirm = true;
      $('clipStatus').textContent = 'Unsaved text in box — tap Pull again to overwrite';
      return;
    }
    if (clipInput) clipInput.value = incoming;
    clipDirty = false;
    clipOverwriteConfirm = false;
    $('clipStatus').textContent = incoming ? `Pulled ${incoming.length} chars from PC` : 'PC clipboard is empty';
  }
  $('clipPushBtn')?.addEventListener('click', () => {
    send({ t: 'clip_set', text: clipInput.value });
    clipDirty = false;
    tick(false);
  });
  $('clipPullBtn')?.addEventListener('click', () => {
    send({ t: 'clip_get' });
    $('clipStatus').textContent = 'Requesting PC clipboard…';
    tick(false);
  });
  $('typeClipBtn')?.addEventListener('click', async () => {
    let text = clipInput.value;
    if (!text) {
      if (navigator.clipboard && typeof navigator.clipboard.readText === 'function') {
        text = await navigator.clipboard.readText().catch(() => '');
      } else if (!window.isSecureContext) {
        showToast('Clipboard read needs HTTPS. Paste text into the box above (or pull from PC).', 3400);
        return;
      }
    }
    if (!text) { showToast('Paste text into clipboard box first.'); return; }
    send({ t: 'text', s: text });
    showToast(`Typed ${text.length} chars on PC.`);
  });

  document.querySelectorAll('[data-chip]').forEach((b) => {
    b.addEventListener('click', () => runChipToken(b.dataset.chip));
  });

  let presenterTimer = null, presenterSecs = 0;
  function updatePresenterBadge() {
    const b = $('presenterBadge');
    if (presenterSecs > 0) {
      const m = String(Math.floor(presenterSecs / 60)).padStart(2, '0');
      const s = String(presenterSecs % 60).padStart(2, '0');
      b.textContent = `${m}:${s}`;
      b.className = 'micro-badge green';
    } else {
      const open = !$('presenterBox').classList.contains('hidden');
      b.textContent = open ? 'SLIDES ON' : 'PRO TOOLS';
      b.className = 'micro-badge cyan';
    }
  }
  $('presenterToggleBtn')?.addEventListener('click', () => {
    const hidden = $('presenterBox').classList.toggle('hidden');
    $('presenterToggleBtn').setAttribute('aria-pressed', hidden ? 'false' : 'true');
    updatePresenterBadge();
  });
  document.querySelectorAll('[data-timer]').forEach((b) => {
    b.addEventListener('click', () => {
      if (presenterTimer) { clearInterval(presenterTimer); presenterTimer = null; }
      presenterSecs = Number(b.dataset.timer);
      updatePresenterBadge();
      if (presenterSecs > 0) {
        presenterTimer = setInterval(() => {
          presenterSecs -= 1;
          updatePresenterBadge();
          if (presenterSecs <= 0) { clearInterval(presenterTimer); presenterTimer = null; showToast('Presenter timer finished!'); }
        }, 1000);
      }
    });
  });

  // Per-App Profiles (exact match to PerAppMacroProfiles.kt)
  const APP_PROFILES = [
    { id: 'vscode', label: 'VS CODE', procs: ['code', 'code - insiders', 'cursor', 'windsurf'], macros: [
      ['Command Palette', '{Ctrl+Shift+P}'], ['Toggle Terminal', '{Ctrl+`}'], ['Quick Open', '{Ctrl+P}'],
      ['Format Doc', '{Shift+Alt+F}'], ['Save All', '{Ctrl+K}{S}'], ['Run / Debug', '{F5}'],
    ]},
    { id: 'browser', label: 'BROWSER', procs: ['chrome', 'msedge', 'firefox', 'brave', 'opera', 'arc'], macros: [
      ['New Tab', '{Ctrl+T}'], ['Close Tab', '{Ctrl+W}'], ['Reopen Tab', '{Ctrl+Shift+T}'],
      ['Next Tab', '{Ctrl+Tab}'], ['Address Bar', '{Ctrl+L}'], ['DevTools', '{Ctrl+Shift+I}'],
    ]},
    { id: 'presenter', label: 'SLIDES', procs: ['powerpnt', 'soffice.bin'], macros: [
      ['Start Slides', '{F5}'], ['From Current', '{Shift+F5}'], ['Prev Slide', '{Left}'],
      ['Next Slide', '{Right}'], ['Black Screen', '{B}'], ['End Show', '{Esc}'],
    ]},
    { id: 'media', label: 'MEDIA', procs: ['vlc', 'spotify', 'mpv', 'wmplayer'], macros: [
      ['Play / Pause', '{PLAY_PAUSE}'], ['Prev Track', '{PREV_TRACK}'], ['Next Track', '{NEXT_TRACK}'],
      ['Fullscreen', '{F}'], ['Mute', '{MUTE}'], ['Vol +', '{VOL_UP}'],
    ]},
  ];
  let manualAppProfileId = null;

  function renderAppProfiles() {
    const norm = activeForegroundApp.toLowerCase().replace(/\.exe$/, '');
    const auto = APP_PROFILES.find((p) => p.procs.includes(norm)) || null;
    const shown = manualAppProfileId ? APP_PROFILES.find((p) => p.id === manualAppProfileId) : (auto || APP_PROFILES[0]);
    $('appProfileBadge').textContent = manualAppProfileId ? 'MANUAL' : (auto ? `AUTO: ${auto.label}` : 'READY');

    const tabs = $('appProfileTabs');
    tabs.replaceChildren();
    for (const p of APP_PROFILES) {
      const c = el('button', `chip${shown.id === p.id ? ' active' : ''}`, p.label);
      c.type = 'button';
      c.addEventListener('click', () => { manualAppProfileId = p.id; renderAppProfiles(); });
      tabs.appendChild(c);
    }
    const grid = $('appProfileMacros');
    grid.replaceChildren();
    for (const [name, seq] of shown.macros) {
      const tile = el('button', 'macro-tile');
      tile.type = 'button';
      const meta = el('div', 'macro-meta');
      meta.append(el('div', 'macro-name', name), el('div', 'macro-seq', seq));
      tile.appendChild(meta);
      tile.addEventListener('click', () => runMacroSequence(seq, name));
      grid.appendChild(tile);
    }
  }
  renderAppProfiles();

  // Built-in & Custom Macro Studio (matches DefaultMacroPresets)
  const BUILT_IN_MACROS = [
    { name: 'Lock PC', seq: '{Win+L}' },
    { name: 'Show Desktop', seq: '{Win+D}' },
    { name: 'Task Manager', seq: '{Ctrl+Shift+Esc}' },
    { name: 'Alt+Tab', seq: '{Alt+Tab}' },
    { name: 'Screenshot', seq: '{Win+Shift+S}' },
    { name: 'Close Tab', seq: '{mod+W}' },
    { name: 'New Tab', seq: '{mod+T}' },
    { name: 'Undo', seq: '{mod+Z}' },
    { name: 'Copy', seq: '{mod+C}' },
    { name: 'Paste', seq: '{mod+V}' },
    { name: 'Terminal', seq: '{Win+R}{250ms}powershell{Enter}' },
    { name: 'Sleep', seq: '{SLEEP}' },
  ];
  const rawCustomMacros = loadJson(localStorage, STORAGE.macros, []);
  let customMacros = Array.isArray(rawCustomMacros) ? rawCustomMacros : [];

  function renderMacros() {
    const bi = $('builtInMacroGrid');
    bi.replaceChildren();
    for (const m of BUILT_IN_MACROS) {
      const tile = el('button', 'macro-tile');
      tile.type = 'button';
      const meta = el('div', 'macro-meta');
      meta.append(el('div', 'macro-name', m.name), el('div', 'macro-seq', m.seq));
      tile.appendChild(meta);
      tile.addEventListener('click', () => runMacroSequence(m.seq, m.name));
      bi.appendChild(tile);
    }
    const cu = $('customMacroGrid');
    cu.replaceChildren();
    if (customMacros.length === 0) {
      cu.appendChild(el('div', 'status-line', 'No custom macros yet. Tap + NEW to create one.'));
      return;
    }
    customMacros.forEach((m, idx) => {
      const tile = el('div', 'macro-tile');
      const meta = el('div', 'macro-meta');
      meta.append(el('div', 'macro-name', m.name), el('div', 'macro-seq', m.seq));
      meta.style.cursor = 'pointer';
      meta.addEventListener('click', () => runMacroSequence(m.seq, m.name));
      const edit = el('button', 'macro-edit', 'EDIT');
      edit.type = 'button';
      edit.addEventListener('click', () => openMacroEditor(idx));
      tile.append(meta, edit);
      cu.appendChild(tile);
    });
  }
  renderMacros();

  const DSL_CHIPS = ['{Win+D}', '{Ctrl+Shift+Esc}', '{Alt+Tab}', '{mod+C}', '{mod+V}', '{Tab}', '{Enter}', '{Esc}', '{500ms}', '{VOL_UP}', '{MUTE}', '{PLAY_PAUSE}'];
  function openMacroEditor(idx) {
    const existing = idx >= 0 ? customMacros[idx] : { name: '', seq: '' };
    const nameInp = el('input');
    nameInp.placeholder = 'Macro name';
    nameInp.value = existing.name;
    const seqInp = el('textarea');
    seqInp.rows = 3;
    seqInp.placeholder = '{Win+R}{250ms}wt{Enter}';
    seqInp.value = existing.seq;
    const chipWrap = el('div', 'chip-wrap');
    for (const c of DSL_CHIPS) {
      const b = el('button', 'chip', c);
      b.type = 'button';
      b.addEventListener('click', () => { seqInp.value += c; seqInp.focus(); });
      chipWrap.appendChild(b);
    }
    const buttons = [{ label: 'CANCEL', onClick: closeModal }];
    if (idx >= 0) {
      buttons.push({ label: 'DELETE', cls: 'danger', onClick: () => {
        customMacros.splice(idx, 1);
        saveJson(localStorage, STORAGE.macros, customMacros);
        renderMacros();
        closeModal();
      }});
    }
    buttons.push({ label: 'SAVE', cls: 'primary', onClick: () => {
      const name = nameInp.value.trim();
      const seq = seqInp.value.trim();
      if (!name || !seq) return;
      if (idx >= 0) customMacros[idx] = { name, seq };
      else customMacros.push({ name, seq });
      saveJson(localStorage, STORAGE.macros, customMacros);
      renderMacros();
      closeModal();
    }});
    openModal(idx >= 0 ? 'EDIT MACRO' : 'NEW MACRO', (body) => {
      body.append(nameInp, seqInp, chipWrap);
    }, buttons);
  }
  $('newMacroBtn')?.addEventListener('click', () => openMacroEditor(-1));
  $('exportMacrosBtn')?.addEventListener('click', () => {
    const ta = el('textarea');
    ta.rows = 6;
    ta.value = JSON.stringify(customMacros, null, 2);
    openModal('EXPORT MACROS JSON', (body) => body.appendChild(ta), [
      { label: 'COPY', cls: 'primary', onClick: async () => {
        const ok = await copyToClipboard(ta.value);
        if (ok) {
          showToast('Copied JSON.');
        } else {
          ta.focus();
          ta.select();
          showToast('Copy blocked — select and copy manually.');
        }
      }},
      { label: 'CLOSE', onClick: closeModal },
    ]);
  });
  $('importMacrosBtn')?.addEventListener('click', () => {
    const ta = el('textarea');
    ta.rows = 6;
    ta.placeholder = 'Paste exported JSON array here…';
    const parseImported = () => {
      const arr = JSON.parse(ta.value);
      if (!Array.isArray(arr)) throw new Error('bad');
      return arr.filter((x) => x && typeof x.name === 'string' && typeof x.seq === 'string').slice(0, 64);
    };
    const commitImport = (list, label) => {
      customMacros = list.slice(0, 64);
      saveJson(localStorage, STORAGE.macros, customMacros);
      renderMacros();
      closeModal();
      showToast(`${label} (${customMacros.length} total).`);
    };
    openModal('IMPORT MACROS JSON', (body) => body.appendChild(ta), [
      { label: 'CANCEL', onClick: closeModal },
      { label: 'MERGE', onClick: () => {
        try {
          const incoming = parseImported();
          const merged = customMacros.slice();
          for (const item of incoming) {
            const existingIdx = merged.findIndex((m) => m.name === item.name);
            if (existingIdx >= 0) merged[existingIdx] = item;
            else merged.push(item);
          }
          commitImport(merged, 'Merged macros');
        } catch {
          showToast('Invalid JSON format.');
        }
      }},
      { label: 'REPLACE ALL', cls: 'danger', onClick: () => {
        try {
          const incoming = parseImported();
          if (customMacros.length > 0 && !window.confirm(`Replace all ${customMacros.length} existing macros?`)) return;
          commitImport(incoming, 'Imported macros');
        } catch {
          showToast('Invalid JSON format.');
        }
      }},
    ]);
  });

  // ===== 5. LINK TAB =====
  try {
    const saved = sessionStorage.getItem(STORAGE.pin) || '';
    if (saved) {
      if ($('pinInput')) $('pinInput').value = saved;
      if ($('quickPinInput')) $('quickPinInput').value = saved;
    }
  } catch {}
  function syncPinInputs(source) {
    const val = source.value;
    if ($('pinInput') && $('pinInput') !== source) $('pinInput').value = val;
    if ($('quickPinInput') && $('quickPinInput') !== source) $('quickPinInput').value = val;
  }
  function submitPin(sourceEl) {
    if (isPairPending) {
      showToast('Already waiting for approval on your PC.');
      return;
    }
    const val = (sourceEl ? sourceEl.value : ($('pinInput')?.value || '')).trim();
    if (!ws || ws.readyState !== WebSocket.OPEN) {
      if (val) {
        try { sessionStorage.setItem(STORAGE.pin, val); } catch {}
      }
      connect(true);
    } else {
      sendHello(val, true);
    }
  }
  $('pinInput')?.addEventListener('input', (e) => syncPinInputs(e.target));
  $('quickPinInput')?.addEventListener('input', (e) => syncPinInputs(e.target));
  $('pinInput')?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') { e.preventDefault(); submitPin(e.target); }
  });
  $('quickPinInput')?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') { e.preventDefault(); submitPin(e.target); }
  });
  $('pairBtn')?.addEventListener('click', () => submitPin($('pinInput')));
  $('quickPinBtn')?.addEventListener('click', () => submitPin($('quickPinInput')));
  $('reconnectBtn')?.addEventListener('click', () => connect(true));
  $('releaseInputsBtn')?.addEventListener('click', () => {
    cancelRunningMacro();
    releaseAllInputs();
    showToast('All inputs reset.');
  });

  $('hapticsToggleBtn')?.addEventListener('click', () => {
    settings.haptics = !settings.haptics;
    persistSettings();
    $('hapticsToggleBtn').textContent = settings.haptics ? 'ON' : 'OFF';
    $('hapticsToggleBtn').setAttribute('aria-pressed', settings.haptics ? 'true' : 'false');
    tick(false);
  });
  if ($('hapticsToggleBtn')) {
    $('hapticsToggleBtn').textContent = settings.haptics ? 'ON' : 'OFF';
    $('hapticsToggleBtn').setAttribute('aria-pressed', settings.haptics ? 'true' : 'false');
  }

  function applySoundUI() {
    document.querySelectorAll('#soundProfileTabs .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.sound === settings.sound);
    });
  }
  applySoundUI();
  document.querySelectorAll('#soundProfileTabs .chip').forEach((c) => {
    c.addEventListener('click', () => {
      settings.sound = c.dataset.sound;
      persistSettings();
      applySoundUI();
      playKeySound(settings.sound);
    });
  });

  $('copyLogBtn')?.addEventListener('click', async () => {
    const text = diagLines.join('\n');
    const ok = await copyToClipboard(text);
    showToast(ok ? 'Log copied.' : 'Copy blocked — select log text manually.');
  });
  $('clearLogBtn')?.addEventListener('click', () => { diagLines.length = 0; $('diagLog').textContent = ''; });

  // PWA Install Prompt
  let deferredInstall = null;
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault();
    deferredInstall = e;
    $('pwaInstallBtn')?.classList.remove('hidden');
    $('linkInstallBtn')?.classList.remove('hidden');
    $('installCard')?.classList.remove('hidden');
  });
  async function triggerPwaInstall() {
    if (!deferredInstall) return;
    deferredInstall.prompt();
    try { await deferredInstall.userChoice; } catch {}
    deferredInstall = null;
    $('pwaInstallBtn')?.classList.add('hidden');
    $('linkInstallBtn')?.classList.add('hidden');
    $('installCard')?.classList.add('hidden');
  }
  $('pwaInstallBtn')?.addEventListener('click', triggerPwaInstall);
  $('linkInstallBtn')?.addEventListener('click', triggerPwaInstall);
  window.addEventListener('appinstalled', () => {
    deferredInstall = null;
    $('pwaInstallBtn')?.classList.add('hidden');
    $('installCard')?.classList.add('hidden');
  });

  function maybeResumeConnection() {
    if (document.hidden || suppressReconnect) return;
    if (!ws || ws.readyState === WebSocket.CLOSED || ws.readyState === WebSocket.CLOSING) {
      reconnectAttempts = 0;
      connect(false);
    } else if (ws.readyState === WebSocket.OPEN && Date.now() - lastPongAt > 8000) {
      send({ t: 'ping', ts: Date.now() });
    }
    if (authenticated) acquireWakeLock();
  }

  window.addEventListener('blur', releaseAllInputs);
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) {
      cancelRunningMacro();
      releaseAllInputs();
      releaseWakeLock();
    } else {
      maybeResumeConnection();
    }
  });
  window.addEventListener('pageshow', (e) => {
    if (e.persisted) maybeResumeConnection();
  });
  window.addEventListener('online', maybeResumeConnection);

  if ('serviceWorker' in navigator && window.isSecureContext) {
    navigator.serviceWorker.register('/sw.js')
      .then((reg) => { try { reg.update(); } catch {} })
      .catch(() => {});
  }

  logDiag('INIT', 'FlipPad Web Controller v1.0.5 ready');
  refreshInfo().finally(() => connect(false));
})();
