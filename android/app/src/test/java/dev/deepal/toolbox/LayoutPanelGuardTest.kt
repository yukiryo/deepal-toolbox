package dev.deepal.toolbox

import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 布局自动闸：页面代码里不许再手写「双列面板」的 LayoutParams。
 *
 * 双列只能走 `ViewKit.panelRow(...)` + `addPanel(...)` / `addPanelColumn(...)`，
 * 也就是 `EqualHeightPanelRow` 用官方 `Space` + `layout_weight` 分配剩余高度的模具；
 * 自己拼 `LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)` 会让两列一高一矮、矮列下面留白。
 *
 * 卡片标题栏、按钮行这类正常的「左右并排」用一行白名单注释放行：`// allow-two-column: 原因`。
 * 扫描范围只有 `src/main/java/dev/deepal/toolbox/tools`（页面层），不扫全仓。
 */
class LayoutPanelGuardTest {

    private val allowMarker = "allow-two-column"
    private val scanRelativePath = "src/main/java/dev/deepal/toolbox/tools"

    @Test
    fun toolPagesDoNotHandRollTwoColumnPanelParams() {
        val pagesDir = resolveSourceDir()
        val offenders = pagesDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val lines = file.readLines()
                lines.mapIndexedNotNull { index, line ->
                    if (!isHandRolledTwoColumn(line)) return@mapIndexedNotNull null
                    val allowed = line.contains(allowMarker) ||
                        (index > 0 && lines[index - 1].contains(allowMarker))
                    if (allowed) null else "${file.name}:${index + 1}  ${line.trim()}"
                }
            }
            .toList()

        if (offenders.isNotEmpty()) {
            fail(
                """
                页面里还有手写的双列 LayoutParams，必须改走等高模具：
                ${offenders.joinToString("\n")}

                做法：panels 用 context.panelRow(wide) 创建，左右两列用 addPanel / addPanelColumn 挂上去；
                确实不是双列面板（卡片标题栏、按钮行）的，在那一行上方加：// allow-two-column: 原因
                """.trimIndent()
            )
        }
    }

    private fun isHandRolledTwoColumn(line: String): Boolean {
        val compact = line.filterNot { it.isWhitespace() }
        if (!compact.contains("LinearLayout.LayoutParams(0,")) return false
        if (!compact.contains("WRAP_CONTENT")) return false
        return compact.contains(",1f)") || compact.contains(",1F)")
    }

    private fun resolveSourceDir(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var current: File? = start
        repeat(6) {
            val candidate = current?.resolve(scanRelativePath)
            if (candidate != null && candidate.isDirectory) return candidate
            current = current?.parentFile
        }
        fail("找不到页面源码目录 $scanRelativePath（当前工作目录：$start）")
        error("unreachable")
    }
}
