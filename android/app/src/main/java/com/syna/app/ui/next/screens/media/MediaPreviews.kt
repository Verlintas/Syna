package com.syna.app.ui.next.screens.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.syna.app.ui.next.state.chat.ChatFixtures
import com.syna.app.ui.next.state.chat.MediaViewerActions
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme

@Preview(name = "Media photo · 412", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun MediaPhotoPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        MediaViewerScreen(
            state = ChatFixtures.mediaViewer(initialIndex = 0),
            actions = MediaViewerActions(),
        )
    }
}

@Preview(name = "Media video · 360", widthDp = 360, heightDp = 860, showBackground = true)
@Composable
private fun MediaVideoPreview() {
    SynaTheme(appearance = SynaAppearance.NEBULA_ION, accent = SynaAccent.AURORA) {
        MediaViewerScreen(
            state = ChatFixtures.mediaViewer(initialIndex = 2),
            actions = MediaViewerActions(),
        )
    }
}

@Preview(name = "Media file · paper · 320 · 200%", widthDp = 320, heightDp = 900, fontScale = 2f, showBackground = true)
@Composable
private fun MediaFilePreview() {
    SynaTheme(appearance = SynaAppearance.PURE_PAPER, accent = SynaAccent.EMBER) {
        MediaViewerScreen(
            state = ChatFixtures.mediaViewer(initialIndex = 5),
            actions = MediaViewerActions(),
        )
    }
}

@Preview(name = "Media error · 360", widthDp = 360, heightDp = 800, showBackground = true)
@Composable
private fun MediaErrorPreview() {
    val state = ChatFixtures.mediaViewer(initialIndex = 4, failure = true)
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        MediaViewerScreen(state = state, actions = MediaViewerActions())
    }
}

@Preview(name = "Media gallery sheet · 360", widthDp = 360, heightDp = 900, showBackground = true)
@Composable
private fun MediaGalleryPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        MediaGallerySheet(
            visible = true,
            state = ChatFixtures.mediaGallery(),
            onDismiss = {},
            onSelect = {},
        )
    }
}
