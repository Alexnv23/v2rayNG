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
    fun failedManualWritePreservesPreviousAutomaticMode() {
        val store = mock<MMKV>()
        assertFalse(MmkvManager.writeManualPerAppSettings(PerAppProxySettings(), store))
        assertNull(MmkvManager.readManualPerAppSettings(store))
    }
}
