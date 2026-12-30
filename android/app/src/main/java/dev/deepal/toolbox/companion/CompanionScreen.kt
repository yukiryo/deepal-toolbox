package dev.deepal.toolbox.companion

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.MenuItemCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.companion.CompanionUiPolicy.Primary
import dev.deepal.toolbox.companion.CompanionUiPolicy.Entry
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.adb.*
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkFileNamingPolicy
import dev.deepal.toolbox.tools.UpdateSettingsPanel
import dev.deepal.toolbox.ui.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

internal data class CompanionStatus(val title: String, val message: String, val hint: String)

internal fun CompanionState.status(): CompanionStatus {
    val connection = CompanionUiPolicy.connection(session)
    val detail = when {
        action == CompanionAction.SCAN -> message.ifBlank { CompanionUiPolicy.SCAN_PENDING }
        action == CompanionAction.CONNECT && session.operationBusy && session.message.isNotBlank() -> connection.message
        else -> if (message.isBlank()) connection.message
            else CompanionUiPolicy.statusDetail(action, message, progress)
    }
    return CompanionStatus(connection.title, detail, connectionHint)
}

/** Material 3 线性进度条：4dp 圆角轨道、圆角端点与末端停止指示点。出处：https://m3.material.io/components/progress-indicators/overview */
private fun Context.mdProgressBar(): LinearProgressIndicator = progress().apply {
    trackThickness = dp(4f)
    trackCornerRadius = dp(2f)
    trackStopIndicatorSize = dp(4f)
    indicatorTrackGapSize = dp(2f)
    setIndicatorColor(colorOf(R.color.deepal_primary))
    setTrackColor(colorOf(R.color.deepal_surface_container_highest))
    visibility = View.VISIBLE
}

class CompanionScreen(private val activity: MainActivity, private val enterPreview: () -> Unit) {
    private val model by lazy { ViewModelProvider(activity)[CompanionViewModel::class.java] }
    private var context: Context = activity
    private var collector: Job? = null
    private var mounted = false
    private val pendingResult = PendingUiResult()
    internal val taskInProgress: Boolean
        get() = pickerTarget != null || pendingResult.waiting || (collector != null && model.state.value.let { it.busy || it.quickInstall.busy })
    private var navState = CompanionNavState()
    private val positions = mutableMapOf<CompanionNavState, PagePosition>()
    private var displayed: Pair<CompanionNavState, View>? = null
    private val updateSettingsState = UpdateSettingsPanel.State()
    private var moreSection: CompanionMoreSection? = null
    private var wasBusy = false
    private var entryDialog: AlertDialog? = null
    private var reopenManual = false
    private var searchExpanded = false
    private var hostText = ""
    private var portText = "5555"
    private var localQuery = ""
    private var carQuery = ""
    private var includeSystem = false
    private var installDetailsExpanded = false
    private var imeVisible = false
    private var syncingNavigation = false
    private var moreMenuItem: MenuItem? = null
    private var capsuleLayoutListener: View.OnLayoutChangeListener? = null
    private var rootLayoutListener: View.OnLayoutChangeListener? = null
    private lateinit var root: CoordinatorLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var navigationCapsule: MaterialCardView
    private lateinit var capsuleSlide: ViewSpring
    private var capsuleShown = true
    private lateinit var pillNavRow: LinearLayout
    private val pillNavItems = mutableMapOf<CompanionDestination, PillNavItem>()
    private var pillNavCompactWidth = false
    private lateinit var page: FrameLayout

    private data class PillNavItem(
        val root: LinearLayout,
        val icon: ImageView,
        val label: MaterialTextView,
        val glyph: Glyph
    )
    private lateinit var statusArea: ScrollView
    private lateinit var statusText: MaterialTextView
    private lateinit var progress: LinearProgressIndicator
    private var progressRow: LinearLayout? = null
    private var progressPercent: MaterialTextView? = null
    private var connectionScroll: ScrollView? = null
    private var connectionHeader: ConnectionHeader? = null
    private var connectionHint: MaterialTextView? = null
    private var devices: LinearLayout? = null
    private var devicesOnline: Boolean? = null
    private var localList: ListView? = null
    private var carList: ListView? = null
    private var listSummary: MaterialTextView? = null
    private var localItems: List<LocalInstalledApp> = emptyList()
    private var carItems: List<CarInstalledApp> = emptyList()
    private var recentItems: List<RecentAdbDevice>? = null
    private var scanItems: List<AdbEndpoint>? = null
    private var pendingFocusQuickInstallCard = false
    private var installQuickCardHost: MaterialCardView? = null
    private var quickSheet: BottomSheetDialog? = null
    private var quickSheetBehavior: BottomSheetBehavior<View>? = null
    private var quickSheetBadge: MaterialTextView? = null
    private var quickSheetSpinner: CircularProgressIndicator? = null
    private var quickSheetMessage: MaterialTextView? = null
    private var quickSheetProgress: LinearProgressIndicator? = null
    private var quickSheetPercent: MaterialTextView? = null
    private var quickSheetCandidates: LinearLayout? = null
    private var quickSheetActions: LinearLayout? = null
    private var renderedQuickStage: QuickCarInstallStage? = null
    private var renderedQuickCancelling = false
    private var renderedQuickReused = false
    private var renderedQuickCommandPending = false
    private var hasRenderedQuickSheetState = false
    private var renderedQuickActionKey: String? = null
    private var renderedQuickCandidates: List<AdbEndpoint>? = null
    private var renderedQuickCandidatesBusy = false
    private var quickPasswordDialog: AlertDialog? = null
    private var quickPasswordRejected = false
    private var pendingExternalDialog: AlertDialog? = null
    private var promptedPendingFile: File? = null
    private val bindings = mutableListOf<(CompanionState) -> Unit>()

