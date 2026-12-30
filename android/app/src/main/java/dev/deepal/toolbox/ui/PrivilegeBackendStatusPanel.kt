package dev.deepal.toolbox.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Rect
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.core.view.children
import com.google.android.material.materialswitch.MaterialSwitch
import dev.deepal.toolbox.MainActivity
import dev.deepal.toolbox.R
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.privilege.PrivilegeBackendState
import dev.deepal.toolbox.privilege.PrivilegeBackendAction
import dev.deepal.toolbox.privilege.PrivilegeBackendChoicePolicy
import dev.deepal.toolbox.privilege.PrivilegeOperationState
import dev.deepal.toolbox.privilege.PrivilegeRuntime
import dev.deepal.toolbox.shizuku.ShizukuGateway
import kotlinx.coroutines.*

/** 仅显示全局所选方式及补救操作；全局选择只在关于页。检测从不申请权限。 */
class PrivilegeBackendStatusPanel(
    private val activity: MainActivity,
    private val compact: Boolean = false,
    private val onState: ((PrivilegeBackendState) -> Unit)? = null
) : LinearLayout(activity.uiContext) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val detail = context.text("正在检测系统操作状态…", TextStyles.BodyMedium, TextTone.SECONDARY)
    private val actions = LinearLayout(context).apply { orientation = VERTICAL }
    internal val remedy: View? get() = actions.getChildAt(0)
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
                        onState?.invoke(state)
                        detail.setTextAnimated("当前使用：${state.backend.label}。${state.message}\n可在「关于」更改全局执行方式。")
                        val key = PrivilegeBackendChoicePolicy.action(state.backend, state.availability) to
                            (PrivilegeRuntime.operationState == PrivilegeOperationState.IDLE)
                        if (key != actionKey) {
                            actionKey = key
                            actions.removeAllViews()
                            // 紧凑页已有携带本页刷新回调的本机 ADB 配置入口。
                            val action = if (compact && key.first == PrivilegeBackendAction.CONFIGURE_ADB)
                                PrivilegeBackendAction.NONE else key.first
                            PrivilegeBackendActions.button(activity, action)?.let { button ->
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

/** 只为应用工具页收起排障项。状态由各页原有的检测结果刷新。 */
internal class ToolStatusRow(activity: MainActivity, supporting: LinearLayout, private val module: String) {
    private val context = activity.uiContext
    private val group = context.toolGroup(supporting)
    private val summary = context.caption("正在检测…", 14f, context.colorOf(R.color.tool_muted))
    private var warning = false
    private var configure: View? = null
    val details = DisclosureDetails(context, last = true)
    val row = context.addToolRow(group,
        context.caption("系统操作状态", 16f, context.colorOf(R.color.tool_ink), true),
        summary, Glyph.TUNE, last = true) {
        val expand = !details.expanded
        details.setExpanded(expand)
        logAction(module, "status_details", "expanded=$expand", DiagnosticResult.SUCCESS)
    } as LinearLayout

    init {
        row.minimumHeight = context.toolPx(68f)
        group.addView(details, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = context.toolPx(4f)
        })
        details.bind(row)
    }

    fun setAvailable(available: Boolean) {
        row.setToolAvailable(available)
        if (!available && details.expanded) details.setExpanded(false, animate = false)
    }

    fun bindSummary(label: String, notReady: Boolean, localConfig: View? = null) {
        configure = localConfig
        if (summary.text != label) summary.text = label
        if (warning == notReady) return
        warning = notReady
        val tone = BadgeTone.WARNING
        summary.setTextColor(context.colorOf(if (warning) tone.fgRes else R.color.tool_muted))
        summary.background = if (warning) context.face(context.colorOf(tone.bgRes), 12f) else null
        val pad = if (warning) context.toolPx(8f) else 0
        summary.setPadding(pad, pad / 2, pad, pad / 2)
    }

    /** 只定位到已有的配置或授权入口，不主动申请权限。 */
    fun revealRemedy() {
        if (!row.isEnabled || !row.isShown) return
        fun scrollToAction() {
            val panel = details.children.filterIsInstance<PrivilegeBackendStatusPanel>().firstOrNull()
            val target = configure?.takeIf { it.isShown } ?: panel?.remedy ?: panel ?: details
            target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), !ToolboxMotion.isMotionEnabled(context))
        }
        if (details.expanded) scrollToAction()
        else details.setExpanded(true, onExpanded = ::scrollToAction)
        logAction(module, "status_details", "expanded=true reason=backend_not_ready", DiagnosticResult.SUCCESS)
    }
}

/** 兼容直接写 isEnabled 的旧调用方。禁用只淡化子内容，保留容器底色和圆角。 */
internal open class ToolRowLayout(context: Context) : LinearLayout(context) {
    var blockedBy: ToolStatusRow? = null
    var segmentFirst: Boolean = false
    var segmentLast: Boolean = false

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        val contentAlpha = if (enabled) 1f else .38f
        for (i in 0 until childCount) getChildAt(i).alpha = contentAlpha
    }
}

internal fun View.setToolAvailable(available: Boolean, blockedBy: ToolStatusRow? = null) {
    // 开关本身仍禁用。只有明确提供补救入口的行才允许点按查看帮助。
    val help = blockedBy?.takeIf { !available && this is ToolRowLayout }
    if (this is ToolRowLayout && this.blockedBy !== help) {
        this.blockedBy = help
        ViewCompat.setStateDescription(this, if (help != null) "执行方式未就绪，点按查看解决办法" else null)
    }
    val enabled = available || help != null
    if (isEnabled != enabled) isEnabled = enabled
}

/** 整行发出请求，开关只跟随页面回读，取消确认不会留下错误的勾选。 */
internal class ToolStateSwitch(
    group: LinearLayout,
    title: String,
    hint: String?,
    glyph: Glyph = Glyph.TUNE,
    last: Boolean = false,
    action: () -> Unit
) {
    private val context = group.context
    private val plate = ToolIconPlate(context, glyph, active = false)
    private val toggle = MaterialSwitch(context).apply {
        minimumHeight = 0
        minHeight = 0
        setPadding(0, 0, 0, 0)
        val primary = context.colorOf(R.color.tool_primary)
        fun colors(on: Int, off: Int) = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(on, off))
        trackTintList = colors(primary, context.colorOf(R.color.tool_high))
        trackDecorationTintList = colors(primary, context.colorOf(R.color.tool_control_outline))
        thumbTintList = colors(context.colorOf(R.color.tool_on_primary), context.colorOf(R.color.tool_muted))
        thumbIconTintList = ColorStateList.valueOf(primary)
        thumbIconDrawable = null
    }
    private val hintView = hint?.let { context.caption(it, 14f, context.colorOf(R.color.tool_muted)) }
    private val row = context.addToolRow(group,
        context.caption(title, 16f, context.colorOf(R.color.tool_ink), true),
        hintView,
        glyph = glyph,
        toggle = toggle,
        last = last,
        iconPlate = plate,
        action = action)

    fun setHint(text: String) {
        if (hintView != null && hintView.text.toString() != text) hintView.text = text
    }

    fun render(checked: Boolean, available: Boolean, blockedBy: ToolStatusRow? = null) {
        if (toggle.isChecked != checked) {
            toggle.isChecked = checked
            toggle.thumbIconDrawable = if (checked) Glyph.OK.drawable(context, context.colorOf(R.color.tool_primary), 16) else null
        }
        plate.setActive(checked)
        toggle.isEnabled = available
        row.setToolAvailable(available, blockedBy)
        if (!available && blockedBy != null) toggle.alpha = .38f
        else if (available) toggle.alpha = 1f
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
