# Custom Cursor

Custom mouse shapes, colors, size, opacity and hotspots without root or Shizuku.

## Samsung native pointer mode

On Samsung firmware exposing the app-whitelisted native pointer API, CustomCursor
changes the native default mouse icon. It does not capture mouse events or
recreate clicks, drags or scrolling. Multi Control keeps receiving normal input.
Accessibility permission is not needed for this mode.

1. Install the APK, open CustomCursor, choose your appearance, and tap **Set Now**.
2. Use the mouse normally across the tablet, DeX and PC.
3. **Stop cursor** restores the system default. **Set Now** applies it again.

The custom icon replaces the default arrow. Contextual text, link and resize
pointers chosen explicitly by other apps can still appear normally.

The native API was called successfully from an ordinary app UID on SM-X840,
Android 17 API 37. The user verified that the magenta native test cursor was
visible outside CustomCursor and crossed to the PC and back without rebooting.
See [the investigation](docs/SAMSUNG_MULTICONTROL.md) for the integration checks.
Other Samsung firmware versions require their own compatibility verification.

## Accessibility compatibility mode

Devices without the Samsung native API retain the Android 14+ accessibility
backend. It consumes mouse MotionEvents and draws an overlay. Clicks and drags
are recreated as touch gestures; wheel movement becomes a swipe, and secondary
click becomes a long press. This mode has different input behavior and does not
solve Samsung Multi Control filter replacement.

## Signing and builds

Use Java 17, Android SDK 35 and Gradle 8.7. The APK is
`app/build/outputs/apk/debug/app-debug.apk`.

CI requires `CUSTOMCURSOR_DEBUG_KEYSTORE_BASE64`, explicitly selects that private
keystore in Gradle, and verifies the resulting APK against
`signing-certificate.sha256`. No private key is committed or uploaded as an
artifact. Set `CUSTOMCURSOR_KEYSTORE_FILE` for local builds with the same key.

The emulator workflow tests real hardware-emulated mouse input on API 35 and 37.
Samsung native behavior is verified separately on the physical tablet.
Diagnostics and the handoff trace remain available; nothing is sent automatically.
