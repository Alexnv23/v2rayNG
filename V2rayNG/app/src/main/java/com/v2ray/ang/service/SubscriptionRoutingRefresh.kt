package com.v2ray.ang.service

import com.v2ray.ang.dto.entities.PerAppProxySettings

/** Package rules actually represented by an Android VPN interface. */
internal data class InterfaceAppRules(val allowlist: Boolean, val packages: Set<String>) {
    companion object {
        fun from(settings: PerAppProxySettings, self: String, installed: (String) -> Boolean): InterfaceAppRules {
            val packages = settings.vpnPackages(self).filterTo(mutableSetOf(), installed)
            // A builder with no accepted packages has neither an allowlist nor a denylist.
            return InterfaceAppRules(settings.useVpnAllowlist && packages.isNotEmpty(), packages)
        }
    }
}

internal object SubscriptionRoutingRefresh {
    /** A queued delete cannot disconnect a different session or a restored subscription. */
    fun shouldStopRemoved(removedGroup: String, runningGroup: String?, groupExists: () -> Boolean): Boolean =
        removedGroup.isNotBlank() && removedGroup == runningGroup && !groupExists()

    fun shouldReplace(
        running: Boolean,
        refreshedGroup: String,
        runningGroup: String?,
        selectedGroup: String?,
        applied: InterfaceAppRules?,
        desired: () -> InterfaceAppRules,
    ): Boolean = running && refreshedGroup.isNotBlank() &&
        refreshedGroup == runningGroup && refreshedGroup == selectedGroup &&
        applied != null && applied != desired()
}
