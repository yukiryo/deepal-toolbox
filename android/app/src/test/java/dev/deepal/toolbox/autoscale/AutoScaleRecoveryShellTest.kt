package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.adb.LocalShellResult
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeRestoreState
import dev.deepal.toolbox.privilege.PrivilegeSwitchRecord
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** 执行生产生成的命令；所有设备路径和查询都映射到本次系统 Temp 夹具。 */
class AutoScaleRecoveryShellTest {
    private val boot = "12345678-1234-1234-1234-123456789abc"
    private val pkg = "dev.deepal.toolbox.lab"

    private class Fixture : AutoCloseable {
        val directory = Files.createTempDirectory("autoscale-shell-probe-").toFile()
        val shell = File(directory, "data/local/tmp/deepal-autoscale-10123")
        val root = File(directory, "data/local/tmp/deepal-autoscale-10123-root")
        var shellOwner = 2000
        var uid = 2000
        var awkStatus: Int? = null
        var processes = "PID COMMAND\n"
        override fun close() {
            check(directory.canonicalFile.parentFile == File(requireNotNull(System.getProperty("java.io.tmpdir"))).canonicalFile)
            check(directory.name.startsWith("autoscale-shell-probe-"))
            directory.deleteRecursively()
        }
    }

    private fun run(fixture: Fixture, expectedUid: Int = -1, normalLaunch: Boolean = false, restoredPid: Int = -1): LocalShellResult {
        val command = AutoScaleRecoveryProbe.command(pkg, 10123, expectedUid, restoredPid, normalLaunch = normalLaunch)
        val shell = if (System.getProperty("os.name").orEmpty().startsWith("Windows"))
            File("C:/Program Files/Git/bin/bash.exe") else File("/bin/bash")
        assertTrue("需要可执行本机 shell 验证命令", shell.isFile)
        fun quote(value: String) = "'" + value.replace("'", "'\"'\"'") + "'"
        val variables = "fixture=" + quote(fixture.directory.absolutePath.replace('\\', '/')) + "\n" +
            "fixture_uid=${fixture.uid}\nfixture_shell_owner=${fixture.shellOwner}\n" +
            "fixture_processes=" + quote(fixture.processes) + "\n"
        val prelude = """
            id() { printf '%s\n' "${'$'}fixture_uid"; }
            ps() { printf '%s' "${'$'}fixture_processes"; }
            cat() {
                if [[ "${'$'}1" == /proc/sys/kernel/random/boot_id ]]; then printf '%s\n' '$boot';
                else command cat "${'$'}fixture${'$'}1"; fi
            }
            stat() {
                if [[ "${'$'}2" == %u ]]; then
                    if [[ "${'$'}3" == *-root || "${'$'}3" == *-root/* ]]; then echo 0; else echo "${'$'}fixture_shell_owner"; fi
                else command stat "${'$'}1" "${'$'}2" "${'$'}fixture${'$'}3"; fi
            }
            function [ {
                local -a args=("${'$'}@")
                local i
                for i in "${'$'}{!args[@]}"; do
                    if [[ "${'$'}{args[i]}" == /data/local/tmp/* ]]; then args[i]="${'$'}fixture${'$'}{args[i]}"; fi
                done
                builtin [ "${'$'}{args[@]}"
            }
        """.trimIndent() + "\n" + fixture.awkStatus?.let { "awk() { return $it; }\n" }.orEmpty()
        val process = ProcessBuilder(shell.absolutePath, "--noprofile", "--norc", "-s").start()
        try {
            process.outputStream.bufferedWriter().use { it.write(variables + prelude + command + "\n") }
            assertTrue("探针命令未在限定时间退出", process.waitFor(10, TimeUnit.SECONDS))
            return LocalShellResult(process.exitValue(), process.inputStream.bufferedReader().readText(),
                process.errorStream.bufferedReader().readText())
        } finally { process.destroy() }
    }

    @Test fun normalShellLaunchIgnoresAnIsolatedRootDirectoryButChecksItsOwnLedger() {
        Fixture().use { f ->
            f.shell.mkdirs(); f.root.mkdirs()
            File(f.root, "journal.json").writeText("{\"version\":1,\"cleared\":true}")
            val result = run(f, normalLaunch = true)
            assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE, AutoScaleRecoveryProbe.classify(result))
            File(f.shell, "journal.json").writeText("{\"version\":1,\"boot\":\"$boot\"}")
            assertEquals(AutoScaleRecoveryProbe.Result.LEDGER_PENDING,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
        }
    }

