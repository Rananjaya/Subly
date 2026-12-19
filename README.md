<div align="center">

<img src="docs/img/icon.png" width="96" alt="Subly+ icon" />

# Subly+

**Auto-synced `.srt` subtitle overlay for Netflix on Android** — and extensible
to other video apps.

Pick a subtitle file, start the overlay, and your subtitles are drawn on top of
the video and locked to the player's real playback position — even after you
seek or scrub. Currently tuned for the Netflix app; the same approach works for
any Android player that exposes a seek bar (see [Compatibility](#compatibility)).

![License](https://img.shields.io/badge/License-MIT-2E7CF6)
![Platform](https://img.shields.io/badge/Platform-Android-3DDC84?logo=android&logoColor=white)
![minSdk](https://img.shields.io/badge/minSdk-28-14B8A6)
![Kotlin](https://img.shields.io/badge/Kotlin-100%25-7F52FF?logo=kotlin&logoColor=white)

</div>

> ⚠️ Not affiliated with, endorsed by, or connected to Netflix or any streaming
> service. "Netflix" is a trademark of its respective owner.

---

## Features

- 🎯 **Auto-sync** — subtitles lock to the player's real position; seeks snap instantly
- 🪟 **Draws over any app** — works even with `FLAG_SECURE` players (which black out screenshots but not overlays)
- ⏯️ **Knows pause from buffering** — confirmed pause, suspected buffering, hidden controls and episode changes are tracked separately
- 🎚️ **Fine control** — shift timing by ±0.1 / ±1 / ±10 s, long-press for manual play/pause; adjustable idle opacity and auto-hide delay
- 🩺 **Diagnostics** — a status dot on the bubble and a "Copy sync diagnostics" button (positions and states only)
- 🙈 **Context-aware** — the subtitle hides automatically when another app is in the foreground
- 🌗 **Clean dark UI** — near-black theme, English + Turkish
- 🔒 **Private by design** — no account, no ads, no analytics, no network; everything stays on your device

## How it works

Two Android capabilities make this possible (and they are Android-only — this
approach is not possible on iOS):

1. **Overlay window** — a foreground service draws the subtitle text and a small
   floating control in a `TYPE_APPLICATION_OVERLAY` window over other apps
   (`SYSTEM_ALERT_WINDOW` permission). The player uses `FLAG_SECURE`, which
   blocks screenshots but does **not** block an overlay drawn on top.

2. **Position via AccessibilityService** — while the player's controls are on
   screen, an `AccessibilityService` reads the playback position using four
   independent strategies and cross-checks them:
   the seek bar's `RangeInfo` (found by id, or as the widest horizontal slider
   with a plausible duration), its spoken state ("16 minutes 8 seconds of 24
   minutes 36 seconds") and the "time remaining" label. It also reads the
   play/pause button, the playback speed and a hash of the episode title.

3. **Sync engine** (`:core`, unit-tested) — a monotonic clock
   (`SystemClock.elapsedRealtime`) carries the position while the controls are
   hidden. It distinguishes confirmed pause (Netflix shows *Play*) from a merely
   stationary position (suspected buffering), keeps a paused clock paused when the
   controls hide, detects seeks, applies playback speed, needs at least two
   signals (title, duration, restart, end reached) to call an episode change, and
   suspends when the player leaves the screen, resyncing on its return. Whether
   media audio is playing (`AudioManager.isMusicActive`, no permission) is a
   supporting signal while the controls are hidden.

No DRM is touched and no video is captured — only the app's own text is drawn,
and only the public accessibility position is read.

## Compatibility

Subly+ currently targets the **Netflix** Android app (`com.netflix.mediaclient`),
which is what it's been built and tested against. Nothing about the technique is
Netflix-specific, though — it works for any Android video app that exposes its
playback position as a seek bar in the accessibility tree.

Adding another app is small and a great first contribution:

1. Add the app's package to `packageNames` in
   `app/src/main/res/xml/a11y_config.xml`.
2. Point the package check in `SubtitleSyncService` / `OverlayService` at it
   (or generalize it to a configurable list).
3. Confirm the player's seek-bar node reports a `RangeInfo` in milliseconds.

PRs that add well-tested support for other players are welcome.

## Modules

| Module  | What |
|---------|------|
| `:core` | Pure Kotlin/JVM, unit-tested: SRT parsing, charset detection (UTF-8 → Windows-1254 fallback), timeline lookup, the playback clock, player detection (`player/`) and the sync engine (`sync/`). Regression fixtures from real Netflix layouts live in `core/src/test/resources/`. |
| `:app`  | Android: the overlay foreground service, the floating control, the accessibility sync service, and the setup screen. |

## Build

Requires JDK 17+ (the Android Studio bundled JBR works well) and the Android SDK.

```bash
# point Gradle at a JDK 17+
export JAVA_HOME="/path/to/jdk-17"

# tell Gradle where your Android SDK is
echo "sdk.dir=/path/to/Android/sdk" > local.properties

# run the unit tests
./gradlew :core:test

# build + install a debug APK on a connected device
./gradlew :app:installDebug
```

- `minSdk 28`, `targetSdk 36`, `compileSdk 36` (AGP 8.9.1 / Gradle 8.11.1).
- Release build: `./gradlew :app:bundleRelease` (R8 enabled). Provide a keystore
  via the `RELEASE_STORE_FILE` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` /
  `RELEASE_KEY_PASSWORD` Gradle properties to sign it.

## Using it

1. Open the app, tap **Choose subtitle (.srt)** and pick a file.
2. Tap **Start overlay** — grant the "draw over other apps" permission if asked.
3. Enable the accessibility service when prompted (a disclosure explains why).
4. Play your video — the subtitles lock to the current position and follow along.

Tap the floating bubble to shift timing by ±0.1 / ±1 / ±10 s (remembered per
file) or close the overlay. Long-press it to start or pause the subtitles by hand
when auto-sync is unavailable; auto-sync takes over again as soon as it can read
the player. The dot shows the sync state: green synced, amber running on its own
clock (controls hidden or buffering), blue manual, red waiting for the player.

For verification builds, `-PsyncTrace=true` logs every accessibility sample to
logcat (tag `SublySync`); normal builds log state changes only.

## A note on the accessibility permission

Subly+ uses an `AccessibilityService` to read the player's playback position.
This is the only way to auto-sync on stock Android without broader permissions.
While the player is open it reads **only** its playback controls (position bar,
play/pause button, speed, episode title as a hash), never taps or types, and the
app has no internet permission, so nothing leaves the device. Netflix's
MediaSession would also expose the position, but reading it requires
Notification Access, which would let the app read every notification, so it is
deliberately not used.

Because this is not a disability-assistance use of the accessibility API, before
the service can be enabled the app shows a prominent in-app disclosure that
explains why and how the API is used and asks for explicit consent. Google Play
distribution requires review and may restrict accessibility-based tools;
sideloading works without any of that.

## License

[MIT](LICENSE) © CyberTKR
