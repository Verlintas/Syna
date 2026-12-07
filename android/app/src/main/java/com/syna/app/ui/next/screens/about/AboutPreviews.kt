package com.syna.app.ui.next.screens.about

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.syna.app.ui.next.state.chat.AboutActions
import com.syna.app.ui.next.state.chat.ChatFixtures
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme

@Preview(name = "About · deep grey · 412", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun AboutPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        AboutScreen(state = ChatFixtures.about(), actions = AboutActions())
    }
}

@Preview(name = "About · paper · 320 · 200%", widthDp = 320, heightDp = 1_100, fontScale = 2f, showBackground = true)
@Composable
private fun AboutLargePreview() {
    SynaTheme(appearance = SynaAppearance.PURE_PAPER, accent = SynaAccent.EMBER) {
        AboutScreen(state = ChatFixtures.about(), actions = AboutActions())
    }
}
