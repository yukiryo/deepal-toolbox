package dev.deepal.toolbox

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewOutlineProvider
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationView
import dev.deepal.toolbox.background.BackgroundProtectionService
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.update.GitHubProxyManager
import dev.deepal.toolbox.update.UpdateCheckResult
import dev.deepal.toolbox.update.UpdateDialog
import dev.deepal.toolbox.update.UpdateManager
import dev.deepal.toolbox.update.UpdatePreferences
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dev.deepal.toolbox.tools.AdBInstallPage
import dev.deepal.toolbox.tools.AutoScalePage
import dev.deepal.toolbox.tools.BackgroundBootPage
import dev.deepal.toolbox.tools.ForceLandscapePage
import dev.deepal.toolbox.tools.HudLyricsPage
import dev.deepal.toolbox.tools.SplitApkPage
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.icon
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.showAnchorMenu
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.text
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

private data class ToolDefinition(
    val id: String,
    val title: String,
    val description: String,
    val icon: Int,
    val create: (MainActivity) -> ToolPage
)

private val TOOLS = listOf(
    ToolDefinition("split-apk", "修改APK", "为应用加入分屏兼容或应用内 DPI 工具", R.drawable.ic_split, ::SplitApkPage),
    ToolDefinition("auto-scale", "应用自动缩放", "为多个应用分别设置缩放比例，打开时自动生效", R.drawable.ic_text_size, ::AutoScalePage),
    ToolDefinition("force-landscape", "强制锁定横屏", "开启后持续保持横屏，可随时停止", R.drawable.ic_landscape, ::ForceLandscapePage),
    ToolDefinition("hud-lyrics", "HUD 歌词桥", "把正在播放的音乐同步歌词送到车机 HUD", R.drawable.ic_hud_lyrics, ::HudLyricsPage),
    ToolDefinition("adb-install", "安装 APK", "Shizuku 本机安装，或通过 ADB 安装到其他设备", R.drawable.ic_adb_install) { AdBInstallPage(it) },
    ToolDefinition("background-boot", "后台与开机", "保持后台，并在开机或快速唤醒后恢复已开启功能", R.drawable.ic_background, ::BackgroundBootPage)
)

class MainActivity : AppCompatActivity() {
    private lateinit var toolbar: MaterialToolbar
    private lateinit var content: FrameLayout
    private lateinit var navigation: NavigationView
    private lateinit var footerNavigation: NavigationView
    private lateinit var drawerPanel: LinearLayout
    private var drawer: DrawerLayout? = null
    private var permanentDrawer = false
    private var sidebarExpanded = true
    private var windowWidthDp = 0f
    private var windowHeightDp = 0f
    private var drawerWidthDp = 280
    private var toolPage: ToolPage? = null
    private var showingAbout = false
    private var toolTitle = ""
    private var currentToolId: String? = null
    private var requestedScale = 0
    private var scalePercent = 100
    private var exportDiagnosticsButton: MaterialButton? = null
    private var exportingDiagnostics = false
    private var pendingDiagnosticFile: File? = null
    private var pendingApkSelection: DocumentCallback? = null
    private var pendingApkSave: DocumentCallback? = null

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
                val saved = ToolboxDiagnostics.writeTo(this, uri)
                saved.fold(
                    onSuccess = {
                        ToolboxDiagnostics.event("diagnostics", "export", DiagnosticResult.SUCCESS, "诊断日志已保存")
                        Toast.makeText(this, "诊断日志已保存", Toast.LENGTH_SHORT).show()
                    },
                    onFailure = { error ->
                        ToolboxDiagnostics.eventChain("diagnostics", "export", "保存诊断日志失败", error)
                        showError("日志未能保存，请重新选择保存位置。")
                    }
                )
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ToolboxDiagnostics.initialize(applicationContext)
        ToolboxDiagnostics.event("app", "activity", DiagnosticResult.SUCCESS, "主界面创建：恢复旧版界面")
        MainActivity.ensureBackgroundProtection(this)
        requestedScale = getSharedPreferences("display", MODE_PRIVATE).getInt("scalePercent", 0)
        rebuildShell()
        if (UpdatePreferences.isCheckOnStartup(this)) {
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
        rebuildShell()
    }

