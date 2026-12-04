package com.v2ray.ang.handler

import com.tencent.mmkv.MMKV
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
import com.v2ray.ang.dto.entities.PerAppProxySettings
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class PerAppProxySettingsTest {
    private val self = "test.client"
    private val profile = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "first")

    @Test
    fun selectedGroupControlsBypassOnEachConnection() {
        val groups = mutableMapOf("first" to setOf("test.first"), "second" to setOf("test.second"))
        fun resolve() = PerAppProxySettings.resolve(null, { profile }) { groups[it].orEmpty() }

        val first = resolve()
        assertTrue(first.enabled)
        assertTrue(first.bypass)
        assertFalse(first.useVpnAllowlist)
        assertEquals(setOf(self, "test.first"), first.vpnPackages(self))
        assertEquals(setOf("test.first"), groups["first"])
        groups["first"] = setOf("test.updated")
        assertEquals(setOf(self, "test.updated"), resolve().vpnPackages(self))
        profile.subscriptionId = "second"
        assertEquals(setOf(self, "test.second"), resolve().vpnPackages(self))
        groups.clear()
        assertEquals(PerAppProxySettings(), resolve())
    }

    @Test
    fun independentProfilesAndReserveDoNotReadGroupRules() {
        val excludedProfiles = listOf(
            null,
            profile.copy(subscriptionId = ""),
            profile.copy(subscriptionId = DEFAULT_SUBSCRIPTION_ID),
            profile.copy(configType = EConfigType.OLCRTC),
        )
        for (excluded in excludedProfiles) {
            val settings = PerAppProxySettings.resolve(null, { excluded }) { error("Unexpected group read") }
            assertEquals(PerAppProxySettings(), settings)
            assertEquals(setOf(self), settings.vpnPackages(self))
        }
    }

    @Test
    fun preservesPresenceOfLegacyOffEmptyAndAllowlistSettings() {
        assertNull(PerAppProxySettings.fromLegacy(null, null, null))
        val explicit = listOf(
            PerAppProxySettings.fromLegacy(false, null, null)!!,
            PerAppProxySettings.fromLegacy(null, false, null)!!,
            PerAppProxySettings.fromLegacy(null, null, emptySet())!!,
            PerAppProxySettings.fromLegacy(true, true, emptySet())!!,
            PerAppProxySettings.fromLegacy(true, false, setOf(self, "test.manual"))!!,
        )
        explicit.forEach { manual ->
            val actual = PerAppProxySettings.resolve(manual, { error("Unexpected profile read") }) { error("Unexpected group read") }
            assertEquals(manual, actual)
        }
        assertFalse(explicit.first().enabled)
        assertEquals(setOf(self), explicit[3].vpnPackages(self))
        assertTrue(explicit.last().useVpnAllowlist)
        assertEquals(setOf("test.manual"), explicit.last().vpnPackages(self))
    }

    @Test
    fun firstManualEditSnapshotsDisplayedSettingsAndAutomaticModeCanResume() {
        val received = setOf("test.one", "test.two")
        val initial = PerAppProxySettings.resolve(null, { profile }) { received }
        val edited = initial.copy(packages = initial.packages - "test.one")
        val saved = JsonUtil.fromJson(JsonUtil.toJson(edited), PerAppProxySettings::class.java)
        val newPackages = setOf("test.three")
        assertEquals(edited, PerAppProxySettings.resolve(saved, { profile }) { newPackages })
        assertTrue(edited.enabled && edited.bypass)
        assertEquals(setOf(self, "test.two"), edited.vpnPackages(self))
        assertEquals(setOf(self), edited.copy(enabled = false).vpnPackages(self))
        assertEquals(newPackages, PerAppProxySettings.resolve(null, { profile }) { newPackages }.packages)
    }

    @Test
    fun reopeningAfterManualEditOrResetReadsOneCompleteDecision() {
        val store = mock<MMKV>()
        val values = mutableMapOf<String, String>()
        whenever(store.decodeString(any())).thenAnswer { values[it.getArgument<String>(0)] }
        whenever(store.encode(any<String>(), any<String>())).thenAnswer {
            values[it.getArgument(0)] = it.getArgument(1)
            true
        }
        whenever(store.containsKey(AppConfig.PREF_PER_APP_PROXY)).thenReturn(true)
        whenever(store.decodeBool(AppConfig.PREF_PER_APP_PROXY, false)).thenReturn(false)
        assertEquals(PerAppProxySettings(), MmkvManager.readManualPerAppSettings(store))
        val manual = PerAppProxySettings(enabled = true, bypass = false, packages = setOf("test.manual"))
        assertTrue(MmkvManager.writeManualPerAppSettings(manual, store))
        assertEquals(manual, MmkvManager.readManualPerAppSettings(store))
        assertTrue(MmkvManager.writeManualPerAppSettings(null, store))
        assertNull(MmkvManager.readManualPerAppSettings(store))
    }

    @Test
    fun unusedLegacyDefaultsYieldOnlyToTheSelectedSubscriptionsRules() {
        val store = mock<MMKV>()
        whenever(store.containsKey(AppConfig.PREF_PER_APP_PROXY)).thenReturn(true)
        whenever(store.decodeBool(AppConfig.PREF_PER_APP_PROXY, false)).thenReturn(false)
        val first = PerAppProxySettings(true, true, setOf("test.one"))
        val second = first.copy(packages = setOf("test.two"))
        assertEquals(first, MmkvManager.effectivePerAppSettings(first, store))
        assertEquals(second, MmkvManager.effectivePerAppSettings(second, store))
        assertEquals(PerAppProxySettings(), MmkvManager.effectivePerAppSettings(PerAppProxySettings(), store))
        assertEquals(PerAppProxySettings(), MmkvManager.readManualPerAppSettings(store))

        whenever(store.decodeBool(AppConfig.PREF_PER_APP_PROXY, false)).thenReturn(true)
        whenever(store.containsKey(AppConfig.PREF_PER_APP_PROXY_SET)).thenReturn(true)
        whenever(store.decodeStringSet(AppConfig.PREF_PER_APP_PROXY_SET)).thenReturn(mutableSetOf("test.own"))
        assertEquals(PerAppProxySettings(true, false, setOf("test.own")), MmkvManager.effectivePerAppSettings(first, store))
    }

    @Test
    fun upgradeRespectsUsefulPreviousListsAndNewExplicitOptOuts() {
        val store = mock<MMKV>()
        val records = mutableMapOf<String, String>()
        whenever(store.decodeString(any())).thenAnswer { records[it.getArgument<String>(0)] }
        whenever(store.encode(any<String>(), any<String>())).thenAnswer {
            records[it.getArgument(0)] = it.getArgument(1)
            true
        }
        val automatic = PerAppProxySettings(true, true, setOf("test.bank"))
        val unmanaged = PerAppProxySettings()
        val saved = PerAppProxySettings(false, true, setOf("test.saved"))
        // v1.3.15 records are retained for root, standalone and revoked/unknown subscriptions.
        for (legacy in listOf(saved, unmanaged, PerAppProxySettings(true, true, emptySet()))) {
            records["manual_per_app_proxy"] = JsonUtil.toJson(legacy)
            assertEquals(automatic, MmkvManager.effectivePerAppSettings(automatic, store))
            assertEquals(legacy, MmkvManager.effectivePerAppSettings(unmanaged, store))
            assertEquals(legacy, MmkvManager.readManualPerAppSettings(store))
        }
        for (bypass in listOf(true, false)) {
            val edited = saved.copy(enabled = true, bypass = bypass)
            records["manual_per_app_proxy"] = JsonUtil.toJson(edited)
            assertEquals(edited, MmkvManager.effectivePerAppSettings(automatic, store) { it == "test.saved" })
        }
        for (selected in listOf(saved, unmanaged, PerAppProxySettings(true, true, emptySet()))) {
            assertTrue(MmkvManager.writeManualPerAppSettings(selected, store))
            assertEquals(selected, MmkvManager.effectivePerAppSettings(automatic, store))
        }
        assertTrue(MmkvManager.writeManualPerAppSettings(null, store))
        assertEquals(automatic, MmkvManager.effectivePerAppSettings(automatic, store))
        assertEquals(unmanaged, MmkvManager.effectivePerAppSettings(unmanaged, store))
        assertNull(MmkvManager.readManualPerAppSettings(store))
        // The legacy record survives; resetting the new choice supersedes it.
        assertTrue(records.containsKey("manual_per_app_proxy"))
    }

    @Test
    fun anInheritedBypassListWithNoInstalledAppsYieldsToSubscriptionRules() {
        val store = mock<MMKV>()
        val inherited = PerAppProxySettings(true, true, setOf("test.gone", "test.returning"))
        val automatic = PerAppProxySettings(true, true, setOf("ru.oneme.app"))

        whenever(store.containsKey(AppConfig.PREF_PER_APP_PROXY)).thenReturn(true)
        whenever(store.decodeBool(AppConfig.PREF_PER_APP_PROXY, false)).thenReturn(true)
        whenever(store.containsKey(AppConfig.PREF_BYPASS_APPS)).thenReturn(true)
        whenever(store.decodeBool(AppConfig.PREF_BYPASS_APPS, false)).thenReturn(true)
        whenever(store.containsKey(AppConfig.PREF_PER_APP_PROXY_SET)).thenReturn(true)
        whenever(store.decodeStringSet(AppConfig.PREF_PER_APP_PROXY_SET)).thenReturn(inherited.packages.toMutableSet())
        assertEquals(automatic, MmkvManager.effectivePerAppSettings(automatic, store) { false })
        assertEquals(inherited, MmkvManager.effectivePerAppSettings(automatic, store) { it == "test.returning" })

        whenever(store.decodeString("manual_per_app_proxy")).thenReturn(JsonUtil.toJson(inherited))
        assertEquals(automatic, MmkvManager.effectivePerAppSettings(automatic, store) { false })
        val refreshed = automatic.copy(packages = automatic.packages + "test.new")
        assertEquals(refreshed, MmkvManager.effectivePerAppSettings(refreshed, store) { false })
        val noRules = PerAppProxySettings()
        assertEquals(inherited, MmkvManager.effectivePerAppSettings(noRules, store) { error("Unexpected lookup") })

        val allowlist = inherited.copy(bypass = false)
        whenever(store.decodeString("manual_per_app_proxy")).thenReturn(JsonUtil.toJson(allowlist))
        assertEquals(allowlist, MmkvManager.effectivePerAppSettings(automatic, store) { error("Unexpected lookup") })
        for (explicit in listOf(inherited, inherited.copy(packages = emptySet()))) {
            whenever(store.decodeString("explicit_per_app_proxy")).thenReturn(JsonUtil.toJson(explicit))
            assertEquals(explicit, MmkvManager.effectivePerAppSettings(automatic, store) { error("Unexpected lookup") })
        }
    }

    @Test
    fun failedManualWritePreservesPreviousAutomaticMode() {
        val store = mock<MMKV>()
        assertFalse(MmkvManager.writeManualPerAppSettings(PerAppProxySettings(), store))
        assertNull(MmkvManager.readManualPerAppSettings(store))
    }
}
