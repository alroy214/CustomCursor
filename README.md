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
