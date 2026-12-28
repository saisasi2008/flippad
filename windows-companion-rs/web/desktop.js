(() => {
  'use strict';

  const FALLBACK_VERSION = '1.0.14';
  const QR_MODES = ['pair', 'web', 'cert', 'download'];
  const QR_LABELS = { pair: 'pair', web: 'web', cert: 'cert', download: 'apk' };
  const UPDATE_MODES = ['auto', 'notify', 'manual'];
  const ADMIN_TOKEN = (document.querySelector('meta[name="flippad-admin-token"]')?.getAttribute('content') || '').trim();
  const TLS_PREF_KEY = 'flippad.desktop.webTlsPref';
  const DISMISSED_UPDATES_KEY = 'flippad.desktop.dismissedVersions';

  let lastPendingSig = '';
  let lastDevSig = '';
  let lastQrTargetKey = '';
  let lastQrUrl = '';
  let currentPending = [];
  let prevMessagesReceived = null;
  let lastTrafficAt = 0;
  let refreshSeq = 0;
  let refreshInFlight = false;
  let escInFlight = false;
  let offlineMode = false;
  let pendingTickTimer = null;
  let ticketTickTimer = null;
  let resetFeedbackTimer = null;
  let qrTimeoutTimer = null;
  let qrUrlCopyTimer = null;
  let pollTimer = null;
  let telemetryInFlight = false;
  let updatesSupported = true;
  let updateOpenSent = false;
  let lastUpdateStatus = null;
  let lastUpdateState = 'idle';
  let lastUpdateCountdown = 0;
  let lastUpdateNotesVersion = '';
  let lastUpdateNotesText = '';
  let updateConfigInFlight = false;
  let updateActionInFlight = false;
  let updateCancelInFlight = false;
  let activeUpdateModalVariant = null;
  let modalPrevFocusEl = null;
  let settingsOpen = false;
  let settingsPrevFocusEl = null;
  let editingDeviceId = null;
  let activeTicket = null;
  let ticketInFlight = false;
  let ticketCopyTimer = null;
  let lastPendingIds = new Set();

  const inFlightPendingDevices = new Set();
  const inFlightDevices = new Set();
  const dismissedUpdateVersions = loadDismissedVersions();
  const pendingExpiresMap = new Map();
  const copyTimers = new WeakMap();
  const copyValues = new Map();

  const UPDATE_MODE_DESCRIPTIONS = {
    auto: 'Downloads and installs updates when no phone is connected (Windows UAC will confirm).',
    notify: 'Checks automatically and lets you choose when to install.',
    manual: 'Checks only when you click Check for Updates.',
  };
  const SAFE_RELEASE_PREFIX = 'https://github.com/saisasi2008/flippad/';
  const UPDATE_BUSY_STATES = new Set(['checking', 'downloading', 'verifying', 'installing']);

  const consoleChassis = document.getElementById('consoleChassis');
  const mainConsoleView = document.getElementById('mainConsoleView');
  const settingsView = document.getElementById('settingsView');
  const openSettingsBtn = document.getElementById('openSettingsBtn');
  const closeSettingsBtn = document.getElementById('closeSettingsBtn');
  const bannerSettingsBtn = document.getElementById('bannerSettingsBtn');
  const fsPairBtn = document.getElementById('fsPairBtn');
  const fsUpdatesBtn = document.getElementById('fsUpdatesBtn');
  const ledPair = document.getElementById('ledPair');
  const ledReset = document.getElementById('ledReset');
  const ledSettings = document.getElementById('ledSettings');
  const ledUpdates = document.getElementById('ledUpdates');
  const settingsTlsBadge = document.getElementById('settingsTlsBadge');
  const pendingAnnounce = document.getElementById('pendingAnnounce');

  const oledTelemStrip = document.getElementById('oledTelemStrip');
  const oledTelemApp = document.getElementById('oledTelemApp');
  const settingsTelemGrid = document.getElementById('settingsTelemGrid');

  const updatesSection = document.getElementById('updatesSection');
  const updateTitleDot = document.getElementById('updateTitleDot');
  const updateStatusBadge = document.getElementById('updateStatusBadge');
  const updateModeButtons = Array.from(document.querySelectorAll('.update-mode-btn[data-update-mode]'));
  const updateModeDesc = document.getElementById('updateModeDesc');
  const updateProgressWrap = document.getElementById('updateProgressWrap');
  const updateProgressTrack = document.getElementById('updateProgressTrack');
  const updateProgressFill = document.getElementById('updateProgressFill');
  const updateProgressText = document.getElementById('updateProgressText');
  const updateBlockedReason = document.getElementById('updateBlockedReason');
  const updateErrorMsg = document.getElementById('updateErrorMsg');
  const updateNotesDetails = document.getElementById('updateNotesDetails');
  const updateNotesSummary = document.getElementById('updateNotesSummary');
  const updateNotesBody = document.getElementById('updateNotesBody');
  const updateCheckBtn = document.getElementById('updateCheckBtn');
  const updateInstallBtn = document.getElementById('updateInstallBtn');
  const updateCancelBtn = document.getElementById('updateCancelBtn');
  const updateMeta = document.getElementById('updateMeta');
  const updateReleaseLink = document.getElementById('updateReleaseLink');

  const updateModal = document.getElementById('updateModal');
  const updateModalDot = document.getElementById('updateModalDot');
  const updateModalTitle = document.getElementById('updateModalTitle');
  const updateModalBadge = document.getElementById('updateModalBadge');
  const updateModalDesc = document.getElementById('updateModalDesc');
  const updateModalProgressWrap = document.getElementById('updateModalProgressWrap');
  const updateModalProgressTrack = document.getElementById('updateModalProgressTrack');
  const updateModalProgressFill = document.getElementById('updateModalProgressFill');
  const updateModalProgressText = document.getElementById('updateModalProgressText');
  const updateModalBlocked = document.getElementById('updateModalBlocked');
  const updateModalError = document.getElementById('updateModalError');
  const updateModalNotes = document.getElementById('updateModalNotes');
  const updateModalSecondaryBtn = document.getElementById('updateModalSecondaryBtn');
  const updateModalPrimaryBtn = document.getElementById('updateModalPrimaryBtn');

  const ticketBtn = document.getElementById('ticketBtn');
  const ticketBox = document.getElementById('ticketBox');
  const ticketCode = document.getElementById('ticketCode');
  const ticketExpiry = document.getElementById('ticketExpiry');
  const ticketCopyBtn = document.getElementById('ticketCopyBtn');

  const actionError = document.getElementById('actionError');
  const actionErrorText = document.getElementById('actionErrorText');
  const actionErrorClose = document.getElementById('actionErrorClose');

  const qrTabs = Array.from(document.querySelectorAll('.qr-tab[data-qr-mode]'));
  const qrFrame = document.getElementById('qrFrame');
  const qrImg = document.getElementById('qrImg');
  const qrError = document.getElementById('qrError');
  const qrErrorText = document.getElementById('qrErrorText');
  const qrRetryBtn = document.getElementById('qrRetryBtn');
  const qrProtoToggle = document.getElementById('qrProtoToggle');
  const qrTlsHttpsBtn = document.getElementById('qrTlsHttpsBtn');
  const qrTlsHttpBtn = document.getElementById('qrTlsHttpBtn');
  const qrModeHint = document.getElementById('qrModeHint');
  const qrPanelStage = document.getElementById('qrPanelStage');
  const qrUrlRow = document.getElementById('qrUrlRow');
  const qrUrlText = document.getElementById('qrUrlText');
  const qrUrlAction = document.getElementById('qrUrlAction');

  const dialQrFocus = document.getElementById('dialQrFocus');
  const dialQrFocusFace = document.getElementById('dialQrFocusFace');
  const dialQrFocusVal = document.getElementById('dialQrFocusVal');
  const dialSpunSelector = document.getElementById('dialSpunSelector');
  const dialSpunCap = document.getElementById('dialSpunCap');
  const dialSpunVal = document.getElementById('dialSpunVal');
  const dialActionHint = document.getElementById('dialActionHint');
  const dialLinkFace = document.getElementById('dialLinkFace');
  const dialLinkVal = document.getElementById('dialLinkVal');

  let currentQrMode = 'pair';
  let webTlsPref = loadTlsPref();
  let lastInfo = null;

  function loadTlsPref() {
    try {
      const v = localStorage.getItem(TLS_PREF_KEY);
      if (v === 'http' || v === 'https') return v;
    } catch {}
    return 'auto';
  }

  function saveTlsPref(val) {
    webTlsPref = val;
    try { localStorage.setItem(TLS_PREF_KEY, val); } catch {}
  }

  function loadDismissedVersions() {
    try {
      const raw = JSON.parse(localStorage.getItem(DISMISSED_UPDATES_KEY) || '[]');
      if (Array.isArray(raw)) {
        return new Set(raw.filter((s) => typeof s === 'string' && s.length < 32).slice(0, 32));
      }
    } catch {}
    return new Set();
  }

  function saveDismissedVersions() {
    try {
      localStorage.setItem(DISMISSED_UPDATES_KEY, JSON.stringify([...dismissedUpdateVersions].slice(-32)));
    } catch {}
  }

  function adminHeaders(extra = {}) {
    const h = { ...extra };
    if (ADMIN_TOKEN && ADMIN_TOKEN !== '__FLIPPAD_ADMIN_TOKEN__') {
      h['X-FlipPad-Admin-Token'] = ADMIN_TOKEN;
    }
    return h;
  }

  function announcePending(text) {
    if (!pendingAnnounce) return;
    pendingAnnounce.textContent = '';
    setTimeout(() => { pendingAnnounce.textContent = text; }, 20);
  }

  // ===== HiDPI Dot-Matrix VU Meter Ballistics =====
  const reducedMotionQuery = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)');
  function prefersReducedMotion() {
    return Boolean(reducedMotionQuery && reducedMotionQuery.matches);
  }

  function createVuColumn(canvasId) {
    const canvas = document.getElementById(canvasId);
    const ctx = canvas ? canvas.getContext('2d') : null;
    const CSS_W = 36;
    const CSS_H = 152;
    const COLS = 5;
    const ROWS = 14;
    const levels = new Array(COLS).fill(0);
    const targets = new Array(COLS).fill(0);
    const peaks = new Array(COLS).fill(0);
    const peakHoldMs = new Array(COLS).fill(0);
    let rafId = 0;
    let lastTs = 0;

    function configureDpr() {
      if (!ctx || !canvas) return;
      const dpr = Math.max(1, Math.min(3, window.devicePixelRatio || 1));
      canvas.width = Math.round(CSS_W * dpr);
      canvas.height = Math.round(CSS_H * dpr);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }

    function draw() {
      if (!ctx || !canvas) return;
      ctx.clearRect(0, 0, CSS_W, CSS_H);
      const padX = 2;
      const padY = 4;
      const cellW = (CSS_W - padX * 2) / COLS;
      const cellH = (CSS_H - padY * 2) / ROWS;
      const r = Math.min(cellW, cellH) * 0.31;

      for (let c = 0; c < COLS; c++) {
        const litCount = Math.round(levels[c] * ROWS);
        const peakRow = peaks[c] > 0.04 ? Math.min(ROWS - 1, Math.floor(peaks[c] * ROWS)) : -1;
        for (let row = 0; row < ROWS; row++) {
          const idxFromBot = ROWS - 1 - row;
          const cx = padX + c * cellW + cellW * 0.5;
          const cy = padY + row * cellH + cellH * 0.5;
          const ratio = (idxFromBot + 1) / ROWS;
          let color = '#22252a';
          if (idxFromBot < litCount) {
            color = ratio >= 0.88 ? '#ff5a1a' : ratio >= 0.7 ? '#ffbf75' : '#efefea';
          } else if (idxFromBot === peakRow && !prefersReducedMotion()) {
            color = ratio >= 0.85 ? '#ff5a1a' : '#ffbf75';
          }
          ctx.fillStyle = color;
          ctx.beginPath();
          ctx.arc(cx, cy, r, 0, Math.PI * 2);
          ctx.fill();
        }
      }
    }

    function step(ts) {
      if (!lastTs) lastTs = ts;
      const dt = Math.min(0.1, Math.max(0.001, (ts - lastTs) / 1000));
      lastTs = ts;
      const attackK = 1 - Math.exp(-dt / 0.016);
      const decayK = 1 - Math.exp(-dt / 0.220);
      let active = false;

      for (let c = 0; c < COLS; c++) {
        const tgt = targets[c];
        const k = tgt > levels[c] ? attackK : decayK;
        levels[c] += (tgt - levels[c]) * k;
        if (levels[c] < 0.008 && tgt === 0) levels[c] = 0;

        if (levels[c] >= peaks[c]) {
          peaks[c] = levels[c];
          peakHoldMs[c] = 600;
        } else if (peakHoldMs[c] > 0) {
          peakHoldMs[c] -= dt * 1000;
        } else {
          peaks[c] = Math.max(levels[c], peaks[c] - 0.95 * dt);
        }
        targets[c] = Math.max(0, targets[c] - dt * 2.8);
        if (levels[c] > 0.008 || peaks[c] > 0.01 || targets[c] > 0.008) active = true;
      }

      draw();
      if (active && !document.hidden) {
        rafId = requestAnimationFrame(step);
      } else {
        rafId = 0;
        lastTs = 0;
      }
    }

    function ensureRunning() {
      if (prefersReducedMotion()) {
        for (let c = 0; c < COLS; c++) {
          levels[c] = targets[c];
          peaks[c] = 0;
          targets[c] = 0;
        }
        draw();
        return;
      }
      if (!rafId && !document.hidden) {
        lastTs = 0;
        rafId = requestAnimationFrame(step);
      }
    }

    configureDpr();
    draw();
    window.addEventListener('resize', () => { configureDpr(); draw(); });

    return {
      pulse(intensity) {
        const v = Math.max(0, Math.min(1, intensity));
        for (let c = 0; c < COLS; c++) {
          const spread = 0.62 + 0.38 * Math.sin((c + 1) * 1.15);
          targets[c] = Math.max(targets[c], Math.min(1, v * spread));
        }
        ensureRunning();
      },
      setBar(fraction) {
        const v = Math.max(0, Math.min(1, fraction));
        for (let c = 0; c < COLS; c++) {
          targets[c] = Math.max(0, Math.min(1, v - (COLS - 1 - c) * 0.05));
        }
        ensureRunning();
      },
    };
  }

  const vuLeft = createVuColumn('vuLeft');
  const vuRight = createVuColumn('vuRight');

  // ===== Settings View =====
  function openSettings(focusTarget) {
    if (settingsOpen) {
      if (focusTarget) focusTarget.focus();
      return;
    }
    settingsPrevFocusEl = document.activeElement;
    settingsOpen = true;
    mainConsoleView.classList.add('hidden');
    settingsView.classList.remove('hidden');
    ledSettings?.classList.add('lit');
    vuRight.pulse(0.65);
    try { (focusTarget || closeSettingsBtn)?.focus(); } catch {}
  }

  function closeSettings() {
    if (!settingsOpen) return;
    settingsOpen = false;
    settingsView.classList.add('hidden');
    mainConsoleView.classList.remove('hidden');
    ledSettings?.classList.remove('lit');
    vuLeft.pulse(0.42);
    if (settingsPrevFocusEl && typeof settingsPrevFocusEl.focus === 'function' && document.contains(settingsPrevFocusEl)) {
      try { settingsPrevFocusEl.focus(); } catch {}
    }
    settingsPrevFocusEl = null;
  }

  openSettingsBtn?.addEventListener('click', () => openSettings());
  closeSettingsBtn?.addEventListener('click', closeSettings);
  bannerSettingsBtn?.addEventListener('click', () => openSettings(document.getElementById('openWifiSettingsBtn')));
  fsUpdatesBtn?.addEventListener('click', () => {
    const target = (!updateInstallBtn.classList.contains('hidden') && !updateInstallBtn.disabled)
      ? updateInstallBtn
      : updateCheckBtn;
    openSettings(target);
  });

  // ===== Rotary Dials (Aligned with Meris §6.7: Left = Update Mode, Center = Pages/QR, Right = TLS) =====
  function attachDetentDial(elNode, count, onSelect) {
    if (!elNode) return null;
    let idx = 0;
    let dragging = false;
    let startY = 0;
    let startIdx = 0;

    function commit(next) {
      const clamped = Math.max(0, Math.min(count - 1, Math.round(next)));
      if (clamped !== idx) {
        idx = clamped;
        onSelect(idx);
      }
    }

    elNode.addEventListener('pointerdown', (e) => {
      try { elNode.setPointerCapture?.(e.pointerId); } catch {}
      dragging = true;
      startY = e.clientY;
      startIdx = idx;
    });
    elNode.addEventListener('pointermove', (e) => {
      if (!dragging) return;
      const dy = startY - e.clientY;
      const span = e.shiftKey ? 180 : 90;
      commit(startIdx + (dy / span) * (count - 1));
    });
    elNode.addEventListener('pointerup', (e) => {
      if (!dragging) return;
      dragging = false;
      if (Math.abs(e.clientY - startY) < 5) {
        onSelect((idx + 1) % count);
      }
    });
    elNode.addEventListener('pointercancel', () => { dragging = false; });
    elNode.addEventListener('lostpointercapture', () => { dragging = false; });
    elNode.addEventListener('wheel', (e) => {
      e.preventDefault();
      commit(idx + (e.deltaY < 0 ? 1 : -1));
    }, { passive: false });
    elNode.addEventListener('keydown', (e) => {
      if (e.key === 'ArrowRight' || e.key === 'ArrowUp') { e.preventDefault(); commit(idx + 1); }
      else if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') { e.preventDefault(); commit(idx - 1); }
      else if (e.key === 'Home') { e.preventDefault(); commit(0); }
      else if (e.key === 'End') { e.preventDefault(); commit(count - 1); }
      else if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onSelect((idx + 1) % count); }
    });

    return {
      setIndex(v) { idx = Math.max(0, Math.min(count - 1, v)); },
    };
  }

  const updateModeDial = attachDetentDial(dialQrFocus, UPDATE_MODES.length, (i) => {
    const mode = UPDATE_MODES[i];
    if (mode && lastUpdateState !== 'installing') postUpdateConfig(mode);
  });
  const qrDial = attachDetentDial(dialSpunSelector, QR_MODES.length, (i) => setQrMode(QR_MODES[i]));

  function syncHardwareDials(mode) {
    const i = Math.max(0, QR_MODES.indexOf(mode));
    const deg = -110 + (i / (QR_MODES.length - 1)) * 220;
    const lbl = QR_LABELS[mode] || mode;
    qrDial?.setIndex(i);
    if (dialSpunCap) dialSpunCap.style.transform = `rotate(${deg}deg)`;
    if (dialSpunVal) dialSpunVal.textContent = `[ ${lbl} ]`;
    if (dialSpunSelector) {
      dialSpunSelector.setAttribute('aria-valuenow', String(i));
      dialSpunSelector.setAttribute('aria-valuetext', lbl);
    }

    const uMode = normalizeUpdateMode(lastUpdateStatus?.mode);
    const ui = Math.max(0, UPDATE_MODES.indexOf(uMode));
    const uDeg = -85 + (ui / (UPDATE_MODES.length - 1)) * 170;
    updateModeDial?.setIndex(ui);
    if (dialQrFocusFace) dialQrFocusFace.style.transform = `rotate(${uDeg}deg)`;
    if (dialQrFocusVal) dialQrFocusVal.textContent = uMode;
    if (dialQrFocus) {
      dialQrFocus.setAttribute('aria-valuenow', String(ui));
      dialQrFocus.setAttribute('aria-valuetext', uMode);
    }

    const useTls = isWebTlsActive();
    if (dialLinkFace) dialLinkFace.style.transform = `rotate(${useTls ? 45 : -45}deg)`;
    if (dialLinkVal) dialLinkVal.textContent = useTls ? 'https' : 'http';
    if (dialActionHint) {
      dialActionHint.setAttribute('aria-pressed', useTls ? 'true' : 'false');
    }

    if (ledPair) {
      ledPair.classList.toggle('lit', mode === 'pair' || currentPending.length > 0);
    }
  }

  if (dialActionHint) {
    const toggleTls = () => {
      if (!lastInfo || !lastInfo.httpsEnabled) {
        saveTlsPref('http');
        showActionError('HTTPS is not running on this PC.');
        return;
      }
      saveTlsPref(isWebTlsActive() ? 'http' : 'https');
      refreshQrIfNeeded(true);
    };
    dialActionHint.addEventListener('click', toggleTls);
    dialActionHint.addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); toggleTls(); }
    });
  }

  async function fetchWithTimeout(url, opts = {}, timeoutMs = 4000) {
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), timeoutMs);
    try {
      const headers = adminHeaders(opts.headers || {});
      return await fetch(url, { ...opts, headers, signal: ctrl.signal });
    } finally {
      clearTimeout(timer);
    }
  }

  async function copyText(text) {
    if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
      try {
        await navigator.clipboard.writeText(text);
        return true;
      } catch {}
    }
    try {
      const ta = document.createElement('textarea');
      ta.value = text;
      ta.setAttribute('readonly', '');
      ta.style.position = 'fixed';
      ta.style.left = '-9999px';
      document.body.appendChild(ta);
      ta.select();
      ta.setSelectionRange(0, text.length);
      const ok = document.execCommand('copy');
      ta.remove();
      return ok;
    } catch {
      return false;
    }
  }

  function showActionError(msg) {
    actionErrorText.textContent = msg;
    actionError.classList.remove('hidden');
  }

  function clearActionError() {
    actionError.classList.add('hidden');
    actionErrorText.textContent = '';
  }

  actionErrorClose.addEventListener('click', clearActionError);

  function clearQrTimeout() {
    if (qrTimeoutTimer) {
      clearTimeout(qrTimeoutTimer);
      qrTimeoutTimer = null;
    }
  }

  function setQrState(state, message, showRetry = true) {
    clearQrTimeout();
    if (state === 'ok') {
      qrFrame.classList.remove('loading');
      qrError.classList.add('hidden');
      qrImg.classList.remove('hidden');
      qrRetryBtn.disabled = false;
    } else if (state === 'error') {
      qrFrame.classList.remove('loading');
      qrImg.classList.add('hidden');
      if (qrErrorText) qrErrorText.textContent = message || 'QR code could not load.';
      qrRetryBtn.classList.toggle('hidden', !showRetry);
      qrError.classList.remove('hidden');
      qrRetryBtn.disabled = false;
    } else {
      qrFrame.classList.add('loading');
      qrError.classList.add('hidden');
      qrImg.classList.remove('hidden');
      qrRetryBtn.disabled = true;
      qrTimeoutTimer = setTimeout(() => {
        setQrState('error', 'QR code timed out.', true);
      }, 8000);
    }
  }

  qrImg.addEventListener('load', () => setQrState('ok'));
  qrImg.addEventListener('error', () => setQrState('error', 'QR code could not load.', true));

  function isWebTlsActive() {
    if (!lastInfo || !lastInfo.httpsEnabled) return false;
    return webTlsPref !== 'http';
  }

  function computeQrSpec() {
    const ip = (lastInfo && lastInfo.primaryIp) ? String(lastInfo.primaryIp).trim() : '';
    const webPort = (lastInfo && lastInfo.webPort) || 37285;
    const httpsEnabled = Boolean(lastInfo && lastInfo.httpsEnabled);
    const httpsPort = (lastInfo && lastInfo.httpsPort) || 37286;
    const useTls = isWebTlsActive();

    if (currentQrMode === 'web') {
      if (!ip) return { key: 'web:no-ip', src: '', url: '', noIp: true };
      const url = useTls ? `https://${ip}:${httpsPort}/` : `http://${ip}:${webPort}/`;
      const tlsParam = useTls ? '1' : '0';
      return { key: `web:${tlsParam}:${url}`, src: `/api/qr?mode=web&tls=${tlsParam}`, url, noIp: false };
    }
    if (currentQrMode === 'cert') {
      if (!ip) return { key: 'cert:no-ip', src: '', url: '', noIp: true };
      const url = `http://${ip}:${webPort}/cert`;
      return { key: `cert:${url}`, src: '/api/qr?mode=cert', url, noIp: false };
    }
    if (currentQrMode === 'download') {
      const url = (lastInfo && lastInfo.repoUrl) ? `${lastInfo.repoUrl}/releases/latest` : '';
      return { key: `download:${url}`, src: '/api/qr?mode=download', url, noIp: false };
    }
    return {
      key: `pair:${ip}:${(lastInfo && lastInfo.port) || 37284}:${httpsEnabled ? httpsPort : 0}`,
      src: '/api/qr?mode=pair',
      url: '',
      noIp: false,
    };
  }

  function syncQrProtoToggle() {
    if (!qrProtoToggle || !qrTlsHttpsBtn || !qrTlsHttpBtn) return;
    const httpsEnabled = Boolean(lastInfo && lastInfo.httpsEnabled);
    const useTls = isWebTlsActive();
    qrTlsHttpsBtn.disabled = !httpsEnabled;
    qrTlsHttpsBtn.title = httpsEnabled ? 'Use HTTPS (recommended for Gyro & Wake Lock)' : 'HTTPS is not running on this PC';
    qrTlsHttpsBtn.classList.toggle('active', useTls);
    qrTlsHttpsBtn.setAttribute('aria-pressed', useTls ? 'true' : 'false');
    qrTlsHttpBtn.classList.toggle('active', !useTls);
    qrTlsHttpBtn.setAttribute('aria-pressed', !useTls ? 'true' : 'false');
    if (settingsTlsBadge) {
      settingsTlsBadge.textContent = useTls ? 'HTTPS' : 'HTTP';
      settingsTlsBadge.className = useTls ? 'badge-chip secure' : 'badge-chip warn';
    }
  }

  function syncQrHint() {
    if (!qrModeHint) return;
    if (currentQrMode === 'web') {
      qrModeHint.textContent = isWebTlsActive()
        ? 'HTTPS unlocks Gyro, Tilt Wheel & Wake Lock. Switch in Settings or right dial.'
        : 'HTTP mode active. Switch to HTTPS for motion sensors.';
    } else if (currentQrMode === 'cert') {
      qrModeHint.textContent = 'Scan to install the FlipPad CA cert and match CA SHA-256 below.';
    } else if (currentQrMode === 'download') {
      qrModeHint.textContent = 'Scan to download the latest FlipPad Android APK.';
    } else {
      qrModeHint.textContent = 'Or scan the Pair QR code to connect directly.';
    }
  }

  function refreshQrIfNeeded(forceReload = false) {
    syncQrProtoToggle();
    syncQrHint();
    syncHardwareDials(currentQrMode);
    const spec = computeQrSpec();
    if (spec.url !== lastQrUrl) {
      lastQrUrl = spec.url;
      if (qrUrlCopyTimer) {
        clearTimeout(qrUrlCopyTimer);
        qrUrlCopyTimer = null;
      }
      qrUrlRow?.classList.remove('copied');
      if (qrUrlAction) qrUrlAction.textContent = 'Copy';
    }
    if (qrUrlRow && qrUrlText) {
      if (spec.noIp) {
        qrUrlText.textContent = 'No Wi-Fi/LAN IP detected';
        qrUrlText.title = 'No Wi-Fi/LAN IP detected';
        qrUrlRow.dataset.url = '';
        qrUrlRow.classList.remove('hidden');
      } else if (spec.url) {
        qrUrlText.textContent = spec.url;
        qrUrlText.title = spec.url;
        qrUrlRow.dataset.url = spec.url;
        qrUrlRow.classList.remove('hidden');
      } else {
        qrUrlRow.classList.add('hidden');
        qrUrlRow.dataset.url = '';
      }
    }
    if (spec.noIp) {
      lastQrTargetKey = spec.key;
      qrImg.removeAttribute('src');
      setQrState('error', 'No Wi-Fi/LAN IP detected', false);
      return;
    }
    if (!forceReload && spec.key === lastQrTargetKey) return;
    lastQrTargetKey = spec.key;
    setQrState('loading');
    qrImg.src = `${spec.src}${spec.src.includes('?') ? '&' : '?'}t=${Date.now()}`;
  }

  qrUrlRow?.addEventListener('click', async () => {
    const url = qrUrlRow.dataset.url || '';
    if (!url) return;
    const ok = await copyText(url);
    if (ok) {
      qrUrlRow.classList.add('copied');
      if (qrUrlAction) qrUrlAction.textContent = 'Copied';
      if (qrUrlCopyTimer) clearTimeout(qrUrlCopyTimer);
      qrUrlCopyTimer = setTimeout(() => {
        qrUrlCopyTimer = null;
        qrUrlRow.classList.remove('copied');
        if (qrUrlAction) qrUrlAction.textContent = 'Copy';
      }, 1100);
    } else {
      showActionError('Clipboard access was blocked. Copy the address manually.');
    }
  });

  function setQrMode(mode, focusTab = false) {
    currentQrMode = mode;
    qrTabs.forEach((btn) => {
      const active = btn.dataset.qrMode === mode;
      btn.classList.toggle('active', active);
      btn.setAttribute('aria-selected', active ? 'true' : 'false');
      btn.tabIndex = active ? 0 : -1;
      if (active && qrPanelStage) {
        qrPanelStage.setAttribute('aria-labelledby', btn.id);
      }
      if (active && focusTab) {
        try { btn.focus(); } catch {}
      }
    });
    syncHardwareDials(mode);
    vuLeft.pulse(0.48);
    refreshQrIfNeeded(true);
  }

  qrTabs.forEach((btn, idx) => {
    btn.addEventListener('click', () => setQrMode(btn.dataset.qrMode));
    btn.addEventListener('keydown', (e) => {
      let next = -1;
      if (e.key === 'ArrowRight') next = (idx + 1) % qrTabs.length;
      else if (e.key === 'ArrowLeft') next = (idx - 1 + qrTabs.length) % qrTabs.length;
      else if (e.key === 'Home') next = 0;
      else if (e.key === 'End') next = qrTabs.length - 1;
      if (next >= 0) {
        e.preventDefault();
        setQrMode(qrTabs[next].dataset.qrMode, true);
      }
    });
  });

  fsPairBtn?.addEventListener('click', () => setQrMode('pair'));

  qrTlsHttpsBtn?.addEventListener('click', () => {
    if (!lastInfo || !lastInfo.httpsEnabled) return;
    saveTlsPref('https');
    refreshQrIfNeeded(true);
  });
  qrTlsHttpBtn?.addEventListener('click', () => {
    saveTlsPref('http');
    refreshQrIfNeeded(true);
  });

  qrRetryBtn.addEventListener('click', () => refreshQrIfNeeded(true));

  // ===== One-Time Pairing Ticket Generator (/api/pair/ticket) =====
  function updateTicketCountdown() {
    if (!activeTicket || !ticketBox || !ticketExpiry) return;
    const rem = Math.max(0, Math.ceil((activeTicket.expiresAt - Date.now()) / 1000));
    if (rem <= 0) {
      activeTicket = null;
      ticketBox.classList.add('hidden');
      ticketCode.textContent = '';
      if (ticketTickTimer) {
        clearInterval(ticketTickTimer);
        ticketTickTimer = null;
      }
      return;
    }
    ticketExpiry.textContent = `${rem}s`;
  }

  ticketBtn?.addEventListener('click', async () => {
    if (ticketInFlight) return;
    ticketInFlight = true;
    ticketBtn.disabled = true;
    try {
      const data = await postJson('/api/pair/ticket', {});
      if (!data || !data.ticket) throw new Error('Missing ticket');
      const ttlSec = typeof data.expiresInSec === 'number' && data.expiresInSec > 0 ? data.expiresInSec : 60;
      activeTicket = { ticket: String(data.ticket), expiresAt: Date.now() + ttlSec * 1000 };
      ticketCode.textContent = activeTicket.ticket;
      ticketBox.classList.remove('hidden');
      if (!ticketTickTimer) ticketTickTimer = setInterval(updateTicketCountdown, 1000);
      updateTicketCountdown();
      clearActionError();
      vuLeft.pulse(0.6);
    } catch (err) {
      showActionError(extractErrorMessage(err, 'Could not generate pairing ticket.'));
    } finally {
      ticketInFlight = false;
      ticketBtn.disabled = offlineMode;
    }
  });

  ticketCopyBtn?.addEventListener('click', async () => {
    if (!activeTicket) return;
    const ok = await copyText(activeTicket.ticket);
    if (ok) {
      ticketCopyBtn.textContent = 'Copied';
      if (ticketCopyTimer) clearTimeout(ticketCopyTimer);
      ticketCopyTimer = setTimeout(() => {
        ticketCopyTimer = null;
        ticketCopyBtn.textContent = 'Copy';
      }, 1100);
    } else {
      showActionError('Clipboard access was blocked. Select the ticket manually.');
    }
  });

  // ===== Copyable Key-Value Rows =====
  function setRowValue(rowId, valId, text) {
    const row = document.getElementById(rowId);
    const node = document.getElementById(valId);
    const clean = text || '—';
    copyValues.set(valId, clean);
    if (node && (!row || !row.classList.contains('copied'))) {
      node.textContent = clean;
    }
    if (node) node.title = clean === '—' ? '' : clean;
  }

  document.querySelectorAll('.kv-copy[data-copy-val]').forEach((row) => {
    row.addEventListener('click', async () => {
      const valId = row.dataset.copyVal;
      const val = copyValues.get(valId) || '';
      const elNode = document.getElementById(valId);
      if (!val || val === '—' || !elNode) return;
      const ok = await copyText(val);
      if (ok) {
        row.classList.add('copied');
        elNode.textContent = 'Copied';
        const prevTimer = copyTimers.get(row);
        if (prevTimer) clearTimeout(prevTimer);
        const timer = setTimeout(() => {
          row.classList.remove('copied');
          elNode.textContent = copyValues.get(valId) || '—';
          copyTimers.delete(row);
        }, 1100);
        copyTimers.set(row, timer);
      } else {
        showActionError('Clipboard access was blocked. Select the value and press Ctrl+C.');
      }
    });
  });

  function extractErrorMessage(err, fallback) {
    const d = err && err.data;
    if (d && typeof d === 'object') {
      if (typeof d.error === 'string' && d.error.trim()) return d.error.trim();
      if (typeof d.autoBlockedReason === 'string' && d.autoBlockedReason.trim()) return d.autoBlockedReason.trim();
    }
    return fallback;
  }

  async function postJson(url, payload) {
    const res = await fetchWithTimeout(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    }, 4000);
    let data = null;
    try {
      data = await res.json();
    } catch {}
    if (!res.ok) {
      const err = new Error(`HTTP ${res.status}`);
      err.status = res.status;
      err.data = data;
      throw err;
    }
    return data;
  }

  function setPendingRowDisabled(deviceId, disabled) {
    document.querySelectorAll('.pending-item').forEach((row) => {
      if (row.dataset.deviceId === deviceId) {
        row.querySelectorAll('button').forEach((b) => { b.disabled = disabled; });
      }
    });
  }

  async function runPendingAction(deviceId, url, payload, failMsg) {
    if (!deviceId || inFlightPendingDevices.has(deviceId)) return;
    inFlightPendingDevices.add(deviceId);
    setPendingRowDisabled(deviceId, true);
    try {
      const data = await postJson(url, payload);
      if (data && data.ok === false) {
        showActionError('That request expired or was already handled.');
      } else {
        clearActionError();
      }
      await refreshAll(true);
    } catch (err) {
      showActionError(extractErrorMessage(err, failMsg));
    } finally {
      inFlightPendingDevices.delete(deviceId);
      setPendingRowDisabled(deviceId, offlineMode);
    }
  }

  async function runDeviceAction(deviceId, url, payload, failMsg, onOk) {
    if (!deviceId || inFlightDevices.has(deviceId)) return;
    inFlightDevices.add(deviceId);
    document.querySelectorAll('.dev-row').forEach((row) => {
      if (row.dataset.deviceId === deviceId) {
        row.querySelectorAll('button').forEach((b) => { b.disabled = true; });
      }
    });
    try {
      const data = await postJson(url, payload);
      if (data && data.ok === false) {
        showActionError(failMsg);
      } else {
        clearActionError();
        if (onOk) onOk(data);
      }
      await refreshAll(true);
    } catch (err) {
      showActionError(extractErrorMessage(err, failMsg));
    } finally {
      inFlightDevices.delete(deviceId);
      document.querySelectorAll('.dev-row').forEach((row) => {
        if (row.dataset.deviceId === deviceId) {
          row.querySelectorAll('button').forEach((b) => { b.disabled = offlineMode; });
        }
      });
    }
  }

  function setOfflineControlsDisabled(disabled) {
    offlineMode = disabled;
    if (ticketBtn) ticketBtn.disabled = disabled || ticketInFlight;
    document.querySelectorAll('.pending-item button').forEach((b) => {
      const id = b.closest('.pending-item')?.dataset.deviceId || '';
      b.disabled = disabled || inFlightPendingDevices.has(id);
    });
    document.querySelectorAll('.dev-row button').forEach((b) => {
      const id = b.closest('.dev-row')?.dataset.deviceId || '';
      b.disabled = disabled || inFlightDevices.has(id);
    });
  }

  function el(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = String(text);
    return node;
  }

  function updateSecurityBadge(info) {
    const badge = document.getElementById('encBadge');
    const mode = String(info.pairMode || '').toLowerCase();
    const hasE2e = info.encSupported !== false;
    const pinReq = Boolean(info.pinRequired);

    if (mode === 'open' && !pinReq) {
      badge.textContent = hasE2e ? 'Open • E2E' : 'Open mode';
      badge.className = 'badge-chip warn';
    } else if (mode === 'approval') {
      badge.textContent = hasE2e ? 'Approval • E2E' : 'Approval mode';
      badge.className = 'badge-chip secure';
    } else if (pinReq || mode === 'pin') {
      badge.textContent = hasE2e ? 'PIN • E2E' : 'PIN required';
      badge.className = 'badge-chip secure';
    } else {
      badge.textContent = hasE2e ? 'No PIN • E2E' : 'No PIN';
      badge.className = 'badge-chip warn';
    }

    const step = document.getElementById('pairStepText');
    const pcLabel = info.hostName || 'this PC';
    step.replaceChildren();
    step.append('2. Select ');
    step.appendChild(el('strong', '', pcLabel));
    if (mode === 'open' && !pinReq) {
      step.append(' to connect right away.');
    } else if (mode === 'approval') {
      step.append(' and click Allow above.');
    } else {
      step.append(' and enter your pairing code.');
    }
  }

  function formatRelativeTime(raw) {
    if (!raw) return '';
    const ms = typeof raw === 'number'
      ? (raw < 1e12 ? raw * 1000 : raw)
      : Date.parse(String(raw));
    if (!Number.isFinite(ms)) return '';
    const sec = Math.max(0, Math.floor((Date.now() - ms) / 1000));
    if (sec < 10) return 'just now';
    if (sec < 60) return `${sec}s ago`;
    const min = Math.floor(sec / 60);
    if (min < 60) return `${min}m ago`;
    const hr = Math.floor(min / 60);
    if (hr < 24) return `${hr}h ago`;
    const days = Math.floor(hr / 24);
    return `${days}d ago`;
  }

  function shortDeviceTag(id) {
    const s = String(id || '').trim();
    if (!s) return 'unknown';
    if (s.startsWith('web-') && s.length > 10) return s.slice(0, 10);
    if (s.startsWith('anon-')) {
      const parts = s.split('-');
      return parts.length >= 2 ? `anon-${parts[1]}` : s.slice(0, 14);
    }
    if (/^\d+\.\d+\.\d+\.\d+:\d+$/.test(s)) return s;
    return s.length > 14 ? `${s.slice(0, 14)}…` : s;
  }

  function formatDeviceIdentity(d) {
    const fp = d.fingerprint ? String(d.fingerprint).trim() : '';
    const id = String(d.deviceId || '').trim();
    const isFakeFp =
      !fp ||
      fp === id ||
      /^\d+\.\d+\.\d+\.\d+:\d+$/.test(fp) ||
      /^(web|anon)-/i.test(fp);
    return isFakeFp ? `Web • ${shortDeviceTag(id)}` : `E2E • ${fp}`;
  }

  function updatePendingCountdowns() {
    document.querySelectorAll('.pending-countdown[data-exp]').forEach((n) => {
      const exp = Number(n.dataset.exp || 0);
      if (!exp) return;
      const rem = Math.max(0, Math.ceil((exp - Date.now()) / 1000));
      n.textContent = rem > 0 ? `${rem}s left` : 'expiring…';
    });
  }

  function syncPendingTimer() {
    if (currentPending.length > 0) {
      if (!pendingTickTimer) pendingTickTimer = setInterval(updatePendingCountdowns, 1000);
      updatePendingCountdowns();
    } else if (pendingTickTimer) {
      clearInterval(pendingTickTimer);
      pendingTickTimer = null;
    }
  }

  function refreshDeviceRelativeLabels() {
    document.querySelectorAll('.dev-sub[data-base][data-seen]').forEach((node) => {
      const base = node.dataset.base || '';
      const rel = formatRelativeTime(node.dataset.seen || '');
      const text = rel ? `${base} • ${rel}` : base;
      if (node.textContent !== text) node.textContent = text;
      const tipBase = node.dataset.tipBase || '';
      if (tipBase) {
        const nextTip = node.dataset.seen ? `${tipBase} • Last seen: ${node.dataset.seen}` : tipBase;
        if (node.title !== nextTip) node.title = nextTip;
      }
    });
  }

  function updateStatusPill(info) {
    const pill = document.getElementById('statusPill');
    const statusText = document.getElementById('statusText');
    const clientMeta = document.getElementById('clientMeta');
    const now = Date.now();
    const msgs = typeof info.messagesReceived === 'number' ? info.messagesReceived : null;

    if (msgs !== null && prevMessagesReceived !== null && msgs > prevMessagesReceived) {
      lastTrafficAt = now;
      const delta = Math.min(1, 0.34 + (msgs - prevMessagesReceived) / 40);
      vuLeft.pulse(delta);
      vuRight.pulse(delta * 0.78);
    }
    prevMessagesReceived = msgs;

    const isActive =
      info.connected === true ||
      (info.connected !== false && lastTrafficAt > 0 && now - lastTrafficAt < 12000);
    const bat = typeof info.battery === 'number' ? ` • bat ${info.battery}%` : '';
    const clients = typeof info.activeClients === 'number' && info.activeClients > 1
      ? ` • ${info.activeClients} active`
      : '';
    const aoaCount = typeof info.usbAoaDevices === 'number' ? info.usbAoaDevices : 0;
    const adbCount = typeof info.usbAdbDevices === 'number' ? info.usbAdbDevices : 0;
    const usbTag = aoaCount > 0 && adbCount > 0
      ? ` • usb aoa ${aoaCount} / adb ${adbCount}`
      : aoaCount > 0
        ? ` • usb aoa ${aoaCount}`
        : adbCount > 0
          ? ` • usb ${adbCount}`
          : '';

    if (info.lastClient && isActive) {
      pill.className = 'pill active';
      statusText.textContent = 'LIVE';
      clientMeta.textContent = `${info.lastClient}${clients}${usbTag}${bat}`;
    } else if (info.lastClient) {
      pill.className = 'pill recent';
      statusText.textContent = 'IDLE';
      clientMeta.textContent = `last: ${info.lastClient}${usbTag}${bat}`;
    } else {
      pill.className = 'pill ready';
      statusText.textContent = 'READY';
      clientMeta.textContent = usbTag
        ? `usb bridged${usbTag}`
        : 'waiting for phone (wi-fi or usb)';
    }
  }

  function renderTelemetry(snap) {
    if (!snap || typeof snap !== 'object') return;
    const cpu = typeof snap.cpu === 'number' && Number.isFinite(snap.cpu) && snap.cpu >= 0 ? `${Math.round(snap.cpu)}%` : '—';
    const ram = typeof snap.ram === 'number' && Number.isFinite(snap.ram) && snap.ram >= 0 ? `${Math.round(snap.ram)}%` : '—';
    const batPct = typeof snap.bat === 'number' && Number.isFinite(snap.bat) && snap.bat >= 0 ? `${Math.round(snap.bat)}%` : null;
    const charging = snap.ac === true ? ' AC' : '';
    const bat = batPct !== null ? `${batPct}${charging}` : (snap.ac === true ? 'AC' : '—');
    const elevated = snap.elevated === true;
    const appName = typeof snap.app === 'string' && snap.app.trim()
      ? snap.app.trim()
      : (typeof snap.title === 'string' ? snap.title.trim() : '');

    if (oledTelemStrip) {
      oledTelemStrip.replaceChildren();
      oledTelemStrip.appendChild(el('span', '', `cpu ${cpu}`));
      oledTelemStrip.appendChild(el('span', '', `ram ${ram}`));
      oledTelemStrip.appendChild(el('span', '', `bat ${bat}`));
      if (elevated) oledTelemStrip.appendChild(el('span', 'telem-elevated', 'ADMIN'));
      oledTelemStrip.classList.remove('hidden');
    }
    if (oledTelemApp) {
      if (appName) {
        oledTelemApp.textContent = appName;
        oledTelemApp.title = appName;
        oledTelemApp.classList.remove('hidden');
      } else {
        oledTelemApp.classList.add('hidden');
      }
    }
    if (settingsTelemGrid) {
      const vigem = lastInfo?.vigem ? 'Connected' : 'Off';
      const dsu = lastInfo?.dsuEnabled ? `Port ${lastInfo.dsuPort || 26760}` : 'Off';
      settingsTelemGrid.replaceChildren();
      const rows = [
        ['CPU / RAM', `${cpu} / ${ram}`],
        ['Power', bat],
        ['Active App', appName || '—'],
        ['Elevated Window', elevated ? 'Yes (UIPI active)' : 'No'],
        ['ViGEm / DSU', `${vigem} / ${dsu}`],
      ];
      for (const [k, v] of rows) {
        const r = el('div', 'kv-row');
        r.appendChild(el('span', 'kv-label', k));
        const val = el('span', 'kv-val', v);
        val.title = v;
        r.appendChild(val);
        settingsTelemGrid.appendChild(r);
      }
    }
  }

  async function fetchTelemetrySafe() {
    if (telemetryInFlight || document.hidden) return;
    telemetryInFlight = true;
    try {
      const res = await fetchWithTimeout('/api/telemetry', {}, 3500);
      if (res.ok) {
        const snap = await res.json();
        renderTelemetry(snap);
      }
    } catch {} finally {
      telemetryInFlight = false;
    }
  }

  function isUpdateBusy(state) {
    return UPDATE_BUSY_STATES.has(state);
  }

  function normalizeUpdateMode(raw) {
    return (raw === 'auto' || raw === 'notify' || raw === 'manual') ? raw : 'notify';
  }

  function formatVersionLabel(raw) {
    const clean = String(raw || '').trim().replace(/^[vV]+/, '');
    return clean ? `v${clean}` : '';
  }

  function formatBytes(n) {
    if (typeof n !== 'number' || !Number.isFinite(n) || n < 0) return '';
    if (n < 1024) return `${Math.round(n)} B`;
    if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
    return `${(n / (1024 * 1024)).toFixed(1)} MB`;
  }

  function isSafeReleaseUrl(url) {
    if (typeof url !== 'string' || !url.startsWith(SAFE_RELEASE_PREFIX)) return false;
    try {
      const parsed = new URL(url);
      return (
        parsed.protocol === 'https:' &&
        parsed.hostname === 'github.com' &&
        !parsed.username &&
        !parsed.password &&
        (parsed.port === '' || parsed.port === '443') &&
        parsed.pathname.startsWith('/saisasi2008/flippad/')
      );
    } catch {
      return false;
    }
  }

  function refreshUpdateMetaLabel() {
    if (!lastUpdateStatus || !updateMeta) return;
    const curVer = formatVersionLabel(lastUpdateStatus.currentVersion || (lastInfo && lastInfo.version) || FALLBACK_VERSION);
    const rel = formatRelativeTime(lastUpdateStatus.checkedAt);
    const parts = [];
    if (curVer && lastUpdateStatus.state !== 'idle') parts.push(curVer);
    parts.push(rel ? `Checked ${rel}` : 'Not checked yet');
    const text = parts.join(' • ');
    if (updateMeta.textContent !== text) updateMeta.textContent = text;
  }

  function applyProgressTo(wrap, track, fill, textEl, state, dlBytes, totalBytes, pct) {
    if (state === 'downloading' || state === 'verifying') {
      wrap.classList.remove('hidden');
      const isDeterminate = state === 'downloading' && pct !== null;
      if (isDeterminate) {
        fill.classList.remove('indeterminate');
        fill.style.transform = `scaleX(${Math.max(0, Math.min(1, pct / 100))})`;
        track.setAttribute('aria-valuenow', String(pct));
        const text = `${formatBytes(dlBytes)} / ${formatBytes(totalBytes)} • ${pct}%`;
        if (textEl.textContent !== text) textEl.textContent = text;
      } else {
        fill.classList.add('indeterminate');
        fill.style.transform = '';
        track.removeAttribute('aria-valuenow');
        const text = state === 'verifying'
          ? 'Verifying SHA-256 & signature…'
          : (dlBytes > 0 ? `${formatBytes(dlBytes)} downloaded…` : 'Starting download…');
        if (textEl.textContent !== text) textEl.textContent = text;
      }
    } else {
      wrap.classList.add('hidden');
      fill.classList.remove('indeterminate');
      fill.style.transform = 'scaleX(0)';
      track.removeAttribute('aria-valuenow');
      if (textEl.textContent) textEl.textContent = '';
    }
  }

  function hideUpdateModal() {
    if (!updateModal || activeUpdateModalVariant === null) return;
    activeUpdateModalVariant = null;
    updateModal.classList.add('hidden');
    if (consoleChassis) consoleChassis.inert = false;
    if (modalPrevFocusEl && typeof modalPrevFocusEl.focus === 'function' && document.contains(modalPrevFocusEl)) {
      try { modalPrevFocusEl.focus(); } catch {}
    }
    modalPrevFocusEl = null;
  }

  function dismissNotifyModal() {
    if (!lastUpdateStatus) {
      hideUpdateModal();
      return;
    }
    const key = formatVersionLabel(lastUpdateStatus.latestVersion) || 'unknown';
    dismissedUpdateVersions.add(key);
    saveDismissedVersions();
    hideUpdateModal();
  }

  function syncUpdateModal(status, ctx) {
    if (!updateModal) return;
    const { state, mode, curVer, latestVer, dlBytes, totalBytes, pct, blocked, errText, notes, cancelled, countdownSec } = ctx;
    const dismissKey = latestVer || 'unknown';

    let desiredVariant = null;
    if (mode === 'notify' && (state === 'available' || state === 'ready') && !dismissedUpdateVersions.has(dismissKey)) {
      desiredVariant = 'notify';
    } else if (
      mode === 'auto' &&
      !cancelled &&
      (state === 'downloading' || state === 'verifying' || state === 'ready' || state === 'installing')
    ) {
      desiredVariant = 'auto';
    }

    if (!desiredVariant) {
      hideUpdateModal();
      return;
    }

    const wasHidden = activeUpdateModalVariant === null;
    if (wasHidden) modalPrevFocusEl = document.activeElement;
    activeUpdateModalVariant = desiredVariant;
    if (consoleChassis) consoleChassis.inert = true;

    if (desiredVariant === 'notify') {
      const title = latestVer ? `Update Available: ${latestVer}` : 'Update Available';
      if (updateModalTitle.textContent !== title) updateModalTitle.textContent = title;
      const badgeText = state === 'ready' ? 'Ready' : (latestVer || 'New');
      if (updateModalBadge.textContent !== badgeText) updateModalBadge.textContent = badgeText;
      updateModalBadge.className = state === 'ready' ? 'badge-chip secure' : 'badge-chip warn';
      if (updateModalDot) updateModalDot.classList.remove('danger');

      const descText = latestVer
        ? `FlipPad ${curVer || 'current'} → ${latestVer} is ready to install.`
        : 'A new version of FlipPad is ready to install.';
      if (updateModalDesc.textContent !== descText) updateModalDesc.textContent = descText;

      applyProgressTo(updateModalProgressWrap, updateModalProgressTrack, updateModalProgressFill, updateModalProgressText, 'idle', 0, 0, null);
      updateModalBlocked.classList.add('hidden');
      updateModalBlocked.textContent = '';
      if (errText) {
        if (updateModalError.textContent !== errText) updateModalError.textContent = errText;
        updateModalError.classList.remove('hidden');
      } else {
        updateModalError.classList.add('hidden');
        updateModalError.textContent = '';
      }

      if (notes) {
        if (updateModalNotes.textContent !== notes) updateModalNotes.textContent = notes;
        updateModalNotes.classList.remove('hidden');
      } else {
        updateModalNotes.classList.add('hidden');
        updateModalNotes.textContent = '';
      }

      updateModalSecondaryBtn.textContent = 'Later';
      updateModalSecondaryBtn.disabled = updateActionInFlight;
      updateModalPrimaryBtn.textContent = updateActionInFlight ? 'Starting…' : 'Update Now';
      updateModalPrimaryBtn.disabled = updateActionInFlight || isUpdateBusy(state);
      updateModalPrimaryBtn.classList.remove('hidden');
    } else {
      const title = 'Updating FlipPad…';
      if (updateModalTitle.textContent !== title) updateModalTitle.textContent = title;
      let badgeText = 'Updating';
      let badgeClass = 'badge-chip warn';
      if (state === 'downloading') badgeText = pct !== null ? `Downloading ${pct}%` : 'Downloading…';
      else if (state === 'verifying') badgeText = 'Verifying…';
      else if (state === 'installing') badgeText = 'Installing…';
      else if (countdownSec > 0) badgeText = `${countdownSec}s`;
      else if (blocked) badgeText = 'Waiting';
      else if (state === 'ready') { badgeText = 'Ready'; badgeClass = 'badge-chip secure'; }
      if (updateModalBadge.textContent !== badgeText) updateModalBadge.textContent = badgeText;
      if (updateModalBadge.className !== badgeClass) updateModalBadge.className = badgeClass;
      if (updateModalDot) updateModalDot.classList.remove('danger');

      let descText = '';
      if (state === 'installing') descText = 'Launching installer — FlipPad will close and reopen shortly.';
      else if (countdownSec > 0) descText = `Launching installer in ${countdownSec}s… (Windows UAC will confirm)`;
      else if (blocked) descText = latestVer ? `FlipPad ${latestVer} is downloaded and verified. Waiting before installing.` : 'Update is downloaded and verified. Waiting before installing.';
      else if (state === 'verifying') descText = `Verifying SHA-256 & signature for ${latestVer || 'update'}…`;
      else descText = latestVer ? `Downloading FlipPad ${latestVer} (${curVer || 'current'} → ${latestVer})…` : 'Downloading the latest FlipPad update…';
      if (updateModalDesc.textContent !== descText) updateModalDesc.textContent = descText;

      applyProgressTo(updateModalProgressWrap, updateModalProgressTrack, updateModalProgressFill, updateModalProgressText, state, dlBytes, totalBytes, pct);

      if (blocked) {
        if (updateModalBlocked.textContent !== blocked) updateModalBlocked.textContent = blocked;
        updateModalBlocked.classList.remove('hidden');
      } else {
        updateModalBlocked.classList.add('hidden');
        updateModalBlocked.textContent = '';
      }

      if (errText) {
        if (updateModalError.textContent !== errText) updateModalError.textContent = errText;
        updateModalError.classList.remove('hidden');
      } else {
        updateModalError.classList.add('hidden');
        updateModalError.textContent = '';
      }

      updateModalNotes.classList.add('hidden');
      updateModalNotes.textContent = '';

      updateModalSecondaryBtn.textContent = updateCancelInFlight ? 'Cancelling…' : 'Cancel';
      updateModalSecondaryBtn.disabled = updateCancelInFlight || state === 'installing';
      updateModalPrimaryBtn.classList.add('hidden');
      updateModalPrimaryBtn.disabled = true;
    }

    if (wasHidden) {
      updateModal.classList.remove('hidden');
      try {
        if (desiredVariant === 'notify' && !updateModalPrimaryBtn.disabled) updateModalPrimaryBtn.focus();
        else if (!updateModalSecondaryBtn.disabled) updateModalSecondaryBtn.focus();
        else updateModal.focus();
      } catch {}
    } else if (state === 'installing' && (!document.activeElement || !updateModal.contains(document.activeElement) || document.activeElement.disabled)) {
      try { updateModal.focus(); } catch {}
    }
  }

  function applyUpdateStatus(status) {
    if (!status || typeof status !== 'object' || !updatesSection) return;
    lastUpdateStatus = status;
    const state = typeof status.state === 'string' ? status.state : 'idle';
    lastUpdateState = state;
    const mode = normalizeUpdateMode(status.mode);
    const curVer = formatVersionLabel(status.currentVersion || (lastInfo && lastInfo.version) || FALLBACK_VERSION);
    const latestVer = formatVersionLabel(status.latestVersion);
    const busy = isUpdateBusy(state);
    const cancelled = status.cancelled === true;
    const countdownSec = (typeof status.countdownSec === 'number' && Number.isFinite(status.countdownSec) && status.countdownSec > 0)
      ? Math.ceil(status.countdownSec)
      : 0;
    lastUpdateCountdown = countdownSec;
    const dlBytes = (typeof status.downloadBytes === 'number' && Number.isFinite(status.downloadBytes) && status.downloadBytes >= 0)
      ? status.downloadBytes
      : 0;
    const totalBytes = (typeof status.totalBytes === 'number' && Number.isFinite(status.totalBytes) && status.totalBytes > 0)
      ? status.totalBytes
      : 0;
    const pct = totalBytes > 0 ? Math.min(100, Math.max(0, Math.round((dlBytes / totalBytes) * 100))) : null;

    updatesSection.classList.remove('hidden');
    if (ledUpdates) {
      ledUpdates.classList.toggle('lit', state === 'available' || state === 'ready' || state === 'downloading' || state === 'verifying' || state === 'installing');
    }

    if (updateTitleDot) updateTitleDot.classList.toggle('danger', state === 'error');
    let badgeText = curVer || `v${FALLBACK_VERSION}`;
    let badgeClass = 'badge-chip';
    if (state === 'checking') badgeText = 'Checking…';
    else if (state === 'up_to_date') { badgeText = 'Up to date'; badgeClass = 'badge-chip secure'; }
    else if (state === 'available') { badgeText = latestVer ? `${latestVer} available` : 'Update available'; badgeClass = 'badge-chip warn'; }
    else if (state === 'downloading') { badgeText = pct !== null ? `Downloading ${pct}%` : 'Downloading…'; badgeClass = 'badge-chip warn'; }
    else if (state === 'verifying') { badgeText = 'Verifying…'; badgeClass = 'badge-chip warn'; }
    else if (state === 'ready') { badgeText = countdownSec > 0 ? `Installing in ${countdownSec}s` : 'Ready to install'; badgeClass = countdownSec > 0 ? 'badge-chip warn' : 'badge-chip secure'; }
    else if (state === 'installing') { badgeText = 'Installing…'; badgeClass = 'badge-chip warn'; }
    else if (state === 'error') { badgeText = 'Update error'; badgeClass = 'badge-chip error'; }
    if (updateStatusBadge.textContent !== badgeText) updateStatusBadge.textContent = badgeText;
    if (updateStatusBadge.className !== badgeClass) updateStatusBadge.className = badgeClass;

    updateModeButtons.forEach((btn) => {
      const active = btn.dataset.updateMode === mode;
      btn.classList.toggle('active', active);
      btn.setAttribute('aria-checked', active ? 'true' : 'false');
      btn.tabIndex = active ? 0 : -1;
      btn.disabled = updateConfigInFlight || state === 'installing';
    });
    const desc = UPDATE_MODE_DESCRIPTIONS[mode];
    if (updateModeDesc && updateModeDesc.textContent !== desc) updateModeDesc.textContent = desc;
    syncHardwareDials(currentQrMode);

    applyProgressTo(updateProgressWrap, updateProgressTrack, updateProgressFill, updateProgressText, state, dlBytes, totalBytes, pct);
    if (state === 'downloading' && pct !== null) {
      vuRight.setBar(pct / 100);
    }

    const blocked = (typeof status.autoBlockedReason === 'string' && status.autoBlockedReason.trim())
      ? status.autoBlockedReason.trim()
      : '';
    let infoNotice = blocked;
    if (!infoNotice && countdownSec > 0 && state !== 'installing') {
      infoNotice = `Launching installer in ${countdownSec}s… (Windows UAC will confirm)`;
    } else if (!infoNotice && cancelled && (state === 'available' || state === 'ready')) {
      infoNotice = 'Auto-update cancelled for this session.';
    }
    if (infoNotice) {
      if (updateBlockedReason.textContent !== infoNotice) updateBlockedReason.textContent = infoNotice;
      updateBlockedReason.classList.remove('hidden');
    } else {
      updateBlockedReason.classList.add('hidden');
      if (updateBlockedReason.textContent) updateBlockedReason.textContent = '';
    }

    const errText = (typeof status.error === 'string' && status.error.trim()) ? status.error.trim() : '';
    if (errText) {
      if (updateErrorMsg.textContent !== errText) updateErrorMsg.textContent = errText;
      updateErrorMsg.classList.remove('hidden');
    } else {
      updateErrorMsg.classList.add('hidden');
      if (updateErrorMsg.textContent) updateErrorMsg.textContent = '';
    }

    const rawNotes = (typeof status.releaseNotes === 'string') ? status.releaseNotes.trim() : '';
    const notes = rawNotes.length > 1200 ? `${rawNotes.slice(0, 1200)}…` : rawNotes;
    if ((state === 'available' || state === 'ready') && notes) {
      if (latestVer !== lastUpdateNotesVersion) {
        lastUpdateNotesVersion = latestVer;
        updateNotesDetails.open = false;
      }
      const summaryLabel = latestVer ? `Release notes (${latestVer})` : 'Release notes';
      if (updateNotesSummary.textContent !== summaryLabel) updateNotesSummary.textContent = summaryLabel;
      if (notes !== lastUpdateNotesText) {
        lastUpdateNotesText = notes;
        updateNotesBody.textContent = notes;
      }
      updateNotesDetails.classList.remove('hidden');
    } else {
      updateNotesDetails.classList.add('hidden');
      if (state !== 'downloading' && state !== 'verifying') {
        lastUpdateNotesVersion = '';
        lastUpdateNotesText = '';
        updateNotesBody.textContent = '';
        updateNotesDetails.open = false;
      }
    }

    const canCancel = state === 'downloading' || state === 'verifying' || countdownSec > 0;
    updateCheckBtn.disabled = busy || updateActionInFlight;
    updateCheckBtn.textContent = state === 'checking' ? 'Checking…' : 'Check for Updates';
    if (state === 'available' || state === 'ready') {
      updateInstallBtn.textContent = state === 'ready' ? 'Install Now' : 'Download & Install';
      updateInstallBtn.disabled = busy || updateActionInFlight;
      updateInstallBtn.classList.remove('hidden');
    } else {
      updateInstallBtn.classList.add('hidden');
      updateInstallBtn.disabled = true;
    }
    if (updateCancelBtn) {
      updateCancelBtn.classList.toggle('hidden', !canCancel);
      updateCancelBtn.disabled = updateCancelInFlight || state === 'installing';
      updateCancelBtn.textContent = updateCancelInFlight ? 'Cancelling…' : 'Cancel';
    }

    refreshUpdateMetaLabel();
    if (isSafeReleaseUrl(status.releaseUrl)) {
      if (updateReleaseLink.getAttribute('href') !== status.releaseUrl) {
        updateReleaseLink.setAttribute('href', status.releaseUrl);
      }
      updateReleaseLink.classList.remove('hidden');
    } else {
      updateReleaseLink.classList.add('hidden');
      updateReleaseLink.setAttribute('href', '#');
    }

    syncUpdateModal(status, { state, mode, curVer, latestVer, dlBytes, totalBytes, pct, blocked, errText, notes, cancelled, countdownSec });
  }

  async function fetchUpdateStatusSafe() {
    if (!updatesSupported) return null;
    try {
      const res = await fetchWithTimeout('/api/update/status', {}, 4000);
      if (res.status === 404) {
        updatesSupported = false;
        if (updatesSection) updatesSection.classList.add('hidden');
        return null;
      }
      if (!res.ok) return null;
      return await res.json();
    } catch {
      return null;
    }
  }

  async function postUpdateConfig(mode) {
    if (updateConfigInFlight || lastUpdateState === 'installing') return;
    updateConfigInFlight = true;
    updateModeButtons.forEach((btn) => { btn.disabled = true; });
    try {
      const data = await postJson('/api/update/config', { mode });
      refreshSeq += 1;
      refreshInFlight = false;
      clearActionError();
      applyUpdateStatus(data);
    } catch (err) {
      showActionError(extractErrorMessage(err, 'Could not save update preference. Try again.'));
    } finally {
      updateConfigInFlight = false;
      if (lastUpdateStatus) applyUpdateStatus(lastUpdateStatus);
      else updateModeButtons.forEach((btn) => { btn.disabled = false; });
      scheduleNextPoll();
    }
  }

  async function triggerUpdateAction(url, failMsg) {
    if (updateActionInFlight || isUpdateBusy(lastUpdateState)) return;
    updateActionInFlight = true;
    updateCheckBtn.disabled = true;
    updateInstallBtn.disabled = true;
    if (activeUpdateModalVariant === 'notify') {
      updateModalPrimaryBtn.disabled = true;
      updateModalPrimaryBtn.textContent = 'Starting…';
    }
    try {
      const data = await postJson(url, {});
      refreshSeq += 1;
      refreshInFlight = false;
      clearActionError();
      applyUpdateStatus(data);
    } catch (err) {
      if (err && err.data && typeof err.data === 'object' && typeof err.data.state === 'string') {
        applyUpdateStatus(err.data);
      }
      showActionError(extractErrorMessage(err, failMsg));
    } finally {
      updateActionInFlight = false;
      if (lastUpdateStatus) applyUpdateStatus(lastUpdateStatus);
      else {
        updateCheckBtn.disabled = false;
        updateInstallBtn.disabled = false;
      }
      scheduleNextPoll();
    }
  }

  async function sendUpdateOpenOnce() {
    if (updateOpenSent || !updatesSupported || document.hidden) return;
    updateOpenSent = true;
    try {
      const data = await postJson('/api/update/open', {});
      if (data && typeof data === 'object' && typeof data.state === 'string') {
        refreshSeq += 1;
        refreshInFlight = false;
        applyUpdateStatus(data);
        scheduleNextPoll();
      }
    } catch {}
  }

  async function cancelUpdate() {
    if (updateCancelInFlight || lastUpdateState === 'installing') return;
    updateCancelInFlight = true;
    if (lastUpdateStatus) applyUpdateStatus(lastUpdateStatus);
    try {
      const data = await postJson('/api/update/cancel', {});
      refreshSeq += 1;
      refreshInFlight = false;
      clearActionError();
      if (data && typeof data === 'object' && typeof data.state === 'string') {
        applyUpdateStatus(data);
        hideUpdateModal();
      } else {
        showActionError('Could not confirm update cancellation. Retrying status…');
      }
    } catch (err) {
      showActionError(extractErrorMessage(err, 'Could not cancel the update. Try again.'));
    } finally {
      updateCancelInFlight = false;
      if (lastUpdateStatus) applyUpdateStatus(lastUpdateStatus);
      scheduleNextPoll();
    }
  }

  function scheduleNextPoll() {
    if (pollTimer) {
      clearTimeout(pollTimer);
      pollTimer = null;
    }
    if (document.hidden) return;
    const delay = (isUpdateBusy(lastUpdateState) || lastUpdateCountdown > 0) ? 1000 : 1500;
    pollTimer = setTimeout(async () => {
      pollTimer = null;
      await refreshAll();
      scheduleNextPoll();
    }, delay);
  }

  function renderInfo(info) {
    const version = info.version || FALLBACK_VERSION;
    const port = info.port || 37284;
    lastInfo = info;
    document.getElementById('hostSub').textContent = `v${version} • udp ${port}`;
    const badge = document.getElementById('chassisBadge');
    if (badge) badge.textContent = `flippad [v${version}]`;
    document.getElementById('pcName').textContent = info.hostName || 'PC';
    const lanIpVal = (info.primaryIp && String(info.primaryIp).trim()) ? String(info.primaryIp).trim() : '';
    setRowValue('lanRow', 'lanIp', lanIpVal || 'No Wi-Fi/LAN IP detected');
    setRowValue('fpRow', 'fpText', info.fingerprint || '—');

    const caFpRow = document.getElementById('caFpRow');
    if (caFpRow) {
      if (info.caFingerprint) {
        caFpRow.classList.remove('hidden');
        setRowValue('caFpRow', 'caFpText', info.caFingerprint);
      } else {
        caFpRow.classList.add('hidden');
      }
    }

    const wifiBanner = document.getElementById('publicWifiBanner');
    if (wifiBanner) wifiBanner.classList.toggle('hidden', info.lanFirewallWarning !== true);
    refreshQrIfNeeded(false);

    const tsLine = document.getElementById('tsLine');
    if (info.tailscaleIp) {
      tsLine.classList.remove('hidden');
      setRowValue('tsLine', 'tsIp', info.tailscaleIp);
    } else {
      tsLine.classList.add('hidden');
    }

    updateSecurityBadge(info);
    updateStatusPill(info);
  }

  function renderPending(pend) {
    const pendingArr = Array.isArray(pend.pending) ? pend.pending : [];
    currentPending = pendingArr;
    const activePendKeys = new Set();
    const nextIds = new Set();
    const newlyAdded = [];
    for (const p of pendingArr) {
      const k = `${p.deviceId}:${p.verifyCode}`;
      activePendKeys.add(k);
      nextIds.add(p.deviceId);
      if (!lastPendingIds.has(p.deviceId)) newlyAdded.push(p);
      if (!pendingExpiresMap.has(k)) {
        const exp = (typeof p.expiresAt === 'number' && p.expiresAt > 0)
          ? p.expiresAt
          : Date.now() + 30000;
        pendingExpiresMap.set(k, exp);
      }
    }
    lastPendingIds = nextIds;
    for (const k of [...pendingExpiresMap.keys()]) {
      if (!activePendKeys.has(k)) pendingExpiresMap.delete(k);
    }
    if (newlyAdded.length > 0) {
      const first = newlyAdded[0];
      announcePending(`New pairing request from ${first.name || 'Phone'}. Verification code ${first.verifyCode || 'unavailable'}.`);
    }
    if (ledPair) ledPair.classList.toggle('lit', currentQrMode === 'pair' || pendingArr.length > 0);

    const pSig = JSON.stringify(pendingArr.map((p) => [p.deviceId, p.verifyCode, p.name, p.ip, p.expiresAt || 0]));
    if (pSig !== lastPendingSig) {
      lastPendingSig = pSig;
      const pSec = document.getElementById('pendingSection');
      const pList = document.getElementById('pendingList');
      pList.replaceChildren();
      if (pendingArr.length > 0) {
        pSec.classList.remove('hidden');
        vuLeft.pulse(0.9);
        vuRight.pulse(0.9);
        for (const p of pendingArr) {
          const k = `${p.deviceId}:${p.verifyCode}`;
          const exp = pendingExpiresMap.get(k) || (Date.now() + 30000);
          const item = el('div', 'pending-item');
          item.dataset.deviceId = p.deviceId;
          const header = el('div');
          const topRow = el('div', 'pending-top');
          const devName = p.name || 'Phone';
          topRow.appendChild(el('div', 'pending-name', `"${devName}" wants to connect`));
          const cd = el('span', 'pending-countdown', '');
          cd.dataset.exp = String(exp);
          topRow.appendChild(cd);
          header.appendChild(topRow);
          header.appendChild(el('div', 'pending-meta', `From ${p.ip || 'local network'} • Confirm this code matches your phone:`));
          item.appendChild(header);
          item.appendChild(el('div', 'verify-code', p.verifyCode || '----'));

          const busy = offlineMode || inFlightPendingDevices.has(p.deviceId);
          const row = el('div', 'btn-row');
          const bAllow = el('button', 'btn-allow btn-sm', 'Allow');
          bAllow.type = 'button';
          bAllow.disabled = busy;
          bAllow.setAttribute('aria-label', `Allow ${devName}`);
          bAllow.addEventListener('click', () =>
            runPendingAction(p.deviceId, '/api/pair/approve', { deviceId: p.deviceId, verifyCode: p.verifyCode }, 'Could not allow device. Try again.')
          );
          const bDeny = el('button', 'btn-deny btn-sm', 'Deny');
          bDeny.type = 'button';
          bDeny.disabled = busy;
          bDeny.setAttribute('aria-label', `Deny ${devName}`);
          bDeny.addEventListener('click', () =>
            runPendingAction(p.deviceId, '/api/pair/reject', { deviceId: p.deviceId, block: false }, 'Could not deny request. Try again.')
          );
          const bBlock = el('button', 'btn-block btn-sm', 'Block');
          bBlock.type = 'button';
          bBlock.disabled = busy;
          bBlock.setAttribute('aria-label', `Block ${devName}`);
          bBlock.addEventListener('click', () =>
            runPendingAction(p.deviceId, '/api/pair/reject', { deviceId: p.deviceId, block: true }, 'Could not block device. Try again.')
          );
          row.append(bAllow, bDeny, bBlock);
          item.appendChild(row);
          pList.appendChild(item);
        }
      } else {
        pSec.classList.add('hidden');
      }
    }
    syncPendingTimer();
  }

  function renderDevices(devs) {
    const allDevs = Array.isArray(devs.devices) ? devs.devices : [];
    const activeDevs = allDevs.filter((d) => !d.revoked && !d.blocked);
    const inactiveDevs = allDevs.filter((d) => d.revoked || d.blocked);
    const nameCounts = new Map();
    for (const d of activeDevs) {
      const key = String(d.name || 'FlipPad Phone').trim().toLowerCase();
      nameCounts.set(key, (nameCounts.get(key) || 0) + 1);
    }

    const dSig = JSON.stringify([editingDeviceId, allDevs.map((d) => [d.deviceId, d.name, d.fingerprint, d.revoked, d.blocked, d.lastSeenAt || ''])]);
    if (dSig !== lastDevSig) {
      lastDevSig = dSig;
      document.getElementById('devCount').textContent = String(activeDevs.length);
      const dList = document.getElementById('devList');
      dList.replaceChildren();
      if (activeDevs.length === 0) {
        dList.appendChild(el('div', 'empty', 'No phones paired yet.'));
      } else {
        for (const d of activeDevs) {
          const row = el('div', 'dev-row');
          row.dataset.deviceId = d.deviceId;
          const name = d.name || 'FlipPad Phone';

          if (editingDeviceId === d.deviceId) {
            const form = el('form', 'rename-form');
            const input = el('input', 'rename-input');
            input.type = 'text';
            input.value = name;
            input.maxLength = 64;
            input.setAttribute('aria-label', `New name for ${name}`);
            const btnRow = el('div', 'btn-row');
            const bSave = el('button', 'btn-allow btn-sm', 'Save');
            bSave.type = 'submit';
            const bCancel = el('button', 'btn-deny btn-sm', 'Cancel');
            bCancel.type = 'button';
            bCancel.addEventListener('click', () => {
              editingDeviceId = null;
              lastDevSig = '';
              renderDevices(devs);
            });
            form.addEventListener('submit', (e) => {
              e.preventDefault();
              const nextName = input.value.trim();
              if (!nextName) return;
              runDeviceAction(d.deviceId, '/api/devices/rename', { deviceId: d.deviceId, name: nextName }, 'Could not rename device. Try again.', () => {
                editingDeviceId = null;
              });
            });
            btnRow.append(bSave, bCancel);
            form.append(input, btnRow);
            row.appendChild(form);
            dList.appendChild(row);
            setTimeout(() => { try { input.focus(); input.select(); } catch {} }, 0);
            continue;
          }

          const meta = el('div', 'dev-meta');
          const isDup = (nameCounts.get(String(name).trim().toLowerCase()) || 0) > 1;
          const nameRow = el('div', 'dev-name-row');
          const nameEl = el('div', 'dev-name', name);
          nameEl.title = name;
          nameRow.appendChild(nameEl);
          if (isDup) {
            const dupTag = el('span', 'dup-badge', 'Duplicate');
            dupTag.title = 'Multiple paired entries share this name';
            nameRow.appendChild(dupTag);
          }
          const baseSub = formatDeviceIdentity(d);
          const rel = formatRelativeTime(d.lastSeenAt);
          const tipBase = `${d.deviceId || ''}${d.fingerprint ? ' • ' + d.fingerprint : ''}`;
          const subEl = el('div', 'dev-sub', rel ? `${baseSub} • ${rel}` : baseSub);
          subEl.dataset.base = baseSub;
          subEl.dataset.seen = d.lastSeenAt || '';
          subEl.dataset.tipBase = tipBase;
          subEl.title = `${tipBase}${d.lastSeenAt ? ' • Last seen: ' + d.lastSeenAt : ''}`;
          meta.append(nameRow, subEl);

          const actions = el('div', 'dev-actions');
          const bRename = el('button', 'btn-deny btn-sm', 'Rename');
          bRename.type = 'button';
          bRename.disabled = offlineMode || inFlightDevices.has(d.deviceId);
          bRename.setAttribute('aria-label', `Rename ${name}`);
          bRename.addEventListener('click', () => {
            editingDeviceId = d.deviceId;
            lastDevSig = '';
            renderDevices(devs);
          });
          const bRevoke = el('button', 'btn-block btn-sm', 'Revoke');
          bRevoke.type = 'button';
          bRevoke.disabled = offlineMode || inFlightDevices.has(d.deviceId);
          bRevoke.setAttribute('aria-label', `Revoke ${name}`);
          bRevoke.addEventListener('click', () =>
            runDeviceAction(d.deviceId, '/api/devices/revoke', { deviceId: d.deviceId }, 'Could not revoke device. Try again.')
          );
          actions.append(bRename, bRevoke);
          row.append(meta, actions);
          dList.appendChild(row);
        }
      }

      const bSec = document.getElementById('blockedSection');
      const bList = document.getElementById('blockedList');
      document.getElementById('blockedCount').textContent = String(inactiveDevs.length);
      bList.replaceChildren();
      if (inactiveDevs.length === 0) {
        bSec.classList.add('hidden');
      } else {
        bSec.classList.remove('hidden');
        for (const d of inactiveDevs) {
          const row = el('div', 'dev-row');
          row.dataset.deviceId = d.deviceId;
          const meta = el('div', 'dev-meta');
          const stateLabel = d.blocked ? 'Blocked' : 'Revoked';
          const name = d.name || 'FlipPad Phone';
          const baseSub = `${stateLabel} • ${formatDeviceIdentity(d)}`;
          const rel = formatRelativeTime(d.lastSeenAt);
          const nameEl = el('div', 'dev-name', name);
          nameEl.title = name;
          const tipBase = `${stateLabel} • ${d.deviceId || ''}`;
          const subEl = el('div', 'dev-sub', rel ? `${baseSub} • ${rel}` : baseSub);
          subEl.dataset.base = baseSub;
          subEl.dataset.seen = d.lastSeenAt || '';
          subEl.dataset.tipBase = tipBase;
          subEl.title = tipBase;
          meta.append(nameEl, subEl);
          const label = d.blocked ? 'Unblock' : 'Remove';
          const bRemove = el('button', 'btn-deny btn-sm', label);
          bRemove.type = 'button';
          bRemove.disabled = offlineMode || inFlightDevices.has(d.deviceId);
          bRemove.setAttribute('aria-label', `${label} ${name}`);
          bRemove.addEventListener('click', () =>
            runDeviceAction(
              d.deviceId,
              '/api/devices/remove',
              { deviceId: d.deviceId },
              d.blocked ? 'Could not unblock device. Try again.' : 'Could not remove device. Try again.'
            )
          );
          row.append(meta, bRemove);
          bList.appendChild(row);
        }
      }
    } else {
      refreshDeviceRelativeLabels();
    }
  }

  async function refreshAll(force = false) {
    if (refreshInFlight && !force) return;
    if (!force && document.hidden) return;
    const seq = ++refreshSeq;
    refreshInFlight = true;
    try {
      const results = await Promise.allSettled([
        fetchWithTimeout('/api/info', {}, 4000).then((r) => (r.ok ? r.json() : Promise.reject(new Error(`HTTP ${r.status}`)))),
        fetchWithTimeout('/api/pair/pending', {}, 4000).then((r) => (r.ok ? r.json() : Promise.reject(new Error(`HTTP ${r.status}`)))),
        fetchWithTimeout('/api/devices', {}, 4000).then((r) => (r.ok ? r.json() : Promise.reject(new Error(`HTTP ${r.status}`)))),
        fetchUpdateStatusSafe(),
      ]);
      if (seq !== refreshSeq) return;

      const [infoRes, pendRes, devRes, updRes] = results;
      const anyCoreOk = infoRes.status === 'fulfilled' || pendRes.status === 'fulfilled' || devRes.status === 'fulfilled';
      setOfflineControlsDisabled(!anyCoreOk);

      if (updRes.status === 'fulfilled' && updRes.value) {
        applyUpdateStatus(updRes.value);
        if (!updateOpenSent && updatesSupported && !document.hidden) sendUpdateOpenOnce();
      } else if (lastUpdateStatus && updatesSupported) {
        refreshUpdateMetaLabel();
      }

      if (infoRes.status === 'fulfilled') renderInfo(infoRes.value);
      if (pendRes.status === 'fulfilled') renderPending(pendRes.value);
      if (devRes.status === 'fulfilled') renderDevices(devRes.value);

      if (!anyCoreOk) {
        const pill = document.getElementById('statusPill');
        pill.className = 'pill warn';
        document.getElementById('statusText').textContent = 'OFFLINE';
        document.getElementById('clientMeta').textContent = 'service unreachable — retrying…';
      } else {
        fetchTelemetrySafe();
      }
    } finally {
      if (seq === refreshSeq) refreshInFlight = false;
    }
  }

  function getUpdateModalFocusable() {
    if (!updateModal) return [];
    return Array.from(updateModal.querySelectorAll('button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'))
      .filter((node) => node.getClientRects().length > 0);
  }

  document.addEventListener('keydown', async (e) => {
    if (activeUpdateModalVariant !== null && e.key === 'Tab') {
      const focusables = getUpdateModalFocusable();
      if (focusables.length === 0) {
        e.preventDefault();
        updateModal.focus();
        return;
      }
      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      if (e.shiftKey && (document.activeElement === first || !updateModal.contains(document.activeElement))) {
        e.preventDefault();
        last.focus();
      } else if (!e.shiftKey && (document.activeElement === last || !updateModal.contains(document.activeElement))) {
        e.preventDefault();
        first.focus();
      }
      return;
    }
    if (e.key !== 'Escape') return;
    if (editingDeviceId) {
      e.preventDefault();
      editingDeviceId = null;
      lastDevSig = '';
      refreshAll(true);
      return;
    }
    const tag = document.activeElement ? document.activeElement.tagName : '';
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
    if (activeUpdateModalVariant !== null) {
      e.preventDefault();
      if (activeUpdateModalVariant === 'notify') dismissNotifyModal();
      return;
    }
    if (settingsOpen) {
      e.preventDefault();
      closeSettings();
      return;
    }
    if (!actionError.classList.contains('hidden')) {
      e.preventDefault();
      clearActionError();
      return;
    }
    if (currentPending.length > 0 && !escInFlight) {
      const top = currentPending[0];
      if (inFlightPendingDevices.has(top.deviceId)) return;
      e.preventDefault();
      escInFlight = true;
      try {
        await runPendingAction(top.deviceId, '/api/pair/reject', { deviceId: top.deviceId, block: false }, 'Could not deny request. Try again.');
      } finally {
        escInFlight = false;
      }
    }
  });

  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) {
      refreshAll(true).then(scheduleNextPoll);
    } else if (pollTimer) {
      clearTimeout(pollTimer);
      pollTimer = null;
    }
  });

  updateModeButtons.forEach((btn, idx) => {
    btn.addEventListener('click', () => {
      const mode = btn.dataset.updateMode;
      if (mode === 'auto' || mode === 'notify' || mode === 'manual') postUpdateConfig(mode);
    });
    btn.addEventListener('keydown', (e) => {
      let next = -1;
      if (e.key === 'ArrowRight' || e.key === 'ArrowDown') next = (idx + 1) % updateModeButtons.length;
      else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') next = (idx - 1 + updateModeButtons.length) % updateModeButtons.length;
      else if (e.key === 'Home') next = 0;
      else if (e.key === 'End') next = updateModeButtons.length - 1;
      if (next >= 0) {
        e.preventDefault();
        const target = updateModeButtons[next];
        try { target.focus(); } catch {}
        const mode = target.dataset.updateMode;
        if (mode === 'auto' || mode === 'notify' || mode === 'manual') postUpdateConfig(mode);
      }
    });
  });

  updateCheckBtn?.addEventListener('click', () => triggerUpdateAction('/api/update/check', 'Could not check for updates. Try again.'));
  updateInstallBtn?.addEventListener('click', () => triggerUpdateAction('/api/update/install', 'Could not start update install. Try again.'));
  updateCancelBtn?.addEventListener('click', () => cancelUpdate());

  updateModalSecondaryBtn?.addEventListener('click', () => {
    if (activeUpdateModalVariant === 'notify') dismissNotifyModal();
    else if (activeUpdateModalVariant === 'auto') cancelUpdate();
  });
  updateModalPrimaryBtn?.addEventListener('click', () => {
    if (activeUpdateModalVariant === 'notify') {
      triggerUpdateAction('/api/update/install', 'Could not start update install. Try again.');
    }
  });
  updateModal?.addEventListener('click', (e) => {
    if (e.target === updateModal && activeUpdateModalVariant === 'notify') dismissNotifyModal();
  });

  const openWifiSettingsBtn = document.getElementById('openWifiSettingsBtn');
  openWifiSettingsBtn?.addEventListener('click', async () => {
    if (openWifiSettingsBtn.disabled) return;
    openWifiSettingsBtn.disabled = true;
    try {
      await postJson('/api/system/open-network-settings', {});
      clearActionError();
    } catch (err) {
      showActionError(extractErrorMessage(err, 'Could not open Windows Wi-Fi Settings.'));
    } finally {
      openWifiSettingsBtn.disabled = false;
    }
  });

  const releaseInputsBtn = document.getElementById('releaseInputsBtn');
  const resetInputsLabel = document.getElementById('resetInputsLabel');
  releaseInputsBtn?.addEventListener('click', async () => {
    if (releaseInputsBtn.disabled) return;
    releaseInputsBtn.disabled = true;
    try {
      await postJson('/api/input/release', {});
      clearActionError();
      ledReset?.classList.add('lit');
      vuLeft.pulse(0.75);
      vuRight.pulse(0.75);
      if (resetInputsLabel) resetInputsLabel.textContent = 'cleared';
      if (resetFeedbackTimer) clearTimeout(resetFeedbackTimer);
      resetFeedbackTimer = setTimeout(() => {
        resetFeedbackTimer = null;
        ledReset?.classList.remove('lit');
        if (resetInputsLabel) resetInputsLabel.textContent = 'reset inputs';
      }, 950);
    } catch (err) {
      showActionError(extractErrorMessage(err, 'Could not reset inputs. Check that FlipPad is running.'));
    } finally {
      releaseInputsBtn.disabled = false;
    }
  });

  syncHardwareDials(currentQrMode);
  refreshAll().then(scheduleNextPoll);
})();
