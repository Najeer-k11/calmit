# Calmit

A music player, audio visualiser and ringtone maker for Android, with a glass interface made for vivo and iQOO phones.

<p>
  <img src="docs/ring.jpg" width="19%" alt="Ring visualiser over a glowing horizon">
  <img src="docs/bars.jpg" width="19%" alt="Bars visualiser over folded silk">
  <img src="docs/wave.jpg" width="19%" alt="Wave visualiser drawn as northern lights">
  <img src="docs/songs.jpg" width="19%" alt="Song list with album covers">
  <img src="docs/cutter.jpg" width="19%" alt="Ringtone cutter with a waveform">
</p>

> [!IMPORTANT]
> **The real glass effect works only on vivo and iQOO phones with OriginOS 7.** It is drawn by the phone's own system, and other phones do not have it. Everywhere else, Calmit uses a frosted blur or a translucent panel instead. All other features work the same. The screenshots above show the frosted blur.

## Download

**[Download Calmit 0.1 (APK, 2 MB)](https://github.com/Najeer-k11/calmit/releases/download/v0.1/Calmit-0.1.apk)** for Android 10 and newer.

Open the file on your phone and allow installing from unknown sources if asked. This is a test build signed with a temporary key, so you will need to uninstall it before moving to a later version.

## Features

- **Player:** plays the music on your phone, with background playback, search and album covers.
- **Visualiser:** three styles, Ring, Bars and Wave. Each has its own moving background in the song's colours. It reads the audio Calmit is playing, so it never asks for the microphone.
- **Ringtone maker:** pick 1 to 60 seconds on the waveform, adjust by 0.1 s, preview, add a fade, and save as a ringtone, alarm or notification sound. Calmit can also set it for you.
- **Touch:** buttons squash and stretch under your finger. Hold or slide on the bottom bar and the highlight becomes a glass lens that follows you.
- **Private:** no account, no ads, no tracking, and no internet permission.

## Which glass will I get?

| Phone | Panels | Lens on the bottom bar |
| --- | --- | --- |
| vivo or iQOO with OriginOS 7, real-time blur on | Real system glass | Yes |
| Android 13 and newer | Frosted live blur | Yes |
| Android 12 | Frosted live blur | Simple highlight |
| Android 10 and 11 | Translucent panel | Simple highlight |

The moving backgrounds also need Android 13. Older phones show two soft glows.

The system glass uses `View` methods that vivo added and has not documented, so a future OriginOS update could change them. Every call is guarded: if one fails, Calmit falls back to its own blur.

## Build

You need JDK 17 or newer and the Android SDK with platform 37.

```sh
git clone https://github.com/Najeer-k11/calmit.git
cd calmit
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`. Android 10 (API 29) is the minimum.

To see a fallback on a phone that supports better glass, start a debug build with `BLUR` or `PLAIN`:

```sh
adb shell am start -n com.ndev.calmit/.MainActivity --es glass PLAIN
```

## How it is made

Kotlin and XML views, with [Media3](https://developer.android.com/media/media3) for playback. There are no UI libraries.

| File | What it does |
| --- | --- |
| `VivoGlass.kt` | Asks OriginOS 7 for its system glass |
| `GlassPanel.kt` | A panel that picks the best glass available |
| `FloatingBar.kt` | The bottom bar and its lens |
| `GlassSheet.kt` | The dialog that springs up and stretches |
| `LiquidTouch.kt` | Squash and stretch for any view |
| `Scenes.kt` | The three backgrounds, as AGSL shaders |
| `Spectrum.kt` | Turns the playing audio into frequency bands |
| `RingtoneMaker.kt` | Decodes, cuts, fades and saves a clip |

## Status

Version 0.1, an early build. It has been tested on an Android 16 emulator. Testing on OriginOS 7 phones and older Android versions is still to do.

Calmit is an independent project and is not affiliated with vivo or iQOO.

## License

[MIT](LICENSE)
