# Walkman

A mobile music player prototype for Android.

## Unofficial disclosure — read this first

**This is an unofficial, fan-made personal prototype. It is not made by,
affiliated with, endorsed by, sponsored by, or approved by Sony Corporation
or any Sony group company.**

- **The name is a homage, not a claim of origin.** "Walkman" is a trademark
  belonging to Sony, used here only as a nostalgic codename for a personal
  music-player prototype, in reference to the classic generation of portable
  cassette players. Nothing in this project is intended to suggest that Sony
  made, sponsors, endorses, or is connected with this app or this repository,
  and the app is not presented as a Sony product or as a replacement or
  continuation of any Sony product line.
- **No confusion intended.** This is a non-commercial, personal,
  educational prototype shared for learning and portfolio purposes. It is
  not sold, does not carry advertising, and is not offered with any
  intention to pass it off as a Sony product or to trade on Sony's goodwill.
- **Artwork is original.** The launcher icon and in-app artwork (the
  amber "W" mark, vinyl-disc motif, and black-and-amber styling) were drawn
  specifically for this prototype. No Sony logo, product photograph, product
  packaging, or artwork copied from Sony is used anywhere in this repository
  or in the app. Any resemblance is limited to the general idea of a
  retro portable music player.
- **Other names belong to their owners.** YouTube, YouTube Music, and any
  other product or service names referenced in this project are trademarks
  of their respective owners. This project is likewise not affiliated with
  or endorsed by Google or YouTube.
- **If you represent a rights holder:** if you believe the name or artwork
  in this repository causes any issue, please open an issue or contact the
  maintainer. The project owner will promptly consider the concern and, if
  asked, rename the project, replace the artwork, and remove the disputed
  material — without requiring a formal notice. The disclosure above is
  made in good faith to make the unofficial status unmistakable, and the
  maintainer intends to act immediately on any legitimate concern rather
  than dispute it.

In short: an unofficial hobby prototype, made by a fan, with no connection
to Sony. If that status ever looks at all unclear, it is a bug — please
report it.

## Licensing

Walkman as a whole is licensed under **GPL-3.0-only**. See [LICENSE](LICENSE).

- Playback behavior and protocol logic are informed by
  [ytm-rs](https://github.com/grapedjuice/ytm-rs) (`Aeri`) by grapedjuice,
  which is GPL-3.0-only. See [NOTICE](NOTICE).

## Building

Open this folder in Android Studio and run or debug the `app`
configuration, or run `./gradlew :app:assembleDebug` with network access.
Some dependency versions are pinned to the local Gradle cache in
`app/build.gradle.kts`; loosen them once online builds are confirmed.

## Local emulator for UI verification

A headless AVD named `walkman_test` (Android 36, Google APIs, x86_64) is set
up for driving the UI without a physical device:

```powershell
$emu = "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe"
Start-Process $emu -ArgumentList '-avd','walkman_test','-no-window','-no-audio','-no-snapshot-save','-gpu','swiftshader_indirect'
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb -s emulator-5554 install -r app\build\outputs\apk\debug\app-debug.apk
& $adb -s emulator-5554 shell am start -n com.example.walkman/.MainActivity
```

The default AVD display is tiny (320x640); `adb -s emulator-5554 shell wm
size 1080x1920` and `wm density 420` give a phone-like canvas. Stop it with
`adb -s emulator-5554 emu kill`.
