# Colors

System-wide HDR, contrast, saturation, brightness and sharpness for Android phones, TVs, boxes and
projectors. One APK, Kotlin, Material 3 Expressive, Android 7 and up. The live filter needs
Android 9 or newer.

## How it gets on the screen

Android has no public API for changing the colours of other apps, so there are three methods and
**Automatic** picks the lightest one that can show your settings.

| Method | Effects | Needs | Cost |
| --- | --- | --- | --- |
| Live filter | all five | overlay and screen capture permission | CPU (default) or one GPU shader pass |
| Root colour matrix | contrast, saturation, brightness, approximate HDR | root | close to nothing |
| Light overlay | dimming, softer contrast | overlay permission | close to nothing |

**Live filter.** The screen is mirrored with `MediaProjection`, filtered on the GPU (OpenGL ES 2) or
the CPU (multi-threaded SIMD C++, the default), and drawn back on a touch-transparent overlay. The overlay carries
SurfaceFlinger's "skip screenshot" flag, otherwise it would film itself in a loop. That flag has no
public API. A short self-test on every start checks that it works before anything is filtered.

By default the overlay is not a copy of the picture but a *correction layer*: the most transparent
layer that, blended over the original, gives the filtered result (`filter.cpp`). With moderate
settings about three quarters of the original stays visible. So a 480p filter does not turn a 4K
film into 480p, and the film keeps its own frame rate even if the filter drops a frame. The price is
that strong effects can trail a fast-moving edge by a frame or two; "Redraw everything" avoids that.

**Root colour matrix.** SurfaceFlinger transaction 1015. It requires `HARDWARE_TEST`, which the
shell user does not hold, so adb and Shizuku cannot use it.

**HDR** lifts shadows, tames highlights and adds local contrast and colour. It does not turn an SDR
panel into an HDR one. On Android 14+ with an HDR screen there is also an experimental option that
shows highlights brighter than normal white.

## Setup

1. Install the APK and open it. TVs and projectors get the remote-friendly layout; switch by hand
   under Setup > Interface.
2. Phone: turn on the accessibility service under Setup. If the switch is greyed out, open App
   info, tap the three dots and choose "Allow restricted settings".
   TV or projector: "Display over other apps" is enough.
3. Turn the filter on and accept screen capture.

If the device hides those settings, grant them from a computer. The same commands are in the app:

```sh
adb shell appops set app.colors.tuner SYSTEM_ALERT_WINDOW allow
adb shell appops set app.colors.tuner PROJECT_MEDIA allow
adb shell appops set app.colors.tuner GET_USAGE_STATS allow
```

`PROJECT_MEDIA` also skips the capture dialog and, on Android 15+, keeps the filter running through
the lock screen. Without it Android ends screen capture whenever the phone locks.

## Limits

- Protected video (Netflix and similar) cannot be captured. It is shown unfiltered, not black.
- The live filter adds a little latency. Turn it off per app for fast games.
- HDR video is captured as SDR, so the correction is only approximate there. For accurate HDR10 or
  Dolby Vision, turn the filter off for that player.
- Android composes the captured copy on the GPU, even when the filter itself runs on the CPU.
- From Android 12L on, a box that reports its HDMI screen as "external" hides the overlay from the
  screen as well. The app then uses single-app capture (Android 14+).

## Slow devices

- Auto resolution is 480p on the CPU with about 2 GB of memory or less, otherwise 540p.
- Unchanged rows are skipped: letterbox bars, paused films and still menus cost next to nothing.
- At most half the CPU cores are used, below the priority of audio and video decoding.
- If it still stutters: lower Engine > Filter resolution, set the frame rate limit to 24 or 30, or try
  the other processor.

## Build

```sh
./gradlew :app:assembleRelease          # APK
./gradlew :app:testDebugUnitTest        # logic
./gradlew :app:connectedDebugAndroidTest # GPU and CPU filters must agree
```

Needs JDK 17+, SDK 37.2, NDK 28.2 and CMake 3.31.6. Release signing is read from an untracked
`keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`); without it the
debug key is used.
