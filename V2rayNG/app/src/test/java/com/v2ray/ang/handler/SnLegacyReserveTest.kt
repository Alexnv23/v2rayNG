package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnLegacyReserveTest {
    private val main = "https://panel.supernet-tech.ru/sub/account-test"
    private val split = SubscriptionItem(
        remarks = "SuperNet-Reserve", url = "$main?sn_android_reserve=1#SuperNet-Reserve", autoUpdate = true,
    )
    private val current = ProfileItem(
        configType = EConfigType.OLCRTC, subscriptionId = "primary", remarks = "reserve",
        olcrtcCarrier = "mtslink", olcrtcTransport = "vp8channel", olcrtcKeyHex = "ab".repeat(32),
        olcrtcRoomId = "https://example.invalid/current",
    )

    @Test fun recognizesBothInstallerVariantsAndNormalizesTrailingSlash() {
        for (name in listOf("SuperNet-Reserve", "SuperNet-Reserve-75958")) {
            val installed = split.copy(remarks = name, url = "$main/?sn_android_reserve=1#$name")
            assertTrue(SnLegacyReserve.matchesSubscription("$main#personal", installed))
            assertTrue(SnLegacyReserve.matchesSubscription(main, installed.copy(autoUpdate = false)))
        }
    }

    @Test fun refusesOtherAccountsOriginsQueriesAndModifiedSettings() {
        val other = listOf(
            main.replace("account-test", "other-user"), main.replace("https:", "http:"),
            main.replace("panel.supernet-tech.ru", "panel.supernet-tech.ru.example.invalid"),
            main.replace("panel.", "user@panel."), "$main?extra=1",
        )
        other.forEach { assertFalse(SnLegacyReserve.matchesSubscription(it, split)) }
        val modified = listOf(
            split.copy(url = split.url.replace("=1#", "=1&other=1#")),
            split.copy(url = split.url.substringBefore('#')), split.copy(remarks = "personal"),
            split.copy(enabled = false), split.copy(updateInterval = 30), split.copy(filter = "filter"),
            split.copy(requestHeaders = "X-Other: 1"), split.copy(prevProfile = "custom"),
            split.copy(subscriptionUrlRevision = 1),
        )
        modified.forEach { assertFalse(SnLegacyReserve.matchesSubscription(main, it)) }
    }

    @Test fun matchesRotatedRoomsByPersonalKeyAndProfileSettings() {
        val previous = current.copy(subscriptionId = "old", addedTime = 5, olcrtcKeyHex = "AB".repeat(32))
        assertTrue(SnLegacyReserve.matchesProfile(previous, current))
        assertTrue(SnLegacyReserve.matchesProfile(
            previous.copy(olcrtcRoomId = "https://example.invalid/previous"), current,
        ))
    }

    @Test fun preservesOtherKeysAndEditedFields() {
        listOf(
            current.copy(olcrtcKeyHex = "cd".repeat(32)), current.copy(olcrtcRoomId = ""),
            current.copy(remarks = "custom"), current.copy(olcrtcEngine = "user-setting"),
            current.copy(olcrtcCarrier = "something-else"), current.copy(configType = EConfigType.CUSTOM),
        ).forEach { assertFalse(SnLegacyReserve.matchesProfile(it, current)) }
    }
}
