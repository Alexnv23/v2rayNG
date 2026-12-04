package com.v2ray.ang.ui.perappproxy

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.AppInfo
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.dto.entities.PerAppProxySettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.AppSelection
import com.v2ray.ang.ui.base.BaseViewModel
import com.v2ray.ang.util.AppManagerUtil
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator

/**
 * ViewModel for PerAppProxy screen.
 * Holds all UI state and business logic.
 */
class PerAppProxyViewModel(application: Application) : BaseViewModel(application) {

    private val _settings = MutableStateFlow<PerAppProxySettings?>(null)
    val settings: StateFlow<PerAppProxySettings?> = _settings.asStateFlow()
    private val _canUseSubscription = MutableStateFlow(false)
    val canUseSubscription: StateFlow<Boolean> = _canUseSubscription.asStateFlow()
    private var lastWrite: Job? = null

    // UI states
    private val _displayedApps = MutableStateFlow<List<AppInfo>>(emptyList())
    val displayedApps: StateFlow<List<AppInfo>> = _displayedApps.asStateFlow()

    // Cached full list for filtering
    private var appsAll: List<AppInfo>? = null
    private var currentQuery = ""
    private var isAppListLoading = false
    private var reloadPending = false

    // Blacklist operations
    fun toggle(packageName: String) {
        editSettings { settings ->
            val packages = settings.packages
            settings.copy(packages = if (packageName in packages) packages - packageName else packages + packageName)
        }
    }

    private fun selectedVpnGuid(): String? {
        return if (SettingsManager.isVpnMode() && !SettingsManager.isRootMode()) MmkvManager.getSelectServer() else null
    }

    fun useSubscriptionSettings() = editSettings { null }

