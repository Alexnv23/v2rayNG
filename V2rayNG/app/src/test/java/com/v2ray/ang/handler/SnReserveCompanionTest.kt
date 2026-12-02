package com.v2ray.ang.handler

import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SnReserveCompanionTest {
    private val primary = "https://panel.supernet-tech.ru/sub/account-a#display".toHttpUrl()
    private val companion = SnSubscriptionReserve.companionUrl(primary)
    private val granted = headersOf("profile-title", "SuperNet-Reserve")
    private val uri = "olcrtc://mtslink?vp8channel@https://my.mts-link.ru/j/1/42#" + "ab".repeat(32)
    private val ordinary = """{"inbounds":[],"outbounds":[{"protocol":"freedom"}],"routing":{}}"""

    @Test
    fun companionUsesOneAccountOneQueryAndNoFragmentAtEveryHop() {
        assertEquals("https://panel.supernet-tech.ru/sub/account-a?sn_android_reserve=1", companion.toString())
        val untrusted = listOf(
            "https://panel.supernet-tech.ru/sub/account-b?sn_android_reserve=1",
            "https://example.org/sub/account-a?sn_android_reserve=1",
            "http://panel.supernet-tech.ru/sub/account-a?sn_android_reserve=1",
            "https://panel.supernet-tech.ru/sub/account-a",
            "https://panel.supernet-tech.ru/sub/account-a?sn_android_reserve=1&more=1",
        )
        for (url in untrusted) {
            assertThrows(IOException::class.java) {
                SnSubscriptionReserve.companionRequest(primary, Request.Builder().url(url).build())
            }
        }
        val local = Request.Builder().url(companion).header(SnSubscriptionReserve.HEADER, "spoof")
        val request = SnSubscriptionReserve.companionRequest(primary, local.build())
        assertEquals("1", request.header(SnSubscriptionReserve.COMPANION))
        assertNull(request.header(SnSubscriptionReserve.HEADER))
        assertThrows(IOException::class.java) { SnSubscriptionReserve.companionRequest(primary, local.header("Host", "other").build()) }
        assertNull(SnSubscriptionReserve.offer(emptyList(), request).header(SnSubscriptionReserve.COMPANION))
    }

    @Test
    fun exactLegacyGrantOrDedicatedAbsenceOnly() {
        val payload = (uri+"\n").encodeUtf8().base64()
        val active = SnSubscriptionReserve.companionGrant(200, granted, payload) as SnSubscriptionReserve.Grant.Active
        assertEquals(uri, active.uri)
        assertEquals(SnSubscriptionReserve.Grant.Unconfirmed, SnSubscriptionReserve.companionGrant(200, headersOf(), payload))
        assertEquals(SnSubscriptionReserve.Grant.Absent, SnSubscriptionReserve.companionGrant(
            204, headersOf("X-SuperNet-Reserve-State", "absent"), "",
        ))
        assertThrows(IOException::class.java) { SnSubscriptionReserve.companionGrant(204, headersOf(), "") }
        assertThrows(IOException::class.java) { SnSubscriptionReserve.companionGrant(403, granted, payload) }
        assertThrows(IOException::class.java) { SnSubscriptionReserve.companionGrant(206, granted, payload) }
        assertThrows(IOException::class.java) { SnSubscriptionReserve.companionGrant(200, granted, "bad!") }
        assertThrows(IOException::class.java) {
            SnSubscriptionReserve.companionGrant(200, granted, (uri+"\n"+uri).encodeUtf8().base64())
        }
    }

    @Test
    fun completeCustomRowsTriggerLookupNativeLinksNeverDo() {
        assertFalse(SnSubscriptionReserve.ordinaryXrayConfigs(ordinary)!!.advertisedNative)
        val legacy = SnSubscriptionReserve.ordinaryXrayConfigs("[$ordinary,$ordinary]")!!
        assertFalse(legacy.advertisedNative)
        assertEquals(listOf(ordinary, ordinary),legacy.xray.map { it.toString() })
        val unmarked = SnSubscriptionReserve.ordinaryXrayConfigs("""[$ordinary,"$uri"]""")!!
        assertTrue(unmarked.advertisedNative)
        assertEquals(listOf(ordinary), unmarked.xray.map { it.toString() })
        assertNull(SnSubscriptionReserve.ordinaryXrayConfigs(uri))
        assertNull(SnSubscriptionReserve.ordinaryXrayConfigs(uri.encodeUtf8().base64()))
        assertNull(SnSubscriptionReserve.ordinaryXrayConfigs("[Interface]\nAddress=10.0.0.5"))
        assertThrows(IllegalArgumentException::class.java) { SnSubscriptionReserve.ordinaryXrayConfigs("[$ordinary,{}]") }
    }
}
