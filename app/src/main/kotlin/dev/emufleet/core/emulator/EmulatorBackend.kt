package dev.emufleet.core.emulator

/** Where the instances EmuFleet manages come from. */
enum class EmulatorBackend(val label: String) {
    /** The Android Emulator that ships with the Android SDK (AVDs, gRPC control). */
    AVD("Android SDK emulator"),

    /** BlueStacks 5, controlled through its window and official install/launch commands. */
    BLUESTACKS("BlueStacks 5"),
}
