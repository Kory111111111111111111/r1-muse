# Gadget app compatibility investigation

Status: research only. R1 Muse does not yet run gadget apps or advertise the
`app.*` commands. Nothing in this document is a claim of device compatibility.

## Reference target

The investigation targets the upstream Muse Gadget SDK commit
[`69256cc992fa80d1f9b7148e7718c1809f9af60f`](https://github.com/facebookincubator/muse-gadget-sdk/tree/69256cc992fa80d1f9b7148e7718c1809f9af60f).
Pin the implementation and fixtures to one revision together; the gadget app API
is a draft. The upstream `muse_apps` component is an ESP-IDF component, not a
drop-in Android library. Its build declares ESP-IDF services and uses WAMR
2.4.5 with instruction metering; its UI is built on LVGL.

## Minimum example coverage

The unmodified upstream `hello.c` imports `sys_info`, `sys_log`, `sys_timer`,
`ui_align`, `ui_create`, `ui_set`, `ui_set_text`, and `ui_style`. It exports
`on_start` and `on_event`. A correct implementation must deliver timer and touch
events and implement the specific widget properties and styles it uses.

The unmodified upstream `stopwatch.c` additionally imports `sys_frame_rate`,
`sys_keep_awake`, `sys_millis`, `ui_animate`, `ui_animate_stop`, and `ui_on`.
It requires frame callbacks, button/widget events, timing, animations and
proper cleanup. A rendered static imitation is not a compatibility test.

These are source-level inventories, not confirmed binary import lists; build
the examples using the pinned SDK and inspect the resulting modules as part of
implementation. The full API contains many calls beyond these examples. Do not
advertise unsupported imports or permissions.

## Integration decisions still to validate

1. Prototype WAMR on Android with bounded execution and verify its licensing,
   ABI support, interruption, memory limits, and lifecycle behavior.
2. Compare porting the upstream LVGL-backed API with an Android-backed
   implementation against the actual examples, including event ordering,
   coordinates, styles, animations, and thread ownership.
3. Implement module and manifest validation before exposing app commands. The
   upstream contract includes `app.run`, `app.install`, `app.list`, `app.remove`,
   `app.status`, `app.logs`, and chunked `app.api` responses. Advertise only
   commands and capabilities actually implemented.
4. Store installed modules and app state in app-private storage, with bounded
   sizes, atomic updates, explicit removal, and isolated permissions. Do not
   expose credentials or unrestricted filesystem, network, or Android APIs.
5. Test unmodified binaries and malformed or nonterminating modules, then test
   creation, installation and reopening through a live paired Muse on an R1.

## Android runtime build spike

The upstream Android CMake target for WAMR commit
`25bd7eb63e828e4bd242cc9b38d260b4b31c6605` was built outside this
repository using Android NDK 27.1, `AARCH64`, the interpreter and instruction
metering; AOT, WASI and builtin libc were disabled. The static library compiled
successfully. This proves cross-compilation only: it does not prove execution,
metering enforcement, Android integration or gadget API compatibility.

## Evidence and limitations

Upstream references: [app SDK](https://github.com/facebookincubator/muse-gadget-sdk/blob/69256cc992fa80d1f9b7148e7718c1809f9af60f/esp32/components/muse_apps/sdk/README.md),
[component build](https://github.com/facebookincubator/muse-gadget-sdk/blob/69256cc992fa80d1f9b7148e7718c1809f9af60f/esp32/components/muse_apps/CMakeLists.txt),
and [app implementation notes](https://github.com/facebookincubator/muse-gadget-sdk/blob/69256cc992fa80d1f9b7148e7718c1809f9af60f/esp32/components/muse_apps/AGENTS.md).
No runtime, launcher, command integration, example execution, or physical-device
verification has been completed by this investigation.

The JVM test harness executes the compiled greeting fixture with mocked gadget
functions and verifies startup text and a timer event. This is not an Android
runtime, UI implementation, or proof that the example runs on the R1.
