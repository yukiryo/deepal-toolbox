package dev.deepal.toolbox.autoscale

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import dev.deepal.toolbox.adb.LocalAdbRuntime
import dev.deepal.toolbox.adb.LocalAdbSettings
import dev.deepal.toolbox.adb.LocalAdbStatus
import dev.deepal.toolbox.adb.LocalAdbTransportKind
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Small static ABI. All service connection/IPC and recovery work runs off the UI thread. */
object AutoScaleBridge {
    private const val SERVICE_VERSION = 38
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
    internal var cached = ServiceSnapshot(-1L, "{}")
    @Volatile
    internal var lastError = ""
    @Volatile
    internal var sent = ""
    @Volatile
    private var localAdbStatus: LocalAdbStatus? = null
    @Volatile
    private var lastProbeAtMs = 0L
    @Volatile
    private var activeGeneration = 0L
    @Volatile
    private var expectedToken = ""
    @Volatile
    private var expectedTokenGeneration = -1L
    @Volatile
    private var daemonDeath: IBinder.DeathRecipient? = null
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
        val generation = activeGeneration
        if (changed(
                name,
                generation.toString() + ":" + error.javaClass.name + ":" + error.message
            )
        ) {
            ToolboxDiagnostics.error("autoscale", name, error)
        }
    }

    private fun shortRevision(value: String?): String =
        if (value == null) "" else value.substring(0, Math.min(8, value.length))

    private fun reportConnectionError(error: String, generation: Long) {
        if (error.isEmpty()) return
        change(
            if (error.startsWith("独立监测服务在 25 秒")) "bind_timeout" else "connection_failed",
            "attempt=$generation error=$error"
        )
    }

    private fun ensure(c: Context) {
        synchronized(LOCK) {
            if (context != null) return
            val app = c.applicationContext
            context = app
            prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            localAdbStatus = LocalAdbRuntime.cachedStatus()
            ToolboxDiagnostics.init(app)
            event(
                "bridge_initialized",
                "android_api=" + Build.VERSION.SDK_INT + " service_version=" + SERVICE_VERSION
            )
            worker.scheduleWithFixedDelay({ refresh(false) }, 0, 1200, TimeUnit.MILLISECONDS)
        }
    }

    fun clientBinder(): IBinder = life

    fun onDaemonRegistered(
        context: Context,
        token: String?,
        serviceVersion: Int,
        daemonPid: Int,
        daemonBinder: IBinder?
    ): IBinder? {
        ensure(context)
        if (serviceVersion != SERVICE_VERSION || daemonBinder == null || !daemonBinder.pingBinder()) {
            event("daemon_register_rejected", "reason=invalid_params version=$serviceVersion")
            return null
        }
        val matchedGeneration: Long
        synchronized(LOCK) {
            if (!AutoScaleDaemonProtocol.matchesToken(expectedToken, token) ||
                expectedTokenGeneration <= 0L ||
                expectedTokenGeneration != activeGeneration ||
                !connectionState.canBind(expectedTokenGeneration)
            ) {
                event("daemon_register_rejected", "reason=token_or_generation version=$serviceVersion")
                return null
            }
            matchedGeneration = expectedTokenGeneration
            expectedToken = ""
            expectedTokenGeneration = -1L
        }
        val deathRecipient = IBinder.DeathRecipient {
            worker.execute { handleDaemonDied(matchedGeneration) }
        }
        try {
            daemonBinder.linkToDeath(deathRecipient, 0)
        } catch (error: Throwable) {
            failure("daemon_link_death_failed", error)
            connectionState.fail(
                matchedGeneration,
                "监测服务连接失败：" + AutoScaleUserService.message(error) + "。请点击“重新连接监测服务”。"
            )
            return null
        }
        synchronized(LOCK) {
            if (activeGeneration != matchedGeneration || !connectionState.connected(matchedGeneration)) {
                runCatching { daemonBinder.unlinkToDeath(deathRecipient, 0) }
                event("daemon_register_stale", "attempt=$matchedGeneration")
                return null
            }
            val previousRemote = remote
            val previousDeath = daemonDeath
            if (previousRemote != null && previousDeath != null) {
                runCatching { previousRemote.unlinkToDeath(previousDeath, 0) }
            }
            remote = daemonBinder
            daemonDeath = deathRecipient
            cached = ServiceSnapshot(-1L, "{}")
            sent = ""
            lastError = ""
        }
        event("daemon_connected", "attempt=$matchedGeneration pid=$daemonPid version=$serviceVersion")
        worker.execute { refresh(false) }
        return life
    }

    private fun handleDaemonDied(generation: Long) {
        synchronized(LOCK) {
            if (generation != activeGeneration && remote != null) return
        }
        if (connectionState.lost(generation, "监测服务已断开，请检查本机 ADB 后点击“重新连接监测服务”。")) {
            event("service_binder_died", "attempt=$generation")
            clearRemote()
            lastError = ""
        }
    }

    private fun clearRemote(destroyPrevious: Boolean = false) {
        val previous: IBinder?
        val death: IBinder.DeathRecipient?
        synchronized(LOCK) {
            previous = remote
            death = daemonDeath
            remote = null
            daemonDeath = null
            cached = ServiceSnapshot(-1L, "{}")
            sent = ""
        }
        if (previous != null) {
            if (destroyPrevious && runCatching { previous.isBinderAlive() }.getOrDefault(false)) {
                runCatching {
                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        data.writeInterfaceToken(AutoScaleUserService.DESCRIPTOR)
                        previous.transact(AutoScaleUserService.DESTROY, data, reply, 0)
                        reply.readException()
                    } finally {
                        data.recycle()
                        reply.recycle()
                    }
                }
            }
            if (death != null) {
                runCatching { previous.unlinkToDeath(death, 0) }
            }
        }
    }

    private fun beginConnection(adbStatus: LocalAdbStatus, reason: String) {
        val app = context ?: return
        if (Build.VERSION.SDK_INT < 34 || !adbStatus.ready) return
        clearRemote(destroyPrevious = true)
        val generation = connectionState.begin()
        val token = UUID.randomUUID().toString()
        synchronized(LOCK) {
            activeGeneration = generation
            expectedToken = token
            expectedTokenGeneration = generation
        }
        lastError = ""
        if (!connectionState.canBind(generation)) {
            reportConnectionError(connectionState.error(), generation)
            return
        }
        try {
            val authority = "${app.packageName}.autoscale.daemon"
            val cmd = AutoScaleDaemonProtocol.buildLaunchCommand(
                packageName = app.packageName,
                ownerUid = Process.myUid(),
                authority = authority,
                token = token,
                serviceVersion = SERVICE_VERSION
            )
            event(
                "daemon_launch",
                "attempt=$generation reason=$reason transport=${adbStatus.transport.name} service_version=$SERVICE_VERSION"
            )
            val result = LocalAdbRuntime.execShell(app, cmd, timeoutMs = 15_000)
            if (result.exitCode != 0) {
                synchronized(LOCK) {
                    if (expectedTokenGeneration == generation) {
                        expectedToken = ""
                        expectedTokenGeneration = -1L
                    }
                }
                val message = "本机 ADB 启动监测服务失败（退出码 ${result.exitCode}）。请确认本机 ADB 授权后点击“重新连接监测服务”。"
                connectionState.fail(generation, message)
                reportConnectionError(message, generation)
            } else {
                event("daemon_launch_dispatched", "attempt=$generation transport=${adbStatus.transport.name}")
            }
        } catch (error: Throwable) {
            synchronized(LOCK) {
                if (expectedTokenGeneration == generation) {
                    expectedToken = ""
                    expectedTokenGeneration = -1L
                }
            }
            failure("daemon_launch_failed", error)
            val message = "本机 ADB 启动监测服务失败：" + AutoScaleUserService.message(error) + "。请点击“重新连接监测服务”。"
            connectionState.fail(generation, message)
            reportConnectionError(message, generation)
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

    @Volatile
    internal var remote: IBinder? = null

    internal class ServiceSnapshot(val generation: Long, val json: String)

    private fun refresh(forceProbe: Boolean = false) {
        val app = context ?: return
        if (Build.VERSION.SDK_INT < 34) return
        try {
            val currentRemote = remote
            if (currentRemote != null) {
                if (!currentRemote.isBinderAlive()) {
                    handleDaemonDied(activeGeneration)
                    return
                }
                localAdbStatus = LocalAdbRuntime.cachedStatus() ?: localAdbStatus
                val generation = activeGeneration
                val config = configJson()
                if (config != sent) {
                    transact(AutoScaleUserService.CONFIGURE, config)
                    sent = config
                    event("configure_sent", "attempt=$generation")
                }
                val snapshot = transact(AutoScaleUserService.STATE, null)
                cached = ServiceSnapshot(generation, snapshot)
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
                        "attempt=$generation revision=" + shortRevision(revision)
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
                return
            }

            // 未连接时触发一次超时检查；并将自动探测节流至 5 秒一次。
            val connectionFailure = connectionState.error()
            reportConnectionError(connectionFailure, activeGeneration)
            val now = SystemClock.elapsedRealtime()
            val shouldProbe = forceProbe || localAdbStatus == null || now - lastProbeAtMs >= 5_000L
            val adbStatus = if (shouldProbe) {
                LocalAdbRuntime.probe(app).also {
                    localAdbStatus = it
                    lastProbeAtMs = now
                }
            } else {
                localAdbStatus
            }
            val adbReady = adbStatus?.ready == true
            change(
                "local_adb_state",
                "ready=$adbReady transport=${adbStatus?.transport?.name ?: "NONE"}"
            )
            if (adbStatus != null && adbStatus.ready) {
                if (connectionState.needsStart()) {
                    beginConnection(adbStatus, reason = if (forceProbe) "force" else "auto")
                } else if (connectionState.canAutoRecover()) {
                    event(
                        "auto_recover_retry",
                        "prev_attempt=$activeGeneration delay_ms=${connectionState.autoRecoverDelayMs()}"
                    )
                    beginConnection(adbStatus, reason = "auto_recover")
                }
            }
        } catch (error: Throwable) {
            failure("refresh_failed", error)
            lastError = AutoScaleUserService.message(error)
            val target = remote
            if (target != null && !target.isBinderAlive()) {
                handleDaemonDied(activeGeneration)
            }
        }
    }

    fun state(c: Context): String {
        ensure(c)
        val app = context ?: c.applicationContext
        try {
            val generation = activeGeneration
            val snapshot = cached
            val target = remote
            val service = JSONObject(
                if (generation > 0L && snapshot.generation == generation) snapshot.json else "{}"
            )
            val adbStatus = localAdbStatus ?: LocalAdbRuntime.cachedStatus()
            val adbReady = adbStatus?.ready == true
            val connected = generation > 0L && connectionState.ready(generation) &&
                target != null && target.isBinderAlive()
            val requested = settings()
            val rules = AutoScaleRules.parse(requested.rulesJson)
            val first = rules.first()
            val acknowledged = connected && service.optString("revision") == requested.revision
            val enabled = if (acknowledged) service.optBoolean("enabled", false) else requested.enabled
            val active = connected && acknowledged && service.optBoolean("active", false)
            val connectionFailure = connectionState.error()
            reportConnectionError(connectionFailure, generation)
            val status = when {
                Build.VERSION.SDK_INT < 34 -> "需要 Android 14 或更高版本"
                connected -> service.optString("status", "正在连接")
                adbStatus == null -> "正在检测本机 ADB 服务"
                !adbReady -> "请先开启或配置本机 ADB"
                connectionFailure.isNotEmpty() -> "独立监测服务连接失败"
                else -> "正在通过本机 ADB 启动监测服务"
            }
            val errorText = when {
                !connected && adbStatus != null && !adbReady && lastError.isBlank() -> adbStatus.message
                !connected && adbReady && connectionFailure.isNotEmpty() -> connectionFailure
                else -> lastError
            }
            val feedback = StateFeedback.select(
                connected,
                acknowledged,
                service.optBoolean("runtimeReady", false),
                service.optBoolean("pendingRestore", true),
                enabled,
                status,
                service.optString("error", ""),
                errorText
            )
            return JSONObject()
                .put(
                    "supported",
                    Build.VERSION.SDK_INT >= 34 && !(connected &&
                        service.optBoolean("capabilityChecked", false) &&
                        !service.optBoolean("runtimeReady", false))
                )
                .put("localAdbReady", adbReady || connected)
                .put(
                    "localAdbTransport",
                    adbStatus?.transport?.name ?: if (connected) LocalAdbTransportKind.DIRECT_5555.name else LocalAdbTransportKind.NONE.name
                )
                .put("localAdbMessage", adbStatus?.message ?: "正在检测本机 ADB 服务…")
                .put("localAdbPort", adbStatus?.directPort ?: LocalAdbSettings.getPort(app))
                .put("permissionGranted", adbReady || connected)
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

    fun requestReconnect(c: Context) {
        ensure(c)
        val app = context ?: c.applicationContext
        event("reconnect_action", "android_api=" + Build.VERSION.SDK_INT)
        if (Build.VERSION.SDK_INT < 34) {
            lastError = "需要 Android 14 或更高版本"
            return
        }
        worker.execute {
            try {
                lastError = ""
                connectionState.reset()
                clearRemote(destroyPrevious = true)
                val adbStatus = LocalAdbRuntime.probe(app, forceWirelessDiscovery = false)
                localAdbStatus = adbStatus
                lastProbeAtMs = SystemClock.elapsedRealtime()
                if (!adbStatus.ready) {
                    lastError = adbStatus.message
                    change("reconnect_adb_unavailable", "transport=${adbStatus.transport.name}")
                    return@execute
                }
                beginConnection(adbStatus, reason = "reconnect")
            } catch (error: Throwable) {
                failure("reconnect_failed", error)
                lastError = AutoScaleUserService.message(error)
            }
        }
    }

    fun bootRetry(c: Context) {
        ensure(c)
        val app = context ?: c.applicationContext
        worker.execute {
            try {
                val target = remote
                if (target != null && target.isBinderAlive() && connectionState.ready(activeGeneration)) {
                    refresh(false)
                    return@execute
                }
                val adbStatus = LocalAdbRuntime.probe(app)
                localAdbStatus = adbStatus
                lastProbeAtMs = SystemClock.elapsedRealtime()
                if (!adbStatus.ready) {
                    change("boot_wait", "adb_ready=false transport=${adbStatus.transport.name}")
                    return@execute
                }
                if (connectionState.error().isNotEmpty()) {
                    event("boot_retry", "attempt=$activeGeneration")
                    connectionState.reset()
                    clearRemote()
                }
                if (connectionState.needsStart()) {
                    beginConnection(adbStatus, reason = "boot_retry")
                }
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
                val currentRemote = remote
                val adbReady = (currentRemote != null && runCatching { currentRemote.pingBinder() }.getOrDefault(false)) ||
                    LocalAdbRuntime.probe(app).ready
                if (!adbReady) {
                    throw IllegalStateException("请先确保本机 ADB 已就绪")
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
            worker.execute { refresh(true) }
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
            refresh(true)
        }
        return state(c)
    }
}
