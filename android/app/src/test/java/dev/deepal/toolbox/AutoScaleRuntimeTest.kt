package dev.deepal.toolbox.autoscale

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import dev.deepal.toolbox.privilege.PrivilegeRestoreState
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class AutoScaleRuntimeTest {

    @Test
    fun layoutScalesDensityAndDpTogether() {
        assertArrayEquals(intArrayOf(1280, 320, 180, 180), ScalePolicy.layout(1280, 100, 320, 180, 180))
        assertArrayEquals(intArrayOf(2560, 160, 90, 90), ScalePolicy.layout(1280, 200, 320, 180, 180))
        assertArrayEquals(intArrayOf(320, 1280, 720, 720), ScalePolicy.layout(1280, 25, 320, 180, 180))
        assertArrayEquals(intArrayOf(480, 360, 640, 360), ScalePolicy.layout(320, 150, 540, 960, 540))
        assertArrayEquals(intArrayOf(480, 640, 360, 360), ScalePolicy.layout(320, 150, 960, 540, 540))
        assertArrayEquals(intArrayOf(480, 180, 640, 180), ScalePolicy.layout(320, 150, 270, 960, 270))
        for (invalid in intArrayOf(0, 24, 201)) {
            try {
                ScalePolicy.layout(320, invalid, 540, 960, 540)
                fail("accepted invalid scale $invalid")
            } catch (expected: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun ownershipAndAuthorizationAreStrict() {
        assertTrue(ScalePolicy.owns(intArrayOf(0, 0, 0, 0), intArrayOf(0, 0, 0, 0)))
        assertFalse(ScalePolicy.owns(intArrayOf(480, 360, 640, 360), intArrayOf(480, 360, 641, 360)))
        assertTrue(ScalePolicy.authorized(16777115, 2000, 10042, 2000))
        assertTrue(ScalePolicy.authorized(16777115, 0, 10042, 2000))
        assertTrue(ScalePolicy.authorized(2, 10042, 10042, 2000))
        assertFalse(ScalePolicy.authorized(2, 2000, 10042, 2000))
        assertFalse(ScalePolicy.authorized(1, 10043, 10042, 2000))
        assertFalse(ScalePolicy.authorized(16777115, 10043, 10042, 2000))
    }

    @Test
    fun wmProtoReadsRequestedOverridesOnly() {
        val task = WmProto.read(dump(7, 123, 0, intArrayOf(0, 0, 0, 0))).getValue(7)
        assertArrayEquals(intArrayOf(0, 0, 0, 0), task.raw)
        assertEquals(320, task.density)
        assertEquals(1080, task.widthPx)
        assertEquals(1920, task.heightPx)
        assertEquals(123, task.hash)
        assertEquals(0, task.user)
        assertEquals(0, task.display)
        assertArrayEquals(
            intArrayOf(480, 360, 640, 360),
            WmProto.read(dump(7, 123, 0, intArrayOf(480, 360, 640, 360))).getValue(7).raw
        )
        try {
            WmProto.read(byteArrayOf(18, 127, 1))
            fail("truncated proto accepted")
        } catch (expected: IOException) {
        }
        try {
            WmProto.read(dump(7, 123, 0, null))
            fail("missing requested config accepted")
        } catch (expected: IOException) {
        }
        val duplicated = dump(7, 123, 0, intArrayOf(0, 0, 0, 0))
        try {
            WmProto.read(msg(2, concat(field(duplicated, 2), field(duplicated, 2))))
            fail("duplicate task container accepted")
        } catch (expected: IOException) {
        }
    }

    @Test
    fun transactionEngineJournalsBeforeMutation() {
        val port = FakePort()
        val engine = TransactionEngine(port, null)
        engine.apply(port.task, 150)
        assertArrayEquals(intArrayOf(480, 360, 640, 360), port.task.raw)
        assertTrue(port.saved != null && engine.active)
        assertTrue(engine.restore())
        assertArrayEquals(intArrayOf(0, 0, 0, 0), port.task.raw)
        assertNull(port.saved)
        assertFalse(engine.active)

        // Crash after journal, before write: no mutation needed on recovery.
        val failingPort = FakePort()
        val failingEngine = TransactionEngine(failingPort, null)
        failingPort.failApply = true
        try {
            failingEngine.apply(failingPort.task, 150)
            fail("write succeeded despite injected failure")
        } catch (expected: IOException) {
        }
        failingPort.failApply = false
        val recovered = TransactionEngine(failingPort, failingPort.saved)
        assertTrue(recovered.restore())
        assertTrue(failingPort.writes == 0 && failingPort.saved == null)

        // Durable save must succeed before any mutation.
        val noSavePort = FakePort()
        val noSaveEngine = TransactionEngine(noSavePort, null)
        noSavePort.failSave = true
        try {
            noSaveEngine.apply(noSavePort.task, 150)
            fail("save succeeded despite injected failure")
        } catch (expected: IOException) {
        }
        assertEquals(0, noSavePort.writes)
    }

    @Test
    fun transactionEngineRecoveryIsFailClosed() {
        // Third-party change: abandon ownership, retain a diagnostic, and allow later configuration.
        val changedPort = FakePort()
        val changedEngine = TransactionEngine(changedPort, null)
        changedEngine.apply(changedPort.task, 150)
        changedPort.task.raw[0] = 500
        assertFalse(changedEngine.restore())
        assertTrue(changedPort.task.raw[0] == 500 && changedEngine.pending == null)
        assertTrue(changedEngine.error.isNotEmpty())

        // Task id reuse: different container identity must not receive restoration.
        val reusedPort = FakePort()
        val reusedEngine = TransactionEngine(reusedPort, null)
        reusedEngine.apply(reusedPort.task, 150)
        reusedPort.task.hash = 456
        assertTrue(reusedEngine.restore())
        assertEquals(1, reusedPort.writes)

        // Moving the same owned container to another display must not strand our override.
        val movedPort = FakePort()
        val movedEngine = TransactionEngine(movedPort, null)
        movedEngine.apply(movedPort.task, 150)
        movedPort.task.display = 2
        assertTrue(movedEngine.restore())
        assertArrayEquals(intArrayOf(0, 0, 0, 0), movedPort.task.raw)
        assertEquals("窗口移屏，已恢复", movedEngine.status)

        // A same-hash identity ambiguity is not proof that the owned task has ended.
        val identityPort = FakePort()
        val identityEngine = TransactionEngine(identityPort, null)
        identityEngine.apply(identityPort.task, 150)
        identityPort.task.identity = "other/.Main"
        assertFalse(identityEngine.restore())
        assertTrue(identityEngine.pending != null && identityPort.writes == 1)

        // New boot/container cannot retain prior overrides.
        val bootPort = FakePort()
        val bootEngine = TransactionEngine(bootPort, null)
        bootEngine.apply(bootPort.task, 150)
        bootEngine.pending!!.boot = "previous-boot"
        assertTrue(bootEngine.restore())
        assertEquals(1, bootPort.writes)

        // Existing explicit overrides are restored exactly, not inferred from full config.
        val explicitPort = FakePort()
        explicitPort.task.raw = intArrayOf(400, 432, 768, 432)
        val explicitEngine = TransactionEngine(explicitPort, null)
        explicitEngine.apply(explicitPort.task, 150)
        assertTrue(explicitEngine.restore())
        assertArrayEquals(intArrayOf(400, 432, 768, 432), explicitPort.task.raw)

        // An OEM accepting density but filtering dp must be restored, never reported active.
        val partialPort = FakePort()
        partialPort.partial = true
        val partialEngine = TransactionEngine(partialPort, null)
        try {
            partialEngine.apply(partialPort.task, 150)
            fail("partial acceptance reported success")
        } catch (expected: IllegalStateException) {
        }
        assertTrue(partialEngine.restore())
        assertArrayEquals(intArrayOf(0, 0, 0, 0), partialPort.task.raw)
    }

    @Test
    fun durableJournalFailureBlocksMutation() {
        val directory = Files.createTempDirectory("journal-review-")
        val target = directory.resolve("journal.json").toFile()
        try {
            Files.write(target.toPath(), "old-tombstone".toByteArray(StandardCharsets.UTF_8))
            var port = JournalPort(target, failRename = true)
            var engine = TransactionEngine(port, null)
            try {
                engine.apply(port.task, 150)
                fail("silent rename failure permitted a task mutation")
            } catch (expected: IOException) {
            }
            assertEquals(0, port.writes)
            assertEquals(
                "old-tombstone",
                String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8)
            )

            port = JournalPort(target, failDirectorySync = true)
            engine = TransactionEngine(port, null)
            try {
                engine.apply(port.task, 150)
                fail("failed directory sync permitted a task mutation")
            } catch (expected: IOException) {
            }
            assertEquals(0, port.writes)

            port = JournalPort(target)
            engine = TransactionEngine(port, null)
            engine.apply(port.task, 150)
            assertTrue(port.writes == 1 && engine.active)
            assertEquals(
                "new-intent",
                String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8)
            )
        } finally {
            Files.deleteIfExists(directory.resolve("journal.json.new"))
            Files.deleteIfExists(target.toPath())
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun stableLayoutIgnoresUnstableAppBounds() {
        // Portrait appBounds includes 48px more than the stable status/navigation-bar dp region.
        stableLayout(intArrayOf(320, 540, 936, 540), 1080, 1920, intArrayOf(480, 360, 624, 360))
        // In landscape the non-decor appBounds includes a 48px side bar outside stable width.
        stableLayout(intArrayOf(320, 936, 540, 540), 1920, 1080, intArrayOf(480, 624, 360, 360))
        // Smallest width describes the system baseline across rotations, not min(current w,h).
        stableLayout(intArrayOf(320, 936, 510, 540), 1920, 1080, intArrayOf(480, 624, 340, 360))
    }

    @Test
    fun rotatingTaskUsesRestoredBaseline() {
        val rotating = object : FakePort() {
            override fun apply(task: WmProto.Task, values: IntArray, restoring: Boolean) {
                super.apply(task, values, restoring)
                if (restoring) {
                    task.density = 320
                    task.widthDp = 936
                    task.heightDp = 510
                    task.smallestDp = 540
                }
            }
        }
        val engine = TransactionEngine(rotating, null)
        engine.apply(rotating.task, 150)
        rotating.task.widthPx = 1920
        rotating.task.heightPx = 1080
        rotating.task.density = 480
        rotating.task.widthDp = 640
        rotating.task.heightDp = 360
        rotating.task.smallestDp = 360
        engine.apply(rotating.task, 150)
        assertArrayEquals(intArrayOf(480, 624, 340, 360), rotating.task.raw)
    }

    @Test
    fun settingsSnapshotNeverMixesRevisions() {
        settingsInterleave(Values("old.app", "Old", 150, false, "disabled-revision"))
        settingsInterleave(Values("new.app", "New", 75, true, "new-target-revision"))
        settingsInterleave(
            Values(
                "old.app",
                "Old",
                150,
                true,
                "new-list-revision",
                "[{\"packageName\":\"old.app\",\"scalePercent\":150}," +
                    "{\"packageName\":\"other.app\",\"scalePercent\":75}]"
            )
        )
    }

    @Test
    fun stateFeedbackAvoidsStaleFailures() {
        val conflict = "已放弃该任务所有权，未覆盖其他来源配置；可重新启用"
        feedbackCase(true, false, true, false, true, "已停止监测", conflict, "", "正在应用设置", "")
        feedbackCase(true, false, true, false, false, "已停止监测", conflict, "", "正在停用并恢复", "")
        feedbackCase(true, true, true, false, true, "已停止监测", conflict, "", "已停止监测", conflict)
        feedbackCase(true, false, false, true, true, "无法安全初始化", "初始化失败", "", "无法安全初始化", "初始化失败")
        feedbackCase(true, false, true, true, false, "恢复待重试", "恢复权限不足", "", "恢复待重试", "恢复权限不足")
        feedbackCase(true, false, true, false, true, "已停止监测", conflict, "请选择其他应用", "正在应用设置", "请选择其他应用")
        feedbackCase(false, false, true, false, true, "正在连接独立监测服务", conflict, "", "正在连接独立监测服务", "")
        feedbackCase(true, false, true, true, false, "正在缩放目标窗口", "", "", "正在停用并恢复", "")
    }

    @Test
    fun connectionStateExpiresWithoutWorker() {
        val clock = TestClock()
        val state = ConnectionState(clock)
        assertTrue(state.needsStart())
        val attempt = state.begin()
        assertTrue(state.canBind(attempt))
        clock.now = 24999L
        assertTrue(state.error().isEmpty())
        clock.now = 25000L
        assertTrue(state.error().contains("25 秒"))
        assertFalse(state.canBind(attempt))
        assertFalse(state.needsStart())
        assertFalse(state.connected(attempt))
        clock.now = 350000L
        assertTrue(state.error().contains("重新连接"))
        assertFalse(state.needsStart())
    }

    @Test
    fun connectionStateReusesServiceAndRejectsStaleCallbacks() {
        val clock = TestClock()
        val state = ConnectionState(clock)
        val first = state.begin()
        clock.now = 25000L
        state.error()
        val retry = state.begin()
        assertNotEquals(first, retry)
        assertTrue(state.canBind(retry))
        clock.now = 49999L
        assertTrue(state.connected(retry))
        clock.now = 1000000L
        assertTrue(state.ready(retry) && state.error().isEmpty())
        assertFalse(state.connected(retry))

        val staleClock = TestClock()
        val stale = ConnectionState(staleClock)
        val old = stale.begin()
        val current = stale.begin()
        assertFalse(stale.connected(old))
        assertFalse(stale.fail(old, "old failure"))
        assertFalse(stale.lost(old, "old death"))
        assertTrue(stale.connected(current))
        assertFalse(stale.lost(old, "late old death"))
        assertTrue(stale.ready(current) && stale.error().isEmpty())
    }

    @Test
    fun handoverSafetyPreservesIntentAndUsesConfirmedRecoveryEvidence() {
        assertFalse(AutoScaleBridgePolicy.shouldPersistStopped(recoveryOnly = true, userEnabled = true))
        assertTrue(AutoScaleBridgePolicy.shouldPersistStopped(recoveryOnly = false, userEnabled = false))
        val record = AutoScaleBridgePolicy.RecoveryEvidence(PrivilegeRestoreState.CONFIRMED, exitConfirmed = true)
        assertTrue(AutoScaleBridgePolicy.canCompleteRecovery(record, pendingRestoreFlag = true, oldState = AutoScaleOldInstanceState.CONFIRMED_GONE))
        assertFalse(AutoScaleBridgePolicy.canCompleteRecovery(record.copy(exitConfirmed = false), true, AutoScaleOldInstanceState.CONFIRMED_GONE))
    }

    @Test
    fun legacyRootLedgerChoosesBakWhenJsonMissingOrInvalid() {
        val temp = Files.createTempDirectory("root-ledger-review-").toFile()
        val legacy = File(temp, "legacy").apply { mkdirs() }
        val target = File(temp, "target").apply { mkdirs() }
        try {
            File(legacy, "journal.json.bak").writeText("{\"version\":1,\"source\":\"bak\"}")
            assertEquals(LegacyRootLedger.JOURNAL_BAK, LegacyRootLedger.selectSource(legacy)!!.name)
            File(legacy, LegacyRootLedger.JOURNAL).writeText("broken")
            assertEquals(LegacyRootLedger.JOURNAL_BAK, LegacyRootLedger.selectSource(legacy)!!.name)
            File(legacy, LegacyRootLedger.JOURNAL).writeText("{\"version\":1,\"source\":\"primary\"}")
            val loadSource = File("src/main/java/dev/deepal/toolbox/autoscale/AndroidTaskPort.kt")
                .readText().substringAfter("fun load():")
            assertTrue("运行时必须先恢复 .bak 再读主账本",
                loadSource.indexOf("Os.rename(legacyBackup.path, journal.path)") in
                    0 until loadSource.indexOf("if (!journal.exists())"))
            assertEquals(
                "AndroidTaskPort.load 优先恢复备份账本",
                LegacyRootLedger.JOURNAL_BAK,
                LegacyRootLedger.selectSource(legacy)!!.name
            )
            val migratedFrom = mutableListOf<String>()
            assertEquals(
                LegacyRootLedger.Result.MIGRATED,
                LegacyRootLedger.migrate(0, legacy, File(temp, "root"), { 0 }) { source, destination ->
                    migratedFrom += source.name
                    destination.parentFile!!.mkdirs()
                    source.copyTo(destination)
                    true
                }
            )
            assertEquals(listOf(LegacyRootLedger.JOURNAL_BAK), migratedFrom)
            assertTrue(File(File(temp, "root"), LegacyRootLedger.JOURNAL).readText().contains("bak"))
            assertEquals(LegacyRootLedger.Result.UNSAFE_LEGACY, LegacyRootLedger.migrate(0, legacy, target, { null }) { _, _ -> true })
        } finally { temp.deleteRecursively() }
    }

    @Test
    fun connectionStateFailureDeathAndResetHandling() {
        val deathClock = TestClock()
        val death = ConnectionState(deathClock)
        val first = death.begin()
        assertTrue(death.fail(first, "linkToDeath failed"))
        assertTrue(death.error().contains("linkToDeath failed"))
        assertFalse(death.connected(first) || death.needsStart())
        val retry = death.begin()
        death.connected(retry)
        assertTrue(death.lost(retry, "Binder died"))
        assertTrue(!death.ready(retry) && death.needsStart())
        val replacement = death.begin()
        assertTrue(death.connected(replacement) && death.error().isEmpty())
        death.reset()
        assertFalse(death.ready(replacement) || death.connected(replacement))
        assertTrue(death.needsStart())
        val starting = death.begin()
        assertTrue(death.lost(starting, "Startup failed"))
        assertFalse(death.needsStart())
        assertTrue(death.error().contains("Startup failed"))
    }

    @Test
    fun connectionStateFailedAutoRecoverFollowsBackoffAndResetsOnSuccess() {
        val clock = TestClock()
        val state = ConnectionState(clock)

        val attempt1 = state.begin()
        clock.now = 25_000L
        assertTrue(state.error().contains("25 秒"))
        assertFalse(state.needsStart())
        assertEquals(15_000L, state.autoRecoverDelayMs())
        clock.now = 39_999L
        assertFalse(state.canAutoRecover())
        clock.now = 40_000L
        assertTrue(state.canAutoRecover())

        val attempt2 = state.begin()
        assertNotEquals(attempt1, attempt2)
        assertTrue(state.fail(attempt2, "boot fail 2"))
        assertEquals(30_000L, state.autoRecoverDelayMs())
        clock.now = 69_999L
        assertFalse(state.canAutoRecover())
        clock.now = 70_000L
        assertTrue(state.canAutoRecover())

        val attempt3 = state.begin()
        assertTrue(state.fail(attempt3, "boot fail 3"))
        assertEquals(60_000L, state.autoRecoverDelayMs())
        clock.now = 129_999L
        assertFalse(state.canAutoRecover())
        clock.now = 130_000L
        assertTrue(state.canAutoRecover())

        val attempt4 = state.begin()
        assertTrue(state.fail(attempt4, "boot fail 4"))
        assertEquals(60_000L, state.autoRecoverDelayMs())

        clock.now = 190_000L
        assertTrue(state.canAutoRecover())
        val attempt5 = state.begin()
        assertTrue(state.connected(attempt5))
        assertEquals(Long.MAX_VALUE, state.autoRecoverDelayMs())
        assertFalse(state.canAutoRecover())

        // 连接成功后再断开且下一轮启动失败，应重新从 15 秒起步
        assertTrue(state.lost(attempt5, "Binder died"))
        val attempt6 = state.begin()
        assertTrue(state.fail(attempt6, "after died fail"))
        assertEquals(15_000L, state.autoRecoverDelayMs())

        state.reset()
        assertTrue(state.needsStart())
        assertFalse(state.canAutoRecover())
        assertEquals(Long.MAX_VALUE, state.autoRecoverDelayMs())
    }

    @Test
    fun autoScaleRulesValidateAndDeduplicate() {
        val invalid = listOf(
            "{}",
            "[null]",
            "[{\"packageName\":\"qa.app.a\",\"scalePercent\":24}]",
            "[{\"packageName\":\"qa.app.a\",\"scalePercent\":201}]",
            "[{\"packageName\":\"qa.app.a\",\"scalePercent\":100.5}]",
            "[{\"packageName\":\"qa.app.a\",\"scalePercent\":\"100\"}]",
            "[{\"packageName\":\"qa.app.a\",\"scalePercent\":100}," +
                "{\"packageName\":\"qa.app.a\",\"scalePercent\":120}]",
            "[{\"packageName\":\"invalid\",\"scalePercent\":100}]"
        )
        for (value in invalid) {
            try {
                AutoScaleRules.parse(value)
                fail("accepted invalid rules: $value")
            } catch (expected: Exception) {
            }
        }
        val two = AutoScaleRules.parse(
            "[{\"packageName\":\"qa.app.a\",\"appLabel\":\"应用A\",\"scalePercent\":150}," +
                "{\"packageName\":\"qa.app.b\",\"appLabel\":\"应用B\",\"scalePercent\":75}]"
        )
        assertEquals(2, two.values.size)
        assertEquals(150, two.values[0].scalePercent)
        assertEquals(75, two.values[1].scalePercent)
        assertEquals("应用B", two.find("qa.app.b")!!.appLabel)
        try {
            two.rejectOwner("qa.app.a")
            fail("owner package accepted")
        } catch (expected: IllegalArgumentException) {
        }
        assertEquals(0, AutoScaleRules.parse("[]").values.size)
    }

    @Test
    fun autoScaleRulesDefaultsLimitsAndLegacySingleton() {
        val defaults = AutoScaleRules.parse("[{\"packageName\":\"qa.app.c\"}]")
        assertEquals(100, defaults.first()!!.scalePercent)
        assertEquals("qa.app.c", defaults.first()!!.appLabel)

        val oversized = (0 until 513).joinToString(",") {
            "{\"packageName\":\"a.b$it\",\"scalePercent\":100}"
        }
        try {
            AutoScaleRules.parse("[$oversized]")
            fail("oversized rules accepted")
        } catch (expected: IllegalArgumentException) {
        }
        try {
            AutoScaleRules.parse("[]".padEnd(262145, ' '))
            fail("oversized json accepted")
        } catch (expected: IllegalArgumentException) {
        }

        val single = AutoScaleRules.single("qa.app.old", "Old", 143)
        assertEquals(1, single.values.size)
        assertEquals(143, single.first()!!.scalePercent)
        assertTrue(AutoScaleRules.single(null, null, 100).isEmpty())
        assertTrue(AutoScaleRules.single("", null, 100).isEmpty())
        try {
            AutoScaleRules.single("qa.app.old", "Old", 24)
            fail("invalid singleton percent accepted")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun pruneInstalledRulesSeparatesInstalledAndUninstalledPreservingOrder() {
        val emptyResult = pruneInstalledRules(emptyList()) { true }
        assertEquals(emptyList<AutoScaleRule>(), emptyResult.first)
        assertEquals(emptyList<AutoScaleRule>(), emptyResult.second)

        val rules = listOf(
            AutoScaleRule("qa.app.keep1", "保留一", 125),
            AutoScaleRule("qa.app.gone1", "已卸载一", 150),
            AutoScaleRule("qa.app.disabled", "已停用但仍安装", 80),
            AutoScaleRule("qa.app.gone2", "已卸载二", 75)
        )
        val installed = setOf("qa.app.keep1", "qa.app.disabled")
        val (kept, removed) = pruneInstalledRules(rules) { it in installed }
        assertEquals(
            listOf(
                AutoScaleRule("qa.app.keep1", "保留一", 125),
                AutoScaleRule("qa.app.disabled", "已停用但仍安装", 80)
            ),
            kept
        )
        assertEquals(
            listOf(
                AutoScaleRule("qa.app.gone1", "已卸载一", 150),
                AutoScaleRule("qa.app.gone2", "已卸载二", 75)
            ),
            removed
        )

        val (allKept, noneRemoved) = pruneInstalledRules(rules) { true }
        assertEquals(rules, allKept)
        assertTrue(noneRemoved.isEmpty())

        val (noneKept, allRemoved) = pruneInstalledRules(rules) { false }
        assertTrue(noneKept.isEmpty())
        assertEquals(rules, allRemoved)
    }

    @Test
    fun legacyRootLedgerMigrationOnlyRunsForRootAndNeverTouchesShellOwnedLedger() {
        val base = Files.createTempDirectory("legacy-ledger-")
        val legacy = base.resolve("deepal-autoscale-10123").toFile().apply { mkdirs() }
        val target = base.resolve("deepal-autoscale-10123-root").toFile().apply { mkdirs() }
        File(legacy, LegacyRootLedger.JOURNAL).writeText("{\"version\":1}", Charsets.UTF_8)
        val copies = mutableListOf<String>()
        val copy: (File, File) -> Boolean = { from, to ->
            copies += "${from.name}->${to.name}"
            to.writeText(from.readText(), Charsets.UTF_8)
            true
        }
        try {
            // shell 身份永不迁移、永不读写 root 账本
            assertEquals(
                LegacyRootLedger.Result.NOT_APPLICABLE,
                LegacyRootLedger.migrate(2000, legacy, target, { 0 }, copy)
            )
            assertTrue(copies.isEmpty())
            // 旧目录属主不是 root 时 root 也不接管
            assertEquals(
                LegacyRootLedger.Result.NOT_APPLICABLE,
                LegacyRootLedger.migrate(0, legacy, target, { 2000 }, copy)
            )
            assertTrue(copies.isEmpty())
            // root 身份且旧目录属主为 root 时迁移账本
            assertEquals(
                LegacyRootLedger.Result.MIGRATED,
                LegacyRootLedger.migrate(0, legacy, target, { 0 }, copy)
            )
            assertEquals(listOf("journal.json->journal.json"), copies)
            assertTrue(File(target, LegacyRootLedger.JOURNAL).isFile)
            // 目标已有账本时不覆盖
            copies.clear()
            assertEquals(
                LegacyRootLedger.Result.TARGET_PRESENT,
                LegacyRootLedger.migrate(0, legacy, target, { 0 }, copy)
            )
            assertTrue(copies.isEmpty())
            // 无旧账本时无事可做
            File(legacy, LegacyRootLedger.JOURNAL).delete()
            assertEquals(
                LegacyRootLedger.Result.NOTHING_TO_MIGRATE,
                LegacyRootLedger.migrate(0, legacy, target, { 0 }, copy)
            )
        } finally {
            base.toFile().deleteRecursively()
        }
    }

    @Test
    fun legacyRootLedgerMigrationWriteFailureIsReportedAndTargetStaysAbsent() {
        val base = Files.createTempDirectory("legacy-ledger-fail-")
        val legacy = base.resolve("deepal-autoscale-10123").toFile().apply { mkdirs() }
        val target = base.resolve("deepal-autoscale-10123-root").toFile().apply { mkdirs() }
        File(legacy, LegacyRootLedger.JOURNAL).writeText("{\"version\":1}", Charsets.UTF_8)
        try {
            assertEquals(
                LegacyRootLedger.Result.WRITE_FAILED,
                LegacyRootLedger.migrate(0, legacy, target, { 0 }) { _, _ -> false }
            )
            assertFalse(File(target, LegacyRootLedger.JOURNAL).exists())
            // 旧账本保持原样，留给下一次 root 启动重试；不得当作已迁移
            assertTrue(File(legacy, LegacyRootLedger.JOURNAL).isFile)
        } finally {
            base.toFile().deleteRecursively()
        }
    }

    @Test
    fun serviceInitFailsClosedAndBackgroundLoopsHonorTheSwitchBarrier() {
        val port = File("src/main/java/dev/deepal/toolbox/autoscale/AndroidTaskPort.kt").readText()
        assertTrue("root 服务必须尝试迁移旧账本", port.contains("LegacyRootLedger.migrate("))
        assertTrue(
            "迁移写失败必须抛错以暂停自动缩放并保留屏障",
            port.contains("LegacyRootLedger.Result.WRITE_FAILED") &&
                port.contains("throw IOException")
        )
        val background = File(
            "src/main/java/dev/deepal/toolbox/background/BackgroundProtectionService.kt"
        ).readText()
        assertTrue(
            "后台巡检必须在切换/恢复屏障期间冻结旧重试",
            background.contains("AutoScaleFreeze.frozen(this)")
        )
        val boot = File("src/main/java/dev/deepal/toolbox/background/BootRestoreService.kt").readText()
        assertTrue(
            "开机等待必须在切换/恢复屏障期间冻结旧重试",
            boot.contains("AutoScaleFreeze.frozen(this@BootRestoreService)")
        )
        val bridge = File("src/main/java/dev/deepal/toolbox/autoscale/AutoScaleBridge.kt").readText()
        assertTrue("守护注册必须校验后端与代次", bridge.contains("acceptsRegistration("))
        assertTrue("状态快照必须经连接状态机核验并允许初始化重试", bridge.contains("connectionState.observeSnapshot("))
        assertTrue(
            "切换会等待 Binder/进程退出，不得在主线程调用",
            bridge.contains("Looper.getMainLooper()")
        )
    }

    @Test
    fun resolveAutoScalePruneOutcomeHandlesEmptyDisableAndPartialRetention() {
        val rules = listOf(
            AutoScaleRule("qa.app.a", "应用A", 120),
            AutoScaleRule("qa.app.b", "应用B", 90)
        )

        val noChange = resolveAutoScalePruneOutcome(rules, currentEnabled = true) { true }
        assertEquals(rules, noChange.kept)
        assertTrue(noChange.removed.isEmpty())
        assertTrue(noChange.nextEnabled)
        assertFalse(noChange.shouldClearBootDesired)

        val partialWhileEnabled = resolveAutoScalePruneOutcome(rules, currentEnabled = true) { it == "qa.app.b" }
        assertEquals(listOf(rules[1]), partialWhileEnabled.kept)
        assertEquals(listOf(rules[0]), partialWhileEnabled.removed)
        assertTrue(partialWhileEnabled.nextEnabled)
        assertFalse(partialWhileEnabled.shouldClearBootDesired)

        val partialWhileDisabled = resolveAutoScalePruneOutcome(rules, currentEnabled = false) { it == "qa.app.b" }
        assertEquals(listOf(rules[1]), partialWhileDisabled.kept)
        assertEquals(listOf(rules[0]), partialWhileDisabled.removed)
        assertFalse(partialWhileDisabled.nextEnabled)
        assertFalse(partialWhileDisabled.shouldClearBootDesired)

        val allRemovedWhileEnabled = resolveAutoScalePruneOutcome(rules, currentEnabled = true) { false }
        assertTrue(allRemovedWhileEnabled.kept.isEmpty())
        assertEquals(rules, allRemovedWhileEnabled.removed)
        assertFalse(allRemovedWhileEnabled.nextEnabled)
        assertTrue(allRemovedWhileEnabled.shouldClearBootDesired)

        val allRemovedWhileDisabled = resolveAutoScalePruneOutcome(rules, currentEnabled = false) { false }
        assertTrue(allRemovedWhileDisabled.kept.isEmpty())
        assertEquals(rules, allRemovedWhileDisabled.removed)
        assertFalse(allRemovedWhileDisabled.nextEnabled)
        assertTrue(allRemovedWhileDisabled.shouldClearBootDesired)

        val originallyEmpty = resolveAutoScalePruneOutcome(emptyList(), currentEnabled = false) { false }
        assertTrue(originallyEmpty.kept.isEmpty())
        assertTrue(originallyEmpty.removed.isEmpty())
        assertFalse(originallyEmpty.nextEnabled)
        assertFalse(originallyEmpty.shouldClearBootDesired)
    }

    @Test
    fun autoScaleRulesFilterInstalledDropsMissingAndKeepsInstalled() {
        val parsed = AutoScaleRules.parse(
            "[{\"packageName\":\"qa.app.a\",\"appLabel\":\"应用A\",\"scalePercent\":150}," +
                "{\"packageName\":\"qa.app.b\",\"appLabel\":\"应用B\",\"scalePercent\":75}]"
        )
        val (kept, removed) = parsed.filterInstalled { it == "qa.app.b" }
        assertEquals(1, kept.values.size)
        assertEquals("qa.app.b", kept.first()!!.packageName)
        assertEquals(75, kept.first()!!.scalePercent)
        assertEquals(1, removed.size)
        assertEquals("qa.app.a", removed[0].packageName)

        val (allDropped, droppedList) = parsed.filterInstalled { false }
        assertTrue(allDropped.isEmpty())
        assertEquals(2, droppedList.size)
    }

    private fun feedbackCase(
        connected: Boolean,
        acknowledged: Boolean,
        ready: Boolean,
        pending: Boolean,
        enabled: Boolean,
        status: String,
        error: String,
        local: String,
        wantStatus: String,
        wantError: String
    ) {
        val feedback = StateFeedback.select(
            connected, acknowledged, ready, pending, enabled, status, error, local
        )
        assertEquals(wantStatus, feedback.status)
        assertEquals(wantError, feedback.error)
    }

    private fun stableLayout(full: IntArray, widthPx: Int, heightPx: Int, expected: IntArray) {
        val port = FakePort(
            WmProto.read(dump(7, 123, 0, intArrayOf(0, 0, 0, 0), full, widthPx, heightPx))
                .getValue(7)
        )
        val engine = TransactionEngine(port, null)
        engine.apply(port.task, 150)
        assertArrayEquals(expected, port.task.raw)
    }

    private fun settingsInterleave(replacement: Values) {
        val lock = Any()
        val original = Values("old.app", "Old", 150, true, "old-revision")
        val trigger = if (replacement.enabled) "packageName" else "enabled"
        val source = SettingsSource(lock, original, replacement, trigger)
        val read = SettingsSnapshot.read(lock, source)
        source.writer?.join(4000L)
        assertFalse(source.writer?.isAlive == true)
        verify(original, read)
        verify(replacement, SettingsSnapshot.read(lock, source))
    }

    private fun verify(values: Values, snapshot: SettingsSnapshot) {
        assertEquals(values.pkg, snapshot.packageName)
        assertEquals(values.label, snapshot.appLabel)
        assertEquals(values.percent, snapshot.scalePercent)
        assertEquals(values.enabled, snapshot.enabled)
        assertEquals(values.revision, snapshot.revision)
        assertEquals(values.rulesJson, snapshot.rulesJson)
    }
}

private class Values(
    val pkg: String,
    val label: String,
    val percent: Int,
    val enabled: Boolean,
    val revision: String,
    val rulesJson: String? = null
)

private class SettingsSource(
    private val lock: Any,
    initial: Values,
    private val replacement: Values,
    private val trigger: String
) : SettingsSnapshot.Source {
    @Volatile
    var value: Values = initial
    private var first = true
    var writer: Thread? = null

    private fun interleave() {
        if (!first) return
        first = false
        val thread = Thread({
            synchronized(lock) { value = replacement }
        }, "settings-writer")
        writer = thread
        thread.start()
        val end = System.nanoTime() + 4_000_000_000L
        while (thread.state != Thread.State.BLOCKED &&
            thread.state != Thread.State.TERMINATED && System.nanoTime() < end
        ) {
            Thread.yield()
        }
        if (thread.state != Thread.State.BLOCKED && thread.state != Thread.State.TERMINATED) {
            throw AssertionError("Writer did not reach an interleave point")
        }
    }

    override fun string(key: String, fallback: String?): String? {
        if (key == "packageName") {
            val captured = value.pkg
            if (trigger == key) interleave()
            return captured
        }
        if (key == "appLabel") return value.label
        if (key == "revision") return value.revision
        if (key == "rulesJson") return value.rulesJson
        return fallback
    }

    override fun integer(key: String, fallback: Int): Int = value.percent

    override fun bool(key: String, fallback: Boolean): Boolean {
        val captured = value.enabled
        if (trigger == key) interleave()
        return captured
    }
}

private class TestClock(var now: Long = 0L) : ConnectionState.Clock {
    override fun now(): Long = now
}

private open class FakePort(
    var task: WmProto.Task = WmProto.read(dump(7, 123, 0, intArrayOf(0, 0, 0, 0))).getValue(7)
) : TransactionEngine.Port {
    var saved: TransactionEngine.Record? = null
    var failSave = false
    var failApply = false
    var partial = false
    var writes = 0

    override fun boot(): String = "boot-1"

    override fun conflict(record: TransactionEngine.Record, actual: IntArray) {
    }

    open override fun save(record: TransactionEngine.Record?) {
        if (failSave) throw IOException("disk full")
        saved = record
    }

    override fun read(taskId: Int): WmProto.Task? = task.takeIf { it.id == taskId }

    open override fun apply(task: WmProto.Task, values: IntArray, restoring: Boolean) {
        if (saved == null) throw AssertionError("write before journal")
        if (failApply) throw IOException("binder failure")
        writes++
        if (partial && !restoring) {
            task.raw[0] = values[0]
            return
        }
        task.raw = values.copyOf()
    }
}

private class JournalPort(
    private val target: File,
    private val failRename: Boolean = false,
    private val failDirectorySync: Boolean = false
) : FakePort() {
    override fun save(record: TransactionEngine.Record?) {
        DurableFile.write(
            target,
            (if (record == null) "cleared" else "new-intent").toByteArray(StandardCharsets.UTF_8),
            object : DurableFile.Commit {
                override fun privateFile(file: File) {
                }

                override fun rename(from: File, to: File) {
                    if (failRename) throw IOException("injected rename failure")
                    Files.move(
                        from.toPath(),
                        to.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }

                override fun syncDirectory(directory: File) {
                    if (failDirectorySync) throw IOException("injected directory fsync failure")
                }
            }
        )
        super.save(record)
    }
}

@Suppress("UNUSED_PARAMETER")
private fun field(bytes: ByteArray, fieldNumber: Int): ByteArray {
    var index = 1
    var length = 0
    var shift = 0
    var byte: Int
    do {
        byte = bytes[index++].toInt() and 255
        length = length or ((byte and 127) shl shift)
        shift += 7
    } while (byte > 127)
    return bytes.copyOfRange(index, index + length)
}

private fun concat(vararg parts: ByteArray): ByteArray {
    val output = ByteArrayOutputStream()
    for (part in parts) output.write(part, 0, part.size)
    return output.toByteArray()
}

private fun varint(value: Long): ByteArray {
    val output = ByteArrayOutputStream()
    var remaining = value
    do {
        val byte = (remaining and 127L).toInt()
        remaining = remaining ushr 7
        output.write(if (remaining == 0L) byte else byte or 128)
    } while (remaining != 0L)
    return output.toByteArray()
}

private fun num(fieldNumber: Int, value: Long): ByteArray =
    concat(varint((fieldNumber * 8).toLong()), varint(value))

private fun msg(fieldNumber: Int, bytes: ByteArray): ByteArray =
    concat(
        varint((fieldNumber * 8 + 2).toLong()),
        varint(bytes.size.toLong()),
        bytes
    )

private fun config(values: IntArray): ByteArray = concat(
    num(18, values[0].toLong()),
    num(15, values[1].toLong()),
    num(16, values[2].toLong()),
    num(17, values[3].toLong())
)

private fun dump(
    id: Int,
    hash: Int,
    user: Int,
    raw: IntArray?,
    effective: IntArray = intArrayOf(320, 540, 960, 540),
    appWidth: Int = 1080,
    appHeight: Int = 1920
): ByteArray {
    val rect = concat(
        num(1, 0),
        num(2, 0),
        num(3, appWidth.toLong()),
        num(4, appHeight.toLong())
    )
    val full = concat(config(effective), msg(19, msg(1, rect)))
    val container = concat(
        if (raw == null) ByteArray(0) else msg(1, config(raw)),
        msg(2, full),
        msg(3, config(intArrayOf(999, 1, 2, 3)))
    )
    val windowContainer = concat(
        msg(1, container),
        msg(6, concat(num(1, hash.toLong()), num(2, user.toLong())))
    )
    val task = concat(
        num(2, id.toLong()),
        msg(13, "demo/.Main".toByteArray(StandardCharsets.UTF_8)),
        msg(31, concat(msg(1, windowContainer), num(2, 0)))
    )
    val rootWindowContainer = msg(5, msg(5, task))
    return msg(2, msg(1, rootWindowContainer))
}
