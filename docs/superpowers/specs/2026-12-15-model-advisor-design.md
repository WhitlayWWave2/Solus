# Model Advisor ("llmfit for Android") — Design

Date: 2026-12-15 · Branch: `feature/model-advisor` · Status: approved by contributor

## Intent
Solus marks a fixed set of catalog models as "⭐ Recommended" (`ModelInfo.isRecommended`), the same on a
4 GB phone and a 16 GB phone. The Model Advisor studies the actual phone and tells the user, per model,
whether it will run well, run tightly, or not fit — and which models are best for a use case
(chat, code, vision, voice). Inspired by `llmfit` (desktop): score each model on memory fit, speed,
quality and context; fall back to a smaller context when the full one does not fit.

Why now: the later contributions (vector memory, code tool, image tool) all depend on picking a model
that actually fits with enough context. Average phones are the target, not flagships.

## Goals
- Device profile: total/available RAM, CPU cores and big-core count, SoC/NPU name, Vulkan/GPU flag,
  free storage, battery temperature, measured memory bandwidth (cached).
- Per-model fit: level (Ideal / Works / Tight / Does not fit / Unknown), RAM needed vs budget,
  best context that fits, estimated tokens/sec (measured value preferred when a benchmark receipt exists),
  plain-language reasons.
- Use-case ranking: top picks for Chat, Code, Vision, Voice.
- UI in Model Manager: fit chip on every model card; an "Advisor" card with device summary + top 3.

## Non-goals
- No new model downloads, no catalog changes, no network calls, no telemetry.
- No changes to load guards (`ModelMemoryAssessment.check`, `DeviceUtils` safety checks). The advisor advises; it never blocks.
- No new dependencies, no vendored/native code changes.

## Anti-goals (failure even if it works)
- Recommending a model that then gets blocked by Solus' own RAM guard.
- A probe that freezes the UI, heats the phone, or runs every time the screen opens.
- Flat Material UI that breaks the Aurora Glass look.

## Constraints
- AGENTS.md hard rules (Aurora Glass components, no dependency upgrades, arm64 only, APK ≤ 80 MB).
- Must run on modest phones: all scoring is pure Kotlin arithmetic; bandwidth probe ≤ ~400 ms, on
  `Dispatchers.Default`, run once per device fingerprint and cached in SharedPreferences.
- Reuse `ModelMemoryAssessment.estimate(model, contextTokens)` for RAM — single source of truth.
- Budget uses the same formula as `ModelMemoryAssessment.check`: `total − max(1 GiB, 20% total)`.

## Approaches considered
1. **Pure-Kotlin advisor reusing existing estimators (chosen).** Small, testable on JVM, consistent with
   the app's own load guard.
2. Port llmfit's Rust scoring into `solus-ai-rs` via JNI. More faithful but adds native surface and
   build time; the scoring is simple arithmetic, Rust buys nothing here.
3. Real per-model micro-benchmarks for every catalog model. Most accurate, but requires downloading
   every model; impossible on average phones. Used only opportunistically (existing receipts).

## Scoring (decided)
- `budgetGiB = totalGiB − max(1.0, 0.2·totalGiB)`.
- Context candidates: model's declared context (or 4096 when unknown), then 8192, 4096, 2048, 1024 —
  only values ≤ declared, descending. First one with `required ≤ budget` wins.
- Level by `ratio = required / budget` at the chosen context:
  Ideal `≤ 0.60` and est. tok/s ≥ 8 and chosen context ≥ 2048 · Works `≤ 0.85` · Tight `≤ 1.0` ·
  DoesNotFit when nothing fits even at 1024 · Unknown when the estimator returns null.
- Speed: `tps = bandwidthGBs · 0.45 / weightsGB` where weightsGB is the estimator's required GiB minus
  the fixed 0.6 overhead (floored at 0.1). If a GGUF benchmark receipt exists, use the measured
  sustained decode tok/s and mark it "measured". Without a bandwidth measurement assume 8 GB/s.
- Score (for ranking): `fitScore (Ideal 1.0, Works .75, Tight .4, else 0) · 0.5 + speedScore · 0.25 +
  qualityScore · 0.25`, speedScore = `min(tps/20, 1)`, qualityScore = `min(log2(1+weightsGB·4)/4, 1)`.
- Use case filter: Chat = Chat task text models; Code = chat models, +0.15 bonus if name/description
  contains "code"/"coder"; Vision = VisionLanguage or `supportsVisionInput`; Voice = SpeechRecognition
  or `supportsAudioInput`.

## UI (decided)
- Model card: a `GlassLabelChip` with the fit level (✓ Ideal / Works / ⚠ Tight / ✕ Too big) next to the
  status chip. The existing "⭐ Recommended" chip is shown only when the fit is not DoesNotFit/Tight.
- Tapping the fit chip opens a `GlassContentDialog` with the reasons
  ("Needs ~3.1 GB of your 4.4 GB model budget", "≈ 9 tok/s estimated", "Runs with 4,096-token context").
- Advisor card at the top of Model Manager: device line (RAM, SoC, cores, bandwidth), use-case
  selector (Chat / Code / Vision / Voice), top 3 models, "Re-measure" button for bandwidth.
- English strings, matching the rest of the app.

## Left to the builder
Exact composable layout, chip colors (reuse existing accent palette), file split inside `advisor/`.
