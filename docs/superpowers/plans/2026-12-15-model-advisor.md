# Model Advisor Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Per-device model fit advice (fit level, best context, est. tok/s, reasons) and use-case top picks in Model Manager.

**Architecture:** New package `com.shounak.localmeshai.advisor`. Pure-Kotlin scorer (JVM-testable) fed by a
`DeviceProfile` value and an injected RAM estimator (production: `ModelMemoryAssessment.estimate`). An
Android-facing profiler builds the profile and caches a one-off memory-bandwidth probe. Compose UI adds a
fit chip + detail dialog on model cards and an Advisor card on top of Model Manager.

**Tech Stack:** Kotlin 2.5, Jetpack Compose, JUnit 4 (`org.junit.Assert`), `org.json` already on the test classpath. No new dependencies.

**Spec:** `docs/superpowers/specs/2026-12-15-model-advisor-design.md`

## Global Constraints
- Follow `AGENTS.md` §2 verbatim: no dependency upgrades/additions, no edits to vendored trees, Aurora Glass components (`GlassContentDialog`, `GlassDispersionCard`, `GlassLabelChip`, `HazeState`), no network, no telemetry.
- Advisor never blocks loading; do not modify `ModelMemoryAssessment` or `DeviceUtils` behavior.
- `budgetGiB = totalGiB − max(1.0, 0.2·totalGiB)`.
- Level thresholds: Ideal `ratio ≤ 0.60 && tps ≥ 8 && context ≥ 2048`; Works `≤ 0.85`; Tight `≤ 1.0`; else DoesNotFit; null estimate → Unknown.
- Speed `tps = bandwidthGBs * 0.45 / max(requiredGiB − 0.6, 0.1)`; default bandwidth 8.0 GB/s; measured receipt wins.
- Context candidates: declared context (or 4096 if ≤0/unknown), then 8192, 4096, 2048, 1024 — distinct, ≤ declared, descending.
- Score: `fit·0.5 + min(tps/20,1)·0.25 + min(log2(1+weightsGB·4)/4,1)·0.25` with fit Ideal 1.0, Works .75, Tight .4, else 0; Code bonus +0.15 when name/description contains "code" (case-insensitive).
- Bandwidth probe ≤ ~400 ms on `Dispatchers.Default`, cached per `Build.FINGERPRINT` in SharedPreferences `solus_model_advisor`.
- All UI strings in English.
- This environment cannot run Gradle. Code must compile on first CI run: copy import paths from existing files, never guess package names.

## Review Focus
1. Model with unknown size (estimator returns null) → level Unknown, no crash, sorted last.
2. Phone with < 1.25 GiB total RAM → budget clamps to 0, every model DoesNotFit (no negative/NaN math).
3. Declared context 0 or larger than 1M → candidates still valid (4096 fallback; huge values stepped down).
4. Probe failure / OOM allocating the buffer → falls back to 8.0 GB/s, flagged not measured, never crashes.
5. Advisor card with zero matching models for a use case → shows "No downloaded or catalog model fits this use case yet." instead of an empty box.

---

### Task 1: Pure scorer and data types

**Files:**
- Create: `app/src/main/java/com/shounak/localmeshai/advisor/ModelFit.kt`
- Create: `app/src/main/java/com/shounak/localmeshai/advisor/ModelFitScorer.kt`
- Test: `app/src/test/java/com/shounak/localmeshai/advisor/ModelFitScorerTest.kt`

**Interfaces:**
- Produces:
  - `data class DeviceProfile(val totalRamGiB: Double, val availableRamGiB: Double, val cpuCores: Int, val bigCores: Int, val socName: String, val hasVulkan: Boolean, val freeStorageGiB: Double, val batteryTempC: Float?, val bandwidthGBs: Double, val bandwidthMeasured: Boolean)`
  - `enum class FitLevel(val label: String) { Ideal("✓ Ideal"), Works("Works"), Tight("⚠ Tight"), DoesNotFit("✕ Too big"), Unknown("? Unknown") }`
  - `enum class UseCase(val label: String) { Chat("Chat"), Code("Code"), Vision("Vision"), Voice("Voice") }`
  - `data class ModelFit(val model: ModelInfo, val level: FitLevel, val requiredGiB: Double?, val budgetGiB: Double, val contextTokens: Int?, val tokensPerSec: Double?, val speedMeasured: Boolean, val score: Double, val reasons: List<String>)`
  - `object ModelFitScorer { fun budgetGiB(totalRamGiB: Double): Double; fun contextCandidates(declared: Int?): List<Int>; fun assess(model: ModelInfo, device: DeviceProfile, estimate: (ModelInfo, Int) -> Double?, measuredTps: (ModelInfo) -> Double? = { null }): ModelFit; fun matches(model: ModelInfo, useCase: UseCase): Boolean; fun rank(models: List<ModelInfo>, useCase: UseCase, device: DeviceProfile, estimate: (ModelInfo, Int) -> Double?, measuredTps: (ModelInfo) -> Double? = { null }): List<ModelFit> }`

