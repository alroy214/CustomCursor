# Capture lifecycle emulator verification

Verified locally on 5 December 2026. The Samsung capture-once-until-reboot problem was not reproduced. This change adds diagnostics and CI setup corrections, not a proven Samsung recapture fix.

| Test | Result |
| --- | --- |
| Original production baseline, API 37 | 10/10 capture/release cycles; 22.996 seconds |
| Strengthened lifecycle instrumentation, API 35 | 10/10; 18.855 seconds |
| Strengthened lifecycle instrumentation, API 37 | 10/10; 20.510 seconds |
| Final diagnostic APK button, API 37 | 10/10 plus cancellation and leaving-screen release; 94.764 seconds |
| Independent service watchdog, API 37 | Release after 70 seconds without activity cleanup; instrumentation 75.046 seconds |

All runs used an accelerated local emulator with QEMU Virtio Mouse and emulator gRPC sendMouse, not injected Android MotionEvent objects. Each lifecycle instrumentation cycle verified fresh service input, a visible magenta overlay by screenshot, source release, native window hover delivery, and no further service input while released. Cycles 2 through 10 recaptured without restarting the service or emulator. Strengthened checks assert the hardware device name, reject skipped instrumentation, and require all 20 capture/release phases.

Capture source: requested and reported 8194 (0x2002). Released source: requested and reported 0. Service event flags were 0x0. Native API 35 hover events sometimes had flags 0x800. Device IDs were 2 on API 35 and 4 on API 37. Per-cycle service deltas and cumulative native hover callbacks are recorded in capture-cycle-results.csv.

The original Actions run failed before usable instrumentation results: API 37 requested the unavailable platforms;android-37 package, and API 35 had no explicit gRPC endpoint. The workflow now compiles against platform API 35, selects system-image API 35 or 37.0 separately, and explicitly opens gRPC. Local success does not establish corrected CI success; check this branch's Actions results separately.

## Tablet check

Diagnostic version: 1.1.4-lifecycle-diagnostics (versionCode 7).

Open Check USB mouse, press Test Capture Lifecycle, and keep moving the physical mouse inside the window for about 45 seconds. Copy diagnostic report afterward. Ten manual toggles are unnecessary. Missing movement is reported as NO INPUT / FAIL.

Capture stops on completion, cancellation, leaving the screen, the screen deadline, or the independent service deadline. Final source release confirmation is recorded. No root, Shizuku, or touch-intercepting overlay is used. Hotspot geometry, display routing, and the normal capture algorithm remain unchanged. Edge handoff is deferred.

The local diagnostic APK's debug signature was verified. Signing continuity with the tablet's installed APK is unknown. Samsung SM-X840, DeX, and Multi Control have not been tested. Passing Google emulators does not prove that One UI is responsible.

Baseline: e08f5225e890886a30cbc96ae407f66c01c47f92, with production behavior from v1.1.4 commit 319796de7fb7247a8b90874979df61b02ecb0b8a.
