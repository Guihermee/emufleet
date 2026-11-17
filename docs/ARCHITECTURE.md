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
| `Scrcpy` | Optional. Opens a scrcpy window for one serial. |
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

## `ui`: Compose Desktop

- `App` collects the state, renders the top bar, the instance grid and the log panel, and owns
  the single "which dialog is open" state (`DialogState`).
- `InstanceCard` is a stateless component. All of its callbacks are grouped in `InstanceActions`.
- `Dialogs.kt` holds the create/edit, open app, settings and confirmation dialogs.
- `Theme.kt` defines the palette and maps `InstanceStatus` / `LogLevel` to colors.

## Ideas for the future

- Key mapping overlay (keyboard → touch) on top of scrcpy
- Macros: record and replay `adb shell input` sequences on all instances
- Synchronized input: mirror touches from one instance to the others
- Download system images from the app (through `sdkmanager`)
- Group instances and start or stop by group
