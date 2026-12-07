package dev.mobwriter.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.mobwriter.shared.AppName
import dev.mobwriter.shared.MobWriterShell

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = AppName,
        state = rememberWindowState(width = 960.dp, height = 720.dp),
    ) {
        MobWriterShell()
    }
}
