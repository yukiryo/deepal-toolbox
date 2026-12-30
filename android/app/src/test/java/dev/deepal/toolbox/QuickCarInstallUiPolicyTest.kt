package dev.deepal.toolbox

import dev.deepal.toolbox.adb.*
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.ui.OnboardingPolicy
import dev.deepal.toolbox.ui.QuickCarInstallUiPolicy
import dev.deepal.toolbox.ui.QuickCarProgressMode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class QuickCarInstallUiPolicyTest {
    @get:Rule val temporary = TemporaryFolder()
    private val car = AdbEndpoint("192.0.2.20", 5555)

    @Test fun checkingAndUnknownScanProgressUseOneIndeterminateProgress() {
        listOf(QuickCarInstallStage.CheckingPrerequisites,
            QuickCarInstallStage.Scanning("internal-phase", null, emptyList())).forEach {
            val state = QuickCarInstallUiPolicy.resolve(it)
            assertTrue(state.busy)
            assertEquals(QuickCarProgressMode.INDETERMINATE, state.progressMode)
            assertFalse(state.message.contains("internal-phase"))
        }
    }

    @Test fun scanningShowsPercentageAndDiscoveredCount() {
        val stage = QuickCarInstallStage.Scanning("ignored", AdbDiscoveryProgress(25, 100, 2, "network", "phase"), listOf(car))
        val state = QuickCarInstallUiPolicy.resolve(stage)
        assertEquals(QuickCarProgressMode.DETERMINATE, state.progressMode)
        assertEquals(25, state.percent)
        assertTrue(state.message.contains("25%"))
        assertTrue(state.message.contains("1 台"))
    }

    @Test fun missingNetworkOffersSettingsAndRetry() {
        val state = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.MissingNetwork("private-message"))
        assertFalse(state.busy)
        assertTrue(state.showNetworkSettings)
        assertEquals("重试一键安装", state.retryLabel)
        assertTrue(state.message.contains("手机个人热点"))
    }

    @Test fun noDeviceExplainsAllThreeChecksAndManualFallback() {
        val state = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.NoDeviceFound("ignored"))
        listOf("同一个 Wi-Fi", "客户端隔离", "屏幕已唤醒", "无需提前开无线调试", "手动输入地址", "配对").forEach {
            assertTrue("遗漏排查建议 $it", state.message.contains(it))
        }
        assertEquals("重新搜索并安装", state.retryLabel)
        assertFalse(state.busy)
    }

    @Test fun choosingATargetStaysBusyAndClearlyPrefersIpv6() {
        val state = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.MultipleCandidates(listOf(car, car.copy(host = "2001:db8::2"))))
        assertTrue(state.busy)
        assertTrue(state.allowTargetSelection)
        assertEquals(QuickCarProgressMode.HIDDEN, state.progressMode)
        assertTrue(state.message.contains("2 台"))
        assertTrue(state.message.contains("IPv6"))
    }

    @Test fun authorizationAndConnectionHaveDistinctActionableMessages() {
        val connecting = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.Connecting(car))
        assertTrue(connecting.message.contains("正在连接"))
        val waiting = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.AwaitingCarAuth(car))
        listOf("允许调试", "一律允许", "60 秒").forEach { assertTrue(waiting.message.contains(it)) }
        assertTrue(waiting.busy)
    }

    @Test fun transferIsDeterminateButInstallationAndRelaunchAreIndeterminate() {
        val transfer = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.UploadingAndInstalling(car, "正在传送 APK…", 42))
        assertEquals(QuickCarProgressMode.DETERMINATE, transfer.progressMode)
        assertEquals(42, transfer.percent)
        val installing = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.UploadingAndInstalling(car, "正在安装应用…", 0))
        val relaunching = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.UploadingAndInstalling(car, "Success", 100))
        listOf(installing, relaunching).forEach {
            assertEquals(QuickCarProgressMode.INDETERMINATE, it.progressMode)
            assertTrue(it.message.contains("静默安装"))
            assertTrue(it.message.contains("自动打开"))
        }
    }

    @Test fun passwordStatesDistinguishDefaultAndRejectedManualInput() {
        val first = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.PasswordRequired(car, false))
        val rejected = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.PasswordRequired(car, true))
        assertTrue(first.message.contains("内置默认调试密码"))
        assertTrue(rejected.message.contains("输入的调试密码"))
        assertTrue(first.busy)
        assertEquals(QuickCarProgressMode.HIDDEN, first.progressMode)
    }

    @Test fun terminalStatesOfferRetryAndStopShowingProgress() {
        val success = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.Succeeded(car, "component"))
        assertTrue(success.succeeded)
        assertEquals("已成功安装到深蓝 L06 车机并自动打开", success.message)
        assertEquals("再次一键推送", success.retryLabel)
        listOf(QuickCarInstallStage.Failed("/data/private password=do-not-display", "private-type"),
            QuickCarInstallStage.Cancelled("/data/private")).forEach {
            val state = QuickCarInstallUiPolicy.resolve(it)
            assertFalse(state.busy)
            assertEquals(QuickCarProgressMode.HIDDEN, state.progressMode)
            assertEquals("重新一键推送", state.retryLabel)
            assertFalse(state.message.contains("/data/"))
            assertFalse(state.message.contains("do-not-display"))
        }
    }

    @Test fun rejectedPackageShowsStandardFailureReasonAndKeepsUnknownCodesGeneric() {
        val rejected = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.Failed(
            "", "LocalAdbPackageRejectedException", "INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertFalse(rejected.busy)
        assertTrue(rejected.message.contains("车机未接受安装"))
        assertTrue(rejected.message.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertFalse(rejected.message.contains("检查已装版本、签名和剩余空间"))

        val generic = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.Failed(
            "", "LocalAdbPackageRejectedException", "/data/private password=do-not-display"))
        assertEquals("车机未接受安装，请检查已装版本、签名和剩余空间后重试。", generic.message)
        assertFalse(generic.message.contains("/data/"))
        assertFalse(generic.message.contains("do-not-display"))
    }

    @Test fun timeoutFailureMentionsNetworkAndCarAuthorization() {
        val state = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.Failed("", "SocketTimeoutException"))
        assertEquals(
            "等待车机响应超时，请确认手机与车机仍在同一网络，并检查车机调试授权后重试。",
            state.message
        )
        assertFalse(state.busy)
    }

    @Test fun quickBadgeExplainsEveryStageWithoutLeakingStageDetails() {
        val states = listOf(
            null to "准备中",
            QuickCarInstallStage.CheckingPrerequisites to "进行中",
            QuickCarInstallStage.Scanning("private", null, emptyList()) to "进行中",
            QuickCarInstallStage.MultipleCandidates(listOf(car)) to "等待选车机",
            QuickCarInstallStage.Connecting(car) to "进行中",
            QuickCarInstallStage.AwaitingCarAuth(car) to "等待车机允许",
            QuickCarInstallStage.PasswordRequired(car, false) to "需要密码",
            QuickCarInstallStage.UploadingAndInstalling(car, "private", 40) to "进行中",
            QuickCarInstallStage.Succeeded(car, "private") to "已完成",
            QuickCarInstallStage.MissingNetwork("private") to "未完成",
            QuickCarInstallStage.NoDeviceFound("private") to "未完成",
            QuickCarInstallStage.Failed("private", "private") to "未完成",
            QuickCarInstallStage.Cancelled("private") to "已取消"
        )
        states.forEach { (stage, label) ->
            assertEquals(label, QuickCarInstallUiPolicy.resolveQuickBadge(stage, cancelling = false))
            assertEquals("取消中", QuickCarInstallUiPolicy.resolveQuickBadge(stage, cancelling = true))
        }
    }

    @Test fun retryingOrLeavingAnyTerminalStageDoesNotShowCancellation() {
        listOf(QuickCarInstallStage.Succeeded(car, "component"),
            QuickCarInstallStage.MissingNetwork(""), QuickCarInstallStage.NoDeviceFound(""),
            QuickCarInstallStage.Failed("", "IOException"), QuickCarInstallStage.Cancelled("")).forEach { stage ->
            assertFalse(QuickCarInstallUiPolicy.shouldShowCancellation(stage, hasActiveTask = true))
            assertFalse(QuickCarInstallUiPolicy.shouldShowCancellation(stage, hasActiveTask = false))
        }
    }

    @Test fun onlyAnActiveUnfinishedTaskShowsCancellation() {
        listOf(null, QuickCarInstallStage.CheckingPrerequisites,
            QuickCarInstallStage.MultipleCandidates(listOf(car)),
            QuickCarInstallStage.AwaitingCarAuth(car), QuickCarInstallStage.PasswordRequired(car, true),
            QuickCarInstallStage.UploadingAndInstalling(car, "正在安装", 100)).forEach { stage ->
            assertTrue(QuickCarInstallUiPolicy.shouldShowCancellation(stage, hasActiveTask = true))
            assertFalse(QuickCarInstallUiPolicy.shouldShowCancellation(stage, hasActiveTask = false))
        }
    }

    @Test fun phoneEntriesAreHiddenForAllCarSignals() {
        for (launcher in listOf(false, true)) for (density in listOf(320, 960, 1280)) for (carMode in listOf(false, true)) {
            val eligible = DeviceRolePolicy.detect(launcher, density, carMode) == DeviceRole.PHONE_OR_OTHER
            assertEquals(!launcher && density < 960 && !carMode, eligible)
            assertEquals(eligible, OnboardingPolicy.showPhoneQuickInstallBanner(1, eligible))
        }
        val main = source("MainActivity.kt")
        val home = main.substringAfter("private fun renderHome(").substringBefore("internal fun isPhoneQuickInstallEligible")
        assertTrue(home.contains("if (isPhoneQuickInstallEligible())"))
        val start = home.indexOf("if (isPhoneQuickInstallEligible())")
        val button = home.indexOf("openQuickInstallToCar(QuickInstallSource.HOME_CARD)")
        assertTrue(start >= 0 && button > start && button < home.indexOf("OverviewView("))
        assertTrue(main.contains("DeviceRoleDetector.detect(this) == DeviceRole.PHONE_OR_OTHER"))
        assertTrue(main.substringAfter("fun openQuickInstallToCar(").substringBefore("private fun openTool(")
            .contains("quickCarInstallSource = source"))
    }

    @Test fun quickEventsSurviveTheRealReportFormatterWithoutSensitiveValues() {
        val directory = temporary.newFolder("diagnostics")
        val events = File(directory, "events.current.txt")
        val sensitive = listOf("/data/user/0/private/base.apk", "C:\\private\\key.pem", "192.0.2.20",
            "2001:db8::2", "password=private-value", "SERIAL_SAMPLE", "-----BEGIN PRIVATE KEY-----")
        for (source in QuickInstallSource.entries) for (attack in sensitive) {
            val detail = QuickCarInstallDiagnostics.formatDetail("failure", source, detailCode = attack, errorType = attack)
            events.appendText(ToolboxDiagnostics.formatEventLine("quick_car_install", "failure", DiagnosticResult.FAILURE, detail, null)!!)
        }
        QuickInstallSource.entries.forEach { source ->
            listOf(DiagnosticResult.START, DiagnosticResult.SUCCESS).forEach { result ->
                events.appendText(ToolboxDiagnostics.formatEventLine("quick_car_install", "release", result,
                    "source=${source.name} quiet=true", null)!!)
            }
        }
        val report = ToolboxDiagnostics.readReportContent(directory, "诊断导出\n")
        QuickInstallSource.entries.forEach { assertTrue(report.contains("source=${it.name}")) }
        sensitive.forEach { assertFalse("导出泄露 $it", report.contains(it)) }
        assertTrue(report.contains("error_type=Other"))
        assertTrue(report.contains("quiet=true"))
    }

    @Test fun quickEntryAndExitKeepUpdatingTheMountedPage() {
        val page = source("tools/AdbInstallPage.kt")
        val start = page.substringAfter("private fun startQuickCarInstall(").substringBefore("private fun applyQuickCarStage(")
        val leave = page.substringAfter("private fun leaveQuickMode(").substringBefore("private fun releaseQuickResources(")
        assertFalse("内部重建 view 会让可见页面继续引用旧控件", start.contains("refreshLayout()"))
        assertFalse("返回手动模式也必须更新已挂载页面", leave.contains("refreshLayout()"))
        assertTrue(start.contains("updateControls()"))
        assertTrue(leave.contains("updateControls()"))
    }

    @Test fun quickStatusCardPrecedesSettingsAndOwnsTheOnlyQuickProgress() {
        val page = source("tools/AdbInstallPage.kt")
        val settings = page.substringAfter("private fun buildSettingsPane(").substringBefore("private fun buildStatusPane(")
        val supporting = page.substringAfter("private fun buildStatusPane(").substringBefore("private fun rebuildNotices(")
        val controls = page.substringAfter("private fun updateControls(").substringBefore("private fun setControlTreeEnabled(")
        assertTrue("手机首屏必须先展示一键状态卡", settings.contains("val quickCard = context.addPaneCard(focus, null)"))
        assertTrue(settings.indexOf("val quickCard =") < settings.indexOf("val destinationCard ="))
        listOf("quickBadge =", "quickStatus =", "quickSpinner =", "quickProgress =", "quickCancel =", "quickActions =").forEach {
            assertTrue("顶部卡片缺少 $it", settings.contains(it))
            assertFalse("支持窗格重复创建 $it", supporting.contains(it))
        }
        assertTrue(controls.contains("quickCardHost?.visibility = if (quickMode) View.VISIBLE else View.GONE"))
        assertTrue(controls.contains("supportingInstallSection?.visibility = if (quickMode) View.GONE else View.VISIBLE"))
        assertTrue("隐藏顶部快捷卡不能改变手动页的首卡间距", controls.contains("val gap = if (quickMode) activity.uiContext.dp(PanePolicy.GAP_DP) else 0"))
        assertTrue("候选设备列表必须在远端窗格保留", supporting.contains("candidateRows = context.cardColumn()"))
        assertTrue(supporting.contains("connectionCard = context.addPaneCard(supporting, null)"))
        assertTrue(settings.contains("val destinationCard = context.toolGroup(focus)"))
    }

    @Test fun connectionAndQuickActionsUseTheSameControlsAndOnlyReflectAcceptedModes() {
        val page = source("tools/AdbInstallPage.kt")
        val quick = page.substringAfter("quickCardHost = quickCard.paneCardHost()").substringBefore("quickBadge =")
        val connection = page.substringAfter("connectionCardHost = connectionCard.paneCardHost()").substringBefore("connectionBadge =")
        assertTrue(quick.contains("toolPx(32f)") && quick.contains("R.color.tool_container"))
        assertTrue(connection.contains("toolPx(32f)") && connection.contains("R.color.tool_panel"))
        assertTrue(page.contains("val modeGroup = SectionTabBar("))
        assertTrue(page.contains("embedded = true"))
        assertTrue(page.contains("connectionModeGroup?.select(if (modeCompatible) 0 else 1)"))
        assertTrue(page.contains("setControlTreeEnabled(connectionModeGroup, canChange || isSearching)"))
        for (action in listOf("searchButton", "connectButton", "disconnectButton", "pairButton")) {
            assertTrue(action, page.contains("$action = context.toolButton("))
        }
        assertTrue(page.substringAfter("searchButton = context.toolButton(").substringBefore("}.apply").contains("onSearchButtonClick()"))
        assertTrue(page.contains("AdbPairingEntryPolicy.BUTTON_LABEL, Glyph.WIFI, ButtonStyle.OUTLINED) { showPairingDialog() }"))
        assertTrue(page.contains("localActions.setVisibilityAnimated("))
        assertTrue(page.contains("remoteActions.setVisibilityAnimated("))
        assertTrue(page.contains("manualPanel?.let { it.setVisibilityAnimated("))
    }

    @Test fun selectedDeviceKeepsAnIconAndIndependentAddressProtocolAndFileSuffixes() {
        val page = source("tools/AdbInstallPage.kt")
        val rows = page.substringAfter("private fun renderCandidates(").substringBefore("private fun onEndpointClicked(")
        val title = rows.substringAfter("val titleView =").substringBefore("val subtitleView =")
        val address = rows.substringAfter("val subtitleView =").substringBefore("texts.addView(titleView)")
        assertFalse(rows.contains('\u2713'))
        assertTrue(title.contains("if (selected)") && title.contains("Glyph.OK.drawable("))
        assertTrue(title.contains("maxLines = 1") && title.contains("TextUtils.TruncateAt.END"))
        assertTrue(address.contains("endpoint.address") && !address.contains("protocolBadgeHint"))
        assertTrue(address.contains("maxLines = 1") && address.contains("TextUtils.TruncateAt.MIDDLE"))
        assertTrue(rows.contains("texts.addView(context.caption(protocolBadgeHint(endpoint)"))
        val file = page.substringAfter("fileInfo = context.caption(").substringBefore("choose = context.addToolRow(")
        assertTrue(file.contains("maxLines = 2") && file.contains("TextUtils.TruncateAt.MIDDLE"))
        assertTrue(file.contains("updateFileLabel()"))
        assertTrue(page.contains("TextUtils.ellipsize(it, label.paint, width.toFloat(), TextUtils.TruncateAt.MIDDLE)"))
    }

    @Test fun remoteVerificationIsOwnedByThePageAndClearedOnEveryDismissal() {
        val page = source("tools/AdbInstallPage.kt")
        val prompt = page.substringAfter("if (error is AdbVerificationRequiredException && modeCompatible)")
            .substringBefore("private suspend fun retryRemoteInstall(")
        val guard = prompt.indexOf("disposed || activity.isFinishing || activity.isDestroyed")
        val owner = prompt.indexOf("remoteVerificationDialog = verificationDialog")
        val listener = prompt.indexOf("verificationDialog.setOnDismissListener")
        val show = prompt.indexOf("verificationDialog.show()")
        assertTrue(guard >= 0 && guard < owner && owner < listener && listener < show)
        val dismissal = prompt.substringAfter("verificationDialog.setOnDismissListener").substringBefore("verificationDialog.setOnShowListener")
        assertTrue(dismissal.contains("input.text?.clear()"))
        assertTrue(dismissal.contains("if (remoteVerificationDialog === verificationDialog) remoteVerificationDialog = null"))
        val dispose = page.substringAfter("override fun dispose()").substringBefore("private fun buildDialogInputView(")
        assertTrue(dispose.contains("remoteVerificationDialog?.dismiss()"))
        assertTrue(dispose.contains("remoteVerificationDialog = null"))
    }

    @Test fun completedQuickSessionsExitBeforePublishingCancellationText() {
        val page = source("tools/AdbInstallPage.kt")
        val cancellation = page.substringAfter("private fun cancelQuickCarInstall(").substringBefore("private fun leaveQuickMode(")
        val quietBranch = cancellation.substringAfter("if (!showCancellation)").substringBefore("quickCancelling = true")
        assertTrue("终态必须先走安静释放分支", cancellation.contains("QuickCarInstallUiPolicy.shouldShowCancellation("))
        assertTrue(quietBranch.contains("releaseQuickResources(coordinator, installer)"))
        assertTrue(quietBranch.contains("after?.invoke()"))
        assertTrue(quietBranch.contains("return"))
        assertFalse(quietBranch.contains("正在取消"))
        assertFalse(quietBranch.contains("QuickCarInstallStage.Cancelled"))
    }

    @Test fun localBackendPanelIsMountedOnDemandWithoutProbingFromQuickEntry() {
        val page = source("tools/AdbInstallPage.kt")
        val settings = page.substringAfter("private fun buildSettingsPane(").substringBefore("private fun buildStatusPane(")
        val controls = page.substringAfter("private fun updateControls(").substringBefore("private fun setControlTreeEnabled(")
        val supporting = page.substringAfter("private fun buildStatusPane(").substringBefore("private fun rebuildNotices(")
        assertFalse(settings.contains("PrivilegeBackendStatusPanel("))
        assertTrue(supporting.contains("backendStatusPanel = if (localDestination) localBackendPanel() else null"))
        assertTrue(supporting.contains("fun localBackendPanel() = PrivilegeBackendStatusPanel(activity, compact = true)"))
        assertTrue(controls.contains("localSectionContainer?.removeView(backendStatusPanel)"))
        assertTrue(controls.contains("if (localDestination && backendStatusPanel == null)"))
        assertTrue(controls.contains("localSectionContainer?.addView(backendStatusPanel, 0)"))
        val init = page.substringAfter("    init {").substringBefore("override fun refreshLayout()")
        assertTrue(init.contains("if (quickCarInstallSource != null) {\n            localDestination = false"))
        assertTrue(init.contains("if (localDestination) {\n            probeLocalAdb(autoTriggered = true)"))
    }

    @Test fun targetRowsCannotStartSearchPairingOrInstallAndActionsMoveTogether() {
        val page = source("tools/AdbInstallPage.kt")
        for (method in listOf("selectDestination", "toggleManualPanel", "selectConnectionMode")) {
            val body = page.substringAfter("private fun $method(").substringBefore("\n    }")
            assertTrue(body.contains("isBusy"))
            for (unsafe in listOf("installApk(", "discoverWireless(", "connectSelectedDevice(", "showPairingDialog(",
                "startQuickCarInstall(")) assertFalse("$method 意外触发 $unsafe", body.contains(unsafe))
        }
        assertTrue(page.contains("val target = if (localDestination) localActions else remoteActions"))
        assertTrue(page.contains("target.addView(section)"))
        assertTrue(page.contains("listOf(status, install, progress, cancel)"))
        assertTrue(page.contains("connectedEndpoint == selectedEndpoint"))
        assertTrue(page.contains("if (disposed || isBusy || quickMode || quickCancelling) return"))
        assertTrue(page.contains("val canChange = !quickCancelling && !isBusy"))
        assertTrue(page.contains("localRow.setToolAvailable(canChange || isSearching)"))
        assertTrue(page.contains("remoteRow.setToolAvailable(canChange)"))
        assertTrue(page.contains("manualRow.setToolAvailable(canChange)"))
        assertTrue(page.contains("choose?.setToolAvailable(canChange)"))
        assertTrue(page.contains("initialSourceLabel.startsWith(\"来自应用更新\")"))
        assertTrue(page.contains("initialSourceLabel.startsWith(\"来自外部\")"))
        assertTrue(page.contains("allowSystemFallback = true"))
    }

    private fun source(name: String): String = File("src/main/java/dev/deepal/toolbox", name).readText().replace("\r\n", "\n")
}
