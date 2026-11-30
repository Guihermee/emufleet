# Architecture

EmuFleet is a single Gradle module (`app`) split into three layers. Dependencies only point down.

```
ui  ──▶  domain  ──▶  core
```

## `core`: talking to the outside world

No Compose, no app state. Each class wraps one external thing and can be tested on its own.

| Class | Responsibility |
|---|---|
| `ProcessRunner` | Runs a command and collects its output, or launches a long-running process with its output going to a log file. |
| `AndroidSdk` | Finds the SDK and the AVD home and exposes the paths of `adb` and `emulator`. |
| `Adb` | Typed wrappers for `devices`, `emu avd name`, `getprop sys.boot_completed`, `install`, `pm list packages`, `monkey`, `emu kill`. |
| `Emulator` | Builds the `emulator` command line from `LaunchOptions` and manages console ports. |
| `EmulatorDiscovery` | Reads the `avd/running/pid_*.ini` file each emulator writes, to find its gRPC port and token. |
| `EmulatorConnection` | gRPC client generated from `emulator_controller.proto`: screen stream, mouse, keyboard, screenshot. |
| `EmulatorTransport` | What the rest of the app needs from an emulator (screen, fingers, keys, text, screenshot). One implementation per backend. |
| `BlueStacksInstall` | Finds BlueStacks 5, reads its instances from `bluestacks.conf`, starts them and installs APKs with BlueStacks' own command line. |
| `BlueStacksWindow` / `BlueStacksTransport` | Captures the instance window with `PrintWindow` and posts mouse and keyboard messages to it — the BlueStacks implementation of `EmulatorTransport`. |
| `AvdRepository` | Lists, clones, edits and deletes AVDs by working on their `.ini` files. |
| `SettingsStore` | Saves `AppSettings` in `%APPDATA%\EmuFleet\settings.properties`. |

### Why edit AVD files directly?

`avdmanager` ships in the separate *command-line tools* package, which many Android Studio
installs do not have, and it is slow to start (it is a JVM app). An AVD is only two small text
files, so EmuFleet reads and writes them itself:

```
~/.android/avd/
├── Farm_1.ini            # pointer: path=…\Farm_1.avd, target=android-36
└── Farm_1.avd/
    └── config.ini        # hardware + system image (image.sysdir.1=…)
```

A clone copies `config.ini` and changes `AvdId`, the display name and the hardware values. The
data partition is created by the emulator on first boot.

