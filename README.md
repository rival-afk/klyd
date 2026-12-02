# klyd

A small, design-first Android music player. It reads the local audio library from
`/storage/emulated/0/Music` through `MediaStore` (no network, no upload) and lets you
change playback **speed** and **pitch** live.

Package id: `com.rivalafk.klyd` — the requested `com.rival-afk.klyd` is not a legal
Android application id (a hyphen is not allowed in a Java package segment).

## Design

- Linear-inspired dark UI: near-black surfaces, hairline borders, Inter, small tracked
  labels, one indigo accent (`#5E6AD2` / `#828CF6`).
- Library: header, search, segmented Songs / Albums / Artists tabs, mini player.
- Player: YouTube-Music-like layout — artwork fills the upper part of the screen,
  transport controls sit below it.
- Tempo & speed: drag the handle at the bottom upward (or tap it) to reveal a bottom
  sheet with **speed** (0.25×–2.5×), **pitch** (−12…+12 semitones), a pitch lock and
  reset. Changes are applied live via `MediaPlayer.setPlaybackParams()`.
- Cover art comes from embedded tags or sibling `cover.*` / `folder.*` files. When no
  artwork exists, a deterministic generated cover is used and its tint becomes the
  ambient gradient behind the player.

## Source

The decompiled reference app is `music.apk` (Music Speed Changer, `com.smp.musicspeed`).
Its library query uses `MediaStore.Audio.Media.EXTERNAL_CONTENT_URI` with
`is_music != 0 AND title != ''`; its folder browser starts at
`Environment.getExternalStoragePublicDirectory(DIRECTORY_MUSIC)`.
Icons used in this project were taken from that APK's resources (`apktool`), with
tints adapted to klyd's palette.

## Build

Built on a Debian host with Android SDK (platforms 35/36, build-tools 36) and Gradle 8.13:

```sh
ANDROID_HOME=/path/to/android-sdk gradle assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

Requires `READ_MEDIA_AUDIO` (Android 13+) or `READ_EXTERNAL_STORAGE` (older).
minSdk 26, targetSdk 36.
