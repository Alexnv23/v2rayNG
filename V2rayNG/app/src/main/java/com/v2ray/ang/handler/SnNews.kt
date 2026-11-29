package com.v2ray.ang.handler

import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.IOException

data class SnBulletin(val id: String, val title: String, val text: String)

data class SnInbox(
    val items: List<SnBulletin> = emptyList(),
    val readIds: Set<String> = emptySet(),
) {
    val hasUnread: Boolean get() = items.any { it.id !in readIds }
    fun read(id: String): SnInbox =
        if (id in readIds || items.none { it.id == id }) this else copy(readIds = readIds + id)
}

object SnNews {
    const val RELEASE_ID = "release-1.3.14"

    fun withRelease(items: List<SnBulletin>, release: SnBulletin): List<SnBulletin> =
        items.filterNot { it.id == release.id } + release


    private const val FEED = "https://lk.supernet-tech.ru/static/supernet-news.json"
    private const val CACHE = "sn_news_feed_v1"
    private const val LIMIT = 65536
    private val validId = Regex("[A-Za-z0-9_-]{1,80}")

    // null means a failed response. An empty array deliberately withdraws all bulletins.
    internal fun parse(raw: String): List<SnBulletin>? = runCatching {
        val feed = JsonParser.parseString(raw).asJsonObject
        require(feed["schema"].asInt == 1)
        val items = feed["items"].asJsonArray
        require(items.size() <= 25)
        val seen = mutableSetOf<String>()
        items.map { entry ->
            val item = entry.asJsonObject
            fun field(key: String): String {
                val value = item.getAsJsonPrimitive(key)
                require(value.isString)
                return value.asString.trim()
            }
            val id = field("id")
            val title = field("title")
            val text = field("text")
            require(validId.matches(id) && seen.add(id) && title.length in 1..100 && text.length in 1..1200)
            SnBulletin(id, title, text)
        }
    }.getOrNull()

    fun cached(): String? = MmkvManager.decodeSettingsString(CACHE)
    fun save(raw: String) = MmkvManager.encodeSettings(CACHE, raw)
    fun isRead(id: String) = MmkvManager.decodeSettingsBool("sn_news_read_$id", false)
    fun markRead(id: String) = MmkvManager.encodeSettings("sn_news_read_$id", true)

    fun fetch(viaCore: Boolean): String? = try {
        SnNet.request(FEED, viaCore) { conn ->
            conn.connectTimeout = 6000
            conn.readTimeout = 6000
            conn.useCaches = false
            if (conn.responseCode != 200) return@request null
            conn.inputStream.use { stream ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                var count = stream.read(buffer)
                while (count != -1) {
                    if (out.size() + count > LIMIT) throw IOException("Oversized news feed")
                    out.write(buffer, 0, count)
                    count = stream.read(buffer)
                }
                out.toString("UTF-8")
            }
        }
    } catch (_: IOException) {
        null
    }
}
