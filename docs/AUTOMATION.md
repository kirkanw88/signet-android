# Opt-in Android automation

Disabled by default. In Settings → Connection → Automation, enable Tasker control.
A random 256-bit capability is copied once to the sensitive clipboard. Only its
SHA-256 hash is retained in private application preferences. Disabling/revoking
invalidates the key immediately. Never include it in screenshots or logs.

Send an explicit broadcast to package `com.signet.client.external`, component
`com.signet.client.vpn.AutomationReceiver`, action
`com.signet.client.external.AUTOMATION`. String extras:

| Extra | Meaning |
| --- | --- |
| token | The capability obtained by the user |
| command | CONNECT, DISCONNECT, TOGGLE, SELECT or STATUS |
| serverId | Existing enabled profile ID; required only by SELECT |

An optional Android `ResultReceiver` extra `result` returns code 0 on acceptance,
1 on rejection, with result, phase, tunActive, proxyOnly, serverId and selectedServerId. Acceptance
does not mean the asynchronous VPN connection has completed; query STATUS.
To configure SELECT, choose a profile in the app and read selectedServerId via
STATUS; no connection is required to obtain that identifier.
Cross-package Android clients should parcel/unparcel their callback through
`ResultReceiver.CREATOR` before adding it to the Intent, so the receiving app
does not need to load a private ResultReceiver subclass from the caller's APK.
Unauthorized broadcasts receive no status or reply. Raw profiles, subscription
URLs, settings and proxy passwords are never accepted or exposed by this API.

VPN consent must already have been granted interactively. Background service
restrictions, Always-on and lockdown continue to apply. A command may return
CONSENT_REQUIRED, ANDROID_RESTRICTED, NO_SERVER, UNKNOWN_SERVER or UNAVAILABLE.
No foreground-service restriction is bypassed. For the Signet edition replace
the package/action prefix with `com.signet.client`; the component stays unchanged.

This is an explicit-Intent interface usable from Tasker's Send Intent action;
it is not a proprietary Tasker plug-in. Treat the key as permission to control
the connection. Partial/full settings reset also revokes automation permission.
