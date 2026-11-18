package dev.deepal.toolbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Card
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.prefs.ToolboxPreferences
import dev.deepal.toolbox.tools.AutoScaleTool
import dev.deepal.toolbox.tools.BackgroundBootTool
import dev.deepal.toolbox.tools.ForceLandscapeTool
import dev.deepal.toolbox.tools.HudLyricsTool
import dev.deepal.toolbox.tools.InstallApkTool
import dev.deepal.toolbox.tools.ModifyApkTool
import dev.deepal.toolbox.ui.DeepalTheme
import dev.deepal.toolbox.ui.ToolId
import dev.deepal.toolbox.ui.toolIds
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ToolboxDiagnostics.initialize(applicationContext)
        ToolboxDiagnostics.event("app", "activity", DiagnosticResult.SUCCESS, "主界面创建")
        setContent { DeepalTheme { ToolboxApp() } }
    }
}

private enum class Screen { HOME, ABOUT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolboxApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var screen by remember { mutableStateOf(Screen.HOME) }
    var tool by remember { mutableStateOf<ToolId?>(null) }
    var scaleMenu by remember { mutableStateOf(false) }
    var scalePercent by remember { mutableStateOf(ToolboxPreferences.display(context).getInt("scalePercent", 0)) }
    val configuration = LocalConfiguration.current
    val wide = configuration.screenWidthDp >= 900
    val densityScale = (if (scalePercent == 0) autoScale(configuration.screenWidthDp, configuration.screenHeightDp) else scalePercent) / 100f

