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

### Task S2: Android glue and UI (after S1 review)
Range read via the app's existing HTTP client in `utils/ModelDownloader.kt`/`HuggingFaceModelResolver.kt`
(`Range: bytes=0-33554431`), map `RepoFile`→`ScanFile`, sheet before `MainViewModel.startDownload`,
"Download anyway" on Block, post-download hash finding, optional explainer. Detailed steps written after S1 lands.
