package com.syna.app.ui.next.screens.qr

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.syna.app.ui.next.state.chat.ChatFixtures
import com.syna.app.ui.next.state.chat.QrActions
import com.syna.app.ui.next.state.chat.QrScannerStatus
import com.syna.app.ui.next.state.chat.QrViewerKind
import com.syna.app.ui.next.theme.SynaAccent
import com.syna.app.ui.next.theme.SynaAppearance
import com.syna.app.ui.next.theme.SynaTheme

@Preview(name = "QR identity · paper · 412", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun QrIdentityPreview() {
    SynaTheme(appearance = SynaAppearance.PURE_PAPER, accent = SynaAccent.AURORA) {
        QrViewerScreen(
            state = ChatFixtures.qrViewer(QrViewerKind.IDENTITY),
            actions = QrActions(),
        )
    }
}

@Preview(name = "QR group invite · 360", widthDp = 360, heightDp = 860, showBackground = true)
@Composable
private fun QrGroupInvitePreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.EMBER) {
        QrViewerScreen(
            state = ChatFixtures.qrViewer(QrViewerKind.GROUP_INVITE),
            actions = QrActions(),
        )
    }
}

@Preview(name = "QR scanner · 360", widthDp = 360, heightDp = 860, showBackground = true)
@Composable
private fun QrScannerPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.RAINBOW) {
        QrScannerScreen(
            state = ChatFixtures.qrScanner(QrScannerStatus.SCANNING),
            actions = QrActions(),
        )
    }
}

@Preview(name = "QR scanner error · 320 · 200%", widthDp = 320, heightDp = 900, fontScale = 2f, showBackground = true)
@Composable
private fun QrScannerErrorPreview() {
    SynaTheme(appearance = SynaAppearance.PURE_PAPER, accent = SynaAccent.MONO) {
        QrScannerScreen(
            state = ChatFixtures.qrScanner(QrScannerStatus.ERROR),
            actions = QrActions(),
        )
    }
}

@Preview(name = "QR scanner found · 360", widthDp = 360, heightDp = 860, showBackground = true)
@Composable
private fun QrScannerFoundPreview() {
    SynaTheme(appearance = SynaAppearance.DEEP_GREY, accent = SynaAccent.AURORA) {
        QrScannerScreen(
            state = ChatFixtures.qrScanner(QrScannerStatus.FOUND),
            actions = QrActions(),
        )
    }
}
