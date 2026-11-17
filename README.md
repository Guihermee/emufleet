<div align="center">

# 📱📱📱 EmuFleet

**Run a fleet of Android emulators from one clean desktop app.**

Create, start, stop and control many Android Emulator instances at once,<br>
install APKs on all of them in one click and open apps everywhere at the same time.

![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin&logoColor=white)
![Compose Multiplatform](https://img.shields.io/badge/Compose%20Desktop-1.11-4285F4?logo=jetpackcompose&logoColor=white)
![Platform](https://img.shields.io/badge/platform-Windows-0078D6?logo=windows&logoColor=white)
![License](https://img.shields.io/badge/license-MIT-3DDC97)

[Português 🇧🇷](README.pt-BR.md)

</div>

---

## Why

Tools like BlueStacks or LDPlayer have a "multi-instance manager", but they are closed source and
ship their own modified Android. EmuFleet takes a different approach: it is a small, open source
**control panel on top of the official Android Emulator** that you already have if you installed
Android Studio.

- No bundled Android, no ads, no telemetry.
- Uses the hardware-accelerated emulator from Google (WHPX / AEHD on Windows).
- Everything it does is a plain `adb` or `emulator` command, so it is easy to read and extend.

## Features

| | |
|---|---|
| 🧬 **Clone instances** | Turn one virtual device into as many as you want. Each clone boots as a fresh device with its own data. |
| ▶️ **Start / stop all** | Launch the whole fleet with a configurable delay between instances so your CPU does not choke. |
| 📦 **Install APK everywhere** | Pick an `.apk` once and install it on every running instance in parallel. |
| 🚀 **Open apps everywhere** | Choose an installed app and open it on one or all instances. |
| 🖥️ **Headless + scrcpy** | Run emulators without windows and open any screen on demand with [scrcpy](https://github.com/Genymobile/scrcpy). |
| ⚙️ **Per-instance hardware** | Change RAM and CPU cores of each instance. |
| 🧹 **Cold boot / wipe** | Restart an instance from scratch or reset it to factory state. |
| 📜 **Live activity log** | See what is happening, plus raw emulator logs per instance. |

## Requirements

- **Windows 10/11** (the code also runs on macOS/Linux, but it is only tested on Windows)
- **JDK 21** to build
- **Android SDK** with the `Android Emulator` and `Android SDK Platform-Tools` packages
  (installed by [Android Studio](https://developer.android.com/studio))
- At least **one virtual device** created in Android Studio's *Device Manager*.
  An `x86_64` image with Google Play on Android 11+ is recommended: it can run most ARM-only games.
- Hardware virtualization enabled in the BIOS and **Windows Hypervisor Platform** turned on
- *(Optional)* [scrcpy](https://github.com/Genymobile/scrcpy) in the `PATH` for headless mode

## Getting started

```bash
git clone https://github.com/<your-user>/emufleet.git
cd emufleet
./gradlew run
```

EmuFleet finds the SDK automatically (`ANDROID_HOME`, `ANDROID_SDK_ROOT`, or
`%LOCALAPPDATA%\Android\Sdk`). If it does not, set the folder in **Settings**.

### Build an installer

```bash
./gradlew packageMsi      # or packageExe
```

The installer is written to `app/build/compose/binaries/main/`.

## How it works

```
┌──────────────────────── EmuFleet (Compose Desktop) ───────────────────────┐
│  UI  ──▶  FleetController  ──▶  AvdRepository   (~/.android/avd/*.ini)      │
│                    │                                                          │
│                    ├──▶  Emulator   emulator -avd X -port 5554 -gpu host      │
│                    ├──▶  Adb        devices · install · monkey · emu kill     │
│                    └──▶  Scrcpy     scrcpy -s emulator-5554                   │
└──────────────────────────────────────────────────────────────────────────────┘
```

1. **Instances are AVDs.** EmuFleet reads and writes AVD definitions directly. A clone is a new
   `config.ini` that points to the same system image, so it takes no extra disk space until it boots.
2. **Every instance gets its own port.** Emulators run on even console ports (5554, 5556, …), which
   gives each one a stable adb serial like `emulator-5556`.
3. **State comes from adb.** Every 2 seconds the controller runs `adb devices`, asks each emulator
   which AVD it is running (`adb emu avd name`) and checks `sys.boot_completed`.

More detail in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Project structure

```
app/src/main/kotlin/dev/emufleet/
├── Main.kt                    # window + app entry point
├── core/
│   ├── process/               # ProcessBuilder wrapper
│   ├── sdk/                   # AndroidSdk, Adb, Emulator, Scrcpy
│   ├── avd/                   # AVD files: read, clone, edit, delete
│   └── settings/              # persisted preferences
├── domain/                    # FleetController + state models
└── ui/                        # Compose screens, components, dialogs, theme
```

## Running tests

```bash
./gradlew test
```

## Tips for games

- Prefer **Host GPU** graphics (default) for the best frame rate.
- Each instance needs about **2–4 GB of RAM**. Use the start delay to avoid boot storms.
- Some games with anti-cheat detect emulators and may refuse to run or put you in
  emulator-only matchmaking. That is a decision of the game, not something EmuFleet changes.

## Troubleshooting

| Problem | Fix |
|---|---|
| Instance stays in **Booting** and the log says `authorizing` / `unauthorized` | The quick-boot snapshot has an old adb key. Stop it and use **⋮ → Cold boot**. |
| "Android SDK not found" | Set the SDK folder in **Settings** (usually `%LOCALAPPDATA%\Android\Sdk`). |
| Emulator closes right after starting | Open the logs folder (📁 in the Activity panel) and check `<instance>.log`. Often it is missing virtualization or not enough RAM. |
| Screen button is disabled | Install [scrcpy](https://github.com/Genymobile/scrcpy) or set its path in **Settings**. |

## Licensing notes

EmuFleet is licensed under the [MIT License](LICENSE).

It **does not include or redistribute** any part of the Android SDK, the Android Emulator or
Android system images. You install those yourself through Android Studio or `sdkmanager`, under
Google's own terms. Android is a trademark of Google LLC. This project is not affiliated with or
endorsed by Google.
