package com.v2ray.ang.handler

import android.util.Log
import com.tencent.mmkv.MMKV
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.util.JsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.mockito.MockMakers
import org.mockito.Mockito
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.reset
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.IOException

class SubscriptionIndexTest {
    private val mainValues = mutableMapOf<String, String>()
    private val subValues = mutableMapOf<String, String>()

    @Before
    fun prepareStorage() {
        for ((storage, values) in listOf(main to mainValues, subs to subValues)) {
            reset(storage)
            whenever(storage.decodeString(any())).thenAnswer { values[it.getArgument<String>(0)] }
            whenever(storage.encode(any<String>(), any<String>())).thenAnswer {
                values[it.getArgument(0)] = it.getArgument(1)
                true
            }
            whenever(storage.allKeys()).thenAnswer { values.keys.toTypedArray() }
        }
    }

    @Test
    fun duplicateIdsKeepTheirFirstPositionWithoutWritingStorage() {
        val stored = """["second","first","second","third","first"]"""
        mainValues["SUB_IDS"] = stored

        assertEquals(listOf("second", "first", "third"), MmkvManager.decodeSubsList())
        assertEquals(stored, mainValues["SUB_IDS"])
        verify(main, never()).encode(any<String>(), any<String>())
    }

    @Test
    fun duplicateIndexEntriesProduceOnlyOneSubscriptionRow() {
        mainValues["SUB_IDS"] = """["b","a","b","a"]"""
        subValues["a"] = JsonUtil.toJson(SubscriptionItem(remarks = "Alpha"))
        subValues["b"] = JsonUtil.toJson(SubscriptionItem(remarks = "Beta"))

        val rows = MmkvManager.decodeSubscriptions()

        assertEquals(listOf("b", "a"), rows.map { it.guid })
        assertEquals(listOf("Beta", "Alpha"), rows.map { it.subscription.remarks })
    }

    @Test
    fun repeatedAndBlankNamesDoNotMergeDifferentSubscriptions() {
        mainValues["SUB_IDS"] = """["a","b","c","d"]"""
        listOf("a" to "Same", "b" to "Same", "c" to "", "d" to " ").forEach { (id, name) ->
            subValues[id] = JsonUtil.toJson(SubscriptionItem(remarks = name))
        }

        assertEquals(listOf("a", "b", "c", "d"), MmkvManager.decodeSubscriptions().map { it.guid })
    }

    @Test
    fun decodedIndexRemainsMutableAndCanBeSavedInANewOrder() {
        mainValues["SUB_IDS"] = """["a","b","a"]"""
        val ids = MmkvManager.decodeSubsList()
        ids.remove("a")
        ids.add(0, "c")
        MmkvManager.encodeSubsList(ids)

        assertEquals("""["c","b"]""", mainValues["SUB_IDS"])
        assertEquals(listOf("c", "b"), MmkvManager.decodeSubsList())
    }

    @Test
    fun missingBlankAndEmptyIndexesRemainEmpty() {
        assertEquals(emptyList<String>(), MmkvManager.decodeSubsList())
        listOf("", " ", "[]", "null").forEach { stored ->
            mainValues["SUB_IDS"] = stored
            assertEquals(emptyList<String>(), MmkvManager.decodeSubsList())
        }
    }

    @Test
    fun malformedIndexKeepsTheExistingEmptyFallback() {
        mockStatic(Log::class.java).use {
            mainValues["SUB_IDS"] = "{"
            assertEquals(emptyList<String>(), MmkvManager.decodeSubsList())
        }
    }

