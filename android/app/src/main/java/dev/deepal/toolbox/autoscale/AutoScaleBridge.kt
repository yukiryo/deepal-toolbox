package dev.deepal.toolbox.autoscale

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.ResolveInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.provider.Settings
import dev.deepal.toolbox.adb.LocalAdbRuntime
import dev.deepal.toolbox.adb.LocalAdbSettings
import dev.deepal.toolbox.adb.LocalAdbStatus
import dev.deepal.toolbox.adb.LocalAdbTransportKind
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeSession
import dev.deepal.toolbox.privilege.PrivilegeSwitchJournal
import dev.deepal.toolbox.privilege.PrivilegeSwitchRecord
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.privilege.ShizukuShellTransport
import dev.deepal.toolbox.shizuku.ShizukuGateway
import dev.deepal.toolbox.shizuku.ShizukuState
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.CompletableFuture

/** Small static ABI. All service connection/IPC and recovery work runs off the UI thread. */
object AutoScaleBridge {
    private const val USER_SERVICE_TAG = "deepal-auto-scale-v1"
    private const val PREFS = "shizuku-auto-scale-v1"
    private const val RESTORE_POLL_MS = 150L
    private const val EXIT_POLL_MS = 100L
    private const val RESTORE_TIMEOUT_MS = 15_000L
    private const val EXIT_TIMEOUT_MS = 10_000L

