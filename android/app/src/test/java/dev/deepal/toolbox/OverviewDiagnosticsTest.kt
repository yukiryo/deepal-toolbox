package dev.deepal.toolbox

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OverviewDiagnosticsTest {
    @get:Rule val temporary = TemporaryFolder()

    // 使用真实事件写入器和报告读取器，仅将单例的输出位置临时指向隔离目录。
    private fun inDirectory(dir: File, block: () -> Unit) {
        val core = ToolboxDiagnostics
        val ready = core.javaClass.getDeclaredField("initialized").apply { isAccessible = true }
        val directory = core.javaClass.getDeclaredField("directory").apply { isAccessible = true }
        val oldReady = ready.getBoolean(core)
        val oldDir = directory.get(core)
        try {
            directory.set(core, dir)
            ready.setBoolean(core, true)
            block()
        } finally {
            core.flush()
            ready.setBoolean(core, oldReady)
            directory.set(core, oldDir)
        }
    }

    @Test fun realNavigationReportRotatesAndKeepsOnlyLastSixHundredEvents() {
        val dir = temporary.newFolder()
        inDirectory(dir) {
            repeat(730) {
                ToolboxDiagnostics.eventSync("navigation", "open", DiagnosticResult.SUCCESS,
                    "page=media source=home tab=CARD phase=select result=success sample=$it")
            }
            ToolboxDiagnostics.event("media_ui", "select", DiagnosticResult.FAILURE,
                "page=media source=tab tab=ISLAND token=synthetic_secret /data/user/0/private/example.apk")
            ToolboxDiagnostics.event("media_ui", "mount", DiagnosticResult.SUCCESS, "page=media tab=ISLAND source=tab")
            ToolboxDiagnostics.flush()
            val parts = listOf("previous", "current").map { File(dir, "events.$it.txt") }
            assertTrue(parts.map { it.length() }.toString(), parts.all { it.length() in 1L..131072L })
            assertTrue(parts.sumOf { it.length() } > 128 * 1024L)
            assertEquals(732, parts.sumOf { it.readLines().size })
            val saved = temporary.newFile()
            saved.writeText(ToolboxDiagnostics.readReportContent(dir, ""))
            val report = saved.readText()
            val lines = report.lines().filter { it.isNotBlank() }
            assertEquals(600, lines.size)
            assertTrue(lines.first().contains("sample=132"))
            assertTrue(lines.last().contains("mount"))
            assertTrue(lines[598].contains("FAILURE"))
            assertFalse(report.contains("synthetic_secret"))
            assertFalse(report.contains("example.apk"))
            assertFalse(report.contains("/data/user"))
        }
    }

    @Test fun byteLimitRetainsValidUnicodeAndTruncationNotice() {
        val dir = temporary.newFolder()
        inDirectory(dir) {
            repeat(154) { ToolboxDiagnostics.eventSync("overview", "snapshot", DiagnosticResult.SUCCESS, "总".repeat(500)) }
            val report = ToolboxDiagnostics.readReportContent(dir, "环境\n")
            assertTrue(report.endsWith("[日志已截断]\n"))
            assertFalse(report.contains('\uFFFD'))
            assertTrue(report.toByteArray().size in 195000..196608)
        }
    }

    @Test fun missingOutputDirectoryCannotBlockNavigationAndWriterRecovers() {
        val dir = temporary.newFolder()
        val unavailable = File(dir, "missing")
        inDirectory(unavailable) {
            ToolboxDiagnostics.event("navigation", "open", DiagnosticResult.FAILURE, "reason=busy")
            assertTrue(dev.deepal.toolbox.ui.canHandOff(false, null, false))
            ToolboxDiagnostics.flush()
            assertFalse(unavailable.exists())
            assertTrue(unavailable.mkdir())
            ToolboxDiagnostics.event("navigation", "open", DiagnosticResult.SUCCESS, "page=home source=rail")
            ToolboxDiagnostics.flush()
            assertTrue(ToolboxDiagnostics.readReportContent(unavailable, "").contains("page=home"))
        }
    }
}
