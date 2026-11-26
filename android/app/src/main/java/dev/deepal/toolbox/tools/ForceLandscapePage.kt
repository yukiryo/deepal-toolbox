package dev.deepal.toolbox.tools

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.landscape.ForceLandscapeService
import dev.deepal.toolbox.landscape.LandscapeApp
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.AppEntry
import dev.deepal.toolbox.ui.AppPickerDialog
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.ButtonStyle
import dev.deepal.toolbox.ui.CardStyle
import dev.deepal.toolbox.ui.ExpandableOptionView
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.addPageHeader
import dev.deepal.toolbox.ui.addPanel
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.beginSmoothLayoutChange
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.findMotionRoot
import dev.deepal.toolbox.ui.keyValueRow
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import dev.deepal.toolbox.ui.noticeCard
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.setTextAnimated
import dev.deepal.toolbox.ui.setVisibilityAnimated
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text
import dev.deepal.toolbox.ui.updateBadge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ForceLandscapePage(private val activity: MainActivity) : ToolPage {
    override var isBusy: Boolean = false
        private set
    override lateinit var view: View

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pollJob: Job? = null
    private var disposed = false
    private var selectedScope = ToolboxPreferences.landscape(activity).getInt("scope", 0).let { if (it == 1) 1 else 0 }
    private var selectedApps: List<LandscapeApp> = ToolboxPreferences.readLandscapeApps(ToolboxPreferences.landscape(activity))
    private var enabled = ToolboxPreferences.landscape(activity).getBoolean("desiredEnabled", false)
    private var overlayGranted = false
    private var usageGranted = false
    private var actionError: String? = null
    private var activeDialog: AlertDialog? = null
    private var dialogGeneration = 0L
    private var renderedApps: List<LandscapeApp>? = null
    private val appRowButtons = mutableListOf<MaterialButton>()

    private var stateText: MaterialTextView? = null
    private var stateChip: MaterialTextView? = null
    private var overlayChip: MaterialTextView? = null
    private var usageChip: MaterialTextView? = null
    private var notificationChip: MaterialTextView? = null
    private var permissionText: MaterialTextView? = null
    private var notificationText: MaterialTextView? = null
    private var scopeText: MaterialTextView? = null
    private var appText: MaterialTextView? = null
    private var appListRows: LinearLayout? = null
    private var usageText: MaterialTextView? = null
    private var authorize: MaterialButton? = null
    private var toggle: MaterialButton? = null
    private var allowNotifications: MaterialButton? = null
    private var scopeOptionView: ExpandableOptionView? = null
    private var chooseApp: MaterialButton? = null
    private var authorizeUsage: MaterialButton? = null
    private var appSelection: LinearLayout? = null

    init {
        readState()
        refreshLayout()
        startPolling()
    }

    override fun refreshLayout() {
        if (disposed) return
        closeDialog()
        renderedApps = null
        appRowButtons.clear()
        val context = activity.uiContext
        readState()
        val column = context.column()
        context.addPageHeader(column, "强制锁定横屏", "支持全局持续横屏，或仅在指定应用前台时自动切换横屏。")

        val panels = LinearLayout(context).apply {
            orientation = if (activity.wideLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }

        val scopeCard = context.column(20)
        scopeCard.addView(context.text("生效范围", TextStyles.TitleLarge))
        context.addSpace(scopeCard, 12)
        scopeOptionView = ExpandableOptionView(context).apply {
            setHeaderText(if (selectedScope == 0) "生效范围：全局" else "生效范围：指定应用")
            setItems(listOf("全局", "指定应用"), if (selectedScope == 0) 0 else 1) { which ->
                if (disposed || isBusy) return@setItems
                val nextScope = if (which == 0) 0 else 1
                if (nextScope == selectedScope) return@setItems
                commitSelection(nextScope, selectedApps)
            }
        }
        scopeCard.addView(
            scopeOptionView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(scopeCard, 12)
        scopeText = context.text("", TextStyles.BodyMedium)
        scopeCard.addView(scopeText)
        appSelection = context.column(0)
        appSelection?.let { selection ->
            context.addSpace(selection, 14)
            appText = context.text("尚未选择应用。", TextStyles.BodyLarge, TextTone.PRIMARY)
            selection.addView(appText)
            context.addSpace(selection, 10)
            appListRows = context.column(0).apply {
                visibility = View.GONE
            }
            selection.addView(
                appListRows,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            chooseApp = context.button("选择应用", style = ButtonStyle.TONAL) { chooseApps() }
            selection.addView(chooseApp, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            context.addSpace(selection, 14)
            val (usageRow, uChip) = context.keyValueRow("使用情况访问", "检查中")
            usageChip = uChip
            selection.addView(usageRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            usageText = context.text("", TextStyles.BodyMedium)
            selection.addView(usageText)
            context.addSpace(selection, 10)
            authorizeUsage = context.button("前往允许使用情况访问", style = ButtonStyle.OUTLINED) {
                openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS, "无法打开使用情况访问页面，请在系统设置中允许深蓝工具箱使用情况访问权限。")
            }
            selection.addView(authorizeUsage, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        scopeCard.addView(appSelection)
        context.addPanel(panels, scopeCard, activity.wideLayout, first = true)

        val rightCol = context.column(0)
        val controls = context.column(20)
        val ctrlHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        ctrlHeader.addView(
            context.text("横屏控制", TextStyles.TitleLarge),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        stateChip = context.statusBadge("未开启", BadgeTone.NEUTRAL)
        ctrlHeader.addView(stateChip)
        controls.addView(ctrlHeader, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(controls, 12)
        stateText = context.text("正在读取状态。", TextStyles.BodyLarge, TextTone.PRIMARY).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
        controls.addView(stateText)
        context.addSpace(controls, 12)
        val (overlayRow, oChip) = context.keyValueRow("悬浮窗权限", "检查中")
        overlayChip = oChip
        controls.addView(overlayRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        permissionText = context.text("", TextStyles.BodyMedium)
        controls.addView(permissionText)
        context.addSpace(controls, 10)
        authorize = context.button("前往允许悬浮窗权限", style = ButtonStyle.TONAL) {
            openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "无法打开悬浮窗授权页面，请在系统设置中允许深蓝工具箱显示在其他应用上层。")
        }
        controls.addView(authorize, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        context.addSpace(controls, 10)
        toggle = context.button("开启横屏锁定", style = ButtonStyle.FILLED) { toggleService() }
        controls.addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        rightCol.addView(context.card(controls, CardStyle.FILLED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            context.addSpace(rightCol, 16)
            val notifications = context.column(20)
            val (notifRow, nChip) = context.keyValueRow("通知栏快捷停止（可选）", "检查中")
            notificationChip = nChip
            notifications.addView(notifRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            context.addSpace(notifications, 6)
            notificationText = context.text("", TextStyles.BodyMedium)
            notifications.addView(notificationText)
            context.addSpace(notifications, 10)
            allowNotifications = context.button("允许通知", style = ButtonStyle.OUTLINED) {
                logAction("landscape", "notification", "申请通知权限")
                runCatching { activity.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 6111) }
                    .onFailure { actionError = "暂时无法申请通知权限，仍可开启横屏锁定，并在此页面停止。" }
                updateControls()
            }
            notifications.addView(allowNotifications, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            rightCol.addView(context.card(notifications, CardStyle.FILLED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        val rightParams = if (activity.wideLayout) {
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        } else {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        panels.addView(rightCol, rightParams)
        column.addView(panels, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        context.addSpace(column, 20)
        column.addView(
            context.noticeCard(
                "使用说明",
                listOf(
                    "无需 Shizuku 或 Root，也不修改系统旋转开关；停止后立即交还方向控制。",
                    "部分系统页面、受保护窗口或分屏场景可能忽略方向覆盖请求。"
                )
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        view = context.scroll(column)
        updateControls()
    }

    private fun readState() {
        overlayGranted = Settings.canDrawOverlays(activity)
        usageGranted = ForceLandscapeService.usageGranted(activity)
        val prefs = ToolboxPreferences.landscape(activity)
        selectedScope = prefs.getInt("scope", 0).let { if (it == 1) 1 else 0 }
        selectedApps = ToolboxPreferences.readLandscapeApps(prefs)
        enabled = prefs.getBoolean("desiredEnabled", false)
    }

    private suspend fun pruneUninstalledAndNotify(): Boolean {
        val appContext = activity.applicationContext
        val (wasScope, wasActive, removed) = withContext(Dispatchers.IO) {
            val prefs = ToolboxPreferences.landscape(appContext)
            val scopeBefore = prefs.getInt("scope", 0)
            val activeBefore = prefs.getBoolean("desiredEnabled", false) || ForceLandscapeService.running
            Triple(scopeBefore, activeBefore, ForceLandscapeService.pruneUninstalledSelection(appContext))
        }
        if (removed.isEmpty() || disposed) return false
        logAction("landscape", "prune_notice", "界面同步移除未安装应用：${removed.size} 个", DiagnosticResult.SUCCESS)
        readState()
        updateControls()
        val autoStoppedNote = if (wasScope == 1 && wasActive && selectedApps.isEmpty() && !enabled) {
            "列表为空，已自动停用"
        } else {
            null
        }
        val labels = removed.map { it.label.ifBlank { it.packageName } }
        AppPickerDialog.formatPrunedAppsNotice(labels, autoStoppedNote)?.let { notice ->
            activity.showMessage(notice)
        }
        return true
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var initialCheckDone = false
            while (!disposed) {
                if (initialCheckDone) {
                    delay(1000)
                    if (disposed) break
                }
                if (!isBusy) {
                    val shouldPrune = !initialCheckDone ||
                        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    val pruned = if (shouldPrune) {
                        pruneUninstalledAndNotify()
                    } else {
                        false
                    }
                    if (!pruned && initialCheckDone && !disposed && !isBusy) {
                        readState()
                        updateControls()
                    }
                }
                initialCheckDone = true
            }
        }
    }

    private fun chooseApps() {
        if (disposed || isBusy || activeDialog != null) return
        val requestedGeneration = dialogGeneration
        isBusy = true
        updateControls()
        scope.launch {
            var dialogToShow: AlertDialog? = null
            var showGeneration = requestedGeneration
            try {
                try {
                    pruneUninstalledAndNotify()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    logResult("landscape", "prune_notice", "选择应用前清理已卸载应用", Result.failure<Unit>(error))
                }
                if (disposed || requestedGeneration != dialogGeneration) return@launch
                readState()
                val apps = withContext(Dispatchers.IO) { ForceLandscapeService.launchableApps(activity) }
                if (disposed || requestedGeneration != dialogGeneration) return@launch
                if (apps.isEmpty()) {
                    actionError = "没有找到可选择的应用。"
                } else {
                    val entries = apps.map { AppEntry(it.first, it.second) }
                    val initialSelected = selectedApps.map { it.packageName }.toSet()
                    showGeneration = closeDialog()
                    dialogToShow = AppPickerDialog.createMulti(
                        context = activity.uiContext,
                        title = "选择应用",
                        apps = entries,
                        initialSelectedPackages = initialSelected
                    ) { confirmed ->
                        if (disposed) return@createMulti
                        closeDialog()
                        val nextApps = confirmed.map { LandscapeApp(it.packageName, it.label) }
                        if (nextApps != selectedApps) {
                            commitSelection(selectedScope, nextApps)
                        }
                    }
                }
            } catch (_: CancellationException) {
            } catch (_: Throwable) {
                actionError = "读取应用列表失败，请重试。"
            } finally {
                if (!disposed) {
                    isBusy = false
                    updateControls()
                }
            }
            if (!disposed && dialogToShow != null && showGeneration == dialogGeneration) {
                showDialog(dialogToShow, showGeneration)
            }
        }
    }

    private fun removeApp(app: LandscapeApp) {
        if (disposed || isBusy) return
        val nextApps = selectedApps.filterNot { it.packageName == app.packageName }
        commitSelection(selectedScope, nextApps)
    }

    private fun commitSelection(nextScope: Int, nextApps: List<LandscapeApp>) {
        if (disposed || isBusy) return
        if (nextScope == selectedScope && nextApps == selectedApps) return
        val wasAppsNonEmpty = selectedApps.isNotEmpty()
        isBusy = true
        actionError = null
        updateControls()
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { ToolboxPreferences.setLandscapeSelection(activity, nextScope, nextApps) }.getOrDefault(false)
                }
                if (disposed) return@launch
                if (!saved) {
                    actionError = "当前选择尚未保存，请重新选择后重试。"
                    return@launch
                }
                selectedScope = nextScope
                selectedApps = nextApps
                logAction(
                    "landscape",
                    "selection",
                    "范围=${if (selectedScope == 1) "指定应用" else "全局"}；应用计数=${selectedApps.size}",
                    DiagnosticResult.SUCCESS
                )
                if (enabled) {
                    applyRunningSelectionUpdate(wasAppsNonEmpty)
                }
            } finally {
                if (!disposed) {
                    isBusy = false
                    readState()
                    updateControls()
                }
            }
        }
    }

    private suspend fun applyRunningSelectionUpdate(wasAppsNonEmpty: Boolean) {
        val hasOverlay = Settings.canDrawOverlays(activity)
        val hasUsage = ForceLandscapeService.usageGranted(activity)
        if (selectedScope == 1 && selectedApps.isEmpty()) {
            val stopped = withContext(Dispatchers.IO) { ForceLandscapeService.stop(activity) }
            if (disposed) return
            if (stopped) {
                enabled = false
                logAction("landscape", "auto_stop", "指定应用列表为空，自动停用横屏锁定", DiagnosticResult.SUCCESS)
                val message = if (wasAppsNonEmpty) {
                    "已清空应用列表，横屏锁定已自动停用。"
                } else {
                    "尚未选择应用，横屏锁定已自动停用。"
                }
                activity.showMessage(message)
            } else {
                logAction("landscape", "auto_stop", "清空列表后自动停用横屏服务失败", DiagnosticResult.FAILURE)
                actionError = "应用列表已清空，但停用横屏服务失败，请手动停止。"
            }
            return
        }
        if (selectedScope == 1 && !hasUsage) {
            val stopped = withContext(Dispatchers.IO) { ForceLandscapeService.stop(activity) }
            if (disposed) return
            if (stopped) {
                enabled = false
                actionError = "已切换到指定应用模式，请先允许使用情况访问后再重新开启。"
                logAction(
                    "landscape",
                    "auto_stop",
                    "缺少使用情况访问权限，已自动停用横屏锁定；应用计数=${selectedApps.size}",
                    DiagnosticResult.FAILURE
                )
                activity.showMessage("请先允许使用情况访问后再开启指定应用横屏")
            } else {
                logAction("landscape", "auto_stop", "缺少使用情况权限且停用横屏服务失败", DiagnosticResult.FAILURE)
                actionError = "缺少使用情况访问权限，且停用横屏服务失败，请手动停止。"
            }
            return
        }
        if (!hasOverlay) {
            val stopped = withContext(Dispatchers.IO) { ForceLandscapeService.stop(activity) }
            if (disposed) return
            if (stopped) {
                enabled = false
                actionError = "悬浮窗权限未允许，横屏锁定已自动停用。"
                logAction("landscape", "auto_stop", "缺少悬浮窗权限，已自动停用横屏锁定", DiagnosticResult.FAILURE)
            } else {
                actionError = "悬浮窗权限未允许，且停用横屏服务失败，请手动停止。"
            }
            return
        }
        val targetPackages = if (selectedScope == 1) selectedApps.map { it.packageName } else emptyList()
        val updated = withContext(Dispatchers.IO) {
            ForceLandscapeService.start(
                context = activity,
                scope = selectedScope,
                targetPackages = targetPackages,
                persist = false
            )
        }
        if (disposed) return
        if (updated) {
            logAction(
                "landscape",
                "hot_reload",
                "范围=${if (selectedScope == 1) "指定应用" else "全局"}；目标应用计数=${targetPackages.size}",
                DiagnosticResult.SUCCESS
            )
            activity.showMessage("已同步更新运行中的横屏设置")
        } else {
            logAction(
                "landscape",
                "hot_reload",
                "同步更新运行中横屏设置失败；范围=${if (selectedScope == 1) "指定应用" else "全局"}；目标应用计数=${targetPackages.size}",
                DiagnosticResult.FAILURE
            )
            actionError = "横屏设置已保存，但热更新运行状态失败，请检查权限后重试。"
        }
    }

    private fun renderAppList() {
        val rows = appListRows ?: return
        if (renderedApps == selectedApps) {
            appRowButtons.forEach { it.isEnabled = !isBusy }
            return
        }
        renderedApps = selectedApps
        if (rows.isAttachedToWindow && rows.isLaidOut) {
            rows.findMotionRoot()?.beginSmoothLayoutChange()
        }
        rows.removeAllViews()
        appRowButtons.clear()
        if (selectedApps.isEmpty()) {
            rows.visibility = View.GONE
            return
        }
        val context = activity.uiContext
        rows.visibility = View.VISIBLE
        selectedApps.forEachIndexed { index, app ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(16f), context.dp(12f), context.dp(8f), context.dp(12f))
            }
            val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            titleCol.addView(
                context.text(app.label, TextStyles.TitleMedium, TextTone.PRIMARY).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            titleCol.addView(
                context.text(app.packageName, TextStyles.BodySmall, TextTone.SECONDARY).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
            )
            row.addView(
                titleCol,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8f)
                }
            )
            val removeBtn = context.button("移除", style = ButtonStyle.TEXT) {
                removeApp(app)
            }.apply {
                minimumHeight = context.dp(48f)
                minimumWidth = 0
                minWidth = 0
                setPadding(context.dp(12f), 0, context.dp(12f), 0)
                setTextColor(context.colorOf(R.color.deepal_error))
                contentDescription = "从横屏列表移除 ${app.label}"
                isEnabled = !isBusy
            }
            appRowButtons.add(removeBtn)
            row.addView(
                removeBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
            rows.addView(
                context.card(row, CardStyle.OUTLINED),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(if (index < selectedApps.lastIndex) 8f else 10f)
                }
            )
        }
    }

    private fun closeDialog(): Long {
        dialogGeneration++
        val previous = activeDialog
        activeDialog = null
        previous?.dismiss()
        return dialogGeneration
    }

    private fun showDialog(dialog: AlertDialog, generation: Long) {
        if (disposed || generation != dialogGeneration) return
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeDialog = null
                dialogGeneration++
                if (!disposed) updateControls()
            }
        }
        dialog.show()
        activity.fitDialogWindow(dialog)
        updateControls()
    }

    private fun openSettings(action: String, failureMessage: String) {
        actionError = null
        runCatching {
            val intent = Intent(action, Uri.parse("package:${activity.packageName}"))
            try { activity.startActivity(intent) } catch (error: android.content.ActivityNotFoundException) { activity.startActivity(Intent(action)) }
        }.onFailure { actionError = failureMessage }
        readState()
        updateControls()
    }

    private fun toggleService() {
        if (disposed || isBusy) return
        val next = !enabled
        if (next && !overlayGranted) {
            actionError = "请先允许显示在其他应用上层，再开启横屏锁定。"
            updateControls()
            return
        }
        if (next && selectedScope == 1 && (selectedApps.isEmpty() || !usageGranted)) {
            actionError = if (selectedApps.isEmpty()) "请先选择要自动横屏的应用。" else "请先允许使用情况访问，再开启自动横屏。"
            updateControls()
            return
        }
        isBusy = true
        updateControls()
        scope.launch {
            try {
                if (next && selectedScope == 1) {
                    val pruned = pruneUninstalledAndNotify()
                    if (disposed) return@launch
                    readState()
                    if (selectedApps.isEmpty()) {
                        actionError = if (pruned) {
                            "原已选择的应用均已卸载，请重新选择应用。"
                        } else {
                            "请先选择要自动横屏的应用。"
                        }
                        return@launch
                    }
                }
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        if (next) {
                            val targetPackages = if (selectedScope == 1) selectedApps.map { it.packageName } else emptyList()
                            val started = ForceLandscapeService.start(
                                context = activity,
                                scope = selectedScope,
                                targetPackages = targetPackages,
                                persist = true
                            )
                            if (!started) throw IllegalStateException("横屏服务未能启动，请检查权限后重试。")
                        } else {
                            val stopped = ForceLandscapeService.stop(activity)
                            if (!stopped) throw IllegalStateException("停止横屏服务失败，请重试。")
                        }
                    }
                }
                if (disposed) return@launch
                logResult("landscape", "service", if (next) "开启横屏锁定" else "停用并恢复", result)
                result.fold(
                    onSuccess = {
                        actionError = null
                        ToolboxPreferences.setLandscapeEnabled(activity, next)
                        enabled = next
                    },
                    onFailure = { err ->
                        actionError = err.message ?: "横屏状态切换失败，请重试。"
                    }
                )
            } finally {
                if (!disposed) {
                    isBusy = false
                    readState()
                    updateControls()
                }
            }
        }
    }

    private fun updateControls() {
        if (disposed) return
        stateText?.setTextAnimated(describeState() + (actionError?.let { "\n$it" }.orEmpty()))
        when {
            actionError != null -> stateChip?.updateBadge("需处理", BadgeTone.ERROR)
            enabled && ForceLandscapeService.running -> stateChip?.updateBadge("运行中", BadgeTone.SUCCESS)
            enabled -> stateChip?.updateBadge("已开启", BadgeTone.ACTIVE)
            else -> stateChip?.updateBadge("未开启", BadgeTone.NEUTRAL)
        }
        scopeOptionView?.setHeaderText(if (selectedScope == 0) "生效范围：全局" else "生效范围：指定应用")
        scopeOptionView?.setSelectedIndex(if (selectedScope == 0) 0 else 1)
        scopeOptionView?.isEnabled = !isBusy
        scopeText?.setTextAnimated(
            (if (selectedScope == 0) "开启后持续保持横屏，切换应用后继续生效。" else "仅在所选应用前台时横屏；离开或锁屏后交还方向，继续等待下次进入。") +
                if (enabled) "\n运行中修改范围或应用列表会立即生效。" else ""
        )
        appSelection?.setVisibilityAnimated(selectedScope == 1)
        appText?.setTextAnimated(
            if (selectedApps.isNotEmpty()) "已选择 ${selectedApps.size} 个应用" else "尚未选择应用。"
        )
        renderAppList()
        chooseApp?.text = if (selectedApps.isEmpty()) "选择应用" else "选择应用（已选 ${selectedApps.size} 个）"
        chooseApp?.isEnabled = !isBusy
        usageChip?.updateBadge(if (usageGranted) "已授权" else "未授权", if (usageGranted) BadgeTone.SUCCESS else BadgeTone.WARNING)
        usageText?.text = if (usageGranted) "已允许使用情况访问，用于识别所选应用是否在前台。" else "指定应用模式需要使用情况访问，用于识别应用的进入与离开。"
        authorizeUsage?.setVisibilityAnimated(!usageGranted)
        authorizeUsage?.isEnabled = !isBusy
        overlayChip?.updateBadge(if (overlayGranted) "已授权" else "未授权", if (overlayGranted) BadgeTone.SUCCESS else BadgeTone.WARNING)
        permissionText?.text = if (overlayGranted) "已允许显示在其他应用上层。" else "需要先允许“显示在其他应用上层”。"
        authorize?.setVisibilityAnimated(!overlayGranted)
        authorize?.isEnabled = !isBusy
        toggle?.text = if (enabled) "停用并恢复" else if (selectedScope == 1) "开启自动横屏" else "开启横屏锁定"
        toggle?.isEnabled = !isBusy
        val notificationsGranted = NotificationManagerCompat.from(activity).areNotificationsEnabled()
        notificationChip?.updateBadge(if (notificationsGranted) "已允许" else "未允许", if (notificationsGranted) BadgeTone.SUCCESS else BadgeTone.NEUTRAL)
        notificationText?.text = if (notificationsGranted) "已允许通知。服务运行时，可从通知栏停用并恢复。" else "允许通知后，可从通知栏停用。拒绝不影响开启；通知栏可能不显示入口，请回到此页面停用。"
        allowNotifications?.setVisibilityAnimated(!notificationsGranted)
        allowNotifications?.isEnabled = !isBusy
    }

    private fun summarizeSelectedApps(): String = when (selectedApps.size) {
        0 -> "指定应用"
        1 -> selectedApps[0].label.ifBlank { selectedApps[0].packageName }
        2 -> {
            val first = selectedApps[0].label.ifBlank { selectedApps[0].packageName }
            val second = selectedApps[1].label.ifBlank { selectedApps[1].packageName }
            "$first、$second"
        }
        else -> {
            val first = selectedApps[0].label.ifBlank { selectedApps[0].packageName }
            val second = selectedApps[1].label.ifBlank { selectedApps[1].packageName }
            "$first、$second 等共 ${selectedApps.size} 个应用"
        }
    }

    private fun describeState(): String = when {
        !enabled && actionError == null -> if (selectedScope == 1) "自动横屏监测未开启。" else "横屏锁定未开启。"
        enabled && selectedScope == 1 -> "自动横屏监测已开启，等待 ${summarizeSelectedApps()} 进入前台。"
        enabled -> "全局横屏服务已开启，正在等待系统应用方向请求。"
        else -> "横屏锁定未开启。"
    }

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        closeDialog()
        pollJob?.cancel(CancellationException("页面已关闭"))
        scope.cancel()
        appRowButtons.clear()
    }
}