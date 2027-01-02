package haven.mobile.feature.identity

internal data class IdentityDetails(val address: String?, val status: String?)

/** The live connection belongs only to the active wallet, never to the other rows. */
internal fun identityDetails(label: String, address: String, active: Boolean, live: Boolean) =
    IdentityDetails(
        address = address.takeUnless { it == label },
        status = when {
            !active -> null
            live -> "Active · Connected"
            else -> "Active · Reconnect to sign"
        },
    )
