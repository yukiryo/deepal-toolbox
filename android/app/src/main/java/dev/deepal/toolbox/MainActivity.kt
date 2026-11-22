package dev.deepal.toolbox

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import com.google.android.material.snackbar.Snackbar
import dev.deepal.toolbox.background.BackgroundProtectionService
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.landscape.ForceLandscapeService
import dev.deepal.toolbox.prefs.NightModePolicy
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.prefs.ToolboxSettingsSnapshot
import dev.deepal.toolbox.tools.AboutPage
import dev.deepal.toolbox.tools.AdbInstallPage
import dev.deepal.toolbox.tools.AutoScalePage
import dev.deepal.toolbox.tools.BackgroundBootPage
import dev.deepal.toolbox.tools.ForceLandscapePage
import dev.deepal.toolbox.tools.HudLyricsPage
import dev.deepal.toolbox.tools.SplitApkPage
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.DisplayScalePolicy
import dev.deepal.toolbox.ui.MotionPolicy
import dev.deepal.toolbox.ui.PageDirection
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.ToolboxMotion
import dev.deepal.toolbox.ui.addDivider
import dev.deepal.toolbox.ui.addPageHeader
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.attachPressFeedback
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.iconPlate
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.pulseSubtle
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.setTitleAnimated
import dev.deepal.toolbox.ui.staggerRevealPageContent
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.transitionPage
import dev.deepal.toolbox.update.UpdateCheckResult
import dev.deepal.toolbox.update.UpdateDialog
import dev.deepal.toolbox.update.UpdateManager
import dev.deepal.toolbox.update.UpdatePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

private const val HOME_DESTINATION = 100
private const val ABOUT_DESTINATION = 101
private const val FIRST_TOOL_DESTINATION = 1000
private const val DISPLAY_MENU_ID = 200
private const val NIGHT_MODE_MENU_ID = 201

private data class ToolDefinition(
    val id: String,
    val title: String,
    val description: String,
    val icon: Int,
    val create: (MainActivity) -> ToolPage
)

private val TOOLS = listOf(
    ToolDefinition("split-apk", "修改 APK", "为应用加入分屏兼容或应用内 DPI 工具", R.drawable.ic_split, ::SplitApkPage),
    ToolDefinition("auto-scale", "应用自动缩放", "按应用设置缩放比例，打开时自动生效", R.drawable.ic_text_size, ::AutoScalePage),
    ToolDefinition("force-landscape", "强制锁定横屏", "开启后持续保持横屏，可随时停止", R.drawable.ic_landscape, ::ForceLandscapePage),
    ToolDefinition("hud-lyrics", "HUD 歌词桥", "把正在播放的音乐同步歌词送到车机 HUD", R.drawable.ic_hud_lyrics, ::HudLyricsPage),
    ToolDefinition("adb-install", "安装 APK", "支持 Shizuku 本机安装或 ADB 远程安装", R.drawable.ic_adb_install) { AdbInstallPage(it) },
    ToolDefinition("background-boot", "后台与开机", "保持后台运行，开机或唤醒后自动恢复功能", R.drawable.ic_background, ::BackgroundBootPage)
)

class MainActivity : AppCompatActivity() {
    private lateinit var snackbarHost: CoordinatorLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var content: FrameLayout
    private lateinit var navigation: NavigationView
    private lateinit var footerNavigation: NavigationView
    private lateinit var drawerPanel: LinearLayout
    private var drawer: DrawerLayout? = null
    private var permanentDrawer = false
    private var sidebarExpanded = true
    private var sidebarAnimator: ValueAnimator? = null
    private var activeDestination: Int? = null
    private var skipInitialHomeResumeRefresh = false
    private var windowWidthDp = 0f
    private var windowHeightDp = 0f
    private var drawerWidthDp = 280
    private var toolPage: ToolPage? = null
    private var showingAbout = false
    private var toolTitle = ""
    private var currentToolId: String? = null
    private var requestedScale = 0
    private var scalePercent = 100
    private var requestedNightMode = NightModePolicy.MODE_SYSTEM
    private var lastDisplayDiagnosticKey: String? = null
    private var shellBuilt = false
    private var shellBuildGeneration = 0
    private var pendingNightModeCrossfade = false
    private var startupUpdateHandled = false
    private var onExportBusyChanged: ((Boolean) -> Unit)? = null
    private var pendingDiagnosticFile: File? = null
    private var pendingApkSelection: DocumentCallback? = null
    private var pendingApkSave: DocumentCallback? = null

    var isExportingDiagnostics: Boolean = false
        private set
    lateinit var uiContext: Context
        private set
    var wideLayout: Boolean = false
        private set

