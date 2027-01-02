package haven.mobile.feature.onboarding

/** A device identity remains available even in builds without a wallet connector. */
internal data class WelcomeChoices(val showWallet: Boolean, val enabled: Boolean)

internal fun welcomeChoices(walletConfigured: Boolean, connecting: Boolean, connected: Boolean): WelcomeChoices? =
    if (connected) null else WelcomeChoices(showWallet = walletConfigured, enabled = !connecting)
