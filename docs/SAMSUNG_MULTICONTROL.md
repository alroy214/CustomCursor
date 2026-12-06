# Samsung Multi Control investigation

## Physical result, 2026-12-06

SM-X840, Android 17, API 37. After the approved single reinstall, version
1.1.9-stable-signing (versionCode 12) connected its accessibility service without
a reboot. Cursor preferences were restored byte-for-byte and the original list
of enabled accessibility services was preserved.

The actual cursor did **not** work. Samsung Virtual Mouse (device 13) delivered
ordinary window motion while accessibility reported source mask 8194 and received
zero motion events. This build does not fix startup or automatic recapture after
PC handoff. Emulator success must not be presented as Samsung compatibility.

The native-window safeguard now detects bypass even after earlier movement in
the same capture epoch. Two fresh native samples, with no intervening captured
mouse event, release capture and report failure. Stale registration-time events
and a single native sample are ignored. This replaces the unverified native-bypass
zero-mask retry. It only has evidence while the app's own window receives input;
it is not a global passive observer or an automatic recapture fix.

## Installed firmware, not just an older decompilation

Inspection of `/system/framework/services.jar` from the connected tablet shows:

* `MultiControlManagerService.setInputFilter` passes its filter to
  `WindowManagerInternal.setInputFilter`.
* `InputManagerService.setInputFilter` uninstalls the previous filter before
  installing the replacement. There is a single active filter slot.
* Samsung's setter enforces
  `com.sec.android.permission.USE_MULTI_CONTROL_MANAGER`, which this tablet
  declares as `signature|privileged`.

This confirms that filter replacement exists on this firmware. The public
`dumpsys input` output reports that a filter is enabled but does not identify its
owner, so the exact active owner at the failure is not directly proven.

## Public API and permission boundary

The public `AccessibilityService.onMotionEvent` API consumes registered sources
before normal delivery. It cannot pass a mouse event back to Samsung's handoff
logic. `setServiceInfo` changes the source mask but is not a public command to
reinstall a displaced filter. Gesture capability is static service metadata, and
the system can retain its injection feature even at source mask zero. Another
enabled gesture-capable service on this device also keeps that feature required;
removing only this app's gesture capability would not guarantee filter removal.

The framework has a passive `setObservedMotionEventSources` method, but it is a
hidden test API. On this tablet, its permission
`android.permission.ACCESSIBILITY_MOTION_EVENT_OBSERVING` is `signature`.
`MONITOR_INPUT` is `signature|recents`. Neither is an ADB-grantable development
permission. The public input-device listener observes device changes, not motion.

`Debug.dumpService` is public and `DUMP` can be granted through ADB, but this
tablet's input diagnostic output does not expose usable pointer coordinates.
Polling it is not a viable cursor backend. No diagnostic permission was granted.

No root, Shizuku, hidden-API workaround, global accessibility reset, or change to
another service was introduced. No supported public API solution meeting all
constraints was found. Resolving this fully requires a supported Samsung/system
integration or a change to the allowed architecture.

Sources:

* [Public mouse event API](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#onMotionEvent(android.view.MotionEvent))
* [Framework observer definition](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/accessibilityservice/AccessibilityServiceInfo.java)
* [Observer permission enforcement](https://android.googlesource.com/platform/frameworks/base/+/ff8b0d46a53a8317b68f534ace4e43ee5b1538b3%5E%21/)
* [Input diagnostics](https://developer.android.com/tools/dumpsys)

## Signing

`CUSTOMCURSOR_DEBUG_KEYSTORE_BASE64` stores the dedicated private key. The key
is never checked in or uploaded as a build artifact. CI passes an explicit
keystore path to Gradle and checks the generated APK against the public
`signing-certificate.sha256` pin. A missing key or mismatched certificate stops
publication. Both app and instrumentation use this same key.

The former workflow's default keystore location was insufficient: a successful
rerun produced a different certificate despite installing the secret. The
explicit Gradle signing configuration and final APK certificate check address
that observed failure.