    // 无论首帧是手机还是车机，都在 Activity STARTED 前注册；旋转后无需重新注册。
    private var pickerTarget: AdbEndpoint? = null
    private val pickApks = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = pickerTarget
        pickerTarget = null
        if (uris.isNotEmpty()) pendingResult.receive(mounted) {
            if (!stillConnected(target)) return@receive
            confirm("安装选中的 APK", "将 ${uris.size} 个 APK 安装到已连接的车机。分片应用请同时选择 base APK 和全部分片。") {
                model.installDocuments(uris)
            }
        }
    }
    private val pickFile = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = pickerTarget
        pickerTarget = null
        if (uri != null) pendingResult.receive(mounted) { if (stillConnected(target)) model.pushDocument(uri) }
    }
    private val saveScreenshot = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val target = pickerTarget
        pickerTarget = null
        if (uri != null) pendingResult.receive(mounted) {
            if (stillConnected(target) && model.state.value.screenshot != null) model.saveScreenshot(uri)
        }
    }

    fun createView(uiContext: Context): CoordinatorLayout {
        if (mounted) detach()
        imeVisible = false
        context = uiContext
        mounted = true
        root = CoordinatorLayout(context).apply { setBackgroundColor(context.colorOf(R.color.tool_surface)) }
        ToolboxDiagnostics.event("companion_ui", "layout", DiagnosticResult.SUCCESS,
            "compact=" + context.phoneCompact + " large=" + (context.resources.configuration.fontScale > 1.3f) + " night=" + context.linkNight)
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        toolbar = MaterialToolbar(context).apply {
            minimumHeight = context.toolPx(if (context.phoneCompact) 55f else 62f)
            setContentInsetsRelative(context.phoneInset, context.phoneInset)
            setTitleTextColor(context.colorOf(R.color.tool_ink))
            setNavigationOnClickListener { handleBack() }
            moreMenuItem = menu.add(0, MENU_MORE, 0, "更多").apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                icon = Glyph.INFO.drawable(context, context.colorOf(R.color.tool_ink))
                MenuItemCompat.setContentDescription(this, "更多")
            }
            setOnMenuItemClickListener { item ->
                if (item.itemId == MENU_MORE) {
                    openMore()
                    true
                } else false
            }
        }
        column.addView(toolbar, fillWrap())
        val notice = context.toolNotice("") as LinearLayout
        statusText = notice.getChildAt(1) as MaterialTextView
        statusText.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        statusArea = context.cappedScroll(minOf(136f, context.resources.configuration.screenHeightDp / 4f), notice)
        column.addView(statusArea, fillWrap().apply {
            marginStart = context.phoneInset
            marginEnd = context.phoneInset
            bottomMargin = context.phoneGap
        })
        progress = context.mdProgressBar()
        val percentText = context.text("", TextStyles.LabelMedium, TextTone.SECONDARY).apply {
            gravity = Gravity.CENTER_VERTICAL
            minWidth = context.dp(44f)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        progressPercent = percentText
        progressRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(16f), context.dp(2f), context.dp(16f), context.dp(8f))
            visibility = View.GONE
            // allow-two-column: 进度条与百分比文字同行排布，不是双列面板
            addView(progress, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = context.dp(12f) })
            addView(percentText, LinearLayout.LayoutParams(-2, -2))
        }
        column.addView(progressRow, fillWrap())
        page = FrameLayout(context)
        column.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(column, CoordinatorLayout.LayoutParams(-1, -1))
        pillNavItems.clear()
        pillNavRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
        }
        val compactPill = context.phoneCompact
        CompanionDestination.entries.forEachIndexed { idx, tab ->
            val glyph = when (tab) {
                CompanionDestination.CONNECTION -> Glyph.LINK
                CompanionDestination.INSTALL -> Glyph.INSTALL
                CompanionDestination.TOOLS -> Glyph.BOX
            }
            val iconView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val labelView = context.caption(tab.title, 13.5f, context.colorOf(R.color.home_m3e_on_primary), true).apply {
                maxLines = 1
                letterSpacing = 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            val itemView = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isBaselineAligned = false
                minimumHeight = context.toolPx(48f)
                minimumWidth = context.toolPx(48f)
                contentDescription = tab.title
                addView(iconView, LinearLayout.LayoutParams(context.toolPx(21f), context.toolPx(21f)))
                addView(labelView, LinearLayout.LayoutParams(-2, -2).apply {
                    marginStart = context.toolPx(if (compactPill) 6f else 7f)
                })
                tap(999f) {
                    if (syncingNavigation) return@tap
                    if (!navState.showingMore && !navState.managingApps && tab == navState.tab) return@tap
                    hideKeyboard()
                    navState = navState.selectTab(tab)
                    ToolboxDiagnostics.event("companion_ui", "destination", DiagnosticResult.SUCCESS, "destination=${tab.name}")
                    renderPage(PageDirection.LATERAL)
                }
            }
            pillNavItems[tab] = PillNavItem(itemView, iconView, labelView, glyph)
            pillNavRow.addView(itemView, LinearLayout.LayoutParams(-2, context.toolPx(48f)).apply {
                if (idx > 0) marginStart = context.toolPx(4f)
            })
        }
        navigationCapsule = MaterialCardView(context).apply {
            shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(RelativeCornerSize(0.5f)).build()
            // 底栏 B：正统 M3E 紧致单色悬浮胶囊（零描边、surface_container_high、2dp 轻浮层）。
            setCardBackgroundColor(context.colorOf(R.color.tool_high))
            strokeWidth = 0
            cardElevation = context.dp(2f).toFloat()
            maxCardElevation = context.dp(2f).toFloat()
            useCompatPadding = false
            preventCornerOverlap = false
            minimumHeight = context.toolPx(56f)
            setContentPadding(context.toolPx(5f), context.toolPx(4f), context.toolPx(5f), context.toolPx(4f))
            addView(pillNavRow, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        updateCapsuleWidth(context.dp(context.resources.configuration.screenWidthDp.toFloat()))
        syncNavigationSelection(animate = false)
        capsuleSlide = ViewSpring(navigationCapsule, DynamicAnimation.TRANSLATION_Y)
        capsuleShown = true
        capsuleLayoutListener = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) applyCapsuleScrollInset()
        }
        navigationCapsule.addOnLayoutChangeListener(capsuleLayoutListener)
        rootLayoutListener = View.OnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
            val width = (right - left - view.paddingLeft - view.paddingRight).coerceAtLeast(0)
            val oldWidth = (oldRight - oldLeft - view.paddingLeft - view.paddingRight).coerceAtLeast(0)
            if (width > 0 && width != oldWidth) updateCapsuleWidth(width)
        }
        root.addOnLayoutChangeListener(rootLayoutListener)
        root.addView(navigationCapsule, CoordinatorLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = context.toolPx(if (context.phoneCompact) 8f else 12f)
        })
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            if (view.width > 0) updateCapsuleWidth((view.width - bars.left - bars.right).coerceAtLeast(0))
            imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            updateCapsuleVisibility(animate = true)
            WindowInsetsCompat.CONSUMED
        }
        renderPage()
        if (collector == null) collector = activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect { state -> if (mounted) update(state) }
            }
        }
        if (reopenManual) {
            val owner = root
            owner.post {
                if (mounted && owner === root && reopenManual && entryDialog == null) {
                    // 重建期间可能已连上车机，弹窗不再适用时也要释放胶囊的隐藏状态。
                    reopenManual = false
                    showManualConnectionDialog()
                    if (!reopenManual) updateCapsuleVisibility(animate = true)
                }
            }
        }
        pendingResult.deliver()
        return root
    }

    fun detach() {
        rememberPage()
        mounted = false
        val closing = entryDialog
        entryDialog = null
        closing?.dismiss()
        activity.dismissMessage()
        dismissQuickSheetForDetach()
        dismissQuickPasswordDialog()
        dismissPendingExternalDialog()
        promptedPendingFile = null
        if (::root.isInitialized) {
            rootLayoutListener?.let(root::removeOnLayoutChangeListener)
            ViewCompat.setOnApplyWindowInsetsListener(root, null)
        }
        rootLayoutListener = null
        if (::navigationCapsule.isInitialized) {
            navigationCapsule.animate().cancel()
            capsuleSlide.snapTo(0f)
            capsuleLayoutListener?.let(navigationCapsule::removeOnLayoutChangeListener)
        }
        capsuleLayoutListener = null
        moreMenuItem = null
        releasePage()
        if (::page.isInitialized) page.removeAllViews()
    }

    fun resume() { if (mounted) model.refreshRecent() }

    fun returnToMore() {
        navState = navState.returnToMore()
    }

    fun snackbarAnchor(): View? =
        if (mounted && capsuleShown && ::navigationCapsule.isInitialized && navigationCapsule.isAttachedToWindow &&
            navigationCapsule.visibility == View.VISIBLE) navigationCapsule else null

    fun handleBack(): Boolean {
        hideKeyboard()
        val previousMore = navState.showingMore
        val next = navState.back() ?: return false
        navState = next
        if (previousMore) {
            ToolboxDiagnostics.event("companion_ui", "more", DiagnosticResult.SUCCESS, "open=false to=${next.tab.name}")
        } else if (!next.managingApps && next.tab == CompanionDestination.CONNECTION) {
            ToolboxDiagnostics.event("companion_ui", "destination", DiagnosticResult.SUCCESS, "destination=CONNECTION")
        }
        renderPage(PageDirection.BACKWARD)
        return true
    }

    private fun openMore() {
        if (navState.showingMore) return
        hideKeyboard()
        val sourceTab = navState.tab
        navState = navState.openMore()
        ToolboxDiagnostics.event("companion_ui", "more", DiagnosticResult.SUCCESS, "open=true from=${sourceTab.name}")
        renderPage(PageDirection.FORWARD)
    }

    private fun select(tab: CompanionDestination) {
        if (!navState.showingMore && !navState.managingApps && navState.tab == tab) return
        hideKeyboard()
        navState = navState.selectTab(tab)
        ToolboxDiagnostics.event("companion_ui", "destination", DiagnosticResult.SUCCESS, "destination=${tab.name}")
        renderPage(PageDirection.LATERAL)
    }

    private fun syncNavigationSelection(animate: Boolean = true) {
        if (!::pillNavRow.isInitialized) return
        if (animate && pillNavRow.isLaidOut && ToolboxMotion.isMotionEnabled(context)) {
            pillNavRow.beginSmoothLayoutChange(durationMs = 200L)
        }
        val activeBg = context.colorOf(R.color.home_m3e_primary)
        val activeFg = context.colorOf(R.color.home_m3e_on_primary)
        val inactiveFg = context.colorOf(R.color.tool_muted)
        val compactPill = context.phoneCompact || pillNavCompactWidth
        val activePadH = context.toolPx(if (compactPill) 14f else 18f)
        val idlePadH = context.toolPx(if (compactPill) 12f else 15f)
        syncingNavigation = true
        try {
            pillNavItems.forEach { (tab, item) ->
                val selected = tab == navState.tab
                item.root.isSelected = selected
                item.root.background = context.face(if (selected) activeBg else Color.TRANSPARENT, 999f)
                item.root.updateTapShape()
                val padH = if (selected) activePadH else idlePadH
                item.root.setPadding(padH, 0, padH, 0)
                item.icon.setImageDrawable(item.glyph.drawable(context, if (selected) activeFg else inactiveFg, 21))
                item.label.setTextColor(activeFg)
                item.label.visibility = if (selected) View.VISIBLE else View.GONE
                item.root.contentDescription = if (selected) "${tab.title}，当前页面" else tab.title
            }
        } finally {
            syncingNavigation = false
        }
    }

    private fun updateCapsuleWidth(availableWidthPx: Int) {
        if (!::pillNavRow.isInitialized) return
        val nextCompact = availableWidthPx < context.toolPx(360f) || context.resources.configuration.fontScale > 1.3f
        if (pillNavCompactWidth != nextCompact) {
            pillNavCompactWidth = nextCompact
            syncNavigationSelection(animate = false)
        }
    }

    private fun updateCapsuleVisibility(animate: Boolean) {
        if (!::navigationCapsule.isInitialized) return
        val showCapsule = CompanionUiPolicy.showsNavigationCapsule(navState.showingMore, navState.managingApps, imeVisible || reopenManual)
        val changed = capsuleShown != showCapsule
        capsuleShown = showCapsule
        applyCapsuleScrollInset()
        if (!changed) return
        if (!showCapsule) activity.dismissMessage()
        val capsule = navigationCapsule
        capsule.animate().cancel()
        val bottomMargin = (capsule.layoutParams as CoordinatorLayout.LayoutParams).bottomMargin
        val hiddenY = (capsule.height + bottomMargin).toFloat()
        val targetY = if (showCapsule) 0f else hiddenY
        val targetAlpha = if (showCapsule) 1f else 0f
        // 隐藏时仍参与测量，旋转或大字模式下再次滑入以当前高度为准。
        fun finish() {
            capsuleSlide.snapTo(targetY)
            capsule.alpha = targetAlpha
            capsule.visibility = if (showCapsule) View.VISIBLE else View.INVISIBLE
        }
        if (!animate || !capsule.isLaidOut || !capsule.isAttachedToWindow || !ToolboxMotion.isMotionEnabled(context)) {
            finish()
            return
        }
        if (capsule.visibility != View.VISIBLE) capsuleSlide.snapTo(hiddenY)
        capsule.visibility = View.VISIBLE
        capsuleSlide.animateTo(targetY, MotionSpring.DEFAULT_SPATIAL)
        capsule.animate().alpha(targetAlpha).setDuration(220L).setInterpolator(ToolboxMotion.STANDARD)
            .withEndAction { if (capsule === navigationCapsule && capsuleShown == showCapsule) finish() }
            .start()
    }

    private fun applyCapsuleScrollInset() {
        val bottomInset = if (capsuleShown) {
            val height = navigationCapsule.height.takeIf { it > 0 } ?: context.dp(56f)
            height + context.toolPx(if (context.phoneCompact) 14f else 18f)
        } else {
            0
        }
        // 限定整个页面的可见区域，滚动时内容和点击区域都在导航胶囊上方。
        if (page.paddingBottom != bottomInset) page.setPadding(0, 0, 0, bottomInset)
    }

    private fun openInstallFromQuickShortcut() {
        if (model.state.value.quickInstall.busy) return
        ToolboxDiagnostics.event("companion_ui", "quick_install_shortcut", DiagnosticResult.SUCCESS, "from=CONNECTION to=INSTALL")
        pendingFocusQuickInstallCard = true
        select(CompanionDestination.INSTALL)
    }

    private fun releasePage() {
        moreSection?.dispose()
        moreSection = null
        wasBusy = false
        bindings.clear()
        installQuickCardHost = null
        connectionScroll = null
        connectionHeader = null; connectionHint = null; devices = null; devicesOnline = null
        localList = null; carList = null; listSummary = null
        recentItems = null; scanItems = null; localItems = emptyList(); carItems = emptyList()
    }

    private fun rememberPage() {
        displayed?.let { (key, view) -> positions.getOrPut(key) { PagePosition() }.remember(view) }
        displayed = null
    }

    private fun renderPage(direction: PageDirection = PageDirection.NONE) {
        rememberPage()
        releasePage()
        moreMenuItem?.isVisible = CompanionUiPolicy.showsMoreAction(navState.showingMore, navState.managingApps)
        syncNavigationSelection(animate = direction == PageDirection.LATERAL)
        if (direction == PageDirection.LATERAL) {
            pillNavItems[navState.tab]?.icon?.pulseSubtle(1.08f)
        }
        toolbar.menu.removeItem(MENU_SEARCH)
        toolbar.menu.removeItem(MENU_REFRESH)
        toolbar.subtitle = null
        toolbar.title = when {
            navState.showingMore -> "更多"
            navState.managingApps -> "车机应用"
            navState.tab == CompanionDestination.CONNECTION -> "手机伴侣"
            navState.tab == CompanionDestination.INSTALL -> "安装到车机"
            else -> "工具"
        }
        toolbar.navigationIcon = null
        toolbar.navigationContentDescription = null
        if (navState.showingMore || navState.managingApps) {
            toolbar.navigationIcon = Glyph.BACK.drawable(context, context.colorOf(R.color.tool_ink))
            toolbar.navigationContentDescription = if (navState.showingMore) "返回${navState.tab.title}" else "返回工具"
        }
        val content = when {
            navState.showingMore -> {
                CompanionMoreSection(activity, updateSettingsState) {
                    if (mounted && !model.state.value.busy) enterPreview()
                }.also { moreSection = it }.view
            }
            navState.tab == CompanionDestination.CONNECTION -> connectionPage().also { connectionScroll = it }
            navState.tab == CompanionDestination.INSTALL -> installPage()
            navState.managingApps -> carAppsPage()
            else -> toolsPage()
        }
        page.transitionPage(content, direction, animate = direction != PageDirection.NONE)
        displayed = navState to content
        if (!pendingFocusQuickInstallCard) positions[navState]?.restore(content)
        updateCapsuleVisibility(animate = direction != PageDirection.NONE)
        update(model.state.value)
        if (!navState.showingMore && navState.tab == CompanionDestination.INSTALL) {
            if (pendingFocusQuickInstallCard) {
                pendingFocusQuickInstallCard = false
                localList?.post {
                    if (mounted && navState.tab == CompanionDestination.INSTALL) {
                        localList?.setSelection(0)
                        installQuickCardHost?.pulseSubtle(1.03f)
                    }
                }
            }
            if (installDetailsExpanded && canOperate(model.state.value) && !model.state.value.localAppsLoaded) model.loadLocalApps()
        } else {
            pendingFocusQuickInstallCard = false
        }
    }

    private fun connectionPage(): ScrollView = context.scroll(context.phoneColumn().apply {
        val header = ConnectionHeader(context)
        connectionHeader = header
        header.onPrimary(::runPrimary)
        phoneItem(header)
        connectionHint = context.caption("", 14f, context.colorOf(R.color.tool_muted)).also { phoneItem(it) }
        devices = column(0).also { phoneItem(it) }
        val title = "一键安装工具箱到车机"
        val shortcut = CompanionRow(
            context, Glyph.BOX, title, "", ::openInstallFromQuickShortcut,
            shortcut = true, iconRes = R.drawable.ic_toolbox
        )
        bindings += { state ->
            shortcut.bind(title, CompanionUiPolicy.quickInstallConnectionSummary(state.session.connected, BuildConfig.VERSION_NAME))
            shortcut.setToolAvailable(!state.quickInstall.busy)
        }
        phoneItem(shortcut)
    }, 600)

    private fun runPrimary(key: Primary) {
        val state = model.state.value
        if (!mounted || key != CompanionUiPolicy.primary(state) || state.quickInstall.busy) return
        ToolboxDiagnostics.event("companion_ui", "primary", DiagnosticResult.START, "action=$key")
        when (key) {
            Primary.SEARCH, Primary.RESCAN -> model.scan()
            Primary.CONNECT -> state.candidates.singleOrNull()?.let { model.connect(it) }
            Primary.CHOOSE -> chooseDevice(state.candidates)
            Primary.RETRY -> {
                val target = state.session.endpoint ?: return
                val recent = state.recent.firstOrNull {
                    it.host == target.host && it.port == target.port && it.mode == state.session.mode
                }
                when {
                    target in state.candidates -> model.connect(target)
                    recent != null -> model.connect(recent)
                    else -> {
                        hostText = target.host
                        portText = target.port.toString()
                        showManualConnectionDialog()
                    }
                }
            }
            Primary.INSTALL -> select(CompanionDestination.INSTALL)
            Primary.CANCEL_SCAN, Primary.CANCEL -> model.disconnect()
            Primary.LEAVING -> Unit
        }
    }

    private fun chooseDevice(options: List<AdbEndpoint>) {
        if (entryDialog != null) return
        showChoiceDialog("选择车机") { dialog ->
            options.forEach { endpoint ->
                phoneItem(candidateRow(endpoint) {
                    dialog.dismiss()
                    connectCandidate(endpoint)
                }, context.toolPx(8f))
            }
        }
    }

    private fun showChoiceDialog(title: String, populate: LinearLayout.(AlertDialog) -> Unit) {
        val rows = column(0)
        val content = CappedDialogRoot(context, "companion_ui").apply {
            scrollContent = ScrollView(context).apply { addView(rows) }
            addView(scrollContent, fillWrap())
        }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(title).setView(content)
            .setNegativeButton("取消", null).create()
        rows.populate(dialog)
        showEntryDialog(dialog)
    }

    private fun candidateRow(endpoint: AdbEndpoint, recommend: Boolean = false, select: () -> Unit): View =
        ToolRowLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            val pad = context.toolPx(12f)
            setPadding(pad, pad, pad, pad)
            background = context.face(context.colorOf(R.color.tool_dialog_card), 16f)
            tap(select)
            minimumHeight = context.toolPx(58f)
            val title = endpoint.name.ifBlank { "深蓝 L06 车机" }
            val hint = QuickCarTargetPolicy.targetHintLabel(endpoint)
            val badge = context.statusBadge(if (recommend) hint else hint.substringBefore(" · "),
                if (hint.startsWith("IPv6")) BadgeTone.ACTIVE else BadgeTone.NEUTRAL)
            addView(ToolIconPlate(context, Glyph.CAR, active = recommend),
                LinearLayout.LayoutParams(context.toolPx(40f), context.toolPx(40f)).apply { marginEnd = pad })
            val info = column(0).apply {
                addView(context.text(title, TextStyles.BodyLarge, TextTone.PRIMARY).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }, fillWrap())
                addView(context.text(endpoint.address, TextStyles.BodySmall, TextTone.SECONDARY).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                }, fillWrap())
            }
            // allow-two-column: 设备名称、地址与网络类型徽章同属一个候选行。
            addView(info, LinearLayout.LayoutParams(0, -2, 1f))
            if (context.phoneCompact || resources.configuration.fontScale > 1.3f) {
                info.addView(badge, LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.toolPx(4f) })
            } else {
                addView(badge, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.toolPx(8f) })
            }
        }

    private fun connectCandidate(endpoint: AdbEndpoint) {
        val current = model.state.value
        if (!mounted || current.busy || endpoint !in current.candidates) return
        revealConnectionStatus()
        model.connect(endpoint)
    }

    private fun bindDevices(state: CompanionState) {
        val group = devices ?: return
        val online = state.session.connected
        if (recentItems != state.recent || scanItems != state.candidates || devicesOnline != online) {
            recentItems = state.recent
            scanItems = state.candidates
            devicesOnline = online
            group.removeAllViews()
            val found = state.candidates.filterNot { online && it.address == state.session.endpoint?.address }
            val history = if (online || found.isNotEmpty()) emptyList() else state.recent
            if (found.isNotEmpty() || history.isNotEmpty()) {
                val title = if (found.isNotEmpty()) "搜索结果" else "最近设备"
                group.phoneItem(context.caption(title, 14f, context.colorOf(R.color.tool_primary), true))
            }
            fun row(icon: Glyph, title: String, detail: String, last: Boolean, liveIcon: Boolean = false, onTap: () -> Unit) {
                val first = group.getChildAt(group.childCount - 1) !is CompanionRow
                group.phoneItem(CompanionRow(context, icon, title, detail, onTap, first, last, liveIcon = liveIcon),
                    if (first) context.phoneGap else context.toolPx(4f))
            }
            found.forEach { endpoint ->
                row(Glyph.CAR, endpoint.name.ifBlank { "车机" }, endpoint.address, false, liveIcon = true) { connectCandidate(endpoint) }
            }
            history.forEach { device ->
                row(Glyph.CAR, device.label.ifBlank { "上次连接的车机" }, AdbEndpoint(device.host, device.port).address, false, liveIcon = online) {
                    val now = model.state.value
                    if (mounted && CompanionUiPolicy.entry(now) == Entry.GUIDE && device in now.recent) {
                        revealConnectionStatus()
                        model.connect(device)
                    }
                }
            }
            if (online) {
                row(Glyph.LINK, "断开连接", "", false) { if (canOperate(model.state.value)) model.disconnect() }
                row(Glyph.SEARCH, "搜索其他车机", "", true) {
                    if (canOperate(model.state.value)) { revealConnectionStatus(); model.scan() }
                }
            } else {
                row(Glyph.TUNE, "手动输入地址", "支持 IPv4 与 IPv6", true, onTap = ::showManualConnectionDialog)
            }
        }
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child.isClickable) child.setToolAvailable(CompanionUiPolicy.entry(state) != Entry.WAIT)
        }
    }

    private fun showEntryDialog(dialog: AlertDialog) {
        entryDialog = dialog
        dialog.setOnDismissListener {
            if (entryDialog === dialog) {
                entryDialog = null
                reopenManual = false
                if (mounted) updateCapsuleVisibility(animate = true)
            }
        }
        dialog.show()
        activity.fitDialogWindow(dialog)
    }

    private fun showManualConnectionDialog() {
        if (!mounted || entryDialog != null || CompanionUiPolicy.entry(model.state.value) != Entry.GUIDE ||
            activity.isFinishing || activity.isDestroyed) return
        val form = column(0).apply {
            setPadding(context.dp(20f), context.dp(8f), context.dp(20f), 0)
        }
        val host = context.input(form, "车机地址", hostText, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) { hostText = it }
        val port = context.input(form, "连接端口", portText, InputType.TYPE_CLASS_NUMBER) { portText = it }
        host.imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        port.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        listOf(host, port).forEach { field ->
            field.isSaveEnabled = false
            field.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        form.addView(context.caption("请填写连接端口，配对端口不能用于直连。", 14f, context.colorOf(R.color.tool_muted)))
        val dialog = MaterialAlertDialogBuilder(context).setTitle("手动连接")
            .setView(context.cappedScroll(320f, form))
            .setNegativeButton("取消", null).setPositiveButton("连接", null).create()
        reopenManual = true
        updateCapsuleVisibility(animate = true)
        ToolboxDiagnostics.event("companion_ui", "manual_entry", DiagnosticResult.START, "open=true")
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!mounted || CompanionUiPolicy.entry(model.state.value) != Entry.GUIDE) return@setOnClickListener
                val target = CompanionUiPolicy.manualTarget(hostText, portText)
                val badHost = !CompanionUiPolicy.validHost(target)
                val badPort = target.port !in 1..65535
                (host.parent.parent as TextInputLayout).error = if (badHost) "请输入有效的 IPv4 或 IPv6 地址" else null
                (port.parent.parent as TextInputLayout).error = if (badPort) "请输入 1–65535 的端口" else null
                if (badHost || badPort) {
                    (if (badHost) host else port).requestFocus()
                    ToolboxDiagnostics.event("companion_ui", "manual_entry", DiagnosticResult.FAILURE,
                        if (badHost) "reason=invalid_address" else "reason=invalid_port")
                    return@setOnClickListener
                }
                dialog.dismiss()
                revealConnectionStatus()
                model.connect(hostText, portText)
            }
        }
        showEntryDialog(dialog)
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    private fun installPage(): View = ListView(context).apply {
        selector = ColorDrawable(Color.TRANSPARENT)
        divider = null
        dividerHeight = context.toolPx(4f)
        clipToPadding = false
        addHeaderView(installHeader(), null, false)
        adapter = AppRows(context)
        setOnItemClickListener { _, view, position, _ ->
            if (!installDetailsExpanded || !requireCarOperation()) return@setOnItemClickListener
            localItems.getOrNull(position - headerViewsCount)?.takeIf { it.packageName == view.tag }?.let { app ->
                val count = app.splitSourceDirs.size + 1
                confirm("安装 " + app.name, app.packageName + "\n将此应用安装到已连接的车机，共 $count 个 APK。已有应用需使用兼容的签名。") { model.install(app) }
            }
        }
        localList = this
    }

    private fun installHeader(): View = context.phoneColumn().apply {
        val onPriC = context.colorOf(R.color.tool_on_container)
        val quickCard = column(18).apply {
            val headRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isBaselineAligned = false
                addView(
                    context.iconPlate(
                        R.drawable.ic_toolbox, 42f, 24f, 999f,
                        backgroundColor = R.color.home_m3e_primary,
                        iconTint = R.color.home_m3e_on_primary
                    ),
                    LinearLayout.LayoutParams(context.toolPx(42f), context.toolPx(42f)).apply {
                        marginEnd = context.toolPx(12f)
                    }
                )
                val titleCol = column(0).apply {
                    addView(context.caption("一键安装工具箱", 18.5f, onPriC, true))
                }
                addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
            }
            addView(headRow, fillWrap())
            val description = context.caption("", 14f, onPriC).apply { alpha = 0.86f }
            phoneItem(description, context.toolPx(10f))
            val start = context.toolButton("安装到车机", Glyph.INSTALL, ButtonStyle.FILLED) {
                if (CompanionUiPolicy.canStartQuickInstall(model.state.value)) model.startQuickCarInstall()
            }
            start.textSize = 16f
            phoneItem(start, context.toolPx(12f))
            bindings += { state ->
                start.setToolAvailable(CompanionUiPolicy.canStartQuickInstall(state))
                description.text = CompanionUiPolicy.quickInstallCardDescription(state.session.connected, BuildConfig.VERSION_NAME)
                start.contentDescription = CompanionUiPolicy.quickInstallCardActionLabel(state.session.connected)
            }
        }
        installQuickCardHost = context.card(quickCard).apply {
            radius = context.toolPx(32f).toFloat()
            setCardBackgroundColor(context.colorOf(R.color.tool_container))
        }.also { phoneItem(it) }

        val file = CompanionRow(context, Glyph.FILE, "选择 APK 文件", "支持分片安装", {
            if (requireCarOperation()) launchPicker { pickApks.launch(ApkFileNamingPolicy.PICKER_MIME_TYPES) }
        }, last = false)
        phoneItem(file)
        val details = column(14).apply {
            background = context.face(context.colorOf(R.color.tool_panel), 8f, 8f, 30f, 30f)
        }
        val hint = "搜索、刷新或显示系统应用"
        val local = CompanionRow(context, Glyph.APP, "本机应用", hint, {
            if (requireCarOperation()) {
                installDetailsExpanded = !installDetailsExpanded
                hideKeyboard()
                update(model.state.value)
                if (installDetailsExpanded && !model.state.value.localAppsLoaded) model.loadLocalApps()
                ToolboxDiagnostics.event("companion_ui", "local_details", DiagnosticResult.SUCCESS, "expanded=$installDetailsExpanded")
            }
        }, first = false, last = !installDetailsExpanded)
        phoneItem(local, context.toolPx(4f))
        val refresh = context.button("刷新", ButtonStyle.TEXT) { if (requireCarOperation()) model.loadLocalApps() }
        context.addCardHeader(details, "本机应用", refresh, TextStyles.TitleMedium)
        context.input(details, "应用名或包名", localQuery) { localQuery = it; updateLocalList(model.state.value) }
        details.addView(context.materialSwitch("显示系统应用", includeSystem) { checked ->
            includeSystem = checked
            updateLocalList(model.state.value)
        }, fillWrap())
        listSummary = context.caption("", 14f, context.colorOf(R.color.tool_muted)).also { details.addView(it, fillWrap()) }
        phoneItem(details, context.toolPx(4f))
        bindings += { state ->
            if (!state.session.connected) installDetailsExpanded = false
            local.bind("本机应用", hint, installDetailsExpanded)
            val target = if (installDetailsExpanded) View.VISIBLE else View.GONE
            if (details.visibility != target) {
                beginSmoothLayoutChange(200L)
                local.corners(first = false, last = !installDetailsExpanded)
                details.visibility = target
            }
            refresh.setToolAvailable(canOperate(state) && !state.localAppsLoading)
            file.setToolAvailable(CompanionUiPolicy.entry(state) != Entry.WAIT)
            local.setToolAvailable(file.isEnabled)
        }
    }

    private fun toolsPage(): View = context.scroll(context.phoneColumn().apply {
        val tileGap = context.toolPx(10f)
        val singleColumn = context.resources.configuration.fontScale >= 1.5f

        fun buildTile(
            icon: Glyph,
            title: String,
            detail: String,
            tertiaryCard: Boolean = false,
            liveIcon: Boolean = false,
            invoke: () -> Unit
        ): View {
            val bgRes = if (tertiaryCard) R.color.home_m3e_tertiary_container else R.color.tool_panel
            val fgRes = if (tertiaryCard) R.color.home_m3e_on_tertiary_container else R.color.tool_ink
            val subRes = if (tertiaryCard) R.color.home_m3e_on_tertiary_container else R.color.tool_muted
            val plateSize = context.toolPx(44f)
            val plate: View = if (tertiaryCard) {
                FrameLayout(context).apply {
                    background = context.face(context.colorOf(R.color.home_m3e_tertiary_active), 999f)
                    val iconPx = context.toolPx(22f)
                    addView(ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER
                        setImageDrawable(icon.drawable(context, context.colorOf(R.color.home_m3e_on_tertiary_active), 22))
                    }, FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER))
                }
            } else {
                ToolIconPlate(context, icon, active = !liveIcon, live = liveIcon, circle = true)
            }
            val tile = ToolRowLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.TOP or Gravity.START
                background = context.face(context.colorOf(bgRes), 30f)
                val pad = context.toolPx(16f)
                setPadding(pad, pad, pad, pad)
                minimumHeight = context.toolPx(if (context.phoneCompact) 118f else 132f)
                contentDescription = "$title，$detail"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                addView(plate, LinearLayout.LayoutParams(plateSize, plateSize))
                addView(context.caption(title, 15.5f, context.colorOf(fgRes), true).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(14f) })
                addView(context.caption(detail, 12.5f, context.colorOf(subRes)).apply {
                    if (tertiaryCard) alpha = 0.84f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.toolPx(4f) })
                tap { if (requireCarOperation()) invoke() }
            }
            bindings += { tile.setToolAvailable(CompanionUiPolicy.entry(it) != Entry.WAIT) }
            return tile
        }

        val tiles = listOf(
            buildTile(Glyph.FILE, "传送文件", "同名文件保留两份") {
                launchPicker { pickFile.launch(arrayOf("*/*")) }
            },
            buildTile(Glyph.SCREEN, "截取车机屏幕", "可保存到手机", tertiaryCard = true) {
                model.screenshot()
            },
            buildTile(Glyph.APP, "车机应用管理", "启动、停止或卸载") {
                navState = navState.openCarApps()
                renderPage(PageDirection.FORWARD)
                model.loadCarApps()
            },
            buildTile(Glyph.BOOT, "激活 Shizuku", "需已在车机安装", liveIcon = true) {
                confirm("激活车机 Shizuku", "将通过当前连接启动车机上的 Shizuku 服务。") { model.activateShizuku() }
            }
        )
        if (singleColumn) {
            tiles.forEach { phoneItem(it, tileGap) }
        } else {
            tiles.chunked(2).forEach { pair ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    isBaselineAligned = false
                    pair.forEachIndexed { idx, tile ->
                        addView(tile, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                            if (idx > 0) marginStart = tileGap
                        })
                    }
                }
                phoneItem(row, tileGap)
            }
        }
        val save = context.toolButton("保存截屏到手机", Glyph.INSTALL, ButtonStyle.TONAL) {
            launchPicker { saveScreenshot.launch("深蓝L06-车机截屏.png") }
        }
        phoneItem(save)
        bindings += {
            save.visibility = if (it.screenshot != null) View.VISIBLE else View.GONE
            save.setToolAvailable(!it.busy)
        }
    }, 600)

    private fun carAppsPage(): View = ListView(context).apply {
        selector = ColorDrawable(Color.TRANSPARENT)
        divider = null
        dividerHeight = context.toolPx(4f)
        clipToPadding = false
        val header = context.phoneColumn().apply { setPadding(context.phoneInset, 0, context.phoneInset, 0) }
        val search = column(12).apply {
            background = context.face(context.colorOf(R.color.tool_panel), 32f)
        }
        val input = context.input(search, "应用名或包名", carQuery) { carQuery = it; updateCarList(model.state.value) }
        search.visibility = if (searchExpanded) View.VISIBLE else View.GONE
        header.addView(search, fillWrap())
        listSummary = context.caption("", 14f, context.colorOf(R.color.tool_muted)).also { header.addView(it, fillWrap()) }
        fun action(id: Int, title: String, glyph: Glyph, click: () -> Unit) = toolbar.menu.add(0, id, 0, title).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            icon = glyph.drawable(context, context.colorOf(R.color.tool_ink))
            MenuItemCompat.setContentDescription(this, title)
            setOnMenuItemClickListener { click(); true }
        }
        action(MENU_SEARCH, "搜索车机应用", Glyph.SEARCH) {
            header.beginSmoothLayoutChange(200L)
            searchExpanded = !searchExpanded
            if (!searchExpanded) { hideKeyboard(); input.text?.clear() }
            search.visibility = if (searchExpanded) View.VISIBLE else View.GONE
            setSelection(0)
            if (searchExpanded) input.post {
                if (input.isShown && input.requestFocus()) WindowCompat.getInsetsController(activity.window, input).show(WindowInsetsCompat.Type.ime())
            }
        }
        val refresh = action(MENU_REFRESH, "刷新车机应用", Glyph.RETRY) { if (requireCarOperation()) model.loadCarApps() }
        bindings += { refresh.isEnabled = CompanionUiPolicy.entry(it) != Entry.WAIT }
        addHeaderView(header, null, false)
        adapter = AppRows(context)
        setOnItemClickListener { _, view, position, _ ->
            if (!requireCarOperation()) return@setOnItemClickListener
            carItems.getOrNull(position - headerViewsCount)?.takeIf { it.packageName == view.tag }?.let(model::openApp)
        }
        setOnItemLongClickListener { _, view, position, _ ->
            val app = carItems.getOrNull(position - headerViewsCount) ?: return@setOnItemLongClickListener false
            if (app.packageName == view.tag && requireCarOperation()) showCarAppActions(app)
            true
        }
        carList = this
    }

    private fun update(state: CompanionState) {
        val status = state.status()
        val hideRedundantInstallStatus = navState.tab == CompanionDestination.INSTALL &&
            !navState.showingMore && !state.busy &&
            state.session.phase != RemoteSessionPhase.ERROR && state.message.isBlank()
        val showStatus = CompanionUiPolicy.showsStatusArea(navState.tab, navState.showingMore, state.busy) &&
            !hideRedundantInstallStatus &&
            !(navState.managingApps && state.carAppsLoaded && state.session.connected && !state.busy &&
                state.message == "车机应用已刷新")
        statusArea.visibility = if (showStatus) View.VISIBLE else View.GONE
        if (showStatus) {
            val detail = if (state.message.isNotBlank()) status.message else ""
            val value = when {
                detail.isNotBlank() -> listOf(status.title, detail).distinct().joinToString(" · ")
                state.session.connected -> "已连接深蓝 L06"
                CompanionUiPolicy.entry(state) == Entry.WAIT -> status.title
                navState.tab == CompanionDestination.INSTALL -> "未连接 · 一键安装可先搜索车机"
                else -> "请先连接车机"
            }
            if (statusText.text != value) {
                statusText.text = value
                statusArea.scrollTo(0, 0)
            }
        }
        CompanionUiPolicy.completedTaskMessage(navState.showingMore, wasBusy, state)?.let(activity::showMessage)
        wasBusy = state.busy
        moreSection?.bind(state)
        progress.isIndeterminate = state.progress == null
        val pageBusy = state.action != null || (state.session.operationBusy && !state.quickInstall.visible)
        val showProgress = pageBusy || (localList != null && installDetailsExpanded && state.localAppsLoading)
        progressRow?.visibility = if (showProgress) View.VISIBLE else View.GONE
        state.progress?.let { progress.setProgressCompat(it, true) }
        progressPercent?.apply {
            text = CompanionUiPolicy.progressLabel(state.progress)
            visibility = if (state.progress == null) View.GONE else View.VISIBLE
        }
        connectionHeader?.bind(state, status)
        connectionHint?.apply {
            text = status.hint
            visibility = if (status.hint.isBlank()) View.GONE else View.VISIBLE
        }
        bindings.forEach { bind -> bind(state) }
        bindDevices(state)
        updateLocalList(state)
        updateCarList(state)
        syncQuickInstallSheet(state)
        maybePromptPendingExternalApk(state)
    }

    fun isCarConnected(): Boolean = model.state.value.session.connected

    fun installExternalApkToCar(stagedFile: File, displayName: String, sizeBytes: Long) {
        val current = model.state.value
        if (canOperate(current) && !current.quickInstall.busy) {
            if (navState.showingMore || navState.managingApps || navState.tab != CompanionDestination.INSTALL) {
                select(CompanionDestination.INSTALL)
            }
            model.installExternalApkFile(stagedFile, displayName)
        } else {
            model.stagePendingExternalApk(stagedFile, displayName, sizeBytes)
            if (navState.showingMore || navState.managingApps || navState.tab != CompanionDestination.CONNECTION) {
                select(CompanionDestination.CONNECTION)
            }
            activity.showMessage("已暂存外部安装包，连上车机后将自动提示安装")
        }
    }

    private fun dismissPendingExternalDialog() {
        pendingExternalDialog?.dismiss()
        pendingExternalDialog = null
    }

    private fun maybePromptPendingExternalApk(state: CompanionState) {
        val pending = state.pendingExternalApk ?: run {
            promptedPendingFile = null
            return
        }
        if (!mounted || activity.isFinishing || activity.isDestroyed) return
        if (!state.session.connected || state.busy || state.quickInstall.busy) return
        if (promptedPendingFile == pending.file || pendingExternalDialog?.isShowing == true) return
        promptedPendingFile = pending.file
        fun declinePending() {
            if (model.state.value.pendingExternalApk !== pending) return
            promptedPendingFile = null
            model.clearPendingExternalApk()
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("安装已暂存的外部安装包")
            .setMessage("车机已连接，是否立即将「${pending.displayName}」（${size(pending.sizeBytes)}）安装到车机？")
            .setPositiveButton("立即安装") { _, _ ->
                if (!mounted || model.state.value.pendingExternalApk !== pending) return@setPositiveButton
                if (!canOperate(model.state.value) || model.state.value.quickInstall.busy) {
                    promptedPendingFile = null
                    activity.showMessage("车机暂不可用，已保留安装包")
                    return@setPositiveButton
                }
                select(CompanionDestination.INSTALL)
                model.installPendingExternalApk()
            }
            .setNegativeButton("暂不安装") { _, _ -> declinePending() }
            .setOnCancelListener { declinePending() }
            .create()
        dialog.setOnDismissListener {
            if (pendingExternalDialog === dialog) {
                pendingExternalDialog = null
                if (model.state.value.pendingExternalApk !== pending) maybePromptPendingExternalApk(model.state.value)
            }
        }
        pendingExternalDialog = dialog
        dialog.show()
        activity.fitDialogWindow(dialog)
    }

    private fun syncQuickInstallSheet(state: CompanionState) {
        val quick = state.quickInstall
        if (!quick.visible) {
            dismissQuickSheetForDetach()
            dismissQuickPasswordDialog()
            return
        }
        if (activity.isFinishing || activity.isDestroyed) return
        if (quickSheet == null) {
            createQuickInstallSheet()
        }
        val dialog = quickSheet ?: return
        val canDismiss = CompanionUiPolicy.canDismissQuickInstallSheet(quick)
        dialog.setCancelable(canDismiss)
        dialog.setCanceledOnTouchOutside(canDismiss)
        quickSheetBehavior?.isDraggable = canDismiss

        val stageChanged = !hasRenderedQuickSheetState ||
            renderedQuickStage != quick.stage ||
            renderedQuickCancelling != quick.cancelling ||
            renderedQuickReused != quick.reusedConnection ||
            renderedQuickCommandPending != quick.commandPending
        if (stageChanged) {
            hasRenderedQuickSheetState = true
            renderedQuickStage = quick.stage
            renderedQuickCancelling = quick.cancelling
            renderedQuickReused = quick.reusedConnection
            renderedQuickCommandPending = quick.commandPending
            renderQuickInstallSheetContent(quick)
        }

        val stage = quick.stage
        if (stage is QuickCarInstallStage.PasswordRequired && !quick.cancelling && !quick.commandPending) {
            showQuickPasswordDialog(stage)
        } else {
            dismissQuickPasswordDialog()
        }
    }

    private fun createQuickInstallSheet() {
        val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Deepal_BottomSheetDialog)
        val sheetContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20f), context.dp(12f), context.dp(20f), context.dp(24f))
        }
        val handle = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = context.dp(999f).toFloat()
                setColor(context.colorOf(R.color.tool_outline))
                alpha = 102 // 40%
            }
        }
        sheetContent.addView(handle, LinearLayout.LayoutParams(context.toolPx(36f), context.toolPx(4f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = context.dp(14f)
        })
        val badge = context.statusBadge("准备中", BadgeTone.ACTIVE).also { quickSheetBadge = it }
        context.addCardHeader(sheetContent, "一键安装工具箱到车机", badge, titleAppearance = TextStyles.TitleMedium)
        context.addSpace(sheetContent, 12)

        val statusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val spinner = context.circularProgress(22f, 2.5f).also { quickSheetSpinner = it }
        statusRow.addView(spinner, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = context.dp(12f) })
        val messageView = context.text("", TextStyles.BodyMedium, TextTone.PRIMARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }.also { quickSheetMessage = it }
        // allow-two-column: 加载圆环与阶段文案同行排布，不是双列面板
        statusRow.addView(messageView, LinearLayout.LayoutParams(0, -2, 1f))
        sheetContent.addView(statusRow, fillWrap())
        context.addSpace(sheetContent, 12)

        val bar = context.mdProgressBar().apply {
            showAnimationBehavior = LinearProgressIndicator.SHOW_NONE
            hideAnimationBehavior = LinearProgressIndicator.HIDE_NONE
        }.also { quickSheetProgress = it }
        val barPercent = context.text("", TextStyles.LabelMedium, TextTone.SECONDARY).apply {
            gravity = Gravity.CENTER_VERTICAL
            minWidth = context.dp(44f)
            textAlignment = View.TEXT_ALIGNMENT_VIEW_END
            visibility = View.GONE
        }.also { quickSheetPercent = it }
        val barRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // allow-two-column: 进度条与百分比文字同行排布，不是双列面板
            addView(bar, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = context.dp(12f) })
            addView(barPercent, LinearLayout.LayoutParams(-2, -2))
        }
        sheetContent.addView(barRow, fillWrap())

        val candidates = column(0).also { quickSheetCandidates = it }
        sheetContent.addView(candidates, fillWrap().apply { topMargin = context.dp(12f) })

        val actions = column(0).also { quickSheetActions = it }
        sheetContent.addView(actions, fillWrap().apply { topMargin = context.dp(8f) })

        val scroll = NestedScrollView(context).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isVerticalScrollBarEnabled = true
            addView(sheetContent, ViewGroup.LayoutParams(-1, -2))
        }
        dialog.setContentView(scroll)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return@setOnShowListener
            @Suppress("DEPRECATION")
            dialog.window?.navigationBarColor = context.colorOf(R.color.tool_panel)
            val behavior = BottomSheetBehavior.from(sheet)
            quickSheetBehavior = behavior
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
            behavior.isDraggable = CompanionUiPolicy.canDismissQuickInstallSheet(model.state.value.quickInstall)
        }
        dialog.setOnDismissListener {
            if (quickSheet === dialog) {
                clearQuickSheetRefs()
                model.dismissQuickCarInstall()
            }
        }
        quickSheet = dialog
        hasRenderedQuickSheetState = false
        dialog.show()
    }

    private fun renderQuickInstallSheetContent(quick: CompanionQuickInstallState) {
        val stage = quick.stage
        val uiState = stage?.let { QuickCarInstallUiPolicy.resolve(it, quick.reusedConnection) }
        val badgeText = QuickCarInstallUiPolicy.resolveQuickBadge(stage, quick.cancelling, quick.reusedConnection)
        val badgeTone = when {
            quick.cancelling -> BadgeTone.NEUTRAL
            stage is QuickCarInstallStage.Succeeded -> BadgeTone.SUCCESS
            stage is QuickCarInstallStage.MultipleCandidates || stage is QuickCarInstallStage.AwaitingCarAuth ||
                stage is QuickCarInstallStage.PasswordRequired -> BadgeTone.WARNING
            stage is QuickCarInstallStage.MissingNetwork || stage is QuickCarInstallStage.NoDeviceFound ||
                stage is QuickCarInstallStage.Failed -> BadgeTone.ERROR
            stage is QuickCarInstallStage.Cancelled -> BadgeTone.NEUTRAL
            else -> BadgeTone.ACTIVE
        }
        quickSheetBadge?.updateBadge(badgeText, badgeTone)

        val messageText = when {
            quick.cancelling -> "正在取消一键安装，请稍候…"
            quick.commandPending && stage is QuickCarInstallStage.PasswordRequired -> "正在验证输入的调试密码…"
            quick.commandPending && stage is QuickCarInstallStage.MultipleCandidates -> "正在连接选中的车机…"
            uiState != null -> uiState.message
            else -> "正在准备一键安装…"
        }
        quickSheetMessage?.setTextAnimated(messageText)

        val showBusy = quick.cancelling || quick.commandPending || (uiState?.busy ?: true)
        val showSpinner = showBusy && uiState?.allowTargetSelection != true && stage !is QuickCarInstallStage.PasswordRequired
        quickSheetSpinner?.visibility = if (showSpinner) View.VISIBLE else View.GONE

        quickSheetProgress?.let { bar ->
            val percentView = quickSheetPercent
            when {
                quick.cancelling || quick.commandPending -> setQuickProgressIndeterminate(bar)
                uiState == null -> setQuickProgressIndeterminate(bar)
                uiState.progressMode == QuickCarProgressMode.HIDDEN -> {
                    bar.visibility = View.GONE
                    percentView?.visibility = View.GONE
                }
                uiState.progressMode == QuickCarProgressMode.INDETERMINATE -> setQuickProgressIndeterminate(bar)
                else -> {
                    bar.visibility = View.VISIBLE
                    bar.setProgressCompat(uiState.percent, true)
                    percentView?.text = CompanionUiPolicy.progressLabel(uiState.percent)
                    percentView?.visibility = View.VISIBLE
                }
            }
        }

        val currentCandidates = (stage as? QuickCarInstallStage.MultipleCandidates)?.candidates?.takeIf { !quick.cancelling }
        val candidatesChanged = currentCandidates != renderedQuickCandidates || quick.commandPending != renderedQuickCandidatesBusy
        val noDeviceFound = stage is QuickCarInstallStage.NoDeviceFound
        val actionKey = "${quick.cancelling}|${quick.commandPending}|${uiState?.busy}|${uiState?.succeeded}|" +
            "${uiState?.showNetworkSettings}|${uiState?.retryLabel}|${quick.reusedConnection}|$noDeviceFound"
        if (candidatesChanged || actionKey != renderedQuickActionKey) {
            val sheetContent = quickSheetActions?.parent as? LinearLayout
            sheetContent?.beginSmoothLayoutChange(220L)
        }
        if (candidatesChanged) {
            renderedQuickCandidates = currentCandidates
            renderedQuickCandidatesBusy = quick.commandPending
            quickSheetCandidates?.apply {
                removeAllViews()
                if (currentCandidates != null) {
                    visibility = View.VISIBLE
                    currentCandidates.forEach { endpoint ->
                        val row = candidateRow(endpoint, recommend = true) {
                            model.selectQuickInstallTarget(endpoint)
                        }.apply {
                            isClickable = !quick.commandPending
                            setToolAvailable(!quick.commandPending)
                        }
                        addView(row, fillWrap().apply { bottomMargin = context.dp(8f) })
                    }
                } else {
                    visibility = View.GONE
                }
            }
        }

        if (actionKey != renderedQuickActionKey) {
            renderedQuickActionKey = actionKey
            quickSheetActions?.apply {
                removeAllViews()
                if (quick.cancelling) return@apply
                if (uiState == null || uiState.busy) {
                    val cancelBtn = context.toolButton("取消操作", Glyph.DISMISS, ButtonStyle.OUTLINED) { model.cancelQuickCarInstall() }
                    cancelBtn.setToolAvailable(!quick.commandPending)
                    addView(cancelBtn, fillWrap().apply { topMargin = context.dp(4f) })
                } else {
                    if (uiState.showNetworkSettings) {
                        addView(context.toolButton("打开网络设置", Glyph.WIFI, ButtonStyle.TONAL) {
                            val opened = runCatching { activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }.isSuccess ||
                                runCatching { activity.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }.isSuccess
                            if (!opened) activity.showMessage("无法打开网络设置，请在系统设置中连接 Wi-Fi 或开启个人热点")
                        }, fillWrap().apply { topMargin = context.dp(4f) })
                    }
                    if (uiState.succeeded) {
                        val closeLabel = CompanionUiPolicy.quickInstallSheetCloseLabel(true, quick.reusedConnection)
                        addView(context.toolButton(closeLabel, Glyph.OK, ButtonStyle.FILLED) { model.dismissQuickCarInstall() },
                            fillWrap().apply { topMargin = context.dp(8f) })
                        uiState.retryLabel?.let { label ->
                            addView(context.toolButton(label, Glyph.RETRY, ButtonStyle.OUTLINED) { model.startQuickCarInstall() },
                                fillWrap().apply { topMargin = context.dp(8f) })
                        }
                    } else {
                        uiState.retryLabel?.let { label ->
                            addView(context.toolButton(label, Glyph.RETRY, ButtonStyle.FILLED) { model.startQuickCarInstall() },
                                fillWrap().apply { topMargin = context.dp(8f) })
                        }
                        if (noDeviceFound) {
                            addView(context.toolButton("去「连接」页手动输入", Glyph.LINK, ButtonStyle.TONAL) {
                                model.dismissQuickCarInstall()
                                select(CompanionDestination.CONNECTION)
                                showManualConnectionDialog()
                            }, fillWrap().apply { topMargin = context.dp(8f) })
                        }
                        addView(context.toolButton("关闭", Glyph.DISMISS, ButtonStyle.OUTLINED) { model.dismissQuickCarInstall() },
                            fillWrap().apply { topMargin = context.dp(8f) })
                    }
                }
            }
        }
    }

    private fun setQuickProgressIndeterminate(bar: LinearProgressIndicator) {
        if (bar.visibility == View.VISIBLE && !bar.isIndeterminate) {
            bar.visibility = View.GONE
        }
        bar.isIndeterminate = true
        bar.visibility = View.VISIBLE
        quickSheetPercent?.visibility = View.GONE
    }

    private fun dismissQuickSheetForDetach() {
        val dialog = quickSheet
        clearQuickSheetRefs()
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
    }

    private fun clearQuickSheetRefs() {
        quickSheet = null
        quickSheetBehavior = null
        quickSheetBadge = null
        quickSheetSpinner = null
        quickSheetMessage = null
        quickSheetProgress = null
        quickSheetPercent = null
        quickSheetCandidates = null
        quickSheetActions = null
        hasRenderedQuickSheetState = false
        renderedQuickStage = null
        renderedQuickActionKey = null
        renderedQuickCandidates = null
        renderedQuickCandidatesBusy = false
    }

    private fun dismissQuickPasswordDialog() {
        val dialog = quickPasswordDialog
        quickPasswordDialog = null
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
    }

    private fun showQuickPasswordDialog(stage: QuickCarInstallStage.PasswordRequired) {
        if (quickPasswordDialog?.isShowing == true && quickPasswordRejected == stage.rejectedManual) return
        if (activity.isFinishing || activity.isDestroyed) return
        dismissQuickPasswordDialog()
        quickPasswordRejected = stage.rejectedManual
        val inputContainer = column(0).apply {
            setPaddingRelative(context.dp(24f), context.dp(12f), context.dp(24f), context.dp(4f))
        }
        val input = context.input(
            inputContainer,
            "车机调试密码",
            "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        ) { }
        input.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        input.imeOptions = input.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val dialogView = context.cappedScroll(240f, inputContainer)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("需要车机调试密码")
            .setMessage(QuickCarInstallUiPolicy.resolve(stage).message + "；验证通过前不会上传 APK。")
            .setView(dialogView)
            .setCancelable(false)
            .setNegativeButton("取消", null)
            .setPositiveButton("继续", null)
            .create()
        quickPasswordDialog = dialog
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                input.text?.clear()
                dismissQuickPasswordDialog()
                model.cancelQuickCarInstall()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val editable = input.text
                if (editable.isNullOrEmpty()) {
                    (input.parent?.parent as? TextInputLayout)?.error = "请输入车机调试密码"
                    return@setOnClickListener
                }
                val password = CharArray(editable.length) { editable[it] }
                editable.replace(0, editable.length, "\u0000".repeat(editable.length))
                editable.clear()
                dismissQuickPasswordDialog()
                try {
                    model.submitQuickInstallPassword(password)
                } finally {
                    password.fill('\u0000')
                }
            }
        }
        dialog.setOnDismissListener {
            input.text?.clear()
            if (quickPasswordDialog === dialog) quickPasswordDialog = null
        }
        dialog.show()
        activity.fitDialogWindow(dialog)
    }

    private fun updateLocalList(state: CompanionState) {
        val list = localList ?: return
        val apps = if (installDetailsExpanded && state.session.connected) CompanionUiPolicy.localApps(state.localApps, localQuery, includeSystem) else emptyList()
        if (apps != localItems) {
            localItems = apps
            (list.adapter as android.widget.HeaderViewListAdapter).wrappedAdapter.let { it as AppRows }.setRows(apps.map { app ->
                app.packageName to (app.name to "${app.packageName}\n${size(app.totalSizeBytes)} · ${if (app.isSplit) "分片 APK（${app.splitSourceDirs.size + 1} 个）" else "单个 APK"}")
            })
        }
        listSummary?.text = when {
            state.localAppsLoading -> "正在读取应用…"
            !state.localAppsLoaded -> "未能读取应用，请点击刷新重试。"
            apps.isEmpty() -> "没有匹配的应用，试试其他关键词或显示系统应用。"
            else -> "${apps.size} 个应用 · 点按应用安装，分片将一并发送"
        }
    }

    private fun updateCarList(state: CompanionState) {
        val list = carList ?: return
        val apps = CompanionUiPolicy.carApps(state.carApps, carQuery)
        if (apps != carItems) {
            carItems = apps
            val names = state.carApps.groupingBy { it.label.trim().ifBlank { it.packageName } }.eachCount()
            (list.adapter as android.widget.HeaderViewListAdapter).wrappedAdapter.let { it as AppRows }
                .setRows(apps.map { it.packageName to CompanionUiPolicy.carAppRow(it, names) })
        }
        toolbar.subtitle = if (state.carAppsLoaded) "共 " + apps.size + " 个" else null
        listSummary?.visibility = if (state.carAppsLoaded && apps.isNotEmpty()) View.GONE else View.VISIBLE
        listSummary?.text = when {
            state.action == CompanionAction.CAR_APPS -> "正在读取车机应用…"
            !state.carAppsLoaded -> "尚未读取车机应用"
            apps.isEmpty() -> "没有匹配的车机应用"
            else -> "${apps.size} 个车机应用"
        }
    }

    private fun requireCarOperation(): Boolean {
        if (!mounted || entryDialog != null) return false
        when (CompanionUiPolicy.entry(model.state.value)) {
            Entry.OPERATE -> return true
            Entry.WAIT -> return false
            Entry.GUIDE -> {
                ToolboxDiagnostics.event("companion_ui", "connection_guide", DiagnosticResult.SUCCESS, "from=" + navState.tab.name)
                showEntryDialog(MaterialAlertDialogBuilder(context).setTitle("尚未连接")
                    .setMessage("连接车机后可继续操作。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("去连接") { _, _ -> select(CompanionDestination.CONNECTION) }.create())
                return false
            }
        }
    }

    private fun showCarAppActions(app: CarInstalledApp) {
        val target = model.state.value.session.endpoint
        showChoiceDialog(app.packageName) { dialog ->
            fun action(label: String, glyph: Glyph, destructive: Boolean = false, next: () -> Unit) {
                phoneItem(context.toolButton(label, glyph, ButtonStyle.TEXT) {
                    dialog.dismiss()
                    if (!stillConnected(target) || app !in model.state.value.carApps) return@toolButton
                    next()
                }.apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    iconGravity = MaterialButton.ICON_GRAVITY_START
                    if (destructive) {
                        val warning = context.colorOf(R.color.deepal_error)
                        setTextColor(warning)
                        iconTint = ColorStateList.valueOf(warning)
                    }
                }, context.toolPx(4f))
            }
            action("强行停止", Glyph.DISMISS) {
                confirm("强行停止车机应用", "确定停止 ${app.packageName}？未保存的内容可能丢失。") { model.forceStop(app) }
            }
            action("卸载", Glyph.ALERT, destructive = true) {
                confirm("卸载车机应用", "确定从车机卸载 ${app.packageName}？该应用的数据也会删除。") { model.uninstall(app) }
            }
        }
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        val target = model.state.value.session.endpoint
        val dialog = MaterialAlertDialogBuilder(context).setTitle(title).setMessage(message)
            .setNegativeButton("取消", null).setPositiveButton("继续") { _, _ -> if (stillConnected(target)) action() }.show()
        activity.fitDialogWindow(dialog)
    }

    private fun stillConnected(target: AdbEndpoint?): Boolean {
        if (mounted && CompanionUiPolicy.sameTarget(model.state.value, target)) return true
        activity.showMessage("车机连接已变化或正忙，请重新选择。")
        ToolboxDiagnostics.event("companion_ui", "entry", DiagnosticResult.FAILURE, "reason=target_changed_or_busy")
        return false
    }

    private fun launchPicker(action: () -> Unit) {
        if (pickerTarget != null || !canOperate(model.state.value)) return
        pickerTarget = model.state.value.session.endpoint ?: return
        runCatching(action).onFailure { pickerTarget = null; model.pickerUnavailable() }
    }
    private fun canOperate(state: CompanionState) = !state.busy && CompanionUiPolicy.connection(state.session).canOperate
    private fun column(padding: Int = 16) = context.column(padding)
    private fun fillWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun revealConnectionStatus() {
        hideKeyboard()
        page.clearFocus()
        connectionScroll?.smoothScrollTo(0, 0)
    }

    private fun hideKeyboard() = WindowCompat.getInsetsController(activity.window, page).hide(WindowInsetsCompat.Type.ime())

    private fun size(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(context, bytes)

    private class AppRows(private val context: Context) : BaseAdapter() {
        private var rows = emptyList<Pair<String, Pair<String, String>>>()
        fun setRows(value: List<Pair<String, Pair<String, String>>>) { rows = value; notifyDataSetChanged() }
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val host = recycled as? FrameLayout ?: FrameLayout(context).apply {
                setPadding(context.phoneInset, 0, context.phoneInset, 0)
                addView(CompanionRow(context, Glyph.APP, "", "", null), FrameLayout.LayoutParams(-1, -2))
            }
            val (id, copy) = rows[position]
            host.tag = id
            (host.getChildAt(0) as CompanionRow).apply {
                corners(position == 0, position == rows.lastIndex)
                // 只更新同形的前景涟漪，点击与长按仍由 ListView 分派。
                updateTapShape()
                bind(copy.first, copy.second)
            }
            return host
        }
    }

    private companion object {
        const val MENU_MORE = 1
        const val MENU_SEARCH = 2
        const val MENU_REFRESH = 3
    }
}
