package dev.deepal.toolbox.ui.home

import android.graphics.Color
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
 * 方案 D（默认）· Android 16 灵动磁贴盘：
 * - 零外框套壳、零渐变、零阴影
 * - 左列：深蓝雕塑主卡（官方 Cookie9Sided 曲奇大字计数 + 4 组态胶囊）+ 全圆胶囊「执行方式」
 * - 中列：Edge-Hugging Segmented 分段卡组（应用 4 项）
 * - 右列：Android 16 2×2 态形变媒体磁贴 + HCT Tertiary 紫丁香「后台与开机」大卡
 */
internal fun buildTileDeckHome(kit: HomeUiKit, state: OverviewState, actions: HomeActions): View {
    val p = kit.palette
    val gap = kit.dp(12f)
    val root = if (kit.columns) kit.row(Gravity.TOP) else kit.col()

    // ---------- Col 1: Hero + Execution Pill ----------
    val col1 = kit.col().apply {
        val hero = kit.col().apply {
            kit.markReveal(this)
            background = kit.context.face(p.primary, kit.r(32f))
            setPadding(kit.dp(18f), kit.dp(18f), kit.dp(18f), kit.dp(16f))
            clipToOutline = true

            // Top brand row
            val top = kit.row().apply {
                val brand = kit.row().apply {
                    addView(kit.officialLogo(22f, 22f, p.onPrimary))
                    addView(
                        kit.singleText("深蓝 L06", 15.5f, p.onPrimary, bold = true),
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                            marginStart = kit.dp(8f)
                        }
                    )
                }
                addView(brand, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(kit.chevron(p.onPrimary, 16f, 0.72f))
            }
            addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            // Center Cookie9Sided badge + group summary
            val cookieStage = kit.col(Gravity.CENTER_HORIZONTAL).apply {
                val cookieSize = kit.dp(if (kit.columns) 134f else 124f)
                val cookieBox = FrameLayout(kit.context).apply {
                    background = ExpressiveScallopDrawable.cookie9Sided(p.cookieBg)
                    val valueCol = kit.col(Gravity.CENTER).apply {
                        val numText = state.activeFeatures?.toString() ?: "?"
                        addView(
                            kit.singleText(numText, 52f, p.cookieFg, bold = true, minSp = 36f).apply {
                                letterSpacing = -0.04f
                                gravity = Gravity.CENTER_HORIZONTAL
                                textAlignment = View.TEXT_ALIGNMENT_CENTER
                            },
                            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                                gravity = Gravity.CENTER_HORIZONTAL
                            }
                        )
                        addView(
                            kit.singleText("项运行中", 12f, p.cookieFg, bold = true, minSp = 11f).apply {
                                alpha = 0.88f
                                gravity = Gravity.CENTER_HORIZONTAL
                                textAlignment = View.TEXT_ALIGNMENT_CENTER
                            },
                            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                                gravity = Gravity.CENTER_HORIZONTAL
                                topMargin = kit.dp(2f)
                            }
                        )
                    }
                    addView(valueCol, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
                }
                addView(cookieBox, LinearLayout.LayoutParams(cookieSize, cookieSize))
                val groupText = state.count?.let { "$it / 4 个功能组已启用" } ?: "部分状态未知"
                addView(
                    kit.singleText(groupText, 12.5f, p.primaryFixedDim, bold = true),
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        topMargin = kit.dp(10f)
                    }
                )
            }
            addView(
                cookieStage,
                if (kit.columns) LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                    gravity = Gravity.CENTER
                    topMargin = kit.dp(6f)
                    bottomMargin = kit.dp(6f)
                } else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = kit.dp(14f)
                    bottomMargin = kit.dp(14f)
                }
            )
            cookieStage.gravity = Gravity.CENTER

            // Bottom 4 group indicator pills
            val dots = kit.row().apply {
                val labels = listOf("缩放", "横屏", "媒体", "后台")
                labels.forEachIndexed { idx, lbl ->
                    val on = state.groups.getOrNull(idx) == true
                    val chip = kit.statusPill(
                        label = lbl,
                        bgColor = if (on) p.primaryContainer else p.primaryTone,
                        fgColor = if (on) p.onPrimaryContainer else p.primaryFixedDim,
                        heightDp = 30f,
                        padHDp = 4f,
                        textSp = 11.5f
                    )
                    addView(chip, LinearLayout.LayoutParams(0, kit.dp(30f), 1f).apply {
                        if (idx > 0) marginStart = kit.dp(6f)
                    })
                }
            }
            addView(dots, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val countDesc = state.activeFeatures?.let { "$it 项运行中" } ?: "部分状态未知"
            contentDescription = "深蓝 L06 工具箱，$countDesc，${state.groupDescription()}，查看关于"
            tap(kit.r(32f)) { actions.openAbout() }
        }

        val execPill = kit.row().apply {
            kit.markReveal(this)
            background = kit.context.face(p.secondaryContainer, 999f)
            setPadding(kit.dp(12f), kit.dp(8f), kit.dp(16f), kit.dp(8f))
            minimumHeight = kit.dp(60f).coerceAtLeast((48f * kit.density).toInt())
            addView(kit.iconBox(Glyph.TUNE, p.primary, p.onPrimary, 40f, 19f, 20f, circle = true))
            val copy = kit.col().apply {
                addView(kit.singleText(state.backend, 14f, p.onSecondaryContainer, bold = true))
                addView(kit.singleText(state.detection, 11.5f, p.onSecondaryContainer).apply {
                    alpha = 0.8f
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = kit.dp(2f)
                })
            }
            addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                marginStart = kit.dp(11f)
                marginEnd = kit.dp(6f)
            })
            addView(kit.chevron(p.onSecondaryContainer, 16f, 0.7f))
            contentDescription = "执行方式，${state.backend}，${state.detection}，查看关于"
            tap(999f) { actions.openAbout() }
        }

        if (kit.columns) {
            addView(hero, LinearLayout.LayoutParams(MATCH_PARENT, 0, 392f))
            addView(execPill, LinearLayout.LayoutParams(MATCH_PARENT, 0, 64f).apply { topMargin = gap })
        } else {
            addView(hero, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(execPill, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        }
    }

    // ---------- Col 2: Segmented App Group ----------
    val col2 = kit.col().apply {
        addView(
            kit.groupHeader("应用", state.appSummary) { actions.openTool("split-apk", null) },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        )
        val stack = kit.col().apply {
            kit.markReveal(this)
            data class AppEntry(
                val id: String,
                val title: String,
                val sub: String,
                val glyph: Glyph,
                val on: Boolean,
                val stateLabel: String?,
                val a11yState: String?
            )
            val entries = listOf(
                AppEntry("auto-scale", "应用自动缩放", state.autoText, Glyph.SCALE, state.auto == true, state.auto.switchShortLabel(), state.auto.switchLabel()),
                AppEntry("force-landscape", "强制锁定横屏", state.landscapeText, Glyph.WIDE, state.landscape == true, state.landscape.switchShortLabel(), state.landscape.switchLabel()),
                AppEntry("split-apk", "修改 APK", "分屏兼容 · 应用内 DPI", Glyph.EDIT, false, null, null),
                AppEntry("adb-install", "安装 APK", "本机或其他设备", Glyph.INSTALL, false, null, null)
            )
            val outerR = kit.r(28f)
            val innerR = kit.r(8f)
            entries.forEachIndexed { idx, entry ->
                val topR = if (idx == 0) outerR else innerR
                val botR = if (idx == entries.lastIndex) outerR else innerR
                val bg = if (entry.on) p.primaryContainer else p.surfaceLowest
                val fg = if (entry.on) p.onPrimaryContainer else p.onSurface
                val item = kit.row().apply {
                    background = kit.context.face(bg, topR, topR, botR, botR)
                    setPadding(kit.dp(15f), kit.dp(10f), kit.dp(15f), kit.dp(10f))
                    minimumHeight = kit.dp(72f)
                    addView(
                        kit.iconBox(
                            glyph = entry.glyph,
                            bgColor = if (entry.on) p.primary else p.surfaceContainer,
                            fgColor = if (entry.on) p.onPrimary else p.onSurfaceVariant,
                            boxDp = 44f,
                            iconDp = 20f,
                            cornerDp = 14f,
                            circle = entry.on
                        )
                    )
                    val copy = kit.col().apply {
                        addView(kit.singleText(entry.title, 15.5f, fg, bold = true))
                        addView(kit.singleText(entry.sub, 12f, fg).apply {
                            alpha = 0.78f
                        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = kit.dp(3f)
                        })
                    }
                    addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                        marginStart = kit.dp(12f)
                        marginEnd = kit.dp(8f)
                    })
                    if (entry.stateLabel != null) {
                        addView(kit.singleText(entry.stateLabel, 12f, fg, bold = true).apply {
                            alpha = if (entry.on) 1f else 0.74f
                        })
                    } else {
                        addView(kit.chevron(fg, 16f, 0.65f))
                    }
                    contentDescription = listOfNotNull(entry.title, entry.sub, entry.a11yState).joinToString("，")
                    tap(topR, topR, botR, botR) { actions.openTool(entry.id, null) }
                }
                addView(
                    item,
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
            stack,
            LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else WRAP_CONTENT, if (kit.columns) 1f else 0f).apply {
                topMargin = kit.dp(8f)
            }
        )
    }

    // ---------- Col 3: Morphing 2x2 Media Tiles + Tertiary Boot Card ----------
    val col3 = kit.col().apply {
        addView(
            kit.groupHeader("媒体增强", state.mediaSummary) { actions.openTool("hud-lyrics", null) },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        )
        val body = kit.col().apply {
            val tileGap = kit.dp(10f)
            val mediaGrid = kit.col().apply {
                kit.markReveal(this)
                val perRow = if (kit.narrow) 1 else 2
                MediaTab.entries.chunked(perRow).forEachIndexed { rowIdx, rowTabs ->
                    val strip = kit.row(Gravity.TOP)
                    rowTabs.forEachIndexed { colIdx, tab ->
                        val active = state.media[tab.ordinal] == true
                        val radius = kit.r(if (active) 40f else 22f)
                        val bg = if (active) p.primaryContainer else p.surfaceLowest
                        val fg = if (active) p.onPrimaryContainer else p.onSurface
                        val tile = kit.col().apply {
                            background = kit.context.face(bg, radius)
                            setPadding(kit.dp(15f), kit.dp(14f), kit.dp(15f), kit.dp(13f))
                            minimumHeight = kit.dp(118f)
                            val topRow = kit.row().apply {
                                addView(
                                    kit.iconBox(
                                        glyph = kit.mediaIcons[tab.ordinal],
                                        bgColor = if (active) p.primary else p.surfaceContainer,
                                        fgColor = if (active) p.onPrimary else p.onSurfaceVariant,
                                        boxDp = 42f,
                                        iconDp = 20f,
                                        cornerDp = 14f,
                                        circle = active
                                    )
                                )
                                addView(View(kit.context), LinearLayout.LayoutParams(0, 1, 1f))
                                val dotSize = kit.dp(9f)
                                addView(View(kit.context).apply {
                                    background = kit.context.face(
                                        if (active) p.tileDotOn else p.outlineVariant,
                                        999f
                                    )
                                }, LinearLayout.LayoutParams(dotSize, dotSize))
                            }
                            addView(topRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                            addView(
                                View(kit.context),
                                LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else kit.dp(12f), if (kit.columns) 1f else 0f)
                            )
                            val labels = kit.col().apply {
                                addView(kit.singleText(tab.label, 15.5f, fg, bold = true))
                                addView(kit.singleText(state.mediaTileStatus(tab), 12f, fg, bold = true).apply {
                                    alpha = if (active) 0.92f else 0.72f
                                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                                    topMargin = kit.dp(3f)
                                })
                            }
                            addView(labels, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                            contentDescription = "${tab.label}，${state.mediaText(tab)}"
                            tap(radius) { actions.openTool("hud-lyrics", tab) }
                        }
                        strip.addView(
                            tile,
                            LinearLayout.LayoutParams(0, if (kit.columns) MATCH_PARENT else WRAP_CONTENT, 1f).apply {
                                if (colIdx > 0) marginStart = tileGap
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
                            if (rowIdx > 0) topMargin = tileGap
                        }
                    )
                }
            }

            val bootCard = kit.col().apply {
                kit.markReveal(this)
                background = kit.context.face(p.tertiaryContainer, kit.r(28f))
                setPadding(kit.dp(15f), kit.dp(14f), kit.dp(15f), kit.dp(13f))
                val head = kit.row().apply {
                    val left = kit.row().apply {
                        addView(kit.glyphView(Glyph.BOOT, p.onTertiaryContainer, 18f))
                        addView(kit.singleText("后台与开机", 15f, p.onTertiaryContainer, bold = true),
                            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                                marginStart = kit.dp(8f)
                            })
                    }
                    addView(left, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(kit.singleText(state.backgroundText, 12f, p.onTertiaryContainer, bold = true).apply {
                        alpha = 0.82f
                    })
                    addView(kit.chevron(p.onTertiaryContainer, 15f, 0.72f),
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                            marginStart = kit.dp(2f)
                        })
                }
                addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(
                    View(kit.context),
                    LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else kit.dp(12f), if (kit.columns) 1f else 0f)
                )
                val pills = kit.row().apply {
                    val pairs = listOf("保持后台" to state.background, "开机恢复" to state.boot)
                    pairs.forEachIndexed { idx, (title, enabled) ->
                        val on = enabled == true
                        val pillBg = if (on) p.tertiaryActive else p.surfaceLowest
                        val pillFg = if (on) p.onTertiaryActive else p.onSurfaceVariant
                        val pill = kit.row().apply {
                            background = kit.context.face(pillBg, 999f)
                            setPadding(kit.dp(13f), 0, kit.dp(13f), 0)
                            minimumHeight = kit.dp(44f)
                            addView(kit.singleText(title, 12.5f, pillFg, bold = true),
                                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                            addView(kit.singleText(enabled.switchTinyLabel(), 12.5f, pillFg, bold = true),
                                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                                    marginStart = kit.dp(4f)
                                })
                        }
                        addView(pill, LinearLayout.LayoutParams(0, kit.dp(44f), 1f).apply {
                            if (idx > 0) marginStart = kit.dp(8f)
                        })
                    }
                }
                addView(pills, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                contentDescription = "后台与开机，${state.backgroundText}，保持后台${state.background.switchLabel()}，开机恢复${state.boot.switchLabel()}"
                tap(kit.r(28f)) { actions.openTool("background-boot", null) }
            }

            if (kit.columns) {
                addView(mediaGrid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 294f))
                addView(bootCard, LinearLayout.LayoutParams(MATCH_PARENT, 0, 130f).apply { topMargin = gap })
            } else {
                addView(mediaGrid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(bootCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
            }
        }
        addView(
            body,
            LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else WRAP_CONTENT, if (kit.columns) 1f else 0f).apply {
                topMargin = kit.dp(8f)
            }
        )
    }

    if (kit.columns) {
        root.addView(col1, LinearLayout.LayoutParams(0, MATCH_PARENT, 238f))
        root.addView(col2, LinearLayout.LayoutParams(0, MATCH_PARENT, 274f).apply { marginStart = gap })
        root.addView(col3, LinearLayout.LayoutParams(0, MATCH_PARENT, 296f).apply { marginStart = gap })
    } else {
        root.addView(col1, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(col2, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        root.addView(col3, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
    }
    return root
}
