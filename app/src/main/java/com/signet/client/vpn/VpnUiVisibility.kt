package com.signet.client.vpn

/** Process-local only until a complete VPN IPC migration is implemented. */
internal object VpnUiVisibility {
    @Volatile var visible=false
}
