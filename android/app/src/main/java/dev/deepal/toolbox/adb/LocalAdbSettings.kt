package dev.deepal.toolbox.adb

import android.content.Context
import dev.deepal.toolbox.prefs.ToolboxPreferences

/**
 * 全局共享的本机 ADB 连接偏好（所有工具与页面共用一套端口与无线调试记录）。
 */
object LocalAdbSettings {
    private const val KEY_PORT = "port"
    private const val KEY_WIRELESS_ENABLED = "wireless_enabled"
    private const val KEY_WIRELESS_CONNECT_PORT = "wireless_connect_port"
    private const val KEY_WIRELESS_HOST = "wireless_host"

    fun getPort(context: Context): Int {
        val raw = runCatching {
            ToolboxPreferences.localAdb(context.applicationContext)
                .getInt(KEY_PORT, LocalAdbPolicy.DEFAULT_PORT)
        }.getOrDefault(LocalAdbPolicy.DEFAULT_PORT)
        return raw.takeIf { it in 1..65535 } ?: LocalAdbPolicy.DEFAULT_PORT
    }

    fun setPort(context: Context, port: Int): Boolean {
        val normalized = port.takeIf { it in 1..65535 } ?: return false
        return runCatching {
            ToolboxPreferences.localAdb(context.applicationContext).edit()
                .putInt(KEY_PORT, normalized)
                .commit()
        }.getOrDefault(false)
    }

    fun isWirelessEnabled(context: Context): Boolean = runCatching {
        ToolboxPreferences.localAdb(context.applicationContext)
            .getBoolean(KEY_WIRELESS_ENABLED, false)
    }.getOrDefault(false)

    fun setWirelessEnabled(context: Context, enabled: Boolean): Boolean = runCatching {
        ToolboxPreferences.localAdb(context.applicationContext).edit()
            .putBoolean(KEY_WIRELESS_ENABLED, enabled)
            .commit()
    }.getOrDefault(false)

    fun getWirelessConnectPort(context: Context): Int {
        val raw = runCatching {
            ToolboxPreferences.localAdb(context.applicationContext)
                .getInt(KEY_WIRELESS_CONNECT_PORT, 0)
        }.getOrDefault(0)
        return if (raw in 1..65535) raw else 0
    }

    fun setWirelessConnectPort(context: Context, port: Int): Boolean {
        val normalized = if (port in 1..65535) port else 0
        return runCatching {
            ToolboxPreferences.localAdb(context.applicationContext).edit()
                .putInt(KEY_WIRELESS_CONNECT_PORT, normalized)
                .commit()
        }.getOrDefault(false)
    }

    fun getWirelessHost(context: Context): String = runCatching {
        ToolboxPreferences.localAdb(context.applicationContext)
            .getString(KEY_WIRELESS_HOST, "")
            .orEmpty()
            .trim()
    }.getOrDefault("")

    fun setWirelessHost(context: Context, host: String): Boolean = runCatching {
        ToolboxPreferences.localAdb(context.applicationContext).edit()
            .putString(KEY_WIRELESS_HOST, host.trim())
            .commit()
    }.getOrDefault(false)

    fun clearWirelessEndpoint(context: Context): Boolean = runCatching {
        ToolboxPreferences.localAdb(context.applicationContext).edit()
            .putBoolean(KEY_WIRELESS_ENABLED, false)
            .putInt(KEY_WIRELESS_CONNECT_PORT, 0)
            .putString(KEY_WIRELESS_HOST, "")
            .commit()
    }.getOrDefault(false)
}
