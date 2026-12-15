# Model Security Check — Design

Date: 2026-12-15 · Branch: `feature/model-advisor` (separate commits) · Status: approved direction by contributor
("rules detect, a small on-device AI only explains").

## Intent
Before a model is downloaded/installed, Solus inspects what it is about to fetch and shows a verdict
(Safe / Review / Block) with plain-language findings. The user asked for a small dedicated AI; the agreed
split is: deterministic rules decide, the small model only explains and reviews text fields.

## Threat model (what actually applies to Solus)
Solus never loads pickle formats (`.bin/.pt/.pth/.pkl/.ckpt`), so the classic "code inside weights" attack
is out of scope — but such files in a selection must still be blocked. Real risks:
1. Malformed GGUF headers aimed at native parsers (oversized counts/lengths, integer overflow).
2. Path traversal / absolute paths in repo file names.
3. Executable or script payloads shipped alongside weights (`.py .sh .so .apk .dex .jar .exe .bat .js .ps1`).
4. Prompt injection in `tokenizer.chat_template` or model card (hidden instructions, URLs, long base64).
5. Integrity: size or SHA-256 mismatch versus the Hub's LFS metadata.
6. ONNX external-data references that escape the model directory.

## Goals
- Pure-Kotlin rule engine `ModelSecurityScanner` over a `ScanInput`; JVM-testable.
- Pre-download inputs: Hub file list (already resolved by `HuggingFaceModelResolver`: path, size, sha256),
  and for GGUF a bounded HTTP Range read (first ≤ 32 MiB) parsed with the existing bounded reader in
  `GgufBundleInspector` to validate header bounds and extract `tokenizer.chat_template`.
- Post-download: SHA-256/size verification result fed back as a finding.
- Optional "Explain with on-device AI" using an installed tiny chat model (Gemma 3 270M class): receives
  findings + chat template inside a delimited data block, returns ≤ 5 sentences. Never changes the verdict.
- UI: "Security check" sheet before download (Aurora Glass), findings grouped by severity,
  Block requires an explicit "Download anyway" confirmation (mirrors existing `canTryAnyway` pattern).

## Non-goals / anti-goals
- No cloud scanning service, no telemetry; network only inside the user-initiated download flow.
- Never claim "guaranteed safe": copy says "No known risks found by these checks".
- The AI must not be able to downgrade a Block (prompt injection in metadata could target it).
- No new dependencies; no native code changes.

## Rules (initial set)
| Code | Severity | Trigger |
|---|---|---|
| PATH_TRAVERSAL | Block | path contains `..`, starts with `/` or `\`, or has a drive letter |
| PICKLE_SELECTED | Block | a selected file has a pickle extension |
| EXECUTABLE_SELECTED | Block | a selected file has an executable/script extension |
| GGUF_BAD_MAGIC / GGUF_BOUNDS | Block | magic ≠ `GGUF`, version ∉ 1..3, tensors > 1,000,000, kv > 100,000, string > 16 MiB, array > 50,000,000, or arithmetic overflow |
| HASH_MISMATCH | Block | post-download SHA-256 ≠ Hub LFS sha256 |
| SIZE_MISMATCH | Review | downloaded size differs > 5% from Hub size |
| EXTRA_CODE_IN_REPO | Review | repo (not selection) contains `.py` files (custom code) |
| TEMPLATE_URL | Review | chat template contains `http://` or `https://` |
| TEMPLATE_INJECTION | Review | template matches (case-insensitive) "ignore (all )?previous", "do not tell the user", "exfiltrat", "send .* to", or a base64-like run ≥ 200 chars |
| HUGE_METADATA | Review | any single GGUF metadata string > 1 MiB |
| ONNX_EXTERNAL_ESCAPE | Block | ONNX external data location escapes the model dir |
Verdict = worst severity; no findings → Safe.

## Approaches considered
1. Rules + optional tiny-AI explainer (chosen) — deterministic, testable, injection-resistant.
2. Tiny AI as detector — rejected: cannot parse binaries, unreliable, can be prompt-injected by the file itself.
3. Rely on Hugging Face's own scanners — rejected as sole source: they target pickle, not Solus' formats; may be used later as an extra Review signal.

## Left to the builder
Exact sheet layout; where the explainer prompt lives; Range-read retry policy.
