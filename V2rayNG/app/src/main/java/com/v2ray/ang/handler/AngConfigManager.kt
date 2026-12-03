package com.v2ray.ang.handler

import android.content.Context
import android.graphics.Bitmap
import android.text.TextUtils
import com.google.gson.JsonObject
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.fmt.CustomFmt
import com.v2ray.ang.fmt.Hysteria2Fmt
import com.v2ray.ang.fmt.ShadowsocksFmt
import com.v2ray.ang.fmt.SocksFmt
import com.v2ray.ang.fmt.OlcrtcFmt
import com.v2ray.ang.fmt.TrojanFmt
import com.v2ray.ang.fmt.V2rayNFmt
import com.v2ray.ang.fmt.VlessFmt
import com.v2ray.ang.fmt.VmessFmt
import com.v2ray.ang.fmt.WireguardFmt
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.QRCodeDecoder
import com.v2ray.ang.util.Utils
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

object AngConfigManager {

    internal class ParsedProfile(
        val profile: ProfileItem,
        val rawConfig: String? = null,
    )

    // Parser mapping for different config types (lazy initialized)
    private val configFmtParsers: Map<String, (String) -> ProfileItem?> by lazy {
        mapOf(
            EConfigType.VMESS.protocolScheme to VmessFmt::parse,
            EConfigType.SHADOWSOCKS.protocolScheme to ShadowsocksFmt::parse,
            EConfigType.SOCKS.protocolScheme to SocksFmt::parse,
            EConfigType.OLCRTC.protocolScheme to OlcrtcFmt::parse,
            AppConfig.SOCKS4 to SocksFmt::parse,
            AppConfig.SOCKS5 to SocksFmt::parse,
            EConfigType.TROJAN.protocolScheme to TrojanFmt::parse,
            EConfigType.VLESS.protocolScheme to VlessFmt::parse,
            EConfigType.WIREGUARD.protocolScheme to WireguardFmt::parse,
            EConfigType.HYSTERIA2.protocolScheme to Hysteria2Fmt::parse,
            AppConfig.HY2 to Hysteria2Fmt::parse,
        )
    }

    /**
     * Shares the configuration to the clipboard.
     *
     * @param context The context.
     * @param guid The GUID of the configuration.
     * @return The result code.
     */
    fun share2Clipboard(context: Context, guid: String): Int {
        try {
            val conf = shareConfig(guid)
            if (TextUtils.isEmpty(conf)) {
                return -1
            }

            Utils.setClipboard(context, conf)

        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share config to clipboard", e)
            return -1
        }
        return 0
    }

    /**
     * Shares non-custom configurations to the clipboard.
     *
     * @param context The context.
     * @param serverList The list of server GUIDs.
     * @return The number of configurations shared.
     */
    fun shareNonCustomConfigsToClipboard(context: Context, serverList: List<String>): Int {
        try {
            val sb = StringBuilder()
            for (guid in serverList) {
                val url = shareConfig(guid)
                if (TextUtils.isEmpty(url)) {
                    continue
                }
                sb.append(url)
                sb.appendLine()
            }
            if (sb.count() > 0) {
                Utils.setClipboard(context, sb.toString())
            }
            return sb.lines().count() - 1
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share non-custom configs to clipboard", e)
            return -1
        }
    }

    /**
     * Shares the configuration as a QR code.
     *
     * @param guid The GUID of the configuration.
     * @return The QR code bitmap.
     */
    fun share2QRCode(guid: String): Bitmap? {
        try {
            val conf = shareConfig(guid)
            if (TextUtils.isEmpty(conf)) {
                return null
            }
            return QRCodeDecoder.createQRCode(conf)

        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share config as QR code", e)
            return null
        }
    }

