package dev.deepal.toolbox.ui

import dev.deepal.toolbox.adb.LocalAdbPolicy
import dev.deepal.toolbox.adb.QuickCarInstallStage

enum class QuickCarProgressMode { HIDDEN, INDETERMINATE, DETERMINATE }

data class QuickCarInstallUiState(
    val message: String,
    val busy: Boolean = true,
    val progressMode: QuickCarProgressMode = QuickCarProgressMode.INDETERMINATE,
    val percent: Int = 0,
    val retryLabel: String? = null,
    val showNetworkSettings: Boolean = false,
    val allowTargetSelection: Boolean = false,
    val succeeded: Boolean = false
)

/** 只把已知状态转换为界面文案，不直接展示底层异常、路径或调试协议文本。 */
object QuickCarInstallUiPolicy {
    fun resolveQuickBadge(
        stage: QuickCarInstallStage?,
        cancelling: Boolean,
        reusedConnection: Boolean = false
    ): String = when {
        cancelling -> "取消中"
        stage == null -> "准备中"
        stage is QuickCarInstallStage.MultipleCandidates -> "等待选车机"
        stage is QuickCarInstallStage.AwaitingCarAuth -> "等待车机允许"
        stage is QuickCarInstallStage.PasswordRequired -> "需要密码"
        stage is QuickCarInstallStage.Succeeded -> "已完成"
        stage is QuickCarInstallStage.Cancelled -> "已取消"
        !resolve(stage, reusedConnection).busy -> "未完成"
        else -> "进行中"
    }

    fun shouldShowCancellation(
        stage: QuickCarInstallStage?,
        hasActiveTask: Boolean,
        reusedConnection: Boolean = false
    ): Boolean = hasActiveTask && (stage == null || resolve(stage, reusedConnection).busy)

    fun resolve(stage: QuickCarInstallStage, reusedConnection: Boolean = false): QuickCarInstallUiState = when (stage) {
        QuickCarInstallStage.CheckingPrerequisites -> QuickCarInstallUiState(
            if (reusedConnection) "已复用当前车机连接 · 正在校验本机工具箱安装包…"
            else "1 / 4 · 正在检查网络与本机工具箱安装包…"
        )
        is QuickCarInstallStage.Scanning -> {
            val progress = stage.progress
            val percent = progress?.takeIf { it.totalHosts > 0 }?.let {
                (it.scannedHosts.toLong() * 100 / it.totalHosts).coerceIn(0, 100).toInt()
            }
            QuickCarInstallUiState(
                "2 / 4 · 正在搜索车机${percent?.let { "（$it%）" }.orEmpty()} · 已发现 ${stage.candidates.size} 台",
                progressMode = if (percent == null) QuickCarProgressMode.INDETERMINATE else QuickCarProgressMode.DETERMINATE,
                percent = percent ?: 0
            )
        }
        is QuickCarInstallStage.MultipleCandidates -> QuickCarInstallUiState(
            "发现 ${stage.candidates.size} 台支持直连的设备，请点击您的深蓝 L06 车机（推荐选 IPv6）",
            progressMode = QuickCarProgressMode.HIDDEN, allowTargetSelection = true
        )
        is QuickCarInstallStage.Connecting -> QuickCarInstallUiState("3 / 4 · 正在连接所选车机…")
        is QuickCarInstallStage.AwaitingCarAuth -> QuickCarInstallUiState(
            "请在车机屏幕上点击“允许调试”（建议勾选“一律允许”），等待车机确认中（最多 60 秒）…"
        )
        is QuickCarInstallStage.UploadingAndInstalling -> {
            val installing = stage.percent >= 100 || stage.message.contains("安装") || stage.message == "Success"
            val transferring = !installing && stage.message.contains("正在传送") && stage.percent in 0..99
            QuickCarInstallUiState(
                when {
                    reusedConnection && installing -> "正在通过当前连接静默安装并准备自动打开工具箱…"
                    reusedConnection && transferring -> "正在通过当前连接传送工具箱安装包（${stage.percent}%）…"
                    reusedConnection -> "已复用当前车机连接 · 正在准备传送工具箱安装包…"
                    installing -> "4 / 4 · 正在车机上静默安装并准备自动打开工具箱…"
                    transferring -> "4 / 4 · 正在传送工具箱安装包（${stage.percent}%）…"
                    else -> "4 / 4 · 正在准备传送工具箱安装包…"
                },
                progressMode = if (transferring) QuickCarProgressMode.DETERMINATE else QuickCarProgressMode.INDETERMINATE,
                percent = if (transferring) stage.percent else 0
            )
        }
        is QuickCarInstallStage.PasswordRequired -> QuickCarInstallUiState(
            if (stage.rejectedManual) "输入的调试密码未被车机接受，请重新输入"
            else "车机未接受内置默认调试密码，请输入车机调试密码",
            progressMode = QuickCarProgressMode.HIDDEN
        )
        is QuickCarInstallStage.Succeeded -> QuickCarInstallUiState(
            if (reusedConnection) "已成功安装到深蓝 L06 车机并自动打开，当前车机连接保持不断开。"
            else "已成功安装到深蓝 L06 车机并自动打开",
            busy = false,
            progressMode = QuickCarProgressMode.HIDDEN, retryLabel = "再次一键推送", succeeded = true
        )
        is QuickCarInstallStage.MissingNetwork -> QuickCarInstallUiState(
            "请先让手机与车机连接同一 Wi-Fi 或开启手机个人热点", busy = false,
            progressMode = QuickCarProgressMode.HIDDEN, retryLabel = "重试一键安装", showNetworkSettings = true
        )
        is QuickCarInstallStage.NoDeviceFound -> QuickCarInstallUiState(
            "未找到可直连的车机，请依次检查：\n1）确认手机与车机连在同一个 Wi-Fi 或个人热点；\n" +
                "2）路由器未开启 AP / 客户端隔离；\n3）车机屏幕已唤醒（L06 无需提前开无线调试）。\n" +
                "仍未搜到时，可展开下方「手动输入地址」或切换「配对」模式。",
            busy = false, progressMode = QuickCarProgressMode.HIDDEN, retryLabel = "重新搜索并安装"
        )
        is QuickCarInstallStage.Failed -> QuickCarInstallUiState(
            when (stage.errorType) {
                "SocketTimeoutException", "TimeoutException" ->
                    "等待车机响应超时，请确认手机与车机仍在同一网络，并检查车机调试授权后重试。"
                "IOException", "SocketException" -> "与车机的连接中断，请检查网络后重试。"
                "LocalAdbPackageRejectedException" -> LocalAdbPolicy.describePackageFailureForUser(stage.failureCode)
                    ?.let { "车机未接受安装：$it" }
                    ?: "车机未接受安装，请检查已装版本、签名和剩余空间后重试。"
                else -> "安装未完成，请检查网络、完整工具箱安装包和车机状态后重试。"
            }, busy = false, progressMode = QuickCarProgressMode.HIDDEN, retryLabel = "重新一键推送"
        )
        is QuickCarInstallStage.Cancelled -> QuickCarInstallUiState(
            "一键推送已取消。如已开始安装，请先检查车机应用列表，再决定是否重试。",
            busy = false, progressMode = QuickCarProgressMode.HIDDEN, retryLabel = "重新一键推送"
        )
    }
}
