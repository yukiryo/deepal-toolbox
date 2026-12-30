package dev.deepal.toolbox.mediacard

import android.content.Context
import android.graphics.Color
import android.text.TextUtils.TruncateAt
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.deepal.toolbox.R
import dev.deepal.toolbox.ui.BadgeTone
import dev.deepal.toolbox.ui.TextStyles
import dev.deepal.toolbox.ui.TextTone
import dev.deepal.toolbox.ui.attachPressFeedback
import dev.deepal.toolbox.ui.cappedScroll
import dev.deepal.toolbox.ui.colorOf
import dev.deepal.toolbox.ui.dp
import dev.deepal.toolbox.ui.roundedRipple
import dev.deepal.toolbox.ui.statusBadge
import dev.deepal.toolbox.ui.text

/**
 * 「卡片来源」选择弹窗：26 个槽位放在可滚动列表里，不再在页面里展开成长长一列。
 * 高度上限只用 dp 计算，内容少时按 `WRAP_CONTENT` 自然收窄，多时封顶滚动。
 */
object MediaCardSlotChooserDialog {
    fun create(
        context: Context,
        choices: List<MediaCardSlotChoice>,
        onSelected: (MediaCardSlot) -> Unit
    ): AlertDialog {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(18f), context.dp(12f), context.dp(18f), 0)
        }
        val summary = context.text(
            MediaCardSlotPicker.summaryLine(choices),
            TextStyles.BodySmall,
            TextTone.SECONDARY
        ).apply {
            setPadding(context.dp(4f), 0, context.dp(4f), context.dp(10f))
        }
        root.addView(
            summary,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        var dialogRef: AlertDialog? = null
        choices.forEach { choice ->
            list.addView(
                buildRow(context, choice) {
                    dialogRef?.dismiss()
                    onSelected(choice.slot)
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = context.dp(2f)
                }
            )
        }
        // 用应用自己的 dp 空间算窗口高度：车机 2560x1440@1280dpi 经界面缩放后约 720dp，
        // 直接读 configuration.screenHeightDp 会得到 180（未归一），弹窗会矮到只露两行。
        val metrics = context.resources.displayMetrics
        val windowHeightDp =
            if (metrics.density > 0f) metrics.heightPixels / metrics.density else 0f
        root.addView(
            context.cappedScroll(MediaCardSlotPicker.listHeightDp(windowHeightDp), list),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("卡片来源")
            .setView(root)
            .setNegativeButton("取消", null)
            .create()
        dialogRef = dialog
        return dialog
    }

    private fun buildRow(
        context: Context,
        choice: MediaCardSlotChoice,
        onClick: () -> Unit
    ): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(56f)
            setPadding(context.dp(10f), context.dp(8f), context.dp(10f), context.dp(8f))
            isSelected = choice.selected
            background = if (choice.selected) context.roundedRipple(context.colorOf(R.color.tool_container), 14f)
                else context.roundedRipple(Color.TRANSPARENT, 14f)
            isClickable = choice.selectable
            isFocusable = choice.selectable
            alpha = if (choice.selectable) 1f else 0.45f
            if (choice.selectable) {
                attachPressFeedback(0.985f)
                setOnClickListener { onClick() }
                contentDescription = "${choice.slot.label}，${choice.badge}"
            } else {
                contentDescription = "${choice.slot.label}，${choice.badge}，不可选"
            }
        }
        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        textColumn.addView(context.text(choice.slot.label, TextStyles.TitleMedium, TextTone.PRIMARY).apply {
            maxLines = 1
            ellipsize = TruncateAt.END
        })
        if (choice.slot.label != choice.slot.packageName) {
            textColumn.addView(context.text(choice.slot.packageName, TextStyles.BodySmall, TextTone.SECONDARY).apply {
                maxLines = 1
                ellipsize = TruncateAt.MIDDLE
            })
        }
        row.addView(
            textColumn,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(10f)
            }
        )
        val tone = when {
            choice.selected -> BadgeTone.ACTIVE
            choice.occupied -> BadgeTone.NEUTRAL
            else -> BadgeTone.SUCCESS
        }
        row.addView(
            context.statusBadge(choice.badge, tone),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return row
    }
}
