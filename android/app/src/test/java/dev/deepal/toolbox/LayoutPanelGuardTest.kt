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
 * 三条硬规则，扫描 `src/main/java/dev/deepal/toolbox/tools`（页面层）：
 * 1. 手写双列 `LinearLayout.LayoutParams(0, ..., WRAP_CONTENT, 1f)` → 失败并给 `文件:行号`；
 *    确实不是双列面板的（卡片标题栏、并排按钮行），在那一行上方加 `// allow-two-column: 原因`。
 * 2. 用 weight / MATCH_PARENT 撑开剩余高度或间距（`Space` + `layout_weight`、`weightSum`、
 *    高度 `MATCH_PARENT` 的卡片、高度 0 加 weight 的占位）→ 失败并给 `文件:行号`。
 * 3. 窗格列上出现裸的 `addView(...)`（不经过 `addPaneCard` / 卡片）→ 失败并给 `文件:行号`；
 *    窗格确实要整块显隐、里面装的已经是卡片的，在那一行上方加 `// allow-bare-pane: 原因`。
 */
class LayoutPanelGuardTest {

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
                页面里还有手写的双列 LayoutParams，必须改走两窗格：
                ${offenders.joinToString("\n")}

                做法：每个分组用 context.addPaneCard(窗格列, "分组标题") 拿卡内内容容器，
                卡内列表行用 context.addListRow(...)，下拉选择 / 输入框 / 整宽按钮用 context.addCardInset(...)；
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

    /**
     * 窗格里的分组必须用卡片承托：直接往窗格列 `addView(...)` 裸内容 → 失败。
     *
     * 窗格列的变量名从 `twoPanePage(... focusContent = { focus -> ... })` 的 lambda 参数读，
     * 不写死名字；往窗格里 `addView` 卡片（含 `CardStyle` / `noticeCard`）是合法写法。
     * 窗格确实要整块显隐、里面装的已经是卡片的，在那一行上方加 `// allow-bare-pane: 原因`。
     */
    @Test
    fun toolPagesDoNotAddBareContentToPanes() {
        val offenders = resolveSourceDir().walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val lines = file.readLines()
                val paneNames = paneColumnNames(lines)
                if (paneNames.isEmpty()) return@flatMap emptyList<String>()
                val cardVars = cardVariables(lines)
                lines.mapIndexedNotNull { index, line ->
                    val addsToPane = paneNames.any { name ->
                        Regex("\\b" + Regex.escape(name) + "\\s*\\.\\s*addView\\s*\\(").containsMatchIn(line)
                    }
                    if (!addsToPane) return@mapIndexedNotNull null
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
                窗格里还有裸内容（没经过 addPaneCard 的卡片承托）：
                ${offenders.joinToString("\n")}

                做法：每个分组用 context.addPaneCard(窗格列, "分组标题") 拿到卡内内容容器，
                卡内列表行用 context.addListRow(...)，下拉框 / 输入框 / 整宽按钮用 context.addCardInset(...)；
                窗格确实要整块显隐、里面装的已经是卡片的，在那一行上方加：// allow-bare-pane: 原因
                依据：https://m3.material.io/components/cards/overview
                """.trimIndent()
            )
        }
    }

    /** 从 `twoPanePage(...)` 的 focusContent / supportingContent lambda 参数读出窗格列变量名。 */
    private fun paneColumnNames(lines: List<String>): List<String> {
        val regex = Regex("(?:focusContent|supportingContent)\\s*=\\s*\\{\\s*(\\w+)\\s*->")
        return lines.mapNotNull { line -> regex.find(line)?.groupValues?.get(1) }.distinct()
    }

    /** `addView` 的实参是卡片（卡内自带 CardStyle、noticeCard 说明卡、或 `= context.card(...)` 的变量）：合法写法。 */
    private fun addsCard(lines: List<String>, index: Int, cardVars: Set<String>): Boolean {
        val snippet = lines.subList(index, minOf(index + 3, lines.size)).joinToString(" ")
        if (snippet.contains("CardStyle.") || snippet.contains("noticeCard(")) return true
        val afterAddView = snippet.substringAfter("addView", "")
        return cardVars.any { name -> Regex("\\b" + Regex.escape(name) + "\\b").containsMatchIn(afterAddView) }
    }

    /** 页里 `val xxx = context.card(...)` / `xxx = context.card(...)` 这类卡片变量。 */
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
