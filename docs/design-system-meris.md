# FlipPad Design System — Anodized Instrument (`meris lvx` Hardware Language)

> **Visual Reference:** Riotters `meris lvx` Delay Effect UI Redesign (`https://dribbble.com/shots/27408191-Delay-Effect-UI-Redesign`), cross-informed by Meris LVX / Mercury X physical pedals, Teenage Engineering (`TP-7`, `TX-6`, `OP-1 Field`), Dieter Rams / Braun, Elektron, Panic Playdate, Neural DSP / Polychrome DSP / FabFilter, Rauno Freiberg (`rauno.me/craft`), and Emil Kowalski (`emilkowal.ski` / `animations.dev`).
> **Product Mode:** **Operate** (low-latency wireless input instrument — precision, legibility, tactile affordance, zero latency theater).
> **Scope:** Authoritative engineering specification for ALL FlipPad surfaces — **Android Kotlin/Compose** (`FlipPadTheme.kt`, `HardwarePrimitives.kt`, `GamepadWidgets.kt`, all 5 screens), **Web Mobile Controller** (`windows-companion-rs/web/index.html`, `style.css`, `app.js`), **Windows Desktop Control Window** (`windows-companion-rs/web/desktop.html`, `src/tray.rs`, `src/server.rs`), and branding/manifest assets.
> **Zero External CDNs:** All fonts, grain textures, icons, and styles are self-hosted offline inside `FlipPad.exe` (`include_bytes!`) and the Android APK (`res/font/`).

---

## 1. Visual Thesis & Reference Anatomy

FlipPad replaces its previous dark Flipper-style obsidian/orange UI (`#09090C` / `#FF8C00`) with a **precision machined studio instrument** resting on a bright neutral studio backdrop:

| Physical Layer | Reference Detail (`meris lvx`) | FlipPad Translation |
|---|---|---|
| **Studio Backdrop** | Neutral gallery light grey | `#E8EAE8` (with optional subtle radial top-left studio light falloff to `#DDE0DD`). |
| **Outer Housing / Bezel** | Stippled brushed-silver anodized aluminum, chamfered corners | Linear base `#CACCC7 -> #BFC1BC` + fine monochrome SVG `<feTurbulence>` stipple/anodized grain (`opacity: 0.055`, never muddy), outer radius `16px` / `16.dp` (desktop console), `14px` / `14.dp` (mobile edge bezel), top specular highlight `1px rgba(255,255,255,0.55)`, soft offset contact shadow `0 18px 42px -12px rgba(20,24,22,0.22), 0 4px 10px -2px rgba(20,24,22,0.12)`. Bottom-right engraved badge: `flippad [v1.0.7]` in `#434642` (`5.27:1` AA on `#BFC1BC`, recessed `0 1px 0 rgba(255,255,255,0.35)`). |
| **Modular Ceramic Panels** | Matte off-white ceramic/aluminum plates separated by dark channels | Surface `#F4F4F1` (range `#F1F1EE` recessed -> `#F7F7F5` crown), `10–14px` / `dp` corner radius, ultra-thin `1px` crisp bevel edge (`rgba(255,255,255,0.8)` top, `rgba(17,18,20,0.09)` bottom). Separated by **recessed matte-black shadow channels** (`#16181A`, `6px` gap on desktop / `5px` gap on mobile) so modules read as bolted plates inside one chassis, NEVER floating web cards. |
| **Recessed OLED Center Cavity** | Matte-black recessed glass screen with subtle top sheen, **zero neon border** | Screen cavity `#0C0D10 -> #101114` with subtle glass top sheen (`#17181C` top 22% gradient fade), recessed inset shadow `inset 0 2px 6px rgba(0,0,0,0.72), 0 1px 0 rgba(255,255,255,0.65)`. Flanked left/right by **vertical dot-matrix LED VU/telemetry columns**. Center holds thin/light lowercase geometric title (`air mouse`, `gt racing`, `keyboard`, `macro deck`, `link host`), thin-stroked rounded preset/status box (`[ 01 ]`, `[ GT ]`, `[ 2MS ]`), and bottom-flanking micro-readouts (`-14.2° steer`, `200 Hz gyro`). |
| **Rotary Encoders (Style A — Ceramic)** | Large ceramic-white rimmed dials with dark chamfer & radial detent ring | Concentric outer recessed well (`#E2E3DF` inset), thick dark chamfer (`#232528`), matte ceramic face (`#F6F6F3 -> #E9EAE5`), bold `#161719` radial indicator tick mark, soft offset shadow (`2px 5px 10px rgba(0,0,0,0.18)`), surrounded by **11–13 pinpoint radial detent dots** (`#9A9D99` off, `#161719` active/passed, optional `#FF5A1A` peak dot inside OLED-coupled dials). |
| **Rotary Encoders (Style B — Spun Metal)** | CNC lathe-turned black anodized spun-metal knobs | Multi-layer anisotropic radial conic gradient (`#181A1D / #3F4348 / #121417 / #51565B / #16181B`) that **rotates gently with value**, fine concentric micro-groove rings, chamfered rim, `#F4F4F1` laser-etched indicator notch. Central selector/preset dial flanked by curved SVG arc arrows `( ● )`. |
| **Brushed Steel Tactile Footswitches** | Concentric turned-aluminum circular switches | Outer dark recess collar (`#1D1F22`), beveled bright steel ring (`#DFE1DD -> #9EA19C`), fine concentric radial-brushed cap (`#CFD2CD -> #ECEEEB`), crisp offset directional shadow. On press: shadow collapses, cap translates down `1.5px` + scales to `0.96`. |
| **Domed Amber-Orange LED Jewels** | Glossy domed incandescent lens above each switch | **Off:** matte recessed neutral-grey `#AEB0AD` with subtle dark bezel `#767977`. **On:** glowing incandescent amber-orange core `#FF5A1A`, deep rim `#C93D00`, pinpoint specular highlight dot `#FFBF75` top-left, **gentle recessed glow halo ONLY on lit LEDs** (`0 0 0 1px rgba(17,18,20,0.35), 0 0 8px 1px rgba(255,90,26,0.48), 0 0 16px 3px rgba(255,90,26,0.18)`). |
| **Silkscreen Routing Rules** | Hairline rules linking switches with centered legend labels | `1px` hairline `#4B4E50` (`opacity: 0.45` for line rule, `#4B4E50` full opacity for centered label text `7.61:1` AAA on `#F4F4F1`), e.g. `── recenter ──`, `── calibrate ──`, `── reset ──`, `── update ──`. |

### Anti-Slop & Craft-Floor Commitments Inside This World
- **Zero neon borders or halos** on OLED cavities, panels, buttons, or sliders — glow exists *exclusively* inside physically lit domed amber LED jewels and faint lit OLED dot-matrix pixels.
- **Zero one-sided accent bars** (`border-left: 3px solid ...` on rounded boxes) and **zero gradient text**.
- **Zero nested card-soup** — modules sit directly inside the anodized chassis channels; related controls group via hairline silkscreen rules, never card-in-card-in-card.
- **Zero Unicode arrows/emojis** as UI icons — every icon uses a single consistent `1.75px` stroke weight SVG (`stroke-linecap="round" stroke-linejoin="round"` on web; Material Rounded / `ImageVector` on Android).
- **Mono strictly for measurement/data** — angles (`-14.2°`), rates (`200 Hz`), RTT (`2ms`), preset brackets (`[ GT ]`), IPs, fingerprints, version strings, and diagnostics logs. Prose, panel labels, and buttons use geometric sans (`Hanken Grotesk`).
- **Existing `OLED DIM` sleep mode preserved** — tapping `OLED DIM` dims the full interface into a low-luminance night scrim (`#050507`, dim `#8A3C18` text) for dark-room bedside/living-room play.

---

## 2. Live-Site & Craft Research Synthesis

Key principles distilled from studying real-world hardware instruments and top web/native craft references:

