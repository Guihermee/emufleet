# Changelog

All notable changes to EmuFleet. Versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
- **EmuFleet Engine backend**: EmuFleet can now run its own emulator — QEMU plus an Android 9
  (x86_64) system image — so neither BlueStacks nor an Android SDK has to be installed. Point
  **Settings → Engine folder** at the engine download (or leave it empty for
  `%APPDATA%\EmuFleet\engine`). Every instance is a qcow2 overlay, so a new one costs kilobytes;
  start, stop, wipe, screen, touch/keyboard input, APK installs and the app list all work like the
  other backends. Each boot is provisioned over the guest's serial console (network, adbd, screen
  size and DPI, setup-wizard flags) and reported ready once Android finished booting.
- **Pluggable emulator backend**: pick the emulator EmuFleet drives in **Settings → Emulator
  backend**. The Android SDK emulator (default) keeps the full feature set; the new **BlueStacks 5**
  backend lists the instances of an installed BlueStacks, starts and stops them, and controls their
  screens, touch, keyboard, navigation buttons and APK installs from EmuFleet.
- **BlueStacks input over adb**: touch, drags, long presses, keys and typing are injected in the
  guest (`input tap/swipe/keyevent/text`) instead of being posted to the player window, so they work
  while the BlueStacks window stays behind EmuFleet and without touching the mouse cursor. EmuFleet
  switches on BlueStacks' `bst.enable_adb_access` (with a one-time backup of `bluestacks.conf`) the
  next time it starts an instance, and falls back to BlueStacks' `HD-Adb.exe` when no Android SDK is
  installed. **Open app** and the installed-app list now work on this backend too.
- **Device type** when creating or editing an instance: Phone, Large phone, Small tablet, Tablet
  (landscape) or Custom (width, height and DPI). Tablets get 4 GB of RAM by default and show a
  tablet icon on their card.
- **Android version** when creating an instance: every system image installed in the SDK is
  listed (e.g. "Android 14 (API 34) · Google Play · x86_64"), not only the ones an existing device
  uses. New images downloaded in Android Studio show up automatically.
- **Storage** option (8, 16, 32 or 64 GB). New instances get 16 GB by default instead of copying
  the template's size (Android Studio's 6 GB fills up after one big game). Existing instances can
  grow, which takes effect after "Wipe data and start"; the card shows the size.

## [1.0.0] - 2026-11-17

First release.

### Added
- **Fleet manager**: list, clone, edit and delete Android Virtual Devices; start and stop one
  instance or all of them, with a delay between starts; cold boot and wipe.
- **Built-in player**: each instance opens inside EmuFleet through the emulator's gRPC API, with a
  tool bar for back, home, recent apps, volume, power, screenshot, install APK and open app.
  Landscape apps are rotated automatically.
- **Input**: mouse as touch, keyboard typing, `Esc` as back, `Ctrl` + mouse wheel as two-finger
  pinch zoom.
- **Game controls**: map keys to taps and WASD / arrows / IJKL to a virtual joystick with a visual
  editor; one profile per app, loaded automatically.
- **Macros**: record taps, swipes, pinches, typing, buttons and game controls; replay 1×, 5×, 10×
  or forever, with pause and speed options, on one or all running instances.
- **Install APK / open app** on every running instance at once.
- Windows installers (`.msi` and `.exe`) that install per user, without administrator rights.

[1.0.0]: https://github.com/Guihermee/emufleet/releases/tag/v1.0.0
[Unreleased]: https://github.com/Guihermee/emufleet/compare/v1.0.0...HEAD