    override fun onResume() {
        super.onResume()
        val now = System.currentTimeMillis()
        val last = UpdatePreferences.getLastCheckTime(this)
        if (UpdatePreferences.isCheckPeriodic(this) && (now - last >= 6 * 3600 * 1000L)) {
            UpdatePreferences.setLastCheckTime(this, now)
            lifecycleScope.launch {
                checkSilentUpdate()
            }
        }
    }

    private suspend fun checkSilentUpdate() {
        val result = UpdateManager.checkUpdate(this, forceManual = false)
        if (result is UpdateCheckResult.HasUpdate) {
            UpdateDialog.show(this, result.release)
        }
    }

    override fun onDestroy() {
        toolPage?.let { page -> if (page.isBusy) page.cancel() else page.dispose() }
        toolPage = null
        pendingApkSelection?.cancel("页面已关闭")
        pendingApkSave?.cancel("页面已关闭")
        pendingApkSelection = null
        pendingApkSave = null
        super.onDestroy()
    }

    private fun rebuildShell() {
        val reopenDrawer = drawer?.isDrawerVisible(GravityCompat.START) == true
        val configuration = resources.configuration
        val systemDensity = resources.displayMetrics.density
        val widthPixels = configuration.screenWidthDp * systemDensity
        val heightPixels = configuration.screenHeightDp * systemDensity
        val referenceDpi = if (configuration.densityDpi >= 960) {
            min(configuration.densityDpi, maxOf(160, (min(widthPixels, heightPixels) * 160f / 720f).roundToInt()))
        } else configuration.densityDpi
        val shortSide = min(widthPixels, heightPixels) * 160f / referenceDpi
        scalePercent = if (requestedScale == 0) {
            if (shortSide >= 600f) 150 else if (shortSide >= 480f) 125 else 100
        } else requestedScale
        val displayContext = android.view.ContextThemeWrapper(this, R.style.Theme_Deepal)
        displayContext.applyOverrideConfiguration(Configuration().apply { densityDpi = referenceDpi * scalePercent / 100 })
        uiContext = displayContext
        val uiDensity = uiContext.resources.displayMetrics.density
        windowWidthDp = widthPixels / uiDensity
        windowHeightDp = heightPixels / uiDensity
        permanentDrawer = windowWidthDp >= 900f
        drawerWidthDp = min(280, maxOf(160, windowWidthDp.roundToInt() - 56))
        updateWideLayout()
        drawer = null

        val root = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(uiContext.getColor(R.color.deepal_surface))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets?.getInsets(WindowInsetsCompat.Type.systemBars())
            if (bars == null) insets else {
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsetsCompat.CONSUMED
            }
        }
        toolbar = MaterialToolbar(uiContext).apply {
            title = "深蓝工具箱"
            minimumHeight = uiContext.dp(64f)
            setNavigationIcon(R.drawable.ic_menu)
            navigationIcon?.setTintList(android.content.res.ColorStateList.valueOf(uiContext.getColor(R.color.deepal_on_surface)))
            navigationContentDescription = "打开导航菜单"
            setNavigationOnClickListener { toggleNavigation() }
            menu.add(0, DISPLAY_MENU_ID, 0, "界面大小").apply {
                setIcon(R.drawable.ic_text_size)
                icon?.setTintList(android.content.res.ColorStateList.valueOf(uiContext.getColor(R.color.deepal_on_surface)))
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                contentDescription = "界面大小"
            }
            setOnMenuItemClickListener { item ->
                if (item.itemId == DISPLAY_MENU_ID) {
                    showDisplaySize()
                    true
                } else false
            }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        drawerPanel = createNavigationPanel()
        content = FrameLayout(uiContext)
        if (permanentDrawer) {
            val body = LinearLayout(uiContext).apply { orientation = LinearLayout.HORIZONTAL }
            drawerPanel.visibility = if (sidebarExpanded) View.VISIBLE else View.GONE
            body.addView(drawerPanel, LinearLayout.LayoutParams(uiContext.dp(drawerWidthDp.toFloat()), LinearLayout.LayoutParams.MATCH_PARENT))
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
            }
            root.addView(drawer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        updateSystemBars(window, root)

        toolPage?.let { page ->
            page.refreshLayout()
            renderTool()
        } ?: if (showingAbout) renderAbout() else renderHome()
        if (reopenDrawer) drawer?.openDrawer(GravityCompat.START, false)
    }

    private fun createNavigationPanel(): LinearLayout = LinearLayout(uiContext).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(uiContext.getColor(R.color.deepal_surface_container))
        navigation = NavigationView(uiContext).apply {
            itemMaxLines = 2
            setBackgroundColor(Color.TRANSPARENT)
            val header = uiContext.column(20)
            header.addView(uiContext.text("深蓝工具箱", TextStyles.TitleLarge))
            addHeaderView(header)
            menu.add(0, HOME_DESTINATION, 0, "工具箱").setIcon(R.drawable.ic_toolbox)
            TOOLS.forEachIndexed { index, tool ->
                menu.add(0, FIRST_TOOL_DESTINATION + index, index + 1, tool.title).setIcon(tool.icon)
            }
            menu.setGroupCheckable(0, true, false)
            setNavigationItemSelectedListener { item -> navigateTo(item.itemId); true }
        }
        addView(navigation, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        footerNavigation = NavigationView(uiContext).apply {
            itemMaxLines = 2
            setBackgroundColor(Color.TRANSPARENT)
            menu.add(0, ABOUT_DESTINATION, 0, "关于").setIcon(R.drawable.ic_info)
            menu.setGroupCheckable(0, true, false)
            setNavigationItemSelectedListener { item -> navigateTo(item.itemId); true }
        }
        addView(footerNavigation, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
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
        drawer?.let { panel ->
            if (panel.isDrawerVisible(GravityCompat.START)) closeNavigation() else panel.openDrawer(GravityCompat.START)
            return
        }
        sidebarExpanded = !sidebarExpanded
        drawerPanel.visibility = if (sidebarExpanded) View.VISIBLE else View.GONE
        toolbar.navigationContentDescription = if (sidebarExpanded) "收起导航菜单" else "展开导航菜单"
        updateWideLayout()
        toolPage?.let { it.refreshLayout(); renderTool() }
    }

    private fun closeNavigation() = drawer?.closeDrawer(GravityCompat.START)

    private fun updateWideLayout() {
        val contentWidth = windowWidthDp - if (permanentDrawer && sidebarExpanded) drawerWidthDp.toFloat() else 0f
        wideLayout = windowWidthDp > windowHeightDp && contentWidth >= 800f && windowHeightDp >= 360f
    }

    private fun showDisplaySize() {
        val values = intArrayOf(0, 100, 125, 150, 175, 200)
        val labels = listOf("自动（当前 ${scalePercent}%）", "100%", "125%", "150%", "175%", "200%")
        val anchorView = toolbar.findViewById<View>(DISPLAY_MENU_ID) ?: toolbar
        anchorView.showAnchorMenu(labels, values.indexOf(requestedScale)) { which ->
            requestedScale = values[which]
            getSharedPreferences("display", MODE_PRIVATE).edit().putInt("scalePercent", requestedScale).apply()
            logAction("display", "scale", "界面大小=$requestedScale；重建界面密度", DiagnosticResult.SUCCESS)
            rebuildShell()
        }
    }

    fun fitDialogWindow(dialog: AlertDialog) {
        val window = dialog.window ?: return
        val metrics = resources.displayMetrics
        val screenWidthDp = metrics.widthPixels / metrics.density
        val targetWidth = if (screenWidthDp > 560f) {
            dp(minOf(480f, screenWidthDp * 0.8f))
        } else {
            LinearLayout.LayoutParams.WRAP_CONTENT
        }
        window.setLayout(targetWidth, LinearLayout.LayoutParams.WRAP_CONTENT)
        updateSystemBars(window, window.decorView)
    }

    private fun updateSystemBars(window: Window, view: View) {
        val controller = WindowCompat.getInsetsController(window, view) ?: return
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (resources.configuration.densityDpi >= 960) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun canLeaveTool(): Boolean {
        if (toolPage?.isBusy != true) return true
        Toast.makeText(this, "请等待完成，或先取消当前操作", Toast.LENGTH_SHORT).show()
        return false
    }

    private fun showHome() {
        if (!canLeaveTool()) return
        toolPage?.dispose()
        toolPage = null
        currentToolId = null
        showingAbout = false
        logAction("navigation", "home", "返回工具箱首页", DiagnosticResult.SUCCESS)
        renderHome()
    }

    private fun renderHome() {
        toolbar.title = "深蓝工具箱"
        updateNavigationSelection()
        val column = uiContext.column()
        column.addView(uiContext.text("工具箱", TextStyles.HeadlineMedium))
        uiContext.addSpace(column, 8)
        column.addView(uiContext.text("为深蓝车机准备的实用工具。", TextStyles.BodyLarge))
        uiContext.addSpace(column, 24)
        TOOLS.forEach { tool ->
            val card = uiContext.card(createHomeToolRow(tool)).apply {
                isClickable = true
                isFocusable = true
                setOnClickListener { openTool(tool) }
            }
            column.addView(card, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            uiContext.addSpace(column, 12)
        }
        setPage(uiContext.scroll(column))
    }

    private fun createHomeToolRow(tool: ToolDefinition): LinearLayout = LinearLayout(uiContext).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(uiContext.dp(20f), uiContext.dp(24f), uiContext.dp(20f), uiContext.dp(24f))
        addView(
            uiContext.icon(tool.icon),
            LinearLayout.LayoutParams(uiContext.dp(36f), uiContext.dp(36f)).apply { marginEnd = uiContext.dp(20f) }
        )
        val labels = LinearLayout(uiContext).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(uiContext.text(tool.title, TextStyles.TitleLarge))
        uiContext.addSpace(labels, 8)
        labels.addView(uiContext.text(tool.description, TextStyles.BodyLarge))
        addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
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
        renderTool()
    }

    private fun renderTool() {
        toolbar.title = toolTitle
        updateNavigationSelection()
        setPage(toolPage?.view ?: return)
    }

    fun openInstallFromSplit(uri: Uri, name: String) {
        val next = AdBInstallPage(this, uri, name)
        toolPage?.dispose()
        toolPage = next
        currentToolId = "adb-install"
        showingAbout = false
        toolTitle = "安装 APK"
        updateNavigationSelection()
        logAction("navigation", "tool", "从修改APK跳转到安装页", DiagnosticResult.SUCCESS)
        setPage(next.view)
    }

    private fun showAbout() {
        if (!canLeaveTool()) return
        toolPage?.dispose()
        toolPage = null
        currentToolId = null
        showingAbout = true
        logAction("navigation", "about", "打开关于页", DiagnosticResult.SUCCESS)
        renderAbout()
    }

    private fun renderAbout() {
        toolbar.title = "关于"
        updateNavigationSelection()
        val column = uiContext.column()
        uiContext.addSpace(column, 24)
        column.addView(uiContext.text("深蓝工具箱", TextStyles.HeadlineLarge))
        uiContext.addSpace(column, 16)
        val versionName = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0).versionName
            }
        }.getOrNull() ?: BuildConfig.VERSION_NAME
        column.addView(uiContext.text("版本 $versionName", TextStyles.BodyLarge))
        uiContext.addSpace(column, 16)
        column.addView(uiContext.text("专为深蓝 L06 车机打造的原生实用工具箱，专注解决第三方应用适配与车载体验优化。", TextStyles.BodyLarge))
        uiContext.addSpace(column, 8)
        column.addView(uiContext.text("包含应用自动缩放、HUD 歌词桥、强制横屏、修改 APK 与安装管理等功能。", TextStyles.BodyLarge))
        uiContext.addSpace(column, 8)
        column.addView(uiContext.text("所有操作均在车机本地离线处理，无需注册账号，不收集个人隐私。", TextStyles.BodyLarge))
        uiContext.addSpace(column, 24)
        val updateCard = createUpdateCard(versionName)
        column.addView(updateCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        uiContext.addSpace(column, 24)
        val authorCard = uiContext.card(createAuthorRow()).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yukiryo"))) }
                    .onFailure { error -> ToolboxDiagnostics.eventChain("about", "link", "打开作者主页失败", error) }
            }
        }
        column.addView(authorCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        uiContext.addSpace(column, 24)
        val exportButton = uiContext.button("导出诊断日志") { exportDiagnostics() }
        exportDiagnosticsButton = exportButton
        column.addView(exportButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        uiContext.addSpace(column, 8)
        column.addView(uiContext.text("遇到功能异常时，可导出本地诊断日志以便排查问题。", TextStyles.BodyMedium))
        uiContext.addSpace(column, 24)
        column.addView(uiContext.text("注意事项", TextStyles.TitleLarge))
        uiContext.addSpace(column, 16)
        column.addView(uiContext.text("本工具仅供个人学习交流使用，未经作者许可，严禁二次分发、转载或发布修改版，严禁任何形式的商业倒卖与打包收费。", TextStyles.BodyLarge))
        uiContext.addSpace(column, 8)
        column.addView(uiContext.text("行车安全第一，所有应用调试与功能配置请在车辆静止并挂入 P 档时进行。", TextStyles.BodyLarge))
        uiContext.addSpace(column, 8)
        column.addView(uiContext.text("卸载工具箱会清除本机重签名身份。之后修改的包，覆盖更新已安装应用时需留意签名和数据。", TextStyles.BodyLarge))
        setPage(uiContext.scroll(column))
        updateDiagnosticButton()
    }

    private fun createAuthorRow(): LinearLayout = LinearLayout(uiContext).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(uiContext.dp(20f), uiContext.dp(20f), uiContext.dp(20f), uiContext.dp(20f))
        val avatar = ImageView(uiContext).apply {
            setImageResource(R.drawable.author_avatar)
            clipToOutline = true
            outlineProvider = OvalOutlineProvider
            setBackgroundColor(uiContext.getColor(R.color.deepal_primary))
        }
        addView(
            avatar,
            LinearLayout.LayoutParams(uiContext.dp(56f), uiContext.dp(56f)).apply {
                marginEnd = uiContext.dp(16f)
                gravity = Gravity.CENTER_VERTICAL
            }
        )
        val labels = LinearLayout(uiContext).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(uiContext.text("雪凌Yukiryo", TextStyles.TitleLarge))
        uiContext.addSpace(labels, 8)
        labels.addView(uiContext.text("mtf🏳️‍⚧️", TextStyles.BodyLarge))
        uiContext.addSpace(labels, 2)
        labels.addView(uiContext.text("Indie Developer", TextStyles.BodyLarge))
        uiContext.addSpace(labels, 8)
        labels.addView(uiContext.text("GitHub：github.com/yukiryo", TextStyles.BodyLarge))
        addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private object OvalOutlineProvider : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
    }

