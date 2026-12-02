package com.v2ray.ang.handler

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.IOException
import java.io.StringReader

internal object SnSubscriptionReserve {
    const val HEADER = "X-SuperNet-Reserve-Format"
    const val FORMAT = "mixed-v1"

    fun isMainSubscription(url: HttpUrl): Boolean =
        url.encodedQuery == null && SnSubscriptionBypass.isSubscriptionUrl(url)

    private fun allowedHop(original: HttpUrl, request: Request): Boolean =
        request.header("Host") == null && SnSubscriptionBypass.isTrustedHop(original, request.url)

    fun offer(previous: List<Request>, next: Request): Request {
        val original = previous.firstOrNull()?.url ?: next.url
        val builder = next.newBuilder().removeHeader(HEADER)
        if (isMainSubscription(original) && allowedHop(original, next) && previous.all { allowedHop(original, it) }) {
            builder.header(HEADER, FORMAT)
        }
        return builder.build()
    }

    fun isMixedResponse(requests: List<Request>, status: Int, headers: Headers): Boolean {
        val values = headers.values(HEADER)
        if (values.isEmpty()) return false
        val original = requests.first().url
        if (!isMainSubscription(original)) return false
        if (values.singleOrNull() != FORMAT || status != 200 || headers["Content-Range"] != null ||
            requests.any { !allowedHop(original, it) || it.header(HEADER) != FORMAT }
        ) throw IOException("Invalid reserve subscription response")
        return true
    }

    fun validateLegacyResponse(content: String) {
        val text = content.trimStart()
        if (text.startsWith("[") && !text.startsWith("[Interface]")) {
            val rows = JsonParser.parseString(text)
            require(rows.isJsonArray && rows.asJsonArray.all { it.isJsonObject }) {
                "Unexpected profile in an unnegotiated subscription"
            }
        }
    }

    /** Preserve raw Xray JSON (including numeric precision) and keep the native URI out of log messages. */
    class Feed(val xray: List<JsonObject>, val reserve: String)

    fun parse(content: String): Feed {
        val json = JsonReader(StringReader(content)).use { reader ->
            reader.strictness = Strictness.STRICT
            val element = JsonParser.parseReader(reader)
            require(reader.peek() == JsonToken.END_DOCUMENT && element.isJsonArray) { "Invalid reserve feed" }
            element.asJsonArray
        }
        require(json.size() >= 2) { "Missing profiles in reserve feed" }
        val native = json.last()
        require(native.isJsonPrimitive && native.asJsonPrimitive.isString) { "Missing native reserve" }
        val reserve = native.asString
        require(reserve.startsWith("olcrtc://") && reserve.none { it.isISOControl() }) { "Invalid native reserve" }
        val xray = json.asList().dropLast(1).map { element ->
            require(element.isJsonObject) { "Unexpected profile type" }
            val profile = element.asJsonObject
            require(profile["inbounds"]?.isJsonArray == true && profile["outbounds"]?.isJsonArray == true &&
                profile.getAsJsonArray("outbounds").size() > 0 && profile["routing"]?.isJsonObject == true
            ) { "Incomplete Xray config" }
            profile
        }
        return Feed(xray, reserve)
    }
}
