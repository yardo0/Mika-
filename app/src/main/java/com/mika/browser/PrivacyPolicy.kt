package com.mika.browser

import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoRuntimeSettings

/** Explicit privacy settings. No application analytics or crash-upload service. */
object PrivacyPolicy {
    fun runtimeSettings(): GeckoRuntimeSettings = GeckoRuntimeSettings.Builder()
        .remoteDebuggingEnabled(false)
        .consoleOutput(false)
        .enterpriseRootsEnabled(false)
        .globalPrivacyControlEnabled(true)
        .allowInsecureConnections(GeckoRuntimeSettings.HTTPS_ONLY)
        .extensionsWebAPIEnabled(false)
        .contentBlocking(ContentBlocking.Settings.Builder()
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .cookieBehaviorPrivateMode(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
            .strictSocialTrackingProtection(true)
            .cookiePurging(true)
            .queryParameterStrippingEnabled(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
            .build())
        .build()
}
