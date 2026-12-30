package dev.deepal.toolbox

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewAnimationUtils
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.doOnNextLayout
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import dev.deepal.toolbox.ambient.AmbientRhythmSettings
import dev.deepal.toolbox.adb.DeviceRole
import dev.deepal.toolbox.adb.DeviceRoleDetector
import dev.deepal.toolbox.adb.QuickCarInstallDiagnostics
import dev.deepal.toolbox.adb.QuickInstallSource
import dev.deepal.toolbox.background.BackgroundProtectionService
import dev.deepal.toolbox.companion.CarPreviewScreen
import dev.deepal.toolbox.companion.CompanionPreviewPolicy
import dev.deepal.toolbox.companion.CompanionScreen
import dev.deepal.toolbox.companion.CompanionUiPolicy
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.hud.HudGateway
import dev.deepal.toolbox.installer.ApkFileNamingPolicy
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.installer.ApkValidationResult
import dev.deepal.toolbox.island.SceneIslandSettings
import dev.deepal.toolbox.prefs.NightModePolicy
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.tools.AboutPage
import dev.deepal.toolbox.tools.AdbInstallPage
import dev.deepal.toolbox.tools.AutoScalePage
import dev.deepal.toolbox.tools.BackgroundBootPage
import dev.deepal.toolbox.tools.ForceLandscapePage
import dev.deepal.toolbox.tools.HudLyricsPage
import dev.deepal.toolbox.tools.SplitApkPage
import dev.deepal.toolbox.ui.*
import dev.deepal.toolbox.ui.layout.PanePolicy
import dev.deepal.toolbox.update.UpdateCheckResult
import dev.deepal.toolbox.update.UpdateDialog
import dev.deepal.toolbox.update.UpdateManager
import dev.deepal.toolbox.update.UpdatePreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
internal const val UPDATE_INSTALL_HANDOFF_GUIDANCE = "请使用系统安装界面安装更新；如仍失败，请前往 GitHub 下载安装包手动安装。"

private enum class MainPageRenderBlockReason {
    COMPANION_MODE,
    TOOLBAR_UNINITIALIZED,
    CONTENT_UNINITIALIZED,
    TOOL_PAGE_UNAVAILABLE
}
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
    ToolDefinition("force-landscape", "强制锁定横屏", "通过本机 ADB 为指定应用启用系统级横屏兼容，零后台常驻", R.drawable.ic_landscape, ::ForceLandscapePage),
    ToolDefinition("hud-lyrics", "媒体增强", "同步歌词到 HUD、主页媒体卡片、桌面灵动岛与氛围灯音乐律动", R.drawable.ic_hud_lyrics, ::HudLyricsPage),
    ToolDefinition("adb-install", "安装 APK", "支持本机 ADB、系统安装界面与无线 ADB 远程安装", R.drawable.ic_adb_install) { AdbInstallPage(it, allowQuickCarInstall = it.isPhoneQuickInstallEligible()) },
    ToolDefinition("background-boot", "后台与开机", "保持后台运行，开机或唤醒后自动恢复功能", R.drawable.ic_background, ::BackgroundBootPage)
)

class MainActivity : AppCompatActivity() {
    private lateinit var snackbarHost: CoordinatorLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var content: FrameLayout
    private lateinit var rail: NavigationPanel
    private lateinit var expandedMenu: NavigationPanel
    private lateinit var toolbarLogo: ImageView
    private var drawer: DrawerLayout? = null
    private var sidebarExpanded = true
    private var railAnimator: ValueAnimator? = null
    private var appSection: AppSection? = null
    private var renderedToolSize: PanePolicy.Size? = null
    private val savedWidths = mutableMapOf<String, Float>()
    private val pages = mutableMapOf<String, ToolPage>()
    private val positions = mutableMapOf<String, PagePosition>()
    private val homePosition = PagePosition()
    private val pendingSplit = PendingUiResult()
    private var overview: OverviewView? = null
    private var renderedOverviewState: OverviewState? = null
    internal var backendSample: BackendSample? = null
    private val navigationMode get() = NavigationMode.resolve(windowWidthDp, sidebarExpanded)
    private var activeDestination: Int? = null
    private var skipInitialHomeResumeRefresh = false
    private var windowWidthDp = 0f
    private var windowHeightDp = 0f
    private var railWidthDp = 88
    private var homeTitlePx = 0f
    private var homeTitleTypeface: android.graphics.Typeface? = null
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
    private var shellNight = false
    private var pendingNightModeCrossfade = false
    private var pendingThemeTransition: ThemeTransitionSnapshot? = null
    private var activeThemeRevealAnimator: Animator? = null
    private var activeThemeSystemBarAnimator: ValueAnimator? = null
    private var activeThemeSnapshotView: ImageView? = null
    private var activeThemeSnapshotBitmap: Bitmap? = null
    private var activeThemePreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var activeThemePreDrawHost: View? = null
    private var startupUpdateHandled = false
    private var deferredStartupUpdate = false
    private val _exportDiagnosticsBusy = MutableStateFlow(false)
    val exportDiagnosticsBusy: StateFlow<Boolean> = _exportDiagnosticsBusy.asStateFlow()
    private var pendingDiagnosticFile: File? = null
    private var pendingApkSelection: DocumentCallback? = null
    private var pendingApkSave: DocumentCallback? = null
    private var pendingRecordAudioCallback: ((Boolean) -> Unit)? = null
    private var pendingPostNotificationsCallback: ((Boolean) -> Unit)? = null
    private lateinit var companionScreen: CompanionScreen
    private val companionPreview by viewModels<CompanionPreviewPolicy>()
    private var previewScreen: CarPreviewScreen? = null
    private var companionMode = false
    private var updateCheckJob: Job? = null
    private var updateCheckIsManual = false
    private var activeSnackbar: Snackbar? = null
    private var externalApkImportJob: Job? = null
    private var externalApkDialog: AlertDialog? = null

    val isExportingDiagnostics: Boolean get() = exportDiagnosticsBusy.value
    lateinit var uiContext: Context
        private set
    /** 首次测量前按导航档位预估，之后使用扣除了系统栏和侧栏的实测净宽。 */
    val pageWidthDp: Float
        get() = if (::content.isInitialized && content.context === uiContext && content.width > 0) {
            content.width / uiContext.resources.displayMetrics.density
        } else windowWidthDp - navigationMode.railWidth(railWidthDp)

