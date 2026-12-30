package dev.deepal.toolbox

import android.content.SharedPreferences
import dev.deepal.toolbox.companion.CompanionPreviewPolicy
import dev.deepal.toolbox.companion.CompanionPreviewState
import dev.deepal.toolbox.companion.PreviewOption
import dev.deepal.toolbox.companion.PreviewTool
import dev.deepal.toolbox.companion.buildPreviewOverviewState
import dev.deepal.toolbox.companion.previewCarHomeCanvasSpec
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.MediaTab
import dev.deepal.toolbox.ui.OverviewState
import dev.deepal.toolbox.ui.ScrollPositionLockPolicy
import dev.deepal.toolbox.ui.home.CarHomeLayout
import dev.deepal.toolbox.ui.home.HomeExpressiveGeometry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.pow

class CarHomeM3eLayoutTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun src(relative: String) = File("src/main/java/dev/deepal/toolbox/$relative").readText()

    @Test
    fun carHomeLayoutPreferenceDefaultsRoundTripsAndFallsBackSafely() {
        assertEquals(CarHomeLayout.TILE_DECK, CarHomeLayout.DEFAULT)
        assertEquals(
            listOf("tile_deck", "vehicle_stage", "editorial_bento", "classic_expressive"),
            CarHomeLayout.entries.map { it.key }
        )
        for (layout in CarHomeLayout.entries) {
            assertEquals(layout, CarHomeLayout.parse(layout.key))
            assertEquals(layout, CarHomeLayout.parse("  ${layout.key.uppercase()}  "))
        }
        for (invalid in listOf(null, "", "   ", "legacy_codex", "scheme_z", "unknown")) {
            assertEquals(CarHomeLayout.TILE_DECK, CarHomeLayout.parse(invalid))
        }

        val store = mutableMapOf<String, Any?>()
        val prefs = FakeSharedPreferences(store)
        assertEquals(CarHomeLayout.TILE_DECK, ToolboxPreferences.readCarHomeLayout(prefs))
        for (layout in CarHomeLayout.entries) {
            store[CarHomeLayout.PREF_KEY] = layout.key
            assertEquals(layout, ToolboxPreferences.readCarHomeLayout(prefs))
        }
        store[CarHomeLayout.PREF_KEY] = "corrupted_value"
        assertEquals(CarHomeLayout.TILE_DECK, ToolboxPreferences.readCarHomeLayout(prefs))
    }

    @Test
    fun diagnosticsHeaderAndSwitchEventIncludeCarHomeLayoutWithoutLeakingSecrets() {
        for (layout in CarHomeLayout.entries) {
            val header = ToolboxDiagnostics.formatReportHeader(
                versionName = "2.6.0",
                versionCode = 102,
                release = "15",
                sdkInt = 35,
                manufacturer = "Deepal",
                model = "L06",
                carHomeLayout = layout.key
            )
            assertTrue("header missing ${layout.key}", header.contains("car_home_layout=${layout.key}"))
            assertEquals(header, DiagnosticRedactor.redact(header))
        }
        val fallbackHeader = ToolboxDiagnostics.formatReportHeader(
            versionName = "2.6.0",
            versionCode = 102,
            release = "15",
            sdkInt = 35,
            manufacturer = "Deepal",
            model = "L06",
            carHomeLayout = "invalid_layout"
        )
        assertTrue(fallbackHeader.contains("car_home_layout=tile_deck"))

        val events = temporary.newFile("events.current.txt")
        events.appendText(
            requireNotNull(
                ToolboxDiagnostics.formatEventLine(
                    "display",
                    "car_home_layout",
                    DiagnosticResult.SUCCESS,
                    "car_home_layout=vehicle_stage changed=true saved=true",
                    null
                )
            )
        )
        val report = ToolboxDiagnostics.readReportContent(temporary.root, fallbackHeader)
        assertTrue(report.contains("car_home_layout=tile_deck"))
        assertTrue(report.contains("car_home_layout=vehicle_stage"))
    }

    @Test
    fun overviewStateDerivesAccurateActiveFeaturesAndAppCountsAcrossAllMasks() {
        for (mask in 0..255) {
            val bits = List(8) { (mask and (1 shl it)) != 0 }
            val state = OverviewState(
                auto = bits[0],
                landscape = bits[1],
                media = bits.slice(2..5),
                background = bits[6],
                boot = bits[7]
            )
            assertEquals(bits.count { it }, state.activeFeatures)
            assertEquals(bits.count { it }, state.knownActiveFeatures)
            assertEquals(listOf(bits[0], bits[1]).count { it }, state.appActiveCount)
            assertEquals(state.groups.count { it == true }, state.count)
        }
        val unknown = OverviewState(
            auto = true,
            landscape = null,
            media = listOf(true, true, false, false),
            background = true,
            boot = false,
            cardInstalled = false
        )
        assertNull(unknown.activeFeatures)
        assertNull(unknown.appActiveCount)
        assertEquals(4, unknown.knownActiveFeatures)
        assertEquals("待安装", unknown.mediaTileStatus(MediaTab.CARD))
        assertEquals("待装", unknown.mediaCompactStatus(MediaTab.CARD))
        assertEquals("已开启", unknown.mediaTileStatus(MediaTab.HUD))
        assertEquals("未开启", unknown.mediaTileStatus(MediaTab.ISLAND))
    }

    @Test
    fun expressiveGeometryGeneratesSmoothCookie9AndClover4Curves() {
        val cookie = HomeExpressiveGeometry.buildScallopPoints(
            HomeExpressiveGeometry.COOKIE_9_LOBES,
            HomeExpressiveGeometry.COOKIE_9_AMPLITUDE,
            HomeExpressiveGeometry.COOKIE_9_PHASE
        )
        val clover = HomeExpressiveGeometry.buildScallopPoints(
            HomeExpressiveGeometry.CLOVER_4_LOBES,
            HomeExpressiveGeometry.CLOVER_4_AMPLITUDE,
            HomeExpressiveGeometry.CLOVER_4_PHASE
        )
        assertEquals(9 * 16, cookie.size)
        assertEquals(4 * 16, clover.size)
        assertTrue(cookie.all { (x, y) -> x in 0f..100f && y in 0f..100f })
        assertTrue(clover.all { (x, y) -> x in 0f..100f && y in 0f..100f })
    }

    @Test
    fun allFourHomeLayoutsStayReadOnlyReuseOfficialVectorsAndBindEveryRoute() {
        val layoutFiles = listOf(
            "ui/home/HomeTileDeckLayout.kt",
            "ui/home/HomeVehicleStageLayout.kt",
            "ui/home/HomeEditorialBentoLayout.kt",
            "ui/home/HomeClassicExpressiveLayout.kt"
        )
        val forbidden = listOf(
            "PrivilegeRuntime.state(", "LocalAdbRuntime.", "requestPermissions(",
            "MediaCardPanel(", "HudGateway.", ".edit()", "ToolboxPreferences."
        )
        val requiredRoutes = listOf(
            "\"auto-scale\"", "\"force-landscape\"", "\"split-apk\"",
            "\"adb-install\"", "\"hud-lyrics\"", "\"background-boot\"", "actions.openAbout()"
        )
        for (path in layoutFiles + "ui/home/HomeExpressiveShapes.kt") {
            val code = src(path)
            for (call in forbidden) {
                assertFalse("$path must stay read-only: $call", code.contains(call))
            }
        }
        for (path in layoutFiles) {
            val code = src(path)
            for (route in requiredRoutes) {
                assertTrue("$path missing route $route", code.contains(route))
            }
        }
        assertTrue(src("ui/home/HomeExpressiveShapes.kt").contains("R.drawable.ic_toolbox"))
        assertTrue(src("ui/home/HomeExpressiveShapes.kt").contains("R.drawable.l06_car_front"))
        assertTrue(src("ui/home/HomeVehicleStageLayout.kt").contains("kit.l06CarView()"))

        // Verify l06_car_front.xml is sourced from companion_link_art.xml (shared official L06 front car path)
        val linkArt = File("src/main/res/drawable/companion_link_art.xml").readText()
        val l06Front = File("src/main/res/drawable/l06_car_front.xml").readText()
        val sampleBodyPath = "M172.5 82Q171 69 177 64L187 56Q196 35 204 30"
        val sampleHeadlightPath = "M175.35 69.2Q175.85 65.65 178.65 65.65"
        assertTrue(linkArt.contains(sampleBodyPath) && l06Front.contains(sampleBodyPath))
        assertTrue(linkArt.contains(sampleHeadlightPath) && l06Front.contains(sampleHeadlightPath))

        // MainActivity topbar stays strictly at 2 action buttons (DISPLAY_MENU_ID + NIGHT_MODE_MENU_ID)
        val main = src("MainActivity.kt")
        val menuAddMatches = Regex("""menu\.add\(""").findAll(main).count()
        assertEquals("车机顶栏必须严格保持 2 个按钮（界面大小 + 主题模式）", 2, menuAddMatches)
    }

    @Test
    fun allHomeM3eDayAndNightColorPairsMeetWcagAaAndPreserveSharedOverviewTokens() {
        val pairs = listOf(
            "home_m3e_surface" to "home_m3e_on_surface",
            "home_m3e_surface" to "home_m3e_on_surface_variant",
            "home_m3e_rail" to "home_m3e_on_surface_variant",
            "home_m3e_rail_active" to "home_m3e_rail_on_active",
            "home_m3e_surface_lowest" to "home_m3e_on_surface",
            "home_m3e_surface_lowest" to "home_m3e_on_surface_variant",
            "home_m3e_surface_container" to "home_m3e_on_surface_variant",
            "home_m3e_primary" to "home_m3e_on_primary",
            "home_m3e_primary" to "home_m3e_primary_fixed_dim",
            "home_m3e_primary_tone" to "home_m3e_primary_fixed_dim",
            "home_m3e_primary_container" to "home_m3e_on_primary_container",
            "home_m3e_secondary" to "home_m3e_on_secondary",
            "home_m3e_secondary_container" to "home_m3e_on_secondary_container",
            "home_m3e_tertiary" to "home_m3e_on_tertiary",
            "home_m3e_tertiary_active" to "home_m3e_on_tertiary_active",
            "home_m3e_tertiary_container" to "home_m3e_on_tertiary_container",
            "home_m3e_cookie_bg" to "home_m3e_cookie_fg",
            "home_m3e_clover_bg" to "home_m3e_on_primary",
            "home_m3e_live_container" to "home_m3e_on_live_container"
        )
        val root = File("src/main/res")
        val expectedShared = mapOf(
            "values" to mapOf("overview_blue" to "#224ACC", "overview_on_blue" to "#FFFFFF", "overview_lime" to "#DEFF72"),
            "values-night" to mapOf("overview_blue" to "#19399B", "overview_on_blue" to "#FFFFFF", "overview_lime" to "#D9FF6C")
        )
        for (mode in listOf("values", "values-night")) {
            val xml = File(root, "$mode/colors.xml").readText()
            val colors = Regex("""<color name="(\w+)">([^<]+)</color>""").findAll(xml)
                .associate { it.groupValues[1] to it.groupValues[2] }
            expectedShared.getValue(mode).forEach { (name, expectedHex) ->
                assertEquals("$mode 跨页共用色 $name 不得被改写", expectedHex, colors[name])
            }
            fun luminance(name: String): Double {
                val value = colors.getValue(name)
                if (value.startsWith("@color/")) return luminance(value.substringAfter('/'))
                val rgb = value.removePrefix("#").toInt(16)
                fun linear(shift: Int): Double {
                    val v = ((rgb shr shift) and 255) / 255.0
                    return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
                }
                return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
            }
            for ((bg, fg) in pairs) {
                val a = luminance(bg)
                val b = luminance(fg)
                val ratio = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
                assertTrue("$mode $fg 在 $bg 上对比度不足 4.5:1（实际 $ratio）", ratio >= 4.5)
            }
        }
    }

    @Test
    fun aboutPageMountsVisualDirectLayoutPickerWithoutDialogAndCompanionPreviewSyncsAllFourLayouts() {
        val about = src("tools/AboutPage.kt")
        assertTrue(about.contains("CarHomeLayoutPicker(activity)"))
        val picker = src("ui/home/CarHomeLayoutPicker.kt")
        assertTrue(picker.contains("ToolboxPreferences.setCarHomeLayout("))
        assertTrue(picker.contains("\"car_home_layout\""))
        assertTrue(picker.contains("CarHomeLayoutThumbnailView("))
        assertTrue(picker.contains("activity.showMessage("))
        assertFalse(picker.contains("MaterialAlertDialogBuilder"))

        // Phone companion offline preview supports all 4 layouts, preserves across rotation, and clears on exit
        val logged = mutableListOf<Pair<String, String>>()
        val preview = CompanionPreviewPolicy { _, stage, _, detail -> logged += stage to detail }
        preview.enter(CarHomeLayout.TILE_DECK)
        assertEquals(CarHomeLayout.TILE_DECK, preview.state?.homeLayout)

        for (layout in CarHomeLayout.entries) {
            preview.setHomeLayout(layout)
            assertEquals(layout, preview.state?.homeLayout)
        }
        assertTrue(logged.any { (stage, detail) -> stage == "layout" && detail.contains("car_home_layout=editorial_bento") })

        // Rotation keeps selected preview layout
        assertTrue(preview.useCompanion(normalPhone = false))
        assertEquals(CarHomeLayout.CLASSIC_EXPRESSIVE, preview.state?.homeLayout)

        // Subpage ignores layout changes; returning to home preserves layout; exit clears
        preview.open(PreviewTool.MEDIA_ENHANCEMENT)
        preview.setHomeLayout(CarHomeLayout.VEHICLE_STAGE)
        assertEquals(CarHomeLayout.CLASSIC_EXPRESSIVE, preview.state?.homeLayout)
        preview.runExample(PreviewTool.MEDIA_ENHANCEMENT)
        preview.setOption(PreviewOption.CARD, true)
        preview.goHome()
        val mapped = buildPreviewOverviewState(preview.state!!)
        assertEquals(true, mapped.media[MediaTab.CARD.ordinal])
        assertEquals(true, mapped.cardInstalled)

        preview.exit()
        assertNull(preview.state)
        preview.enter()
        assertEquals(CarHomeLayout.TILE_DECK, preview.state?.homeLayout)
        val defaultMapped = buildPreviewOverviewState(CompanionPreviewState())
        assertEquals(7, defaultMapped.activeFeatures)
        assertEquals(4, defaultMapped.count)
    }

    @Test
    fun scheme2AllPagesM3eGeometryContrastAndDisclosureGuardsHold() {
        // 1. 全应用新 tool_* / deepal_* / tool_dialog_* 色对日夜 WCAG AA >= 4.5:1
        val extraPairs = listOf(
            "tool_surface" to "tool_ink",
            "tool_surface" to "tool_muted",
            "tool_panel" to "tool_ink",
            "tool_panel" to "tool_muted",
            "tool_low" to "tool_ink",
            "tool_low" to "tool_muted",
            "tool_container_surface" to "tool_ink",
            "tool_container_surface" to "tool_muted",
            "tool_dialog_surface" to "tool_ink",
            "tool_dialog_surface" to "tool_muted",
            "tool_dialog_card" to "tool_ink",
            "tool_dialog_card" to "tool_muted",
            "deepal_secondary_container" to "deepal_on_secondary_container",
            "deepal_tertiary_container" to "deepal_on_tertiary_container",
            "deepal_success_container" to "deepal_on_success_container"
        )
        val resRoot = File("src/main/res")
        for (mode in listOf("values", "values-night")) {
            val xml = File(resRoot, "$mode/colors.xml").readText()
            val colors = Regex("""<color name="(\w+)">([^<]+)</color>""").findAll(xml)
                .associate { it.groupValues[1] to it.groupValues[2] }
            fun resolveHex(name: String): String {
                val value = colors.getValue(name)
                return if (value.startsWith("@color/")) resolveHex(value.substringAfter('/')) else value
            }
            fun luminance(name: String): Double {
                val rgb = resolveHex(name).removePrefix("#").toInt(16)
                fun linear(shift: Int): Double {
                    val v = ((rgb shr shift) and 255) / 255.0
                    return if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)
                }
                return .2126 * linear(16) + .7152 * linear(8) + .0722 * linear(0)
            }
            // 新手引导夜间未完成进度条颜色不得与弹窗底色相同（防 100% 隐身回归）
            assertNotEquals(
                "$mode 新手引导未完成进度条不得与弹窗背景撞色",
                resolveHex("home_m3e_outline_variant"),
                resolveHex("tool_dialog_surface")
            )
            // 弹窗层次守卫：日/夜内卡必须严格亮于弹窗外底（夜间 ΔL >= +10 彻底杜绝暗洞反层次）
            fun luma255(name: String): Double {
                val rgb = resolveHex(name).removePrefix("#").toInt(16)
                val r = (rgb shr 16) and 255
                val g = (rgb shr 8) and 255
                val b = rgb and 255
                return 0.2126 * r + 0.7152 * g + 0.0722 * b
            }
            val dialogBgLuma = luma255("tool_dialog_surface")
            val dialogCardLuma = luma255("tool_dialog_card")
            val deltaCard = dialogCardLuma - dialogBgLuma
            assertTrue(
                "$mode 弹窗内卡亮度必须高于弹窗背景（实际 ΔL=$deltaCard）",
                deltaCard >= if (mode == "values-night") 10.0 else 8.0
            )
            if (mode == "values-night") {
                val progressDelta = luma255("home_m3e_outline_variant") - dialogBgLuma
                assertTrue("夜间未完成进度条相对弹窗底色 ΔL 须 >= 18（实际 $progressDelta）", progressDelta >= 18.0)
            }
            // 主页与子页画布色 100% 一致（防切页闪色）
            assertEquals("$mode tool_surface 必须与 home_m3e_surface 对齐", resolveHex("home_m3e_surface"), resolveHex("tool_surface"))
            for ((bg, fg) in extraPairs) {
                val a = luminance(bg)
                val b = luminance(fg)
                val ratio = (maxOf(a, b) + .05) / (minOf(a, b) + .05)
                assertTrue("$mode $fg 在 $bg 上对比度不足 4.5:1（实际 $ratio）", ratio >= 4.5)
            }
        }

        // 1b. styles.xml 与 MainActivity.fitDialogWindow 必须关闭 M3 弹窗 tonal elevation overlay（防夜间泛白变暗洞与日间偏蓝）
        val stylesXml = File(resRoot, "values/styles.xml").readText()
        assertTrue(stylesXml.contains("<item name=\"elevationOverlayEnabled\">false</item>"))
        val mainSrc = src("MainActivity.kt")
        assertTrue(mainSrc.contains("elevation = 0f") && mainSrc.contains("R.color.tool_dialog_surface"))
        assertTrue(mainSrc.contains("R.color.home_m3e_primary else R.color.tool_dialog_card"))

        // 2. OnboardingDialog 进度条使用 home_m3e_outline_variant 且内卡使用 tool_dialog_card，且已收紧步 1 纵向留白
        val onboarding = src("ui/OnboardingDialog.kt")
        assertTrue(onboarding.contains("val inactiveColor = context.colorOf(R.color.home_m3e_outline_variant)"))
        assertFalse(onboarding.contains("val inactiveColor = context.colorOf(R.color.tool_high)"))
        assertTrue(onboarding.contains("R.color.tool_dialog_card"))
        assertTrue(onboarding.contains("maxHeightRatio = 0.90f"))
        assertTrue(onboarding.contains("verticalPaddingDp = 11f"))
        assertTrue(onboarding.contains("isVerticalFadingEdgeEnabled = true"))

        // 3. SettingsDisclosure / DisclosureDetails 展开时动态收拢头行底角至 8f（防葫芦掐腰）
        val disclosure = src("ui/SettingsDisclosure.kt")
        assertTrue(disclosure.contains("updateSegmentedCorners(headerTopDp, bottomDp)"))
        assertTrue(disclosure.contains("val bottomDp = if (open) 8f else headerCollapsedBottomDp"))
        assertTrue(disclosure.contains("topMargin = context.toolPx(4f)"))

        // 4. CarPreviewScreen 外框同心圆角（34f 外框 + 8f 内边距）且零描边芯片
        val previewScreen = src("companion/CarPreviewScreen.kt")
        assertTrue(previewScreen.contains("home_m3e_surface), 34f)"))
        assertTrue(previewScreen.contains("val pad = context.toolPx(8f)"))
        assertFalse(previewScreen.contains("setStroke("))
    }

    @Test
    fun auditP1AndP2VisualAndRuntimeFixesRemainEnforced() {
        // P1-1: 方案 D 曲奇异形内大数字与「项运行中」显式居中对齐，防止左偏
        val schemeD = src("ui/home/HomeTileDeckLayout.kt")
        val cookieBlock = schemeD.substringAfter("val cookieBox =").substringBefore("addView(cookieBox")
        assertEquals(4, cookieBlock.split("gravity = Gravity.CENTER_HORIZONTAL").size - 1)
        assertEquals(2, cookieBlock.split("textAlignment = View.TEXT_ALIGNMENT_CENTER").size - 1)

        // P1-2 & P2-1: 关于页缩略卡移除标题行右侧「方案 B/C/A」占位胶囊，原地更新背景并锁定 ConditionalScrollView 滚动位
        val picker = src("ui/home/CarHomeLayoutPicker.kt")
        assertFalse("标题行不得包含方案代号短签挤压主标题", picker.contains("layout.shortTag"))
        assertFalse("不得调用 clearFocus 触发 ScrollView 焦点回跳顶部", picker.contains("clearFocus("))
        assertTrue(picker.contains("slot.bg.setColor("))
        assertTrue(picker.contains("slot.bg.setStroke(0, android.graphics.Color.TRANSPARENT)"))
        assertTrue(picker.contains("32f"))
        assertTrue(picker.contains("18f"))
        assertTrue(picker.contains("slot.check.visibility = if (isChosen) VISIBLE else INVISIBLE"))
        assertTrue(picker.contains("findAncestorScrollView()"))
        val selectFn = picker.substringAfter("private fun selectLayout(")
        val lockIdx = selectFn.indexOf("lockScrollPosition(")
        val refreshIdx = selectFn.indexOf("refreshSelectionVisuals()")
        val snackIdx = selectFn.indexOf("activity.showMessage(")
        assertTrue("必须在就地刷新与弹出 Snackbar 之前锁定滚动位", lockIdx in 0 until refreshIdx && refreshIdx < snackIdx)

        // P1-3: 新手引导弹窗在壳层日夜/缩放重建时原步重建并抑制旧弹窗误触发完成回调
        val onboarding = src("ui/OnboardingDialog.kt")
        assertTrue(onboarding.contains("fun refreshIfShowing("))
        assertTrue(onboarding.contains("session.suppressed = true"))
        assertTrue(onboarding.contains("dialog.setOnDismissListener(null)"))
        assertTrue(onboarding.contains("initialStep = session.currentStep"))
        assertTrue(src("MainActivity.kt").contains("OnboardingDialog.refreshIfShowing(this, uiContext, scalePercent)"))

        // P2-2: 方案 C Clover4Leaf 凹瓣加深且右上大数字药丸上下居中呼吸均匀
        assertTrue(HomeExpressiveGeometry.CLOVER_4_AMPLITUDE >= 0.16f)
        val schemeC = src("ui/home/HomeEditorialBentoLayout.kt")
        val heroPill = schemeC.substringAfter("val heroPill =").substringBefore("val countDesc =")
        assertTrue(heroPill.contains("kit.row(Gravity.CENTER_VERTICAL)"))
        assertTrue(heroPill.contains("kit.col(Gravity.START or Gravity.CENTER_VERTICAL)"))

        // P2-3 & P2-4: 手机离线预览竖屏芯片栏平滑右侧渐隐 + 横屏头部压缩至顶栏副标题 + 完整车机等比高度
        val previewScreen = src("companion/CarPreviewScreen.kt")
        assertTrue(previewScreen.contains("isHorizontalFadingEdgeEnabled = true"))
        assertTrue(previewScreen.contains("setFadingEdgeLength(context.toolPx(24f))"))
        assertTrue(previewScreen.contains("val landscapeHome = topBarExit && tool == null"))
        assertTrue(previewScreen.contains("toolbar.subtitle = if (landscapeHome)"))
        assertTrue(previewScreen.contains("previewCarHomeCanvasSpec("))
        assertFalse("手机横屏不得将车机预览硬压至 300dp", previewScreen.contains("coerceIn(300f"))

        // P2-5: 方案 B 媒体竖卡上下留白与字标居中节奏均衡
        val schemeB = src("ui/home/HomeVehicleStageLayout.kt")
        val mediaTile = schemeB.substringAfter("val card = kit.col(Gravity.CENTER_HORIZONTAL)").substringBefore("contentDescription = \"\${tab.label}")
        assertTrue(mediaTile.contains("setPadding(kit.dp(10f), kit.dp(22f), kit.dp(10f), kit.dp(20f))"))
        assertTrue(mediaTile.contains("0.85f"))
    }

    @Test
    fun aboutPickerScrollLockPreservesScrolledPositionAcrossRelayoutAndSnackbarWindow() {
        val lock = ScrollPositionLockPolicy()
        lock.lock(x = 0, y = 500, nowMs = 1_000L, durationMs = 1_000L)

        // 0ms..999ms（含首帧 relayout、Snackbar 异步挂入与滑入动画）任何程序化跳顶均被钉死在 500
        for (t in listOf(1_000L, 1_016L, 1_050L, 1_300L, 1_600L, 1_999L)) {
            assertTrue("t=$t 仍应保持锁位", lock.isActive(t))
            assertEquals(500, lock.resolveTargetY(requestedY = 0, maxScrollY = 900, nowMs = t, userInitiated = false))
            assertEquals(500, lock.resolveTargetY(requestedY = 120, maxScrollY = 900, nowMs = t, userInitiated = false))
        }
        // 内容高度收缩时自动钳位至合法上限
        assertEquals(420, lock.resolveTargetY(requestedY = 0, maxScrollY = 420, nowMs = 1_500L, userInitiated = false))

        // 用户主动触控滑动时立刻解锁并响应用户目标滚距
        assertEquals(320, lock.resolveTargetY(requestedY = 320, maxScrollY = 900, nowMs = 1_550L, userInitiated = true))
        assertFalse(lock.isActive(1_550L))
        assertEquals(0, lock.resolveTargetY(requestedY = 0, maxScrollY = 900, nowMs = 1_600L, userInitiated = false))

        // 自然超时后自动释放锁
        lock.lock(x = 0, y = 778, nowMs = 5_000L, durationMs = 1_000L)
        assertEquals(778, lock.resolveTargetY(requestedY = 0, maxScrollY = 1_200, nowMs = 5_600L, userInitiated = false))
        assertFalse(lock.isActive(6_000L))
        assertEquals(0, lock.resolveTargetY(requestedY = 0, maxScrollY = 1_200, nowMs = 6_000L, userInitiated = false))

        // 校验 ConditionalScrollView 覆盖了全部可导致跳顶的 ScrollView 入口
        val viewKit = src("ui/ViewKit.kt").substringAfter("class ConditionalScrollView(")
        for (override in listOf(
            "override fun requestChildFocus(",
            "override fun requestChildRectangleOnScreen(",
            "override fun scrollTo(",
            "override fun onOverScrolled(",
            "override fun onScrollChanged(",
            "override fun onLayout("
        )) {
            assertTrue("ConditionalScrollView 缺少 $override", viewKit.contains(override))
        }
    }

    @Test
    fun phoneLandscapePreviewPreservesFullCarProportionsWithoutClippingAllFourLayouts() {
        // 实机复现规格：2400×1080@420dpi -> 逻辑 914×411dp
        val phoneLand = previewCarHomeCanvasSpec(screenWidthDp = 914, screenHeightDp = 411, fontScale = 1f)
        assertTrue(phoneLand.useColumns)
        assertFalse(phoneLand.narrow)
        val landHeight = requireNotNull(phoneLand.homeHeightDp)
        assertTrue("横屏预览高度不得被压扁（实际 ${landHeight}dp）", landHeight >= 424f)
        assertTrue("横屏预览高度与 unit 必须维持完整车机纵横比", landHeight / phoneLand.unit >= 467f)

        // 校验方案 D 右列 2×2 媒体磁贴、左列执行方式胶囊、中列 4 切片均有充裕高度，杜绝腰斩裁字
        val u = phoneLand.unit
        val col3BodyH = landHeight - 26f * u - 8f * u
        val mediaGridH = (col3BodyH - 12f * u) * (294f / 424f)
        val singleMediaTileH = (mediaGridH - 10f * u) / 2f
        assertTrue("右列 2×2 媒体磁贴高度需 >= 120*u 以完整展示图标+标题+状态（实际 $singleMediaTileH, u=$u）", singleMediaTileH >= 120f * u)
        val execPillH = (landHeight - 12f * u) * (64f / 456f)
        assertTrue("左列执行方式胶囊需 >= 52dp（实际 $execPillH）", execPillH >= 52f)
        val appSliceH = (col3BodyH - 12f * u) / 4f
        assertTrue("中列应用 4 切片需 >= 90*u（实际 $appSliceH）", appSliceH >= 90f * u)

        // 较窄横屏与大屏平板横屏同样保持 >= 424dp 完整比例
        val narrowLand = previewCarHomeCanvasSpec(screenWidthDp = 760, screenHeightDp = 390, fontScale = 1f)
        assertTrue(narrowLand.useColumns)
        assertTrue(requireNotNull(narrowLand.homeHeightDp) >= 424f)

        val tabletLand = previewCarHomeCanvasSpec(screenWidthDp = 1040, screenHeightDp = 600, fontScale = 1f)
        assertTrue(tabletLand.useColumns)
        assertTrue(requireNotNull(tabletLand.homeHeightDp) >= 424f)

        // 手机竖屏（411×914dp）与大字模式回退单列 WRAP_CONTENT，0 回归
        val portrait = previewCarHomeCanvasSpec(screenWidthDp = 411, screenHeightDp = 914, fontScale = 1f)
        assertFalse(portrait.useColumns)
        assertNull(portrait.homeHeightDp)

        val largeFontLand = previewCarHomeCanvasSpec(screenWidthDp = 914, screenHeightDp = 411, fontScale = 1.5f)
        assertFalse(largeFontLand.useColumns)
        assertNull(largeFontLand.homeHeightDp)
    }

    @Test
    fun twoPaneScaffoldIgnoresSpeculativeMeasurePassesAndPreservesScrollViews() {
        val policy = dev.deepal.toolbox.ui.layout.TwoPaneLayoutPolicy()
        val sideBySide = dev.deepal.toolbox.ui.layout.PanePolicy.PaneMode.SIDE_BY_SIDE
        val stacked = dev.deepal.toolbox.ui.layout.PanePolicy.PaneMode.STACKED
        val medium = dev.deepal.toolbox.ui.layout.PanePolicy.Size.MEDIUM

        // 1. 首次挂载时 UNSPECIFIED 过渡测量不应提前误绑
        assertFalse(
            policy.onMeasure(
                candidateMode = dev.deepal.toolbox.ui.layout.PanePolicy.toolMode(medium, 216f, 2487f, 1f),
                widthPx = 648,
                heightPx = 7461,
                hasUnspecifiedSpec = true
            )
        )
        assertNull(policy.currentMode)

        // 2. 首次有效 EXACTLY 测量（L06 默认 765×416dp @ 3x）直接绑定 SIDE_BY_SIDE
        assertTrue(
            policy.onMeasure(
                candidateMode = dev.deepal.toolbox.ui.layout.PanePolicy.toolMode(medium, 765f, 416f, 1f),
                widthPx = 2295,
                heightPx = 1248,
                hasUnspecifiedSpec = false
            )
        )
        assertEquals(sideBySide, policy.currentMode)
        assertFalse(policy.onLayout(sideBySide, 2295, 1248))

        // 3. 完整复现实机诊断日志序列：点击关于页卡片或开关后，嵌套权重 LinearLayout 产生
        //    216×2487dp / 288×919dp / 1180×208dp 中间 onMeasure 回溯，必须全部被忽略，绝不触发 rebind
        val speculativePasses = listOf(
            Triple(medium, 216f, 2487f),
            Triple(medium, 288f, 919f),
            Triple(dev.deepal.toolbox.ui.layout.PanePolicy.Size.WIDE, 1180f, 208f)
        )
        for ((size, wDp, hDp) in speculativePasses) {
            val transient = dev.deepal.toolbox.ui.layout.PanePolicy.toolMode(size, wDp, hDp, 1f)
            assertEquals(stacked, transient)
            assertFalse(
                "挂载后中间 onMeasure($wDp×$hDp) 不得触发分栏重建，否则会销毁已滚动的 ConditionalScrollView",
                policy.onMeasure(transient, (wDp * 3).toInt(), (hDp * 3).toInt(), hasUnspecifiedSpec = false)
            )
            assertEquals(sideBySide, policy.currentMode)
        }
        // 同帧最终 onLayout 仍是 765×416dp -> 0 次重建，左右栏 scrollY 纹丝不动
        assertFalse(policy.onLayout(sideBySide, 2295, 1248))
        assertEquals(sideBySide, policy.currentMode)

        // 4. 若真实窗口缩窄跨越断点（如分屏 600×416dp），onLayout 应立即切换为 STACKED，恢复 765×416dp 再切回
        val narrowed = dev.deepal.toolbox.ui.layout.PanePolicy.toolMode(medium, 600f, 416f, 1f)
        assertEquals(stacked, narrowed)
        assertTrue(policy.onLayout(narrowed, 1800, 1248))
        assertEquals(stacked, policy.currentMode)
        assertTrue(policy.onLayout(sideBySide, 2295, 1248))
        assertEquals(sideBySide, policy.currentMode)

        // 5. 若首帧 onMeasure 意外收到狭窄 EXACTLY 规格，同帧 onLayout 收到真实 765×416dp 应立即纠正为 SIDE_BY_SIDE
        val coldPolicy = dev.deepal.toolbox.ui.layout.TwoPaneLayoutPolicy()
        assertTrue(coldPolicy.onMeasure(stacked, 648, 7461, hasUnspecifiedSpec = false))
        assertEquals(stacked, coldPolicy.currentMode)
        assertTrue(coldPolicy.onLayout(sideBySide, 2295, 1248))
        assertEquals(sideBySide, coldPolicy.currentMode)

        // 6. 源码守卫：TwoPaneScaffold 必须复用 ConditionalScrollView、在 onLayout 落定分栏，且 MainActivity body 关闭基线对齐
        val scaffoldSrc = File("src/main/java/dev/deepal/toolbox/ui/layout/TwoPaneScaffold.kt").readText()
        assertTrue("TwoPaneScaffold 必须使用 TwoPaneLayoutPolicy 防护 onMeasure 抖动", "layoutPolicy.onMeasure(" in scaffoldSrc)
        assertTrue("TwoPaneScaffold 必须在 onLayout 校验真实视口分栏", "override fun onLayout(" in scaffoldSrc && "layoutPolicy.onLayout(" in scaffoldSrc)
        assertTrue("TwoPaneScaffold 必须复用左右 ConditionalScrollView 实例而非每次新建", "private val focusScroller by lazy" in scaffoldSrc && "private val supportingScroller by lazy" in scaffoldSrc)
        val mainSrc = File("src/main/java/dev/deepal/toolbox/MainActivity.kt").readText()
        assertTrue("MainActivity 顶层横向 body 容器应关闭 baselineAligned 以消除多余基线测量", "isBaselineAligned = false" in mainSrc.substringAfter("val body = LinearLayout(uiContext)").substringBefore("val destinations"))
    }

    private class FakeSharedPreferences(private val data: MutableMap<String, Any?>) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = data
        override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
