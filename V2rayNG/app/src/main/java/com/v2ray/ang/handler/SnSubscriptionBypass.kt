package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.SubscriptionItem
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import java.io.IOException

internal object SnSubscriptionBypass {
    const val HEADER = "X-SuperNet-Bypass-Packages"

    private val subscriptionPath = Regex("/sub/[A-Za-z0-9._~=-]+/?")
    private val packageSegment = Regex("[A-Za-z][A-Za-z0-9_]*")

    fun isSubscriptionUrl(url: HttpUrl): Boolean =
        url.isHttps && url.host == "panel.supernet-tech.ru" && url.port == 443 &&
            url.username.isEmpty() && url.password.isEmpty() && subscriptionPath.matches(url.encodedPath) &&
            "1" !in url.queryParameterValues("sn_android_reserve")

    /** Only redirects that keep the original subscription may deliver its application rules. */
    fun isTrustedHop(original: HttpUrl, destination: HttpUrl): Boolean =
        isSubscriptionUrl(original) && isSubscriptionUrl(destination) &&
            original.encodedPath.trimEnd('/') == destination.encodedPath.trimEnd('/') &&
            original.encodedQuery == destination.encodedQuery

    /** Null indicates an untrusted delivery. An empty list is authoritative only on a trusted response. */
    fun responseHeaders(requests: List<Request>, status: Int, headers: Headers): List<String>? {
        val original = requests.first().url
        if (!isSubscriptionUrl(original)) return null
        if (status != 200 || headers["Content-Range"] != null) throw IOException("Incomplete subscription response")
        if (requests.any { !isTrustedHop(original, it.url) || it.header("Host") != null }) return null
        return headers.values(HEADER)
    }

    fun packagesForRefresh(current: SubscriptionItem, headers: List<String>?): Set<String>? {
        if (headers != null) return parseHeaders(headers)
        if (currentPackages(current).isNotEmpty()) throw IOException("Untrusted response for managed subscription")
        return null
    }

    /** Only called with values from a fully trusted response. A missing header revokes the list. */
    fun parseHeaders(values: List<String>): Set<String>? {
        if (values.isEmpty()) return null
        val value = values.singleOrNull() ?: throw IOException("Duplicate application rules header")
        if (value.length > 4096) throw IOException("Application rules header too large")

        val packages = linkedSetOf<String>()
        for (entry in value.split(',')) {
            val name = entry.trim(' ', '\t')
            if ('.' !in name || name.split('.').any { !packageSegment.matches(it) }) {
                throw IOException("Invalid Android package name")
            }
            if (!packages.add(name)) throw IOException("Duplicate Android package name")
            if (packages.size > 256) throw IOException("Too many Android packages")
        }
        return packages
    }

    fun currentPackages(item: SubscriptionItem): Set<String> {
        val packages = item.subscriptionBypassPackages ?: return emptySet()
        val url = item.url.toHttpUrlOrNull() ?: return emptySet()
        if (!isSubscriptionUrl(url) || item.subscriptionBypassSourceHash != hash(item.url)) return emptySet()
        return packages
    }

    fun withPackages(item: SubscriptionItem, packages: Set<String>?): SubscriptionItem =
        item.copy(
            subscriptionBypassPackages = packages,
            subscriptionBypassSourceHash = packages?.let { hash(item.url) },
        )

    private fun hash(url: String) = url.encodeUtf8().sha256().hex()
}
