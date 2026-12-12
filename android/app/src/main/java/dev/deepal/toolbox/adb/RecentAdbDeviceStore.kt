package dev.deepal.toolbox.adb

import android.content.Context
import android.content.SharedPreferences
import dev.deepal.toolbox.prefs.ToolboxPreferences
import org.json.JSONArray
import org.json.JSONObject

/** 最近使用的 ADB 设备。仅保存连接地址和显示信息，绝不保存密码、配对码或密钥。 */
data class RecentAdbDevice(
    val host: String,
    val port: Int,
    val mode: AdbMode,
    val label: String = "",
    val lastConnectedAt: Long
) {
    init {
        require(host.isNotBlank()) { "设备地址不能为空。" }
        require(port in 1..65535) { "设备端口无效。" }
        require(label.length <= 80) { "设备名称过长。" }
        require(lastConnectedAt >= 0L) { "连接时间无效。" }
    }

    val key: String get() = "${mode.name}|${host.trim().lowercase()}|$port"
}

class RecentAdbDeviceStore private constructor(
    private val preferences: SharedPreferences?,
    private val memory: MutableList<RecentAdbDevice>?
) {
    private val lock: Any = preferences ?: checkNotNull(memory)
    companion object {
        const val MAX_DEVICES = 6
        const val PREFS_NAME = "recent-adb-devices-v1"
        const val PREF_KEY = "devices"

        operator fun invoke(): RecentAdbDeviceStore = RecentAdbDeviceStore(null, mutableListOf())
        operator fun invoke(prefs: SharedPreferences): RecentAdbDeviceStore = RecentAdbDeviceStore(prefs, null)
        fun from(context: Context): RecentAdbDeviceStore = RecentAdbDeviceStore(ToolboxPreferences.recentAdbDevices(context.applicationContext), null)
        operator fun invoke(entries: MutableList<RecentAdbDevice>): RecentAdbDeviceStore = RecentAdbDeviceStore(null, entries)
    }

    fun list(): List<RecentAdbDevice> = synchronized(lock) { read().sortedByDescending { it.lastConnectedAt } }

    fun record(device: RecentAdbDevice): List<RecentAdbDevice> = synchronized(lock) {
        val updated = (read().filterNot { it.key == device.key } + device)
            .sortedByDescending { it.lastConnectedAt }
            .take(MAX_DEVICES)
        write(updated)
        updated
    }

    fun remove(host: String, port: Int, mode: AdbMode): List<RecentAdbDevice> = synchronized(lock) {
        val key = "${mode.name}|${host.trim().lowercase()}|$port"
        val updated = read().filterNot { it.key == key }
        write(updated)
        updated
    }

    fun clear() = synchronized(lock) { write(emptyList()) }

    private fun read(): List<RecentAdbDevice> {
        memory?.let { return it.toList() }
        val raw = preferences?.getString(PREF_KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val host = item.optString("host", "").trim()
                    val port = item.optInt("port", 0)
                    val mode = runCatching { AdbMode.valueOf(item.optString("mode")) }.getOrNull() ?: continue
                    val timestamp = item.optLong("lastConnectedAt", 0L)
                    if (host.isNotEmpty() && port in 1..65535 && timestamp >= 0L) {
                        add(RecentAdbDevice(host, port, mode, item.optString("label", "").take(80), timestamp))
                    }
                }
            }.distinctBy { it.key }.take(MAX_DEVICES)
        }.getOrDefault(emptyList())
    }

    private fun write(entries: List<RecentAdbDevice>) {
        val safe = entries.distinctBy { it.key }.take(MAX_DEVICES)
        memory?.let {
            it.clear()
            it.addAll(safe)
            return
        }
        val array = JSONArray()
        safe.forEach { device ->
            array.put(JSONObject().apply {
                put("host", device.host)
                put("port", device.port)
                put("mode", device.mode.name)
                put("label", device.label)
                put("lastConnectedAt", device.lastConnectedAt)
            })
        }
        check(preferences?.edit()?.putString(PREF_KEY, array.toString())?.commit() == true) { "最近设备记录保存失败。" }
    }
}

object SessionReconnectPolicy {
    const val WINDOW_MS = 30 * 60 * 1000L

    fun isEligible(lastConnectedAt: Long, now: Long): Boolean =
        lastConnectedAt > 0L && now >= lastConnectedAt && now - lastConnectedAt <= WINDOW_MS

    fun isEligible(device: RecentAdbDevice, now: Long): Boolean = isEligible(device.lastConnectedAt, now)
}
