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
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textview.MaterialTextView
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
import dev.deepal.toolbox.mediacard.MediaCardSettings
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
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.ConditionalScrollView
import dev.deepal.toolbox.ui.DisplayScalePolicy
import dev.deepal.toolbox.ui.LocalAdbConfigDialog
import dev.deepal.toolbox.ui.MotionPolicy
import dev.deepal.toolbox.ui.OnboardingDialog
import dev.deepal.toolbox.ui.OnboardingPolicy
import dev.deepal.toolbox.ui.PageDirection
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.ToolboxMotion
import dev.deepal.toolbox.ui.addPageHeader
import dev.deepal.toolbox.ui.addCardHeader
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.attachPressFeedback
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.cardColumn
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.iconPlate
import dev.deepal.toolbox.ui.layout.PanePolicy
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.pulseSubtle
import dev.deepal.toolbox.ui.queryDisplayName
import dev.deepal.toolbox.ui.roundedRipple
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
    ToolDefinition("hud-lyrics", "媒体增强", "同步歌词到 HUD、主页媒体卡片与氛围灯音乐律动", R.drawable.ic_hud_lyrics, ::HudLyricsPage),
    ToolDefinition("adb-install", "安装 APK", "支持本机 ADB、系统安装界面与无线 ADB 远程安装", R.drawable.ic_adb_install) { AdbInstallPage(it, allowQuickCarInstall = it.isPhoneQuickInstallEligible()) },
    ToolDefinition("background-boot", "后台与开机", "保持后台运行，开机或唤醒后自动恢复功能", R.drawable.ic_background, ::BackgroundBootPage)
)

class MainActivity : AppCompatActivity() {
    private lateinit var snackbarHost: CoordinatorLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var content: FrameLayout
    private lateinit var drawerPanel: LinearLayout
    private val sidebarNavItems = mutableListOf<SidebarNavItem>()
    private var drawer: DrawerLayout? = null
    private var permanentDrawer = false
    private var sidebarExpanded = true
    private var sidebarAnimator: ValueAnimator? = null
    private var activeDestination: Int? = null
    private var skipInitialHomeResumeRefresh = false
    private var windowWidthDp = 0f
    private var windowHeightDp = 0f
    private var drawerWidthDp = 280
    private var paneMode = PanePolicy.PaneMode.STACKED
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
    var wideLayout: Boolean = false
        private set

    /**
     * 页面可用宽度（dp）：两窗格按 M3 断点表分流（≥840dp 并排），见 [PanePolicy.paneMode]。
     * 侧边导航栏常驻时扣掉它的宽度，折叠展开会改变可用宽度并触发页面重建。
     */
    val pageWidthDp: Float
        get() = windowWidthDp - if (permanentDrawer && sidebarExpanded) drawerWidthDp.toFloat() else 0f

