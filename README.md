# Custom Cursor

A no-root accessibility cursor overlay for Android 14 and newer. Shizuku is not used.

## Use

1. Install the debug APK and enable Custom Cursor in Android accessibility settings.
2. Open the app, choose the shape and colors, then tap **Set Now**.
3. Move your mouse. **Stop cursor** restores ordinary mouse input.

## What this mode does

The accessibility service requests mouse MotionEvents and draws a non-touchable overlay at their screen coordinates. Android consumes these mouse events, so the app recreates primary clicks and drags as accessibility touch gestures. Wheel movement becomes a swipe. Secondary click becomes a long press.

This is a compatibility mode, not native mouse input forwarding. Apps may respond differently to simulated touch than to mouse events. Keyboard shortcuts and middle/extra mouse buttons are not emulated. The original Android cursor can remain visible above the overlay. The app does not claim to replace or hide the system pointer.

If a touch gesture is interrupted, cursor capture pauses and ordinary mouse input is restored. Tap **Set Now** to resume.

## Build and verification

The project uses Java 17, Android SDK 35 and Gradle 8.7. Build with `./gradlew assembleDebug`. The debug APK is `app/build/outputs/apk/debug/app-debug.apk`.

`AccessibilityStatusTest` checks enabled-service detection and status refresh. `MouseTrackingTest` checks visible overlay pixels, click, drag, wheel, long-press mapping and restoration of ordinary input using a hardware-emulated mouse. The mouse test needs the emulator-side event driver in `scripts/run_mouse_test.py`; it does not treat direct service callback invocation as proof of hardware event delivery.

Samsung One UI compatibility still requires verification on a Samsung device.

## USB mouse diagnostics

Version 1.1.1-diagnostics adds **Check USB mouse**. This temporarily pauses capture so the app can record the input source received by an ordinary foreground view. **Show test cursor** draws the saved cursor at screen center for three seconds independently of mouse input. The user can indicate whether it was visible and copy a report containing Android/device details, input device sources, system-acknowledged accessibility sources and separate event counts. Nothing is sent automatically.

This diagnostic update investigates the Samsung USB case where settings are saved and the service reports ready but no custom cursor appears. It does not claim to fix that device-specific failure.


## Multi-display preview (1.1.3)

Routes overlays and synthesized gestures to the display identified by each mouse event. If display attribution or overlay creation fails, capture is disabled instead of falling back to the tablet. An idle cursor is hidden after three seconds; this is not exact native stylus switching. The original system cursor remains visible. This preview needs physical Samsung DeX validation; the display resolver test is not an end-to-end multi-display test.


## Capture rearm and hotspot preview (1.1.4)

Avoids redundant AccessibilityServiceInfo updates from appearance changes and duplicate configuration notifications. Capture is released on stop and rearmed after a short delay; explicit Set Now can retry a registered but inactive source. This is an experimental mitigation for One UI's stop/start issue, not a verified fix. The original input path is still intercepting mouse events, so Samsung Multi Control handoff is not fixed. Cursor shapes use explicit hotspots: centered for circle/diamond/star, tip for arrow/hand, center for crosshair. No new input source or permission is requested.
