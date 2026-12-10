package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.adb.LocalShellResult
import dev.deepal.toolbox.privilege.AutoScaleDirectoryPolicy
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeSwitchJournal
import dev.deepal.toolbox.privilege.PrivilegeSwitchRecord
import org.json.JSONObject

/** 复用原进程名/身份目录和账本；仅只读核验，不根据 PID 杀进程。 */
internal object AutoScaleRecoveryProbe {
    enum class Result { GONE_SAFE, LEDGER_PENDING, RUNNING, UNKNOWN }

    fun instanceId(snapshot: String, backend: PrivilegeBackend): String? = runCatching {
        val json = JSONObject(snapshot)
        check(json.getString("backend") == backend.name)
        val boot = json.getString("bootId")
        val uid = json.getInt("executionUid")
        val pid = json.getInt("pid")
        check(boot.length >= 16 && uid in listOf(0, 2000) && pid > 0)
        PrivilegeSwitchJournal.instanceId("$boot|${backend.name}|$uid|$pid")
    }.getOrNull()

    fun executionUid(snapshot: String): Int = runCatching {
        JSONObject(snapshot).getInt("executionUid").takeIf { it == 0 || it == 2000 } ?: -1
    }.getOrDefault(-1)

    /** 旧后端优先，只读查询返回 null 表示当前身份不可用。 */
    fun readOldLedger(old: PrivilegeBackend, selected: PrivilegeBackend,
        read: (PrivilegeBackend) -> LocalShellResult?): LocalShellResult? =
        read(old) ?: if (selected != old) read(selected) else null

    /** 无活 Binder 时的恢复分流；外部身份访问和持久化仍由桥接层负责。 */
    fun disconnectedState(old: PrivilegeBackend, api: Int, probe: () -> Result,
        confirmGone: () -> Boolean, bindShizuku: () -> Boolean,
        recoverLocalAdb: () -> Boolean): AutoScaleOldInstanceState {
        // 这些系统版本从未支持任务缩放；无活 Binder 就不应为切换方式创建服务。
        if (api < 34) return if (confirmGone()) AutoScaleOldInstanceState.CONFIRMED_GONE else AutoScaleOldInstanceState.UNKNOWN
        return when (val evidence = probe()) {
            Result.GONE_SAFE -> if (confirmGone()) AutoScaleOldInstanceState.CONFIRMED_GONE else AutoScaleOldInstanceState.UNKNOWN
            Result.LEDGER_PENDING, Result.RUNNING -> {
                val connected = if (old == PrivilegeBackend.SHIZUKU) bindShizuku()
                    else evidence == Result.LEDGER_PENDING && recoverLocalAdb()
                if (connected) AutoScaleOldInstanceState.CONNECTED else AutoScaleOldInstanceState.UNKNOWN
            }
            Result.UNKNOWN -> AutoScaleOldInstanceState.UNKNOWN
        }
    }

    fun canRecoverShizuku(expectedUid: Int, ledgerUid: Int, actualUid: Int, pendingLedger: Boolean): Boolean =
        actualUid in listOf(0, 2000) && (expectedUid == -1 || expectedUid == actualUid) &&
            // 进程名命中本身不能证明旧实例身份；未知身份只可由唯一待恢复账本补足。
            (if (pendingLedger) ledgerUid == actualUid else expectedUid == actualUid)

    /** 同方式重连的身份范围；跨后端或明确记录的旧身份不能用当前身份替代。 */
    fun reconnectUsesCurrentIdentity(record: PrivilegeSwitchRecord, selected: PrivilegeBackend): Boolean =
        record.reconnect && record.oldExecutionUid == -1 &&
            record.oldBackend == PrivilegeBackend.LOCAL_ADB && record.targetBackend == PrivilegeBackend.LOCAL_ADB &&
            selected == PrivilegeBackend.LOCAL_ADB

