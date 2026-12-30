package dev.deepal.toolbox.ui.home

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.deepal.toolbox.ui.Glyph
import dev.deepal.toolbox.ui.MediaTab
import dev.deepal.toolbox.ui.OverviewState
import dev.deepal.toolbox.ui.face
import dev.deepal.toolbox.ui.groupDescription
import dev.deepal.toolbox.ui.switchLabel
import dev.deepal.toolbox.ui.switchShortLabel
import dev.deepal.toolbox.ui.switchTinyLabel
import dev.deepal.toolbox.ui.tap

/**
 * 方案 C · Google Editorial M3E Bento：
 * - 顶排：30dp PrimaryContainer 品牌卡（内嵌 Clover4Leaf 四叶草异形）+ 全圆实心深蓝大数字胶囊
 * - 中排：左右 50/50（左应用适配双段大卡，右媒体增强 2×2 全圆胶囊形变磁贴）
 * - 底排：左右 50/50（左修改/安装 Segmented 双联卡，右后台与开机通栏卡 + liveContainer 双胶囊）
 */
internal fun buildEditorialBentoHome(kit: HomeUiKit, state: OverviewState, actions: HomeActions): View {
    val p = kit.palette
    val gap = kit.dp(12f)
    val root = kit.col()

    // ---------- Top Row: Brand Card (Clover4Leaf) + Hero Number Pill ----------
    val topRow = (if (kit.columns) kit.row(Gravity.TOP) else kit.col()).apply {
        val brandCard = kit.row().apply {
            kit.markReveal(this)
            background = kit.context.face(p.primaryContainer, kit.r(30f))
            setPadding(kit.dp(16f), kit.dp(14f), kit.dp(20f), kit.dp(14f))
            minimumHeight = kit.dp(82f)
            val cloverSize = kit.dp(58f)
            val clover = FrameLayout(kit.context).apply {
                background = ExpressiveScallopDrawable.clover4Leaf(p.cloverBg)
                val logoSize = kit.dp(26f)
                addView(
                    kit.officialLogo(26f, 26f, p.onPrimary),
                    FrameLayout.LayoutParams(logoSize, logoSize, Gravity.CENTER)
                )
            }
            addView(clover, LinearLayout.LayoutParams(cloverSize, cloverSize))
            val copy = kit.col().apply {
                addView(kit.singleText("深蓝 L06 工具箱", if (kit.narrow) 19f else 22.5f, p.onPrimaryContainer, bold = true).apply {
                    letterSpacing = -0.02f
                })
                addView(
                    kit.singleText("${state.backend} · ${state.detection}", 13f, p.onPrimaryContainer, bold = false).apply {
                        alpha = 0.82f
                    },
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(4f) }
                )
            }
            addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = kit.dp(14f)
                marginEnd = kit.dp(8f)
            })
            addView(kit.chevron(p.onPrimaryContainer, 16f, 0.72f))
            contentDescription = "深蓝 L06 工具箱，${state.backend}，${state.detection}，查看关于"
            tap(kit.r(30f)) { actions.openAbout() }
        }

        val heroPill = kit.row(Gravity.CENTER_VERTICAL).apply {
            kit.markReveal(this)
            background = kit.context.face(p.primary, 999f)
            setPadding(kit.dp(24f), kit.dp(8f), kit.dp(18f), kit.dp(8f))
            minimumHeight = kit.dp(74f)
            val stats = kit.col(Gravity.START or Gravity.CENTER_VERTICAL).apply {
                addView(
                    kit.singleText(state.activeFeatures?.toString() ?: "?", 34f, p.onPrimary, bold = true, minSp = 26f).apply {
                        letterSpacing = -0.03f
                    },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
                )
                addView(
                    kit.singleText("项功能运行中", 12f, p.primaryFixedDim, bold = true, minSp = 11f),
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = kit.dp(3f) }
                )
            }
            addView(stats, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            })
            addView(
                kit.iconBox(
                    glyph = Glyph.ARROW_RIGHT,
                    bgColor = p.primaryContainer,
                    fgColor = p.onPrimaryContainer,
                    boxDp = 42f,
                    iconDp = 20f,
                    cornerDp = 21f,
                    circle = true
                ),
                LinearLayout.LayoutParams(kit.dp(42f), kit.dp(42f)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                }
            )
            val countDesc = state.activeFeatures?.let { "$it 项功能运行中" } ?: "部分状态未知"
            contentDescription = "$countDesc，${state.groupDescription()}，查看关于"
            tap(999f) { actions.openAbout() }
        }

        if (kit.columns) {
            addView(brandCard, LinearLayout.LayoutParams(0, MATCH_PARENT, 568f))
            addView(heroPill, LinearLayout.LayoutParams(0, MATCH_PARENT, 252f).apply { marginStart = gap })
        } else {
            addView(brandCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(heroPill, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        }
    }

    // ---------- Middle Row: Adapt Pair (Left 50%) + Media 2x2 (Right 50%) ----------
    val midRow = (if (kit.columns) kit.row(Gravity.TOP) else kit.col()).apply {
        val adaptCol = kit.col().apply {
            val adaptSummary = state.appActiveCount?.let { "$it / 2 开启" } ?: "部分状态未知"
            addView(
                kit.groupHeader("应用适配", adaptSummary) { actions.openTool("auto-scale", null) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            )
            val pair = kit.col().apply {
                kit.markReveal(this)
                val outerR = kit.r(28f)
                val innerR = kit.r(8f)
                val items = listOf(
                    Triple("auto-scale", "应用自动缩放", state.autoText to (state.auto to Glyph.SCALE)),
                    Triple("force-landscape", "强制锁定横屏", state.landscapeText to (state.landscape to Glyph.WIDE))
                )
                items.forEachIndexed { idx, (id, title, meta) ->
                    val (sub, pairState) = meta
                    val (enabled, glyph) = pairState
                    val on = enabled == true
                    val topR = if (idx == 0) outerR else innerR
                    val botR = if (idx == 0) innerR else outerR
                    val bg = if (on) p.secondaryContainer else p.surfaceLowest
                    val fg = if (on) p.onSecondaryContainer else p.onSurface
                    val card = kit.row().apply {
                        background = kit.context.face(bg, topR, topR, botR, botR)
                        setPadding(kit.dp(17f), kit.dp(12f), kit.dp(17f), kit.dp(12f))
                        minimumHeight = kit.dp(82f)
                        addView(
                            kit.iconBox(
                                glyph = glyph,
                                bgColor = if (on) p.primary else p.surfaceContainer,
                                fgColor = if (on) p.onPrimary else p.onSurfaceVariant,
                                boxDp = 46f,
                                iconDp = 21f,
                                cornerDp = 16f,
                                circle = on
                            )
                        )
                        val copy = kit.col().apply {
                            addView(kit.singleText(title, 16f, fg, bold = true))
                            addView(kit.singleText(sub, 12.5f, fg).apply { alpha = 0.78f },
                                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                                    topMargin = kit.dp(3f)
                                })
                        }
                        addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                            marginStart = kit.dp(13f)
                            marginEnd = kit.dp(8f)
                        })
                        addView(
                            kit.statusPill(
                                label = enabled.switchShortLabel(),
                                bgColor = if (on) p.primary else p.surfaceContainer,
                                fgColor = if (on) p.onPrimary else p.onSurfaceVariant,
                                heightDp = 28f,
                                padHDp = 12f,
                                textSp = 12f
                            )
                        )
                        contentDescription = "$title，$sub，${enabled.switchLabel()}"
                        tap(topR, topR, botR, botR) { actions.openTool(id, null) }
                    }
                    addView(
                        card,
                        LinearLayout.LayoutParams(
                            MATCH_PARENT,
                            if (kit.columns) 0 else WRAP_CONTENT,
                            if (kit.columns) 1f else 0f
                        ).apply {
                            if (idx > 0) topMargin = kit.dp(4f)
                        }
                    )
                }
            }
            addView(
                pair,
                LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else WRAP_CONTENT, if (kit.columns) 1f else 0f).apply {
                    topMargin = kit.dp(8f)
                }
            )
        }

        val mediaCol = kit.col().apply {
            addView(
                kit.groupHeader("媒体增强", state.mediaSummary) { actions.openTool("hud-lyrics", null) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            )
            val mGap = kit.dp(8f)
            val grid = kit.col().apply {
                kit.markReveal(this)
                val perRow = if (kit.narrow) 1 else 2
                MediaTab.entries.chunked(perRow).forEachIndexed { rIdx, rowTabs ->
                    val strip = kit.row(Gravity.TOP)
                    rowTabs.forEachIndexed { cIdx, tab ->
                        val active = state.media[tab.ordinal] == true
                        val radius = if (active) 999f else kit.r(22f)
                        val bg = if (active) p.tertiaryContainer else p.surfaceLowest
                        val fg = if (active) p.onTertiaryContainer else p.onSurface
                        val tile = kit.row().apply {
                            background = kit.context.face(bg, radius)
                            setPadding(kit.dp(14f), kit.dp(12f), kit.dp(14f), kit.dp(12f))
                            minimumHeight = kit.dp(76f)
                            addView(
                                kit.iconBox(
                                    glyph = kit.mediaIcons[tab.ordinal],
                                    bgColor = if (active) p.tertiary else p.surfaceContainer,
                                    fgColor = if (active) p.onTertiary else p.onSurfaceVariant,
                                    boxDp = 42f,
                                    iconDp = 19f,
                                    cornerDp = 14f,
                                    circle = active
                                )
                            )
                            val copy = kit.col().apply {
                                addView(kit.singleText(tab.label, 14.5f, fg, bold = true))
                                addView(kit.singleText(state.mediaTileStatus(tab), 12f, fg, bold = true).apply {
                                    alpha = if (active) 0.9f else 0.72f
                                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                                    topMargin = kit.dp(2f)
                                })
                            }
                            addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                                marginStart = kit.dp(11f)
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
                    topMargin = kit.dp(8f)
                }
            )
        }

        if (kit.columns) {
            addView(adaptCol, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(mediaCol, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = gap })
        } else {
            addView(adaptCol, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(mediaCol, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        }
    }

    // ---------- Bottom Row: Segmented APK Pair (Left 50%) + Boot Bar (Right 50%) ----------
    val botRow = (if (kit.columns) kit.row(Gravity.TOP) else kit.col()).apply {
        val apkPair = (if (kit.narrow) kit.col() else kit.row(Gravity.TOP)).apply {
            kit.markReveal(this)
            val outerR = kit.r(28f)
            val innerR = kit.r(8f)
            val apkGap = kit.dp(4f)
            fun apkCard(title: String, sub: String, glyph: Glyph, left: Boolean, id: String) = kit.row().apply {
                val tl: Float
                val tr: Float
                val br: Float
                val bl: Float
                if (kit.narrow) {
                    tl = if (left) outerR else innerR
                    tr = if (left) outerR else innerR
                    br = if (left) innerR else outerR
                    bl = if (left) innerR else outerR
                } else {
                    tl = if (left) outerR else innerR
                    bl = if (left) outerR else innerR
                    tr = if (left) innerR else outerR
                    br = if (left) innerR else outerR
                }
                background = kit.context.face(p.surfaceLowest, tl, tr, br, bl)
                setPadding(kit.dp(15f), kit.dp(12f), kit.dp(14f), kit.dp(12f))
                minimumHeight = kit.dp(74f)
                addView(kit.iconBox(glyph, p.surfaceContainer, p.onSurfaceVariant, 44f, 19f, 14f, circle = false))
                val copy = kit.col().apply {
                    addView(kit.singleText(title, 15f, p.onSurface, bold = true))
                    addView(kit.singleText(sub, 12f, p.onSurface).apply { alpha = 0.76f },
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(3f) })
                }
                addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = kit.dp(11f) })
                contentDescription = "$title，$sub"
                tap(tl, tr, br, bl) { actions.openTool(id, null) }
            }
            val editCard = apkCard("修改 APK", "分屏 · 应用内 DPI", Glyph.EDIT, true, "split-apk")
            val installCard = apkCard("安装 APK", "本机或其他设备", Glyph.INSTALL, false, "adb-install")
            if (kit.narrow) {
                addView(editCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(installCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = apkGap })
            } else {
                addView(editCard, LinearLayout.LayoutParams(0, if (kit.columns) MATCH_PARENT else WRAP_CONTENT, 1f))
                addView(installCard, LinearLayout.LayoutParams(0, if (kit.columns) MATCH_PARENT else WRAP_CONTENT, 1f).apply {
                    marginStart = apkGap
                })
            }
        }

        val bootBar = kit.row().apply {
            kit.markReveal(this)
            background = kit.context.face(p.surfaceLowest, kit.r(28f))
            setPadding(kit.dp(16f), kit.dp(12f), kit.dp(16f), kit.dp(12f))
            minimumHeight = kit.dp(76f)
            val bgOn = state.background == true
            val bootOn = state.boot == true
            addView(
                kit.iconBox(
                    glyph = Glyph.BOOT,
                    bgColor = if (bgOn) p.liveContainer else p.surfaceContainer,
                    fgColor = if (bgOn) p.onLiveContainer else p.onSurfaceVariant,
                    boxDp = 44f,
                    iconDp = 19f,
                    cornerDp = 14f,
                    circle = bgOn
                )
            )
            val copy = kit.col().apply {
                addView(kit.singleText("后台与开机", 15f, p.onSurface, bold = true))
                addView(kit.singleText(state.backgroundText, 12f, p.onSurface).apply { alpha = 0.76f },
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(3f) })
            }
            addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = kit.dp(11f)
                marginEnd = kit.dp(8f)
            })
            val chips = kit.row().apply {
                addView(
                    kit.statusPill(
                        label = "后台 ${state.background.switchTinyLabel()}",
                        bgColor = if (bgOn) p.liveContainer else p.surfaceContainer,
                        fgColor = if (bgOn) p.onLiveContainer else p.onSurfaceVariant,
                        heightDp = 34f,
                        padHDp = 11f,
                        textSp = 12f
                    )
                )
                addView(
                    kit.statusPill(
                        label = "恢复 ${state.boot.switchTinyLabel()}",
                        bgColor = if (bootOn) p.liveContainer else p.surfaceContainer,
                        fgColor = if (bootOn) p.onLiveContainer else p.onSurfaceVariant,
                        heightDp = 34f,
                        padHDp = 11f,
                        textSp = 12f
                    ),
                    LinearLayout.LayoutParams(WRAP_CONTENT, kit.dp(34f)).apply { marginStart = kit.dp(6f) }
                )
            }
            addView(chips)
            contentDescription = "后台与开机，${state.backgroundText}，保持后台${state.background.switchLabel()}，开机恢复${state.boot.switchLabel()}"
            tap(kit.r(28f)) { actions.openTool("background-boot", null) }
        }

        if (kit.columns) {
            addView(apkPair, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(bootBar, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = gap })
        } else {
            addView(apkPair, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(bootBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        }
    }

    if (kit.columns) {
        root.addView(topRow, LinearLayout.LayoutParams(MATCH_PARENT, 0, 92f))
        root.addView(midRow, LinearLayout.LayoutParams(MATCH_PARENT, 0, 248f).apply { topMargin = gap })
        root.addView(botRow, LinearLayout.LayoutParams(MATCH_PARENT, 0, 104f).apply { topMargin = gap })
    } else {
        root.addView(topRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(midRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        root.addView(botRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
    }
    return root
}
