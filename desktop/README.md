# Klyd for Windows

A native, single-binary copy of [Klyd](../README.md) for Windows. No JVM, no
runtime installer: `klyd.exe` is a self-contained Qt-free native executable.

## Stack

| Concern | Choice |
| --- | --- |
| Language | Rust (2024 edition) |
| UI | `egui` / `eframe` with the OpenGL (`glow`) backend |
| Audio output | `rodio` / `cpal` (WASAPI on Windows) |
| Decoding | Symphonia (MP3, FLAC, OGG/Vorbis, WAV, M4A/AAC) |
| Tempo and pitch | Signalsmith Stretch (the same engine as Android, vendored under `app/src/main/cpp/stretch`) |
| Processing chain | stretcher → 8-band equalizer (-15…+15 dB) → look-ahead limiter |
| Tags and covers | `lofty` |
| Library, reactions, stats, lyrics cache | SQLite via `rusqlite` (bundled) |
| HTTP (lyrics, logs) | `ureq` with the Windows system TLS stack |

## Build

Cross-compile from Debian:

```sh
sudo apt install mingw-w64 g++-mingw-w64-x86-64-win32
rustup target add x86_64-pc-windows-gnu
./build-windows.sh
```

The result is `dist/klyd.exe`. Building on Windows itself works with
`cargo build --release --target x86_64-pc-windows-msvc`.

The small C++ shim in `src/stretch_shim.cpp` is cross-compiled by `cc` against
`x86_64-w64-mingw32-g++`. `build.rs` links the MinGW `libstdc++.a` statically,
so the executable stays a single file with no MinGW runtime DLLs.

## Installer

`dist/klyd.exe` is also packaged as a Windows installer with NSIS. NSIS runs
natively on Debian/Linux; Wine is not needed.

```sh
sudo apt install nsis
./build-windows.sh
./build-installer.sh 1.4.28
```

The installer defaults to `C:\Program Files\Klyd` and puts the music folder at
`C:\Program Files\Klyd\music`. Both paths can be changed in the interactive
installer. It offers desktop and Start Menu shortcuts and asks for explicit
consent before enabling anonymous weekly statistics. The answer is handed to
the app through `installer.ini` next to `klyd.exe`; the app consumes it once.

## Data

- Library database: `%LOCALAPPDATA%\Klyd\klyd.db`
- Extracted covers: `%LOCALAPPDATA%\Klyd\covers`
- Config: `%APPDATA%\Klyd\config.json`
- Default music root when installed: the folder selected in the installer
  (normally `C:\Program Files\Klyd\music`); otherwise `%USERPROFILE%\Music`

As on Android, top-level folders inside the music root are playlists.

