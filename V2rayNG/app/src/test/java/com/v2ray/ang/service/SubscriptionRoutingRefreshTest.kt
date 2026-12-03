package com.v2ray.ang.service

import com.v2ray.ang.dto.entities.PerAppProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionRoutingRefreshTest {
    private val self = "supernet.android"
    private val bank = "bank.android"
    private val installed = setOf(self, bank)
    private val ordinary = rules(PerAppProxySettings())
    private val bankBypass = rules(PerAppProxySettings(true, true, setOf(bank)))

    private fun rules(settings: PerAppProxySettings) = InterfaceAppRules.from(settings, self, installed::contains)

    @Test
    fun runningGroupUsesCommittedReplacementProfileAndRepeatsAreNoops() {
        val refreshed = mapOf("replacement-guid" to "account")
        var applied = ordinary
        fun refresh(selectedGuid: String): Boolean {
            val replace = SubscriptionRoutingRefresh.shouldReplace(
                true, "account", "account", refreshed[selectedGuid], applied,
            ) { bankBypass }
            if (replace) applied = bankBypass
            return replace
        }

        assertFalse(refresh("removed-guid"))
        assertTrue(refresh("replacement-guid"))
        assertFalse(refresh("replacement-guid"))
        assertEquals(setOf(self, bank), applied.packages)
    }

    @Test
    fun revokedRulesReplaceAppliedBankBypassExactlyOnce() {
        assertTrue(SubscriptionRoutingRefresh.shouldReplace(true, "account", "account", "account", bankBypass) { ordinary })
        assertFalse(SubscriptionRoutingRefresh.shouldReplace(true, "account", "account", "account", ordinary) { ordinary })
    }

    @Test
    fun shutdownBeforeQueuedRefreshOrDifferentGroupDoesNoWork() {
        fun unused(): InterfaceAppRules = error("must not resolve packages for inactive session")
        assertFalse(SubscriptionRoutingRefresh.shouldReplace(false, "account", "account", "account", ordinary, ::unused))
        assertFalse(SubscriptionRoutingRefresh.shouldReplace(true, "other", "account", "account", ordinary, ::unused))
        assertFalse(SubscriptionRoutingRefresh.shouldReplace(true, "account", "account", "other", ordinary, ::unused))
        assertFalse(SubscriptionRoutingRefresh.shouldReplace(true, "account", null, "account", ordinary, ::unused))
        assertFalse(SubscriptionRoutingRefresh.shouldReplace(true, "account", "account", "account", null, ::unused))
    }

    @Test
    fun removingActiveGroupStopsOrphanEvenWhenReimportAlreadySelectedAnotherGroup() {
        val subscriptionsAfterReimport = setOf("new-group")
        fun stillExists() = "old-group" in subscriptionsAfterReimport
        assertTrue(SubscriptionRoutingRefresh.shouldStopRemoved("old-group", "old-group", ::stillExists))
        // A delayed duplicate must not stop the reimported group or revive a stopped service.
        assertFalse(SubscriptionRoutingRefresh.shouldStopRemoved("old-group", "new-group", ::stillExists))
        assertFalse(SubscriptionRoutingRefresh.shouldStopRemoved("old-group", null, ::stillExists))
        assertFalse(SubscriptionRoutingRefresh.shouldStopRemoved("old-group", "old-group") { true })
    }

    @Test
    fun equivalentEffectivePolicyIgnoresMissingAppsDisabledFlagsAndOrder() {
        assertEquals(ordinary, rules(PerAppProxySettings(false, true, setOf(bank))))
        assertEquals(ordinary, rules(PerAppProxySettings(true, true, setOf("not.installed"))))
        val reordered = rules(PerAppProxySettings(true, true, linkedSetOf("not.installed", self, bank)))
        assertFalse(SubscriptionRoutingRefresh.shouldReplace(true, "account", "account", "account", bankBypass) { reordered })
        assertEquals(InterfaceAppRules(true, setOf(bank)), rules(PerAppProxySettings(true, false, setOf(self, bank))))
        assertEquals(InterfaceAppRules(false, emptySet()), rules(PerAppProxySettings(true, false, setOf("not.installed"))))
    }
}
