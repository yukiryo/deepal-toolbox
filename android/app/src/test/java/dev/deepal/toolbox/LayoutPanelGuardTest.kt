package dev.deepal.toolbox

import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 布局自动闸（修正版 M3 两窗格）：页面层只准用 `ViewKit.twoPanePageRoot(...)` 建「主窗格 + 支持窗格」。
 *
 * 依据 Material 3 官方规范：
 * - 两窗格＝主窗格弹性宽 + 24dp spacer + 支持窗格固定 360dp 满高，窗口 <840dp 时支持内容落到主窗格下方
 *   https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 * - 间距统一、不随内容变化：https://m3.material.io/foundations/layout/grids-spacing/spacing
 *
 * 硬规则（扫描 `src/main/java/dev/deepal/toolbox/tools`）：
 * 1. 禁止手写双列 `LinearLayout.LayoutParams(0, ..., WRAP_CONTENT, 1f)`（行内排布需标 `// allow-two-column: 原因`）。
 * 2. 禁止用 weight / MATCH_PARENT 撑开剩余高度或间距。
 * 3. 主窗格列禁止裸 `addView(...)` 非卡片内容（已包卡片的视图需标 `// allow-bare-pane: 原因`）。
 */
class LayoutPanelGuardTest {
    @Test fun reflowKeepsPickerAndPendingSelectionWhileClosingTheActivityStillReleasesIt() {
        val root = resolveSourceDir()
        for (file in listOf("AutoScalePage.kt", "ForceLandscapePage.kt")) {
            val source = File(root, file).readText()
            val refresh = source.substringAfter("override fun refreshLayout() {").substringBefore("\n    }")
            if ("closeDialog()" in refresh || "activeDialog" !in refresh) fail("$file 重排会丢弃选择或未返回的结果")
            if ("closeDialog()" !in source.substringAfter("override fun dispose()")) fail("$file 销毁时未释放选择器")
        }
    }
    @Test fun normalNavigationMustNotUseTheDisabledStateLayer() {
        val root = resolveSourceDir().parentFile
        val nav = File(root, "ui/NavigationViews.kt").readText()
        if ("-android.R.attr.state_enabled" !in nav || "addState(intArrayOf(), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))" !in nav)
            fail("普通状态必须透明，禁用蒙层不得作为默认状态")
        val overview = File(root, "ui/OverviewState.kt").readText()
        if ("getApplicationInfo(" !in overview || "MediaCardSlots.isInstalled(" in overview)
            fail("总览只应通过本机包管理器核对已记录卡片，不可发起连接")
    }


    @Test fun overviewMustStayReadOnlyAndUseTheSharedBreakpoints() {
        val root = resolveSourceDir().parentFile
        val overview = File(root, "ui/OverviewView.kt").readText()
        val state = File(root, "ui/OverviewState.kt").readText()
        for (call in listOf("PrivilegeRuntime.state(", "LocalAdbRuntime.", "requestPermissions(",
            "MediaCardPanel(", "HudGateway.", ".edit()", "ToolboxPreferences.readSnapshot(")) {
            if (call in overview || call in state) fail("总览不应执行 $call")
        }
        if ("PanePolicy.overviewColumns(" !in overview || "R.drawable.ic_toolbox" !in overview) fail("总览断点或原版图标缺失")
        val main = File(root, "MainActivity.kt").readText()
        if ("PanePolicy.railWidth(" !in main || "RailDestination.entries" !in main) fail("导航没有使用统一分组或可用宽度")
        if ("PanePolicy.toolMode(" !in File(root, "ui/ViewKit.kt").readText()) fail("工具页绕过可用尺寸判断")
    }

    private val allowMarker = "allow-two-column"
    private val allowBarePaneMarker = "allow-bare-pane"
    private val scanRelativePath = "src/main/java/dev/deepal/toolbox/tools"

    @Test
    fun toolPagesDoNotHandRollTwoColumnPanelParams() {
        val offenders = scanPageLines { line ->
            isHandRolledTwoColumn(line)
        }
        if (offenders.isNotEmpty()) {
            fail(
                """
                页面里还有手写的双列 LayoutParams，必须改走 twoPanePageRoot：
                ${offenders.joinToString("\n")}

                确属卡片标题栏或并排按钮行的，在该行上方加：// allow-two-column: 原因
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

                两窗格高度策略由 TwoPaneScaffold 统一接管，页面卡片一律 wrap_content，间距固定 16dp。
                依据：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
                """.trimIndent()
            )
        }
    }

    @Test
    fun toolPagesDoNotAddBareContentToFocusPane() {
        val offenders = resolveSourceDir().walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val lines = file.readLines()
                val focusNames = focusColumnNames(lines)
                if (focusNames.isEmpty()) return@flatMap emptyList<String>()
                val cardVars = cardVariables(lines)
                lines.mapIndexedNotNull { index, line ->
                    val addsToFocus = focusNames.any { name ->
                        Regex("\\b" + Regex.escape(name) + "\\s*\\.\\s*addView\\s*\\(").containsMatchIn(line)
                    }
                    if (!addsToFocus) return@mapIndexedNotNull null
                    if (addsCard(lines, index, cardVars)) return@mapIndexedNotNull null
                    val allowed = line.contains(allowBarePaneMarker) ||
                        (index > 0 && lines[index - 1].contains(allowBarePaneMarker))
                    if (allowed) null else "${file.name}:${index + 1}  ${line.trim()}"
                }
            }
            .toList()
        if (offenders.isNotEmpty()) {
            fail(
                """
                主窗格里还有裸内容（未经过 addPaneCard 的卡片承托）：
                ${offenders.joinToString("\n")}

                做法：每个分组用 context.addPaneCard(focus, "分组标题") 拿卡内容器；
                若视图本身已是卡片，在该行上方加：// allow-bare-pane: 原因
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

    private fun focusColumnNames(lines: List<String>): List<String> {
        val regex = Regex("focusContent\\s*=\\s*\\{\\s*(\\w+)\\s*->")
        return lines.mapNotNull { line -> regex.find(line)?.groupValues?.get(1) }.distinct()
    }

    private fun addsCard(lines: List<String>, index: Int, cardVars: Set<String>): Boolean {
        val snippet = lines.subList(index, minOf(index + 3, lines.size)).joinToString(" ")
        if (snippet.contains("CardStyle.") || snippet.contains("noticeCard(")) return true
        val afterAddView = snippet.substringAfter("addView", "")
        return cardVars.any { name -> Regex("\\b" + Regex.escape(name) + "\\b").containsMatchIn(afterAddView) }
    }

    private fun cardVariables(lines: List<String>): Set<String> =
        lines.mapNotNull { line ->
            Regex("(\\w+)\\s*=\\s*[\\w.]*card\\s*\\(").find(line)?.groupValues?.get(1)
        }.toSet()

    private fun isHandRolledTwoColumn(line: String): Boolean {
        val compact = line.filterNot { it.isWhitespace() }
        if (!compact.contains("LayoutParams(0,")) return false
        if (!compact.contains("WRAP_CONTENT")) return false
        return compact.contains(",1f)") || compact.contains(",1F)")
    }

    private fun isWeightStretch(line: String): Boolean {
        val compact = line.filterNot { it.isWhitespace() }
        if (compact.contains("weightSum")) return true
        if (Regex("(?<![A-Za-z_.])Space\\(").containsMatchIn(compact)) return true
        if (compact.contains("height=LinearLayout.LayoutParams.MATCH_PARENT")) return true
        if (compact.contains("height=LayoutParams.MATCH_PARENT")) return true
        return hasStretchedLayoutParams(compact)
    }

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
