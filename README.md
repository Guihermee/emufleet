<div align="center">

# 📱📱📱 EmuFleet

**Run a fleet of Android emulators from one clean desktop app.**

Create, start and play many Android Emulator instances from one window,<br>
record macros and replay them on every instance at the same time.

![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin&logoColor=white)
![Compose Multiplatform](https://img.shields.io/badge/Compose%20Desktop-1.11-4285F4?logo=jetpackcompose&logoColor=white)
![Platform](https://img.shields.io/badge/platform-Windows-0078D6?logo=windows&logoColor=white)
![License](https://img.shields.io/badge/license-MIT-3DDC97)
[![CI](https://github.com/Guihermee/emufleet/actions/workflows/ci.yml/badge.svg)](https://github.com/Guihermee/emufleet/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/Guihermee/emufleet?color=3DDC97)](https://github.com/Guihermee/emufleet/releases)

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
- Screens are shown inside EmuFleet through the emulator's own gRPC API, the same one Android
  Studio uses for its embedded emulator.

## Features

| | |
|---|---|
| 📱 **Built-in player** | Each instance opens inside EmuFleet with a BlueStacks-style tool bar: back, home, recent apps, volume, power, screenshot, install APK, open app. Mouse = touch, `Ctrl` + scroll = two-finger pinch zoom, keyboard = keyboard, `Esc` = back. Landscape games are rotated automatically. |
| ⏺️ **Macros** | Record taps, swipes, pinch zoom, typing and buttons, then replay them 1×, 5×, 10× or forever, with a pause between runs and 0.5×–4× speed. |
| 🎮 **Game controls (keyboard mapping)** | Map keys to taps on the screen and WASD/arrows to a virtual joystick. Drag the controls onto the game in a visual editor; each app gets its own profile, loaded automatically when it comes to the front. |
| 🔁 **Macros on every instance** | Play the same macro on all running instances at once. Macros scale to each screen's resolution. |
| 🧬 **Clone instances** | Turn one virtual device into as many as you want. Each clone boots as a fresh device with its own data. |
| 🤖 **Any Android version** | Pick the Android version of each new instance from the system images installed in your SDK. Download more in Android Studio → SDK Manager. |
| 📲 **Phone or tablet** | Pick the screen of each instance: phone, large phone, small tablet, tablet (landscape) or a custom size and DPI. |
| ▶️ **Start / stop all** | Launch the whole fleet with a configurable delay between instances so your CPU does not choke. |
| 📦 **Install APK everywhere** | Pick an `.apk` once and install it on every running instance in parallel. |
| 🚀 **Open apps everywhere** | Choose an installed app and open it on one or all instances. |
| 🧩 **Own engine** | Run the fleet on **EmuFleet Engine** — QEMU plus a bundled Android system — so no BlueStacks and no Android SDK is needed on the machine. Each instance is a thin disk on top of one shared system image. |
| ⚙️ **Per-instance hardware** | Change RAM, CPU cores and storage of each instance. |
| 🧹 **Cold boot / wipe** | Restart an instance from scratch or reset it to factory state. |
| 📜 **Live activity log** | See what is happening, plus raw emulator logs per instance. |

## Requirements

- **Windows 10/11** (the code also runs on macOS/Linux, but it is only tested on Windows)
- **JDK 21** to build
- One emulator backend:
  - **Android SDK** with the `Android Emulator` and `Android SDK Platform-Tools` packages
    (installed by [Android Studio](https://developer.android.com/studio)), and at least one virtual
    device created in Android Studio's *Device Manager*. An `x86_64` image with Google Play on
    Android 11+ is recommended: it can run most ARM-only games; **or**
  - **BlueStacks 5**, installed and signed in, with at least one instance created in its
    Multi-instance Manager (see [BlueStacks 5 backend](#bluestacks-5-backend)); **or**
  - the **EmuFleet Engine** folder (QEMU, kernel, Android 9 system image), pointed to in Settings —
    nothing else has to be installed (see [EmuFleet Engine backend](#emufleet-engine-backend)).
- Hardware virtualization enabled in the BIOS and **Windows Hypervisor Platform** turned on

## Install

1. Download `EmuFleet-<version>.msi` (or `.exe`) from the [Releases](https://github.com/Guihermee/emufleet/releases) page.
2. Run it. It installs for your user only (no administrator rights) and adds EmuFleet to the
   Start menu and the desktop.
3. To update, run the installer of the newer version: it replaces the old one and keeps your
   macros, game controls and settings (they live in `%APPDATA%\EmuFleet`).

The installer bundles its own Java runtime. You still need the Android SDK and a virtual device
(see the requirements above).

## Getting started (from source)

```bash
git clone https://github.com/Guihermee/emufleet.git
cd emufleet
./gradlew run
```

Or open the folder in IntelliJ IDEA / Android Studio and run `Main.kt` (`dev.emufleet.MainKt`).

EmuFleet finds the SDK automatically (`ANDROID_HOME`, `ANDROID_SDK_ROOT`, or
`%LOCALAPPDATA%\Android\Sdk`). If it does not, set the folder in **Settings**.

### Using it

1. Press **Start** on an instance. When it says *Running*, press **Open**.
2. Use the mouse as your finger. Hold `Ctrl` and scroll to pinch (zoom in games and maps).
   Type with the keyboard. `Esc` is Android's back button.
3. To create a macro, press **Record new macro** (or ⏺ in the tool bar), play normally, then press
   **Stop recording** and give it a name.
4. Choose how many times to repeat (∞ = until you stop), the pause between runs and the speed,
   then press ▶. Use **⋮ → Play on all running** to run it on every instance at once.
5. To play with the keyboard, open the game and press 🎮 in the tool bar (or **Set up game
   controls**). Add a **Tap** and drag it onto a button of the game, then press the key you want
   for it. Add a **Joystick** and drag it over the game's movement stick (WASD, arrows or IJKL;
   scroll over it to resize). Press **Save**. The chip at the top turns the controls on and off,
   so you can still type in chats.

### Build an installer

```bash
./gradlew packageMsi packageExe
```

The installers are written to `app/build/compose/binaries/main/msi` and `.../exe`
(`EmuFleet-<version>.msi` / `.exe`, about 110 MB each because they include the Java runtime).
To try the packaged app without installing it, run `./gradlew runDistributable`.

### Releasing a new version

1. Change `emufleet.version` in [`gradle.properties`](gradle.properties) (format `MAJOR.MINOR.PATCH`).
   It is the only place: the installers, the window title and the app's top bar all read it.
2. Add an entry to [`CHANGELOG.md`](CHANGELOG.md).
3. Build the installers, commit, tag (`git tag v1.1.0`) and attach the files to a GitHub release.

The app icon is generated by [`tools/make-icon.ps1`](tools/make-icon.ps1).

## BlueStacks 5 backend

EmuFleet can drive a **BlueStacks 5** installation you already have instead of the Android SDK
emulator. Choose **BlueStacks 5** in **Settings → Emulator backend**.

- Instances are read from `C:\ProgramData\BlueStacks_nxt\bluestacks.conf`; create them in
  BlueStacks' own Multi-instance Manager.
- **Start** and **Stop** use `HD-Player.exe --instance <name>`, the same command BlueStacks
  registers for its shortcuts.
- The screen is captured from the instance window (`PrintWindow`), so frames keep coming even while
  the window is behind EmuFleet.
- **Touch, keyboard and the Back/Home/Recents buttons** are injected through the instance's adb
  server (`input tap`, `input swipe`, `input keyevent`, `input text`). BlueStacks ships its own adb
  client, so an Android SDK is not required. If `bst.enable_adb_access` is off, EmuFleet turns it on
  in `bluestacks.conf` (keeping a `bluestacks.conf.emufleet-bak` copy) the next time it starts the
  instance — BlueStacks only honours the setting on start.
- **Install APK** uses BlueStacks' `--cmd installApk`, the command behind its `.apk` file
  association.

BlueStacks is closed source, so some features are limited:

| Limitation | Why |
|---|---|
| One finger at a time | Android's `input` injects a single pointer. Pinches and two-finger actions are approximated. |
| Gestures land on release | One gesture is one adb command (~250–450 ms), so a tap is sent when the finger lifts and a drag streams a segment every 400 ms. |
| No create / edit / delete / wipe | Those belong to BlueStacks' Multi-instance Manager. |
| **Power** button needs API 24+ | It is a `KEYCODE_POWER` over adb, which older images ignore. |
| The window must stay open | Frames come from the window; closing it stops the screen. |

EmuFleet does **not** bundle, modify or decompile BlueStacks. It only uses its command line, its
window and the adb access BlueStacks documents, and everything it reads stays on your machine.

## EmuFleet Engine backend

Choose **EmuFleet Engine** in **Settings → Emulator backend** to run EmuFleet's own emulator. The
engine is a QEMU build plus an Android 9 (x86_64) system image, kept in a folder of its own — set
**Engine folder** in Settings, or leave it empty to use `%APPDATA%\EmuFleet\engine`:

```
engine/
  qemu/qemu-system-x86_64.exe     QEMU (WHPX acceleration)
  qemu/qemu-img.exe
  boot/kernel                     kernel and initrd of the Android image
  boot/initrd.img
  disks/base.qcow2                the Android system every instance boots from
  disks/<id>.qcow2                one overlay per instance
  instances/<id>.properties       name, screen, RAM and cores of each instance
```

- **New instance** creates a qcow2 overlay on `base.qcow2`: it costs a few kilobytes and boots the
  same Android system, with its own `/data`. Delete or wipe an instance and only its overlay goes
  away.
- **Start** launches QEMU headless (no window of its own) and gives the instance two free host
  ports: one for its console and one forwarded to the guest's adb.
- The guest is provisioned on every boot through that console — the network (Android-x86 renames
  the NIC and never DHCPs it), `adbd`, screen size, DPI and the setup-wizard flags — and then
  reported ready once `sys.boot_completed` is 1 and adb answers.
- **Screens** come from the guest itself (`adb exec-out screencap`) at about 8 fps, and input goes
  through `adb shell input`, exactly like the BlueStacks backend. `adb.exe` is taken from the
  Android SDK when it exists, or from the engine folder.

| Limitation | Why |
|---|---|
| Android 9 (x86_64), no Google Play | The engine ships an AOSP-style image. APKs install normally with **Install APK**. |
| One finger at a time | Android's `input` injects a single pointer; multi-touch is approximated. |
| ~8 fps screen | Each frame is one adb round trip; a higher rate would take CPU from the apps. |
| Needs WHPX | QEMU uses Windows Hypervisor Platform, the same requirement as the other backends. |

## How it works

```
┌──────────────────────────── EmuFleet (Compose Desktop) ─────────────────────────────┐
│  Fleet screen ──┐                                                                      │
│  Player screen ─┴─▶ FleetController ─┬─▶ AvdRepository   ~/.android/avd/*.ini          │
│       │                              ├─▶ Emulator        emulator -avd X -port 5554    │
│       │                              │                   -no-window -grpc 11554 …      │
│       │                              └─▶ Adb             devices · install · rotation  │
│       └─▶ InstanceSession ──▶ EmulatorConnection (gRPC)                                │
│              │                  streamScreenshot ▸ frames · sendMouse / sendKey ◂ input │
│              └─▶ MacroRecorder ─▶ MacroController ─▶ MacroPlayer (one per instance)     │
└───────────────────────────────────────────────────────────────────────────────────────┘
```

1. **Instances are AVDs.** EmuFleet reads and writes AVD definitions directly. A clone is a new
   `config.ini` that points to the same system image, so it takes no extra disk space until it boots.
   (With the BlueStacks backend, instances come from `bluestacks.conf` and only steps 2–3 change:
   the emulator is `HD-Player.exe` and frames and input go through the window. With the engine
   backend, instances are qcow2 overlays, the emulator is QEMU, and frames and input go through
   adb. Macros, game controls and the rest of the UI are the same.)
2. **Every instance gets its own port.** Emulators run on even console ports (5554, 5556, …), which
   gives each one a stable adb serial like `emulator-5556`.
3. **Screens come from gRPC.** Emulators start with `-no-window -grpc <port> -grpc-use-token`.
   EmuFleet reads the port and token from the emulator's discovery file, streams the screen as raw
   RGBA frames and sends mouse and keyboard events back.
4. **Macros are plain text files** in `%APPDATA%\EmuFleet\macros`, with timestamps and device
   coordinates, so they are easy to read, share and edit.
5. **State comes from adb.** Every 2 seconds the controller runs `adb devices`, asks each emulator
   which AVD it is running (`adb emu avd name`) and checks `sys.boot_completed`.

More detail in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Project structure

```
app/src/main/kotlin/dev/emufleet/
├── Main.kt                    # window + app entry point
├── core/
│   ├── process/               # ProcessBuilder wrapper
│   ├── sdk/                   # AndroidSdk, Adb, Emulator
│   ├── grpc/                  # emulator discovery + gRPC client (screen, input)
│   ├── avd/                   # AVD files: read, clone, edit, delete
│   └── settings/              # persisted preferences
├── domain/
│   ├── FleetController.kt     # instances, lifecycle, connections
│   ├── session/               # live screen + input for one instance
│   ├── keymap/                # game controls: model, storage, key → finger engine
│   └── macro/                 # recorder, player, storage
└── ui/
    ├── player/                # embedded screen, tool bar, macro panel, controls editor
    └── ...                    # fleet screen, components, dialogs, theme
app/src/main/proto/            # emulator_controller.proto (Android Emulator gRPC API)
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
| "Cannot show this screen" | The emulator was started outside EmuFleet (for example by Android Studio), so EmuFleet has no access token. Stop it and start it from EmuFleet. |
| Player stays black or says "Lost connection" | Another program may be using the gRPC port. EmuFleet picks a free port from 11554 up; check the instance log. |
| Play Store says "Free up space to install" | The instance's storage is full (Android Studio creates devices with 6 GB). Use **⋮ → Edit** and pick 16 or 32 GB, then **Stop** and **⋮ → Wipe data and start**. Android only uses the new size after a wipe, which erases that instance (a cold boot is not enough). Or create a new instance: they get 16 GB by default. |
| A game closes right after opening (e.g. games with anti-cheat) | Some games detect the official emulator and refuse to run on it. EmuFleet cannot change that; check the emulator log in the Activity panel, or try another Android version. |
| Game controls do nothing | Click on the screen once so it has the keyboard focus, and check that the chip at the top says **ON**. Controls belong to the app that was in front when you saved them. |
| A macro taps in the wrong place | Macros store device coordinates. Make sure the app is in the same state and orientation as when you recorded it. |

## Licensing notes

EmuFleet is licensed under the [MIT License](LICENSE).

It **does not include or redistribute** any part of the Android SDK, the Android Emulator or
Android system images. The only file taken from the emulator is its public API definition,
`emulator_controller.proto` (Apache License 2.0, The Android Open Source Project). You install everything else yourself through Android Studio or `sdkmanager`, under
Google's own terms. Android is a trademark of Google LLC. This project is not affiliated with or
endorsed by Google.

The EmuFleet Engine is a separate download: QEMU is licensed under the GNU GPL v2 (its source is
published by the QEMU project), and the Android system image keeps the licenses of the
Android-x86 and AOSP projects it is built from. If you redistribute the engine folder, ship those
licenses and the corresponding source with it.