    private val openApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val callback = pendingApkSelection
        pendingApkSelection = null
        callback?.complete(uri)
    }
    private val saveApk = registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        val callback = pendingApkSave
        pendingApkSave = null
        callback?.complete(uri)
    }
    private val requestRecordAudio = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val callback = pendingRecordAudioCallback
        pendingRecordAudioCallback = null
        ToolboxDiagnostics.event(
            "ambient",
            "permission_result",
            if (granted) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "RECORD_AUDIO 系统授权回调=$granted"
        )
        callback?.invoke(granted)
    }
    private val requestPostNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val callback = pendingPostNotificationsCallback
        pendingPostNotificationsCallback = null
        ToolboxDiagnostics.event(
            "island",
            "permission_result",
            if (granted) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE,
            "POST_NOTIFICATIONS 系统授权回调=$granted"
        )
        callback?.invoke(granted)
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
        companionScreen = CompanionScreen(this) {
            if (companionMode && !companionPreview.active) {
                companionPreview.enter(ToolboxPreferences.getCarHomeLayout(this))
                rebuildShell()
            }
        }
        companionMode = usePhoneCompanion()
        if (!companionMode) MainActivity.ensureBackgroundProtection(this)
        requestedScale = ToolboxPreferences.getDisplayScalePercent(this)
        requestedNightMode = ToolboxPreferences.getNightMode(this)
        AppCompatDelegate.setDefaultNightMode(NightModePolicy.appCompatNightMode(requestedNightMode))
        skipInitialHomeResumeRefresh = true
        rebuildShell()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                BackgroundProtectionService.runningState.collect { running ->
                    syncOverviewBackgroundState(running)
                }
            }
        }
        if (!companionMode) {
            val onboardingDecision = resolveStartupOnboardingDecision()
            if (onboardingDecision == OnboardingPolicy.LaunchDecision.SKIP_EXISTING_USER_UPGRADE) {
                ToolboxPreferences.markOnboardingCompleted(
                    this,
                    BuildConfig.VERSION_CODE,
                    OnboardingPolicy.REASON_UPGRADE_SKIPPED
                )
            }
            if (OnboardingPolicy.shouldDeferStartupUpdate(onboardingDecision)) {
                startupUpdateHandled = true
                deferredStartupUpdate = UpdatePreferences.isCheckOnStartup(this)
                snackbarHost.post {
                    if (!isFinishing && !isDestroyed) {
                        showOnboarding(manual = false)
                    }
                }
            }
        }
        if (companionPreview.active) startupUpdateHandled = true
        if (!startupUpdateHandled && UpdatePreferences.isCheckOnStartup(this)) {
            startupUpdateHandled = true
            lifecycleScope.launch {
                checkSilentUpdate()
            }
        }
        if (savedInstanceState == null) {
            externalApkUriFromIntent(intent)?.let { uri ->
                intent?.action = null
                handleExternalApkOpen(uri)
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                previewScreen?.let { it.back(); return }
                if (companionMode) {
                    if (!companionScreen.handleBack() && canFinish()) finish()
                    return
                }
                if (drawer?.isDrawerVisible(GravityCompat.START) == true) {
                    closeNavigation()
                    return
                }
                if (toolPage != null || showingAbout) showHome()
                else if (runCatching { ToolboxPreferences.background(this@MainActivity).getBoolean("enabled", false) }
                        .getOrDefault(false)) moveTaskToBack(true)
                else if (canFinish()) finish()
            }
        })
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        // 手机直接使用 Activity 的资源，回调到达时配置可能已经变了。
        val prevUiNight = shellNight
        val incomingNight = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (shellBuilt && pendingThemeTransition == null && prevUiNight != incomingNight && ::snackbarHost.isInitialized) {
            pendingThemeTransition = captureThemeSnapshot(snackbarHost, useCircularReveal = false)
        }
        super.onConfigurationChanged(newConfig)
        if (!shellBuilt) {
            pendingThemeTransition?.bitmap?.recycle()
            pendingThemeTransition = null
            return
        }
        val crossfade = pendingNightModeCrossfade
        pendingNightModeCrossfade = false
        val newNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (pendingThemeTransition != null && newNight == prevUiNight) {
            pendingThemeTransition?.bitmap?.recycle()
            pendingThemeTransition = null
        }
        rebuildShell(crossfade = crossfade)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        externalApkUriFromIntent(intent)?.let { uri ->
            intent.action = null
            handleExternalApkOpen(uri)
        }
    }

    override fun onResume() {
        super.onResume()
        if (companionPreview.active) return
        if (companionMode) {
            companionScreen.resume()
        } else {
            BackgroundProtectionService.reconcileTaskVisibility(this)
            if (runCatching { ToolboxPreferences.hudLyrics(this).getBoolean("enabled", false) }.getOrDefault(false)) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching { HudGateway.ensure(applicationContext) }
                }
            }
            if (toolPage == null && !showingAbout) {
                if (skipInitialHomeResumeRefresh) {
                    skipInitialHomeResumeRefresh = false
                    if (renderedOverviewState?.needsBackgroundSync(
                            BackgroundProtectionService.isRunning,
                            readBackgroundPreference()
                        ) == true
                    ) {
                        ToolboxDiagnostics.event(
                            "overview",
                            "background_sync",
                            DiagnosticResult.SUCCESS,
                            "source=resume running=${BackgroundProtectionService.isRunning}"
                        )
                        renderHome(animate = false)
                    }
                } else {
                    renderHome(animate = false)
                }
            } else {
                skipInitialHomeResumeRefresh = false
            }
        }
        if (startupUpdateHandled) {
            startupUpdateHandled = false
            return
        }
        val now = System.currentTimeMillis()
        val last = UpdatePreferences.getLastCheckTime(this)
        if (!deferredStartupUpdate && UpdatePreferences.isCheckPeriodic(this) && UpdateManager.shouldCheckPeriodic(now, last)) {
            lifecycleScope.launch {
                checkSilentUpdate()
            }
        }
    }

    fun showOnboarding(manual: Boolean) {
        if (isFinishing || isDestroyed) return
        OnboardingDialog.show(this, uiContext, scalePercent, manual,
            showPhoneQuickInstall = isPhoneQuickInstallEligible(),
            onQuickInstallToCar = { openQuickInstallToCar(QuickInstallSource.ONBOARDING) }
        ) { reason ->
            if (!manual && deferredStartupUpdate) {
                deferredStartupUpdate = false
                if (reason != OnboardingPolicy.REASON_PHONE_QUICK_INSTALL && !isFinishing && !isDestroyed) {
                    lifecycleScope.launch {
                        checkSilentUpdate()
                    }
                }
            }
        }
    }

    private fun resolveStartupOnboardingDecision(): OnboardingPolicy.LaunchDecision {
        val completed = ToolboxPreferences.isOnboardingCompleted(this)
        val hasLegacyPrefs = if (completed) false else ToolboxPreferences.hasExistingUserPreferences(this)
        val pkgInfo = if (completed || hasLegacyPrefs) {
            null
        } else {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.getPackageInfo(packageName, 0)
                }
            }.getOrNull()
        }
        val firstInstallTime = pkgInfo?.firstInstallTime ?: 0L
        val lastUpdateTime = pkgInfo?.lastUpdateTime ?: 0L
        val decision = OnboardingPolicy.decideOnLaunch(
            completed = completed,
            firstInstallTimeMs = firstInstallTime,
            lastUpdateTimeMs = lastUpdateTime,
            hasExistingUserPrefs = hasLegacyPrefs
        )
        ToolboxDiagnostics.event(
            "onboarding",
            "decide",
            DiagnosticResult.SUCCESS,
            "启动判定=$decision；completed=$completed，hasLegacyPrefs=$hasLegacyPrefs，upgradeByTime=${firstInstallTime > 0L && lastUpdateTime > firstInstallTime}"
        )
        return decision
    }

    private suspend fun checkSilentUpdate() {
        requestUpdateCheck(forceManual = false)
    }

    fun checkManualUpdate() {
        requestUpdateCheck(forceManual = true)
    }

    private fun requestUpdateCheck(forceManual: Boolean) {
        val previous = updateCheckJob
        if (previous != null && !previous.isCompleted && (!forceManual || updateCheckIsManual)) {
            if (forceManual) showMessage("正在检查更新…")
            return
        }

        if (forceManual) showMessage("正在检查更新…")
        val task = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            val currentTask = currentCoroutineContext()[Job]
            try {
                if (forceManual && previous != null) {
                    previous.cancel()
                    previous.cancelAndJoin()
                }
                if (currentTask == null || updateCheckJob !== currentTask) return@launch

                ToolboxDiagnostics.event(
                    "update",
                    "check_request",
                    DiagnosticResult.START,
                    "source=${if (forceManual) "manual" else "automatic"}"
                )
                val result = UpdateManager.checkUpdate(this@MainActivity, forceManual = forceManual)
                if (updateCheckJob !== currentTask || isFinishing || isDestroyed || companionPreview.active) return@launch
                when (result) {
                    is UpdateCheckResult.HasUpdate -> UpdateDialog.show(this@MainActivity, result.release, uiContext)
                    is UpdateCheckResult.NoUpdate -> if (forceManual) {
                        ToolboxDiagnostics.event("update", "check_request", DiagnosticResult.SUCCESS, "update_available=false")
                        showMessage("已是最新版本（v${BuildConfig.VERSION_NAME}）")
                    }
                    is UpdateCheckResult.Error -> if (forceManual) {
                        ToolboxDiagnostics.event("update", "check_request", DiagnosticResult.FAILURE, "source=manual", result.throwable)
                        showError(result.message)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (updateCheckJob === currentTask && forceManual && !isFinishing && !isDestroyed) {
                    ToolboxDiagnostics.eventChain("update", "check_request", "手动检查更新失败", error)
                    showError("检查更新失败，请稍后重试。")
                }
            } finally {
                if (updateCheckJob === currentTask) {
                    updateCheckJob = null
                    updateCheckIsManual = false
                }
            }
        }
        updateCheckJob = task
        updateCheckIsManual = forceManual
        task.start()
    }

    override fun onDestroy() {
        previewScreen?.dispose()
        previewScreen = null
        if (::companionScreen.isInitialized) companionScreen.detach()
        LocalAdbConfigDialog.dismissIfShowing()
        OnboardingDialog.dismissIfShowing()
        cancelRailAnimation()
        cancelThemeTransition()
        pages.values.forEach { it.dispose() }
        pages.clear()
        toolPage = null
        pendingApkSelection?.cancel("页面已关闭")
        pendingApkSave?.cancel("页面已关闭")
        pendingApkSelection = null
        pendingApkSave = null
        pendingRecordAudioCallback = null
        pendingPostNotificationsCallback = null
        externalApkImportJob?.cancel()
        externalApkImportJob = null
        externalApkDialog?.dismiss()
        externalApkDialog = null
        super.onDestroy()
    }

    private fun rebuildShell(crossfade: Boolean = false) {
        previewScreen?.dispose()
        previewScreen = null
        if (shellBuilt && !companionMode) rememberPosition()
        cancelRailAnimation()
        appSection = null
        val themeTransition = pendingThemeTransition
        pendingThemeTransition = null
        cancelThemeTransition()
        companionMode = usePhoneCompanion()
        shellBuilt = true
        shellBuildGeneration++
        if (companionMode) {
            drawer = null
            overview = null
            renderedOverviewState = null
            uiContext = this
            shellNight = isUiCurrentlyNight()
            if (companionPreview.active) {
                companionScreen.detach()
                val screen = CarPreviewScreen(uiContext, companionPreview) {
                    companionPreview.exit()
                    companionScreen.returnToMore()
                    rebuildShell()
                }
                previewScreen = screen
                snackbarHost = screen.createView()
            } else {
                snackbarHost = companionScreen.createView(uiContext)
                ToolboxDiagnostics.event("companion_ui", "environment", DiagnosticResult.SUCCESS, "form=PHONE")
            }
            setContentView(snackbarHost)
            updateSystemBars(window, snackbarHost)
            if (themeTransition != null) startThemeTransition(snackbarHost, themeTransition)
            return
        }
        companionScreen.detach()
        ToolboxMotion.logProfileOnce(this)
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
        val displayContext = ToolDisplayContext(this)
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
        railWidthDp = PanePolicy.railWidth(windowWidthDp, windowHeightDp)
        displayContext.windowWidthDp = windowWidthDp
        drawer = null

        val highDpiCar = DisplayScalePolicy.isHighDpiCar(configuration.densityDpi)
        val isNight = isUiCurrentlyNight()
        shellNight = isNight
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
            setBackgroundColor(pageSurface())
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
        }
        toolbar = MaterialToolbar(uiContext).apply {
            title = "总览"
            minimumHeight = uiContext.dp(when (railWidthDp) { 100 -> 78f; 72 -> 54f; else -> 62f })
            setPadding(uiContext.dp(8f), 0, uiContext.dp(12f), 0)
            setBackgroundColor(pageSurface())
            setTitleTextColor(toolbarInk())
            setNavigationOnClickListener { showHome() }
            menu.add(0, NIGHT_MODE_MENU_ID, 2, nightModeAccessibilityLabel(requestedNightMode)).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
            updateNightModeMenuItem(this)
            menu.add(0, DISPLAY_MENU_ID, 1, "界面大小").apply {
                icon = Glyph.TYPE.drawable(uiContext, toolbarInk())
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
        toolbarTitleView()?.let {
            it.maxLines = 1
            it.ellipsize = TextUtils.TruncateAt.END
            homeTitlePx = it.textSize
            homeTitleTypeface = it.typeface
        }
        toolbarLogo = uiContext.navigationLogo("展开导航", ::toggleNavigation)
        root.addView(LinearLayout(uiContext).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(toolbarLogo, LinearLayout.LayoutParams(uiContext.dp(48f), uiContext.dp(48f)).apply {
                marginStart = uiContext.dp(8f)
            })
            addView(toolbar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val pageHost = FrameLayout(uiContext)
        content = pageHost
        val refreshWidth = Runnable {
            if (pageHost !== content || companionMode || !pageHost.isAttachedToWindow || railAnimator != null) return@Runnable
            val page = toolPage ?: return@Runnable // 总览在 onMeasure 中自行适配，保留原滚动容器。
            val id = currentToolId ?: "about"
            val previous = savedWidths[id] ?: return@Runnable
            if (kotlin.math.abs(pageWidthDp - previous) <= 1f) return@Runnable
            // 同一整窗档位下，两窗格和分段栏已按净宽测量完毕，不重建控件或重启页面任务。
            val rebind = renderedToolSize != PanePolicy.size(windowWidthDp)
            logAction("navigation", "content_width",
                "page=$id width=${pageWidthDp.roundToInt()} rebind=$rebind", DiagnosticResult.SUCCESS)
            if (!rebind) {
                savedWidths[id] = pageWidthDp
                return@Runnable
            }
            rememberPosition()
            page.refreshLayout()
            appSection = null
            renderTool(animate = false)
        }
        content.addOnLayoutChangeListener { view, _, _, _, _, oldLeft, _, oldRight, _ ->
            if (view !== content || companionMode || view.width <= 0 || view.height <= 0) return@addOnLayoutChangeListener
            val oldMode = navigationMode
            val usableWidth = snackbarHost.width - snackbarHost.paddingLeft - snackbarHost.paddingRight
            windowWidthDp = usableWidth / uiDensity
            displayContext.windowWidthDp = windowWidthDp
            if (oldMode != navigationMode) updateNavigationLayout()
            if (railAnimator != null || view.width == oldRight - oldLeft) return@addOnLayoutChangeListener
            if (view.width != usableWidth - rail.layoutParams.width) return@addOnLayoutChangeListener
            view.removeCallbacks(refreshWidth)
            if (toolPage != null) view.post(refreshWidth)
        }
        root.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val body = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
        }
        val destinations = RailDestination.entries
        rail = NavigationPanel(uiContext, false, railWidthDp == 72, destinations, ::toggleNavigation, ::navigateTo)
        expandedMenu = NavigationPanel(uiContext, true, railWidthDp == 72, destinations, ::closeNavigation, ::navigateTo)
        body.addView(rail, 0, ViewGroup.LayoutParams.MATCH_PARENT)
        body.addView(root, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        drawer = DrawerLayout(uiContext).apply {
            addView(body, DrawerLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val width = min(280f, (windowWidthDp - 64f).coerceAtLeast(160f))
            addView(expandedMenu, DrawerLayout.LayoutParams(uiContext.dp(width), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = GravityCompat.START
            })
            addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
                override fun onDrawerSlide(drawerView: View, slideOffset: Float) {
                    body.translationX = MotionPolicy.drawerParallaxOffsetPx(
                        drawerView.width.toFloat(), slideOffset, ToolboxMotion.isMotionEnabled(uiContext)
                    )
                }

                override fun onDrawerOpened(drawerView: View) {
                    logAction("navigation", "drawer", "open=true", DiagnosticResult.SUCCESS)
                }

                override fun onDrawerClosed(drawerView: View) {
                    body.translationX = 0f
                    logAction("navigation", "drawer", "open=false", DiagnosticResult.SUCCESS)
                }
            })
        }
        updateNavigationLayout()
        snackbarHost.addView(drawer, CoordinatorLayout.LayoutParams(
            CoordinatorLayout.LayoutParams.MATCH_PARENT, CoordinatorLayout.LayoutParams.MATCH_PARENT))
        setContentView(snackbarHost)
        updateSystemBars(window, snackbarHost)
        if (themeTransition != null) {
            startThemeTransition(snackbarHost, themeTransition)
        } else if (crossfade && ToolboxMotion.isMotionEnabled(uiContext)) {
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

        if (pendingSplit.waiting) {
            pendingSplit.deliver()
            if (currentToolId == "adb-install") return
        }
        toolPage?.let { page ->
            page.refreshLayout()
            renderTool(animate = false)
        } ?: renderHome(animate = isInitialMount && !crossfade && themeTransition == null)
        if (reopenDrawer && navigationMode.usesDrawer) drawer?.openDrawer(GravityCompat.START, false)
        OnboardingDialog.refreshIfShowing(this, uiContext, scalePercent)
    }

    private fun usePhoneCompanion(): Boolean {
        if (companionPreview.active) return true
        val config = resources.configuration
        val deviceSize = if (Build.VERSION.SDK_INT >= 30) {
            windowManager.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            @Suppress("DEPRECATION")
            android.graphics.Point().also { windowManager.defaultDisplay.getRealSize(it) }.let { it.x to it.y }
        }
        val normalPhone = CompanionUiPolicy.useCompanion(config.screenWidthDp, config.screenHeightDp,
            CompanionUiPolicy.deviceShortSideDp(deviceSize.first, deviceSize.second, config.densityDpi),
            config.densityDpi, DeviceRoleDetector.detect(this) == DeviceRole.L06_CAR)
        return companionPreview.useCompanion(normalPhone)
    }

    private fun selectedGroup(): RailDestination = when {
        showingAbout -> RailDestination.ABOUT
        else -> RailDestination.entries.firstOrNull { currentToolId in it.tools } ?: RailDestination.HOME
    }

    private fun navigateTo(destination: RailDestination) {
        closeNavigation()
        if (selectedGroup() == destination) return
        when (destination) {
            RailDestination.HOME -> showHome("rail")
            RailDestination.ABOUT -> showAbout("rail")
            else -> openTool(TOOLS.first { it.id == destination.tools.first() }, source = "rail")
        }
    }

    private fun selectedDestination(): Int {
        if (showingAbout) return ABOUT_DESTINATION
        val index = TOOLS.indexOfFirst { it.id == currentToolId }
        return if (index >= 0) FIRST_TOOL_DESTINATION + index else HOME_DESTINATION
    }

    private fun toolbarTitleView() = (0 until toolbar.childCount).asSequence()
        .map { toolbar.getChildAt(it) }.filterIsInstance<android.widget.TextView>().firstOrNull()

    private fun updateNavigationSelection() {
        val group = selectedGroup()
        rail.highlight(group)
        expandedMenu.highlight(group)
        val home = group == RailDestination.HOME
        updateToolbarLogo(home)
        val size = PanePolicy.size(windowWidthDp)
        val ink = toolbarInk()
        val surface = pageSurface()
        if (activeThemeSystemBarAnimator?.isRunning != true) updateSystemBars(window, snackbarHost, surface)
        toolbar.setBackgroundColor(surface)
        toolbar.setTitleTextColor(ink)
        toolbar.minimumHeight = if (home) uiContext.dp(when (railWidthDp) { 100 -> 78f; 72 -> 54f; else -> 62f })
            else uiContext.toolPx(size.bar)
        val start = if (home) uiContext.dp(8f) else uiContext.toolPx(size.edge - 9f)
        val end = if (home) uiContext.dp(12f) else uiContext.toolPx(size.edge)
        toolbar.setPadding(start, 0, end, 0)
        toolbarTitleView()?.let {
            it.typeface = if (home) homeTitleTypeface else android.graphics.Typeface.DEFAULT_BOLD
            if (!home) it.textSize = size.title
            else if (homeTitlePx > 0) it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, homeTitlePx)
        }
        toolbar.menu.findItem(DISPLAY_MENU_ID)?.icon = Glyph.TYPE.drawable(uiContext, ink)
        updateNightModeMenuItem()
        toolbar.navigationIcon = if (home) null else Glyph.BACK.drawable(uiContext, ink)
        toolbar.navigationContentDescription = if (home) null else "返回总览"
        if (!home) {
            // 返回只响应按钮自身的 48dp，向右扩大会截获标题首字的点击。
            val back = (0 until toolbar.childCount).asSequence().map { toolbar.getChildAt(it) }
                .filterIsInstance<android.widget.ImageButton>().firstOrNull { it.drawable === toolbar.navigationIcon }
            val width = uiContext.toolPx(48f)
            if (back != null && back.layoutParams.width != width) {
                back.layoutParams = back.layoutParams.apply { this.width = width }
            }
        }
    }

    private fun updateToolbarLogo(home: Boolean) {
        toolbarLogo.visibility = if (navigationMode.showsToolbarLogo(home)) View.VISIBLE else View.GONE
    }

    private fun cancelRailAnimation() {
        railAnimator?.removeAllListeners()
        railAnimator?.cancel()
        railAnimator = null
    }

    private fun updateNavigationLayout(animate: Boolean = false) {
        cancelRailAnimation()
        val mode = navigationMode
        val width = mode.railWidth(railWidthDp)
        updateToolbarLogo(selectedGroup() == RailDestination.HOME)
        rail.visibility = if (mode == NavigationMode.LOGO) View.GONE else View.VISIBLE
        expandedMenu.updateMode(mode, width)
        val lock = if (mode.usesDrawer) DrawerLayout.LOCK_MODE_UNLOCKED else DrawerLayout.LOCK_MODE_LOCKED_CLOSED
        drawer?.setDrawerLockMode(lock, GravityCompat.START)
        if (!mode.usesDrawer) drawer?.closeDrawer(GravityCompat.START, false)

        val fromWidth = rail.layoutParams.width
        val toWidth = uiContext.toolPx(width.toFloat())
        fun settle() {
            // 分栏临界点可能重建滚动容器。在释放宽度前记录，布局后只恢复同一页。
            val page = toolPage?.view ?: overview
            if (animate && page != null && page.isLaidOut) {
                val before = content.width
                val position = PagePosition().apply { remember(page) }
                content.doOnNextLayout { host ->
                    if (host === content && !companionMode && railAnimator == null &&
                        host.width != before && page === (toolPage?.view ?: overview)) position.restore(page)
                }
            }
            rail.layoutParams = rail.layoutParams.apply { this.width = toWidth }
            rail.updateMode(mode, width)
            if (content.layoutParams.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                content.layoutParams = content.layoutParams.apply { this.width = ViewGroup.LayoutParams.MATCH_PARENT }
            }
        }
        if (!animate || !content.isLaidOut || !rail.isAttachedToWindow || !ToolboxMotion.isMotionEnabled(uiContext)) {
            settle()
            return
        }

        // 动画只移动侧栏和正文原点。固定正文测量宽度，避免总览逐帧重建和双栏反复重排。
        content.layoutParams = content.layoutParams.apply { this.width = content.width }
        val fromLabel = rail.labelProgress
        val toLabel = if (mode == NavigationMode.COLLAPSED) 0f else 1f
        railAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = ToolboxMotion.EMPHASIZED_DECELERATE
            addUpdateListener {
                val fraction = it.animatedFraction
                val pixels = (fromWidth + (toWidth - fromWidth) * fraction).roundToInt()
                if (rail.layoutParams.width != pixels) rail.layoutParams = rail.layoutParams.apply { this.width = pixels }
                rail.applyLabelProgress(fromLabel + (toLabel - fromLabel) * fraction)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    railAnimator = null
                    settle()
                }
            })
        }
        railAnimator?.start()
    }

    private fun closeNavigation() {
        drawer?.closeDrawer(GravityCompat.START, ToolboxMotion.isMotionEnabled(uiContext))
    }

    private fun toggleNavigation() {
        if (navigationMode.usesDrawer) {
            drawer?.openDrawer(GravityCompat.START, ToolboxMotion.isMotionEnabled(uiContext))
            return
        }
        sidebarExpanded = !sidebarExpanded
        updateNavigationLayout(animate = true)
        ToolboxDiagnostics.event("navigation", "rail", DiagnosticResult.SUCCESS,
            "expanded=$sidebarExpanded width=${navigationMode.railWidth(railWidthDp)}")
    }

    private fun showDisplaySize() {
        val fontScale = uiContext.resources.configuration.fontScale
        val columns = DisplayScalePolicy.scaleDialogColumns(windowWidthDp, fontScale)
        logAction("display", "dialog", "打开界面大小调节；请求=$requestedScale，生效=${scalePercent}%，列数=$columns，字号倍率=$fontScale")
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
            setPadding(uiContext.dp(18f), uiContext.dp(8f), uiContext.dp(18f), uiContext.dp(4f))
        }
        val rows = listOf(options.take(1)) + options.drop(1).chunked(columns)
        rows.forEachIndexed { rowIndex, rowItems ->
            val rowColumns = if (rowIndex == 0) 1 else columns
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
                    val ink = uiContext.colorOf(if (selected) R.color.home_m3e_on_primary else R.color.tool_ink)
                    val titleView = uiContext.text(label, TextStyles.BodyLarge, TextTone.PRIMARY).apply {
                        setTextColor(ink)
                        typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                        maxLines = if (value == 0) 2 else 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    if (selected) {
                        val checkIcon = ImageView(uiContext).apply {
                            setImageDrawable(Glyph.OK.drawable(uiContext, ink, 18))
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
                    radius = uiContext.toolPx(16f).toFloat()
                    rippleColor = ColorStateList.valueOf(uiContext.colorOf(R.color.tool_primary)).withAlpha(28)
                    isSelected = selected
                    strokeWidth = 0
                    setCardBackgroundColor(
                        uiContext.colorOf(if (selected) R.color.home_m3e_primary else R.color.tool_dialog_card)
                    )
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
                    if (colIndex < rowColumns - 1) marginEnd = uiContext.dp(10f)
                }
                row.addView(tile, params)
            }
            if (rowItems.size < rowColumns) {
                row.addView(View(uiContext), LinearLayout.LayoutParams(0, 1, (rowColumns - rowItems.size).toFloat()))
            }
            container.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    if (rowIndex > 0) topMargin = uiContext.dp(10f)
                }
            )
        }
        val scroll = ConditionalScrollView(uiContext).apply {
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
        // 彻底禁用 M3 弹窗底色的 tonal elevation overlay，防止夜间泛白变暗洞或日间发蓝。
        val decorBg = window.decorView.background
        val shape = (decorBg as? android.graphics.drawable.InsetDrawable)?.drawable
            as? com.google.android.material.shape.MaterialShapeDrawable
            ?: decorBg as? com.google.android.material.shape.MaterialShapeDrawable
        shape?.apply {
            elevation = 0f
            fillColor = ColorStateList.valueOf(uiContext.colorOf(R.color.tool_dialog_surface))
        }
        updateSystemBars(window, window.decorView)
    }

    private fun isSystemCurrentlyNight(): Boolean =
        (applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun isUiCurrentlyNight(): Boolean =
        (uiContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun toolbarInk() = uiContext.colorOf(
        if (selectedGroup() == RailDestination.HOME) R.color.home_m3e_on_surface else R.color.tool_ink
    )

    private fun nightModeGlyph(mode: Int) = when (NightModePolicy.normalize(mode)) {
        NightModePolicy.MODE_LIGHT -> Glyph.THEME_LIGHT
        NightModePolicy.MODE_DARK -> Glyph.THEME_DARK
        else -> Glyph.THEME_AUTO
    }

    private fun nightModeAccessibilityLabel(mode: Int): String =
        "主题模式：${NightModePolicy.label(mode)}"

    private fun updateNightModeMenuItem(targetToolbar: MaterialToolbar = toolbar) {
        val item = targetToolbar.menu.findItem(NIGHT_MODE_MENU_ID) ?: return
        val label = nightModeAccessibilityLabel(requestedNightMode)
        item.title = label
        item.icon = nightModeGlyph(requestedNightMode).drawable(uiContext, toolbarInk())
        item.contentDescription = label
    }

    private fun toggleNightMode() {
        cancelThemeTransition()
        val oldHost = if (::snackbarHost.isInitialized) snackbarHost else null
        pendingThemeTransition = captureThemeSnapshot(oldHost, useCircularReveal = true)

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
            pendingThemeTransition?.bitmap?.recycle()
            pendingThemeTransition = null
            animateNightModeButtonIconChange()
        }
        showMessage("已切换为${NightModePolicy.label(nextMode)}")
    }

    private fun captureThemeSnapshot(host: View?, useCircularReveal: Boolean): ThemeTransitionSnapshot? {
        if (host == null || !host.isLaidOut || host.width <= 0 || host.height <= 0 || !ToolboxMotion.isMotionEnabled(uiContext)) {
            return null
        }
        val bitmap = runCatching {
            Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888).also { bmp ->
                host.draw(Canvas(bmp))
            }
        }.getOrNull() ?: return null

        val btn = if (useCircularReveal) toolbar.findViewById<View>(NIGHT_MODE_MENU_ID) else null
        val centerX: Float
        val centerY: Float
        if (btn != null && btn.isAttachedToWindow && btn.width > 0 && btn.height > 0) {
            val hostLoc = IntArray(2)
            val btnLoc = IntArray(2)
            host.getLocationInWindow(hostLoc)
            btn.getLocationInWindow(btnLoc)
            centerX = (btnLoc[0] - hostLoc[0]) + btn.width / 2f
            centerY = (btnLoc[1] - hostLoc[1]) + btn.height / 2f
        } else {
            centerX = host.width / 2f
            centerY = host.height / 2f
        }
        return ThemeTransitionSnapshot(
            bitmap = bitmap,
            revealCenterX = centerX,
            revealCenterY = centerY,
            previousBarColor = (host.background as? android.graphics.drawable.ColorDrawable)?.color ?: pageSurface(),
            previousLightBars = !shellNight,
            useCircularReveal = useCircularReveal
        )
    }

    private fun startSystemBarTransition(newHost: View, transition: ThemeTransitionSnapshot, circular: Boolean) {
        if (DisplayScalePolicy.isHighDpiCar(resources.configuration.densityDpi)) return
        val targetBarColor = pageSurface()
        val targetIsNight = isUiCurrentlyNight()
        if (transition.previousBarColor == targetBarColor && transition.previousLightBars == !targetIsNight) return
        applyBarSurface(window, newHost, transition.previousBarColor)
        WindowCompat.getInsetsController(window, newHost)?.let { controller ->
            controller.isAppearanceLightStatusBars = transition.previousLightBars
            controller.isAppearanceLightNavigationBars = transition.previousLightBars
        }
        var barsAppearanceSwitched = false
        val evaluator = ArgbEvaluator()
        activeThemeSystemBarAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (circular) MotionPolicy.DURATION_THEME_REVEAL_MS else MotionPolicy.DURATION_MEDIUM_MS
            interpolator = if (circular) ToolboxMotion.THEME_REVEAL else ToolboxMotion.EMPHASIZED_DECELERATE
            addUpdateListener { anim ->
                if (isFinishing || isDestroyed) {
                    anim.cancel()
                    return@addUpdateListener
                }
                val fraction = anim.animatedValue as Float
                val color = evaluator.evaluate(fraction, transition.previousBarColor, targetBarColor) as Int
                applyBarSurface(window, newHost, color)
                if (!barsAppearanceSwitched && fraction >= 0.45f) {
                    barsAppearanceSwitched = true
                    WindowCompat.getInsetsController(window, newHost)?.let { controller ->
                        controller.isAppearanceLightStatusBars = !targetIsNight
                        controller.isAppearanceLightNavigationBars = !targetIsNight
                    }
                }
            }
            start()
        }
    }

    private fun startThemeTransition(newHost: CoordinatorLayout, transition: ThemeTransitionSnapshot) {
        val contentRoot = findViewById<ViewGroup>(android.R.id.content)
        if (contentRoot == null || !ToolboxMotion.isMotionEnabled(uiContext)) {
            transition.bitmap.recycle()
            return
        }
        val snapshotView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(transition.bitmap)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        activeThemeSnapshotView = snapshotView
        activeThemeSnapshotBitmap = transition.bitmap

        val circular = !companionMode && transition.useCircularReveal
        contentRoot.addView(
            snapshotView,
            if (circular) 0 else contentRoot.childCount,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        val preDrawListener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (activeThemePreDrawListener === this) {
                    activeThemePreDrawListener = null
                    activeThemePreDrawHost = null
                }
                newHost.viewTreeObserver.removeOnPreDrawListener(this)
                if (activeThemeSnapshotView !== snapshotView) return true
                if (isFinishing || isDestroyed || !newHost.isAttachedToWindow) {
                    cleanupThemeTransition()
                    return true
                }
                val width = newHost.width
                val height = newHost.height
                if (width <= 0 || height <= 0) {
                    cleanupThemeTransition()
                    return true
                }
                if (!circular) {
                    startSystemBarTransition(newHost, transition, circular = false)
                    startSnapshotCrossfade(snapshotView)
                    return true
                }
                animateToolbarThemeButtonEntrance()
                val cx = transition.revealCenterX.coerceIn(0f, width.toFloat())
                val cy = transition.revealCenterY.coerceIn(0f, height.toFloat())
                val startRadius = uiContext.dp(18f).toFloat()
                val endRadius = MotionPolicy.circularRevealMaxRadius(width, height, cx, cy).coerceAtLeast(startRadius)
                val revealStarted = runCatching {
                    val reveal = ViewAnimationUtils.createCircularReveal(
                        newHost,
                        cx.roundToInt(),
                        cy.roundToInt(),
                        startRadius,
                        endRadius
                    ).apply {
                        duration = MotionPolicy.DURATION_THEME_REVEAL_MS
                        interpolator = ToolboxMotion.THEME_REVEAL
                        addListener(object : AnimatorListenerAdapter() {
                            private var finished = false

                            override fun onAnimationEnd(animation: Animator) {
                                if (finished) return
                                finished = true
                                if (activeThemeRevealAnimator === animation) {
                                    activeThemeRevealAnimator = null
                                    cleanupThemeTransition()
                                }
                            }

                            override fun onAnimationCancel(animation: Animator) {
                                if (finished) return
                                finished = true
                                if (activeThemeRevealAnimator === animation) {
                                    activeThemeRevealAnimator = null
                                    cleanupThemeTransition()
                                }
                            }
                        })
                    }
                    activeThemeRevealAnimator = reveal
                    reveal.start()
                }.isSuccess
                startSystemBarTransition(newHost, transition, circular = revealStarted)
                if (!revealStarted) {
                    (snapshotView.parent as? ViewGroup)?.removeView(snapshotView)
                    contentRoot.addView(
                        snapshotView,
                        ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    )
                    startSnapshotCrossfade(snapshotView)
                }
                return true
            }
        }
        activeThemePreDrawListener = preDrawListener
        activeThemePreDrawHost = newHost
        newHost.viewTreeObserver.addOnPreDrawListener(preDrawListener)
    }

    private fun startSnapshotCrossfade(snapshotView: ImageView) {
        snapshotView.animate().cancel()
        snapshotView.animate()
            .alpha(0f)
            .setDuration(MotionPolicy.DURATION_MEDIUM_MS)
            .setInterpolator(ToolboxMotion.EMPHASIZED_DECELERATE)
            .withEndAction {
                if (activeThemeSnapshotView === snapshotView) {
                    cleanupThemeTransition()
                }
            }
            .start()
    }

    private fun animateToolbarThemeButtonEntrance() {
        val buttonView = toolbar.findViewById<View>(NIGHT_MODE_MENU_ID) ?: return
        if (!buttonView.isAttachedToWindow || !ToolboxMotion.isMotionEnabled(uiContext)) return
        buttonView.animate().cancel()
        buttonView.scaleX = 0.68f
        buttonView.scaleY = 0.68f
        buttonView.rotation = -42f
        buttonView.alpha = 0.6f
        buttonView.animate()
            .scaleX(1f)
            .scaleY(1f)
            .rotation(0f)
            .alpha(1f)
            .setDuration(MotionPolicy.DURATION_THEME_ICON_MS)
            .setInterpolator(ToolboxMotion.SPRING_RELEASE)
            .start()
    }

    private fun animateNightModeButtonIconChange() {
        val buttonView = toolbar.findViewById<View>(NIGHT_MODE_MENU_ID)
        if (buttonView == null || !buttonView.isAttachedToWindow || !buttonView.isLaidOut || !ToolboxMotion.isMotionEnabled(uiContext)) {
            updateNightModeMenuItem()
            return
        }
        buttonView.animate().cancel()
        buttonView.animate()
            .scaleX(0.68f)
            .scaleY(0.68f)
            .rotation(28f)
            .alpha(0.25f)
            .setDuration(95L)
            .setInterpolator(ToolboxMotion.EMPHASIZED_ACCELERATE)
            .withEndAction {
                if (isFinishing || isDestroyed) return@withEndAction
                updateNightModeMenuItem()
                if (!buttonView.isAttachedToWindow) {
                    buttonView.scaleX = 1f
                    buttonView.scaleY = 1f
                    buttonView.rotation = 0f
                    buttonView.alpha = 1f
                    return@withEndAction
                }
                buttonView.rotation = -28f
                buttonView.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .rotation(0f)
                    .alpha(1f)
                    .setDuration(MotionPolicy.DURATION_THEME_ICON_MS)
                    .setInterpolator(ToolboxMotion.SPRING_RELEASE)
                    .start()
            }
            .start()
    }

    private fun cancelThemeTransition() {
        activeThemePreDrawListener?.let { listener ->
            activeThemePreDrawHost?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(listener)
        }
        activeThemePreDrawListener = null
        activeThemePreDrawHost = null
        val reveal = activeThemeRevealAnimator
        activeThemeRevealAnimator = null
        reveal?.cancel()
        val barAnim = activeThemeSystemBarAnimator
        activeThemeSystemBarAnimator = null
        barAnim?.cancel()
        activeThemeSnapshotView?.animate()?.cancel()
        cleanupThemeTransition()
    }

    private fun cleanupThemeTransition() {
        val barAnim = activeThemeSystemBarAnimator
        activeThemeSystemBarAnimator = null
        barAnim?.cancel()
        if (::snackbarHost.isInitialized && ::uiContext.isInitialized && !isFinishing && !isDestroyed) {
            updateSystemBars(window, snackbarHost)
        }
        activeThemeSnapshotView?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
        }
        activeThemeSnapshotView = null
        activeThemeSnapshotBitmap?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        activeThemeSnapshotBitmap = null
    }

    private data class ThemeTransitionSnapshot(
        val bitmap: Bitmap,
        val revealCenterX: Float,
        val revealCenterY: Float,
        val previousBarColor: Int,
        val previousLightBars: Boolean,
        val useCircularReveal: Boolean
    )

    private fun pageSurface() = uiContext.colorOf(
        if (!companionMode && selectedGroup() == RailDestination.HOME) R.color.home_m3e_surface else R.color.tool_surface
    )

    @Suppress("DEPRECATION")
    private fun applyBarSurface(window: Window, host: View, surface: Int) {
        // Android 15 起主窗口延伸到系统栏下方，实际显示的是根布局的底色。
        if (window === this.window) host.setBackgroundColor(surface)
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = surface
            window.navigationBarColor = surface
        }
    }

    private fun updateSystemBars(window: Window, view: View, surface: Int = pageSurface()) {
        if (window === this.window) {
            activeThemeSystemBarAnimator?.cancel()
            activeThemeSystemBarAnimator = null
        }
        val isNight = isUiCurrentlyNight()
        applyBarSurface(window, view, surface)
        if (Build.VERSION.SDK_INT >= 35 && window === this.window) window.isNavigationBarContrastEnforced = false
        val controller = WindowCompat.getInsetsController(window, view) ?: return
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = !isNight
        controller.isAppearanceLightNavigationBars = !isNight
        if (DisplayScalePolicy.isHighDpiCar(resources.configuration.densityDpi)) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }

    private fun rememberPosition() {
        val page = toolPage
        if (page == null) overview?.let(homePosition::remember)
        else if (page is HudLyricsPage) page.rememberTab()
        else positions.getOrPut(currentToolId ?: "about") { PagePosition() }.remember(page.view)
    }

    private fun canFinish(): Boolean {
        if (!canLeaveTool()) return false
        if (!companionScreen.taskInProgress && !pendingSplit.waiting && externalApkImportJob?.isActive != true &&
            !isExportingDiagnostics && pendingDiagnosticFile == null) return true
        ToolboxDiagnostics.event("navigation", "blocked", DiagnosticResult.FAILURE, "page=shell source=back reason=pending")
        showMessage(if (pendingSplit.waiting) "请先切回横屏确认修改结果" else "当前还有操作待处理，请完成后再退出")
        return false
    }

    private fun canLeaveTool(fromSplit: Boolean = false): Boolean {
        val busy = toolPage?.isBusy == true || pendingApkSelection != null || pendingApkSave != null ||
            pendingRecordAudioCallback != null || pendingPostNotificationsCallback != null
        if (canHandOff(busy, currentToolId, fromSplit)) return true
        ToolboxDiagnostics.event("navigation", "blocked", DiagnosticResult.FAILURE, "page=${currentToolId ?: "about"} reason=busy")
        showMessage("请等待当前操作完成，或先取消操作")
        return false
    }

    private fun showHome(source: String = "back") {
        if (toolPage == null || !canLeaveTool()) return
        val from = currentToolId ?: "about"
        rememberPosition()
        toolPage = null
        currentToolId = null
        showingAbout = false
        renderHome(animate = true)
        logAction("navigation", "home", "page=home from=$from source=$source", DiagnosticResult.SUCCESS)
    }

    private fun renderHome(animate: Boolean = true) {
        appSection = null
        overview?.let(homePosition::remember)
        if (animate) toolbar.setTitleAnimated("总览") else toolbar.title = "总览"
        updateNavigationSelection()
        val quick = if (isPhoneQuickInstallEligible()) {
            val quickCard = uiContext.cardColumn().apply {
                val padding = uiContext.toolPx(20f)
                setPadding(padding, padding, padding, padding)
                background = uiContext.face(uiContext.colorOf(R.color.home_m3e_primary_container), 24f)
            }
            val ink = uiContext.colorOf(R.color.home_m3e_on_primary_container)
            quickCard.addView(LinearLayout(uiContext).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(uiContext.caption("一键安装到深蓝 L06 车机", 18f, ink, true),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = uiContext.toolPx(12f)
                    })
                addView(uiContext.statusBadge("手机快捷安装", BadgeTone.ACTIVE))
            })
            uiContext.addCardInset(quickCard, uiContext.caption(
                "车机连同一 Wi-Fi 或手机热点，离线推送当前版本（v${BuildConfig.VERSION_NAME}）并在车机自动打开。",
                14f, ink))
            uiContext.addCardInset(quickCard, uiContext.toolButton("一键安装到车机", Glyph.INSTALL, ButtonStyle.FILLED) {
                openQuickInstallToCar(QuickInstallSource.HOME_CARD)
            })
            quickCard
        } else null
        val state = readOverview(this, backendSample)
        val homeLayout = ToolboxPreferences.getCarHomeLayout(this)
        renderedOverviewState = state
        val home = OverviewView(uiContext, state, homeLayout, quick, { showAbout("home") }) { id, tab ->
            openTool(TOOLS.first { it.id == id }, tab, "home")
        }
        overview = home
        setPage(home, HOME_DESTINATION, animate)
        homePosition.restore(home)
    }

    private fun readBackgroundPreference(): Boolean? =
        runCatching { ToolboxPreferences.background(this).getBoolean("enabled", false) }.getOrNull()

    private fun syncOverviewBackgroundState(running: Boolean) {
        if (companionMode || !shellBuilt || toolPage != null || showingAbout || overview == null) return
        val rendered = renderedOverviewState ?: return
        val backgroundEnabled = readBackgroundPreference()
        if (!rendered.needsBackgroundSync(running, backgroundEnabled)) return
        ToolboxDiagnostics.event(
            "overview",
            "background_sync",
            DiagnosticResult.SUCCESS,
            "running=$running background=$backgroundEnabled"
        )
        renderHome(animate = false)
    }

    private fun activate(id: String, title: String, next: ToolPage) {
        rememberPosition()
        overview = null
        renderedOverviewState = null
        val previous = pages.put(id, next)
        if (previous != null && previous !== next) {
            positions.remove(id)
            previous.dispose()
        }
        toolPage = next
        showingAbout = id == "about"
        currentToolId = id.takeUnless { showingAbout }
        toolTitle = title
    }

    internal fun isPhoneQuickInstallEligible(): Boolean = DeviceRoleDetector.detect(this) == DeviceRole.PHONE_OR_OTHER

    fun openQuickInstallToCar(source: QuickInstallSource) {
        if (!canLeaveTool()) return
        mainPageRenderBlockReason(requireToolbar = true)?.let {
            showMessage("请回到完整界面后再试")
            return
        }
        val next = AdbInstallPage(this, allowQuickCarInstall = isPhoneQuickInstallEligible(), quickCarInstallSource = source)
        activate("adb-install", "安装 APK", next)
        ToolboxDiagnostics.event("quick_car_install", "start", DiagnosticResult.START,
            QuickCarInstallDiagnostics.formatDetail("start", source = source))
        renderTool(animate = true)
    }

    private fun openTool(tool: ToolDefinition, tab: MediaTab? = null, source: String = "apps") {
        if (!canLeaveTool()) return
        // 同一媒体页内的四个入口需要切换视图。应用组标签点击当前项则保持现状，避免重建页面或重复提交任务。
        if (currentToolId == tool.id) {
            if (tool.id == "hud-lyrics" && tab != null && toolPage is HudLyricsPage) {
                val page = toolPage as HudLyricsPage
                val reflow = page.view.context !== uiContext || savedWidths[tool.id] != pageWidthDp
                page.openTab(tab, reflow, source)
                renderTool(animate = false)
            }
            return
        }
        val mediaTarget = tab ?: MediaTab.HUD
        val detail = "page=${tool.id} source=$source tab=${if (tool.id == "hud-lyrics") mediaTarget.name else "none"}"
        ToolboxDiagnostics.event("navigation", "open", DiagnosticResult.START, detail)
        val next = try {
            val saved = pages[tool.id]
            if (saved == null) {
                if (tool.id == "hud-lyrics") HudLyricsPage(this, mediaTarget) else tool.create(this)
            } else {
                val reflow = saved.view.context !== uiContext || savedWidths[tool.id] != pageWidthDp
                if (saved is HudLyricsPage) saved.openTab(mediaTarget, reflow, source)
                else if (reflow) saved.refreshLayout()
                saved
            }
        } catch (error: Exception) {
            ToolboxDiagnostics.event("navigation", "open", DiagnosticResult.FAILURE, detail, error)
            showError("工具页面未能打开，请重试。")
            return
        }
        activate(tool.id, tool.title, next)
        if (renderTool(animate = true)) ToolboxDiagnostics.event("navigation", "open", DiagnosticResult.SUCCESS, detail)
    }

    private class AppSection(val tabs: SectionTabBar) {
        val pages = FrameLayout(tabs.context)
        val view = tabs.context.withTabs(tabs, pages)
    }

    private fun renderTool(animate: Boolean = true): Boolean {
        mainPageRenderBlockReason(requireToolbar = true)?.let { reason ->
            logMainPageRenderRejected("render_tool", reason)
            return false
        }
        val page = toolPage?.view
        if (page == null) {
            logMainPageRenderRejected("render_tool", MainPageRenderBlockReason.TOOL_PAGE_UNAVAILABLE)
            return false
        }
        val id = currentToolId ?: "about"
        savedWidths[id] = pageWidthDp
        renderedToolSize = PanePolicy.size(windowWidthDp)
        val group = RailDestination.APPS.tools
        val section = appSection
        val destination = selectedDestination()
        if (id !in group) {
            appSection = null
            if (!setPage(page, destination, animate)) return false
        } else if (section != null) {
            if (!setPage(page, destination, animate, section.pages)) return false
            section.tabs.select(group.indexOf(id))
        } else {
            val choices = group.map { key -> TOOLS.first { it.id == key } }
            val labels = choices.map { when (it.id) {
                "auto-scale" -> "自动缩放"
                "force-landscape" -> "强制横屏"
                else -> it.title
            } }
            val tabs = SectionTabBar(uiContext, labels, group.indexOf(id), pageWidthDp, choices.map { it.title }) {
                openTool(choices[it])
            }
            val next = AppSection(tabs)
            next.pages.transitionPage(page, PageDirection.NONE, animate = false)
            if (!setPage(next.view, destination, animate)) return false
            appSection = next
        }
        positions[id]?.restore(page)
        if (animate) toolbar.setTitleAnimated(toolTitle) else toolbar.title = toolTitle
        updateNavigationSelection()
        return true
    }

    /** 普通切页复用安装页已有选择，不触发制作、交接或安装。 */
    internal fun openInstallPage() = openTool(TOOLS.first { it.id == "adb-install" }, source = "split_link")

    fun openInstallFromSplit(uri: Uri, name: String): Result<Unit> {
        if (companionMode && currentToolId == "split-apk" && toolPage?.isBusy == true) {
            pendingSplit.receive(false) {
                openInstallFromSplit(uri, name).onFailure { showError("修改结果已保留，请返回修改 APK 页重试。") }
            }
            logAction("navigation", "split_deferred", "page=adb-install source=split phase=wait_full", DiagnosticResult.START)
            showMessage("修改已完成，回到完整界面后可确认安装")
            return Result.success(Unit)
        }
        mainPageRenderBlockReason(requireToolbar = true)?.let { reason ->
            logMainPageRenderRejected("split_install_handoff", reason)
            return Result.failure(IllegalStateException(splitInstallHandoffMessage(reason)))
        }
        if (!canLeaveTool(fromSplit = true)) {
            return Result.failure(IllegalStateException("当前任务尚未结束，请完成后再安装。"))
        }
        return runCatching {
            val next = AdbInstallPage(this, allowQuickCarInstall = isPhoneQuickInstallEligible(), initialApk = uri, initialName = name)
            activate("adb-install", "安装 APK", next)
            check(renderTool(animate = true)) { "安装页面暂不可用，请返回工具箱后重试。" }
            logAction("navigation", "tool", "从修改APK跳转到安装页", DiagnosticResult.SUCCESS)
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("navigation", "split_install_handoff", "从修改APK跳转到安装页失败", error)
        }
    }

    private fun externalApkUriFromIntent(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val data = intent.data ?: return null
        val scheme = data.scheme?.lowercase(Locale.ROOT)
        return if (scheme == "content" || scheme == "file") data else null
    }

    private fun handleExternalApkOpen(uri: Uri) {
        if (!companionMode && !canLeaveTool()) return
        if (externalApkImportJob?.isActive == true || externalApkDialog?.isShowing == true) {
            showMessage("请先处理当前安装包")
            return
        }
        val rawName = uri.queryDisplayName(this, fallback = "")
        val kind = ApkFileNamingPolicy.kindLabel(rawName)
        val safeName = ApkFileNamingPolicy.displayNameForUi(rawName, fallback = "外部安装包.apk")
        showMessage("正在读取外部安装包…")
        externalApkImportJob = lifecycleScope.launch {
            val currentJob = currentCoroutineContext()[Job]
            var stagedFile: File? = null
            try {
                val (file, validation) = withContext(Dispatchers.IO) {
                    val externalCache = File(cacheDir, "installer/external")
                    if (!externalCache.exists() && !externalCache.mkdirs()) {
                        return@withContext null to ApkValidationResult.Invalid(
                            "cache_unavailable",
                            "无法创建临时安装目录，请清理存储空间后重试。"
                        )
                    }
                    externalCache.listFiles()
                        ?.filter { it.isFile }
                        ?.sortedByDescending(File::lastModified)
                        ?.drop(1)
                        ?.forEach { runCatching { it.delete() } }
                    val target = File(externalCache, "external-${System.currentTimeMillis()}.apk")
                    val checkResult = ApkFileNamingPolicy.copyStreamAndValidateApk(
                        openInput = { contentResolver.openInputStream(uri) },
                        destination = target,
                        checkCancelled = {
                            if (currentJob?.isActive == false) throw CancellationException("读取外部安装包已取消")
                        }
                    )
                    target to checkResult
                }
                stagedFile = file
                if (isFinishing || isDestroyed) {
                    runCatching { stagedFile?.delete() }
                    return@launch
                }
                when (validation) {
                    is ApkValidationResult.Invalid -> {
                        ToolboxDiagnostics.event(
                            "installer",
                            "external_open",
                            DiagnosticResult.FAILURE,
                            ApkFileNamingPolicy.formatDiagnosticDetail("external_view", kind, reason = validation.reasonCode)
                        )
                        showError(validation.userMessage)
                    }
                    is ApkValidationResult.Valid -> {
                        val validatedFile = stagedFile ?: return@launch
                        if (!companionMode) {
                            if (!canLeaveTool()) {
                                runCatching { validatedFile.delete() }
                                ToolboxDiagnostics.event(
                                    "installer",
                                    "external_open",
                                    DiagnosticResult.FAILURE,
                                    ApkFileNamingPolicy.formatDiagnosticDetail("external_view", kind, reason = "page_busy")
                                )
                                return@launch
                            }
                            val providerUri = FileProvider.getUriForFile(
                                this@MainActivity,
                                "$packageName.fileprovider",
                                validatedFile
                            )
                            val opened = openInstallFromExternal(providerUri, safeName)
                            if (opened.isSuccess) {
                                ToolboxDiagnostics.event(
                                    "installer",
                                    "external_open",
                                    DiagnosticResult.SUCCESS,
                                    ApkFileNamingPolicy.formatDiagnosticDetail(
                                        "external_view",
                                        kind,
                                        sizeBytes = validation.sizeBytes,
                                        target = "install_page"
                                    )
                                )
                            } else {
                                runCatching { validatedFile.delete() }
                                showError(opened.exceptionOrNull()?.message ?: "安装页面暂不可用，请返回工具箱后重试。")
                            }
                        } else {
                            if (companionPreview.active) {
                                companionPreview.exit()
                                companionScreen.returnToMore()
                                rebuildShell()
                            }
                            showCompanionExternalApkDialog(validatedFile, safeName, validation.sizeBytes, kind)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                runCatching { stagedFile?.delete() }
                throw cancelled
            } catch (error: Throwable) {
                runCatching { stagedFile?.delete() }
                ToolboxDiagnostics.eventChain("installer", "external_open", "处理外部安装包失败", error)
                if (!isFinishing && !isDestroyed) {
                    showError("读取外部安装包失败，请检查文件权限后重试。")
                }
            } finally {
                if (externalApkImportJob === currentJob) {
                    externalApkImportJob = null
                }
            }
        }
    }

    fun openInstallFromExternal(uri: Uri, name: String): Result<Unit> {
        mainPageRenderBlockReason(requireToolbar = true)?.let { reason ->
            logMainPageRenderRejected("external_apk_handoff", reason)
            return Result.failure(IllegalStateException(splitInstallHandoffMessage(reason)))
        }
        if (!canLeaveTool()) {
            return Result.failure(IllegalStateException("当前任务尚未结束，请完成后再安装。"))
        }
        return runCatching {
            val next = AdbInstallPage(
                this,
                allowQuickCarInstall = isPhoneQuickInstallEligible(),
                initialApk = uri,
                initialName = name,
                initialSourceLabel = "来自外部打开"
            )
            activate("adb-install", "安装 APK", next)
            check(renderTool(animate = true)) { "安装页面暂不可用，请返回工具箱后重试。" }
            logAction("navigation", "tool", "从外部应用打开跳转到安装页", DiagnosticResult.SUCCESS)
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("navigation", "external_apk_handoff", "从外部打开安装页失败", error)
        }
    }

    private fun showCompanionExternalApkDialog(stagedFile: File, displayName: String, sizeBytes: Long, kind: String) {
        if (isFinishing || isDestroyed) {
            runCatching { stagedFile.delete() }
            return
        }
        externalApkDialog?.dismiss()
        val connected = companionScreen.isCarConnected()
        val sizeText = android.text.format.Formatter.formatShortFileSize(this, sizeBytes)
        val message = "$displayName（$sizeText）\n\n" + if (connected) {
            "当前已连接车机，可直接推送到车机安装，或还原为标准 APK 安装到本机手机。"
        } else {
            "尚未连接车机：可先去连接车机（连上后自动提示安装），或直接安装到本机手机。"
        }
        var handled = false
        val dialog = MaterialAlertDialogBuilder(uiContext)
            .setTitle("打开外部安装包")
            .setMessage(message)
            .setPositiveButton(if (connected) "安装到车机" else "连接车机后安装") { _, _ ->
                handled = true
                val targetTag = if (connected) "car" else "pending_car"
                ToolboxDiagnostics.event(
                    "installer",
                    "external_open",
                    DiagnosticResult.SUCCESS,
                    ApkFileNamingPolicy.formatDiagnosticDetail("external_view", kind, sizeBytes = sizeBytes, target = targetTag)
                )
                companionScreen.installExternalApkToCar(stagedFile, displayName, sizeBytes)
            }
            .setNeutralButton("安装到本机") { _, _ ->
                handled = true
                ToolboxDiagnostics.event(
                    "installer",
                    "external_open",
                    DiagnosticResult.SUCCESS,
                    ApkFileNamingPolicy.formatDiagnosticDetail("external_view", kind, sizeBytes = sizeBytes, target = "local")
                )
                installExternalApkLocally(stagedFile)
            }
            .setNegativeButton("取消") { _, _ ->
                handled = true
                runCatching { stagedFile.delete() }
            }
            .create()
        dialog.setOnDismissListener {
            if (externalApkDialog === dialog) externalApkDialog = null
            if (!handled) runCatching { stagedFile.delete() }
        }
        externalApkDialog = dialog
        dialog.show()
        fitDialogWindow(dialog)
    }

    private fun installExternalApkLocally(stagedFile: File) {
        showMessage("正在准备安装到本机…")
        lifecycleScope.launch {
            val result = ApkInstaller.installFile(
                context = this@MainActivity,
                apkFile = stagedFile,
                allowSystemFallback = true,
                relaunchSelfOnSuccess = true
            )
            if (isFinishing || isDestroyed) return@launch
            result.onSuccess { outcome ->
                showMessage(outcome.message)
            }.onFailure { error ->
                showError(error.message?.takeIf { it.isNotBlank() } ?: "本机安装未完成，请重试。")
            }
        }
    }

    fun openInstallFromUpdate(apkFile: File, versionName: String): Result<Unit> {
        mainPageRenderBlockReason(requireToolbar = true)?.let { reason ->
            logMainPageRenderRejected("update_install_handoff", reason)
            val message = if (reason == MainPageRenderBlockReason.COMPANION_MODE) {
                "手机端请使用系统安装界面安装更新；如仍失败，请前往 GitHub 下载安装包手动安装。"
            } else {
                "内置安装页暂不可用；$UPDATE_INSTALL_HANDOFF_GUIDANCE"
            }
            return Result.failure(IllegalStateException(message))
        }
        if (!canLeaveTool()) {
            return Result.failure(IllegalStateException("当前任务尚未结束，请完成后再安装。"))
        }
        return runCatching {
            if (!apkFile.isFile || apkFile.length() == 0L) {
                throw IllegalStateException("更新安装包不存在或为空")
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apkFile)
            val next = AdbInstallPage(
                activity = this,
                allowQuickCarInstall = isPhoneQuickInstallEligible(),
                initialApk = uri,
                initialName = apkFile.name,
                initialSourceLabel = "来自应用更新（v$versionName）"
            )
            activate("adb-install", "安装 APK", next)
            check(renderTool(animate = true)) { "内置安装页暂不可用；$UPDATE_INSTALL_HANDOFF_GUIDANCE" }
            logAction("update", "open_builtin_page", "从更新弹窗载入内置安装页", DiagnosticResult.SUCCESS)
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("update", "open_builtin_page", "从更新弹窗打开内置安装页失败", error)
        }
    }

    private fun showAbout(source: String) {
        if (showingAbout || !canLeaveTool()) return
        val detail = "page=about source=$source"
        logAction("navigation", "about", detail, DiagnosticResult.START)
        val next = try {
            pages["about"]?.also {
                if (it.view.context !== uiContext || savedWidths["about"] != pageWidthDp) it.refreshLayout()
            } ?: AboutPage(this)
        } catch (error: Exception) {
            ToolboxDiagnostics.event("navigation", "about", DiagnosticResult.FAILURE, detail, error)
            showError("关于页未能打开，请重试。")
            return
        }
        activate("about", "关于", next)
        if (renderTool(animate = true)) logAction("navigation", "about", detail, DiagnosticResult.SUCCESS)
    }

    private fun mainPageRenderBlockReason(requireToolbar: Boolean): MainPageRenderBlockReason? = when {
        companionMode -> MainPageRenderBlockReason.COMPANION_MODE
        requireToolbar && !::toolbar.isInitialized -> MainPageRenderBlockReason.TOOLBAR_UNINITIALIZED
        !::content.isInitialized -> MainPageRenderBlockReason.CONTENT_UNINITIALIZED
        else -> null
    }

    private fun splitInstallHandoffMessage(reason: MainPageRenderBlockReason): String =
        if (reason == MainPageRenderBlockReason.COMPANION_MODE) {
            "手机伴侣不支持从修改 APK 页跳转；请在手机伴侣「安装」页选择 APK。"
        } else {
            "安装页面暂不可用，请返回工具箱后重试。"
        }

    private fun logMainPageRenderRejected(stage: String, reason: MainPageRenderBlockReason) {
        ToolboxDiagnostics.event(
            "navigation",
            "render_rejected",
            DiagnosticResult.FAILURE,
            "stage=$stage reason=${reason.name.lowercase(Locale.ROOT)}"
        )
    }

    private fun setPage(
        page: View, destination: Int, animate: Boolean = true, host: FrameLayout? = null
    ): Boolean {
        mainPageRenderBlockReason(requireToolbar = false)?.let { reason ->
            logMainPageRenderRejected("set_page", reason)
            return false
        }
        val direction = MotionPolicy.resolvePageDirection(activeDestination, destination, HOME_DESTINATION)
        activeDestination = destination
        (host ?: content).transitionPage(page, direction, animate)
        if (animate) {
            val startDelay = if (direction == PageDirection.NONE) 16L else 28L
            page.staggerRevealPageContent(startDelayMs = startDelay)
        }
        return true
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
            val anchor = if (companionMode && !companionPreview.active) companionScreen.snackbarAnchor() else null
            val bar = showStyledSnackbar(snackbarHost, message, anchor)
            activeSnackbar = bar
            bar.addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    if (activeSnackbar === transientBottomBar) activeSnackbar = null
                }
            })
        } else {
            ToolboxDiagnostics.event("display", "message_fallback", DiagnosticResult.FAILURE, "壳层未就绪，回退系统提示")
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    fun dismissMessage() {
        activeSnackbar?.dismiss()
        activeSnackbar = null
    }

    fun chooseApk(onResult: (Uri?) -> Unit) {
        pendingApkSelection?.cancel("新的文件选择已开始")
        pendingApkSelection = DocumentCallback(onResult)
        logAction("file", "open", "打开 APK 选择器")
        runCatching {
            openApk.launch(ApkFileNamingPolicy.PICKER_MIME_TYPES)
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
            if (!active) return
            active = false
            onResult(uri)
        }
        fun cancel(reason: String) {
            if (active) {
                active = false
                logAction("file", "cancel", reason, DiagnosticResult.FAILURE)
                onResult(null)
            }
            active = false
        }
    }

    fun exportDiagnostics() {
        lifecycleScope.launch {
            if (!_exportDiagnosticsBusy.compareAndSet(false, true)) return@launch
            try {
                logAction("diagnostics", "export", "用户请求导出诊断日志")
                val file = ToolboxDiagnostics.export(this@MainActivity).getOrThrow()
                val fileName = "深蓝L06工具箱-诊断-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))}.txt"
                val intent = ToolboxDiagnostics.createDocumentIntent().apply { putExtra(Intent.EXTRA_TITLE, fileName) }
                runCatching {
                    pendingDiagnosticFile = file
                    saveDiagnostics.launch(intent)
                }.onFailure { error ->
                    pendingDiagnosticFile = null
                    ToolboxDiagnostics.eventChain("diagnostics", "export", "文件保存器不可用", error)
                    showDiagnosticCopyFallback(file)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ToolboxDiagnostics.eventChain("diagnostics", "export", "生成诊断日志失败", error)
                showError("诊断日志未能生成，请重试。")
            } finally {
                _exportDiagnosticsBusy.value = false
            }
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
                    "深蓝L06工具箱诊断日志",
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
            showError("此设备没有可用的应用设置入口，请从系统设置中找到深蓝L06工具箱。")
        }
    }

    fun requestRecordAudioPermission(onResult: (Boolean) -> Unit) {
        if (dev.deepal.toolbox.ambient.AmbientRhythmSettings.hasRecordAudioPermission(this)) {
            onResult(true)
            return
        }
        if (pendingRecordAudioCallback != null) {
            showMessage("正在等待系统授权结果")
            return
        }
        pendingRecordAudioCallback = onResult
        runCatching {
            ToolboxDiagnostics.event("ambient", "permission_request", DiagnosticResult.START, "拉起系统 RECORD_AUDIO 授权弹窗")
            requestRecordAudio.launch(android.Manifest.permission.RECORD_AUDIO)
        }.onFailure { error ->
            pendingRecordAudioCallback = null
            ToolboxDiagnostics.eventChain("ambient", "permission_request", "拉起录音权限弹窗失败", error)
            onResult(false)
        }
    }

    fun requestPostNotificationsPermission(onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            SceneIslandSettings.hasRuntimeNotificationPermission(this)
        ) {
            onResult(true)
            return
        }
        if (pendingPostNotificationsCallback != null) {
            showMessage("正在等待系统授权结果")
            return
        }
        pendingPostNotificationsCallback = onResult
        runCatching {
            ToolboxDiagnostics.event("island", "permission_request", DiagnosticResult.START, "拉起系统 POST_NOTIFICATIONS 授权弹窗")
            requestPostNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }.onFailure { error ->
            pendingPostNotificationsCallback = null
            ToolboxDiagnostics.eventChain("island", "permission_request", "拉起通知权限弹窗失败", error)
            onResult(false)
        }
    }

    companion object {
        fun ensureBackgroundProtection(activity: Activity) {
            runCatching { BackgroundProtectionService.ensureStarted(activity) }
                .onFailure { error -> ToolboxDiagnostics.eventChain("background", "ensure", "检查后台保护失败", error) }
        }
    }
}

object MediaEnhanceStatusPolicy {
    fun isAnyEnabled(
        hudLyricsEnabled: Boolean,
        mediaCardActive: Boolean,
        ambientRhythmEnabled: Boolean,
        sceneIslandEnabled: Boolean = false
    ): Boolean = hudLyricsEnabled || mediaCardActive || ambientRhythmEnabled || sceneIslandEnabled
}
