# Muse gadget app compatibility

## Status and evidence

This is a bounded Android implementation of the pinned Muse Gadget SDK API, not
full API 1.3 compatibility.

| Check | Result |
|---|---|
| Debug APK compiled | Passed: `:app:assembleDebug` |
| JVM unit tests | Passed: `:app:testDebugUnitTest`, including validation, storage, and unmodified greeting/stopwatch Wasm fixtures |
| APK installed on the R1 | Passed with `adb install -r`; local and installed APK signing certificates matched |
| Host app launched on the R1 | Passed: `MainActivity` launch succeeded and its process remained alive |
| Example apps run on the R1 | Not verified; the example UI was not launched |
| App created through a live Muse request | Not verified |

The JVM example tests run the pinned modules in Chicory with a recording host.
They check validation, startup output, timer/touch or button/frame behavior, and
instruction-meter cutoff. They do not prove Android widget rendering, physical
touch delivery, or end-to-end operation through a live Muse connection. The
device check confirmed the expected 480x640 display; it did not run either
example.

## Reference and runtime

The compatibility target is
[facebookincubator/muse-gadget-sdk](https://github.com/facebookincubator/muse-gadget-sdk/tree/69256cc992fa80d1f9b7148e7718c1809f9af60f)
at commit `69256cc992fa80d1f9b7148e7718c1809f9af60f`. The tested example
fixtures are from that SDK revision.

The app uses Chicory 1.7.5's Java interpreter with callback instruction
metering, a bounded Wasm linear memory, and a narrow `gadget` host-import
module. It does not embed WAMR, LVGL, WASI, or arbitrary Android/network
access. Module validation rejects foreign modules, unsupported imports and
signatures, start sections, invalid manifests, and oversized modules before
instantiation. Unsupported gadget functions are not included in the published
capability descriptor.

The Android host implements the example-facing UI, timer, frame, touch, button,
knob and lifecycle paths. Installed modules and state are app-private; staged
app files use an app-private gadget partition. Asynchronous operations,
event queues, app count, Wasm size, file size and aggregate storage are bounded.
The R1 side-button hold closes the active app; apps can also use `sys_exit` or
Muse's `app.stop`.

## Muse commands and limitations

The implemented command set is `app.run`, `app.stop`, `app.install`,
`app.list`, `app.remove`, `app.status`, `app.logs`, and `app.api`, alongside
`files.put`, `files.list`, and `files.remove`. `app.api` currently serves one
descriptor part. `app.run` accepts an installed ID or a module from the
permitted VM gadget-app path; `app.install` accepts a validated VM module or a
previously staged device-side file. Only implemented commands are registered.

This is a supported subset, not a promise that arbitrary API 1.3 apps run.
Device discovery/action APIs and other unimplemented imports are not
advertised and fail validation. Do not rely on device APIs or features outside
the capability descriptor returned by `app.api`.

## Remaining verification

Run both examples on the physical R1 and exercise an app produced through a
live Muse request before claiming end-to-end device compatibility. In
particular, JVM fixtures do not replace checking Android rendering, touch,
timers, frame scheduling, stop/restart cleanup, and VM-backed file/state
operations on hardware.