    val saveDiagnostics = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (uri == null) {
            ToolboxDiagnostics.event("diagnostics", "save", DiagnosticResult.FAILURE, "用户取消保存诊断日志")
            Toast.makeText(context, "已取消保存", Toast.LENGTH_SHORT).show()
        } else {
            val saved = ToolboxDiagnostics.writeTo(context, uri)
            saved.fold(
                onSuccess = { Toast.makeText(context, "诊断日志已保存", Toast.LENGTH_SHORT).show() },
                onFailure = { error ->
                    ToolboxDiagnostics.eventChain("diagnostics", "save", "写入诊断日志失败", error)
                    Toast.makeText(context, "保存失败：${error.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            )
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            Column(modifier = Modifier.fillMaxHeight().width(280.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("深蓝工具箱", style = MaterialTheme.typography.titleLarge)
                NavigationDrawerItem(
                    label = { Text("工具箱") },
                    selected = screen == Screen.HOME && tool == null,
                    onClick = { screen = Screen.HOME; tool = null; scope.launch { drawerState.close() } }
                )
                toolIds.forEach { item ->
                    NavigationDrawerItem(
                        label = { Text(item.label) },
                        selected = screen == Screen.HOME && tool == item,
                        onClick = { screen = Screen.HOME; tool = item; scope.launch { drawerState.close() } }
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                NavigationDrawerItem(
                    label = { Text("关于") },
                    selected = screen == Screen.ABOUT,
                    onClick = { screen = Screen.ABOUT; scope.launch { drawerState.close() } }
                )
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(tool?.label ?: if (screen == Screen.ABOUT) "关于" else "深蓝工具箱") },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Icon(Icons.Filled.Menu, contentDescription = "打开导航菜单")
                        }
                    },
                    actions = {
                        Box {
                            TextButton(onClick = { scaleMenu = true }) { Text("界面大小") }
                            DropdownMenu(expanded = scaleMenu, onDismissRequest = { scaleMenu = false }) {
                                listOf(0, 100, 125, 150, 175, 200).forEach { value ->
                                    DropdownMenuItem(
                                        text = { Text(if (value == 0) "自动" else "$value%") },
                                        onClick = {
                                            scaleMenu = false
                                            scalePercent = value
                                            ToolboxPreferences.display(context).edit().putInt("scalePercent", value).apply()
                                            ToolboxDiagnostics.event("display", "scale", DiagnosticResult.SUCCESS, "界面大小=$value")
                                        }
                                    )
                                }
                            }
                        }
                    }
                )
            }
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxSize()) {
                    if (wide) {
                        Text("宽屏布局：侧栏可固定或收起；当前密度基准 ${(densityScale * 100).toInt()}%", modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
                    }
                    when {
                        screen == Screen.ABOUT -> AboutPage(
                            onExport = {
                                scope.launch {
                                    val exported = ToolboxDiagnostics.export(context)
                                    exported.fold(
                                        onSuccess = { file ->
                                            val share = runCatching { ToolboxDiagnostics.shareIntent(context, file) }
                                            if (share.isSuccess) {
                                                context.startActivity(Intent.createChooser(share.getOrThrow(), "导出诊断日志"))
                                            } else {
                                                copyDiagnosticsToClipboard(context, file)
                                            }
                                        },
                                        onFailure = { error ->
                                            ToolboxDiagnostics.eventChain("diagnostics", "export", "生成诊断日志失败", error)
                                            Toast.makeText(context, "导出失败：${error.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                                        }
                                    )
                                }
                            },
                            onSave = { saveDiagnostics.launch(ToolboxDiagnostics.createDocumentIntent()) }
                        )
                        tool == null -> HomePage(onOpen = { item -> tool = item })
                        tool == ToolId.MODIFY_APK -> ModifyApkTool()
                        tool == ToolId.AUTO_SCALE -> AutoScaleTool()
                        tool == ToolId.FORCE_LANDSCAPE -> ForceLandscapeTool()
                        tool == ToolId.HUD_LYRICS -> HudLyricsTool()
                        tool == ToolId.INSTALL_APK -> InstallApkTool()
                        tool == ToolId.BACKGROUND_BOOT -> BackgroundBootTool()
                    }
                }
            }
        }
    }
}

@Composable
private fun HomePage(onOpen: (ToolId) -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("简单，专注一个功能并做到极致。", style = MaterialTheme.typography.titleMedium) }
        items(toolIds) { item ->
            Card(modifier = Modifier.fillMaxWidth().clickable { onOpen(item) }) {
                Row(modifier = Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(item.icon, contentDescription = null)
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.label, style = MaterialTheme.typography.titleMedium)
                        Text(item.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutPage(onExport: () -> Unit, onSave: () -> Unit) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("深蓝工具箱", style = MaterialTheme.typography.headlineMedium)
        Text("Kotlin 原生 Android 版 · ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        Text("作者：雪凌Yukiryo")
        Text("仅供个人使用，未经作者许可请勿二次分发、转载或发布修改版。")
        TextButton(onClick = {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yukiryo")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { error -> ToolboxDiagnostics.eventChain("about", "link", "打开作者主页失败", error) }
        }) { Text("打开作者 GitHub 主页") }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            androidx.compose.material3.Button(onClick = onExport, modifier = Modifier.weight(1f)) { Text("分享诊断日志") }
            androidx.compose.material3.OutlinedButton(onClick = onSave, modifier = Modifier.weight(1f)) { Text("保存诊断日志") }
        }
        Text("诊断日志包含版本、环境与可读事件；保存失败会明确提示，并可用剪贴板作为分享回退。")
    }
}

private fun autoScale(widthDp: Int, heightDp: Int): Int {
    val shortSide = minOf(widthDp, heightDp)
    return when {
        shortSide >= 600 -> 150
        shortSide >= 480 -> 125
        else -> 100
    }
}

private fun copyDiagnosticsToClipboard(context: Context, file: java.io.File) {
    runCatching {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = file.readText(Charsets.UTF_8).take(65536)
        manager.setPrimaryClip(ClipData.newPlainText("深蓝工具箱诊断日志", if (text.length == 65536) "$text\n[日志已截断]" else text))
        ToolboxDiagnostics.event("diagnostics", "copy", DiagnosticResult.SUCCESS, "分享不可用时已复制到剪贴板")
        Toast.makeText(context, "分享不可用，诊断日志已复制到剪贴板", Toast.LENGTH_LONG).show()
    }.onFailure { error ->
        ToolboxDiagnostics.eventChain("diagnostics", "copy", "复制诊断日志失败", error)
        Toast.makeText(context, "复制失败：${error.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
    }
}
