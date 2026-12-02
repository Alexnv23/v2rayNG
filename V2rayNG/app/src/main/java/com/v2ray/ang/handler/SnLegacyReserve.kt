package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Eligibility for retiring a dedicated subscription created by the old Android installer. */
internal object SnLegacyReserve {
    private val installerNames = setOf("SuperNet-Reserve", "SuperNet-Reserve-75958")
    private val personalKey = Regex("[a-fA-F0-9]{64}")

    fun matchesSubscription(primary: String, legacy: SubscriptionItem): Boolean {
        if (legacy.remarks !in installerNames || !legacy.enabled ||
            legacy.updateInterval != 1440L || legacy.allowInsecureUrl || legacy.subscriptionUrlRevision != 0L ||
            !legacy.userAgent.isNullOrBlank() || !legacy.requestHeaders.isNullOrBlank() ||
            !legacy.filter.isNullOrBlank() || !legacy.prevProfile.isNullOrBlank() || !legacy.nextProfile.isNullOrBlank() ||
            legacy.subscriptionBypassPackages != null || legacy.subscriptionBypassSourceHash != null
        ) return false

        val main = primary.toHttpUrlOrNull() ?: return false
        val split = legacy.url.toHttpUrlOrNull() ?: return false
        if (main.encodedQuery != null || split.encodedQuery != "sn_android_reserve=1" ||
            split.fragment != legacy.remarks
        ) return false
        return SnSubscriptionBypass.isTrustedHop(main, split.newBuilder().query(null).build())
    }

    fun matchesProfile(legacy: ProfileItem, current: ProfileItem): Boolean {
        if (current.configType != EConfigType.OLCRTC || !personalKey.matches(current.olcrtcKeyHex.orEmpty()) ||
            legacy.olcrtcKeyHex?.equals(current.olcrtcKeyHex, ignoreCase = true) != true
        ) return false
        if (legacy.olcrtcRoomId.isNullOrBlank() || current.olcrtcRoomId.isNullOrBlank()) return false
        if (legacy.olcrtcCarrier != current.olcrtcCarrier &&
            !(legacy.olcrtcCarrier == "vkcalls" && current.olcrtcCarrier == "mtslink")
        ) return false
        return legacy.copy(
            subscriptionId = current.subscriptionId,
            addedTime = current.addedTime,
            olcrtcCarrier = current.olcrtcCarrier,
            olcrtcRoomId = current.olcrtcRoomId,
            olcrtcKeyHex = current.olcrtcKeyHex,
        ) == current
    }
}
