package dev.deepal.toolbox.adb

import dev.deepal.toolbox.ui.DisplayScalePolicy
import java.net.Inet6Address

enum class DeviceRole { L06_CAR, PHONE_OR_OTHER }

object DeviceRolePolicy {
    fun detect(hasTinnoveLauncher: Boolean, densityDpi: Int, isUiModeCar: Boolean): DeviceRole =
        if (hasTinnoveLauncher || densityDpi >= DisplayScalePolicy.HIGH_DPI_THRESHOLD || isUiModeCar) {
            DeviceRole.L06_CAR
        } else DeviceRole.PHONE_OR_OTHER
}

enum class QuickInstallSource { ONBOARDING, HOME_CARD, INSTALL_PAGE, COMPANION_INSTALL }

object SelfApkPolicy {
    fun validate(sourceDir: String?, fileExists: Boolean, fileSizeBytes: Long, splitSourceDirs: Array<String>?): Result<Long> {
        val problem = when {
            sourceDir.isNullOrBlank() -> "无法找到工具箱安装包，请重新安装完整版后重试。"
            !splitSourceDirs.isNullOrEmpty() -> "当前工具箱使用拆分安装包，请安装完整 APK 后重试。"
            !fileExists || fileSizeBytes <= 0L -> "工具箱安装包不可读取，请重新安装完整版后重试。"
            else -> null
        }
        return if (problem == null) Result.success(fileSizeBytes) else Result.failure(IllegalStateException(problem))
    }
}

sealed interface QuickCarCandidateDecision {
    object NoneFound : QuickCarCandidateDecision
    data class AutoSelectSingle(val endpoint: AdbEndpoint) : QuickCarCandidateDecision
    data class ChooseFromMultiple(val endpoints: List<AdbEndpoint>) : QuickCarCandidateDecision
}

object QuickCarTargetPolicy {
    fun decide(endpoints: List<AdbEndpoint>, networks: List<AdbLanNetwork>): QuickCarCandidateDecision {
        val candidates = AdbNetworkPolicy.mergeDiscoveredEndpoints(endpoints.filter {
            it.kind == AdbServiceKind.LEGACY && !LocalAdbPolicy.isOwnHostAddress(it.host, networks)
        }).sortedBy { priority(it) }
        return when (candidates.size) {
            0 -> QuickCarCandidateDecision.NoneFound
            1 -> QuickCarCandidateDecision.AutoSelectSingle(candidates.single())
            else -> QuickCarCandidateDecision.ChooseFromMultiple(candidates)
        }
    }

    fun targetHintLabel(endpoint: AdbEndpoint): String = when (priority(endpoint)) {
        0 -> "IPv6 · 推荐"
        1 -> "IPv6 · 局域网"
        2 -> "IPv6 · 本地链路"
        else -> "IPv4"
    }

    private fun priority(endpoint: AdbEndpoint): Int {
        val address = AdbIpLiteralParser.parseNumeric(endpoint.host) as? Inet6Address ?: return 3
        return when {
            address.isLinkLocalAddress -> 2
            AdbIpv6DiscoveryPolicy.isUniqueLocalIpv6(address) -> 1
            else -> 0
        }
    }
}

object QuickCarInstallDiagnostics {
    private val stages = setOf("device_role", "self_apk", "start", "preflight", "scan", "select_target",
        "await_auth", "connect", "install", "password_prompt", "success", "cancel", "failure")
    private val details = setOf("scan_progress", "scan_complete", "single", "multiple", "selected", "missing_network",
        "no_device", "self_apk_unavailable", "manual_required", "manual_rejected", "connected", "resolved", "complete",
        "reused_session", "standard_relaunch")
    private val errors = setOf("IllegalStateException", "IllegalArgumentException", "SecurityException", "IOException",
        "SocketException", "SocketTimeoutException", "TimeoutException", "InterruptedException", "CancellationException",
        "AdbVerificationRequiredException", "AdbVerificationRejectedException", "LocalAdbPackageRejectedException")
    private val failureCodeRegex = Regex("^INSTALL_[A-Z0-9_]+$")

    fun formatDetail(
        stage: String,
        source: QuickInstallSource? = null,
        role: DeviceRole? = null,
        detailCode: String = "",
        count: Int? = null,
        elapsedMs: Long? = null,
        errorType: String = "",
        failureCode: String = ""
    ): String = buildList {
        // 拒绝整个未知值，不能把路径或凭据去掉标点后拼成可泄露的 token。
        add("stage=${stage.takeIf { it in stages } ?: "unknown"}")
        source?.let { add("source=${it.name}") }
        role?.let { add("role=${it.name}") }
        if (detailCode in details) add("detail=$detailCode")
        count?.let { add("count=${it.coerceAtLeast(0)}") }
        elapsedMs?.let { add("elapsed_ms=${it.coerceAtLeast(0)}") }
        if (errorType.isNotEmpty()) add("error_type=${errorType.takeIf { it in errors } ?: "Other"}")
        if (failureCode.isNotEmpty()) add("failure_code=${failureCode.takeIf { failureCodeRegex.matches(it) } ?: "Other"}")
    }.joinToString(" ")
}
