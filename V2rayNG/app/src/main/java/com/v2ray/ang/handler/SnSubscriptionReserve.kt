package com.v2ray.ang.handler

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import java.io.IOException
import java.io.StringReader

internal object SnSubscriptionReserve {
    const val HEADER = "X-SuperNet-Reserve-Format"
    const val FORMAT = "mixed-v1"
    const val COMPANION = "X-SuperNet-Reserve-Companion"
    private const val STATE = "X-SuperNet-Reserve-State"

    sealed interface Grant {
        class Active(val uri: String) : Grant
        data object Absent : Grant
        data object Unconfirmed : Grant
    }

    fun companionUrl(main: HttpUrl): HttpUrl {
        require(isMainSubscription(main)) { "Invalid main subscription" }
        return main.newBuilder().fragment(null).encodedQuery("sn_android_reserve=1").build()
    }

    fun companionRequest(main: HttpUrl, request: Request): Request {
        val destination = request.url
        if (request.header("Host") != null || destination.encodedQuery != "sn_android_reserve=1" ||
            !SnSubscriptionBypass.isTrustedHop(main, destination.newBuilder().query(null).build())
        ) throw IOException("Untrusted reserve destination")
        return request.newBuilder().removeHeader(HEADER).header(COMPANION, "1").build()
    }

    /** Only the authenticated, same-token companion response can grant or withdraw this reserve. */
    fun companionGrant(code: Int, headers: Headers, content: String): Grant {
        if (headers["Content-Range"] != null) throw IOException("Incomplete reserve response")
        val state = headers.values(STATE)
        if (code == 204 && state == listOf("absent") && content.isEmpty()) return Grant.Absent
        if (code != 200 || state.isNotEmpty() || content.length > 16384) throw IOException("Unknown reserve state")
        val titles = headers.values("profile-title")
        if (titles != listOf("SuperNet-Reserve")) return Grant.Unconfirmed
        val decoded = content.trim().decodeBase64()?.utf8() ?: throw IOException("Invalid encoded reserve")
        val uri = decoded.trimEnd('\r', '\n')
        if (!uri.startsWith("olcrtc://") || uri.any { it.isISOControl() }) throw IOException("Invalid reserve profile")
        return Grant.Active(uri)
    }

    fun isMainSubscription(url: HttpUrl): Boolean =
        url.encodedQuery == null && SnSubscriptionBypass.isSubscriptionUrl(url)

    private fun allowedHop(original: HttpUrl, request: Request): Boolean =
        request.header("Host") == null && SnSubscriptionBypass.isTrustedHop(original, request.url)

    fun offer(previous: List<Request>, next: Request): Request {
        val original = previous.firstOrNull()?.url ?: next.url
        val builder = next.newBuilder().removeHeader(HEADER).removeHeader(COMPANION)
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

    private fun strictJson(content: String): JsonElement =
        JsonReader(StringReader(content)).use { reader ->
            reader.strictness = Strictness.STRICT
            val element = JsonParser.parseReader(reader)
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Invalid reserve feed" }
            element
        }

    private fun isFullConfig(element: JsonElement): Boolean {
        if (!element.isJsonObject) return false
        val profile = element.asJsonObject
        return profile["inbounds"]?.isJsonArray == true && profile["outbounds"]?.isJsonArray == true &&
            profile.getAsJsonArray("outbounds").size() > 0 && profile["routing"]?.isJsonObject == true
    }

    /** A legacy full-JSON feed omits the native protocol. Native URI lists use the normal importer. */
    class Ordinary(val xray: List<JsonObject>, val advertisedNative: Boolean)

    fun ordinaryXrayConfigs(content: String): Ordinary? {
        val text = content.trimStart()
        if (text.startsWith("[Interface]") || !(text.startsWith("[") || text.startsWith("{"))) return null
        val value = strictJson(text)
        val rows = if (value.isJsonArray) value.asJsonArray.asList() else listOf(value)
        val last = rows.lastOrNull() ?: return null
        val advertised = last.isJsonPrimitive && last.asJsonPrimitive.isString && last.asString.startsWith("olcrtc://")
        val ordinary = if (advertised) rows.dropLast(1) else rows
        if (ordinary.none(::isFullConfig) && !advertised) return null
        require(ordinary.isNotEmpty() && ordinary.all(::isFullConfig)) { "Incomplete Xray subscription" }
        // A URI without its negotiated response header never enters storage from this body.
        return Ordinary(ordinary.map { it.asJsonObject }, advertised)
    }

    fun parse(content: String): Feed {
        val element = strictJson(content)
        require(element.isJsonArray) { "Invalid mixed subscription" }
        val json = element.asJsonArray
        require(json.size() >= 2) { "Missing profiles in reserve feed" }
        val native = json.last()
        require(native.isJsonPrimitive && native.asJsonPrimitive.isString) { "Missing native reserve" }
        val reserve = native.asString
        require(reserve.startsWith("olcrtc://") && reserve.none { it.isISOControl() }) { "Invalid native reserve" }
        val xray = json.asList().dropLast(1).map { row ->
            require(isFullConfig(row)) { "Incomplete Xray config" }
            row.asJsonObject
        }
        return Feed(xray, reserve)
    }
}
