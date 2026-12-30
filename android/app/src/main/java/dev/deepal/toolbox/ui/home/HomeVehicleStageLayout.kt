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
import dev.deepal.toolbox.ui.switchTinyLabel
import dev.deepal.toolbox.ui.tap

/**
 * 方案 B · 深蓝 L06 雕塑展台：
 * - 左列：36dp 实心深蓝展台卡（纯平 M3E 拱形剪影 + 同源官方 L06 车头矢量 + 3 联动标签 + 运行数胶囊）+ 下方双实色底座卡
 * - 右列：应用 2×2 宽磁贴（开=全圆胶囊）+ 媒体增强横向 4 竖卡（开=56dp 大胶囊）
 */
internal fun buildVehicleStageHome(kit: HomeUiKit, state: OverviewState, actions: HomeActions): View {
    val p = kit.palette
    val gap = kit.dp(14f)
    val rowGap = kit.dp(12f)
    val root = if (kit.columns) kit.row(Gravity.TOP) else kit.col()

    // ---------- Left Column: Vehicle Stage + Dock Pair ----------
    val leftCol = kit.col().apply {
        val stageCard = kit.col().apply {
            kit.markReveal(this)
            background = kit.layeredSurface(p.primary, 36f, ExpressiveArchDrawable(p.primaryTone))
            setPadding(kit.dp(20f), kit.dp(18f), kit.dp(20f), kit.dp(16f))
            clipToOutline = true

            // Top row: Brand + count pill
            val top = kit.row(Gravity.TOP).apply {
                val brandCol = kit.col().apply {
                    val titleRow = kit.row().apply {
                        addView(kit.officialLogo(24f, 24f, p.onPrimary))
                        addView(
                            kit.singleText("深蓝 L06", 20f, p.onPrimary, bold = true).apply {
                                letterSpacing = -0.02f
                            },
                            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                                marginStart = kit.dp(9f)
                            }
                        )
                    }
                    addView(titleRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                    addView(
                        kit.singleText("${state.backend} · ${state.detection}", 12f, p.primaryFixedDim, bold = true),
                        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                            topMargin = kit.dp(4f)
                        }
                    )
                }
                addView(brandCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    marginEnd = kit.dp(8f)
                })
                val countLabel = when (val n = state.activeFeatures) {
                    null -> "状态未知"
                    0 -> "空闲"
                    else -> "$n 项运行"
                }
                addView(
                    kit.statusPill(countLabel, p.primaryContainer, p.onPrimaryContainer, 30f, 12f, 12f)
                )
            }
            addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            // Center: Official L06 Front Car Vector
            val carBox = kit.row(Gravity.CENTER).apply {
                val car = kit.l06CarView()
                val carW = kit.dp(if (kit.columns) 248f else 220f)
                val carH = kit.dp(if (kit.columns) 146f else 130f)
                addView(car, LinearLayout.LayoutParams(carW, carH))
            }
            addView(
                carBox,
                if (kit.columns) LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                    topMargin = kit.dp(4f)
                    bottomMargin = kit.dp(4f)
                } else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = kit.dp(12f)
                    bottomMargin = kit.dp(12f)
                }
            )

            // Bottom 3 linked tags
            val stagePills = kit.row(Gravity.CENTER).apply {
                val linked = listOf(
                    "HUD 歌词" to (state.media[MediaTab.HUD.ordinal] == true),
                    "灵动岛" to (state.media[MediaTab.ISLAND.ordinal] == true),
                    "氛围灯" to (state.media[MediaTab.AMBIENT.ordinal] == true)
                )
                linked.forEachIndexed { idx, (label, on) ->
                    val chip = kit.statusPill(
                        label = label,
                        bgColor = if (on) p.primaryContainer else p.primary,
                        fgColor = if (on) p.onPrimaryContainer else p.primaryFixedDim,
                        heightDp = 26f,
                        padHDp = 11f,
                        textSp = 11.5f
                    )
                    addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, kit.dp(26f)).apply {
                        if (idx > 0) marginStart = kit.dp(7f)
                    })
                }
            }
            addView(stagePills, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

            val countDesc = state.activeFeatures?.let { "$it 项运行" } ?: "部分状态未知"
            contentDescription = "深蓝 L06 工具箱，$countDesc，${state.backend}，${state.detection}，${state.groupDescription()}，查看关于"
            tap(kit.r(36f)) { actions.openAbout() }
        }

        // Bottom Dock Pair (Boot + Backend)
        val dockPair = (if (kit.narrow) kit.col() else kit.row(Gravity.TOP)).apply {
            val dockGap = kit.dp(10f)
            val bootDock = kit.col().apply {
                kit.markReveal(this)
                background = kit.context.face(p.tertiaryContainer, kit.r(28f))
                setPadding(kit.dp(15f), kit.dp(13f), kit.dp(15f), kit.dp(13f))
                minimumHeight = kit.dp(88f)
                val head = kit.row().apply {
                    addView(
                        kit.singleText("后台与开机", 12f, p.onTertiaryContainer, bold = true).apply { alpha = 0.82f },
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    )
                    addView(kit.glyphView(Glyph.BOOT, p.onTertiaryContainer, 15f))
                }
                addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(
                    View(kit.context),
                    LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else kit.dp(10f), if (kit.columns) 1f else 0f)
                )
                addView(kit.singleText(state.backgroundText, 15.5f, p.onTertiaryContainer, bold = true))
                addView(
                    kit.singleText(
                        "后台 ${state.background.switchTinyLabel()} · 开机 ${state.boot.switchTinyLabel()}",
                        11.5f,
                        p.onTertiaryContainer
                    ).apply { alpha = 0.8f },
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(2f) }
                )
                contentDescription = "后台与开机，${state.backgroundText}，保持后台${state.background.switchLabel()}，开机恢复${state.boot.switchLabel()}"
                tap(kit.r(28f)) { actions.openTool("background-boot", null) }
            }

            val execDock = kit.col().apply {
                kit.markReveal(this)
                background = kit.context.face(p.secondaryContainer, kit.r(28f))
                setPadding(kit.dp(15f), kit.dp(13f), kit.dp(15f), kit.dp(13f))
                minimumHeight = kit.dp(88f)
                val head = kit.row().apply {
                    addView(
                        kit.singleText("执行方式", 12f, p.onSecondaryContainer, bold = true).apply { alpha = 0.82f },
                        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
                    )
                    addView(kit.glyphView(Glyph.TUNE, p.onSecondaryContainer, 15f))
                }
                addView(head, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(
                    View(kit.context),
                    LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else kit.dp(10f), if (kit.columns) 1f else 0f)
                )
                addView(kit.singleText(state.backend, 15.5f, p.onSecondaryContainer, bold = true))
                addView(
                    kit.singleText(state.backendShortStatus, 11.5f, p.onSecondaryContainer).apply { alpha = 0.8f },
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = kit.dp(2f) }
                )
                contentDescription = "执行方式，${state.backend}，${state.detection}，查看关于"
                tap(kit.r(28f)) { actions.openAbout() }
            }

            if (kit.narrow) {
                addView(bootDock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(execDock, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dockGap })
            } else {
                addView(bootDock, LinearLayout.LayoutParams(0, if (kit.columns) MATCH_PARENT else WRAP_CONTENT, 1f))
                addView(execDock, LinearLayout.LayoutParams(0, if (kit.columns) MATCH_PARENT else WRAP_CONTENT, 1f).apply {
                    marginStart = dockGap
                })
            }
        }

        if (kit.columns) {
            addView(stageCard, LinearLayout.LayoutParams(MATCH_PARENT, 0, 356f))
            addView(dockPair, LinearLayout.LayoutParams(MATCH_PARENT, 0, 100f).apply { topMargin = rowGap })
        } else {
            addView(stageCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(dockPair, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = rowGap })
        }
    }

    // ---------- Right Column: App 2x2 Morphing Pills + Media 4 Vertical Capsules ----------
    val rightCol = kit.col().apply {
        val tileGap = kit.dp(10f)

        // Apps Section
        val appSec = kit.col().apply {
            addView(
                kit.groupHeader("应用", state.appSummary) { actions.openTool("split-apk", null) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            )
            data class AppTile(val id: String, val title: String, val sub: String, val glyph: Glyph, val on: Boolean, val a11y: String?)
            val tiles = listOf(
                AppTile("auto-scale", "应用自动缩放", state.autoText, Glyph.SCALE, state.auto == true, state.auto.switchLabel()),
                AppTile("force-landscape", "强制锁定横屏", state.landscapeText, Glyph.WIDE, state.landscape == true, state.landscape.switchLabel()),
                AppTile("split-apk", "修改 APK", "分屏兼容 · 应用内 DPI", Glyph.EDIT, false, null),
                AppTile("adb-install", "安装 APK", "本机或其他设备", Glyph.INSTALL, false, null)
            )
            val appGrid = kit.col().apply {
                kit.markReveal(this)
                val perRow = if (kit.narrow) 1 else 2
                tiles.chunked(perRow).forEachIndexed { rIdx, pair ->
                    val strip = kit.row(Gravity.TOP)
                    pair.forEachIndexed { cIdx, item ->
                        val radius = if (item.on) 999f else kit.r(22f)
                        val bg = if (item.on) p.primaryContainer else p.surfaceLowest
                        val fg = if (item.on) p.onPrimaryContainer else p.onSurface
                        val card = kit.row().apply {
                            background = kit.context.face(bg, radius)
                            setPadding(kit.dp(15f), kit.dp(12f), kit.dp(15f), kit.dp(12f))
                            minimumHeight = kit.dp(78f)
                            addView(
                                kit.iconBox(
                                    glyph = item.glyph,
                                    bgColor = if (item.on) p.primary else p.surfaceContainer,
                                    fgColor = if (item.on) p.onPrimary else p.onSurfaceVariant,
                                    boxDp = 42f,
                                    iconDp = 19f,
                                    cornerDp = 14f,
                                    circle = item.on
                                )
                            )
                            val copy = kit.col().apply {
                                addView(kit.singleText(item.title, 15f, fg, bold = true))
                                addView(kit.singleText(item.sub, 12f, fg).apply { alpha = 0.78f },
                                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                                        topMargin = kit.dp(3f)
                                    })
                            }
                            addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                                marginStart = kit.dp(12f)
                            })
                            contentDescription = listOfNotNull(item.title, item.sub, item.a11y).joinToString("，")
                            tap(radius) { actions.openTool(item.id, null) }
                        }
                        strip.addView(
                            card,
                            LinearLayout.LayoutParams(0, if (kit.columns) MATCH_PARENT else WRAP_CONTENT, 1f).apply {
                                if (cIdx > 0) marginStart = tileGap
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
                            if (rIdx > 0) topMargin = tileGap
                        }
                    )
                }
            }
            addView(
                appGrid,
                LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else WRAP_CONTENT, if (kit.columns) 1f else 0f).apply {
                    topMargin = kit.dp(8f)
                }
            )
        }

        // Media Section: 4 vertical tiles in wide mode (2x2 in stacked mode)
        val mediaSec = kit.col().apply {
            addView(
                kit.groupHeader("媒体增强", state.mediaSummary) { actions.openTool("hud-lyrics", null) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            )
            val perRow = if (kit.columns) 4 else 2
            val mediaWrap = kit.col().apply {
                kit.markReveal(this)
                MediaTab.entries.chunked(perRow).forEachIndexed { rIdx, rowTabs ->
                    val strip = kit.row(Gravity.TOP)
                    rowTabs.forEachIndexed { cIdx, tab ->
                        val active = state.media[tab.ordinal] == true
                        val radius = kit.r(if (active) 56f else 24f)
                        val bg = if (active) p.tertiaryContainer else p.surfaceLowest
                        val fg = if (active) p.onTertiaryContainer else p.onSurface
                        val card = kit.col(Gravity.CENTER_HORIZONTAL).apply {
                            background = kit.context.face(bg, radius)
                            setPadding(kit.dp(10f), kit.dp(22f), kit.dp(10f), kit.dp(20f))
                            minimumHeight = kit.dp(136f)
                            addView(
                                kit.iconBox(
                                    glyph = kit.mediaIcons[tab.ordinal],
                                    bgColor = if (active) p.tertiary else p.surfaceContainer,
                                    fgColor = if (active) p.onTertiary else p.onSurfaceVariant,
                                    boxDp = 48f,
                                    iconDp = 21f,
                                    cornerDp = 16f,
                                    circle = active
                                )
                            )
                            addView(
                                View(kit.context),
                                LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else kit.dp(14f), if (kit.columns) 1f else 0f)
                            )
                            addView(
                                kit.singleText(tab.label, 14.5f, fg, bold = true).apply {
                                    gravity = Gravity.CENTER
                                    textAlignment = View.TEXT_ALIGNMENT_CENTER
                                },
                                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                                    gravity = Gravity.CENTER_HORIZONTAL
                                }
                            )
                            addView(
                                View(kit.context),
                                LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else kit.dp(8f), if (kit.columns) 0.85f else 0f)
                            )
                            addView(
                                kit.singleText(state.mediaTileStatus(tab), 12f, fg, bold = true).apply {
                                    gravity = Gravity.CENTER
                                    textAlignment = View.TEXT_ALIGNMENT_CENTER
                                    alpha = if (active) 1f else 0.72f
                                },
                                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                                    gravity = Gravity.CENTER_HORIZONTAL
                                }
                            )
                            contentDescription = "${tab.label}，${state.mediaText(tab)}"
                            tap(radius) { actions.openTool("hud-lyrics", tab) }
                        }
                        strip.addView(
                            card,
                            LinearLayout.LayoutParams(0, if (kit.columns) MATCH_PARENT else WRAP_CONTENT, 1f).apply {
                                if (cIdx > 0) marginStart = tileGap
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
                            if (rIdx > 0) topMargin = tileGap
                        }
                    )
                }
            }
            addView(
                mediaWrap,
                LinearLayout.LayoutParams(MATCH_PARENT, if (kit.columns) 0 else WRAP_CONTENT, if (kit.columns) 1f else 0f).apply {
                    topMargin = kit.dp(8f)
                }
            )
        }

        if (kit.columns) {
            addView(appSec, LinearLayout.LayoutParams(MATCH_PARENT, 0, 224f))
            addView(mediaSec, LinearLayout.LayoutParams(MATCH_PARENT, 0, 232f).apply { topMargin = rowGap })
        } else {
            addView(appSec, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(mediaSec, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = rowGap })
        }
    }

    if (kit.columns) {
        root.addView(leftCol, LinearLayout.LayoutParams(0, MATCH_PARENT, 348f))
        root.addView(rightCol, LinearLayout.LayoutParams(0, MATCH_PARENT, 470f).apply { marginStart = gap })
    } else {
        root.addView(leftCol, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(rightCol, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = rowGap })
    }
    return root
}