- [ ] **Step 1: Write failing tests** in `ModelFitScorerTest` (build `ModelInfo` like the `model()` helper in `app/src/test/java/com/shounak/localmeshai/utils/ModelMemoryAssessmentTest.kt`; use a fake estimator `{ _, ctx -> base + ctx/8192.0 }`):
  - `budgetUsesSystemReserve`: `budgetGiB(8.0) == 6.4`, `budgetGiB(4.0) == 3.0`, `budgetGiB(1.0) == 0.0`.
  - `contextCandidatesStepDown`: `contextCandidates(32768) == [32768, 8192, 4096, 2048, 1024]`; `contextCandidates(2048) == [2048, 1024]`; `contextCandidates(0) == [4096, 2048, 1024]`; `contextCandidates(null) == [4096, 2048, 1024]`.
  - `smallModelOnBigPhoneIsIdeal`: base 1.0, total 8.0, bandwidth 30 → `Ideal`, `contextTokens == 4096` (declared 4096).
  - `fallsBackToSmallerContextWhenFullDoesNotFit`: estimator `{ _, ctx -> if (ctx > 2048) 9.0 else 2.0 }`, total 6.0 → `contextTokens == 2048`, level not DoesNotFit, reasons contain "2,048".
  - `tooBigModelDoesNotFit`: base 20.0, total 6.0 → `DoesNotFit`, `score == 0.0`.
  - `unknownEstimateIsUnknownAndSortedLast`: estimator returns null for one model → its fit is `Unknown`; in `rank` it is last.
  - `tinyPhoneNeverProducesNaN`: total 1.0 → every fit `DoesNotFit`, `score` finite.
  - `measuredSpeedWins`: `measuredTps = { 12.5 }` → `tokensPerSec == 12.5`, `speedMeasured == true`, a reason contains "measured".
  - `codeBonusRanksCoderFirst`: two equal models, one named "Qwen Coder" → first in `rank(..., UseCase.Code, ...)`.
- [ ] **Step 2: Run** `./gradlew testDebugUnitTest --tests "com.shounak.localmeshai.advisor.*"` → FAIL (unresolved references). *(Runs in CI only; locally skip.)*
- [ ] **Step 3: Implement** both files per Global Constraints. `matches`: Chat → task Chat or null task and not vision/audio-only; Code → same as Chat; Vision → task VisionLanguage or `supportsVisionInput`; Voice → task SpeechRecognition or `supportsAudioInput`. Task = `model.bundle?.capabilities?.task ?: model.downloadSpec?.capabilities?.task`. Declared context = `model.contextWindowTokens ?: bundle/downloadSpec capabilities.contextLength`. Reasons (exact copy, `Locale.US`): `"Needs ~%.1f GB of your %.1f GB model budget"`, `"Runs with %,d-token context"`, `"≈ %.0f tok/s estimated"` or `"%.1f tok/s measured on this phone"`, `"Too big even at 1,024-token context"`, `"Size unknown — import or download to check"`. `rank` sorts by score desc, Unknown last.
- [ ] **Step 4: Run** same command → PASS.
- [ ] **Step 5: Commit** `git add app/src/main/java/com/shounak/localmeshai/advisor app/src/test/java/com/shounak/localmeshai/advisor && git commit -m "advisor: add pure model fit scorer"`

### Task 2: Device profiler and bandwidth probe

**Files:**
- Create: `app/src/main/java/com/shounak/localmeshai/advisor/DeviceProfiler.kt`
- Test: `app/src/test/java/com/shounak/localmeshai/advisor/DeviceProfilerTest.kt`

**Interfaces:**
- Consumes: `DeviceProfile` (Task 1); `DeviceUtils.getRamMemoryInfo(context)`, `DeviceUtils.getBatteryTemperatureCelsius(context)`, `DeviceUtils.supportsLiteRtLmGpu()`, `NpuCapabilityDetector.detect(context).exactNpuName`; `GgufPerformanceStore` is NOT used here.
- Produces:
  - `object DeviceProfiler { suspend fun profile(context: Context, forceProbe: Boolean = false): DeviceProfile; internal fun countBigCores(maxFreqsKHz: List<Long>): Int; internal fun probeBandwidthGBs(bufferBytes: Int = 32 shl 20, budgetMs: Long = 400): Double? }`

- [ ] **Step 1: Write failing tests:**
  - `bigCoresAreAboveEightyPercentOfMax`: `countBigCores(listOf(1_800_000, 1_800_000, 2_400_000, 3_000_000)) == 2`; `countBigCores(emptyList()) == 0`; all equal → equals list size.
  - `probeReturnsPositiveFiniteOrNull`: `probeBandwidthGBs(bufferBytes = 4 shl 20, budgetMs = 50)` is null or `> 0 && isFinite()`.
