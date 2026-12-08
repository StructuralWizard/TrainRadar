Read AGENTS.md first and follow it. Task: give the native Android app a richer brand: a mascot (Radi), illustrated empty and loading states, a blue "brand moment" style for the big screens, and motion on first open, search and the More sheet. Work on a branch `feat/brand-motion`, one commit per step, and open one PR. The app is native Kotlin. If it is not Jetpack Compose, use the equivalent View/MotionLayout APIs.

Visual reference: the design canvas "TrainRadar UI review & redesign", page **Brand** (Brand guide, Radi expressions, country cards, and four animated phone screens: Splash, Pick a country, Search, More). Assets: `docs/design/brand/svg/` (put the brand kit there first; see step 0).

## Brand rules (keep these exact)
- **Colours:** Radar Blue `#2563EB` (big brand screens), Brand Blue `#1D4ED8` (UI accent, unchanged), Night Line `#1E3A8A`, Navy `#0B1B4D` (Pro banner), Headlamp `#FDE047`, Ink `#0F172A`. Signal Green `#22C55E` / Amber `#F59E0B` / Red `#EF4444` are for illustration and motion only. Delay pills keep the existing accessible colours.
- **Type:** Nunito 800/900 for display (screen titles on blue, tiles, stats, Radi captions); Inter stays for all UI text and numbers (tabular figures). Bundle Nunito as a downloadable Google Font or in `res/font` (OFL).
- **Illustration:** mono line, round caps, one stroke weight. White on Radar Blue, Ink on white. Radi always keeps his three antenna arcs, green inside, red outside. Countries get colours and a landmark only, never stereotypes about people.
- **Copy:** playful only around the edges (empty, loading, More, onboarding). Delays, alerts and claims stay plain.

## Motion tokens (create `ui/theme/Motion.kt`)
| token | value | used for |
|---|---|---|
| quick | 120 ms, FastOutSlowIn | press states, chip toggles, Trains/Buses switch |
| base | 220 ms, emphasized decelerate `CubicBezier(0.2f, 0f, 0f, 1f)` | search expand, fades, rows in |
| sheet | `spring(dampingRatio = 0.82f, stiffness = 380f)` | every bottom sheet, More, train detail |
| stagger | 30 ms per item, first 8 items only | search results, More rows, country list |
| pop | scale 0.6 → 1.08 → 1, 420 ms | Radi appearing, favourite star, Pro unlocked |
| ping | ring scale 0 → 1.8, alpha 1 → 0, 1.2 s loop | loading, selected live train, refresh |

Respect "Remove animations": read `Settings.Global.ANIMATOR_DURATION_SCALE`; when it is 0, replace all of the above with ≤ 80 ms fades and stop all loops.

