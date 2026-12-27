package dev.deepal.toolbox.tools

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.autofill.AutofillManager
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.transition.TransitionManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.BuildConfig
import dev.deepal.toolbox.R
import dev.deepal.toolbox.adb.AdbDiscoveryProgress
import dev.deepal.toolbox.adb.AdbEndpoint
import dev.deepal.toolbox.adb.AdbGateway
import dev.deepal.toolbox.adb.AdbInstaller
import dev.deepal.toolbox.adb.AdbMode
import dev.deepal.toolbox.adb.AdbPairingEntryPolicy
import dev.deepal.toolbox.adb.AdbServiceKind
import dev.deepal.toolbox.adb.AdbUpdateCancellation
import dev.deepal.toolbox.adb.AdbUpdateCancellationPort
import dev.deepal.toolbox.adb.AdbVerificationInputPolicy
import dev.deepal.toolbox.adb.AdbVerificationRejectedException
import dev.deepal.toolbox.adb.AdbVerificationRequiredException
import dev.deepal.toolbox.adb.LocalAdbPackageRejectedException
import dev.deepal.toolbox.adb.LocalAdbPolicy
import dev.deepal.toolbox.adb.LocalAdbSettings
import dev.deepal.toolbox.adb.QuickCarInstallCoordinator
import dev.deepal.toolbox.adb.QuickCarInstallDiagnostics
import dev.deepal.toolbox.adb.QuickCarInstallStage
import dev.deepal.toolbox.adb.QuickCarTargetPolicy
import dev.deepal.toolbox.adb.QuickInstallSource
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.installer.ApkFileNamingPolicy
import dev.deepal.toolbox.installer.ApkInstaller
import dev.deepal.toolbox.installer.ApkInvalidInputException
import dev.deepal.toolbox.installer.ApkValidationResult
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.LocalAdbConfigDialog
import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeBackendState
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.ui.PrivilegeBackendStatusPanel
import dev.deepal.toolbox.ui.QuickCarInstallUiPolicy
import dev.deepal.toolbox.ui.QuickCarProgressMode
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.addCardHeader
import dev.deepal.toolbox.ui.addCardInset
import dev.deepal.toolbox.ui.addDivider
import dev.deepal.toolbox.ui.addListRow
import dev.deepal.toolbox.ui.addPaneCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.addSupportingNotice
import dev.deepal.toolbox.ui.addSupportingSection
import dev.deepal.toolbox.ui.attachPressFeedback
import dev.deepal.toolbox.ui.beginSmoothLayoutChange
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.cappedScroll
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.cardColumn
import dev.deepal.toolbox.ui.circularProgress
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.input
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import dev.deepal.toolbox.ui.paneCardHost
import dev.deepal.toolbox.ui.progress
import dev.deepal.toolbox.ui.queryDisplayName
import dev.deepal.toolbox.ui.segmentedGroup
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.twoPanePageRoot
import dev.deepal.toolbox.ui.updateBadge
import dev.deepal.toolbox.ui.layout.PanePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File

internal fun installPickerNoResultDetail(retained: Boolean) = "reason=no_result retained=$retained"

/**
 * 安装 APK 页面：
 * 遵循 Material Design 3 与 Android 官方交互规范：
 * 1. 两窗格布局（Supporting Pane）：主窗格配置安装包与目标设备，支持窗格固定承担主操作与状态进度。
 *    出处：https://m3.material.io/foundations/layout/canonical-examples/supporting-pane
 * 2. 渐进式披露（Progressive Disclosure）：ADB 首屏专注「直连 / 配对 + 搜索 + 设备列表 + 连接」，
 *    低频手动输入 IP 地址默认折叠，无线配对输入走聚焦弹窗，消除双套重复输入框。
 *    出处：https://m3.material.io/components/lists/guidelines 与 https://m3.material.io/components/dialogs/guidelines
 * 3. 加载指示器（Progress Indicators）：搜索同时提供圆形转环与线性进度条及明确文本进度。
 *    出处：https://m3.material.io/components/progress-indicators/overview
 */
