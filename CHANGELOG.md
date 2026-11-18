# Changelog

All notable changes to EmuFleet. Versions follow [Semantic Versioning](https://semver.org/).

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

[1.0.0]: https://github.com/<your-user>/emufleet/releases/tag/v1.0.0