    @Test fun normalRootAdbLaunchChecksItsRootDirectoryWithoutAssumingShell() {
        Fixture().use { f ->
            f.uid = 0
            f.shell.mkdirs(); f.root.mkdirs()
            File(f.shell, "journal.json").writeText("{\"version\":1,\"boot\":\"$boot\"}")
            File(f.root, "journal.json").writeText("{\"version\":1,\"cleared\":true}")
            assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
            File(f.root, "journal.json").writeText("{\"version\":1,\"boot\":\"$boot\"}")
            assertEquals(AutoScaleRecoveryProbe.Result.LEDGER_PENDING,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
        }
    }

    @Test fun rootAdbAlsoChecksItsOwnUnsuffixedLegacyLedger() {
        Fixture().use { f ->
            f.uid = 0
            f.shellOwner = 0
            f.shell.mkdirs(); f.root.mkdirs()
            File(f.shell, "journal.json").writeText("{\"version\":1,\"boot\":\"$boot\"}")
            assertEquals(AutoScaleRecoveryProbe.Result.LEDGER_PENDING,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
        }
    }

    @Test fun currentIdentityBackupAndMalformedLedgersCannotBeSkippedAtLaunch() {
        Fixture().use { f ->
            f.shell.mkdirs(); f.root.mkdirs()
            File(f.shell, "journal.json").writeText("{\"version\":1,\"cleared\":true}")
            val backup = File(f.shell, "journal.json.bak")
            backup.writeText("{\"version\":1,\"boot\":\"$boot\"}")
            assertEquals(AutoScaleRecoveryProbe.Result.LEDGER_PENDING,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
            backup.writeText("broken")
            assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
        }
    }

    @Test fun shellCannotAdoptAnUnsuffixedRootDirectoryAndUnknownOldRootIdentityStillPauses() {
        Fixture().use { f ->
            f.shell.mkdirs(); f.root.mkdirs()
            f.shellOwner = 0
            assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
            f.shellOwner = 2000
            assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN, AutoScaleRecoveryProbe.classify(run(f)))
            assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN, AutoScaleRecoveryProbe.classify(run(f, expectedUid = 0)))
        }
    }

    @Test fun anyLiveDaemonInTheFullProcessTableBlocksNormalLaunchAcrossExecutionIdentities() {
        Fixture().use { f ->
            f.processes = "PID COMMAND\n123 app_process / dev.deepal.toolbox.autoscale.AutoScaleDaemonMain --pkg $pkg --uid 10123\n"
            assertEquals(AutoScaleRecoveryProbe.Result.RUNNING,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
            f.processes = "PID COMMAND\n124 $pkg:auto_scale\n"
            assertEquals(AutoScaleRecoveryProbe.Result.RUNNING,
                AutoScaleRecoveryProbe.classify(run(f, normalLaunch = true)))
        }
    }

    @Test fun awkErrorsTwoAndMissingCommand127CannotBeInterpretedAsNoProcess() {
        Fixture().use { f ->
            listOf(2, 127).forEach { code ->
                f.awkStatus = code
                val result = run(f, normalLaunch = true)
                assertTrue("awk=$code 必须让探针失败", result.exitCode != 0)
                assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN, AutoScaleRecoveryProbe.classify(result))
            }
        }
    }

    @Test fun awkZeroAndOneHaveDistinctHitAndCleanResults() {
        Fixture().use { f ->
            f.awkStatus = 0
            assertEquals(AutoScaleRecoveryProbe.Result.RUNNING, AutoScaleRecoveryProbe.classify(run(f)))
            f.awkStatus = 1
            assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE, AutoScaleRecoveryProbe.classify(run(f)))
        }
    }

    private fun reconnectRecord(oldUid: Int = -1) = PrivilegeSwitchRecord(
        PrivilegeBackend.LOCAL_ADB, PrivilegeBackend.LOCAL_ADB, 2, null,
        PrivilegeRestoreState.UNKNOWN, oldExecutionUid = oldUid, reconnect = true)

    private fun runRecovery(fixture: Fixture, record: PrivilegeSwitchRecord = reconnectRecord(),
        selected: PrivilegeBackend = PrivilegeBackend.LOCAL_ADB, restoredPid: Int = -1) =
        run(fixture, record.oldExecutionUid,
            AutoScaleRecoveryProbe.reconnectUsesCurrentIdentity(record, selected), restoredPid)