    @Test
    fun refreshCanUpdateAndRevokeRulesWithoutOverwritingEditedSettings() {
        val start = SubscriptionItem(url = "https://panel.supernet-tech.ru/sub/example")
        val original = SubscriptionCache("id", start)
        subValues["id"] = JsonUtil.toJson(start.copy(remarks = "Renamed"))
        assertTrue(MmkvManager.applySubscriptionRefresh(original, listOf("ru.one")) {})
        val saved = MmkvManager.decodeSubscription("id")!!
        assertEquals("Renamed", saved.remarks)
        assertEquals(setOf("ru.one"), SnSubscriptionBypass.currentPackages(saved))

        // An edit using the pre-refresh UI snapshot must retain the new policy.
        MmkvManager.encodeSubscription("id", start.copy(remarks = "Another name"))
        val edited = MmkvManager.decodeSubscription("id")!!
        assertEquals(saved.lastUpdated, edited.lastUpdated)
        assertEquals(setOf("ru.one"), SnSubscriptionBypass.currentPackages(edited))
        assertFalse(MmkvManager.applySubscriptionRefresh(original, null) { error("Stale response") })
        assertThrows(IOException::class.java) {
            MmkvManager.applySubscriptionRefresh(SubscriptionCache("id", edited), null) { error("Untrusted redirect") }
        }
        assertEquals(edited, MmkvManager.decodeSubscription("id"))
        assertTrue(MmkvManager.applySubscriptionRefresh(SubscriptionCache("id", edited), emptyList()) {})
        assertTrue(SnSubscriptionBypass.currentPackages(MmkvManager.decodeSubscription("id")!!).isEmpty())
    }

    @Test
    fun changingUrlThenChangingItBackDiscardsRulesAndRejectsTheOldRequest() {
        val start = SnSubscriptionBypass.withPackages(
            SubscriptionItem(url = "https://panel.supernet-tech.ru/sub/example"), setOf("ru.one")
        )
        subValues["id"] = JsonUtil.toJson(start)
        MmkvManager.encodeSubscription("id", start.copy(url = "https://example.org/feed"))
        MmkvManager.encodeSubscription("id", start)
        val edited = MmkvManager.decodeSubscription("id")!!
        assertTrue(SnSubscriptionBypass.currentPackages(edited).isEmpty())
        assertFalse(MmkvManager.applySubscriptionRefresh(SubscriptionCache("id", start), listOf("ru.old")) {
            error("Response belongs to a previous subscription URL revision")
        })
        subValues.remove("id")
        assertFalse(MmkvManager.applySubscriptionRefresh(SubscriptionCache("id", edited), null) { error("Deleted") })
    }

    @Test
    fun failedWritesKeepThePreviousRulesAndSkipProfileReplacementOnMetadataFailure() {
        val start = SnSubscriptionBypass.withPackages(
            SubscriptionItem(url = "https://panel.supernet-tech.ru/sub/example"), setOf("ru.one")
        )
        val original = SubscriptionCache("id", start)
        subValues["id"] = JsonUtil.toJson(start)
        assertThrows(ProfileStorageException::class.java) {
            MmkvManager.applySubscriptionRefresh(original, listOf("ru.two")) { throw ProfileStorageException("failed") }
        }
        assertEquals(start, MmkvManager.decodeSubscription("id"))
        whenever(subs.encode(any<String>(), any<String>())).thenReturn(false)
        assertThrows(ProfileStorageException::class.java) {
            MmkvManager.applySubscriptionRefresh(original, emptyList()) { error("Profile replacement must not run") }
        }
        assertEquals(start, MmkvManager.decodeSubscription("id"))
    }

    companion object {
        private val main: MMKV = mock()
        // A subclass mock can override MMKV's native lock and unlock methods on the JVM.
        private val subs: MMKV = Mockito.mock(MMKV::class.java, Mockito.withSettings().mockMaker(MockMakers.SUBCLASS))
        private val settings: MMKV = mock()

        @BeforeClass
        @JvmStatic
        fun initializeHandles() {
            mockStatic(MMKV::class.java).use {
                it.`when`<MMKV> { MMKV.mmkvWithID("MAIN", MMKV.MULTI_PROCESS_MODE) }.thenReturn(main)
                it.`when`<MMKV> { MMKV.mmkvWithID("SUB", MMKV.MULTI_PROCESS_MODE) }.thenReturn(subs)
                it.`when`<MMKV> { MMKV.mmkvWithID("SETTING", MMKV.MULTI_PROCESS_MODE) }.thenReturn(settings)
                MmkvManager.decodeSubscriptions()
                MmkvManager.decodeSettingsString("test-initialize")
            }
        }
    }
}
