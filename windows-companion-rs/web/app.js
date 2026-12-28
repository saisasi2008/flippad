(() => {
  'use strict';

  // ===== Pure Gyro DSP Module (testable directly in Node without DOM) =====
  const FlipPadGyroDsp = (() => {
    const RAD_TO_DEG = 180 / Math.PI;
    const DEG_TO_RAD = Math.PI / 180;
    const DEFAULT_YAW_RELAX = 1.41;
    const WORLD_SIDE_REDUCTION = 0.125;

    const TILT_PRESETS = {
      sim:    { id: 'sim',    label: 'Sim ±48°',    plane: 'GRAVITY_HYBRID', tauAcc: 3.5, tauG: 1.5,      maxAngle: 48, deadzone: 0.4, exponent: 1.35, sCurve: 0.20, antiDeadzone: 0.0, minCutoff: 1.6, beta: 0.10, maxCutoff: 35.0, tremorGate: 2.0, rtcBoost: 1.8, notchHz: 25, notchQ: 2.5 },
      gt:     { id: 'gt',     label: 'GT ±42°',     plane: 'GRAVITY_HYBRID', tauAcc: 3.0, tauG: 1.2,      maxAngle: 42, deadzone: 0.6, exponent: 1.25, sCurve: 0.00, antiDeadzone: 0.0, minCutoff: 1.8, beta: 0.12, maxCutoff: 38.0, tremorGate: 2.0, rtcBoost: 1.8, notchHz: 25, notchQ: 2.5 },
      f1:     { id: 'f1',     label: 'F1 ±34°',     plane: 'GRAVITY_HYBRID', tauAcc: 3.0, tauG: 1.2,      maxAngle: 34, deadzone: 0.3, exponent: 1.05, sCurve: 0.00, antiDeadzone: 0.0, minCutoff: 2.2, beta: 0.18, maxCutoff: 45.0, tremorGate: 1.5, rtcBoost: 2.0, notchHz: 30, notchQ: 2.0 },
      arcade: { id: 'arcade', label: 'Arcade ±36°', plane: 'GRAVITY_HYBRID', tauAcc: 2.0, tauG: 0.8,      maxAngle: 36, deadzone: 1.5, exponent: 1.15, sCurve: 0.00, antiDeadzone: 0.0, minCutoff: 1.5, beta: 0.09, maxCutoff: 28.0, tremorGate: 3.0, rtcBoost: 1.5, notchHz: 25, notchQ: 2.0 },
      drift:  { id: 'drift',  label: 'Drift ±55°',  plane: 'GRAVITY_HYBRID', tauAcc: 3.5, tauG: 1.5,      maxAngle: 55, deadzone: 0.5, exponent: 1.15, sCurve: 0.00, antiDeadzone: 0.0, minCutoff: 2.0, beta: 0.16, maxCutoff: 45.0, tremorGate: 2.0, rtcBoost: 2.5, notchHz: 25, notchQ: 2.5 },
      truck:  { id: 'truck',  label: 'Truck ±90°',  plane: 'GRAVITY_HYBRID', tauAcc: 3.0, tauG: 1.5,      maxAngle: 90, deadzone: 0.8, exponent: 1.55, sCurve: 0.30, antiDeadzone: 0.0, minCutoff: 1.2, beta: 0.06, maxCutoff: 24.0, tremorGate: 2.5, rtcBoost: 1.4, notchHz: 25, notchQ: 2.5 },
      bed:    { id: 'bed',    label: 'Bed ±40°',    plane: 'FREE_AXIS_3D',   tauAcc: 3.0, tauG: Infinity, maxAngle: 40, deadzone: 0.8, exponent: 1.25, sCurve: 0.00, antiDeadzone: 0.0, minCutoff: 1.6, beta: 0.10, maxCutoff: 32.0, tremorGate: 2.0, rtcBoost: 1.8, notchHz: 25, notchQ: 2.5 },
    };

    function clamp(v, lo, hi) {
      return v < lo ? lo : v > hi ? hi : v;
    }

    function smoothstep(edge0, edge1, x) {
      const span = edge1 - edge0;
      if (span <= 1e-6) return x >= edge1 ? 1 : 0;
      const t = clamp((x - edge0) / span, 0, 1);
      return t * t * (3 - 2 * t);
    }

    function quatMul(a, b) {
      const [aw, ax, ay, az] = a;
      const [bw, bx, by, bz] = b;
      return [
        aw * bw - ax * bx - ay * by - az * bz,
        aw * bx + ax * bw + ay * bz - az * by,
        aw * by - ax * bz + ay * bw + az * bx,
        aw * bz + ax * by - ay * bx + az * bw,
      ];
    }

    function quatConj(q) {
      return [q[0], -q[1], -q[2], -q[3]];
    }

    function quatRotateVec(q, v) {
      const qv = [0, v[0], v[1], v[2]];
      const r = quatMul(quatMul(q, qv), quatConj(q));
      return [r[1], r[2], r[3]];
    }

    function wrapDeg180(deg) {
      if (!Number.isFinite(deg)) return 0;
      let d = ((deg + 180) % 360 + 360) % 360 - 180;
      if (d === -180 && deg > 0) d = 180;
      return d;
    }

    function normalizeQuat(q) {
      if (!q || q.length < 4) return [1, 0, 0, 0];
      const [w, x, y, z] = q;
      if (!Number.isFinite(w) || !Number.isFinite(x) || !Number.isFinite(y) || !Number.isFinite(z)) {
        return [1, 0, 0, 0];
      }
      const n = Math.hypot(w, x, y, z);
      if (n < 1e-6) return [1, 0, 0, 0];
      return [w / n, x / n, y / n, z / n];
    }

    function normalizeIntervalMs(interval) {
      if (!Number.isFinite(interval) || interval <= 0) return 0;
      return interval < 1 ? interval * 1000 : interval;
    }

    function computeSampleDtSec(eventTsMs, prevEventTsMs, nowMs, prevNowMs, rawInterval) {
      let dtSec = 0;
      if (Number.isFinite(eventTsMs) && prevEventTsMs > 0 && eventTsMs > prevEventTsMs) {
        const d = (eventTsMs - prevEventTsMs) / 1000;
        if (d > 0 && d < 0.25) dtSec = d;
      }
      if (dtSec <= 0 && Number.isFinite(nowMs) && prevNowMs > 0 && nowMs > prevNowMs) {
        const d = (nowMs - prevNowMs) / 1000;
        if (d > 0 && d < 0.25) dtSec = d;
      }
      if (dtSec <= 0) {
        const ivMs = normalizeIntervalMs(rawInterval);
        dtSec = ivMs > 0 ? ivMs / 1000 : 1 / 60;
      }
      return clamp(dtSec, 0.002, 0.05);
    }

    function remapToScreen(x, y, z, screenDeg) {
      const a = ((Math.round((Number(screenDeg) || 0) / 90) * 90) % 360 + 360) % 360;
      if (a === 90) return [-y, x, z];
      if (a === 180) return [-x, -y, z];
      if (a === 270) return [y, -x, z];
      return [x, y, z];
    }

    // W3C Z-X'-Y'' Euler (deg) -> unit quaternion [w, x, y, z] + screen orientation correction
    function eulerToScreenQuat(alphaDeg, betaDeg, gammaDeg, screenDeg) {
      const x = (Number.isFinite(betaDeg) ? betaDeg : 0) * DEG_TO_RAD * 0.5;
      const y = (Number.isFinite(gammaDeg) ? gammaDeg : 0) * DEG_TO_RAD * 0.5;
      const z = (Number.isFinite(alphaDeg) ? alphaDeg : 0) * DEG_TO_RAD * 0.5;
      const cX = Math.cos(x), sX = Math.sin(x);
      const cY = Math.cos(y), sY = Math.sin(y);
      const cZ = Math.cos(z), sZ = Math.sin(z);
      const qw = cX * cY * cZ - sX * sY * sZ;
      const qx = sX * cY * cZ - cX * sY * sZ;
      const qy = cX * sY * cZ + sX * cY * sZ;
      const qz = cX * cY * sZ + sX * sY * cZ;
      const halfS = -(Number(screenDeg) || 0) * DEG_TO_RAD * 0.5;
      const cs = Math.cos(halfS), ss = Math.sin(halfS);
      return normalizeQuat([
        qw * cs - qz * ss,
        qx * cs + qy * ss,
        qy * cs - qx * ss,
        qz * cs + qw * ss,
      ]);
    }

    // Generic Sensor API [x, y, z, w] -> screen-adjusted unit quaternion [w, x, y, z]
    function sensorQuatToScreenQuat(xyzw, screenDeg) {
      if (!xyzw || xyzw.length < 4) return null;
      const [qx, qy, qz, qw] = xyzw;
      if (!Number.isFinite(qw) || !Number.isFinite(qx) || !Number.isFinite(qy) || !Number.isFinite(qz)) {
        return null;
      }
      const n = Math.hypot(qw, qx, qy, qz);
      if (n < 1e-6) return null;
      const uw = qw / n, ux = qx / n, uy = qy / n, uz = qz / n;
      const halfS = -(Number(screenDeg) || 0) * DEG_TO_RAD * 0.5;
      const cs = Math.cos(halfS), ss = Math.sin(halfS);
      return normalizeQuat([
        uw * cs - uz * ss,
        ux * cs + uy * ss,
        uy * cs - ux * ss,
        uz * cs + uw * ss,
      ]);
    }

    // Device-frame upward unit vector from unit quaternion [w, x, y, z]
    function quatToDeviceUp(q) {
      const [qw, qx, qy, qz] = normalizeQuat(q);
      const dx = 2 * (qx * qz - qw * qy);
      const dy = 2 * (qy * qz + qw * qx);
      const dz = qw * qw - qx * qx - qy * qy + qz * qz;
      const n = Math.hypot(dx, dy, dz);
      return n > 1e-5 ? [dx / n, dy / n, dz / n] : [0, 1, 0];
    }

    // Gimbal-lock-free Swing-Twist angle (deg) around screen-normal Z relative to qRef
    function extractZTwistDeg(qRef, qCurr) {
      const r = normalizeQuat(qRef);
      const c = normalizeQuat(qCurr);
      const rw = r[0], rx = -r[1], ry = -r[2], rz = -r[3];
      const cw = c[0], cx = c[1], cy = c[2], cz = c[3];
      let w = rw * cw - rx * cx - ry * cy - rz * cz;
      let z = rw * cz + rx * cy - ry * cx + rz * cw;
      if (w < 0) { w = -w; z = -z; }
      const norm = Math.hypot(w, z);
      if (norm < 1e-6) return 0;
      return -2 * Math.atan2(z / norm, w / norm) * RAD_TO_DEG;
    }

    // GyroSpace projection on screen-aligned rates (sx, sy, sz) & upward gravity unit vector (gx, gy, gz).
    // Returns { yaw, pitch } where +yaw = right turn (+dx), +pitch = tilt down (+dy).
    function projectGyroSpace(space, sx, sy, sz, grav, hasGravity, yawRelax = DEFAULT_YAW_RELAX, sideThreshold = WORLD_SIDE_REDUCTION) {
      if (!Number.isFinite(sx) || !Number.isFinite(sy) || !Number.isFinite(sz)) {
        return { yaw: 0, pitch: 0 };
      }
      const mode = space === 'local' || space === 'world' ? space : 'player';
      if (mode === 'local') {
        return { yaw: -sy, pitch: -sx };
      }
      if (!hasGravity || !grav || grav.length < 3 ||
          !Number.isFinite(grav[0]) || !Number.isFinite(grav[1]) || !Number.isFinite(grav[2])) {
        return { yaw: -(sz * 0.75 + sy * 0.66), pitch: -sx };
      }
      const gn = Math.hypot(grav[0], grav[1], grav[2]);
      if (gn < 1e-4) {
        return { yaw: -(sz * 0.75 + sy * 0.66), pitch: -sx };
      }
      const gx = grav[0] / gn, gy = grav[1] / gn, gz = grav[2] / gn;
      if (mode === 'world') {
        const worldYaw = -(gx * sx + gy * sy + gz * sz);
        const sideLen = Math.max(Math.abs(gy), Math.abs(gz));
        const sideReduction = clamp((sideLen - sideThreshold) / sideThreshold, 0, 1);
        const px = 1 - gx * gx;
        const py = -gy * gx;
        const pz = -gz * gx;
        const pNorm = Math.hypot(px, py, pz);
        const pitch = pNorm > 1e-4
          ? -sideReduction * ((px * sx + py * sy + pz * sz) / pNorm)
          : 0;
        return { yaw: worldYaw, pitch };
      }
      // PLAYER space (GamepadMotion.hpp v10, yawRelax = 1.41, drops X pitch-bleed)
      const worldYaw = sy * gy + sz * gz;
      const combinedMag = Math.hypot(sy, sz);
      const relax = Math.max(1, Number.isFinite(yawRelax) ? yawRelax : DEFAULT_YAW_RELAX);
      const playerYaw = Math.sign(worldYaw) * Math.min(Math.abs(worldYaw) * relax, combinedMag);
      return { yaw: -playerYaw, pitch: -sx };
    }

    // 3-axis manual bias calibrator (rad/s) with stillness stddev gate + optional accel variance gate
    function createBiasCalibrator3Axis(opts = {}) {
      const sampleCount = Math.max(5, opts.sampleCount || 30);
      const maxGyroStdDev = Number.isFinite(opts.maxGyroStdDev) ? opts.maxGyroStdDev : 0.03; // rad/s
      const maxAccelStdDev = Number.isFinite(opts.maxAccelStdDev) ? opts.maxAccelStdDev : 0.45; // m/s^2
      const samplesG = [];
      const samplesA = [];

      function stdDevAxis(arr, idx) {
        const n = arr.length;
        let sum = 0;
        for (let i = 0; i < n; i++) sum += arr[i][idx];
        const mean = sum / n;
        let sq = 0;
        for (let i = 0; i < n; i++) {
          const d = arr[i][idx] - mean;
          sq += d * d;
        }
        return { mean, std: Math.sqrt(sq / n) };
      }

      return {
        reset() {
          samplesG.length = 0;
          samplesA.length = 0;
        },
        progress() {
          return Math.min(1, samplesG.length / sampleCount);
        },
        addSample(gx, gy, gz, ax, ay, az) {
          if (!Number.isFinite(gx) || !Number.isFinite(gy) || !Number.isFinite(gz)) {
            return { status: 'COLLECTING', bias: null, gyroStd: 0, accelStd: 0 };
          }
          samplesG.push([gx, gy, gz]);
          if (Number.isFinite(ax) && Number.isFinite(ay) && Number.isFinite(az)) {
            samplesA.push([ax, ay, az]);
          }
          if (samplesG.length < sampleCount) {
            return { status: 'COLLECTING', bias: null, gyroStd: 0, accelStd: 0 };
          }
          const rx = stdDevAxis(samplesG, 0);
          const ry = stdDevAxis(samplesG, 1);
          const rz = stdDevAxis(samplesG, 2);
          const gyroStd = Math.max(rx.std, ry.std, rz.std);
          let accelStd = 0;
          if (samplesA.length >= Math.min(8, sampleCount)) {
            const axS = stdDevAxis(samplesA, 0);
            const ayS = stdDevAxis(samplesA, 1);
            const azS = stdDevAxis(samplesA, 2);
            accelStd = Math.max(axS.std, ayS.std, azS.std);
          }
          samplesG.length = 0;
          samplesA.length = 0;
          if (gyroStd < maxGyroStdDev && accelStd < maxAccelStdDev) {
            return { status: 'STABLE', bias: [rx.mean, ry.mean, rz.mean], gyroStd, accelStd };
          }
          return { status: 'MOVING', bias: null, gyroStd, accelStd };
        },
      };
    }

    // Continuous background stillness auto-bias tracker (Skog SHOE-lite + slow EMA)
    function createAutoBiasTracker3Axis(opts = {}) {
      const windowSize = Math.max(10, opts.windowSize || 24);
      const maxGyroStdDev = Number.isFinite(opts.maxGyroStdDev) ? opts.maxGyroStdDev : 0.015; // rad/s
      const maxGyroDevFromBias = Number.isFinite(opts.maxGyroDevFromBias) ? opts.maxGyroDevFromBias : 0.06;
      const maxAccelStdDev = Number.isFinite(opts.maxAccelStdDev) ? opts.maxAccelStdDev : 0.28;
      const minStillMs = Number.isFinite(opts.minStillMs) ? opts.minStillMs : 500;
      const maxBiasAbs = Number.isFinite(opts.maxBiasAbs) ? opts.maxBiasAbs : 0.25;
      const bufG = [];
      const bufA = [];
      let stillSinceMs = 0;

      function axisStats(arr, idx) {
        const n = arr.length;
        let sum = 0;
        for (let i = 0; i < n; i++) sum += arr[i][idx];
        const mean = sum / n;
        let sq = 0;
        for (let i = 0; i < n; i++) {
          const d = arr[i][idx] - mean;
          sq += d * d;
        }
        return { mean, std: Math.sqrt(sq / n) };
      }

      return {
        reset() {
          bufG.length = 0;
          bufA.length = 0;
          stillSinceMs = 0;
        },
        update(gx, gy, gz, bias, dtSec, tsMs, ax, ay, az) {
          if (!Number.isFinite(gx) || !Number.isFinite(gy) || !Number.isFinite(gz)) return false;
          const dev = Math.hypot(gx - bias[0], gy - bias[1], gz - bias[2]);
          if (dev > maxGyroDevFromBias) {
            stillSinceMs = 0;
            bufG.length = 0;
            bufA.length = 0;
            return false;
          }
          if (Math.abs(gx) > maxBiasAbs || Math.abs(gy) > maxBiasAbs || Math.abs(gz) > maxBiasAbs) {
            stillSinceMs = 0;
            return false;
          }
          bufG.push([gx, gy, gz]);
          if (bufG.length > windowSize) bufG.shift();
          const hasAccel = Number.isFinite(ax) && Number.isFinite(ay) && Number.isFinite(az);
          if (hasAccel) {
            bufA.push([ax, ay, az]);
            if (bufA.length > windowSize) bufA.shift();
          }
          if (bufG.length < windowSize) return false;
          const sx = axisStats(bufG, 0), sy = axisStats(bufG, 1), sz = axisStats(bufG, 2);
          const gStd = Math.max(sx.std, sy.std, sz.std);
          let aOk = true;
          if (bufA.length >= windowSize) {
            const axS = axisStats(bufA, 0), ayS = axisStats(bufA, 1), azS = axisStats(bufA, 2);
            const aMag = Math.hypot(axS.mean, ayS.mean, azS.mean);
            aOk = Math.max(axS.std, ayS.std, azS.std) < maxAccelStdDev && Math.abs(aMag - 9.81) < 1.5;
          }
          if (gStd >= maxGyroStdDev || !aOk) {
            stillSinceMs = 0;
            return false;
          }
          if (stillSinceMs === 0) {
            stillSinceMs = tsMs;
            return false;
          }
          if (tsMs - stillSinceMs < minStillMs) return false;
          const alpha = clamp(1 - Math.exp(-Math.max(0.002, dtSec) / 1.5), 0.002, 0.05);
          bias[0] = clamp(bias[0] + alpha * (sx.mean - bias[0]), -maxBiasAbs, maxBiasAbs);
          bias[1] = clamp(bias[1] + alpha * (sy.mean - bias[1]), -maxBiasAbs, maxBiasAbs);
          bias[2] = clamp(bias[2] + alpha * (sz.mean - bias[2]), -maxBiasAbs, maxBiasAbs);
          return true;
        },
      };
    }

    // Isotropic 2D radial-speed adaptive low-pass filter (eliminates 1€ velocity-domain lag & tap-shock bypass)
    function createIsotropicSpeedFilter2D(minCutoff = 1.0, betaSpeed = 0.08, maxCutoff = 24.0) {
      let xPrev = 0, yPrev = 0, init = false;
      return {
        reset(vx = 0, vy = 0) {
          xPrev = vx;
          yPrev = vy;
          init = false;
        },
        filter(vx, vy, dtSec) {
          if (!Number.isFinite(vx) || !Number.isFinite(vy)) return [xPrev, yPrev];
          if (!init) {
            xPrev = vx;
            yPrev = vy;
            init = true;
            return [vx, vy];
          }
          const dt = clamp(Number.isFinite(dtSec) ? dtSec : 1 / 60, 0.002, 0.05);
          const speed = Math.hypot(vx, vy);
          const fc = clamp(minCutoff + betaSpeed * speed, 0.05, maxCutoff);
          const tau = 1 / (2 * Math.PI * fc);
          const a = 1 / (1 + tau / dt);
          xPrev = a * vx + (1 - a) * xPrev;
          yPrev = a * vy + (1 - a) * yPrev;
          return [xPrev, yPrev];
        },
      };
    }

    // JSM Tiered Smoothing (T/2..T): 100% box-smoothed below T/2, linear blend T/2..T, 0% lag raw >= T
    function createTieredSmoothing2D(thresholdDegPerSec = 15.0, smoothTimeSec = 0.125) {
      const history = [];
      return {
        reset() {
          history.length = 0;
        },
        filter(vx, vy, tsMs) {
          if (!Number.isFinite(vx) || !Number.isFinite(vy)) return [0, 0];
          const t = Number.isFinite(tsMs) ? tsMs : 0;
          const winMs = Math.max(16, smoothTimeSec * 1000);
          history.push({ ts: t, x: vx, y: vy });
          while (history.length > 1 && t - history[0].ts > winMs) history.shift();
          if (history.length > 64) history.shift();
          const speed = Math.hypot(vx, vy);
          if (thresholdDegPerSec <= 1e-4 || speed >= thresholdDegPerSec) {
            return [vx, vy];
          }
          let sx = 0, sy = 0;
          for (let i = 0; i < history.length; i++) {
            sx += history[i].x;
            sy += history[i].y;
          }
          const avgX = sx / history.length;
          const avgY = sy / history.length;
          const half = thresholdDegPerSec * 0.5;
          if (speed <= half) return [avgX, avgY];
          const blend = clamp((speed - half) / half, 0, 1);
          return [avgX + (vx - avgX) * blend, avgY + (vy - avgY) * blend];
        },
      };
    }

    // Speed-adaptive 2nd-order Butterworth LPF (-12 dB/oct rolloff, Q = 1/sqrt(2), RBJ DF2T)
    function createButterworth2D(minCutoff = 2.8, beta = 0.14, maxCutoff = 16.0) {
      let xPrev = 0, yPrev = 0, init = false;
      let zx1 = 0, zx2 = 0, zy1 = 0, zy2 = 0;
      let dSpeedPrev = 0;

      function coeffs(fc, dt) {
        const fs = 1 / dt;
        const safeFc = clamp(fc, 0.25, Math.min(maxCutoff, 0.42 * fs));
        const omega = (2 * Math.PI * safeFc) / fs;
        const sinW = Math.sin(omega);
        const cosW = Math.cos(omega);
        const alpha = sinW * Math.SQRT1_2; // sinW / (2 * Q), Q = 1/sqrt(2)
        const invA0 = 1 / (1 + alpha);
        const b0 = ((1 - cosW) * 0.5) * invA0;
        const b1 = (1 - cosW) * invA0;
        const b2 = b0;
        const a1 = (-2 * cosW) * invA0;
        const a2 = (1 - alpha) * invA0;
        return { b0, b1, b2, a1, a2 };
      }

      return {
        reset(vx = 0, vy = 0) {
          xPrev = vx;
          yPrev = vy;
          zx1 = zx2 = zy1 = zy2 = 0;
          dSpeedPrev = 0;
          init = false;
        },
        filter(vx, vy, dtSec) {
          if (!Number.isFinite(vx) || !Number.isFinite(vy)) return [xPrev, yPrev];
          const dt = clamp(Number.isFinite(dtSec) ? dtSec : 1 / 60, 0.002, 0.05);
          if (!init) {
            xPrev = vx;
            yPrev = vy;
            dSpeedPrev = 0;
            const c = coeffs(minCutoff, dt);
            zx2 = (c.b2 - c.a2) * vx;
            zx1 = (c.b1 - c.a1) * vx + zx2;
            zy2 = (c.b2 - c.a2) * vy;
            zy1 = (c.b1 - c.a1) * vy + zy2;
            init = true;
            return [vx, vy];
          }
          const dSpeed = Math.hypot(vx - xPrev, vy - yPrev) / dt;
          const aD = 1 / (1 + (1 / (2 * Math.PI * 3.0)) / dt);
          dSpeedPrev = aD * dSpeed + (1 - aD) * dSpeedPrev;
          const fc = minCutoff + beta * dSpeedPrev;
          const c = coeffs(fc, dt);
          const outX = c.b0 * vx + zx1;
          zx1 = c.b1 * vx - c.a1 * outX + zx2;
          zx2 = c.b2 * vx - c.a2 * outX;
          const outY = c.b0 * vy + zy1;
          zy1 = c.b1 * vy - c.a1 * outY + zy2;
          zy2 = c.b2 * vy - c.a2 * outY;
          xPrev = outX;
          yPrev = outY;
          return [outX, outY];
        },
      };
    }

    function applyTightening(vx, vy, threshold = 1.5) {
      if (!Number.isFinite(vx) || !Number.isFinite(vy)) return [0, 0];
      if (!Number.isFinite(threshold) || threshold <= 1e-5) return [vx, vy];
      const mag = Math.hypot(vx, vy);
      if (mag <= 1e-6) return [0, 0];
      if (mag < threshold) {
        const s = mag / threshold;
        return [vx * s, vy * s];
      }
      return [vx, vy];
    }

    // Smooth generalized logistic (sigmoid) gyro accel (Nancel et al., CHI 2013)
    function applySigmoidAccel(vx, vy, maxMultiplier = 1.0, vMid = 55.0, steepness = 0.06) {
      if (!Number.isFinite(vx) || !Number.isFinite(vy)) return [0, 0];
      const mult = clamp(Number.isFinite(maxMultiplier) ? maxMultiplier : 1.0, 1.0, 3.0);
      if (mult <= 1.001) return [vx, vy];
      const speed = Math.hypot(vx, vy);
      if (speed <= 1e-5) return [vx, vy];
      const sig = 1 / (1 + Math.exp(-steepness * (speed - vMid)));
      const sig0 = 1 / (1 + Math.exp(steepness * vMid));
      const norm = clamp((sig - sig0) / (1 - sig0), 0, 1);
      const gain = 1 + (mult - 1) * norm;
      return [vx * gain, vy * gain];
    }

    // Causal Hampel / MAD spike gate (Davies & Gather 1993) — excises 1-sample tap impulses with zero lookahead
    function createHampelFilter1D(windowSize = 5, kappa = 3.8, sigmaFloor = 2.0) {
      const n = Math.max(3, windowSize | 0);
      const buf = [];
      function medianOf(arr) {
        const s = arr.slice().sort((a, b) => a - b);
        const m = s.length >> 1;
        return (s.length & 1) ? s[m] : 0.5 * (s[m - 1] + s[m]);
      }
      return {
        reset() { buf.length = 0; },
        filter(x) {
          if (!Number.isFinite(x)) return buf.length ? buf[buf.length - 1] : 0;
          buf.push(x);
          if (buf.length > n) buf.shift();
          if (buf.length < n) return x;
          const med = medianOf(buf);
          const devs = new Array(buf.length);
          for (let i = 0; i < buf.length; i++) devs[i] = Math.abs(buf[i] - med);
          const sigma = Math.max(1.4826 * medianOf(devs), sigmaFloor);
          if (Math.abs(x - med) > kappa * sigma) {
            return med;
          }
          return x;
        },
      };
    }

    // RBJ biquad notch with strict Nyquist safety guard:
    // auto-bypasses cleanly whenever f0 >= 0.40 * fs (e.g. 25/30 Hz notches at <= 60 Hz sample rate).
    function createBiquadNotch1D(freqHz = 25, q = 2.5) {
      let f0 = freqHz;
      let qVal = q;
      let x1 = 0, x2 = 0, y1 = 0, y2 = 0;
      let lastFs = 0;
      let b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
      let active = false;

      function configure(fs) {
        if (!Number.isFinite(fs) || fs <= 0 || f0 <= 0 || f0 >= 0.40 * fs) {
          active = false;
          x1 = x2 = y1 = y2 = 0;
          lastFs = fs;
          return;
        }
        const omega = (2 * Math.PI * f0) / fs;
        const sinW = Math.sin(omega);
        const cosW = Math.cos(omega);
        const alpha = sinW / (2 * Math.max(0.5, qVal));
        const invA0 = 1 / (1 + alpha);
        b0 = invA0;
        b1 = (-2 * cosW) * invA0;
        b2 = invA0;
        a1 = b1;
        a2 = (1 - alpha) * invA0;
        active = true;
        lastFs = fs;
      }

      return {
        setParams(nextFreqHz, nextQ) {
          f0 = Number.isFinite(nextFreqHz) ? nextFreqHz : 0;
          qVal = Number.isFinite(nextQ) ? nextQ : 2.5;
          lastFs = 0;
        },
        isActiveForRate(sampleRateHz) {
          return Number.isFinite(sampleRateHz) && sampleRateHz > 0 && f0 > 0 && f0 < 0.40 * sampleRateHz;
        },
        reset() {
          x1 = x2 = y1 = y2 = 0;
          lastFs = 0;
        },
        filter(x, dtSec) {
          if (!Number.isFinite(x)) return y1;
          const fs = Number.isFinite(dtSec) && dtSec > 0 ? 1 / dtSec : 0;
          if (Math.abs(fs - lastFs) > Math.max(2.0, lastFs * 0.08) || lastFs === 0) {
            configure(fs);
          }
          if (!active) return x;
          const y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
          x2 = x1; x1 = x;
          y2 = y1; y1 = Number.isFinite(y) ? y : x;
          return y1;
        },
      };
    }

    // 6D magnetic-free VQF-inspired IMU fusion (variable-dt safe for browsers, zero magnetometer jitter)
    function createVqf6D(opts = {}) {
      let tauAcc = Number.isFinite(opts.tauAcc) ? opts.tauAcc : 3.0;
      let qIS = [1, 0, 0, 0];
      let qEI = [1, 0, 0, 0];
      let aLpI = [0, 0, 9.81];
      let init = false;
      let bias = [0, 0, 0]; // rad/s
      let restSec = 0;
      let aLpS = [0, 0, 9.81];
      const maxBiasRad = 2.0 * DEG_TO_RAD;

      function applyInclinationCorr() {
        const aE = quatRotateVec(qEI, aLpI);
        const norm = Math.hypot(aE[0], aE[1], aE[2]);
        if (norm < 1e-4) return;
        const ax = aE[0] / norm, ay = aE[1] / norm, az = aE[2] / norm;
        let qCorr;
        if (az <= -0.99999) {
          qCorr = [0, 1, 0, 0]; // 180° antipodal singularity guard
        } else {
          const qw = Math.sqrt(Math.max(0, (az + 1) * 0.5));
          qCorr = normalizeQuat([qw, ay / (2 * qw), -ax / (2 * qw), 0]);
        }
        qEI = normalizeQuat(quatMul(qCorr, qEI));
      }

      return {
        setTauAcc(nextTau) {
          if (Number.isFinite(nextTau) && nextTau >= 0.3) tauAcc = nextTau;
        },
        getBias() { return [bias[0], bias[1], bias[2]]; },
        setBias(b) {
          if (Array.isArray(b) && b.length >= 3 && b.every(Number.isFinite)) {
            bias = [clamp(b[0], -maxBiasRad, maxBiasRad), clamp(b[1], -maxBiasRad, maxBiasRad), clamp(b[2], -maxBiasRad, maxBiasRad)];
          }
        },
        reset(keepBias = true) {
          qIS = [1, 0, 0, 0];
          qEI = [1, 0, 0, 0];
          aLpI = [0, 0, 9.81];
          aLpS = [0, 0, 9.81];
          restSec = 0;
          init = false;
          if (!keepBias) bias = [0, 0, 0];
        },
        // gx/gy/gz in rad/s, ax/ay/az in m/s^2 (reaction/specific force: upright portrait phone reads ~[0, +9.81, 0])
        update(gxRad, gyRad, gzRad, axMs2, ayMs2, azMs2, dtSec) {
          const dt = clamp(Number.isFinite(dtSec) ? dtSec : 1 / 60, 0.001, 0.05);
          const hasA = Number.isFinite(axMs2) && Number.isFinite(ayMs2) && Number.isFinite(azMs2);
          const hasG = Number.isFinite(gxRad) && Number.isFinite(gyRad) && Number.isFinite(gzRad);
          const wx = hasG ? gxRad : 0;
          const wy = hasG ? gyRad : 0;
          const wz = hasG ? gzRad : 0;

          if (!init && hasA) {
            const aMag0 = Math.hypot(axMs2, ayMs2, azMs2);
            if (aMag0 > 1e-3) {
              aLpI = [axMs2, ayMs2, azMs2];
              aLpS = [axMs2, ayMs2, azMs2];
              qIS = [1, 0, 0, 0];
              qEI = [1, 0, 0, 0];
              applyInclinationCorr();
              init = true;
            }
          }

          // Rest-gated gyro bias tracker (freeze bias update during motion or tap vibration)
          if (hasG && hasA) {
            const aAlpha = 1 - Math.exp(-dt / 0.5);
            aLpS[0] += aAlpha * (axMs2 - aLpS[0]);
            aLpS[1] += aAlpha * (ayMs2 - aLpS[1]);
            aLpS[2] += aAlpha * (azMs2 - aLpS[2]);
            const wNormDeg = Math.hypot(wx - bias[0], wy - bias[1], wz - bias[2]) * RAD_TO_DEG;
            const aDev = Math.hypot(axMs2 - aLpS[0], ayMs2 - aLpS[1], azMs2 - aLpS[2]);
            if (wNormDeg < 2.0 && aDev < 0.5 && Math.hypot(wx, wy, wz) * RAD_TO_DEG < 4.0) {
              restSec += dt;
              if (restSec >= 1.2) {
                const ba = 1 - Math.exp(-dt / 2.0);
                bias[0] = clamp(bias[0] + ba * (wx - bias[0]), -maxBiasRad, maxBiasRad);
                bias[1] = clamp(bias[1] + ba * (wy - bias[1]), -maxBiasRad, maxBiasRad);
                bias[2] = clamp(bias[2] + ba * (wz - bias[2]), -maxBiasRad, maxBiasRad);
              }
            } else {
              restSec = 0;
            }
          }

          const cx = wx - bias[0];
          const cy = wy - bias[1];
          const cz = wz - bias[2];

          // Strapdown gyro integration
          const wNorm = Math.hypot(cx, cy, cz);
          const angle = wNorm * dt;
          let dq;
          if (angle > 1e-6) {
            const half = angle * 0.5;
            const s = Math.sin(half) / wNorm;
            dq = [Math.cos(half), cx * s, cy * s, cz * s];
          } else {
            dq = normalizeQuat([1, 0.5 * cx * dt, 0.5 * cy * dt, 0.5 * cz * dt]);
          }
          qIS = normalizeQuat(quatMul(qIS, dq));

          // Inertial-frame gravity LPF with linear-acceleration magnitude gating
          if (hasA && init) {
            const aMag = Math.hypot(axMs2, ayMs2, azMs2);
            if (aMag > 1e-3) {
              const aI = quatRotateVec(qIS, [axMs2, ayMs2, azMs2]);
              const effTau = Math.abs(aMag - 9.81) > 3.5 ? tauAcc * 3.0 : tauAcc;
              const alpha = 1 - Math.exp(-dt / effTau);
              aLpI[0] += alpha * (aI[0] - aLpI[0]);
              aLpI[1] += alpha * (aI[1] - aLpI[1]);
              aLpI[2] += alpha * (aI[2] - aLpI[2]);
              applyInclinationCorr();
            }
          }

          const qSE = normalizeQuat(quatMul(qEI, qIS));
          const gDownRaw = quatRotateVec(quatConj(qSE), [0, 0, -1]);
          const gn = Math.hypot(gDownRaw[0], gDownRaw[1], gDownRaw[2]);
          const gDown = gn > 1e-5 ? [gDownRaw[0] / gn, gDownRaw[1] / gn, gDownRaw[2] / gn] : [0, -1, 0];
          return {
            q: qSE,
            gDown,
            omegaCorrDeg: [cx * RAD_TO_DEG, cy * RAD_TO_DEG, cz * RAD_TO_DEG],
          };
        },
      };
    }

    // Hybrid gravity-aligned steering extraction (GRAVITY_HYBRID | GRAVITY_WHEEL | FREE_AXIS_3D)
    // gDown points DOWN in screen frame ([0, -1, 0] upright portrait); steering right = positive CW deg.
    function extractHybridSteeringDeg(state, gDown, omegaCorrDeg, qCurr, qRef, theta0Deg, dtSec, mode = 'GRAVITY_HYBRID', tauAnchorSec = 1.2) {
      const dt = clamp(Number.isFinite(dtSec) ? dtSec : 1 / 60, 0.001, 0.05);
      const twistDeg = qRef && qCurr ? extractZTwistDeg(qRef, qCurr) : 0;
      if (mode === 'FREE_AXIS_3D') {
        const next = state.init ? state.angleDeg + wrapDeg180(twistDeg - state.angleDeg) : twistDeg;
        state.angleDeg = clamp(next, -180, 180);
        state.init = true;
        return state.angleDeg;
      }

      const gx = gDown && Number.isFinite(gDown[0]) ? gDown[0] : 0;
      const gy = gDown && Number.isFinite(gDown[1]) ? gDown[1] : -1;
      const gXY = Math.hypot(gx, gy);
      const wFlat = smoothstep(0.174, 0.423, gXY); // 10° -> 25° from horizontal
      const gravDeg = gXY > 1e-3 ? wrapDeg180(Math.atan2(gx, -gy) * RAD_TO_DEG - (theta0Deg || 0)) : (state.angleDeg || 0);

      if (mode === 'GRAVITY_WHEEL') {
        const blended = wrapDeg180(twistDeg + wFlat * wrapDeg180(gravDeg - twistDeg));
        const next = state.init ? state.angleDeg + wrapDeg180(blended - state.angleDeg) : blended;
        state.angleDeg = clamp(next, -180, 180);
        state.init = true;
        return state.angleDeg;
      }

      // Default: GRAVITY_HYBRID — instant -omega_z integration with flatness- & pitch-rate-gated gravity anchor
      const ox = omegaCorrDeg && Number.isFinite(omegaCorrDeg[0]) ? omegaCorrDeg[0] : 0;
      const oz = omegaCorrDeg && Number.isFinite(omegaCorrDeg[2]) ? omegaCorrDeg[2] : 0;
      const wPitch = 1 - smoothstep(6, 20, Math.abs(ox));
      if (!state.init) {
        state.angleDeg = wFlat * gravDeg + (1 - wFlat) * twistDeg;
        state.init = true;
      } else {
        let theta = state.angleDeg + (-oz) * dt;
        if (Number.isFinite(tauAnchorSec) && tauAnchorSec > 0.01) {
          const alphaG = wFlat * wPitch * (1 - Math.exp(-dt / tauAnchorSec));
          theta += alphaG * wrapDeg180(gravDeg - theta);
        }
        state.angleDeg = clamp(theta, -180, 180);
      }
      return state.angleDeg;
    }

    // 1st-order gyro-velocity-driven One-Euro filter with counter-steer / return-to-center asymmetry
    function createGyroOneEuro1D(opts = {}) {
      let minCutoff = Number.isFinite(opts.minCutoff) ? opts.minCutoff : 1.8;
      let beta = Number.isFinite(opts.beta) ? opts.beta : 0.12;
      let maxCutoff = Number.isFinite(opts.maxCutoff) ? opts.maxCutoff : 38.0;
      let tremorGate = Number.isFinite(opts.tremorGate) ? opts.tremorGate : 2.0;
      let rtcBoost = Number.isFinite(opts.rtcBoost) ? opts.rtcBoost : 1.8;
      let yPrev = 0;
      let init = false;

      return {
        configure(p = {}) {
          if (Number.isFinite(p.minCutoff)) minCutoff = Math.max(0.2, p.minCutoff);
          if (Number.isFinite(p.beta)) beta = Math.max(0, p.beta);
          if (Number.isFinite(p.maxCutoff)) maxCutoff = Math.max(minCutoff, p.maxCutoff);
          if (Number.isFinite(p.tremorGate)) tremorGate = Math.max(0, p.tremorGate);
          if (Number.isFinite(p.rtcBoost)) rtcBoost = clamp(p.rtcBoost, 1.0, 3.0);
        },
        reset(val = 0) {
          yPrev = Number.isFinite(val) ? val : 0;
          init = false;
        },
        filter(x, omegaSteerDegPerSec, dtSec) {
          if (!Number.isFinite(x)) return yPrev;
          if (!init) {
            yPrev = x;
            init = true;
            return x;
          }
          const dt = clamp(Number.isFinite(dtSec) ? dtSec : 1 / 60, 0.001, 0.05);
          const omega = Number.isFinite(omegaSteerDegPerSec) ? omegaSteerDegPerSec : (x - yPrev) / dt;
          const omegaGate = Math.max(0, Math.abs(omega) - tremorGate);
          const isCounterSteer = (yPrev * omega < 0) && (Math.abs(omega) > 8.0);
          const gAsym = isCounterSteer ? rtcBoost : 1.0;
          const fc = clamp((minCutoff + beta * omegaGate) * gAsym, minCutoff, maxCutoff);
          const tau = 1 / (2 * Math.PI * fc);
          const a = 1 / (1 + tau / dt);
          yPrev = a * x + (1 - a) * yPrev;
          return yPrev;
        },
      };
    }

    // Step-free deadzone + power/S-curve + optional opt-in anti-deadzone (DEFAULT 0.0 for analog XInput/DSU/BT!)
    function applySteeringCurveWeb(angleDeg, maxAngleDeg = 42, deadzoneDeg = 0.6, exponent = 1.25, antiDeadzone = 0.0, blendWidth = 0.12, sCurve = 0.0, invertSteer = false) {
      if (!Number.isFinite(angleDeg)) return 0;
      const maxA = Math.max(5, maxAngleDeg);
      const signedDeg = invertSteer ? -angleDeg : angleDeg;
      const v = clamp(signedDeg / maxA, -1, 1);
      const mag = Math.abs(v);
      const dz = clamp(deadzoneDeg / maxA, 0, 0.5);
      if (mag <= dz) return 0;
      const u = clamp((mag - dz) / (1 - dz), 0, 1);
      const powPart = Math.pow(u, clamp(exponent, 0.5, 3.0));
      const sMix = clamp(Number.isFinite(sCurve) ? sCurve : 0, 0, 0.6);
      const hermite = u * u * (3 - 2 * u);
      const curved = (1 - sMix) * powPart + sMix * hermite;
      const anti = clamp(Number.isFinite(antiDeadzone) ? antiDeadzone : 0, 0, 0.45);
      let shaped = curved;
      if (anti > 0) {
        const bw = clamp(Number.isFinite(blendWidth) ? blendWidth : 0.12, 0.12, 0.25);
        const lifted = anti + (1 - anti) * curved;
        shaped = u < bw ? (smoothstep(0, bw, u) * lifted) : lifted;
      }
      const out = Math.sign(v) * clamp(shaped, 0, 1);
      return out === 0 ? 0 : +out.toFixed(4);
    }

    // Converts angular velocity (deg/s) -> Right Stick [-1, 1] with real inner deadzone & default antiDeadzone=0.0
    function gyroRateToRightStick(yawDegPerSec, pitchDegPerSec, maxTurnRate = 90, deadzoneDegPerSec = 2.0, antiDeadzone = 0.0, maxOutput = 0.98) {
      if (!Number.isFinite(yawDegPerSec) || !Number.isFinite(pitchDegPerSec)) return [0, 0];
      const mag = Math.hypot(yawDegPerSec, pitchDegPerSec);
      const dz = Math.max(0, Number.isFinite(deadzoneDegPerSec) ? deadzoneDegPerSec : 2.0);
      if (mag <= dz || mag <= 1e-4) return [0, 0];
      const denom = Math.max(10, Math.max(15, maxTurnRate) - dz);
      const u = clamp((mag - dz) / denom, 0, 1);
      const anti = clamp(Number.isFinite(antiDeadzone) ? antiDeadzone : 0, 0, 0.45);
      const cap = clamp(Number.isFinite(maxOutput) ? maxOutput : 0.98, 0.5, 1.0);
      const outMag = anti > 0 ? clamp(anti * smoothstep(0, 0.12, u) + u * (cap - anti * smoothstep(0, 0.12, u)), 0, cap) : clamp(u * cap, 0, cap);
      return [(yawDegPerSec / mag) * outMag, (pitchDegPerSec / mag) * outMag];
    }

    // Heisenberg Click-Freeze (80 ms) + 150 ms ring buffer + pre-tap velocity-drop rollback
    function createClickStabilizer(opts = {}) {
      const bufferMs = opts.bufferMs || 150;
      const freezeMs = opts.freezeMs || 80;
      const lookbackMs = opts.lookbackMs || 80;
      const dragBreakoutDeg = opts.dragBreakoutDeg || 25;
      const ring = [];
      let freezeUntilMs = 0;

      function prune(nowMs) {
        const cutoff = nowMs - bufferMs;
        while (ring.length > 0 && ring[0].ts < cutoff) ring.shift();
      }

      return {
        reset() {
          ring.length = 0;
          freezeUntilMs = 0;
        },
        isFrozen(nowMs) {
          return nowMs < freezeUntilMs;
        },
        record(tsMs, dx, dy, speedDegPerSec) {
          prune(tsMs);
          if (tsMs < freezeUntilMs) {
            if (speedDegPerSec > dragBreakoutDeg) {
              freezeUntilMs = 0;
            } else {
              return { dx: 0, dy: 0, frozen: true };
            }
          }
          ring.push({ ts: tsMs, dx, dy, speed: speedDegPerSec });
          return { dx, dy, frozen: false };
        },
        onClickDown(nowMs) {
          prune(nowMs);
          const startTs = nowMs - lookbackMs;
          let minIdx = -1;
          let minSpeed = Infinity;
          for (let i = 0; i < ring.length; i++) {
            if (ring[i].ts < startTs) continue;
            if (ring[i].speed <= minSpeed) {
              minSpeed = ring[i].speed;
              minIdx = i;
            }
          }
          let compDx = 0;
          let compDy = 0;
          if (minIdx >= 0 && minIdx < ring.length - 1) {
            let peakAfter = 0;
            for (let i = minIdx + 1; i < ring.length; i++) {
              if (ring[i].speed > peakAfter) peakAfter = ring[i].speed;
            }
            if (peakAfter > minSpeed * 1.8 && peakAfter > minSpeed + 2.0) {
              for (let i = minIdx + 1; i < ring.length; i++) {
                compDx -= ring[i].dx;
                compDy -= ring[i].dy;
              }
              ring.length = minIdx + 1;
            }
          }
          freezeUntilMs = nowMs + freezeMs;
          return { compDx, compDy };
        },
      };
    }

    return {
      RAD_TO_DEG,
      DEG_TO_RAD,
      TILT_PRESETS,
      wrapDeg180,
      normalizeQuat,
      normalizeIntervalMs,
      computeSampleDtSec,
      remapToScreen,
      eulerToScreenQuat,
      sensorQuatToScreenQuat,
      quatToDeviceUp,
      extractZTwistDeg,
      projectGyroSpace,
      createBiasCalibrator3Axis,
      createAutoBiasTracker3Axis,
      createIsotropicSpeedFilter2D,
      createTieredSmoothing2D,
      createButterworth2D,
      createHampelFilter1D,
      createBiquadNotch1D,
      createVqf6D,
      extractHybridSteeringDeg,
      createGyroOneEuro1D,
      smoothstep,
      applyTightening,
      applySigmoidAccel,
      applySteeringCurveWeb,
      gyroRateToRightStick,
      createClickStabilizer,
    };
  })();

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = FlipPadGyroDsp;
  }
  if (typeof document === 'undefined' || typeof window === 'undefined') return;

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
    hostPins: 'flippad_web_host_pins_v1',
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
      hex = `${Date.now().toString(16)}00000000`;
    }
    const id = `web-${hex}`;
    try { localStorage.setItem(STORAGE.deviceId, id); } catch {}
    return id;
  }

  let memoryAuthToken = '';
  let memoryAuthHostId = '';
  let memoryHostPins = {};

  function loadHostPins() {
    try {
      const raw = localStorage.getItem(STORAGE.hostPins);
      if (raw) {
        const parsed = JSON.parse(raw);
        if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
          const clean = {};
          for (const [k, v] of Object.entries(parsed)) {
            if (typeof k === 'string' && k.trim() && typeof v === 'string' && v.trim()) {
              clean[k.trim()] = v.trim().toUpperCase();
            }
          }
          memoryHostPins = clean;
          return clean;
        }
      }
    } catch {}
    return memoryHostPins;
  }
  loadHostPins();

  function getPinnedHostFp(hostId) {
    const id = String(hostId || '').trim();
    if (!id) return '';
    const pins = loadHostPins();
    return pins[id] || '';
  }

  function pinHostFp(hostId, fp) {
    const id = String(hostId || '').trim();
    const cleanFp = String(fp || '').trim().toUpperCase();
    if (!id || !cleanFp) return;
    const pins = Object.assign({}, loadHostPins());
    pins[id] = cleanFp;
    memoryHostPins = pins;
    try { localStorage.setItem(STORAGE.hostPins, JSON.stringify(pins)); } catch {}
  }

  function getSavedAuthToken(targetHostId) {
    let tok = memoryAuthToken;
    let host = memoryAuthHostId;
    try {
      const storedTok = localStorage.getItem(STORAGE.authToken) || '';
      const storedHost = localStorage.getItem(STORAGE.authHostId) || '';
      if (storedTok) {
        tok = storedTok;
        host = storedHost.trim();
      }
    } catch {}
    if (!tok) return '';
    const expectedHost = String(targetHostId || (activeHostInfo && activeHostInfo.hostId) || '').trim();
    if (!host || (expectedHost && host !== expectedHost)) {
      if (host && expectedHost && host !== expectedHost) clearAuthToken();
      return '';
    }
    return tok;
  }

  function saveAuthToken(hostId, token) {
    const cleanHost = typeof hostId === 'string' ? hostId.trim() : '';
    if (!token || !cleanHost) return;
    memoryAuthToken = token;
    memoryAuthHostId = cleanHost;
    try {
      localStorage.setItem(STORAGE.authToken, token);
      localStorage.setItem(STORAGE.authHostId, cleanHost);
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
    const rawHash = location.hash || '';
    if (!rawHash || !rawHash.includes('pair=')) return;
    try {
      const m = /(?:^#|&)pair=([^&]+)/.exec(rawHash);
      if (m && m[1]) {
        try {
          pendingPairTicket = decodeURIComponent(m[1]).trim();
        } catch {
          pendingPairTicket = '';
        }
      }
    } finally {
      try { history.replaceState(null, '', location.pathname + location.search); } catch {}
    }
  }
  consumeHashPairTicket();

  const webDeviceId = getOrCreateDeviceId();

  const $ = (id) => document.getElementById(id);

  function safeSetPointerCapture(target, pointerId) {
    if (!target || typeof target.setPointerCapture !== 'function') return;
    try { target.setPointerCapture(pointerId); } catch {}
  }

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
    try {
      storage.setItem(key, JSON.stringify(val));
      return true;
    } catch {
      return false;
    }
  }

  // ===== Settings & Feedback =====
  const defaultSettings = {
    settingsVersion: 3,
    sens: 1.6,
    scrollSens: 1.0,
    haptics: true,
    sound: 'off',
    gyroSpace: 'player',
    gyroFilter: 'iso',
    gyroVScale: 0.89,
    gyroAccel: 1.0,
    gyroTighten: 1.5,
    gyroGravSign: 'auto',
    gpGyroMode: 'off',
    tiltPreset: 'gt',
    tiltPlane: 'GRAVITY_HYBRID',
    tiltInvert: false,
    tiltResp: 1.0,
    tiltRtcBoost: 1.8,
    tiltDeadzone: 0.6,
    tiltCurveExp: 1.25,
    tiltAntiDeadzone: 0.0,
  };
  const storedRawSettings = loadJson(localStorage, STORAGE.settings, {});
  const settings = Object.assign({}, defaultSettings, storedRawSettings);
  // Migrate stale pre-v3 settings (e.g. old 26% anti-deadzone default) safely to analog 0% default
  if ((storedRawSettings.settingsVersion || 0) < 3) {
    if (!Number.isFinite(storedRawSettings.tiltAntiDeadzone) || Math.abs(storedRawSettings.tiltAntiDeadzone - 0.26) < 0.005) {
      settings.tiltAntiDeadzone = 0.0;
    }
    if (!['sim', 'gt', 'f1', 'arcade', 'drift', 'truck', 'bed'].includes(settings.tiltPreset)) {
      settings.tiltPreset = 'gt';
    }
    settings.settingsVersion = 3;
    saveJson(localStorage, STORAGE.settings, settings);
  }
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

  // ===== WebCrypto P-256 ECDH + ECDSA-SHA256 + HKDF-SHA256 + AES-256-GCM (HTTPS/localhost) =====
  // Matches windows-companion-rs/src/crypto.rs byte-for-byte in Secure Contexts.
  // On plain HTTP LAN (where browsers omit crypto.subtle), falls back gracefully.
  const webCryptoAvailable = Boolean(window.crypto && window.crypto.subtle);
  const WC_HKDF_SALT = new TextEncoder().encode('flippad-v2-salt');
  const WC_HKDF_INFO = new TextEncoder().encode('flippad-v2-aes256gcm');
  const WC_TRANSCRIPT_PREFIX = 'flippad-ecdh-v1';
  let webCryptoSession = null; // { keyPair, clientPubB64, aesKey, established, txSeq, rxHighWater, rxWindowMask, txChain, rxChain }
  let webCryptoInitPromise = null;

  function wcBytesToB64(bytes) {
    let bin = '';
    for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }
  function wcB64ToBytes(b64) {
    const bin = atob(String(b64 || '').trim());
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }
  function wcDerSigToP1363(der) {
    if (!der || der.length < 8 || der[0] !== 0x30) return null;
    let pos = 1;
    let seqLen = der[pos++];
    if (seqLen & 0x80) {
      const n = seqLen & 0x7f;
      if (n !== 1 || pos >= der.length) return null;
      seqLen = der[pos++];
    }
    if (pos + seqLen > der.length || der[pos++] !== 0x02) return null;
    const rLen = der[pos++];
    if (pos + rLen > der.length) return null;
    let r = der.slice(pos, pos + rLen);
    pos += rLen;
    if (pos >= der.length || der[pos++] !== 0x02) return null;
    const sLen = der[pos++];
    if (pos + sLen > der.length) return null;
    let s = der.slice(pos, pos + sLen);
    while (r.length > 32 && r[0] === 0) r = r.slice(1);
    while (s.length > 32 && s[0] === 0) s = s.slice(1);
    if (r.length > 32 || s.length > 32) return null;
    const out = new Uint8Array(64);
    out.set(r, 32 - r.length);
    out.set(s, 64 - s.length);
    return out;
  }
  async function wcFormatFingerprint(spkiBytes) {
    const digest = new Uint8Array(await window.crypto.subtle.digest('SHA-256', spkiBytes));
    return Array.from(digest.slice(0, 8)).map((b) => b.toString(16).toUpperCase().padStart(2, '0')).join(':');
  }
  const WC_REPLAY_BITS = 128;
  const WC_REPLAY_MASK = (1n << 128n) - 1n;
  function wcCheckReplay(sess, seq) {
    if (!Number.isInteger(seq) || seq <= 0 || seq > 0xffffffff) return false;
    if (seq <= sess.rxHighWater) {
      const delta = sess.rxHighWater - seq;
      if (delta >= WC_REPLAY_BITS) return false;
      if ((sess.rxWindowMask & (1n << BigInt(delta))) !== 0n) return false;
    }
    return true;
  }
  function wcCommitReplay(sess, seq) {
    if (seq > sess.rxHighWater) {
      const shift = seq - sess.rxHighWater;
      sess.rxWindowMask = shift >= WC_REPLAY_BITS ? 1n : (((sess.rxWindowMask << BigInt(shift)) | 1n) & WC_REPLAY_MASK);
      sess.rxHighWater = seq;
    } else {
      const delta = sess.rxHighWater - seq;
      sess.rxWindowMask |= (1n << BigInt(delta));
    }
  }
  async function initWebCryptoSession() {
    if (!webCryptoAvailable) return null;
    const keyPair = await window.crypto.subtle.generateKey(
      { name: 'ECDH', namedCurve: 'P-256' },
      false,
      ['deriveBits'],
    );
    const spki = new Uint8Array(await window.crypto.subtle.exportKey('spki', keyPair.publicKey));
    return {
      keyPair,
      clientPubB64: wcBytesToB64(spki),
      aesKey: null,
      established: false,
      hostId: '',
      derivedFp: '',
      encFailCount: 0,
      txSeq: 0,
      rxHighWater: 0,
      rxWindowMask: 0n,
      txChain: Promise.resolve(),
      rxChain: Promise.resolve(),
    };
  }
  async function establishWebCryptoSession(sess, ecdhMsg) {
    if (!sess || !ecdhMsg || !ecdhMsg.pubKey || !ecdhMsg.idPubKey || !ecdhMsg.ecdhSig) {
      return { ok: false, reason: 'missing_fields' };
    }
    const idPubBytes = wcB64ToBytes(ecdhMsg.idPubKey);
    const derivedFp = (await wcFormatFingerprint(idPubBytes)).toUpperCase();
    const hostId = String(ecdhMsg.hostId || (activeHostInfo && activeHostInfo.hostId) || '').trim();
    if (!hostId) return { ok: false, reason: 'missing_host_id' };
    if (ecdhMsg.fp && String(ecdhMsg.fp).trim().toUpperCase() !== derivedFp) {
      return { ok: false, reason: 'fp_mismatch' };
    }
    const pinnedFp = getPinnedHostFp(hostId);
    const infoFp = String((activeHostInfo && (activeHostInfo.fp || activeHostInfo.fingerprint)) || '').trim().toUpperCase();
    if (pinnedFp && derivedFp !== pinnedFp) {
      return { ok: false, reason: 'tofu_mismatch', hostId, expected: pinnedFp, got: derivedFp };
    }
    if (!pinnedFp) {
      if (!infoFp) return { ok: false, reason: 'no_trusted_fp' };
      if (derivedFp !== infoFp) return { ok: false, reason: 'info_fp_mismatch', hostId, expected: infoFp, got: derivedFp };
    }
    const verifyKey = await window.crypto.subtle.importKey(
      'spki',
      idPubBytes,
      { name: 'ECDSA', namedCurve: 'P-256' },
      false,
      ['verify'],
    );
    const p1363Sig = wcDerSigToP1363(wcB64ToBytes(ecdhMsg.ecdhSig));
    if (!p1363Sig) return { ok: false, reason: 'bad_sig_format' };
    const transcript = `${WC_TRANSCRIPT_PREFIX}|${hostId}|${derivedFp}|${sess.clientPubB64}|${String(ecdhMsg.pubKey).trim()}`;
    const sigOk = await window.crypto.subtle.verify(
      { name: 'ECDSA', hash: 'SHA-256' },
      verifyKey,
      p1363Sig,
      new TextEncoder().encode(transcript),
    );
    if (!sigOk) return { ok: false, reason: 'bad_sig' };
    const serverPubKey = await window.crypto.subtle.importKey(
      'spki',
      wcB64ToBytes(ecdhMsg.pubKey),
      { name: 'ECDH', namedCurve: 'P-256' },
      false,
      [],
    );
    const sharedBits = await window.crypto.subtle.deriveBits(
      { name: 'ECDH', public: serverPubKey },
      sess.keyPair.privateKey,
      256,
    );
    const hkdfKey = await window.crypto.subtle.importKey('raw', sharedBits, 'HKDF', false, ['deriveKey']);
    const aesKey = await window.crypto.subtle.deriveKey(
      { name: 'HKDF', hash: 'SHA-256', salt: WC_HKDF_SALT, info: WC_HKDF_INFO },
      hkdfKey,
      { name: 'AES-GCM', length: 256 },
      false,
      ['encrypt', 'decrypt'],
    );
    sess.aesKey = aesKey;
    sess.hostId = hostId;
    sess.derivedFp = derivedFp;
    sess.txSeq = 0;
    sess.rxHighWater = 0;
    sess.rxWindowMask = 0n;
    sess.encFailCount = 0;
    sess.established = true;
    return { ok: true, hostId, derivedFp };
  }
  async function wcDecryptEnvelope(sess, env) {
    if (!sess || !sess.established || !sess.aesKey || env.t !== 'enc') {
      throw new Error('enc_session_inactive');
    }
    const seq = Number(env.seq);
    if (!wcCheckReplay(sess, seq)) {
      throw new Error(`replay_or_bad_seq_${seq}`);
    }
    if (typeof env.iv !== 'string' || typeof env.ct !== 'string' || typeof env.tag !== 'string') {
      throw new Error('malformed_enc_fields');
    }
    const iv = wcB64ToBytes(env.iv);
    const ct = wcB64ToBytes(env.ct);
    const tag = wcB64ToBytes(env.tag);
    if (iv.length !== 12 || tag.length !== 16) {
      throw new Error('bad_enc_lengths');
    }
    const combined = new Uint8Array(ct.length + tag.length);
    combined.set(ct, 0);
    combined.set(tag, ct.length);
    const aad = new Uint8Array(4);
    new DataView(aad.buffer).setUint32(0, seq, false);
    const plain = await window.crypto.subtle.decrypt(
      { name: 'AES-GCM', iv, additionalData: aad, tagLength: 128 },
      sess.aesKey,
      combined,
    );
    wcCommitReplay(sess, seq);
    return JSON.parse(new TextDecoder().decode(plain));
  }

  function send(obj) {
    if (!ws || ws.readyState !== WebSocket.OPEN) return false;
    try {
      const targetWs = ws;
      const sess = webCryptoSession;
      if (sess && sess.established && obj && obj.t !== 'enc') {
        const seq = sess.txSeq + 1;
        if (seq > 0xffffffff) return false;
        sess.txSeq = seq;
        const plainBytes = new TextEncoder().encode(JSON.stringify(obj));
        const shouldCount = obj.t !== 'ping' && obj.t !== 'telemetry';
        sess.txChain = sess.txChain.then(async () => {
          if (ws !== targetWs || !targetWs || targetWs.readyState !== WebSocket.OPEN || !sess.established) return;
          const iv = window.crypto.getRandomValues(new Uint8Array(12));
          const aad = new Uint8Array(4);
          new DataView(aad.buffer).setUint32(0, seq, false);
          const outBuf = new Uint8Array(await window.crypto.subtle.encrypt(
            { name: 'AES-GCM', iv, additionalData: aad, tagLength: 128 },
            sess.aesKey,
            plainBytes,
          ));
          const ct = outBuf.slice(0, outBuf.length - 16);
          const tag = outBuf.slice(outBuf.length - 16);
          if (ws !== targetWs || !targetWs || targetWs.readyState !== WebSocket.OPEN) return;
          targetWs.send(JSON.stringify({
            t: 'enc',
            seq,
            iv: wcBytesToB64(iv),
            ct: wcBytesToB64(ct),
            tag: wcBytesToB64(tag),
          }));
          if (shouldCount) {
            eventCount += 1;
            const ev = $('infoEvents');
            if (ev) ev.textContent = String(eventCount);
          }
        }).catch((err) => {
          logDiag('CRYPTO', `TX encrypt failed: ${(err && err.message) || err}`);
        });
        return true;
      }
      if (webCryptoAvailable && obj && obj.t !== 'hello') {
        return false;
      }
      targetWs.send(JSON.stringify(obj));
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

  // Coalesce high-frequency WS mouse deltas (~8 ms / rAF) while sending button transitions immediately
  let pendingMouseDx = 0;
  let pendingMouseDy = 0;
  let pendingMouseWheel = 0;
  let pendingMousePan = 0;
  let mouseFlushTimer = null;
  let mouseFlushRaf = null;

  function clearMouseFlushSched() {
    if (mouseFlushTimer !== null) { clearTimeout(mouseFlushTimer); mouseFlushTimer = null; }
    if (mouseFlushRaf !== null && typeof cancelAnimationFrame === 'function') {
      cancelAnimationFrame(mouseFlushRaf);
      mouseFlushRaf = null;
    }
  }

  function flushMouseNow(btnOverride) {
    clearMouseFlushSched();
    const dx = pendingMouseDx;
    const dy = pendingMouseDy;
    const wheel = pendingMouseWheel;
    const pan = pendingMousePan;
    pendingMouseDx = 0;
    pendingMouseDy = 0;
    pendingMouseWheel = 0;
    pendingMousePan = 0;
    const btn = btnOverride !== undefined ? btnOverride : mouseButtons;
    if (dx || dy || wheel || pan || btnOverride !== undefined) {
      send({ t: 'mouse', dx, dy, wheel, pan, btn });
    }
  }

  function queueMouseDelta(dx, dy, wheel = 0, pan = 0) {
    if (!dx && !dy && !wheel && !pan) return;
    pendingMouseDx += dx;
    pendingMouseDy += dy;
    pendingMouseWheel += wheel;
    pendingMousePan += pan;
    if (mouseFlushTimer !== null || mouseFlushRaf !== null) return;
    if (typeof requestAnimationFrame === 'function') {
      mouseFlushRaf = requestAnimationFrame(() => {
        mouseFlushRaf = null;
        if (mouseFlushTimer !== null) { clearTimeout(mouseFlushTimer); mouseFlushTimer = null; }
        flushMouseNow();
      });
    }
    mouseFlushTimer = setTimeout(() => {
      mouseFlushTimer = null;
      if (mouseFlushRaf !== null && typeof cancelAnimationFrame === 'function') {
        cancelAnimationFrame(mouseFlushRaf);
        mouseFlushRaf = null;
      }
      flushMouseNow();
    }, 8);
  }

  function sendMouseButtonImmediate(bitMask, compDx = 0, compDy = 0) {
    pendingMouseDx += Math.trunc(compDx);
    pendingMouseDy += Math.trunc(compDy);
    flushMouseNow(bitMask);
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
    if (reason === 'ticket_invalid') return 'HTTPS pairing link expired. Pair again or use the HTTP page.';
    return 'Pairing request was denied on the PC.';
  }

  let pendingPhase2Auth = null;
  function buildAuthPayload(pinOverride, explicitPinSubmit, targetHostId) {
    if (explicitPinSubmit) suppressReconnect = false;
    const inputPin = ($('pinInput')?.value || '').trim();
    const pin = (pinOverride !== undefined ? String(pinOverride) : (explicitPinSubmit ? inputPin : '')).trim();
    if (explicitPinSubmit) {
      try { sessionStorage.setItem(STORAGE.pin, pin); } catch {}
      if ($('pinInput')) $('pinInput').value = pin;
      if ($('quickPinInput')) $('quickPinInput').value = pin;
    }
    const payload = {
      t: 'hello',
      proto: 1,
      name: 'FlipPad Web',
      deviceId: webDeviceId,
    };
    const tok = getSavedAuthToken(targetHostId);
    const useTicket = Boolean(pendingPairTicket) && !explicitPinSubmit;
    lastHelloUsedTicket = useTicket;
    lastHelloSentAuthToken = false;
    lastHelloUsedPin = false;

    if (useTicket) {
      payload.pairTicket = pendingPairTicket;
      pendingPairTicket = '';
    } else if (tok && !explicitPinSubmit) {
      payload.authToken = tok;
      payload.rotateToken = true;
      lastHelloSentAuthToken = true;
    } else if (pin) {
      payload.pin = pin;
      lastHelloUsedPin = true;
    }
    return payload;
  }

  function sendHello(pinOverride, explicitPinSubmit) {
    clearAlert();
    if (webCryptoAvailable) {
      if (webCryptoSession && webCryptoSession.established) {
        const payload = buildAuthPayload(pinOverride, explicitPinSubmit, webCryptoSession.hostId);
        payload.clientPubKey = webCryptoSession.clientPubB64;
        send(payload);
        return;
      }
      if (!webCryptoSession || !webCryptoSession.clientPubB64) {
        logDiag('CRYPTO', 'WebCrypto session unavailable — refusing plaintext hello');
        return;
      }
      pendingPhase2Auth = { pinOverride, explicitPinSubmit: Boolean(explicitPinSubmit) };
      // Contract #2 Phase 1: strictly credential-free plaintext hello with ephemeral pubKey only
      send({
        t: 'hello',
        proto: 1,
        name: 'FlipPad Web',
        pubKey: webCryptoSession.clientPubB64,
      });
      return;
    }
    const payload = buildAuthPayload(pinOverride, explicitPinSubmit, '');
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
    webCryptoSession = null;
    webCryptoInitPromise = webCryptoAvailable
      ? initWebCryptoSession().catch((err) => {
          logDiag('CRYPTO', `WebCrypto init skipped: ${(err && err.message) || err}`);
          return null;
        })
      : Promise.resolve(null);
    lastPongAt = Date.now();
    setStatus('warn', 'WAIT');
    clearPending();
    if ($('pairStatus')) $('pairStatus').textContent = 'Connecting to PC…';
    logDiag('WS', `Connecting ${proto}//${location.host}/ws`);

    myWs.onopen = async () => {
      if (ws !== myWs) return;
      webCryptoSession = await webCryptoInitPromise;
      if (ws !== myWs || myWs.readyState !== WebSocket.OPEN) return;
      if (webCryptoAvailable && (!webCryptoSession || !webCryptoSession.clientPubB64)) {
        suppressReconnect = true;
        setStatus('err', 'SEC');
        showAlert('Browser WebCrypto failed to initialize — refusing insecure connection.');
        myWs.close();
        return;
      }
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
        if (webCryptoAvailable && (!webCryptoSession || !webCryptoSession.established)) return;
        send({ t: 'ping', ts: Date.now() });
        if (authenticated) send({ t: 'telemetry' });
      }, 2500);
    };

    const handleServerMessage = (msg, fromEncrypted) => {
      if (!msg || typeof msg !== 'object') return;
      if (msg.t === 'ecdh_ready') {
        if (fromEncrypted || !webCryptoSession || webCryptoSession.established) return;
        establishWebCryptoSession(webCryptoSession, msg)
          .then((res) => {
            if (ws !== myWs || myWs.readyState !== WebSocket.OPEN) return;
            if (!res || !res.ok) {
              logDiag('CRYPTO', `ECDH handshake rejected (${res && res.reason || 'unknown'})`);
              suppressReconnect = true;
              setStatus('err', 'MITM');
              if (res && res.reason === 'tofu_mismatch') {
                showAlert(`Host identity key changed (${res.got}). Refusing connection for security.`);
              } else {
                showAlert('Host ECDH signature verification failed.');
              }
              myWs.close();
              return;
            }
            const opts = pendingPhase2Auth || { pinOverride: undefined, explicitPinSubmit: false };
            pendingPhase2Auth = null;
            const phase2 = buildAuthPayload(opts.pinOverride, opts.explicitPinSubmit, res.hostId);
            phase2.clientPubKey = webCryptoSession.clientPubB64;
            send(phase2);
          })
          .catch((err) => {
            if (ws !== myWs) return;
            logDiag('CRYPTO', `ECDH establish error: ${(err && err.message) || err}`);
            suppressReconnect = true;
            setStatus('err', 'SEC');
            showAlert('WebCrypto ECDH handshake failed.');
            myWs.close();
          });
        return;
      }
      if (webCryptoAvailable && !fromEncrypted) {
        logDiag('CRYPTO', `Rejected unencrypted '${msg.t}' frame`);
        return;
      }
      if (msg.t === 'welcome') {
        if (ws !== myWs) return;
        const encrypted = Boolean(fromEncrypted && webCryptoSession && webCryptoSession.established);
        authenticated = Boolean(msg.pinOk);
        suppressReconnect = false;
        clearPending();
        if (msg.pinOk) {
          reconnectAttempts = 0;
          clearSavedPin();
          const hostId = String((encrypted && webCryptoSession.hostId) || msg.hostId || (activeHostInfo && activeHostInfo.hostId) || '').trim();
          if (encrypted && webCryptoSession.derivedFp && hostId) {
            pinHostFp(hostId, webCryptoSession.derivedFp);
          }
          if (msg.authToken && hostId) {
            saveAuthToken(hostId, msg.authToken);
            logDiag('PAIR', encrypted ? 'Saved rotated browser token (P-256 E2E)' : 'Saved persistent browser pairing token');
          }
          clearAlert();
          setStatus('ok', encrypted ? 'E2E' : 'WEB');
          $('authBanner')?.classList.add('hidden');
          const status = `Connected to ${msg.hostName || 'PC'} (v${msg.version || '1.0.14'})${encrypted ? ' • P-256 E2E' : ''}`;
          if ($('pairStatus')) $('pairStatus').textContent = status;
          logDiag('WS', status);
          send({ t: 'telemetry' });
          acquireWakeLock();
        } else {
          if (lastHelloSentAuthToken) {
            clearAuthToken();
            logDiag('PAIR', 'Cleared rejected browser pairing token');
          }
          if (lastHelloUsedTicket) {
            showAlert('HTTPS pairing link expired — enter the 4-digit code shown on your PC.');
          } else if (lastHelloUsedPin) {
            clearSavedPin();
            if ($('pinInput')) $('pinInput').value = '';
            if ($('quickPinInput')) $('quickPinInput').value = '';
            showAlert('Incorrect pairing code. Enter the current 4-digit code shown on your PC.');
          }
          lastHelloSentAuthToken = false;
          lastHelloUsedPin = false;
          lastHelloUsedTicket = false;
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
        if ($('infoPcBat')) $('infoPcBat').textContent = (typeof msg.bat === 'number' && msg.bat >= 0) ? `${msg.bat}%${msg.ac ? ' (AC)' : ''}` : 'Desktop (AC)';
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

    myWs.onmessage = (ev) => {
      if (ws !== myWs) return;
      let msg;
      try { msg = JSON.parse(ev.data); } catch { return; }
      if (!msg || typeof msg !== 'object') return;
      if (msg.t === 'enc') {
        const sess = webCryptoSession;
        if (!sess || !sess.established) {
          logDiag('CRYPTO', 'Received enc envelope with no established session — closing');
          myWs.close();
          return;
        }
        sess.rxChain = sess.rxChain.then(async () => {
          if (ws !== myWs) return;
          try {
            const inner = await wcDecryptEnvelope(sess, msg);
            sess.encFailCount = 0;
            if (inner) handleServerMessage(inner, true);
          } catch (err) {
            sess.encFailCount = (sess.encFailCount || 0) + 1;
            const detail = (err && err.message) || String(err);
            logDiag('CRYPTO', `Decrypt/replay failure #${sess.encFailCount}: ${detail}`);
            if (sess.encFailCount >= 3 || detail.startsWith('replay_')) {
              showAlert('Encrypted session integrity check failed. Reconnecting…');
              myWs.close();
            }
          }
        });
        return;
      }
      if (webCryptoSession && webCryptoSession.established) {
        logDiag('CRYPTO', `Dropped plaintext '${msg.t}' on encrypted session`);
        return;
      }
      handleServerMessage(msg, false);
    };

    myWs.onclose = () => {
      if (ws !== myWs) return;
      webCryptoSession = null;
      pendingPhase2Auth = null;
      authenticated = false;
      cancelRunningMacro();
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
      if ($('infoOs')) $('infoOs').textContent = `${info.os || 'windows'} v${info.version || '1.0.14'}`;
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

  const activePointerResets = new Set();
  let imeSeq = 0;
  let resetPadMatrix = () => {};
  function releaseAllInputs() {
    imeSeq += 1;
    stopLinkCalibration();
    stopGyroAir(true);
    stopTilt(true);
    stopMomentum();
    if (pinchRestoreTimer) { clearTimeout(pinchRestoreTimer); pinchRestoreTimer = null; }
    if (gpTimer) { clearInterval(gpTimer); gpTimer = null; }
    for (const resetFn of Array.from(activePointerResets)) {
      try { resetFn(); } catch {}
    }
    activePointerResets.clear();
    padPointers.clear();
    padPrevPinch = null;
    padDragLock = false;
    padMaxFingers = 0;
    edgePid = null;
    if (touchpad) touchpad.classList.remove('active', 'drag');
    if (scrollStrip) scrollStrip.classList.remove('active');
    if (scrollThumb) scrollThumb.classList.add('hidden');
    if (reticleLayer) reticleLayer.replaceChildren();
    resetPadMatrix();
    document.querySelectorAll('.tp-glow').forEach((g) => { g.style.opacity = '0'; });
    document.querySelectorAll('.steam-trackpad.active').forEach((p) => p.classList.remove('active'));
    activeDpadPointers.clear();
    dpadBtnX = 0; dpadBtnY = 0; padDpadX = 0; padDpadY = 0;
    activePaddleMouse.clear();
    clearMouseFlushSched();
    pendingMouseDx = 0; pendingMouseDy = 0; pendingMouseWheel = 0; pendingMousePan = 0;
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
  const OLED_MODE_TITLES = {
    pad: 'air mouse',
    game: 'gamepad',
    key: 'keyboard',
    deck: 'macro deck',
    link: 'link host',
    settings: 'settings',
  };
  let lastActiveTab = 'pad';
  let oledSwapTimer = null;
  function setOledModeTitle(label) {
    const node = $('oledModeTitle');
    if (!node || node.textContent === label) return;
    if (oledSwapTimer) {
      clearTimeout(oledSwapTimer);
      oledSwapTimer = null;
    }
    if (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches) {
      node.textContent = label;
      node.classList.remove('oled-swap');
      return;
    }
    node.textContent = label;
    node.classList.add('oled-swap');
    oledSwapTimer = setTimeout(() => {
      node.classList.remove('oled-swap');
      oledSwapTimer = null;
    }, 45);
  }
  function syncTouchpadHost(tabName) {
    const tp = $('touchpad');
    const dock = $('keyPadDock');
    const padRow = document.querySelector('#panel-pad .pad-row');
    const strip = $('scrollStrip');
    if (!tp || !dock || !padRow) return;
    if (tabName === 'key') {
      if (tp.parentElement !== dock) dock.appendChild(tp);
    } else if (tp.parentElement !== padRow) {
      padRow.insertBefore(tp, strip || null);
    }
  }
  function syncKeyGyroUi(active) {
    const btn = $('keyGyroToggleBtn');
    const lbl = $('keyGyroLabel');
    if (btn) btn.setAttribute('aria-pressed', active ? 'true' : 'false');
    if (lbl) lbl.textContent = active ? 'GYRO ON' : 'GYRO OFF';
  }
  function switchTab(name) {
    releaseAllInputs();
    if (name !== 'key') document.documentElement.classList.remove('kb-fullscreen');
    if (name !== 'settings') lastActiveTab = name;
    syncTouchpadHost(name);
    document.querySelectorAll('.tab').forEach((t) => {
      const on = t.dataset.tab === name;
      t.classList.toggle('active', on);
      t.setAttribute('aria-selected', on ? 'true' : 'false');
    });
    document.querySelectorAll('.panel').forEach((p) => {
      p.classList.toggle('active', p.id === `panel-${name}`);
    });
    $('settingsBtn')?.setAttribute('aria-pressed', name === 'settings' ? 'true' : 'false');
    const isTiltOn = name === 'game' && typeof tiltActive !== 'undefined' && tiltActive;
    setOledModeTitle(isTiltOn ? 'gt racing' : (OLED_MODE_TITLES[name] || name));
    tick(false);
  }
  document.querySelectorAll('.tab').forEach((t) => t.addEventListener('click', () => switchTab(t.dataset.tab)));
  $('transportPill')?.addEventListener('click', () => switchTab('link'));
  $('brandBadge')?.addEventListener('click', () => switchTab('pad'));

  // ===== OLED Dim & Battery =====
  let oledPrevFocus = null;
  function setAppInert(inert) {
    const root = $('appRoot');
    if (!root) return;
    if ('inert' in root) root.inert = inert;
    if (inert) root.setAttribute('aria-hidden', 'true');
    else root.removeAttribute('aria-hidden');
  }
  function toggleOled(force) {
    const scrim = $('oledScrim');
    const btn = $('oledBtn');
    const active = force !== undefined ? force : scrim.classList.contains('hidden');
    if (active && scrim.classList.contains('hidden')) {
      oledPrevFocus = document.activeElement;
      scrim.classList.remove('hidden');
      btn.setAttribute('aria-pressed', 'true');
      setAppInert(true);
      requestAnimationFrame(() => { try { scrim.focus(); } catch {} });
    } else if (!active && !scrim.classList.contains('hidden')) {
      scrim.classList.add('hidden');
      btn.setAttribute('aria-pressed', 'false');
      if ($('modalBackdrop')?.classList.contains('hidden')) setAppInert(false);
      if (oledPrevFocus && typeof oledPrevFocus.focus === 'function' && document.contains(oledPrevFocus)) {
        try { oledPrevFocus.focus(); } catch {}
      }
      oledPrevFocus = null;
    }
  }
  $('oledBtn')?.addEventListener('click', () => toggleOled());
  $('oledScrim')?.addEventListener('click', () => toggleOled(false));
  $('oledScrim')?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' || e.key === ' ' || e.key === 'Escape') {
      e.preventDefault();
      toggleOled(false);
    }
  });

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

  // ===== Reusable Modal Sheet (with Escape, Focus Trap & Focus Restore) =====
  let modalPrevFocus = null;
  function getModalFocusable() {
    const bd = $('modalBackdrop');
    if (!bd) return [];
    return Array.from(bd.querySelectorAll('button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'))
      .filter((el) => el.offsetParent !== null);
  }
  function openModal(title, bodyBuilder, footButtons) {
    modalPrevFocus = document.activeElement;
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
    setAppInert(true);
    requestAnimationFrame(() => {
      const preferred = $('modalBody')?.querySelector('input:not([disabled]), textarea:not([disabled]), select:not([disabled])');
      if (preferred && preferred.offsetParent !== null) {
        try { preferred.focus(); } catch {}
        return;
      }
      const focusables = getModalFocusable();
      if (focusables.length > 0) {
        try { focusables[0].focus(); } catch {}
      }
    });
  }
  function closeModal() {
    const bd = $('modalBackdrop');
    if (!bd || bd.classList.contains('hidden')) return;
    bd.classList.add('hidden');
    if ($('oledScrim')?.classList.contains('hidden')) setAppInert(false);
    if (modalPrevFocus && typeof modalPrevFocus.focus === 'function' && document.contains(modalPrevFocus)) {
      try { modalPrevFocus.focus(); } catch {}
    }
    modalPrevFocus = null;
  }
  $('modalCloseBtn')?.addEventListener('click', closeModal);
  $('modalBackdrop')?.addEventListener('click', (e) => {
    if (e.target === $('modalBackdrop')) closeModal();
  });
  document.addEventListener('keydown', (e) => {
    const bd = $('modalBackdrop');
    const modalOpen = bd && !bd.classList.contains('hidden');
    if (modalOpen) {
      if (e.key === 'Escape') {
        e.preventDefault();
        closeModal();
      } else if (e.key === 'Tab') {
        const focusables = getModalFocusable();
        if (focusables.length === 0) return;
        const first = focusables[0];
        const last = focusables[focusables.length - 1];
        if (e.shiftKey && document.activeElement === first) {
          e.preventDefault();
          last.focus();
        } else if (!e.shiftKey && document.activeElement === last) {
          e.preventDefault();
          first.focus();
        }
      }
      return;
    }
    if (e.key === 'Escape' && $('panel-settings')?.classList.contains('active')) {
      e.preventDefault();
      switchTab(lastActiveTab || 'pad');
    }
  });

  // ===== Key / Chord Helpers (Matches Android HidCharMap + ActionSequenceParser) =====
  const NAMED_KEYS = {
    esc: 0x29, escape: 0x29, enter: 0x28, return: 0x28, tab: 0x2B,
    backspace: 0x2A, bksp: 0x2A, space: 0x2C, spc: 0x2C, del: 0x4C, delete: 0x4C,
    insert: 0x49, ins: 0x49, home: 0x4A, end: 0x4D, pgup: 0x4B, pageup: 0x4B,
    pgdn: 0x4E, pagedown: 0x4E, right: 0x4F, left: 0x50, down: 0x51, up: 0x52,
    capslock: 0x39, caps: 0x39, scrolllock: 0x47, pause: 0x48, numlock: 0x53, menu: 0x65,
    prtscr: 0x46, printscreen: 0x46, psc: 0x46,
    kp1: 0x59, kp2: 0x5A, kp3: 0x5B, kp4: 0x5C, kp5: 0x5D,
    kp6: 0x5E, kp7: 0x5F, kp8: 0x60, kp9: 0x61, kp0: 0x62,
    '-': 0x2D, '=': 0x2E, '+': 0x2E, '[': 0x2F, ']': 0x30, '\\': 0x31, ';': 0x33, "'": 0x34,
    '`': 0x35, ',': 0x36, '.': 0x37, '/': 0x38,
  };
  for (let i = 0; i < 26; i++) NAMED_KEYS[String.fromCharCode(97 + i)] = 0x04 + i;
  for (let i = 1; i <= 9; i++) NAMED_KEYS[String(i)] = 0x1E + (i - 1);
  NAMED_KEYS['0'] = 0x27;
  for (let i = 1; i <= 12; i++) NAMED_KEYS[`f${i}`] = 0x3A + (i - 1);

  const MOD_NAMES = {
    ctrl: 1, control: 1, lctrl: 1, mod: 1,
    shift: 2, shf: 2, lshift: 2,
    alt: 4, lalt: 4,
    win: 8, super: 8, meta: 8, gui: 8, cmd: 8,
    rctrl: 16, rshift: 32, ralt: 64, rwin: 128,
  };
  const CONSUMER_MAP = {
    MUTE: 226, VOL_MUTE: 226, VOL_DOWN: 234, VOLUME_DOWN: 234, VOLDN: 234,
    VOL_UP: 233, VOLUME_UP: 233, VOLUP: 233, PREV: 182, PREV_TRACK: 182,
    PLAY_PAUSE: 205, PLAYPAUSE: 205, PLAY: 205, NEXT: 181, NEXT_TRACK: 181,
    BRIGHT_DOWN: 112, BRIGHTNESS_DOWN: 112, BRIGHT_UP: 111, BRIGHTNESS_UP: 111,
    CALC: 0x0192, CALCULATOR: 0x0192,
    BROWSER_HOME: 0x0223, HOME_BROWSER: 0x0223,
    SEARCH: 0x0221,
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
        if (runId !== macroRunSeq) return;
        emitHeldKeys();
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

  // Concept A: Phosphor Matrix OLED touch feedback (zero idle CPU, DPR-sharp, reduced-motion aware)
  const padMatrixCanvas = $('padMatrixCanvas');
  const padMatrixCtx = padMatrixCanvas ? padMatrixCanvas.getContext('2d') : null;
  const MATRIX_PITCH = 14;
  const matrixCells = new Map();
  const matrixLastPos = new Map();
  const matrixPulses = [];
  let matrixRafId = 0;
  let matrixLastTs = 0;
  let matrixW = 0;
  let matrixH = 0;
  let matrixDpr = 1;
  const matrixReducedMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)');

  function resizePadMatrix() {
    if (!padMatrixCanvas || !touchpad) return;
    const rect = touchpad.getBoundingClientRect();
    if (rect.width <= 0 || rect.height <= 0) return;
    matrixW = rect.width;
    matrixH = rect.height;
    matrixDpr = Math.min(window.devicePixelRatio || 1, 2);
    padMatrixCanvas.width = Math.round(rect.width * matrixDpr);
    padMatrixCanvas.height = Math.round(rect.height * matrixDpr);
    drawPadMatrix(performance.now(), 0);
  }
  if (typeof ResizeObserver === 'function' && touchpad) {
    new ResizeObserver(resizePadMatrix).observe(touchpad);
  }

  function stampMatrixAt(lx, ly, radiusCells = 2, maxDist = 2.55) {
    const gx = Math.round(lx / MATRIX_PITCH);
    const gy = Math.round(ly / MATRIX_PITCH);
    for (let oy = -radiusCells; oy <= radiusCells; oy++) {
      for (let ox = -radiusCells; ox <= radiusCells; ox++) {
        const d = Math.hypot(ox, oy);
        if (d <= maxDist - 0.2) {
          const key = `${gx + ox},${gy + oy}`;
          const boost = Math.max(0, 1 - d / maxDist);
          const prev = matrixCells.get(key) || 0;
          if (boost > prev) matrixCells.set(key, boost);
        }
      }
    }
  }

  function stampMatrixSegment(from, to) {
    if (!from) {
      stampMatrixAt(to.x, to.y);
      return;
    }
    const dist = Math.hypot(to.x - from.x, to.y - from.y);
    const count = Math.max(1, Math.min(16, Math.floor(dist / (MATRIX_PITCH * 0.45))));
    for (let i = 1; i <= count; i++) {
      const t = i / count;
      stampMatrixAt(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t);
    }
  }

  function ensureMatrixLoop() {
    if (matrixRafId || !padMatrixCtx) return;
    if (matrixReducedMotion && matrixReducedMotion.matches) {
      drawPadMatrix(performance.now(), 0);
      return;
    }
    matrixLastTs = 0;
    matrixRafId = requestAnimationFrame(stepPadMatrix);
  }

  function drawPadMatrix(now, dtSec) {
    if (!padMatrixCtx || !padMatrixCanvas) return;
    if (matrixW <= 0 || matrixH <= 0) {
      const rect = touchpad.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0) return;
      matrixW = rect.width;
      matrixH = rect.height;
      matrixDpr = Math.min(window.devicePixelRatio || 1, 2);
      padMatrixCanvas.width = Math.round(rect.width * matrixDpr);
      padMatrixCanvas.height = Math.round(rect.height * matrixDpr);
    }
    const isRM = !!(matrixReducedMotion && matrixReducedMotion.matches);
    if (isRM) {
      matrixCells.clear();
      matrixPulses.length = 0;
    }
    const decay = isRM ? 0 : dtSec * 3.8;
    const ctx = padMatrixCtx;
    ctx.save();
    ctx.scale(matrixDpr, matrixDpr);
    ctx.clearRect(0, 0, matrixW, matrixH);

    // Subtle OLED dot-matrix pixel wake fading white -> warm amber -> off (~260 ms)
    for (const [key, energy] of matrixCells.entries()) {
      const next = energy - decay;
      if (next <= 0.02) {
        matrixCells.delete(key);
        continue;
      }
      matrixCells.set(key, next);
      const comma = key.indexOf(',');
      const px = Number(key.slice(0, comma)) * MATRIX_PITCH;
      const py = Number(key.slice(comma + 1)) * MATRIX_PITCH;
      const rad = 1.55 + 2.05 * next;
      if (padDragLock) {
        ctx.fillStyle = next > 0.72
          ? `rgba(255, 90, 26, ${(0.95 * next).toFixed(3)})`
          : `rgba(255, 191, 117, ${(0.70 * next).toFixed(3)})`;
      } else if (next > 0.80) {
        ctx.fillStyle = `rgba(255, 90, 26, ${next.toFixed(3)})`;
      } else if (next > 0.50) {
        ctx.fillStyle = `rgba(255, 191, 117, ${(0.76 * next).toFixed(3)})`;
      } else {
        ctx.fillStyle = `rgba(242, 242, 238, ${(0.64 * next).toFixed(3)})`;
      }
      ctx.beginPath();
      ctx.arc(px, py, rad, 0, Math.PI * 2);
      ctx.fill();
    }

    // Pixel-snapped concentric tap/lift wave (16 discrete LEDs, 260 ms)
    if (!isRM) {
      for (let i = matrixPulses.length - 1; i >= 0; i--) {
        const pl = matrixPulses[i];
        const age = (now - pl.t) / 260;
        if (age >= 1) {
          matrixPulses.splice(i, 1);
          continue;
        }
        const ringR = 14 + age * 44;
        const dotR = 2.2 * (1 - age * 0.4);
        ctx.fillStyle = pl.hold
          ? `rgba(255, 90, 26, ${(0.68 * (1 - age)).toFixed(3)})`
          : `rgba(242, 242, 238, ${(0.58 * (1 - age)).toFixed(3)})`;
        const steps = 16;
        for (let s = 0; s < steps; s++) {
          const ang = (s / steps) * Math.PI * 2;
          const sx = Math.round((pl.x + Math.cos(ang) * ringR) / MATRIX_PITCH) * MATRIX_PITCH;
          const sy = Math.round((pl.y + Math.sin(ang) * ringR) / MATRIX_PITCH) * MATRIX_PITCH;
          ctx.beginPath();
          ctx.arc(sx, sy, dotR, 0, Math.PI * 2);
          ctx.fill();
        }
      }
    }

    // Razor-tiny domed amber pilot jewel directly under each active finger
    if (padPointers.size > 0) {
      const rect = touchpad.getBoundingClientRect();
      for (const p of padPointers.values()) {
        const lx = p.x - rect.left;
        const ly = p.y - rect.top;
        ctx.fillStyle = '#ff5a1a';
        ctx.beginPath();
        ctx.arc(lx, ly, 3.2, 0, Math.PI * 2);
        ctx.fill();
        ctx.fillStyle = 'rgba(255, 191, 117, 0.94)';
        ctx.beginPath();
        ctx.arc(lx - 0.9, ly - 0.9, 1.1, 0, Math.PI * 2);
        ctx.fill();
      }
    }
    ctx.restore();
  }

  function stepPadMatrix(ts) {
    if (!matrixLastTs) matrixLastTs = ts;
    const dtSec = Math.min(0.048, Math.max(0.001, (ts - matrixLastTs) / 1000));
    matrixLastTs = ts;
    drawPadMatrix(ts, dtSec);
    if (padPointers.size > 0 || matrixCells.size > 0 || matrixPulses.length > 0) {
      matrixRafId = requestAnimationFrame(stepPadMatrix);
    } else {
      matrixRafId = 0;
      matrixLastTs = 0;
    }
  }

  resetPadMatrix = () => {
    matrixCells.clear();
    matrixLastPos.clear();
    matrixPulses.length = 0;
    if (matrixRafId) {
      cancelAnimationFrame(matrixRafId);
      matrixRafId = 0;
      matrixLastTs = 0;
    }
    if (padMatrixCtx && padMatrixCanvas) {
      padMatrixCtx.setTransform(1, 0, 0, 1, 0, 0);
      padMatrixCtx.clearRect(0, 0, padMatrixCanvas.width, padMatrixCanvas.height);
    }
  };

  function fireMatrixLiftPulse(clientX, clientY, isHold) {
    if (!touchpad) return;
    if (matrixReducedMotion && matrixReducedMotion.matches) {
      matrixCells.clear();
      drawPadMatrix(performance.now(), 0);
      return;
    }
    const rect = touchpad.getBoundingClientRect();
    const lx = clientX - rect.left;
    const ly = clientY - rect.top;
    stampMatrixAt(lx, ly, 3, 3.4);
    if (matrixPulses.length >= 4) matrixPulses.shift();
    matrixPulses.push({ x: lx, y: ly, t: performance.now(), hold: !!isHold });
    ensureMatrixLoop();
  }

  function renderReticles() {
    if (!touchpad || !padMatrixCtx) return;
    const rect = touchpad.getBoundingClientRect();
    const isRM = !!(matrixReducedMotion && matrixReducedMotion.matches);
    if (isRM) matrixCells.clear();
    const liveIds = new Set();
    for (const [id, p] of padPointers.entries()) {
      liveIds.add(id);
      const cur = { x: p.x - rect.left, y: p.y - rect.top };
      if (isRM) {
        stampMatrixAt(cur.x, cur.y);
      } else {
        stampMatrixSegment(matrixLastPos.get(id), cur);
      }
      matrixLastPos.set(id, cur);
    }
    for (const id of matrixLastPos.keys()) {
      if (!liveIds.has(id)) matrixLastPos.delete(id);
    }
    ensureMatrixLoop();
  }

  function stopMomentum() {
    if (padMomentumTimer) { clearInterval(padMomentumTimer); padMomentumTimer = null; }
  }

  touchpad.addEventListener('pointerdown', (e) => {
    stopMomentum();
    safeSetPointerCapture(touchpad, e.pointerId);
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
        queueMouseDelta(dx, dy, 0, 0);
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
        queueMouseDelta(0, 0, wheel, pan);
        padLastVelY = wheel;
        padLastScrollTs = Date.now();
        updatePadHud('2F SCROLL', 2);
      }
    }
    renderReticles();
  });

  function endPadPointer(e) {
    if (!padPointers.has(e.pointerId)) return;
    const lastPt = padPointers.get(e.pointerId);
    const wasDragLock = padDragLock;
    padPointers.delete(e.pointerId);
    if (padPointers.size === 0 && lastPt) {
      fireMatrixLiftPulse(lastPt.x, lastPt.y, wasDragLock);
    }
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
        const { compDx, compDy } = triggerHeisenbergClick();
        sendMouseButtonImmediate(mouseButtons | 2, compDx, compDy);
        setTimeout(() => sendMouseButtonImmediate(mouseButtons), 28);
        tick(false);
      } else if (padMaxFingers === 1) {
        padLastTapTime = Date.now();
        padLastTapPos = { x: e.clientX, y: e.clientY };
        const { compDx, compDy } = triggerHeisenbergClick();
        sendMouseButtonImmediate(mouseButtons | 1, compDx, compDy);
        setTimeout(() => sendMouseButtonImmediate(mouseButtons), 28);
      }
    } else if (padMaxFingers === 2 && Math.abs(padLastVelY) >= 1 && Date.now() - padLastScrollTs < 120) {
      let vel = padLastVelY * 0.9;
      padMomentumTimer = setInterval(() => {
        if (Math.abs(vel) < 0.35) { stopMomentum(); return; }
        const step = Math.round(vel);
        if (step !== 0) queueMouseDelta(0, 0, step, 0);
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
    safeSetPointerCapture(scrollStrip, e.pointerId);
    edgePid = e.pointerId;
    edgePrevY = e.clientY;
    edgeAcc = 0;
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
      queueMouseDelta(0, 0, wheel, 0);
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

  // Primary hold mouse buttons [L][M][R] with Heisenberg click-freeze + rollback
  document.querySelectorAll('.hold-btn[data-btn]').forEach((btn) => {
    const bit = Number(btn.dataset.btn);
    let pid = null;
    const resetPtr = () => { pid = null; btn.classList.remove('pressed'); };
    btn.addEventListener('pointerdown', (e) => {
      if (pid !== null) return;
      safeSetPointerCapture(btn, e.pointerId);
      pid = e.pointerId;
      activePointerResets.add(resetPtr);
      btn.classList.add('pressed');
      mouseButtons |= bit;
      const { compDx, compDy } = triggerHeisenbergClick();
      sendMouseButtonImmediate(mouseButtons, compDx, compDy);
      tick(false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      activePointerResets.delete(resetPtr);
      btn.classList.remove('pressed');
      mouseButtons &= ~bit;
      sendMouseButtonImmediate(mouseButtons);
    };
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  document.querySelectorAll('[data-quick-btn]').forEach((btn) => {
    const bit = Number(btn.dataset.quickBtn);
    btn.addEventListener('click', () => {
      sendMouseButtonImmediate(mouseButtons | bit);
      setTimeout(() => sendMouseButtonImmediate(mouseButtons), 28);
      tick(false);
    });
  });

  // Sensitivity controls synced between PAD and LINK tabs
  function applySensUI() {
    if ($('sensSlider')) $('sensSlider').value = String(settings.sens);
    if ($('sensVal')) $('sensVal').textContent = `${settings.sens.toFixed(1)}×`;
    if ($('scrollSensSlider')) $('scrollSensSlider').value = String(settings.scrollSens);
    if ($('scrollSensVal')) $('scrollSensVal').textContent = `${settings.scrollSens.toFixed(1)}×`;
  }
  applySensUI();
  $('sensSlider')?.addEventListener('input', (e) => {
    settings.sens = Number(e.target.value);
    applySensUI();
    persistSettings();
  });
  $('scrollSensSlider')?.addEventListener('input', (e) => {
    settings.scrollSens = Number(e.target.value);
    applySensUI();
    persistSettings();
  });
  // padSensToggle opens #panel-settings (input category) via the hardware enhancement block below.

  // ===== Next-Gen Gyro Air-Mouse, Right-Stick & Tilt Steering =====
  // Uses Generic Sensor API (HTTPS Chromium) with clean DeviceMotion/DeviceOrientation fallback,
  // synchronous requestPermission() (iOS 14.5+ & Chrome 152+), stillness-gated 3-axis bias + auto-ZARU,
  // GyroSpace (PLAYER/LOCAL/WORLD), IsotropicSpeedFilter2D / TieredSmoothing, tightening, sigmoid accel,
  // verticalScale, Butterworth2D tilt steering, thumb clutch, Heisenberg click-freeze + rollback,
  // orientationchange re-zero, and repeating mid-session watchdogs.
  const {
    RAD_TO_DEG,
    DEG_TO_RAD,
    TILT_PRESETS,
    wrapDeg180,
    computeSampleDtSec,
    remapToScreen,
    eulerToScreenQuat,
    sensorQuatToScreenQuat,
    quatToDeviceUp,
    extractZTwistDeg,
    projectGyroSpace,
    createBiasCalibrator3Axis,
    createAutoBiasTracker3Axis,
    createIsotropicSpeedFilter2D,
    createTieredSmoothing2D,
    createButterworth2D,
    createHampelFilter1D,
    createBiquadNotch1D,
    createVqf6D,
    extractHybridSteeringDeg,
    createGyroOneEuro1D,
    applyTightening,
    applySigmoidAccel,
    applySteeringCurveWeb,
    gyroRateToRightStick,
    createClickStabilizer,
  } = FlipPadGyroDsp;

  const isIosPlatform = () => {
    try {
      const ua = navigator.userAgent || '';
      return /iP(hone|ad|od)/i.test(ua) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
    } catch {
      return false;
    }
  };

  function shouldInvertDeviceMotionGravity() {
    if (settings.gyroGravSign === 'inv') return true;
    if (settings.gyroGravSign === 'std') return false;
    return isIosPlatform();
  }

  function screenAngle() {
    if (screen.orientation && Number.isFinite(screen.orientation.angle)) {
      return ((screen.orientation.angle % 360) + 360) % 360;
    }
    if (typeof window.orientation === 'number' && Number.isFinite(window.orientation)) {
      return ((window.orientation % 360) + 360) % 360;
    }
    return 0;
  }

  function getActiveTiltPreset() {
    return TILT_PRESETS[settings.tiltPreset] || TILT_PRESETS.gt;
  }

  function getTiltMaxAngle() {
    return getActiveTiltPreset().maxAngle;
  }

  function syncTiltDspFromSettings() {
    const p = getActiveTiltPreset();
    const resp = Math.max(0.5, Math.min(2.0, Number(settings.tiltResp) || 1.0));
    const rtc = Math.max(1.0, Math.min(2.5, Number(settings.tiltRtcBoost) || p.rtcBoost));
    tiltVqf.setTauAcc(p.tauAcc);
    tiltNotch.setParams(p.notchHz, p.notchQ);
    tiltOneEuro.configure({
      minCutoff: p.minCutoff * resp,
      beta: p.beta * resp,
      maxCutoff: Math.min(50, p.maxCutoff * Math.max(1.0, resp)),
      tremorGate: p.tremorGate,
      rtcBoost: rtc,
    });
  }

  let cachedScreenAngle = screenAngle();
  let gyroAirActive = false;
  let gyroOutputTarget = 'mouse'; // 'mouse' | 'rstick'
  let gyroClutched = false;
  let gyroCalRequested = false;
  const gyroBiasDev = [0, 0, 0]; // persisted across stop/start (rotation-invariant in device frame)
  const manualCalibrator = createBiasCalibrator3Axis({ sampleCount: 30, maxGyroStdDev: 0.03, maxAccelStdDev: 0.45 });
  const autoBiasTracker = createAutoBiasTracker3Axis({ windowSize: 24, maxGyroStdDev: 0.015, minStillMs: 500 });
  const isoFilter = createIsotropicSpeedFilter2D(1.0, 0.08, 24.0);
  const tieredFilter = createTieredSmoothing2D(15.0, 0.125);
  const tiltFilter = createButterworth2D(2.8, 0.14, 16.0);
  const tiltHampelZ = createHampelFilter1D(5, 3.8, 2.0);
  const tiltNotch = createBiquadNotch1D(25, 2.5);
  const tiltVqf = createVqf6D({ tauAcc: 3.0 });
  const tiltOneEuro = createGyroOneEuro1D({ minCutoff: 1.8, beta: 0.12, maxCutoff: 38.0, tremorGate: 2.0, rtcBoost: 1.8 });
  const tiltHybridState = { init: false, angleDeg: 0 };
  let tiltTheta0Deg = 0;
  let tiltLastAccelDev = null;
  let tiltLastOmegaZDeg = 0;
  let tiltGravityInitSamples = 0;
  let tiltGravitySum = [0, 0, 0];
  let tiltRefSum = [0, 0, 0, 0];
  let tiltAuxAccelSensor = null;
  let tiltGravSensor = null;
  let tiltSource = 'none'; // 'vqf-generic' | 'vqf-motion' | 'ros' | 'orient'
  let gpFlushTimer = null;
  let gpFlushRaf = null;
  const clickStabilizer = createClickStabilizer({ bufferMs: 150, freezeMs: 80, lookbackMs: 80, dragBreakoutDeg: 25 });

  let gyroGravScreen = [0, 1, 0];
  let gyroHasGravity = false;
  let gyroLastAccelDev = null;
  let gyroAccX = 0, gyroAccY = 0;
  let gyroLastEventTs = 0, gyroLastNowMs = 0;
  let gyroLastReadingMs = 0;
  let gyroStartedAtMs = 0;
  let gyroWatchdog = null;
  let gyroFallbackTimer = null;
  let gyroSensor = null;
  let gyroRelOrientSensor = null;
  let gyroGravSensor = null;
  let gyroUsingGeneric = false;
  let gyroLastRStickX = 0, gyroLastRStickY = 0;
  let gyroMotionAlphaSeen = null;
  let linkCalCleanup = null;

  let tiltActive = false;
  let tiltHasZero = false;
  let tiltRefQuat = null;
  let tiltLastUnwrapped = 0;
  let tiltHasUnwrapped = false;
  let tiltLastNorm = 0;
  let tiltLastEventTs = 0, tiltLastNowMs = 0;
  let tiltLastReadingMs = 0;
  let tiltStartedAtMs = 0;
  let tiltWatchdog = null;
  let tiltFallbackTimer = null;
  let tiltSensor = null;
  let tiltUsingGeneric = false;
  let tiltLastAlphaNull = null;

  function triggerHeisenbergClick() {
    if (!gyroAirActive || gyroOutputTarget !== 'mouse' || gyroClutched) {
      return { compDx: 0, compDy: 0 };
    }
    gyroAccX = 0;
    gyroAccY = 0;
    return clickStabilizer.onClickDown(performance.now());
  }

  function updateGyroCardBadge() {
    const badge = $('gyroCardBadge');
    if (!badge) return;
    if (!window.isSecureContext) {
      badge.textContent = 'HTTPS REQ';
      badge.className = 'micro-badge amber';
    } else if (gyroAirActive && gyroOutputTarget === 'rstick') {
      badge.textContent = 'STICK ON';
      badge.className = 'micro-badge green';
    } else if (gyroAirActive) {
      badge.textContent = gyroClutched ? 'CLUTCH' : 'AIR ON';
      badge.className = 'micro-badge green';
    } else if (tiltActive) {
      badge.textContent = 'TILT ON';
      badge.className = 'micro-badge green';
    } else {
      badge.textContent = 'READY';
      badge.className = 'micro-badge cyan';
    }
  }

  function updateGameGyroBtnUI() {
    const btn = $('gameGyroBtn');
    if (!btn) return;
    const active = tiltActive || (gyroAirActive && (gyroOutputTarget === 'rstick' || gyroOutputTarget === 'mouse'));
    btn.setAttribute('aria-pressed', active ? 'true' : 'false');
    btn.classList.toggle('gyro-mode-on', active);
    if (tiltActive) btn.textContent = 'TILT';
    else if (gyroAirActive && gyroOutputTarget === 'rstick') btn.textContent = 'STICK';
    else if (gyroAirActive && gyroOutputTarget === 'mouse') btn.textContent = 'MOUSE';
    else if (settings.gpGyroMode === 'rstick') btn.textContent = 'STICK';
    else if (settings.gpGyroMode === 'mouse') btn.textContent = 'MOUSE';
    else btn.textContent = 'TILT';
    if ($('panel-game')?.classList.contains('active')) {
      setOledModeTitle(tiltActive ? 'gt racing' : 'gamepad');
    }
  }

  function resetGyroPipelines() {
    isoFilter.reset(0, 0);
    tieredFilter.reset();
    clickStabilizer.reset();
    autoBiasTracker.reset();
    gyroAccX = 0;
    gyroAccY = 0;
    gyroLastEventTs = 0;
    gyroLastNowMs = 0;
  }

  function setGyroClutch(held) {
    const next = Boolean(held) && gyroAirActive;
    if (next === gyroClutched) return;
    gyroClutched = next;
    const cb = $('padClutchBtn');
    if (cb) {
      cb.classList.toggle('pressed', next);
      cb.setAttribute('aria-pressed', next ? 'true' : 'false');
    }
    if (touchpad) touchpad.classList.toggle('clutched', next);
    if (next) {
      gyroAccX = 0;
      gyroAccY = 0;
      isoFilter.reset(0, 0);
      tieredFilter.reset();
      if (gyroOutputTarget === 'rstick' && (gyroLastRStickX !== 0 || gyroLastRStickY !== 0)) {
        gyroLastRStickX = 0;
        gyroLastRStickY = 0;
        gpState.rx = 0;
        gpState.ry = 0;
        pushGamepad();
        ensureGamepadLoop();
      }
      if (gyroAirActive) updatePadHud('CLUTCH', padPointers.size);
    } else if (gyroAirActive) {
      gyroLastEventTs = 0;
      gyroLastNowMs = 0;
      updatePadHud(gyroCalRequested ? 'CALIBRATING' : 'GYRO AIR', padPointers.size);
    }
    updateGyroCardBadge();
  }

  function teardownGyroSensors() {
    if (gyroFallbackTimer) { clearTimeout(gyroFallbackTimer); gyroFallbackTimer = null; }
    if (gyroSensor) {
      try { gyroSensor.stop(); } catch {}
      gyroSensor = null;
    }
    if (gyroRelOrientSensor) {
      try { gyroRelOrientSensor.stop(); } catch {}
      gyroRelOrientSensor = null;
    }
    if (gyroGravSensor) {
      try { gyroGravSensor.stop(); } catch {}
      gyroGravSensor = null;
    }
    gyroUsingGeneric = false;
    window.removeEventListener('devicemotion', onMotionEvent);
    window.removeEventListener('deviceorientation', onAuxOrientEvent);
  }

  let pendingGpMeta = null;

  function clearGpFlushSched() {
    if (gpFlushTimer !== null) { clearTimeout(gpFlushTimer); gpFlushTimer = null; }
    if (gpFlushRaf !== null && typeof cancelAnimationFrame === 'function') {
      cancelAnimationFrame(gpFlushRaf);
      gpFlushRaf = null;
    }
    pendingGpMeta = null;
  }

  function queueGamepadUpdate(meta) {
    if (meta) pendingGpMeta = meta;
    if (gpFlushTimer !== null || gpFlushRaf !== null) return;
    const flush = () => {
      const m = pendingGpMeta;
      clearGpFlushSched();
      pushGamepad(m);
      ensureGamepadLoop();
    };
    if (typeof requestAnimationFrame === 'function') {
      gpFlushRaf = requestAnimationFrame(flush);
    }
    gpFlushTimer = setTimeout(flush, 8);
  }

  function teardownTiltSensors() {
    if (tiltFallbackTimer) { clearTimeout(tiltFallbackTimer); tiltFallbackTimer = null; }
    if (tiltSensor) {
      try { tiltSensor.stop(); } catch {}
      tiltSensor = null;
    }
    if (tiltAuxAccelSensor) {
      try { tiltAuxAccelSensor.stop(); } catch {}
      tiltAuxAccelSensor = null;
    }
    if (tiltGravSensor) {
      try { tiltGravSensor.stop(); } catch {}
      tiltGravSensor = null;
    }
    tiltUsingGeneric = false;
    tiltSource = 'none';
    window.removeEventListener('devicemotion', onTiltMotionEvent);
    window.removeEventListener('deviceorientation', onOrientEvent);
  }

  function stopGyroAir(silent) {
    if (gyroWatchdog) { clearInterval(gyroWatchdog); gyroWatchdog = null; }
    const wasActive = gyroAirActive;
    const wasRStick = gyroOutputTarget === 'rstick';
    gyroAirActive = false;
    gyroClutched = false;
    gyroCalRequested = false;
    gyroOutputTarget = 'mouse';
    manualCalibrator.reset();
    resetGyroPipelines();
    gyroLastReadingMs = 0;
    gyroStartedAtMs = 0;
    gyroHasGravity = false;
    gyroLastAccelDev = null;
    gyroMotionAlphaSeen = null;
    teardownGyroSensors();
    if (touchpad) touchpad.classList.remove('gyro', 'clutched');
    if ($('padUtilRow')) $('padUtilRow').classList.remove('gyro-on');
    if ($('padGyroBtn')) $('padGyroBtn').setAttribute('aria-pressed', 'false');
    if ($('padGyroLabel')) $('padGyroLabel').textContent = 'GYRO AIR';
    syncKeyGyroUi(false);
    if ($('padGyroLed')) $('padGyroLed').classList.add('hidden');
    if ($('padClutchBtn')) {
      $('padClutchBtn').classList.add('hidden');
      $('padClutchBtn').classList.remove('pressed');
      $('padClutchBtn').setAttribute('aria-pressed', 'false');
    }
    if ($('padGyroCalBtn')) $('padGyroCalBtn').classList.add('hidden');
    if (wasRStick || gyroLastRStickX !== 0 || gyroLastRStickY !== 0) {
      gyroLastRStickX = 0;
      gyroLastRStickY = 0;
      gpState.rx = 0;
      gpState.ry = 0;
      clearGpFlushSched();
      if (!silent) {
        pushGamepad();
        ensureGamepadLoop();
      }
    }
    if (wasActive && !silent) updatePadHud('READY', padPointers.size);
    updateGameGyroBtnUI();
    updateGyroCardBadge();
  }

  function resetTiltZeroState() {
    tiltHasZero = false;
    tiltRefQuat = null;
    tiltLastUnwrapped = 0;
    tiltHasUnwrapped = false;
    tiltTheta0Deg = 0;
    tiltGravityInitSamples = 0;
    tiltGravitySum = [0, 0, 0];
    tiltRefSum = [0, 0, 0, 0];
    tiltHybridState.init = false;
    tiltHybridState.angleDeg = 0;
    tiltLastOmegaZDeg = 0;
    tiltHampelZ.reset();
    tiltNotch.reset();
    tiltOneEuro.reset(0);
    tiltFilter.reset(0, 0);
    syncTiltDspFromSettings();
  }

  function stopTilt(silent) {
    if (tiltWatchdog) { clearInterval(tiltWatchdog); tiltWatchdog = null; }
    clearGpFlushSched();
    const wasActive = tiltActive;
    tiltActive = false;
    tiltLastEventTs = 0;
    tiltLastNowMs = 0;
    tiltLastReadingMs = 0;
    tiltStartedAtMs = 0;
    tiltLastAlphaNull = null;
    tiltLastAccelDev = null;
    resetTiltZeroState();
    tiltVqf.reset(true);
    teardownTiltSensors();
    if ($('tiltHud')) $('tiltHud').classList.add('hidden');
    if (wasActive || tiltLastNorm !== 0) {
      tiltLastNorm = 0;
      gpState.lx = 0;
      if (!silent) {
        pushGamepad();
        ensureGamepadLoop();
      }
    }
    updateGameGyroBtnUI();
    updateGyroCardBadge();
  }

  function updateGravityFromDeviceVec(ax, ay, az) {
    if (!Number.isFinite(ax) || !Number.isFinite(ay) || !Number.isFinite(az)) return;
    const n = Math.hypot(ax, ay, az);
    if (n < 1e-3) return;
    const [sx, sy, sz] = remapToScreen(ax / n, ay / n, az / n, cachedScreenAngle);
    gyroGravScreen = [sx, sy, sz];
    gyroHasGravity = true;
  }

  function onAuxOrientEvent(ev) {
    if (!gyroAirActive || gyroUsingGeneric) return;
    if (!Number.isFinite(ev.beta) || !Number.isFinite(ev.gamma)) return;
    const alphaNull = ev.alpha === null || ev.alpha === undefined || !Number.isFinite(ev.alpha);
    if (gyroMotionAlphaSeen === null) {
      gyroMotionAlphaSeen = !alphaNull;
      if (alphaNull) logDiag('GYRO', 'deviceorientation alpha is null — using beta/gamma gravity vector');
    }
    const q = eulerToScreenQuat(alphaNull ? 0 : ev.alpha, ev.beta, ev.gamma, 0);
    const upDev = quatToDeviceUp(q);
    updateGravityFromDeviceVec(upDev[0], upDev[1], upDev[2]);
  }

  // Unified angular velocity sample processor (gx/gy/gz in device-frame rad/s)
  function processGyroSampleRad(rawGx, rawGy, rawGz, eventTsMs, rawInterval, accelDev) {
    if (!gyroAirActive) return;
    if (!Number.isFinite(rawGx) || !Number.isFinite(rawGy) || !Number.isFinite(rawGz)) return;

    const nowMs = performance.now();
    const dtSec = computeSampleDtSec(eventTsMs, gyroLastEventTs, nowMs, gyroLastNowMs, rawInterval);
    gyroLastEventTs = Number.isFinite(eventTsMs) ? eventTsMs : 0;
    gyroLastNowMs = nowMs;
    gyroLastReadingMs = nowMs;

    if (accelDev) gyroLastAccelDev = accelDev;
    const ax = accelDev ? accelDev[0] : (gyroLastAccelDev ? gyroLastAccelDev[0] : NaN);
    const ay = accelDev ? accelDev[1] : (gyroLastAccelDev ? gyroLastAccelDev[1] : NaN);
    const az = accelDev ? accelDev[2] : (gyroLastAccelDev ? gyroLastAccelDev[2] : NaN);

    if (gyroCalRequested) {
      const res = manualCalibrator.addSample(rawGx, rawGy, rawGz, ax, ay, az);
      if (res.status === 'STABLE' && res.bias) {
        gyroBiasDev[0] = res.bias[0];
        gyroBiasDev[1] = res.bias[1];
        gyroBiasDev[2] = res.bias[2];
        gyroCalRequested = false;
        resetGyroPipelines();
        const msg = `Calibrated (σ ${res.gyroStd.toFixed(3)} rad/s).`;
        if ($('gyroCalStatus')) $('gyroCalStatus').textContent = msg;
        logDiag('GYRO', msg);
        if (gyroOutputTarget === 'mouse') updatePadHud('GYRO AIR', padPointers.size);
        showToast('Gyro calibrated.');
      } else if (res.status === 'MOVING') {
        gyroCalRequested = false;
        const msg = `Hold still — moved during cal (σ ${res.gyroStd.toFixed(3)} rad/s).`;
        if ($('gyroCalStatus')) $('gyroCalStatus').textContent = msg;
        logDiag('GYRO', msg);
        if (gyroOutputTarget === 'mouse') updatePadHud('GYRO AIR', padPointers.size);
        showToast('Hold steady and tap Recenter.');
      }
      return;
    }

    // Continuous background stillness auto-bias tracker (ZARU)
    autoBiasTracker.update(rawGx, rawGy, rawGz, gyroBiasDev, dtSec, nowMs, ax, ay, az);

    if (gyroClutched) return;

    // Subtract rotation-invariant 3-axis device-frame bias before screen remap
    const calGx = rawGx - gyroBiasDev[0];
    const calGy = rawGy - gyroBiasDev[1];
    const calGz = rawGz - gyroBiasDev[2];
    const [sx, sy, sz] = remapToScreen(calGx, calGy, calGz, cachedScreenAngle);

    const proj = projectGyroSpace(settings.gyroSpace, sx, sy, sz, gyroGravScreen, gyroHasGravity, 1.41, 0.125);
    const rawYawDeg = proj.yaw * RAD_TO_DEG;
    const rawPitchDeg = proj.pitch * RAD_TO_DEG;

    const [filtYaw, filtPitch] = settings.gyroFilter === 'tiered'
      ? tieredFilter.filter(rawYawDeg, rawPitchDeg, nowMs)
      : isoFilter.filter(rawYawDeg, rawPitchDeg, dtSec);

    const [tightYaw, tightPitch] = applyTightening(filtYaw, filtPitch, settings.gyroTighten || 1.5);
    const [accYaw, accPitch] = applySigmoidAccel(tightYaw, tightPitch, settings.gyroAccel || 1.0);
    const vScale = Math.max(0.5, Math.min(1.3, Number(settings.gyroVScale) || 0.89));

    if (gyroOutputTarget === 'rstick') {
      const [rx, ry] = gyroRateToRightStick(accYaw, accPitch * vScale, 90, 2.0, 0.0, 0.98);
      if (Math.abs(rx - gyroLastRStickX) >= 0.004 || Math.abs(ry - gyroLastRStickY) >= 0.004 ||
          ((rx === 0 && ry === 0) && (gyroLastRStickX !== 0 || gyroLastRStickY !== 0))) {
        gyroLastRStickX = +rx.toFixed(3);
        gyroLastRStickY = +ry.toFixed(3);
        gpState.rx = gyroLastRStickX;
        gpState.ry = gyroLastRStickY;
        if (rx === 0 && ry === 0) {
          clearGpFlushSched();
          pushGamepad();
          ensureGamepadLoop();
        } else {
          queueGamepadUpdate();
        }
      }
      return;
    }

    // Air-mouse cursor delta (matches Android FlipPadViewModel.kt 16 px/deg * sens + 16:9 verticalScale)
    const speedDeg = Math.hypot(rawYawDeg, rawPitchDeg);
    const pxPerDeg = 16.0 * settings.sens;
    gyroAccX += accYaw * pxPerDeg * dtSec;
    gyroAccY += accPitch * pxPerDeg * vScale * dtSec;
    let dx = Math.trunc(gyroAccX);
    let dy = Math.trunc(gyroAccY);
    if (dx || dy) {
      gyroAccX -= dx;
      gyroAccY -= dy;
    }
    const stab = clickStabilizer.record(nowMs, dx, dy, speedDeg);
    if (!stab.frozen && (stab.dx || stab.dy)) {
      queueMouseDelta(stab.dx, stab.dy, 0, 0);
    }
  }

  function onMotionEvent(ev) {
    if (!gyroAirActive || gyroUsingGeneric) return;
    const rr = ev.rotationRate;
    if (!rr || !Number.isFinite(rr.beta) || !Number.isFinite(rr.gamma)) return;
    const alphaRate = Number.isFinite(rr.alpha) ? rr.alpha : 0;
    let accelDev = null;
    const ag = ev.accelerationIncludingGravity;
    if (ag && Number.isFinite(ag.x) && Number.isFinite(ag.y) && Number.isFinite(ag.z)) {
      const sign = shouldInvertDeviceMotionGravity() ? -1 : 1;
      accelDev = [ag.x * sign, ag.y * sign, ag.z * sign];
      // Only overwrite gravity from accel when not already receiving clean orientation quat
      if (!gyroHasGravity) {
        updateGravityFromDeviceVec(accelDev[0], accelDev[1], accelDev[2]);
      }
    }
    // W3C rotationRate is deg/s: beta=X, gamma=Y, alpha=Z -> rad/s
    processGyroSampleRad(
      rr.beta * DEG_TO_RAD,
      rr.gamma * DEG_TO_RAD,
      alphaRate * DEG_TO_RAD,
      ev.timeStamp,
      ev.interval,
      accelDev
    );
  }

  function emitTiltSteering(filteredDeg, omegaSteerDeg, dtSec) {
    const p = getActiveTiltPreset();
    const maxAngle = p.maxAngle;
    const dz = Number.isFinite(settings.tiltDeadzone) ? settings.tiltDeadzone : p.deadzone;
    const exp = Number.isFinite(settings.tiltCurveExp) ? settings.tiltCurveExp : p.exponent;
    const adz = Number.isFinite(settings.tiltAntiDeadzone) ? settings.tiltAntiDeadzone : p.antiDeadzone;
    const norm = applySteeringCurveWeb(filteredDeg, maxAngle, dz, exp, adz, 0.12, p.sCurve, Boolean(settings.tiltInvert));
    tiltLastOmegaZDeg = omegaSteerDeg;
    if ($('tiltAngleText')) {
      const sDeg = Math.round(filteredDeg);
      const sPct = Math.round(norm * 100);
      const tag = tiltSource === 'vqf-generic' ? 'VQF' : tiltSource === 'vqf-motion' ? 'VQF-M' : tiltSource === 'ros' ? 'ROS' : 'GRAV';
      $('tiltAngleText').textContent = `${tag} ${sDeg >= 0 ? '+' : ''}${sDeg}° • ${sPct >= 0 ? '+' : ''}${sPct}%`;
    }
    if (Math.abs(norm - tiltLastNorm) >= 0.002 || (norm === 0 && tiltLastNorm !== 0)) {
      const prevNorm = tiltLastNorm;
      tiltLastNorm = norm;
      gpState.lx = norm;
      const meta = {
        ts: Math.round(performance.now() * 1000),
        omegaZ: +(settings.tiltInvert ? -omegaSteerDeg : omegaSteerDeg).toFixed(2),
        lockDeg: maxAngle,
      };
      if (norm === 0 && prevNorm !== 0) {
        clearGpFlushSched();
        pushGamepad(meta);
        ensureGamepadLoop();
      } else {
        queueGamepadUpdate(meta);
      }
    }
  }

  function finalizeNeutralPoseIfReady(gDown, qCurr) {
    if (tiltHasZero) return true;
    if (gDown) {
      tiltGravitySum[0] += gDown[0];
      tiltGravitySum[1] += gDown[1];
      tiltGravitySum[2] += gDown[2];
    }
    if (qCurr) {
      // Quaternion double-cover guard: align hemisphere before averaging
      const dot = tiltGravityInitSamples > 0
        ? (tiltRefSum[0] * qCurr[0] + tiltRefSum[1] * qCurr[1] + tiltRefSum[2] * qCurr[2] + tiltRefSum[3] * qCurr[3])
        : 1;
      const sign = dot < 0 ? -1 : 1;
      tiltRefSum[0] += qCurr[0] * sign;
      tiltRefSum[1] += qCurr[1] * sign;
      tiltRefSum[2] += qCurr[2] * sign;
      tiltRefSum[3] += qCurr[3] * sign;
    }
    tiltGravityInitSamples += 1;
    if (tiltGravityInitSamples < 5) return false;
    const gx = tiltGravitySum[0] / tiltGravityInitSamples;
    const gy = tiltGravitySum[1] / tiltGravityInitSamples;
    tiltTheta0Deg = Math.hypot(gx, gy) > 0.25 ? Math.atan2(gx, -gy) * (180 / Math.PI) : 0;
    if (qCurr) {
      const rn = Math.hypot(tiltRefSum[0], tiltRefSum[1], tiltRefSum[2], tiltRefSum[3]);
      tiltRefQuat = rn > 1e-6
        ? [tiltRefSum[0] / rn, tiltRefSum[1] / rn, tiltRefSum[2] / rn, tiltRefSum[3] / rn]
        : [1, 0, 0, 0];
    } else {
      tiltRefQuat = [1, 0, 0, 0];
    }
    tiltHasZero = true;
    tiltHybridState.init = false;
    tiltHybridState.angleDeg = 0;
    tiltOneEuro.reset(0);
    tiltFilter.reset(0, 0);
    tiltLastNorm = 0;
    if ($('tiltAngleText')) $('tiltAngleText').textContent = 'STEER 0° • 0%';
    return true;
  }

  function processTiltImuSampleRad(rawGx, rawGy, rawGz, accelDevMs2, eventTsMs, rawInterval) {
    if (!tiltActive) return;
    if (!Number.isFinite(rawGx) || !Number.isFinite(rawGy) || !Number.isFinite(rawGz)) return;
    const nowMs = performance.now();
    const dtSec = computeSampleDtSec(eventTsMs, tiltLastEventTs, nowMs, tiltLastNowMs, rawInterval);
    tiltLastEventTs = Number.isFinite(eventTsMs) ? eventTsMs : 0;
    tiltLastNowMs = nowMs;
    tiltLastReadingMs = nowMs;

    const [sx, sy, szRaw] = remapToScreen(rawGx - gyroBiasDev[0], rawGy - gyroBiasDev[1], rawGz - gyroBiasDev[2], cachedScreenAngle);
    const szDegClean = tiltNotch.filter(tiltHampelZ.filter(szRaw * (180 / Math.PI)), dtSec);
    const szCleanRad = szDegClean * DEG_TO_RAD;
    const aDev = accelDevMs2 || tiltLastAccelDev;
    let ax = NaN, ay = NaN, az = NaN;
    if (aDev && Number.isFinite(aDev[0]) && Number.isFinite(aDev[1]) && Number.isFinite(aDev[2])) {
      [ax, ay, az] = remapToScreen(aDev[0], aDev[1], aDev[2], cachedScreenAngle);
    }

    const vqf = tiltVqf.update(sx, sy, szCleanRad, ax, ay, az, dtSec);
    if (!finalizeNeutralPoseIfReady(vqf.gDown, vqf.q)) return;

    const p = getActiveTiltPreset();
    const plane = settings.tiltPlane || p.plane || 'GRAVITY_HYBRID';
    const rawSteerDeg = extractHybridSteeringDeg(
      tiltHybridState,
      vqf.gDown,
      vqf.omegaCorrDeg,
      vqf.q,
      tiltRefQuat,
      tiltTheta0Deg,
      dtSec,
      plane,
      p.tauG
    );
    const omegaSteerDeg = -vqf.omegaCorrDeg[2];
    const filteredDeg = tiltOneEuro.filter(rawSteerDeg, omegaSteerDeg, dtSec);
    emitTiltSteering(filteredDeg, omegaSteerDeg, dtSec);
  }

  function onTiltMotionEvent(ev) {
    if (!tiltActive || tiltSource !== 'vqf-motion') return;
    const rr = ev.rotationRate;
    if (!rr || !Number.isFinite(rr.beta) || !Number.isFinite(rr.gamma)) return;
    const alphaRate = Number.isFinite(rr.alpha) ? rr.alpha : 0;
    const sign = shouldInvertDeviceMotionGravity() ? -1 : 1;
    let accelDev = null;
    const ag = ev.accelerationIncludingGravity;
    const la = ev.acceleration;
    if (ag && Number.isFinite(ag.x) && Number.isFinite(ag.y) && Number.isFinite(ag.z)) {
      // PhoneWheel pattern: prefer OS-separated gravity (ag - linearAccel) when available!
      if (la && Number.isFinite(la.x) && Number.isFinite(la.y) && Number.isFinite(la.z)) {
        accelDev = [(ag.x - la.x) * sign, (ag.y - la.y) * sign, (ag.z - la.z) * sign];
      } else {
        accelDev = [ag.x * sign, ag.y * sign, ag.z * sign];
      }
      tiltLastAccelDev = accelDev;
    }
    processTiltImuSampleRad(
      rr.beta * DEG_TO_RAD,
      rr.gamma * DEG_TO_RAD,
      alphaRate * DEG_TO_RAD,
      accelDev,
      ev.timeStamp,
      ev.interval
    );
  }

  function processTiltQuat(qCurrScreen, eventTsMs) {
    if (!tiltActive || !qCurrScreen) return;
    const nowMs = performance.now();
    const dtSec = computeSampleDtSec(eventTsMs, tiltLastEventTs, nowMs, tiltLastNowMs, 0);
    tiltLastEventTs = Number.isFinite(eventTsMs) ? eventTsMs : 0;
    tiltLastNowMs = nowMs;
    tiltLastReadingMs = nowMs;

    const upDev = quatToDeviceUp(qCurrScreen);
    const gDown = [-upDev[0], -upDev[1], -upDev[2]];
    if (!finalizeNeutralPoseIfReady(gDown, qCurrScreen)) return;

    const p = getActiveTiltPreset();
    const plane = settings.tiltPlane || p.plane || 'GRAVITY_HYBRID';
    const rawSteerDeg = extractHybridSteeringDeg(
      tiltHybridState,
      gDown,
      [0, 0, 0],
      qCurrScreen,
      tiltRefQuat,
      tiltTheta0Deg,
      dtSec,
      plane === 'GRAVITY_HYBRID' ? 'GRAVITY_WHEEL' : plane,
      p.tauG
    );
    const prevAngle = tiltHasUnwrapped ? tiltLastUnwrapped : rawSteerDeg;
    const omegaEst = wrapDeg180(rawSteerDeg - prevAngle) / dtSec;
    tiltLastUnwrapped = rawSteerDeg;
    tiltHasUnwrapped = true;
    const filteredDeg = tiltOneEuro.filter(rawSteerDeg, omegaEst, dtSec);
    emitTiltSteering(filteredDeg, omegaEst, dtSec);
  }

  function onOrientEvent(ev) {
    if (!tiltActive || tiltSource !== 'orient') return;
    if (!Number.isFinite(ev.beta) || !Number.isFinite(ev.gamma)) return;
    const alphaNull = ev.alpha === null || ev.alpha === undefined || !Number.isFinite(ev.alpha);
    if (tiltLastAlphaNull !== null && tiltLastAlphaNull !== alphaNull) {
      resetTiltZeroState();
      logDiag('TILT', alphaNull ? 'Orientation alpha became null — switching to gravity steering' : 'Orientation alpha restored — re-zeroing');
    } else if (tiltLastAlphaNull === null && alphaNull) {
      logDiag('TILT', 'Orientation alpha is null — using gimbal-lock-free beta/gamma gravity vector');
    }
    tiltLastAlphaNull = alphaNull;
    if (alphaNull || (settings.tiltPlane || 'GRAVITY_HYBRID') !== 'FREE_AXIS_3D') {
      // Exact screen-frame gravity vector from (beta, gamma) rotated by screen.orientation.angle (no alpha=0 bug!)
      const nowMs = performance.now();
      const dtSec = computeSampleDtSec(ev.timeStamp, tiltLastEventTs, nowMs, tiltLastNowMs, 0);
      tiltLastEventTs = Number.isFinite(ev.timeStamp) ? ev.timeStamp : 0;
      tiltLastNowMs = nowMs;
      tiltLastReadingMs = nowMs;
      const qNoYaw = eulerToScreenQuat(0, ev.beta, ev.gamma, 0);
      const upDev = quatToDeviceUp(qNoYaw);
      const [sx, sy, sz] = remapToScreen(-upDev[0], -upDev[1], -upDev[2], cachedScreenAngle);
      const gDown = [sx, sy, sz];
      if (!finalizeNeutralPoseIfReady(gDown, qNoYaw)) return;
      const rawSteerDeg = extractHybridSteeringDeg(tiltHybridState, gDown, [0, 0, 0], qNoYaw, tiltRefQuat, tiltTheta0Deg, dtSec, 'GRAVITY_WHEEL', Infinity);
      const omegaEst = tiltHasUnwrapped ? wrapDeg180(rawSteerDeg - tiltLastUnwrapped) / dtSec : 0;
      tiltLastUnwrapped = rawSteerDeg;
      tiltHasUnwrapped = true;
      emitTiltSteering(tiltOneEuro.filter(rawSteerDeg, omegaEst, dtSec), omegaEst, dtSec);
      return;
    }
    const qCurr = eulerToScreenQuat(ev.alpha, ev.beta, ev.gamma, cachedScreenAngle);
    processTiltQuat(qCurr, ev.timeStamp);
  }

  // Call synchronously inside user click handler (NO prior await!) for iOS 14.5+ AND Chrome 152+
  function requestMotionPermissionsSync(needMotion, needOrient) {
    let motionP = Promise.resolve(true);
    let orientP = Promise.resolve(true);
    if (needMotion && typeof DeviceMotionEvent !== 'undefined' && typeof DeviceMotionEvent.requestPermission === 'function') {
      try {
        motionP = DeviceMotionEvent.requestPermission().then((r) => r === 'granted').catch(() => false);
      } catch {
        motionP = Promise.resolve(false);
      }
    }
    if (needOrient && typeof DeviceOrientationEvent !== 'undefined' && typeof DeviceOrientationEvent.requestPermission === 'function') {
      try {
        orientP = DeviceOrientationEvent.requestPermission().then((r) => r === 'granted').catch(() => false);
      } catch {
        orientP = Promise.resolve(false);
      }
    }
    return { motionP, orientP };
  }

  function startGyroDeviceMotionFallback() {
    if (!gyroAirActive) return;
    teardownGyroSensors();
    window.addEventListener('devicemotion', onMotionEvent);
    if (typeof DeviceOrientationEvent !== 'undefined') {
      window.addEventListener('deviceorientation', onAuxOrientEvent);
    }
    logDiag('GYRO', 'Using devicemotion fallback');
  }

  function startGenericSensorWithFallback(SensorCtor, freqs, onCreated) {
    for (const frequency of freqs) {
      try {
        const s = new SensorCtor({ frequency });
        onCreated(s, frequency);
        s.start();
        return { sensor: s, frequency };
      } catch (err) {
        const name = err?.name || '';
        if (name === 'NotAllowedError') throw err;
      }
    }
    return null;
  }

  function startGyroGenericOrFallback() {
    const canGeneric = typeof window.Gyroscope === 'function';
    if (!canGeneric) {
      startGyroDeviceMotionFallback();
      return;
    }
    try {
      let gotReading = false;
      const started = startGenericSensorWithFallback(window.Gyroscope, [120, 60], (g) => {
        g.addEventListener('reading', () => {
          if (!gyroAirActive || !gyroUsingGeneric) return;
          gotReading = true;
          if (gyroFallbackTimer) { clearTimeout(gyroFallbackTimer); gyroFallbackTimer = null; }
          processGyroSampleRad(g.x, g.y, g.z, g.timestamp, 0, gyroLastAccelDev);
        });
        g.addEventListener('error', (err) => {
          if (!gyroAirActive) return;
          const name = err?.error?.name || 'Error';
          logDiag('GYRO', `Generic Gyroscope error (${name}) — falling back`);
          if (name === 'NotAllowedError') {
            stopGyroAir(false);
            showToast('Motion permission denied by browser.', 4000);
            return;
          }
          startGyroDeviceMotionFallback();
        });
      });
      if (!started) {
        startGyroDeviceMotionFallback();
        return;
      }
      gyroSensor = started.sensor;
      gyroUsingGeneric = true;

      // Companion gravity/orientation sensor on Chromium for accurate Player/World Space
      if (typeof window.GravitySensor === 'function') {
        try {
          const gs = startGenericSensorWithFallback(window.GravitySensor, [started.frequency, 60], (s) => {
            s.addEventListener('reading', () => {
              if (!gyroAirActive || !gyroUsingGeneric) return;
              gyroLastAccelDev = [s.x, s.y, s.z];
              updateGravityFromDeviceVec(s.x, s.y, s.z);
            });
            s.addEventListener('error', () => {
              try { s.stop(); } catch {}
              gyroGravSensor = null;
            });
          });
          gyroGravSensor = gs ? gs.sensor : null;
        } catch {}
      } else if (typeof window.RelativeOrientationSensor === 'function') {
        try {
          const rs = startGenericSensorWithFallback(window.RelativeOrientationSensor, [60], (ros) => {
            ros.addEventListener('reading', () => {
              if (!gyroAirActive || !gyroUsingGeneric || !ros.quaternion) return;
              const q = sensorQuatToScreenQuat(ros.quaternion, 0);
              if (!q) return;
              const up = quatToDeviceUp(q);
              updateGravityFromDeviceVec(up[0], up[1], up[2]);
            });
            ros.addEventListener('error', () => {
              try { ros.stop(); } catch {}
              gyroRelOrientSensor = null;
            });
          });
          gyroRelOrientSensor = rs ? rs.sensor : null;
        } catch {}
      }

      gyroFallbackTimer = setTimeout(() => {
        gyroFallbackTimer = null;
        if (gyroAirActive && gyroUsingGeneric && !gotReading && typeof DeviceMotionEvent !== 'undefined') {
          startGyroDeviceMotionFallback();
        }
      }, 900);
      logDiag('GYRO', `Started Generic Sensor API Gyroscope (${started.frequency} Hz)`);
    } catch (err) {
      if (err && err.name === 'NotAllowedError') {
        stopGyroAir(false);
        showToast('Motion permission denied by browser.', 4000);
        return;
      }
      startGyroDeviceMotionFallback();
    }
  }

  function startGyroWatchdog() {
    if (gyroWatchdog) clearInterval(gyroWatchdog);
    gyroWatchdog = setInterval(() => {
      if (!gyroAirActive || document.hidden) return;
      const now = performance.now();
      // Idle-stop watcher for rstick mode so stale turn velocity never sticks
      if (gyroOutputTarget === 'rstick' && (gyroLastRStickX !== 0 || gyroLastRStickY !== 0) &&
          gyroLastReadingMs > 0 && now - gyroLastReadingMs > 250) {
        gyroLastRStickX = 0;
        gyroLastRStickY = 0;
        gpState.rx = 0;
        gpState.ry = 0;
        clearGpFlushSched();
        pushGamepad();
        ensureGamepadLoop();
      }
      if (gyroLastReadingMs === 0) {
        if (now - gyroStartedAtMs > 1800) {
          stopGyroAir(false);
          logDiag('GYRO', 'Watchdog: no initial gyro reading');
          showToast('No gyro data received. Check HTTPS and Motion permission.', 4200);
        }
      } else if (now - gyroLastReadingMs > 1500) {
        stopGyroAir(false);
        logDiag('GYRO', 'Watchdog: gyro stream stalled mid-session');
        showToast('Gyro stopped: sensor updates paused.', 3600);
      }
    }, 250);
  }

  function beginGyroAir(target) {
    stopTilt(false);
    stopGyroAir(true);
    cachedScreenAngle = screenAngle();
    gyroAirActive = true;
    gyroOutputTarget = target === 'rstick' ? 'rstick' : 'mouse';
    gyroClutched = false;
    gyroCalRequested = false;
    resetGyroPipelines();
    gyroLastReadingMs = 0;
    gyroStartedAtMs = performance.now();
    gyroHasGravity = false;
    gyroLastAccelDev = null;
    gyroMotionAlphaSeen = null;

    if (gyroOutputTarget === 'mouse') {
      touchpad?.classList.add('gyro');
      $('padUtilRow')?.classList.add('gyro-on');
      $('padGyroBtn')?.setAttribute('aria-pressed', 'true');
      if ($('padGyroLabel')) $('padGyroLabel').textContent = 'AIR ON';
      syncKeyGyroUi(true);
      $('padGyroLed')?.classList.remove('hidden');
      $('padClutchBtn')?.classList.remove('hidden');
      $('padGyroCalBtn')?.classList.remove('hidden');
      updatePadHud('GYRO AIR', padPointers.size);
    }
    startGyroGenericOrFallback();
    startGyroWatchdog();
    updateGameGyroBtnUI();
    updateGyroCardBadge();
  }

  function startTiltOrientationFallback() {
    if (!tiltActive) return;
    teardownTiltSensors();
    tiltSource = 'orient';
    window.addEventListener('deviceorientation', onOrientEvent);
    logDiag('TILT', 'Using deviceorientation gravity fallback');
  }

  function startTiltRosFallback() {
    if (!tiltActive) return;
    teardownTiltSensors();
    if (typeof window.RelativeOrientationSensor !== 'function') {
      startTiltOrientationFallback();
      return;
    }
    try {
      let gotReading = false;
      const started = startGenericSensorWithFallback(window.RelativeOrientationSensor, [120, 60], (ros) => {
        ros.addEventListener('reading', () => {
          if (!tiltActive || tiltSource !== 'ros' || !ros.quaternion) return;
          gotReading = true;
          if (tiltFallbackTimer) { clearTimeout(tiltFallbackTimer); tiltFallbackTimer = null; }
          const q = sensorQuatToScreenQuat(ros.quaternion, cachedScreenAngle);
          processTiltQuat(q, ros.timestamp);
        });
        ros.addEventListener('error', (err) => {
          if (!tiltActive) return;
          const name = err?.error?.name || 'Error';
          logDiag('TILT', `RelativeOrientationSensor error (${name}) — falling back`);
          if (name === 'NotAllowedError') {
            stopTilt(false);
            showToast('Orientation permission denied by browser.', 4000);
            return;
          }
          startTiltOrientationFallback();
        });
      });
      if (!started) {
        startTiltOrientationFallback();
        return;
      }
      tiltSensor = started.sensor;
      tiltUsingGeneric = true;
      tiltSource = 'ros';
      tiltFallbackTimer = setTimeout(() => {
        tiltFallbackTimer = null;
        if (tiltActive && tiltSource === 'ros' && !gotReading) {
          startTiltOrientationFallback();
        }
      }, 900);
      logDiag('TILT', `Started RelativeOrientationSensor fallback (${started.frequency} Hz)`);
    } catch {
      startTiltOrientationFallback();
    }
  }

  function startTiltDeviceMotionFallback() {
    if (!tiltActive) return;
    teardownTiltSensors();
    if (typeof DeviceMotionEvent === 'undefined') {
      startTiltRosFallback();
      return;
    }
    tiltSource = 'vqf-motion';
    let gotReading = false;
    const onFirstCheck = (ev) => {
      if (!tiltActive || tiltSource !== 'vqf-motion') {
        window.removeEventListener('devicemotion', onFirstCheck);
        return;
      }
      const rr = ev && ev.rotationRate;
      if (rr && Number.isFinite(rr.beta) && Number.isFinite(rr.gamma)) {
        gotReading = true;
        window.removeEventListener('devicemotion', onFirstCheck);
      }
    };
    window.addEventListener('devicemotion', onFirstCheck);
    window.addEventListener('devicemotion', onTiltMotionEvent);
    tiltFallbackTimer = setTimeout(() => {
      tiltFallbackTimer = null;
      window.removeEventListener('devicemotion', onFirstCheck);
      if (tiltActive && tiltSource === 'vqf-motion' && !gotReading) {
        startTiltRosFallback();
      }
    }, 900);
    logDiag('TILT', 'Using devicemotion -> 6D VQF steering');
  }

  function startTiltGenericOrFallback() {
    // Primary path: raw Gyroscope + GravitySensor/Accelerometer -> 6D VQF + GRAVITY_HYBRID (zero OEM double-filter!)
    if (typeof window.Gyroscope !== 'function') {
      startTiltDeviceMotionFallback();
      return;
    }
    try {
      let gotReading = false;
      const started = startGenericSensorWithFallback(window.Gyroscope, [120, 60], (g) => {
        g.addEventListener('reading', () => {
          if (!tiltActive || tiltSource !== 'vqf-generic') return;
          gotReading = true;
          if (tiltFallbackTimer) { clearTimeout(tiltFallbackTimer); tiltFallbackTimer = null; }
          processTiltImuSampleRad(g.x, g.y, g.z, tiltLastAccelDev, g.timestamp, 0);
        });
        g.addEventListener('error', (err) => {
          if (!tiltActive) return;
          const name = err?.error?.name || 'Error';
          logDiag('TILT', `Generic Gyroscope error (${name}) — falling back to devicemotion`);
          if (name === 'NotAllowedError') {
            stopTilt(false);
            showToast('Motion permission denied by browser.', 4000);
            return;
          }
          startTiltDeviceMotionFallback();
        });
      });
      if (!started) {
        startTiltDeviceMotionFallback();
        return;
      }
      tiltSensor = started.sensor;
      tiltUsingGeneric = true;
      tiltSource = 'vqf-generic';

      if (typeof window.GravitySensor === 'function') {
        try {
          const gs = startGenericSensorWithFallback(window.GravitySensor, [started.frequency, 60], (s) => {
            s.addEventListener('reading', () => {
              if (!tiltActive || tiltSource !== 'vqf-generic') return;
              tiltLastAccelDev = [s.x, s.y, s.z];
            });
            s.addEventListener('error', () => {
              try { s.stop(); } catch {}
              tiltGravSensor = null;
            });
          });
          tiltGravSensor = gs ? gs.sensor : null;
        } catch {}
      } else if (typeof window.Accelerometer === 'function') {
        try {
          const acc = startGenericSensorWithFallback(window.Accelerometer, [started.frequency, 60], (s) => {
            s.addEventListener('reading', () => {
              if (!tiltActive || tiltSource !== 'vqf-generic') return;
              tiltLastAccelDev = [s.x, s.y, s.z];
            });
            s.addEventListener('error', () => {
              try { s.stop(); } catch {}
              tiltAuxAccelSensor = null;
            });
          });
          tiltAuxAccelSensor = acc ? acc.sensor : null;
        } catch {}
      }

      tiltFallbackTimer = setTimeout(() => {
        tiltFallbackTimer = null;
        if (tiltActive && tiltSource === 'vqf-generic' && !gotReading) {
          startTiltDeviceMotionFallback();
        }
      }, 900);
      logDiag('TILT', `Started Generic Gyroscope + 6D VQF (${started.frequency} Hz)`);
    } catch {
      startTiltDeviceMotionFallback();
    }
  }

  function startTiltWatchdog() {
    if (tiltWatchdog) clearInterval(tiltWatchdog);
    tiltWatchdog = setInterval(() => {
      if (!tiltActive || document.hidden) return;
      const now = performance.now();
      if (tiltLastReadingMs === 0) {
        if (now - tiltStartedAtMs > 1800) {
          stopTilt(false);
          logDiag('TILT', 'Watchdog: no initial orientation reading');
          showToast('No orientation data received. Check HTTPS and Motion permission.', 4200);
        }
      } else if (now - tiltLastReadingMs > 1500) {
        stopTilt(false);
        logDiag('TILT', 'Watchdog: orientation stream stalled mid-session');
        showToast('Tilt stopped: sensor updates paused.', 3600);
      }
    }, 600);
  }

  function beginTiltSteering() {
    stopGyroAir(false);
    stopTilt(true);
    cachedScreenAngle = screenAngle();
    tiltActive = true;
    tiltLastNorm = 0;
    tiltLastEventTs = 0;
    tiltLastNowMs = 0;
    tiltLastReadingMs = 0;
    tiltStartedAtMs = performance.now();
    tiltLastAlphaNull = null;
    tiltLastAccelDev = null;
    tiltVqf.reset(true);
    resetTiltZeroState();
    $('tiltHud')?.classList.remove('hidden');
    if ($('tiltAngleText')) $('tiltAngleText').textContent = 'STEER 0°';
    startTiltGenericOrFallback();
    startTiltWatchdog();
    updateGameGyroBtnUI();
    updateGyroCardBadge();
  }

  function handleOrientationChange() {
    cachedScreenAngle = screenAngle();
    resetGyroPipelines();
    if (tiltActive) {
      resetTiltZeroState();
      tiltLastNorm = 0;
      gpState.lx = 0;
      clearGpFlushSched();
      pushGamepad();
      ensureGamepadLoop();
      if ($('tiltAngleText')) $('tiltAngleText').textContent = 'STEER 0°';
      logDiag('TILT', `Screen angle ${cachedScreenAngle}° — re-zeroed tilt`);
    }
    if (gyroAirActive) {
      logDiag('GYRO', `Screen angle ${cachedScreenAngle}° — reset filters`);
    }
  }
  if (screen.orientation && typeof screen.orientation.addEventListener === 'function') {
    screen.orientation.addEventListener('change', handleOrientationChange);
  }
  window.addEventListener('orientationchange', handleOrientationChange);

  // Thumb Clutch / Ratchet button on PAD
  (() => {
    const clutchBtn = $('padClutchBtn');
    if (!clutchBtn) return;
    let pid = null;
    const resetPtr = () => { pid = null; setGyroClutch(false); };
    clutchBtn.addEventListener('pointerdown', (e) => {
      if (!gyroAirActive || pid !== null) return;
      safeSetPointerCapture(clutchBtn, e.pointerId);
      pid = e.pointerId;
      activePointerResets.add(resetPtr);
      setGyroClutch(true);
      tick(false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      activePointerResets.delete(resetPtr);
      setGyroClutch(false);
    };
    clutchBtn.addEventListener('pointerup', rel);
    clutchBtn.addEventListener('pointercancel', rel);
    clutchBtn.addEventListener('lostpointercapture', rel);
  })();

  // PAD Gyro Air toggle — synchronous requestPermission() inside click handler!
  $('padGyroBtn')?.addEventListener('click', () => {
    if (gyroAirActive) {
      stopGyroAir(false);
      return;
    }
    if (!window.isSecureContext) {
      showHttpsNeeded('Gyro air-mouse');
      return;
    }
    const hasMotionApi = typeof window.Gyroscope === 'function' || typeof DeviceMotionEvent !== 'undefined';
    if (!hasMotionApi) {
      showToast('This browser does not expose motion sensors.');
      return;
    }
    const { motionP } = requestMotionPermissionsSync(true, typeof DeviceOrientationEvent !== 'undefined');
    motionP.then((ok) => {
      if (!ok) {
        showToast('Motion permission denied. Allow Motion & Orientation Access in browser settings.', 4200);
        return;
      }
      if (document.hidden || (!$('panel-pad')?.classList.contains('active') && !$('panel-key')?.classList.contains('active'))) return;
      beginGyroAir('mouse');
    });
  });

  $('keyGyroToggleBtn')?.addEventListener('pointerdown', (e) => { e.stopPropagation(); });
  $('keyGyroToggleBtn')?.addEventListener('click', (e) => {
    e.stopPropagation();
    $('padGyroBtn')?.click();
  });

  $('padGyroCalBtn')?.addEventListener('click', () => {
    if (!gyroAirActive) return;
    manualCalibrator.reset();
    gyroCalRequested = true;
    resetGyroPipelines();
    updatePadHud('CALIBRATING', padPointers.size);
    if ($('gyroCalStatus')) $('gyroCalStatus').textContent = 'Hold steady to zero drift…';
    showToast('Hold steady — calibrating gyro.');
  });

  // GAME Gyro toggle (uses configured gpGyroMode, defaulting to tilt) — synchronous permission!
  $('gameGyroBtn')?.addEventListener('click', () => {
    if (tiltActive || gyroAirActive) {
      stopTilt(false);
      stopGyroAir(false);
      return;
    }
    if (!window.isSecureContext) {
      showHttpsNeeded('Gamepad gyro');
      return;
    }
    const mode = settings.gpGyroMode === 'mouse' || settings.gpGyroMode === 'rstick'
      ? settings.gpGyroMode
      : 'tilt';
    if (mode === 'tilt') {
      const hasTiltApi = typeof window.Gyroscope === 'function' ||
        typeof DeviceMotionEvent !== 'undefined' ||
        typeof window.RelativeOrientationSensor === 'function' ||
        typeof DeviceOrientationEvent !== 'undefined';
      if (!hasTiltApi) {
        showToast('This browser does not expose motion/orientation sensors.');
        return;
      }
      const { motionP, orientP } = requestMotionPermissionsSync(true, true);
      Promise.all([motionP, orientP]).then(([mOk, oOk]) => {
        if (!mOk && !oOk) {
          showToast('Motion permission denied. Allow Motion & Orientation Access in browser settings.', 4200);
          return;
        }
        if (document.hidden || !$('panel-game')?.classList.contains('active')) return;
        beginTiltSteering();
      });
    } else {
      const hasMotionApi = typeof window.Gyroscope === 'function' || typeof DeviceMotionEvent !== 'undefined';
      if (!hasMotionApi) {
        showToast('This browser does not expose motion sensors.');
        return;
      }
      const { motionP } = requestMotionPermissionsSync(true, typeof DeviceOrientationEvent !== 'undefined');
      motionP.then((ok) => {
        if (!ok) {
          showToast('Motion permission denied. Allow Motion & Orientation Access in browser settings.', 4200);
          return;
        }
        if (document.hidden || !$('panel-game')?.classList.contains('active')) return;
        beginGyroAir(mode);
      });
    }
  });

  $('tiltCalBtn')?.addEventListener('click', () => {
    resetTiltZeroState();
    tiltLastNorm = 0;
    gpState.lx = 0;
    clearGpFlushSched();
    pushGamepad();
    showToast('Tilt centered.');
  });

  // Standalone calibration capture (works from LINK tab even while gyro is stopped)
  function stopLinkCalibration() {
    if (linkCalCleanup) {
      linkCalCleanup();
      linkCalCleanup = null;
    }
  }

  function startLinkCalibration() {
    stopLinkCalibration();
    const status = $('gyroCalStatus');
    if (gyroAirActive) {
      manualCalibrator.reset();
      gyroCalRequested = true;
      if (status) status.textContent = 'Hold steady — calibrating…';
      return;
    }
    if (!window.isSecureContext) {
      showHttpsNeeded('Gyro calibration');
      return;
    }
    const cal = createBiasCalibrator3Axis({ sampleCount: 30, maxGyroStdDev: 0.03, maxAccelStdDev: 0.45 });
    const { motionP } = requestMotionPermissionsSync(true, false);
    motionP.then((ok) => {
      if (!ok) {
        if (status) status.textContent = 'Motion permission denied.';
        showToast('Motion permission denied.');
        return;
      }
      if (status) status.textContent = 'Hold steady — sampling 30 frames…';
      let sensor = null;
      let finished = false;
      const done = (msg, toastMsg) => {
        if (finished) return;
        finished = true;
        stopLinkCalibration();
        if (status) status.textContent = msg;
        logDiag('GYRO', msg);
        if (toastMsg) showToast(toastMsg);
      };
      const feed = (gx, gy, gz, ax, ay, az) => {
        const res = cal.addSample(gx, gy, gz, ax, ay, az);
        if (res.status === 'STABLE' && res.bias) {
          gyroBiasDev[0] = res.bias[0];
          gyroBiasDev[1] = res.bias[1];
          gyroBiasDev[2] = res.bias[2];
          done(`Calibrated (σ ${res.gyroStd.toFixed(3)} rad/s).`, 'Gyro calibrated.');
        } else if (res.status === 'MOVING') {
          done(`Hold still — moved (σ ${res.gyroStd.toFixed(3)} rad/s).`, 'Hold steady and retry.');
        }
      };
      const onMotion = (ev) => {
        const rr = ev.rotationRate;
        if (!rr || !Number.isFinite(rr.beta) || !Number.isFinite(rr.gamma)) return;
        const ag = ev.accelerationIncludingGravity;
        const sign = shouldInvertDeviceMotionGravity() ? -1 : 1;
        const hasA = ag && Number.isFinite(ag.x) && Number.isFinite(ag.y) && Number.isFinite(ag.z);
        feed(
          rr.beta * DEG_TO_RAD,
          rr.gamma * DEG_TO_RAD,
          (Number.isFinite(rr.alpha) ? rr.alpha : 0) * DEG_TO_RAD,
          hasA ? ag.x * sign : NaN,
          hasA ? ag.y * sign : NaN,
          hasA ? ag.z * sign : NaN
        );
      };
      const timer = setTimeout(() => done('No sensor data received for calibration.', 'No gyro data received.'), 2200);
      linkCalCleanup = () => {
        clearTimeout(timer);
        if (sensor) { try { sensor.stop(); } catch {} sensor = null; }
        window.removeEventListener('devicemotion', onMotion);
      };
      if (typeof window.Gyroscope === 'function') {
        try {
          sensor = new window.Gyroscope({ frequency: 60 });
          sensor.addEventListener('reading', () => feed(sensor.x, sensor.y, sensor.z, NaN, NaN, NaN));
          sensor.addEventListener('error', () => {
            try { sensor.stop(); } catch {}
            sensor = null;
            window.addEventListener('devicemotion', onMotion);
          });
          sensor.start();
          return;
        } catch {
          sensor = null;
        }
      }
      if (typeof DeviceMotionEvent !== 'undefined') {
        window.addEventListener('devicemotion', onMotion);
      } else {
        done('Motion sensors unavailable in this browser.', 'No motion sensor found.');
      }
    });
  }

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

  function sanitizeGameLayout(raw) {
    const fallback = makePreset('steam');
    if (!raw || typeof raw !== 'object' || !raw.slots || typeof raw.slots !== 'object') return fallback;
    const preset = typeof raw.preset === 'string' ? raw.preset : fallback.preset;
    const snap = typeof raw.snap === 'boolean' ? raw.snap : fallback.snap;
    const slots = {};
    for (const [k, def] of Object.entries(fallback.slots)) {
      const s = raw.slots[k];
      if (!s || typeof s !== 'object') {
        slots[k] = Object.assign({}, def);
        continue;
      }
      const next = Object.assign({}, def, s);
      next.x = Number.isFinite(Number(s.x)) ? Math.max(0, Math.min(100, Number(s.x))) : def.x;
      next.y = Number.isFinite(Number(s.y)) ? Math.max(0, Math.min(100, Number(s.y))) : def.y;
      next.s = Number.isFinite(Number(s.s)) ? Math.max(0.5, Math.min(2.0, Number(s.s))) : def.s;
      next.v = typeof s.v === 'boolean' ? s.v : def.v;
      if (typeof def.remap === 'string') next.remap = typeof s.remap === 'string' ? s.remap : def.remap;
      if (typeof def.padMode === 'string') {
        next.padMode = ['scroll', 'look', 'dpad'].includes(s.padMode) ? s.padMode : def.padMode;
      }
      slots[k] = next;
    }
    return { preset, snap, slots };
  }

  let gameLayout = sanitizeGameLayout(loadJson(localStorage, STORAGE.layout, null));
  const rawCustomLayouts = loadJson(localStorage, STORAGE.customLayouts, []);
  let customLayouts = Array.isArray(rawCustomLayouts)
    ? rawCustomLayouts
        .filter((cl) => cl && typeof cl.name === 'string' && cl.name.trim() && cl.layout && typeof cl.layout === 'object' && cl.layout.slots && typeof cl.layout.slots === 'object')
        .map((cl) => ({ name: cl.name.trim(), layout: sanitizeGameLayout(cl.layout) }))
    : [];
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
      delBtn.setAttribute('aria-label', `Delete layout ${cl.name}`);
      delBtn.style.minWidth = '36px';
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
      if (p === 'racing') {
        settings.gpGyroMode = 'tilt';
        persistSettings();
        applyGyroSettingsUI();
        if (window.isSecureContext && !tiltActive) {
          const { motionP, orientP } = requestMotionPermissionsSync(true, true);
          Promise.all([motionP, orientP]).then(([mOk, oOk]) => {
            if (document.hidden || !$('panel-game')?.classList.contains('active')) return;
            if (mOk || oOk) beginTiltSteering();
            else showToast('Tap TILT after allowing Motion permission.');
          });
        } else if (!window.isSecureContext) {
          showHttpsNeeded('Racing tilt steering');
        }
      } else {
        stopTilt(false);
        stopGyroAir(false);
      }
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

  const syncKbLandExitBtn = () => {
    const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
    $('kbLandExitBtn')?.classList.toggle('hidden', !fsEl);
  };
  const exitLandscapeKeyboard = async () => {
    const root = document.documentElement;
    root.classList.remove('kb-fullscreen');
    try {
      const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
      if (fsEl) {
        const exit = document.exitFullscreen || document.webkitExitFullscreen;
        if (exit) await exit.call(document);
        if (screen.orientation && typeof screen.orientation.unlock === 'function') {
          try { screen.orientation.unlock(); } catch {}
        }
      }
    } catch {}
    syncKbLandExitBtn();
  };
  const toggleLandscapeFullscreen = async (isKeyboard) => {
    const root = document.documentElement;
    try {
      const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
      if (!fsEl) {
        const req = root.requestFullscreen || root.webkitRequestFullscreen;
        if (!req) { showToast('Rotate phone sideways for fullscreen keyboard.'); return; }
        await req.call(root);
        if (isKeyboard) root.classList.add('kb-fullscreen');
        if (screen.orientation && typeof screen.orientation.lock === 'function') {
          screen.orientation.lock('landscape').catch(() => {});
        }
      } else {
        root.classList.remove('kb-fullscreen');
        const exit = document.exitFullscreen || document.webkitExitFullscreen;
        if (exit) await exit.call(document);
        if (screen.orientation && typeof screen.orientation.unlock === 'function') {
          try { screen.orientation.unlock(); } catch {}
        }
      }
    } catch {
      root.classList.remove('kb-fullscreen');
      showToast('Rotate phone sideways for fullscreen keyboard.');
    }
  };
  document.addEventListener('fullscreenchange', () => {
    const fsEl = document.fullscreenElement || document.webkitFullscreenElement;
    if (!fsEl) document.documentElement.classList.remove('kb-fullscreen');
    syncKbLandExitBtn();
  });
  syncKbLandExitBtn();
  $('gameFullBtn')?.addEventListener('click', () => toggleLandscapeFullscreen(false));
  $('kbFullBtn')?.addEventListener('click', () => toggleLandscapeFullscreen(true));
  $('kbLandExitBtn')?.addEventListener('click', exitLandscapeKeyboard);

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
    inp.maxLength = 48;
    inp.setAttribute('aria-label', 'Custom layout name');
    openModal('SAVE CUSTOM LAYOUT', (body) => { body.appendChild(inp); }, [
      { label: 'CANCEL', onClick: closeModal },
      { label: 'SAVE', cls: 'primary', onClick: () => {
        const name = inp.value.trim().slice(0, 48);
        if (!name) return;
        customLayouts.unshift({ name, layout: JSON.parse(JSON.stringify(gameLayout)) });
        if (customLayouts.length > 8) customLayouts.pop();
        if (!saveJson(localStorage, STORAGE.customLayouts, customLayouts)) {
          showToast('Storage full — could not save layout.');
          return;
        }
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
    const resetPtr = () => { dragging = false; dPid = null; rect = null; };
    slot.addEventListener('pointerdown', (e) => {
      if (!editMode) return;
      e.stopPropagation();
      e.preventDefault();
      selectedCtrl = id;
      rect = $('gameCanvas').getBoundingClientRect();
      safeSetPointerCapture(slot, e.pointerId);
      dragging = true;
      dPid = e.pointerId;
      activePointerResets.add(resetPtr);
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
      activePointerResets.delete(resetPtr);
      saveGameLayout();
    };
    slot.addEventListener('pointerup', endDrag);
    slot.addEventListener('pointercancel', endDrag);
    slot.addEventListener('lostpointercapture', endDrag);
  });

  function pushGamepad(meta) {
    gpSeq += 1;
    const msg = { t: 'gamepad', seq: gpSeq, ...gpState };
    if (meta && Number.isFinite(meta.ts) && meta.ts > 0) msg.ts = meta.ts;
    if (meta && Number.isFinite(meta.omegaZ)) msg.omegaZ = meta.omegaZ;
    if (meta && Number.isFinite(meta.lockDeg)) msg.lockDeg = meta.lockDeg;
    send(msg);
  }
  function isGpActive() {
    return gpState.btn !== 0 || gpState.lx !== 0 || gpState.ly !== 0 || gpState.rx !== 0 || gpState.ry !== 0 ||
           gpState.lt !== 0 || gpState.rt !== 0 || gpState.dx !== 0 || gpState.dy !== 0;
  }
  function ensureGamepadLoop() {
    if (isGpActive()) {
      if (!gpTimer) gpTimer = setInterval(pushGamepad, 40); // 25 Hz steady keepalive (changes push immediately)
    } else if (gpTimer) {
      clearInterval(gpTimer);
      gpTimer = null;
    }
  }

  document.querySelectorAll('[data-gbtn]').forEach((btn) => {
    const bit = Number(btn.dataset.gbtn);
    const trig = btn.dataset.trigger;
    let pid = null;
    const resetPtr = () => { pid = null; btn.classList.remove('pressed'); };
    btn.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      safeSetPointerCapture(btn, e.pointerId);
      pid = e.pointerId;
      activePointerResets.add(resetPtr);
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
      activePointerResets.delete(resetPtr);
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
    const resetPtr = () => {
      if (pid !== null) activeDpadPointers.delete(pid);
      pid = null;
      btn.classList.remove('pressed');
    };
    btn.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      safeSetPointerCapture(btn, e.pointerId);
      pid = e.pointerId;
      activePointerResets.add(resetPtr);
      btn.classList.add('pressed');
      activeDpadPointers.set(pid, { x: dx, y: dy });
      updateDpadState();
      tick(false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      activeDpadPointers.delete(pid);
      pid = null;
      activePointerResets.delete(resetPtr);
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
    const resetPtr = () => { pid = null; btn.classList.remove('pressed'); };
    btn.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      safeSetPointerCapture(btn, e.pointerId);
      pid = e.pointerId;
      activePointerResets.add(resetPtr);
      btn.classList.add('pressed');
      const keyName = gameLayout.slots[id]?.remap || PADDLE_DEFAULTS[id];
      const opt = REMAP_OPTS.find((o) => o.value === keyName);
      if (opt && opt.kind === 'key') {
        activePaddleKeys.set(id, { hid: opt.hid, mod: opt.mod });
        emitHeldKeys();
      } else if (opt && opt.kind === 'mouse') {
        activePaddleMouse.set(id, opt.btn);
        mouseButtons |= opt.btn;
        sendMouseButtonImmediate(mouseButtons);
      }
      tick(false);
    });
    const rel = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      activePointerResets.delete(resetPtr);
      btn.classList.remove('pressed');
      if (activePaddleKeys.delete(id)) emitHeldKeys();
      const mb = activePaddleMouse.get(id);
      if (mb) {
        activePaddleMouse.delete(id);
        let next = padDragLock ? 1 : 0;
        for (const b of activePaddleMouse.values()) next |= b;
        document.querySelectorAll('.hold-btn.pressed[data-btn]').forEach((h) => { next |= Number(h.dataset.btn); });
        mouseButtons = next;
        sendMouseButtonImmediate(mouseButtons);
      }
    };
    btn.addEventListener('pointerup', rel);
    btn.addEventListener('pointercancel', rel);
    btn.addEventListener('lostpointercapture', rel);
  });

  function bindStick(padId, knobId, axisX, axisY) {
    const pad = $(padId), knob = $(knobId);
    let pid = null;
    const resetPtr = () => { pid = null; knob.style.transform = ''; };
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
      safeSetPointerCapture(pad, e.pointerId);
      pid = e.pointerId;
      activePointerResets.add(resetPtr);
      move(e);
    });
    pad.addEventListener('pointermove', (e) => { if (e.pointerId === pid) move(e); });
    const end = (e) => {
      if (e.pointerId !== pid) return;
      pid = null;
      activePointerResets.delete(resetPtr);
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
    const resetPtr = () => {
      pid = null;
      dx0 = dy0 = 0;
      pad.classList.remove('active');
      glow.style.opacity = '0';
    };
    pad.addEventListener('pointerdown', (e) => {
      if (editMode || pid !== null) return;
      safeSetPointerCapture(pad, e.pointerId);
      pid = e.pointerId;
      activePointerResets.add(resetPtr);
      sx = lx = e.clientX; sy = ly = e.clientY;
      st = Date.now(); moved = ax = ay = dx0 = dy0 = 0;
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
        if (dx || dy) { ax -= dx; ay -= dy; queueMouseDelta(dx, dy, 0, 0); }
      } else if (mode === 'scroll') {
        ay += (-rdy) * settings.scrollSens / 18; ax += rdx * settings.scrollSens / 24;
        const wheel = Math.trunc(ay), pan = Math.trunc(ax);
        if (wheel || pan) { ay -= wheel; ax -= pan; queueMouseDelta(0, 0, wheel, pan); }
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
      activePointerResets.delete(resetPtr);
      pad.classList.remove('active');
      glow.style.opacity = '0';
      if (e.type === 'pointerup' && mode === 'look' && Date.now() - st < 220 && moved < 10) {
        sendMouseButtonImmediate(mouseButtons | 1);
        setTimeout(() => sendMouseButtonImmediate(mouseButtons), 25);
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
  const kbLandBarEl = $('kbLandBar');
  const kbLandTitleEl = kbLandBarEl ? kbLandBarEl.querySelector('.kb-land-title') : null;
  const toggleLandFRowEl = $('toggleLandFRow');
  function syncLandBarForMode(m) {
    if (kbLandTitleEl) {
      kbLandTitleEl.textContent = m === 'ime' ? 'ime stream' : m === 'num' ? 'numpad' : '65% mechanical';
    }
    if (toggleLandFRowEl) toggleLandFRowEl.classList.toggle('hidden', m !== '65');
  }
  document.querySelectorAll('.seg-tab[data-kmode]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const m = btn.dataset.kmode;
      document.querySelectorAll('.seg-tab[data-kmode]').forEach((b) => {
        const on = b.dataset.kmode === m;
        b.classList.toggle('active', on);
        b.setAttribute('aria-selected', on ? 'true' : 'false');
      });
      document.querySelectorAll('.kb-land-pill[data-lkmode]').forEach((b) => {
        const on = b.dataset.lkmode === m;
        b.classList.toggle('active', on);
        b.setAttribute('aria-selected', on ? 'true' : 'false');
      });
      syncLandBarForMode(m);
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

  // Full-bleed landscape 65% mechanical keyboard rows (placed after static querySelectorAll listeners to avoid double taps)
  function buildLandRow(container, specs) {
    if (!container) return;
    container.replaceChildren();
    for (const s of specs) {
      const btn = el('button', 'kbtn');
      btn.type = 'button';
      btn.style.flex = String(s.w || 1);
      if (s.dark) btn.classList.add('dark-cap');
      if (s.accent) btn.classList.add('accent');
      if (s.mod) {
        btn.classList.add('mod');
        btn.dataset.mod = String(s.mod);
        btn.setAttribute('aria-pressed', (latchedMod & s.mod) !== 0 ? 'true' : 'false');
        btn.textContent = s.label;
        btn.addEventListener('click', () => {
          latchedMod ^= s.mod;
          syncModButtons();
          tick(true);
        });
      } else {
        btn.dataset.hid = String(s.hid);
        if (s.shift && s.shift !== s.label) {
          btn.dataset.base = s.label;
          btn.dataset.shift = s.shift;
          btn.appendChild(el('span', 'main', s.label));
        } else {
          btn.textContent = s.label;
        }
        if (s.aria) btn.setAttribute('aria-label', s.aria);
        btn.addEventListener('click', () => tapHidKey(s.hid, 0));
      }
      container.appendChild(btn);
    }
  }
  const lk = (label, shift, hid, w = 1) => ({ label, shift, hid, w });
  const lm = (label, hid, w = 1, dark = true, accent = false, aria = '') => ({ label, hid, w, dark, accent, aria });
  const lmod = (label, mod, w = 1) => ({ label, mod, w, dark: true });
  buildLandRow($('kbLandFRow'), fKeys.map(([l, , h]) => lm(l, h, 1, true)));
  buildLandRow($('kbLandR1'), [
    lk('`', '~', 0x35, 0.92), lk('1', '!', 0x1E), lk('2', '@', 0x1F), lk('3', '#', 0x20),
    lk('4', '$', 0x21), lk('5', '%', 0x22), lk('6', '^', 0x23), lk('7', '&', 0x24),
    lk('8', '*', 0x25), lk('9', '(', 0x26), lk('0', ')', 0x27),
    lk('-', '_', 0x2D), lk('=', '+', 0x2E), lm('BKSP', 0x2A, 1.68),
  ]);
  buildLandRow($('kbLandR2'), [
    lm('TAB', 0x2B, 1.38), lk('q', 'Q', 0x14), lk('w', 'W', 0x1A), lk('e', 'E', 0x08),
    lk('r', 'R', 0x15), lk('t', 'T', 0x17), lk('y', 'Y', 0x1C), lk('u', 'U', 0x18),
    lk('i', 'I', 0x0C), lk('o', 'O', 0x12), lk('p', 'P', 0x13),
    lk('[', '{', 0x2F), lk(']', '}', 0x30), lk('\\', '|', 0x31, 1.22),
  ]);
  buildLandRow($('kbLandR3'), [
    lm('CAPS', 0x39, 1.56), lk('a', 'A', 0x04), lk('s', 'S', 0x16), lk('d', 'D', 0x07),
    lk('f', 'F', 0x09), lk('g', 'G', 0x0A), lk('h', 'H', 0x0B), lk('j', 'J', 0x0D),
    lk('k', 'K', 0x0E), lk('l', 'L', 0x0F), lk(';', ':', 0x33), lk("'", '"', 0x34),
    lm('RET', 0x28, 1.86, false, true),
  ]);
  buildLandRow($('kbLandR4'), [
    lmod('SHF', 2, 1.9), lk('z', 'Z', 0x1D), lk('x', 'X', 0x1B), lk('c', 'C', 0x06),
    lk('v', 'V', 0x19), lk('b', 'B', 0x05), lk('n', 'N', 0x11), lk('m', 'M', 0x10),
    lk(',', '<', 0x36), lk('.', '>', 0x37), lk('/', '?', 0x38),
    lm('DEL', 0x4C, 1.1), lm('▲', 0x52, 1, true, false, 'Arrow up'), lm('PGDN', 0x4E, 1),
  ]);
  buildLandRow($('kbLandR5'), [
    lmod('CTL', 1, 1.15), lmod('WIN', 8, 1.05), lmod('ALT', 4, 1.05),
    lm('SPACE', 0x2C, 4.75, false), lmod('RALT', 64, 1.05),
    lm('HOME', 0x4A, 1), lm('END', 0x4D, 0.95),
    lm('◄', 0x50, 1, true, false, 'Arrow left'), lm('▼', 0x51, 1, true, false, 'Arrow down'),
    lm('►', 0x4F, 1, true, false, 'Arrow right'),
  ]);
  $('toggleLandFRow')?.addEventListener('click', () => {
    const on = !$('kbLandFRow').classList.toggle('hidden');
    $('toggleLandFRow').setAttribute('aria-pressed', on ? 'true' : 'false');
  });
  document.querySelectorAll('.kb-land-pill[data-lkmode]').forEach((btn) => {
    btn.addEventListener('click', () => {
      const m = btn.dataset.lkmode;
      document.querySelector(`.seg-tab[data-kmode="${m}"]`)?.click();
      document.querySelectorAll('.kb-land-pill[data-lkmode]').forEach((b) => {
        const on = b.dataset.lkmode === m;
        b.classList.toggle('active', on);
        b.setAttribute('aria-selected', on ? 'true' : 'false');
      });
    });
  });

  // IME Stream Mode
  let liveIme = false, lastImeVal = '', imeComposing = false;
  let imeBkspQueue = Promise.resolve();
  const textInput = $('textInput');
  function queueImeDiff(cur) {
    const mySeq = ++imeSeq;
    if (cur.startsWith(lastImeVal)) {
      const added = cur.slice(lastImeVal.length);
      if (added) {
        imeBkspQueue = imeBkspQueue
          .then(() => {
            if (mySeq !== imeSeq) return;
            send({ t: 'text', s: added });
          })
          .catch(() => {});
      }
    } else {
      const prevCp = Array.from(lastImeVal);
      const curCp = Array.from(cur);
      let i = 0;
      while (i < curCp.length && i < prevCp.length && curCp[i] === prevCp[i]) i++;
      const delCount = prevCp.length - i;
      if (delCount > 64) {
        showToast('Large delete ignored in LIVE mode — use BATCH mode.', 3200);
        lastImeVal = cur;
        return;
      }
      const added = curCp.slice(i).join('');
      imeBkspQueue = imeBkspQueue
        .then(async () => {
          for (let b = 0; b < delCount; b++) {
            if (mySeq !== imeSeq) return;
            send({ t: 'key', mod: 0, keys: [0x2A] });
            await sleep(14);
            if (mySeq !== imeSeq) return;
            send({ t: 'key', mod: 0, keys: [] });
            await sleep(12);
          }
          if (mySeq !== imeSeq) return;
          if (added) send({ t: 'text', s: added });
        })
        .catch(() => {});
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
    if (!send({ t: 'text', s: val })) {
      showToast('Not connected to PC.');
      return;
    }
    $('imeLastSent').textContent = `LAST: ${val.slice(0, 40)}`;
    textInput.value = '';
    lastImeVal = '';
    tick(true);
  });
  textInput?.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !liveIme) { e.preventDefault(); $('sendTextBtn').click(); }
  });
  $('imeClearBtn')?.addEventListener('click', () => { imeSeq += 1; textInput.value = ''; lastImeVal = ''; });

  const defaultQuickChips = ['Ctrl+C', 'Ctrl+V', 'Ctrl+Z', 'Alt+Tab', 'Win+D', 'Ctrl+Shift+Esc', 'Tab', 'Esc', 'Enter', 'Win+L'];
  const rawQuickChips = loadJson(localStorage, STORAGE.quickChips, defaultQuickChips);
  let quickChips = Array.isArray(rawQuickChips)
    ? rawQuickChips.filter((c) => typeof c === 'string' && c.trim()).map((c) => c.trim().slice(0, 64)).slice(0, 32)
    : defaultQuickChips.slice();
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
    inp.maxLength = 64;
    inp.setAttribute('aria-label', 'Shortcut chip combo');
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
    { label: 'VOL-', color: 'orange', shapes: [['path', { d: 'M11 5L6 9H3v6h3l5 4V5z' }], ['path', { d: 'M15.5 9.5a4 4 0 0 1 0 5' }]], run: () => send({ t: 'consumer', id: 234 }) },
    { label: 'VOL+', color: 'orange', shapes: [['path', { d: 'M11 5L6 9H3v6h3l5 4V5z' }], ['path', { d: 'M15.5 9.5a4 4 0 0 1 0 5' }], ['path', { d: 'M18.5 6.5a8 8 0 0 1 0 11' }]], run: () => send({ t: 'consumer', id: 233 }) },
    { label: 'MUTE', color: 'amber', shapes: [['path', { d: 'M11 5L6 9H3v6h3l5 4V5z' }], ['path', { d: 'M16 9l5 6M21 9l-5 6' }]], run: () => send({ t: 'consumer', id: 226 }) },
    { label: 'PREV', color: 'orange', shapes: [['path', { d: 'M6 6v12M18 6l-9 6 9 6V6z' }]], run: () => send({ t: 'consumer', id: 182 }) },
    { label: 'PLAY', color: 'green', shapes: [['path', { d: 'M6 6l8 6-8 6V6zM17 6v12' }]], run: () => send({ t: 'consumer', id: 205 }) },
    { label: 'NEXT', color: 'orange', shapes: [['path', { d: 'M18 6v12M6 6l9 6-9 6V6z' }]], run: () => send({ t: 'consumer', id: 181 }) },
    { label: 'BRI-', color: 'orange', shapes: [['circle', { cx: 12, cy: 12, r: 4 }], ['path', { d: 'M12 4v1.5M12 18.5V20M4 12h1.5M18.5 12H20' }]], run: () => send({ t: 'consumer', id: 112 }) },
    { label: 'BRI+', color: 'orange', shapes: [['circle', { cx: 12, cy: 12, r: 4 }], ['path', { d: 'M12 2.5v2.5M12 19v2.5M2.5 12H5M19 12h2.5' }]], run: () => send({ t: 'consumer', id: 111 }) },
    { label: 'LOCK', color: 'red', shapes: [['rect', { x: 4, y: 11, width: 16, height: 10, rx: 2 }], ['path', { d: 'M8 11V7a4 4 0 0 1 8 0v4' }]], run: () => send({ t: 'system', cmd: 'lock' }) },
    { label: 'DESK', color: 'orange', shapes: [['rect', { x: 3, y: 4, width: 18, height: 12, rx: 2 }], ['path', { d: 'M8 20h8M12 16v4' }]], run: () => send({ t: 'system', cmd: 'desktop' }) },
    { label: 'TASK', color: 'orange', shapes: [['path', { d: 'M3 12h4l2.5-6 4 12 2.5-6H21' }]], run: () => send({ t: 'system', cmd: 'taskmgr' }) },
    { label: 'ALT+TB', color: 'orange', shapes: [['path', { d: 'M7 7h12l-3-3M17 17H5l3 3' }]], run: () => send({ t: 'system', cmd: 'alttab' }) },
    { label: 'SHOT', color: 'cyan', shapes: [['path', { d: 'M4 8V5a1 1 0 0 1 1-1h3M16 4h3a1 1 0 0 1 1 1v3M20 16v3a1 1 0 0 1-1 1h-3M8 20H5a1 1 0 0 1-1-1v-3' }], ['rect', { x: 8, y: 8, width: 8, height: 8, rx: 1 }]], run: () => send({ t: 'system', cmd: 'screenshot' }) },
    { label: 'CLOSE', color: 'amber', shapes: [['path', { d: 'M18 6L6 18M6 6l12 12' }]], run: () => runMacroSequence('{Ctrl+W}', 'Close Tab') },
    { label: 'NEWTAB', color: 'orange', shapes: [['path', { d: 'M12 5v14M5 12h14' }]], run: () => runMacroSequence('{Ctrl+T}', 'New Tab') },
    { label: 'SLEEP', color: 'red', shapes: [['path', { d: 'M20 14.5A8.5 8.5 0 0 1 9.5 4a7 7 0 1 0 10.5 10.5z' }]], run: () => send({ t: 'system', cmd: 'sleep' }) },
  ];

  const deckGrid = $('deckGrid');
  for (const tile of DECK_TILES) {
    const b = el('button', `deck-tile ${tile.color}`);
    b.type = 'button';
    const ico = svgEl('svg', { viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', 'stroke-width': 1.9, 'stroke-linecap': 'round', 'stroke-linejoin': 'round', 'aria-hidden': 'true' });
    for (const [tag, attrs] of tile.shapes) ico.appendChild(svgEl(tag, attrs));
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
    if (!send({ t: 'clip_set', text: clipInput.value })) {
      $('clipStatus').textContent = 'Not connected to PC';
      showToast('Not connected to PC.');
      return;
    }
    clipDirty = false;
    $('clipStatus').textContent = 'Sending to PC clipboard…';
    tick(false);
  });
  $('clipPullBtn')?.addEventListener('click', () => {
    if (!send({ t: 'clip_get' })) {
      $('clipStatus').textContent = 'Not connected to PC';
      showToast('Not connected to PC.');
      return;
    }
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
  function sanitizeMacros(raw) {
    if (!Array.isArray(raw)) return [];
    const out = [];
    for (const x of raw) {
      if (!x || typeof x.name !== 'string' || typeof x.seq !== 'string') continue;
      const name = x.name.trim().slice(0, 80);
      const seq = x.seq.trim().slice(0, 2048);
      if (!name || !seq) continue;
      let totalDelay = 0;
      for (const st of parseMacroSequence(seq)) {
        if (st.kind === 'delay') totalDelay += st.ms;
      }
      if (totalDelay > 120000) continue;
      out.push({ name, seq });
      if (out.length >= 64) break;
    }
    return out;
  }
  const rawCustomMacros = loadJson(localStorage, STORAGE.macros, []);
  let customMacros = sanitizeMacros(rawCustomMacros);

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
      const meta = el('button', 'macro-meta');
      meta.type = 'button';
      meta.append(el('div', 'macro-name', m.name), el('div', 'macro-seq', m.seq));
      meta.addEventListener('click', () => runMacroSequence(m.seq, m.name));
      const edit = el('button', 'macro-edit', 'EDIT');
      edit.type = 'button';
      edit.setAttribute('aria-label', `Edit macro ${m.name}`);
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
    nameInp.maxLength = 80;
    nameInp.setAttribute('aria-label', 'Macro name');
    nameInp.value = existing.name;
    const seqInp = el('textarea');
    seqInp.rows = 3;
    seqInp.maxLength = 2048;
    seqInp.setAttribute('aria-label', 'Macro sequence');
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
      const name = nameInp.value.trim().slice(0, 80);
      const seq = seqInp.value.trim().slice(0, 2048);
      if (!name || !seq) return;
      let totalDelay = 0;
      for (const st of parseMacroSequence(seq)) {
        if (st.kind === 'delay') totalDelay += st.ms;
      }
      if (totalDelay > 120000) {
        showToast('Total macro delay must be 120s or less.');
        return;
      }
      if (idx >= 0) customMacros[idx] = { name, seq };
      else customMacros.push({ name, seq });
      if (!saveJson(localStorage, STORAGE.macros, customMacros)) {
        showToast('Storage full — could not save macro.');
        return;
      }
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
    ta.setAttribute('aria-label', 'Exported macros JSON');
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
    ta.setAttribute('aria-label', 'Macros JSON to import');
    ta.placeholder = 'Paste exported JSON array here…';
    const parseImported = () => {
      const arr = JSON.parse(ta.value);
      if (!Array.isArray(arr)) throw new Error('bad');
      return sanitizeMacros(arr);
    };
    const commitImport = (list, label) => {
      customMacros = list.slice(0, 64);
      if (!saveJson(localStorage, STORAGE.macros, customMacros)) {
        showToast('Storage full — could not save macros.');
        return;
      }
      renderMacros();
      closeModal();
      showToast(`${label} (${customMacros.length} total).`);
    };
    openModal('IMPORT MACROS JSON', (body) => body.appendChild(ta), [
      { label: 'CANCEL', onClick: closeModal },
      { label: 'MERGE', onClick: () => {
        try {
          const incoming = parseImported();
          if (incoming.length === 0) { showToast('No valid macros found.'); return; }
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
          if (incoming.length === 0) { showToast('No valid macros found.'); return; }
          if (customMacros.length > 0) {
            openModal('REPLACE ALL MACROS?', (body) => {
              body.appendChild(el('div', 'status-line', `Replace all ${customMacros.length} existing macros with ${incoming.length} imported macros?`));
            }, [
              { label: 'CANCEL', onClick: closeModal },
              { label: 'REPLACE', cls: 'danger', onClick: () => commitImport(incoming, 'Imported macros') },
            ]);
            return;
          }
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
    } else if (webCryptoAvailable && (!webCryptoSession || !webCryptoSession.established)) {
      pendingPhase2Auth = { pinOverride: val, explicitPinSubmit: true };
      showToast('Securing connection…');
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

  // LINK tab compact Gyro controls
  function applyGyroSettingsUI() {
    document.querySelectorAll('#gyroSpaceTabs .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.gspace === settings.gyroSpace);
    });
    document.querySelectorAll('#gyroFilterTabs .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.gfilter === settings.gyroFilter);
    });
    document.querySelectorAll('#gpGyroModeTabs .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.gpmode === settings.gpGyroMode);
    });
    document.querySelectorAll('#tiltPresetTabs .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.tpreset === settings.tiltPreset);
    });
    document.querySelectorAll('#tiltPlaneTabs .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.tplane === (settings.tiltPlane || 'GRAVITY_HYBRID'));
    });
    const invBtn = $('tiltInvertBtn');
    if (invBtn) {
      invBtn.textContent = settings.tiltInvert ? 'ON' : 'OFF';
      invBtn.setAttribute('aria-pressed', settings.tiltInvert ? 'true' : 'false');
    }
    const resp = Math.max(0.5, Math.min(2.0, Number(settings.tiltResp) || 1.0));
    if ($('tiltRespSlider')) $('tiltRespSlider').value = resp.toFixed(2);
    if ($('tiltRespVal')) $('tiltRespVal').textContent = `${resp.toFixed(2)}×`;
    const rtc = Math.max(1.0, Math.min(2.5, Number(settings.tiltRtcBoost) || 1.8));
    if ($('tiltRtcSlider')) $('tiltRtcSlider').value = rtc.toFixed(1);
    if ($('tiltRtcVal')) $('tiltRtcVal').textContent = `${rtc.toFixed(1)}×`;
    const dz = Math.max(0.0, Math.min(4.0, Number.isFinite(settings.tiltDeadzone) ? settings.tiltDeadzone : 0.6));
    if ($('tiltDzSlider')) $('tiltDzSlider').value = dz.toFixed(1);
    if ($('tiltDzVal')) $('tiltDzVal').textContent = `${dz.toFixed(1)}°`;
    const exp = Math.max(0.7, Math.min(2.2, Number(settings.tiltCurveExp) || 1.25));
    if ($('tiltExpSlider')) $('tiltExpSlider').value = exp.toFixed(2);
    if ($('tiltExpVal')) $('tiltExpVal').textContent = exp.toFixed(2);
    const adz = Math.max(0, Math.min(0.30, Number.isFinite(settings.tiltAntiDeadzone) ? settings.tiltAntiDeadzone : 0.0));
    if ($('tiltAntiDzSlider')) $('tiltAntiDzSlider').value = String(Math.round(adz * 100));
    if ($('tiltAntiDzVal')) $('tiltAntiDzVal').textContent = `${Math.round(adz * 100)}%`;
    document.querySelectorAll('#gyroGravTabs .chip').forEach((c) => {
      c.classList.toggle('active', c.dataset.ggrav === settings.gyroGravSign);
    });
    const vs = Math.max(0.5, Math.min(1.3, Number(settings.gyroVScale) || 0.89));
    if ($('gyroVScaleSlider')) $('gyroVScaleSlider').value = vs.toFixed(2);
    if ($('gyroVScaleVal')) $('gyroVScaleVal').textContent = vs.toFixed(2);
    const ac = Math.max(1.0, Math.min(3.0, Number(settings.gyroAccel) || 1.0));
    if ($('gyroAccelSlider')) $('gyroAccelSlider').value = ac.toFixed(1);
    if ($('gyroAccelVal')) $('gyroAccelVal').textContent = ac <= 1.001 ? 'OFF' : `${ac.toFixed(1)}×`;
    updateGameGyroBtnUI();
    updateGyroCardBadge();
    syncAllRotaryVisuals();
  }
  applyGyroSettingsUI();

  document.querySelectorAll('#gyroSpaceTabs .chip').forEach((c) => {
    c.addEventListener('click', () => {
      settings.gyroSpace = c.dataset.gspace;
      persistSettings();
      applyGyroSettingsUI();
      tick(false);
    });
  });
  document.querySelectorAll('#gyroFilterTabs .chip').forEach((c) => {
    c.addEventListener('click', () => {
      settings.gyroFilter = c.dataset.gfilter;
      isoFilter.reset(0, 0);
      tieredFilter.reset();
      persistSettings();
      applyGyroSettingsUI();
      tick(false);
    });
  });
  document.querySelectorAll('#gpGyroModeTabs .chip').forEach((c) => {
    c.addEventListener('click', () => {
      const next = c.dataset.gpmode;
      settings.gpGyroMode = next;
      if (next === 'off') {
        stopTilt(false);
        stopGyroAir(false);
      } else if (next === 'tilt' && gyroAirActive) {
        stopGyroAir(false);
      } else if ((next === 'mouse' || next === 'rstick') && tiltActive) {
        stopTilt(false);
      }
      persistSettings();
      applyGyroSettingsUI();
      tick(false);
    });
  });
  document.querySelectorAll('#tiltPresetTabs .chip').forEach((c) => {
    c.addEventListener('click', () => {
      const id = c.dataset.tpreset;
      const p = TILT_PRESETS[id] || TILT_PRESETS.gt;
      const planeChanged = settings.tiltPlane !== p.plane;
      settings.tiltPreset = p.id;
      settings.tiltPlane = p.plane;
      settings.tiltDeadzone = p.deadzone;
      settings.tiltCurveExp = p.exponent;
      settings.tiltAntiDeadzone = p.antiDeadzone;
      settings.tiltRtcBoost = p.rtcBoost;
      settings.tiltResp = 1.0;
      if (planeChanged) resetTiltZeroState();
      syncTiltDspFromSettings();
      persistSettings();
      applyGyroSettingsUI();
      tick(false);
    });
  });
  document.querySelectorAll('#tiltPlaneTabs .chip').forEach((c) => {
    c.addEventListener('click', () => {
      settings.tiltPlane = c.dataset.tplane;
      resetTiltZeroState();
      persistSettings();
      applyGyroSettingsUI();
      tick(false);
    });
  });
  $('tiltInvertBtn')?.addEventListener('click', () => {
    settings.tiltInvert = !settings.tiltInvert;
    persistSettings();
    applyGyroSettingsUI();
    tick(false);
  });
  $('tiltRespSlider')?.addEventListener('input', (e) => {
    settings.tiltResp = Number(e.target.value);
    syncTiltDspFromSettings();
    persistSettings();
    applyGyroSettingsUI();
  });
  $('tiltRtcSlider')?.addEventListener('input', (e) => {
    settings.tiltRtcBoost = Number(e.target.value);
    syncTiltDspFromSettings();
    persistSettings();
    applyGyroSettingsUI();
  });
  $('tiltDzSlider')?.addEventListener('input', (e) => {
    settings.tiltDeadzone = Number(e.target.value);
    persistSettings();
    applyGyroSettingsUI();
  });
  $('tiltExpSlider')?.addEventListener('input', (e) => {
    settings.tiltCurveExp = Number(e.target.value);
    persistSettings();
    applyGyroSettingsUI();
  });
  $('tiltAntiDzSlider')?.addEventListener('input', (e) => {
    settings.tiltAntiDeadzone = Math.max(0, Math.min(0.30, Number(e.target.value) / 100));
    persistSettings();
    applyGyroSettingsUI();
  });
  document.querySelectorAll('#gyroGravTabs .chip').forEach((c) => {
    c.addEventListener('click', () => {
      settings.gyroGravSign = c.dataset.ggrav;
      gyroHasGravity = false;
      persistSettings();
      applyGyroSettingsUI();
      tick(false);
    });
  });
  $('gyroVScaleSlider')?.addEventListener('input', (e) => {
    settings.gyroVScale = Number(e.target.value);
    persistSettings();
    applyGyroSettingsUI();
  });
  $('gyroAccelSlider')?.addEventListener('input', (e) => {
    settings.gyroAccel = Number(e.target.value);
    persistSettings();
    applyGyroSettingsUI();
  });
  $('gyroCalibrateBtn')?.addEventListener('click', startLinkCalibration);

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
    $('linkInstallBtn')?.classList.add('hidden');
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

  const releaseOnSuspend = () => {
    cancelRunningMacro();
    releaseAllInputs();
    releaseWakeLock();
  };
  window.addEventListener('blur', releaseAllInputs);
  window.addEventListener('pagehide', releaseOnSuspend);
  document.addEventListener('freeze', releaseOnSuspend);
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) {
      releaseOnSuspend();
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
      .then((reg) => reg.update().catch(() => {}))
      .catch(() => {});
  }

  // ===== Meris LVX Hardware Instrument Enhancements (Settings Nav, Rotary Dials, VU Ballistics, Arc Needle) =====
  function setSettingsCategory(cat) {
    document.querySelectorAll('.settings-cats .seg-tab[data-scat]').forEach((tab) => {
      const on = tab.dataset.scat === cat;
      tab.classList.toggle('active', on);
      tab.setAttribute('aria-selected', on ? 'true' : 'false');
    });
    document.querySelectorAll('.settings-pane').forEach((pane) => {
      pane.classList.toggle('active', pane.id === `scat-${cat}`);
    });
    syncAllRotaryVisuals();
  }
  function openSettings(cat) {
    if (cat) setSettingsCategory(cat);
    switchTab('settings');
  }
  document.querySelectorAll('.settings-cats .seg-tab[data-scat]').forEach((tab) => {
    tab.addEventListener('click', () => { setSettingsCategory(tab.dataset.scat); tick(false); });
  });
  $('settingsBtn')?.addEventListener('click', () => {
    if ($('panel-settings')?.classList.contains('active')) switchTab(lastActiveTab || 'pad');
    else openSettings();
  });
  $('settingsBackBtn')?.addEventListener('click', () => switchTab(lastActiveTab || 'pad'));
  $('linkOpenSettingsBtn')?.addEventListener('click', () => openSettings('gyro'));
  $('padSensToggle')?.addEventListener('click', () => openSettings('input'));

  // Style A Ceramic Rotary Dials synced bidirectionally to native range inputs
  const rotarySyncers = [];
  function syncAllRotaryVisuals() {
    rotarySyncers.forEach((fn) => fn());
  }
  function initMerisRotaryDials() {
    const hosts = document.querySelectorAll('.slider-row.rotary-host');
    const DETENTS = 11;
    hosts.forEach((host) => {
      const input = host.querySelector('input[type="range"]');
      if (!input || host.classList.contains('rot-ready')) return;
      const labelEl = host.querySelector('.rot-label');
      const valEl = host.querySelector('.slider-val');
      const min = Number(input.min || 0);
      const max = Number(input.max || 1);
      const step = Number(input.step || 0.01);
      const defaultVal = Number(input.defaultValue !== '' ? input.defaultValue : (input.value !== '' ? input.value : min));

      const knob = document.createElement('div');
      knob.className = 'meris-knob';
      knob.setAttribute('role', 'slider');
      knob.setAttribute('tabindex', '0');
      knob.setAttribute('aria-label', labelEl ? labelEl.textContent.trim() : input.id);
      knob.setAttribute('aria-valuemin', String(min));
      knob.setAttribute('aria-valuemax', String(max));

      const svgNS = 'http://www.w3.org/2000/svg';
      const svg = document.createElementNS(svgNS, 'svg');
      svg.setAttribute('viewBox', '0 0 68 68');
      svg.setAttribute('aria-hidden', 'true');
      const dots = [];
      for (let i = 0; i < DETENTS; i++) {
        const angDeg = -225 + (i / (DETENTS - 1)) * 270;
        const rad = (angDeg * Math.PI) / 180;
        const cx = 34 + Math.cos(rad) * 28.5;
        const cy = 34 + Math.sin(rad) * 28.5;
        const dot = document.createElementNS(svgNS, 'circle');
        dot.setAttribute('cx', cx.toFixed(1));
        dot.setAttribute('cy', cy.toFixed(1));
        dot.setAttribute('r', '1.6');
        dot.setAttribute('fill', '#9a9d99');
        svg.appendChild(dot);
        dots.push(dot);
      }
      const well = document.createElement('div');
      well.className = 'meris-knob-well';
      const face = document.createElement('div');
      face.className = 'meris-knob-face';
      well.appendChild(face);
      knob.append(svg, well);

      input.tabIndex = -1;
      input.setAttribute('aria-hidden', 'true');
      host.classList.add('rot-ready');
      host.insertBefore(knob, input);

      function snap(raw) {
        const clamped = Math.max(min, Math.min(max, raw));
        const steps = Math.round((clamped - min) / step);
        const decimals = (String(step).split('.')[1] || '').length;
        return Number((min + steps * step).toFixed(decimals));
      }
      function updateVisual() {
        const v = Number(input.value);
        const t = max > min ? Math.max(0, Math.min(1, (v - min) / (max - min))) : 0;
        const deg = -135 + t * 270;
        face.style.transform = `rotate(${deg.toFixed(1)}deg)`;
        const activeIdx = Math.round(t * (DETENTS - 1));
        dots.forEach((d, idx) => {
          d.setAttribute('fill', idx <= activeIdx ? '#161719' : '#9a9d99');
        });
        knob.setAttribute('aria-valuenow', String(v));
        if (valEl) knob.setAttribute('aria-valuetext', valEl.textContent.trim());
      }
      function emitValue(next) {
        const val = snap(next);
        if (Number(input.value) !== val) {
          input.value = String(val);
          input.dispatchEvent(new Event('input', { bubbles: true }));
        }
        updateVisual();
      }

      let dragging = false;
      let dragPid = null;
      let startY = 0;
      let startVal = 0;
      let lastDetent = -1;
      const resetPtr = () => { dragging = false; dragPid = null; };
      knob.addEventListener('pointerdown', (e) => {
        if (e.button !== 0 && e.pointerType === 'mouse') return;
        if (dragPid !== null) return;
        e.preventDefault();
        safeSetPointerCapture(knob, e.pointerId);
        dragging = true;
        dragPid = e.pointerId;
        activePointerResets.add(resetPtr);
        startY = e.clientY;
        startVal = Number(input.value);
        lastDetent = Math.round(((startVal - min) / (max - min)) * (DETENTS - 1));
      });
      knob.addEventListener('pointermove', (e) => {
        if (!dragging || e.pointerId !== dragPid) return;
        const spanPx = e.shiftKey ? 540 : 180;
        const dy = startY - e.clientY;
        const next = startVal + (dy / spanPx) * (max - min);
        emitValue(next);
        const curDetent = Math.round(((Number(input.value) - min) / (max - min)) * (DETENTS - 1));
        if (curDetent !== lastDetent) {
          lastDetent = curDetent;
          try { if (settings.haptics && navigator.vibrate) navigator.vibrate(4); } catch {}
        }
      });
      const endKnob = (e) => {
        if (!dragging || (e && e.pointerId !== dragPid)) return;
        dragging = false;
        dragPid = null;
        activePointerResets.delete(resetPtr);
        if (e && e.type === 'pointerup') input.dispatchEvent(new Event('change', { bubbles: true }));
      };
      knob.addEventListener('pointerup', endKnob);
      knob.addEventListener('pointercancel', endKnob);
      knob.addEventListener('lostpointercapture', endKnob);
      knob.addEventListener('dblclick', () => emitValue(defaultVal));
      knob.addEventListener('wheel', (e) => {
        e.preventDefault();
        emitValue(Number(input.value) + (e.deltaY < 0 ? step : -step));
      }, { passive: false });
      knob.addEventListener('keydown', (e) => {
        if (e.key === 'ArrowUp' || e.key === 'ArrowRight') { e.preventDefault(); emitValue(Number(input.value) + step); }
        else if (e.key === 'ArrowDown' || e.key === 'ArrowLeft') { e.preventDefault(); emitValue(Number(input.value) - step); }
        else if (e.key === 'PageUp') { e.preventDefault(); emitValue(Number(input.value) + step * 5); }
        else if (e.key === 'PageDown') { e.preventDefault(); emitValue(Number(input.value) - step * 5); }
        else if (e.key === 'Home') { e.preventDefault(); emitValue(min); }
        else if (e.key === 'End') { e.preventDefault(); emitValue(max); }
        else if (e.key === 'Enter') { e.preventDefault(); emitValue(defaultVal); }
      });
      input.addEventListener('input', updateVisual);
      rotarySyncers.push(updateVisual);
      updateVisual();
    });
  }
  initMerisRotaryDials();
  setTimeout(syncAllRotaryVisuals, 120);

  // Dot-Matrix VU Ballistics (tau_attack=16ms, tau_decay=220ms, 600ms peak-hold, zero idle CPU)
  const merisReducedMotion = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)');
  function createMerisVu(canvasId, cols, rows) {
    const canvas = $(canvasId);
    const ctx = canvas ? canvas.getContext('2d') : null;
    const levels = new Array(cols).fill(0);
    const targets = new Array(cols).fill(0);
    const peaks = new Array(cols).fill(0);
    const peakHoldMs = new Array(cols).fill(0);
    let rafId = 0;
    let lastTs = 0;

    function draw() {
      if (!ctx || !canvas) return;
      const w = canvas.width;
      const h = canvas.height;
      ctx.clearRect(0, 0, w, h);
      const cellW = w / cols;
      const cellH = h / rows;
      const r = Math.max(1.2, Math.min(cellW, cellH) * 0.3);
      for (let c = 0; c < cols; c++) {
        const lit = Math.round(levels[c] * rows);
        const peakRow = peaks[c] > 0.05 ? Math.min(rows - 1, Math.floor(peaks[c] * rows)) : -1;
        for (let row = 0; row < rows; row++) {
          const idxBot = rows - 1 - row;
          const ratio = (idxBot + 1) / rows;
          let color = '#22252a';
          if (idxBot < lit) {
            color = ratio >= 0.88 ? '#ff5a1a' : ratio >= 0.7 ? '#ffbf75' : '#efefea';
          } else if (idxBot === peakRow && !(merisReducedMotion && merisReducedMotion.matches)) {
            color = ratio >= 0.85 ? '#ff5a1a' : '#ffbf75';
          }
          ctx.fillStyle = color;
          ctx.beginPath();
          ctx.arc(c * cellW + cellW * 0.5, row * cellH + cellH * 0.5, r, 0, Math.PI * 2);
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
      for (let c = 0; c < cols; c++) {
        const tgt = targets[c];
        levels[c] += (tgt - levels[c]) * (tgt > levels[c] ? attackK : decayK);
        if (levels[c] < 0.01 && tgt === 0) levels[c] = 0;
        if (levels[c] >= peaks[c]) {
          peaks[c] = levels[c];
          peakHoldMs[c] = 600;
        } else if (peakHoldMs[c] > 0) {
          peakHoldMs[c] -= dt * 1000;
        } else {
          peaks[c] = Math.max(levels[c], peaks[c] - 0.95 * dt);
        }
        targets[c] = Math.max(0, targets[c] - dt * 3.0);
        if (levels[c] > 0.01 || peaks[c] > 0.02 || targets[c] > 0.01) active = true;
      }
      draw();
      if (active && !document.hidden) rafId = requestAnimationFrame(step);
      else { rafId = 0; lastTs = 0; }
    }
    draw();
    return {
      pulse(intensity) {
        const v = Math.max(0, Math.min(1, intensity));
        for (let c = 0; c < cols; c++) {
          const wgt = cols === 1 ? 1 : (0.68 + 0.32 * Math.sin((c + 1) * 1.4));
          targets[c] = Math.max(targets[c], Math.min(1, v * wgt));
        }
        if (merisReducedMotion && merisReducedMotion.matches) {
          for (let c = 0; c < cols; c++) { levels[c] = targets[c]; peaks[c] = 0; targets[c] = 0; }
          draw();
          return;
        }
        if (!rafId && !document.hidden) { lastTs = 0; rafId = requestAnimationFrame(step); }
      },
    };
  }
  const topVu = createMerisVu('topVu', 3, 6);
  const padVuL = createMerisVu('padVuL', 3, 12);
  const padVuR = createMerisVu('padVuR', 3, 12);
  const tiltVuL = createMerisVu('tiltVuL', 2, 8);
  const tiltVuR = createMerisVu('tiltVuR', 2, 8);

  // Passive velocity reactivity on touchpad, scroll strip, keys, deck, and sticks
  const lastPadPxById = new Map();
  $('touchpad')?.addEventListener('pointermove', (e) => {
    if (!e.buttons && e.pointerType === 'mouse') return;
    const prev = lastPadPxById.get(e.pointerId);
    const now = { x: e.clientX, y: e.clientY };
    if (prev) {
      const dist = Math.hypot(now.x - prev.x, now.y - prev.y);
      const lvl = Math.min(1, 0.18 + dist / 34);
      padVuL.pulse(lvl);
      padVuR.pulse(Math.min(1, lvl * 0.85));
      topVu.pulse(lvl * 0.72);
    }
    lastPadPxById.set(e.pointerId, now);
  }, { passive: true });
  const clearPadVuPtr = (e) => { lastPadPxById.delete(e.pointerId); };
  $('touchpad')?.addEventListener('pointerup', clearPadVuPtr, { passive: true });
  $('touchpad')?.addEventListener('pointercancel', clearPadVuPtr, { passive: true });
  $('touchpad')?.addEventListener('lostpointercapture', clearPadVuPtr, { passive: true });
  $('scrollStrip')?.addEventListener('pointermove', () => {
    if (edgePid === null) return;
    padVuR.pulse(0.7);
    topVu.pulse(0.5);
  }, { passive: true });
  document.addEventListener('pointerdown', (e) => {
    const btn = e.target && e.target.closest ? e.target.closest('.kbtn, .deck-tile, .macro-tile, .hold-btn, .gbtn, .paddle-btn, .trigger-btn') : null;
    if (btn) topVu.pulse(0.62);
  }, { passive: true });

  // Spun-metal joystick anisotropic sheen tracking
  ['leftStick', 'rightStick'].forEach((id) => {
    const pad = $(id);
    if (!pad) return;
    pad.addEventListener('pointermove', (e) => {
      if (!e.buttons && e.pointerType === 'mouse') return;
      const r = pad.getBoundingClientRect();
      const ang = (Math.atan2(e.clientY - (r.top + r.height / 2), e.clientX - (r.left + r.width / 2)) * 180) / Math.PI;
      const knob = pad.querySelector('.stick-knob');
      if (knob) knob.style.setProperty('--stick-ang', `${ang.toFixed(0)}deg`);
    }, { passive: true });
  });

  // Live OLED Steering Arc Needle + VU bars synced to #tiltAngleText
  const tiltAngleEl = $('tiltAngleText');
  const tiltNeedle = $('tiltArcNeedle');
  if (tiltAngleEl && tiltNeedle && window.MutationObserver) {
    new MutationObserver(() => {
      const txt = tiltAngleEl.textContent || '';
      const pctMatch = txt.match(/([+-]?\d+)%/);
      const norm = pctMatch ? Math.max(-1, Math.min(1, Number(pctMatch[1]) / 100)) : 0;
      const deg = norm * 66;
      tiltNeedle.setAttribute('transform', `rotate(${deg.toFixed(1)} 44 18)`);
      tiltNeedle.setAttribute('stroke', Math.abs(norm) >= 0.92 ? '#ff5a1a' : '#f2f2ee');
      if (norm < -0.04) tiltVuL.pulse(Math.min(1, Math.abs(norm)));
      else if (norm > 0.04) tiltVuR.pulse(Math.min(1, Math.abs(norm)));
    }).observe(tiltAngleEl, { childList: true, characterData: true, subtree: true });
  }

  // ===== Boot =====
  logDiag('INIT', 'FlipPad Web Controller v1.0.14 ready');
  refreshInfo().finally(() => connect(false));
})();
