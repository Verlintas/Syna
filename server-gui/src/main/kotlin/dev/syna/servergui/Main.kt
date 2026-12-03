package dev.syna.servergui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.syna.servergui.core.AppConfigStore
import dev.syna.servergui.core.ServerBinaryResolver
import dev.syna.servergui.core.ServerSupervisor
import dev.syna.servergui.ui.StringKey
import dev.syna.servergui.ui.SynaApp
import dev.syna.servergui.ui.SynaTheme
import dev.syna.servergui.ui.UiStrings
import java.awt.Dimension

fun main() {
    System.setProperty("apple.awt.application.name", "Syna Server")
    System.setProperty("apple.awt.application.appearance", "NSAppearanceNameDarkAqua")

    val configStore = AppConfigStore()
    val loaded = configStore.load()
    val resolver = ServerBinaryResolver()
    val supervisor = ServerSupervisor(resolver)
    val shutdownHook = Thread({ supervisor.shutdownNow() }, "syna-gui-shutdown")
    Runtime.getRuntime().addShutdownHook(shutdownHook)

    try {
        application {
            val windowState = rememberWindowState(
                width = 1_240.dp,
                height = 840.dp,
                position = WindowPosition(Alignment.Center),
            )
            var languagePreference by remember { mutableStateOf(loaded.config.language) }
            val strings = remember(languagePreference) {
                UiStrings.of(languagePreference.resolveLanguage())
            }
            Window(
                onCloseRequest = close@{
                    if (!supervisor.canClose()) return@close
                    supervisor.shutdownNow()
                    exitApplication()
                },
                title = strings[StringKey.APP_WINDOW_TITLE],
                icon = painterResource("syna_icon.png"),
                state = windowState,
            ) {
                LaunchedEffect(Unit) {
                    window.minimumSize = Dimension(1_020, 700)
                }
                SynaTheme {
                    SynaApp(
                        initialConfig = loaded.config,
                        configWarning = loaded.warning,
                        configStore = configStore,
                        resolver = resolver,
                        supervisor = supervisor,
                        onLanguagePreferenceChanged = { languagePreference = it },
                    )
                }
            }
        }
    } finally {
        supervisor.shutdownNow()
        runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
    }
}
