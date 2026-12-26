(() => {
  'use strict';

  const STORAGE_PIN = 'flippad_web_pin';
  const STORAGE_STEAM = 'flippad_web_steam_layout';
  let ws = null;
  let reconnectTimer = null;
  let pingTimer = null;
  let pendingCountdownTimer = null;
  let pendingExpiresAt = 0;
  let pinRequired = false;
  let authenticated = false;
  let eventCount = 0;

  // Input state
  let mouseButtons = 0;
  let latchedMod = 0;
  let gpState = { lx: 0, ly: 0, rx: 0, ry: 0, lt: 0, rt: 0, dx: 0, dy: 0, btn: 0 };
  let gpTimer = null;
  let sens = 1.6;
  const activePaddleKeys = new Map(); // paddleId -> { hid, mod }

  // Steam Pad default layout (normalized x/y %, scale, mode, paddle keys)
  const PADDLE_KEY_MAP = {
    SPACE: { hid: 0x2C, mod: 0, short: 'SPC' },
    SHIFT: { hid: 0, mod: 2, short: 'SHF' },
    CTRL: { hid: 0, mod: 1, short: 'CTL' },
    E: { hid: 0x08, mod: 0, short: 'E' },
    R: { hid: 0x15, mod: 0, short: 'R' },
    Q: { hid: 0x14, mod: 0, short: 'Q' },
    F: { hid: 0x09, mod: 0, short: 'F' },
    C: { hid: 0x06, mod: 0, short: 'C' },
    TAB: { hid: 0x2B, mod: 0, short: 'TAB' },
    ESC: { hid: 0x29, mod: 0, short: 'ESC' },
  };

  function defaultSteamLayout() {
    return {
      mode: 'steam',
      slots: {
        dpad: { x: 19, y: 14, s: 1 },
        abxy: { x: 81, y: 14, s: 1 },
        lstick: { x: 22, y: 42, s: 0.9 },
        rstick: { x: 78, y: 42, s: 0.9 },
        lpad: { x: 24, y: 71, s: 1, padMode: 'scroll' },
        rpad: { x: 76, y: 71, s: 1, padMode: 'look' },
        l4: { x: 14, y: 92, s: 1, key: 'SPACE' },
        l5: { x: 36, y: 92, s: 1, key: 'SHIFT' },
        r5: { x: 64, y: 92, s: 1, key: 'R' },
        r4: { x: 86, y: 92, s: 1, key: 'E' },
      },
    };
  }

  const hasPaddleKey = (k) => typeof k === 'string' && Object.prototype.hasOwnProperty.call(PADDLE_KEY_MAP, k);

  function loadSteamLayout() {
    const def = defaultSteamLayout();
    try {
      const raw = localStorage.getItem(STORAGE_STEAM);
      if (!raw) return def;
      const parsed = JSON.parse(raw);
      if (!parsed || typeof parsed !== 'object') return def;
      const out = defaultSteamLayout();
      if (parsed.mode === 'std' || parsed.mode === 'steam') out.mode = parsed.mode;
      if (parsed.slots && typeof parsed.slots === 'object') {
        for (const [id, base] of Object.entries(out.slots)) {
          const saved = parsed.slots[id];
          if (!saved || typeof saved !== 'object') continue;
          if (Number.isFinite(saved.x)) base.x = Math.max(8, Math.min(92, saved.x));
          if (Number.isFinite(saved.y)) base.y = Math.max(6, Math.min(95, saved.y));
          if (Number.isFinite(saved.s)) base.s = Math.max(0.6, Math.min(1.5, saved.s));
          if (base.padMode && (saved.padMode === 'scroll' || saved.padMode === 'look' || saved.padMode === 'dpad')) {
            base.padMode = saved.padMode;
          }
          if (base.key && hasPaddleKey(saved.key)) {
            base.key = saved.key;
          }
        }
      }
      return out;
    } catch {
      return def;
    }
  }

  let steamLayout = loadSteamLayout();
  let steamEditing = false;
  let selectedSlot = null;

  function saveSteamLayout() {
    try { localStorage.setItem(STORAGE_STEAM, JSON.stringify(steamLayout)); } catch {}
  }

  const $ = (id) => document.getElementById(id);
  const connDot = $('connDot');
  const hostBadge = $('hostBadge');
  const rttBadge = $('rttBadge');
  const authBanner = $('authBanner');
  const pendingBanner = $('pendingBanner');
  const pendingCode = $('pendingCode');
  const pendingMsg = $('pendingMsg');
  const alertBanner = $('alertBanner');
  const alertText = $('alertText');
  const pinInput = $('pinInput');
  const quickPinInput = $('quickPinInput');
  const pairStatus = $('pairStatus');
  const infoEvents = $('infoEvents');

  try {
    const saved = sessionStorage.getItem(STORAGE_PIN) || '';
    pinInput.value = saved;
    quickPinInput.value = saved;
  } catch {}

  function setStatus(state, text) {
    connDot.className = 'dot' + (state === 'ok' ? ' ok' : state === 'warn' ? ' warn' : '');
    hostBadge.textContent = text;
  }

  function showAlert(message) {
    alertText.textContent = message;
    alertBanner.classList.remove('hidden');
  }

  function clearAlert() {
    alertBanner.classList.add('hidden');
    alertText.textContent = '';
  }

  function clearPending() {
    if (pendingCountdownTimer) {
      clearInterval(pendingCountdownTimer);
      pendingCountdownTimer = null;
    }
    pendingExpiresAt = 0;
    pendingBanner.classList.add('hidden');
    pendingCode.textContent = '----';
  }

  function showPending(code, timeoutSec) {
    clearAlert();
    authBanner.classList.add('hidden');
    const cleanCode = code || '----';
    pendingCode.textContent = cleanCode;
    pendingBanner.classList.remove('hidden');
    setStatus('warn', 'APPROVAL');

    if (pendingCountdownTimer) {
      clearInterval(pendingCountdownTimer);
      pendingCountdownTimer = null;
    }

    const sec = Number.isFinite(timeoutSec) && timeoutSec > 0 ? Math.round(timeoutSec) : 0;
    if (sec > 0) {
      pendingExpiresAt = Date.now() + sec * 1000;
      const updateText = () => {
        const left = Math.max(0, Math.ceil((pendingExpiresAt - Date.now()) / 1000));
        if (left > 0) {
          const txt = `Match ${cleanCode} on your PC and click Allow (${left}s left).`;
          pendingMsg.textContent = txt;
          pairStatus.textContent = txt;
        } else {
          pendingMsg.textContent = 'Approval window expired. Tap Connect to try again.';
          pairStatus.textContent = 'Approval window expired. Tap Connect to try again.';
          clearInterval(pendingCountdownTimer);
          pendingCountdownTimer = null;
        }
      };
      updateText();
      pendingCountdownTimer = setInterval(updateText, 1000);
    } else {
      const txt = `Match ${cleanCode} on your PC and click Allow.`;
      pendingMsg.textContent = txt;
      pairStatus.textContent = txt;
    }
  }

  function rejectedMessage(reason) {
    switch (String(reason || '').toLowerCase()) {
      case 'blocked':
        return 'This device is blocked on your PC. Open FlipPad on the PC to unblock it.';
      case 'revoked':
        return 'Access for this device was revoked on your PC. Re-pair from the PC to continue.';
      default:
        return 'Pairing request was denied on your PC. Tap Connect to try again.';
    }
  }

  let activeTab = 'pad';
  let gpSeq = 0;
  function send(msg) {
    if (!ws || ws.readyState !== WebSocket.OPEN) return false;
    ws.send(JSON.stringify(msg));
    if (msg.t !== 'ping' && msg.t !== 'hello') {
      eventCount++;
      if (activeTab === 'link') infoEvents.textContent = String(eventCount);
    }
    return true;
  }

  function sendHello(pinVal) {
    const pin = (pinVal !== undefined ? pinVal : pinInput.value).trim();
    try { sessionStorage.setItem(STORAGE_PIN, pin); } catch {}
    pinInput.value = pin;
    quickPinInput.value = pin;
    clearAlert();
    send({ t: 'hello', name: 'FlipPad Web', proto: 1, pin });
  }

  function emitPaddleKeyState() {
    let mod = 0;
    const keys = [];
    for (const k of activePaddleKeys.values()) {
      mod |= k.mod;
      if (k.hid && !keys.includes(k.hid) && keys.length < 6) keys.push(k.hid);
    }
    // Combine any active user latch while a paddle is pressed without clearing latchedMod on release
    if (keys.length > 0 || mod !== 0) {
      mod |= latchedMod;
    }
    send({ t: 'key', mod, keys });
  }

  const activeDpadPointers = new Map();
  let clipDirty = false;
  let clipOverwriteConfirm = false;

  function releaseAllInputs() {
    if (gpTimer) {
      clearInterval(gpTimer);
      gpTimer = null;
    }
    activeDpadPointers.clear();
    if (mouseButtons !== 0) {
      mouseButtons = 0;
      send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: 0 });
    }
    document.querySelectorAll('.mbtn.pressed').forEach((b) => b.classList.remove('pressed'));
    if (activePaddleKeys.size > 0 || latchedMod !== 0) {
      activePaddleKeys.clear();
      latchedMod = 0;
      send({ t: 'key', mod: 0, keys: [] });
    }
    document.querySelectorAll('.kbtn.mod').forEach((m) => {
      m.classList.remove('active');
      m.setAttribute('aria-pressed', 'false');
    });
    document.querySelectorAll('.paddle-btn.pressed').forEach((b) => b.classList.remove('pressed'));
    if (gpState.btn || gpState.lx || gpState.ly || gpState.rx || gpState.ry || gpState.lt || gpState.rt || gpState.dx || gpState.dy) {
      gpState = { lx: 0, ly: 0, rx: 0, ry: 0, lt: 0, rt: 0, dx: 0, dy: 0, btn: 0 };
      gpSeq += 1;
      send({ t: 'gamepad', seq: gpSeq, ...gpState });
    }
    document.querySelectorAll('.gbtn.pressed').forEach((b) => b.classList.remove('pressed'));
    document.querySelectorAll('.stick-knob').forEach((k) => { k.style.transform = ''; });
  }

  function connect() {
    if (reconnectTimer) {
      clearTimeout(reconnectTimer);
      reconnectTimer = null;
    }
    if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) {
      ws.close();
    }
    const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
    const url = `${proto}//${location.host}/ws`;
    setStatus('warn', 'CONNECTING');
    clearPending();
    pairStatus.textContent = 'Connecting to PC…';

    const myWs = new WebSocket(url);
    ws = myWs;
    myWs.onopen = () => {
      if (ws !== myWs) return;
      clearAlert();
      sendHello();
      if (pingTimer) clearInterval(pingTimer);
      pingTimer = setInterval(() => {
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
        pinRequired = !authenticated;
        clearPending();
        if (msg.pinOk) {
          clearAlert();
          setStatus('ok', msg.hostName || 'ONLINE');
          authBanner.classList.add('hidden');
          pairStatus.textContent = `Connected to ${msg.hostName || 'PC'} (${msg.os || 'windows'} v${msg.version || '1.0.0'})`;
          send({ t: 'telemetry' });
        } else {
          setStatus('warn', 'CODE NEEDED');
          authBanner.classList.remove('hidden');
          pairStatus.textContent = 'Enter the 4-digit pairing code shown on your PC.';
        }
        refreshInfo();
      } else if (msg.t === 'pair_pending') {
        authenticated = false;
        showPending(msg.verifyCode, msg.timeoutSec);
      } else if (msg.t === 'pair_rejected') {
        authenticated = false;
        clearPending();
        authBanner.classList.add('hidden');
        const reasonText = rejectedMessage(msg.reason);
        setStatus('err', msg.reason === 'blocked' ? 'BLOCKED' : msg.reason === 'revoked' ? 'REVOKED' : 'DENIED');
        pairStatus.textContent = reasonText;
        showAlert(reasonText);
      } else if (msg.t === 'pong' && typeof msg.ts === 'number') {
        const rtt = Math.max(0, Date.now() - msg.ts);
        rttBadge.textContent = `${rtt} ms`;
      } else if (msg.t === 'telemetry') {
        const cpuRam = $('infoCpuRam');
        const pcBat = $('infoPcBat');
        const activeApp = $('infoActiveApp');
        if (cpuRam) cpuRam.textContent = `${msg.cpu ?? '-'}% CPU / ${msg.ram ?? '-'}% RAM`;
        if (pcBat) pcBat.textContent = msg.bat >= 0 ? `${msg.bat}%${msg.ac ? ' (AC)' : ''}` : 'Desktop (AC)';
        if (activeApp) {
          const elevTag = msg.elevated ? ' (Elevated window)' : '';
          activeApp.textContent = (msg.app || '-') + elevTag;
        }
      } else if (msg.t === 'clipboard') {
        const clipInput = $('clipInput');
        const clipStatus = $('clipStatus');
        const incoming = msg.text || '';
        if (clipInput && clipDirty && clipInput.value && clipInput.value !== incoming && !clipOverwriteConfirm) {
          clipOverwriteConfirm = true;
          if (clipStatus) clipStatus.textContent = 'Unsaved text in box — tap Pull again to overwrite';
        } else {
          if (clipInput) clipInput.value = incoming;
          clipDirty = false;
          clipOverwriteConfirm = false;
          if (clipStatus) clipStatus.textContent = incoming ? `Pulled ${incoming.length} chars from PC` : 'PC clipboard is empty';
        }
      } else if (msg.t === 'clip_ack') {
        const clipStatus = $('clipStatus');
        if (clipStatus) clipStatus.textContent = msg.ok ? 'Pushed to PC clipboard' : 'Clipboard write blocked';
      } else if (msg.t === 'error') {
        if (msg.code === 'AUTH_REQUIRED') {
          clearPending();
          authBanner.classList.remove('hidden');
          setStatus('warn', 'CODE NEEDED');
          const txt = 'Enter the 4-digit pairing code shown on your PC.';
          pairStatus.textContent = txt;
          showAlert(txt);
        } else if (msg.code === 'RATE_LIMITED') {
          const txt = 'Too many incorrect codes. Wait a moment before trying again.';
          setStatus('warn', 'RATE LIMITED');
          pairStatus.textContent = txt;
          showAlert(txt);
        } else if (msg.code === 'ECDH_FAILED') {
          authenticated = false;
          clearPending();
          const txt = 'Secure handshake failed. Refresh this page or restart FlipPad on your PC.';
          setStatus('err', 'HANDSHAKE ERR');
          pairStatus.textContent = txt;
          showAlert(txt);
        } else if (msg.code === 'ENC_REQUIRED' || msg.code === 'ENC_INVALID' || msg.code === 'ENC_NOT_READY') {
          const txt = 'Session security error. Refresh this page to reconnect.';
          setStatus('err', 'SESSION ERR');
          pairStatus.textContent = txt;
          showAlert(txt);
        } else if (msg.msg || msg.code) {
          const txt = msg.msg || `Request rejected (${msg.code}).`;
          pairStatus.textContent = txt;
          showAlert(txt);
        }
      }
    };

    myWs.onclose = () => {
      if (ws !== myWs) return;
      authenticated = false;
      releaseAllInputs();
      clearPending();
      if (pingTimer) {
        clearInterval(pingTimer);
        pingTimer = null;
      }
      setStatus('err', 'OFFLINE');
      rttBadge.textContent = '-- ms';
      pairStatus.textContent = 'Disconnected. Reconnecting…';
      reconnectTimer = setTimeout(connect, 2000);
    };

    myWs.onerror = () => {
      if (ws !== myWs) return;
      setStatus('err', 'ERROR');
    };
  }

  async function refreshInfo() {
    try {
      const res = await fetch('/api/info');
      if (!res.ok) return;
      const info = await res.json();
      $('infoHost').textContent = info.hostName || '-';
      $('infoOs').textContent = `${info.os || 'windows'} v${info.version || '1.0.0'}`;
      $('infoLan').textContent = (info.lanIps && info.lanIps.length) ? info.lanIps.join(', ') : '-';
      $('infoTs').textContent = info.tailscaleIp || 'Not detected';
      $('infoGamepad').textContent = info.vigem
        ? `ViGEmBus (${info.gamepadMode})`
        : `Keyboard mapping (${info.gamepadMode})`;
      $('gameNote').textContent = info.vigem
        ? 'ViGEmBus ready.'
        : 'Keyboard mapping active when ViGEmBus is not installed.';
    } catch {}
  }

  // Clipboard buttons (bound immediately on init so they always work even before /api/info returns)
  const clipInputEl = $('clipInput');
  const clipPushBtn = $('clipPushBtn');
  const clipPullBtn = $('clipPullBtn');
  if (clipInputEl) {
    clipInputEl.addEventListener('input', () => {
      clipDirty = true;
      clipOverwriteConfirm = false;
    });
  }
  if (clipPushBtn) {
    clipPushBtn.addEventListener('click', () => {
      const val = (clipInputEl && clipInputEl.value) || '';
      clipDirty = false;
      clipOverwriteConfirm = false;
      send({ t: 'clip_set', text: val });
    });
  }
  if (clipPullBtn) {
    clipPullBtn.addEventListener('click', () => {
      send({ t: 'clip_get' });
    });
  }

  // Tabs
  document.querySelectorAll('.tab').forEach((btn) => {
    btn.addEventListener('click', () => {
      const target = btn.dataset.tab;
      if (target !== activeTab) releaseAllInputs();
      activeTab = target;
      document.querySelectorAll('.tab').forEach((t) => {
        const on = t === btn;
        t.classList.toggle('active', on);
        t.setAttribute('aria-selected', on ? 'true' : 'false');
      });
      document.querySelectorAll('.panel').forEach((p) => p.classList.toggle('active', p.id === `panel-${target}`));
      if (target === 'link') {
        infoEvents.textContent = String(eventCount);
        refreshInfo();
      }
    });
  });

  // Pairing buttons & Enter-key submit
  const submitPair = () => {
    if (ws && ws.readyState === WebSocket.OPEN) sendHello(pinInput.value);
    else connect();
  };
  $('pairBtn').addEventListener('click', submitPair);
  pinInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      submitPair();
    }
  });

  const submitQuickPair = () => {
    if (ws && ws.readyState === WebSocket.OPEN) sendHello(quickPinInput.value);
    else {
      pinInput.value = quickPinInput.value;
      connect();
    }
  };
  $('quickPinBtn').addEventListener('click', submitQuickPair);
  quickPinInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      submitQuickPair();
    }
  });

  // Sensitivity
  const sensSlider = $('sensSlider');
  const sensVal = $('sensVal');
  sensSlider.addEventListener('input', () => {
    sens = parseFloat(sensSlider.value) || 1.6;
    sensVal.textContent = `${sens.toFixed(1)}×`;
  });

  // Touchpad (1-finger move + tap LMB, 2-finger scroll + tap RMB)
  const touchpad = $('touchpad');
  const touches = new Map();
  let accX = 0;
  let accY = 0;
  let accScrollY = 0;
  let accScrollX = 0;
  let gestureStartTime = 0;
  let maxFingers = 0;
  let movedDist = 0;

  touchpad.addEventListener('pointerdown', (e) => {
    touchpad.setPointerCapture(e.pointerId);
    touches.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (touches.size === 1) {
      gestureStartTime = Date.now();
      maxFingers = 1;
      movedDist = 0;
    } else if (touches.size > maxFingers) {
      maxFingers = touches.size;
    }
  });

  touchpad.addEventListener('pointermove', (e) => {
    const prev = touches.get(e.pointerId);
    if (!prev) return;
    const rawDx = e.clientX - prev.x;
    const rawDy = e.clientY - prev.y;
    prev.x = e.clientX;
    prev.y = e.clientY;
    movedDist += Math.hypot(rawDx, rawDy);

    if (touches.size === 1) {
      accX += rawDx * sens;
      accY += rawDy * sens;
      const dx = Math.trunc(accX);
      const dy = Math.trunc(accY);
      if (dx !== 0 || dy !== 0) {
        accX -= dx;
        accY -= dy;
        send({ t: 'mouse', dx, dy, wheel: 0, pan: 0, btn: mouseButtons });
      }
    } else if (touches.size >= 2) {
      accScrollY += (-rawDy) / 28;
      accScrollX += rawDx / 32;
      const wheel = Math.trunc(accScrollY);
      const pan = Math.trunc(accScrollX);
      if (wheel !== 0 || pan !== 0) {
        accScrollY -= wheel;
        accScrollX -= pan;
        send({ t: 'mouse', dx: 0, dy: 0, wheel, pan, btn: mouseButtons });
      }
    }
  });

  const endTouch = (e) => {
    if (!touches.has(e.pointerId)) return;
    touches.delete(e.pointerId);
    if (touches.size === 0) {
      const elapsed = Date.now() - gestureStartTime;
      if (e.type === 'pointerup' && elapsed < 260 && movedDist < 12) {
        const bit = maxFingers >= 2 ? 2 : 1;
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons | bit });
        setTimeout(() => {
          send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
        }, 25);
      }
      accX = accY = accScrollX = accScrollY = 0;
    }
  };
  touchpad.addEventListener('pointerup', endTouch);
  touchpad.addEventListener('pointercancel', endTouch);
  touchpad.addEventListener('lostpointercapture', endTouch);

  // Scroll strip
  const scrollStrip = $('scrollStrip');
  let stripLastY = null;
  let stripAcc = 0;
  scrollStrip.addEventListener('pointerdown', (e) => {
    scrollStrip.setPointerCapture(e.pointerId);
    stripLastY = e.clientY;
    stripAcc = 0;
  });
  scrollStrip.addEventListener('pointermove', (e) => {
    if (stripLastY === null) return;
    const dy = e.clientY - stripLastY;
    stripLastY = e.clientY;
    stripAcc += (-dy) / 18;
    const wheel = Math.trunc(stripAcc);
    if (wheel !== 0) {
      stripAcc -= wheel;
      send({ t: 'mouse', dx: 0, dy: 0, wheel, pan: 0, btn: mouseButtons });
    }
  });
  scrollStrip.addEventListener('pointerup', () => { stripLastY = null; });
  scrollStrip.addEventListener('pointercancel', () => { stripLastY = null; });
  scrollStrip.addEventListener('lostpointercapture', () => { stripLastY = null; });

  // Mouse buttons
  document.querySelectorAll('.mbtn').forEach((btn) => {
    const bit = parseInt(btn.dataset.btn, 10);
    const press = (e) => {
      e.preventDefault();
      btn.setPointerCapture(e.pointerId);
      mouseButtons |= bit;
      btn.classList.add('pressed');
      send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
    };
    const release = () => {
      if ((mouseButtons & bit) === 0) return;
      mouseButtons &= ~bit;
      btn.classList.remove('pressed');
      send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons });
    };
    btn.addEventListener('pointerdown', press);
    btn.addEventListener('pointerup', release);
    btn.addEventListener('pointercancel', release);
    btn.addEventListener('lostpointercapture', release);
  });

  // Keyboard
  const textInput = $('textInput');
  const sendText = () => {
    let s = textInput.value.slice(0, 4096);
    if (s.length === 4096) {
      const lastCode = s.charCodeAt(s.length - 1);
      if (lastCode >= 0xD800 && lastCode <= 0xDBFF) {
        s = s.slice(0, -1);
      }
    }
    if (!s) return;
    send({ t: 'text', s });
    textInput.value = '';
  };
  $('sendTextBtn').addEventListener('click', sendText);
  textInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      e.preventDefault();
      sendText();
    }
  });

  document.querySelectorAll('.kbtn.mod').forEach((btn) => {
    const bit = parseInt(btn.dataset.mod, 10);
    btn.addEventListener('click', () => {
      latchedMod ^= bit;
      const isOn = (latchedMod & bit) !== 0;
      btn.classList.toggle('active', isOn);
      btn.setAttribute('aria-pressed', isOn ? 'true' : 'false');
    });
  });

  let keyTapSeq = 0;
  document.querySelectorAll('.kbtn[data-hid]').forEach((btn) => {
    const hid = parseInt(btn.dataset.hid, 10);
    btn.addEventListener('click', () => {
      const seq = ++keyTapSeq;
      send({ t: 'key', mod: latchedMod, keys: [hid] });
      setTimeout(() => {
        if (seq !== keyTapSeq) return;
        if (activePaddleKeys.size > 0) {
          emitPaddleKeyState();
        } else {
          send({ t: 'key', mod: 0, keys: [] });
        }
        latchedMod = 0;
        document.querySelectorAll('.kbtn.mod').forEach((m) => {
          m.classList.remove('active');
          m.setAttribute('aria-pressed', 'false');
        });
      }, 28);
    });
  });

  // Deck actions
  document.querySelectorAll('.dbtn-tile[data-sys]').forEach((btn) => {
    btn.addEventListener('click', () => {
      send({ t: 'system', cmd: btn.dataset.sys });
    });
  });
  document.querySelectorAll('.dbtn-tile[data-consumer]').forEach((btn) => {
    const id = parseInt(btn.dataset.consumer, 10);
    btn.addEventListener('click', () => {
      send({ t: 'consumer', id });
    });
  });

  // Gamepad
  function pushGamepad() {
    gpSeq += 1;
    send({ t: 'gamepad', seq: gpSeq, ...gpState });
  }
  function ensureGamepadLoop() {
    const active = gpState.lx || gpState.ly || gpState.rx || gpState.ry || gpState.lt || gpState.rt || gpState.dx || gpState.dy || gpState.btn;
    if (active && !gpTimer) {
      gpTimer = setInterval(pushGamepad, 16);
    } else if (!active && gpTimer) {
      clearInterval(gpTimer);
      gpTimer = null;
    }
  }

  document.querySelectorAll('.gbtn[data-gbtn]').forEach((btn) => {
    const bit = parseInt(btn.dataset.gbtn, 10);
    btn.addEventListener('pointerdown', (e) => {
      e.preventDefault();
      btn.setPointerCapture(e.pointerId);
      gpState.btn |= bit;
      btn.classList.add('pressed');
      pushGamepad();
      ensureGamepadLoop();
    });
    const rel = () => {
      if ((gpState.btn & bit) === 0) return;
      gpState.btn &= ~bit;
      btn.classList.remove('pressed');
      pushGamepad();
      ensureGamepadLoop();
    };
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  function recomputeDpadState() {
    let dx = 0;
    let dy = 0;
    for (const entry of activeDpadPointers.values()) {
      if (entry.dx !== 0) dx = entry.dx;
      if (entry.dy !== 0) dy = entry.dy;
    }
    gpState.dx = dx;
    gpState.dy = dy;
  }

  document.querySelectorAll('.gbtn[data-dpad]').forEach((btn) => {
    const [dx, dy] = btn.dataset.dpad.split(',').map(Number);
    btn.addEventListener('pointerdown', (e) => {
      e.preventDefault();
      btn.setPointerCapture(e.pointerId);
      activeDpadPointers.set(e.pointerId, { dx, dy, btn });
      recomputeDpadState();
      btn.classList.add('pressed');
      pushGamepad();
      ensureGamepadLoop();
    });
    const rel = (e) => {
      if (!activeDpadPointers.has(e.pointerId)) return;
      activeDpadPointers.delete(e.pointerId);
      recomputeDpadState();
      const stillPressed = Array.from(activeDpadPointers.values()).some((entry) => entry.btn === btn);
      if (!stillPressed) btn.classList.remove('pressed');
      pushGamepad();
      ensureGamepadLoop();
    };
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  function bindStick(padId, knobId, axisX, axisY) {
    const pad = $(padId);
    const knob = $(knobId);
    let pid = null;
    let cachedRect = null;
    const update = (e, sendNow) => {
      const rect = cachedRect || pad.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0) return;
      const cx = rect.left + rect.width / 2;
      const cy = rect.top + rect.height / 2;
      const maxR = rect.width * 0.36;
      let ox = e.clientX - cx;
      let oy = e.clientY - cy;
      const d = Math.hypot(ox, oy);
      if (d > maxR) {
        ox = (ox / d) * maxR;
        oy = (oy / d) * maxR;
      }
      knob.style.transform = `translate(${ox}px, ${oy}px)`;
      gpState[axisX] = Number((ox / maxR).toFixed(2));
      gpState[axisY] = Number((oy / maxR).toFixed(2));
      if (sendNow || !gpTimer) pushGamepad();
      ensureGamepadLoop();
    };
    pad.addEventListener('pointerdown', (e) => {
      pid = e.pointerId;
      cachedRect = pad.getBoundingClientRect();
      pad.setPointerCapture(pid);
      update(e, true);
    });
    pad.addEventListener('pointermove', (e) => {
      if (e.pointerId !== pid) return;
      update(e, false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      cachedRect = null;
      knob.style.transform = '';
      gpState[axisX] = 0;
      gpState[axisY] = 0;
      pushGamepad();
      ensureGamepadLoop();
    };
    pad.addEventListener('pointerup', rel);
    pad.addEventListener('pointercancel', rel);
    pad.addEventListener('lostpointercapture', rel);
  }

  bindStick('leftStick', 'leftKnob', 'lx', 'ly');
  bindStick('rightStick', 'rightKnob', 'rx', 'ry');
  bindStick('steamLeftStick', 'steamLeftKnob', 'lx', 'ly');
  bindStick('steamRightStick', 'steamRightKnob', 'rx', 'ry');

  // Steam Pad layout renderer, mode switcher, and drag-to-edit inspector
  const gameSteamView = $('gameSteamView');
  const gameClassicView = $('gameClassicView');
  const modeSteamBtn = $('modeSteamBtn');
  const modeStdBtn = $('modeStdBtn');
  const steamEditBtn = $('steamEditBtn');
  const steamResetBtn = $('steamResetBtn');
  const steamEditBar = $('steamEditBar');
  const editSelLabel = $('editSelLabel');
  const editScaleSlider = $('editScaleSlider');
  const editScaleVal = $('editScaleVal');
  const editPaddleRow = $('editPaddleRow');
  const editPaddleKey = $('editPaddleKey');
  const editPadModeRow = $('editPadModeRow');
  const editPadMode = $('editPadMode');

  function padModeShort(m) {
    if (m === 'scroll') return 'SCROLL';
    if (m === 'dpad') return 'DPAD';
    return 'LOOK';
  }

  function applySteamLayout() {
    const isSteam = steamLayout.mode === 'steam';
    modeSteamBtn.classList.toggle('active', isSteam);
    modeStdBtn.classList.toggle('active', !isSteam);
    gameSteamView.classList.toggle('hidden', !isSteam);
    gameClassicView.classList.toggle('hidden', isSteam);
    steamEditBtn.classList.toggle('hidden', !isSteam);
    steamResetBtn.classList.toggle('hidden', !isSteam || !steamEditing);
    steamEditBar.classList.toggle('hidden', !isSteam || !steamEditing);
    gameSteamView.classList.toggle('editing', isSteam && steamEditing);
    steamEditBtn.classList.toggle('active', steamEditing);
    steamEditBtn.textContent = steamEditing ? 'DONE' : 'EDIT';

    document.querySelectorAll('.steam-slot').forEach((el) => {
      const id = el.dataset.slot;
      const cfg = steamLayout.slots[id];
      if (!cfg) return;
      el.style.left = `${cfg.x}%`;
      el.style.top = `${cfg.y}%`;
      el.style.setProperty('--slot-scale', String(cfg.s));
      el.classList.toggle('selected', steamEditing && selectedSlot === id);
      if (cfg.key && hasPaddleKey(cfg.key)) {
        const lbl = $(`keyLabel-${id}`);
        if (lbl) lbl.textContent = PADDLE_KEY_MAP[cfg.key].short;
      }
    });

    $('leftTpModeLabel').textContent = padModeShort(steamLayout.slots.lpad.padMode);
    $('rightTpModeLabel').textContent = padModeShort(steamLayout.slots.rpad.padMode);

    if (steamEditing && selectedSlot && steamLayout.slots[selectedSlot]) {
      const cfg = steamLayout.slots[selectedSlot];
      const slotEl = document.querySelector(`.steam-slot[data-slot="${selectedSlot}"]`);
      editSelLabel.textContent = slotEl ? slotEl.dataset.label : selectedSlot.toUpperCase();
      editScaleSlider.disabled = false;
      editScaleSlider.value = String(cfg.s);
      editScaleVal.textContent = `${cfg.s.toFixed(2)}×`;
      const isPaddle = Boolean(cfg.key);
      const isPad = Boolean(cfg.padMode);
      editPaddleRow.classList.toggle('hidden', !isPaddle);
      if (isPaddle) editPaddleKey.value = cfg.key;
      editPadModeRow.classList.toggle('hidden', !isPad);
      if (isPad) editPadMode.value = cfg.padMode;
    } else if (steamEditing) {
      editSelLabel.textContent = 'SELECT CONTROL';
      editScaleSlider.disabled = true;
      editScaleVal.textContent = '1.0×';
      editPaddleRow.classList.add('hidden');
      editPadModeRow.classList.add('hidden');
    }
  }

  modeSteamBtn.addEventListener('click', () => {
    steamLayout.mode = 'steam';
    saveSteamLayout();
    applySteamLayout();
  });
  modeStdBtn.addEventListener('click', () => {
    steamLayout.mode = 'std';
    steamEditing = false;
    selectedSlot = null;
    saveSteamLayout();
    applySteamLayout();
  });
  steamEditBtn.addEventListener('click', () => {
    releaseAllInputs();
    steamEditing = !steamEditing;
    if (!steamEditing) selectedSlot = null;
    applySteamLayout();
  });
  steamResetBtn.addEventListener('click', () => {
    const mode = steamLayout.mode;
    steamLayout = defaultSteamLayout();
    steamLayout.mode = mode;
    selectedSlot = null;
    saveSteamLayout();
    applySteamLayout();
  });

  editScaleSlider.addEventListener('input', () => {
    if (!selectedSlot || !steamLayout.slots[selectedSlot]) return;
    const val = Math.max(0.6, Math.min(1.5, parseFloat(editScaleSlider.value) || 1));
    steamLayout.slots[selectedSlot].s = Number(val.toFixed(2));
    saveSteamLayout();
    applySteamLayout();
  });

  editPaddleKey.addEventListener('change', () => {
    if (!selectedSlot || !steamLayout.slots[selectedSlot] || !steamLayout.slots[selectedSlot].key) return;
    steamLayout.slots[selectedSlot].key = editPaddleKey.value;
    saveSteamLayout();
    applySteamLayout();
  });

  editPadMode.addEventListener('change', () => {
    if (!selectedSlot || !steamLayout.slots[selectedSlot] || !steamLayout.slots[selectedSlot].padMode) return;
    steamLayout.slots[selectedSlot].padMode = editPadMode.value;
    saveSteamLayout();
    applySteamLayout();
  });

  // Drag-to-reposition slots when in EDIT mode
  document.querySelectorAll('.steam-slot').forEach((el) => {
    const id = el.dataset.slot;
    let dragging = false;
    let pid = null;
    el.addEventListener('pointerdown', (e) => {
      if (!steamEditing) return;
      e.preventDefault();
      e.stopPropagation();
      selectedSlot = id;
      dragging = true;
      pid = e.pointerId;
      el.setPointerCapture(pid);
      applySteamLayout();
    });
    el.addEventListener('pointermove', (e) => {
      if (!steamEditing || !dragging || e.pointerId !== pid) return;
      const rect = gameSteamView.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0) return;
      const xPct = ((e.clientX - rect.left) / rect.width) * 100;
      const yPct = ((e.clientY - rect.top) / rect.height) * 100;
      const sx = Math.round(xPct / 2) * 2;
      const sy = Math.round(yPct / 2) * 2;
      steamLayout.slots[id].x = Math.max(8, Math.min(92, sx));
      steamLayout.slots[id].y = Math.max(6, Math.min(95, sy));
      applySteamLayout();
    });
    const endDrag = (e) => {
      if (!dragging || e.pointerId !== pid) return;
      dragging = false;
      pid = null;
      saveSteamLayout();
    };
    el.addEventListener('pointerup', endDrag);
    el.addEventListener('pointercancel', endDrag);
    el.addEventListener('lostpointercapture', endDrag);
  });

  // Grip paddle buttons (L4, L5, R4, R5) -> keyboard key messages
  document.querySelectorAll('.paddle-btn[data-paddle]').forEach((btn) => {
    const id = btn.dataset.paddle;
    const press = (e) => {
      if (steamEditing) return;
      e.preventDefault();
      btn.setPointerCapture(e.pointerId);
      const keyName = (steamLayout.slots[id] && steamLayout.slots[id].key) || 'SPACE';
      const mapped = hasPaddleKey(keyName) ? PADDLE_KEY_MAP[keyName] : PADDLE_KEY_MAP.SPACE;
      activePaddleKeys.set(id, { hid: mapped.hid, mod: mapped.mod });
      btn.classList.add('pressed');
      emitPaddleKeyState();
    };
    const rel = () => {
      if (!activePaddleKeys.has(id)) return;
      activePaddleKeys.delete(id);
      btn.classList.remove('pressed');
      emitPaddleKeyState();
    };
    btn.addEventListener('pointerdown', press);
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  // Dual grooved Steam trackpads (SCROLL / MOUSE LOOK / DPAD)
  function bindSteamTrackpad(padElId, glowElId, slotId) {
    const pad = $(padElId);
    const glow = $(glowElId);
    let pid = null;
    let lastX = 0;
    let lastY = 0;
    let startX = 0;
    let startY = 0;
    let startTime = 0;
    let moved = 0;
    let accX = 0;
    let accY = 0;
    let lastDpadX = 0;
    let lastDpadY = 0;

    const showGlow = (e) => {
      const rect = pad.getBoundingClientRect();
      glow.style.left = `${e.clientX - rect.left}px`;
      glow.style.top = `${e.clientY - rect.top}px`;
      glow.style.opacity = '1';
    };

    pad.addEventListener('pointerdown', (e) => {
      if (steamEditing) return;
      e.preventDefault();
      pid = e.pointerId;
      pad.setPointerCapture(pid);
      pad.classList.add('active');
      lastX = startX = e.clientX;
      lastY = startY = e.clientY;
      startTime = Date.now();
      moved = 0;
      accX = accY = 0;
      showGlow(e);
    });

    pad.addEventListener('pointermove', (e) => {
      if (e.pointerId !== pid) return;
      const mode = steamLayout.slots[slotId].padMode;
      const rawDx = e.clientX - lastX;
      const rawDy = e.clientY - lastY;
      lastX = e.clientX;
      lastY = e.clientY;
      moved += Math.hypot(rawDx, rawDy);
      showGlow(e);

      if (mode === 'look') {
        accX += rawDx * sens;
        accY += rawDy * sens;
        const dx = Math.trunc(accX);
        const dy = Math.trunc(accY);
        if (dx !== 0 || dy !== 0) {
          accX -= dx;
          accY -= dy;
          send({ t: 'mouse', dx, dy, wheel: 0, pan: 0, btn: mouseButtons });
        }
      } else if (mode === 'scroll') {
        accY += (-rawDy) / 18;
        accX += rawDx / 24;
        const wheel = Math.trunc(accY);
        const pan = Math.trunc(accX);
        if (wheel !== 0 || pan !== 0) {
          accY -= wheel;
          accX -= pan;
          send({ t: 'mouse', dx: 0, dy: 0, wheel, pan, btn: mouseButtons });
        }
      } else if (mode === 'dpad') {
        const ox = e.clientX - startX;
        const oy = e.clientY - startY;
        const nx = ox > 14 ? 1 : ox < -14 ? -1 : 0;
        const ny = oy > 14 ? 1 : oy < -14 ? -1 : 0;
        if (nx !== lastDpadX || ny !== lastDpadY) {
          lastDpadX = nx;
          lastDpadY = ny;
          gpState.dx = nx;
          gpState.dy = ny;
          pushGamepad();
          ensureGamepadLoop();
        }
      }
    });

    const end = (e) => {
      if (e.pointerId !== pid) return;
      const mode = steamLayout.slots[slotId].padMode;
      pid = null;
      pad.classList.remove('active');
      glow.style.opacity = '0';
      if (e.type === 'pointerup' && mode === 'look' && Date.now() - startTime < 220 && moved < 10) {
        send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons | 1 });
        setTimeout(() => send({ t: 'mouse', dx: 0, dy: 0, wheel: 0, pan: 0, btn: mouseButtons }), 25);
      } else if (mode === 'dpad' && (lastDpadX !== 0 || lastDpadY !== 0)) {
        lastDpadX = 0;
        lastDpadY = 0;
        gpState.dx = 0;
        gpState.dy = 0;
        pushGamepad();
        ensureGamepadLoop();
      }
      accX = accY = 0;
    };
    pad.addEventListener('pointerup', end);
    pad.addEventListener('pointercancel', end);
    pad.addEventListener('lostpointercapture', end);
  }

  bindSteamTrackpad('leftTrackpad', 'leftTpGlow', 'lpad');
  bindSteamTrackpad('rightTrackpad', 'rightTpGlow', 'rpad');
  applySteamLayout();

  window.addEventListener('blur', releaseAllInputs);
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) releaseAllInputs();
  });

  // 1-tap fullscreen PWA install prompt when supported by mobile Chrome/Edge
  let deferredInstallPrompt = null;
  const pwaInstallBtn = $('pwaInstallBtn');
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault();
    deferredInstallPrompt = e;
    if (pwaInstallBtn) pwaInstallBtn.classList.remove('hidden');
  });
  if (pwaInstallBtn) {
    pwaInstallBtn.addEventListener('click', async () => {
      if (!deferredInstallPrompt) return;
      deferredInstallPrompt.prompt();
      try { await deferredInstallPrompt.userChoice; } catch {}
      deferredInstallPrompt = null;
      pwaInstallBtn.classList.add('hidden');
    });
  }
  window.addEventListener('appinstalled', () => {
    deferredInstallPrompt = null;
    if (pwaInstallBtn) pwaInstallBtn.classList.add('hidden');
  });

  if ('serviceWorker' in navigator) {
    navigator.serviceWorker.register('/sw.js').catch(() => {});
  }

  refreshInfo();
  connect();
})();
