package dev.deepal.toolbox.autoscale

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.os.SystemClock
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Small static ABI. All service connection/IPC and recovery work runs off the UI thread. */
object AutoScaleBridge {
    private const val SERVICE_VERSION = 38
    private const val USER_SERVICE_TAG = "deepal-auto-scale-v1"
    private const val PREFS = "shizuku-auto-scale-v1"

    private val LOCK = Any()
    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "autoscale-client").apply { isDaemon = true }
    }
    private val connectionState = ConnectionState(object : ConnectionState.Clock {
        override fun now(): Long = SystemClock.elapsedRealtime()
    })
    private val life = Binder()

    @Volatile
    internal var context: Context? = null
    @Volatile
    internal var prefs: SharedPreferences? = null
    @Volatile
    internal var remote: IBinder? = null
    @Volatile
    internal var running = false
    @Volatile
    internal var granted = false

    internal class ServiceSnapshot(val generation: Long, val json: String)

    @Volatile
    internal var cached = ServiceSnapshot(-1L, "{}")
    @Volatile
    internal var lastError = ""
    @Volatile
    internal var sent = ""
    @Volatile
    internal var connection: ClientConnection? = null
    internal var serviceArgs: Shizuku.UserServiceArgs? = null
    private val diagnosticValues = HashMap<String, String>()
    @Volatile
    internal var restoreRevision = ""

    private fun store(): SharedPreferences = prefs ?: throw IllegalStateException("自动缩放桥尚未初始化")

    private fun event(name: String, detail: String) {
        ToolboxDiagnostics.event("autoscale", name, detail)
    }

    private fun changed(name: String, detail: String): Boolean =
        synchronized(diagnosticValues) { detail != diagnosticValues.put(name, detail) }

    private fun change(name: String, detail: String) {
        if (changed(name, detail)) event(name, detail)
    }

    private fun failure(name: String, error: Throwable) {
        val attempt = connection
        if (changed(
                name,
                (attempt?.generation ?: 0L).toString() + ":" + error.javaClass.name + ":" + error.message
            )
        ) {
            ToolboxDiagnostics.error("autoscale", name, error)
        }
    }

    private fun shortRevision(value: String?): String =
        if (value == null) "" else value.substring(0, Math.min(8, value.length))

    private fun reportConnectionError(error: String, attempt: ClientConnection?) {
        if (error.isEmpty()) return
        change(
            if (error.startsWith("独立监测服务在 35 秒")) "bind_timeout" else "connection_failed",
            "attempt=" + (attempt?.generation ?: 0L) + " error=" + error
        )
    }

    private fun ensure(c: Context) {
        synchronized(LOCK) {
            if (context != null) return
            val app = c.applicationContext
            context = app
            prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ToolboxDiagnostics.init(app)
            event(
                "bridge_initialized",
                "android_api=" + Build.VERSION.SDK_INT + " service_version=" + SERVICE_VERSION
            )
            serviceArgs = Shizuku.UserServiceArgs(ComponentName(app, AutoScaleUserService::class.java))
                .daemon(true)
                .tag(USER_SERVICE_TAG)
                .version(SERVICE_VERSION)
                .processNameSuffix("auto_scale")
                .debuggable(false)
            Shizuku.addBinderReceivedListenerSticky {
                event("shizuku_binder_received", "")
                worker.execute { refresh() }
            }
            Shizuku.addBinderDeadListener {
                worker.execute {
                    event("shizuku_binder_died", "")
                    running = false
                    granted = false
                    connectionState.reset()
                    clearRemote()
                    lastError = "Shizuku 已断开；待连接后检查恢复"
                }
            }
            Shizuku.addRequestPermissionResultListener { request, result ->
                event("permission_result", "request=$request result=$result")
                worker.execute { refresh() }
            }
            worker.scheduleWithFixedDelay({ refresh() }, 0, 1200, TimeUnit.MILLISECONDS)
        }
    }

    private fun clearRemote() {
        remote = null
        cached = ServiceSnapshot(-1L, "{}")
        sent = ""
    }

    internal class ClientConnection(val generation: Long) : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            worker.execute { connected(this, binder) }
        }

        private fun connected(attempt: ClientConnection, binder: IBinder?) {
            if (connection !== attempt || !connectionState.canBind(generation)) return
            event("bind_callback", "attempt=$generation binder_null=" + (binder == null))
            try {
                if (binder == null) throw IllegalStateException("监测服务未返回 Binder")
                event("link_to_death", "attempt=$generation")
                binder.linkToDeath(
                    IBinder.DeathRecipient {
                        worker.execute {
                            event("service_binder_died", "attempt=$generation")
                            lost("监测服务中断，待恢复记录将在重连后检查")
                        }
                    },
                    0
                )
                if (!connectionState.connected(generation)) return
                event("bind_connected", "attempt=$generation")
                cached = ServiceSnapshot(-1L, "{}")
                remote = binder
                sent = ""
                lastError = ""
                refresh()
            } catch (error: Throwable) {
                failure("bind_failed", error)
                val message = "监测服务连接失败：" + AutoScaleUserService.message(error) +
                    "。请点击“重新连接监测服务”。"
                if (connection === attempt && connectionState.fail(generation, message)) {
                    clearRemote()
                }
            }
        }

        fun lost(why: String) {
            if (connection === this && connectionState.lost(generation, why)) {
                event("connection_lost", "attempt=$generation reason=$why")
                clearRemote()
                lastError = ""
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            worker.execute { lost("监测服务已断开，请点击“重新连接监测服务”。") }
        }
    }

    private fun beginConnection(serverVersion: Int) {
        val previous = connection
        val generation = connectionState.begin(serverVersion)
        val next = ClientConnection(generation)
        connection = next
        clearRemote()
        lastError = ""
        if (!connectionState.canBind(generation)) {
            reportConnectionError(connectionState.error(), next)
            return
        }
        try {
            val args = serviceArgs
                ?: throw IllegalStateException("自动缩放桥尚未初始化")
            // Remove only this client's old callbacks; never destroy the daemon or its journal.
            if (previous != null) {
                event("unbind_callbacks", "attempt=" + previous.generation + " remove=false")
                Shizuku.unbindUserService(args, previous, false)
            }
            if (connectionState.canBind(generation)) {
                event(
                    "bind_request",
                    "attempt=$generation server_api=$serverVersion service_version=$SERVICE_VERSION"
                )
                Shizuku.bindUserService(args, next)
                event("bind_returned", "attempt=$generation")
            }
        } catch (error: Throwable) {
            failure("bind_failed", error)
            connectionState.fail(
                generation,
                "监测服务连接失败：" + AutoScaleUserService.message(error) +
                    "。请点击“重新连接监测服务”。"
            )
        }
    }

    private fun settings(): SettingsSnapshot = synchronized(LOCK) {
            val preferences = store()
            val source = object : SettingsSnapshot.Source {
                override fun string(key: String, fallback: String?): String? =
                    preferences.getString(key, fallback)

                override fun integer(key: String, fallback: Int): Int =
                    preferences.getInt(key, fallback)

                override fun bool(key: String, fallback: Boolean): Boolean =
                    preferences.getBoolean(key, fallback)
            }
            var snapshot = SettingsSnapshot.read(LOCK, source)
            if (snapshot.rulesJson == null) {
                val migrated = AutoScaleRules.single(
                    snapshot.packageName,
                    snapshot.appLabel,
                    snapshot.scalePercent
                )
                // Persist even []: deleting the last app must never revive the old scalar preference.
                preferences.edit()
                    .putString("rulesJson", migrated.json().toString())
                    .putBoolean("enabled", snapshot.enabled && !migrated.isEmpty())
                    .apply()
                snapshot = SettingsSnapshot.read(LOCK, source)
            }
            snapshot
    }

    private fun configJson(): String {
        val snapshot = settings()
        val rules = AutoScaleRules.parse(snapshot.rulesJson)
        val first = rules.first()
        return JSONObject()
            .put("rules", rules.json())
            .put("packageName", first?.packageName ?: "")
            .put("appLabel", first?.appLabel ?: "")
            .put("scalePercent", first?.scalePercent ?: 100)
            .put("enabled", snapshot.enabled && !rules.isEmpty())
            .put("revision", snapshot.revision)
            .toString()
    }

    private fun transact(code: Int, json: String?): String {
        val target = remote ?: throw IllegalStateException("监测服务尚未连接")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AutoScaleUserService.DESCRIPTOR)
            if (code == AutoScaleUserService.CONFIGURE) {
                data.writeString(json)
                data.writeStrongBinder(life)
                data.writeStrongBinder(Shizuku.getBinder())
            }
            if (!target.transact(code, data, reply, 0)) {
                throw RemoteException("Unknown autoscale IPC")
            }
            reply.readException()
            return if (code == AutoScaleUserService.STATE) reply.readString() ?: "" else ""
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun refresh() {
        if (context == null || Build.VERSION.SDK_INT < 34) return
        try {
            running = Shizuku.pingBinder()
            granted = running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            change("permission_state", "running=$running granted=$granted")
            if (!granted) {
                val target = remote
                if (target != null) {
                    try {
                        event("restore_request", "reason=permission_lost")
                        transact(AutoScaleUserService.RESTORE, null)
                        event("restore_sent", "reason=permission_lost")
                    } catch (error: Exception) {
                        failure("restore_failed", error)
                    }
                }
                connectionState.reset()
                clearRemote()
                return
            }
            if (remote == null) {
                if (connectionState.needsStart()) beginConnection(Shizuku.getVersion())
                reportConnectionError(connectionState.error(), connection)
                return
            }
            val config = configJson()
            if (config != sent) {
                transact(AutoScaleUserService.CONFIGURE, config)
                sent = config
                event("configure_sent", "attempt=" + (connection?.generation ?: 0L))
            }
            val snapshot = transact(AutoScaleUserService.STATE, null)
            cached = ServiceSnapshot(connection?.generation ?: -1L, snapshot)
            val json = JSONObject(snapshot)
            val preferences = store()
            preferences.edit()
                .putBoolean("pendingRestore", json.optBoolean("pendingRestore", true))
                .apply()
            synchronized(LOCK) {
                if (json.optString("revision") == preferences.getString("revision", "initial") &&
                    json.optBoolean("stopped", false)
                ) {
                    preferences.edit().putBoolean("enabled", false).apply()
                }
            }
            val revision = json.optString("revision")
            if (revision == preferences.getString("revision", "initial")) {
                change(
                    "configure_confirmed",
                    "attempt=" + (connection?.generation ?: 0L) + " revision=" + shortRevision(revision)
                )
                if (revision == restoreRevision && !json.optBoolean("enabled", false) &&
                    !json.optBoolean("pendingRestore", true)
                ) {
                    change("restore_confirmed", "revision=" + shortRevision(revision))
                }
            }
            change(
                "service_state",
                "revision=" + shortRevision(revision) +
                    " enabled=" + json.optBoolean("enabled", false) +
                    " active=" + json.optBoolean("active", false) +
                    " pending_restore=" + json.optBoolean("pendingRestore", true) +
                    " status=" + json.optString("status") +
                    " error=" + json.optString("error")
            )
            lastError = ""
        } catch (error: Throwable) {
            failure("refresh_failed", error)
            lastError = AutoScaleUserService.message(error)
            val target = remote
            if (target != null && !target.isBinderAlive()) {
                connection?.lost("监测服务已断开，待恢复记录将在重连后检查")
            }
        }
    }

    fun state(c: Context): String {
        ensure(c)
        val app = context ?: c.applicationContext
        try {
            val current = connection
            val snapshot = cached
            val target = remote
            val service = JSONObject(
                if (current != null && snapshot.generation == current.generation) snapshot.json else "{}"
            )
            val json = JSONObject()
            val connected = current != null && connectionState.ready(current.generation) &&
                target != null && running && granted && target.isBinderAlive()
            var installed = false
            try {
                app.packageManager.getApplicationInfo("moe.shizuku.privileged.api", 0)
                installed = true
            } catch (ignored: Exception) {
            }
            val requested = settings()
            val rules = AutoScaleRules.parse(requested.rulesJson)
            val first = rules.first()
            val acknowledged = connected && service.optString("revision") == requested.revision
            val enabled = if (acknowledged) service.optBoolean("enabled", false) else requested.enabled
            val active = connected && acknowledged && granted && service.optBoolean("active", false)
            val status = when {
                Build.VERSION.SDK_INT < 34 -> "需要 Android 14 或更高版本"
                !installed && !running -> "请先安装并启动 Shizuku"
                !running -> "请先启动 Shizuku"
                !granted -> "请授权 Shizuku"
                !connected -> "正在连接独立监测服务"
                else -> service.optString("status", "正在连接")
            }
            val connectionFailure = connectionState.error()
            reportConnectionError(connectionFailure, current)
            val shownStatus = if (running && granted && !connected && connectionFailure.isNotEmpty()) {
                "独立监测服务连接失败"
            } else {
                status
            }
            val feedback = StateFeedback.select(
                connected,
                acknowledged,
                service.optBoolean("runtimeReady", false),
                service.optBoolean("pendingRestore", true),
                enabled,
                shownStatus,
                service.optString("error", ""),
                if (running && granted && !connected && connectionFailure.isNotEmpty()) {
                    connectionFailure
                } else {
                    lastError
                }
            )
            return json
                .put(
                    "supported",
                    Build.VERSION.SDK_INT >= 34 && !(connected &&
                        service.optBoolean("capabilityChecked", false) &&
                        !service.optBoolean("runtimeReady", false))
                )
                .put("shizukuInstalled", installed || running)
                .put("shizukuRunning", running)
                .put("permissionGranted", granted)
                .put("enabled", enabled)
                .put("connected", connected)
                .put("acknowledged", acknowledged)
                .put("rules", rules.json())
                .put("packageName", first?.packageName ?: "")
                .put("appLabel", first?.appLabel ?: "")
                .put("scalePercent", first?.scalePercent ?: 100)
                .put("status", feedback.status)
                .put("error", feedback.error)
                .put(
                    "pendingRestore",
                    if (connected) {
                        service.optBoolean("pendingRestore", true)
                    } else {
                        store().getBoolean("pendingRestore", false)
                    }
                )
                .put("active", active)
                .put("activePackageName", if (active) service.optString("activePackageName", "") else "")
                .put("activeAppLabel", if (active) service.optString("activeAppLabel", "") else "")
                .put("activeScalePercent", if (active) service.optInt("activeScalePercent", 100) else 100)
                .toString()
        } catch (error: Exception) {
            failure("state_failed", error)
            try {
                val failed = JSONObject()
                    .put("supported", false)
                    .put("active", false)
                    .put("status", "状态读取失败")
                    .put("error", AutoScaleUserService.message(error))
                    .put("pendingRestore", true)
                try {
                    val requested = settings()
                    val rules = AutoScaleRules.parse(requested.rulesJson)
                    val first = rules.first()
                    failed
                        .put("rules", rules.json())
                        .put("packageName", first?.packageName ?: "")
                        .put("appLabel", first?.appLabel ?: "")
                        .put("scalePercent", first?.scalePercent ?: 100)
                        .put("enabled", requested.enabled)
                } catch (unavailable: Exception) {
                    // No invented [] when the persisted settings themselves cannot be read.
                }
                return failed.toString()
            } catch (unavailable: Exception) {
                return "{\"supported\":false,\"active\":false,\"status\":\"状态读取失败\",\"error\":\"状态读取失败，请重试\"}"
            }
        }
    }

    fun apps(c: Context): String {
        ensure(c)
        val app = context ?: c.applicationContext
        val result = JSONArray()
        try {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val found: List<ResolveInfo> = app.packageManager.queryIntentActivities(intent, 0)
            val unique = TreeMap<String, String>()
            for (info in found) {
                val activity = info.activityInfo
                if (activity != null && activity.enabled && activity.applicationInfo.enabled &&
                    activity.packageName != app.packageName
                ) {
                    unique[activity.packageName] = info.loadLabel(app.packageManager).toString()
                }
            }
            for ((packageName, label) in unique) {
                result.put(JSONObject().put("packageName", packageName).put("label", label))
            }
        } catch (error: Exception) {
            failure("apps_failed", error)
            lastError = AutoScaleUserService.message(error)
        }
        return result.toString()
    }

    fun requestPermission(activity: Activity) {
        ensure(activity)
        event("permission_action", "android_api=" + Build.VERSION.SDK_INT)
        if (Build.VERSION.SDK_INT < 34) {
            lastError = "需要 Android 14 或更高版本"
            return
        }
        try {
            if (!Shizuku.pingBinder()) {
                lastError = "请先启动 Shizuku"
                return
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                worker.execute {
                    try {
                        running = Shizuku.pingBinder()
                        granted = running &&
                            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                        val current = connection
                        if (!granted) {
                            refresh()
                            return@execute
                        }
                        val target = remote
                        if (current != null && connectionState.ready(current.generation) &&
                            target != null && target.isBinderAlive()
                        ) {
                            refresh()
                            return@execute
                        }
                        beginConnection(Shizuku.getVersion())
                    } catch (error: Throwable) {
                        failure("permission_failed", error)
                        lastError = AutoScaleUserService.message(error)
                    }
                }
            } else {
                event("permission_request", "request=6104")
                Shizuku.requestPermission(6104)
            }
        } catch (error: Exception) {
            failure("permission_failed", error)
            lastError = AutoScaleUserService.message(error)
        }
    }

    fun bootRetry(c: Context) {
        ensure(c)
        worker.execute {
            try {
                running = Shizuku.pingBinder()
                granted = running && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                val current = connection
                val target = remote
                if (!running || !granted) {
                    change("boot_wait", "running=$running granted=$granted")
                    return@execute
                }
                if (current != null && target != null && target.isBinderAlive() &&
                    connectionState.ready(current.generation)
                ) {
                    return@execute
                }
                // Only a terminal connection failure is reset here. An in-flight
                // bind keeps its original generation and 35-second deadline.
                if (connectionState.error().isEmpty()) return@execute
                event("boot_retry", "attempt=" + (current?.generation ?: 0L))
                connectionState.reset()
                clearRemote()
                beginConnection(Shizuku.getVersion())
            } catch (error: Throwable) {
                failure("boot_retry_failed", error)
                lastError = AutoScaleUserService.message(error)
            }
        }
    }

    fun configure(c: Context, pkg: String?, label: String?, percent: Int, enabled: Boolean): String {
        ensure(c)
        try {
            if (enabled && pkg.isNullOrEmpty()) {
                throw IllegalArgumentException("请选择要缩放的应用")
            }
            return configureRules(c, AutoScaleRules.single(pkg, label, percent).json().toString(), enabled)
        } catch (error: Exception) {
            failure("configure_failed", error)
            lastError = AutoScaleUserService.message(error)
            return state(c)
        }
    }

    internal fun readRules(c: Context): List<AutoScaleRule> {
        ensure(c)
        val snapshot = settings()
        return AutoScaleRules.parse(snapshot.rulesJson).values.map {
            AutoScaleRule(it.packageName, it.appLabel, it.scalePercent)
        }
    }

    internal fun prunePersistedRules(c: Context, removedPackages: Set<String>): AutoScalePruneOutcome {
        ensure(c)
        if (removedPackages.isEmpty()) {
            val current = readRules(c)
            val enabled = settings().enabled
            return AutoScalePruneOutcome(current, emptyList(), enabled && current.isNotEmpty(), false)
        }
        val outcome: AutoScalePruneOutcome
        val newRevision = UUID.randomUUID().toString()
        synchronized(LOCK) {
            val snapshot = settings()
            val current = AutoScaleRules.parse(snapshot.rulesJson).values.map {
                AutoScaleRule(it.packageName, it.appLabel, it.scalePercent)
            }
            outcome = resolveAutoScalePruneOutcome(
                rules = current,
                currentEnabled = snapshot.enabled,
                isInstalled = { pkg -> pkg !in removedPackages }
            )
            if (outcome.removed.isEmpty()) return outcome
            val keptRules = AutoScaleRules.parse(ToolboxPreferences.rulesToJson(outcome.kept))
            val first = keptRules.first()
            val preferences = store()
            preferences.edit()
                .putString("rulesJson", keptRules.json().toString())
                .putString("packageName", first?.packageName ?: "")
                .putString("appLabel", first?.appLabel ?: "")
                .putInt("scalePercent", first?.scalePercent ?: 100)
                .putBoolean("enabled", outcome.nextEnabled)
                .putString("revision", newRevision)
                .apply()
            if (snapshot.enabled && !outcome.nextEnabled) {
                restoreRevision = newRevision
            }
        }
        worker.execute { refresh() }
        return outcome
    }

    fun configureRules(c: Context, rulesJson: String, enabled: Boolean): String {
        ensure(c)
        event("configure_request", "enabled=$enabled")
        try {
            val parsed = AutoScaleRules.parse(rulesJson)
            parsed.rejectOwner(c.packageName)
            val app = context ?: c.applicationContext
            val (rules, removed) = parsed.filterInstalled { pkg -> isPackageInstalled(app, pkg) }
            val requestedEnabled = enabled && !rules.isEmpty()
            if (requestedEnabled) {
                if (Build.VERSION.SDK_INT < 34) {
                    throw IllegalStateException("需要 Android 14 或更高版本")
                }
                if (!Shizuku.pingBinder() ||
                    Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
                ) {
                    throw IllegalStateException("请先启动并授权 Shizuku")
                }
            }
            val first = rules.first()
            val preferences = store()
            val newRevision = UUID.randomUUID().toString()
            synchronized(LOCK) {
                val wasEnabled = preferences.getBoolean("enabled", false)
                preferences.edit()
                    .putString("rulesJson", rules.json().toString())
                    .putString("packageName", first?.packageName ?: "")
                    .putString("appLabel", first?.appLabel ?: "")
                    .putInt("scalePercent", first?.scalePercent ?: 100)
                    .putBoolean("enabled", requestedEnabled)
                    .putBoolean(
                        "pendingRestore",
                        preferences.getBoolean("pendingRestore", false) || requestedEnabled
                    )
                    .putString("revision", newRevision)
                    .apply()
                if (wasEnabled && !requestedEnabled) {
                    restoreRevision = newRevision
                }
            }
            if (removed.isNotEmpty()) {
                val emptyDisabled = rules.isEmpty()
                if (emptyDisabled) {
                    ToolboxPreferences.setAutoScaleDesired(app, false)
                }
                ToolboxDiagnostics.event(
                    "autoscale",
                    "prune_uninstalled",
                    DiagnosticResult.SUCCESS,
                    "保存配置时已自动移除未安装应用：移除数=${removed.size}；保留数=${rules.values.size}；" +
                        "包名=${removed.joinToString(",") { it.packageName }}；空列表停用=$emptyDisabled"
                )
            }
            event(
                "configure_saved",
                "revision=" + shortRevision(newRevision)
            )
            lastError = ""
            worker.execute { refresh() }
        } catch (error: Exception) {
            failure("configure_failed", error)
            lastError = AutoScaleUserService.message(error)
        }
        return state(c)
    }

    fun restore(c: Context): String {
        ensure(c)
        event("restore_request", "reason=user")
        val preferences = store()
        synchronized(LOCK) {
            preferences.edit()
                .putBoolean("enabled", false)
                .putString("revision", UUID.randomUUID().toString())
                .apply()
            restoreRevision = preferences.getString("revision", "") ?: ""
        }
        worker.execute {
            try {
                val target = remote
                if (target != null) {
                    transact(AutoScaleUserService.RESTORE, null)
                    event("restore_sent", "revision=" + shortRevision(restoreRevision))
                }
            } catch (error: Exception) {
                failure("restore_failed", error)
                lastError = AutoScaleUserService.message(error)
            }
            sent = ""
            refresh()
        }
        return state(c)
    }
}
