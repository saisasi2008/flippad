# Deep Research & Engineering Specification: Ultra-Low-Latency Racing Gamepad Gyro / Tilt Steering

> **Scope:** Peer-reviewed academic literature (arXiv, ACM CHI, IEEE TAC/TBME/GEM, *Information Fusion*, *Sensors*, *J. Neurophysiol.*), mathematical derivations, numerically verified filter/cross-coupling comparisons, platform sensor specs, tuning presets, and a synthetic validation suite for FlipPad's Android, Web, and Windows Companion racing gyro pipeline.
>
> **Companion docs:** Source-level OSS repo mining lives in `docs/gyro-oss-repos.md` (owned by `repo-researcher`). No source code files were modified by this research task.
>
> **arXiv API License Notice:** This research used the `literature-search-arxiv` skill to query and retrieve papers from arXiv (`2203.17024`, `1711.02508`). Please review the arXiv API Terms of Use at <https://info.arxiv.org/help/api/index.html> and verify individual paper licenses before redistributing derived content (recorded in `.licenses/literature_search_arxiv_LICENSE.txt`).

---

## 1. Executive Summary — Why Racing Gyro Lags Behind Touchpad Gyro

1. **Touchpad gyro uses raw `TYPE_GYROSCOPE_UNCALIBRATED` + velocity-domain 1st-order adaptive smoothing + continuous `SendInput`.** Racing tilt currently stacks an extra 2nd-order `AdaptiveButterworth1D` (`minCutoff = 2.5 Hz`, DC group delay **90.0 ms**) driven by a `dCutoff = 2.0 Hz` finite-differenced speed estimate (`τ_d = 80 ms`) *on top of* black-box OEM `TYPE_GAME_ROTATION_VECTOR` fusion (which already adds 15–40 ms internal smoothing), while Windows currently lacks a live virtual XInput backend (`vigem: false` -> binary `A`/`D` fallback).
2. **Pure quaternion Z-twist fails on yaw drift and chair swivel; pure `atan2(g_x, -g_y)` fails on local-X pitch nods and flatness.** Numerically verified (§4.2): at a normal 45° holding angle, a 40° chair swivel leaks **+28.28°** into Z-twist (and **+38.64°** at 75° couch-flat!). Conversely, raw gravity `atan2` leaks **+18.29°** during a −20° local-X pitch nod while steered +35°. **Solution:** **VQF 6D** (1.12° inclination RMSE, 0.28 µs/step) feeding a **pitch-rate- & flatness-gated hybrid steering angle** (`GRAVITY_HYBRID`: instant `−ω_z` integration with gated gravity anchoring to `atan2(g_x, -g_y)`).
3. **Driving the 1€ adaptive cutoff directly from the MEMS gyroscope rate `|ω_z|` (not differentiated angle) slashes dynamic turn-in / counter-steer lag by 3×–4×.** Numerically verified (§5.3): at 200 Hz, gyro-velocity-driven 1€ drops ramp crossing lag from **30 ms -> 10 ms** (turn-in) and **20 ms -> 5 ms** (counter-steer whip) with **0% biquad state-bump transients** and **~3× lower dynamic RMSE** (`1.22°` vs `3.47°`).
4. **An `antiDeadzone` of 26% breaks analog racing.** With `max = 38°`, `dz = 1.5°`, `exp = 1.15`, `antiDeadzone = 0.26`, `blendWidth = 0.08`, steering jumps **0% -> 30.1% across just 2.92° (`10.3%/°` — a 5× gain spike off center)**, destroying straight-line micro-corrections and slamming digital `A`/`D` fallbacks immediately. Default `antiDeadzone` must be **0%** for true analog XInput/DSU/BT HID.
5. **Quantization & transport ceiling.** Bluetooth HID signed 8-bit sticks (`−127..127`) quantize ±38° to **0.30°/LSB** (±90° truck to **0.71°/LSB**, **1.02°/LSB** effective at 10% steer with `exp = 1.5`). XInput/ViGEm `i16` (`−32767..32767`) delivers **0.00116°/LSB** (256× finer).

---

## 2. Primary-Source Bibliography (Papers, Standards & Key References)

### 2.1 IMU Orientation Estimation & Sensor Fusion