    private val openApk = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pendingApkSelection?.complete(uri)
        pendingApkSelection = null
    }
    private val saveApk = registerForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        pendingApkSave?.complete(uri)
        pendingApkSave = null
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
                companionPreview.enter()
                rebuildShell()
            }
        }
        companionMode = usePhoneCompanion()
        if (!companionMode) MainActivity.ensureBackgroundProtection(this)
        if (!companionPreview.active) {
            requestedScale = ToolboxPreferences.getDisplayScalePercent(this)
            requestedNightMode = ToolboxPreferences.getNightMode(this)
            AppCompatDelegate.setDefaultNightMode(NightModePolicy.appCompatNightMode(requestedNightMode))
        }
        skipInitialHomeResumeRefresh = true
        rebuildShell()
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
                    if (!companionScreen.handleBack()) finish()
                    return
                }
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
        val prevUiNight = ::uiContext.isInitialized && isUiCurrentlyNight()
        val incomingNight = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        if (!companionMode && shellBuilt && pendingThemeTransition == null && prevUiNight != incomingNight && ::snackbarHost.isInitialized) {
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
        if (::companionScreen.isInitialized) companionScreen.detach()
        LocalAdbConfigDialog.dismissIfShowing()
        OnboardingDialog.dismissIfShowing()
        cancelSidebarAnimation()
        cancelThemeTransition()
        toolPage?.let { page -> if (page.isBusy) page.cancel() else page.dispose() }
        toolPage = null
        pendingApkSelection?.cancel("页面已关闭")
        pendingApkSave?.cancel("页面已关闭")
        pendingApkSelection = null
        pendingApkSave = null
        pendingRecordAudioCallback = null
        externalApkImportJob?.cancel()
        externalApkImportJob = null
        externalApkDialog?.dismiss()
        externalApkDialog = null
        super.onDestroy()
    }

    private fun rebuildShell(crossfade: Boolean = false) {
        companionMode = usePhoneCompanion()
        if (companionMode) {
            shellBuilt = true
            cancelSidebarAnimation()
            cancelThemeTransition()
            toolPage?.dispose()
            toolPage = null
            currentToolId = null
            toolTitle = ""
            activeDestination = null
            drawer = null
            showingAbout = false
            uiContext = this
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
                previewScreen = null
                snackbarHost = companionScreen.createView(uiContext)
                ToolboxDiagnostics.event("companion_ui", "environment", DiagnosticResult.SUCCESS, "form=PHONE")
            }
            setContentView(snackbarHost)
            updateSystemBars(window, snackbarHost)
            return
        }
        companionScreen.detach()
        shellBuilt = true
        shellBuildGeneration++
        val themeTransition = pendingThemeTransition
        pendingThemeTransition = null
        cancelThemeTransition()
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
            title = "深蓝L06工具箱"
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
        if (themeTransition != null && ToolboxMotion.isMotionEnabled(uiContext)) {
            startThemeTransition(snackbarHost, themeTransition)
        } else {
            themeTransition?.bitmap?.recycle()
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
        }

        toolPage?.let { page ->
            page.refreshLayout()
            renderTool(animate = false)
        } ?: renderHome(animate = isInitialMount && !crossfade && themeTransition == null)
        if (reopenDrawer) drawer?.openDrawer(GravityCompat.START, false)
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

    private fun createNavigationPanel(): LinearLayout = LinearLayout(uiContext).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(uiContext.colorOf(R.color.deepal_surface_container_low))
        sidebarNavItems.clear()

        val listContainer = LinearLayout(uiContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, uiContext.dp(12f), 0, uiContext.dp(12f))
        }

        listContainer.addView(
            createMergedBrandNavItem(),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = uiContext.dp(12f)
                marginEnd = uiContext.dp(12f)
            }
        )
        addSidebarDivider(listContainer)

        TOOLS.forEachIndexed { index, tool ->
            listContainer.addView(
                createSidebarMenuItem(FIRST_TOOL_DESTINATION + index, tool.title, tool.icon),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = uiContext.dp(12f)
                    marginEnd = uiContext.dp(12f)
                    if (index > 0) topMargin = uiContext.dp(4f)
                }
            )
        }

        // Keep "About" anchored at the bottom when items fit, and collapse to 0px when scrolling is needed.
        listContainer.addView(
            View(uiContext),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        )

        addSidebarDivider(listContainer)
        listContainer.addView(
            createSidebarMenuItem(ABOUT_DESTINATION, "关于", R.drawable.ic_info),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = uiContext.dp(12f)
                marginEnd = uiContext.dp(12f)
            }
        )

        val scrollView = ConditionalScrollView(uiContext).apply {
            addView(
                listContainer,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        addView(
            scrollView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun addSidebarDivider(parent: LinearLayout) {
        parent.addView(
            View(uiContext).apply {
                setBackgroundColor(uiContext.colorOf(R.color.deepal_outline_variant))
                alpha = 0.35f
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, uiContext.dp(1f)).apply {
                marginStart = uiContext.dp(16f)
                marginEnd = uiContext.dp(16f)
                topMargin = uiContext.dp(8f)
                bottomMargin = uiContext.dp(8f)
            }
        )
    }

    private fun createMergedBrandNavItem(): View {
        val row = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = uiContext.dp(56f)
            setPadding(uiContext.dp(12f), uiContext.dp(10f), uiContext.dp(12f), uiContext.dp(10f))
            isClickable = true
            isFocusable = true
            contentDescription = "深蓝L06工具箱，工具箱首页，v${BuildConfig.VERSION_NAME}"
            attachPressFeedback(0.975f)
            setOnClickListener { navigateTo(HOME_DESTINATION) }
        }
        val badgeIcon = ImageView(uiContext).apply {
            setImageResource(R.drawable.ic_toolbox)
            imageTintList = ColorStateList.valueOf(uiContext.colorOf(R.color.deepal_primary))
        }
        val badgeSize = uiContext.dp(40f)
        val badgeIconSize = uiContext.dp(32f)
        // 品牌图标直接展示，不再加圆形底板。
        val badgeContainer = FrameLayout(uiContext).apply {
            addView(badgeIcon, FrameLayout.LayoutParams(badgeIconSize, badgeIconSize, Gravity.CENTER))
        }
        row.addView(
            badgeContainer,
            LinearLayout.LayoutParams(badgeSize, badgeSize).apply { marginEnd = uiContext.dp(12f) }
        )
        val textCol = LinearLayout(uiContext).apply { orientation = LinearLayout.VERTICAL }
        val titleView = uiContext.text("深蓝L06工具箱", TextStyles.TitleMedium, TextTone.PRIMARY).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val subtitleView = uiContext.text("工具箱首页 · v${BuildConfig.VERSION_NAME}", TextStyles.BodySmall, TextTone.SECONDARY).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        textCol.addView(titleView)
        textCol.addView(subtitleView)
        row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        sidebarNavItems.add(
            SidebarNavItem(
                destination = HOME_DESTINATION,
                container = row,
                titleView = titleView,
                subtitleView = subtitleView,
                badgeContainer = badgeContainer,
                badgeIcon = badgeIcon
            )
        )
        return row
    }

    private fun createSidebarMenuItem(destination: Int, title: String, iconRes: Int): View {
        val row = LinearLayout(uiContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = uiContext.dp(48f)
            setPadding(uiContext.dp(20f), uiContext.dp(10f), uiContext.dp(16f), uiContext.dp(10f))
            isClickable = true
            isFocusable = true
            contentDescription = title
            attachPressFeedback(0.975f)
            setOnClickListener { navigateTo(destination) }
        }
        val iconView = ImageView(uiContext).apply {
            setImageResource(iconRes)
        }
        val iconSize = uiContext.dp(24f)
        row.addView(
            iconView,
            LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = uiContext.dp(20f) }
        )
        val titleView = uiContext.text(title, TextStyles.LabelLarge, TextTone.SECONDARY).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        row.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        sidebarNavItems.add(
            SidebarNavItem(
                destination = destination,
                container = row,
                titleView = titleView,
                iconView = iconView
            )
        )
        return row
    }

    private fun applySidebarItemStyle(item: SidebarNavItem, selected: Boolean) {
        item.container.isSelected = selected
        val pillBg = if (selected) uiContext.colorOf(R.color.deepal_secondary_container) else Color.TRANSPARENT
        item.container.background = uiContext.roundedRipple(pillBg, cornerDp = 999f)
        if (item.badgeContainer != null) {
            // 品牌图标无底板，仅按选中态调整图标颜色。
            val badgeFg = uiContext.colorOf(if (selected) R.color.deepal_primary else R.color.deepal_on_surface)
            item.badgeIcon?.imageTintList = ColorStateList.valueOf(badgeFg)
            item.titleView.setTextColor(
                uiContext.colorOf(if (selected) R.color.deepal_on_secondary_container else R.color.deepal_on_surface)
            )
            item.titleView.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            item.subtitleView?.setTextColor(
                uiContext.colorOf(if (selected) R.color.deepal_on_secondary_container else R.color.deepal_on_surface_variant)
            )
            item.subtitleView?.alpha = if (selected) 0.85f else 1f
        } else {
            val fgColor = uiContext.colorOf(
                if (selected) R.color.deepal_on_secondary_container else R.color.deepal_on_surface_variant
            )
            item.iconView?.imageTintList = ColorStateList.valueOf(fgColor)
            item.titleView.setTextColor(fgColor)
            item.titleView.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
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
        sidebarNavItems.forEach { item ->
            applySidebarItemStyle(item, item.destination == selected)
        }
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
        val layoutModeChanged = updateWideLayout()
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

    /** 重新判定首页双列与两窗格断点；返回布局模式是否变化（需要重建页面）。 */
    private fun updateWideLayout(): Boolean {
        val previousWide = wideLayout
        val previousPaneMode = paneMode
        val contentWidth = pageWidthDp
        wideLayout = windowWidthDp > windowHeightDp && contentWidth >= 800f && windowHeightDp >= 360f
        paneMode = PanePolicy.paneMode(contentWidth)
        return previousWide != wideLayout || previousPaneMode != paneMode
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
            previousBarColor = if (DisplayScalePolicy.isHighDpiCar(resources.configuration.densityDpi)) {
                uiContext.colorOf(R.color.deepal_surface)
            } else {
                window.statusBarColor
            },
            previousLightBars = !isUiCurrentlyNight(),
            useCircularReveal = useCircularReveal
        )
    }

    private fun startSystemBarTransition(newHost: View, transition: ThemeTransitionSnapshot) {
        if (DisplayScalePolicy.isHighDpiCar(resources.configuration.densityDpi)) return
        val targetBarColor = uiContext.colorOf(R.color.deepal_surface)
        val targetIsNight = isUiCurrentlyNight()
        if (transition.previousBarColor == targetBarColor && transition.previousLightBars == !targetIsNight) return
        window.statusBarColor = transition.previousBarColor
        window.navigationBarColor = transition.previousBarColor
        WindowCompat.getInsetsController(window, newHost)?.let { controller ->
            controller.isAppearanceLightStatusBars = transition.previousLightBars
            controller.isAppearanceLightNavigationBars = transition.previousLightBars
        }
        var barsAppearanceSwitched = false
        val evaluator = ArgbEvaluator()
        activeThemeSystemBarAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MotionPolicy.DURATION_THEME_REVEAL_MS
            interpolator = ToolboxMotion.THEME_REVEAL
            addUpdateListener { anim ->
                if (isFinishing || isDestroyed) {
                    anim.cancel()
                    return@addUpdateListener
                }
                val fraction = anim.animatedValue as Float
                val color = evaluator.evaluate(fraction, transition.previousBarColor, targetBarColor) as Int
                window.statusBarColor = color
                window.navigationBarColor = color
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
        if (contentRoot == null) {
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

        if (!transition.useCircularReveal) {
            contentRoot.addView(
                snapshotView,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            startSystemBarTransition(newHost, transition)
            startSnapshotCrossfade(snapshotView)
            return
        }

        contentRoot.addView(
            snapshotView,
            0,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        val preDrawListener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (activeThemePreDrawListener === this) {
                    activeThemePreDrawListener = null
                    activeThemePreDrawHost = null
                }
                newHost.viewTreeObserver.removeOnPreDrawListener(this)
                if (isFinishing || isDestroyed || activeThemeSnapshotView !== snapshotView || !newHost.isAttachedToWindow) {
                    cleanupThemeTransition()
                    return true
                }
                val width = newHost.width
                val height = newHost.height
                if (width <= 0 || height <= 0) {
                    cleanupThemeTransition()
                    return true
                }
                animateToolbarThemeButtonEntrance()
                startSystemBarTransition(newHost, transition)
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

    private data class SidebarNavItem(
        val destination: Int,
        val container: View,
        val titleView: MaterialTextView,
        val subtitleView: MaterialTextView? = null,
        val iconView: ImageView? = null,
        val badgeContainer: FrameLayout? = null,
        val badgeIcon: ImageView? = null
    )

    private data class ThemeTransitionSnapshot(
        val bitmap: Bitmap,
        val revealCenterX: Float,
        val revealCenterY: Float,
        val previousBarColor: Int,
        val previousLightBars: Boolean,
        val useCircularReveal: Boolean
    )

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
        if (animate) toolbar.setTitleAnimated("深蓝L06工具箱") else toolbar.title = "深蓝L06工具箱"
        updateNavigationSelection()
        val column = uiContext.column().apply {
            setPadding(uiContext.dp(24f), uiContext.dp(18f), uiContext.dp(24f), uiContext.dp(20f))
        }
        uiContext.addPageHeader(column, "工具箱", "为深蓝 L06 车机打造的实用工具集。")
        if (isPhoneQuickInstallEligible()) {
            val quickCard = uiContext.cardColumn().apply {
                val padding = uiContext.dp(20f)
                setPadding(padding, padding, padding, padding)
            }
            uiContext.addCardHeader(quickCard, "一键安装到深蓝 L06 车机",
                uiContext.statusBadge("手机快捷安装", BadgeTone.ACTIVE), titleAppearance = TextStyles.TitleMedium)
            uiContext.addCardInset(quickCard, uiContext.text(
                "车机连同一 Wi-Fi 或手机热点，离线推送当前版本（v${BuildConfig.VERSION_NAME}）并在车机自动打开。",
                TextStyles.BodyMedium, TextTone.ON_PRIMARY_CONTAINER))
            uiContext.addCardInset(quickCard, uiContext.button("一键安装到车机", style = ButtonStyle.FILLED) {
                openQuickInstallToCar(QuickInstallSource.HOME_CARD)
            })
            column.addView(uiContext.card(quickCard, CardStyle.TONAL),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            uiContext.addSpace(column, 16)
        }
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
            // Keep card content vertically centered when a sibling card in the same row wraps to more lines.
            (row.layoutParams as? FrameLayout.LayoutParams)?.gravity = Gravity.CENTER_VERTICAL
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
                snapshot.landscapePendingResetCount > 0 -> "待还原" to BadgeTone.WARNING
                snapshot.landscapeEnabled && snapshot.landscapeApps.isNotEmpty() ->
                    "已启用 · ${snapshot.landscapeApps.size}应用" to BadgeTone.SUCCESS
                else -> null
            }
            "hud-lyrics" -> {
                val mediaCard = MediaCardSettings.state(this)
                val anyEnabled = MediaEnhanceStatusPolicy.isAnyEnabled(
                    hudLyricsEnabled = snapshot.hudLyricsEnabled,
                    mediaCardActive = mediaCard.enabled && mediaCard.installedPackage.isNotBlank(),
                    ambientRhythmEnabled = AmbientRhythmSettings.enabled(this),
                    sceneIslandEnabled = SceneIslandSettings.enabled(this)
                )
                if (anyEnabled) "已开启" to BadgeTone.SUCCESS else null
            }
            "background-boot" -> when {
                BackgroundProtectionService.isRunning || snapshot.backgroundEnabled -> "保护中" to BadgeTone.SUCCESS
                snapshot.bootStartEnabled -> "开机自启" to BadgeTone.ACTIVE
                else -> null
            }
            else -> null
        }

    internal fun isPhoneQuickInstallEligible(): Boolean = DeviceRoleDetector.detect(this) == DeviceRole.PHONE_OR_OTHER

    fun openQuickInstallToCar(source: QuickInstallSource) {
        if (!canLeaveTool()) return
        val next = AdbInstallPage(this, allowQuickCarInstall = isPhoneQuickInstallEligible(), quickCarInstallSource = source)
        toolPage?.dispose()
        toolPage = next
        currentToolId = "adb-install"
        toolTitle = "安装 APK"
        showingAbout = false
        ToolboxDiagnostics.event("quick_car_install", "start", DiagnosticResult.START,
            QuickCarInstallDiagnostics.formatDetail("start", source = source))
        renderTool(animate = true)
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
        if (!setPage(page, selectedDestination(), animate)) return false
        if (animate) toolbar.setTitleAnimated(toolTitle) else toolbar.title = toolTitle
        updateNavigationSelection()
        return true
    }

    fun openInstallFromSplit(uri: Uri, name: String): Result<Unit> {
        mainPageRenderBlockReason(requireToolbar = true)?.let { reason ->
            logMainPageRenderRejected("split_install_handoff", reason)
            return Result.failure(IllegalStateException(splitInstallHandoffMessage(reason)))
        }
        return runCatching {
            val next = AdbInstallPage(this, allowQuickCarInstall = isPhoneQuickInstallEligible(), initialApk = uri, initialName = name)
            toolPage?.dispose()
            toolPage = next
            currentToolId = "adb-install"
            showingAbout = false
            toolTitle = "安装 APK"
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
        val rawName = uri.queryDisplayName(this, fallback = "")
        val kind = ApkFileNamingPolicy.kindLabel(rawName)
        val safeName = ApkFileNamingPolicy.displayNameForUi(rawName, fallback = "外部安装包.apk")
        externalApkImportJob?.cancel()
        externalApkDialog?.dismiss()
        externalApkDialog = null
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
        return runCatching {
            val next = AdbInstallPage(
                this,
                allowQuickCarInstall = isPhoneQuickInstallEligible(),
                initialApk = uri,
                initialName = name,
                initialSourceLabel = "来自外部打开"
            )
            toolPage?.dispose()
            toolPage = next
            currentToolId = "adb-install"
            showingAbout = false
            toolTitle = "安装 APK"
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
            toolPage?.dispose()
            toolPage = next
            currentToolId = "adb-install"
            showingAbout = false
            toolTitle = "安装 APK"
            check(renderTool(animate = true)) { "内置安装页暂不可用；$UPDATE_INSTALL_HANDOFF_GUIDANCE" }
            logAction("update", "open_builtin_page", "从更新弹窗载入内置安装页", DiagnosticResult.SUCCESS)
        }.onFailure { error ->
            ToolboxDiagnostics.eventChain("update", "open_builtin_page", "从更新弹窗打开内置安装页失败", error)
        }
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

    private fun setPage(page: View, destination: Int, animate: Boolean = true): Boolean {
        mainPageRenderBlockReason(requireToolbar = false)?.let { reason ->
            logMainPageRenderRejected("set_page", reason)
            return false
        }
        val direction = MotionPolicy.resolvePageDirection(activeDestination, destination, HOME_DESTINATION)
        activeDestination = destination
        content.transitionPage(page, direction, animate)
        if (animate) {
            val startDelay = if (direction == PageDirection.NONE) 16L else 28L
            val liftDp = if (destination == HOME_DESTINATION) 10f else 8f
            page.staggerRevealPageContent(startDelayMs = startDelay, liftDp = liftDp)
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
            val bar = Snackbar.make(uiContext, snackbarHost, message, Snackbar.LENGTH_SHORT)
                .setAnimationMode(Snackbar.ANIMATION_MODE_SLIDE)
            if (companionMode && !companionPreview.active) {
                companionScreen.snackbarAnchor()?.let(bar::setAnchorView)
            }
            activeSnackbar = bar
            bar.addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                    if (activeSnackbar === transientBottomBar) activeSnackbar = null
                }
            })
            bar.show()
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
