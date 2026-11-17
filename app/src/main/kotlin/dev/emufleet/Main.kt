package dev.emufleet

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.emufleet.domain.FleetController
import dev.emufleet.ui.App
import dev.emufleet.ui.theme.EmuFleetTheme

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "EmuFleet",
        state = rememberWindowState(size = DpSize(1240.dp, 820.dp)),
    ) {
        window.minimumSize = java.awt.Dimension(900, 600)
        val scope = rememberCoroutineScope()
        val controller = remember { FleetController(scope) }
        DisposableEffect(controller) {
            controller.initialize()
            onDispose { }
        }
        EmuFleetTheme {
            // Surface provides the default content color, so plain Text is readable on the dark theme.
            Surface(color = MaterialTheme.colorScheme.background) {
                App(controller)
            }
        }
    }
}
