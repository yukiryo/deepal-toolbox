package dev.deepal.toolbox.companion

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.view.MenuItemCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.adb.*
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.tools.UpdateSettingsPanel
import dev.deepal.toolbox.ui.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class CompanionStatus(val title: String, val message: String, val hint: String)

internal fun CompanionState.status(): CompanionStatus {
    val connection = CompanionUiPolicy.connection(session)
    val detail = when {
        action == CompanionAction.SCAN -> message.ifBlank { CompanionUiPolicy.SCAN_PENDING }
        action == CompanionAction.CONNECT && session.operationBusy && session.message.isNotBlank() -> connection.message
        else -> message.ifBlank { connection.message }
    }
    return CompanionStatus(connection.title, detail, connectionHint)
}

class CompanionScreen(private val activity: MainActivity, private val enterPreview: () -> Unit) {
    private val model by lazy { ViewModelProvider(activity)[CompanionViewModel::class.java] }
    private var context: Context = activity
    private var collector: Job? = null
    private var mounted = false
    private var navState = CompanionNavState()
    private val updateSettingsState = UpdateSettingsPanel.State()
    private var moreSection: CompanionMoreSection? = null
    private var wasBusy = false
    private var manualExpanded = false
    private var hostText = ""
    private var portText = "5555"
    private var localQuery = ""
    private var carQuery = ""
    private var includeSystem = false
    private var imeVisible = false
    private var syncingNavigation = false
    private var moreMenuItem: MenuItem? = null
    private var activeScrollContainer: View? = null
    private var capsuleLayoutListener: View.OnLayoutChangeListener? = null
    private var rootLayoutListener: View.OnLayoutChangeListener? = null
    private lateinit var root: CoordinatorLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var navigationCapsule: MaterialCardView
    private lateinit var navigation: BottomNavigationView
    private lateinit var page: FrameLayout
    private lateinit var statusArea: ScrollView
    private lateinit var statusText: MaterialTextView
    private lateinit var progress: LinearProgressIndicator
    private var connectionScroll: ScrollView? = null
    private var connectionTitle: MaterialTextView? = null
    private var connectionMessage: MaterialTextView? = null
    private var connectionHint: MaterialTextView? = null
    private var recentList: LinearLayout? = null
    private var scanList: LinearLayout? = null
    private var localList: ListView? = null
    private var carList: ListView? = null
    private var listSummary: MaterialTextView? = null
    private var localItems: List<LocalInstalledApp> = emptyList()
    private var carItems: List<CarInstalledApp> = emptyList()
    private var recentItems: List<RecentAdbDevice>? = null
    private var scanItems: List<AdbEndpoint>? = null
    private val bindings = mutableListOf<(CompanionState) -> Unit>()

