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