    private val openApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pendingApkSelection?.complete(uri)
        pendingApkSelection = null
    }
    private val saveApk = registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        pendingApkSave?.complete(uri)
        pendingApkSave = null
    }
    private val saveDiagnostics = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val file = pendingDiagnosticFile
        pendingDiagnosticFile = null
        val uri = result.data?.data
        when {
            file == null -> Unit
            uri == null -> ToolboxDiagnostics.event("diagnostics", "export", DiagnosticResult.FAILURE, "用户取消保存诊断日志")
            else -> {
                lifecycleScope.launch {
                    val saved = ToolboxDiagnostics.writeTo(this@MainActivity, uri, file)
                    saved.fold(
                        onSuccess = {
                            ToolboxDiagnostics.event("diagnostics", "export", DiagnosticResult.SUCCESS, "诊断日志已保存")
                            showMessage("诊断日志已保存")
                        },
                        onFailure = { error ->
                            ToolboxDiagnostics.eventChain("diagnostics", "export", "保存诊断日志失败", error)
                            showError("日志未能保存，请重新选择保存位置。")
                        }
                    )
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ToolboxDiagnostics.initialize(applicationContext)
        ToolboxDiagnostics.event("app", "activity", DiagnosticResult.SUCCESS, "主界面创建")
        MainActivity.ensureBackgroundProtection(this)
        requestedScale = ToolboxPreferences.getDisplayScalePercent(this)
        requestedNightMode = ToolboxPreferences.getNightMode(this)
        AppCompatDelegate.setDefaultNightMode(NightModePolicy.appCompatNightMode(requestedNightMode))
        skipInitialHomeResumeRefresh = true
        rebuildShell()
        if (UpdatePreferences.isCheckOnStartup(this)) {
            startupUpdateHandled = true
            lifecycleScope.launch {
                checkSilentUpdate()
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawer?.isDrawerVisible(GravityCompat.START) == true) {
                    drawer?.closeDrawer(GravityCompat.START)
                    return
                }
                if (toolPage != null || showingAbout) showHome()
                else if (ToolboxPreferences.background(this@MainActivity).getBoolean("enabled", false)) moveTaskToBack(true)
                else finish()
            }
        })
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!shellBuilt) return
        val crossfade = pendingNightModeCrossfade
        pendingNightModeCrossfade = false
        rebuildShell(crossfade = crossfade)
    }

    override fun onResume() {
        super.onResume()
        BackgroundProtectionService.reconcileTaskVisibility(this)
        if (ToolboxPreferences.hudLyrics(this).getBoolean("enabled", false)) {
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { HudGateway.ensure(applicationContext) }
            }
        }
        if (toolPage == null && !showingAbout) {
            if (skipInitialHomeResumeRefresh) {
                skipInitialHomeResumeRefresh = false
            } else {
                renderHome(animate = false)
            }
        } else {
            skipInitialHomeResumeRefresh = false
        }
        if (startupUpdateHandled) {
            startupUpdateHandled = false
            return
        }
        val now = System.currentTimeMillis()
        val last = UpdatePreferences.getLastCheckTime(this)
        if (UpdatePreferences.isCheckPeriodic(this) && UpdateManager.shouldCheckPeriodic(now, last)) {
            lifecycleScope.launch {
                checkSilentUpdate()
            }
        }
    }

    private suspend fun checkSilentUpdate() {
        val result = UpdateManager.checkUpdate(this, forceManual = false)
        if (result is UpdateCheckResult.HasUpdate) {
            UpdateDialog.show(this, result.release, uiContext)
        }
    }

    override fun onDestroy() {
        cancelSidebarAnimation()
        toolPage?.let { page -> if (page.isBusy) page.cancel() else page.dispose() }
        toolPage = null
        pendingApkSelection?.cancel("页面已关闭")
        pendingApkSave?.cancel("页面已关闭")
        pendingApkSelection = null
        pendingApkSave = null
        super.onDestroy()
    }

    private fun rebuildShell(crossfade: Boolean = false) {
        shellBuilt = true
        shellBuildGeneration++
        ToolboxMotion.logProfileOnce(this)
        cancelSidebarAnimation()
        val reopenDrawer = drawer?.isDrawerVisible(GravityCompat.START) == true
        val isInitialMount = activeDestination == null
        val configuration = resources.configuration
        val systemDensity = resources.displayMetrics.density
        val widthPixels = configuration.screenWidthDp * systemDensity
        val heightPixels = configuration.screenHeightDp * systemDensity
        val referenceDpi = DisplayScalePolicy.referenceDpi(configuration.densityDpi, widthPixels, heightPixels)
        val shortSide = min(widthPixels, heightPixels) * 160f / referenceDpi
        scalePercent = DisplayScalePolicy.effectiveScalePercent(requestedScale, shortSide)
        val uiDensityDpi = referenceDpi * scalePercent / 100
        val displayContext = android.view.ContextThemeWrapper(this, R.style.Theme_Deepal)
        // Preserve runtime AppCompat night mode when overriding density on a fresh wrapper.
        displayContext.applyOverrideConfiguration(
            Configuration().apply {
                densityDpi = uiDensityDpi
                uiMode = configuration.uiMode
            }
        )
        uiContext = displayContext
        val uiDensity = uiContext.resources.displayMetrics.density
        windowWidthDp = widthPixels / uiDensity
        windowHeightDp = heightPixels / uiDensity
        permanentDrawer = windowWidthDp >= 900f
        drawerWidthDp = min(280, maxOf(160, windowWidthDp.roundToInt() - 56))
        updateWideLayout()
        drawer = null

        val highDpiCar = DisplayScalePolicy.isHighDpiCar(configuration.densityDpi)
        val isNight = isUiCurrentlyNight()
        val displayKey = "${configuration.densityDpi}|$referenceDpi|$requestedScale|$scalePercent|$uiDensityDpi|${windowWidthDp.roundToInt()}x${windowHeightDp.roundToInt()}|$requestedNightMode|$isNight"
        if (displayKey != lastDisplayDiagnosticKey) {
            lastDisplayDiagnosticKey = displayKey
            ToolboxDiagnostics.event(
                "display",
                "shell",
                DiagnosticResult.SUCCESS,
                "系统=${configuration.densityDpi}dpi，基准=${referenceDpi}dpi，请求=${requestedScale}，生效=${scalePercent}%，实际=${uiDensityDpi}dpi，窗口=${windowWidthDp.roundToInt()}x${windowHeightDp.roundToInt()}dp，高DPI隐藏系统栏=$highDpiCar，主题=${NightModePolicy.label(requestedNightMode)}，夜间=$isNight"
            )
        }

        snackbarHost = CoordinatorLayout(uiContext).apply {
            setBackgroundColor(uiContext.getColor(R.color.deepal_surface))
        }
        ViewCompat.setOnApplyWindowInsetsListener(snackbarHost) { view, insets ->
            val bars = insets?.getInsets(WindowInsetsCompat.Type.systemBars())
            if (bars == null) insets else {
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsetsCompat.CONSUMED
            }
        }
        val root = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(uiContext.getColor(R.color.deepal_surface))
        }
        toolbar = MaterialToolbar(uiContext).apply {
            title = "深蓝工具箱"
            minimumHeight = uiContext.dp(64f)
            setPadding(uiContext.dp(8f), 0, uiContext.dp(12f), 0)
            setBackgroundColor(uiContext.colorOf(R.color.deepal_surface))
            setTitleTextColor(uiContext.colorOf(R.color.deepal_on_surface))
            setNavigationIcon(R.drawable.ic_menu)
            navigationIcon?.setTintList(android.content.res.ColorStateList.valueOf(uiContext.colorOf(R.color.deepal_on_surface)))
            navigationContentDescription = "打开导航菜单"
            setNavigationOnClickListener { toggleNavigation() }
            menu.add(0, NIGHT_MODE_MENU_ID, 0, nightModeAccessibilityLabel(requestedNightMode)).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
            updateNightModeMenuItem(this)
            menu.add(0, DISPLAY_MENU_ID, 1, "界面大小").apply {
                setIcon(R.drawable.ic_text_size)
                icon?.mutate()?.setTintList(ColorStateList.valueOf(uiContext.colorOf(R.color.deepal_on_surface)))
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                contentDescription = "界面大小"
            }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    NIGHT_MODE_MENU_ID -> {
                        toggleNightMode()
                        true
                    }
                    DISPLAY_MENU_ID -> {
                        toolbar.findViewById<View>(DISPLAY_MENU_ID)?.pulseSubtle(1.12f)
                        showDisplaySize()
                        true
                    }
                    else -> false
                }
            }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(
            View(uiContext).apply {
                setBackgroundColor(uiContext.colorOf(R.color.deepal_outline_variant))
                alpha = 0.35f
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, uiContext.dp(1f))
        )
        drawerPanel = createNavigationPanel()
        content = FrameLayout(uiContext)
        if (permanentDrawer) {
            val body = LinearLayout(uiContext).apply { orientation = LinearLayout.HORIZONTAL }
            val sidebarWidthPx = if (sidebarExpanded) uiContext.dp(drawerWidthDp.toFloat()) else 0
            drawerPanel.visibility = if (sidebarExpanded) View.VISIBLE else View.GONE
            drawerPanel.alpha = if (sidebarExpanded) 1f else 0f
            drawerPanel.translationX = 0f
            body.addView(drawerPanel, LinearLayout.LayoutParams(sidebarWidthPx, LinearLayout.LayoutParams.MATCH_PARENT))
            val sidebarDivider = View(uiContext).apply {
                setBackgroundColor(uiContext.colorOf(R.color.deepal_outline_variant))
                alpha = if (sidebarExpanded) 0.35f else 0f
                visibility = if (sidebarExpanded) View.VISIBLE else View.GONE
                tag = "sidebar_divider"
            }
            body.addView(sidebarDivider, LinearLayout.LayoutParams(uiContext.dp(1f), LinearLayout.LayoutParams.MATCH_PARENT))
            body.addView(content, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            root.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            toolbar.navigationContentDescription = if (sidebarExpanded) "收起导航菜单" else "展开导航菜单"
        } else {
            drawer = DrawerLayout(uiContext).apply {
                addView(content, DrawerLayout.LayoutParams(DrawerLayout.LayoutParams.MATCH_PARENT, DrawerLayout.LayoutParams.MATCH_PARENT))
                addView(
                    drawerPanel,
                    DrawerLayout.LayoutParams(uiContext.dp(drawerWidthDp.toFloat()), DrawerLayout.LayoutParams.MATCH_PARENT).apply {
                        gravity = GravityCompat.START
                    }
                )
                addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
                    override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                        content.translationX = MotionPolicy.drawerParallaxOffsetPx(
                            drawerWidthPx = drawerView.width.toFloat(),
                            slideOffset = slideOffset,
                            motionEnabled = ToolboxMotion.isMotionEnabled(uiContext)
                        )
                    }

                    override fun onDrawerClosed(drawerView: View) {
                        content.translationX = 0f
                    }
                })
            }
            root.addView(drawer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        snackbarHost.addView(
            root,
            CoordinatorLayout.LayoutParams(
                CoordinatorLayout.LayoutParams.MATCH_PARENT,
                CoordinatorLayout.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(snackbarHost)
        updateSystemBars(window, snackbarHost)
        if (crossfade && ToolboxMotion.isMotionEnabled(uiContext)) {
            snackbarHost.alpha = 0f
            snackbarHost.scaleX = 0.985f
            snackbarHost.scaleY = 0.985f
            snackbarHost.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(MotionPolicy.DURATION_SHORT_MS)
                .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
                .start()
        }

        toolPage?.let { page ->
            page.refreshLayout()
            renderTool(animate = false)
        } ?: renderHome(animate = isInitialMount && !crossfade)
        if (reopenDrawer) drawer?.openDrawer(GravityCompat.START, false)
    }

    private fun createNavigationPanel(): LinearLayout = LinearLayout(uiContext).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(uiContext.colorOf(R.color.deepal_surface_container_low))
        navigation = NavigationView(uiContext).apply {
            styleNavigationView(this)
            val header = LinearLayout(uiContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(uiContext.dp(24f), uiContext.dp(20f), uiContext.dp(24f), uiContext.dp(16f))
                val badge = uiContext.iconPlate(
                    iconRes = R.drawable.ic_toolbox,
                    boxSizeDp = 40f,
                    iconSizeDp = 22f,
                    cornerDp = 20f,
                    backgroundColor = R.color.deepal_primary,
                    iconTint = R.color.deepal_on_primary
                )
                addView(badge, LinearLayout.LayoutParams(uiContext.dp(40f), uiContext.dp(40f)).apply {
                    marginEnd = uiContext.dp(12f)
                })
                val textCol = LinearLayout(uiContext).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(uiContext.text("深蓝工具箱", TextStyles.TitleMedium, TextTone.PRIMARY))
                textCol.addView(uiContext.text("v${BuildConfig.VERSION_NAME}", TextStyles.BodySmall, TextTone.SECONDARY))
                addView(textCol)
            }
            addHeaderView(header)
            menu.add(0, HOME_DESTINATION, 0, "工具箱").setIcon(R.drawable.ic_toolbox)
            TOOLS.forEachIndexed { index, tool ->
                menu.add(0, FIRST_TOOL_DESTINATION + index, index + 1, tool.title).setIcon(tool.icon)
            }
            menu.setGroupCheckable(0, true, false)
            setNavigationItemSelectedListener { item -> navigateTo(item.itemId); true }
        }
        addView(navigation, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        uiContext.addDivider(this, verticalMarginDp = 4)
        footerNavigation = NavigationView(uiContext).apply {
            styleNavigationView(this)
            menu.add(0, ABOUT_DESTINATION, 0, "关于").setIcon(R.drawable.ic_info)
            menu.setGroupCheckable(0, true, false)
            setNavigationItemSelectedListener { item -> navigateTo(item.itemId); true }
        }
        addView(footerNavigation, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun styleNavigationView(nav: NavigationView) {
        val checkedStates = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        val itemColors = ColorStateList(
            checkedStates,
            intArrayOf(
                uiContext.colorOf(R.color.deepal_on_secondary_container),
                uiContext.colorOf(R.color.deepal_on_surface_variant)
            )
        )
        nav.itemMaxLines = 2
        nav.setBackgroundColor(Color.TRANSPARENT)
        nav.itemIconTintList = itemColors
        nav.itemTextColor = itemColors
    }

    private fun navigateTo(destination: Int) {
        if (destination == selectedDestination()) {
            closeNavigation()
            return
        }
        if (!canLeaveTool()) return
        when (destination) {
            HOME_DESTINATION -> showHome()
            ABOUT_DESTINATION -> showAbout()
            else -> {
                val index = destination - FIRST_TOOL_DESTINATION
                if (index in TOOLS.indices) openTool(TOOLS[index])
            }
        }
        closeNavigation()
    }

    private fun selectedDestination(): Int {
        if (showingAbout) return ABOUT_DESTINATION
        val index = TOOLS.indexOfFirst { it.id == currentToolId }
        return if (index >= 0) FIRST_TOOL_DESTINATION + index else HOME_DESTINATION
    }

    private fun updateNavigationSelection() {
        val selected = selectedDestination()
        for (index in 0 until navigation.menu.size()) {
            navigation.menu.getItem(index).isChecked = navigation.menu.getItem(index).itemId == selected
        }
        footerNavigation.menu.findItem(ABOUT_DESTINATION)?.isChecked = selected == ABOUT_DESTINATION
    }

    private fun toggleNavigation() {
        animateToolbarNavButton()
        drawer?.let { panel ->
            if (panel.isDrawerVisible(GravityCompat.START)) closeNavigation() else panel.openDrawer(GravityCompat.START)
            return
        }
        val expanding = !sidebarExpanded
        sidebarExpanded = !sidebarExpanded
        toolbar.navigationContentDescription = if (sidebarExpanded) "收起导航菜单" else "展开导航菜单"
        val previousWide = wideLayout
        updateWideLayout()
        val layoutModeChanged = previousWide != wideLayout
        val motionEnabled = ToolboxMotion.isMotionEnabled(uiContext)
        logAction(
            "navigation",
            "sidebar",
            "侧边导航栏${if (expanding) "展开" else "收起"}；动画=$motionEnabled，宽屏切换=$layoutModeChanged",
            DiagnosticResult.SUCCESS
        )

        val sidebarDivider = (drawerPanel.parent as? LinearLayout)?.findViewWithTag<View>("sidebar_divider")
        val fullWidthPx = uiContext.dp(drawerWidthDp.toFloat())
        val slidePx = uiContext.dp(20f).toFloat()
        cancelSidebarAnimation()

        fun applyLayoutModeChangeIfNeeded() {
            if (!layoutModeChanged) return
            toolPage?.let { page ->
                page.refreshLayout()
                renderTool(animate = false)
            } ?: renderHome(animate = false)
        }

        if (!motionEnabled) {
            drawerPanel.layoutParams = (drawerPanel.layoutParams as LinearLayout.LayoutParams).apply {
                width = if (expanding) fullWidthPx else 0
            }
            drawerPanel.alpha = if (expanding) 1f else 0f
            drawerPanel.translationX = 0f
            drawerPanel.visibility = if (expanding) View.VISIBLE else View.GONE
            sidebarDivider?.alpha = if (expanding) 0.35f else 0f
            sidebarDivider?.visibility = if (expanding) View.VISIBLE else View.GONE
            drawerPanel.requestLayout()
            applyLayoutModeChangeIfNeeded()
            return
        }

        val currentWidth = if (drawerPanel.visibility == View.VISIBLE) {
            drawerPanel.layoutParams.width.takeIf { it > 0 } ?: drawerPanel.width
        } else 0
        val targetWidth = if (expanding) fullWidthPx else 0
        val startAlpha = if (drawerPanel.visibility == View.VISIBLE) drawerPanel.alpha else 0f
        val endAlpha = if (expanding) 1f else 0f
        val startTranslation = if (expanding && drawerPanel.visibility != View.VISIBLE) -slidePx else drawerPanel.translationX
        val endTranslation = if (expanding) 0f else -slidePx

        if (expanding) {
            drawerPanel.visibility = View.VISIBLE
            sidebarDivider?.visibility = View.VISIBLE
        }
        val params = drawerPanel.layoutParams as LinearLayout.LayoutParams
        var cancelled = false
        sidebarAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MotionPolicy.DURATION_SIDEBAR_MS
            interpolator = if (expanding) ToolboxMotion.EMPHASIZED_DECELERATE else ToolboxMotion.EMPHASIZED_ACCELERATE
            addUpdateListener { anim ->
                val fraction = anim.animatedValue as Float
                params.width = (currentWidth + (targetWidth - currentWidth) * fraction).roundToInt().coerceAtLeast(0)
                drawerPanel.layoutParams = params
                drawerPanel.alpha = startAlpha + (endAlpha - startAlpha) * fraction
                drawerPanel.translationX = startTranslation + (endTranslation - startTranslation) * fraction
                sidebarDivider?.alpha = 0.35f * drawerPanel.alpha
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled || sidebarAnimator !== animation) return
                    sidebarAnimator = null
                    if (!expanding) {
                        drawerPanel.visibility = View.GONE
                        drawerPanel.translationX = 0f
                        sidebarDivider?.visibility = View.GONE
                    } else {
                        params.width = fullWidthPx
                        drawerPanel.layoutParams = params
                        drawerPanel.alpha = 1f
                        drawerPanel.translationX = 0f
                        sidebarDivider?.alpha = 0.35f
                    }
                    applyLayoutModeChangeIfNeeded()
                }
            })
            start()
        }
    }

    private fun cancelSidebarAnimation() {
        val running = sidebarAnimator
        sidebarAnimator = null
        running?.cancel()
    }

    private fun animateToolbarNavButton() {
        for (index in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(index)
            if (child is android.widget.ImageButton) {
                child.pulseSubtle(1.12f)
                return
            }
        }
    }

    private fun closeNavigation() = drawer?.closeDrawer(GravityCompat.START)

    private fun updateWideLayout() {
        val contentWidth = windowWidthDp - if (permanentDrawer && sidebarExpanded) drawerWidthDp.toFloat() else 0f
        wideLayout = windowWidthDp > windowHeightDp && contentWidth >= 800f && windowHeightDp >= 360f
    }

    private fun showDisplaySize() {
        val columns = DisplayScalePolicy.scaleDialogColumns(windowWidthDp)
        logAction("display", "dialog", "打开界面大小调节；请求=$requestedScale，生效=${scalePercent}%，列数=$columns")
        val options = listOf(
            0 to "自动（当前 ${scalePercent}%）",
            100 to "100%",
            125 to "125%",
            150 to "150%",
            175 to "175%",
            200 to "200%"
        )
        var dialogRef: AlertDialog? = null
        val container = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(uiContext.dp(24f), uiContext.dp(8f), uiContext.dp(24f), uiContext.dp(4f))
        }
        options.chunked(columns).forEachIndexed { rowIndex, rowItems ->
            val row = LinearLayout(uiContext).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            rowItems.forEachIndexed { colIndex, (value, label) ->
                val selected = value == requestedScale
                val tileContent = LinearLayout(uiContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = uiContext.dp(48f)
                    setPadding(uiContext.dp(14f), uiContext.dp(10f), uiContext.dp(14f), uiContext.dp(10f))
                    val titleView = uiContext.text(
                        label,
                        TextStyles.BodyLarge,
                        if (selected) TextTone.PRIMARY else TextTone.PRIMARY
                    ).apply {
                        setTextColor(
                            uiContext.colorOf(
                                if (selected) R.color.deepal_on_secondary_container else R.color.deepal_on_surface
                            )
                        )
                        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        maxLines = 1
                    }
                    addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    if (selected) {
                        val checkIcon = ImageView(uiContext).apply {
                            setImageResource(R.drawable.ic_check)
                            imageTintList = ContextCompat.getColorStateList(uiContext, R.color.deepal_on_secondary_container)
                        }
                        addView(
                            checkIcon,
                            LinearLayout.LayoutParams(uiContext.dp(18f), uiContext.dp(18f)).apply {
                                marginStart = uiContext.dp(8f)
                            }
                        )
                    }
                }
                val tile = MaterialCardView(uiContext).apply {
                    cardElevation = 0f
                    maxCardElevation = 0f
                    radius = uiContext.dp(14f).toFloat()
                    rippleColor = ColorStateList.valueOf(uiContext.colorOf(R.color.deepal_primary)).withAlpha(28)
                    if (selected) {
                        strokeWidth = 0
                        setCardBackgroundColor(uiContext.colorOf(R.color.deepal_secondary_container))
                    } else {
                        strokeWidth = uiContext.dp(1f)
                        strokeColor = uiContext.colorOf(R.color.deepal_outline_variant)
                        setCardBackgroundColor(uiContext.colorOf(R.color.deepal_surface_container_lowest))
                    }
                    isClickable = true
                    isFocusable = true
                    contentDescription = if (selected) "$label，已选中" else label
                    attachPressFeedback(0.965f)
                    addView(
                        tileContent,
                        FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)
                    )
                    setOnClickListener {
                        dialogRef?.dismiss()
                        if (value != requestedScale) {
                            requestedScale = value
                            ToolboxPreferences.setDisplayScalePercent(this@MainActivity, requestedScale)
                            logAction("display", "scale", "界面大小=$requestedScale；重建界面密度", DiagnosticResult.SUCCESS)
                            rebuildShell(crossfade = true)
                        }
                    }
                }
                val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (colIndex < columns - 1) marginEnd = uiContext.dp(10f)
                }
                row.addView(tile, params)
            }
            if (rowItems.size < columns) {
                row.addView(View(uiContext), LinearLayout.LayoutParams(0, 1, (columns - rowItems.size).toFloat()))
            }
            container.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    if (rowIndex > 0) topMargin = uiContext.dp(10f)
                }
            )
        }
        val scroll = android.widget.ScrollView(uiContext).apply {
            addView(container, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(uiContext)
            .setTitle("界面大小")
            .setView(scroll)
            .setNegativeButton("取消", null)
            .create()
        dialogRef = dialog
        dialog.show()
        fitDialogWindow(dialog)
    }

    fun fitDialogWindow(dialog: AlertDialog, maxWidthDp: Float = 520f) {
        val window = dialog.window ?: return
        val metrics = uiContext.resources.displayMetrics
        val screenWidthDp = metrics.widthPixels / metrics.density
        val targetWidthDp = DisplayScalePolicy.dialogTargetWidthDp(screenWidthDp, maxWidthDp)
        val targetWidth = if (targetWidthDp != null) {
            uiContext.dp(targetWidthDp)
        } else {
            LinearLayout.LayoutParams.WRAP_CONTENT
        }
        window.setLayout(targetWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
        updateSystemBars(window, window.decorView)
    }

    private fun isSystemCurrentlyNight(): Boolean =
        (applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun isUiCurrentlyNight(): Boolean =
        (uiContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun nightModeIconRes(mode: Int): Int = when (NightModePolicy.normalize(mode)) {
        NightModePolicy.MODE_LIGHT -> R.drawable.ic_theme_light
        NightModePolicy.MODE_DARK -> R.drawable.ic_theme_dark
        else -> R.drawable.ic_theme_auto
    }

    private fun nightModeAccessibilityLabel(mode: Int): String =
        "主题模式：${NightModePolicy.label(mode)}"

    private fun updateNightModeMenuItem(targetToolbar: MaterialToolbar = toolbar) {
        val item = targetToolbar.menu.findItem(NIGHT_MODE_MENU_ID) ?: return
        val label = nightModeAccessibilityLabel(requestedNightMode)
        item.title = label
        val iconDrawable = ContextCompat.getDrawable(uiContext, nightModeIconRes(requestedNightMode))?.mutate()
        iconDrawable?.setTintList(ColorStateList.valueOf(uiContext.colorOf(R.color.deepal_on_surface)))
        item.icon = iconDrawable
        item.contentDescription = label
    }

    private fun toggleNightMode() {
        val prev = requestedNightMode
        val nextMode = NightModePolicy.nextMode(prev, isSystemCurrentlyNight())
        requestedNightMode = nextMode
        ToolboxPreferences.setNightMode(this, nextMode)
        logAction(
            "display",
            "night_mode",
            "切换夜间模式：${NightModePolicy.label(prev)} -> ${NightModePolicy.label(nextMode)}",
            DiagnosticResult.SUCCESS
        )
        val generationBefore = shellBuildGeneration
        pendingNightModeCrossfade = true
        AppCompatDelegate.setDefaultNightMode(NightModePolicy.appCompatNightMode(nextMode))
        pendingNightModeCrossfade = false
        if (shellBuildGeneration == generationBefore) {
            updateNightModeMenuItem()
            toolbar.findViewById<View>(NIGHT_MODE_MENU_ID)?.pulseSubtle(1.12f)
        }
        showMessage("已切换为${NightModePolicy.label(nextMode)}")
    }

    private fun updateSystemBars(window: Window, view: View) {
        val isNight = isUiCurrentlyNight()
        window.statusBarColor = uiContext.colorOf(R.color.deepal_surface)
        window.navigationBarColor = uiContext.colorOf(R.color.deepal_surface)
        val controller = WindowCompat.getInsetsController(window, view) ?: return
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = !isNight
        controller.isAppearanceLightNavigationBars = !isNight
        if (DisplayScalePolicy.isHighDpiCar(resources.configuration.densityDpi)) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun canLeaveTool(): Boolean {
        if (toolPage?.isBusy != true) return true
        showMessage("请等待当前操作完成，或先取消操作")
        return false
    }

    private fun showHome() {
        if (!canLeaveTool()) return
        toolPage?.dispose()
        toolPage = null
        currentToolId = null
        showingAbout = false
        logAction("navigation", "home", "返回工具箱首页", DiagnosticResult.SUCCESS)
        renderHome(animate = true)
    }

    private fun renderHome(animate: Boolean = true) {
        if (animate) toolbar.setTitleAnimated("深蓝工具箱") else toolbar.title = "深蓝工具箱"
        updateNavigationSelection()
        val column = uiContext.column().apply {
            setPadding(uiContext.dp(24f), uiContext.dp(18f), uiContext.dp(24f), uiContext.dp(20f))
        }
        uiContext.addPageHeader(column, "工具箱", "为深蓝 L06 车机打造的实用工具集。")
        val snapshot = ToolboxPreferences.readSnapshot(this)
        if (wideLayout) {
            TOOLS.chunked(2).forEachIndexed { rowIndex, pair ->
                val row = LinearLayout(uiContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                pair.forEachIndexed { colIndex, tool ->
                    val card = createHomeToolCard(tool, snapshot)
                    val params = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (colIndex == 0) marginEnd = uiContext.dp(14f)
                    }
                    row.addView(card, params)
                }
                if (pair.size == 1) {
                    row.addView(View(uiContext), LinearLayout.LayoutParams(0, 1, 1f))
                }
                column.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                if (rowIndex < (TOOLS.size - 1) / 2) uiContext.addSpace(column, 12)
            }
        } else {
            TOOLS.forEachIndexed { index, tool ->
                val card = createHomeToolCard(tool, snapshot)
                column.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
                if (index < TOOLS.lastIndex) uiContext.addSpace(column, 12)
            }
        }
        setPage(uiContext.scroll(column), HOME_DESTINATION, animate)
    }

    private fun createHomeToolCard(tool: ToolDefinition, snapshot: ToolboxSettingsSnapshot): View {
        val badgeSpec = resolveToolStatus(tool.id, snapshot)
        val row = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(uiContext.dp(20f), uiContext.dp(16f), uiContext.dp(20f), uiContext.dp(16f))
            val plateBg = if (badgeSpec != null) R.color.deepal_primary else R.color.deepal_primary_container
            val plateFg = if (badgeSpec != null) R.color.deepal_on_primary else R.color.deepal_on_primary_container
            addView(
                uiContext.iconPlate(tool.icon, boxSizeDp = 48f, iconSizeDp = 24f, cornerDp = 16f, backgroundColor = plateBg, iconTint = plateFg),
                LinearLayout.LayoutParams(uiContext.dp(48f), uiContext.dp(48f)).apply { marginEnd = uiContext.dp(16f) }
            )
            val labels = LinearLayout(uiContext).apply { orientation = LinearLayout.VERTICAL }
            val titleRow = LinearLayout(uiContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(
                uiContext.text(tool.title, TextStyles.TitleMedium, TextTone.PRIMARY),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            if (badgeSpec != null) {
                titleRow.addView(
                    uiContext.statusBadge(badgeSpec.first, badgeSpec.second),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = uiContext.dp(8f)
                    }
                )
            }
            labels.addView(titleRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            uiContext.addSpace(labels, 4)
            labels.addView(uiContext.text(tool.description, TextStyles.BodyMedium, TextTone.SECONDARY))
            addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        return uiContext.card(row, CardStyle.FILLED).apply {
            isClickable = true
            isFocusable = true
            contentDescription = "${tool.title}，${tool.description}"
            attachPressFeedback(0.975f)
            setOnClickListener { openTool(tool) }
        }
    }

    private fun resolveToolStatus(toolId: String, snapshot: ToolboxSettingsSnapshot): Pair<String, BadgeTone>? =
        when (toolId) {
            "auto-scale" -> when {
                snapshot.autoScaleEnabled -> "已启用 · ${snapshot.autoScaleRules.size}应用" to BadgeTone.SUCCESS
                snapshot.bootAutoScaleDesired -> "待恢复" to BadgeTone.WARNING
                else -> null
            }
            "force-landscape" -> when {
                ForceLandscapeService.running -> "运行中" to BadgeTone.SUCCESS
                snapshot.landscapeEnabled -> "已开启" to BadgeTone.ACTIVE
                else -> null
            }
            "hud-lyrics" -> if (snapshot.hudLyricsEnabled) "已开启" to BadgeTone.SUCCESS else null
            "background-boot" -> when {
                BackgroundProtectionService.isRunning || snapshot.backgroundEnabled -> "保护中" to BadgeTone.SUCCESS
                snapshot.bootStartEnabled -> "开机自启" to BadgeTone.ACTIVE
                else -> null
            }
            else -> null
        }

    private fun openTool(tool: ToolDefinition) {
        if (currentToolId == tool.id) {
            closeNavigation()
            return
        }
        if (!canLeaveTool()) return
        val next = try {
            tool.create(this)
        } catch (error: Throwable) {
            ToolboxDiagnostics.eventChain("navigation", "tool", "创建工具页面失败：${tool.title}", error)
            showError("工具页面未能打开，请重试。")
            return
        }
        toolPage?.dispose()
        toolPage = next
        currentToolId = tool.id
        showingAbout = false
        toolTitle = tool.title
        logAction("navigation", "tool", "打开工具：${tool.title}", DiagnosticResult.SUCCESS)
        renderTool(animate = true)
    }

    private fun renderTool(animate: Boolean = true) {
        if (animate) toolbar.setTitleAnimated(toolTitle) else toolbar.title = toolTitle
        updateNavigationSelection()
        setPage(toolPage?.view ?: return, selectedDestination(), animate)
    }

    fun openInstallFromSplit(uri: Uri, name: String) {
        val next = AdbInstallPage(this, uri, name)
        toolPage?.dispose()
        toolPage = next
        currentToolId = "adb-install"
        showingAbout = false
        toolTitle = "安装 APK"
        logAction("navigation", "tool", "从修改APK跳转到安装页", DiagnosticResult.SUCCESS)
        renderTool(animate = true)
    }

    fun openInstallFromUpdate(apkFile: File, versionName: String): Result<Unit> = runCatching {
        if (!apkFile.isFile || apkFile.length() == 0L) {
            throw IllegalStateException("更新安装包不存在或为空")
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
        val next = AdbInstallPage(
            activity = this,
            initialApk = uri,
            initialName = apkFile.name,
            initialSourceLabel = "来自应用更新（v$versionName）"
        )
        toolPage?.dispose()
        toolPage = next
        currentToolId = "adb-install"
        showingAbout = false
        toolTitle = "安装 APK"
        logAction("update", "open_builtin_page", "从更新弹窗载入内置安装页；目标=v$versionName", DiagnosticResult.SUCCESS)
        renderTool(animate = true)
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain("update", "open_builtin_page", "从更新弹窗打开内置安装页失败", error)
    }

    private fun showAbout() {
        if (!canLeaveTool()) return
        val next = AboutPage(this)
        toolPage?.dispose()
        toolPage = next
        currentToolId = null
        showingAbout = true
        toolTitle = "关于"
        logAction("navigation", "about", "打开关于页", DiagnosticResult.SUCCESS)
        renderTool(animate = true)
    }

    private fun setPage(page: View, destination: Int, animate: Boolean = true) {
        val direction = MotionPolicy.resolvePageDirection(activeDestination, destination, HOME_DESTINATION)
        activeDestination = destination
        content.transitionPage(page, direction, animate)
        if (animate) {
            val startDelay = if (direction == PageDirection.NONE) 16L else 28L
            val liftDp = if (destination == HOME_DESTINATION) 10f else 8f
            page.staggerRevealPageContent(startDelayMs = startDelay, liftDp = liftDp)
        }
    }

    fun showError(message: String) {
        if (isFinishing || isDestroyed) return
        ToolboxDiagnostics.event("app", "error_dialog", DiagnosticResult.FAILURE, message)
        val dialog = MaterialAlertDialogBuilder(uiContext)
            .setTitle("无法完成")
            .setMessage(DiagnosticRedactor.redact(message))
            .setPositiveButton("知道了", null)
            .show()
        fitDialogWindow(dialog)
    }

    fun showMessage(message: String) {
        if (isFinishing || isDestroyed) return
        if (::snackbarHost.isInitialized) {
            Snackbar.make(uiContext, snackbarHost, message, Snackbar.LENGTH_SHORT)
                .setAnimationMode(Snackbar.ANIMATION_MODE_SLIDE)
                .show()
        } else {
            ToolboxDiagnostics.event("display", "message_fallback", DiagnosticResult.FAILURE, "壳层未就绪，回退系统提示")
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    fun chooseApk(onResult: (Uri?) -> Unit) {
        pendingApkSelection?.cancel("新的文件选择已开始")
        pendingApkSelection = DocumentCallback(onResult)
        logAction("file", "open", "打开 APK 选择器")
        runCatching {
            openApk.launch(arrayOf("application/vnd.android.package-archive", "application/zip"))
        }.onFailure { error ->
            pendingApkSelection?.cancel("文件选择器不可用")
            pendingApkSelection = null
            ToolboxDiagnostics.eventChain("file", "open", "打开 APK 选择器失败", error)
            showError("此设备没有可用的文件选择器，请先安装或启用系统文件管理。")
        }
    }

    fun saveApk(name: String, onResult: (Uri?) -> Unit) {
        pendingApkSave?.cancel("新的保存位置选择已开始")
        pendingApkSave = DocumentCallback(onResult)
        logAction("file", "save", "打开 APK 保存位置选择器")
        runCatching {
            saveApk.launch(name)
        }.onFailure { error ->
            pendingApkSave?.cancel("文件保存器不可用")
            pendingApkSave = null
            ToolboxDiagnostics.eventChain("file", "save", "打开 APK 保存选择器失败", error)
            showError("此设备没有可用的文件保存器，无法选择保存位置。")
        }
    }

    private class DocumentCallback(private val onResult: (Uri?) -> Unit) {
        private var active = true
        fun complete(uri: Uri?) {
            if (active) onResult(uri)
            active = false
        }
        fun cancel(reason: String) {
            if (active) {
                logAction("file", "cancel", reason, DiagnosticResult.FAILURE)
                onResult(null)
            }
            active = false
        }
    }

    fun exportDiagnostics(onBusyChanged: (Boolean) -> Unit = {}) {
        if (isExportingDiagnostics) return
        isExportingDiagnostics = true
        onExportBusyChanged = onBusyChanged
        onBusyChanged(true)
        logAction("diagnostics", "export", "用户请求导出诊断日志")
        lifecycleScope.launch {
            val exported = ToolboxDiagnostics.export(this@MainActivity)
            exported.fold(
                onSuccess = { file ->
                    val fileName = "深蓝工具箱-诊断-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))}.txt"
                    val intent = ToolboxDiagnostics.createDocumentIntent().apply { putExtra(Intent.EXTRA_TITLE, fileName) }
                    runCatching {
                        pendingDiagnosticFile = file
                        saveDiagnostics.launch(intent)
                    }.onFailure { error ->
                        ToolboxDiagnostics.eventChain("diagnostics", "export", "文件保存器不可用", error)
                        showDiagnosticCopyFallback(file)
                    }
                },
                onFailure = { error ->
                    ToolboxDiagnostics.eventChain("diagnostics", "export", "生成诊断日志失败", error)
                    showError("诊断日志未能生成，请重试。")
                }
            )
            isExportingDiagnostics = false
            onExportBusyChanged?.invoke(false)
        }
    }

    private fun showDiagnosticCopyFallback(file: File) {
        val dialog = MaterialAlertDialogBuilder(uiContext)
            .setTitle("复制诊断日志")
            .setMessage("此设备没有可用的文件保存器。可以复制日志，再粘贴发送；较长日志会截断。")
            .setPositiveButton("复制日志") { _, _ -> copyDiagnosticLog(file) }
            .setNegativeButton("取消", null)
            .show()
        fitDialogWindow(dialog)
    }

    private fun copyDiagnosticLog(file: File) {
        runCatching {
            val text = file.readText(Charsets.UTF_8).take(65536)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(
                android.content.ClipData.newPlainText(
                    "深蓝工具箱诊断日志",
                    if (text.length == 65536) "$text\n[日志已截断]" else text
                )
            )
            ToolboxDiagnostics.event("diagnostics", "copy", DiagnosticResult.SUCCESS, "诊断日志已复制到剪贴板")
            showMessage("诊断日志已复制")
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("diagnostics", "copy", "复制诊断日志失败", error)
            showError("日志未能复制，请稍后重试。")
        }
    }

    fun requestBackgroundPermissions() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.recoverCatching {
            startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("background", "permission", "打开电池优化设置失败", error)
            openAppSettings()
        }
    }

    fun openBackgroundNotificationSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("background", "notification_settings", "打开通知设置失败", error)
            openAppSettings()
        }
    }

    fun openAppSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("background", "app_settings", "打开系统应用设置失败", error)
            showError("此设备没有可用的应用设置入口，请从系统设置中找到深蓝工具箱。")
        }
    }

    companion object {
        fun ensureBackgroundProtection(activity: Activity) {
            runCatching { BackgroundProtectionService.ensureStarted(activity) }
                .onFailure { error -> ToolboxDiagnostics.eventChain("background", "ensure", "检查后台保护失败", error) }
        }
    }
}
