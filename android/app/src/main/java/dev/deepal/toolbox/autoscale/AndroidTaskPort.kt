package dev.deepal.toolbox.autoscale

import android.app.ActivityManager
import android.system.Os
import android.system.OsConstants
import dev.deepal.toolbox.privilege.AutoScaleDirectoryPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** Android 14 task adapter. No display-level configuration API is used. */
internal class AndroidTaskPort(@Suppress("UNUSED_PARAMETER") owner: String, uid: Int) :
    TransactionEngine.Port {

    private val intType: Class<*> = Int::class.javaPrimitiveType!!
    private val booleanType: Class<*> = Boolean::class.javaPrimitiveType!!

    val directory: File
    val journal: File
    val bootId: String
    val atm: Any
    val wm: Any
    val atmInterface: Class<*>
    val wmInterface: Class<*>
    val tokenClass: Class<*>
    val transactionClass: Class<*>
    val dumpReader: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "autoscale-dump").apply { isDaemon = true }
    }
    val tokens = HashMap<Int, Any>()
    var targetPackage = ""

    init {
        directory = AutoScaleDirectoryPolicy.prepare(uid)
        val executionUid = android.os.Process.myUid()
        if (executionUid == 0) {
            // 旧版 root 账本位于无后缀目录；只有 root 且旧目录属主为 root 时才迁移，shell 永不触碰。
            val legacy = File(AutoScaleDirectoryPolicy.path(uid, 2000))
            val migration = LegacyRootLedger.migrate(
                executionUid = executionUid,
                legacyDirectory = legacy,
                targetDirectory = directory,
                ownerOf = { file -> runCatching { Os.lstat(file.path).st_uid }.getOrNull() },
                copyJournal = ::copyJournalDurably
            )
            if (migration == LegacyRootLedger.Result.WRITE_FAILED ||
                migration == LegacyRootLedger.Result.UNSAFE_LEGACY
            ) {
                // 迁移失败必须保留恢复屏障并暂停自动缩放，不能带着未知账本继续。
                throw IOException("Legacy root ledger migration failed: ${migration.name}")
            }
        }
        journal = File(directory, "journal.json")
        bootId = String(
            Files.readAllBytes(File("/proc/sys/kernel/random/boot_id").toPath()),
            StandardCharsets.US_ASCII
        ).trim()
        if (bootId.length < 16) throw IOException("Boot identity unavailable")
        atm = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!
        wm = Class.forName("android.view.WindowManagerGlobal")
            .getMethod("getWindowManagerService").invoke(null)!!
        atmInterface = Class.forName("android.app.IActivityTaskManager")
        wmInterface = Class.forName("android.view.IWindowManager")
        tokenClass = Class.forName("android.window.WindowContainerToken")
        transactionClass = Class.forName("android.window.WindowContainerTransaction")
        // Probe the complete write path's methods before allowing any mutation.
        transactionClass.getMethod("setDensityDpi", tokenClass, intType)
        transactionClass.getMethod("setScreenSizeDp", tokenClass, intType, intType)
        transactionClass.getMethod("setSmallestScreenWidthDp", tokenClass, intType)
        Class.forName("android.window.WindowOrganizer").getMethod("applyTransaction", transactionClass)
    }

    @Throws(Exception::class)
    fun tasks(): List<ActivityManager.RunningTaskInfo> = tasks(256)

    @Suppress("UNCHECKED_CAST")
    @Throws(Exception::class)
    fun tasks(limit: Int): List<ActivityManager.RunningTaskInfo> =
        atmInterface.getMethod("getTasks", intType, booleanType, booleanType, intType)
            .invoke(atm, limit, false, false, -1) as List<ActivityManager.RunningTaskInfo>

    @Throws(Exception::class)
    fun locked(): Boolean = wmInterface.getMethod("isKeyguardLocked").invoke(wm) as Boolean

    @Throws(Exception::class)
    fun front(): ActivityManager.RunningTaskInfo? {
        val list = tasks(1)
        if (list.isEmpty()) return null
        // getTasks is in z/focus order; never select a merely visible nonfocused split task.
        val task = list[0]
        if (task.javaClass.getField("isSleeping").getBoolean(task)) return null
        try {
            if (!task.javaClass.getField("isFocused").getBoolean(task)) return null
        } catch (missing: NoSuchFieldException) {
            throw IOException("Focused task flag unavailable")
        }
        return task
    }

    @Throws(Exception::class)
    fun signature(task: ActivityManager.RunningTaskInfo): String {
        val config = task.javaClass.getField("configuration").get(task)
        val configuration = config as android.content.res.Configuration
        val windowConfiguration = config.javaClass.getField("windowConfiguration").get(config)
        val appBounds = windowConfiguration.javaClass.getMethod("getAppBounds").invoke(windowConfiguration)
        val bounds = windowConfiguration.javaClass.getMethod("getBounds").invoke(windowConfiguration)
        return "${configuration.densityDpi}:${configuration.screenWidthDp}:" +
            "${configuration.screenHeightDp}:${configuration.smallestScreenWidthDp}:$appBounds:$bounds"
    }

    @Throws(Exception::class)
    fun knownToken(task: ActivityManager.RunningTaskInfo): Boolean {
        val token = task.javaClass.getField("token").get(task)
        return token != null && token == tokens[task.taskId]
    }

    @Throws(Exception::class)
    fun dump(): ByteArray {
        val process = ProcessBuilder("/system/bin/dumpsys", "window", "--proto")
            .redirectErrorStream(true)
            .start()
        val future: Future<ByteArray> = dumpReader.submit(Callable {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            process.inputStream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (output.size() + read > 16 * 1024 * 1024) {
                        throw IOException("WM dump too large")
                    }
                    output.write(buffer, 0, read)
                }
            }
            output.toByteArray()
        })
        try {
            val bytes = future.get(4, TimeUnit.SECONDS)
            if (!process.waitFor(500, TimeUnit.MILLISECONDS) || process.exitValue() != 0) {
                throw IOException("WM dump failed")
            }
            return bytes
        } finally {
            process.destroy()
            future.cancel(true)
        }
    }

    @Throws(Exception::class)
    override fun read(taskId: Int): WmProto.Task? {
        val list = tasks()
        val all = WmProto.read(dump())
        val task = all[taskId] ?: return null
        for (candidate in list) {
            if (candidate.taskId == taskId) {
                if (integer(candidate, "userId") != task.user ||
                    integer(candidate, "displayId") != task.display
                ) {
                    throw IOException("Task snapshot changed")
                }
                val token = candidate.javaClass.getField("token").get(candidate)
                    ?: throw IOException("No task window token")
                tokens[taskId] = token
                return task
            }
        }
        throw RetryableTaskException("Task token temporarily unavailable; retry after task transition")
    }

    @Throws(Exception::class)
    override fun apply(task: WmProto.Task, values: IntArray, restoring: Boolean) {
        if (!restoring) {
            val front = front()
            if (locked() || front == null || front.taskId != task.id ||
                top(front) != targetPackage || integer(front, "userId") != task.user ||
                integer(front, "displayId") != task.display || !knownToken(front)
            ) {
                throw RetryableTaskException("Target left foreground before transaction")
            }
        }
        val token = tokens[task.id] ?: throw IOException("Missing validated token")
        val transaction = transactionClass.getConstructor().newInstance()
        transactionClass.getMethod("setDensityDpi", tokenClass, intType)
            .invoke(transaction, token, values[0])
        transactionClass.getMethod("setScreenSizeDp", tokenClass, intType, intType)
            .invoke(transaction, token, values[1], values[2])
        transactionClass.getMethod("setSmallestScreenWidthDp", tokenClass, intType)
            .invoke(transaction, token, values[3])
        val organizerClass = Class.forName("android.window.WindowOrganizer")
        organizerClass.getMethod("applyTransaction", transactionClass)
            .invoke(organizerClass.getConstructor().newInstance(), transaction)
    }

    override fun boot(): String = bootId

    @Throws(Exception::class)
    fun load(): TransactionEngine.Record? {
        val legacyBackup = File(journal.path + ".bak")
        if (legacyBackup.exists()) {
            Os.rename(legacyBackup.path, journal.path)
            syncDirectory(directory)
        }
        if (!journal.exists()) return null
        if (journal.length() > 8192) throw IOException("Journal too large")
        val bytes = Files.readAllBytes(journal.toPath())
        if (bytes.size > 8192) throw IOException("Journal too large")
        val json = JSONObject(String(bytes, StandardCharsets.UTF_8))
        if (json.getInt("version") != 1) throw IOException("Unknown journal version")
        if (json.optBoolean("cleared", false)) return null
        val record = TransactionEngine.Record()
        record.taskId = json.getInt("taskId")
        record.hash = json.getInt("hash")
        record.user = json.getInt("user")
        record.display = json.getInt("display")
        record.baseDensity = json.getInt("baseDensity")
        record.boot = json.getString("boot")
        record.identity = json.getString("identity")
        record.original = arr(json.getJSONArray("original"))
        record.written = arr(json.getJSONArray("written"))
        if (record.taskId <= 0 || record.hash == 0 || record.user < 0 || record.display < 0 ||
            record.baseDensity < 72 || record.baseDensity > 2560
        ) {
            throw IOException("Invalid journal identity")
        }
        return record
    }

    @Throws(Exception::class)
    override fun save(record: TransactionEngine.Record?) {
        // A synced tombstone is safer than unlink: power loss cannot resurrect an old .bak journal.
        atomic(
            journal,
            if (record == null) JSONObject().put("version", 1).put("cleared", true) else json(record)
        )
    }

    @Throws(Exception::class)
    override fun conflict(record: TransactionEngine.Record, actual: IntArray) {
        atomic(
            File(directory, "last-conflict.json"),
            json(record).put("actual", arr(actual))
                .put("reason", "external override changed; ownership abandoned")
        )
    }

    /** 迁移旧 root 账本：内容必须是可解析 JSON，并以私有文件+fsync+rename 原子落盘。 */
    private fun copyJournalDurably(from: File, to: File): Boolean = runCatching {
        if (from.length() > 8192) return@runCatching false
        val bytes = Files.readAllBytes(from.toPath())
        if (bytes.size > 8192) return@runCatching false
        JSONObject(String(bytes, StandardCharsets.UTF_8))
        DurableFile.write(
            to,
            bytes,
            object : DurableFile.Commit {
                override fun privateFile(file: File) {
                    Os.chmod(file.path, 384)
                }

                override fun rename(source: File, destination: File) {
                    Os.rename(source.path, destination.path)
                }

                override fun syncDirectory(directory: File) {
                    AndroidTaskPort.syncDirectory(directory)
                }
            }
        )
        true
    }.getOrDefault(false)

    companion object {
        @Throws(Exception::class)
        internal fun integer(value: Any, field: String): Int =
            value.javaClass.getField(field).getInt(value)

        internal fun top(task: ActivityManager.RunningTaskInfo?): String =
            task?.topActivity?.packageName ?: ""

        internal fun arr(values: IntArray): JSONArray {
            val array = JSONArray()
            for (value in values) array.put(value)
            return array
        }

        @Throws(Exception::class)
        internal fun arr(array: JSONArray): IntArray {
            if (array.length() != 4) throw IOException("Invalid journal values")
            val values = IntArray(4)
            for (index in 0 until 4) {
                values[index] = array.getInt(index)
                if (values[index] < 0 || values[index] > 65535) {
                    throw IOException("Invalid journal number")
                }
            }
            return values
        }

        @Throws(Exception::class)
        internal fun json(record: TransactionEngine.Record): JSONObject =
            JSONObject()
                .put("version", 1)
                .put("taskId", record.taskId)
                .put("hash", record.hash)
                .put("user", record.user)
                .put("display", record.display)
                .put("baseDensity", record.baseDensity)
                .put("boot", record.boot)
                .put("identity", record.identity)
                .put("original", arr(record.original))
                .put("written", arr(record.written))

        @Throws(Exception::class)
        internal fun syncDirectory(directory: File) {
            val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(descriptor)
            } finally {
                Os.close(descriptor)
            }
        }

        @Throws(Exception::class)
        internal fun atomic(target: File, json: JSONObject) {
            DurableFile.write(
                target,
                json.toString().toByteArray(StandardCharsets.UTF_8),
                object : DurableFile.Commit {
                    override fun privateFile(file: File) {
                        Os.chmod(file.path, 384)
                    }

                    override fun rename(from: File, to: File) {
                        Os.rename(from.path, to.path)
                    }

                    override fun syncDirectory(directory: File) {
                        AndroidTaskPort.syncDirectory(directory)
                    }
                }
            )
        }
    }
}
