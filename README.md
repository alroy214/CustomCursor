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

## Optional automatic display sizing

The Samsung native setter supplies one bitmap globally. The tablet and DeX can
have different densities, so automatic sizing needs to know which display holds
the real mouse pointer. A one-time computer setup can grant read-only diagnostic
access:

```sh
adb shell pm grant com.customcursor.app android.permission.DUMP
```

After granting it, open the app and apply the pointer. The grant persists across
ordinary updates and reboots. It can be revoked with `pm revoke` using the same
package and permission. Root and Shizuku are not involved.

The app reads the input service's visible mouse-controller display ID through
Android's public `Debug.dumpService` API. It does not capture, inject or reposition
input, and it does not save or transmit raw diagnostic output. Unknown, hidden or
ambiguous pointer state retains the previous size. The system continues to draw
and move the cursor at its native rate; the app only updates the image when the
active display or its density changes. This diagnostic format is firmware
specific and has been checked on the SM-X840 Android 17 firmware.

### Smart Transition and external screen size

External screen size is adjustable from 1.0x to 2.0x in 0.1 increments, separately
from tablet size. The image, border and click hotspot are scaled together.
Smart Transition automatically prepares and caches native icons for every
connected display using its density and configured size. Configuration or
display changes rebuild the cache; normal crossings reuse existing PointerIcon
instances without rendering. Identical pixels and hotspots share an icon and
skip the native setter. No density or bitmap settings are required.

Native icon-change notifications wake the display reader immediately; timed
polling is a fallback. Normal crossings apply immediately. Reversals within
40 ms of the previous selection wait only for that short dwell to expire,
coalescing boundary jitter without delaying ordinary movement.

A brief old-size frame can still appear while crossing the exact boundary when
the two displays use different bitmap sizes. Samsung's accessible setter stores
one global custom image, so this is not claimed to be fully seamless. Independent
screen sizing remains available; Smart Transition requires no manual tradeoff.
