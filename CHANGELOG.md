# Changelog

All notable changes to EmuFleet. Versions follow [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added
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
