package com.syna.app.ui.next.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.runtime.Composable
import com.syna.app.ui.next.controls.GlassButton
import com.syna.app.ui.next.controls.GlassDialog
import com.syna.app.ui.next.controls.GlassDialogTone
import com.syna.app.ui.next.controls.SynaButtonSize
import com.syna.app.ui.next.controls.SynaButtonVariant

/**
 * Destructive account actions.
 *
 * Both dialogs explain the exact scope before they call the integration layer:
 * reset deletes the identity from the active server and wipes local state, sign
 * out removes only the account link. Neither pretends to delete data from other
 * servers, and neither claims success before the repository reports it.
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
        title = "Reset this device?",
        body = "This will delete your identity from the active server and erase the local " +
            "Syna data on this device once the reset completes. It cannot be undone. " +
            "You will need a new invitation to create an identity again.",
        icon = Icons.Rounded.DeleteForever,
        tone = GlassDialogTone.DANGER,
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
        body = "This will unlink the active server from this device and remove its local " +
            "state once the sign-out completes. The identity and other servers stay on " +
            "this device.",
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
