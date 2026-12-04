package com.syna.app.ui

/**
 * Pure UI state for the change-address dialog, kept outside Compose so the
 * disabled-apply and state-description rules can be tested without a device.
 */
internal data class ServerAddressDialogUiState(
    val canApply: Boolean,
    val statusText: String,
    val applyStateDescription: String,
)

internal fun serverAddressDialogUiState(
    hasPreview: Boolean,
    tlsChanged: Boolean,
    acceptTlsChange: Boolean,
    busy: Boolean,
    currentServerIsHttp: Boolean,
): ServerAddressDialogUiState {
    val canApply = hasPreview &&
        !busy &&
        !currentServerIsHttp &&
        (!tlsChanged || acceptTlsChange)
    val statusText = when {
        currentServerIsHttp ->
            "This server uses plain HTTP. Its address cannot be changed in place."
        busy -> "Checking the address…"
        !hasPreview -> "Check the address to continue."
        tlsChanged && !acceptTlsChange ->
            "Confirm the certificate change to continue."
        else -> "Address checked. Ready to save."
    }
    val applyStateDescription = when {
        canApply -> "Ready to use the checked address."
        currentServerIsHttp ->
            "Unavailable while the server uses plain HTTP."
        busy -> "Checking the address. Wait before saving."
        !hasPreview -> "Unavailable until the address is checked."
        else -> "Unavailable until the certificate change is confirmed."
    }
    return ServerAddressDialogUiState(
        canApply = canApply,
        statusText = statusText,
        applyStateDescription = applyStateDescription,
    )
}
