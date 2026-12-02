package com.v2ray.ang.dto.entities

import com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
import com.v2ray.ang.enums.EConfigType

data class PerAppProxySettings(
    val enabled: Boolean = false,
    val bypass: Boolean = false,
    val packages: Set<String> = emptySet(),
) {
    val useVpnAllowlist: Boolean
        get() = enabled && !bypass && packages.isNotEmpty()

    fun vpnPackages(self: String): Set<String> = when {
        !enabled || packages.isEmpty() -> setOf(self)
        bypass -> packages + self
        else -> packages - self
    }

    companion object {
        fun fromLegacy(enabled: Boolean?, bypass: Boolean?, packages: Set<String>?): PerAppProxySettings? {
            if (enabled == null && bypass == null && packages == null) return null
            return PerAppProxySettings(enabled ?: false, bypass ?: false, packages.orEmpty())
        }

        fun resolve(
            manual: PerAppProxySettings?,
            selectedProfile: () -> ProfileItem?,
            subscriptionPackages: (String) -> Set<String>,
        ): PerAppProxySettings {
            if (manual != null) return manual
            val profile = selectedProfile() ?: return PerAppProxySettings()
            val group = profile.subscriptionId
            if (profile.configType == EConfigType.OLCRTC || group.isBlank() || group == DEFAULT_SUBSCRIPTION_ID) {
                return PerAppProxySettings()
            }
            val packages = subscriptionPackages(group)
            if (packages.isEmpty()) return PerAppProxySettings()
            return PerAppProxySettings(enabled = true, bypass = true, packages = packages)
        }
    }
}