    private fun setPage(page: View) {
        content.removeAllViews()
        content.addView(page, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    fun showError(message: String) {
        ToolboxDiagnostics.event("app", "error_dialog", DiagnosticResult.FAILURE, message)
        val dialog = MaterialAlertDialogBuilder(uiContext)
            .setTitle("无法完成")
            .setMessage(DiagnosticRedactor.redact(message))
            .setPositiveButton("知道了", null)
            .show()
        fitDialogWindow(dialog)
    }

    fun chooseApk(onResult: (Uri?) -> Unit) {
        pendingApkSelection?.cancel("新的文件选择已开始")
        pendingApkSelection = DocumentCallback(onResult)
        logAction("file", "open", "打开 APK 选择器")
        openApk.launch(arrayOf("application/vnd.android.package-archive", "application/zip"))
    }

    fun saveApk(name: String, onResult: (Uri?) -> Unit) {
        pendingApkSave?.cancel("新的保存位置选择已开始")
        pendingApkSave = DocumentCallback(onResult)
        logAction("file", "save", "打开 APK 保存位置选择器")
        saveApk.launch(name)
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

    private fun updateDiagnosticButton() {
        exportDiagnosticsButton?.let { button ->
            button.isEnabled = !exportingDiagnostics
            button.text = if (exportingDiagnostics) "正在整理诊断日志…" else "导出诊断日志"
        }
    }

    private fun exportDiagnostics() {
        if (exportingDiagnostics) return
        exportingDiagnostics = true
        updateDiagnosticButton()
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
            exportingDiagnostics = false
            updateDiagnosticButton()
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

    private fun createUpdateCard(versionName: String): View {
        val cardContent = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            val pad = uiContext.dp(20f)
            setPadding(pad, pad, pad, pad)
        }

        cardContent.addView(uiContext.text("版本更新与 GitHub 仓库", TextStyles.TitleLarge))
        uiContext.addSpace(cardContent, 6)
        cardContent.addView(uiContext.text("支持从 GitHub Release 检测更新，并使用智能测速代理加速下载。", TextStyles.BodyMedium))
        uiContext.addSpace(cardContent, 16)

        val tokenInputLayout = TextInputLayout(uiContext).apply {
            hint = "GitHub Personal Access Token (PAT)"
            helperText = "用于访问私有仓库 Release，输入即生效"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(
                uiContext.dp(12f).toFloat(),
                uiContext.dp(12f).toFloat(),
                uiContext.dp(12f).toFloat(),
                uiContext.dp(12f).toFloat()
            )
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val tokenEditText = TextInputEditText(tokenInputLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(UpdatePreferences.getToken(this@MainActivity))
            setSingleLine(true)
            minimumHeight = uiContext.dp(52f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    UpdatePreferences.setToken(this@MainActivity, s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        tokenInputLayout.addView(
            tokenEditText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        cardContent.addView(
            tokenInputLayout,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        uiContext.addSpace(cardContent, 16)

        val proxyRow = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val proxyInfoCol = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
        }
        proxyInfoCol.addView(uiContext.text("下载加速节点", TextStyles.TitleMedium))
        uiContext.addSpace(proxyInfoCol, 2)
        val proxySummaryText = uiContext.text(GitHubProxyManager.getProxySummary(this), TextStyles.BodyMedium)
        proxyInfoCol.addView(proxySummaryText)
        proxyRow.addView(proxyInfoCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val speedTestButton = MaterialButton(uiContext, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "测速"
            minimumHeight = uiContext.dp(44f)
            setOnClickListener {
                isEnabled = false
                proxySummaryText.text = "正在并发测速中…"
                lifecycleScope.launch {
                    val results = GitHubProxyManager.testAllProxies(this@MainActivity, force = true)
                    proxySummaryText.text = GitHubProxyManager.getProxySummary(this@MainActivity)
                    isEnabled = true
                    val fastest = results.firstOrNull { it.isAvailable }
                    val msg = if (fastest != null) {
                        "测速完成，最优节点：${fastest.node.name} (${fastest.latencyMs}ms)"
                    } else {
                        "测速完成，所有节点均响应超时，已回退直连"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
        val switchProxyButton = MaterialButton(uiContext, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "切换代理"
            minimumHeight = uiContext.dp(44f)
            setOnClickListener {
                showProxySelectionMenu(this) {
                    proxySummaryText.text = GitHubProxyManager.getProxySummary(this@MainActivity)
                }
            }
        }
        proxyRow.addView(
            speedTestButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = uiContext.dp(8f)
            }
        )
        proxyRow.addView(
            switchProxyButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        cardContent.addView(
            proxyRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        uiContext.addSpace(cardContent, 16)

        val startupSwitch = MaterialSwitch(uiContext).apply {
            text = "打开页面时检查更新"
            isChecked = UpdatePreferences.isCheckOnStartup(this@MainActivity)
            setOnCheckedChangeListener { _, isChecked ->
                UpdatePreferences.setCheckOnStartup(this@MainActivity, isChecked)
            }
        }
        cardContent.addView(
            startupSwitch,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        uiContext.addSpace(cardContent, 8)

        val periodicSwitch = MaterialSwitch(uiContext).apply {
            text = "按时检查更新（超过 6 小时）"
            isChecked = UpdatePreferences.isCheckPeriodic(this@MainActivity)
            setOnCheckedChangeListener { _, isChecked ->
                UpdatePreferences.setCheckPeriodic(this@MainActivity, isChecked)
            }
        }
        cardContent.addView(
            periodicSwitch,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        uiContext.addSpace(cardContent, 20)

        val checkButton = MaterialButton(uiContext).apply {
            text = "检查更新"
            minimumHeight = uiContext.dp(54f)
            setOnClickListener {
                isEnabled = false
                text = "正在检查更新…"
                lifecycleScope.launch {
                    val result = UpdateManager.checkUpdate(this@MainActivity, forceManual = true)
                    isEnabled = true
                    text = "检查更新"
                    when (result) {
                        is UpdateCheckResult.HasUpdate -> {
                            UpdateDialog.show(this@MainActivity, result.release)
                        }
                        is UpdateCheckResult.NoUpdate -> {
                            Toast.makeText(this@MainActivity, "已是最新版本 (v$versionName)", Toast.LENGTH_SHORT).show()
                        }
                        is UpdateCheckResult.Error -> {
                            showError(result.message)
                        }
                    }
                }
            }
        }
        cardContent.addView(
            checkButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        return uiContext.card(cardContent).apply {
            radius = uiContext.dp(16f).toFloat()
            setCardBackgroundColor(uiContext.getColor(R.color.deepal_surface_container))
        }
    }

    private fun showProxySelectionMenu(anchor: View, onSelectionChanged: () -> Unit) {
        val items = mutableListOf<String>()
        items.add("自动测速选择 (推荐)")
        items.add("直连 (raw)")
        GitHubProxyManager.BUILTIN_PROXIES.forEach {
            items.add(it.name)
        }
        items.add("自定义代理")

        val currentMode = UpdatePreferences.getProxyMode(this)
        val currentSelectedId = UpdatePreferences.getSelectedProxyId(this)
        val selectedIndex = when (currentMode) {
            UpdatePreferences.PROXY_MODE_AUTO -> 0
            UpdatePreferences.PROXY_MODE_RAW -> 1
            UpdatePreferences.PROXY_MODE_SPECIFIC -> {
                val idx = GitHubProxyManager.BUILTIN_PROXIES.indexOfFirst { it.id == currentSelectedId }
                if (idx >= 0) idx + 2 else -1
            }
            UpdatePreferences.PROXY_MODE_CUSTOM -> items.size - 1
            else -> 0
        }

        anchor.showAnchorMenu(items, selectedIndex) { index ->
            when (index) {
                0 -> {
                    UpdatePreferences.setProxyMode(this, UpdatePreferences.PROXY_MODE_AUTO)
                    onSelectionChanged()
                }
                1 -> {
                    UpdatePreferences.setProxyMode(this, UpdatePreferences.PROXY_MODE_RAW)
                    onSelectionChanged()
                }
                in 2 until 2 + GitHubProxyManager.BUILTIN_PROXIES.size -> {
                    val proxy = GitHubProxyManager.BUILTIN_PROXIES[index - 2]
                    UpdatePreferences.setProxyMode(this, UpdatePreferences.PROXY_MODE_SPECIFIC)
                    UpdatePreferences.setSelectedProxyId(this, proxy.id)
                    onSelectionChanged()
                }
                items.size - 1 -> {
                    promptCustomProxyUrl(onSelectionChanged)
                }
            }
        }
    }

    private fun promptCustomProxyUrl(onSelectionChanged: () -> Unit) {
        val input = TextInputEditText(uiContext).apply {
            hint = "https://your-proxy.com/"
            setText(UpdatePreferences.getCustomProxyUrl(this@MainActivity))
            setSingleLine(true)
        }
        val box = TextInputLayout(uiContext).apply {
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val pad = uiContext.dp(16f)
            setPadding(pad, uiContext.dp(8f), pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(uiContext)
            .setTitle("设置自定义代理")
            .setMessage("请输入代理服务的前缀 URL，需以 http:// 或 https:// 开头：")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val url = input.text?.toString()?.trim().orEmpty()
                if (url.isNotBlank() && (url.startsWith("http://") || url.startsWith("https://"))) {
                    UpdatePreferences.setCustomProxyUrl(this, url)
                    UpdatePreferences.setProxyMode(this, UpdatePreferences.PROXY_MODE_CUSTOM)
                    onSelectionChanged()
                } else if (url.isBlank()) {
                    UpdatePreferences.setCustomProxyUrl(this, "")
                    UpdatePreferences.setProxyMode(this, UpdatePreferences.PROXY_MODE_AUTO)
                    onSelectionChanged()
                } else {
                    showError("代理地址格式不正确，需以 http:// 或 https:// 开头")
                }
            }
            .setNegativeButton("取消", null)
            .show()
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
            Toast.makeText(this, "诊断日志已复制", Toast.LENGTH_SHORT).show()
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("diagnostics", "copy", "复制诊断日志失败", error)
            showError("日志未能复制，请稍后重试。")
        }
    }

    fun requestBackgroundPermissions() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("background", "permission", "打开电池优化设置失败", error)
        }
    }

    fun openBackgroundNotificationSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("background", "notification_settings", "打开通知设置失败", error)
        }
    }

    fun openAppSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("background", "app_settings", "打开系统应用设置失败", error)
        }
    }

    companion object {
        fun ensureBackgroundProtection(activity: Activity) {
            runCatching { BackgroundProtectionService.start(activity) }
                .onFailure { error -> ToolboxDiagnostics.eventChain("background", "ensure", "启动后台保护失败", error) }
        }
    }
}
