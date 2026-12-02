package com.v2ray.ang.handler

import okhttp3.Headers.Companion.headersOf
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SnSubscriptionReserveTest {
    private val url = "https://panel.supernet-tech.ru/sub/example"
    private val header = SnSubscriptionReserve.HEADER
    private val format = SnSubscriptionReserve.FORMAT
    private val root = Request.Builder().url(url).build()
    private val offered = SnSubscriptionReserve.offer(emptyList(), root)
    private val config = """{"inbounds":[],"outbounds":[{"protocol":"freedom"}],"routing":{"rules":[{"outboundTag":"keep"}]},"id":9007199254740993}"""
    private val reserve = "olcrtc://mtslink?vp8channel@https://my.mts-link.ru/j/1/42#" + "ab".repeat(32)

    @Test
    fun offersOnlyForTheSamePrimarySubscriptionAtEveryHop() {
        val canonical = root.newBuilder().url("$url/#account").build()
        assertEquals(format, offered.header(header))
        assertEquals(format, SnSubscriptionReserve.offer(listOf(offered), canonical).header(header))
        val disallowed = listOf(
            root.newBuilder().url("https://example.org/sub/example").build(),
            root.newBuilder().url("${url}2").build(),
            root.newBuilder().url("$url?sn_android_reserve=1").build(),
            root.newBuilder().url("$url?unrelated=1").build(),
            root.newBuilder().header("Host", "other.example").build(),
        )
        for (other in disallowed) {
            val spoof = other.newBuilder().header(header, format).build()
            assertNull(SnSubscriptionReserve.offer(listOf(offered), spoof).header(header))
            assertNull(SnSubscriptionReserve.offer(listOf(offered, other), canonical).header(header))
        }
    }

    @Test
    fun requiresExactlyOneCompleteNegotiatedResponse() {
        val accepted = headersOf(header, format)
        assertTrue(SnSubscriptionReserve.isMixedResponse(listOf(offered), 200, accepted))
        assertFalse(SnSubscriptionReserve.isMixedResponse(listOf(offered), 200, headersOf()))
        val dedicated = Request.Builder().url("$url?sn_android_reserve=1").build()
        assertFalse(SnSubscriptionReserve.isMixedResponse(listOf(dedicated), 200, accepted))
        assertThrows(IOException::class.java) { SnSubscriptionReserve.isMixedResponse(listOf(root), 200, accepted) }
        assertThrows(IOException::class.java) { SnSubscriptionReserve.isMixedResponse(listOf(offered), 206, accepted) }
        for (invalid in listOf(
            headersOf(header, "other"), headersOf(header, format, header, format),
            headersOf(header, format, "Content-Range", "bytes 0-50/100"),
        )) {
            assertThrows(IOException::class.java) { SnSubscriptionReserve.isMixedResponse(listOf(offered), 200, invalid) }
        }
    }

    @Test
    fun preservesCompleteOrdinaryConfigsAndSingleNativeUriOnRotation() {
        for (room in listOf("42", "74")) {
            val native = reserve.replace("/42#", "/$room#")
            val feed = SnSubscriptionReserve.parse("""[$config,$config,"$native"]""")
            assertEquals(native, feed.reserve)
            assertEquals(listOf(config, config), feed.xray.map { it.toString() })
        }
    }

    @Test
    fun anUnmarkedMixedResponseCannotBeCommittedByTheGenericImporter() {
        SnSubscriptionReserve.validateLegacyResponse("[$config]")
        SnSubscriptionReserve.validateLegacyResponse("[Interface]\nAddress = local")
        SnSubscriptionReserve.validateLegacyResponse("dm1lc3M6Ly8=")
        assertThrows(IllegalArgumentException::class.java) {
            SnSubscriptionReserve.validateLegacyResponse("""[$config,"$reserve"]""")
        }
    }

    @Test
    fun incompleteOrAmbiguousFeedsFailBeforeAnyRowsArePublished() {
        for (invalid in listOf(
            "[]", """["$reserve"]""", """[$config]""", """[$config,42]""", """[$config,""]""",
            """["$reserve",$config]""", """[$config,"$reserve","$reserve"]""",
            """[{},"$reserve"]""", """[$config,"$reserve"] trailing""",
        )) {
            assertThrows(Exception::class.java) { SnSubscriptionReserve.parse(invalid) }
        }
    }
}