    fun command(packageName: String, ownerUid: Int, expectedExecutionUid: Int, restoredPid: Int = -1,
        normalLaunch: Boolean = false): String {
        require(AutoScaleDaemonProtocol.isValidPackage(packageName))
        require(restoredPid == -1 || restoredPid > 0)
        val shell = AutoScaleDirectoryPolicy.path(ownerUid, 2000)
        val root = AutoScaleDirectoryPolicy.path(ownerUid, 0)
        // 完整进程表必须可核对；读权限不足不是“没有进程”。不输出命令行或 token。
        return "autoscale_uid=\$(id -u); case \"\$autoscale_uid\" in 0|2000) ;; *) exit 41 ;; esac; " +
            "autoscale_boot=\$(cat /proc/sys/kernel/random/boot_id) || exit 42; " +
            "printf 'UID=%s\\nBOOT=%s\\n' \"\$autoscale_uid\" \"\$autoscale_boot\"; " +
            "autoscale_ps=\$(ps -A -ww -o PID,ARGS) || exit 43; " +
            "printf '%s\\n' \"\$autoscale_ps\" | awk '\$1 != $restoredPid && ((\$2 ~ /app_process/ && " +
            "index(\$0, \"dev.deepal.toolbox.autoscale.AutoScaleDaemonMain\") && " +
            "index(\$0, \"--pkg $packageName \")) || \$2 == \"$packageName:auto_scale\") " +
            "{ found=1 } END { exit !found }'; autoscale_scan=\$?; " +
            "case \"\$autoscale_scan\" in 0) echo RUNNING; exit 0 ;; 1) ;; *) exit 43 ;; esac; " +
            "if [ '$expectedExecutionUid' = 0 ] && [ \"\$autoscale_uid\" != 0 ]; then exit 44; fi; " +
            "for autoscale_dir in '$shell' '$root'; do " +
            (if (normalLaunch) "if [ \"\$autoscale_uid\" = 2000 ] && [ \"\$autoscale_dir\" = '$root' ]; then continue; fi; " else "") +
            "if [ -L \"\$autoscale_dir\" ]; then exit 45; fi; " +
            "if [ -e \"\$autoscale_dir\" ]; then " +
            "if [ \"\$autoscale_dir\" = '$root' ] && [ \"\$autoscale_uid\" != 0 ]; then " +
            (if (expectedExecutionUid == 2000) "continue; " else "echo UNKNOWN; exit 0; ") +
            "fi; " +
            "[ -d \"\$autoscale_dir\" ] || exit 46; " +
            "autoscale_owner=\$(stat -c %u \"\$autoscale_dir\") || exit 47; " +
            // root 正常启动只读取自己的隔离目录和旧版 root 目录；shell 账本由另一身份管理。
            (if (normalLaunch) "if [ \"\$autoscale_uid\" = 0 ] && [ \"\$autoscale_dir\" = '$shell' ] && [ \"\$autoscale_owner\" = 2000 ]; then continue; fi; " else "") +
            "[ -r \"\$autoscale_dir\" ] && [ -x \"\$autoscale_dir\" ] || exit 46; " +
            "case \"\$autoscale_dir\" in '$root') [ \"\$autoscale_owner\" = 0 ] || exit 48 ;; " +
            "*) if [ \"\$autoscale_owner\" != 2000 ]; then " +
            "[ \"\$autoscale_uid\" = 0 ] && [ \"\$autoscale_owner\" = 0 ] && [ '$expectedExecutionUid' != 2000 ] || exit 48; fi ;; esac; " +
            "for autoscale_name in journal.json.bak journal.json; do " +
            "autoscale_file=\"\$autoscale_dir/\$autoscale_name\"; " +
            "[ ! -L \"\$autoscale_file\" ] || exit 49; " +
            "if [ -e \"\$autoscale_file\" ]; then " +
            "[ -f \"\$autoscale_file\" ] && [ -r \"\$autoscale_file\" ] || exit 50; " +
            "[ \"\$(stat -c %u \"\$autoscale_file\")\" = \"\$autoscale_owner\" ] || exit 51; " +
            "[ \"\$(stat -c %s \"\$autoscale_file\")\" -le 8192 ] || exit 52; " +
            "echo LEDGER=\$autoscale_owner; cat \"\$autoscale_file\" || exit 53; printf '\\n'; break; fi; done; fi; done; echo END"
    }

    fun classify(result: LocalShellResult): Result = runCatching {
        if (result.exitCode != 0) return Result.UNKNOWN
        val lines = result.stdout.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        if (lines.size < 3 || !lines[0].startsWith("UID=") || !lines[1].startsWith("BOOT=")) return Result.UNKNOWN
        if (lines[0].substringAfter('=').toIntOrNull() !in listOf(0, 2000)) return Result.UNKNOWN
        val boot = lines[1].substringAfter('=')
        if (boot.length < 16) return Result.UNKNOWN
        if (lines.drop(2) == listOf("RUNNING")) return Result.RUNNING
        if (lines.last() != "END") return Result.UNKNOWN
        var pending = false
        var index = 2
        while (index < lines.lastIndex) {
            val marker = lines[index++]
            if (!marker.startsWith("LEDGER=") || marker.substringAfter('=').toIntOrNull() !in listOf(0, 2000) ||
                index >= lines.lastIndex) return Result.UNKNOWN
            val json = JSONObject(lines[index++])
            if (json.getInt("version") != 1) return Result.UNKNOWN
            if (!json.optBoolean("cleared", false)) {
                val ledgerBoot = json.getString("boot")
                if (ledgerBoot.isBlank()) return Result.UNKNOWN
                if (ledgerBoot == boot) pending = true
            }
        }
        if (pending) Result.LEDGER_PENDING else Result.GONE_SAFE
    }.getOrDefault(Result.UNKNOWN)

    /** 本 boot 未清账本属于哪个执行身份；多身份待还原时不猜测。 */
    fun pendingLedgerUid(result: LocalShellResult): Int = runCatching {
        val lines = result.stdout.lines().map(String::trim)
        val boot = lines.first { it.startsWith("BOOT=") }.substringAfter('=')
        val owners = lines.indices.filter { lines[it].startsWith("LEDGER=") }.mapNotNull { index ->
            val json = JSONObject(lines[index + 1])
            if (!json.optBoolean("cleared", false) && json.optString("boot") == boot)
                lines[index].substringAfter('=').toIntOrNull() else null
        }.distinct()
        owners.singleOrNull() ?: -1
    }.getOrDefault(-1)
}
