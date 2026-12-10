package dev.deepal.toolbox.ui

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.privilege.PrivilegeBackendAction
import dev.deepal.toolbox.privilege.PrivilegeBackendChoicePolicy
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.shizuku.ShizukuGateway
import kotlinx.coroutines.*

/** 仅显示全局所选方式及补救操作；全局选择只在关于页。检测从不申请权限。 */
class PrivilegeBackendStatusPanel(private val activity: MainActivity) : LinearLayout(activity.uiContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val detail = context.text("正在检测系统操作状态…", TextStyles.BodyMedium, TextTone.SECONDARY)
    private val actions = LinearLayout(context).apply { orientation = VERTICAL }
    private var job: Job? = null
    private var actionKey: Pair<PrivilegeBackendAction, Boolean>? = null

    init {
        orientation = VERTICAL
        addView(detail)
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addOnAttachStateChangeListener(object : OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                if (job?.isActive == true) return
                job = scope.launch {
                    while (isAttachedToWindow) {
                        val state = withContext(Dispatchers.IO) {
                            runCatching { PrivilegeRuntime.state(activity.applicationContext) }
                                .getOrElse { PrivilegeRuntime.cachedState(activity.applicationContext) }
                        }
                        detail.setTextAnimated("当前使用：${state.backend.label}。${state.message}\n可在「关于」更改全局执行方式。")
                        val key = PrivilegeBackendChoicePolicy.action(state.backend, state.availability) to
                            (PrivilegeRuntime.operationState == PrivilegeOperationState.IDLE)
                        if (key != actionKey) {
                            actionKey = key
                            actions.removeAllViews()
                            PrivilegeBackendActions.button(activity, key.first)?.let { button ->
                                button.isEnabled = key.second
                                actions.addView(button, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                            }
                        }
                        delay(3_000L)
                    }
                }
            }
            override fun onViewDetachedFromWindow(view: View) { job?.cancel(); job = null }
        })
    }
}

internal object PrivilegeBackendActions {
    fun button(activity: MainActivity, action: PrivilegeBackendAction, refreshed: () -> Unit = {}) = when (action) {
        PrivilegeBackendAction.NONE -> null
        PrivilegeBackendAction.CONFIGURE_ADB -> activity.uiContext.button("配置本机 ADB", style = ButtonStyle.OUTLINED) {
            LocalAdbConfigDialog.show(activity) { refreshed() }
        }
        PrivilegeBackendAction.INSTALL_SHIZUKU -> activity.uiContext.button("查看 Shizuku 安装说明", style = ButtonStyle.OUTLINED) {
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/"))) }
                .onFailure { activity.showMessage("无法打开 Shizuku 安装说明") }
        }
        PrivilegeBackendAction.AUTHORIZE_SHIZUKU -> activity.uiContext.button("申请 Shizuku 授权", style = ButtonStyle.OUTLINED) {
            ShizukuGateway.requestPermission(activity.applicationContext)
                .onFailure { activity.showMessage(it.message ?: "未能申请 Shizuku 授权") }
            refreshed()
        }
        PrivilegeBackendAction.START_SHIZUKU -> activity.uiContext.button("打开 Shizuku", style = ButtonStyle.OUTLINED) {
            ShizukuGateway.open(activity.applicationContext)
                .onFailure { activity.showMessage(it.message ?: "无法打开 Shizuku") }
        }
    }
}
