package dev.deepal.toolbox

import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * 布局自动闸（修正版 M3 两窗格）：页面层只准用 `ViewKit.twoPanePageRoot(...)` 建「主窗格 + 支持窗格」。
 *
 * 共用容器按实测宽高选择两列独立滚动或一列顺排，页面层不得自行分栏。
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
        val feedback = nav.substringAfter("fun View.updateTapShape(").substringBefore("fun Context.caption(")
        if ("foreground = RippleDrawable(ripple, focus, mask)" !in feedback ||
            "addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))" !in feedback ||
            "clipToOutline = true" !in feedback || "source?.constantState?.newDrawable()?.mutate()" !in feedback ||
            "ColorUtils.setAlphaComponent(onSurface, 26)" !in feedback ||
            "-android.R.attr.state_enabled" in feedback || "0x40000000" in nav)
            fail("波纹和焦点应沿卡片轮廓裁切，常态与禁用态不得覆盖底色")
        val row = File(root, "ui/PrivilegeBackendStatusPanel.kt").readText()
            .substringAfter("class ToolRowLayout(").substringBefore("class ToolStateSwitch(")
        if ("if (enabled) 1f else .38f" !in row || "getChildAt(i).alpha = contentAlpha" !in row ||
            "background =" in row || "foreground?.alpha" in row)
            fail("禁用行仅允许淡化子内容")
        val overview = File(root, "ui/OverviewState.kt").readText()
        if ("getApplicationInfo(" !in overview || "MediaCardSlots.isInstalled(" in overview)
            fail("总览只应通过本机包管理器核对已记录卡片，不可发起连接")
    }


    @Test fun tapOutlineMustNotInvalidateItsOwnRippleMask() {
        val nav = File(resolveSourceDir().parentFile, "ui/NavigationViews.kt").readText()
        val provider = nav.substringAfter("fun View.updateTapShape(")
            .substringAfter("object : ViewOutlineProvider()", "").substringBefore("clipToOutline = true")
        val callback = provider.substringAfter("override fun getOutline(", "")
        if (Regex("""\b(setBounds|invalidateSelf|invalidateOutline|getOutline)\s*\(|\.\s*bounds\s*=""")
                .containsMatchIn(callback))
            fail("轮廓计算不得改写波纹边界或重新请求轮廓，否则切换侧栏会递归崩溃")
        if ("private val path = Path()" !in provider || "outline.setRoundRect(" !in callback ||
            "path.reset()" !in callback || "path.addRoundRect(" !in callback ||
            "outline.setPath(path)" !in callback || "outline.setConvexPath(path)" !in callback)
            fail("等角轮廓应直接使用圆角矩形，非等角轮廓应使用独立路径并兼容 API 26–29")
    }

    @Test fun toolAndCompanionTextContrastSurvivesDayAndNight() {
        val root = File("src/main/res")
        val pairs = listOf(
            "tool_primary" to "tool_on_primary", "tool_container" to "tool_on_container",
            "tool_ink" to "tool_surface", "tool_panel" to "deepal_error",
            "deepal_error_container" to "deepal_on_error_container",
            "deepal_warning_container" to "deepal_on_warning_container",
            "tool_surface" to "tool_primary", "tool_low" to "tool_primary", "tool_panel" to "tool_primary",
            "companion_shortcut_surface" to "companion_shortcut_on_surface",
            "companion_hero_surface" to "companion_hero_on_surface", "companion_hero_surface" to "companion_hero_detail",
            "companion_hero_accent" to "companion_hero_on_accent", "overview_media_off_pill" to "overview_warm",
            "overview_lime" to "overview_on_lime", "ambient_chamber_start" to "ambient_chamber_on_surface",
            "ambient_chamber_start" to "ambient_chamber_detail"
        ) + listOf("idle", "connected", "warning", "busy").map { "link_tone_${it}_pill" to "link_tone_${it}_ink" }
        for (mode in listOf("values", "values-night")) {
            val xml = File(root, "$mode/colors.xml").readText()
            val colors = Regex("""<color name="(\w+)">([^<]+)</color>""").findAll(xml)
                .associate { it.groupValues[1] to it.groupValues[2] }
            fun luminance(name: String): Double {
                val value = colors.getValue(name)
                if (value.startsWith("@color/")) return luminance(value.substringAfter('/'))
                val rgb = value.removePrefix("#").toInt(16)
                fun linear(shift: Int): Double {
                    val v = ((rgb shr shift) and 255) / 255.0
                    return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
                }
                return .2126 * linear(16) + .7152 * linear(8) + .0722 * linear(0)
            }
            for ((bg, fg) in pairs) {
                val a = luminance(bg)
                val b = luminance(fg)
                val ratio = (maxOf(a, b) + .05) / (minOf(a, b) + .05)
                if (ratio < 4.5) fail("$mode $fg 在 $bg 上的文字对比度仅为 $ratio")
            }
        }
    }

    @Test fun buttonStylesShareDisabledContentAndOnlyFilledButtonsKeepAFill() {
        val kit = File(resolveSourceDir().parentFile, "ui/ViewKit.kt").readText()
        val style = kit.substringAfter("fun MaterialButton.applyButtonStyle(").substringBefore("fun Context.button(")
        val disabled = style.substringAfter("val disabledContainer =")
        if ("ColorUtils.setAlphaComponent(onSurface, 31)" !in disabled ||
            "ButtonStyle.FILLED, ButtonStyle.TONAL -> disabledContainer" !in disabled ||
            "ButtonStyle.OUTLINED, ButtonStyle.TEXT -> Color.TRANSPARENT" !in disabled ||
            "strokeColor = stateColors(enabled, context.colorOf(R.color.tool_control_outline), disabledContainer)" !in disabled ||
            "ColorUtils.setAlphaComponent(onSurface, 97)" !in disabled ||
            "setTextColor(content)" !in disabled || "iconTint = content" !in disabled)
            fail("禁用按钮应使用统一前景色，描边或文字按钮必须保持透明底色")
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
        val kit = File(root, "ui/ViewKit.kt").readText()
        val scaffold = File(root, "ui/layout/TwoPaneScaffold.kt").readText()
        if ("TwoPaneScaffold(" !in kit || "PanePolicy.toolMode(" !in scaffold || "override fun onMeasure(" !in scaffold)
            fail("工具页没有按实测正文尺寸统一分栏")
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

                两窗格高度策略由 TwoPaneScaffold 统一接管，页面卡片一律 wrap_content，间距由布局档位决定。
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
        if (snippet.contains("CardStyle.")) return true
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