- [ ] **Step 2: Run** `--tests "com.shounak.localmeshai.advisor.DeviceProfilerTest"` → FAIL.
- [ ] **Step 3: Implement.** `profile` runs on `Dispatchers.Default`; reads `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq` (ignore unreadable); `freeStorageGiB` from `context.filesDir.usableSpace`; `hasVulkan = DeviceUtils.supportsLiteRtLmGpu()`; socName from `NpuCapabilityDetector.detect(context).exactNpuName` wrapped in `runCatching` (fallback `Build.SOC_MODEL`). Bandwidth: read SharedPreferences `solus_model_advisor` key `bw_<Build.FINGERPRINT hash>`; if absent or `forceProbe`, call probe and store. Probe: allocate two `ByteArray(bufferBytes)` in `runCatching` (catch `OutOfMemoryError` too), loop `System.arraycopy` until `budgetMs`, GB/s = `2 · bytesCopied / seconds / 1e9` (read + write). Null → `8.0`, `bandwidthMeasured = false`.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `git commit -m "advisor: add device profiler and bandwidth probe"` (add the two files).

### Task 3: Model Manager UI (fit chip, detail dialog, Advisor card)

**Files:**
- Create: `app/src/main/java/com/shounak/localmeshai/ui/components/ModelAdvisorCard.kt`
- Modify: `app/src/main/java/com/shounak/localmeshai/ui/screens/ModelManagerScreen.kt` (chip row near the `if (model.isRecommended)` block ~line 2437; the list header near `recommendedModels` ~line 456)

**Interfaces:**
- Consumes: Task 1 `ModelFitScorer.assess/rank`, `FitLevel`, `UseCase`, `ModelFit`; Task 2 `DeviceProfiler.profile`; production estimator `{ m, ctx -> ModelMemoryAssessment.estimate(m, ctx)?.requiredGiB }`; measured speed `null` for now.
- Produces: `@Composable internal fun ModelAdvisorCard(hazeState: HazeState, device: DeviceProfile?, models: List<ModelInfo>, onRemeasure: () -> Unit, modifier: Modifier = Modifier)`; `@Composable internal fun FitDetailsDialog(hazeState: HazeState, fit: ModelFit, onDismiss: () -> Unit)`.

- [ ] **Step 1:** In `ModelManagerScreen`, obtain the profile once: `var advisorRefresh by remember { mutableIntStateOf(0) }`, `val device by produceState<DeviceProfile?>(null, advisorRefresh) { value = DeviceProfiler.profile(context, forceProbe = advisorRefresh > 0) }`. Compute fits with `remember(device, model)` → `ModelFitScorer.assess(...)` only when `device != null`.
- [ ] **Step 2:** Chip row: add `GlassLabelChip(label = fit.level.label, accentColor = …)` (Ideal `Color(0xFF4CAF50)`, Works `MaterialTheme.colorScheme.primary`, Tight `Color(0xFFFFB300)`, DoesNotFit `MaterialTheme.colorScheme.error`, Unknown `onSurfaceVariant`), clickable → `FitDetailsDialog`. Show the existing "⭐ Recommended" chip only when `fit == null || fit.level !in setOf(FitLevel.DoesNotFit, FitLevel.Tight)`.
- [ ] **Step 3:** `ModelAdvisorCard` inside `GlassDispersionCard` (copy its usage from an existing call site): title "Model Advisor"; device line `"%.1f GB RAM · %s · %d cores (%d big) · %.0f GB/s%s"` with `" (est.)"` when not measured; a row of four selectable chips for `UseCase`; top 3 of `ModelFitScorer.rank(...)` excluding DoesNotFit/Unknown, each "name — level — ≈N tok/s"; empty text exactly per Review Focus #5; a "Re-measure" text button calling `onRemeasure` (`advisorRefresh++`). Place it at the top of the model list.
- [ ] **Step 4:** `FitDetailsDialog` uses `GlassContentDialog` (read its signature in `ui/components/GlassContentDialog.kt`), title = model name, body = `fit.reasons` as bullet lines plus "Advice only — Solus still checks memory before loading."
- [ ] **Step 5:** CI verification: `./gradlew testDebugUnitTest lintDebug assembleDebug` → all green; debug APK artifact `solus-debug-apk`.
- [ ] **Step 6: Commit** `git commit -m "advisor: show fit chips and advisor card in Model Manager"`.

## Agent protocol (for implementers)
1. Read `AGENTS.md`, the spec, and only the files named in your task plus files you import from.
2. Touch only the files listed in your task. No refactors, no formatting of unrelated lines.
3. Copy exact import paths and composable signatures from existing code; this sandbox cannot compile, so a wrong import fails CI.
4. Report: files changed, any interface deviation (should be none), and anything you were unsure compiles.
5. Reviewer (Opus) checks each diff against the spec and this plan before the next task starts.
