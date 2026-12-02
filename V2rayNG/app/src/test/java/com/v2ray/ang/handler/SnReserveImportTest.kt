package com.v2ray.ang.handler

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SnReserveImportTest {
    private val group = SubscriptionCache("personal", SubscriptionItem())
    private val primary = """{"remarks":"primary","inbounds":[],"outbounds":[{"protocol":"freedom","tag":"direct"}],"routing":{"rules":[{"outboundTag":"direct","domain":["example.org"]}]},"extension":9007199254740993}"""
    private val key = "ab".repeat(32)

    private fun content(room: Long, hex: String = key) = JsonArray().apply {
        add(JsonParser.parseString(primary))
        add("olcrtc://mtslink?vp8channel@https://my.mts-link.ru/j/1/$room#$hex\$reserve")
    }.toString()

    @Test
    fun importAndRotationCreateNativeProfilesAlongsideUnmodifiedConfig() {
        for (room in listOf(42L, 74L)) {
            val rows = AngConfigManager.parseReserveProfiles(content(room), group)
            assertEquals(listOf(EConfigType.OLCRTC, EConfigType.CUSTOM), rows.map { it.profile.configType })
            assertEquals(listOf("personal", "personal"), rows.map { it.profile.subscriptionId })
            val reserve = rows.first()
            assertEquals("reserve", reserve.profile.remarks)
            assertEquals("https://my.mts-link.ru/j/1/$room", reserve.profile.olcrtcRoomId)
            assertEquals(key, reserve.profile.olcrtcKeyHex)
            assertNull(reserve.rawConfig)
            assertEquals(primary, rows.last().rawConfig)
            assertEquals("primary", rows.last().profile.remarks)
        }
    }

    @Test
    fun invalidKeyRejectsTheEntireBatchAndAnExistingNameFilterIsRespected() {
        assertThrows(IllegalArgumentException::class.java) {
            AngConfigManager.parseReserveProfiles(content(42, "bad"), group)
        }
        val filtered = group.copy(subscription = group.subscription.copy(filter = "^other$"))
        assertEquals(listOf(EConfigType.CUSTOM), AngConfigManager.parseReserveProfiles(content(42), filtered).map { it.profile.configType })
    }
}
