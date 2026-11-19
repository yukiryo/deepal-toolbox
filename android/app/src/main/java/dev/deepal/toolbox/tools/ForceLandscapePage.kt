package dev.deepal.toolbox.tools

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.button.MaterialButton
import com.google.android.material.textview.MaterialTextView
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.landscape.ForceLandscapeService
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.ui.ToolPage
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.addCard
import dev.deepal.toolbox.ui.addSpace
import dev.deepal.toolbox.ui.button
import dev.deepal.toolbox.ui.column
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult
import dev.deepal.toolbox.ui.scroll
import dev.deepal.toolbox.ui.text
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
    private var permissionText: MaterialTextView? = null
    private var notificationText: MaterialTextView? = null
    private var scopeText: MaterialTextView? = null
    private var appText: MaterialTextView? = null
    private var usageText: MaterialTextView? = null
    private var authorize: MaterialButton? = null
    private var toggle: MaterialButton? = null
    private var allowNotifications: MaterialButton? = null
    private var chooseScope: MaterialButton? = null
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
        column.addView(context.text("强制锁定横屏", TextStyles.HeadlineMedium))
        context.addSpace(column, 8)
        column.addView(context.text("选择全局保持横屏，或仅在指定应用前台时自动横屏。", TextStyles.BodyLarge))
        context.addSpace(column, 20)

        val scope = context.column(20)
        scope.addView(context.text("生效范围", TextStyles.TitleLarge))
        context.addSpace(scope, 12)
        chooseScope = context.button(if (selectedScope == 0) "全局" else "指定应用", outlined = true) { chooseScope() }
        scope.addView(chooseScope)
        context.addSpace(scope, 12)
        scopeText = context.text("", TextStyles.BodyMedium)
        scope.addView(scopeText)
        appSelection = context.column(0)
        appSelection?.let { selection ->
            context.addSpace(selection, 16)
            appText = context.text("尚未选择应用。", TextStyles.BodyLarge)
            selection.addView(appText)
            context.addSpace(selection, 12)
            chooseApp = context.button("选择应用", outlined = true) { chooseApp() }
            selection.addView(chooseApp)
            context.addSpace(selection, 16)
            usageText = context.text("", TextStyles.BodyMedium)
            selection.addView(usageText)
            context.addSpace(selection, 12)
            authorizeUsage = context.button("允许使用情况访问", outlined = true) { openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS, "无法打开使用情况访问页面，请在系统设置中允许深蓝工具箱使用情况访问权限。") }
            selection.addView(authorizeUsage)
        }
        scope.addView(appSelection)
        context.addCard(column, scope)
        context.addSpace(column, 20)

        val controls = context.column(20)
        controls.addView(context.text("横屏锁定", TextStyles.TitleLarge))
        context.addSpace(controls, 12)
        stateText = context.text("正在读取状态。", TextStyles.BodyLarge).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setTextIsSelectable(true)
        }
        controls.addView(stateText)
        context.addSpace(controls, 12)
        permissionText = context.text("", TextStyles.BodyMedium)
        controls.addView(permissionText)
        context.addSpace(controls, 12)
        authorize = context.button("允许显示在其他应用上层", outlined = true) { openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "无法打开悬浮窗授权页面，请在系统设置中允许深蓝工具箱显示在其他应用上层。") }
        controls.addView(authorize)
        context.addSpace(controls, 8)
        toggle = context.button("开启横屏锁定") { toggleService() }
        controls.addView(toggle)
        context.addCard(column, controls)

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            context.addSpace(column, 20)
            val notifications = context.column(20)
            notifications.addView(context.text("通知（可选）", TextStyles.TitleLarge))
            context.addSpace(notifications, 12)
            notificationText = context.text("", TextStyles.BodyMedium)
            notifications.addView(notificationText)
            context.addSpace(notifications, 12)
            allowNotifications = context.button("允许通知", outlined = true) {
                logAction("landscape", "notification", "申请通知权限")
                runCatching { activity.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 6111) }
                    .onFailure { actionError = "暂时无法申请通知权限，仍可开启横屏锁定，并在此页面停止。" }
                updateControls()
            }
            notifications.addView(allowNotifications)
            context.addCard(column, notifications)
        }
        context.addSpace(column, 20)
        column.addView(context.text("无需 Shizuku 或 Root，不修改系统旋转设置。停止后，方向由系统设置和当前应用决定。部分系统、受保护页面或分屏可能不响应横屏请求。", TextStyles.BodyMedium))
        view = context.scroll(column)
        updateControls()
    }

    private fun readState() {
        overlayGranted = Settings.canDrawOverlays(activity)
        usageGranted = hasUsageAccess(activity)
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

    private fun chooseScope() {
        if (selectionLocked()) return
        val labels = arrayOf("全局", "指定应用")
        var dialog: androidx.appcompat.app.AlertDialog? = null
        dialog = MaterialAlertDialogBuilder(activity.uiContext)
            .setTitle("生效范围")
            .setSingleChoiceItems(labels, if (selectedScope == 0) 0 else 1) { _, which ->
                dialog?.dismiss()
                selectedScope = if (which == 0) 0 else 1
                saveSelection()
            }
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
        activity.fitDialogWindow(dialog)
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
                    val labels = apps.map { "${it.second}\n${it.first}" }.toTypedArray()
                    val dialog = MaterialAlertDialogBuilder(activity.uiContext)
                        .setTitle("选择应用")
                        .setItems(labels) { _, which ->
                            selectedPackage = apps[which].first
                            selectedLabel = apps[which].second
                            selectedScope = 1
                            saveSelection()
                        }
                        .setNegativeButton("取消", null)
                        .create()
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
            ToolboxPreferences.landscape(activity).edit()
                .putInt("scope", selectedScope)
                .putString("package", selectedPackage)
                .putString("label", selectedLabel)
                .apply()
            logAction("landscape", "selection", "范围=$selectedScope；应用=${selectedLabel.ifBlank { "无" }}", dev.deepal.toolbox.diagnostics.DiagnosticResult.SUCCESS)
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
                        ForceLandscapeService.start(activity, selectedScope, selectedPackage.takeIf { selectedScope == 1 }, selectedLabel.takeIf { selectedScope == 1 })
                    } else ForceLandscapeService.stop(activity)
                }
            }
            logResult("landscape", "service", if (next) "开启横屏锁定" else "停用并恢复", result)
            ToolboxPreferences.setLandscapeEnabled(activity, next)
            enabled = next
            isBusy = false
            readState()
            updateControls()
        }
    }

    private fun selectionLocked(): Boolean = isBusy || enabled

    private fun updateControls() {
        if (disposed) return
        val selectedApp = selectedPackage.isNotBlank()
        stateText?.text = describeState() + (actionError?.let { "\n$it" }.orEmpty())
        chooseScope?.text = if (selectedScope == 0) "全局" else "指定应用"
        chooseScope?.isEnabled = !selectionLocked()
        scopeText?.text = (if (selectedScope == 0) "开启后持续保持横屏，切换应用后继续生效。" else "仅在所选应用前台时横屏；离开或锁屏后交还方向，继续等待下次进入。") + if (enabled) "\n停用后可修改范围和目标应用。" else ""
        appSelection?.visibility = if (selectedScope == 1) View.VISIBLE else View.GONE
        appText?.text = if (selectedApp) "已选择：$selectedLabel\n$selectedPackage" else "尚未选择应用。"
        chooseApp?.isEnabled = !selectionLocked()
        usageText?.text = if (usageGranted) "已允许使用情况访问，用于识别所选应用是否在前台。" else "指定应用模式需要使用情况访问，用于识别应用的进入与离开。"
        authorizeUsage?.visibility = if (usageGranted) View.GONE else View.VISIBLE
        authorizeUsage?.isEnabled = !isBusy
        permissionText?.text = if (overlayGranted) "已允许显示在其他应用上层。" else "需要先允许“显示在其他应用上层”。"
        authorize?.visibility = if (overlayGranted) View.GONE else View.VISIBLE
        authorize?.isEnabled = !isBusy
        toggle?.text = if (enabled) "停用并恢复" else if (selectedScope == 1) "开启自动横屏" else "开启横屏锁定"
        toggle?.isEnabled = !isBusy
        val notificationsGranted = android.os.Build.VERSION.SDK_INT < 33 || androidx.core.content.ContextCompat.checkSelfPermission(activity, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        notificationText?.text = if (notificationsGranted) "已允许通知。服务运行时，可从通知栏停用并恢复。" else "允许通知后，可从通知栏停用。拒绝不影响开启；通知栏可能不显示入口，请回到此页面停用。"
        allowNotifications?.visibility = if (notificationsGranted) View.GONE else View.VISIBLE
        allowNotifications?.isEnabled = !isBusy
    }

    private fun describeState(): String = when {
        !enabled && actionError == null -> if (selectedScope == 1) "自动横屏监测未开启。" else "横屏锁定未开启。"
        enabled && selectedScope == 1 -> "自动横屏监测已开启，等待 ${selectedLabel.ifBlank { selectedPackage.ifBlank { "指定应用" } }} 进入前台。"
        enabled -> "全局横屏服务已开启，正在等待系统应用方向请求。"
        else -> "横屏锁定未开启。"
    }

    private fun hasUsageAccess(context: Context): Boolean = runCatching {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName)
        }
        mode == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    override fun cancel() = dispose()

    override fun dispose() {
        if (disposed) return
        disposed = true
        pollJob?.cancel(CancellationException("页面已关闭"))
        scope.cancel()
    }
}
