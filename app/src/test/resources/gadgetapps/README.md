# WebAssembly test fixtures

`hello.wasm` and `stopwatch.wasm` were compiled from the unmodified examples in
[Muse Gadget SDK commit 69256cc](https://github.com/facebookincubator/muse-gadget-sdk/tree/69256cc992fa80d1f9b7148e7718c1809f9af60f/esp32/components/muse_apps/sdk/examples),
copyright Meta Platforms, Inc. and affiliates, Apache License 2.0. They are test
fixtures, not proof of compatibility or builds made by the upstream build script.

They were compiled with Android NDK 27.1 Clang using `--target=wasm32 -nostdlib
-O2 -Wl,--no-entry -Wl,--allow-undefined -Wl,--export-memory`. The upstream SDK
build script should be used for production compatibility verification.
