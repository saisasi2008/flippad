# Open-Source Gyro, IMU Fusion & Steering-Wheel Repo Research

Source-level engineering synthesis of **17+ real open-source repositories** (plus protocol/emulator references and closed-source/unavailable checks) to guide FlipPad's **Android Kotlin**, **Web JS**, and **Windows Rust Companion** (ViGEm XInput + DSU v1001 server + Win32 250 Hz resampling timer) racing gyro overhaul.

> **Companion document:** Purely academic papers, mathematical proofs, phase-lag budgets, and validation test suites are covered separately in `docs/gyro-racing-research.md`. This document focuses strictly on **production codebases, real constants, GitHub issues/PRs, and implementation traps**.

> **License compliance rule:** Every repository's license is recorded below. No GPL, closed-source, or unlicensed code is copied verbatim; all algorithms, equations, constants, and edge-case guards are summarized in our own words with source citations so FlipPad remains cleanly licensed.

---

## 1. Repository Comparison Matrix

Star counts, default branches, push dates, and licenses verified via GitHub API / `LICENSE` files on **2026-12-26**.

| Repository | Stars | License | Status / Last Push | Core Technique | Key Files Inspected |
|---|---:|---|---|---|---|
| [`JibbSmart/GamepadMotionHelpers`](https://github.com/JibbSmart/GamepadMotionHelpers) | 62 | MIT | Active (`2026-07-13`, `main`) | Header-only C++ IMU fusion + hybrid Stillness/SensorFusion auto-calibration + Player/World-Space gyro (used by JSM, JSL, Godot) | `GamepadMotion.hpp`, `README.md` |
| [`JibbSmart/JoyShockLibrary`](https://github.com/JibbSmart/JoyShockLibrary) | 319 | MIT | Active (`2026-07-13`, `master`) | Controller HID + motion helper integration (delegates fusion/calibration to `GamepadMotion.hpp`) | `LICENSE.md`, `JoyShockLibrary/JoyShock.cpp` |
| [`JibbSmart/JoyShockMapper`](https://github.com/JibbSmart/JoyShockMapper) | 880 | MIT | Quiet (`2024-06-25`, `master`) | Gyro smoothing window/threshold, `gyro_cutoff_speed` + linear recovery ramp (tightening), axis masks | `LICENSE.md`, `JoyShockMapper/src/main.cpp` |
| [`Schmaldeo/DS4Windows`](https://github.com/Schmaldeo/DS4Windows) *(replaces 404 `Ryochan7/DS4Windows`)* | 685 | **GPL-3.0** *(concepts only)* | Archived (`2026-03-05`, `master`) | DS4/DualSense SixAxis factory cal, 3×5s continuous cal, `OneEuroFilter`, sub-threshold jitter curve, anti-deadzone, DSU server | `DS4Library/DS4Sixaxis.cs`, `OneEuroFilter.cs`, `DS4Control/Mouse.cs`, `DS4Control/UdpServer.cs`, `DS4Control/DeltaAccelSettings.cs` |
| [`Davidobot/BetterJoy`](https://github.com/Davidobot/BetterJoy) | 4,852 | MIT | Quiet (`2024-07-19`, `master`) | Switch Joy-Con/Pro to XInput/DS4 + DSU server + Madgwick AHRS (note: legacy bugs below) | `LICENSE`, `BetterJoyForCemu/UpdServer.cs`, `Joycon.cs`, `MadgwickAHRS.cs` |
| [`v1993/cemuhook-protocol`](https://github.com/v1993/cemuhook-protocol) | 67 | Unlicense | Stable (`2024-06-29`, `master`) | Canonical DSU v1001 UDP wire specification (header, CRC32, message types, timestamps, units, rumble) | `README.md` |
| [`dolphin-emu/dolphin`](https://github.com/dolphin-emu/dolphin) | — | **GPL-2.0+** *(protocol rules only)* | Active (`master`) | Reference DSU client consumption, axis signs, unit conversions, reregister interval, slot indexing | `Source/Core/InputCommon/ControllerInterface/DualShockUDPClient/DualShockUDPClient.cpp` |
| [`opentrack/opentrack`](https://github.com/opentrack/opentrack) | 5,397 | ISC *(per-file header / `OPENTRACK-LICENSING.txt`)* | Active (`2026-12-24`, `master`) | Accela nonlinear spline-velocity filter with deadzone subtraction & isotropic 3D norm | `filter-accela/ftnoir_filter_accela.cpp`, `accela-settings.hpp`, `OPENTRACK-LICENSING.txt` |
| [`dlaidig/vqf`](https://github.com/dlaidig/vqf) | 337 | MIT | Active (`2026-07-09`, `main`) | Gold-standard 6D/9D magnetic-free IMU fusion (Butterworth accel LP + 3-axis Kalman rest/motion bias est) | `LICENSES/MIT.txt`, `vqf/cpp/vqf.hpp`, `vqf/cpp/vqf.cpp`, issues `#9`, `#25` |
| [`xioTechnologies/Fusion`](https://github.com/xioTechnologies/Fusion) | 1,799 | MIT | Active (`2026-12-01`, `main`) | Modern Madgwick AHRS C library: startup gain ramp, 9:1 accel rejection recovery, overrange soft restart, `FusionBias` (renamed from `FusionOffset`) | `LICENSE.md`, `Fusion/FusionAhrs.h`, `FusionAhrs.c`, `FusionBias.h`, `FusionBias.c`, issue `#298` |
| [`casiez/OneEuroFilter`](https://github.com/casiez/OneEuroFilter) | 299 | BSD-3-Clause | Active (`2026-11-18`, `main`) | Official 1€ filter implementations with **08/2023 filtered-derivative fix** | `python/LICENSE`, `rust/src/lib.rs`, `javascript/OneEuroFilter.js` |
| [`KINN-CH/PhoneWheel`](https://github.com/KINN-CH/PhoneWheel) | 5 | MIT | Active (`2026-09-25`, `main`) | Web PWA phone steering wheel (Forza Horizon 5, ViGEmBus): gravity-minus-linear-accel, 1€, delayed vector-sum cal, `min_press_ms`, failsafe watchdog | `README.md`, `web/js/motion.js`, `oneeuro.js`, `settings.js`, `haptics.js`, `platform.js`, `server/phonewheel/pad.py`, `protocol.py`, `failsafe.py`, `config.py` |
| [`Vishnu868/F1STEER`](https://github.com/Vishnu868/F1STEER) | 2 | *No LICENSE file* *(concepts only)* | Active (`2026-11-30`, `main`) | Android Kotlin + Python receiver phone F1/truck wheel: quaternion swing-twist, 2-step axis cal, multi-turn unwrap, `URGENT_DISPLAY` thread, `elapsedRealtimeNanos` health | `SteeringMath.kt`, `SteeringSensor.kt`, `WheelEngine.kt`, `windows-receiver/f1wheel/engine.py`, `docs/CALIBRATION.md` |
| [`newdevcuri/GyroSteer`](https://github.com/newdevcuri/GyroSteer) | 1 | *No LICENSE file* *(concepts only)* | Active (`2026-08-09`, `main`) | Android Kotlin sim-racing wheel: `maxReportLatencyUs = 0`, `DisplayListener` rotation cache, direct quat→pitch, 1€ parameterized in ms | `app/src/main/java/com/gyrosteer/app/core/GyroInputProcessor.kt` |
| [`tyerbBased/GyroSteeringWheel`](https://github.com/tyerbBased/GyroSteeringWheel) | 1 | MIT | Active (`2026-10-27`, `main`) | Android Kotlin UDP wheel: multi-turn unwrap, `WIFI_MODE_FULL_LOW_LATENCY`, soft-stop haptic hysteresis | `LICENSE`, `android-app/.../MainActivity.kt` |
| [`sovit79/omnipad-gyro-steering`](https://github.com/sovit79/omnipad-gyro-steering) | 0 | MIT | Active (`2026-12-19`, `main`) | Web JS patch fixing landscape `DeviceOrientation` steering via reconstructed screen-frame gravity | `LICENSE`, `patches/gyroEngine.js` |
| [`DevBoiAgru/DriveLinkDesktop`](https://github.com/DevBoiAgru/DriveLinkDesktop) | 7 | MIT | Active (`2026-10-29`, `master`) | C++ UDP → vJoy bridge (BeamNG / Assetto Corsa): simple linear axis mapping reference | `src/dl/platform/windows/vJoyGamepad.cpp` |
| [`teamclouday/AndroidSteering`](https://github.com/teamclouday/AndroidSteering) | 52 | MIT | Stale (`2022-11-12`, `master`) | Legacy Android gravity+magnetometer steering (**anti-pattern reference**) | `Android/.../Motion.java` |
| [`adam10603/AC-Advanced-Gamepad-Assist`](https://github.com/adam10603/AC-Advanced-Gamepad-Assist) | 172 | MIT | Active (`2026-04-18`, `release`) | Gold-standard Assetto Corsa CSP Lua gamepad steering filter: `clampEased`, `SmoothTowards`, faster `centeringRate`, slip/countersteer shaping | `LICENSE`, `ConfigGuide.md`, `.../AGALib.lua`, `.../assist.lua` |
| [`Adudumax/DualSense-Gamepad-Assist`](https://github.com/Adudumax/DualSense-Gamepad-Assist) | 13 | MIT *(upstream notice)* | Active (`2026-07-26`, `main`) | CSP Lua DualSense gyro-steering add-on: `tan(4θ)/4` curve, edge smoothing, FFB cue mix | `licenses/UPSTREAM-MIT-LICENSE.txt`, `.../gyro_input.lua` |
| [`libsdl-org/SDL`](https://github.com/libsdl-org/SDL) | 17,294 | Zlib | Active (`2026-12-26`, `main`) | Exposes raw controller `SDL_SENSOR_GYRO` / `SDL_SENSOR_ACCEL` (minimal fusion; delegates calibration/fusion to app or `GamepadMotionHelpers`) | Public sensor API overview |
| `arthursathish/gyro-remote-gamepad` | 1 | **Closed-source** *(All rights reserved)* | Active (`2026-12-19`, `main`) | **Excluded:** `LICENSE.md` declares closed-source proprietary terms. No code/algorithms extracted. | `LICENSE.md` only |

*Note on Valve / Steam Input:* Valve's implementation is closed-source; public Steam Input documentation defines **Gyro to Joystick (Deflection)** mode specifically for steering wheels/flight yokes (absolute relative angle mapped to stick deflection, distinct from "Gyro to Mouse" rate mode), paired with flat-surface gyro bias calibration.

---

## 2. Extracted Algorithmic Gems & Real Production Constants

### 2.1 Gold-Standard 6D Magnetic-Free IMU Fusion

#### A. `dlaidig/vqf` (MIT) — `vqf/cpp/vqf.hpp` & `vqf.cpp`
Why it dominates 6D handheld fusion: separates strapdown gyro integration (`gyrQuat`), accelerometer inclination correction (`accQuat`), and bias estimation (`bias[3]` via 3×3 Kalman filter with rest **and** motion updates). No magnetometer required for pitch/roll/steering tilt.

Exact default production constants (`VQFParams::VQFParams()`, `vqf.cpp:20-52`):
- `tauAcc = 3.0 s` — 2nd-order Butterworth LPF on accel **in inertial frame** (`f_c = sqrt(2) / (2π · tauAcc) ≈ 0.075 Hz`). Higher = trusts gyro more during flicks/vibrations.
- `motionBiasEstEnabled = true`, `restBiasEstEnabled = true`.
- `biasSigmaInit = 0.5 deg/s`, `biasForgettingTime = 100.0 s` (uncertainty grows `0 → 0.1 deg/s` in 100 s).
- `biasClip = 2.0 deg/s` (clips both innovation error `e` and bias estimate so initial correction cannot corrupt bias).
- `biasSigmaMotion = 0.1 deg/s`, `biasVerticalForgettingFactor = 0.0001` (slowly decays unobservable vertical-axis bias toward 0 when magnet-free).
- `biasSigmaRest = 0.03 deg/s`.
- Rest detector: `restMinT = 1.5 s`, `restFilterTau = 0.5 s`, `restThGyr = 2.0 deg/s`, `restThAcc = 0.5 m/s²` (both gyro deviation norm AND accel deviation norm vs 2nd-order Butterworth reference must stay under threshold, AND each gyro LP axis must be `< biasClip`).
- Singularity guard (`vqf.cpp:146-158`): when `q_w = sqrt((accEarth[2] + 1) / 2) <= 1e-6` (inverted within `0.00011°` of 180°), substitute `[0, 1, 0, 0]`.

#### B. `xioTechnologies/Fusion` (MIT) — `Fusion/FusionAhrs.c` & `FusionBias.c`
*(Note: Modern Fusion renamed `FusionOffset` to `FusionBias`.)*
- **Startup gain ramp** (`FusionAhrs.c:21-26, 78, 200-217`): starts at `INITIAL_STARTUP_GAIN = 10.0` and linearly ramps down to `settings->gain` (default `0.5`) over `STARTUP_PERIOD = 3.0 s`, giving rapid initial leveling without runtime wobble.
- **Acceleration rejection with 9:1 hysteresis** (`FusionAhrs.c:83-92, 226-254`):
  - Threshold stored as `(0.5 * sin(rejectionDeg))²`.
  - During `startup`, accelerometer is never ignored.
  - After startup, if `||halfAccelResidual||² <= threshold`, trigger counter **decrements by `9`**; otherwise **increments by `1`**.
  - If trigger exceeds `rejectionTimeout` (`sampleRate * rejectionTimeout` samples), it enters recovery (`accelerationRecoveryThreshold = 0`) and re-accepts accelerometer until trigger falls back. This prevents transient cornering/flick G-forces from pulling gravity while guaranteeing eventual recovery after sustained acceleration!
- **Overrange soft restart** (`FusionAhrs.c:80-81, 173-194`): if any gyro axis exceeds `0.98 * gyroscopeRange`, triggers `SoftRestart` preserving output quaternion while resetting startup ramp.
- **Runtime bias tracker (`FusionBias.c:19-28, 57-83`)**:
  - `CUTOFF_FREQUENCY = 0.02 Hz` (first-order HPF leak when stationary).
  - `stationaryThreshold = 3.0 deg/s` (all 3 axes must stay below).
  - `stationaryPeriod = 3.0 s` (reset timer to `0` immediately on any exceed).
- **Convention note:** `FusionAhrsUpdateNoMagnetometer` zeroes heading during startup; `FusionAhrsSetSamplePeriod(ahrs, dt)` allows slight clock-rate compensation, though `startupGainRate` and `rejectionTimeout` are computed from configured `sampleRate` — so keep `dt` close to nominal.

#### C. `JibbSmart/GamepadMotionHelpers` (MIT) — `GamepadMotion.hpp`
Designed specifically for handheld game controllers (gyro in `deg/s`, accel in `g`, Y-up convention):
- **Frame-rate independent exponential smoothing** using `exp2f(-dt / halfTime)`.
- **Shakiness-gated gravity correction** (`GamepadMotionSettings`, `GamepadMotion.hpp:189-216`):
  - `ShortSteadinessHalfTime = 0.25 s`; `Shakiness = max(Shakiness * decay, ||accel - SmoothAccel||)`.
  - `GravityCorrectionShakinessMinThreshold = 0.01 g`, `MaxThreshold = 0.4 g`.
  - `GravityCorrectionStillSpeed = 1.0`, `ShakySpeed = 0.1` (10× slower gravity pull when shaken!).
  - **Proportional gyro-rate cap:** gravity correction speed is clamped to `max(angleSpeed * 0.1, 0.01)` unless residual exceeds `0.05..0.25 g` — prevents gravity correction from fighting fast flicks OR producing visible drift while resting.
- **Hybrid auto-calibration (`Stillness | SensorFusion`)**:
  - Stillness min window: `MinStillnessSamples = 10`, `MinStillnessCollectionTime = 0.5 s`, `MinStillnessCorrectionTime = 2.0 s`, adaptive `MinDeltaGyro`/`MinDeltaAccel` noise floor that climbs at `0.1/s` when confidence `< 1`, `MaxStillnessError = 2.0`, `EaseInTime = 3.0 s`, `HalfTime = 0.1 s * Confidence`.
  - SensorFusion cross-check: compares smoothed gyro velocity against angular velocity implied by `accelNorm × prevAccelNorm`; rejects if gyro angular accel `> 20 deg/s²` (`SensorFusionAngularAccelerationThreshold = 20.0`), eases in over `3.0 s`, and **zeroes correction weight on any axis aligned with gravity (`|normal[i]| > 0.7`)** so unobservable yaw is never corrupted!
- **Space note from README**: For handhelds where the screen moves with the device (phones, Switch, Steam Deck), **local-space / screen-normal relative twist** is preferred over world-space aiming.

---

### 2.2 Signal Conditioning & Low-Latency Nonlinear Filters

#### A. `casiez/OneEuroFilter` (BSD-3-Clause) — `rust/src/lib.rs`, `javascript/OneEuroFilter.js`
- Standard adaptive LPF: `tau = 1 / (2π · cutoff)`, `alpha = 1 / (1 + tau / dt)`, `cutoff = minCutoff + beta · |dx_hat|`.
- **CRITICAL 08/2023 Upstream Fix** (`rust/src/lib.rs:5-6, 127-130`): Estimate the derivative from the **last *filtered* value**, NOT the last raw value:
  `dvalue = (value - x.last_filtered_value()) * freq`.
  Using the raw difference amplifies sensor spikes into artificial cutoff jumps (jitter leak).
- **Guard rule** (`rust/src/lib.rs:17-23`): clamp `alpha` to `(0, 1]`, falling back to `0.5` if invalid; guard `dt <= 0` so variable-rate timestamps never divide by zero or invert filter direction.
- **Production parameter spread across real steering-wheel repos** (huge insight — notice why cursor defaults feel laggy for steering!):

| Repo | Input units | `minCutoff` (Hz) | `beta` | `dCutoff` (Hz) | Notes |
|---|---|---:|---:|---:|---|
| `KINN-CH/PhoneWheel` (`motion.js:12-20`) | degrees | `12 · 2^(-s/2)` (`6.0` at default `s=2`; `0.4..8.5`) | **`0.4`** | **`8.0`** | Explicitly raised `dCutoff` from 1→8 Hz and `beta` to 0.4 so speed reacts in 1–2 frames! |
| `newdevcuri/GyroSteer` (`GyroInputProcessor.kt:89-103, 250-266`) | normalized `[-1,1]` | `1/(2π·0.022) ≈ 7.23` (`smoothingMs=22 ms`) | **`1.6`** | `1/(2π·0.020) ≈ 7.96` | Clean ms-based UI knob; `dt` baseline reset if `dt <= 0 || dt > 0.25 s`. |
| `Vishnu868/F1STEER` (`SteeringMath.kt:132`, `WheelEngine.kt:39`) | degrees | `8.0 → 0.6` (`5.78` at `s=0.3`) | `0.03` | `1.0` | Notice lower `beta`/`dCutoff` gives calmer wheel feel at cost of slower initial turn-in vs PhoneWheel. |

*Takeaway for FlipPad:* Defaulting `dCutoff = 1.0 Hz` and tiny pointer-tuned `beta` causes **turn-in sluggishness** when initiating a chicane or counter-steer. Raise **`dCutoff` to `6–8 Hz`** and scale `beta` to match the signal units (`~0.08–0.4 Hz/(deg/s)` for degrees, or `~1.2–2.0 Hz/(unit/s)` for normalized `[-1,1]`).

#### B. `opentrack/opentrack` (ISC) — `filter-accela/ftnoir_filter_accela.cpp` & `accela-settings.hpp`
Accela is beloved in flight/sim racing head-tracking because it delivers rock-solid rest stability with near-zero lag on fast movements:
- **Continuous deadzone subtraction** (`ftnoir_filter_accela.cpp:108-113`): when `|d| > dz`, subtract `copysign(dz, d)` (no step jump at deadzone edge!); else `0`.
- **Normalized input delta**: `scaledDelta = d / rot_smoothing`.
- **Nonlinear piecewise gain spline** (`accela-settings.hpp:24-32`, exact rotation table `(scaledDelta → deg/s)`):
  `{0.5 → 0.4}, {1.0 → 1.5}, {1.5 → 8}, {2.5 → 35}, {5.0 → 100}, {8.0 → 200}, {9.0 → 300}`.
- **Production default knobs** (`accela-settings.hpp:51-54`): `rot_smoothing = 1.5` (range `0.05..2.5`), `rot_deadzone = 0.03°` (range `0..0.2°`).
- **Wrap-safe delta** (`ftnoir_filter_accela.cpp:106, 152-153`): wraps angular delta to `[-180°, +180°]` before spline lookup and after integration.
- **How to adapt for FlipPad**: Use a 1D version of Accela's `(error → rate)` curve as an optional **"Sim Smooth / Zero-Tremor"** mode on top of the steering angle — near-zero micro-tremor moves at `0.4 deg/s` (effectively frozen!) while a `15°` counter-steer whip moves at `300+ deg/s` (instant catch!). Note: always cap single-tick step to `|raw - last|` so Euler integration `output += rate * dt` cannot overshoot!

#### C. `JibbSmart/JoyShockMapper` (MIT) — `main.cpp:57-60, 2471-2507`
- **Smoothing defaults**: `gyro_smooth_time = 0.125 s`, `gyro_smooth_threshold = 0.0 deg/s` (uses `threshold/2` to `threshold` soft transition band for multi-sample smoothing).
- **Tightening (`gyro_cutoff_speed` + `gyro_cutoff_recovery`)** (`main.cpp:2483-2507`): soft linear ramp from `0` at `speed` to `1.0` at `recovery` (if `recovery > speed`): `factor = clamp((|ω| - speed) / (recovery - speed), 0, 1)`. Zeroes ultra-low noise rates without a hard click. *(Best for gyro rate/aiming; for steering angle, prefer Accela or OneEuro + small deadzone so slow sweeping turns aren't deadened.)*

#### D. `Schmaldeo/DS4Windows` (GPL-3.0, concepts only) — `Mouse.cs:525-615`, `DS4Sixaxis.cs:37-39, 179-182`
- **Sub-threshold power jitter attenuation** (`Mouse.cs:525-542`): below threshold `T = 2`, scales gently with `sign(x) · (|x|/T)^1.408 · T` instead of hard-zeroing — softens micro-noise around center without creating a flat dead spot.
- **Anti-deadzone remapping** (`Mouse.cs:607-615`): `out = (1 - antiDz) · ratio + antiDz` (only when `ratio != 0`), countering games with forced un-disableable inner stick deadzones (note: combine with a real inner deadzone so noise doesn't jump straight to `antiDz`!).
- **DS4 hardware units** (`DS4Sixaxis.cs:37-39`): `16 LSB/(deg/s)` and `8192 LSB/g`. Continuous cal uses `3 × 5000 ms` rolling windows.

---

### 2.3 Phone-as-Steering-Wheel Implementations & Real Tuning Constants

| Repo | Orientation Source & Angle Math | Full Lock Default (Range) | Deadzone | Curve / Expo | Smoothing | Calibration UX | Transport / Failsafe |
|---|---|---|---|---|---|---|---|
| **`KINN-CH/PhoneWheel`** (MIT) | Web `DeviceMotion`: `gravity = accelerationIncludingGravity - acceleration` (falls back to α=0.2 LP accel); `atan2(gy, gx)` in screen plane; flat guard `planar² < 0.3²·total²` | **±45°** (`20..90°`) | `0.5°` (rescaled) | `pow(s, curve)`, default `1.0` (`0.5..2.5`) | 1€ (`minCutoff=6 Hz` at s=2, `beta=0.4`, `dCutoff=8 Hz`) | **600 ms delay** (thumb settles after tap!) + **300 ms gravity-vector sum** (no ±180° wrap!), min 5 samples | 12 B binary WS on change; `max(-32767, steer)` symmetric `i16`; `min_press_ms=60 ms`; `failsafe=300 ms` |
| **`Vishnu868/F1STEER`** (no license) | Android `GAME_ROTATION_VECTOR` → `rel = neutral.conj() * current` → **body-frame swing-twist** `2·atan2(dot(v, axis), w)` (with `w<0` flip) + **multi-turn unwrap** (`±1800°` max) | Presets: **60°** (Sens), **90°** (Bal), **120°** (Smooth), **540°** (Truck) | `1%`, `2%`, `3%`, `0%` (rescaled) | `1.0`, `1.3`, `1.6`, `1.0` | 1€ (`8→0.6 Hz`, `beta=0.03`, `dCutoff=1.0`) | Saved neutral quat + **2-step axis calibration wizard** (turn right ≥20–30°, extract `v.normalized()`!) | UDP 250 Hz PC output loop; `F_ACTIVE` only if foreground + sensor healthy (`<250 ms` gap on `elapsedRealtimeNanos`) |
| **`newdevcuri/GyroSteer`** (no license) | Android `GAME_ROTATION_VECTOR` direct quat→native pitch `asin(-2(qy·qz + qx·w))` × cached `DisplayListener` sign (`ROT_270→+1, ROT_90→-1`) | **±90°** ÷ `sensitivity` | `5%` (rescaled) | `expo=0.25` → `pow(|n|, 1 + 2·e)` = `1.5` | 1€ (`22 ms` resting τ ≈ 7.2 Hz, `resp=1.6`, `derivTau=20 ms`) | Deferred `recenterPending` on next real sensor sample | `maxReportLatencyUs=0`, `4000 µs` period, `URGENT_DISPLAY` thread; emits only if `Δ > 0.00025` (`1/4000`) |
| **`tyerbBased/GyroSteeringWheel`** (MIT) | Android `GAME_ROTATION_VECTOR` swing-twist + multi-turn unwrap *(has frame-mismatch bug — see §4!)* | **±90°** (`30..3000°`!) | `2°` | Linear | Fixed EMA `α = (100-40)/100 = 0.6` | Instant button zero | ASCII UDP 100 Hz; `WIFI_MODE_FULL_LOW_LATENCY`; haptic lock-stop (`+1°` on, `-3°` off) |
| **`sovit79/omnipad-gyro-steering`** (MIT) | Web `DeviceOrientation` → reconstructs gravity `(sin(γ)cos(β), -sin(β))`, rotates by `screen.orientation.angle`, `asin(sx)` | **±35°** ÷ `sensX` | None | Linear | None on steer (`α=0.35` only on aim) | Captures `gammaZero` on first sample / reset | Streams 6-axis motion to PC (watch axis-map bug in §4!) |
| **`teamclouday/AndroidSteering`** (MIT) | `TYPE_GRAVITY` + `TYPE_MAGNETIC_FIELD` → `getRotationMatrix` → `asin(sin(p)/cos(r))` *(anti-pattern!)* | — | — | — | None | Manual | `SENSOR_DELAY_GAME` + `Thread.sleep(5)` |

**Bonus real-game tip (`PhoneWheel/README.md:91-97`):** Forza Horizon 5 recommends **in-game Steering Deadzone Inside = 0, Outside = 100, Linearity = 50 (linear), Steering = Simulation**, and disabling Steam Input so double-curves/double-deadzones don't stack.

---

### 2.4 Sim-Racing Gamepad Steering Assist Gems

#### A. `adam10603/AC-Advanced-Gamepad-Assist` (MIT, 172★) — `AGALib.lua`, `assist.lua`, `ConfigGuide.md`
Even though FlipPad cannot read game tire slip telemetry over XInput/DSU, AC-AGA's **input-stage shaping primitives** are pure gold:
- **Parabolic soft-clamp (`AGALib.lua:51-71`, `clampEased`)**: smoothly cushions approaching `-1.0` / `+1.0` lock with a quadratic fillet over `easingWindow` instead of hitting a sharp digital wall.
- **Hybrid linear+exponential slew limiter (`AGALib.lua:319-341`, `SmoothTowards`)**:
  - `adjustedRate = (|err|·(1 - L²) + L²) · rate_scaled` where `L = linearity` (`0.13` for steering!).
  - When far from target (`|err|` large, e.g., catching a slide), moves aggressively; when close (`|err|` small), slows smoothly with zero overshoot (`min(|err|, dt · adjustedRate)`).
  - Real defaults (`assist.lua:76-83, 207-208`): `rate = 7.0`, `linearity = 0.13`, `steeringRate = 0.5`, AC game `STEER_GAMMA = 1.4` (`140%`), `STEER_DEADZONE = 0.12` (for physical sticks — gyro needs far less!).
- **Asymmetric fast return-to-center (`assist.lua:723-734`)**: when `|rawSteer| < |state|` with same sign, **OR when crossing zero to counter-steer** (`sign(rawSteer) != sign(state)`), boosts rate by `centeringRate = (r · 0.5 + 0.25) / r` whenever `r < 0.5`! At `r = 0.25`, centering & counter-steer reversal is **1.5× faster** than turn-in!
- **Speed-sensitive rate scaling concept (`assist.lua:598-601`)**: illustrates why low-rate smoothing feels heavier as speed rises. *(FlipPad lacks car speed over XInput, so keep turn-in smoothing light and counter-steer asymmetry high.)*

#### B. `Adudumax/DualSense-Gamepad-Assist` (MIT upstream notice) — `gyro_input.lua`
- **Progressive `tan` curve (`gyro_input.lua:43`)**: `tan(angle * 4) / 4` gently steepens near lock while staying linear near center. *(Watch out: explodes if `|angle| ≥ π/8 ≈ 0.39 rad` — clamp input before `tan` or use a safer cubic/power curve!)*
- **Dynamic edge smoothing (`gyro_input.lua:44-45`)**: applies slightly heavier smoothing (`edgeLag = 0.9 * saturate(|steer| * 4)`) when holding high steering angles near lock, reducing wrist-strain tremor mid-corner while keeping center sharp.
- **Velocity-opened lag (`gyro_input.lua:38-41`)**: drops smoothing lag from `0.95 → 0.5` via cubic ramp on fast turning rate.

---

### 2.5 DSU v1001 Protocol & Emulator Client Rules

From `v1993/cemuhook-protocol/README.md` (Unlicense), `BetterJoy/UpdServer.cs` (MIT), `DS4Windows/UdpServer.cs` (GPL-3.0), and `dolphin-emu/dolphin/DualShockUDPClient.cpp` (GPL-2.0+):

- **Header & packet layout**: 16-byte header (`DSUS`/`DSUC`, version `1001` u16 LE, payload length u16 LE excluding header, CRC32 over full packet with CRC bytes zeroed, `serverId` u32 LE) + 4-byte message type (`0x100000` version, `0x100001` port info, `0x100002` pad data, unofficial `0x110001`/`0x110002` rumble). Total `PadDataRsp` = **100 bytes**.
- **Exact units**: sticks `0..255` (`128` neutral, **Y+ upward!**), triggers `0..255`, accel in **g** (`1 g ≈ 9.80665 m/s²`), gyro in **deg/s** (NOT rad/s!).
- **Motion timestamp (offset 48 from payload, `uint64` LE)**: **microseconds (µs)** monotonic. Spec explicitly states: *"update only with accelerometer (but not gyro only) changes"*. If a server sends duplicate unchanged frames at 250 Hz, advance timestamp **only when new IMU sample arrives** (otherwise emulators see `dt = 0` or falsely integrate stale angular velocity across repeated frames!).
- **Dolphin exact sign mapping** (`DualShockUDPClient.cpp:570-585`):
  - `Accel Up` = `-accelY`, `Accel Down` = `+accelY`
  - `Accel Left` = `+accelX`, `Accel Right` = `-accelX`
  - `Accel Forward` = `+accelZ`, `Accel Backward` = `-accelZ`
  - `Gyro Pitch Up` = `+pitch`, `Gyro Roll Right` = `+roll`, `Gyro Yaw Right` = `+yaw` (converted deg/s → rad/s internally).
- **Client lifecycle**: Dolphin re-registers every `1 s` and drops unresponsive servers after `1 s`. Unofficial rumble spec expects servers to auto-zero rumble motors after ~`5 s` silence.
- **Slot indexing quirk**: Ryujinx uses 0-based slot IDs; Cemu/Dolphin UIs display 1–4 but send `0..3` on the wire.

---

### 2.6 Android & Web Browser IMU Production Fixes

From `GyroSteer`, `F1STEER`, `GyroSteeringWheel`, `PhoneWheel`, and `OmniPad`:
1. **Android `maxReportLatencyUs = 0` is load-bearing** (`GyroSteer/GyroInputProcessor.kt:159-165`): omitting it lets OEM sensor hubs silently FIFO-batch `TYPE_GAME_ROTATION_VECTOR` into 20–50 ms bursts.
2. **Android dedicated urgent thread** (`GyroSteer` & `F1STEER`): `HandlerThread("...", Process.THREAD_PRIORITY_URGENT_DISPLAY)` removes UI/Compose/Choreographer queue jitter from sensor callbacks.
3. **Android `HIGH_SAMPLING_RATE_SENSORS` + 4000 µs period** (`F1STEER`, `GyroSteer`): requests ~250 Hz on Android 12+; OS safely clamps to hardware max.
4. **Android `elapsedRealtimeNanos()` vs `SensorEvent.timestamp`** (`F1STEER/SteeringSensor.kt:54-58`): never assume `event.timestamp` shares the exact epoch of `System.nanoTime()` or `elapsedRealtimeNanos()` on every OEM HAL — use `event.timestamp` *only* for inter-sample `dt`, and use `SystemClock.elapsedRealtimeNanos()` for watchdog health checks (`< 250 ms` gap)!
5. **Android `DisplayListener` cached rotation** (`GyroSteer/GyroInputProcessor.kt:129-133, 307-318`): never call `defaultDisplay.rotation` per sensor sample (Binder IPC jitter!). Cache `ROTATION_90` vs `ROTATION_270` in a `DisplayListener`.
6. **Android `WIFI_MODE_FULL_LOW_LATENCY`** (`GyroSteeringWheel/MainActivity.kt:349-354`): API 29+ Wi-Fi lock prevents Wi-Fi power-save sleep coalescing UDP packets into 100 ms bursts.
7. **Web gravity extraction without drift** (`PhoneWheel/motion.js:61-75`): on iOS WebKit / browsers providing linear `event.acceleration`, compute `gravity = accelerationIncludingGravity - acceleration` (already OS-fused!); fall back to low-pass (`α=0.2`) only when `acceleration.x === null`.
8. **Web landscape axis fix** (`OmniPad/gyroEngine.js:152-167`): naive `DeviceOrientation.gamma` breaks in landscape! Reconstruct gravity from `(β, γ)` and rotate by `screen.orientation.angle` (`0/90/180/270`) — or better yet, compute `atan2(gy, gx)` from `DeviceMotion` gravity in the screen plane (pitch-immune!).
9. **Web iOS 13+ permission & iOS 18+ haptics** (`PhoneWheel/haptics.js`, `OmniPad/gyroEngine.js`): request `DeviceMotionEvent.requestPermission()` strictly inside a user-gesture handler; on iOS Safari (no `navigator.vibrate`), hidden `<input type="checkbox" switch>` click gives a light haptic tick on tap release.

---

## 3. Top 12 Concrete Patterns FlipPad Should Adopt

Mapped cleanly to **Android Kotlin**, **Web JS (`windows-companion-rs/web/app.js`)**, and **Windows Rust Companion (`windows-companion-rs`)**.

| # | Pattern | Source Inspiration | Android Kotlin | Web JS | Rust Companion |
|---:|---|---|---|---|---|
| 1 | **Disable sensor FIFO batching + dedicated urgent thread** | `GyroSteer`, `F1STEER` | `registerListener(..., 4_000, 0, Handler(urgentThread.looper))` on `HandlerThread(..., THREAD_PRIORITY_URGENT_DISPLAY)` | `{ passive: true }` listeners; never gate sampling on `requestAnimationFrame` | Keep Win32 high-res timer decoupled from WS/UI locks |
| 2 | **Use magnetic-free 6D fusion + swing-twist in body frame** | `F1STEER`, `dlaidig/vqf`, `Fusion` | Prefer `TYPE_GAME_ROTATION_VECTOR` (or raw `GYRO_UNCALIBRATED` + `ACCEL` fed to VQF/Fusion); compute `rel = neutral.conj() * q` and `2·atan2(dot(v, axisBody), w)` with `w < 0` double-cover flip | Use `DeviceMotion` `g = accelInclG - accel` with `atan2(gy, gx)` (pitch-immune, drift-free) + `FLAT_RATIO = 0.3` guard | Forward raw calibrated IMU (deg/s, g) cleanly on DSU without re-running mismatched Euler math |
| 3 | **One-button delayed vector-sum center + optional 2-step axis wizard** | `PhoneWheel`, `F1STEER` | Wait `400–600 ms` after tap (thumb settles) then average quat/gravity over `200–300 ms`; add optional "turn right 90°" axis calibration for tilted/couch/mount holds | Wait `600 ms`, average `(gx, gy)` vectors over `300 ms` (never average raw angles near ±180°!), min 5 samples | Clear/re-seed filter + unwrap state on recenter signal |
| 4 | **Fix 1€ derivative & racing-tune `beta` / `dCutoff`** | `casiez/OneEuroFilter` (08/2023), `PhoneWheel`, `GyroSteer` | Derivative from `(x - lastFiltered) / dt`; default `minCutoff = 5.5–7.2 Hz`, **`dCutoff = 8.0 Hz`**, unit-matched `beta` (`0.15–0.4` deg mode, `1.6` norm mode) | Same 08/2023 filtered-derivative 1€ with `dCutoff = 8 Hz`, `beta = 0.4` (deg) | Optionally apply 1€ in Rust only if phone sends raw angle — **never double-filter!** |
| 5 | **Asymmetric counter-steer & return-to-center speed** | `AC-AGA` (`assist.lua:723-734`) | When `|raw| < |filt|` (returning to center) or `sign(raw) != sign(filt)` (counter-steer snap), boost cutoff/slew by `1.5×`–`2×` | Same sign-reversal & centering boost inside JS filter | Preserve instant reversals in Rust resampler (zero sluggish EMA lag across zero-crossing!) |
| 6 | **Hybrid stillness + gravity-cross-check auto-calibration** | `GamepadMotionHelpers`, `vqf`, `FusionBias` | Only update gyro bias when *both* gyro/accel variance stay flat (`1.5–2.0 s`) AND accel-implied rotation agrees (`|normal[i]| <= 0.7`), with manual reset always available | Rely on OS-fused `g - a` (immune to bias drift); avoid naive stillness zeroing during long sweeping turns | Never auto-zero DSU gyro during steady slow turns (e.g. banking ovals) |
| 7 | **Shaped lock angle, tiny rescaled deadzone, parabolic soft-stop** | `PhoneWheel`, `F1STEER`, `AC-AGA`, `DS4Windows` | Default racing lock **`±45°–60°`** (Sim `±90°`, Kart `±35°`, Truck `±540°` w/ body-frame unwrap); continuous rescaled deadzone `0.5°–1.5°` (or DS4W power-comp `(|x|/T)^1.4` instead of hard 0); optional `clampEased` near ±1.0 | Same defaults (`±45°`, `0.5°` dz, `curve = 1.0–1.4`) | Clamp `i16` to **`[-32767, +32767]`** (never `-32768` asymmetry!) |
| 8 | **Accela-style optional micro-tremor suppression (dead-quiet straights)** | `opentrack` `filter-accela` | Optional preset: subtract small deadzone, map `|err|` through Accela nonlinear velocity spline capped to `|err|/dt` so resting hand tremor is frozen while whips snap instantaneously | Same optional curve in Web JS | Keep Rust companion pass-through on already-filtered steering |
| 9 | **Cache `DisplayListener` rotation + lock landscape orientation + Wi-Fi low-latency** | `GyroSteer`, `GyroSteeringWheel` | Cache `ROTATION_90`/`ROTATION_270` via `DisplayListener`; acquire `WIFI_MODE_FULL_LOW_LATENCY` while streaming | Check `screen.orientation.angle` (fallback `window.orientation`) on `orientationchange`; warn users if unlocked | Keep UDP socket non-blocking / `SIO_UDP_CONNRESET` disabled on Windows |
| 10 | **Haptics/rumble-to-gyro decoupling** | `PhoneWheel`, `GyroSteeringWheel`, `AC-AGA` | Gate/freeze gyro spike or transiently lower `tauAcc`/raise cutoff for `20–40 ms` during phone vibrator bursts; prefer light ticks over continuous lock-stop buzz | Warn/toggle rumble on Android Web (`CAN_VIBRATE`) to avoid motor buzz injecting steering wobble | Only send rumble transitions (`level` delta); auto-zero DSU rumble after `5 s` silence |
| 11 | **Correct DSU v1001 timestamps, units, and Dolphin axis signs** | `cemuhook-protocol`, `dolphin`, `BetterJoy` | Send physical `deg/s` and `g` with hardware `event.timestamp / 1000` (µs) | Ensure `rotationRate` axis order (`beta/gamma/alpha` → pitch/roll/yaw) matches landscape sign | Advance DSU `timestamp_us` **only on new IMU samples** (not repeated 250 Hz ticks!), match Dolphin sign convention, verify CRC32 with zeroed CRC field |
| 12 | **Uniform-dt resampling + separate watchdog clock + failsafe** | `dlaidig/vqf#9`, `F1STEER`, `PhoneWheel` | Use `event.timestamp` for `dt` (guard `dt <= 0 \|\| dt > 0.25 s`) and `elapsedRealtimeNanos()` for `<250 ms` sensor-health watchdog; drop pure-noise emits below `0.00025` | Timestamp packets with `performance.now()` (`event.timeStamp` varies across browsers!) | If running VQF in Rust, **resample jittery UDP packets onto uniform 250 Hz grid first**; neutralize ViGEm pad after `300 ms` silence & keep button taps `>= 60 ms` |

---

## 4. Real-World Traps & Anti-Patterns (From OSS Source, Issues & PRs)

1. **VQF explodes or mismatches coefficients under variable `dt`** — [`dlaidig/vqf#9`](https://github.com/dlaidig/vqf/issues/9): Daniel Laidig explicitly confirmed VQF cannot take arbitrary per-sample `dt` because its 2nd-order Butterworth LP filters precompute fixed-rate coefficients. *Fix:* Resample onto a uniform clock (e.g., 200–250 Hz) before VQF, or use `Fusion`/`GamepadMotionHelpers` when feeding irregular OS callbacks.
2. **Wrong IMU units silently destroy orientation** — [`dlaidig/vqf#25`](https://github.com/dlaidig/vqf/issues/25): Even at 38°/s, feeding deg/s instead of rad/s (or wrong `Ts`) causes 40°+ tracking errors. Note the **ecosystem split**: VQF takes **`rad/s` & `m/s²`**, while `GamepadMotionHelpers`, `Fusion`, and `DSU v1001` take **`deg/s` & `g`**. Always unit-tag types!
3. **DSU server repeats stale timestamp or advances it without new IMU data** — `cemuhook-protocol/README.md` (offset 48) & emulator reports: Repeating identical samples with advancing timestamps breaks client integration; sending `ms` instead of `µs` causes wild camera/wheel snaps. Also note **BetterJoy `UpdServer.cs:183`** bug: indexes `controllers[i]` instead of `controllers[currRequest]` during `DSUC_ListPorts`!
4. **Swing-twist axis frame mismatch** — `tyerbBased/GyroSteeringWheel/MainActivity.kt:526-532`: Computes `rel = qCal⁻¹ * q` (which lives in the **calibrated body frame**) yet dots `rel.xyz` against `nWorld = rotate(qCal, axisVec)` (which lives in the **world frame**)! Always dot `rel.xyz` against the **body-frame** steering axis (`F1STEER/SteeringMath.kt:53-65`).
5. **Unclamped `asin()` produces `NaN` poison in quaternion/Euler filters** — `BetterJoy/MadgwickAHRS.cs:148`: `Math.Asin(2f * (q0*q2 - q3*q1))` lacks `[-1, 1]` clamp; one floating-point `1.0000001` permanently poisons the output filter with `NaN`. Always clamp before `asin`/`acos` and guard `isFinite()`.
6. **Stillness auto-calibration eats slow sweeping turns** — `GamepadMotionHelpers/README.md`: Long steady-rate cornering (oval banking, sweepers) gets misclassified as gyro bias by pure stillness detectors, making steering feel like it suddenly "dies" mid-corner. Combine stillness with accel cross-check and expose manual recenter.
7. **Hardware FIFO batching silently adds 20–50 ms bursts** — `GyroSteer/GyroInputProcessor.kt:40-44, 159-165`: High average Hz looks healthy in diagnostics while frames actually arrive in bursty clumps! Always pass `maxReportLatencyUs = 0`.
8. **Legacy magnetometer + Euler `getOrientation()` singularity** — `teamclouday/AndroidSteering/Motion.java:162-177`: Magnetic interference from PCs/speakers/desks shifts zero-center randomly, and `asin(sin(pitch)/cos(roll))` blows up when tilted upright. Never use `TYPE_MAGNETIC_FIELD` for racing steering!
9. **Web `DeviceOrientation.gamma` breaks in landscape & `event.rotationRate` axis confusion** — `OmniPad/gyroEngine.js:77-79, 145-167`: Raw `gamma` does not equal steering-wheel roll in landscape (mixes `beta`/`gamma`), and forwarding `rot.beta/gamma/alpha` blindly without checking `screen.orientation.angle` flips/swaps pitch & roll between landscape-left and landscape-right.
10. **Pre-2023 OneEuro raw derivative spike + low `dCutoff` lag** — `casiez/OneEuroFilter/rust/src/lib.rs` & `PhoneWheel/motion.js:17-20`: Using `(raw - prevRaw)/dt` turns hand tremor spikes into false "fast motion" bursts that defeat smoothing; conversely, leaving `dCutoff = 1 Hz` makes rapid turn-ins start 100+ ms late. And remember `PhoneWheel/settings.js:39-40`: bump saved-settings schema version when rescaling filter parameters so old persisted values don't re-introduce lag!
11. **Sustained acceleration pulls naive gravity filters** — [`xioTechnologies/Fusion#298`](https://github.com/xioTechnologies/Fusion/issues/298): Aggressive flicks/whips or continuous vehicle acceleration (if using phone in a car/rig) bias gravity unless accel rejection + recovery timeout are enabled.
12. **Asymmetric `-32768` XInput `i16` & per-frame haptic motor feedback** — `PhoneWheel/protocol.py:111` clamps `i16` to `±32767` (avoiding `-32768` left-bias); `GyroSteeringWheel` runs continuous motor vibration right at `maxAngle + 1°`, feeding mechanical buzz straight back into the MEMS gyro.
13. **Double deadzone / double curve stacking** — `PhoneWheel/README.md:91-97` & `AC-AGA`: Stacking FlipPad deadzone/curve + Steam Input + game deadzone/linearity kills micro-corrections on straights and makes center feel numb then twitchy. Recommend in-game deadzone = `0`, linearity = linear, Steam Input off, and keep FlipPad's default `curve` near `1.0–1.3`.
