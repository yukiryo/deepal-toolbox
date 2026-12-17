package dev.deepal.toolbox

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.privilege.PrivilegeDiagnostics
import dev.deepal.toolbox.privilege.PrivilegeOperation
import dev.deepal.toolbox.privilege.PrivilegeOperationGate
import dev.deepal.toolbox.tools.TokenDisplayPolicy

class DiagnosticsTest {
    @Test fun tokenEventsExportConfigurationAndVisibilityWithoutInput() {
        val directory = java.nio.file.Files.createTempDirectory("update-diagnostics").toFile()
        try {
            val events = File(directory, "events.current.txt")
            val sample = "example-input-that-must-not-appear"
            val configured = sample.isNotBlank()
            val entries = listOf(
                "token_visibility" to TokenDisplayPolicy.formatVisibilityLogDetail(true, configured, isInitial = true),
                "token_updated" to TokenDisplayPolicy.formatConfigurationLogDetail(configured),
                "token_visibility" to TokenDisplayPolicy.formatVisibilityLogDetail(false, configured, isInitial = false),
                "token_updated" to TokenDisplayPolicy.formatConfigurationLogDetail(false)
            )
            entries.forEach { (stage, detail) ->
                events.appendText(requireNotNull(ToolboxDiagnostics.formatEventLine("update", stage, DiagnosticResult.SUCCESS, detail, null)))
            }
            val report = ToolboxDiagnostics.readReportContent(directory, "header\n")
            assertFalse(report.contains(sample))
            listOf("token_updated", "token_visibility", "显示状态=隐藏", "显示状态=明文", "已配置=true", "已配置=false").forEach {
                assertTrue(it, report.contains(it))
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun privilegeEventsCanBeExportedWithBackendAndGenerationButWithoutSecrets() {
        val directory = java.nio.file.Files.createTempDirectory("privilege-diagnostics").toFile()
        try {
            val events = File(directory, "events.current.txt")
            val diagnostics = PrivilegeDiagnostics { stage, result, detail, error ->
                events.appendText(ToolboxDiagnostics.formatEventLine("privilege", stage, result, detail, error)!!)
            }
            val gate = PrivilegeOperationGate(diagnostics = diagnostics)
            gate.tryAcquire(PrivilegeOperation.MEDIA_CARD)!!.use {
                assertTrue(gate.tryBeginSwitch() == null)
            }
            diagnostics.event("failure", DiagnosticResult.FAILURE,
                "backend=SHIZUKU generation=7 password=sample-private-value /data/user/0/sample/cache/file.txt pairing_code=654321 /sdcard/Download/private-note.txt D:\\private\\sample-note.txt")
            val recoveryEvents = mapOf(
                "daemon_launch_probe" to "mode=current_identity evidence=LEDGER_PENDING",
                "recovery_probe" to "old=SHIZUKU reason=unsupported_api android_api=33",
                "recovery_probe_mode" to "old=LOCAL_ADB target=LOCAL_ADB selected=LOCAL_ADB reconnect=true old_uid=-1 current_identity=true restored_instance=false",
                "recovery_probe_unavailable" to "old=LOCAL_ADB selected=LOCAL_ADB",
                "recovery_bind_deferred" to "old=SHIZUKU reason=identity_unverified pending_ledger=true"
            )
            recoveryEvents.forEach { (stage, detail) ->
                events.appendText(ToolboxDiagnostics.formatEventLine("autoscale", stage, DiagnosticResult.START, detail, null)!!)
            }
            val report = ToolboxDiagnostics.readReportContent(directory, "header\n")
            assertTrue(report.startsWith("header\n"))
            listOf("MEDIA_CARD", "acquire", "busy", "release", "SHIZUKU", "generation=7").forEach {
                assertTrue("导出遗漏 $it", report.contains(it))
            }
            recoveryEvents.keys.forEach { assertTrue("导出遗漏恢复事件 $it", report.contains(it)) }
            listOf("sample-private-value", "/data/user/0", "654321", "/sdcard/", "D:\\private").forEach { assertFalse("导出泄露 $it", report.contains(it)) }
        } finally { directory.deleteRecursively() }
    }

    @Test fun exportedReportKeepsRecentPrivilegeEventsAndRespectsItsSizeLimit() {
        val directory = java.nio.file.Files.createTempDirectory("privilege-report-limit").toFile()
        try {
            File(directory, "events.previous.txt").writeText((0..650).joinToString("\n") { "old-event-$it" })
            File(directory, "events.current.txt").writeText((0..650).joinToString("\n") { "new-event-$it " + "界".repeat(400) })
            val report = ToolboxDiagnostics.readReportContent(directory, "header\n")
            assertTrue(report.toByteArray().size <= 192 * 1024)
            assertFalse(report.contains("old-event-"))
            assertTrue(report.contains("new-event-51"))
        } finally { directory.deleteRecursively() }
    }
    @Test
    fun redactsCredentialsAndPaths() {
        val input = "password=secret123456789 verification=QwErTy12 /data/user/0/dev.deepal.toolbox/cache/token.txt https://example.com/a.apk"
        val output = DiagnosticRedactor.redact(input)
        assertFalse(output.contains("secret123456789"))
        assertFalse(output.contains("QwErTy12"))
        assertFalse(output.contains("/data/user/0"))
        assertFalse(output.contains("example.com/a.apk"))
        assertTrue(output.contains("已隐藏") || output.contains("私有路径") || output.contains("地址"))
    }

    @Test
    fun limitsSingleEvent() {
        val output = DiagnosticRedactor.redact("x".repeat(9000))
        assertTrue(output.length <= 4096)
    }

    @Test
    fun keepsStandardInstallFailureCodesVisibleWhileStillRedactingLongSecrets() {
        val output = DiagnosticRedactor.redact(
            "failure_code=INSTALL_FAILED_SHARED_USER_INCOMPATIBLE other=INSTALL_FAILED_UPDATE_INCOMPATIBLE " +
                "secret=" + "A".repeat(48)
        )
        assertTrue(output.contains("failure_code=INSTALL_FAILED_SHARED_USER_INCOMPATIBLE"))
        assertTrue(output.contains("other=INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertFalse(output.contains("A".repeat(48)))
        assertTrue(output.contains("[已隐藏]"))
    }

    @Test
    fun redactsNamedAuthenticationValuesWithoutMaskingUnrelatedIdentifiers() {
        val output = DiagnosticRedactor.redact(
            "verification=alpha123 pairing_code=123456 shell_password=secret sample_device_123 remains"
        )

        assertFalse(output.contains("alpha123"))
        assertFalse(output.contains("123456"))
        assertFalse(output.contains("secret"))
        assertTrue(output.contains("sample_device_123"))
    }

    @Test
    fun redactsGitHubTokensAndBearer() {
        val classicPat = "ghp_1234567890abcdefghijklmnopqrstuvwxyz"
        val fineGrainedPat = "github_pat_11AAAAAAA0000000000000_1234567890abcdefghijklmnopqrstuvwxyz"
        val bearerString = "Authorization: Bearer ghp_sampletokenvalue1234567890"
        val text = "Request failed with token $classicPat and $fineGrainedPat, header: $bearerString"
        val output = DiagnosticRedactor.redact(text)
        assertFalse(output.contains(classicPat))
        assertFalse(output.contains(fineGrainedPat))
        assertFalse(output.contains("ghp_sampletokenvalue1234567890"))
        assertTrue(output.contains("[已隐藏]"))
    }

    @Test
    fun redactsAppPackageNamesWithoutMaskingExceptionClasses() {
        val output = DiagnosticRedactor.redact(
            "包=com.tinnove.qqmusic 5/5 写入成功 来源=com.egogame.egolauncher 跳转目标=com.kuwo.kwmusic",
        )

        assertFalse(output.contains("com.tinnove.qqmusic"))
        assertFalse(output.contains("com.egogame.egolauncher"))
        assertFalse(output.contains("com.kuwo.kwmusic"))
        assertTrue(output.contains("包=[应用]"))

        val withException = DiagnosticRedactor.redact("err=java.lang.IllegalStateException 通道=adb")
        assertTrue(withException.contains("java.lang.IllegalStateException"))
        assertTrue(withException.contains("adb"))
    }

    @Test
    fun formatsReportHeaderAndMatchesLegacyOrNewReportNames() {
        val header = ToolboxDiagnostics.formatReportHeader(
            versionName = "0.9.0",
            versionCode = 70,
            release = "14",
            sdkInt = 34,
            manufacturer = "Deepal",
            model = "L06"
        )
        assertTrue(header.startsWith("深蓝L06工具箱诊断日志"))
        assertTrue(header.contains("版本：0.9.0 (70)"))
        assertEquals(header, DiagnosticRedactor.redact(header))

        assertTrue(ToolboxDiagnostics.isReportFileName("深蓝L06工具箱-诊断-1700000000000.txt"))
        assertTrue(ToolboxDiagnostics.isReportFileName("深蓝工具箱-诊断-1700000000000.txt"))
        assertFalse(ToolboxDiagnostics.isReportFileName("events.current.txt"))
        assertFalse(ToolboxDiagnostics.isReportFileName("other-诊断-123.txt"))
    }
}
