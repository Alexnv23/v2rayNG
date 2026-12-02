package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.SubscriptionItem
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SnSubscriptionBypassTest {
    private val url = "https://panel.supernet-tech.ru/sub/example"

    @Test
    fun trustRequiresTheExactHttpsEndpointAndSameSubscriptionAtEveryHop() {
        val original = url.toHttpUrl()
        assertTrue(SnSubscriptionBypass.isTrustedHop(original, "$url/".toHttpUrl()))
        val foreign = listOf(
            "http://panel.supernet-tech.ru/sub/example",
            "https://panel.supernet-tech.ru:8443/sub/example",
            "https://sub.supernet-tech.ru/sub/example",
            "https://panel.supernet-tech.ru.example.org/sub/example",
            "https://user@panel.supernet-tech.ru/sub/example",
            "https://panel.supernet-tech.ru/api/example",
            "$url/info", "$url%2Fother", "${url}2", "$url?different=1",
            "$url?sn_android_reserve=1",
        )
        for (address in foreign) {
            assertFalse(address, SnSubscriptionBypass.isTrustedHop(original, address.toHttpUrl()))
            assertFalse(address, SnSubscriptionBypass.isTrustedHop(address.toHttpUrl(), original))
        }
        val reserve = "$url?sn_android_reserve=1".toHttpUrl()
        assertFalse(SnSubscriptionBypass.isTrustedHop(reserve, reserve))
    }

    @Test
    fun foreignHopCannotRestoreTrustByRedirectingBackToSuperNet() {
        val original = Request.Builder().url(url).build()
        val canonical = Request.Builder().url("$url/").build()
        val foreign = Request.Builder().url("https://example.org/feed").build()
        val virtualHost = original.newBuilder().header("Host", "example.org").build()
        val headers = headersOf(SnSubscriptionBypass.HEADER, "ru.one")

        assertEquals(listOf("ru.one"), SnSubscriptionBypass.responseHeaders(listOf(original, canonical), 200, headers))
        for (chain in listOf(listOf(original, foreign, canonical), listOf(foreign, original), listOf(virtualHost))) {
            assertNull(SnSubscriptionBypass.responseHeaders(chain, 200, headers))
        }
        assertThrows(IOException::class.java) { SnSubscriptionBypass.responseHeaders(listOf(original), 206, headers) }
        assertThrows(IOException::class.java) {
            SnSubscriptionBypass.responseHeaders(listOf(original), 200, headersOf("Content-Range", "bytes 0-5/99"))
        }
    }

    @Test
    fun singleCsvPreservesCaseAndMissingHeaderRevokesRules() {
        assertEquals(setOf("ru.One_app", "com.shop"), SnSubscriptionBypass.parseHeaders(listOf("ru.One_app, com.shop")))
        assertNull(SnSubscriptionBypass.parseHeaders(emptyList()))
    }

    @Test
    fun invalidOrAmbiguousHeaderIsRejectedInFull() {
        val invalid = listOf(
            listOf("ru.one", "ru.two"), listOf(""), listOf("ru.one,ru.one"),
            listOf("one"), listOf("ru.one,"), listOf("ru..one"),
            listOf("ru.one,com.*"), listOf("ru.банк"), listOf("ru.1st"), listOf("ru.a/b"),
            listOf("ru." + "a".repeat(4094)),
            listOf((0..256).joinToString(",") { "ru.p$it" }),
        )
        for (headers in invalid) {
            assertThrows(IOException::class.java) { SnSubscriptionBypass.parseHeaders(headers) }
        }
        assertEquals(256, SnSubscriptionBypass.parseHeaders(listOf((0..255).joinToString(",") { "ru.p$it" }))?.size)
    }

    @Test
    fun restoredOrEditedRecordsMustMatchTheUrlThatSuppliedTheRules() {
        val old = SubscriptionItem(url = url)
        assertTrue(SnSubscriptionBypass.currentPackages(old).isEmpty())
        val saved = SnSubscriptionBypass.withPackages(old, setOf("ru.one"))
        assertEquals(setOf("ru.one"), SnSubscriptionBypass.currentPackages(saved))
        assertThrows(IOException::class.java) { SnSubscriptionBypass.packagesForRefresh(saved, null) }
        assertNull(SnSubscriptionBypass.packagesForRefresh(SubscriptionItem(url = "https://example.org/feed"), null))
        assertTrue(SnSubscriptionBypass.currentPackages(saved.copy(url = "${url}2")).isEmpty())
        assertTrue(SnSubscriptionBypass.currentPackages(saved.copy(subscriptionBypassSourceHash = null)).isEmpty())
        val revoked = SnSubscriptionBypass.withPackages(saved, null)
        assertNull(revoked.subscriptionBypassSourceHash)
        assertTrue(SnSubscriptionBypass.currentPackages(revoked).isEmpty())
    }
}