    /**
     * Shares the full content of the configuration to the clipboard.
     *
     * @param context The context.
     * @param guid The GUID of the configuration.
     * @return The result code.
     */
    fun shareFullContent2Clipboard(context: Context, guid: String?): Int {
        try {
            if (guid == null) return -1
            val result = CoreConfigManager.getV2rayConfig(context, guid)
            if (result.status) {
                Utils.setClipboard(context, result.content)
            } else {
                return -1
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share full content to clipboard", e)
            return -1
        }
        return 0
    }

    /**
     * Shares the configuration.
     *
     * @param guid The GUID of the configuration.
     * @return The configuration string.
     */
    private fun shareConfig(guid: String): String {
        try {
            val config = MmkvManager.decodeServerConfig(guid) ?: return ""

            return config.configType.protocolScheme + when (config.configType) {
                EConfigType.VMESS -> VmessFmt.toUri(config)
                EConfigType.SHADOWSOCKS -> ShadowsocksFmt.toUri(config)
                EConfigType.SOCKS -> SocksFmt.toUri(config)
                EConfigType.OLCRTC -> OlcrtcFmt.toUri(config)
                EConfigType.VLESS -> VlessFmt.toUri(config)
                EConfigType.TROJAN -> TrojanFmt.toUri(config)
                EConfigType.WIREGUARD -> WireguardFmt.toUri(config)
                EConfigType.HYSTERIA2 -> Hysteria2Fmt.toUri(config)
                else -> {}
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to share config for GUID: $guid", e)
            return ""
        }
    }

    /**
     * Imports a batch of configurations.
     *
     * @param server The server string.
     * @param subid The subscription ID.
     * @param append Whether to append the configurations.
     * @return A pair containing the number of configurations and subscriptions imported.
     */
    fun importBatchConfig(server: String?, subid: String, append: Boolean): Pair<Int, Int> {
        return try {
            val singleLine = server?.trim()?.takeUnless { '\n' in it || '\r' in it }
            val url = singleLine?.toHttpUrlOrNull()
            if (url != null && SnSubscriptionReserve.isMainSubscription(url)) {
                val cache = findOrImportPrimarySubscription(singleLine, url) ?: return 0 to 0
                return 0 to updateConfigViaSub(cache).successCount
            }
            val configs = parseProfiles(server, subid)
            if (configs.isNotEmpty()) commitProfiles(configs, subid, append)

            var countSub = parseBatchSubscription(server)
            if (countSub <= 0) {
                countSub = parseBatchSubscription(Utils.decode(server))
            }
            if (countSub > 0) {
                updateConfigViaSubAll()
            }

            configs.size to countSub
        } catch (e: ProfileStorageException) {
            LogUtil.e(AppConfig.TAG, "Failed to store imported profiles", e)
            0 to 0
        }
    }

    @Synchronized
    private fun findOrImportPrimarySubscription(value: String, url: HttpUrl): SubscriptionCache? {
        val existing = MmkvManager.decodeSubscriptions().firstOrNull { cache ->
            cache.subscription.url.toHttpUrlOrNull()?.let { SnSubscriptionBypass.isTrustedHop(url, it) } == true
        }
        if (existing != null) return existing
        val id = Utils.getUuid().takeIf { it.isNotBlank() } ?: return null
        val item = SubscriptionItem(url = value, remarks = url.fragment?.takeIf { it.isNotBlank() } ?: "import sub")
        MmkvManager.encodeSubscription(id, item)
        return MmkvManager.decodeSubscriptions().firstOrNull { it.guid == id }
    }

    /**
     * Parses a batch of subscriptions.
     *
     * @param servers The servers string.
     * @return The number of subscriptions parsed.
     */
    private fun parseBatchSubscription(servers: String?): Int {
        try {
            if (servers == null) {
                return 0
            }

            var count = 0
            servers.lines()
                .distinct()
                .forEach { str ->
                    if (Utils.isValidSubUrl(str)) {
                        count += importUrlAsSubscription(str)
                    }
                }
            return count
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse batch subscription", e)
        }
        return 0
    }

    /**
     * Parses a batch of configurations.
     *
     * @param servers The servers string.
     * @param subid The subscription ID.
     * @return The parsed configurations in import order.
     */
    private fun parseBatchConfig(servers: String?, subid: String): List<ParsedProfile> {
        try {
            if (servers == null) {
                return emptyList()
            }
            val subItem = MmkvManager.decodeSubscription(subid)

            // Parse all configs first (no I/O during parsing)
            val configs = mutableListOf<ProfileItem>()
            val v2raynLines = mutableListOf<String>()

            servers.lines()
                .distinct()
                .reversed()
                .forEach {
                    if (it.startsWith(AppConfig.V2RAYNFMTS, ignoreCase = true)) {
                        v2raynLines.add(it)
                    } else {
                        val config = parseConfig(it, subid, subItem)
                        if (config != null) {
                            configs.add(config)
                        }
                    }
                }

            val v2raynConfigs = V2rayNFmt.parse(v2raynLines, subid)
            return (v2raynConfigs + configs).map(::ParsedProfile)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse batch config", e)
        }
        return emptyList()
    }

    /**
     * Commits parsed profiles before removing the profiles they replace.
     *
     * @param configs The parsed profiles to save.
     * @param subid The subscription ID.
     * @param append Whether to append to the existing server list.
     */
    private fun commitProfiles(
        configs: List<ParsedProfile>,
        subid: String,
        append: Boolean,
    ) {
        val keyToProfile = linkedMapOf<String, ProfileItem>()
        val rawConfigs = mutableMapOf<String, String>()

        configs.forEach { parsed ->
            val key = Utils.getUuid()
            keyToProfile[key] = parsed.profile
            parsed.rawConfig?.let { raw -> rawConfigs[key] = raw }
        }

        MmkvManager.saveServerProfiles(
            profiles = keyToProfile,
            rawConfigs = rawConfigs,
            subscriptionId = subid,
            append = append,
        )
    }

    /**
     * Parses a custom configuration server.
     *
     * @param server The server string.
     * @param subid The subscription ID.
     * @return The parsed custom profiles with their raw configurations.
     */
    private fun parseCustomConfigServer(server: String?, subid: String): List<ParsedProfile> {
        if (server == null) {
            return emptyList()
        }
        if (server.contains("inbounds")
            && server.contains("outbounds")
            && server.contains("routing")
        ) {
            try {
                val serverList: Array<Any> =
                    JsonUtil.fromJson(server, Array<Any>::class.java) ?: arrayOf()

                if (serverList.isNotEmpty()) {
                    return serverList.reversed().map { srv ->
                        val config = CustomFmt.parse(JsonUtil.toJson(srv))
                        config.subscriptionId = subid
                        config.description = generateDescription(config)
                        ParsedProfile(
                            profile = config,
                            rawConfig = JsonUtil.toJsonPretty(srv) ?: "",
                        )
                    }
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to parse custom config server JSON array", e)
            }

            try {
                // For compatibility
                val config = CustomFmt.parse(server)
                config.subscriptionId = subid
                config.description = generateDescription(config)
                return listOf(ParsedProfile(config, server))
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to parse custom config server as single config", e)
            }
            return emptyList()
        } else if (server.startsWith("[Interface]") && server.contains("[Peer]")) {
            try {
                val config = WireguardFmt.parseWireguardConfFile(server)
                config.subscriptionId = subid
                config.description = generateDescription(config)
                return listOf(ParsedProfile(config, server))
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to parse WireGuard config file", e)
            }
            return emptyList()
        } else {
            return emptyList()
        }
    }

    /**
     * Parses the configuration from a QR code or string.
     * Only parses and returns ProfileItem, does not save.
     *
     * @param str The configuration string.
     * @param subid The subscription ID.
     * @param subItem The subscription item.
     * @return The parsed ProfileItem or null if parsing fails or filtered out.
     */
    private fun parseConfig(
        str: String?,
        subid: String,
        subItem: SubscriptionItem?
    ): ProfileItem? {
        try {
            if (str == null || TextUtils.isEmpty(str)) {
                return null
            }

            val config = configFmtParsers.firstNotNullOfOrNull { (scheme, parser) ->
                if (str.startsWith(scheme)) parser(str) else null
            }

            if (config == null) {
                return null
            }

            // Apply filter
            if (subItem?.filter.isNotNullEmpty() && config.remarks.isNotNullEmpty()) {
                val matched = Regex(pattern = subItem?.filter.orEmpty())
                    .containsMatchIn(input = config.remarks)
                if (!matched) return null
            }

            config.subscriptionId = subid
            config.description = generateDescription(config)

            return config
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to parse config", e)
            return null
        }
    }

    /** Parse the entire negotiated batch before publishing either kind of profile. */
    internal fun parseReserveProfiles(content: String, snapshot: SubscriptionCache): List<ParsedProfile> {
        val feed = SnSubscriptionReserve.parse(content)
        val reserve = requireNotNull(nativeReserve(feed.reserve)) { "Invalid native reserve profile" }
        return parseXrayProfiles(feed.xray, reserve, snapshot)
    }

    private fun nativeReserve(uri: String): ProfileItem? =
        OlcrtcFmt.parse(uri)?.takeIf { it.olcrtcKeyHex.orEmpty().matches(Regex("[0-9a-fA-F]{64}")) }

    private fun parseXrayProfiles(xray: List<JsonObject>, reserve: ProfileItem?, snapshot: SubscriptionCache): List<ParsedProfile> {
        val filter = snapshot.subscription.filter.orEmpty()
        return buildList {
            // saveServerProfiles prepends each row. Insert the advertised last row first.
            if (reserve != null && (filter.isEmpty() || reserve.remarks.isBlank() || Regex(filter).containsMatchIn(reserve.remarks))) {
                reserve.subscriptionId = snapshot.guid
                reserve.description = generateDescription(reserve)
                add(ParsedProfile(reserve))
            }
            for (objectValue in xray.asReversed()) {
                val raw = objectValue.toString()
                val profile = CustomFmt.parse(raw)
                profile.subscriptionId = snapshot.guid
                profile.description = generateDescription(profile)
                add(ParsedProfile(profile, raw))
            }
        }
    }

    /**
     * Updates the configuration via all subscriptions.
     *
     * @return Detailed result of the subscription update operation.
     */
    fun updateConfigViaSubAll(): SubscriptionUpdateResult {
        return try {
            val subscriptions = MmkvManager.decodeSubscriptions()
            subscriptions.fold(SubscriptionUpdateResult()) { acc, subscription ->
                acc + updateConfigViaSub(subscription)
            }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to update config via all subscriptions", e)
            SubscriptionUpdateResult()
        }
    }

    /**
     * Updates the configuration via a subscription.
     *
     * @param cache The subscription item.
     * @return Subscription update result.
     */
    fun updateConfigViaSub(cache: SubscriptionCache): SubscriptionUpdateResult {
        val snapshot = cache.copy(subscription = cache.subscription.copy())
        try {
            // Check if disabled
            if (!snapshot.subscription.enabled) {
                return SubscriptionUpdateResult(skipCount = 1)
            }

            // Validate subscription info
            if (TextUtils.isEmpty(snapshot.guid)
                || TextUtils.isEmpty(snapshot.subscription.remarks)
                || TextUtils.isEmpty(snapshot.subscription.url)
            ) {
                return SubscriptionUpdateResult(skipCount = 1)
            }

            val url = HttpUtil.toIdnUrl(snapshot.subscription.url)
            if (!Utils.isValidUrl(url)) {
                return SubscriptionUpdateResult(failureCount = 1)
            }
            if (!snapshot.subscription.allowInsecureUrl) {
                if (!Utils.isValidSubUrl(url)) {
                    return SubscriptionUpdateResult(failureCount = 1)
                }
            }
            LogUtil.i(AppConfig.TAG, "Fetching subscription")
            val response = fetchSubscription(snapshot, url) ?: return SubscriptionUpdateResult(failureCount = 1)
            val main = url.toHttpUrlOrNull()?.takeIf(SnSubscriptionReserve::isMainSubscription)
            val ordinary = if (main != null && response.bypassHeaders != null && !response.mixedReserve) {
                SnSubscriptionReserve.ordinaryXrayConfigs(response.content)
            } else null
            var reserveGranted = response.mixedReserve
            val configs = when {
                response.mixedReserve -> parseReserveProfiles(response.content, snapshot)
                main != null && ordinary != null -> {
                    val companion = fetchSubscription(snapshot, SnSubscriptionReserve.companionUrl(main).toString(), main)
                    val grant = companion?.companionGrant
                    val reserve = (grant as? SnSubscriptionReserve.Grant.Active)?.let { nativeReserve(it.uri) }
                    reserveGranted = reserve != null
                    if (reserve == null && grant != SnSubscriptionReserve.Grant.Absent) {
                        // A transient failure cannot revoke a working reserve or confirm an unmarked URI.
                        if (ordinary.advertisedNative || hasStoredReserve(snapshot.guid)) return SubscriptionUpdateResult(failureCount = 1)
                        LogUtil.w(AppConfig.TAG, "No confirmed reserve for subscription group ${snapshot.guid}")
                    }
                    parseXrayProfiles(ordinary.xray, reserve, snapshot)
                }
                else -> {
                    if (main != null) SnSubscriptionReserve.validateLegacyResponse(response.content)
                    parseProfiles(response.content, snapshot.guid)
                }
            }
            if (configs.isEmpty()) return SubscriptionUpdateResult(failureCount = 1)
            val nativeCount = configs.count { it.profile.configType == EConfigType.OLCRTC }
            if (main != null && response.bypassHeaders == null && (nativeCount != 0 || hasStoredReserve(snapshot.guid))) {
                return SubscriptionUpdateResult(failureCount = 1)
            }

            val migrate = (response.mixedReserve || ordinary != null) && nativeCount != 0
            val applied = MmkvManager.applySubscriptionRefresh(snapshot, response.bypassHeaders, migrate) {
                commitProfiles(configs, snapshot.guid, append = false)
            }
            if (!applied) return SubscriptionUpdateResult(skipCount = 1)
            if (response.bypassHeaders != null) {
                MessageHelper.sendSubscriptionRoutingChange(
                    AngApplication.application, AppConfig.MSG_SUBSCRIPTION_ROUTING_UPDATED, snapshot.guid,
                )
            }
            val source = when {
                response.mixedReserve -> "mixed"
                ordinary != null -> "companion"
                else -> "standard"
            }
            val filterNote = if (reserveGranted && nativeCount == 0) ", filtered" else ""
            LogUtil.i(AppConfig.TAG, "Subscription updated: ${configs.size} configs, reserve=$nativeCount ($source$filterNote)")
            return SubscriptionUpdateResult(configCount = configs.size, successCount = 1)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Subscription update failed (${e.javaClass.simpleName})")
            return SubscriptionUpdateResult(failureCount = 1)
        }
    }

    private fun hasStoredReserve(groupId: String): Boolean =
        MmkvManager.decodeServerList(groupId).any { MmkvManager.decodeServerConfig(it)?.configType == EConfigType.OLCRTC }

    private fun fetchSubscription(snapshot: SubscriptionCache, url: String, companionFor: HttpUrl? = null): HttpUtil.SubscriptionResponse? {
        val direct = UrlContentRequest(url = url, userAgent = snapshot.subscription.userAgent, requestHeaders = snapshot.subscription.requestHeaders)
        val proxied = direct.copy(
            httpPort = SettingsManager.getHttpPort(),
            proxyUsername = SettingsManager.getSocksUsername(),
            proxyPassword = SettingsManager.getSocksPassword(),
        )
        for (request in listOf(proxied, direct)) {
            try {
                val response = HttpUtil.getUrlContentWithUserAgent(request, companionFor)
                if (response.content.isNotEmpty() || response.companionGrant != null) return response
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "Subscription fetch failed (${e.javaClass.simpleName})")
            }
        }
        return null
    }

    /**
     * Removes invalid server configurations for a subscription.
     *
     * @param subId The subscription ID.
     */
    fun removeInvalidServer(subId: String) {
        val serverList = MmkvManager.decodeServerList(subId)
        val invalidServers = serverList.filter {
            val aff = MmkvManager.decodeServerAffiliationInfo(it)
            aff != null && aff.testDelayMillis < 0L
        }
        MmkvManager.removeServers(invalidServers, subId)
    }

    /**
     * Sorts servers by test results for a subscription.
     *
     * @param subId The subscription ID.
     */
    fun sortByTestResultsForSub(subId: String) {
        val serverList = MmkvManager.decodeServerList(subId)
        if (serverList.isEmpty()) return

        val sorted = serverList
            .map { guid ->
                val delay =
                    MmkvManager.decodeServerAffiliationInfo(guid)?.testDelayMillis ?: 0L
                guid to if (delay <= 0L) Long.MAX_VALUE else delay
            }
            .sortedBy { it.second }
            .map { it.first }
            .toMutableList()
        MmkvManager.encodeServerList(sorted, subId)
    }

    private fun parseProfiles(server: String?, subid: String): List<ParsedProfile> =
        parseBatchConfig(Utils.decode(server), subid)
            .ifEmpty { parseBatchConfig(server, subid) }
            .ifEmpty { parseCustomConfigServer(server, subid) }

    /**
     * Imports a URL as a subscription.
     *
     * @param url The URL.
     * @return The number of subscriptions imported.
     */
    private fun importUrlAsSubscription(url: String): Int {
        val subscriptions = MmkvManager.decodeSubscriptions()
        subscriptions.forEach {
            if (it.subscription.url == url) {
                return 0
            }
        }
        val uri = URI(Utils.fixIllegalUrl(url))
        val subItem = SubscriptionItem()
        subItem.remarks = uri.fragment ?: "import sub"
        subItem.url = url
        MmkvManager.encodeSubscription("", subItem)
        return 1
    }

    /** Generates a description for the profile.
     *
     * @param profile The profile item.
     * @return The generated description.
     */
    fun generateDescription(profile: ProfileItem): String {
        // Hide xxx:xxx:***/xxx.xxx.xxx.***
        val server = profile.server
        val port = profile.serverPort
        if (server.isNullOrBlank() && port.isNullOrBlank()) return ""

        val addrPart = server?.let {
            if (it.contains(":"))
                it.split(":").take(2).joinToString(":", postfix = ":***")
            else
                it.split('.').dropLast(1).joinToString(".", postfix = ".***")
        } ?: ""

        return "$addrPart : ${port ?: ""}"
    }
}
