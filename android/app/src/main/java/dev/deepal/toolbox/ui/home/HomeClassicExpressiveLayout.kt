package dev.deepal.toolbox.ui.home

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.deepal.toolbox.ui.Glyph
import dev.deepal.toolbox.ui.MediaTab
import dev.deepal.toolbox.ui.OverviewState
import dev.deepal.toolbox.ui.face
import dev.deepal.toolbox.ui.groupDescription
import dev.deepal.toolbox.ui.switchLabel
import dev.deepal.toolbox.ui.switchShortLabel
import dev.deepal.toolbox.ui.tap

/**
 * 方案 A · 经典正统重构：
 * - 保留「左上深蓝主卡（内嵌自动缩放/强制横屏）+ 右上媒体增强（紫丁香内 2×2 胶囊形变）+ 右中后台与开机 + 底栏三联」骨架
 * - 底栏升级为正统 Connected 3-Piece Segmented Row（28dp 外角 / 8dp 内角 / 4dp 缝隙）
 */
internal fun buildClassicExpressiveHome(kit: HomeUiKit, state: OverviewState, actions: HomeActions): View {
    val p = kit.palette
    val gap = kit.dp(12f)
    val root = kit.col()

    // ---------- Top Grid: Left Primary Hero + Right Media/Boot ----------
    val topGrid = (if (kit.columns) kit.row(Gravity.TOP) else kit.col()).apply {
        val heroCard = kit.col().apply {
            kit.markReveal(this)
            val circleOverlay = ExpressiveCornerCircleDrawable(
                fillColor = p.primaryTone,
                diameterPx = kit.dp(186f).toFloat(),
                offsetPx = kit.dp(36f).toFloat()
            )
            background = kit.layeredSurface(p.primary, 32f, circleOverlay)
            setPadding(kit.dp(14f), kit.dp(16f), kit.dp(14f), kit.dp(14f))
            clipToOutline = true

            // Hero Header
            val head = kit.row().apply {
                setPadding(kit.dp(8f), kit.dp(4f), kit.dp(6f), kit.dp(4f))
                val copy = kit.col().apply {
                    addView(kit.singleText("深蓝 L06 工具箱", if (kit.narrow) 20f else 25f, p.onPrimary, bold = true).apply {
                        letterSpacing = -0.02f
                    })
                    val countPart = state.activeFeatures?.let { "$it 项运行" } ?: "部分状态未知"
                    addView(
                        kit.singleText("${state.backend} · ${state.detection} · $countPart", 12.5f, p.primaryFixedDim, bold = true),
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(5f) }
                    )
                }
                addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = kit.dp(8f) })
                addView(kit.officialLogo(if (kit.narrow) 52f else 72f, if (kit.narrow) 38f else 52f, p.onPrimary))
                val countDesc = state.activeFeatures?.let { "$it 项运行" } ?: "部分状态未知"
                contentDescription = "深蓝 L06 工具箱，${state.backend}，${state.detection}，$countDesc，${state.groupDescription()}，查看关于"
                tap(kit.r(20f)) { actions.openAbout() }
            }
            addView(
                head,
                LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else WRAP_CONTENT, if (kit.columns) 120f else 0f)
            )

            // Two nested segmented sub-cards
            val subs = kit.col().apply {
                val outerR = kit.r(22f)
                val innerR = kit.r(6f)
                fun subCard(
                    id: String,
                    title: String,
                    sub: String,
                    enabled: Boolean?,
                    glyph: Glyph,
                    first: Boolean
                ) = kit.row().apply {
                    val on = enabled == true
                    val tl = if (first) outerR else innerR
                    val bl = if (first) innerR else outerR
                    val bg = if (first) p.surfaceLowest else p.primaryContainer
                    val fg = if (first) p.onSurface else p.onPrimaryContainer
                    background = kit.context.face(bg, tl, tl, bl, bl)
                    setPadding(kit.dp(15f), kit.dp(11f), kit.dp(14f), kit.dp(11f))
                    minimumHeight = kit.dp(78f)
                    addView(
                        kit.iconBox(
                            glyph = glyph,
                            bgColor = if (on) p.primary else p.surfaceContainer,
                            fgColor = if (on) p.onPrimary else p.onSurfaceVariant,
                            boxDp = 44f,
                            iconDp = 20f,
                            cornerDp = 14f,
                            circle = on
                        )
                    )
                    val copy = kit.col().apply {
                        addView(kit.singleText(title, 15.5f, fg, bold = true))
                        addView(kit.singleText(sub, 12f, fg).apply { alpha = 0.78f },
                            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(3f) })
                    }
                    addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        marginStart = kit.dp(12f)
                        marginEnd = kit.dp(8f)
                    })
                    val statusText = when (enabled) {
                        true -> "已开启"
                        false -> "关闭"
                        null -> "未知"
                    }
                    addView(kit.singleText(statusText, 12f, fg, bold = true).apply {
                        alpha = if (on) 1f else 0.72f
                    })
                    addView(kit.chevron(fg, 16f, 0.65f), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        marginStart = kit.dp(4f)
                    })
                    contentDescription = "$title，$sub，${enabled.switchLabel()}"
                    tap(tl, tl, bl, bl) { actions.openTool(id, null) }
                }

                addView(
                    subCard("auto-scale", "应用自动缩放", state.autoText, state.auto, Glyph.SCALE, first = true),
                    LinearLayout.LayoutParams(
                        MATCH_PARENT,
                        if (kit.columns) 0 else WRAP_CONTENT,
                        if (kit.columns) 1f else 0f
                    )
                )
                addView(
                    subCard("force-landscape", "强制锁定横屏", state.landscapeText, state.landscape, Glyph.WIDE, first = false),
                    LinearLayout.LayoutParams(
                        MATCH_PARENT,
                        if (kit.columns) 0 else WRAP_CONTENT,
                        if (kit.columns) 1f else 0f
                    ).apply { topMargin = kit.dp(4f) }
                )
            }
            addView(
                subs,
                LinearLayout.LayoutParams(
                    MATCH_PARENT,
                    if (kit.columns) 0 else WRAP_CONTENT,
                    if (kit.columns) 204f else 0f
                ).apply { topMargin = kit.dp(10f) }
            )
        }

        // Right Column: Tertiary Media Card + Secondary Boot Card
        val rightCol = kit.col().apply {
            val mediaCard = kit.col().apply {
                kit.markReveal(this)
                background = kit.context.face(p.tertiaryContainer, kit.r(32f))
                setPadding(kit.dp(15f), kit.dp(14f), kit.dp(15f), kit.dp(14f))

                val head = kit.row().apply {
                    setPadding(kit.dp(3f), 0, kit.dp(3f), 0)
                    val left = kit.row().apply {
                        addView(kit.glyphView(Glyph.MUSIC, p.onTertiaryContainer, 19f))
                        addView(kit.singleText("媒体增强", 15.5f, p.onTertiaryContainer, bold = true),
                            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = kit.dp(8f) })
                    }
                    addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(kit.singleText(state.mediaSummary, 12f, p.onTertiaryContainer, bold = true).apply { alpha = 0.82f })
                    addView(kit.chevron(p.onTertiaryContainer, 15f, 0.72f),
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = kit.dp(2f) })
                    contentDescription = "媒体增强，${state.mediaSummary}"
                    tap(kit.r(16f)) { actions.openTool("hud-lyrics", null) }
                }
                addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

                val mGap = kit.dp(8f)
                val grid = kit.col().apply {
                    val perRow = if (kit.narrow) 1 else 2
                    MediaTab.entries.chunked(perRow).forEachIndexed { rIdx, rowTabs ->
                        val strip = kit.row(Gravity.TOP)
                        rowTabs.forEachIndexed { cIdx, tab ->
                            val active = state.media[tab.ordinal] == true
                            val radius = if (active) 999f else kit.r(18f)
                            val bg = if (active) p.tertiaryActive else p.surfaceLowest
                            val fg = if (active) p.onTertiaryActive else p.onSurface
                            val tile = kit.row().apply {
                                background = kit.context.face(bg, radius)
                                setPadding(kit.dp(13f), kit.dp(10f), kit.dp(13f), kit.dp(10f))
                                minimumHeight = kit.dp(56f)
                                addView(kit.glyphView(kit.mediaIcons[tab.ordinal], fg, 17f))
                                addView(
                                    kit.singleText(tab.label, 14f, fg, bold = true),
                                    LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                                        marginStart = kit.dp(8f)
                                        marginEnd = kit.dp(6f)
                                    }
                                )
                                addView(kit.singleText(state.mediaCompactStatus(tab), 11.5f, fg, bold = true).apply {
                                    alpha = if (active) 0.92f else 0.74f
                                })
                                contentDescription = "${tab.label}，${state.mediaText(tab)}"
                                tap(radius) { actions.openTool("hud-lyrics", tab) }
                            }
                            strip.addView(
                                tile,
                                LinearLayout.LayoutParams(0, if (kit.columns) MATCH_PARENT else WRAP_CONTENT, 1f).apply {
                                    if (cIdx > 0) marginStart = mGap
                                }
                            )
                        }
                        addView(
                            strip,
                            LinearLayout.LayoutParams(
                                MATCH_PARENT,
                                if (kit.columns) 0 else WRAP_CONTENT,
                                if (kit.columns) 1f else 0f
                            ).apply {
                                if (rIdx > 0) topMargin = mGap
                            }
                        )
                    }
                }
                addView(
                    grid,
                    LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else WRAP_CONTENT, if (kit.columns) 1f else 0f).apply {
                        topMargin = kit.dp(10f)
                    }
                )
            }

            val bootCard = kit.col().apply {
                kit.markReveal(this)
                background = kit.context.face(p.secondaryContainer, kit.r(28f))
                setPadding(kit.dp(16f), kit.dp(13f), kit.dp(16f), kit.dp(13f))
                val head = kit.row().apply {
                    val left = kit.row().apply {
                        addView(kit.glyphView(Glyph.BOOT, p.onSecondaryContainer, 18f))
                        addView(kit.singleText("后台与开机", 15f, p.onSecondaryContainer, bold = true),
                            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = kit.dp(8f) })
                    }
                    addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(kit.singleText(state.backgroundText, 12f, p.onSecondaryContainer, bold = true).apply { alpha = 0.82f })
                    addView(kit.chevron(p.onSecondaryContainer, 15f, 0.72f),
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = kit.dp(2f) })
                }
                addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(
                    View(kit.context),
                    LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else kit.dp(10f), if (kit.columns) 1f else 0f)
                )
                val pills = kit.row().apply {
                    val pairs = listOf("保持后台" to state.background, "开机恢复" to state.boot)
                    pairs.forEachIndexed { idx, (title, enabled) ->
                        val on = enabled == true
                        val pillBg = if (on) p.primary else p.surfaceLowest
                        val pillFg = if (on) p.onPrimary else p.onSurfaceVariant
                        val pill = kit.row().apply {
                            background = kit.context.face(pillBg, 999f)
                            setPadding(kit.dp(13f), 0, kit.dp(13f), 0)
                            minimumHeight = kit.dp(42f)
                            addView(kit.singleText(title, 12.5f, pillFg, bold = true),
                                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                            addView(kit.singleText(enabled.switchShortLabel(), 12.5f, pillFg, bold = true),
                                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = kit.dp(4f) })
                        }
                        addView(pill, LinearLayout.LayoutParams(0, kit.dp(42f), 1f).apply {
                            if (idx > 0) marginStart = kit.dp(8f)
                        })
                    }
                }
                addView(pills, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                contentDescription = "后台与开机，${state.backgroundText}，保持后台${state.background.switchLabel()}，开机恢复${state.boot.switchLabel()}"
                tap(kit.r(28f)) { actions.openTool("background-boot", null) }
            }

            if (kit.columns) {
                addView(mediaCard, LinearLayout.LayoutParams(MATCH_PARENT, 0, 232f))
                addView(bootCard, LinearLayout.LayoutParams(MATCH_PARENT, 0, 116f).apply { topMargin = gap })
            } else {
                addView(mediaCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(bootCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
            }
        }

        if (kit.columns) {
            addView(heroCard, LinearLayout.LayoutParams(0, MATCH_PARENT, 1.02f))
            addView(rightCol, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = gap })
        } else {
            addView(heroCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(rightCol, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        }
    }

    // ---------- Bottom Connected 3-Piece Segmented Row ----------
    val bottomRow = (if (kit.columns) kit.row(Gravity.TOP) else kit.col()).apply {
        kit.markReveal(this)
        val outerR = kit.r(28f)
        val innerR = kit.r(8f)
        val segGap = kit.dp(4f)

        data class ActionSpec(
            val title: String,
            val sub: String,
            val glyph: Glyph,
            val highlight: Boolean,
            val onClick: () -> Unit
        )
        val specs = listOf(
            ActionSpec("修改 APK", "分屏兼容 · 应用内 DPI", Glyph.EDIT, false) { actions.openTool("split-apk", null) },
            ActionSpec("安装 APK", "本机或其他设备", Glyph.INSTALL, false) { actions.openTool("adb-install", null) },
            ActionSpec("执行方式", state.backend, Glyph.TUNE, true) { actions.openAbout() }
        )

        specs.forEachIndexed { idx, spec ->
            val tl: Float
            val tr: Float
            val br: Float
            val bl: Float
            if (kit.columns) {
                tl = if (idx == 0) outerR else innerR
                bl = if (idx == 0) outerR else innerR
                tr = if (idx == specs.lastIndex) outerR else innerR
                br = if (idx == specs.lastIndex) outerR else innerR
            } else {
                tl = if (idx == 0) outerR else innerR
                tr = if (idx == 0) outerR else innerR
                bl = if (idx == specs.lastIndex) outerR else innerR
                br = if (idx == specs.lastIndex) outerR else innerR
            }
            val bg = if (spec.highlight) p.primaryContainer else p.surfaceLowest
            val fg = if (spec.highlight) p.onPrimaryContainer else p.onSurface
            val icoBg = if (spec.highlight) p.primary else p.surfaceContainer
            val icoFg = if (spec.highlight) p.onPrimary else p.onSurfaceVariant

            val item = kit.row().apply {
                background = kit.context.face(bg, tl, tr, br, bl)
                setPadding(kit.dp(17f), kit.dp(12f), kit.dp(16f), kit.dp(12f))
                minimumHeight = kit.dp(74f)
                addView(kit.iconBox(spec.glyph, icoBg, icoFg, 44f, 20f, 22f, circle = true))
                val copy = kit.col().apply {
                    addView(kit.singleText(spec.title, 15.5f, fg, bold = true))
                    addView(kit.singleText(spec.sub, 12f, fg).apply { alpha = 0.78f },
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(3f) })
                }
                addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginStart = kit.dp(12f)
                    marginEnd = kit.dp(6f)
                })
                addView(kit.chevron(fg, 16f, 0.65f))
                contentDescription = "${spec.title}，${spec.sub}"
                tap(tl, tr, br, bl, spec.onClick)
            }
            if (kit.columns) {
                addView(item, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                    if (idx > 0) marginStart = segGap
                })
            } else {
                addView(item, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = segGap
                })
            }
        }
    }

    if (kit.columns) {
        root.addView(topGrid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 360f))
        root.addView(bottomRow, LinearLayout.LayoutParams(MATCH_PARENT, 0, 96f).apply { topMargin = gap })
    } else {
        root.addView(topGrid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(bottomRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
    }
    return root
}
