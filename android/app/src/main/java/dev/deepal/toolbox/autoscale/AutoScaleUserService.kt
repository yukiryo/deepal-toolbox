package dev.deepal.toolbox.autoscale

import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import org.json.JSONObject

/** 本机 ADB 拉起的独立监测守护进程服务：Activity 导航不拥有此服务。 */
class AutoScaleUserService(
    val ownerPackage: String,
    val ownerUid: Int
) : Binder() {

    companion object {
        const val DESCRIPTOR = "dev.deepal.toolbox.autoscale.UserService.v1"
        const val STATE = 1
        const val CONFIGURE = 2
        const val RESTORE = 3
        const val DESTROY = 16777115

        fun message(error: Throwable): String {
            var current = error
            while (true) {
                val cause = current.cause ?: break
                current = cause
            }
            val text = current.message
            return current.javaClass.simpleName + if (text == null) "" else ": " + text
        }
    }

    val handler: Handler
    internal var port: AndroidTaskPort? = null
    var engine: TransactionEngine? = null

    @Volatile
    var snapshot =
        "{\"enabled\":false,\"active\":false,\"pendingRestore\":true,\"status\":\"正在检查恢复记录\"}"

    internal var rules = AutoScaleRules.empty()
    var packageName = ""
    var label = ""
    var revision = ""
    var error = ""
    var status = "正在连接"
    var lastSignature = ""
    var activePackageName = ""
    var activeAppLabel = ""
    var percent = 100
    var activeScalePercent = 100
    var appliedWidth = 0
    var appliedHeight = 0
    var enabled = false
    var ready = false
    var stopped = false
    var capabilityChecked = false
    var startupConflict = false
    var missingSince = 0L
    var client: IBinder? = null

    private val clientDeath: IBinder.DeathRecipient
    val tick: Runnable

    init {
        val workerThread = HandlerThread("deepal-auto-scale")
        workerThread.start()
        handler = Handler(workerThread.looper)
        clientDeath = IBinder.DeathRecipient {
            handler.post {
                stop("工具箱进程结束，已请求恢复")
                System.exit(0)
            }
        }
        attachInterface(null, DESCRIPTOR)
        tick = object : Runnable {
            override fun run() {
                var retryLater = false
                try {
                    val engineValue = engine
                    if (engineValue != null && !enabled && engineValue.pending != null) {
                        if (restoreOwned()) {
                            status = "已补恢复"
                            error = ""
                            ready = true
                        } else {
                            status = engineValue.status
                            error = engineValue.error
                            stopped = true
                        }
                    }
                    if (enabled) monitor()
                } catch (retryable: RetryableTaskException) {
                    // Closing/switching the target removes its task token before the restore read.
                    // This is a normal transition, not a reason to persist enabled=false and make
                    // the user switch the whole feature back on.
                    engine?.active = false
                    clearActive()
                    appliedWidth = 0
                    appliedHeight = 0
                    status = "目标应用切换中，已保留恢复记录"
                    error = ""
                    retryLater = true
                } catch (failure: Exception) {
                    enabled = false
                    stopped = true
                    engine?.active = false
                    clearActive()
                    status = if (engine?.pending != null) "监测中断，恢复待重试" else "无法安全应用缩放"
                    error = message(failure)
                }
                publish()
                handler.removeCallbacks(this)
                handler.postDelayed(this, if (retryLater) 1200L else if (enabled) 250L else 1200L)
            }
        }
        handler.post {
            try {
                if (Build.VERSION.SDK_INT < 34) {
                    throw IllegalStateException("需要 Android 14 或更高版本")
                }
                val taskPort = AndroidTaskPort(ownerPackage, ownerUid)
                port = taskPort
                val transactionEngine = TransactionEngine(taskPort, taskPort.load())
                engine = transactionEngine
                if (!transactionEngine.restore()) {
                    stopped = true
                    startupConflict = true
                    ready = true
                    status = transactionEngine.status
                    error = transactionEngine.error
                } else {
                    ready = true
                    status = "已连接，等待启用"
                }
            } catch (failure: Exception) {
                error = message(failure)
                status = "无法安全初始化任务缩放"
            }
            capabilityChecked = true
            publish()
            handler.postDelayed(tick, 1200L)
        }
    }

    private fun publish() {
        try {
            val engineValue = engine
            val active = enabled && engineValue != null && engineValue.active
            snapshot = JSONObject()
                .put("enabled", enabled)
                .put("rules", rules.json())
                .put("packageName", packageName)
                .put("appLabel", label)
                .put("scalePercent", percent)
                .put("status", status)
                .put("error", error)
                .put("revision", revision)
                .put("active", active)
                .put("activePackageName", if (active) activePackageName else "")
                .put("activeAppLabel", if (active) activeAppLabel else "")
                .put("activeScalePercent", if (active) activeScalePercent else 100)
                .put("pendingRestore", engineValue == null || engineValue.pending != null)
                .put("stopped", stopped)
                .put("runtimeReady", ready)
                .put("capabilityChecked", capabilityChecked)
                .toString()
        } catch (ignored: Exception) {
        }
    }

    private fun clearActive() {
        activePackageName = ""
        activeAppLabel = ""
        activeScalePercent = 100
        lastSignature = ""
    }

    private fun restoreOwned(): Boolean {
        val engineValue = engine ?: return false
        try {
            return engineValue.restore()
        } finally {
            if (!engineValue.active) clearActive()
        }
    }

    private fun stop(why: String) {
        enabled = false
        stopped = true
        try {
            val engineValue = engine
            if (engineValue != null) {
                val restored = restoreOwned()
                status = if (restored) why else engineValue.status
                error = engineValue.error
            } else {
                status = why
            }
        } catch (failure: Exception) {
            status = "恢复待重试"
            error = message(failure)
        }
        publish()
    }

    fun attachClient(clientBinder: IBinder?) {
        handler.post {
            if (clientBinder == null) {
                stop("工具箱连接身份缺失，已请求恢复")
                System.exit(0)
                return@post
            }
            if (clientBinder !== client) {
                runCatching { client?.unlinkToDeath(clientDeath, 0) }
                client = clientBinder
                try {
                    clientBinder.linkToDeath(clientDeath, 0)
                } catch (_: Throwable) {
                    stop("工具箱连接已失效，已请求恢复")
                    System.exit(0)
                }
            }
        }
    }

    private fun configure(json: String?, clientBinder: IBinder?) {
        try {
            val root = JSONObject(json!!)
            val rev = root.getString("revision")
            val nextRules = if (root.has("rules")) {
                AutoScaleRules.parse(root.getJSONArray("rules").toString())
            } else {
                AutoScaleRules.single(
                    root.getString("packageName"),
                    root.optString("appLabel", root.getString("packageName")),
                    root.getInt("scalePercent")
                )
            }
            nextRules.rejectOwner(ownerPackage)
            val requestedEnabled = root.getBoolean("enabled") && !nextRules.isEmpty()
            if (clientBinder !== client) {
                runCatching { client?.unlinkToDeath(clientDeath, 0) }
                client = clientBinder
                clientBinder?.linkToDeath(clientDeath, 0)
            }
            if (rev == revision && !stopped) return
            revision = rev
            enabled = false
            // A persisted enabled preference cannot automatically resume over a newly discovered conflict.
            if (startupConflict) {
                startupConflict = false
                publish()
                return
            }
            val engineValue = engine
                ?: throw IllegalStateException("安全初始化未完成，请重新连接监测服务")
            if (!restoreOwned()) {
                stopped = true
                status = engineValue.status
                error = engineValue.error
                revision = rev
                publish()
                return
            }
            rules = nextRules
            val first = rules.first()
            packageName = first?.packageName ?: ""
            label = first?.appLabel ?: ""
            percent = first?.scalePercent ?: 100
            revision = rev
            enabled = requestedEnabled
            stopped = false
            ready = true
            error = ""
            if (enabled && client == null) {
                throw IllegalStateException("连接身份不可用")
            }
            missingSince = 0L
            status = if (enabled) "等待列表应用进入前台" else "已关闭并恢复"
        } catch (failure: Exception) {
            enabled = false
            stopped = true
            clearActive()
            error = message(failure)
            status = "无法启用自动缩放"
        }
        publish()
        // A saved configuration must not wait behind an already scheduled 1200ms disabled tick.
        if (enabled) {
            handler.removeCallbacks(tick)
            handler.post(tick)
        }
    }

    private fun monitor() {
        val engineValue = engine ?: return
        val taskPort = port ?: return
        val now = SystemClock.elapsedRealtime()
        if (taskPort.locked()) {
            if (!restoreOwned()) {
                enabled = false
                stopped = true
            }
            status = if (engineValue.error.isEmpty()) "锁屏，已恢复" else engineValue.status
            error = engineValue.error
            return
        }
        val front = taskPort.front()
        val top = AndroidTaskPort.top(front)
        if (front == null || top.isEmpty()) {
            if (missingSince == 0L) missingSince = now
            // density-induced Activity rebuild can briefly hide the top activity
            if (now - missingSince < 1800L) return
        } else {
            missingSince = 0L
        }
        val rule = rules.find(top)
        if (rule == null) {
            if (!restoreOwned()) {
                enabled = false
                stopped = true
            }
            status = if (engineValue.error.isEmpty()) "列表应用已离开前台，已恢复" else engineValue.status
            error = engineValue.error
            return
        }
        val pending = engineValue.pending
        if (pending != null && front != null &&
            (pending.taskId != front.taskId || activePackageName != rule.packageName ||
                activeScalePercent != rule.scalePercent)
        ) {
            if (!restoreOwned()) {
                enabled = false
                stopped = true
                status = engineValue.status
                error = engineValue.error
                return
            }
        }
        taskPort.targetPackage = rule.packageName
        if (rule.scalePercent == 100) {
            status = rule.appLabel + "：100% 跟随窗口基准"
            return
        }
        val foreground = front ?: return
        val signature = taskPort.signature(foreground)
        val ownedPending = engineValue.pending
        if (ownedPending != null && engineValue.active && signature == lastSignature &&
            taskPort.knownToken(foreground) &&
            AndroidTaskPort.integer(foreground, "userId") == ownedPending.user &&
            AndroidTaskPort.integer(foreground, "displayId") == ownedPending.display
        ) {
            // unchanged TaskInfo configuration: no full dump, and no mutation
            return
        }
        val current = taskPort.read(foreground.taskId) ?: return
        val record = engineValue.pending
        if (record != null) {
            if (current.display != record.display) {
                enabled = false
                stopped = true
                restoreOwned()
                status = engineValue.status
                error = engineValue.error
                return
            }
            if (current.hash != record.hash || current.user != record.user ||
                current.display != record.display || current.identity != record.identity ||
                !ScalePolicy.owns(current.raw, record.written)
            ) {
                stop("任务所有权已变化，已停止监测")
                return
            }
            if (Math.abs(current.widthPx - appliedWidth) < 2 &&
                Math.abs(current.heightPx - appliedHeight) < 2
            ) {
                status = engineValue.status
                lastSignature = signature
                return
            }
            // Restore before deriving a new baseline after rotation/split resizing.
        }
        // Focus can precede the first usable layout. Retry the next sample without a fixed delay;
        // malformed proto, identity conflicts and recovery errors still follow their fail-closed paths.
        if (current.density <= 0 || current.widthDp <= 0 || current.heightDp <= 0 ||
            current.smallestDp <= 0 || current.widthPx <= 0 || current.heightPx <= 0
        ) {
            status = "等待应用窗口布局就绪"
            return
        }
        // Recheck focus/lock after the bounded dump and immediately before the transaction.
        val latest = taskPort.front()
        if (taskPort.locked() || latest == null || latest.taskId != foreground.taskId ||
            AndroidTaskPort.top(latest) != rule.packageName
        ) {
            if (!restoreOwned()) {
                enabled = false
                stopped = true
            }
            status = engineValue.status
            error = engineValue.error
            return
        }
        engineValue.apply(current, rule.scalePercent)
        appliedWidth = current.widthPx
        appliedHeight = current.heightPx
        if (engineValue.active) {
            activePackageName = rule.packageName
            activeAppLabel = rule.appLabel
            activeScalePercent = rule.scalePercent
        } else {
            clearActive()
        }
        // next sample captures the actual resulting merged configuration
        lastSignature = ""
        status = engineValue.status
        error = engineValue.error
        if (!engineValue.active && engineValue.error.isNotEmpty()) {
            enabled = false
            stopped = true
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.INTERFACE_TRANSACTION) {
            reply?.writeString(DESCRIPTOR)
            return true
        }
        if (!ScalePolicy.authorized(
                code,
                Binder.getCallingUid(),
                ownerUid,
                android.os.Process.myUid()
            )
        ) {
            throw SecurityException("Only owning application may control scaling")
        }
        data.enforceInterface(DESCRIPTOR)
        if (code == STATE) {
            reply?.writeNoException()
            reply?.writeString(snapshot)
            return true
        }
        if (code == CONFIGURE) {
            val json = data.readString()
            val clientBinder = data.readStrongBinder()
            handler.post { configure(json, clientBinder) }
            reply?.writeNoException()
            return true
        }
        if (code == RESTORE) {
            handler.post { stop("已关闭并请求恢复") }
            reply?.writeNoException()
            return true
        }
        if (code == DESTROY) {
            handler.post {
                stop("服务已关闭")
                System.exit(0)
            }
            reply?.writeNoException()
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }
}