    @Test fun disconnectedShellReconnectCanConfirmCleanOwnStateDespiteAnIsolatedRootDirectory() {
        Fixture().use { f ->
            f.shell.mkdirs(); f.root.mkdirs()
            File(f.root, "journal.json").writeText("{\"version\":1,\"cleared\":true}")
            assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE,
                AutoScaleRecoveryProbe.classify(runRecovery(f)))
        }
    }

    @Test fun shellReconnectRestoresItsPendingLedgerAndCanVerifyTheRecoveryInstanceWhileIgnoringIsolatedRoot() {
        Fixture().use { f ->
            f.shell.mkdirs(); f.root.mkdirs()
            val ownLedger = File(f.shell, "journal.json")
            ownLedger.writeText("{\"version\":1,\"boot\":\"$boot\"}")
            File(f.root, "journal.json").writeText("{\"version\":1,\"cleared\":true}")
            val pending = runRecovery(f)
            assertEquals(AutoScaleRecoveryProbe.Result.LEDGER_PENDING, AutoScaleRecoveryProbe.classify(pending))
            assertEquals(2000, AutoScaleRecoveryProbe.pendingLedgerUid(pending))
            f.processes = "PID COMMAND\n900 app_process / dev.deepal.toolbox.autoscale.AutoScaleDaemonMain --pkg $pkg --uid 10123\n"
            assertEquals(AutoScaleRecoveryProbe.Result.RUNNING, AutoScaleRecoveryProbe.classify(runRecovery(f)))
            ownLedger.writeText("{\"version\":1,\"cleared\":true}")
            assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE,
                AutoScaleRecoveryProbe.classify(runRecovery(f, restoredPid = 900)))
        }
    }

    @Test fun rootAdbReconnectChecksItsOwnLedgerWithoutAdoptingTheShellLedger() {
        Fixture().use { f ->
            f.uid = 0
            f.shell.mkdirs(); f.root.mkdirs()
            File(f.shell, "journal.json").writeText("{\"version\":1,\"boot\":\"$boot\"}")
            val rootLedger = File(f.root, "journal.json")
            rootLedger.writeText("{\"version\":1,\"cleared\":true}")
            assertEquals(AutoScaleRecoveryProbe.Result.GONE_SAFE, AutoScaleRecoveryProbe.classify(runRecovery(f)))
            rootLedger.writeText("{\"version\":1,\"boot\":\"$boot\"}")
            val pending = runRecovery(f)
            assertEquals(AutoScaleRecoveryProbe.Result.LEDGER_PENDING, AutoScaleRecoveryProbe.classify(pending))
            assertEquals(0, AutoScaleRecoveryProbe.pendingLedgerUid(pending))
        }
    }

    @Test fun crossBackendKnownRootAndOtherSelectedBackendRecordsStillPauseBehindRootIsolation() {
        Fixture().use { f ->
            f.shell.mkdirs(); f.root.mkdirs()
            File(f.root, "journal.json").writeText("{\"version\":1,\"boot\":\"$boot\"}")
            val reconnect = reconnectRecord()
            val records = listOf(
                reconnectRecord(oldUid = 0),
                reconnect.copy(targetBackend = PrivilegeBackend.SHIZUKU, reconnect = false),
                reconnect.copy(oldBackend = PrivilegeBackend.SHIZUKU, reconnect = false),
                reconnect.copy(targetBackend = PrivilegeBackend.SHIZUKU),
                reconnect.copy(oldBackend = PrivilegeBackend.SHIZUKU, targetBackend = PrivilegeBackend.SHIZUKU))
            records.forEach { record ->
                assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN, AutoScaleRecoveryProbe.classify(runRecovery(f, record)))
            }
            assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN,
                AutoScaleRecoveryProbe.classify(runRecovery(f, selected = PrivilegeBackend.SHIZUKU)))
        }
    }

    @Test fun reconnectStillRejectsCorruptOwnBackupAndLegacyUnsuffixedRootOwnership() {
        Fixture().use { f ->
            f.shell.mkdirs(); f.root.mkdirs()
            File(f.shell, "journal.json").writeText("{\"version\":1,\"cleared\":true}")
            File(f.shell, "journal.json.bak").writeText("broken")
            assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN, AutoScaleRecoveryProbe.classify(runRecovery(f)))
            File(f.shell, "journal.json.bak").writeText("{\"version\":1,\"cleared\":true}")
            f.shellOwner = 0
            assertEquals(AutoScaleRecoveryProbe.Result.UNKNOWN, AutoScaleRecoveryProbe.classify(runRecovery(f)))
        }
    }
}