    // 无论首帧是手机还是车机，都在 Activity STARTED 前注册；旋转后无需重新注册。
    private val pickApks = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (mounted && uris.isNotEmpty()) confirm("安装选中的 APK", "将 ${uris.size} 个 APK 安装到已连接的车机。分片应用请同时选择 base APK 和全部分片。") {
            model.installDocuments(uris)
        }
    }
    private val pickFile = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (mounted && uri != null) model.pushDocument(uri)
    }
    private val saveScreenshot = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (mounted && uri != null) model.saveScreenshot(uri)
    }

    fun createView(uiContext: Context): CoordinatorLayout {
        context = uiContext
        mounted = true
        root = CoordinatorLayout(context).apply { setBackgroundColor(context.colorOf(R.color.deepal_surface)) }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        toolbar = MaterialToolbar(context).apply {
            minimumHeight = context.dp(56f)
            setNavigationOnClickListener { handleBack() }
            moreMenuItem = menu.add(0, MENU_MORE, 0, "更多").apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                icon = ContextCompat.getDrawable(context, R.drawable.ic_info)?.mutate()?.apply {
                    setTint(context.colorOf(R.color.deepal_on_surface))
                }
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
        statusText = context.text("", TextStyles.BodyMedium).apply {
            setPadding(context.dp(16f), 0, context.dp(16f), context.dp(8f))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        statusArea = context.cappedScroll(minOf(96f, context.resources.configuration.screenHeightDp / 5f), statusText)
        column.addView(statusArea, fillWrap())
        progress = context.progress()
        column.addView(progress, fillWrap())
        page = FrameLayout(context)
        column.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(column, CoordinatorLayout.LayoutParams(-1, -1))
        val tabColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(context.colorOf(R.color.deepal_on_primary_container), context.colorOf(R.color.deepal_on_surface_variant))
        )
        navigation = BottomNavigationView(context).apply {
            labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
            isItemHorizontalTranslationEnabled = false
            background = null
            elevation = 0f
            setPadding(0, 0, 0, 0)
            minimumHeight = context.dp(64f)
            itemPaddingTop = context.dp(8f)
            itemPaddingBottom = context.dp(8f)
            itemActiveIndicatorColor = ColorStateList.valueOf(context.colorOf(R.color.deepal_primary_container))
            itemIconTintList = tabColors
            itemTextColor = tabColors
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets -> insets }
            CompanionDestination.entries.forEach { tab ->
                menu.add(0, tab.ordinal + 1, tab.ordinal, tab.title).setIcon(when (tab) {
                    CompanionDestination.CONNECTION -> R.drawable.ic_companion_connection
                    CompanionDestination.INSTALL -> R.drawable.ic_adb_install
                    CompanionDestination.TOOLS -> R.drawable.ic_companion_tools
                })
            }
            selectedItemId = navState.tab.ordinal + 1
            setOnItemSelectedListener { item ->
                if (syncingNavigation) return@setOnItemSelectedListener true
                val selected = CompanionDestination.entries[item.itemId - 1]
                if (!navState.showingMore && !navState.managingApps && selected == navState.tab) {
                    return@setOnItemSelectedListener true
                }
                hideKeyboard()
                navState = navState.selectTab(selected)
                ToolboxDiagnostics.event("companion_ui", "destination", DiagnosticResult.SUCCESS, "destination=${selected.name}")
                renderPage(PageDirection.LATERAL)
                true
            }
        }
        updateCapsuleWidth(context.dp(context.resources.configuration.screenWidthDp.toFloat()))
        navigationCapsule = MaterialCardView(context).apply {
            shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(RelativeCornerSize(0.5f)).build()
            setCardBackgroundColor(context.colorOf(R.color.deepal_surface_container_low))
            strokeWidth = context.dp(1f)
            strokeColor = context.colorOf(R.color.deepal_outline_variant)
            cardElevation = context.dp(6f).toFloat()
            maxCardElevation = context.dp(6f).toFloat()
            useCompatPadding = false
            preventCornerOverlap = false
            setContentPadding(context.dp(8f), context.dp(2f), context.dp(8f), context.dp(2f))
            addView(navigation, FrameLayout.LayoutParams(-2, -2))
        }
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
            bottomMargin = context.dp(12f)
            marginStart = context.dp(16f)
            marginEnd = context.dp(16f)
        })
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            if (view.width > 0) updateCapsuleWidth((view.width - bars.left - bars.right).coerceAtLeast(0))
            imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            updateCapsuleVisibility(animate = false)
            WindowInsetsCompat.CONSUMED
        }
        renderPage()
        if (collector == null) collector = activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect { state -> if (mounted) update(state) }
            }
        }
        return root
    }

    fun detach() {
        mounted = false
        activity.dismissMessage()
        if (::root.isInitialized) {
            rootLayoutListener?.let(root::removeOnLayoutChangeListener)
        }
        rootLayoutListener = null
        if (::navigationCapsule.isInitialized) {
            capsuleLayoutListener?.let(navigationCapsule::removeOnLayoutChangeListener)
        }
        capsuleLayoutListener = null
        activeScrollContainer = null
        moreMenuItem = null
        releasePage()
        if (::page.isInitialized) page.removeAllViews()
    }

    fun resume() { if (mounted) model.refreshRecent() }

    fun returnToMore() {
        navState = navState.returnToMore()
    }

    fun snackbarAnchor(): View? =
        if (mounted && ::navigationCapsule.isInitialized && navigationCapsule.isAttachedToWindow &&
            navigationCapsule.visibility == View.VISIBLE) navigationCapsule else null

    fun handleBack(): Boolean {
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

    private fun syncNavigationSelection() {
        if (!::navigation.isInitialized) return
        val targetId = navState.tab.ordinal + 1
        if (navigation.selectedItemId == targetId) return
        syncingNavigation = true
        try {
            navigation.selectedItemId = targetId
        } finally {
            syncingNavigation = false
        }
    }

    private fun updateCapsuleWidth(availableWidthPx: Int) {
        if (!::navigation.isInitialized) return
        val maxCompact = (availableWidthPx - context.dp(48f)).coerceAtLeast(0)
        val target = minOf(context.dp(264f), maxCompact)
        if (navigation.minimumWidth != target) navigation.minimumWidth = target
    }

    private fun updateCapsuleVisibility(animate: Boolean) {
        if (!::navigationCapsule.isInitialized) return
        val showCapsule = CompanionUiPolicy.showsNavigationCapsule(navState.showingMore, navState.managingApps, imeVisible)
        if (navigationCapsule.visibility == View.VISIBLE && !showCapsule) {
            activity.dismissMessage()
        }
        if (animate && ::root.isInitialized && navigationCapsule.isLaidOut) {
            navigationCapsule.setVisibilityAnimated(showCapsule, root)
        } else {
            val target = if (showCapsule) View.VISIBLE else View.GONE
            if (navigationCapsule.visibility != target) navigationCapsule.visibility = target
        }
        applyCapsuleScrollInset()
    }

    private fun applyCapsuleScrollInset() {
        val container = activeScrollContainer ?: return
        val showCapsule = CompanionUiPolicy.showsNavigationCapsule(navState.showingMore, navState.managingApps, imeVisible)
        val bottomInset = if (showCapsule) {
            val height = if (::navigationCapsule.isInitialized && navigationCapsule.height > 0) navigationCapsule.height else context.dp(68f)
            height + context.dp(12f) + context.dp(16f)
        } else {
            0
        }
        if (container.paddingBottom != bottomInset) {
            container.setPadding(container.paddingLeft, container.paddingTop, container.paddingRight, bottomInset)
        }
    }

    private fun releasePage() {
        moreSection?.dispose()
        moreSection = null
        activeScrollContainer = null
        wasBusy = false
        bindings.clear()
        connectionScroll = null
        connectionTitle = null; connectionMessage = null; connectionHint = null; recentList = null; scanList = null
        localList = null; carList = null; listSummary = null
        recentItems = null; scanItems = null; localItems = emptyList(); carItems = emptyList()
    }

    private fun renderPage(direction: PageDirection = PageDirection.NONE) {
        releasePage()
        moreMenuItem?.isVisible = CompanionUiPolicy.showsMoreAction(navState.showingMore, navState.managingApps)
        syncNavigationSelection()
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
            toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            toolbar.navigationIcon?.setTint(context.colorOf(R.color.deepal_on_surface))
            toolbar.navigationContentDescription = if (navState.showingMore) "返回${navState.tab.title}" else "返回工具"
        }
        val content = when {
            navState.showingMore -> {
                activeScrollContainer = null
                CompanionMoreSection(activity, updateSettingsState) {
                    if (mounted && !model.state.value.busy) enterPreview()
                }.also { moreSection = it }.view
            }
            navState.tab == CompanionDestination.CONNECTION -> connectionPage().also {
                connectionScroll = it
                activeScrollContainer = it
            }
            navState.tab == CompanionDestination.INSTALL -> installPage().also { activeScrollContainer = it }
            navState.managingApps -> carAppsPage().also { activeScrollContainer = it }
            else -> toolsPage().also { activeScrollContainer = it }
        }
        page.transitionPage(content, direction, animate = direction != PageDirection.NONE)
        updateCapsuleVisibility(animate = direction != PageDirection.NONE)
        update(model.state.value)
        if (!navState.showingMore && navState.tab == CompanionDestination.INSTALL && !model.state.value.localAppsLoaded) {
            model.loadLocalApps()
        }
    }

    private fun connectionPage(): ScrollView = context.scroll(column().apply {
        val status = column(18).apply {
            val row = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(context.iconPlate(R.drawable.ic_companion_connection,
                backgroundColor = R.color.deepal_surface_container_lowest, iconTint = R.color.deepal_primary))
            connectionTitle = context.text("", TextStyles.HeadlineSmall, TextTone.ON_PRIMARY_CONTAINER).also {
                row.addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = context.dp(12f) })
            }
            addView(row, fillWrap())
            context.addSpace(this, 12)
            connectionMessage = context.text("", TextStyles.BodyLarge, TextTone.ON_PRIMARY_CONTAINER).also {
                it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                addView(it, fillWrap())
            }
            connectionHint = context.text("", TextStyles.BodyMedium, TextTone.ON_PRIMARY_CONTAINER).also {
                addView(it, fillWrap().apply { topMargin = context.dp(6f) })
            }
            context.addSpace(this, 8)
            action("搜索当前网络", visible = { !it.busy && !it.session.connected }) { model.scan() }
            action("去安装应用", visible = ::canOperate) { select(CompanionDestination.INSTALL) }
            val stop = action("断开连接", ButtonStyle.TEXT, enabled = { it.action != CompanionAction.DISCONNECT },
                visible = { it.busy || it.session.connected }) { model.disconnect() }
            bindings += { state ->
                stop.text = when {
                    state.action == CompanionAction.SCAN && !state.session.connected -> "取消搜索"
                    state.busy && state.action != CompanionAction.DISCONNECT -> "取消并断开"
                    else -> "断开连接"
                }
            }
        }
        addView(context.card(status, CardStyle.TONAL), fillWrap())
        scanList = column(0).also { addView(it, fillWrap()) }
        recentList = column(0).also { addView(it, fillWrap()) }
        gap()
        action("搜索其他车机", ButtonStyle.TONAL, visible = ::canOperate) {
            revealConnectionStatus()
            model.scan()
        }
        val manual = column(0).apply {
            context.addSpace(this, 12)
            field("车机地址", hostText, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) { hostText = it }
            field("连接端口", portText, InputType.TYPE_CLASS_NUMBER) { portText = it }
            body("支持 IPv4 或 IPv6。请填写连接端口，配对端口不能用于直连。")
            action("连接车机", enabled = { !it.busy && CompanionUiPolicy.connection(it.session).canConnect }) {
                revealConnectionStatus()
                model.connect(hostText, portText)
            }
        }
        fun manualTitle() = if (manualExpanded) "收起手动连接" else "手动输入地址"
        manual.visibility = if (manualExpanded) View.VISIBLE else View.GONE
        lateinit var expand: MaterialButton
        expand = context.button(manualTitle(), ButtonStyle.OUTLINED) {
            manualExpanded = !manualExpanded
            manual.visibility = if (manualExpanded) View.VISIBLE else View.GONE
            expand.text = manualTitle()
            if (manualExpanded) manual.fadeInShort()
            ToolboxDiagnostics.event("companion_ui", "manual_entry", DiagnosticResult.SUCCESS, "expanded=$manualExpanded")
        }
        expand.setIconResource(R.drawable.ic_expand_more)
        addView(expand, fillWrap())
        addView(manual, fillWrap())
    }, 600)

    private fun installPage(): View = ListView(context).apply {
        divider = null
        clipToPadding = false
        addHeaderView(installHeader(), null, false)
        adapter = AppRows(context)
        setOnItemClickListener { _, _, position, _ ->
            if (!canOperate(model.state.value)) { activity.showMessage("请先在「连接」页连接车机，等待当前操作结束。"); return@setOnItemClickListener }
            localItems.getOrNull(position - headerViewsCount)?.let { app ->
                val count = app.splitSourceDirs.size + 1
                confirm("安装 ${app.name}", "将此应用安装到已连接的车机，共 $count 个 APK。已有应用需使用兼容的签名。") { model.install(app) }
            }
        }
        localList = this
    }

    private fun installHeader(): View = column().apply {
        addView(context.card(column(16).apply {
            addView(context.text("从文件安装", TextStyles.TitleMedium, TextTone.ON_PRIMARY_CONTAINER))
            addView(context.text("可多选 APK。安装分片应用时，请选齐主包和全部分片。", TextStyles.BodyMedium, TextTone.ON_PRIMARY_CONTAINER))
            connectShortcut()
            action("选择 APK 文件", visible = { it.session.connected }, enabled = ::canOperate) {
                launchPicker { pickApks.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }
            }
        }, CardStyle.TONAL), fillWrap())
        gap()
        val refresh = context.button("刷新", ButtonStyle.TEXT) { model.loadLocalApps() }
        bindings += { refresh.isEnabled = !it.localAppsLoading }
        context.addCardHeader(this, "本机应用", refresh, TextStyles.TitleMedium)
        field("应用名或包名", localQuery) { localQuery = it; updateLocalList(model.state.value) }
        addView(context.materialSwitch("显示系统应用", includeSystem) { checked ->
            includeSystem = checked
            updateLocalList(model.state.value)
        }, fillWrap())
        listSummary = context.text("", TextStyles.BodyMedium).also { addView(it, fillWrap()) }
    }

    private fun toolsPage(): View = context.scroll(column().apply {
        heading("车机操作")
        connectShortcut()
        val tools = column(0).apply {
            toolRow("传送文件", "保存到车机 Download 文件夹，同名文件保留两份。", R.drawable.ic_split) {
                launchPicker { pickFile.launch(arrayOf("*/*")) }
            }
            toolRow("截取车机屏幕", "截取后可保存到手机。", R.drawable.ic_landscape) { model.screenshot() }
            action("保存截屏到手机", ButtonStyle.TONAL, visible = { it.screenshot != null }) {
                launchPicker { saveScreenshot.launch("深蓝L06-车机截屏.png") }
            }
            toolRow("车机应用管理", "启动、停止或卸载应用", R.drawable.ic_adb_install) {
                navState = navState.openCarApps()
                renderPage(PageDirection.FORWARD)
                model.loadCarApps()
            }
            toolRow("激活 Shizuku", "需在车机上预先安装 Shizuku。", R.drawable.ic_background) {
                confirm("激活车机 Shizuku", "将通过当前连接启动车机上的 Shizuku 服务。") { model.activateShizuku() }
            }
        }
        addView(context.card(tools), fillWrap().apply { topMargin = context.dp(8f) })
    }, 600)

    private fun carAppsPage(): View = ListView(context).apply {
        divider = null
        clipToPadding = false
        addHeaderView(carAppsHeader(), null, false)
        adapter = AppRows(context)
        setOnItemClickListener { _, _, position, _ ->
            if (!requireCarOperation()) return@setOnItemClickListener
            carItems.getOrNull(position - headerViewsCount)?.let(model::openApp)
        }
        setOnItemLongClickListener { _, _, position, _ ->
            val app = carItems.getOrNull(position - headerViewsCount) ?: return@setOnItemLongClickListener false
            if (requireCarOperation()) showCarAppActions(app)
            true
        }
        carList = this
    }

    private fun carAppsHeader(): View = column().apply {
        connectShortcut()
        body("显示车机用户应用，点击启动，长按可强行停止或卸载。卸载会删除该应用的数据。")
        action("刷新车机应用", ButtonStyle.TONAL, ::canOperate) { model.loadCarApps() }
        field("搜索车机应用包名", carQuery) { carQuery = it; updateCarList(model.state.value) }
        listSummary = context.text("", TextStyles.BodySmall).also { addView(it, fillWrap()) }
    }

    private fun update(state: CompanionState) {
        val status = state.status()
        val showStatus = CompanionUiPolicy.showsStatusArea(navState.tab, navState.showingMore, state.busy)
        statusArea.visibility = if (showStatus) View.VISIBLE else View.GONE
        if (showStatus) {
            val detail = if (state.message.isNotBlank()) status.message else ""
            val value = listOf(status.title, detail).filter(String::isNotBlank).distinct().joinToString(" · ")
            if (statusText.text != value) {
                statusText.text = value
                statusArea.scrollTo(0, 0)
            }
        }
        CompanionUiPolicy.completedTaskMessage(navState.showingMore, wasBusy, state)?.let(activity::showMessage)
        wasBusy = state.busy
        moreSection?.bind(state)
        progress.isIndeterminate = state.progress == null
        progress.visibility = if (state.busy || (localList != null && state.localAppsLoading)) View.VISIBLE else View.GONE
        state.progress?.let { progress.setProgressCompat(it, true) }
        connectionTitle?.text = status.title
        connectionMessage?.apply { if (text != status.message) text = status.message }
        connectionHint?.apply {
            text = status.hint
            visibility = if (status.hint.isBlank()) View.GONE else View.VISIBLE
        }
        bindings.forEach { bind -> bind(state) }
        if (recentItems != state.recent) {
            recentItems = state.recent
            recentList?.apply {
                removeAllViews()
                if (state.recent.isNotEmpty()) { gap(); heading("最近设备") }
                state.recent.forEach { device ->
                    val endpoint = AdbEndpoint(device.host, device.port)
                    deviceRow(device.label, endpoint.address) { model.connect(device) }
                }
            }
        }
        if (scanItems != state.candidates) {
            scanItems = state.candidates
            scanList?.apply {
                removeAllViews()
                if (state.candidates.isNotEmpty()) { gap(); heading("搜索结果") }
                state.candidates.forEach { endpoint ->
                    deviceRow(endpoint.name, endpoint.address) { model.connect(endpoint) }
                }
            }
        }
        listOfNotNull(recentList, scanList).forEach { group ->
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child.isClickable) child.isEnabled = !state.busy
            }
        }
        updateLocalList(state)
        updateCarList(state)
    }

    private fun updateLocalList(state: CompanionState) {
        val list = localList ?: return
        val apps = CompanionUiPolicy.localApps(state.localApps, localQuery, includeSystem)
        if (apps != localItems) {
            localItems = apps
            (list.adapter as android.widget.HeaderViewListAdapter).wrappedAdapter.let { it as AppRows }.setRows(apps.map { app ->
                app.name to "${app.packageName}\n${size(app.totalSizeBytes)} · ${if (app.isSplit) "分片 APK（${app.splitSourceDirs.size + 1} 个）" else "单个 APK"}"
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
            (list.adapter as android.widget.HeaderViewListAdapter).wrappedAdapter.let { it as AppRows }
                .setRows(apps.map { it.packageName to "点击启动 · 长按更多操作" })
        }
        listSummary?.text = when {
            state.action == CompanionAction.CAR_APPS -> "正在读取车机应用…"
            !state.carAppsLoaded -> "尚未读取车机应用"
            apps.isEmpty() -> "没有匹配的车机应用"
            else -> "${apps.size} 个车机应用"
        }
    }

    private fun requireCarOperation(): Boolean = canOperate(model.state.value).also { allowed ->
        if (!allowed) activity.showMessage("请先在「连接」页连接车机，等待当前操作结束。")
    }

    private fun showCarAppActions(app: CarInstalledApp) {
        val dialog = MaterialAlertDialogBuilder(context).setTitle(app.packageName)
            .setItems(arrayOf("强行停止", "卸载")) { _, index ->
                if (!requireCarOperation()) return@setItems
                if (index == 0) {
                    confirm("强行停止车机应用", "确定停止 ${app.packageName}？未保存的内容可能丢失。") { model.forceStop(app) }
                } else {
                    confirm("卸载车机应用", "确定从车机卸载 ${app.packageName}？该应用的数据也会删除。") { model.uninstall(app) }
                }
            }.setNegativeButton("取消", null).show()
        activity.fitDialogWindow(dialog)
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        val dialog = MaterialAlertDialogBuilder(context).setTitle(title).setMessage(message)
            .setNegativeButton("取消", null).setPositiveButton("继续") { _, _ -> action() }.show()
        activity.fitDialogWindow(dialog)
    }

    private fun launchPicker(action: () -> Unit) { runCatching(action).onFailure { model.pickerUnavailable() } }
    private fun canOperate(state: CompanionState) = !state.busy && CompanionUiPolicy.connection(state.session).canOperate
    private fun column(padding: Int = 16) = context.column(padding)
    private fun fillWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun LinearLayout.gap() = context.addSpace(this, 16)
    private fun LinearLayout.heading(value: String) { addView(context.text(value, TextStyles.TitleMedium), fillWrap()); context.addSpace(this, 8) }
    private fun LinearLayout.body(value: String) { addView(context.text(value, TextStyles.BodyMedium), fillWrap()) }
    private fun revealConnectionStatus() {
        hideKeyboard()
        page.clearFocus()
        connectionScroll?.smoothScrollTo(0, 0)
    }

    private fun hideKeyboard() = WindowCompat.getInsetsController(activity.window, page).hide(WindowInsetsCompat.Type.ime())

    private fun LinearLayout.connectShortcut() {
        action("去连接车机", visible = { !it.session.connected && !it.busy }) { select(CompanionDestination.CONNECTION) }
    }

    private fun LinearLayout.deviceRow(name: String, address: String, connect: () -> Unit) {
        val row = column(12).apply {
            minimumHeight = context.dp(56f)
            gravity = Gravity.CENTER_VERTICAL
            background = context.roundedRipple(context.colorOf(R.color.deepal_surface_container_low))
            isFocusable = true
            addView(context.text(name.ifBlank { address }, TextStyles.BodyLarge))
            if (name.isNotBlank() && name != address) body(address)
            setOnClickListener {
                if (mounted && !model.state.value.busy) {
                    revealConnectionStatus()
                    connect()
                }
            }
        }
        addView(row, fillWrap().apply { bottomMargin = context.dp(6f) })
    }

    private fun LinearLayout.toolRow(title: String, subtitle: String, icon: Int, action: () -> Unit) {
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(72f)
            val inset = context.dp(14f)
            setPadding(inset, inset, inset, inset)
            isFocusable = true
            background = context.roundedRipple(Color.TRANSPARENT)
            attachPressFeedback(0.985f)
            addView(context.iconPlate(icon, 40f, 22f, 14f))
            val labels = column(0).apply {
                addView(context.text(title, TextStyles.BodyLarge))
                body(subtitle)
            }
            addView(labels, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = inset })
            setOnClickListener { if (requireCarOperation()) action() }
        }
        bindings += { state ->
            row.isEnabled = canOperate(state)
            row.alpha = if (row.isEnabled) 1f else 0.65f
        }
        addView(row, fillWrap())
    }

    private fun LinearLayout.action(label: String, style: ButtonStyle = ButtonStyle.FILLED,
        enabled: (CompanionState) -> Boolean = { !it.busy }, visible: (CompanionState) -> Boolean = { true },
        onClick: () -> Unit): MaterialButton {
        val button = context.button(label, style, onClick)
        bindings += { state ->
            button.isEnabled = enabled(state)
            button.visibility = if (visible(state)) View.VISIBLE else View.GONE
        }
        addView(button, fillWrap().apply { topMargin = context.dp(8f) })
        return button
    }

    private fun LinearLayout.field(label: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT, changed: (String) -> Unit) {
        context.input(this, label, value, type, changed)
    }

    private fun size(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(context, bytes)

    private class AppRows(private val context: Context) : BaseAdapter() {
        private var rows = emptyList<Pair<String, String>>()
        fun setRows(value: List<Pair<String, String>>) { rows = value; notifyDataSetChanged() }
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = recycled as? LinearLayout ?: context.column(0).apply {
                minimumHeight = context.dp(88f)
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative(context.dp(16f), context.dp(12f), context.dp(16f), context.dp(12f))
                background = context.roundedRipple(android.graphics.Color.TRANSPARENT)
                addView(context.text("", TextStyles.BodyLarge))
                addView(context.text("", TextStyles.BodyMedium))
            }
            (row.getChildAt(0) as MaterialTextView).text = rows[position].first
            (row.getChildAt(1) as MaterialTextView).text = rows[position].second
            return row
        }
    }

    private companion object {
        const val MENU_MORE = 1
    }
}