When a different screen is chosen (`DevicePreset` or a custom `Screen`), the clone also gets new
`hw.lcd.width/height/density`, `hw.initialOrientation`, a generic `hw.device.name` (without the
template's device hash) and a resizable `skin` of exactly that size with no device frame. The
system image stays the same, so a tablet needs no extra download.

## `domain`: the fleet

`FleetController` is the only stateful class. It exposes one `StateFlow<FleetState>` and a set of
actions (`start`, `stop`, `startAll`, `installApk`, …).

### Tracking instances

Every 2 seconds `refresh()` rebuilds the instance list:

1. Read all AVDs from disk.
2. `adb devices` gives the live emulator serials.
3. For each new online serial, ask the console which AVD it runs (`adb emu avd name`), and
   cache the answer. Offline emulators are matched by the port EmuFleet gave them.
4. Check `sys.boot_completed` until the device is booted, then cache that too.
5. Compute a status for each AVD:

```
          start()                 seen by adb             boot completed
STOPPED ───────────▶ STARTING ───────────────▶ BOOTING ──────────────────▶ RUNNING
   ▲                     │                                                   │
   │   process exited    │                       stop()                      │
   └─────────────────────┘◀──────────────────── STOPPING ◀───────────────────┘
```

A `Mutex` guards the tracking maps, because `refresh()` runs on the polling loop while
`start()` / `stop()` come from the UI.

### Port allocation

The emulator console uses an even port and adb uses the next odd one. EmuFleet picks the first
free port in `5554..5682`, which allows up to 64 local instances (the emulator's own limit).

## Live control: gRPC

The Android Emulator exposes a gRPC API (`app/src/main/proto/emulator_controller.proto`, copied from
the SDK). Android Studio's embedded emulator uses it, and so does EmuFleet:

1. `Emulator` starts each instance with `-no-window -grpc <port> -grpc-use-token`. The port is the
   first free one from `consolePort + 6000` (11554, 11556…). The emulator's default, 8554, is
   avoided because RTSP servers use it too.
2. The emulator writes its gRPC port and a random token to its discovery file. `EmulatorDiscovery`
   finds the file by console port and `EmulatorConnection` sends the token as a `Bearer` header.
3. `InstanceSession` (one per open player) does three jobs:
   - collects `streamScreenshot` into a `StateFlow<Frame>`. Frames are RGBA, at most 720 px wide,
     and only sent when the screen changes;
   - polls `dumpsys window` once per second for the display rotation, so landscape apps can be
     shown upright;
   - forwards input through one `Channel`, so touches always reach the device in order.

### Multi-touch (pinch)

`Ctrl` + mouse wheel becomes a two-finger pinch. `Pinch` describes the gesture (center, start and
end distance between the fingers, duration) and `frames()` turns it into finger positions, kept
inside the screen. Each frame goes out as one `sendTouch` call with both fingers (ids 7 and 8,
`NEVER_EXPIRE`), and a last call with pressure 0 lifts them, even if playback is cancelled.
One wheel notch spreads the fingers from 1/5 to 1/2 of the screen width (or the reverse) in 150 ms.

### Coordinates and rotation

Frames always come in the device's natural (portrait) orientation. `ScreenGeometry` draws them
rotated by `-90° × rotation` and maps pointer positions back with the inverse rotation, so a
click lands on the same pixel the user sees. Input is always sent in natural device pixels.

## BlueStacks backend

`FleetController` picks the backend from `AppSettings.backend` and only polls the selected one. The
rest of the app is backend-agnostic: it talks to an `EmulatorTransport`, not to gRPC.

1. `BlueStacksInstall.locate()` finds `HD-Player.exe` (Program Files, `BLUESTACKS_HOME`) and reads
   `C:\ProgramData\BlueStacks_nxt\bluestacks.conf`. Each `bst.instance.<name>.*` group becomes a
   synthetic `Avd` (name, display name, frame size, DPI, RAM, cores, adb port), so cards, macros and
   game controls work unchanged.
2. An instance is **running** when an `HD-Player.exe` with `--instance <name>` exists and its window
   is visible; until the window shows up it is **starting**. Start and stop use
   `HD-Player.exe --instance <name>` and a plain process stop (BlueStacks saves its data on exit).
3. `BlueStacksWindow` finds the instance's windows: the top-level `Qt…QWindowIcon`, the
   `BlueStacksApp` child that draws the Android surface, and the Qt child that owns it. Frames come
   from `PrintWindow(PW_RENDERFULLCONTENT)` into a cached GDI bitmap, so capture works while the
   window is in the background; frames are stretched to the requested size and converted from BGRA
   to RGBA.
4. Input is injected inside the guest over adb, never through the window: posted mouse/keyboard
   messages are ignored by the Qt surface (it reads raw input), and real `SendInput` would move the
   user's cursor. `BlueStacksTransport` turns each gesture into one command — `input tap` for a
   press that ends quickly, `input swipe` with the measured duration otherwise (a swipe that ends
   where it started is a long press, since `input motionevent` only exists from Android 10), plus a
   live segment every 400 ms while the finger moves. Keys go as `input keyevent` and text as one
   quoted `input text` argument. Commands run on a queue of their own so a slow adb round trip never
   blocks the session channel.
5. `bst.enable_adb_access="1"` is required for that: with it off BlueStacks answers `getprop`,
   `dumpsys` and `screencap` but closes every other shell command. EmuFleet enables it (single
   backup `bluestacks.conf.emufleet-bak`) before starting an instance, because BlueStacks only reads
   it at start. `Adb` uses the Android SDK's client when it exists and BlueStacks' own
   `HD-Adb.exe` otherwise, and connects to `127.0.0.1:<adb_port>`.
6. APK install goes through `HD-Player.exe --instance <name> --cmd installApk --filepath <apk>`,
   the command BlueStacks registers for the `.apk` file type. The app in front and the app list come
   from adb (`dumpsys window`, `pm list packages -3`), with `dumpsys package` as the fallback for
   older builds.

Android's `input` injects a single pointer, so gestures are collapsed into one finger: the most
recently pressed finger drives the pointer. That rule, the gesture queue and the key map live in
`AdbInputTransport`, which both the BlueStacks and the engine transports extend — each backend only
supplies frames.

## EmuFleet Engine backend

`EmulatorBackend.ENGINE` runs EmuFleet's own emulator, so neither BlueStacks nor an Android SDK is
needed on the machine.

1. `EngineInstall` describes the engine folder (`%APPDATA%\EmuFleet\engine` unless Settings point
   elsewhere): `qemu/qemu-system-x86_64.exe`, `qemu/qemu-img.exe`, `boot/kernel`,
   `boot/initrd.img`, `disks/base.qcow2` and `instances/`. `problem()` names the first missing
   piece, which is what the "Engine is incomplete" message shows.
2. `EngineInstanceStore` keeps one `.properties` file per instance (name, screen, RAM, cores,
   storage). Every instance is a **qcow2 overlay** on `disks/base.qcow2`
   (`qemu-img create -f qcow2 -F qcow2 -b …`), so a new instance costs kilobytes and boots from the
   same Android system as the others.
3. `EngineLauncher.command()` builds the QEMU line: WHPX acceleration, 720×1280 defaults,
   `-display none`, the kernel and initrd with `root=/dev/ram0 SRC=/android-9.0-r2 … console=ttyS0`,
   QEMU's user-mode network forwarding a host port to `5555`, and the guest console exposed as a TCP
   socket on another host port.
4. There is no guest agent, so the serial console is the control channel: `EngineBootstrap` connects
   to it, waits for `sys.boot_completed`, then types the provisioning script —
   `service.adb.tcp.port`, the address on `wifi_eth` (Android-x86 renames the NIC and routes it
   through a fake wifi HAL that never DHCPs), `ip rule add pref 99 lookup main` (netd ignores the
   `main` table without a rule), `wm size`/`wm density`, the setup-wizard flags, and an adbd
   restart. Then it echoes a marker, so a script that never ran is reported instead of assumed.
5. `EngineTransport` extends `AdbInputTransport`: frames come from
   `adb exec-out screencap -p`, decoded with `ImageIO` and scaled to the player, paced at ~8 fps so
   the guest keeps its CPU for the apps it runs.
6. The QEMU process is the source of truth for status. A process left over from an earlier EmuFleet
   session holds the instance's disk, so it is stopped (and reported) instead of being adopted
   blindly; when the backend is switched away, every engine instance is shut down.

## Game controls (keyboard mapping)

```
key press ─▶ ScreenView ─▶ InstanceSession.gameKey ─▶ KeymapEngine ─▶ DisplayFinger frames
                                                               │
                         DisplayMapping (rotation) ◂───────────┘─▶ Finger (device px) ─▶ sendTouch
```

- **Model** (`domain/keymap`): a `Keymap` is a list of `GameControl`s for one app. `Tap` holds a
  finger while its key is down; `Dpad` is a virtual joystick driven by four keys.
- **Coordinates**: controls are stored normalized (0..1) in the screen *as the player sees it*, so
  a control placed on a landscape game stays on the same button at any resolution.
  `DisplayMapping` converts them to natural device pixels using the current rotation.
- **Engine**: `KeymapEngine` is pure. It tracks held keys, ignores keyboard auto-repeat and turns
  each change into multi-touch frames. Each control owns a finger id (10, 11, ...), so you can run
  and press buttons at the same time; the mouse is finger 0. A joystick first touches its center,
  then moves towards the held direction (diagonals are normalized, so speed is the same in every
  direction). Fingers are released when focus is lost, controls are turned off or the app changes.
- **Per-app profiles**: `InstanceSession` polls `dumpsys window displays` once per second, which
  gives both the rotation and the focused package. When the package changes, its keymap is
  loaded from `%APPDATA%\EmuFleet\keymaps\<package>.keymap`.
- **Editor**: `KeymapOverlay` draws the controls over the screen and, in edit mode, handles
  select / drag / resize / key assignment. `KeymapPanel` adds controls and edits the selected one.
  Changes are a draft until **Save**.
- **Macros** record the multi-touch frames produced by game controls (`FINGERS` lines), so a
  run recorded with WASD replays exactly.

## Macros

```
InstanceSession ──record──▶ MacroRecorder ──stop──▶ MacroController.save ──▶ MacroStore (*.macro)
                                                          │
                          play(macro, instances) ─────────┴─▶ MacroPlayer.play  (one coroutine per instance)
```

- **Recording**: every touch, key and typed text that goes through `InstanceSession` is also given to
  `MacroRecorder` with a timestamp. Moves are thinned to one per 16 ms. Idle time before the first
  input is cut.
- **Format**: one text file per macro. The header has the name and the device size it was recorded
  on; each line is `<ms> DOWN|MOVE|UP x y`, `<ms> KEY name`, `<ms> TEXT url-encoded` or
  `<ms> PINCH cx cy fromDistance toDistance durationMs` or `<ms> FINGERS id,x,y,pressed;...`.
- **Playback**: `MacroPlayer` waits the recorded delays (divided by the speed), scales coordinates to
  the target's resolution, repeats with a pause between runs and, if cancelled mid-swipe,
  releases the finger so nothing stays pressed.
- **Many instances**: `MacroController.play` starts one coroutine per instance, each with its own
  `MacroTarget`, so a slow emulator never delays the others.

## `ui`: Compose Desktop

- `App` switches between the fleet screen (top bar, instance grid, log panel) and the player.
- `player/PlayerScreen` shows one instance: `ScreenView` (screen + input), the tool bar and
  `MacroPanel`.
- `InstanceCard` is a stateless component. All of its callbacks are grouped in `InstanceActions`.
- `Dialogs.kt` holds the create/edit, open app, settings and confirmation dialogs.
- `Theme.kt` defines the palette and maps `InstanceStatus` / `LogLevel` to colors.

## Ideas for the future

- More control types: mouse-look (aim with the mouse), swipe, repeated tap ("turbo")
- Synchronized input: mirror live touches from one instance to the others
- Free-form multi-touch (for example, a second finger placed with right click)
- Audio streaming through `streamAudio`
- Download system images from the app (through `sdkmanager`)
- Group instances and start or stop by group