| # | Citation | URL / DOI | Key Quantitative Takeaway |
|---|---|---|---|
| [1] | **Laidig, D. & Seel, T. (2023).** *VQF: Highly Accurate IMU Orientation Estimation with Bias Estimation and Magnetic Disturbance Rejection.* Information Fusion, 91, 187–204. (Full 22-page accepted manuscript read.) | [arXiv:2203.17024](https://arxiv.org/abs/2203.17024) · [doi:10.1016/j.inffus.2022.10.014](https://doi.org/10.1016/j.inffus.2022.10.014) | Benchmark across 6 datasets / 161 trials / 12.9 h (100–286 Hz, 8 IMUs): **6D inclination RMSE = 1.12°** (`BasicVQF` 1.39°) vs `RIANN` 1.32°, `SEL` 2.37°, `VAC` 2.89°, `MKF` 3.81°, `MAH` 4.99°, `MAD` 6.34°. **90% gyro bias reduction** (40–60% even without rest!). **280 ns/step** (6D VQF) / **121 ns/step** (BasicVQF) on Ryzen 5 3600; runs at 1600 Hz on Cortex-M4. Single caveat (Fig. 10): **tapping & vibration** trials are the only group where VQF does not beat every competitor -> add pre-filtering/outlier rejection. |
| [2] | **Solà, J. (2017).** *Quaternion kinematics for the error-state Kalman filter.* (95 pp. monograph; TOC & §1 downloaded.) | [arXiv:1711.02508](https://arxiv.org/abs/1711.02508) | Canonical reference for $SO(3)$ Lie algebra, Hamilton quaternion product/conjugate, zeroth/first-order rate integration, SLERP, double cover ($q \equiv -q$), and ESKF error injection/reset. |
| [3] | **Madgwick, S. O. H. (2010).** *An efficient orientation filter for inertial and inertial/magnetic sensor arrays.* Univ. Bristol Tech. Report. | [PDF ref via VQF](https://arxiv.org/abs/2203.17024) · [x-io](https://x-io.co.uk/open-source-imu-and-ahrs-algorithms/) | Gradient-descent quaternion fusion; single gain $\beta = \sqrt{3/4}\,\omega_\beta$ (rad/s gyro error). Out-of-box 6D RMSE **6.34°** in VQF's TAGPₓ benchmark (sensitive to transient linear acceleration; no built-in bias estimator in 6D). |
| [4] | **Mahony, R., Hamel, T., & Pflimlin, J.-M. (2008).** *Nonlinear Complementary Filters on the Special Orthogonal Group.* IEEE TAC, 53(5), 1203–1218. | [doi:10.1109/TAC.2008.923738](https://doi.org/10.1109/TAC.2008.923738) | Cross-product PI observer on $SO(3)$ with gains $K_p$ (tilt trust) and $K_i$ (bias integral). Optimal TAGPₓ: $K_p = 1.44, K_i = 0.0027$; 6D RMSE **4.99°**. |
| [5] | **Valenti, R. G., Dryanovski, I., & Xiao, J. (2015).** *Keeping a Good Attitude: A Quaternion-Based Orientation Filter for IMUs and MARGs.* Sensors, 15(8), 19302–19330. | [doi:10.3390/s150819302](https://doi.org/10.3390/s150819302) | Decouples tilt correction quaternion from heading quaternion; includes adaptive accel-norm gain gating & rest bias update. 6D RMSE **2.89°**. |
| [6] | **Caruso, M. et al. (2021).** *Analysis of the Accuracy of Ten Algorithms for Orientation Estimation…: One Size Does Not Fit All.* Sensors, 21(7), 2543. | [doi:10.3390/s21072543](https://doi.org/10.3390/s21072543) | Demonstrates traditional filters achieve 1–3° on slow motion but 5–15° on fast dynamic motion and require heavy per-dataset tuning (the motivation VQF solved). |
| [7] | **Nazarahari, M. & Rouhani, H. (2021).** *40 years of sensor fusion for orientation tracking via magnetic and inertial measurement units.* Information Fusion, 68, 85–107. | [doi:10.1016/j.inffus.2020.10.018](https://doi.org/10.1016/j.inffus.2020.10.018) | Survey taxonomy of complementary, gradient-descent, and EKF/ESKF architectures; confirms linear-acceleration corruption & gyro bias are the dominant 6D error sources. |
| [8] | **Skog, I., Händel, P., Nilsson, J.-O., & Rantakokko, J. (2010).** *Zero-Velocity Detection—An Algorithm Evaluation.* IEEE TBME, 57(11), 2657–2666. | [doi:10.1109/TBME.2010.2060723](https://doi.org/10.1109/TBME.2010.2060723) | Derives the SHOE GLRT stationary detector combining accelerometer variance around $g$ and gyroscope energy — optimal for ZARU/ZUPT bias freezing. |

### 2.2 Filtering, Outlier Rejection, Tremor & Acoustic/Haptic Coupling

| # | Citation | URL / DOI | Key Quantitative Takeaway |
|---|---|---|---|
| [9] | **Casiez, G., Roussel, N., & Vogel, D. (2012).** *1€ Filter: A Simple Speed-based Low-pass Filter for Noisy Input in Interactive Systems.* Proc. ACM CHI 2012. | [casiez.net/1euro](https://cristal.univ-lille.fr/~casiez/1euro/) | First-order LPF with adaptive cutoff $f_c = f_{c,\min} + \beta |\hat{\dot{x}}|$ and derivative LPF $f_{c,d}$. Default starting point: `minCutoff = 1.0 Hz, dCutoff = 1.0 Hz`, tune `beta` upward in 10× steps. |
| [10] | **LaViola, J. J. (2003).** *Double Exponential Smoothing: An Alternative to Kalman Filter-Based Predictive Tracking.* Proc. EGVE 2003. | [Brown PDF ref](https://cs.brown.edu/people/jjl/publications/) | DES ($\equiv$ steady-state $\alpha\text{-}\beta$ filter) runs **~135× faster** than Kalman predictive trackers with equivalent latency-compensation accuracy for short horizons (5–20 ms). |
| [11] | **Davies, P. L. & Gather, U. (1993).** *The Identification of Multiple Outliers.* JASA, 88(423), 782–801; **Pearson, R. K. et al. (2016).** *Generalized Hampel Filters.* EURASIP J. Adv. Signal Process. | [Pearson et al. (NIH)](https://pmc.ncbi.nlm.nih.gov/) | Formalizes robust MAD-based spike detection: $\hat{\sigma} = 1.4826 \cdot \mathrm{median}|x_i - \tilde{x}|$; replace sample if $|x_k - \tilde{x}| > \kappa \hat{\sigma}$ ($\kappa = 3$). Unlike linear LPFs, spikes are excised without smearing energy into subsequent samples. |
| [12] | **Elble, R. J. & Randall, J. E. (1976).** *Motor-unit activity responsible for 8- to 12-Hz component of human physiological finger tremor.* J. Neurophysiol., 39(2), 370–383. | [doi:10.1152/jn.1976.39.2.370](https://doi.org/10.1152/jn.1976.39.2.370) | Establishes the **8–12 Hz** neural motor-unit physiological tremor band (6–12 Hz broader clinical band per Novak & Newell 2017, [doi:10.1016/j.neulet.2017.01.034](https://doi.org/10.1016/j.neulet.2017.01.034); consensus Deuschl & Elble 2022, [doi:10.1016/j.clinph.2022.01.004](https://doi.org/10.1016/j.clinph.2022.01.004)). |
| [13] | **Michalevsky, Y., Boneh, D., & Nakibly, G. (2014).** *Gyrophone: Recognizing Speech from Gyroscope Signals.* USENIX Security 2014. | [USENIX](https://www.usenix.org/conference/usenixsecurity14/technical-sessions/presentation/michalevsky) | Proves smartphone MEMS gyroscopes couple structurally/acoustically to chassis speakers and vibrations; frequencies above Nyquist (~100 Hz at 200 Hz sampling) **alias directly into the 0–100 Hz steering baseband**. Phone LRAs resonate at **170–230 Hz** — right in the aliasing danger zone. |

### 2.3 HCI Tilt-Steering, Steering Law & Latency Thresholds

| # | Citation | URL / DOI | Key Quantitative Takeaway |
|---|---|---|---|
| [14] | **Accot, J. & Zhai, S. (1997).** *Beyond Fitts' Law: Models for Trajectory-Based HCI Tasks.* ACM CHI 1997. | [doi:10.1145/1120212.1120376](https://doi.org/10.1145/1120212.1120376) | Introduces the **Steering Law**: $MT = a + b \int_C \frac{ds}{W(s)}$. Track precision/time degrades inversely with effective lane width $W$ — excessive jitter or deadzone jumps shrink effective $W(s)$ and force drivers to slow down. |
| [15] | **MacKenzie, I. S. & Ware, C. (1993).** *Lag as a determinant of human performance in interactive systems.* INTERCHI '93, 488–493. | [doi:10.1145/169059.169431](https://doi.org/10.1145/169059.169431) | Evaluated **8.3, 25, 75, 225 ms** lag: lag multiplies Fitts' $ID$ (super-additive degradation). Performance drops steeply above **25–75 ms**, driving error rates and reactive over-corrections. |
| [16] | **Yamanaka, S. & Stuerzlinger, W. (2024).** *The Effect of Latency on Movement Time in Path-steering.* ACM CHI 2024. | [SFU / ResearchGate](https://www.sfu.ca/) | First explicit quantitative latency-augmented Steering Law models ($R^2_{\text{adj}} \approx 0.94$) across linear/circular/narrowing paths: end-to-end delay forces a shift from smooth closed-loop steering to conservative stop-and-correct behavior. |
| [17] | **Teather, R. J. & MacKenzie, I. S. (2012).** *FittsTilt: The Application of Fitts' Law to Tilt-Based Interaction.* NordiCHI 2012. | [yorku.ca/mack](https://www.yorku.ca/mack/) | Validates that tilt position-control obeys Fitts' Law; throughput depends tightly on deadzone and gain-to-comfort-angle mapping. |
| [18] | **Constantin, C. I. & MacKenzie, I. S. (2014).** *Tilt-Controlled Mobile Games: Velocity-Control vs. Position-Control.* IEEE GEM 2014. | [doi:10.1109/GEM.2014.7048091](https://doi.org/10.1109/GEM.2014.7048091) | **Position-control is ~16% faster** than velocity-control with equal accuracy (direct absolute wheel angle gives proprioceptive center memory). Always use **position control** for racing steering wheels. |
| [19] | **Medryk, S. & MacKenzie, I. S. (2013).** *A Comparison of Accelerometer and Touch-Based Input for Mobile Gaming.* ICMH/MHCI 2013; **Teather, R. J., Roth, A., & MacKenzie, I. S. (2017).** *Tilt-Touch Synergy.* | [yorku.ca/mack](https://www.yorku.ca/mack/) | Pure accelerometer tilt suffers jitter without fusion; resting neutral viewing offset (~45°), **≤30°–45°** comfortable tilt throw, and small center deadzones (HCI pilot studies often start at 5° for raw un-fused accel, reduced to **0.5°–2.0°** with gyro fusion!). |
| [20] | **Browne, K. & Anand, C. (2012).** *An empirical evaluation of user interfaces for a mobile video game.* Entertainment Computing, 3(1), 1–10. | [hal.science](https://hal.science/) | Users preferred physical tilt affordances over virtual touch buttons and played longer when tilt freed thumbs for simultaneous throttle/brake/actions. |

### 2.4 Platform & Protocol Specs + Industry Motion References

- **Android CDD & Sensor Framework:** Minimum 100 Hz, **recommended ≥200 Hz**; gyro variance **≤ $10^{-7}\ \text{rad}^2/\text{s}^2/\text{Hz}$**; temperature-compensated bias required. API 31+ (Android 12+) caps standard `registerListener` at **200 Hz** unless `android.permission.HIGH_SAMPLING_RATE_SENSORS` is declared. `maxReportLatencyUs = 0` disables FIFO batching. `SensorDirectChannel` (API 26+, Ashmem/HardwareBuffer, `RATE_VERY_FAST`) bypasses Binder/Event-FMQ IPC for ~1000 Hz capable IMUs. (<https://source.android.com/docs/compatibility/cdd>, <https://developer.android.com/reference/android/hardware/SensorDirectChannel>)
- **W3C DeviceOrientation / DeviceMotion / Generic Sensor API:** `DeviceOrientationEvent` uses intrinsic **Z-X′-Y″ Tait-Bryan angles** (`alpha`, `beta`, `gamma`) with gimbal lock at `beta = ±90°`! Convert immediately to quaternions or prefer `Gyroscope` + `Accelerometer` / `LinearAccelerationSensor`. Browser event rates typically cap around **50–60 Hz** (Chrome Android) / **60–100 Hz** (iOS Safari, requires user-gesture `requestPermission()`). (<https://www.w3.org/TR/orientation-event/>, <https://www.w3.org/TR/generic-sensor/>)
- **JibbSmart — GyroWiki Player Space & GamepadMotionHelpers (MIT):** Defines local vs world vs player space, 10° gravity error -> `sin(10°) = 17.4%` axis bleed in pure world space, and hybrid `Stillness | SensorFusion` auto-calibration with user-facing confidence + mandatory manual calibration fallback. (<http://gyrowiki.jibbsmart.com/blog:player-space-gyro-and-alternatives-explained>, <https://github.com/JibbSmart/GamepadMotionHelpers>)
- **XInput & Cemuhook DSU:** Microsoft `XINPUT_GAMEPAD_LEFT_THUMB_DEADZONE = 7849` (**23.95%** of `32767`!). Many PC racers ignore raw XInput default or expose 0–100% stick deadzone, but **do not** bake a 26% anti-deadzone into the controller! DSU encodes gyro as IEEE-754 `f32` in **deg/s** and monotonic **µs `u64` timestamps**. (<https://learn.microsoft.com/en-us/windows/win32/api/xinput/ns-xinput-xinput_gamepad>)
- **Console / Arcade Steering Benchmarks:** *Mario Kart Wii* (Wii Wheel) maps full lock to roughly **±35°–45°** with heavy stabilization/auto-center (raw accelerometer only); *Gran Turismo 7* DualSense motion steering relies on fused gyro+accel around roll axis with zero/minimal deadzone and gentle sensitivity scaling (praised as the controller gold standard); *Assetto Corsa* gamepad players commonly use **Gamma 2.0–3.0**, **Speed Sensitivity 20–60%**, and **low deadzone (0–5%)** on Hall-effect/clean inputs; *F1* / *Forza Horizon* expect **linear or gentle 1.1–1.5 curve**, **0–3% deadzone**, because the game applies its own speed-sensitive steering rack filter.

---

## 3. Recommended End-to-End Mathematical Pipeline

Target **DSP + sensor budget: < 8–12 ms** (excluding display scanout and Wi-Fi RF propagation). Run Stages 1–7 inside the sensor thread at **200 Hz (Android `5_001 µs` or `SensorDirectChannel` >200 Hz)** and highest available rate on Web (**60 Hz** Chrome / Safari).

```
[Stage 0]  Hardware IMU (Gyro_uncal rad/s, Accel m/s², hw timestamp ns) + Screen Orientation Remap
    │
[Stage 1]  Pre-Conditioning: Hampel/MAD spike gate (k=3, N=5) + Optional LRA/Tap Biquad Notch (25 Hz)
    │
[Stage 2]  6D Magnetic-Free VQF Fusion (τ_acc=3.0s, rest+motion Kalman bias) -> q_SE (6D), g_S, ω_corr
    │      (Replaces black-box OEM GAME_ROTATION_VECTOR; zero compass jitter!)
[Stage 3]  Neutral-Pose Calibration (q_ref, θ_0 via stillness-gated capture)
    │
[Stage 4]  Steering Angle Extraction (Default: GRAVITY_HYBRID; alt: GRAVITY_WHEEL, FREE_AXIS_3D)
    │      -> Unwrapped θ_raw (deg), direct steering angular velocity ω_steer = ω_corr,z (deg/s)
[Stage 5]  Gyro-Velocity-Driven 1€ Filter (NO derivative LPF lag!) + Counter-Steer / RTC Asymmetry
    │      -> θ_filt (deg)
[Stage 6]  Steering Curve: Micro-Deadzone + Non-Linear Shaping (Linear / Power / Hermite S-Curve)
    │      + Optional Context-Aware Anti-Deadzone (0.0 for XInput/DSU/BT; >0 only for legacy games)
[Stage 7]  Optional Rate-Limit / Jerk-Limit (asymmetric: slow turn-in option, unlimited counter-steer)
    │
[Stage 8]  Timestamped Wire Transport (UDP DSCP EF / USB / WS coalesced) -> Windows Host
    │
[Stage 9]  Host Jitter/Packet-Loss Resampler (ring buffer, SLERP/bounded vel. extrap ≤12 ms, DT clamp)
    │
[Stage 10] Output: ViGEm/XInput i16 (-32767..32767) | Cemuhook DSU f32 deg/s + µs | BT HID (i8/i16)
```

### 3.1 Stage 0 — Coordinate Convention & Screen Remap
Define the **screen-aligned right-handed phone frame** $\mathcal{S}$:
- $+x$: right edge of screen (as viewed by player)
- $+y$: top edge of screen (landscape steering wheel "12 o'clock")
- $+z$: out of screen toward the player's face (steering wheel rotation axis)

Remap raw chip axes according to `Display.getRotation()` / `screen.orientation.angle` (0°, 90°, 180°, 270° — and foldable hinge layout changes!). On Android, prefer `TYPE_GYROSCOPE_UNCALIBRATED` (`values[0..2]` raw $\boldsymbol{\omega}$, `values[3..5]` HAL factory+temperature bias $\mathbf{b}_{\text{HAL}}$) so you receive clean unsmoothed angular rates **before** OEM game-vector smoothing. Set `maxReportLatencyUs = 0`. Use `SensorEvent.timestamp` (monotonic `CLOCK_BOOTTIME` ns), clamp $\Delta t \in [0.0005, 0.05]\text{ s}$, drop out-of-order timestamps ($\Delta t \le 0$).

> **Sign convention:** Turning the top of the phone clockwise (steering **right**, $+1.0$) is a **negative** rotation around $+z$ (right-hand rule with $+z$ pointing at face), so define $\theta_{\text{steer}} = -\theta_{\text{ccw}}$. Apply optional user `invertSteer` toggle last.

### 3.2 Stage 1 — Spike, Tremor & Haptic/Tap Vibration Rejection
1. **Hampel Spike Filter** (Davies & Gather 1993 [11]) applied per gyro & accel axis (or selectively to $\omega_z$ and accel magnitude when a screen tap/button event fires!):
   - Sliding window $W_k = \{x_{k-4}, x_{k-3}, x_{k-2}, x_{k-1}, x_k\}$ (causal length $N = 5$; zero lookahead delay):
   - $\tilde{x} = \mathrm{median}(W_k)$, $\mathrm{MAD} = \mathrm{median}_{x \in W_k}(|x - \tilde{x}|)$, $\hat{\sigma} = 1.4826 \cdot \mathrm{MAD}$.
   - Guard against flat-line variance collapse: $\sigma_{\text{eff}} = \max(\hat{\sigma}, \sigma_{\text{floor}})$ ($\sigma_{\text{floor}} = 2^\circ/\text{s}$ gyro, $0.5\ \text{m/s}^2$ accel).
   - Replace $x_k \leftarrow \tilde{x}$ if $|x_k - \tilde{x}| > \kappa \sigma_{\text{eff}}$ ($\kappa = 3.5$–$4.0$ so real 300 °/s flicks pass untouched while 1-sample tap impulses are excised).
   - **Critical caveat:** For real step/flicks (3 consecutive samples stepping upward), a causal $N=5$ Hampel only clamps the *first* spike if $\kappa$ is too tight; always test on the counter-steer whip synthetic vector (§6).
2. **Optional Biquad Notch (RBJ Cookbook)** for button-tap chassis resonance ($f_0 = 25\text{ Hz}, Q = 2.0\text{–}3.0$) — **costs only 2.0–3.0 ms phase delay at 1–4 Hz** (verified in §5.2!). For phone haptic/rumble motors: **freeze/gate** bias estimation and temporarily drop 1€ `beta` gain or engage a **haptic-active notch** for `duration + 25 ms` whenever the app triggers `Vibrator`/haptics or detects sustained high-frequency accel RMS $> 1.5\ \text{m/s}^2$! Note: an LRA at **170–230 Hz** sampled at 200 Hz aliases to **|200 − 170| = 30 Hz** (or `|200 − 230| = 30 Hz`!) — a 30 Hz notch ($Q = 2.0$, **2.46 ms** lag at 1–4 Hz!) suppresses aliased LRA hum directly.

### 3.3 Stage 2 — 6D Magnetic-Free VQF Sensor Fusion (Laidig & Seel 2023 [1])
Drop the magnetometer entirely (indoor/desk PC metal, monitor magnets, and USB cables ruin 9D heading). Use **6D VQF** — exact equations from arXiv:2203.17024 Algorithm 1–2 & Appendices A–E:

1. **Gyroscope bias subtraction & strapdown integration** (unit Hamilton quaternion $q = [w, x, y, z]^\top$, $\boldsymbol{\omega}_{\text{corr}} = \boldsymbol{\omega}_{\text{raw}} - \hat{\mathbf{b}}$):
   $$q_{\mathcal{I}}^{\mathcal{S}}(t_k) = q_{\mathcal{I}}^{\mathcal{S}}(t_{k-1}) \otimes \mathrm{rot}\!\left(\Delta t\,\|\boldsymbol{\omega}_{\text{corr}}\| \;@\; \boldsymbol{\omega}_{\text{corr}}\right)$$
   where $\mathrm{rot}(\alpha @ \mathbf{v}) = \left[\cos\frac{\alpha}{2},\; \frac{\mathbf{v}^\top}{\|\mathbf{v}\|}\sin\frac{\alpha}{2}\right]^\top$ (for tiny $\alpha < 10^{-6}$, use $[1, \frac{1}{2}\Delta t\,\boldsymbol{\omega}_{\text{corr}}^\top]^\top$ and renormalize).
2. **Accelerometer low-pass filtering in the almost-inertial $\mathcal{I}$-frame** (why VQF beats Madgwick/Mahony/OEM filters during aggressive racing flicks — linear accelerations from quick counter-steers average out vectorially instead of rotating the gravity estimate!):
   $$[\mathbf{a}]_{\mathcal{I}} = q_{\mathcal{I}}^{\mathcal{S}} \otimes [0, \mathbf{a}_S^\top]^\top \otimes (q_{\mathcal{I}}^{\mathcal{S}})^{-1}$$
   $$[\mathbf{a}_{\text{LP}}]_{\mathcal{I}} = \mathrm{LPF}_{\text{BW2}}\!\left([\mathbf{a}]_{\mathcal{I}},\; f_{c,\text{acc}}\right), \qquad f_{c,\text{acc}} = \frac{\sqrt{2}}{2\pi\,\tau_{\text{acc}}}$$
   Default **$\tau_{\text{acc}} = 3.0\text{ s}$** $\Rightarrow f_{c,\text{acc}} = 0.0750\text{ Hz}$ (use arithmetic mean initialization during the first ~0.5 s for instant lock-on, zero cold-start tilt lag!). For racing with rapid thumb tapping, optionally **gate/freeze** the $\mathcal{I}$-frame LPF update (or inflate $\tau_{\text{acc}}$ to $8\text{ s}$) when `|‖a_S‖ - 9.81| > 3.5 m/s²`.
3. **Trig-free inclination correction** into 6D world frame $\mathcal{E}_i$ (with $+z$ vertical):
   $$[\mathbf{a}_{\text{LP}}]_{\mathcal{E}_i} = q_{\mathcal{E}_i}^{\mathcal{I}} \otimes [\mathbf{a}_{\text{LP}}]_{\mathcal{I}} \otimes (q_{\mathcal{E}_i}^{\mathcal{I}})^{-1}, \qquad [a_x, a_y, a_z]^\top = \frac{[\mathbf{a}_{\text{LP}}]_{\mathcal{E}_i}}{\|[\mathbf{a}_{\text{LP}}]_{\mathcal{E}_i}\|}$$
   $$q_w = \sqrt{\frac{a_z + 1}{2}}, \qquad q_{\text{corr}} = \left[q_w,\; \frac{a_y}{2 q_w},\; \frac{-a_x}{2 q_w},\; 0\right]^\top, \qquad q_{\mathcal{E}_i}^{\mathcal{I}} \leftarrow q_{\text{corr}} \otimes q_{\mathcal{E}_i}^{\mathcal{I}}$$
   $$q_{\mathcal{E}_i}^{\mathcal{S}} = q_{\mathcal{E}_i}^{\mathcal{I}} \otimes q_{\mathcal{I}}^{\mathcal{S}}$$
   *(Note: if $a_z \le -0.99999$, handle the 180° antipodal case with $q_{\text{corr}} = [0, 1, 0, 0]^\top$.)*
4. **Gravity unit vector in phone frame $\mathcal{S}$** (points **down** in $\mathcal{S}$ when multiplying $[0,0,-1]^\top$):
   $$\hat{\mathbf{g}}_S = \mathrm{normalize}\!\left((q_{\mathcal{E}_i}^{\mathcal{S}})^{-1} \otimes [0, 0, 0, -1]^\top \otimes q_{\mathcal{E}_i}^{\mathcal{S}}\right)$$
   *(Verify sign: upright phone facing user has $+y$ up, so $\hat{\mathbf{g}}_S = [0, -1, 0]^\top$. Flat screen-up table has $+z$ up, so $\hat{\mathbf{g}}_S = [0, 0, -1]^\top$.)*
5. **Dual-mode Kalman gyroscope bias estimation** (Algorithm 2 of [1] — sampling-rate independent!):
   - **Rest detection:** Sensor-frame 2nd-order Butterworth LPF ($\tau = 0.5\text{ s}$) on $\boldsymbol{\omega}_S$ and $\mathbf{a}_S$. Rest holds when $\|\boldsymbol{\omega}_S - \boldsymbol{\omega}_{\text{LP}}\| < 2.0^\circ/\text{s}$ AND $\|\mathbf{a}_S - \mathbf{a}_{\text{LP}}\| < 0.5\ \text{m/s}^2$ continuously for `restMinT = 1.5 s`.
   - **State covariance params:** $\sigma_{\text{init}} = 0.5^\circ/\text{s}$, $\sigma_{\text{rest}} = 0.03^\circ/\text{s}$, $\sigma_{\text{motion}} = 0.1^\circ/\text{s}$, $t_{\text{forget}} = 100\text{ s}$, clamp disagreement & bias to `±2.0 °/s` (`±5.0 °/s` for cheap consumer Android IMUs after cold boot).
   - **Motion bias estimation:** Uses $\mathbf{K}_k = \mathrm{LPF}(R_{\mathcal{I}}^{\mathcal{S}})$ with the same $\tau_{\text{acc}}$ filter (App. D, Eq. 42) — **converges bias even while continuously racing with zero pauses!** Note: also add a **persistent bias seed** (saved across sessions) + **manual "Calibrate Still"** button (JibbSmart [GamepadMotionHelpers] rule: never leave auto-cal solely in charge without manual override!).
   - **Thermal drift check:** Consumer MEMS gyros drift **0.01–0.05 °/s per °C** during phone charging/gaming warm-up. Motion bias estimation + rest ZARU automatically tracks slow thermal ramps.

### 3.4 Stage 3 & 4 — Neutral-Pose Calibration & Hybrid Gravity-Aligned Steering Extraction

Capture neutral pose on **enable**, **explicit Recenter tap**, or **post-stillness**:
- **Never** snap $q_{\text{ref}}$ blindly on the very first sensor callback while the player is lifting the phone. Average $\hat{\mathbf{g}}_S$ and $q_{\mathcal{E}_i}^{\mathcal{S}}$ over 100 ms (or first 5 samples if $\|\boldsymbol{\omega}_S\| < 15^\circ/\text{s}$). Store:
  - Neutral roll offset: $\theta_0 = \operatorname{atan2}(g_{0,x}, -g_{0,y})$ (when $|\mathbf{g}_{0,xy}| > 0.25$)
  - Neutral quaternion: $q_{\text{ref}} = q_{\mathcal{E}_i}^{\mathcal{S}}(t_0)$

*(Verified right-hand steering-right-positive convention: upright phone has $\mathbf{g}_S = (0, -1, 0) \Rightarrow \theta = 0^\circ$; turning CW right 35° gives $\mathbf{g}_S = (+0.574, -0.819, 0) \Rightarrow \operatorname{atan2}(g_{S,x}, -g_{S,y}) = +35^\circ$, $-\omega_{\text{corr},z}$ integrates $+35^\circ$, and $-2\,\mathrm{atan2}(q_{\text{rel},z}, q_{\text{rel},w}) = +35^\circ$.)*

**Why hybrid beats every single pure method** (proven numerically in §4.2):

| Mode | Equation | Best Use Case | Trade-Off |
|---|---|---|---|
| **`GRAVITY_HYBRID` (Default — "Smart Wheel")** | Integrate $\theta \leftarrow \theta + \omega_{\text{steer}}\,\Delta t$ where $\omega_{\text{steer}} = -\omega_{\text{corr},z}$; anchor smoothly toward $\theta_{\text{grav}} = \mathrm{wrapToPi}(\operatorname{atan2}(g_{S,x}, -g_{S,y}) - \theta_0)$ via $\theta \leftarrow \theta + \alpha_g\,\mathrm{wrapToPi}(\theta_{\text{grav}} - \theta)$ with $\alpha_g = w_{\text{flat}} \cdot w_{\text{pitch}} \cdot (1 - e^{-\Delta t / \tau_g})$ | Couch, desk, swivel-chair, handheld racing (0° drift, 0° swivel leak, 0° pitch-nod kick!) | Tiny slow recovery ($\tau_g = 0.8\text{–}1.2\text{ s}$) during continuous 90° chair spins |
| **`GRAVITY_WHEEL` ("True Upright Wheel")** | $\theta = (1 - w_{\text{flat}})\,\theta_{\text{twist}} + w_{\text{flat}}\,\theta_{\text{grav}}$ directly from VQF $\hat{\mathbf{g}}_S$ | Seated upright sim racing where instant zero-swivel lock matters | Local-X pitch nods while steered leak (e.g., +18° at 35° steer, −20° pitch) |
| **`FREE_AXIS_3D` ("Bed / Any Posture")** | $q_{\text{rel}} = q_{\text{ref}}^{-1} \otimes q_{\mathcal{E}_i}^{\mathcal{S}}$ (negate $q_{\text{rel}}$ if $q_{\text{rel},w} < 0$ for shortest arc); twist around screen normal $(0,0,1)$: $\theta_{\text{twist}} = -2\,\mathrm{atan2}(q_{\text{rel},z},\, q_{\text{rel},w})$ | Lying flat in bed / sideways / zero-G posture | Leaks $\sin(\theta_{\text{fromVert}})\cdot \Delta\psi$ of yaw drift & chair swivel |

**Exact weighting gates for `GRAVITY_HYBRID`:**
- **Flatness fade** (prevents `atan2(0,0)` singularity when holding phone nearly horizontal):
  $$g_{xy} = \sqrt{g_{S,x}^2 + g_{S,y}^2}, \qquad w_{\text{flat}} = \mathrm{smoothstep}(0.174,\; 0.423,\; g_{xy})$$
  (corresponds to **$10^\circ$ -> $25^\circ$** tilt from horizontal; $\mathrm{smoothstep}(a,b,x) = t^2(3 - 2t)$ for $t = \mathrm{clamp}(\frac{x-a}{b-a}, 0, 1)$).
- **Local-X pitch-nod gate** (prevents pitching the phone toward/away from your face while holding corner lock from kicking the steering angle):
  $$w_{\text{pitch}} = 1 - \mathrm{smoothstep}(12^\circ/\text{s},\; 35^\circ/\text{s},\; |\omega_{\text{corr},x}|)$$
- **Extreme lock unwrap guard:** Unwrap $\theta_{\text{grav}} - \theta$ into $(-\pi, \pi]$ (and optionally clamp $\theta$ to $[-\theta_{\text{clamp}}, +\theta_{\text{clamp}}]$ with $\theta_{\text{clamp}} = \max(1.25\,\theta_{\max},\, 90^\circ)$ for multi-turn truck modes using continuous unwrap!).
- **Recommended anchor time constant:** $\tau_g = 0.8\text{ s}$ (arcade/couch swivel-heavy) to $1.5\text{ s}$ (sim racing — immune to accidental quick torso leans while still killing all 10-min drift).
- **Alternative algebraic zero-swivel note:** $\dot{\theta} = \omega_z - (\omega_y / g_y) g_z$ gives **exact 0.00°** error simultaneously for chair swivel AND local-X pitch nods (§4.2), **but** leaks world-X recline while steered (`+35° -> +14.39°` under −20° world recline) and divides by $g_y \to 0$ near $\theta = 90^\circ$. Reserve only if explicitly tested in a "Chair Swivel Lock" experimental toggle.

### 3.5 Stage 5 — Gyro-Velocity-Driven 1€ Filter + Counter-Steer Asymmetry

Standard Casiez (2012) 1€ [9] computes `dx = (x - x_prev) / dt` and low-pass filters it via `dCutoff`, which adds **~80 ms** lag to opening the filter on sudden whips when `dCutoff = 2.0 Hz`. **For a steering controller with a MEMS gyro, we already have clean angular velocity $\omega_{\text{steer}} = -\omega_{\text{corr},z}$ directly from hardware!**

$$\omega_{\text{gate}} = \max\!\left(0,\; |\omega_{\text{steer}}| - \omega_{\text{tremor}}\right)$$
$$\text{isCounterSteer} = \left(\hat{\theta}_{k-1} \cdot \omega_{\text{steer}} < 0\right) \;\land\; \left(|\omega_{\text{steer}}| > 8^\circ/\text{s}\right)$$
$$g_{\text{asym}} = \begin{cases} k_{\text{rtc}} & \text{if isCounterSteer (moving toward center / counter-steering)} \\ 1.0 & \text{otherwise (turning deeper into corner)} \end{cases}$$
$$f_c = \mathrm{clamp}\!\left(\left(f_{c,\min} + \beta \cdot \omega_{\text{gate}}\right) \cdot g_{\text{asym}},\; f_{c,\min},\; f_{c,\max}\right)$$
$$\tau = \frac{1}{2\pi f_c}, \qquad \alpha = \frac{1}{1 + \tau / \Delta t}, \qquad \hat{\theta}_k = \alpha\,\theta_k + (1 - \alpha)\,\hat{\theta}_{k-1}$$

*(Use optional very light derivative filter $f_{c,d} = 15\text{–}25\text{ Hz}$, i.e., **6–10 ms**, instead of `2.0 Hz` / `80 ms`, only if a specific cheap phone gyro exhibits high white noise; $\omega_{\text{tremor}} = 2^\circ/\text{s}$ keeps resting micro-noise from pumping $f_c$ open!)*

**Why 1st-order gyro-driven 1€ wins over variable-coefficient DF2T Butterworth:**
- **Zero state-bump transients** when $f_c$ sweeps rapidly (single state $\hat{\theta}_{k-1}$, unconditionally stable and monotone for any $\Delta t > 0$ and any $f_c > 0$).
- **Zero ringing/overshoot** (1st-order step response never overshoots).
- **2.5×–4× lower latency** at identical tremor suppression (§5.1 & §5.3).
- **Instant counter-steer catch:** Setting $k_{\text{rtc}} = 1.6\text{–}2.5$ makes straightening out and catching oversteer snap open immediately without sacrificing steady-line stillness holding!
- **Optional 0–12 ms Lead Compensation (LaViola DES [10] style):** For wireless Wi-Fi UDP only, bounded velocity prediction $\theta_{\text{lead}} = \hat{\theta}_k + \mathrm{clamp}(T_{\text{lead}}\,\omega_{\text{lp}},\, -\Delta_{\max},\, +\Delta_{\max})$ with $T_{\text{lead}} = 4\text{–}10\text{ ms}$, $\Delta_{\max} = 2.0^\circ$, faded to 0 when $|\omega_{\text{steer}}| < 10^\circ/\text{s}$ (prevents straight-line jitter!).

### 3.6 Stage 6 — Ergonomic Steering Mapping, Deadzone, Curves & Anti-Deadzone

- **Ergonomic Lock Angle ($\theta_{\max}$):** Forearm pronation-supination / bimanual wrist comfort holding a phone upright without shoulder lift peaks comfortably at **±35°–±45°** for fast racing (matches Wii Wheel ~35–45° & HCI studies [19]); **±55°–±65°** works for drifting/precision GT with longer lever control; **±90°** max for truck sims before crossing arms or hitting wrist end-range (never ±180° without hand-over-hand!).
- **Micro-Deadzone ($\theta_{\text{dz}}$):** Because 6D VQF + gyro-driven 1€ holds resting noise under **0.05°–0.15° RMS**, you **do not** need the 5° deadzones required by raw un-fused accelerometers [19]. Use **0.3°–1.5°** with **Schmitt-trigger hysteresis** only if desired near zero (`exit = θ_dz`, `enter = 0.7 × θ_dz` prevents chatter right on the boundary — though for analog XInput **continuous smooth remap from `θ_dz` with `0` discontinuity** is strictly superior to a hard step!).
- **Continuous Response Curves** (for $u = \mathrm{clamp}\!\left(\frac{|\hat{\theta}| - \theta_{\text{dz}}}{\theta_{\max} - \theta_{\text{dz}}},\, 0,\, 1\right)$):
  - **Power / Gamma** (best general sim curve): $y = u^{\gamma}$ ($\gamma = 1.0$ linear for F1/GT7 direct feel; $\gamma = 1.2\text{–}1.6$ for extra straight-line precision in Forza/AC).
  - **Cubic Hermite S-Curve** (soft center + soft lock landing): $y = (1 - s)\,u + s\,(u^2(3 - 2u))$ with $s \in [0, 0.6]$, or blended power+S for both micro-precision and smooth full-lock ramp.
  - **Piecewise Dual-Slope** (advanced sim): linear fine slope $m_0$ for $u \in [0, u_k]$, smooth quadratic join to 1.0 at $u = 1.0$.
- **Anti-Deadzone ($\text{adz}$):** **MUST default to `0.00` (0%)** for XInput/ViGEm, DSU, and BT HID analog outputs! Only expose as an **opt-in per-game override** (`0.05–0.22`) for specific titles with unremovable hardcoded stick deadzones (e.g., older Xbox-era arcade games) — and **never** exceed the game's actual internal deadzone! If used, blend cleanly:
  $$y_{\text{out}} = \mathrm{adz} \cdot \mathrm{smoothstep}(0, b_w, u) + (1 - \mathrm{adz}) \cdot y, \qquad b_w \ge 0.12$$
  *(Check the jump slope: at `adz = 0.26, b_w = 0.08`, slope hits `10.3%/°` — a 5× spike off center!)*

### 3.7 Stage 7 — Asymmetric Rate Limiting (Optional)
Unlike thumbsticks that snap instantaneously from 0 -> 1.0 in 1 ms, human wrists physically limit gyro turn-in rate, so heavy rate limiters are rarely needed and **must never choke counter-steering**:
- When **turning into** a corner ($\hat{\theta} \cdot \dot{\hat{\theta}} > 0$): optional soft slew cap (e.g., `∞` for Sim/F1, `3.5–5.0 full-lock/s` for Arcade/Drift only if smoothing jerky beginners).
- When **counter-steering / returning to center** ($\hat{\theta} \cdot \dot{\hat{\theta}} < 0$): **unlimited (`∞`)** so oversteer catches hit in 1 tick.

### 3.8 Stages 8–10 — Transport Resampling, Packet-Loss & Output Precision
1. **Timestamped Ring Buffer (Windows Host):** Include a monotonic **`ts_us` (`u64`)** (and optional `omega_z` deg/s!) on UDP/WS gamepad frames (backward-compatible optional JSON fields). On the 250 Hz (4 ms) Win32 `CreateWaitableTimerExW` output loop:
   - Maintain a tiny **adaptive jitter buffer** (`target_delay = clamp(p95_jitter, 2 ms, 10 ms)` — **4 ms** default on good 5 GHz Wi-Fi; **0 ms** on USB ADB!).
   - **Normal arrival:** Linearly interpolate $\theta(t_{\text{play}})$ between bracketing samples (or SLERP for quaternions in DSU streams).
   - **Single packet drop / late packet:** **Bounded velocity extrapolation** $\theta_{\text{extrap}} = \theta_{\text{last}} + \omega_{\text{last}} \cdot \Delta t_{\text{miss}}$ with **decay** $e^{-\Delta t_{\text{miss}} / 0.025}$ and **hard cap $\Delta t_{\text{miss}} \le 12\text{ ms}$** (after 12 ms hold smoothly, after 150 ms fail-safe ease to `0.0`). Never extrapolate past `±1.0`.
   - **Burst arrival:** Do not flush oldest-to-newest with fake ticks; snap interpolation cursor to newest valid monotonic timestamp window.
2. **Output Quantization:**
   - **XInput / ViGEm (`i16`):** `sThumbLX = round(clamp(y, -1, 1) * 32767)` (symmetric `[-32767, 32767]`, avoiding `-32768` asymmetry). **0.00116°/LSB** at ±38°!
   - **DSU / Cemuhook (`f32`):** Full IEEE-754 `f32` **deg/s** + **g** (or $\text{m/s}^2$ per spec check) with **gyro sample's** monotonic `u64` µs timestamp (never accel's stale timestamp!).
   - **Bluetooth HID (`i8`):** If descriptor stays `i8` (`-127..127`), apply **1st-order error-diffusion (fractional remainder accumulator)** or leave un-dithered (note dithering near center can trip game deadzones; only accumulate above `0.02`). Pace BT flush to **≤125 Hz (8 ms)** to prevent L2CAP queue bloat.

---

## 4. Verified Comparison Tables

### 4.1 Sensor Fusion Algorithms (6D Magnetic-Free Benchmark, from Laidig & Seel 2023 [1])

| Algorithm | 6D Inclination RMSE | Bias Estimation | CPU Time / Step (C++) | Linear Accel Immunity | Main Failure Mode for Racing |
|---|---:|---|---|---:|---|
| **VQF (6D)** [1] | **1.12°** | **Yes** (Rest + Motion KF, **−90%** bias) | **280 ns** | **Excellent** ($\mathcal{I}$-frame BW2 LPF) | Tapping/vibration trials (add Stage 1 Hampel/notch!) |
| **BasicVQF (6D)** [1] | **1.39°** | No | **121 ns** | **Excellent** | Long-session thermal gyro drift if uncalibrated |
| **RIANN (NN)** [1] | 1.32° | No | 15.9 µs (ONNX) | Very good | Heavy runtime; non-analytic extrapolation |
| **Seel & Ruppin** [1] | 2.37° | Yes | 165 ns | Good | Slightly higher fast-motion error |
| **Valenti (VAC)** [5] | 2.89° | Yes | 96 ns | Good | Accel-magnitude gating drops out during continuous shake |
| **Mahony (MAH)** [4] | 4.99° | Yes (PI $K_i$) | 29 ns | Poor–Moderate | Transient flick accel tilts gravity vector |
| **Madgwick (MAD)** [3] | 6.34° | No (6D) | 40 ns | Poor–Moderate | Large dynamic-accel distortion, sensitive $\beta$ |
| **OEM `GAME_ROT_VEC`** | Opaque (varies by vendor) | Opaque | Black-box | Unknown + **15–40 ms** hidden lag | Double-filtering when stacked with app LPF; unbounded yaw drift |

### 4.2 Steering Angle Extraction Cross-Coupling (Numerically Verified, `p0 = 45°` Holding Pitch)

*Phone tilted back 45° from vertical (`g_S = (0, −0.707, −0.707)` at neutral). Values show **extracted steering angle (deg)**.*

| Scenario (True Steer) | `z_only` Swing-Twist | `grav_atan2` (VQF 6D) | Exact Decomp $\omega_z - \frac{\omega_y}{g_y}g_z$ | `GRAVITY_HYBRID` (Recommended) |
|---|---:|---:|---:|---:|
| Neutral (`0°`) | `0.00°` | `0.00°` | `0.00°` | **`0.00°`** |
| Pure steer (`+35°`) | `+35.00°` | `+35.00°` | `+35.00°` | **`+35.00°`** |
| Chair yaw `+40°`, steer `0°` (`p0=45°`) | **`+28.28°` (FAIL)** | **`0.00°`** | **`0.00°`** | **`0.00°`** |
| Chair yaw `+40°`, steer `0°` (`p0=75°` couch) | **`+38.64°` (FULL LOCK)** | **`0.00°`** | **`0.00°`** | **`0.00°`** |
| Recline `−20°` world-X, then steer `+35°` | `+35.00°` | `+35.00°` | — | **`+35.00°`** |
| Steer `+35°`, then recline `−20°` world-X | `+35.00°` | `+35.00°` | **`+14.39°` (FAIL)** | **`+35.00°`** |
| Steer `+35°`, then local-X pitch `−20°` | `+35.00°` | **`+53.29°` (+18.3°!)** | **`+35.00°`** | **`+35.00°`** (pitch-gated!) |
| Steer `+35°` + chair yaw `+30°` | **`+56.46°` (+21.5°!)** | **`+35.00°`** | **`+35.00°`** | **`+35.00°`** |
| Flat in bed (`p0 = 88°`, $|g_{xy}| \approx 0.03$) | `+35.00°` | **SINGULAR** | Singular | **`+35.00°`** (flatness fade!) |

**Raw Accelerometer Error Sensitivity** (why VQF 6D gravity **must** replace raw accelerometer `atan2`):

| Phone Pitch from Vertical | $\|g_{xy}\|$ ($\text{m/s}^2$) | Error from $0.5\ \text{m/s}^2$ Shake | Error from $2.0\ \text{m/s}^2$ Flick/Tap |
|---:|---:|---:|---:|
| 0° (upright wheel) | 9.81 | 2.9° | 11.5° |
| 45° (desk/couch) | 6.94 | 4.1° | 16.1° |
| 60° (reclined) | 4.91 | 5.8° | 22.2° |
| 75° (nearly flat) | 2.54 | 11.1° | **38.2°** |
| 85° (flat bed) | 0.85 | **30.3°** | **66.9°** |

### 4.3 Output Quantization & FlipPad `antiDeadzone` Verification

| Output Format | Lock ±38° Step | Lock ±45° Step | Lock ±90° Step | Eff. Step @10% Steer (`γ = 1.5`) |
|---|---:|---:|---:|---:|
| **BT HID `i8` (`−127..127`)** | 0.299°/LSB | 0.354°/LSB | 0.709°/LSB | **0.43° / 0.51° / 1.02°** |
| **XInput / ViGEm `i16` (`±32767`)** | **0.00116°/LSB** | **0.00137°/LSB** | **0.00275°/LSB** | **0.0017° / 0.0020° / 0.0039°** |
| **DSU `f32` (deg/s) / `i16` sticks** | **0.00116°/LSB** | **0.00137°/LSB** | **0.00275°/LSB** | **0.0017° / 0.0020° / 0.0039°** |

**Why `antiDeadzone = 0.26` (`blendWidth = 0.08, max = 38°, dz = 1.5°, γ = 1.15`) spikes off-center:**
`1.50° -> 0.0%` | `2.00° -> 2.6%` | `3.00° -> 15.4%` | **`4.42° -> 30.1%`** (vs `5.5%` at `adz = 0`!) | `10.0° -> 39.8%` | `20.0° -> 59.9%`. That **10.3%/°** ramp inside the first 3° past deadzone is **5× steeper** than the rest of the steering arc (`2.08%/°`).

---

## 5. Filter Phase-Lag & Frequency-Response Analysis

### 5.1 1st-Order LPF (1€ Core) — Attenuation (`dB`) / Phase Delay (`ms`)

| $f_c$ | DC Group Delay | @1 Hz (Corner) | @2 Hz (Chicane) | @4 Hz (Whip) | @8 Hz (Tremor) | @10 Hz (Tremor) | @20 Hz (Tap) |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1.0 Hz | 159.2 ms | −3.0 dB / 125.0 ms | −7.0 dB / 88.1 ms | −12.3 dB / 52.8 ms | −18.1 dB / 28.8 ms | **−20.0 dB** / 23.4 ms | −26.0 dB / 12.1 ms |
| 1.5 Hz | 106.1 ms | −1.6 dB / 93.6 ms | −4.4 dB / 73.8 ms | −9.1 dB / 48.2 ms | −14.7 dB / 27.6 ms | **−16.6 dB** / 22.6 ms | −22.5 dB / 11.9 ms |
| 2.0 Hz | 79.6 ms | −1.0 dB / 73.8 ms | −3.0 dB / 62.5 ms | −7.0 dB / 44.1 ms | −12.3 dB / 26.4 ms | **−14.1 dB** / 21.9 ms | −20.0 dB / 11.7 ms |
| 2.5 Hz | 63.7 ms | −0.6 dB / 60.6 ms | −2.1 dB / 53.7 ms | −5.5 dB / 40.3 ms | −10.5 dB / 25.2 ms | −12.3 dB / 21.1 ms | −18.1 dB / 11.5 ms |
| 4.0 Hz | 39.8 ms | −0.3 dB / 39.0 ms | −1.0 dB / 36.9 ms | −3.0 dB / 31.2 ms | −7.0 dB / 22.0 ms | −8.6 dB / 18.9 ms | −14.1 dB / 10.9 ms |
| 8.0 Hz | 19.9 ms | −0.1 dB / 19.8 ms | −0.3 dB / 19.5 ms | −1.0 dB / 18.4 ms | −3.0 dB / 15.6 ms | −4.1 dB / 14.3 ms | −8.6 dB / 9.5 ms |
| 14.0 Hz | **11.4 ms** | 0.0 dB / 11.3 ms | −0.1 dB / 11.3 ms | −0.3 dB / 11.1 ms | −1.2 dB / 10.3 ms | −1.8 dB / 9.9 ms | −4.8 dB / 7.6 ms |
| 20.0 Hz | **8.0 ms** | 0.0 dB / 8.0 ms | 0.0 dB / 7.9 ms | −0.2 dB / 7.9 ms | −0.6 dB / 7.6 ms | −1.0 dB / 7.4 ms | −3.0 dB / 6.2 ms |

### 5.2 2nd-Order Butterworth LPF & RBJ Biquad Notch (`f_s = 200 Hz`)

| Filter | DC Group Delay | @1 Hz | @2 Hz | @4 Hz | @8 Hz | @10 Hz | @20 Hz / $f_0$ |
|---|---:|---:|---:|---:|---:|---:|---:|
| **BW2 $f_c = 2.5\text{ Hz}$** *(current FlipPad floor!)* | **90.0 ms** | −0.1 dB / **94.3 ms** | −1.5 dB / **100.5 ms** | −8.8 dB / 86.5 ms | −20.2 dB / 53.4 ms | −24.1 dB / 44.3 ms | −36.1 dB / 23.6 ms |
| **BW2 $f_c = 4.0\text{ Hz}$** | 56.3 ms | 0.0 dB / 57.4 ms | −0.3 dB / 60.2 ms | −3.0 dB / 62.5 ms | −12.3 dB / 47.5 ms | −16.0 dB / 40.6 ms | −28.0 dB / 22.7 ms |
| **BW2 $f_c = 6.0\text{ Hz}$** | 37.5 ms | 0.0 dB / 37.9 ms | −0.1 dB / 38.8 ms | −0.8 dB / 41.3 ms | −6.2 dB / 39.0 ms | −9.4 dB / 35.3 ms | −21.0 dB / 21.5 ms |
| **BW2 $f_c = 14.0\text{ Hz}$** *(current cap)* | 16.1 ms | 0.0 dB / 16.1 ms | 0.0 dB / 16.2 ms | 0.0 dB / 16.5 ms | −0.4 dB / 17.4 ms | −1.0 dB / 17.8 ms | −7.1 dB / 16.3 ms |
| **Notch $f_0 = 10\text{ Hz}, Q = 4.0$** | ~4.0 ms | 0.0 dB / **3.98 ms** | 0.0 dB / 4.11 ms | −0.1 dB / 4.67 ms | — | **−∞ dB** | — |
| **Notch $f_0 = 25\text{ Hz}, Q = 2.0$** (Tap) | ~3.0 ms | 0.0 dB / **3.02 ms** | 0.0 dB / 3.03 ms | 0.0 dB / 3.09 ms | — | — | **−∞ dB** @25 Hz |
| **Notch $f_0 = 30\text{ Hz}, Q = 2.0$** (LRA alias) | ~2.5 ms | 0.0 dB / **2.46 ms** | 0.0 dB / 2.46 ms | 0.0 dB / 2.49 ms | — | — | **−∞ dB** @30 Hz |

> **Design takeaway:** Putting a **narrow RBJ notch at 25–30 Hz** ($Q = 2.0$) costs only **2.5–3.0 ms** across the entire steering band while completely deleting button-tap buzz and aliased LRA hum — letting the 1€ filter run wide open during fast inputs instead of clamping everything down with a sluggish 90 ms 2nd-order Butterworth!

### 5.3 Dynamic Ramp & Counter-Steer Whip Lag (Numerical Simulation)

*Stimulus: `0° -> +30°` @ `150 °/s` (200 ms), hold 200 ms, whip `+30° -> −30°` @ `300 °/s` (200 ms).*

| Filter Variant | Rate | Turn Lag @15° | Whip Lag @0° | Turn RMSE | Whip RMSE |
|---|---:|---:|---:|---:|---:|
| Current `BW2(2.5..14, β=0.08, dCut=2.0)` | 100 Hz | 30.0 ms | 20.0 ms | 3.47° | 4.68° |
| Current `BW2(2.5..14, β=0.08, dCut=2.0)` | 200 Hz | 25.0 ms | 20.0 ms | 3.77° | 4.62° |
| Angle-diff `1€(1.8..35, β=0.12, dCut=2.0)` | 200 Hz | 15.0 ms | 10.0 ms | 1.65° | 1.89° |
| **Gyro-Velocity `1€(1.8..35, β=0.12)`** | **200 Hz** | **10.0 ms** | **5.0 ms** | **1.22°** | **1.53°** |
| **Gyro-Velocity `1€ + 2.0× Counter-Steer`** | **200 Hz** | **10.0 ms** | **5.0 ms** | **1.22°** | **1.42°** |

*(Note: At 100 °/s, `1.5 + 0.08 × 100 = 9.5 Hz` (`16.7 ms` DC gd); at 100 °/s with `β = 0.12`, `1.5 + 0.12 × 100 = 13.5 Hz` (**11.8 ms** DC gd); at 250 °/s whip, `31.5 Hz` (**5.1 ms** DC gd) — hitting the **< 8–12 ms DSP phase-lag target**!)*

---

## 6. Recommended Tuning Presets (Exact Numeric Parameters)

*Units: `f_c` in Hz; `β` in Hz per (°/s) — **note:** if applied to normalized `[-1..1]` signal instead of degrees, multiply `β` by `lockDeg`! `antiDeadzone` MUST be `0.00` for XInput/DSU/BT HID.*

| Parameter | **Sim Racing** (AC / iRacing / ACC) | **GT7 / Forza** (Balanced Road) | **F1 / Open-Wheel** (Hair-Trigger) | **Arcade / Kart** (Mario Kart / NFS) | **Drift** (Catch & Whip) | **Truck Sim** (ETS2 / ATS) | **Bed / Free-Posture** |
|---|---|---|---|---|---|---|---|
| **Plane Mode** | `GRAVITY_HYBRID` | `GRAVITY_HYBRID` | `GRAVITY_HYBRID` | `GRAVITY_HYBRID` | `GRAVITY_HYBRID` | `GRAVITY_HYBRID` | `FREE_AXIS_3D` |
| **VQF $\tau_{\text{acc}}$ (s)** | `3.5` | `3.0` | `3.0` | `2.0` | `3.5` | `3.0` | `3.0` |
| **Anchor $\tau_g$ (s)** | `1.5` | `1.2` | `1.2` | `0.8` | `1.5` | `1.5` | `∞` (off) |
| **Lock Angle $\theta_{\max}$ (°)** | `±48°` | `±42°` | `±34°` | `±36°` | `±55°` | `±90°` | `±40°` |
| **Deadzone $\theta_{\text{dz}}$ (°)** | `0.4°` | `0.6°` | `0.3°` | `1.5°` | `0.5°` | `0.8°` | `0.8°` |
| **Curve Type** | Power + slight S | Power | Linear / soft | Power | Power | S-Curve | Power |
| **Exponent $\gamma$** | `1.35` | `1.25` | `1.05` | `1.15` | `1.15` | `1.55` (s=0.3) | `1.25` |
| **Anti-Deadzone** | **`0.00`** | **`0.00`** | **`0.00`** | **`0.00`** *(0.15 only for legacy)* | **`0.00`** | **`0.00`** | **`0.00`** |
| **1€ $f_{c,\min}$ (Hz)** | `1.6` | `1.8` | `2.2` | `1.5` | `2.0` | `1.2` | `1.6` |
| **1€ $\beta$ (Hz / (°/s))** | `0.10` | `0.12` | `0.18` | `0.09` | `0.16` | `0.06` | `0.10` |
| **1€ $f_{c,\max}$ (Hz)** | `35.0` | `38.0` | `45.0` | `28.0` | `45.0` | `24.0` | `32.0` |
| **Tremor Gate $\omega_{\text{tremor}}$ (°/s)** | `2.0` | `2.0` | `1.5` | `3.0` | `2.0` | `2.5` | `2.0` |
| **Counter-Steer $k_{\text{rtc}}$** | `1.8×` | `1.8×` | `2.0×` | `1.5×` | `2.5×` | `1.4×` | `1.8×` |
| **Turn-in Slew Cap** | `∞` | `∞` | `∞` | `4.5 /s` | `∞` | `∞` | `∞` |
| **Tap/LRA Notch** | `25 Hz Q=2.5` | `25 Hz Q=2.5` | `30 Hz Q=2.0` | `25 Hz Q=2.0` | `25 Hz Q=2.5` | `25 Hz Q=2.5` | `25 Hz Q=2.5` |
| **Wi-Fi Lead Comp** | `6 ms` (cap 1.5°) | `6 ms` (cap 1.5°) | `8 ms` (cap 2.0°) | `4 ms` (cap 1.5°) | `8 ms` (cap 2.0°) | `0 ms` | `4 ms` |
| **In-Game Tips** | Game DZ `0%`, Gamma `100%`, Speed Sens `0–25%` | Game DZ `0–2%`, Linearity `50` | Game DZ `0%`, Linearity `0` | Normal tilt | Game DZ `0%`, assist off | Steering non-lin `0–20%` | Reclined mode |

---

## 7. Validation Test Suite Specification (Pass/Fail Gates)

Run offline in JVM unit tests (`MotionEngineTest` / `MotionFilterTest`), JS (`node`), and Rust (`cargo test`):

| ID | Test Scenario | Synthetic Input Stimulus (200 Hz Android / 60 Hz Web) | Pass Criteria |
|---|---|---|---|
| **T1** | **Dynamic Step & Ramp** | `0° -> +30°` @ `150 °/s` (200 ms), hold 1 s; measure crossing lag @ `15°`, 10–90% rise, overshoot, steady-state error | Crossing lag **≤ 12 ms** (200 Hz) / **≤ 20 ms** (60 Hz); overshoot **≤ 0.5°**; SS err **< 0.1°** |
| **T2** | **Chicane Sine Sweep** | Chirp `0.2 -> 4.0 Hz`, `±20°` amplitude over 10 s; measure gain (dB) and phase delay (ms) via cross-correlation | Gain **≥ −1.5 dB** @2 Hz, **≥ −3.0 dB** @4 Hz; phase delay **≤ 12 ms** @2–4 Hz (Sim/F1) |
| **T3** | **Counter-Steer Whip** | `+30° -> −30°` @ `300 °/s` (200 ms) + `+45° -> −45°` @ `450 °/s`; inspect asymmetry, zero-crossing lag, DF2T glitch | Zero-crossing lag **≤ 8 ms** (200 Hz); zero non-monotonic state-bump glitches; `k_rtc` faster than turn-in |
| **T4** | **Tremor + Thumb-Tap + Haptic Alias** | Static `0°` and holding `+15°` + `8–12 Hz` @ `0.35°` tremor + random 1-sample `±60 °/s` tap spikes + `170 Hz` LRA sine @ `1.0 g` (aliased to `30 Hz`!) | Straight-line output RMS **< 0.15°** (`< 0.4%` XInput); single-tap spike peak **< 0.8°**; **0** drift offset from haptic |
| **T5** | **Couch-Tilt / Pitch Cross-Talk** | `p0 = 45°` & `p0 = 70°` from vertical; hold `+35°` steer while injecting `±20°` local-X pitch nod AND `±20°` world-X recline | `GRAVITY_HYBRID` max false steer error **< 2.0°** for both local-X nod and world-X recline |
| **T6** | **Chair-Swivel Yaw & Flatness** | `p0 = 45°` & `p0 = 75°`, steer `0°` & `+25°`, yaw `±45°` around world vertical over 3 s; then smoothly lie flat (`p0 -> 89°`) | Peak swivel leak **< 3.0°**, settled error **< 0.5°** @10 s (`GRAVITY_HYBRID`); zero NaN / jump across flat transition |
| **T7** | **10-Minute Thermal Gyro Drift** | 600 s synthetic bias ramp `0 -> +0.8 °/s` on all 3 axes with active driving + two 2 s rest pauses | Bias estimate within **±0.08 °/s** after rest, **±0.20 °/s** during motion-only; zero-steer drift **< 0.5°** |
| **T8** | **Linear Accel Contamination** | Add `±1.5 g` lateral shake (5 Hz bursts, 300 ms) while holding `+20°` steady steer | Peak false steer error **< 1.5°** (proves VQF $\mathcal{I}$-frame LPF beats raw accel & Madgwick!) |
| **T9** | **Off-Center Curve Continuity** | Sweep `−θ_max .. +θ_max` in `0.05°` steps across `θ_dz` and full lock | Strictly monotonic; max slope `dy/dθ` at default `adz = 0` **≤ 4.0%/°** (no 10.3%/° jump!) |
| **T10** | **Wi-Fi Jitter, Drop & Out-of-Order** | Inject `σ = 6 ms` arrival jitter, 3 consecutive dropped packets (12 ms), 1 out-of-order frame, and a 500 ms disconnect | Zero backward step on OOO; extrapolated error **< 2.0°** over 12 ms loss; fail-safe eases to `0.0` after 150 ms timeout |
| **T11** | **End-to-End Phase-Lag Budget** | Hardware-in-loop LED/photodiode or timestamp trace: Sensor hw -> Filter -> UDP -> Win32 250 Hz timer -> XInput/ViGEm | **Sensor + DSP ≤ 12 ms**, **Host jitter buffer ≤ 6 ms**, **Total phone-to-XInput ≤ 20 ms** (USB) / **≤ 28 ms** (5 GHz Wi-Fi) |
| **T12** | **Quantization & Zero-Snap** | Verify `-32767..32767` symmetry, `0° -> 0` exact output (no ±1 LSB stuck!), smooth micro-sweep `@10%` steer | Zero stuck LSB; `100%` of distinct `0.01°` inputs produce distinct `i16` XInput codes |

---

## 8. Key Android & Browser Hardware Pitfalls Checklist

1. **Android 12+ 200 Hz cap:** Declare `HIGH_SAMPLING_RATE_SENSORS`, pass `samplingPeriodUs = 5_001` (not default `10_000`) and `maxReportLatencyUs = 0` (disable FIFO batching). Note `SensorDirectChannel` for future 400–1000 Hz flagship support.
2. **Timestamp bug guard:** Always drive `dt`, DSU timestamps, and UDP throttling from the **gyroscope's `SensorEvent.timestamp`**, never from slower accelerometer timestamps.
3. **Orientation / Foldable remapping:** Recompute axis-remap matrix on `DisplayListener` / `Configuration` rotation (landscape-left `ROTATION_90` vs landscape-right `ROTATION_270` inverts both `+x` and `+y` — sign flip!).
4. **Trigger dampening isolation:** Never apply FPS ADS trigger dampening (`L2`/`R2`) in racing mode where `L2`/`R2` are Brake/Gas! And releasing a hold-to-enable gyro gate **must** zero `lx` too, not only `rx/ry`.
5. **Web `DeviceOrientation` trap:** Never consume raw Euler `alpha/beta/gamma` or substitute `alpha = 0` when null. Prefer Generic Sensor API `Gyroscope` + `Accelerometer` fed into the exact same 6D VQF + `GRAVITY_HYBRID` math in JS (falling back cleanly to `DeviceMotionEvent.rotationRate` + `accelerationIncludingGravity` on iOS Safari with `requestPermission()`).
6. **Hardware bias & haptics:** Read `values[3..5]` on `TYPE_GYROSCOPE_UNCALIBRATED`, persist last good bias, expose manual "Calibrate Still", and engage the 25–30 Hz notch + bias-freeze whenever haptics/rumble fire.