    private fun editSettings(transform: (PerAppProxySettings) -> PerAppProxySettings?) {
        val previousWrite = lastWrite
        lastWrite = viewModelScope.launch {
            previousWrite?.join()
            val current = _settings.value ?: return@launch
            try {
                val updated = withContext(Dispatchers.Default) { transform(current) }
                val effective = withContext(Dispatchers.IO) {
                    check(MmkvManager.writeManualPerAppSettings(updated)) { "Settings write failed" }
                    updated ?: SettingsManager.perAppProxySettings(selectedVpnGuid())
                }
                _settings.value = effective
                if (effective != current) SettingsChangeManager.makeRestartService()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "PerAppProxy: failed to save settings", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    suspend fun awaitPendingEdits() {
        lastWrite?.join()
    }

    // Per‑app proxy switch
    fun setPerAppProxyEnabled(enabled: Boolean) {
        editSettings { it.copy(enabled = enabled) }
    }

    fun setBypassAppsEnabled(enabled: Boolean) {
        editSettings { it.copy(bypass = enabled) }
    }

    // Load and filter apps
    fun loadApps(context: Context) {
        if (isAppListLoading) {
            // A refresh can finish after this load reads the old subscription rules.
            reloadPending = true
            return
        }

        val applicationContext = context.applicationContext
        isAppListLoading = true
        launchLoading {
            try {
                val observedWrite = lastWrite
                observedWrite?.join()
                val (settings, hasSubscriptionRules) = withContext(Dispatchers.IO) {
                    val guid = selectedVpnGuid()
                    val automatic = SettingsManager.subscriptionPerAppSettings(guid)
                    MmkvManager.effectivePerAppSettings(automatic) to automatic.enabled
                }
                _canUseSubscription.value = hasSubscriptionRules
                if (lastWrite === observedWrite) _settings.value = settings
                val apps = appsAll ?: withContext(Dispatchers.IO) {
                    AppManagerUtil.loadNetworkAppList(applicationContext)
                }
                appsAll = withContext(Dispatchers.Default) { sortApps(apps) }
                _displayedApps.value = applyFilter(currentQuery)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.ANG_PACKAGE, "Error loading apps", e)
                toastError(R.string.toast_failure)
            } finally {
                isAppListLoading = false
                if (reloadPending) {
                    reloadPending = false
                    loadApps(applicationContext)
                }
            }
        }
    }

    fun filterApps(query: String) {
        currentQuery = query
        _displayedApps.value = applyFilter(query)
    }

    private fun applyFilter(query: String): List<AppInfo> {
        val apps = appsAll ?: return emptyList()
        if (query.isEmpty()) return apps

        return apps.filter {
            it.appName.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
        }
    }

    private fun sortApps(apps: List<AppInfo>): List<AppInfo> {
        val collator = Collator.getInstance()
        val selectedPackages = _settings.value?.packages.orEmpty()
        return apps.sortedWith { p1, p2 ->
            val s1 = p1.packageName in selectedPackages
            val s2 = p2.packageName in selectedPackages
            when {
                s1 && !s2 -> -1
                !s1 && s2 -> 1
                p1.isSystemApp && !p2.isSystemApp -> 1
                !p1.isSystemApp && p2.isSystemApp -> -1
                else -> collator.compare(p1.appName, p2.appName)
            }
        }
    }

    // Bulk actions
    fun selectAll() {
        val visible = _displayedApps.value.map { it.packageName }
        editSettings { settings ->
            val selected = settings.packages
            val packages = if (selected.containsAll(visible)) selected - visible.toSet() else selected + visible
            settings.copy(enabled = true, packages = packages)
        }
    }

    fun invertSelection() {
        val packageNames = _displayedApps.value.map { it.packageName }
        editSettings { it.copy(enabled = true, packages = AppSelection.invert(it.packages, packageNames)) }
    }

    fun selectProxyAppAuto(context: Context) {
        val applicationContext = context.applicationContext
        launchLoading {
            val url = AppConfig.ANDROID_PACKAGE_NAME_LIST_URL
            var content = withContext(Dispatchers.IO) {
                HttpUtil.getUrlContent(
                    UrlContentRequest(
                        url = url,
                        timeout = 5000
                    )
                )
            }
            if (content.isNullOrEmpty()) {
                val proxyUsername = SettingsManager.getSocksUsername()
                val proxyPassword = SettingsManager.getSocksPassword()
                val httpPort = SettingsManager.getHttpPort()
                content = withContext(Dispatchers.IO) {
                    HttpUtil.getUrlContent(
                        UrlContentRequest(
                            url = url,
                            timeout = 5000,
                            httpPort = httpPort,
                            proxyUsername = proxyUsername,
                            proxyPassword = proxyPassword
                        )
                    )
                } ?: ""
            }
            applyProxyAppList(
                content = content,
                context = applicationContext,
                forceGoogleApps = true
            )
        }
    }

    fun importProxyApp(content: String?, context: Context) {
        if (content.isNullOrEmpty()) return

        val applicationContext = context.applicationContext
        launchLoading {
            applyProxyAppList(
                content = content,
                context = applicationContext,
                forceGoogleApps = false
            )
        }
    }

    fun exportProxyApp(): String {
        val settings = _settings.value ?: return ""
        return buildString {
            append(settings.bypass)
            settings.packages.forEach { packageName ->
                append(System.lineSeparator())
                append(packageName)
            }
        }
    }

    private suspend fun applyProxyAppList(content: String, context: Context, forceGoogleApps: Boolean) {
        val installedApps = appsAll ?: return

        try {
            val proxyAppList = if (content.isEmpty()) {
                withContext(Dispatchers.IO) {
                    Utils.readTextFromAssets(context, "proxy_package_name")
                }
            } else content
            if (proxyAppList.isNullOrEmpty()) return

            editSettings { settings ->
                val packages = AppSelection.fromProxyList(
                    packageNames = installedApps.map { it.packageName },
                    proxyAppList = proxyAppList,
                    bypassApps = settings.bypass,
                    forceGoogleApps = forceGoogleApps
                )
                settings.copy(enabled = true, packages = packages)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Error selecting proxy app", e)
        }
    }
}