class AdbInstallPage(
    private val activity: MainActivity,
    private val allowQuickCarInstall: Boolean,
    initialApk: Uri? = null,
    initialName: String? = null,
    initialSourceLabel: String = "来自APK修改",
    quickCarInstallSource: QuickInstallSource? = null
) : ToolPage {
    override var isBusy: Boolean = false
        private set
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // 默认以直连（L06_COMPATIBLE）模式启动 ADB 安装器，保持界面与底层会话一致。
    private val adbInstaller by lazy { AdbInstaller(activity, initialMode = AdbMode.L06_COMPATIBLE) }
    private val searchAllConnectedNetworks = true
    private var installJob: Job? = null
    private var adbJob: Job? = null
    private var localAdbJob: Job? = null
    @Volatile private var disposed = false
    private var quickSource = quickCarInstallSource ?: QuickInstallSource.INSTALL_PAGE
    private var quickMode = false
    private var quickCoordinator: QuickCarInstallCoordinator? = null
    private var quickInstaller: AdbInstaller? = null
    private var quickStage: QuickCarInstallStage? = null
    @Volatile private var quickRunGeneration = 0L
    private val quickSessionMonitor = Any()
    private var quickCancelling = false
    private var quickCommandPending = false
    private var quickPasswordDialog: AlertDialog? = null
    private var destinationGroup: MaterialButtonToggleGroup? = null
    private var connectionModeGroup: MaterialButtonToggleGroup? = null
    private var backendStatusPanel: View? = null
    private var quickInstallButton: MaterialButton? = null
    private var destinationCardHost: MaterialCardView? = null
    private var quickCardHost: MaterialCardView? = null
    private var quickBadge: MaterialTextView? = null
    private var quickStatus: MaterialTextView? = null
    private var quickProgress: LinearProgressIndicator? = null
    private var quickCancel: MaterialButton? = null
    private var quickActions: LinearLayout? = null
    private var quickSpinner: CircularProgressIndicator? = null
    private var selectedApk: Uri? = null
    private var localDestination = true
    private var localAdbProbing = false
    private var localAdbStatus: PrivilegeBackendState? = PrivilegeRuntime.cachedState(activity.applicationContext)
    private var modeCompatible = true
    private var manualInputExpanded = false
    private var selectedEndpoint: AdbEndpoint? = null
    private var candidateEndpoints = emptyList<AdbEndpoint>()
    private var isSearching = false
    private var searchGeneration = 0L
    private var hasSearched = false
    private var searchPhaseLabel = defaultSearchIdleHint(true)
    private var searchProgressPercent = 0
    private var searchHasDeterminateProgress = false
    private var subnetSummaryText = "正在检测当前网络…"
    private var statusText = "选择 APK，确认安装目标后开始安装。"
    private var fileText = "尚未选择 APK"
    private var host = ""
    private var connectionPort = "5555"

    private var focusPaneRoot: LinearLayout? = null
    private var localSectionContainer: LinearLayout? = null
    private var localAdbContainer: LinearLayout? = null
    private var localAdbChip: MaterialTextView? = null
    private var localAdbSpinner: CircularProgressIndicator? = null
    private var localAdbInfo: MaterialTextView? = null
    private var probeLocalAdbButton: MaterialButton? = null
    private var configLocalAdbButton: MaterialButton? = null
    private var localAdbPasswordDialog: AlertDialog? = null
    private var fileInfo: MaterialTextView? = null
    private var choose: MaterialButton? = null
    private var install: MaterialButton? = null
    private var cancel: MaterialButton? = null
    private var status: MaterialTextView? = null
    private var progress: LinearProgressIndicator? = null
    private var supportingInstallSection: LinearLayout? = null
    private var noticeContainer: LinearLayout? = null

    private var connectionCardHost: MaterialCardView? = null
    private var connectionBadge: MaterialTextView? = null
    private var modeHintText: MaterialTextView? = null
    private var searchButton: MaterialButton? = null
    private var searchSpinner: CircularProgressIndicator? = null
    private var searchStateText: MaterialTextView? = null
    private var searchProgressBar: LinearProgressIndicator? = null
    private var subnetInfo: MaterialTextView? = null
    private var resultsTitle: MaterialTextView? = null
    private var candidateRows: LinearLayout? = null
    private var manualToggleBadge: MaterialTextView? = null
    private var manualPanel: LinearLayout? = null
    private var hostInput: TextInputEditText? = null
    private var connectionPortInput: TextInputEditText? = null
    private var connectionPortLayout: TextInputLayout? = null
    private var addressHint: MaterialTextView? = null
    private var connectionInfo: MaterialTextView? = null
    private var connectButton: MaterialButton? = null
    private var disconnectButton: MaterialButton? = null
    private var pairButton: MaterialButton? = null
    private var pairingDialog: AlertDialog? = null
    private var settingSelectedCandidate = false

    init {
        if (quickCarInstallSource != null) {
            localDestination = false
            modeCompatible = true
            fileText = selfApkLabel()
            statusText = "即将检查网络并搜索深蓝 L06 车机…"
        } else if (initialApk != null) {
            selectedApk = initialApk
            fileText = "$initialSourceLabel\n${initialName ?: "安装包.apk"}"
            statusText = when {
                initialSourceLabel.startsWith("来自应用更新") ->
                    "更新安装包已准备好。将通过全局所选执行方式安装；尚未提交时可使用系统安装界面。"
                initialSourceLabel.startsWith("来自外部") ->
                    "已读取外部打开的安装包。请确认安装目标，再点击安装。"
                else ->
                    "修改后的 APK 已准备好。请确认安装目标，再点击安装。"
            }
        }
        refreshLayout()
        refreshSubnetSummary()
        if (localDestination) {
            probeLocalAdb(autoTriggered = true)
        }
        if (quickCarInstallSource != null) {
            // 跟随本次安装会话，视图重排不会吞掉或重发这次请求。
            scope.launch {
                kotlinx.coroutines.yield()
                if (!disposed) startQuickCarInstall(quickCarInstallSource)
            }
        }
    }

    override fun refreshLayout() {
        if (disposed) return
        val context = activity.uiContext
        view = context.twoPanePageRoot(
            widthDp = activity.pageWidthDp,
            title = "安装 APK",
            subtitle = "本机安装使用全局所选执行方式，也可通过局域网 ADB 安装到其他设备。",
            focusContent = { focus -> buildSettingsPane(focus) },
            supportingContent = { supporting -> buildStatusPane(supporting) }
        )
        renderCandidates()
        rebuildQuickActions()
        updateControls()
    }

    /** 主窗格：安装方式、选择安装包、连接设备（搜索、结果、连接与折叠手动地址共卡一体）。 */
    private fun buildSettingsPane(focus: LinearLayout) {
        val context = activity.uiContext
        focusPaneRoot = focus

        val quickCard = context.addPaneCard(focus, null)
        quickCardHost = quickCard.paneCardHost().apply {
            setCardBackgroundColor(context.colorOf(R.color.deepal_primary_container))
            visibility = if (quickMode) View.VISIBLE else View.GONE
        }
        quickBadge = context.statusBadge(QuickCarInstallUiPolicy.resolveQuickBadge(quickStage, quickCancelling), BadgeTone.ACTIVE)
        context.addCardHeader(quickCard, "一键推送到深蓝 L06 车机", quickBadge, titleAppearance = TextStyles.TitleMedium)
        val quickStatusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        quickSpinner = context.circularProgress(24f, 3f)
        quickStatusRow.addView(quickSpinner, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginEnd = context.dp(12f) })
        quickStatus = context.text(statusText, TextStyles.BodyMedium, TextTone.PRIMARY).apply {
            setTextColor(context.colorOf(R.color.deepal_on_primary_container))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // allow-two-column: 快捷状态圆环与阶段文案同行排布，不是双列面板
        quickStatusRow.addView(quickStatus, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        context.addCardInset(quickCard, quickStatusRow)
        quickProgress = context.progress().apply {
            showAnimationBehavior = LinearProgressIndicator.SHOW_NONE
            hideAnimationBehavior = LinearProgressIndicator.HIDE_NONE
        }
        context.addCardInset(quickCard, quickProgress!!)
        quickCancel = context.button("取消操作", style = ButtonStyle.OUTLINED) { cancelQuickCarInstall() }
        context.addCardInset(quickCard, quickCancel!!)
        quickActions = context.cardColumn()
        context.addCardInset(quickCard, quickActions!!)

        val destinationCard = context.addPaneCard(focus, "安装方式")
        destinationCardHost = destinationCard.paneCardHost()
        val destGroup = context.segmentedGroup(
            listOf("本机安装", "其他设备（ADB）"),
            if (localDestination) 0 else 1
        ) { index ->
            if (quickMode) {
                if (!isBusy) leaveQuickMode { selectDestination(index) }
                return@segmentedGroup
            }
            selectDestination(index)
        }
        destinationGroup = destGroup
        context.addCardInset(destinationCard, destGroup)

        localAdbChip = context.statusBadge("未检测", BadgeTone.NEUTRAL)
        localAdbContainer = context.cardColumn().apply {
            context.addListRow(this, "本机 ADB 通道", trailing = localAdbChip)
            val probeStatusRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            localAdbSpinner = context.circularProgress(20f, 2.5f).apply {
                visibility = if (localAdbProbing) View.VISIBLE else View.GONE
            }
            probeStatusRow.addView(
                localAdbSpinner!!,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = context.dp(10f) }
            )
            localAdbInfo = context.text(
                "正在准备检测本机 ADB 状态…",
                TextStyles.BodyMedium,
                TextTone.SECONDARY
            ).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            // allow-two-column: 本机 ADB 检测加载圆环与状态文案同行排布，不是双列面板
            probeStatusRow.addView(localAdbInfo!!, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            context.addCardInset(this, probeStatusRow)

            probeLocalAdbButton = context.button("重新检测本机 ADB", style = ButtonStyle.TONAL) {
                if (!localAdbProbing && !isBusy) {
                    probeLocalAdb(autoTriggered = false)
                }
            }
            context.addCardInset(this, probeLocalAdbButton!!)

            configLocalAdbButton = context.button("配置端口 / 无线调试", style = ButtonStyle.OUTLINED) {
                openLocalAdbConfig()
            }
            context.addCardInset(this, configLocalAdbButton!!)

            context.addCardInset(
                this,
                context.text(
                    "若本机未开启 ADB（如普通非车机手机），点「安装到本机」时会自动改用系统安装界面兜底。",
                    TextStyles.BodySmall,
                    TextTone.SECONDARY
                )
            )
        }

        localSectionContainer = context.cardColumn().apply {
            visibility = if (localDestination) View.VISIBLE else View.GONE
            backendStatusPanel = if (localDestination) PrivilegeBackendStatusPanel(activity) else null
            backendStatusPanel?.let { addView(it) }
            context.addCardInset(this, localAdbContainer!!)
        }
        context.addCardInset(destinationCard, localSectionContainer!!)

        val packageCard = context.addPaneCard(focus, null)
        val packageRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(60f)
        }
        val packageTexts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        packageTexts.addView(context.text("选择安装包", TextStyles.TitleMedium, TextTone.PRIMARY))
        fileInfo = context.text(fileText, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setTextIsSelectable(true)
        }
        packageTexts.addView(
            fileInfo!!,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(2f) }
        )
        // allow-two-column: 安装包信息与选择按钮同行排布，不是双列面板
        packageRow.addView(packageTexts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        choose = context.button("选择 APK", style = ButtonStyle.TONAL) { chooseApk() }
        packageRow.addView(
            choose!!,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(12f) }
        )
        context.addCardInset(packageCard, packageRow)

        val connectionCard = context.addPaneCard(focus, null)
        connectionCardHost = connectionCard.paneCardHost().apply {
            visibility = if (localDestination) View.GONE else View.VISIBLE
        }
        connectionBadge = context.statusBadge("未连接", BadgeTone.NEUTRAL)
        context.addCardHeader(connectionCard, "连接设备", connectionBadge, titleAppearance = TextStyles.TitleMedium)

        val modeGroup = context.segmentedGroup(
            listOf("直连", "配对"),
            if (modeCompatible) 0 else 1
        ) { index ->
            if (quickMode) {
                if (!isBusy) leaveQuickMode { selectConnectionMode(index) }
                return@segmentedGroup
            }
            selectConnectionMode(index)
        }
        connectionModeGroup = modeGroup
        context.addCardInset(connectionCard, modeGroup)

        modeHintText = context.text(modeDescriptionText(modeCompatible), TextStyles.BodyMedium, TextTone.SECONDARY)
        context.addCardInset(connectionCard, modeHintText!!)

        quickInstallButton = context.button("一键推送本工具箱到车机", style = ButtonStyle.FILLED) {
            startQuickCarInstall(QuickInstallSource.INSTALL_PAGE)
        }
        context.addCardInset(connectionCard, quickInstallButton!!)

        searchButton = context.button(defaultSearchButtonLabel(modeCompatible), style = ButtonStyle.TONAL) {
            onSearchButtonClick()
        }.apply {
            isSingleLine = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        context.addCardInset(connectionCard, searchButton!!)

        val searchStatusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchSpinner = context.circularProgress(20f, 2.5f)
        searchStatusRow.addView(
            searchSpinner!!,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(10f) }
        )
        searchStateText = context.text(searchPhaseLabel, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // allow-two-column: 搜索加载圆环与实时状态文案同行排布，不是双列面板
        searchStatusRow.addView(searchStateText!!, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        context.addCardInset(connectionCard, searchStatusRow)

        searchProgressBar = context.progress(indeterminate = false).apply {
            showAnimationBehavior = LinearProgressIndicator.SHOW_NONE
            hideAnimationBehavior = LinearProgressIndicator.HIDE_NONE
        }
        context.addCardInset(connectionCard, searchProgressBar!!)

        subnetInfo = context.text("当前网络：$subnetSummaryText", TextStyles.BodyMedium, TextTone.SECONDARY)
        context.addCardInset(connectionCard, subnetInfo!!)

        context.addDivider(connectionCard, verticalMarginDp = 8)
        val resultsHeader = context.addCardHeader(connectionCard, "发现的设备（0）", titleAppearance = TextStyles.TitleSmall)
        resultsTitle = resultsHeader.getChildAt(0) as? MaterialTextView

        candidateRows = context.cardColumn()
        context.addCardInset(connectionCard, candidateRows!!)

        context.addDivider(connectionCard, verticalMarginDp = 8)
        manualToggleBadge = context.statusBadge(if (manualInputExpanded) "收起" else "展开", BadgeTone.NEUTRAL)
        context.addListRow(
            column = connectionCard,
            title = "手动输入地址",
            subtitle = "未自动搜到设备时，展开手动填写设备 IP 与端口",
            trailing = manualToggleBadge,
            onClick = { toggleManualPanel() }
        )

        manualPanel = context.cardColumn().apply {
            visibility = if (manualInputExpanded) View.VISIBLE else View.GONE
            hostInput = context.input(
                this,
                "设备 IP（IPv4 或 IPv6）",
                host,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            ) {
                host = it.trim()
                if (!settingSelectedCandidate) clearSelectedDevice()
                updateControls()
            }
            connectionPortInput = context.input(this, portHintText(modeCompatible), connectionPort, InputType.TYPE_CLASS_NUMBER) {
                connectionPort = it.trim()
                if (!settingSelectedCandidate) clearSelectedDevice()
                updateControls()
            }
            connectionPortLayout = connectionPortInput?.parent?.parent as? TextInputLayout
            addressHint = context.text(
                "支持 IPv4 与 IPv6（如 2408:...）；fe80:: 本地地址需保留 %网卡号。",
                TextStyles.BodyMedium,
                TextTone.SECONDARY
            )
            context.addCardInset(this, addressHint!!)
        }
        context.addCardInset(connectionCard, manualPanel!!)

        connectionInfo = context.text("", TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        context.addCardInset(connectionCard, connectionInfo!!)

        val actionRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        connectButton = context.button("连接设备", style = ButtonStyle.TONAL) { connectSelectedDevice() }
        disconnectButton = context.button("断开", style = ButtonStyle.OUTLINED) { disconnectDevice() }
        actionRow.addView(
            connectButton!!,
            // allow-two-column: 连接与断开按钮同行排布，不是双列面板
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8f) }
        )
        actionRow.addView(
            disconnectButton!!,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addCardInset(connectionCard, actionRow)

        pairButton = context.button(AdbPairingEntryPolicy.BUTTON_LABEL, style = ButtonStyle.OUTLINED) { showPairingDialog() }.apply {
            visibility = if (modeCompatible) View.GONE else View.VISIBLE
        }
        context.addCardInset(connectionCard, pairButton!!)
    }

    /** 支持窗格：主安装按钮、实时状态、进度与简明步骤提示（无嵌套卡片）。 */
    private fun buildStatusPane(supporting: LinearLayout) {
        val context = activity.uiContext
        val installSection = context.addSupportingSection(supporting, "安装 APK")
        supportingInstallSection = installSection
        context.addSpace(installSection, 12)
        install = context.button("安装到本机", style = ButtonStyle.FILLED) { installApk() }
        installSection.addView(
            install,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(installSection, 14)
        status = context.text(statusText, TextStyles.BodyMedium, TextTone.SECONDARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        installSection.addView(status)
        context.addSpace(installSection, 12)
        progress = context.progress()
        installSection.addView(
            progress,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(installSection, 10)
        cancel = context.button("取消操作", style = ButtonStyle.OUTLINED) { cancel() }
        installSection.addView(
            cancel,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(installSection, 12)
        noticeContainer = context.cardColumn()
        supporting.addView(
            noticeContainer!!,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        rebuildNotices()
    }

    private fun rebuildNotices() {
        val container = noticeContainer ?: return
        container.removeAllViews()
        val lines = when {
            localDestination -> listOf(
                "使用「关于」页全局选择的执行方式安装；只有尚未提交时才可使用系统安装界面。",
                if (PrivilegeRuntime.selected(activity.applicationContext) == PrivilegeBackend.LOCAL_ADB)
                    "遇车机调试密码时先自动使用内置默认值，仅被车机拒绝时再弹窗手输。"
                else "Shizuku 需要已启动并授权；可在当前页打开 Shizuku 或主动申请授权。",
                "支持先在「修改 APK」页调整分屏或内嵌 DPI 后再直接跳转到本页安装。"
            )
            modeCompatible -> listOf(
                "车机连同一 Wi-Fi 后，IPv6 5555 免开无线调试可直连。",
                "点选车机并连接；如提示密码，留空点「继续」用默认值。",
                "未搜到时，展开「手动输入地址」填入车机 IPv6。"
            )
            else -> listOf(
                "先在设备开发者选项中打开「无线调试」。",
                "点配对服务输入 6 位配对码，再选中连接服务连接。",
                "未搜到时，展开「手动输入地址」填配对 IP 与端口。"
            )
        }
        activity.uiContext.addSupportingNotice(container, "使用步骤", lines)
    }

    private fun prepareLayoutTransition(root: ViewGroup?, emphasizeExit: Boolean) {
        if (root == null) return
        runCatching { TransitionManager.endTransitions(root) }
        root.beginSmoothLayoutChange(emphasizeExit = emphasizeExit)
    }

    private fun selectDestination(index: Int) {
        val nextLocal = index == 0
        if (localDestination == nextLocal) return
        if (nextLocal && isSearching) stopDiscovery("已切换为本机安装，搜索已停止。")
        if (!nextLocal && localAdbProbing) stopLocalAdbProbe("已切换为其他设备安装，检测已停止。")
        localDestination = nextLocal
        logAction("installer", "target", "切换安装目标=${if (localDestination) "本机" else "ADB"}", DiagnosticResult.SUCCESS)
        statusText = if (localDestination) {
            "本机安装使用「关于」页全局所选执行方式；未能提交时可打开系统安装界面。"
        } else "安装方式：其他设备（ADB）。请搜索附近设备后选择并连接。"
        if (localDestination && localAdbStatus == null && !localAdbProbing) probeLocalAdb(autoTriggered = true)
        if (!localDestination) refreshSubnetSummary()
        rebuildNotices()
        updateControls()
    }

    private fun selectConnectionMode(index: Int) {
        val nextCompatible = index == 0
        if (modeCompatible == nextCompatible) return
        if (isSearching) stopDiscovery("连接方式已变更，搜索已停止。")
        modeCompatible = nextCompatible
        val selectedMode = if (modeCompatible) AdbMode.L06_COMPATIBLE else AdbMode.STANDARD
        selectedEndpoint = null
        candidateEndpoints = emptyList()
        hasSearched = false
        searchPhaseLabel = defaultSearchIdleHint(modeCompatible)
        host = ""
        connectionPort = if (modeCompatible) "5555" else ""
        settingSelectedCandidate = true
        try {
            hostInput?.text?.clear()
            connectionPortInput?.setText(connectionPort)
        } finally { settingSelectedCandidate = false }
        scope.launch {
            withContext(IO) {
                adbInstaller.select(null)
                adbInstaller.switchMode(selectedMode)
            }
            if (disposed) return@launch
            statusText = if (modeCompatible) "已切换到「直连」模式。点击“搜索附近设备”即可查找同网络车机。"
                else "已切换到「配对」模式。请在设备开发者选项中开启无线调试后再搜索。"
            rebuildNotices()
            renderCandidates()
            updateControls()
        }
    }

    private fun selfApkLabel(): String = "本机深蓝L06工具箱（v${BuildConfig.VERSION_NAME}，离线自取）"

    private fun startQuickCarInstall(source: QuickInstallSource) {
        if (!allowQuickCarInstall) {
            ToolboxDiagnostics.event("quick_car_install", "device_role", DiagnosticResult.FAILURE, "allowed=false reason=vehicle")
            return
        }
        if (disposed || isBusy || localAdbProbing || quickCancelling) return
        if (quickCoordinator != null || quickInstaller != null) {
            cancelQuickCarInstall { startQuickCarInstall(source) }
            return
        }
        quickSource = source
        quickMode = true
        localDestination = false
        modeCompatible = true
        selectedApk = null
        fileText = selfApkLabel()
        selectedEndpoint = null
        candidateEndpoints = emptyList()
        manualInputExpanded = false
        quickCommandPending = false
        val runToken = ++quickRunGeneration
        quickStage = QuickCarInstallStage.CheckingPrerequisites
        isBusy = true
        statusText = QuickCarInstallUiPolicy.resolve(quickStage!!).message
        setSegmentSelection(destinationGroup, 1)
        setSegmentSelection(connectionModeGroup, 0)
        manualPanel?.visibility = View.GONE
        rebuildNotices()
        renderCandidates()
        rebuildQuickActions()
        updateControls()
        scope.launch {
            try {
                // 手动安装器与一键安装器不共享会话，迟到的取消不会关闭新会话。
                withContext(IO) {
                    synchronized(quickSessionMonitor) {
                        if (!disposed && runToken == quickRunGeneration) adbInstaller.disconnect()
                    }
                }
                if (disposed || runToken != quickRunGeneration) return@launch
                val installer = AdbInstaller(activity, initialMode = AdbMode.L06_COMPATIBLE)
                quickInstaller = installer
                val coordinator = QuickCarInstallCoordinator(activity, source, installer = installer) { stage ->
                    // onStage 持有 coordinator 内部锁；这里只排队，绝不同步反调它。
                    scope.launch { if (!disposed) applyQuickCarStage(runToken, stage) }
                }
                quickCoordinator = coordinator
                withContext(IO) {
                    synchronized(quickSessionMonitor) {
                        if (!disposed && runToken == quickRunGeneration) coordinator.start()
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (!disposed && runToken == quickRunGeneration) {
                    recordQuickUiFailure(error)
                    applyQuickCarStage(runToken, QuickCarInstallStage.Failed("", error.javaClass.simpleName))
                }
            }
        }
    }

    private fun applyQuickCarStage(runToken: Long, stage: QuickCarInstallStage) {
        if (disposed || runToken != quickRunGeneration || quickCancelling) return
        quickStage = stage
        quickCommandPending = false
        val state = QuickCarInstallUiPolicy.resolve(stage)
        isBusy = state.busy
        statusText = state.message
        searchPhaseLabel = state.message
        when (stage) {
            is QuickCarInstallStage.Scanning -> {
                candidateEndpoints = stage.candidates
                stage.progress?.let { subnetSummaryText = it.subnetSummary }
                hasSearched = true
            }
            is QuickCarInstallStage.MultipleCandidates -> candidateEndpoints = stage.candidates
            is QuickCarInstallStage.Connecting -> selectedEndpoint = stage.endpoint
            is QuickCarInstallStage.NoDeviceFound -> { candidateEndpoints = emptyList(); hasSearched = true }
            else -> Unit
        }
        if (stage !is QuickCarInstallStage.PasswordRequired) dismissQuickPasswordDialog()
        renderCandidates()
        rebuildQuickActions()
        updateControls()
        if (stage is QuickCarInstallStage.PasswordRequired) showQuickPasswordDialog(runToken, stage)
    }

    private fun rebuildQuickActions() {
        val actions = quickActions ?: return
        actions.removeAllViews()
        val stage = quickStage ?: return
        if (!quickMode || quickCancelling) return
        val context = activity.uiContext
        val state = QuickCarInstallUiPolicy.resolve(stage)
        if (state.showNetworkSettings) {
            context.addCardInset(actions, context.button("打开网络设置", style = ButtonStyle.TONAL) {
                val opened = runCatching { activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }.isSuccess ||
                    runCatching { activity.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }.isSuccess
                if (!opened) activity.showMessage("无法打开网络设置，请在系统设置中连接 Wi-Fi 或开启个人热点")
            })
        }
        state.retryLabel?.let { label ->
            context.addCardInset(actions, context.button(label, style = ButtonStyle.FILLED) { startQuickCarInstall(quickSource) })
        }
        if (!state.busy) {
            context.addCardInset(actions, context.button(
                if (state.succeeded) "继续安装其他 APK 到车机" else "返回手动选择 APK", style = ButtonStyle.OUTLINED
            ) { leaveQuickMode { chooseApk() } })
        }
    }

    /** 使旧回调先失效，再在后台完成可能 join 的取消和连接释放。 */
    private fun cancelQuickCarInstall(after: (() -> Unit)? = null) {
        if (quickCancelling || disposed) return
        val showCancellation = QuickCarInstallUiPolicy.shouldShowCancellation(
            quickStage, hasActiveTask = quickCoordinator != null || quickInstaller != null
        )
        val runToken = ++quickRunGeneration
        val coordinator = quickCoordinator
        val installer = quickInstaller
        quickCoordinator = null
        quickInstaller = null
        quickCommandPending = false
        dismissQuickPasswordDialog()
        if (!showCancellation) {
            isBusy = false
            val releaseDetail = "source=${quickSource.name} quiet=true"
            ToolboxDiagnostics.event("quick_car_install", "release", DiagnosticResult.START, releaseDetail)
            AdbUpdateCancellation.cancel(AdbUpdateCancellationPort {
                releaseQuickResources(coordinator, installer)
                ToolboxDiagnostics.event("quick_car_install", "release", DiagnosticResult.SUCCESS, releaseDetail)
            }) { }
            after?.invoke()
            if (after == null) {
                if (quickStage?.let { QuickCarInstallUiPolicy.resolve(it).busy } == true) leaveQuickMode()
                else updateControls()
            }
            return
        }
        quickCancelling = true
        isBusy = true
        statusText = "正在取消一键任务并关闭车机连接，请稍候…"
        rebuildQuickActions()
        updateControls()
        AdbUpdateCancellation.cancel(AdbUpdateCancellationPort {
            releaseQuickResources(coordinator, installer)
        }) {
            activity.runOnUiThread {
                if (!disposed && runToken == quickRunGeneration) {
                    quickCancelling = false
                    applyQuickCarStage(runToken, QuickCarInstallStage.Cancelled(""))
                    after?.invoke()
                }
            }
        }
    }

    private fun leaveQuickMode(after: () -> Unit = {}) {
        if (isBusy || quickCancelling) return
        cancelQuickCarInstall {
            quickMode = false
            quickStage = null
            selectedApk = null
            fileText = "尚未选择 APK"
            selectedEndpoint = null
            candidateEndpoints = emptyList()
            host = ""
            connectionPort = "5555"
            hasSearched = false
            searchPhaseLabel = defaultSearchIdleHint(modeCompatible)
            statusText = "请选择 APK，搜索并连接车机后继续安装。"
            renderCandidates()
            rebuildNotices()
            rebuildQuickActions()
            updateControls()
            after()
        }
    }

    private fun setSegmentSelection(group: MaterialButtonToggleGroup?, index: Int) {
        group?.getChildAt(index)?.let { group.check(it.id) }
    }

    private fun releaseQuickResources(coordinator: QuickCarInstallCoordinator?, installer: AdbInstaller?) {
        synchronized(quickSessionMonitor) {
            runCatching { coordinator?.cancel() }.onFailure { recordQuickUiFailure(it) }
            runCatching { installer?.cancelOperationAndAwait() }.onFailure { recordQuickUiFailure(it) }
            runCatching { installer?.close() }.onFailure { recordQuickUiFailure(it) }
        }
    }

    private fun recordQuickUiFailure(error: Throwable) {
        ToolboxDiagnostics.event("quick_car_install", "failure", DiagnosticResult.FAILURE,
            QuickCarInstallDiagnostics.formatDetail("failure", quickSource, errorType = error.javaClass.simpleName))
    }

    private fun dismissQuickPasswordDialog() {
        val dialog = quickPasswordDialog
        quickPasswordDialog = null
        dialog?.dismiss()
    }

    private fun showQuickPasswordDialog(runToken: Long, stage: QuickCarInstallStage.PasswordRequired) {
        if (quickPasswordDialog?.isShowing == true || activity.isFinishing || activity.isDestroyed) return
        val prompt = MaterialAlertDialogBuilder(activity.uiContext)
        val (boundedInput, input) = buildDialogInputView(prompt.context, "车机调试密码",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        input.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        input.imeOptions = input.imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        val dialog = prompt.setTitle("需要车机调试密码")
            .setMessage(QuickCarInstallUiPolicy.resolve(stage).message + "；验证通过前不会上传 APK。")
            .setView(boundedInput).setCancelable(false)
            .setNegativeButton("取消", null).setPositiveButton("继续", null).create()
        quickPasswordDialog = dialog
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                input.text?.clear()
                cancelQuickCarInstall()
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
                val coordinator = quickCoordinator
                dismissQuickPasswordDialog()
                quickCommandPending = true
                statusText = "正在验证输入的调试密码…"
                updateControls()
                // 独立后台线程确保页面立刻关闭时，输入副本也总会清零。
                Thread({
                    try { coordinator?.retryWithPassword(password) }
                    catch (error: Exception) {
                        recordQuickUiFailure(error)
                        scope.launch {
                            if (!disposed && runToken == quickRunGeneration && !quickCancelling) {
                                applyQuickCarStage(runToken, QuickCarInstallStage.Failed("", error.javaClass.simpleName))
                            }
                        }
                    } finally { password.fill('\u0000') }
                }, "quick-car-password").apply { isDaemon = true }.start()
            }
        }
        dialog.setOnDismissListener {
            input.text?.clear()
            if (quickPasswordDialog === dialog) quickPasswordDialog = null
        }
        dialog.show()
        activity.fitDialogWindow(dialog)
    }

    private fun openLocalAdbConfig() {
        LocalAdbConfigDialog.show(activity) { nextStatus ->
            if (disposed) return@show
            localAdbStatus = PrivilegeRuntime.cachedState(activity.applicationContext)
            statusText = nextStatus.message
            updateControls()
        }
    }

    private fun stopLocalAdbProbe(reason: String) {
        if (!localAdbProbing) return
        localAdbProbing = false
        PrivilegeRuntime.cancelOperations()
        localAdbJob?.cancel(CancellationException(reason))
        localAdbJob = null
        statusText = reason
        updateControls()
    }

    private fun probeLocalAdb(autoTriggered: Boolean) {
        if (disposed || isBusy || localAdbProbing) return
        localAdbProbing = true
        updateControls()
        localAdbJob = scope.launch {
            try {
                val result = withContext(IO) {
                    PrivilegeRuntime.state(activity.applicationContext)
                }
                if (disposed) return@launch
                localAdbStatus = result
                if (!autoTriggered) {
                    statusText = if (result.ready) {
                        "${result.message}。选择 APK 后可直接静默安装。"
                    } else {
                        "${result.message}。点击“安装到本机”仍可调起系统安装界面。"
                    }
                }
                logAction(
                    "local_adb",
                    "probe_ui",
                    "backend=${result.backend} ready=${result.ready} generation=${result.generation}",
                    if (result.ready) DiagnosticResult.SUCCESS else DiagnosticResult.FAILURE
                )
            } catch (_: CancellationException) {
                return@launch
            } finally {
                localAdbProbing = false
                localAdbJob = null
                if (!disposed) updateControls()
            }
        }
    }

    private fun toggleManualPanel() {
        if (quickMode) {
            if (!isBusy) leaveQuickMode { toggleManualPanel() }
            return
        }
        manualInputExpanded = !manualInputExpanded
        prepareLayoutTransition(focusPaneRoot, emphasizeExit = !manualInputExpanded)
        manualPanel?.visibility = if (manualInputExpanded) View.VISIBLE else View.GONE
        manualToggleBadge?.updateBadge(if (manualInputExpanded) "收起" else "展开", if (manualInputExpanded) BadgeTone.ACTIVE else BadgeTone.NEUTRAL)
        logAction("adb", "manual_panel", "expanded=$manualInputExpanded", DiagnosticResult.SUCCESS)
    }

    private fun chooseApk() {
        if (disposed || isBusy) return
        if (quickMode) {
            leaveQuickMode { chooseApk() }
            return
        }
        logAction("installer", "select", "打开 APK 选择器")
        activity.chooseApk { uri ->
            if (disposed || quickMode) return@chooseApk
            // 取消、请求被替换和启动失败都会返回空值，保留当前选择及其来源提示。
            if (uri == null) {
                logAction("installer", "select", installPickerNoResultDetail(selectedApk != null), DiagnosticResult.FAILURE)
                return@chooseApk
            }
            val rawName = uri.queryDisplayName(activity, fallback = "")
            selectedApk = uri
            fileText = ApkFileNamingPolicy.displayNameForUi(rawName)
            statusText = if (ApkFileNamingPolicy.isNumberedApkName(rawName)) {
                "已选择 QQ/微信安装包（安装时将自动按标准 APK 处理）。请先核对来源，再开始安装。"
            } else {
                "已选择安装包。请先核对来源，再开始安装。"
            }
            ToolboxDiagnostics.event(
                "installer",
                "select_kind",
                DiagnosticResult.SUCCESS,
                ApkFileNamingPolicy.formatDiagnosticDetail("install_page", ApkFileNamingPolicy.kindLabel(rawName))
            )
            updateControls()
        }
    }

    private fun installApk() {
        val apk = selectedApk
        if (apk == null) {
            statusText = "请先选择 APK。"
            updateControls()
            return
        }
        if (!localDestination) {
            installRemoteApk(apk)
            return
        }
        installLocalAdbApk(apk, verification = null)
    }

    private fun installLocalAdbApk(uri: Uri, verification: CharArray?) {
        val port = LocalAdbSettings.getPort(activity)
        if (localAdbProbing) {
            localAdbProbing = false
            PrivilegeRuntime.cancelOperations()
            localAdbJob?.cancel(CancellationException("开始执行本机安装"))
            localAdbJob = null
        }
        isBusy = true
        statusText = if (verification != null) "正在使用输入的调试密码连接本机 ADB…" else "正在准备本机安装…"
        updateControls()
        installJob = scope.launch {
            var passwordRequired: AdbVerificationRequiredException? = null
            var passwordRejected: AdbVerificationRejectedException? = null
            try {
                val result = ApkInstaller.installUri(
                    context = activity,
                    apk = uri,
                                        verification = verification,
                    allowSystemFallback = true,
                    relaunchSelfOnSuccess = true
                ) { stage ->
                    scope.launch {
                        if (!disposed) {
                            statusText = stage
                            status?.setTextAnimated(stage)
                        }
                    }
                }
                if (disposed) return@launch
                if (result.isSuccess) {
                    val outcome = result.getOrThrow()
                    statusText = outcome.message
                    logResult("installer", "install", "安装到本机（${outcome.channel.name}）", result)
                } else {
                    val error = result.exceptionOrNull()!!
                    when (error) {
                        is AdbVerificationRequiredException -> passwordRequired = error
                        is AdbVerificationRejectedException -> passwordRejected = error
                        else -> {
                            val msg = error.message?.takeIf { it.isNotBlank() } ?: "本机安装未完成，请重试。"
                            statusText = msg
                            logAction(
                                "local_adb",
                                "install_ui",
                                LocalAdbPolicy.formatDiagnosticDetail("install_ui", port, null, false, 0L, error.javaClass.simpleName),
                                DiagnosticResult.FAILURE
                            )
                            if (!disposed) activity.showError(msg)
                        }
                    }
                }
            } catch (error: CancellationException) {
                if (!disposed) {
                    statusText = "已取消安装等待；如已提交系统，请先检查应用列表或系统通知，再决定是否重试。"
                }
                throw error
            } finally {
                verification?.fill('\u0000')
                installJob = null
                isBusy = false
                if (!disposed) updateControls()
            }
            if (!disposed && (passwordRequired != null || passwordRejected != null)) {
                promptLocalAdbPassword(uri, rejectedManual = passwordRejected != null)
            }
        }
    }

    private fun promptLocalAdbPassword(uri: Uri, rejectedManual: Boolean) {
        if (disposed || activity.isFinishing || activity.isDestroyed) return
        val prompt = MaterialAlertDialogBuilder(activity.uiContext)
        val (boundedInput, input) = buildDialogInputView(
            prompt.context,
            "本机 ADB 调试密码",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        val inputLayout = input.parent?.parent as? TextInputLayout
        val message = if (rejectedManual) {
            "输入的调试密码未被车机接受，请重新输入；验证通过前不会上传 APK。"
        } else {
            "车机未接受内置默认调试密码，请输入自定义调试密码；验证通过前不会上传 APK。"
        }
        val pwdDialog = prompt
            .setTitle("需要本机 ADB 调试密码")
            .setMessage(message)
            .setView(boundedInput)
            .setCancelable(false)
            .setNegativeButton("取消", null)
            .setPositiveButton("继续", null)
            .create()
        localAdbPasswordDialog = pwdDialog
        pwdDialog.setOnShowListener {
            pwdDialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                input.text?.clear()
                statusText = "已取消本机 ADB 密码验证，APK 未上传。"
                updateControls()
                pwdDialog.dismiss()
                if (localAdbPasswordDialog === pwdDialog) localAdbPasswordDialog = null
            }
            pwdDialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val raw = input.text?.toString().orEmpty()
                if (raw.isEmpty()) {
                    inputLayout?.error = "请输入自定义调试密码"
                    return@setOnClickListener
                }
                inputLayout?.error = null
                val entered = raw.toCharArray()
                input.text?.clear()
                pwdDialog.dismiss()
                if (localAdbPasswordDialog === pwdDialog) localAdbPasswordDialog = null
                installLocalAdbApk(uri, entered)
            }
        }
        pwdDialog.setOnDismissListener {
            input.text?.clear()
            if (localAdbPasswordDialog === pwdDialog) localAdbPasswordDialog = null
        }
        pwdDialog.show()
        activity.fitDialogWindow(pwdDialog)
        logAction("local_adb", "password_dialog", "显示本机 ADB 调试密码弹窗；手输被拒=$rejectedManual", DiagnosticResult.SUCCESS)
    }

    private fun refreshSubnetSummary() {
        scope.launch {
            val summary = withContext(IO) {
                runCatching { adbInstaller.discoverableNetworkSummary(searchAllConnectedNetworks) }
                    .getOrDefault("当前没有可用局域网")
            }
            if (disposed) return@launch
            subnetSummaryText = summary
            subnetInfo?.text = "当前网络：$subnetSummaryText"
        }
    }

    private fun onSearchButtonClick() {
        if (quickMode) {
            if (!isBusy) leaveQuickMode { discoverWireless() }
            return
        }
        if (isSearching) {
            stopDiscovery("已停止搜索。")
            return
        }
        discoverWireless()
    }

    private fun stopDiscovery(reason: String) {
        searchGeneration++
        isSearching = false
        isBusy = false
        searchHasDeterminateProgress = false
        searchProgressPercent = 0
        searchPhaseLabel = reason
        statusText = reason
        adbJob?.cancel(CancellationException(reason))
        adbJob = null
        renderCandidates()
        updateControls()
    }

    private fun applySearchProgress(update: AdbDiscoveryProgress, partial: List<AdbEndpoint>) {
        subnetSummaryText = update.subnetSummary
        if (update.totalHosts > 0) {
            searchHasDeterminateProgress = true
            searchProgressPercent = ((update.scannedHosts * 100) / update.totalHosts).coerceIn(1, 100)
            searchPhaseLabel = buildString {
                append(update.phaseLabel)
                append("（${update.scannedHosts}/${update.totalHosts}）")
                if (partial.isNotEmpty()) append(" · 已发现 ${partial.size} 台")
            }
        } else {
            searchHasDeterminateProgress = false
            searchPhaseLabel = buildString {
                append(update.phaseLabel)
                if (partial.isNotEmpty()) append(" · 已发现 ${partial.size} 台")
            }
        }
        if (partial != candidateEndpoints) {
            candidateEndpoints = partial
            renderCandidates()
        }
        updateControls()
    }

    private fun discoverWireless() {
        if (localDestination || isBusy || disposed) return
        val generation = ++searchGeneration
        val activeMode = if (modeCompatible) AdbMode.L06_COMPATIBLE else AdbMode.STANDARD
        hasSearched = true
        isSearching = true
        isBusy = true
        candidateEndpoints = emptyList()
        selectedEndpoint = null
        adbInstaller.select(null)
        searchHasDeterminateProgress = false
        searchProgressPercent = 0
        searchPhaseLabel = if (modeCompatible) "正在搜索局域网 IPv4 / IPv6 设备…" else "正在搜索无线调试配对与连接服务…"
        statusText = searchPhaseLabel
        renderCandidates()
        updateControls()
        adbJob = scope.launch {
            try {
                val found = runInterruptible(IO) {
                    adbInstaller.discover(searchAllConnectedNetworks, mode = activeMode) { progressUpdate, partialEndpoints ->
                        scope.launch {
                            if (disposed || generation != searchGeneration || !isSearching) return@launch
                            applySearchProgress(progressUpdate, partialEndpoints)
                        }
                    }
                }
                if (disposed || generation != searchGeneration) return@launch
                candidateEndpoints = found
                subnetSummaryText = withContext(IO) {
                    runCatching { adbInstaller.discoverableNetworkSummary(searchAllConnectedNetworks) }
                        .getOrDefault(subnetSummaryText)
                }
                if (found.isEmpty()) {
                    searchPhaseLabel = "搜索完成，暂未发现设备。可查看下方排查建议或手动填写 IP。"
                    statusText = "未发现可用设备，可展开「手动输入地址」填写车机 IP。"
                } else {
                    searchPhaseLabel = "搜索完成：发现 ${found.size} 台设备，请点击下方设备。"
                    statusText = if (modeCompatible) {
                        "发现 ${found.size} 台设备，请点击选中后再点「连接设备」。"
                    } else {
                        "发现 ${found.size} 项服务，点配对服务可输入配对码，点连接服务后再点连接。"
                    }
                }
                if (!modeCompatible && adbInstaller.discoverUsesCurrentNetworkFallback(searchAllConnectedNetworks)) {
                    statusText += "（旧版 Android 无线调试广播仅搜当前网络）"
                }
                logAction("adb", "discovery", "mode=${activeMode.name.lowercase()} count=${found.size}")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (disposed || generation != searchGeneration) return@launch
                val reason = error.message?.takeIf { it.isNotBlank() } ?: "请检查网络权限和 Wi-Fi 连接。"
                searchPhaseLabel = "搜索未完成：$reason"
                statusText = "无线设备搜索未完成。$reason"
                logAction("adb", "discovery", "mode=${activeMode.name.lowercase()} count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
            } finally {
                if (generation == searchGeneration) {
                    isSearching = false
                    isBusy = false
                    searchHasDeterminateProgress = false
                    searchProgressPercent = 0
                    adbJob = null
                    if (!disposed) {
                        renderCandidates()
                        updateControls()
                    }
                }
            }
        }
    }

    private fun clearSelectedDevice() {
        if (selectedEndpoint == null) return
        selectedEndpoint = null
        adbInstaller.select(null)
        statusText = "地址或端口已修改，请重新连接。"
    }

    private fun renderCandidates() {
        val rows = candidateRows ?: return
        rows.removeAllViews()
        if (candidateEndpoints.isEmpty()) {
            val emptyHint = when {
                quickMode -> quickStage?.let { QuickCarInstallUiPolicy.resolve(it).message }.orEmpty()
                isSearching && modeCompatible -> "正在扫描当前网络（含 IPv4 与 IPv6 的 5555 端口），发现设备后将立即显示在这里…"
                isSearching -> "正在监听无线调试配对与连接广播，请在设备开发者选项中打开「无线调试」…"
                hasSearched && modeCompatible -> "未发现支持直连的设备。请检查：\n1）手机与车机连在同一个 Wi-Fi 或个人热点；\n2）路由器未开启「AP 隔离 / 客户端隔离」；\n3）若无法自动发现，可展开下方「手动输入地址」直接填入车机 IPv6。"
                hasSearched -> "未发现无线调试设备。请在设备「开发者选项 → 无线调试」中开启开关，或展开下方「手动输入地址」。"
                modeCompatible -> "点击上方「搜索附近设备」自动查找同一网络下的深蓝 L06 车机（支持 IPv6 免开无线调试直连）。"
                else -> "点击上方「搜索附近设备」查找开启了「无线调试」的配对或连接服务。"
            }
            rows.addView(activity.uiContext.text(emptyHint, TextStyles.BodyMedium, TextTone.SECONDARY))
            return
        }

        val context = activity.uiContext
        candidateEndpoints.forEachIndexed { index, endpoint ->
            val selected = selectedEndpoint == endpoint
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val hPad = context.dp(14f)
                val vPad = context.dp(12f)
                setPadding(hPad, vPad, hPad, vPad)
                minimumHeight = context.dp(60f)
            }
            val texts = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val titleText = buildString {
                if (selected) append("✓ ")
                append(displayTitleForEndpoint(endpoint))
            }
            val titleView = context.text(
                titleText,
                TextStyles.TitleSmall,
                if (selected) TextTone.ON_PRIMARY_CONTAINER else TextTone.PRIMARY
            )
            val subtitleText = "${endpoint.address} · ${protocolBadgeHint(endpoint)}"
            val subtitleView = context.text(
                subtitleText,
                TextStyles.BodyMedium,
                if (selected) TextTone.ON_PRIMARY_CONTAINER else TextTone.SECONDARY
            )
            texts.addView(titleView)
            texts.addView(subtitleView)
            // allow-two-column: 设备名称地址与右侧连接方式标签同行排布，不是双列面板
            content.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val chipLabel = when {
                quickMode -> QuickCarTargetPolicy.targetHintLabel(endpoint)
                selected -> "已选中"
                endpoint.kind == AdbServiceKind.PAIRING -> "去配对"
                endpoint.host.contains(':') -> "IPv6"
                else -> "IPv4"
            }
            val chipTone = when {
                selected -> BadgeTone.SUCCESS
                endpoint.kind == AdbServiceKind.PAIRING -> BadgeTone.WARNING
                else -> BadgeTone.ACTIVE
            }
            content.addView(
                context.statusBadge(chipLabel, chipTone),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = context.dp(10f) }
            )

            val itemCard = context.card(content, if (selected) CardStyle.TONAL else CardStyle.OUTLINED).apply {
                val canSelect = !quickMode || (quickStage is QuickCarInstallStage.MultipleCandidates && !quickCommandPending && !quickCancelling)
                isEnabled = canSelect
                isClickable = canSelect
                isFocusable = canSelect
                attachPressFeedback(0.985f)
                setOnClickListener { onEndpointClicked(endpoint) }
            }
            rows.addView(
                itemCard,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index > 0) topMargin = context.dp(8f)
                }
            )
        }
    }

    private fun onEndpointClicked(endpoint: AdbEndpoint) {
        if (disposed) return
        if (quickMode) {
            if (quickStage !is QuickCarInstallStage.MultipleCandidates || quickCommandPending || quickCancelling) return
            val coordinator = quickCoordinator ?: return
            val runToken = quickRunGeneration
            quickCommandPending = true
            selectedEndpoint = endpoint
            statusText = "正在连接所选车机…"
            renderCandidates()
            updateControls()
            scope.launch {
                try { withContext(IO) { coordinator.continueWithSelectedEndpoint(endpoint) } }
                catch (error: Exception) {
                    if (error is CancellationException) throw error
                    if (!disposed && runToken == quickRunGeneration && !quickCancelling) {
                        recordQuickUiFailure(error)
                        applyQuickCarStage(runToken, QuickCarInstallStage.Failed("", error.javaClass.simpleName))
                    }
                }
            }
            return
        }
        if (isSearching) stopDiscovery("已停止搜索并选中设备。")
        selectedEndpoint = endpoint
        host = endpoint.host
        connectionPort = endpoint.port.toString()
        settingSelectedCandidate = true
        try {
            hostInput?.setText(host)
            connectionPortInput?.setText(connectionPort)
        } finally {
            settingSelectedCandidate = false
        }
        scope.launch {
            val accepted = try {
                withContext(IO) {
                    if (endpoint.networkId == 0L) {
                        adbInstaller.selectManualCandidate(endpoint, searchAllConnectedNetworks)
                    } else {
                        adbInstaller.selectCandidate(
                            endpoint,
                            adbInstaller.connectedNetworks().firstOrNull { it.id == endpoint.networkId }
                        )
                    }
                }
                true
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                selectedEndpoint = null
                statusText = error.message ?: "所选设备不属于当前网络范围。"
                false
            }
            if (disposed) return@launch
            renderCandidates()
            updateControls()
            if (accepted && endpoint.kind == AdbServiceKind.PAIRING) {
                showPairingDialog()
            } else if (accepted) {
                statusText = "已选中设备，请点击「连接设备」。"
                updateControls()
            }
        }
    }

    private fun connectSelectedDevice() {
        if (selectedEndpoint == null && host.isBlank()) {
            if (!manualInputExpanded) {
                manualInputExpanded = true
                prepareLayoutTransition(focusPaneRoot, emphasizeExit = false)
                manualPanel?.visibility = View.VISIBLE
                manualToggleBadge?.updateBadge("收起", BadgeTone.ACTIVE)
            }
            statusText = "请先从搜索列表选中设备，或在下方「手动输入地址」填写设备 IP。"
            updateControls()
            return
        }
        val activeMode = if (modeCompatible) AdbMode.L06_COMPATIBLE else AdbMode.STANDARD
        scope.launch {
            runAdbAction("连接设备") {
                val chosen = withContext(IO) {
                    val currentSelected = selectedEndpoint
                    if (currentSelected != null) {
                        require(currentSelected.kind != AdbServiceKind.PAIRING) {
                            "当前选中的是配对端口，请点击「输入配对码」完成配对后再连接。"
                        }
                        require(adbInstaller.endpointBelongsToSelectedNetwork(currentSelected, searchAllConnectedNetworks)) {
                            "所选设备不属于当前网络范围，请重新搜索。"
                        }
                        currentSelected
                    } else {
                        adbInstaller.resolveManualEndpoint(host, connectionPort, activeMode, searchAllConnectedNetworks)
                    }
                }
                selectedEndpoint = chosen
                withContext(IO) { adbInstaller.connect(chosen, activeMode) }
                statusText = "已连接设备。选择 APK 后点击「安装到已选设备」。"
            }
        }
    }

    private fun disconnectDevice() {
        scope.launch {
            withContext(IO) { adbInstaller.disconnect() }
            selectedEndpoint = null
            statusText = "已断开当前设备连接。"
            renderCandidates()
            updateControls()
        }
    }

    private fun showPairingDialog() {
        if (modeCompatible) {
            statusText = "「直连」模式免配对；若需输入配对码请切换到「配对」模式。"
            updateControls()
            return
        }
        val currentSelected = selectedEndpoint
        if (currentSelected?.kind != AdbServiceKind.PAIRING) {
            if (host.isBlank() || connectionPort.isBlank()) {
                if (!manualInputExpanded) {
                    manualInputExpanded = true
                    prepareLayoutTransition(focusPaneRoot, emphasizeExit = false)
                    manualPanel?.visibility = View.VISIBLE
                    manualToggleBadge?.updateBadge("收起", BadgeTone.ACTIVE)
                }
                statusText = "请先从搜索列表点击配对服务，或在下方填写配对设备 IP 与配对端口。"
                updateControls()
                return
            }
            scope.launch {
                val manualPairing = try {
                    withContext(IO) {
                        adbInstaller.selectManualPairingEndpoint(host, connectionPort, searchAllConnectedNetworks)
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    statusText = error.message ?: "请检查配对 IP 与配对端口。"
                    updateControls()
                    return@launch
                }
                if (disposed) return@launch
                selectedEndpoint = manualPairing
                openVerifiedPairingDialog(manualPairing)
            }
            return
        }
        openVerifiedPairingDialog(currentSelected)
    }

    private fun openVerifiedPairingDialog(endpoint: AdbEndpoint) {
        scope.launch {
            val allowed = withContext(IO) {
                AdbPairingEntryPolicy.canOpen(
                    AdbMode.STANDARD,
                    endpoint,
                    selectedEndpoint,
                    adbInstaller.connectedNetworks(),
                    searchAllConnectedNetworks
                )
            }
            if (disposed) return@launch
            if (!allowed) {
                statusText = "请先搜索并选择无线调试配对服务。"
                updateControls()
                return@launch
            }
            val builder = MaterialAlertDialogBuilder(activity.uiContext)
            val (boundedInput, input) = buildDialogInputView(
                builder.context,
                "设备屏幕当前显示的 6 位配对码",
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            )
            pairingDialog = builder
                .setTitle("配对所选设备")
                .setMessage("设备地址：${endpoint.address}\n请输入设备“使用配对码配对设备”弹窗上显示的 6 位数字配对码。")
                .setView(boundedInput)
                .setNegativeButton("取消", null)
                .setPositiveButton(AdbPairingEntryPolicy.CONFIRM_LABEL, null)
                .create()
            val dialog = pairingDialog ?: return@launch
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
                    input.text?.clear()
                    dialog.dismiss()
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                    val code = input.text?.toString().orEmpty()
                    input.text?.clear()
                    if (!code.matches(Regex("\\d{6}"))) {
                        statusText = "请输入设备屏幕当前显示的 6 位数字配对码。"
                        updateControls()
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    scope.launch {
                        runAdbAction("无线配对") {
                            withContext(IO) { adbInstaller.pair(endpoint, code, searchAllConnectedNetworks) }
                            val refreshed = withContext(IO) {
                                adbInstaller.discover(searchAllConnectedNetworks, mode = AdbMode.STANDARD)
                            }
                            candidateEndpoints = refreshed
                            selectedEndpoint = null
                            adbInstaller.select(null)
                            statusText = "配对完成，已刷新连接服务列表。请点击“无线调试连接”并点「连接设备」。"
                        }
                    }
                }
            }
            dialog.show()
            activity.fitDialogWindow(dialog)
            logAction("adb", "pairing_dialog", "显示无线配对码弹窗；窗口适配=true", DiagnosticResult.SUCCESS)
        }
    }

    private fun installRemoteApk(uri: Uri) {
        val endpoint = selectedEndpoint ?: run {
            statusText = "请先选中设备并点击「连接设备」。"
            updateControls()
            return
        }
        if (endpoint.kind == AdbServiceKind.PAIRING) {
            statusText = "当前选中的是配对端口，请完成配对后选择连接服务。"
            updateControls()
            return
        }
        if (adbInstaller.currentEndpoint() != endpoint) {
            statusText = "请先点击「连接设备」，等待连接成功后开始安装。"
            updateControls()
            return
        }
        val selectedVerification: CharArray? = null
        isBusy = true
        statusText = "正在校验设备并准备安装包…"
        updateControls()
        installJob = scope.launch {
            var temporary: File? = null
            try {
                val inScope = withContext(IO) {
                    adbInstaller.endpointBelongsToSelectedNetwork(endpoint, searchAllConnectedNetworks)
                }
                if (!inScope) {
                    statusText = "所选设备不在当前已连接网络中，请重新搜索并连接。"
                    return@launch
                }
                temporary = withContext(IO) { copyUriToPrivateFile(uri) }
                val output = withContext(IO) {
                    adbInstaller.install(temporary, selectedVerification, true) { stage, _ ->
                        scope.launch {
                            if (!disposed) {
                                statusText = stage
                                status?.setTextAnimated(stage)
                            }
                        }
                    }
                }
                statusText = if (output.lineSequence().any { it.trim() == "Success" }) {
                    "Success\n设备已确认安装完成。"
                } else {
                    "设备未返回 Success 标记。"
                }
                logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=1")
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (error is AdbVerificationRequiredException && modeCompatible) {
                    val prompt = MaterialAlertDialogBuilder(activity.uiContext)
                    val (boundedInput, input) = buildDialogInputView(
                        prompt.context,
                        "L06 设备调试密码",
                        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    )
                    input.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
                    input.setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
                    input.setOnFocusChangeListener { targetView, hasFocus ->
                        if (hasFocus && Build.VERSION.SDK_INT >= 26) {
                            targetView.post { activity.getSystemService(AutofillManager::class.java)?.requestAutofill(targetView) }
                        }
                    }
                    prompt.setTitle("设备要求当次验证")
                        .setMessage("请核对已选中的单台设备。输入框留空将直接使用内置 L06 默认值；验证通过前不会上传 APK。")
                        .setView(boundedInput)
                        .setNegativeButton("取消", null)
                        .setPositiveButton("继续", null)
                    val verificationDialog = prompt.create()
                    verificationDialog.setOnShowListener {
                        verificationDialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                            input.text?.clear()
                            statusText = "已取消当次验证，APK 未上传。"
                            updateControls()
                            verificationDialog.dismiss()
                        }
                        verificationDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                            val once = input.text?.toString().orEmpty().toCharArray()
                            input.text?.clear()
                            val candidate = AdbVerificationInputPolicy.candidate(once)
                            once.fill('\u0000')
                            if (candidate.isNotEmpty() && Build.VERSION.SDK_INT >= 26) {
                                activity.getSystemService(AutofillManager::class.java)?.commit()
                            }
                            scope.launch { retryRemoteInstall(uri, endpoint, candidate, input) }
                            verificationDialog.dismiss()
                        }
                    }
                    verificationDialog.show()
                    activity.fitDialogWindow(verificationDialog)
                    logAction("adb", "verification_dialog", "显示当次验证密码弹窗；窗口适配=true", DiagnosticResult.SUCCESS)
                    return@launch
                }
                if (error is ApkInvalidInputException) {
                    val msg = error.message ?: "所选文件不是有效的 APK 安装包。"
                    statusText = msg
                    logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=0 error=ApkInvalidInputException reason=${error.reasonCode}", DiagnosticResult.FAILURE)
                    activity.showError(msg)
                } else {
                    statusText = "远程安装未完成。请检查设备授权和网络后重试。"
                    logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
                    activity.showError("远程安装未完成，请检查设备授权、连接状态与网络后重试。")
                }
            } finally {
                temporary?.delete()
                installJob = null
                if (!adbInstaller.isOperationInProgress()) {
                    isBusy = false
                    updateControls()
                }
            }
        }
    }

    private suspend fun retryRemoteInstall(uri: Uri, endpoint: AdbEndpoint, verification: CharArray?, input: TextInputEditText) {
        if (selectedEndpoint != endpoint || adbInstaller.currentEndpoint() != endpoint || disposed) {
            verification?.fill('\u0000')
            input.text?.clear()
            statusText = "所选设备或连接已改变，已取消安装且未上传 APK。"
            updateControls()
            return
        }
        if (adbInstaller.canReuseVerification(endpoint)) {
            statusText = "当前所选设备的验证仍在本次连接内有效，继续安装。"
            updateControls()
            input.text?.clear()
            runRemoteInstall(endpoint, uri, null)
            return
        }
        installJob = currentCoroutineContext()[Job]
        isBusy = true
        statusText = "正在按已选设备的当次验证继续安装…"
        updateControls()
        var temporary: File? = null
        try {
            temporary = withContext(IO) { copyUriToPrivateFile(uri) }
            val output = withContext(IO) { adbInstaller.install(temporary, verification, true) { _, _ -> } }
            statusText = if (output.lineSequence().any { it.trim() == "Success" }) "Success\n设备已确认安装完成。" else "设备未返回 Success 标记。"
            logAction("adb", "install", "mode=l06_compatible count=1")
            if (Build.VERSION.SDK_INT >= 26) activity.getSystemService(AutofillManager::class.java)?.commit()
            input.text?.clear()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (error is ApkInvalidInputException) {
                val msg = error.message ?: "所选文件不是有效的 APK 安装包。"
                statusText = msg
                logAction("adb", "install", "mode=l06_compatible count=0 error=ApkInvalidInputException reason=${error.reasonCode}", DiagnosticResult.FAILURE)
                activity.showError(msg)
            } else {
                statusText = "当次验证安装未完成。请按设备提示重试。"
                logAction("adb", "install", "mode=l06_compatible count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
                activity.showError("当次验证安装未完成，请核对设备提示或重新连接后重试。")
            }
        } finally {
            verification?.fill('\u0000')
            input.text?.clear()
            temporary?.delete()
            installJob = null
            if (!adbInstaller.isOperationInProgress()) {
                isBusy = false
                updateControls()
            }
        }
    }

    private suspend fun runRemoteInstall(endpoint: AdbEndpoint, uri: Uri, verification: CharArray?) {
        if (selectedEndpoint != endpoint || adbInstaller.currentEndpoint() != endpoint || disposed) {
            verification?.fill('\u0000')
            statusText = "所选设备或连接已改变，已取消安装且未上传 APK。"
            updateControls()
            return
        }
        installJob = currentCoroutineContext()[Job]
        isBusy = true
        updateControls()
        var temporary: File? = null
        try {
            temporary = withContext(IO) { copyUriToPrivateFile(uri) }
            val output = withContext(IO) { adbInstaller.install(temporary, verification, true) { _, _ -> } }
            statusText = if (output.lineSequence().any { it.trim() == "Success" }) "Success\n设备已确认安装完成。" else "设备未返回 Success 标记。"
            logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=1")
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (error is ApkInvalidInputException) {
                val msg = error.message ?: "所选文件不是有效的 APK 安装包。"
                statusText = msg
                logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=0 error=ApkInvalidInputException reason=${error.reasonCode}", DiagnosticResult.FAILURE)
                activity.showError(msg)
            } else {
                statusText = "当次验证安装未完成。请按设备提示重试。"
                logAction("adb", "install", "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
                activity.showError("当次验证安装未完成，请核对设备提示或重新连接后重试。")
            }
        } finally {
            verification?.fill('\u0000')
            temporary?.delete()
            installJob = null
            if (!adbInstaller.isOperationInProgress()) {
                isBusy = false
                updateControls()
            }
        }
    }

    private fun copyUriToPrivateFile(uri: Uri): File {
        val output = File.createTempFile("adb-install-", ".apk", activity.cacheDir)
        val rawName = uri.queryDisplayName(activity, fallback = "")
        val kind = ApkFileNamingPolicy.kindLabel(rawName)
        return when (val validation = ApkFileNamingPolicy.copyStreamAndValidateApk(
            openInput = { activity.contentResolver.openInputStream(uri) },
            destination = output
        )) {
            is ApkValidationResult.Valid -> {
                ToolboxDiagnostics.event(
                    "adb",
                    "validate",
                    DiagnosticResult.SUCCESS,
                    ApkFileNamingPolicy.formatDiagnosticDetail("remote_install", kind, sizeBytes = validation.sizeBytes)
                )
                output
            }
            is ApkValidationResult.Invalid -> {
                ToolboxDiagnostics.event(
                    "adb",
                    "validate",
                    DiagnosticResult.FAILURE,
                    ApkFileNamingPolicy.formatDiagnosticDetail("remote_install", kind, reason = validation.reasonCode)
                )
                throw ApkInvalidInputException(validation.reasonCode, validation.userMessage)
            }
        }
    }

    private suspend fun runAdbAction(name: String, action: suspend () -> Unit) {
        if (isBusy || disposed) return
        adbJob = currentCoroutineContext()[Job]
        isBusy = true
        statusText = "${name}处理中…"
        updateControls()
        try {
            action()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val detail = error.message?.takeIf { it.isNotBlank() } ?: "请检查设备连接与网络状态后重试。"
            statusText = "${name}未完成：$detail"
            logAction("adb", name, "mode=${if (modeCompatible) "l06_compatible" else "standard"} count=0 error_type=${error.javaClass.simpleName}", DiagnosticResult.FAILURE)
            activity.showError("${name}失败：$detail")
        } finally {
            adbJob = null
            isBusy = false
            renderCandidates()
            updateControls()
        }
    }

    private fun updateControls() {
        if (disposed) return
        val adb = AdbGateway.state(activity)
        quickCardHost?.visibility = if (quickMode) View.VISIBLE else View.GONE
        supportingInstallSection?.visibility = if (quickMode) View.GONE else View.VISIBLE
        destinationCardHost?.let { card ->
            val params = card.layoutParams as LinearLayout.LayoutParams
            val gap = if (quickMode) activity.uiContext.dp(PanePolicy.GAP_DP) else 0
            if (params.topMargin != gap) {
                params.topMargin = gap
                card.layoutParams = params
            }
        }

        val targetLocalSectionVis = if (localDestination) View.VISIBLE else View.GONE
        val targetConnectionCardVis = if (!localDestination) View.VISIBLE else View.GONE
        val targetPairVis = if (!localDestination && !modeCompatible) View.VISIBLE else View.GONE

        val localSectionChanged = localSectionContainer != null && localSectionContainer?.visibility != targetLocalSectionVis
        val connectionCardChanged = connectionCardHost != null && connectionCardHost?.visibility != targetConnectionCardVis
        val connectionSubChanged = targetConnectionCardVis == View.VISIBLE &&
            (pairButton != null && pairButton?.visibility != targetPairVis)
        val focusVisibilityChanged = localSectionChanged || connectionCardChanged || connectionSubChanged
        if (focusVisibilityChanged) {
            prepareLayoutTransition(
                focusPaneRoot,
                emphasizeExit = localSectionChanged && targetLocalSectionVis == View.GONE
            )
        }

        localSectionContainer?.visibility = targetLocalSectionVis
        // GONE 的子视图仍会收到 attach；远程入口不挂载状态面板，避免隐式探测本机 ADB。
        if (localDestination && backendStatusPanel == null) {
            backendStatusPanel = PrivilegeBackendStatusPanel(activity)
            localSectionContainer?.addView(backendStatusPanel, 0)
        } else if (!localDestination && backendStatusPanel != null) {
            localSectionContainer?.removeView(backendStatusPanel)
            backendStatusPanel = null
        }
        localAdbContainer?.visibility = if (localDestination && PrivilegeRuntime.selected(activity.applicationContext) == PrivilegeBackend.LOCAL_ADB) View.VISIBLE else View.GONE
        if (localDestination) {
            val statusSnapshot = localAdbStatus
            val configuredPort = LocalAdbSettings.getPort(activity)
            when {
                localAdbProbing -> localAdbChip?.updateBadge("检测中", BadgeTone.ACTIVE)
                statusSnapshot?.ready == true -> localAdbChip?.updateBadge("已就绪", BadgeTone.SUCCESS)
                statusSnapshot != null -> localAdbChip?.updateBadge("未就绪", BadgeTone.WARNING)
                else -> localAdbChip?.updateBadge("未检测", BadgeTone.NEUTRAL)
            }
            localAdbSpinner?.visibility = if (localAdbProbing) View.VISIBLE else View.GONE
            localAdbInfo?.text = when {
                localAdbProbing -> "正在检测本机端口 $configuredPort 与无线调试通道…"
                statusSnapshot?.ready == true -> "${statusSnapshot.message}。选择 APK 后点击“安装到本机”即可直接安装。"
                statusSnapshot != null -> "${statusSnapshot.message}。可点“配置端口 / 无线调试”，或直接点“安装到本机”走系统安装界面。"
                else -> "点击下方“重新检测本机 ADB”确认通道状态，或直接选择 APK 安装。"
            }
            probeLocalAdbButton?.isEnabled = !localAdbProbing && !isBusy
            probeLocalAdbButton?.text = if (localAdbProbing) "正在检测本机 ADB…" else "重新检测本机 ADB"
            configLocalAdbButton?.isEnabled = !localAdbProbing && !isBusy
        }

        connectionCardHost?.visibility = targetConnectionCardVis
        modeHintText?.text = modeDescriptionText(modeCompatible)
        connectionPortLayout?.hint = portHintText(modeCompatible)

        choose?.text = if (selectedApk == null) "选择 APK" else "更换 APK"
        choose?.isEnabled = !isBusy && !quickCancelling
        fileInfo?.setTextAnimated(fileText)
        setControlTreeEnabled(destinationGroup, !quickCancelling && (!quickMode || !isBusy))
        setControlTreeEnabled(connectionModeGroup, !quickCancelling && (!quickMode || !isBusy))
        hostInput?.isEnabled = !quickMode
        connectionPortInput?.isEnabled = !quickMode
        quickInstallButton?.visibility = if (allowQuickCarInstall && !localDestination && !quickMode) View.VISIBLE else View.GONE
        quickInstallButton?.isEnabled = !isBusy && !localAdbProbing

        val connectedEndpoint = adbInstaller.currentEndpoint()
        when {
            quickCancelling -> connectionBadge?.updateBadge("取消中", BadgeTone.ACTIVE)
            quickStage is QuickCarInstallStage.Succeeded && quickMode -> connectionBadge?.updateBadge("已完成", BadgeTone.SUCCESS)
            quickMode && isBusy -> connectionBadge?.updateBadge("一键推送中", BadgeTone.ACTIVE)
            isSearching -> connectionBadge?.updateBadge("搜索中", BadgeTone.ACTIVE)
            connectedEndpoint != null -> connectionBadge?.updateBadge("已连接", BadgeTone.SUCCESS)
            selectedEndpoint != null -> connectionBadge?.updateBadge("待连接", BadgeTone.ACTIVE)
            else -> connectionBadge?.updateBadge("未连接", BadgeTone.NEUTRAL)
        }

        val infoText = when {
            connectedEndpoint != null -> "已连接：${connectedEndpoint.address} · ${if (adbInstaller.currentMode() == AdbMode.L06_COMPATIBLE) "直连" else "配对"}"
            selectedEndpoint != null -> "已选中：${displayTitleForEndpoint(selectedEndpoint!!)} · ${selectedEndpoint!!.address}"
            !adb.nativeBinaryAvailable || adb.activeAbi.isEmpty() -> adb.message
            else -> ""
        }
        connectionInfo?.text = infoText
        connectionInfo?.visibility = if (!localDestination && infoText.isNotEmpty()) View.VISIBLE else View.GONE

        val nextSearchLabel = if (isSearching) "停止搜索" else defaultSearchButtonLabel(modeCompatible)
        if (searchButton?.text?.toString() != nextSearchLabel) {
            searchButton?.text = nextSearchLabel
            searchButton?.requestLayout()
        }
        searchButton?.isEnabled = !quickCancelling && (isSearching || !isBusy)
        searchSpinner?.visibility = if (isSearching && !quickMode) View.VISIBLE else View.GONE
        searchStateText?.visibility = if (quickMode) View.GONE else View.VISIBLE
        searchStateText?.text = searchPhaseLabel
        searchStateText?.setTextAppearance(if (quickMode && quickStage is QuickCarInstallStage.MultipleCandidates) TextStyles.TitleMedium else TextStyles.BodyMedium)

        searchProgressBar?.let { bar ->
            if (isSearching && !quickMode) {
                val targetIndeterminate = !searchHasDeterminateProgress
                if (bar.isIndeterminate != targetIndeterminate) {
                    if (bar.visibility == View.VISIBLE) bar.visibility = View.GONE
                    bar.isIndeterminate = targetIndeterminate
                }
                if (bar.visibility != View.VISIBLE) {
                    bar.visibility = View.VISIBLE
                }
                if (!targetIndeterminate) {
                    bar.setProgressCompat(searchProgressPercent, searchProgressPercent > 0)
                }
            } else {
                if (bar.visibility != View.GONE) bar.visibility = View.GONE
                if (bar.isIndeterminate) bar.isIndeterminate = false
                bar.progress = 0
            }
        }

        resultsTitle?.text = "发现的设备（${candidateEndpoints.size}）"
        subnetInfo?.text = "当前网络：$subnetSummaryText"

        manualToggleBadge?.updateBadge(
            if (manualInputExpanded) "收起" else "展开",
            if (manualInputExpanded) BadgeTone.ACTIVE else BadgeTone.NEUTRAL
        )
        pairButton?.visibility = targetPairVis
        pairButton?.isEnabled = !isBusy && !quickMode
        connectButton?.isEnabled = !isBusy && !quickMode && (selectedEndpoint != null || host.isNotBlank() || !manualInputExpanded)
        disconnectButton?.isEnabled = !isBusy && !quickMode && connectedEndpoint != null

        status?.setTextAnimated(statusText)
        quickStatus?.setTextAnimated(statusText)
        val emphasized = quickMode && (quickStage is QuickCarInstallStage.AwaitingCarAuth || quickStage is QuickCarInstallStage.Succeeded)
        quickStatus?.setTextAppearance(if (emphasized) TextStyles.TitleMedium else TextStyles.BodyMedium)
        quickStatus?.typeface = if (emphasized) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val quickTone = when {
            quickCancelling -> BadgeTone.ACTIVE
            quickStage is QuickCarInstallStage.Succeeded -> BadgeTone.SUCCESS
            quickStage?.let { !QuickCarInstallUiPolicy.resolve(it).busy } == true -> BadgeTone.WARNING
            else -> BadgeTone.ACTIVE
        }
        quickBadge?.updateBadge(QuickCarInstallUiPolicy.resolveQuickBadge(quickStage, quickCancelling), quickTone)
        install?.text = if (localDestination) "安装到本机" else "安装到已选设备"
        install?.visibility = if (quickMode) View.GONE else View.VISIBLE
        install?.isEnabled = !isBusy && selectedApk != null &&
            (localDestination || (selectedEndpoint != null && connectedEndpoint == selectedEndpoint))

        val targetBusyVis = if (isBusy && !quickMode) View.VISIBLE else View.GONE
        val busyVisibilityChanged = (progress != null && progress?.visibility != targetBusyVis) ||
            (cancel != null && cancel?.visibility != targetBusyVis)
        if (busyVisibilityChanged) {
            prepareLayoutTransition(supportingInstallSection, emphasizeExit = !isBusy)
        }
        val quickUi = quickStage?.takeIf { quickMode }?.let(QuickCarInstallUiPolicy::resolve)
        val progressMode = if (quickCancelling) QuickCarProgressMode.INDETERMINATE else quickUi?.progressMode
        quickSpinner?.visibility = if (quickMode && isBusy &&
            progressMode == QuickCarProgressMode.INDETERMINATE) View.VISIBLE else View.GONE
        quickProgress?.let { bar ->
            val show = quickMode && isBusy && progressMode != QuickCarProgressMode.HIDDEN
            val indeterminate = progressMode != QuickCarProgressMode.DETERMINATE
            if (bar.isIndeterminate != indeterminate) {
                bar.visibility = View.GONE
                bar.isIndeterminate = indeterminate
            }
            if (!indeterminate) bar.setProgressCompat(quickUi?.percent ?: 0, true)
            bar.visibility = if (show) View.VISIBLE else View.GONE
        }
        progress?.visibility = targetBusyVis
        cancel?.visibility = targetBusyVis
        quickCancel?.visibility = if (quickMode && isBusy) View.VISIBLE else View.GONE
        quickCancel?.isEnabled = !quickCancelling
        quickCancel?.text = if (quickCancelling) "正在取消…" else "取消操作"
    }

    private fun setControlTreeEnabled(view: View?, enabled: Boolean) {
        view?.isEnabled = enabled
        if (view is ViewGroup) for (index in 0 until view.childCount) setControlTreeEnabled(view.getChildAt(index), enabled)
    }

    override fun cancel() {
        if (quickMode) {
            cancelQuickCarInstall()
            return
        }
        if (isSearching) {
            stopDiscovery("操作已取消")
            return
        }
        if (localAdbProbing) {
            stopLocalAdbProbe("已停止本机 ADB 检测")
            return
        }
        if (localDestination && installJob?.isActive == true) {
            PrivilegeRuntime.cancelOperations()
        }
        val cancelRemoteAdbOperation = !localDestination &&
            (installJob?.isActive == true || adbJob?.isActive == true)
        if (cancelRemoteAdbOperation) {
            isBusy = true
            statusText = "正在关闭 ADB 连接并等待操作停止…"
            updateControls()
            val installToCancel = installJob
            val adbToCancel = adbJob
            AdbUpdateCancellation.cancel(
                AdbUpdateCancellationPort { adbInstaller.cancelOperationAndAwait() }
            ) {
                activity.runOnUiThread {
                    if (!disposed) {
                        installToCancel?.cancel(CancellationException("用户取消操作"))
                        adbToCancel?.cancel(CancellationException("用户取消操作"))
                        installJob = null
                        adbJob = null
                        isBusy = false
                        statusText = "操作已取消"
                        updateControls()
                    }
                }
            }
            return
        }
        installJob?.cancel(CancellationException("用户取消操作"))
        adbJob?.cancel(CancellationException("用户取消无线搜索"))
        localAdbJob?.cancel(CancellationException("用户取消操作"))
        isBusy = false
        statusText = "操作已取消"
        updateControls()
    }

    override fun dispose() {
        if (disposed) return
        // Job.cancel 后 finally 可先清掉 busy 标志，先固定本次需要取消的本机操作。
        val cancelLocalOperations = localDestination && (installJob?.isActive == true || localAdbProbing)
        disposed = true
        quickRunGeneration++
        dismissQuickPasswordDialog()
        pairingDialog?.dismiss()
        pairingDialog = null
        localAdbPasswordDialog?.dismiss()
        localAdbPasswordDialog = null
        installJob?.cancel()
        adbJob?.cancel()
        localAdbJob?.cancel()
        val coordinator = quickCoordinator
        val installer = quickInstaller
        quickCoordinator = null
        quickInstaller = null
        scope.cancel()
        // cancel/join、ADB 关闭均可能等待网络收尾，页面销毁不等待它们。
        AdbUpdateCancellation.cancel(AdbUpdateCancellationPort {
            releaseQuickResources(coordinator, installer)
            if (cancelLocalOperations) runCatching { PrivilegeRuntime.cancelOperations() }
            runCatching { adbInstaller.cancelOperationAndAwait() }
            runCatching { adbInstaller.close() }
        }) { }
    }

    private fun buildDialogInputView(
        dialogContext: Context,
        hint: String,
        inputType: Int
    ): Pair<View, TextInputEditText> {
        val inputContainer = activity.uiContext.cardColumn()
        val horizontalPad = resolveDialogPreferredPaddingPx(dialogContext)
        inputContainer.setPaddingRelative(
            horizontalPad,
            activity.uiContext.dp(12f),
            horizontalPad,
            activity.uiContext.dp(4f)
        )
        val input = activity.uiContext.input(
            inputContainer,
            hint,
            "",
            inputType
        ) { }
        return activity.uiContext.cappedScroll(240f, inputContainer) to input
    }

    private fun resolveDialogPreferredPaddingPx(context: Context): Int {
        val tv = TypedValue()
        val resolved = if (context.theme.resolveAttribute(androidx.appcompat.R.attr.dialogPreferredPadding, tv, true)) {
            if (tv.resourceId != 0) {
                context.resources.getDimensionPixelSize(tv.resourceId)
            } else {
                TypedValue.complexToDimensionPixelSize(tv.data, context.resources.displayMetrics)
            }
        } else {
            0
        }
        return if (resolved > 0) resolved else context.dp(24f)
    }

    private fun displayTitleForEndpoint(endpoint: AdbEndpoint): String = when {
        endpoint.kind == AdbServiceKind.PAIRING -> endpoint.name.ifBlank { "无线调试配对服务" }
        endpoint.kind == AdbServiceKind.TLS_CONNECT -> endpoint.name.ifBlank { "无线调试连接服务" }
        else -> endpoint.name.ifBlank { "局域网 ADB 设备" }
    }

    private fun protocolBadgeHint(endpoint: AdbEndpoint): String = when (endpoint.kind) {
        AdbServiceKind.PAIRING -> "配对端口 · 点击输入配对码"
        AdbServiceKind.TLS_CONNECT -> "无线调试连接"
        AdbServiceKind.LEGACY -> if (endpoint.host.contains(':')) "IPv6 5555 直连" else "IPv4 5555 直连"
    }

    private companion object {
        fun defaultSearchButtonLabel(@Suppress("UNUSED_PARAMETER") directMode: Boolean): String =
            "搜索附近设备"

        fun defaultSearchIdleHint(directMode: Boolean): String =
            if (directMode) "自动搜索同一 Wi-Fi / 热点下的 5555 端口（支持 IPv6）。"
            else "自动搜索同一网络下已开启「无线调试」的配对与连接服务。"

        fun modeDescriptionText(directMode: Boolean): String =
            if (directMode) "免配对直连 5555 端口（深蓝 L06 同 Wi-Fi 下无需开无线调试，可直接搜出 IPv6）。"
            else "适用于开启了「无线调试」的 L06 车机或普通手机，首次需先输入 6 位配对码。"

        fun portHintText(directMode: Boolean): String =
            if (directMode) "连接端口（默认 5555）" else "端口（连接或配对端口）"
    }
}
