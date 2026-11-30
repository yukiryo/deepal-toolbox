package dev.deepal.toolbox.mediacard

import dev.deepal.toolbox.ui.AppPickerDialog

/**
 * 卡片来源弹窗里的一行：`可用` 可选，`已占用`（车机真实应用在用）置灰不可点，
 * `当前已选` 标出用户已经存下的来源。
 */
data class MediaCardSlotChoice(
    val slot: MediaCardSlot,
    val occupied: Boolean,
    val selected: Boolean
) {
    val badge: String
        get() = when {
            selected -> "当前已选"
            occupied -> "已占用"
            else -> "可用"
        }

    val selectable: Boolean
        get() = !occupied
}

/**
 * 「卡片来源」弹窗的纯逻辑：可用在前、已占用在后，同类按原文稳定排序，
 * 高度上限复用应用选择弹窗的 dp 算法，不在这里做 px/dp 混算。
 */
object MediaCardSlotPicker {
    fun choices(
        slots: List<MediaCardSlot>,
        occupiedPackages: Set<String>,
        selectedPackage: String
    ): List<MediaCardSlotChoice> {
        val selected = selectedPackage.trim()
        return slots
            .map { slot ->
                MediaCardSlotChoice(
                    slot = slot,
                    occupied = slot.packageName in occupiedPackages,
                    selected = slot.packageName == selected
                )
            }
            .sortedWith(
                compareBy(
                    { it.occupied },
                    { it.slot.label },
                    { it.slot.packageName }
                )
            )
    }

    /** 弹窗列表高度上限（dp）：竖屏、横屏与车机高 DPI 下都不会超出屏幕，也不会只剩一条。 */
    fun listHeightDp(windowHeightDp: Float): Float = AppPickerDialog.computeListHeightDp(windowHeightDp)

    fun summaryLine(choices: List<MediaCardSlotChoice>): String {
        val available = choices.count { !it.occupied }
        val occupied = choices.size - available
        if (choices.isEmpty()) return "没有可用的卡片来源。"
        return "可用 $available 个，已占用 $occupied 个。已占用的来源被车机真实应用使用，不能覆盖。"
    }
}