## Steps
0. **Brand kit in the repo.** Copy the provided `brand-kit/svg/*.svg` to `docs/design/brand/svg/` and this file to `docs/design/brand/PROMPT_BRAND_MOTION.md`. Convert each SVG to a VectorDrawable in `res/drawable/` (Android Studio's Vector Asset import, or `vd-tool`), keeping the group ids (`antenna`, `body`, `face`, `arm_wave`, `ping`, `cup`, `clock`, `sweat`, `cable`, `arms_up`, `star_l`, `star_r`, `scarf`) as `<group android:name>` so they can be animated. Names: `radi_<state>_<blue|light>`, `radi_country_<code>`.
1. **Theme.** Add the colours, Nunito and the motion tokens to the Compose theme. No screen changes yet.
2. **App icon + system splash.** Adaptive icon from `app_icon.svg` (foreground: the radar mark inside the 66 dp safe zone; background `#2563EB`) and a monochrome layer from `app_icon_monochrome.svg` for themed icons. Use the AndroidX SplashScreen API with an AnimatedVectorDrawable of the radar mark (rings scale in, the three dots pop green → amber → red), ≤ 1000 ms, background `#2563EB`.
3. **First-open continuation (only on first launch, and after an update that changes the brand).** After the system splash, keep the blue screen for up to 1.6 s while data loads: three rings, a rotating sweep (a SweepGradient wedge, 1.6 s per turn), the three dots pinging, Radi popping in (pop), "TrainRadar" and "Every train, live." fading up (base), and a thin progress bar. As soon as the first train positions arrive, expand a circle from the centre (sheet spring) to reveal the map. On every later launch, skip straight to the map with a 220 ms fade. Never block the map on the animation.
4. **Search.** When the search field is tapped: the pill grows to full width (base, scaleX from the left), the map dims to 40%, a Radar Blue panel of six mode tiles drops in (Trains, Buses, Stations, Nearby, A → B, Notices; pop with stagger), then Recent rows slide up (stagger). The empty-query panel at the bottom shows Radi with a magnifier swinging (`radi_hello_light` + a magnifier group, ±10° loop) and the hint "Try ‘AVE 03063’, ‘Atocha’ or ‘bus 36’". Results update with a 120 ms cross-fade, not a full re-animation.
5. **More sheet.** Rebuild More as in the "More" artboard: sheet enters with the sheet spring (slight overshoot); Radar Blue header with "¡Hola, viajero!" / "Hello, traveller!", a live train count and Radi waving (rotate `arm_wave` −8° → 18°, 4 times, then stop); a navy Pro card with a light shine sweeping across every 3 s (only for non-Pro users); a "Your 2026 on the rails" card (trips, minutes late, km by train, from My trips; numbers count up over 600 ms the first time they are shown); then rows with coloured rounded-square icons (country, language, settings & backup, privacy, rate, ideas and bugs) entering with stagger.
6. **Country picker.** Full-screen Radar Blue, close button, title "Pick a country", Radi holding a slowly turning globe, LIST / MAP tabs with a Headlamp underline, a white search pill, and rows with each country's Radi (`radi_country_<code>`), its name in Nunito Black and a subtitle (live train count, or "By timetable"). Rows slide up with stagger. Countries without a drawing yet use `radi_hello_blue`.
7. **States with Radi.** Replace plain empty and loading states:
   - loading longer than 1 s → `radi_pinging` with the ping animation and "Pinging the trains…"
   - "no trains late in this part of the map" → `radi_on_time` (steam wisps drift up) and "Everything's on time."
   - offline / feed down → `radi_offline` (headlamps grey) and "No signal. Showing the timetable."
   - first favourite saved, Pro unlocked, trip finished on time → `radi_yay` with stars twinkling and a pop
   - delay alert notification large icon and the My trips "late month" → `radi_late` (only there, never on the live map)
   Skeleton placeholders stay for lists; Radi is for whole-panel states only.
8. **Micro-interactions.** Favourite star: pop + 6 small dots bursting outwards (Headlamp). Trains/Buses toggle: the thumb slides with quick, and the icon swaps with a 120 ms cross-fade. Selected live train marker: ping ring. Pull to refresh: a small radar sweep instead of the default spinner. Haptic tick on favourite and on toggling Trains/Buses.
9. **Play Store.** Regenerate the screenshots on Radar Blue frames with Nunito headlines and Radi in the corner of the first and last image.

## Acceptance
- Cold start to interactive map is no slower than today. Measure with Macrobenchmark `StartupTimingMetric` before and after and put both numbers in the PR description.
- With "Remove animations" on, nothing loops and every transition is ≤ 80 ms.
- All animations run at 60 fps on a mid-range device: no jank frames in the Search and More transitions (check with JankStats or the GPU profiler).
- TalkBack: illustrations are decorative (`contentDescription = null`) except where they are the only content of a state; state texts are read.
- Light and dark theme: on dark, the blue screens stay Radar Blue; white-background states use the `_light` drawings on `#0F172A` cards with the ink colour switched to white.
- Screenshot tests for: More, Country picker, Search open, each Radi state.
