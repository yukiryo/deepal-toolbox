package dev.deepal.toolbox

import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 布局自动闸（M3 两窗格）：页面层只准用 `ViewKit.twoPanePage(...)` 建「主窗格 + 支持窗格」。
 *
 * 依据 Material 3 官方规范：
 * - 两窗格＝主窗格弹性宽 + 支持窗格固定 360dp，窗口 <840dp 时支持内容落到主窗格下方
 *   https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 * - 间距统一、不随内容变化：https://m3.material.io/foundations/layout/grids-spacing/spacing
 *
 * 两条硬规则，扫描 `src/main/java/dev/deepal/toolbox/tools`（页面层）：
 * 1. 手写双列 `LinearLayout.LayoutParams(0, ..., WRAP_CONTENT, 1f)` → 失败并给 `文件:行号`；
 *    确实不是双列面板的（卡片标题栏、并排按钮行），在那一行上方加 `// allow-two-column: 原因`。
 * 2. 用 weight / MATCH_PARENT 撑开剩余高度或间距（`Space` + `layout_weight`、`weightSum`、
 *    高度 `MATCH_PARENT` 的卡片、高度 0 加 weight 的占位）→ 失败并给 `文件:行号`。
 */
class LayoutPanelGuardTest {

    private val allowMarker = "allow-two-column"
    private val scanRelativePath = "src/main/java/dev/deepal/toolbox/tools"

    @Test
    fun toolPagesDoNotHandRollTwoColumnPanelParams() {
        val offenders = scanPageLines { line ->
            isHandRolledTwoColumn(line)
        }
        if (offenders.isNotEmpty()) {
            fail(
                """
                页面里还有手写的双列 LayoutParams，必须改走两窗格：
                ${offenders.joinToString("\n")}

                做法：设置项用 context.addSectionHeader + context.addListRow 放进主窗格，
                状态/说明/操作按钮放进支持窗格（context.twoPanePage(...) 建骨架）；
                确实不是双列面板（卡片标题栏、并排按钮行）的，在那一行上方加：// allow-two-column: 原因
                """.trimIndent()
            )
        }
    }

    @Test
    fun toolPagesDoNotStretchRemainingHeight() {
        val offenders = scanPageLines { line ->
            isWeightStretch(line)
        }
        if (offenders.isNotEmpty()) {
            fail(
                """
                页面里还有「用 weight / MATCH_PARENT 撑开剩余高度或间距」的写法：
                ${offenders.joinToString("\n")}

                两窗格的窗格高度就是内容高度：卡片一律 wrap_content，间距固定 16dp，
                不许把剩余高度分给卡片或间距（含 Space + layout_weight、weightSum、
                高度 MATCH_PARENT 的卡片、高度 0 加 weight 的占位）。
                依据：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
                """.trimIndent()
            )
        }
    }

    private fun scanPageLines(predicate: (String) -> Boolean): List<String> {
        val pagesDir = resolveSourceDir()
        return pagesDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val lines = file.readLines()
                lines.mapIndexedNotNull { index, line ->
                    if (!predicate(line)) return@mapIndexedNotNull null
                    val allowed = line.contains(allowMarker) ||
                        (index > 0 && lines[index - 1].contains(allowMarker))
                    if (allowed) null else "${file.name}:${index + 1}  ${line.trim()}"
                }
            }
            .toList()
    }

    private fun isHandRolledTwoColumn(line: String): Boolean {
        val compact = line.filterNot { it.isWhitespace() }
        if (!compact.contains("LayoutParams(0,")) return false
        if (!compact.contains("WRAP_CONTENT")) return false
        return compact.contains(",1f)") || compact.contains(",1F)")
    }

    private fun isWeightStretch(line: String): Boolean {
        val compact = line.filterNot { it.isWhitespace() }
        if (compact.contains("weightSum")) return true
        // android.widget.Space 专门用来吸收剩余高度；`addSpace(...)` 这类普通间距不算。
        if (Regex("(?<![A-Za-z_.])Space\\(").containsMatchIn(compact)) return true
        if (compact.contains("height=LinearLayout.LayoutParams.MATCH_PARENT")) return true
        if (compact.contains("height=LayoutParams.MATCH_PARENT")) return true
        return hasStretchedLayoutParams(compact)
    }

    /** 逐个 `LayoutParams(...)` 看前两个位置参数：高度 MATCH_PARENT，或高度 0 加 weight。 */
    private fun hasStretchedLayoutParams(compact: String): Boolean {
        var index = compact.indexOf("LayoutParams(")
        while (index >= 0) {
            val open = index + "LayoutParams".length
            val close = matchingParen(compact, open)
            if (close > open) {
                val args = splitTopLevelArgs(compact.substring(open + 1, close))
                val height = args.getOrNull(1)?.substringAfterLast('.')
                if (height == "MATCH_PARENT") return true
                if (height == "0" && args.size >= 3) return true
            }
            index = compact.indexOf("LayoutParams(", index + 1)
        }
        return false
    }

    private fun matchingParen(text: String, openIndex: Int): Int {
        if (openIndex !in text.indices || text[openIndex] != '(') return -1
        var depth = 0
        for (index in openIndex until text.length) {
            when (text[index]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return index
                }
            }
        }
        return -1
    }

    private fun splitTopLevelArgs(text: String): List<String> {
        val args = mutableListOf<String>()
        var depth = 0
        var start = 0
        text.forEachIndexed { index, char ->
            when (char) {
                '(' -> depth++
                ')' -> depth--
                ',' -> if (depth == 0) {
                    args.add(text.substring(start, index))
                    start = index + 1
                }
            }
        }
        args.add(text.substring(start))
        return args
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
