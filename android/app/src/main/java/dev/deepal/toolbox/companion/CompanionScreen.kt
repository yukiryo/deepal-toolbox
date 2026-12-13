package dev.deepal.toolbox.companion

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.adb.*
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 原生 Material 3 Navigation bar：三个目的地，固定底部导航、标准工具栏和列表。 */
class CompanionScreen(private val activity: MainActivity) {
    private val model by lazy { ViewModelProvider(activity)[CompanionViewModel::class.java] }
    private var context: Context = activity
    private var collector: Job? = null
    private var mounted = false
    private var destination = CompanionDestination.CONNECTION
    private var managingApps = false
    private var hostText = ""
    private var portText = "5555"
    private var localQuery = ""
    private var carQuery = ""
    private var includeSystem = false
    private lateinit var toolbar: MaterialToolbar
    private lateinit var page: FrameLayout
    private lateinit var operationMessage: MaterialTextView
    private lateinit var progress: LinearProgressIndicator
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
    private val enabledBindings = mutableListOf<Pair<View, (CompanionState) -> Boolean>>()

    // 无论首帧是手机还是车机，都在 Activity STARTED 前注册；旋转后无需重新注册。
    private val pickApks = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) confirm("安装选中的 APK", "将 ${uris.size} 个 APK 安装到已连接的车机。分片应用请同时选择 base APK 和全部分片。") {
            model.installDocuments(uris)
        }
    }
    private val pickFile = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.pushDocument(uri)
    }
    private val saveScreenshot = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) model.saveScreenshot(uri)
    }

    fun createView(uiContext: Context): CoordinatorLayout {
        context = uiContext
        mounted = true
        val root = CoordinatorLayout(context).apply { setBackgroundColor(context.colorOf(R.color.deepal_surface)) }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        toolbar = MaterialToolbar(context).apply {
            title = "手机伴侣"
            subtitle = "深蓝L06工具箱"
            menu.add("关于").apply {
                setIcon(R.drawable.ic_info)
                icon?.setTint(context.colorOf(R.color.deepal_on_surface))
                contentDescription = "关于与诊断"
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            }
            setOnMenuItemClickListener { showAbout(); true }
        }
        column.addView(toolbar, fillWrap())
        operationMessage = context.text("", TextStyles.BodyMedium).apply {
            setPadding(context.dp(16f), context.dp(8f), context.dp(16f), context.dp(8f))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        column.addView(operationMessage, fillWrap())
        progress = LinearProgressIndicator(context).apply { isIndeterminate = true }
        column.addView(progress, fillWrap())
        page = FrameLayout(context)
        column.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        val navigation = BottomNavigationView(context).apply {
            labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
            CompanionDestination.entries.forEach { tab ->
                menu.add(0, tab.ordinal + 1, tab.ordinal, tab.title).setIcon(when (tab) {
                    CompanionDestination.CONNECTION -> R.drawable.ic_companion_connection
                    CompanionDestination.INSTALL -> R.drawable.ic_adb_install
                    CompanionDestination.MORE -> R.drawable.ic_companion_more
                })
            }
            selectedItemId = destination.ordinal + 1
            setOnItemSelectedListener { item ->
                destination = CompanionDestination.entries[item.itemId - 1]
                managingApps = false
                ToolboxDiagnostics.event("companion_ui", "destination", DiagnosticResult.SUCCESS, "destination=${destination.name}")
                renderPage()
                true
            }
        }
        column.addView(navigation, fillWrap())
        root.addView(column, CoordinatorLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            navigation.visibility = if (insets.isVisible(WindowInsetsCompat.Type.ime())) View.GONE else View.VISIBLE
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

    fun detach() { mounted = false }
    fun resume() { if (mounted) model.refreshRecent() }

    fun handleBack(): Boolean {
        if (managingApps) { managingApps = false; renderPage(); return true }
        if (destination != CompanionDestination.CONNECTION) {
            destination = CompanionDestination.CONNECTION
            // 通过现有底部导航发出选择事件，同步选中态。
            val root = page.parent as ViewGroup
            (root.getChildAt(root.childCount - 1) as BottomNavigationView).selectedItemId = 1
            return true
        }
        return false
    }

    private fun renderPage() {
        enabledBindings.clear()
        connectionTitle = null; connectionMessage = null; connectionHint = null; recentList = null; scanList = null
        localList = null; carList = null; listSummary = null
        recentItems = null; scanItems = null; localItems = emptyList(); carItems = emptyList()
        page.removeAllViews()
        val content = when (destination) {
            CompanionDestination.CONNECTION -> connectionPage()
            CompanionDestination.INSTALL -> installPage()
            CompanionDestination.MORE -> if (managingApps) carAppsPage() else morePage()
        }
        page.addView(content, FrameLayout.LayoutParams(-1, -1))
        update(model.state.value)
        if (destination == CompanionDestination.INSTALL && !model.state.value.localAppsLoaded) model.loadLocalApps()
    }

    private fun connectionPage(): View = scrolled(column().apply {
        connectionTitle = context.text("", TextStyles.HeadlineSmall).also { addView(it, fillWrap()) }
        connectionMessage = context.text("", TextStyles.BodyLarge).also { addView(it, fillWrap()) }
        gap()
        field("车机地址（IPv4 或 IPv6）", hostText, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) { hostText = it }
        field("连接端口", portText, InputType.TYPE_CLASS_NUMBER) { portText = it }
        action("连接车机", enabled = { !it.busy && CompanionUiPolicy.connection(it.session).canConnect }) { model.connect(hostText, portText) }
        action("搜索当前网络", ButtonStyle.TONAL, { !it.busy }) { model.scan() }
        connectionHint = context.text("", TextStyles.BodyMedium).also { addView(it, fillWrap()) }
        action("断开连接", ButtonStyle.TEXT, { (it.busy || CompanionUiPolicy.connection(it.session).canDisconnect) && it.action != CompanionAction.DISCONNECT }) { model.disconnect() }
        heading("搜索结果")
        scanList = column(0).also { addView(it, fillWrap()) }
        heading("最近设备")
        recentList = column(0).also { addView(it, fillWrap()) }
        body("请使用车机的连接端口；无线调试配对端口不能用于直连。")
    })

    private fun installPage(): View = ListView(context).apply {
        divider = null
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
        heading("安装到车机")
        body("选择本机应用，或选择 APK 文件。分片应用会连同全部分片一起安装。")
        action("选择 APK 文件（可多选分片）", enabled = ::canOperate) {
            launchPicker { pickApks.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }
        }
        action("刷新本机应用", ButtonStyle.TEXT, { !it.localAppsLoading }) { model.loadLocalApps() }
        field("搜索应用名称或包名", localQuery) { localQuery = it; updateLocalList(model.state.value) }
        addView(MaterialCheckBox(context).apply {
            text = "显示系统应用"
            isChecked = includeSystem
            setOnCheckedChangeListener { _, checked -> includeSystem = checked; updateLocalList(model.state.value) }
        }, fillWrap())
        listSummary = context.text("", TextStyles.BodySmall).also { addView(it, fillWrap()) }
    }

    private fun morePage(): View = scrolled(column().apply {
        heading("车机工具")
        body("以下操作应用于当前连接的车机。")
        action("传送文件到车机", enabled = ::canOperate) { launchPicker { pickFile.launch(arrayOf("*/*")) } }
        body("保存到车机 Download 文件夹；遇到同名文件时保留两份。")
        gap()
        action("截取车机屏幕", ButtonStyle.TONAL, ::canOperate) { model.screenshot() }
        action("保存截屏到手机", ButtonStyle.OUTLINED, { !it.busy && it.screenshot != null }) {
            launchPicker { saveScreenshot.launch("深蓝L06-车机截屏.png") }
        }
        gap()
        action("车机应用管理", ButtonStyle.TONAL, ::canOperate) {
            managingApps = true; renderPage(); model.loadCarApps()
        }
        action("激活车机 Shizuku", ButtonStyle.TONAL, ::canOperate) {
            confirm("激活车机 Shizuku", "请先在车机安装 Shizuku。将通过当前连接启动车机上的 Shizuku 服务。") { model.activateShizuku() }
        }
        gap()
        action("关于与诊断", ButtonStyle.TEXT, { true }) { showAbout() }
    })

    private fun carAppsPage(): View = ListView(context).apply {
        divider = null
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
        action("返回更多", ButtonStyle.TEXT, { true }) { managingApps = false; renderPage() }
        heading("车机应用管理")
        body("显示车机用户应用，点击启动，长按可强行停止或卸载。卸载会删除该应用的数据。")
        action("刷新车机应用", ButtonStyle.TONAL, ::canOperate) { model.loadCarApps() }
        field("搜索车机应用包名", carQuery) { carQuery = it; updateCarList(model.state.value) }
        listSummary = context.text("", TextStyles.BodySmall).also { addView(it, fillWrap()) }
    }

    private fun update(state: CompanionState) {
        val connection = CompanionUiPolicy.connection(state.session)
        toolbar.subtitle = "深蓝L06工具箱 · ${connection.title}"
        if (operationMessage.text != state.message) operationMessage.text = state.message
        operationMessage.visibility = if (state.message.isBlank()) View.GONE else View.VISIBLE
        progress.visibility = if (state.busy) View.VISIBLE else View.GONE
        progress.isIndeterminate = state.progress == null
        state.progress?.let { progress.setProgressCompat(it, true) }
        connectionTitle?.text = connection.title
        connectionMessage?.text = connection.message
        connectionHint?.apply {
            text = state.connectionHint
            visibility = if (state.connectionHint.isBlank()) View.GONE else View.VISIBLE
        }
        enabledBindings.forEach { (view, enabled) -> view.isEnabled = enabled(state) }
        if (recentItems != state.recent) {
            recentItems = state.recent
            recentList?.apply {
                removeAllViews()
                if (state.recent.isEmpty()) body("连接成功后，设备会显示在这里。")
                state.recent.forEach { device ->
                    val endpoint = AdbEndpoint(device.host, device.port)
                    addView(context.button(device.label.ifBlank { endpoint.address }, ButtonStyle.TEXT) {
                        if (!model.state.value.busy) model.connect(device)
                    }, fillWrap())
                }
            }
        }
        if (scanItems != state.candidates) {
            scanItems = state.candidates
            scanList?.apply {
                removeAllViews()
                if (state.candidates.isEmpty()) body("尚无搜索结果，可直接输入地址连接。")
                state.candidates.forEach { endpoint ->
                    addView(context.button(endpoint.name.ifBlank { endpoint.address }, ButtonStyle.TEXT) {
                        if (!model.state.value.busy) model.connect(endpoint)
                    }, fillWrap())
                }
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
            else -> "${apps.size} 个应用 · 无启动入口的应用可能不在列表中"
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
        listSummary?.text = if (!state.carAppsLoaded) "尚未读取车机应用" else "${apps.size} 个车机应用"
    }

    private fun showAbout() {
        val aboutText = SpannableStringBuilder(
            "深蓝L06工具箱 ${BuildConfig.VERSION_NAME}\n作者：雪凌Yukiryo\ngithub.com/yukiryo\n\n仅供个人使用，未经授权禁止传播。\n遇到问题时，可导出诊断日志。日志不包含密码、设备地址及文件内容。"
        )
        val link = "github.com/yukiryo"
        val linkStart = aboutText.indexOf(link)
        aboutText.setSpan(object : ClickableSpan() {
            override fun onClick(widget: View) {
                ToolboxDiagnostics.event("companion_ui", "author_link", DiagnosticResult.START, "点击作者主页")
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yukiryo")))
                }.onFailure { error ->
                    ToolboxDiagnostics.eventChain("companion_ui", "author_link", "打开作者主页失败", error)
                    activity.showMessage("此设备未检测到浏览器，可前往 github.com/yukiryo")
                }
            }

            override fun updateDrawState(ds: TextPaint) {
                ds.color = context.colorOf(R.color.deepal_primary)
                ds.isUnderlineText = true
            }
        }, linkStart, linkStart + link.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val message = context.text("", TextStyles.BodyMedium).apply {
            text = aboutText
            movementMethod = LinkMovementMethod.getInstance()
            highlightColor = Color.TRANSPARENT
            setPadding(context.dp(24f), context.dp(16f), context.dp(24f), context.dp(8f))
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("关于手机伴侣")
            .setView(message)
            .setNeutralButton("导出诊断日志") { _, _ -> activity.exportDiagnostics() }
            .setNegativeButton("检查更新") { _, _ -> checkUpdate() }
            .setPositiveButton("知道了", null).show()
        activity.fitDialogWindow(dialog)
    }

    private fun checkUpdate() {
        activity.checkManualUpdate()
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
    private fun scrolled(child: View) = ScrollView(context).apply { isFillViewport = true; addView(child) }
    private fun fillWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun LinearLayout.gap() = context.addSpace(this, 16)
    private fun LinearLayout.heading(value: String) { addView(context.text(value, TextStyles.TitleLarge), fillWrap()); context.addSpace(this, 8) }
    private fun LinearLayout.body(value: String) { addView(context.text(value, TextStyles.BodyMedium), fillWrap()) }
    private fun LinearLayout.action(label: String, style: ButtonStyle = ButtonStyle.FILLED,
        enabled: (CompanionState) -> Boolean = { !it.busy }, onClick: () -> Unit) {
        val button = context.button(label, style, onClick)
        enabledBindings += button to enabled
        addView(button, fillWrap().apply { topMargin = context.dp(8f) })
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
                addView(context.text("", TextStyles.BodyLarge).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
                addView(context.text("", TextStyles.BodyMedium).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            }
            (row.getChildAt(0) as MaterialTextView).text = rows[position].first
            (row.getChildAt(1) as MaterialTextView).text = rows[position].second
            return row
        }
    }
}