    private val LOCK = Any()
    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "autoscale-client").apply { isDaemon = true }
    }
    private val connectionState = ConnectionState(object : ConnectionState.Clock {
        override fun now(): Long = SystemClock.elapsedRealtime()
    })
    private val life = Binder()
    private val gate: PrivilegeOperationGate get() = PrivilegeOperationGate.process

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
    private var expectedLocalAdb: LocalAdbAttempt? = null
    @Volatile
    private var daemonDeath: IBinder.DeathRecipient? = null
    @Volatile
    private var shizukuArgs: Shizuku.UserServiceArgs? = null
    @Volatile
    private var shizukuConnection: ShizukuConnection? = null
    @Volatile
    private var shizukuState: ShizukuState? = null
    @Volatile
    private var exitedIdentity: AutoScaleBridgePolicy.ConnectionIdentity? = null
    @Volatile
    private var recoveryRestoreTarget: IBinder? = null
    @Volatile private var remoteBackend: PrivilegeBackend? = null
    @Volatile private var recoveryBackend: PrivilegeBackend? = null
    @Volatile private var lastRecoveryAtMs = 0L
    @Volatile private var recoveryLedgerUid = -1
    private val diagnosticValues = HashMap<String, String>()
    @Volatile
    internal var restoreRevision = ""

    internal class ServiceSnapshot(val generation: Long, val json: String)

    private class LocalAdbAttempt(
        val session: PrivilegeSession,
        val generation: Long,
        val token: String,
        val recovery: CompletableFuture<IBinder>? = null
    )

    private class ShizukuConnection(
        val session: PrivilegeSession,
        val generation: Long,
        val recovery: CompletableFuture<IBinder>? = null
    ) : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (recovery != null) {
                if (binder != null && runCatching { binder.isBinderAlive() }.getOrDefault(false)) recovery.complete(binder)
                else recovery.completeExceptionally(IllegalStateException("旧 Shizuku 服务不可用"))
                return
            }
            worker.execute { shizukuConnected(this, binder) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            worker.execute { shizukuDisconnected(this) }
        }
    }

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
                "android_api=" + Build.VERSION.SDK_INT + " service_version=" +
                    AutoScaleUserService.SERVICE_VERSION
            )
            adoptStoredSession(app)
            worker.scheduleWithFixedDelay({ refresh(false) }, 0, 1200, TimeUnit.MILLISECONDS)
        }
    }

    fun clientBinder(): IBinder = life

    /**
     * 启动时从已提交偏好和恢复屏障代次装配进程会话；门禁忙碌时保持现状，
     * 由后续刷新或启动恢复入口重试。
     */
    private fun adoptStoredSession(app: Context) {
        if (gate.state != PrivilegeOperationState.IDLE) return
        val backend = ToolboxPreferences.readPrivilegeBackend(ToolboxPreferences.privilegeBackend(app))
        val checkpoint = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).generation
            ?: return
        val current = gate.session
        if (current.backend == backend && current.generation == checkpoint) return
        if (checkpoint < current.generation) return
        if (checkpoint == current.generation && current.generation > 0 && backend != current.backend) return
        val lease = gate.tryBeginRecovery() ?: return
        try {
            gate.restoreSession(lease, PrivilegeSession(backend, checkpoint))
            event("session_adopted", "backend=${backend.name} generation=$checkpoint")
        } catch (error: Throwable) {
            failure("session_adopt_failed", error)
        } finally {
            lease.close()
        }
    }

    fun onDaemonRegistered(
        context: Context,
        token: String?,
        serviceVersion: Int,
        daemonPid: Int,
        daemonBinder: IBinder?
    ): IBinder? {
        ensure(context)
        val attempt = synchronized(LOCK) { expectedLocalAdb }
            ?: run {
                event(
                    "daemon_register_rejected",
                    "reason=no_pending_attempt version=$serviceVersion"
                )
                return null
            }
        val current = gate.session
        if (attempt.recovery != null) {
            val record = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(context)).read().record
            val valid = daemonBinder != null && serviceVersion == AutoScaleUserService.SERVICE_VERSION &&
                AutoScaleDaemonProtocol.matchesToken(attempt.token, token) &&
                record?.oldBackend == PrivilegeBackend.LOCAL_ADB && record.generation == attempt.session.generation &&
                AutoScaleFreeze.switching(gate.state) && runCatching { daemonBinder.isBinderAlive() }.getOrDefault(false)
            if (!valid) return null
            if (attempt.recovery.complete(daemonBinder!!)) {
                synchronized(LOCK) { if (expectedLocalAdb === attempt) expectedLocalAdb = null }
                return life
            }
            return null
        }
        val accepted = daemonBinder != null && AutoScaleDaemonProtocol.acceptsRegistration(
            expectedVersion = AutoScaleUserService.SERVICE_VERSION,
            receivedVersion = serviceVersion,
            tokenMatches = AutoScaleDaemonProtocol.matchesToken(attempt.token, token),
            binderAlive = runCatching { daemonBinder.pingBinder() }.getOrDefault(false),
            expected = attempt.session,
            current = current,
            gateCurrent = gate.isCurrent(current),
            canBind = connectionState.canBind(attempt.generation)
        )
        if (!accepted) {
            event(
                "daemon_register_rejected",
                "reason=backend_generation_or_token version=$serviceVersion backend=${current.backend.name}"
            )
            return null
        }
        synchronized(LOCK) {
            if (expectedLocalAdb === attempt) expectedLocalAdb = null
        }
        val deathRecipient = IBinder.DeathRecipient {
            // Binder 死亡即进程退出的直接证据，先在投递线程记录再交给工作线程收尾。
            worker.execute { handleInstanceDied(attempt.session, attempt.generation, daemonBinder) }
        }
        try {
            daemonBinder.linkToDeath(deathRecipient, 0)
        } catch (error: Throwable) {
            failure("daemon_link_death_failed", error)
            connectionState.fail(
                attempt.generation,
                "监测服务连接失败：" + AutoScaleUserService.message(error) + "。请点击“重新连接监测服务”。"
            )
            return null
        }
        synchronized(LOCK) {
            if (!gate.isCurrent(attempt.session) || !connectionState.connected(attempt.generation)) {
                runCatching { daemonBinder.unlinkToDeath(deathRecipient, 0) }
                event("daemon_register_stale", "attempt=${attempt.generation}")
                return null
            }
            val previousRemote = remote
            val previousDeath = daemonDeath
            if (previousRemote != null && previousDeath != null) {
                runCatching { previousRemote.unlinkToDeath(previousDeath, 0) }
            }
            remote = daemonBinder
            remoteBackend = attempt.session.backend
            daemonDeath = deathRecipient
            cached = ServiceSnapshot(-1L, "{}")
            sent = ""
            lastError = ""
            activeGeneration = attempt.generation
            exitedIdentity = null
        }
        event(
            "daemon_connected",
            "attempt=${attempt.generation} pid=$daemonPid version=$serviceVersion backend=${attempt.session.backend.name}"
        )
        worker.execute { refresh(false) }
        return life
    }

    /** Binder 死亡是进程退出的直接证据；记录后供切换/恢复判断旧实例是否已确认退出。 */
    private fun handleInstanceDied(session: PrivilegeSession, attemptGeneration: Long, binder: IBinder? = remote) {
        val callback = AutoScaleBridgePolicy.ConnectionIdentity(session.backend, attemptGeneration, binderIdentity(binder))
        val current = AutoScaleBridgePolicy.ConnectionIdentity(session.backend, activeGeneration, binderIdentity(remote))
        if (!AutoScaleBridgePolicy.acceptDeath(current, callback)) return
        exitedIdentity = callback
        if (connectionState.lost(
                attemptGeneration,
                "监测服务已断开，请点击“重新连接监测服务”。"
            )
        ) {
            event("service_binder_died", "attempt=$attemptGeneration backend=${session.backend.name}")
            clearRemote()
            lastError = ""
        }
    }

    private fun binderIdentity(binder: IBinder?): String = binder?.let { Integer.toHexString(System.identityHashCode(it)) } ?: "none"

    private fun hasLiveRemote(): Boolean = listOfNotNull(remote, recoveryRestoreTarget)
        .any { runCatching { it.isBinderAlive() }.getOrDefault(false) }

    private fun clearRemote() {
        synchronized(LOCK) {
            val previous = remote
            val death = daemonDeath
            if (previous != null && death != null) runCatching { previous.unlinkToDeath(death, 0) }
            remote = null
            daemonDeath = null
            remoteBackend = null
            cached = ServiceSnapshot(-1L, "{}")
            sent = ""
        }
    }

    private fun detachShizuku(remove: Boolean) {
        val args = shizukuArgs
        val connection = shizukuConnection
        shizukuConnection = null
        if (args != null && connection != null) {
            runCatching { Shizuku.unbindUserService(args, connection, remove) }
        }
    }

    private fun beginLocalAdbConnection(
        app: Context,
        adbStatus: LocalAdbStatus,
        session: PrivilegeSession,
        reason: String
    ) {
        if (Build.VERSION.SDK_INT < 34 || !adbStatus.ready) return
        if (session.backend != PrivilegeBackend.LOCAL_ADB) return
        val barrier = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).read()
        if (barrier.blocksAutoScale || hasLiveRemote()) return
        val lease = gate.tryAcquire(PrivilegeOperation.AUTO_SCALE)
        if (lease == null) {
            change("launch_deferred", "reason=gate state=${gate.state}")
            return
        }
        try {
            if (lease.session != session) {
                change("launch_deferred", "reason=session_changed")
                return
            }
            if (hasLiveRemote() || PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).read().blocksAutoScale) return
            val evidence = runCatching {
                AutoScaleRecoveryProbe.classify(LocalAdbRuntime.execShell(app,
                    AutoScaleRecoveryProbe.command(app.packageName, Process.myUid(), -1, normalLaunch = true)))
            }.getOrDefault(AutoScaleRecoveryProbe.Result.UNKNOWN)
            change("daemon_launch_probe", "mode=current_identity evidence=$evidence")
            if (evidence != AutoScaleRecoveryProbe.Result.GONE_SAFE) {
                event("daemon_launch_deferred", "reason=old_instance_or_ledger evidence=$evidence")
                // 正常启动同样不能绕过未知旧实例；释放当前操作门禁后走统一恢复。
                worker.execute { afterHandover(handover(app).reconnect()) }
                return
            }
            clearRemote()
            val generation = connectionState.begin()
            val token = UUID.randomUUID().toString()
            val attempt = LocalAdbAttempt(session, generation, token)
            synchronized(LOCK) { expectedLocalAdb = attempt }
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
                    serviceVersion = AutoScaleUserService.SERVICE_VERSION
                )
                event(
                    "daemon_launch",
                    "attempt=$generation reason=$reason transport=${adbStatus.transport.name} " +
                        "service_version=${AutoScaleUserService.SERVICE_VERSION}"
                )
                val result = LocalAdbRuntime.execShell(app, cmd, timeoutMs = 15_000)
                if (result.exitCode != 0) {
                    synchronized(LOCK) {
                        if (expectedLocalAdb === attempt) expectedLocalAdb = null
                    }
                    val message = "本机 ADB 启动监测服务失败（退出码 ${result.exitCode}）。请确认本机 ADB 授权后点击“重新连接监测服务”。"
                    connectionState.fail(generation, message)
                    reportConnectionError(message, generation)
                } else {
                    event(
                        "daemon_launch_dispatched",
                        "attempt=$generation transport=${adbStatus.transport.name}"
                    )
                }
            } catch (error: Throwable) {
                synchronized(LOCK) {
                    if (expectedLocalAdb === attempt) expectedLocalAdb = null
                }
                failure("daemon_launch_failed", error)
                val message = "本机 ADB 启动监测服务失败：" + AutoScaleUserService.message(error) +
                    "。请点击“重新连接监测服务”。"
                connectionState.fail(generation, message)
                reportConnectionError(message, generation)
            }
        } finally {
            lease.close()
        }
    }

    private fun beginShizukuConnection(app: Context, session: PrivilegeSession, reason: String) {
        if (session.backend != PrivilegeBackend.SHIZUKU) return
        val barrier = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).read()
        if (barrier.blocksAutoScale || hasLiveRemote()) return
        val args = shizukuArgs ?: Shizuku.UserServiceArgs(
            ComponentName(app, AutoScaleUserService::class.java)
        )
            .daemon(true)
            .tag(USER_SERVICE_TAG)
            .version(AutoScaleUserService.SERVICE_VERSION)
            .processNameSuffix("auto_scale")
            .debuggable(false)
            .also { shizukuArgs = it }
        val lease = gate.tryAcquire(PrivilegeOperation.AUTO_SCALE)
        if (lease == null) {
            change("bind_deferred", "reason=gate state=${gate.state}")
            return
        }
        try {
            if (lease.session != session) {
                change("bind_deferred", "reason=session_changed")
                return
            }
            clearRemote()
            detachShizuku(remove = false)
            val generation = connectionState.begin()
            val connection = ShizukuConnection(session, generation)
            shizukuConnection = connection
            try {
                event(
                    "shizuku_bind",
                    "attempt=$generation reason=$reason service_version=${AutoScaleUserService.SERVICE_VERSION}"
                )
                Shizuku.bindUserService(args, connection)
            } catch (error: Throwable) {
                failure("shizuku_bind_failed", error)
                connectionState.fail(
                    generation,
                    "Shizuku 监测服务连接失败：" + AutoScaleUserService.message(error) +
                        "。请点击“重新连接监测服务”。"
                )
            }
        } finally {
            lease.close()
        }
    }

    private fun shizukuConnected(connection: ShizukuConnection, binder: IBinder?) {
        val current = gate.session
        val accepted = binder != null && shizukuConnection === connection &&
            AutoScaleDaemonProtocol.acceptsRegistration(
                expectedVersion = AutoScaleUserService.SERVICE_VERSION,
                receivedVersion = AutoScaleUserService.SERVICE_VERSION,
                tokenMatches = true,
                binderAlive = runCatching { binder.pingBinder() }.getOrDefault(false),
                expected = connection.session,
                current = current,
                gateCurrent = gate.isCurrent(current),
                canBind = connectionState.canBind(connection.generation)
            )
        if (!accepted) {
            event(
                "shizuku_connect_rejected",
                "reason=backend_generation attempt=${connection.generation} backend=${current.backend.name}"
            )
            if (shizukuConnection === connection) {
                shizukuConnection = null
                val args = shizukuArgs
                if (args != null && binder != null) {
                    runCatching { Shizuku.unbindUserService(args, connection, true) }
                }
            }
            return
        }
        val deathRecipient = IBinder.DeathRecipient {
            worker.execute { handleInstanceDied(connection.session, connection.generation, binder) }
        }
        try {
            binder.linkToDeath(deathRecipient, 0)
        } catch (error: Throwable) {
            failure("shizuku_link_death_failed", error)
            connectionState.fail(
                connection.generation,
                "监测服务连接失败：" + AutoScaleUserService.message(error) + "。请点击“重新连接监测服务”。"
            )
            return
        }
        synchronized(LOCK) {
            if (!gate.isCurrent(connection.session) ||
                !connectionState.connected(connection.generation) ||
                shizukuConnection !== connection
            ) {
                runCatching { binder.unlinkToDeath(deathRecipient, 0) }
                event("shizuku_connect_stale", "attempt=${connection.generation}")
                return
            }
            val previousRemote = remote
            val previousDeath = daemonDeath
            if (previousRemote != null && previousDeath != null) {
                runCatching { previousRemote.unlinkToDeath(previousDeath, 0) }
            }
            remote = binder
            remoteBackend = connection.session.backend
            daemonDeath = deathRecipient
            cached = ServiceSnapshot(-1L, "{}")
            sent = ""
            lastError = ""
            activeGeneration = connection.generation
            exitedIdentity = null
        }
        event(
            "shizuku_connected",
            "attempt=${connection.generation} api=${shizukuState?.apiVersion ?: -1} " +
                "version=${AutoScaleUserService.SERVICE_VERSION}"
        )
        worker.execute { refresh(false) }
    }

    private fun shizukuDisconnected(connection: ShizukuConnection) {
        if (shizukuConnection !== connection) return
        if (hasLiveRemote()) {
            lastError = "Shizuku 连接已断开，旧监测服务退出尚未确认，请重新连接以安全恢复。"
            return
        }
        shizukuConnection = null
        if (connectionState.lost(
                connection.generation,
                "监测服务已断开，请点击“重新连接监测服务”。"
            )
        ) {
            event("shizuku_disconnected", "attempt=${connection.generation}")
            clearRemote()
            lastError = ""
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

    private fun configJson(session: PrivilegeSession): String {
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
            .put("backend", session.backend.name)
            .put("serviceVersion", AutoScaleUserService.SERVICE_VERSION)
            .toString()
    }

    private fun privilegeBinder(session: PrivilegeSession): IBinder? = when (session.backend) {
        PrivilegeBackend.LOCAL_ADB -> null
        PrivilegeBackend.SHIZUKU -> runCatching { Shizuku.getBinder() }.getOrNull()
            ?: throw IllegalStateException("Shizuku 特权服务连接不可用")
    }

    /** 三参握手：配置、客户端 life Binder、可空特权服务 Binder（ADB 传 null）。 */
    private fun transactOn(
        target: IBinder,
        code: Int,
        json: String?,
        privilegeBinder: IBinder?
    ): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AutoScaleUserService.DESCRIPTOR)
            if (code == AutoScaleUserService.CONFIGURE) {
                data.writeString(json)
                data.writeStrongBinder(life)
                data.writeStrongBinder(privilegeBinder)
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

    private fun refresh(forceProbe: Boolean = false) {
        val app = context ?: return
        if (Build.VERSION.SDK_INT < 34) return
        adoptStoredSession(app)
        if (gate.state != PrivilegeOperationState.IDLE) {
            change("refresh_frozen", "reason=gate state=${gate.state}")
            return
        }
        val session = gate.session
        val recovery = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).read()
        if (recovery.blocksAutoScale) {
            change("recovery_barrier", "status=${recovery.status.name} blocked=true")
            retryRecovery(app)
            return
        } else {
            change("recovery_barrier", "status=CLEAR blocked=false")
        }
        try {
            when (session.backend) {
                PrivilegeBackend.LOCAL_ADB -> refreshLocalAdb(app, session, forceProbe, false)
                PrivilegeBackend.SHIZUKU -> refreshShizuku(app, session, forceProbe, false)
            }
        } catch (error: Throwable) {
            failure("refresh_failed", error)
            lastError = AutoScaleUserService.message(error)
            val target = remote
            if (target != null && !target.isBinderAlive()) {
                handleInstanceDied(session, activeGeneration)
            }
        }
    }

    private fun refreshLocalAdb(
        app: Context,
        session: PrivilegeSession,
        forceProbe: Boolean,
        recoveryOnly: Boolean
    ) {
        val currentRemote = remote
        if (currentRemote != null) {
            if (!currentRemote.isBinderAlive()) {
                handleInstanceDied(session, activeGeneration)
                return
            }
            localAdbStatus = LocalAdbRuntime.cachedStatus() ?: localAdbStatus
            pollConnected(session, currentRemote, recoveryOnly)
            return
        }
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
                beginLocalAdbConnection(
                    app,
                    adbStatus,
                    session,
                    reason = if (forceProbe) "force" else "auto"
                )
            } else if (connectionState.canAutoRecover()) {
                event(
                    "auto_recover_retry",
                    "prev_attempt=$activeGeneration delay_ms=${connectionState.autoRecoverDelayMs()}"
                )
                beginLocalAdbConnection(app, adbStatus, session, reason = "auto_recover")
            }
        }
    }

    private fun refreshShizuku(
        app: Context,
        session: PrivilegeSession,
        forceProbe: Boolean,
        recoveryOnly: Boolean
    ) {
        val currentRemote = remote
        if (currentRemote != null) {
            if (!currentRemote.isBinderAlive()) {
                handleInstanceDied(session, activeGeneration)
                return
            }
            pollConnected(session, currentRemote, recoveryOnly)
            return
        }
        val state = runCatching { ShizukuGateway.state(app) }.getOrElse { error ->
            failure("shizuku_state_failed", error)
            return
        }
        shizukuState = state
        change(
            "shizuku_state",
            "running=${state.running} granted=${state.granted} preV11=${state.preV11} api=${state.apiVersion}"
        )
        if (!state.androidSupported || !state.running || !state.granted || state.preV11) {
            reportConnectionError(connectionState.error(), activeGeneration)
            return
        }
        if (connectionState.needsStart()) {
            beginShizukuConnection(app, session, reason = if (forceProbe) "force" else "auto")
        } else if (connectionState.canAutoRecover()) {
            event(
                "auto_recover_retry",
                "prev_attempt=$activeGeneration delay_ms=${connectionState.autoRecoverDelayMs()} backend=SHIZUKU"
            )
            beginShizukuConnection(app, session, reason = "auto_recover")
        }
    }

    private fun pollConnected(
        session: PrivilegeSession,
        target: IBinder,
        recoveryOnly: Boolean
    ) {
        val generation = activeGeneration
        if (recoveryOnly) {
            if (recoveryRestoreTarget !== target) {
                recoveryRestoreTarget = target
                runCatching { transactOn(target, AutoScaleUserService.RESTORE, null, null) }
                    .onFailure { failure("recovery_restore_failed", it) }
                event("recovery_restore_sent", "attempt=$generation backend=${session.backend.name}")
            }
        } else {
            recoveryRestoreTarget = null
            val config = configJson(session)
            if (config != sent) {
                val lease = gate.tryAcquire(PrivilegeOperation.AUTO_SCALE)
                if (lease == null) {
                    change("configure_deferred", "reason=gate state=${gate.state}")
                } else {
                    try {
                        if (!gate.isCurrent(session)) {
                            change("configure_stale", "attempt=$generation")
                            return
                        }
                        transactOn(target, AutoScaleUserService.CONFIGURE, config, privilegeBinder(session))
                        sent = config
                        event("configure_sent", "attempt=$generation backend=${session.backend.name}")
                    } finally {
                        lease.close()
                    }
                }
            }
        }
        val snapshot = transactOn(target, AutoScaleUserService.STATE, null, null)
        when (connectionState.observeSnapshot(
            generation, session.backend, AutoScaleUserService.SERVICE_VERSION, snapshot
        )) {
            AutoScaleBridgePolicy.StateDisposition.Retry -> {
                change("service_state_initializing", "attempt=$generation backend=${session.backend.name}")
                worker.schedule({ refresh(false) }, RESTORE_POLL_MS, TimeUnit.MILLISECONDS)
                return
            }
            AutoScaleBridgePolicy.StateDisposition.Reject -> {
                lastError = connectionState.error()
                event("service_state_rejected", "reason=backend_or_version backend=${session.backend.name}")
                // 保留存活句柄供恢复/重连核验，不能丢弃后立即拉起第二实例。
                return
            }
            AutoScaleBridgePolicy.StateDisposition.Accept -> Unit
        }
        // 陈旧回调不得覆盖新后端状态：切换/恢复或会话变化后丢弃本轮快照。
        if (!gate.isCurrent(session)) {
            change("service_state_stale", "attempt=$generation backend=${session.backend.name}")
            return
        }
        cached = ServiceSnapshot(generation, snapshot)
        val json = JSONObject(snapshot)
        val preferences = store()
        preferences.edit()
            .putBoolean("pendingRestore", json.optBoolean("pendingRestore", true))
            .apply()
        synchronized(LOCK) {
            if (AutoScaleBridgePolicy.shouldPersistStopped(recoveryOnly, preferences.getBoolean("enabled", false)) &&
                json.optString("revision") == preferences.getString("revision", "initial") &&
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
                // status / error 是服务侧的自由文本（含应用名），只记长度避免把应用名带进诊断。
                " status_len=" + json.optString("status").length +
                " error_len=" + json.optString("error").length
        )
        lastError = ""
    }

    fun state(c: Context): String {
        ensure(c)
        val app = context ?: c.applicationContext
        try {
            val session = gate.session
            val generation = activeGeneration
            val snapshot = cached
            val target = remote
            val service = JSONObject(
                if (generation > 0L && snapshot.generation == generation) snapshot.json else "{}"
            )
            val adbStatus = localAdbStatus ?: LocalAdbRuntime.cachedStatus()
            val adbReady = adbStatus?.ready == true
            val connected = generation > 0L && connectionState.ready(generation) &&
                remoteBackend == session.backend && target != null && target.isBinderAlive()
            val requested = settings()
            val rules = AutoScaleRules.parse(requested.rulesJson)
            val first = rules.first()
            val acknowledged = connected && service.optString("revision") == requested.revision
            val enabled = if (acknowledged) service.optBoolean("enabled", false) else requested.enabled
            val active = connected && acknowledged && service.optBoolean("active", false)
            val connectionFailure = connectionState.error()
            reportConnectionError(connectionFailure, generation)
            val recoveryBlocked = runCatching {
                PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).read().blocksAutoScale
            }.getOrDefault(true)
            val shizuku = shizukuState
            val selectedReady = if (session.backend == PrivilegeBackend.LOCAL_ADB) adbReady || connected else
                shizuku?.let { it.running && it.granted && !it.preV11 } == true
            val status = when {
                Build.VERSION.SDK_INT < 34 -> "需要 Android 14 或更高版本"
                recoveryBlocked -> "执行方式已更改，自动缩放待恢复"
                connected -> service.optString("status", "正在连接")
                session.backend == PrivilegeBackend.SHIZUKU -> when {
                    shizuku == null -> "正在检测 Shizuku 状态"
                    !shizuku.running -> "请先启动 Shizuku"
                    shizuku.preV11 -> "Shizuku 服务版本过低"
                    !shizuku.granted -> "请授权 Shizuku"
                    connectionFailure.isNotEmpty() -> "独立监测服务连接失败"
                    else -> "正在通过 Shizuku 启动监测服务"
                }
                adbStatus == null -> "正在检测本机 ADB 服务"
                !adbReady -> "请先开启或配置本机 ADB"
                connectionFailure.isNotEmpty() -> "独立监测服务连接失败"
                else -> "正在通过本机 ADB 启动监测服务"
            }
            val errorText = when {
                recoveryBlocked -> "执行方式已更改，自动缩放待恢复；请重试切换或恢复后再启用"
                !connected && session.backend == PrivilegeBackend.SHIZUKU &&
                    shizuku != null && (!shizuku.running || !shizuku.granted || shizuku.preV11) ->
                    shizuku.message
                !connected && session.backend == PrivilegeBackend.LOCAL_ADB &&
                    adbStatus != null && !adbReady && lastError.isBlank() -> adbStatus.message
                !connected && connectionFailure.isNotEmpty() -> connectionFailure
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
                .put("backend", session.backend.name)
                .put("backendGeneration", session.generation)
                .put("recoveryBlocked", recoveryBlocked)
                .put("localAdbReady", selectedReady)
                .put(
                    "localAdbTransport",
                    adbStatus?.transport?.name ?: if (connected) LocalAdbTransportKind.DIRECT_5555.name else LocalAdbTransportKind.NONE.name
                )
                .put("localAdbMessage", if (session.backend == PrivilegeBackend.LOCAL_ADB) {
                    adbStatus?.message ?: "正在检测本机 ADB 服务…"
                } else {
                    shizuku?.message ?: "正在检测 Shizuku 服务…"
                })
                .put("localAdbPort", adbStatus?.directPort ?: LocalAdbSettings.getPort(app))
                .put("permissionGranted", selectedReady)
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
                if (gate.state != PrivilegeOperationState.IDLE) {
                    lastError = "执行方式切换或恢复进行中，请稍后重试"
                    return@execute
                }
                val outcome = handover(app).reconnect()
                event("reconnect_handover", "result=$outcome")
                afterHandover(outcome)
                if (outcome == AutoScaleSwitchStatus.RECOVERED) return@execute
                if (outcome != AutoScaleSwitchStatus.RECOVERED && outcome != AutoScaleSwitchStatus.NOTHING_TO_RECOVER) {
                    lastError = "旧监测服务恢复或退出尚未确认。请在关于页恢复旧执行方式后重试。"
                    return@execute
                }
                lastError = ""
                connectionState.reset()
                clearRemote()
                detachShizuku(remove = false)
                refresh(true)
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
                if (AutoScaleFreeze.frozen(app)) {
                    change("boot_wait", "reason=gate_or_recovery_barrier")
                    return@execute
                }
                val session = gate.session
                val target = remote
                if (target != null && target.isBinderAlive() && connectionState.ready(activeGeneration)) {
                    refresh(false)
                    return@execute
                }
                if (hasLiveRemote()) {
                    val result = handover(app).reconnect()
                    afterHandover(result)
                    return@execute
                }
                when (session.backend) {
                    PrivilegeBackend.LOCAL_ADB -> {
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
                            beginLocalAdbConnection(app, adbStatus, session, reason = "boot_retry")
                        }
                    }
                    PrivilegeBackend.SHIZUKU -> {
                        if (connectionState.error().isNotEmpty()) {
                            event("boot_retry", "attempt=$activeGeneration backend=SHIZUKU")
                            connectionState.reset()
                            clearRemote()
                        }
                        refresh(true)
                    }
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
                if (AutoScaleFreeze.switching(gate.state) || recoveryBlocked(app)) {
                    throw IllegalStateException("执行方式切换或恢复中，请稍后重试")
                }
                when (gate.session.backend) {
                    PrivilegeBackend.LOCAL_ADB -> {
                        val currentRemote = remote
                        val adbReady = (currentRemote != null &&
                            runCatching { currentRemote.pingBinder() }.getOrDefault(false)) ||
                            LocalAdbRuntime.probe(app).ready
                        if (!adbReady) {
                            throw IllegalStateException("请先确保本机 ADB 已就绪")
                        }
                    }
                    PrivilegeBackend.SHIZUKU -> {
                        val state = ShizukuGateway.state(app)
                        if (!state.running) throw IllegalStateException("请先启动 Shizuku")
                        if (state.preV11) throw IllegalStateException("Shizuku 服务版本过低")
                        if (!state.granted) throw IllegalStateException("请授权 Shizuku")
                    }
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

    private fun recoveryBlocked(app: Context): Boolean = runCatching {
        PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).read().blocksAutoScale
    }.getOrDefault(true)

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
                    val lease = gate.tryAcquire(PrivilegeOperation.AUTO_SCALE)
                    if (lease != null) {
                        try {
                            transactOn(target, AutoScaleUserService.RESTORE, null, null)
                            event("restore_sent", "revision=" + shortRevision(restoreRevision))
                        } finally {
                            lease.close()
                        }
                    }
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

    /**
     * 阻塞式切换：必须在后台线程调用（不持门禁等待 UI，不在主线程等待 Binder/进程）。
     * 未来页面选择入口调用本方法；切换完成/离线保存后自动重新读取所选后端与代次。
     */
    fun switchBackend(c: Context, target: PrivilegeBackend): AutoScaleSwitchStatus {
        ensure(c)
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "自动缩放切换会等待 Binder/进程退出，必须在后台线程调用"
        }
        val app = context ?: c.applicationContext
        val result = handover(app).switchTo(target)
        event("backend_switch", "target=${target.name} result=${result.name}")
        afterHandover(result)
        return result
    }

    fun recoverBackend(c: Context): AutoScaleSwitchStatus {
        ensure(c)
        check(Looper.myLooper() != Looper.getMainLooper()) { "恢复必须在后台线程执行" }
        val app = context ?: c.applicationContext
        val result = handover(app).recover()
        event("backend_recover", "result=${result.name}")
        afterHandover(result)
        return result
    }

    fun recoverBackendAsync(c: Context, callback: (AutoScaleSwitchStatus) -> Unit = {}) {
        ensure(c)
        worker.execute { callback(recoverBackend(c)) }
    }

    /** 页面、后台与开机等待共用，冷却期内不反复连接旧执行方式。 */
    fun retryRecovery(c: Context) {
        if (gate.state != PrivilegeOperationState.IDLE) return
        if (!PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(c)).read().blocksAutoScale) return
        val now = SystemClock.elapsedRealtime()
        synchronized(LOCK) {
            if (lastRecoveryAtMs != 0L && now - lastRecoveryAtMs < 20_000L) return
            lastRecoveryAtMs = now
        }
        recoverBackendAsync(c)
    }

    /** 页面入口使用的异步切换：不阻塞主线程，结果在后台线程回调。 */
    fun switchBackendAsync(
        c: Context,
        target: PrivilegeBackend,
        callback: (AutoScaleSwitchStatus) -> Unit
    ) {
        ensure(c)
        val app = context ?: c.applicationContext
        worker.execute {
            val result = runCatching { handover(app).switchTo(target) }
                .getOrElse { error ->
                    failure("backend_switch_failed", error)
                    AutoScaleSwitchStatus.FAILED
                }
            event("backend_switch", "target=${target.name} result=${result.name}")
            afterHandover(result)
            runCatching { callback(result) }
        }
    }

    private fun handover(app: Context): AutoScaleHandover = AutoScaleHandover(
        journal = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)),
        gate = gate,
        port = handoverPort(app),
        saveChoice = { backend ->
            runCatching {
                ToolboxPreferences.privilegeBackend(app).edit()
                    .putString("backend", backend.name)
                    .commit()
            }.getOrDefault(false)
        },
        restoreTimeoutMs = RESTORE_TIMEOUT_MS,
        exitTimeoutMs = EXIT_TIMEOUT_MS
    )

    private fun afterHandover(result: AutoScaleSwitchStatus) {
        when (result) {
            AutoScaleSwitchStatus.COMPLETED,
            AutoScaleSwitchStatus.RECOVERED -> {
                connectionState.reset()
                clearRemote()
                detachShizuku(remove = false)
                exitedIdentity = null
                recoveryRestoreTarget = null
                recoveryBackend = null
                store().edit().putBoolean("pendingRestore", false).commit()
                sent = ""
                lastError = ""
                worker.execute { refresh(true) }
            }
            AutoScaleSwitchStatus.OFFLINE_SAVED_PAUSED -> {
                // 保留可恢复的旧 Binder 与身份；当前全局选择可以用于其他功能，但不启动第二守护。
                lastError = "自动缩放待恢复。请在关于页恢复旧执行方式。"
                retryRecovery(context ?: return)
            }
            else -> Unit
        }
    }

    private fun probeOldLedger(app: Context, record: PrivilegeSwitchRecord, restoredPid: Int = -1): AutoScaleRecoveryProbe.Result {
        val currentIdentity = AutoScaleRecoveryProbe.reconnectUsesCurrentIdentity(record, gate.session.backend)
        val command = AutoScaleRecoveryProbe.command(app.packageName, Process.myUid(), record.oldExecutionUid, restoredPid,
            normalLaunch = currentIdentity)
        change("recovery_probe_mode", "old=${record.oldBackend} target=${record.targetBackend} selected=${gate.session.backend} " +
            "reconnect=${record.reconnect} old_uid=${record.oldExecutionUid} current_identity=$currentIdentity restored_instance=${restoredPid > 0}")
        recoveryLedgerUid = -1
        return runCatching {
            // 此处只读核验旧实例，不修改选择、不执行其他业务、不向旧目录写入。
            val result = AutoScaleRecoveryProbe.readOldLedger(record.oldBackend, gate.session.backend) { backend ->
                when (backend) {
                    PrivilegeBackend.LOCAL_ADB -> {
                        if (LocalAdbRuntime.probe(app).ready) LocalAdbRuntime.execShell(app, command) else null
                    }
                    PrivilegeBackend.SHIZUKU -> {
                        val state = ShizukuGateway.state(app)
                        if (state.running && state.granted && !state.preV11) ShizukuShellTransport.session().exec(command) else null
                    }
                }
            } ?: return AutoScaleRecoveryProbe.Result.UNKNOWN.also {
                event("recovery_probe_unavailable", "old=${record.oldBackend} selected=${gate.session.backend}")
            }
            recoveryLedgerUid = AutoScaleRecoveryProbe.pendingLedgerUid(result)
            AutoScaleRecoveryProbe.classify(result)
        }.getOrElse { error ->
            event("recovery_probe_failed", "old=${record.oldBackend} error=${error.javaClass.simpleName}")
            AutoScaleRecoveryProbe.Result.UNKNOWN
        }
    }

    private fun bindRecoveryShizuku(app: Context, record: PrivilegeSwitchRecord, pendingLedger: Boolean): Boolean {
        check(AutoScaleFreeze.switching(gate.state))
        val state = runCatching { ShizukuGateway.state(app) }.getOrNull()
        if (state?.let { it.running && it.granted && !it.preV11 } != true) return false
        val uid = runCatching { Shizuku.getUid() }.getOrDefault(-1)
        if (!AutoScaleRecoveryProbe.canRecoverShizuku(record.oldExecutionUid, recoveryLedgerUid, uid, pendingLedger)) {
            lastError = "旧 Shizuku 身份与当前服务不同或尚未确认，请使用原授权身份恢复旧账本。"
            event("recovery_bind_deferred", "old=SHIZUKU reason=identity_unverified pending_ledger=$pendingLedger")
            return false
        }
        val future = CompletableFuture<IBinder>()
        val args = shizukuArgs ?: Shizuku.UserServiceArgs(ComponentName(app, AutoScaleUserService::class.java))
            .daemon(true).tag(USER_SERVICE_TAG).version(AutoScaleUserService.SERVICE_VERSION)
            .processNameSuffix("auto_scale").debuggable(false).also { shizukuArgs = it }
        val connection = ShizukuConnection(PrivilegeSession(PrivilegeBackend.SHIZUKU, record.generation),
            record.generation, future)
        shizukuConnection = connection
        return runCatching {
            Shizuku.bindUserService(args, connection)
            recoveryRestoreTarget = future.get(RESTORE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            recoveryBackend = PrivilegeBackend.SHIZUKU
            event("recovery_bound", "old=SHIZUKU")
            true
        }.getOrElse {
            future.cancel(false)
            runCatching { Shizuku.unbindUserService(args, connection, false) }
            event("recovery_bind_failed", "old=SHIZUKU error=${it.javaClass.simpleName}")
            false
        }
    }

    private fun launchRecoveryLocalAdb(app: Context, record: PrivilegeSwitchRecord): Boolean {
        check(AutoScaleFreeze.switching(gate.state))
        // 只有旧账本只读核验已确认没有活跃守护后才能来到这里；恢复实例永不收到启用配置。
        if (!LocalAdbRuntime.probe(app).ready || hasLiveRemote()) return false
        val uid = runCatching { LocalAdbRuntime.execShell(app, "id -u").stdout.trim().toInt() }.getOrDefault(-1)
        if (uid != recoveryLedgerUid || (record.oldExecutionUid != -1 && record.oldExecutionUid != uid)) {
            lastError = "旧账本属于不同执行身份，请使用原本机 ADB 身份恢复。"
            return false
        }
        val future = CompletableFuture<IBinder>()
        val attempt = LocalAdbAttempt(PrivilegeSession(PrivilegeBackend.LOCAL_ADB, record.generation),
            record.generation, UUID.randomUUID().toString(), future)
        synchronized(LOCK) { expectedLocalAdb = attempt }
        return try {
            val command = AutoScaleDaemonProtocol.buildLaunchCommand(app.packageName, Process.myUid(),
                "${app.packageName}.autoscale.daemon", attempt.token, AutoScaleUserService.SERVICE_VERSION)
            if (LocalAdbRuntime.execShell(app, command).exitCode != 0) return false
            recoveryRestoreTarget = future.get(RESTORE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            recoveryBackend = PrivilegeBackend.LOCAL_ADB
            event("recovery_bound", "old=LOCAL_ADB mode=restore_only")
            true
        } catch (error: Throwable) {
            event("recovery_bind_failed", "old=LOCAL_ADB error=${error.javaClass.simpleName}")
            false
        } finally {
            future.cancel(false)
            synchronized(LOCK) { if (expectedLocalAdb === attempt) expectedLocalAdb = null }
        }
    }

    private fun handoverPort(app: Context): AutoScaleHandover.Port = object : AutoScaleHandover.Port {
        private var oldBackend: PrivilegeBackend? = null
        private fun target(): IBinder? = recoveryRestoreTarget?.takeIf { recoveryBackend == oldBackend }
            ?: remote?.takeIf { remoteBackend == oldBackend }

        override fun bootCount(): Int = runCatching {
            Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)

        private fun snapshot(old: PrivilegeBackend): String? {
            val binder = remote?.takeIf { remoteBackend == old }
                ?: recoveryRestoreTarget?.takeIf { recoveryBackend == old } ?: return null
            return runCatching { transactOn(binder, AutoScaleUserService.STATE, null, null) }.getOrNull()
        }

        override fun instanceId(old: PrivilegeBackend): String? = snapshot(old)?.let { AutoScaleRecoveryProbe.instanceId(it, old) }
        override fun executionUid(old: PrivilegeBackend): Int = snapshot(old)?.let(AutoScaleRecoveryProbe::executionUid) ?: -1

        override fun oldState(old: PrivilegeBackend): AutoScaleOldInstanceState {
            oldBackend = old
            if (target()?.let { runCatching { it.isBinderAlive() }.getOrDefault(false) } == true) {
                return AutoScaleOldInstanceState.CONNECTED
            }
            val exited = exitedIdentity
            val record = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).read().record
                ?: return AutoScaleOldInstanceState.UNKNOWN
            if (record.restoreState == dev.deepal.toolbox.privilege.PrivilegeRestoreState.CONFIRMED &&
                exited != null && exited.backend == old && exited.generation == activeGeneration) {
                return AutoScaleOldInstanceState.CONFIRMED_GONE
            }
            var evidence = AutoScaleRecoveryProbe.Result.UNKNOWN
            return AutoScaleRecoveryProbe.disconnectedState(old, Build.VERSION.SDK_INT,
                probe = {
                    probeOldLedger(app, record).also {
                        evidence = it
                        event("recovery_probe", "old=$old evidence=$it")
                        lastError = when (it) {
                            AutoScaleRecoveryProbe.Result.GONE_SAFE -> ""
                            AutoScaleRecoveryProbe.Result.LEDGER_PENDING -> "旧账本尚未恢复，请连接旧执行方式后在关于页重试。"
                            AutoScaleRecoveryProbe.Result.RUNNING -> "旧监测服务仍存活，正在等待恢复后退出，请稍后在关于页重试。"
                            AutoScaleRecoveryProbe.Result.UNKNOWN -> "无法读取或核验旧服务账本，请保持旧执行方式可用后在关于页重试。"
                        }
                    }
                },
                confirmGone = {
                    if (Build.VERSION.SDK_INT < 34) event("recovery_probe", "old=$old reason=unsupported_api android_api=${Build.VERSION.SDK_INT}")
                    store().edit().putBoolean("pendingRestore", false).commit()
                },
                bindShizuku = { bindRecoveryShizuku(app, record, evidence == AutoScaleRecoveryProbe.Result.LEDGER_PENDING) },
                recoverLocalAdb = { launchRecoveryLocalAdb(app, record) })
        }

        override fun pendingRestoreFlag(): Boolean = runCatching {
            store().getBoolean("pendingRestore", false)
        }.getOrDefault(true)

        override fun sendRestore(): Boolean {
            val target = target() ?: return false
            return runCatching {
                transactOn(target, AutoScaleUserService.RESTORE, null, null)
                true
            }.getOrDefault(false)
        }

        override fun awaitRestored(timeoutMs: Long): Boolean {
            val target = target() ?: return false
            return AutoScaleRestoreAwaiter(
                backend = oldBackend ?: return false,
                version = AutoScaleUserService.SERVICE_VERSION,
                current = { target() === target && runCatching { target.isBinderAlive() }.getOrDefault(false) },
                read = {
                    runCatching { transactOn(target, AutoScaleUserService.STATE, null, null) }.getOrNull()
                },
                confirmed = confirmed@{
                    val record = PrivilegeSwitchJournal(ToolboxPreferences.privilegeSwitch(app)).read().record
                    val raw = runCatching { transactOn(target, AutoScaleUserService.STATE, null, null) }.getOrNull()
                    val identity = raw?.let { AutoScaleRecoveryProbe.instanceId(it, oldBackend ?: return@confirmed false) }
                    val inMemoryOriginal = remote === target && remoteBackend == oldBackend
                    val recordedOriginal = identity != null && identity == record?.oldInstanceId
                    if (!inMemoryOriginal && !recordedOriginal) {
                        // 新恢复实例必须能只读证明：除自己以外没有旧进程，所有原账本已安全恢复。
                        val pid = runCatching { JSONObject(raw ?: "{}").getInt("pid") }.getOrDefault(-1)
                        if (record == null || identity == null || pid <= 0 ||
                            probeOldLedger(app, record, restoredPid = pid) != AutoScaleRecoveryProbe.Result.GONE_SAFE) {
                            return@confirmed false
                        }
                    }
                    event("recovery_identity_verified", "old=$oldBackend recorded_match=$recordedOriginal memory_match=$inMemoryOriginal")
                    // 旧进程身份已核对；清除过期偏好，避免延迟死亡在下一次恢复时再次阻塞。
                    store().edit().putBoolean("pendingRestore", false).commit()
                },
                now = { SystemClock.elapsedRealtime() },
                pause = { runCatching { Thread.sleep(RESTORE_POLL_MS) } }
            ).await(timeoutMs)
        }

        override fun requestExit(old: PrivilegeBackend): Boolean {
            return when (old) {
                PrivilegeBackend.LOCAL_ADB -> {
                    val target = target() ?: return false
                    runCatching {
                        transactOn(target, AutoScaleUserService.DESTROY, null, null)
                        true
                    }.getOrDefault(false)
                }
                PrivilegeBackend.SHIZUKU -> runCatching {
                    val args = shizukuArgs ?: return@runCatching false
                    val connection = shizukuConnection ?: return@runCatching false
                    Shizuku.unbindUserService(args, connection, true)
                    true
                }.getOrDefault(false)
            }
        }

        override fun awaitExit(old: PrivilegeBackend, timeoutMs: Long): Boolean {
            val target = target()
            if (target == null) return exitedIdentity?.backend == old && exitedIdentity?.generation == activeGeneration
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < deadline) {
                if (!runCatching { target.isBinderAlive() }.getOrDefault(false)) {
                    exitedIdentity = AutoScaleBridgePolicy.ConnectionIdentity(old, activeGeneration, binderIdentity(target))
                    return true
                }
                runCatching { Thread.sleep(EXIT_POLL_MS) }
            }
            return false
        }
    }
}
