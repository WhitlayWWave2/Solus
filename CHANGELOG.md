# Changelog

All notable releases of **Solus** (`com.shounak.localmeshai`) are documented under [`docs/releases/`](docs/releases/).

## Unreleased

- Bonsai Image failures now name the stage that broke (file check, memory, tokenizer, text encoder, DiT, VAE, saving) and offer "Copy diagnostics"; each step is also written to the native crash breadcrumb.
- Tool-call markup printed as text (`<tools>`, `<tool_call>`, `<web_search>`, `{"type":"function",...}`) is hidden from replies; with tool calling on, a GGUF model's text call is run as a real tool call.
- Fix Bonsai Image aborting in the minified release build: R8 removed the LiteRT constructors that native code calls (`NoSuchMethodError` in `libLiteRt.so`, issues #113 to #115). Keep rule added and checked in CI.
- Native aborts from other libraries now keep their real message instead of showing up as "crash" from `libsolus_llama.so` (ggml's global terminate handler is no longer installed).
- The "Response ready" notification uses a high-importance channel and shows as a heads-up notification.
- In Add Models, tapping an open drop-down closes it, and opening one keeps the keyboard.

## Releases

- [v7.26.1](docs/releases/v7.26.1.md) (`versionCode 20`) — current
- [v7.26.0](docs/releases/v7.26.0.md) (`versionCode 19`)
- [v7.2.0](docs/releases/v7.2.0.md) (`versionCode 18`)
- [v7.1.0](docs/releases/v7.1.0.md) (`versionCode 17`)
- [v7.0.9](docs/releases/v7.0.9.md)
- [v7.0.8](docs/releases/v7.0.8.md)
- [v7.0.7](docs/releases/v7.0.7.md)
- [v7.0.0](docs/releases/v7.0.0.md)
- [v6.0.6](docs/releases/v6.0.6.md)
- [v6.0.0](docs/releases/v6.0.0.md)
- [v5.0.0](docs/releases/v5.0.0.md) ([verification](docs/releases/v5.0.0-verification.md))
- [v3.0.0](docs/releases/v3.0.0.md)
- [v2.0.0](docs/releases/v2.0.0.md)
