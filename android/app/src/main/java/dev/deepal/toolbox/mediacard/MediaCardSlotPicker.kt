package dev.deepal.toolbox.mediacard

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

    /**
     * 弹窗列表高度上限（dp）：先按"窗口高度减标题/摘要/按钮"取余量，再夹在 160–420dp。
     *
     * 车机窗口在应用自己的 dp 空间里约 720dp（2560x1440 @1280dpi 会被界面缩放归一到 ~320dpi），
     * 直接套用 `AppPickerDialog.computeListHeightDp(windowHeightDp)` 会拿到 120dp 下限、只能露出两行。
     * 这里保证：既要够高（26 个来源能一屏多看几行），又绝不超出窗口。
     */
    fun listHeightDp(windowHeightDp: Float): Float {
        if (windowHeightDp <= 0f) return 160f
        val room = windowHeightDp - 88f
        val preferred = (windowHeightDp - 96f).coerceIn(160f, 420f)
        return preferred.coerceIn(72f, room.coerceAtLeast(72f))
    }

    fun summaryLine(choices: List<MediaCardSlotChoice>): String {
        val available = choices.count { !it.occupied }
        val occupied = choices.size - available
        if (choices.isEmpty()) return "没有可用的卡片来源。"
        return "可用 $available 个，已占用 $occupied 个。已占用的来源被车机真实应用使用，不能覆盖。"
    }
}
