package com.syna.app.ui.next.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.runtime.Composable
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant

/**
 * Destructive account actions.
 *
 * Both dialogs explain the exact scope before they call the integration layer:
 * reset removes this device's state, sign out removes the account link. Neither
 * pretends to delete data from other devices or the relay.
 */
@Composable
fun ResetAppDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    GlassDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Reset local data?",
        body = "This removes messages, drafts, media, session keys and this device's " +
            "link to the server. Other devices are not affected. You will need the " +
            "recovery phrase or a new invitation to sign in again.",
        icon = Icons.Rounded.DeleteForever,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Reset this device",
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.Rounded.DeleteForever,
            )
        },
    )
}

@Composable
fun SignOutDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    GlassDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = "Sign out of Syna?",
        body = "This unlinks the active server from this device and removes its local " +
            "state. The identity and other servers stay on this device.",
        icon = Icons.AutoMirrored.Rounded.Logout,
        actions = {
            GlassButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = SynaButtonVariant.GHOST,
                size = SynaButtonSize.MEDIUM,
            )
            GlassButton(
                text = "Sign out",
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                variant = SynaButtonVariant.DANGER,
                size = SynaButtonSize.MEDIUM,
                leadingIcon = Icons.AutoMirrored.Rounded.Logout,
            )
        },
    )
}