1. **Meris LVX / Mercury X Hardware Language** ([meris.us](https://www.meris.us/), [Riotters Dribbble Shot](https://dribbble.com/shots/27408191-Delay-Effect-UI-Redesign)):
   - Separation between **primary performance controls** (large ceramic knobs / footswitches with instant muscle memory) and **parameter deep-editing** (OLED screen + contextual C1/C2/C3 encoders).
   - White powder-coated / brushed aluminum chassis paired with stark dark recessed display eliminates glare and keeps the player's eye anchored on the active parameter cavity.
2. **Teenage Engineering (`TP-7`, `TX-6`, `OP-1 Field`) & Braun / Dieter Rams** ([teenage.engineering](https://teenage.engineering/products/tp-7)):
   - Strict neutral field (silver/off-white/matte black) where **one single chromatic accent** (incandescent amber-orange) carries 90% of status meaning; green/red reserved strictly for link/error truth.
   - Mechanical honesty: encoder rotation reflects value directly with zero decorative lag; tactile switch press gives unmistakable immediate response (`< 50ms`).
3. **Elektron, Playdate, Neural DSP, FabFilter, Polychrome DSP, Arturia**:
   - **Playdate** proves low-density monochrome/dot-matrix OLED layouts outperform cluttered HD dashboards in peripheral vision (critical while looking at a racing monitor!).
   - **FabFilter** keeps live interactive visualization inside the display cavity (steering angle arc / touch reticle) rather than burying controls under dead chrome.
   - **Neural DSP / Polychrome DSP** balance anisotropic metal realism with crisp low-latency 60–120 FPS interaction using pre-baked gradients and GPU-composited transforms (no heavy real-time canvas noise shaders every frame).
4. **Rauno Freiberg (`rauno.me/craft`) — Precision Dial & Direct Manipulation**:
   - Bypass framework re-render bottlenecks on continuous rotary drags (`pointermove`/`wheel`): store raw angle in a JS ref / Compose `Animatable` or `MutableFloatState` and write `transform: rotate(...)` directly at display refresh rate.
   - Shift/slow-drag precision ratio (vertical drag = `180px` full sweep; holding `Shift` = `540px` fine sweep; double-click/double-tap = snap to default).
   - Pointer capture (`setPointerCapture`) so drags never stall when leaving the knob radius.
5. **Emil Kowalski (`emilkowal.ski` / `animations.dev`) — Tactile Timing & Restraint**:
   - **Never use `ease-in`** on user-initiated UI reactions — it feels like latency. Always use strong `ease-out` (`cubic-bezier(0.23, 1, 0.32, 1)` or `cubic-bezier(0.16, 1, 0.3, 1)`).
   - **Never scale from `0`** — real physical parts retain mass; footswitches compress from `1.0` to `0.96`, modal sheets enter from `0.97` + `translateY(8px)`.
   - Keep **100% of routine UI feedback under `220ms`**; exit faster than entrance (`140ms` exit vs `190ms` enter).
   - Hover motion never shifts the hit target itself (animate inner `.cap` or child element only).
6. **Motion (`motion.dev`) & Jetpack Compose `spring()` Physics**:
   - Prefer critically damped / non-bouncy springs for instrument mechanics (`Spring.DampingRatioNoBouncy = 1.0f`):
     - Tactile switch press/release: `stiffness = Spring.StiffnessHigh` (`~10000f` press) / `Spring.StiffnessMedium` (`~1500f` release) — zero cartoonish overshoot!
     - Rotary detent snap: `dampingRatio = 0.88f, stiffness = 2600f` (micro mechanical click feel, < 1px settle).
     - OLED screen crossfade / sheet: `tween(180, easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f))`.

### Hardware Rendering Techniques (Zero Heavy Runtime Cost)
- **Stippled Anodized Aluminum Texture:** Generate one tiny inline SVG `<feTurbulence type="fractalNoise" baseFrequency="0.9" numOctaves="3" stitchTiles="stitch"/>` data URI tile (`128×128`) composited once via CSS `background-image` with `opacity: 0.055` (`mix-blend-mode: multiply` / overlay). On Android Compose, bake a single `128×128` `ImageBitmap` tile once in `remember {}` with deterministic `Random` monochrome speckle (`alpha = 8..16 / 255`) drawn with `BitmapShader(..., TileMode.REPEAT)` — **zero per-frame noise allocation**.
- **Anisotropic Spun-Metal Knob:** Layer (1) rotating `conic-gradient` specular lobes (8 stops alternating `#15171A`, `#484D53`, `#111316`, `#565C62`), (2) fixed radial rim vignette + chamfer highlight, (3) optional tiny concentric SVG grooves (`repeating-radial-gradient(circle, rgba(255,255,255,0.03) 0 1px, transparent 1px 2.5px)`), and (4) rotating indicator notch layer. On Android, draw `SweepGradient` rotated inside `withTransform { rotate(angleDeg) }` inside `Canvas` + crisp radial bevel stroke.
- **VU Dot-Matrix Ballistics:** Real audio/telemetry meter physics driven by `requestAnimationFrame` (web) / `withFrameNanos` (Compose), **only running when the meter signal is active or decaying** (idle stops cleanly to zero CPU/battery!):
  - **Attack time constant:** `τ_attack = 16 ms` (`coeff = 1 - exp(-dt / 0.016)`) — snappy transient climb (`12–20 ms` range).
  - **Decay time constant:** `τ_decay = 220 ms` (`coeff = 1 - exp(-dt / 0.220)`) — smooth musical fallback (`180–260 ms` range).
  - **Peak-hold dot:** latches at local max for **`600 ms`**, then falls linearly at **`0.95` full-scale / sec** until caught by live level or reaching `0`.
  - **Column grid:** `5 cols × 14 rows` (desktop OLED flanks) or `3 cols × 12 rows` (mobile OLED flanks). Unlit dots `#22252A`; lit normal dots `#EFEFE9`; upper-mid dots (`>= 70%`) `#FFBF75`; peak/clip rows (`>= 88%`) `#FF5A1A`; peak-hold pixel stays crisp white/amber for `600 ms`.
- **Incandescent LED Jewel Ignition / Afterglow:**
  - Instant filament heat-up: **`35 ms` rise** (`cubic-bezier(0.16, 1, 0.3, 1)`).
  - Warm phosphor/filament cool-down: **`180 ms` fall** (`cubic-bezier(0.25, 0.46, 0.45, 0.94)`).
  - Animate `opacity` on the pre-rendered lit overlay layer (with pre-baked `box-shadow` glow!) rather than animating `box-shadow` blur directly on mobile GPUs.
- **Rotary Encoder Interaction Contract (Web & Android):**
  - Hit target: `>= 48×48 dp` / `48×48 px` (even if visual cap is `42px`).
  - Vertical drag: `180 px/dp` full range (`-135°` to `+135°`, `270°` sweep). Holding `Shift` (web) = `3×` fine resolution.
  - Mouse wheel (desktop): `1` detent step per tick (`preventDefault()`).
  - Keyboard (desktop): `ArrowUp`/`ArrowRight` (`+step`), `ArrowDown`/`ArrowLeft` (`-step`), `PageUp`/`PageDown` (`±5×`), `Home`/`End` (min/max), `Enter`/double-click (reset default). Full `role="slider"`, `aria-valuemin`, `aria-valuemax`, `aria-valuenow`, `aria-valuetext`.
  - Android: `detectVerticalDragGestures` + `semantics { setProgress { ... } }` + `flippadTick()` haptic **on each detent crossing** (NOT every pixel!).
  - Accessibility: Every knob still displays its numeric value in a ceramic micro-readout or OLED pill so users never have to guess dial position.

---

## 3. Offline Self-Hosted Typography (SIL OFL 1.1)

**Avoided AI defaults:** `Inter`, `Space Grotesk`, `IBM Plex`, `DM Sans`, `Roboto` as brand display, system Arial/Segoe UI.

### Selected Pairing

| Role | Family | License | Weights Bundled | Why It Fits `meris lvx` |
|---|---|---|---|---|
| **Display + Panel UI + Silkscreen** | **`Hanken Grotesk`** | SIL OFL 1.1 | `300` (Light), `400` (Regular), `500` (Medium), `600` (SemiBold) | Crisp Swiss/architectural neo-grotesk. `300 Light` gives the airy lowercase OLED titles (`air mouse`, `gt racing`, `link host`) the exact boutique DSP look; `500 Medium` sits razor-sharp on ceramic silkscreen rules. |
| **OLED Numerals + Data + Brackets** | **`Red Hat Mono`** | SIL OFL 1.1 | `400` (Regular), `500` (Medium) | Engineered by MCKL/Pentagram for technical instrument labeling. Unmistakable `0/O` & `1/l/I`, built-in tabular figures (`font-variant-numeric: tabular-nums`), ideal for `[ 01 ]`, `[ GT ]`, `-14.2°`, `200 Hz`, IP/fingerprint/diagnostics. |

> **Backup verified single-foundry option:** `Red Hat Text` (`400/500/600`, `42.8 KB` WOFF2) pairs identically with `Red Hat Mono`, though `Hanken Grotesk 300` matches the thin `meris lvx` OLED headline weight much more faithfully.

### Verified Offline Bundle Sizes & Official Download URLs

> **Note:** Files are **NOT** copied into the repo by `design-scout`. Authors should download these verified URLs into the paths below and commit the `OFL.txt` license notices alongside them.

#### Web / `FlipPad.exe` (`windows-companion-rs/web/fonts/` — **73.9 KB total**)
| Target File | Bytes | Verified Official URL |
|---|---:|---|
| `hanken-grotesk-300.woff2` | `14,684` | `https://cdn.jsdelivr.net/npm/@fontsource/hanken-grotesk/files/hanken-grotesk-latin-300-normal.woff2` |
| `hanken-grotesk-400.woff2` | `13,684` | `https://cdn.jsdelivr.net/npm/@fontsource/hanken-grotesk/files/hanken-grotesk-latin-400-normal.woff2` |
| `hanken-grotesk-500.woff2` | `14,004` | `https://cdn.jsdelivr.net/npm/@fontsource/hanken-grotesk/files/hanken-grotesk-latin-500-normal.woff2` |
| `hanken-grotesk-600.woff2` | `13,040` | `https://cdn.jsdelivr.net/npm/@fontsource/hanken-grotesk/files/hanken-grotesk-latin-600-normal.woff2` |
| `red-hat-mono-400.woff2` | `9,088` | `https://cdn.jsdelivr.net/npm/@fontsource/red-hat-mono/files/red-hat-mono-latin-400-normal.woff2` |
| `red-hat-mono-500.woff2` | `9,392` | `https://cdn.jsdelivr.net/npm/@fontsource/red-hat-mono/files/red-hat-mono-latin-500-normal.woff2` |
| `OFL-HankenGrotesk.txt` | `4,402` | `https://raw.githubusercontent.com/google/fonts/main/ofl/hankengrotesk/OFL.txt` |
| `OFL-RedHatMono.txt` | `4,394` | `https://raw.githubusercontent.com/google/fonts/main/ofl/redhatmono/OFL.txt` |

#### Android APK (`android/app/src/main/res/font/` — **234.4 KB** lean / **291.6 KB** full)
Static TTFs are recommended over variable fonts so Android 9–15 (`minSdk = 28`) OEM renderers never glitch weight axes:

| Target File | Bytes | Verified Official URL |
|---|---:|---|
| `hanken_grotesk_light.ttf` (300) | `57,220` | `https://fonts.gstatic.com/s/hankengrotesk/v12/ieVq2YZDLWuGJpnzaiwFXS9tYvBRzyFLlZg_f_Nc7WZa4Q.ttf` |
| `hanken_grotesk_regular.ttf` (400) | `57,248` | `https://fonts.gstatic.com/s/hankengrotesk/v12/ieVq2YZDLWuGJpnzaiwFXS9tYvBRzyFLlZg_f_Ncs2Za4Q.ttf` |
| `hanken_grotesk_medium.ttf` (500) | `57,240` | `https://fonts.gstatic.com/s/hankengrotesk/v12/ieVq2YZDLWuGJpnzaiwFXS9tYvBRzyFLlZg_f_NcgWZa4Q.ttf` |
| `hanken_grotesk_semibold.ttf` (600, optional) | `57,212` | `https://fonts.gstatic.com/s/hankengrotesk/v12/ieVq2YZDLWuGJpnzaiwFXS9tYvBRzyFLlZg_f_NcbWFa4Q.ttf` |
| `red_hat_mono_regular.ttf` (400) | `31,348` | `https://fonts.gstatic.com/s/redhatmono/v16/jVyY7nDnA2uf2zVvFAhhzEs-VMSjJpBTfgjwQV3I-7E.ttf` |
| `red_hat_mono_medium.ttf` (500) | `31,384` | `https://fonts.gstatic.com/s/redhatmono/v16/jVyY7nDnA2uf2zVvFAhhzEs-VMSjJpBTfgjwQW_I-7E.ttf` |

> **Rust Server Wiring (`windows-companion-rs/src/server.rs`):**
> 1. Add `include_bytes!("../web/fonts/<file>")` constants for all 6 `.woff2` files.
> 2. Match `"/fonts/<file>" => Some((ASSET_..., "font/woff2"))` with `Cache-Control: public, max-age=31536000, immutable`.
> 3. Explicitly add `font-src 'self';` inside `CSP_HEADER` (`src/server.rs:75`) alongside `default-src 'self'`.
> 4. Keep `@font-face` declarations with `font-display: swap` inside `style.css` and `desktop.html`.

---

## 4. Exact Design Tokens & Verified Contrast Table

### 4.1 CSS Custom Properties (Web Mobile `style.css` & Desktop `desktop.html`)

```css
:root {
  /* Studio Backdrop & Anodized Aluminum Chassis */
  --studio-bg: #e8eae8;
  --studio-bg-edge: #dde0dd;
  --chassis-top: #caccc7;
  --chassis-mid: #c4c6c1;
  --chassis-bot: #bfc1bc;
  --chassis-channel: #16181a;       /* 5-7px recessed panel divider gap */
  --chassis-bevel-hi: rgba(255, 255, 255, 0.58);
  --chassis-bevel-lo: rgba(17, 18, 20, 0.24);
  --chassis-shadow:
    0 20px 44px -14px rgba(18, 22, 20, 0.24),
    0 4px 12px -2px rgba(18, 22, 20, 0.12),
    inset 0 1px 0 var(--chassis-bevel-hi),
    inset 0 -1.5px 0 var(--chassis-bevel-lo);

  /* Modular Ceramic Sub-Panels */
  --ceramic-hi: #f7f7f5;
  --ceramic: #f4f4f1;
  --ceramic-lo: #f1f1ee;
  --ceramic-well: #e6e7e3;
  --ceramic-edge-hi: rgba(255, 255, 255, 0.85);
  --ceramic-edge-lo: rgba(17, 18, 20, 0.12);
  --ceramic-shadow:
    inset 0 1px 0 var(--ceramic-edge-hi),
    inset 0 -1px 0 var(--ceramic-edge-lo);

  /* Recessed OLED Glass Cavity (Zero neon borders!) */
  --oled-void: #0c0d10;
  --oled-bg: #101114;
  --oled-sheen: #17181c;
  --oled-dot-off: #22252a;
  --oled-stroke: rgba(242, 242, 238, 0.34);
  --oled-recess:
    inset 0 2px 7px rgba(0, 0, 0, 0.78),
    inset 0 0 0 1px rgba(0, 0, 0, 0.88),
    0 1px 0 rgba(255, 255, 255, 0.65);

  /* Ink on Ceramic / Aluminum (WCAG AA/AAA verified below) */
  --ink: #161719;                   /* 16.28:1 on #F4F4F1 */
  --ink-label: #333538;             /* 11.16:1 on #F4F4F1 */
  --ink-secondary: #4e5154;         /*  7.25:1 on #F4F4F1 */
  --ink-muted: #595c5f;             /*  6.11:1 on #F4F4F1 */
  --ink-silkscreen: #4b4e50;        /*  7.61:1 on #F4F4F1 */
  --ink-engraved: #434642;          /*  5.27:1 on #BFC1BC */
  --rule-hairline: rgba(75, 78, 80, 0.42);

  /* Ink on OLED Cavity (WCAG AA/AAA verified below) */
  --oled-ink: #f2f2ee;              /* 16.82:1 on #101114 */
  --oled-ink-2: #c5c7c4;            /* 11.09:1 on #101114 */
  --oled-micro: #9b9e9d;            /*  6.99:1 on #101114 */
  --oled-amber: #ff844d;            /*  7.79:1 on #101114 */

  /* Incandescent Amber-Orange Accent (LEDs & status truth) */
  --amber-led: #ff5a1a;             /* LED jewel core + OLED peak dot ONLY (NEVER text on ceramic!) */
  --amber-led-rim: #c93d00;
  --amber-led-spec: #ffbf75;
  --amber-led-off: #aeb0ad;
  --amber-led-off-ring: #747775;
  --amber-led-glow:
    0 0 0 1px rgba(17, 18, 20, 0.42),
    0 0 8px 1px rgba(255, 90, 26, 0.50),
    0 0 18px 3px rgba(255, 90, 26, 0.20);
  --amber-ink-ceramic: #b83800;     /*  5.29:1 AA text/badge on #F4F4F1 */
  --amber-fill-ceramic: #b83800;    /*  5.83:1 with #FFFFFF label */

  /* Semantic Status (restained hardware enamel) */
  --ok-ceramic: #126a39;            /*  6.06:1 on #F4F4F1 */
  --ok-oled: #4ade80;               /* 10.83:1 on #101114 */
  --warn-ceramic: #8f4a00;          /*  6.05:1 on #F4F4F1 */
  --warn-oled: #ffb84d;             /* 10.98:1 on #101114 */
  --err-ceramic: #b22026;           /*  6.09:1 on #F4F4F1 */
  --err-oled: #ff6b6e;              /*  6.81:1 on #101114 */
  --cyan-oled: #67d4f5;             /* 11.07:1 on #101114 */

  /* Brushed Steel Footswitch & Spun Metal */
  --steel-outer: #1d1f22;
  --steel-bevel-hi: #dfe1dd;
  --steel-bevel-lo: #9ea19c;
  --steel-cap-hi: #eceeeb;
  --steel-cap-lo: #cfd2cd;
  --spun-dark: #141619;
  --spun-lobe: #4d5258;
  --spun-notch: #f4f4f1;

  /* Typography */
  --font-sans: 'Hanken Grotesk', system-ui, -apple-system, sans-serif;
  --font-mono: 'Red Hat Mono', ui-monospace, 'Cascadia Mono', Consolas, monospace;

  /* Geometry */
  --r-chassis-desktop: 16px;
  --r-chassis-mobile: 14px;
  --r-panel: 12px;
  --r-oled: 10px;
  --r-key: 6px;
  --r-box: 4px;
  --gap-channel-desktop: 6px;
  --gap-channel-mobile: 5px;

  /* Motion Curves & Durations */
  --ease-out-mech: cubic-bezier(0.23, 1, 0.32, 1);
  --ease-out-snappy: cubic-bezier(0.16, 1, 0.3, 1);
  --ease-led-fall: cubic-bezier(0.25, 0.46, 0.45, 0.94);
  --dur-press: 55ms;
  --dur-release: 180ms;
  --dur-led-on: 35ms;
  --dur-led-off: 180ms;
  --dur-oled-swap: 180ms;
  --dur-sheet-in: 220ms;
  --dur-sheet-out: 140ms;
}
```

### 4.2 Android Kotlin / Jetpack Compose Tokens (`FlipPadTheme.kt`)

```kotlin
object FlipPadColors {
    // Studio & Anodized Aluminum Chassis
    val StudioBg = Color(0xFFE8EAE8)
    val StudioBgEdge = Color(0xFFDDE0DD)
    val ChassisTop = Color(0xFFCACCC7)
    val ChassisMid = Color(0xFFC4C6C1)
    val ChassisBot = Color(0xFFBFC1BC)
    val ChassisChannel = Color(0xFF16181A)
    val SpecularTop = Color(0x94FFFFFF)
    val BevelLow = Color(0x3D111214)

    // Ceramic Sub-Panels
    val CeramicHi = Color(0xFFF7F7F5)
    val Ceramic = Color(0xFFF4F4F1)
    val CeramicLo = Color(0xFFF1F1EE)
    val CeramicWell = Color(0xFFE6E7E3)

    // Recessed OLED Glass Cavity
    val OledVoid = Color(0xFF0C0D10)
    val OledBg = Color(0xFF101114)
    val OledSheen = Color(0xFF17181C)
    val OledDotOff = Color(0xFF22252A)
    val OledStroke = Color(0x57F2F2EE)

    // Ink Roles
    val InkPrimary = Color(0xFF161719)
    val InkLabel = Color(0xFF333538)
    val InkSecondary = Color(0xFF4E5154)
    val InkMuted = Color(0xFF595C5F)
    val InkSilkscreen = Color(0xFF4B4E50)
    val InkEngraved = Color(0xFF434642)
    val HairlineRule = Color(0x6B4B4E50)

    // OLED Ink Roles
    val OledInk = Color(0xFFF2F2EE)
    val OledInkSecondary = Color(0xFFC5C7C4)
    val OledMicro = Color(0xFF9B9E9D)
    val OledAmber = Color(0xFFFF844D)

    // Incandescent Amber-Orange LED Jewel
    val LedAmberCore = Color(0xFFFF5A1A)
    val LedAmberRim = Color(0xFFC93D00)
    val LedAmberSpec = Color(0xFFFFBF75)
    val LedOff = Color(0xFFAEB0AD)
    val LedOffRing = Color(0xFF747775)
    val AmberInkCeramic = Color(0xFFB83800)

    // Semantic Status
    val StatusOkCeramic = Color(0xFF126A39)
    val StatusOkOled = Color(0xFF4ADE80)
    val StatusWarnCeramic = Color(0xFF8F4A00)
    val StatusWarnOled = Color(0xFFFFB84D)
    val StatusErrCeramic = Color(0xFFB22026)
    val StatusErrOled = Color(0xFFFF6B6E)
    val StatusCyanOled = Color(0xFF67D4F5)

    // Steel & Spun Metal
    val SteelOuter = Color(0xFF1D1F22)
    val SteelBevelHi = Color(0xFFDFE1DD)
    val SteelBevelLo = Color(0xFF9EA19C)
    val SteelCapHi = Color(0xFFECEEEB)
    val SteelCapLo = Color(0xFFCFD2CD)
    val SpunDark = Color(0xFF141619)
    val SpunLobe = Color(0xFF4D5258)
    val SpunNotch = Color(0xFFF4F4F1)

    // Night OLED Dim Mode Scrim
    val OledDimScrim = Color(0xF7050507)
    val OledDimText = Color(0xFF99421B)
}

object FlipPadMotion {
    val EaseOutMech = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    val EaseOutSnappy = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    val EaseLedFall = CubicBezierEasing(0.25f, 0.46f, 0.45f, 0.94f)

    val SwitchPressSpec = tween<Float>(durationMillis = 55, easing = EaseOutSnappy)
    val SwitchReleaseSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )
    val DetentSnapSpec = spring<Float>(
        dampingRatio = 0.88f,
        stiffness = 2600f,
    )
    val LedOnSpec = tween<Float>(durationMillis = 35, easing = EaseOutSnappy)
    val LedOffSpec = tween<Float>(durationMillis = 180, easing = EaseLedFall)
    val OledSwapSpec = tween<Float>(durationMillis = 180, easing = EaseOutMech)
    val SheetInSpec = tween<Float>(durationMillis = 220, easing = EaseOutMech)
    val SheetOutSpec = tween<Float>(durationMillis = 140, easing = EaseOutMech)
}
```

**Typography Scale (`FlipPadTypography` — `sp` units, readable micro floor `>= 10.5.sp` / `11px`!):**
- `displaySmall`: `HankenGrotesk`, `Light (300)`, `28.sp` (mobile OLED mode title: `air mouse`, `gt racing`), tracking `-0.02.em`, lineHeight `32.sp`. (Desktop OLED title: `38px`, `300`, `-0.025em`.)
- `titleLarge`: `HankenGrotesk`, `Medium (500)`, `18.sp`, lineHeight `22.sp`.
- `titleMedium`: `HankenGrotesk`, `SemiBold (600)`, `14.sp`, lineHeight `18.sp`.
- `titleSmall`: `HankenGrotesk`, `Medium (500)`, `12.sp`, tracking `0.04.em` (panel silkscreen headers).
- `bodyMedium`: `HankenGrotesk`, `Regular (400)`, `13.5.sp`, lineHeight `18.sp`.
- `bodySmall`: `HankenGrotesk`, `Regular (400)`, `12.sp`, lineHeight `16.sp`.
- `labelLarge`: `RedHatMono`, `Medium (500)`, `12.sp`, tracking `0.02.em` (numeric readouts, `[ GT ]`, key legends).
- `labelMedium`: `HankenGrotesk`, `Medium (500)`, `11.sp`, tracking `0.04.em` (silkscreen rules `— recenter —`, micro captions).
- `labelSmall`: `RedHatMono`, `Medium (500)`, `10.5.sp` (strict floor on mobile — replaces legacy `8.sp`/`9.sp`!).

**Android `res/values/colors.xml` & `themes.xml` Update:**
- `windowBackground`: `@color/studio_bg` (`#FFE8EAE8`)
- `statusBarColor` & `navigationBarColor`: `@color/chassis_top` (`#FFCACCC7`) or edge-to-edge transparent with `windowLightStatusBar = true` & `windowLightNavigationBar = true` (dark system icons on silver chassis!).
- Manifests (`manifest.json`, `desktop-manifest.json`): `background_color: "#E8EAE8"`, `theme_color: "#CACCC7"`.
- `icon.svg`: redesign mark as anodized silver square (`#CACCC7` rounded bezel), recessed black OLED cavity (`#101114`), crisp white crosshair + domed amber LED dot (`#FF5A1A`) — matches the new instrument family cleanly.
- `desktop.html` QR code (`src/server.rs:78-79`): switch `QR_FG_COLOR` to **`#111214`** and `QR_BG_COLOR` to **`#F6F6F3`** (`17.31:1`!) inside a ceramic light-well recessed into the OLED/pairing bay — authentic hardware sticker look AND 100% reliable scanning on every phone camera!

### 4.3 WCAG 2.1 Contrast Verification Table (Mathematically Computed)

| Pair (Foreground on Background) | Ratio | Grade | Permitted Usage |
|---|---:|:---:|---|
| `#161719` (`--ink`) on `#F4F4F1` (`--ceramic`) | **16.28:1** | AAA | Body text, dial titles, primary switch labels |
| `#161719` (`--ink`) on `#F1F1EE` (`--ceramic-lo`) | **15.85:1** | AAA | Recessed ceramic inputs, lists |
| `#333538` (`--ink-label`) on `#F4F4F1` | **11.16:1** | AAA | Control legends, keycaps, section headers |
| `#4E5154` (`--ink-secondary`) on `#F4F4F1` | **7.25:1** | AAA | Secondary copy, hints, descriptions |
| `#4B4E50` (`--ink-silkscreen`) on `#F4F4F1` | **7.61:1** | AAA | Silkscreen routing labels (`— recenter —`) |
| `#595C5F` (`--ink-muted`) on `#F4F4F1` | **6.11:1** | AA | Micro-captions, timestamps, inactive nav |
| `#434642` (`--ink-engraved`) on `#BFC1BC` (aluminum) | **5.27:1** | AA | Engraved chassis badge `flippad [v1.0.7]` |
| `#B83800` (`--amber-ink-ceramic`) on `#F4F4F1` | **5.29:1** | AA | Amber-accent text/badges on ceramic panels |
| `#FFFFFF` on `#B83800` (`--amber-fill-ceramic`) | **5.83:1** | AA | Active amber primary button fill |
| `#126A39` (`--ok-ceramic`) on `#F4F4F1` | **6.06:1** | AA | Connected/OK status text on ceramic |
| `#8F4A00` (`--warn-ceramic`) on `#F4F4F1` | **6.05:1** | AA | Warning text on ceramic |
| `#B22026` (`--err-ceramic`) on `#F4F4F1` | **6.09:1** | AA | Error/revoke text on ceramic |
| `#F2F2EE` (`--oled-ink`) on `#101114` (`--oled-bg`) | **16.82:1** | AAA | OLED display title, live readouts, `[ GT ]` box |
| `#C5C7C4` (`--oled-ink-2`) on `#101114` | **11.09:1** | AAA | OLED secondary text |
| `#9B9E9D` (`--oled-micro`) on `#101114` | **6.99:1** | AA | OLED micro telemetry (`200 Hz gyro`) |
| `#FF844D` (`--oled-amber`) on `#101114` | **7.79:1** | AAA | OLED amber labels/status |
| `#FF5A1A` (`--amber-led`) on `#101114` | **6.05:1** | AA | OLED peak VU dots / active amber icon |
| `#4ADE80` / `#FFB84D` / `#FF6B6E` / `#67D4F5` on `#101114` | **10.83 / 10.98 / 6.81 / 11.07:1** | AA–AAA | OLED semantic telemetry |
| `#111214` QR on `#F6F6F3` ceramic well | **17.31:1** | AAA | Pairing QR code |
| `#101114` on `#FF5A1A` | **6.05:1** | AA | Dark glyph on lit amber |
| `#F4F4F1` on `#1E2023` (spun-metal knob) | **14.82:1** | AAA | Indicator notch / center legend |
| `#181A1C` on `#D5D7D3` (steel switch cap) | **12.04:1** | AAA | Engraved cap glyph |
| **BANNED:** `#FF5A1A` text on `#F4F4F1` ceramic | *2.83:1* | **FAIL** | NEVER use LED amber as text on ceramic! |
| **BANNED:** `#8A8C89` text on `#CACCC7` aluminum | *2.09:1* | **FAIL** | Use `#434642` (`5.27:1`) instead. |
| **BANNED:** `#7A7D7F` text on `#F4F4F1` ceramic | *3.76:1* | **AA-LG** | Use `#595C5F` (`6.11:1`) for small labels. |

---

## 5. Motion Thesis & Physics Specification

- **Focal Moment:** The **recessed OLED display + mechanical hardware coupling** — twisting a spun-metal encoder or ceramic rotary dial snaps the pointer detent with mechanical damping, crossfades the `[ 01 ]` / `[ GT ]` bracket value inside the OLED cavity, and drives the flanking **dot-matrix VU telemetry columns** with authentic `16 ms` attack / `220 ms` exponential decay / `600 ms` peak-hold ballistics.
- **Continuity:** Tab switching (`PAD` / `GAME` / `KEY` / `DECK` / `LINK`) swaps the active ceramic module **and** cross-dissolves the OLED header title (`air mouse` → `gt racing` → `keyboard` → `macro deck` → `link host`) while moving the lit amber LED jewel indicator smoothly to the active tab switch.
- **Feedback:** Brushed-steel footswitches and ceramic keycaps compress fast (`55 ms` down, shadow collapse, `translateY(1.5px) scale(0.96)`), trigger `CLOCK_TICK` / Web vibration haptic, and release with non-bouncy mechanical spring (`180 ms`).
- **Performance Budget:** Only `transform`, `opacity`, and isolated VU `Canvas` / dot-layer updates animate. No animated `box-shadow` blurs, no animating `width`/`height`/`top`/`left`, zero idle `rAF` loops when telemetry is flat (`0`).

| Interaction | CSS (Web Mobile + Desktop) | Jetpack Compose (Android) | Reduced Motion (`prefers-reduced-motion` / `TRANSITION_ANIMATION_SCALE == 0`) |
|---|---|---|---|
| **Footswitch / Keycap Press** | `transform: translateY(1.5px) scale(0.96)` in `55ms var(--ease-out-snappy)`; shadow layer `opacity: 0.2` | `SwitchPressSpec` (`55ms`) -> `SwitchReleaseSpec` (`DampingRatioNoBouncy, StiffnessMedium`) | No `translateY`/`scale`; preserve instant border/tint press confirmation (`80ms opacity`) |
| **Domed Amber LED Jewel** | Lit overlay `opacity: 0 -> 1` in `35ms var(--ease-out-snappy)`; fall `180ms var(--ease-led-fall)` | `LedOnSpec` (`35ms`) / `LedOffSpec` (`180ms`) | Keep color/opacity toggle (`100ms` fade, remove halo pulse) |
| **Rotary Encoder Detent** | Direct DOM `transform: rotate(deg)` during drag; detent snap `140ms var(--ease-out-mech)` on wheel/key/release | `DetentSnapSpec` (`dampingRatio=0.88f, stiffness=2600f`) + haptic on detent crossing | Instant angle update (`0ms`) + keep value readout + haptic |
| **OLED Screen Title / Mode Swap** | Old text `opacity 0`, `translateY(-3px)` (`110ms`); new `opacity 1`, `translateY(0)` (`180ms var(--ease-out-mech)`) | `AnimatedContent` with `fadeIn(180ms) togetherWith fadeOut(110ms)` (zero bouncy overshoot) | Pure crossfade (`100ms opacity` only, `0px` translation) |
| **VU Dot-Matrix Telemetry** | `τ_attack=16ms`, `τ_decay=220ms`, peak hold `600ms`, fall `0.95/s` (stops `rAF` when settled) | `withFrameNanos` same exact exponential math (`tauAttack=0.016f`, `tauDecay=0.220f`, `peakHoldMs=600`) | Quantized step readout (`100ms` throttle, no peak fall streak) |
| **Tab Switch Panel Change** | `opacity: 0 -> 1`, `translateY(4px) -> 0` in `180ms var(--ease-out-mech)` (leaving instant `90ms`) | `Crossfade` / `AnimatedContent` `180ms` | Instant cut or `90ms` opacity fade |
| **Modal / Drawer / Sheet** | In: `220ms var(--ease-out-mech)` (`opacity 0->1, scale 0.97->1, translateY 8px->0`); Out: `140ms` | `SheetInSpec` (`220ms`) / `SheetOutSpec` (`140ms`) | `opacity` only (`120ms` in / `90ms` out) |
| **Sens / Edit Drawer Expand** | `grid-template-rows` / `transform` + `opacity` `180ms var(--ease-out-mech)` | `expandVertically(180ms) + fadeIn(160ms)` | `fadeIn(100ms)` only |

---

## 6. Complete Screen-by-Screen Redesign Blueprint

### 6.1 Shared Mobile Instrument Shell (`FlipPadRoot.kt` & `index.html`)
```
┌───────────────────────────────────────────┐  ← Anodized silver bezel (#CACCC7→#BFC1BC + grain)
│  ┌─────────────────────────────────────┐  │  ← 5px matte-black channel (#16181A)
│  │ ██ OLED: [link]  air mouse  [2ms] ██│  │  ← Recessed OLED top bar (dot VU | title | RTT/batt)
│  └─────────────────────────────────────┘  │
│  ┌─────────────────────────────────────┐  │  ← 5px black channel
│  │   Active Ceramic Instrument Panel   │  │  ← #F4F4F1 ceramic plate (PAD / GAME / KEY / DECK / LINK)
│  │   (scrolls internally on KEY/DECK/  │  │
│  │    LINK; locked full-bleed on PAD/  │  │
│  │    GAME)                            │  │
│  └─────────────────────────────────────┘  │
│  ┌─────────────────────────────────────┐  │  ← 5px black channel
│  │  (●)   (●)   (●)   (●)   (●)        │  │  ← Ceramic nav rail: 5 tactile switches w/ amber jewels
│  │  pad  game   key  deck  link        │  │     (48×48dp min touch targets, silkscreen divider!)
│  └─────────────────────────────────────┘  │
│                           flippad [v1.0.7]│  ← Engraved low-contrast chassis badge
└───────────────────────────────────────────┘
```
- **Top OLED Status Strip (`46dp` / `46px`):** Replaces `TopHardwareBar` (`FLIP-PAD` orange block). Recessed `#101114` glass cavity showing live micro VU dot column (left = link TX activity), lowercase `Hanken Grotesk 300` active mode name (`air mouse`, `gt racing`, `gamepad`, `keyboard`, `macro deck`, `link host`), clickable `[ BT ]` / `[ WIFI ]` / `[ USB ]` thin-stroked bracket badge + RTT (`2ms`), OLED dim moon icon button, and numeric battery (`94%`). Banners (`#authBanner`, `#pendingBanner`, `#alertBanner`, `#httpsBanner`) render as high-contrast ceramic alert strips with amber/red enamel LED jewel — zero dark neon boxes.
- **Bottom Tactile Switch Nav (`62dp` / `60px`):** Replaces `BottomHardwareNav`. Matte ceramic rail with 5 compact concentric button pads (`pad`, `game`, `key`, `deck`, `link`), each topped by a tiny `6px` domed LED jewel (lit incandescent `#FF5A1A` on active tab, `#AEB0AD` matte grey on inactive). Hairline silkscreen rule connects the row subtly behind the caps.

---

### 6.2 **`PAD`** — Air Mouse & Multi-Touch (`TouchpadScreen.kt` & `#panel-pad`)
- **Primary Ceramic Panel + Recessed OLED Trackpad Cavity:**
  - The entire multi-touch surface (`#touchpad`) IS the **large recessed matte-black OLED glass cavity** (`#0C0D10 -> #101114`, soft top sheen, **zero orange corner brackets!** — replaced by hairline crisp `#F2F2EE/24` corner ticks and subtle center reticle).
  - Inside OLED cavity: flanking left/right miniature **vertical dot-matrix VU columns** reacting to pointer velocity (X/Y magnitude) & scroll velocity! Top-left thin bracket badge `[ READY ]` / `[ 2F SCROLL ]` / `[ DRAG ]`; top-right `[ 0F ]` (`#pointerBadge`). Subtle lowercase center hint (`multi-touch pad`, disappears on touch).
  - Edge `#scrollStrip`: turned **vertical knurled aluminum jog wheel/groove** along the right edge with tactile rib ticks + live glowing amber-white `#scrollThumb` indicator.
- **Ceramic Lower Switch Module (separated by `5px` black channel):**
  - **Primary Click Rail:** Three large **concentric brushed-steel tactile footswitches** — `L` (`#lmbBtn`), `M` (`#mmbBtn`), `R` (`#rmbBtn`) — each topped by its domed amber LED jewel (lights incandescent orange while held or drag-locked!). Connected by silkscreen hairline rule: `── left ──── mid ──── right ──`.
  - **Utility Control Row (`#padUtilRow`):** Compact steel caps for `BACK` / `FWD`, `GYRO AIR` (with domed LED jewel `#padGyroLed`), contextual `HOLD` clutch (`#padClutchBtn`), `CENTER` recenter (`#padGyroCalBtn`), and `SENS` drawer toggle (`#padSensToggle`).
  - **Sensitivity Drawer (`#padSensDrawer`):** When expanded, reveals **two Ceramic Rotary Encoders** (Style A: `#sensSlider` Pointer `0.5–3.5×` and `#scrollSensSlider` Scroll `0.4–2.5×` — backed by hidden/synced `<input type="range">` for screen-reader & JS parity!) with radial 11-dot detent rings and crisp mono readouts (`1.6×`, `1.0×`).

---

### 6.3 **`GAME`** — Gamepad & Racing Wheel (`GamepadScreen.kt`, `GamepadWidgets.kt`, `#panel-game`)
- **Top Ceramic Toolbar Module:**
  - Left: thin-stroked hardware bracket preset selector (`[ STEAM ]`, `[ STD ]`, `[ RACE ]`, `[ FPS ]`, `[ MIN ]`, `[ CUST ]` — active uses recessed matte-black fill `#161719` + `#F2F2EE` ink OR `#B83800` badge, zero loud neon orange strip).
  - Right: compact steel toggles for `XBOX/PS` (`#glyphBtn`), `TILT` (`#gameGyroBtn` with amber LED jewel!), `FULL` (`#gameFullBtn`), `EDIT` (`#steamEditBtn`).
- **Standard Gamepad Mode (`#gameCanvas`):**
  - Chassis canvas uses brushed anodized aluminum `#C4C6C1` with modular ceramic zones for D-pad, ABXY diamond, left/right sticks, and trackpads!
  - **Sticks (`#leftStick`, `#rightStick`):** Recessed matte-black gimbal wells with **spun-metal anodized black joystick caps** (conic-gradient sheen tracks thumb deflection angle!).
  - **Trackpads (`#leftTrackpad`, `#rightTrackpad`):** Mini recessed OLED glass cavities with subtle concentric dot rings and crisp white micro-label (`L PAD / SCROLL`, `R PAD / LOOK`).
  - **ABXY & D-Pad:** Ceramic keycaps (`#F7F7F5`) or dark steel caps (`#232528`) with subtle chamfered rim + single-enamel glyph tint when pressed (never neon glowing halos).
  - **Triggers (`L2/R2`) & Bumpers (`L1/R1`) & Paddles (`L4/L5/R4/R5`):** Machined ceramic/steel paddle bars; analog triggers fill an internal crisp white/amber dot-bar gauge proportional to pull depth.
  - **Steam/Home Emblem (`#home`):** Small central spun-metal button with engraved ring + amber jewel.
- **Racing Wheel Mode (Flagship `meris lvx` Adaptation!):**
  - **Upper Recessed OLED Instrument Cluster (`#tiltHud` upgraded):**
    - Spans top-center between triggers/paddles.
    - **Left & Right vertical dot-matrix VU columns:** visualize real-time left/right steering deflection AND lateral gyro rate / G-force (ballistics `16ms` attack / `220ms` decay / `600ms` peak-hold dot!).
    - **Center OLED title:** `gt racing` (updates dynamically to `sim wheel`, `f1 wheel`, `arcade kart`, `drift`, `truck`, `bed flat`).
    - **Thin-stroked preset bracket box:** `[ GT ]` / `[ ±42° ]` (tapping cycles preset or opens quick picker!).
    - **Minimal SVG steering angle arc** inside the OLED glass (`-lock°` .. `0°` center tick .. `+lock°`) with live `#F2F2EE` needle (turns `#FF5A1A` past `92%` lock!).
    - **Bottom-flanking micro-readouts:** `-14.2° steer` (left) | `200 Hz gyro` (right).
  - **Mid Ceramic Panel:** Central **CNC spun-metal `preset / pages` rotary selector** flanked by curved arc arrows `( ● )` (switches tilt preset / lock angle quickly) + **large brushed-steel `BRAKE` (`L2`) / `THROTTLE` (`R2`)** progressive pedal switches with vertical dot-matrix pressure bars & domed amber LEDs (lit at active input!).
  - **Lower Silkscreen Strip:** `── center ──` (`#tiltCalBtn` steel footswitch with LED confirming neutral lock) `── clutch ──` `── handbrake ──`.
- **Edit Mode Inspector (`#steamEditBar`):** Crisp ceramic bottom rail with hairline labels, `SNAP` / `MIRROR` / `HIDE` / `SAVE` / `RESET` steel toggles, `SIZE` ceramic dial/slider (`0.6–1.5×`), `#editRemapSelect`, `#editPadModeSelect`, and `#customLayoutBar`.

---

### 6.4 **`KEY`** — 65% Mechanical Board / IME / Numpad (`KeyboardScreen.kt`, `#panel-key`)
- **Top Recessed OLED Readout Strip:** Shows active mode (`65% keyboard` / `ime stream` / `numpad`), bracket pill `[ 65% ]`, active modifier LED chips (`CTL`, `ALT`, `SHF`, `WIN` lighting amber when latched!), and last keystroke / IME sent confirmation (`#imeLastSent`).
- **Mode Selector:** Three thin-stroked hardware tabs (`65%`, `IME`, `NUM`) embedded in a ceramic channel strip.
- **`65%` Keycap Matrix (`#kview-65`):**
  - Keys sit inside a recessed matte-black switch plate channel (`#16181A`, `3px` grid gap) so every key reads as a **milled PBT ceramic keycap** (`#F6F6F3 -> #E9EAE5`, bottom milled skirt lip `2px rgba(17,18,20,0.22)`).
  - **Modifier Keys (`SHF`, `CTL`, `ALT`, `WIN`):** Slightly darker anodized steel caps (`#CFD2CD`) with a **tiny top-center domed amber LED jewel** that ignites `#FF5A1A` when latched/held!
  - **Accent Keys (`ENT`, `ESC`):** Matte enamel amber-brown `#B83800` cap with crisp `#FFFFFF` legend (`5.83:1` AA) for unmistakable tactile anchor (classic Braun/TE orange Return!).
  - **`F1–12` & `SYM` toggle drawers:** Smooth `180ms` reveal inside the chassis plate.
- **`IME` View (`#kview-ime`):** Recessed OLED text preview / ceramic input well (`#textInput`), `LIVE` toggle with amber LED (`#imeLiveBtn`), `SEND`, `ENTER`, `CLEAR`, quick shortcut ceramic chips (`#imeChipBar`), and scrollable F-key row.
- **`NUM` View (`#kview-num`):** Tall calculator-grade Braun ceramic keycap grid (`7–9`, `4–6`, `1–3`, `0`, `.`, `=`, `ENT` in `#B83800`, `NUM` with amber jewel).

---

### 6.5 **`DECK`** — Modular Macro Pad & Presenter (`DeckScreen.kt`, `#panel-deck`)
- **Top Recessed OLED Readout:** Lowercase `macro deck`, active profile badge `[ AUTO ]` / `[ CODE ]` / `[ MEET ]`, presenter countdown timer readout (when active, e.g. `[ 09:42 ]` in `Red Hat Mono`), flanking dot-matrix action activity pulses on each trigger!
- **Laptop Deck Ceramic Module (`#deckGrid`):**
  - **4-column modular pad grid** where key controls (Volume, Brightness, Media Play/Pause, Mic Mute, Lock) mix **brushed-steel tactile switches with amber jewel LEDs** (for mute/lock/toggle states) and **ceramic pads** for transport/shortcuts.
  - Optional dedicated **dual spun-metal rotary encoders** for **Volume** and **Timeline/Scroll Scrub** (mapped cleanly to existing volume/media actions with visual detent dots!).
- **Clipboard & Presenter Module:** Ceramic panel with `TYPE CLIPBOARD` / `PRESENTER` (`#presenterToggleBtn` w/ amber LED), `#clipInput` recessed field, `PUSH TO PC` / `PULL FROM PC` steel buttons connected by silkscreen rule `── clipboard ──`. Presenter drawer (`#presenterBox`) surfaces big `PREV SLIDE` / `NEXT SLIDE` steel footswitches + `F5 START` / `B BLANK` / `ESC END` + timer presets (`5m`, `10m`, `15m`, `STOP`).
- **App Macro Profiles Module:** Bracketed profile selector (`#appProfileTabs`) + ceramic macro key grid (`#appProfileMacros`).
- **Macro Studio Module:** Silkscreen header actions (`EXPORT`, `IMPORT`, `+ NEW`), built-in & custom macro pads (`#builtInMacroGrid`, `#customMacroGrid`). Modal editor uses ceramic sheet framing + steel action footer.

---

### 6.6 **`LINK`** — Connection, Gyro Tuning & Diagnostics (`LinkScreen.kt`, `#panel-link`)
- **Top Recessed OLED Host Monitor:** Lowercase `link host`, `[ OFFLINE ]` / `[ WIFI ]` / `[ BT HID ]` / `[ USB ]` badge, live RTT/Hz dot-matrix telemetry columns, and compact key telemetry (`host`, `os`, `cpu/ram`, `pc bat`, `active window`).
- **Transport & Pairing Ceramic Modules:**
  - Android: `BT HID` / `WI-FI` / `USB ADB` ceramic selector cards with domed amber LED jewel on active transport; `PAIR NEW PC (120s)`, `TEST CURSOR`, `CANCEL REQUEST`, `DISCONNECT`, `CONNECT MANUAL IP`, `WAKE-ON-LAN` (`PC MAC`, `WAKE PC`).
  - Web: PWA Install card (`#installCard`), PIN pairing input well (`#pinInput`, `CONNECT`, `RECONNECT`, `RESET INPUTS`) with silkscreen rule `── pair ──── reconnect ──── reset ──`.
- **Settings & Gyro Tuning Ceramic Modules (Signature Rotary Transformation!):**
  - Convert high-value continuous tuning parameters into **Ceramic Rotary Encoders** (Style A, 11–13 radial detent dots, tap-or-drag + fine control + mono numeric value) paired in clean 2-up / 3-up grids (backed by synced native sliders for accessibility/test parity where web `app.js` binds `#id` listeners!):
    - **Pointer Group:** `SENS` (`#linkSensSlider`), `SCROLL`, `ACCEL` (`#gyroAccelSlider`), `V-SCALE` (`#gyroVScaleSlider`).
    - **Racing Gyro Group:** `RESP` (`#tiltRespSlider`), `RTC BOOST` (`#tiltRtcSlider`), `DEADZONE` (`#tiltDzSlider`), `CURVE EXP` (`#tiltExpSlider`), `ANTI-DZ` (`#tiltAntiDzSlider`).
  - Enum selectors (`GYRO SPACE`, `FILTER MODE`, `GAMEPAD MODE`, `TILT PRESET`, `STEERING PLANE`, `GRAVITY SIGN`, `SOUND PROFILE`) render as crisp **thin-stroked ceramic bracket buttons** with miniature status LEDs.
  - Calibration & Actions: Brushed-steel footswitches linked by silkscreen rule: `── calibrate ──── recenter ──── reset ──`.
  - Keep honest Anti-DZ guidance note (`Keep Anti-DZ 0% for ViGEm/analog...`) in `#4E5154` (`7.25:1` AAA).
- **Host Telemetry & Diagnostics Log:** Recessed matte-black OLED log terminal (`#diagLog`, `Red Hat Mono 11px`, `#C5C7C4` text `11.09:1`) with ceramic `COPY` / `CLEAR` buttons.
- **App Updates Module (`AppUpdatesCard` on Android):** Ceramic panel matching desktop updater state machine (`auto` / `notify` / `manual` bracket selector, progress meter rendered as crisp segmented OLED dot bar, `CHECK` / `INSTALL` / `CANCEL` switches).

---

### 6.7 **Windows Desktop Control Window (`desktop.html` + `src/tray.rs`) — THE FLAGSHIP `meris lvx` HORIZONTAL CONSOLE!**

> **CRITICAL WINDOW UPDATE (`windows-companion-rs/src/tray.rs:538`):** Change Edge `--app` launch geometry from portrait `--window-size=470,660` to horizontal console **`--window-size=1020,640`** (aspect ratio **`~1.59:1`**, matching Riotters `meris lvx` guitar-pedal faceplate!). Add responsive `@media (max-width: 820px)` single-column stack fallback if resized narrow.

```
╔══════════════════════════════════════════════════════════════════════════════════╗
║  ┌──────────────────┐ ┌────────────────────────────────────┐ ┌────────────────┐  ║
║  │  LEFT CERAMIC    │ │      CENTER RECESSED OLED          │ │  RIGHT CERAMIC │  ║
║  │  Connection/Mode │ │  ⋮⋮⋮   flippad host      ⋮⋮⋮       │ │  Updater/Trust │  ║
║  │                  │ │  ⋮⋮⋮      [ LIVE ]       ⋮⋮⋮       │ │                │  ║
║  │  [QR ceramic]    │ │  ⋮⋮⋮   200 Hz • 2 ms     ⋮⋮⋮       │ │  Updates [v1.0]│  ║
║  │  pair|web|ca|apk │ │  paired: 1   vigem: off  ⋮⋮⋮       │ │  auto|ntf|man  │  ║
║  │                  │ └────────────────────────────────────┘ │  progress bar  │  ║
║  │  PC: WORKSTATION │ ┌────────────────────────────────────┐ │  Check/Install │  ║
║  │  LAN: 192.168..  │ │   CENTER CERAMIC (Spun-Metal Dial) │ │                │  ║
║  │  FP: 4F2A...     │ │  ( ○ )   ◄ ( ● ) ►   ( ○ )         │ │  Blocked (0)   │  ║
║  │                  │ │  tls    qr / mode    enc           │ │  Trusted List  │  ║
║  └──────────────────┘ └────────────────────────────────────┘ └────────────────┘  ║
║  ┌────────────────────────────────────────────────────────────────────────────┐  ║
║  │          ●                   ●                    ●                 ●      │  ║
║  │        ( ◉ )               ( ◉ )                ( ◉ )             ( ◉ )    │  ║
║  │       pair qr ─────────── web app ─────────── reset inputs ───── update    │  ║
║  └────────────────────────────────────────────────────────────────────────────┘  ║
║                                                                flippad [v1.0.7]  ║
╚══════════════════════════════════════════════════════════════════════════════════╝
```

**Exact Mapping of Every Existing `desktop.html` ID onto the Horizontal Console:**
- **Outer Chassis:** Anodized brushed-silver (`#CACCC7 -> #BFC1BC` + inline SVG stipple grain), `16px` rounded chamfer, `6px` matte-black `#16181A` channel grid (`grid-template-columns: minmax(290px, 1.05fr) minmax(300px, 1.15fr) minmax(260px, 0.95fr);`). Bottom-right engraved badge: `flippad [v1.0.7]` (`#434642`, `5.27:1`).
- **Top Banners (`#actionError`, `#publicWifiBanner`, `#pendingSection`):** Integrated cleanly above the console grid (or inside an expanding ceramic drawer directly below the OLED header — **zero floating overlays!**). When `#pendingSection` triggers (phone pairing request), the **center OLED switches amber alert mode** displaying the 4-digit pairing code huge in `Red Hat Mono` while the Approve/Deny steel footswitches light incandescent amber!
- **Left Ceramic Panel (`Connection & QR`):**
  - Thin-stroked mode tabs (`#qrTabs`: `pair`, `web`, `cert`, `download`) + `#qrProtoToggle` (`HTTPS` / `HTTP`).
  - **Ceramic QR Light-Well (`#qrFrame`, `#qrImg`, `#qrError`):** Crisp `#F6F6F3` plate with `#111214` QR modules (`17.31:1`!), `#qrUrlRow` copy bar beneath.
  - Compact copyable key-value rows (`#pcName`, `#lanRow`/`#lanIp`, `#tsLine`/`#tsIp`, `#fpRow`/`#fpText`, `#caFpRow`/`#caFpText`) + `#pairStepText` / `#qrModeHint`.
- **Center Top — Recessed OLED Cavity:**
  - Deep matte-black glass (`#0C0D10 -> #101114`, soft `#17181C` top sheen, **zero glowing border**).
  - **Left dot-matrix VU column (5×14):** live incoming packet/input activity.
  - **Right dot-matrix VU column (5×14):** live link quality / update download progress.
  - Center display: `#hostSub` micro caption, lowercase **`flippad host`** (`Hanken Grotesk 300 34px`), `#statusPill` / `#statusText` inside thin-stroked rounded box (`[ READY ]`, `[ LIVE ]`, `[ PAIRING ]`), `#encBadge` (`[ TLS ON ]`), and bottom-flanking micro-readouts (`#clientMeta` + `#devCount` paired).
- **Center Mid — Spun-Metal Control Deck (Ceramic Panel):**
  - **Central CNC black spun-metal rotary dial** flanked by curved SVG arc arrows `( ● )` — cycles QR mode (`pair` → `browser` → `ca cert` → `get apk`) or view focus with tactile detent rotation + real conic anisotropic sheen!
  - Left/Right companion **ceramic rotary/toggle dials** for **Update Mode** (`auto` / `notify` / `manual` 3-detent selector!) and **TLS / Protocol** (`https` / `http`).
- **Right Ceramic Panel (`Trusted Devices & Updates`):**
  - **Trusted Devices (`#devCount`, `#devList`):** Clean scrollable ceramic list with per-device enamel status dot, device name, and `Revoke` hairline button; `#blockedSection` / `#blockedCount` / `#blockedList` collapses cleanly when empty.
  - **Updates (`#updatesSection`):** `#updateStatusBadge`, `#updateModeDesc`, `#updateProgressWrap`/`Track`/`Fill`/`Text` styled as crisp recessed dot-matrix bar, `#updateBlockedReason`, `#updateErrorMsg`, `#updateNotesDetails`, `#updateReleaseLink`, `#updateMeta`.
- **Bottom Full-Width Ceramic Footswitch Rail:**
  - **4 concentric brushed-steel tactile footswitches** evenly spaced, each topped by a **domed amber-orange LED jewel** (`#FF5A1A` lit when active/ready/update-available, `#AEB0AD` off):
    1. **`pair qr`** (LED lit while awaiting pairing / active QR tab) — scrolls/selects Pair QR.
    2. **`web app`** (opens `/` Web Controller in browser, replaces footer link).
    3. **`reset inputs`** (`#releaseInputsBtn` — LED flashes amber on click while releasing stuck inputs!).
    4. **`update`** (`#updateCheckBtn` / `#updateInstallBtn` / `#updateCancelBtn` — LED pulses gently once/ignores when idle, lights solid `#FF5A1A` when an update is ready!).
  - Connected across the entire width by **1px hairline silkscreen routing rule:**
    `── pair qr ──────── web app ──────── reset inputs ──────── update ──`
- **Update Modal (`#updateModal`):** Framed as a compact ceramic instrument overlay on a soft `#16181A/58` backdrop — zero harsh neon borders, clean `#updateModalProgressTrack` dot bar, steel Cancel/Primary buttons.

---

## 7. Implementation Hygiene & Motion Verification Checklist

### Files Authors Will Update (No Changes Made by `design-scout`)
- **Fonts & Assets:**
  - `windows-companion-rs/web/fonts/` (6 `.woff2` + 2 `OFL-*.txt`)
  - `android/app/src/main/res/font/` (5–6 `.ttf`), `docs/licenses/` or `res/raw/` OFL texts
  - `windows-companion-rs/src/server.rs` (`include_bytes!` routes for `/fonts/*`, `font-src 'self';` in `CSP_HEADER`, `QR_FG_COLOR = "#111214"`, `QR_BG_COLOR = "#F6F6F3"`)
  - `windows-companion-rs/src/tray.rs` (`--window-size=1020,640`)
  - `windows-companion-rs/web/icon.svg`, `manifest.json`, `desktop-manifest.json`
  - `android/app/src/main/res/values/colors.xml`, `themes.xml`
- **Web Implementation:**
  - `windows-companion-rs/web/style.css` & `index.html` & `app.js` (keep every existing DOM `#id` intact so zero JS listeners or parity tests break!)
  - `windows-companion-rs/web/desktop.html` (keep every existing `#id` intact; note `tests/` assertions if any check color/text!)
- **Android Implementation:**
  - `android/app/src/main/java/dev/flippad/ui/theme/FlipPadTheme.kt`
  - `android/app/src/main/java/dev/flippad/ui/components/HardwarePrimitives.kt` (add reusable `AnodizedChassisFrame`, `CeramicPanel`, `OledCavity`, `DotMatrixVuColumn`, `CeramicRotaryDial`, `SpunMetalEncoder`, `SteelFootswitch`, `DomedLedJewel`, `SilkscreenRule`!)
  - `GamepadWidgets.kt`, `FlipPadRoot.kt`, `TouchpadScreen.kt`, `GamepadScreen.kt`, `KeyboardScreen.kt`, `DeckScreen.kt`, `LinkScreen.kt`, `FlipPadPreviews.kt`.

### Verification Plan (After Implementation)
1. **Desktop & Mobile Web Motion Capture** (normal + `--reduced-motion`):
   ```sh
   # Capture desktop OLED + footswitch + spun-metal dial interaction
   .agent/skills/impeccable/scripts/impeccable motion-capture 'http://127.0.0.1:<port>/desktop' --click '#releaseInputsBtn' --region '.console-chassis' --out-dir .impeccable/review/motion/desktop-normal
   .agent/skills/impeccable/scripts/impeccable motion-capture 'http://127.0.0.1:<port>/desktop' --click '#releaseInputsBtn' --region '.console-chassis' --reduced-motion --out-dir .impeccable/review/motion/desktop-reduced
   # Capture mobile tab switch (PAD -> GAME -> OLED crossfade + active LED jewel)
   .agent/skills/impeccable/scripts/impeccable motion-capture 'http://127.0.0.1:<port>/' --click '[data-tab="game"]' --region '.app' --out-dir .impeccable/review/motion/mobile-normal
   .agent/skills/impeccable/scripts/impeccable motion-capture 'http://127.0.0.1:<port>/' --click '[data-tab="game"]' --region '.app' --reduced-motion --out-dir .impeccable/review/motion/mobile-reduced
   ```
   - Visually inspect frame PNGs, `filmstrip.png`, and `report.json` at `1020×640` (desktop), `820px` (resize stack), `390×844` (mobile portrait), and `844×390` (racing landscape!).
   - Verify **zero external network requests** (fonts load from `/fonts/*.woff2`, `status 200`, `Content-Type: font/woff2`).
   - Verify **QR scan reliability** with a real phone camera against the `#111214` on `#F6F6F3` ceramic well.
2. **Rust Server Tests:** `cd windows-companion-rs && cargo test --quiet` + `node --check windows-companion-rs/web/app.js`.
3. **Android Verification (on JDK 17/21):** `./gradlew testDebugUnitTest` + device/emulator `adb exec-out screencap -p` at `360dp` portrait, landscape racing wheel, and `font_scale = 1.3` (restore setting afterward!) + toggle system Remove Animations (`TRANSITION_ANIMATION_SCALE = 0`) to confirm instant/crossfade fallbacks.
