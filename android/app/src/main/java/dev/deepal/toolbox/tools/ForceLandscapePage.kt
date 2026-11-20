package dev.deepal.toolbox.tools

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.core.app.NotificationManagerCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.landscape.ForceLandscapeService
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
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.card
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.dp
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
    private var selectedScope = ToolboxPreferences.landscape(activity).getInt("scope", 0)
    private var selectedPackage = ToolboxPreferences.landscape(activity).getString("package", null).orEmpty()
    private var selectedLabel = ToolboxPreferences.landscape(activity).getString("label", null).orEmpty()
    private var enabled = ToolboxPreferences.landscape(activity).getBoolean("desiredEnabled", false)
    private var overlayGranted = false
    private var usageGranted = false
    private var actionError: String? = null
    private var stateText: MaterialTextView? = null
    private var stateChip: MaterialTextView? = null
    private var overlayChip: MaterialTextView? = null
    private var usageChip: MaterialTextView? = null
    private var notificationChip: MaterialTextView? = null
    private var permissionText: MaterialTextView? = null
    private var notificationText: MaterialTextView? = null
    private var scopeText: MaterialTextView? = null
    private var appText: MaterialTextView? = null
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
        val context = activity.uiContext
        readState()
        val column = context.column()
        context.addPageHeader(column, "强制锁定横屏", "支持全局持续横屏，或仅在指定应用前台时自动切换横屏。")

        val panels = LinearLayout(context).apply {
            orientation = if (activity.wideLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }

        val scope = context.column(20)
        scope.addView(context.text("生效范围", TextStyles.TitleLarge))
        context.addSpace(scope, 12)
        scopeOptionView = ExpandableOptionView(context).apply {
            setHeaderText(if (selectedScope == 0) "生效范围：全局" else "生效范围：指定应用")
            setItems(listOf("全局", "指定应用"), if (selectedScope == 0) 0 else 1) { which ->
                if (disposed || selectionLocked()) return@setItems
                selectedScope = if (which == 0) 0 else 1
                saveSelection()
            }
        }
        scope.addView(
            scopeOptionView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )
        context.addSpace(scope, 12)
        scopeText = context.text("", TextStyles.BodyMedium)
        scope.addView(scopeText)
        appSelection = context.column(0)
        appSelection?.let { selection ->
            context.addSpace(selection, 14)
            appText = context.text("尚未选择应用。", TextStyles.BodyLarge, TextTone.PRIMARY)
            selection.addView(appText)
            context.addSpace(selection, 10)
            chooseApp = context.button("选择应用", style = ButtonStyle.TONAL) { chooseApp() }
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
        scope.addView(appSelection)
        context.addPanel(panels, scope, activity.wideLayout, first = true)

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
        enabled = prefs.getBoolean("desiredEnabled", false)
        if (selectedScope == 0 && selectedPackage.isBlank() && prefs.contains("scope")) {
            selectedScope = prefs.getInt("scope", 0)
            selectedPackage = prefs.getString("package", null).orEmpty()
            selectedLabel = prefs.getString("label", null).orEmpty()
        }
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (true) {
                delay(1000)
                if (disposed) break
                readState()
                updateControls()
            }
        }
    }

    private fun chooseApp() {
        if (selectionLocked()) return
        isBusy = true
        updateControls()
        scope.launch {
            try {
                val apps = withContext(Dispatchers.IO) { ForceLandscapeService.launchableApps(activity) }
                if (disposed) return@launch
                if (apps.isEmpty()) {
                    actionError = "没有找到可选择的应用。"
                } else {
                    val entries = apps.map { AppEntry(it.first, it.second) }
                    val dialog = AppPickerDialog.create(
                        context = activity.uiContext,
                        title = "选择应用",
                        apps = entries
                    ) { selected ->
                        selectedPackage = selected.packageName
                        selectedLabel = selected.label
                        selectedScope = 1
                        saveSelection()
                    }
                    dialog.show()
                    activity.fitDialogWindow(dialog)
                }
            } catch (error: CancellationException) {
            } catch (error: Throwable) {
                actionError = "读取应用列表失败，请重试。"
            } finally {
                isBusy = false
                updateControls()
            }
        }
    }

    private fun saveSelection() {
        actionError = null
        runCatching {
            ToolboxPreferences.setLandscapeSelection(activity, selectedScope, selectedPackage, selectedLabel)
            logAction("landscape", "selection", "范围=$selectedScope；应用=${selectedLabel.ifBlank { "无" }}", DiagnosticResult.SUCCESS)
        }.onFailure { actionError = "当前选择尚未保存，请重新选择后重试。" }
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
        val next = !enabled
        if (next && !overlayGranted) {
            actionError = "请先允许显示在其他应用上层，再开启横屏锁定。"
            updateControls()
            return
        }
        if (next && selectedScope == 1 && (selectedPackage.isBlank() || !usageGranted)) {
            actionError = if (selectedPackage.isBlank()) "请先选择要自动横屏的应用。" else "请先允许使用情况访问，再开启自动横屏。"
            updateControls()
            return
        }
        isBusy = true
        updateControls()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (next) {
                        val started = ForceLandscapeService.start(
                            activity,
                            selectedScope,
                            selectedPackage.takeIf { selectedScope == 1 },
                            selectedLabel.takeIf { selectedScope == 1 }
                        )
                        if (!started) throw IllegalStateException("横屏服务未能启动，请检查权限后重试。")
                    } else {
                        val stopped = ForceLandscapeService.stop(activity)
                        if (!stopped) throw IllegalStateException("停止横屏服务失败，请重试。")
                    }
                }
            }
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
            isBusy = false
            readState()
            updateControls()
        }
    }

    private fun selectionLocked(): Boolean = isBusy || enabled

    private fun updateControls() {
        if (disposed) return
        val selectedApp = selectedPackage.isNotBlank()
        stateText?.setTextAnimated(describeState() + (actionError?.let { "\n$it" }.orEmpty()))
        when {
            actionError != null -> stateChip?.updateBadge("需处理", BadgeTone.ERROR)
            enabled && ForceLandscapeService.running -> stateChip?.updateBadge("运行中", BadgeTone.SUCCESS)
            enabled -> stateChip?.updateBadge("已开启", BadgeTone.ACTIVE)
            else -> stateChip?.updateBadge("未开启", BadgeTone.NEUTRAL)
        }
        scopeOptionView?.setHeaderText(if (selectedScope == 0) "生效范围：全局" else "生效范围：指定应用")
        scopeOptionView?.setSelectedIndex(if (selectedScope == 0) 0 else 1)
        scopeOptionView?.isEnabled = !selectionLocked()
        scopeText?.setTextAnimated((if (selectedScope == 0) "开启后持续保持横屏，切换应用后继续生效。" else "仅在所选应用前台时横屏；离开或锁屏后交还方向，继续等待下次进入。") + if (enabled) "\n停用后可修改范围和目标应用。" else "")
        appSelection?.setVisibilityAnimated(selectedScope == 1)
        appText?.setTextAnimated(if (selectedApp) "已选择：$selectedLabel\n$selectedPackage" else "尚未选择应用。")
        chooseApp?.isEnabled = !selectionLocked()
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

    private fun describeState(): String = when {
        !enabled && actionError == null -> if (selectedScope == 1) "自动横屏监测未开启。" else "横屏锁定未开启。"
        enabled && selectedScope == 1 -> "自动横屏监测已开启，等待 ${selectedLabel.ifBlank { selectedPackage.ifBlank { "指定应用" } }} 进入前台。"
        enabled -> "全局横屏服务已开启，正在等待系统应用方向请求。"
        else -> "横屏锁定未开启。"
    }

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        pollJob?.cancel(CancellationException("页面已关闭"))
        scope.cancel()
    }
}
