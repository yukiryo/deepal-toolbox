package dev.deepal.toolbox.autoscale

/** Single-writer transactional state machine; platform and durable storage are narrow boundaries. */
class TransactionEngine(private val port: Port, initial: Record?) {
    interface Port {
        @Throws(Exception::class)
        fun save(record: Record?)

        @Throws(Exception::class)
        fun apply(task: WmProto.Task, values: IntArray, restoring: Boolean)

        @Throws(Exception::class)
        fun read(taskId: Int): WmProto.Task?

        fun boot(): String

        @Throws(Exception::class)
        fun conflict(record: Record, actual: IntArray)
    }

    class Record {
        var taskId = 0
        var hash = 0
        var user = 0
        var display = 0
        var baseDensity = 0
        var boot: String = ""
        var identity: String = ""
        var original: IntArray = IntArray(0)
        var written: IntArray = IntArray(0)
    }

    var pending: Record? = initial
    var active = false
    var status = "等待目标应用"
    var error = ""

    private fun same(task: WmProto.Task?, record: Record): Boolean =
        sameContainer(task, record) && task != null && task.display == record.display

    private fun sameContainer(task: WmProto.Task?, record: Record): Boolean =
        task != null && task.id == record.taskId && task.hash == record.hash &&
            task.user == record.user && task.identity == record.identity &&
            port.boot() == record.boot

    private fun clear() {
        port.save(null)
        pending = null
        active = false
        error = ""
    }

    @Throws(Exception::class)
    fun restore(): Boolean {
        active = false
        val record = pending ?: return true
        val task = port.read(record.taskId)
        if (task == null || task.id != record.taskId || task.hash != record.hash ||
            port.boot() != record.boot
        ) {
            clear()
            status = "原任务已结束，恢复记录已清理"
            return true
        }
        if (!sameContainer(task, record)) {
            status = "任务身份无法确认"
            error = "已保留待恢复记录，未修改当前任务"
            return false
        }
        val moved = task.display != record.display
        if (ScalePolicy.owns(task.raw, record.original)) {
            clear()
            status = "已恢复"
            return true
        }
        if (!ScalePolicy.owns(task.raw, record.written)) {
            port.conflict(record, task.raw)
            clear()
            status = "检测到其他来源修改，已停止监测"
            error = "已放弃该任务所有权，未覆盖其他来源配置；可重新启用"
            return false
        }
        port.apply(task, record.original, true)
        val after = port.read(record.taskId)
        if (!sameContainer(after, record) || !ScalePolicy.owns(after?.raw, record.original)) {
            status = "恢复未确认"
            error = "系统未确认原始任务覆盖配置"
            return false
        }
        clear()
        status = if (moved) "窗口移屏，已恢复" else "已恢复"
        return true
    }

    @Throws(Exception::class)
    fun apply(task: WmProto.Task, percent: Int) {
        var current = task
        if (pending != null) {
            if (!restore()) return
            current = port.read(task.id) ?: throw IllegalStateException("Task disappeared")
        }
        if (percent == 100) {
            status = "100% 跟随窗口基准"
            return
        }
        val values = ScalePolicy.layout(
            current.density,
            percent,
            current.widthDp,
            current.heightDp,
            current.smallestDp
        )
        val record = Record().apply {
            taskId = current.id
            hash = current.hash
            user = current.user
            display = current.display
            identity = current.identity
            boot = port.boot()
            baseDensity = current.density
            original = current.raw.copyOf()
            written = values
        }
        // Durable intent precedes Binder mutation, including interruption between these two lines.
        port.save(record)
        pending = record
        val fresh = port.read(current.id)
        if (!same(fresh, record) || !ScalePolicy.owns(fresh?.raw, record.original)) {
            status = "任务变化，已取消写入"
            throw IllegalStateException("Task changed before transaction")
        }
        port.apply(fresh!!, values, false)
        val after = port.read(current.id)
        if (!same(after, record) || !ScalePolicy.owns(after?.raw, values)) {
            if (after != null && same(after, record)) {
                var known = true
                for (index in 0 until 4) {
                    if (after.raw[index] != record.original[index] && after.raw[index] != values[index]) {
                        known = false
                    }
                }
                if (ScalePolicy.owns(after.raw, record.original)) {
                    clear()
                } else if (known) {
                    // Immediately observed partial acceptance by the system, before any later tick.
                    // Journal this exact observed result before attempting its rollback.
                    val observed = Record().apply {
                        taskId = record.taskId
                        hash = record.hash
                        user = record.user
                        display = record.display
                        baseDensity = record.baseDensity
                        boot = record.boot
                        identity = record.identity
                        original = record.original.copyOf()
                        written = after.raw.copyOf()
                    }
                    port.save(observed)
                    pending = observed
                }
            }
            status = "系统不支持任务缩放"
            throw IllegalStateException("Requested override verification failed")
        }
        active = true
        status = "正在缩放目标窗口"
        error = ""
    }
}
