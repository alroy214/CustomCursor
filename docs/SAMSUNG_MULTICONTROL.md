# Samsung Multi Control investigation

## The failure in 1.1.8 and 1.1.9

SM-X840, Android 17 API 37. Accessibility capture can work after a reboot.
After release, a PC round trip and reactivation, the service registers mouse
source mask 8194 but receives no motion. Ordinary windows still receive Samsung
Virtual Mouse events. Initial startup can fail the same way. The zero-mask reset
in 1.1.8 did not solve this, and the signing-only 1.1.9 also failed physically.

Inspection of this tablet's installed `/system/framework/services.jar` confirms
that MultiControlManagerService installs its own filter through
WindowManagerInternal.setInputFilter. InputManagerService uninstalls the previous
filter when replacing it. Public dumpsys reports that a filter is enabled but
does not identify its owner at the moment of failure.

The public accessibility motion API consumes mouse events before ordinary input
delivery, which also deprives Samsung handoff of input. Passive motion observing
is a hidden test API protected by a signature-only permission on this device;
MONITOR_INPUT is signature|recents. ADB cannot grant either to this app. No such
permission, root, Shizuku or global accessibility reset was used.

## Native pointer route in 1.2.0

The installed framework exposes
`PointerIcon.semSetDefaultPointerIcon(int, PointerIcon)` with hidden-API flag
`whitelist`, so ordinary apps can call the Samsung vendor API without bypassing
Android's hidden-API restrictions. Android's standard SDK stubs omit this vendor
extension, so the app discovers the public method at runtime.

The Samsung window implementation checks the configured native default icon
while resolving each window's mouse pointer. This lets CustomCursor supply the
bitmap and hotspot without tracking pointer coordinates or intercepting events.
Apps' explicit contextual pointers remain intact.

A physical probe called the setter with TOOL_TYPE_MOUSE from ordinary app UID
10510. No shell identity was adopted. The user confirmed a magenta circle outside
CustomCursor and successful PC handoff, without a reboot. The probe restored the
native default afterward. This is physical evidence for the native route, not an
inference from emulator capture tests.

The integrated backend:

* Renders the existing six shapes, colors, border, opacity and hotspots as a native icon.
* Uses the foreground service to apply saved configuration and restore it after restart.
* Restores the system default on Stop, then reapplies through Set Now.
* Keeps accessibility mouse sources at zero on supported Samsung firmware.
* Does not inject gestures, monitor global input or require accessibility permission.
* Retains the old compatibility backend only on devices lacking the vendor API.

Availability and semantics on other Samsung firmware versions remain unverified.
The API is an OEM extension, not a portable Android SDK guarantee.

## Signing

A dedicated private key is stored in CUSTOMCURSOR_DEBUG_KEYSTORE_BASE64. CI passes
an explicit keystore path to Gradle and checks the actual APK certificate against
the public signing-certificate.sha256 pin. Missing or mismatched keys stop the
build. Both app and test APKs use the same key.

Two independently compiled 1.1.9 APKs had the pinned certificate. A normal
`adb install -r` update on the tablet succeeded after the one approved reinstall,
retaining preferences byte-for-byte and preserving the accessibility service list.
The former default-path workflow had still produced a different certificate;
explicit signing configuration and final certificate verification address that.

## References

* [Public motion API](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#onMotionEvent(android.view.MotionEvent))
* [Android pointer icons](https://developer.android.com/reference/android/view/PointerIcon)
* [Observer permission enforcement](https://android.googlesource.com/platform/frameworks/base/+/ff8b0d46a53a8317b68f534ace4e43ee5b1538b3%5E%21/)

## Automatic size matching, 1.2.2

The tablet reports 320 dpi and the current DeX display reports 160 dpi. Sending
the same pixel bitmap to both makes DeX's logical cursor too large. A passive
accessibility-hover experiment was not reliable and was removed.

A 45-second read-only input-diagnostic recording contained 120 snapshots. It
followed the actual visible mouse controller between display 0 and display 7,
including empty desktop space and the hidden-pointer state while on the PC.
The integrated reader uses public Debug.dumpService with the DUMP development
permission, granted once only after user approval. Raw dumps remain in memory
and are discarded after extracting a single unambiguous visible mouse display.
The permission is not needed for basic native pointer customization.

Native images are rendered with that display's context and density. Hidden,
unknown and ambiguous controller states do not guess a new display. Polling does
not drive cursor movement or clicks. The old hover-based selection is absent.
The app also resumes saved native configuration when reopened after its service
has stopped.

## Smart Transition, 1.2.3

Audit before this change: immediate icon notifications, a last-configuration
check and equal-effective-scale setter suppression already existed. Per-display
PointerIcon caching and reversal hysteresis did not; crossings still rendered.

The app now prepares all connected displays on configuration/topology/density
changes. Each cache entry retains its bitmap, hotspot and native PointerIcon.
Pixel-identical images with equal hotspots share the same entry, including
across configuration changes. The applied entry is compared by identity before
calling Samsung. Old entries are released without recycling bitmaps still held
by the native icon. New duplicate temporary bitmaps are recycled immediately.

The first ordinary crossing is immediate. Only a reversal within a 40 ms dwell
is deferred; pending reversals are rechecked every 10 ms, subject to diagnostic
read time. Returning to the applied display or an unknown/PC state discards the
pending reversal. This limits churn rather than adding a delay to every crossing.
Display listeners rebuild caches when a display is connected or reconfigured.

## Remaining boundary limitation

The user confirmed that sizing and handoff work, but a fast crossing can still
show a short size-change flicker when the pointer spans both screens. The native
icon listener measured about 8-27 ms between selection of the new display image
and the actual icon update. Immediate notifications reduce waiting but do not
provide an atomic per-display custom-image cache through the accessible Samsung
setter. The app must not claim to eliminate this entirely.

The requested external-screen multiplier is 1.0x-2.0x in 0.1 increments. Tablet
size stays unchanged. Unknown states and PC handoff keep the last valid size.
Caching removes app-side rendering from crossings; it does not preload both
images into Samsung's single global native slot or guarantee zero flicker.

The API 35 emulator preflight failure in run 47597179964 was a Nexus Launcher ANR
covering the application's input window, before capture began. The CI setup now
stops that launcher before instrumentation. Capture and rendering assertions are
unchanged; both API 37 variants passed that run.
