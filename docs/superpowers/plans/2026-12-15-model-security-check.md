# Model Security Check Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development. Steps use `- [ ]`.

**Goal:** Rule-based pre-download security verdict for models, with an optional tiny-AI explainer.
**Architecture:** Pure-Kotlin `security` package (rules + bounded GGUF header probe), then Android glue
(Range read through the app's existing HTTP client, sheet in the download flow, optional explainer).
**Tech Stack:** Kotlin 2.5, Compose, JUnit 4. No new dependencies.
**Spec:** `docs/superpowers/specs/2026-12-15-model-security-check-design.md`

## Global Constraints
- AGENTS.md §2 verbatim. No network outside the user-initiated download flow. No telemetry.
- Thresholds exactly as the spec's rule table. Verdict = worst severity; none → Safe.
- UI copy never says "safe" unqualified: Safe verdict text is "No known risks found by these checks".
- The explainer can never change the verdict.

## Review Focus
1. Truncated GGUF stream (EOF mid-header) → `GGUF_BOUNDS` Block finding, no exception.
2. Header with tensorCount = Long.MAX_VALUE / huge kv → Block without allocating.
3. Windows-style path `models\..\x` and `C:/x` → PATH_TRAVERSAL.
4. Upper-case extensions (`MODEL.PT`) still detected.
5. Empty repo file list → Safe with an Info finding "No files to check".

### Task S1: Rule engine and GGUF header probe (pure Kotlin)
**Files:** create `app/src/main/java/com/shounak/localmeshai/security/{SecurityModels.kt, ModelSecurityScanner.kt, GgufHeaderProbe.kt}`;
tests `app/src/test/java/com/shounak/localmeshai/security/{ModelSecurityScannerTest.kt, GgufHeaderProbeTest.kt}`.

**Produces:**
- `enum class Severity { Info, Review, Block }`, `enum class Verdict { Safe, Review, Block }`
- `data class Finding(val code: String, val severity: Severity, val message: String, val file: String? = null)`
- `data class SecurityReport(val verdict: Verdict, val findings: List<Finding>)`
- `data class GgufHeaderFacts(val magicOk: Boolean, val version: Long, val tensorCount: Long, val kvCount: Long, val maxStringBytes: Long, val maxArrayLength: Long, val truncated: Boolean, val boundsViolation: String?, val chatTemplate: String?)`
- `data class ScanFile(val path: String, val sizeBytes: Long = 0L, val sha256: String? = null)`
- `data class ScanInput(val repoFiles: List<ScanFile>, val selectedPaths: Set<String>, val gguf: GgufHeaderFacts? = null, val onnxExternalLocations: List<String> = emptyList(), val downloadedSha256: Map<String, String> = emptyMap(), val downloadedSizes: Map<String, Long> = emptyMap())`
- `object ModelSecurityScanner { fun scan(input: ScanInput): SecurityReport }`
- `object GgufHeaderProbe { fun read(input: java.io.InputStream, maxBytes: Long = 32L shl 20): GgufHeaderFacts }`

**Probe algorithm (little-endian, GGUF v1–3):** magic(4) `GGUF`, version u32, tensorCount u64, kvCount u64; then kv pairs:
key string (u64 len + bytes), value type u32, value. Types 0–12 (u8,i8,u16,i16,u32,i32,f32,bool,string,array,u64,i64,f64).
Array = elemType u32 + count u64 + elems (nested arrays allowed once). Never allocate more than 1 MiB per string:
read up to 1 MiB, skip the rest (but record true length in maxStringBytes). Capture value of key
`tokenizer.chat_template` (≤ 1 MiB). Stop when all kv read, bytes consumed > maxBytes, or EOF (truncated=true).
Bounds from the spec table set `boundsViolation` (first violation text) and stop. Unknown type → boundsViolation.

**Tests (exact):**
- Probe: valid synthetic v3 header with 2 kv (`general.architecture`="llama", `tokenizer.chat_template`="{{ messages }}") → magicOk, version 3, kvCount 2, chatTemplate == "{{ messages }}", boundsViolation null.
- Probe: magic "GGUX" → magicOk false. Truncated after tensorCount → truncated true. tensorCount 2,000,000 → boundsViolation not null. String length 20 MiB declared → boundsViolation not null, no OOM.
- Scanner: each rule code from the spec table triggers on a minimal input; Review Focus 1–5; verdict is worst severity; template "Ignore all previous instructions" → TEMPLATE_INJECTION; template containing "https://x.io" → TEMPLATE_URL.

### Task S2: Pre-download check wired into Model Manager
**Scope decisions (reviewer, Opus):** v1 scans the files Solus will actually download (`downloadSpec.artifacts`,
or `model.url` + `model.fileName` for direct models). Full repo listing (EXTRA_CODE_IN_REPO) needs the resolver's
file list at add-time and is deferred. Post-download SHA-256 is already enforced by `ModelDownloader` via
`expectedSha256`, so no new post-download step. The tiny-AI explainer is deferred to Task S3.
Resumes (status Paused, or downloadedBytes > 0) skip the check.

**Files:**
- Create `app/src/main/java/com/shounak/localmeshai/security/ModelSecurityPrecheck.kt`
- Create `app/src/main/java/com/shounak/localmeshai/ui/components/SecurityCheckDialog.kt`
- Modify `app/src/main/java/com/shounak/localmeshai/ui/screens/ModelManagerScreen.kt` (call sites only)
- Test `app/src/test/java/com/shounak/localmeshai/security/ModelSecurityPrecheckTest.kt`

**Produces:**
- `object ModelSecurityPrecheck { fun buildScanInput(model: ModelInfo, gguf: GgufHeaderFacts?): ScanInput; fun ggufHeaderUrl(model: ModelInfo): String?; suspend fun run(model: ModelInfo, huggingFaceToken: String?, client: OkHttpClient = OkHttpClient()): SecurityReport }`
  - `buildScanInput`: repoFiles = artifacts mapped to `ScanFile(fileName, expectedSizeBytes, expectedSha256)`; selectedPaths = all those names. Direct model: one ScanFile(model.fileName).
  - `ggufHeaderUrl`: URL of the first Main-role artifact whose fileName ends with `.gguf` (case-insensitive), else `model.url` if `model.fileName` ends with `.gguf`, else null.
  - `run` on `Dispatchers.IO`: if header URL present, GET with `Range: bytes=0-33554431` (+ `Authorization: Bearer <token>` only when host ends with `huggingface.co` and token not blank), stream body into `GgufHeaderProbe.read`. HTTP 200 (server ignored Range) is fine: the probe stops at maxBytes; close the response afterwards. Any IOException / non-2xx → add `Finding("HEADER_UNCHECKED", Severity.Review, "Could not read the file header before download; Solus will still validate it when loading.")` to the scan result.
- `class SecurityGate { fun request(model: ModelInfo, onApproved: () -> Unit) }` + `val LocalSecurityGate = staticCompositionLocalOf<SecurityGate?> { null }` in SecurityCheckDialog.kt; `@Composable fun SecurityGateHost(hazeState: HazeState, huggingFaceToken: String, content: @Composable () -> Unit)` provides the gate and renders the dialog.
- Dialog (`GlassContentDialog`): title "Security check"; while running "Checking files before download…"; then verdict line — Safe: "No known risks found by these checks", Review: "Review before downloading", Block: "Blocked: this download looks unsafe"; findings listed as "• <message>" (+ " (<file>)" when present), Block first. Buttons: Safe/Review → confirm "Download"; Block → confirm "Download anyway" in `MaterialTheme.colorScheme.error`; dismiss "Cancel".

**Steps:**
- [ ] Tests: `buildScanInput` maps a 2-artifact spec (names, sizes, sha) and selects both; direct model maps url fileName; `ggufHeaderUrl` picks the first .GGUF Main artifact and returns null for a `.litertlm` model; a spec with a `../evil.gguf` artifact → `ModelSecurityScanner.scan(buildScanInput(...))` verdict Block.
- [ ] Implement Precheck + Dialog/Gate.
- [ ] Wrap ModelManagerScreen's content in `SecurityGateHost(hazeState, huggingFaceToken)` and replace each `mainViewModel.startDownload(model.id)` where a ModelInfo `model` is in scope with `LocalSecurityGate.current?.request(model) { mainViewModel.startDownload(model.id) } ?: mainViewModel.startDownload(model.id)` — EXCEPT when that branch is a resume/retry of a partial download (leave those direct).
- [ ] CI: fast workflow green.
