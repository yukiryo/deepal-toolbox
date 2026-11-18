package dev.deepal.toolbox.tools

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.deepal.toolbox.autoscale.AutoScaleController
import dev.deepal.toolbox.autoscale.AutoScaleRule
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.shizuku.ShizukuGateway
import dev.deepal.toolbox.ui.ActionRow
import dev.deepal.toolbox.ui.SettingSwitch
import dev.deepal.toolbox.ui.ToolScaffold
import dev.deepal.toolbox.ui.logAction
import dev.deepal.toolbox.ui.logResult

private val marks = listOf(25, 50, 100, 150, 200)

@Composable
fun AutoScaleTool() {
    val context = LocalContext.current
    var state by remember { mutableStateOf(AutoScaleController.state(context)) }
    var selected by remember { mutableStateOf<AutoScaleRule?>(null) }
    var displayPercent by remember { mutableStateOf(100f) }
    var dragging by remember { mutableStateOf(false) }
    var lastMark by remember { mutableStateOf<Int?>(null) }
    var message by remember { mutableStateOf("") }
    val apps = remember { AutoScaleController.launchableApps(context) }
    var appPicker by remember { mutableStateOf(false) }

    fun refresh() {
        state = AutoScaleController.state(context)
    }

    fun haptic(mark: Int) {
        runCatching {
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            val effect = if (Build.VERSION.SDK_INT >= 34) {
                VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
            } else {
                @Suppress("DEPRECATION")
                VibrationEffect.createOneShot(12L, VibrationEffect.DEFAULT_AMPLITUDE)
            }
            vibrator.vibrate(effect)
        }.onFailure { ToolboxDiagnostics.event("autoscale", "haptic", DiagnosticResult.FAILURE, "轻触反馈不可用") }
    }

    fun save(percent: Int) {
        val rule = selected ?: return
        val result = AutoScaleController.setRule(context, rule.packageName, rule.label, percent)
        logResult("autoscale", "save", "保存比例", result)
        message = result.fold({ "已保存 ${rule.label}：$percent%" }, { it.message ?: "保存失败" })
        refresh()
    }

    ToolScaffold(
        title = "应用自动缩放",
        description = "25%–200%；经过常用比例时短暂停顿并轻触，继续拖动可越过。松手只保存当时显示值，不再吸附。",
        status = state.status + if (message.isBlank()) "" else "；$message"
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { appPicker = true }, modifier = Modifier.weight(1f)) { Text("添加应用") }
            OutlinedButton(onClick = {
                logAction("autoscale", "permission", "申请 Shizuku 授权")
                val result = ShizukuGateway.requestPermission(context)
                logResult("autoscale", "permission", "申请 Shizuku 授权", result)
                refresh()
            }, modifier = Modifier.weight(1f)) { Text("检查授权") }
        }
        DropdownMenu(expanded = appPicker, onDismissRequest = { appPicker = false }) {
            apps.take(80).forEach { app ->
                DropdownMenuItem(
                    text = { Text(app.label) },
                    onClick = {
                        appPicker = false
                        val result = AutoScaleController.setRule(context, app.packageName, app.label, 100)
                        logResult("autoscale", "add_app", "添加应用", result)
                        refresh()
                        selected = AutoScaleController.state(context).rules.lastOrNull()
                        selected?.let { displayPercent = it.percent.toFloat() }
                    }
                )
            }
        }
        SettingSwitch("启用自动缩放", state.enabled) { value ->
            val result = AutoScaleController.setEnabled(context, value)
            logResult("autoscale", "toggle", if (value) "启用自动缩放" else "停用自动缩放", result)
            refresh()
        }
        state.rules.forEach { rule ->
            Card(
                modifier = Modifier.fillMaxWidth().clickable {
                    selected = rule
                    displayPercent = rule.percent.toFloat()
                    logAction("autoscale", "select_app", "选中应用：${rule.label}")
                }
            ) {
                Row(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(rule.label, style = MaterialTheme.typography.titleMedium)
                        Text("${rule.percent}%", style = MaterialTheme.typography.bodyMedium)
                    }
                    OutlinedButton(onClick = {
                        val result = AutoScaleController.removeRule(context, rule.packageName)
                        logResult("autoscale", "remove_app", "移除应用", result)
                        refresh()
                        if (selected?.packageName == rule.packageName) selected = null
                    }) { Text("移除") }
                }
            }
        }
        val activeRule = selected ?: state.rules.firstOrNull()
        if (activeRule != null) {
            Text("正在调节：${activeRule.label}", style = MaterialTheme.typography.titleMedium)
            ScaleTrack(
                percent = displayPercent,
                enabled = !dragging,
                onDragStart = { dragging = true; lastMark = null },
                onDrag = { value ->
                    displayPercent = value
                    val mark = marks.firstOrNull { kotlin.math.abs(value - it) <= 2f }
                    if (mark != null && mark != lastMark) {
                        lastMark = mark
                        haptic(mark)
                        ToolboxDiagnostics.event("autoscale", "tick", DiagnosticResult.SUCCESS, "经过常用比例 $mark%")
                    }
                },
                onDragEnd = {
                    dragging = false
                    val saved = displayPercent.toInt().coerceIn(25, 200)
                    displayPercent = saved.toFloat()
                    save(saved)
                },
                onMark = { mark ->
                    displayPercent = mark.toFloat()
                    haptic(mark)
                    save(mark)
                },
                onSlider = { value -> displayPercent = value },
                onSliderEnd = { save(displayPercent.toInt().coerceIn(25, 200)) }
            )
        }
        ActionRow(
            primaryLabel = "停用并恢复",
            onPrimary = {
                val result = AutoScaleController.restore(context)
                logResult("autoscale", "restore", "停用并恢复", result)
                refresh()
            },
            secondaryLabel = "记录目标切换",
            onSecondary = {
                val result = AutoScaleController.noteTransientTaskLoss(context)
                logResult("autoscale", "transition", "记录目标应用切换", result)
                refresh()
            }
        )
    }
}

@Composable
private fun ScaleTrack(
    percent: Float,
    enabled: Boolean,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onMark: (Int) -> Unit,
    onSlider: (Float) -> Unit,
    onSliderEnd: () -> Unit
) {
    val color = MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .drawBehind {
                val trackY = size.height * 0.52f
                drawLine(color.copy(alpha = 0.3f), Offset(24.dp.toPx(), trackY), Offset(size.width - 24.dp.toPx(), trackY), 6.dp.toPx())
                marks.forEach { mark ->
                    val x = 24.dp.toPx() + (size.width - 48.dp.toPx()) * (mark - 25f) / 175f
                    drawCircle(color, 5.dp.toPx(), Offset(x, trackY))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { onDragStart() },
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragEnd
                ) { change, _ ->
                    change.consume()
                    val x = change.position.x.coerceIn(24.dp.toPx(), size.width - 24.dp.toPx())
                    val ratio = (x - 24.dp.toPx()) / (size.width - 48.dp.toPx())
                    onDrag(25f + ratio * 175f)
                }
            }
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            marks.forEach { mark ->
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clickable(enabled = enabled) { onMark(mark) },
                    contentAlignment = Alignment.Center
                ) {
                    Text("$mark", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
    Slider(
        value = percent,
        onValueChange = onSlider,
        onValueChangeFinished = onSliderEnd,
        valueRange = 25f..200f,
        modifier = Modifier.fillMaxWidth()
    )
    Text("${percent.toInt()}%", style = MaterialTheme.typography.titleMedium)
}
