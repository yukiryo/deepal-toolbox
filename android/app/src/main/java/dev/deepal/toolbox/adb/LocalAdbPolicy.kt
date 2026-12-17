package dev.deepal.toolbox.adb

import kotlinx.coroutines.CancellationException
import java.net.Inet4Address
import java.net.Inet6Address

enum class LocalAdbTransportKind(val label: String) {
    NONE("未连接"),
    DIRECT_5555("直连端口"),
    WIRELESS_DEBUG("本机无线调试")
}

data class LocalAdbStatus(
    val ready: Boolean,
    val transport: LocalAdbTransportKind,
    val directPort: Int,
    val matchedChannel: String? = null,
    val wirelessPort: Int? = null,
    val wirelessConfigured: Boolean = false,
    val message: String
)

data class LocalShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String = "",
    val timedOut: Boolean = false,
    val transport: LocalAdbTransportKind = LocalAdbTransportKind.NONE
)

data class LocalAdbCandidate(
    val host: String,
    val port: Int,
    val interfaceIndex: Int = 0,
    val kindLabel: String
)

class LocalAdbUnavailableException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

class LocalAdbPackageRejectedException(
    message: String,
    val failureCode: String = "",
    cause: Throwable? = null
) : IllegalStateException(message, cause)

object LocalAdbPolicy {
    const val DEFAULT_PORT = 5555

    private val validComponentRegex = Regex("^[A-Za-z0-9._]+/[A-Za-z0-9._$]+$")
    private val installCodeRegex = Regex("\\bINSTALL_[A-Z0-9_]+\\b")
    private val installCodeExactRegex = Regex("^INSTALL_[A-Z0-9_]+$")

    fun normalizePort(raw: String): Int? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return DEFAULT_PORT
        val parsed = trimmed.toIntOrNull() ?: return null
        return parsed.takeIf { it in 1..65535 }
    }

    fun buildCandidates(port: Int, networks: List<AdbLanNetwork>): List<LocalAdbCandidate> {
        if (port !in 1..65535) return emptyList()
        val result = ArrayList<LocalAdbCandidate>()
        val seen = HashSet<String>()

        fun addCandidate(candidate: LocalAdbCandidate) {
            val key = "${candidate.host}|${candidate.port}|${candidate.interfaceIndex}"
            if (seen.add(key)) {
                result += candidate
            }
        }

        // 优先本机回环（IPv6 → IPv4），离线或无 Wi-Fi 也可直接连通
        addCandidate(LocalAdbCandidate("::1", port, 0, "ipv6_loopback"))
        addCandidate(LocalAdbCandidate("127.0.0.1", port, 0, "ipv4_loopback"))

        val ipv6WithRank = mutableListOf<Pair<Int, LocalAdbCandidate>>()
        val ipv4Candidates = mutableListOf<LocalAdbCandidate>()

        networks.distinctBy { it.id }.forEach { network ->
            network.addresses.forEach { local ->
                val rawLiteral = local.host.substringBefore('%')
                val parsed = AdbIpLiteralParser.parseNumeric(rawLiteral) ?: return@forEach
                when (parsed) {
                    is Inet6Address -> {
                        if (!AdbIpv6DiscoveryPolicy.isUsableUnicastIpv6(parsed)) return@forEach
                        val formatted = AdbIpLiteralParser.formatIpv6(parsed.address)
                        if (parsed.isLinkLocalAddress) {
                            val zoneId = local.host.substringAfter('%', "").toIntOrNull()
                                ?: network.interfaceIndex
                            if (zoneId > 0) {
                                ipv6WithRank += 2 to LocalAdbCandidate(
                                    host = "$formatted%$zoneId",
                                    port = port,
                                    interfaceIndex = zoneId,
                                    kindLabel = "ipv6_link_local"
                                )
                            }
                        } else if (AdbIpv6DiscoveryPolicy.isUniqueLocalIpv6(parsed)) {
                            ipv6WithRank += 1 to LocalAdbCandidate(
                                host = formatted,
                                port = port,
                                interfaceIndex = network.interfaceIndex,
                                kindLabel = "ipv6_ula"
                            )
                        } else {
                            ipv6WithRank += 0 to LocalAdbCandidate(
                                host = formatted,
                                port = port,
                                interfaceIndex = network.interfaceIndex,
                                kindLabel = "ipv6_global"
                            )
                        }
                    }
                    is Inet4Address -> {
                        if (parsed.isAnyLocalAddress || parsed.isLoopbackAddress ||
                            parsed.isLinkLocalAddress || parsed.isMulticastAddress
                        ) {
                            return@forEach
                        }
                        val hostText = parsed.hostAddress ?: return@forEach
                        ipv4Candidates += LocalAdbCandidate(
                            host = hostText,
                            port = port,
                            interfaceIndex = network.interfaceIndex,
                            kindLabel = "ipv4_interface"
                        )
                    }
                }
            }
        }

        ipv6WithRank.sortedBy { it.first }.forEach { (_, candidate) -> addCandidate(candidate) }
        ipv4Candidates.forEach(::addCandidate)
        return result
    }

    fun buildInstallCommand(remoteApkPath: String, relaunchComponent: String?): String {
        val quotedPath = "'" + remoteApkPath.replace("'", "'\\''") + "'"
        val preUnlock = "setprop vecentek.model 1 >/dev/null 2>&1"
        if (relaunchComponent == null) {
            return "$preUnlock; pm install -r $quotedPath"
        }
        val cleanComponent = relaunchComponent.trim()
        require(validComponentRegex.matches(cleanComponent)) { "无效的拉起组件名" }
        return "trap '' HUP; $preUnlock; pm install -r $quotedPath; __dt_install_rc=\$?; rm -f -- $quotedPath; " +
            "if [ \"\$__dt_install_rc\" -eq 0 ]; then am start -n '$cleanComponent' >/dev/null 2>&1; fi; " +
            "[ \"\$__dt_install_rc\" -eq 0 ]"
    }

    fun extractPackageFailureCode(output: String): String? {
        if (output.isBlank()) return null
        val match = installCodeRegex.find(output)
        if (match != null) return match.value
        val failureIdx = output.indexOf("Failure [")
        if (failureIdx >= 0) {
            val start = failureIdx + "Failure [".length
            val end = output.indexOf(']', start)
            if (end > start) {
                val snippet = output.substring(start, end)
                    .replace('\r', ' ')
                    .replace('\n', ' ')
                    .trim()
                    .take(80)
                if (snippet.isNotEmpty()) return snippet
            }
        }
        return null
    }

    fun describePackageFailure(code: String): String {
        val clean = code.trim()
        return when {
            clean == "INSTALL_FAILED_UPDATE_INCOMPATIBLE" ||
                clean == "INSTALL_FAILED_SHARED_USER_INCOMPATIBLE" ->
                "安装包签名或共享权限与已安装版本冲突（$clean）"
            clean == "INSTALL_FAILED_VERSION_DOWNGRADE" ->
                "安装包版本号低于当前已安装版本（$clean）"
            clean == "INSTALL_FAILED_INSUFFICIENT_STORAGE" ->
                "设备存储空间不足，无法完成安装（$clean）"
            clean == "INSTALL_FAILED_OLDER_SDK" ||
                clean == "INSTALL_FAILED_NEWER_SDK" ||
                clean == "INSTALL_FAILED_NO_MATCHING_ABIS" ||
                clean == "INSTALL_FAILED_CPU_ABI_INCOMPATIBLE" ->
                "安装包与当前系统版本或处理器架构不兼容（$clean）"
            clean == "INSTALL_FAILED_USER_RESTRICTED" ->
                "系统限制了当前安装操作（$clean）"
            clean == "INSTALL_FAILED_INVALID_APK" ->
                "安装包未通过系统校验或安装包异常（$clean）"
            clean == "INSTALL_FAILED_ABORTED" ->
                "系统中止了本次安装（$clean）"
            clean.startsWith("INSTALL_PARSE_FAILED_") ->
                "安装包解析失败，文件可能已损坏（$clean）"
            clean.isNotEmpty() ->
                "设备拒绝安装此 APK（$clean）"
            else ->
                "设备拒绝安装此 APK"
        }
    }

    /** 仅用于诊断日志的失败码 token：优先提取标准 INSTALL_* 码，只保留 ASCII 字母数字与下划线。 */
    fun formatPackageFailureToken(code: String): String {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) return ""
        val token = installCodeRegex.find(trimmed)?.value ?: trimmed
        return token.take(64).filter { (it.isLetterOrDigit() && it.code < 128) || it == '_' }
    }

    /** 界面可展示的拒绝原因：只接受标准 INSTALL_* 码，其余交给调用方回落通用提示。 */
    fun describePackageFailureForUser(code: String): String? =
        code.trim().takeIf { installCodeExactRegex.matches(it) }?.let(::describePackageFailure)

    fun channelLabel(kindLabel: String?): String = when (kindLabel) {
        "ipv6_loopback" -> "本机 IPv6 回环"
        "ipv4_loopback" -> "本机 IPv4 回环"
        "ipv6_global" -> "本机全局 IPv6"
        "ipv6_ula" -> "本机局域网 IPv6"
        "ipv6_link_local" -> "本机链路 IPv6"
        "ipv4_interface" -> "本机局域网 IPv4"
        else -> "本机通道"
    }

    fun formatProbeSummary(
        reachable: Boolean,
        port: Int,
        kindLabel: String?,
        candidateCount: Int
    ): String = if (reachable) {
        "本机 ADB 已就绪（端口 $port，${channelLabel(kindLabel)}）"
    } else {
        "未检测到本机 ADB 服务（已检查端口 $port 的 $candidateCount 个本机通道）"
    }

    fun formatDiagnosticDetail(
        stage: String,
        port: Int,
        kindLabel: String?,
        selfUpdate: Boolean,
        elapsedMs: Long,
        errorType: String = ""
    ): String {
        fun safeToken(value: String): String =
            value.take(48).filter { (it.isLetterOrDigit() && it.code < 128) || it == '_' }
        val kindToken = safeToken(kindLabel.orEmpty().ifBlank { "none" })
        val errToken = safeToken(errorType)
        return buildString {
            append("stage=").append(safeToken(stage))
            append(" port=").append(port)
            append(" kind=").append(kindToken)
            append(" self_update=").append(selfUpdate)
            append(" elapsed_ms=").append(elapsedMs.coerceAtLeast(0L))
            if (errToken.isNotEmpty()) {
                append(" error_type=").append(errToken)
            }
        }
    }

    fun isOwnHostAddress(host: String?, networks: List<AdbLanNetwork>): Boolean {
        val clean = host?.trim()?.removeSurrounding("[", "]")?.substringBefore('%').orEmpty()
        if (clean.isEmpty()) return false
        val parsed = AdbIpLiteralParser.parseNumeric(clean) ?: return false
        if (parsed.isLoopbackAddress) return true
        val parsedBytes = parsed.address
        return networks.any { net ->
            net.addresses.any { local ->
                val localAddr = AdbIpLiteralParser.parseNumeric(local.host.substringBefore('%'))
                localAddr != null && localAddr.address.contentEquals(parsedBytes)
            }
        }
    }

    fun formatSocketAddress(host: String, port: Int): String {
        val clean = host.trim().removeSurrounding("[", "]")
        return if (':' in clean) "[$clean]:$port" else "$clean:$port"
    }

    fun buildMarkedShellCommand(shellCommand: String, startMarker: String, endMarker: String): String {
        val cleanCommand = shellCommand.trim()
        require(cleanCommand.isNotEmpty()) { "shell 命令不能为空" }
        val (startHead, startTail) = splitMarker(startMarker)
        val (endHead, endTail) = splitMarker(endMarker)
        return "printf '\\n%s%s\\n' '$startHead' '$startTail'; " +
            "$cleanCommand; __dt_rc=\$?; " +
            "printf '\\n%s%s:%d\\n' '$endHead' '$endTail' \"\$__dt_rc\"\n"
    }

    private fun splitMarker(marker: String): Pair<String, String> {
        if (marker.length <= 2) return marker to ""
        val pivot = marker.length / 2
        return marker.substring(0, pivot) to marker.substring(pivot)
    }

    fun parseMarkedShellOutput(raw: String, startMarker: String, endMarker: String): Pair<Int, String>? {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var capturing = false
        val collected = StringBuilder()
        for (line in lines) {
            if (!capturing) {
                if (line == startMarker) {
                    capturing = true
                }
                continue
            }
            if (line.startsWith("$endMarker:")) {
                val codeText = line.substring(endMarker.length + 1).trim()
                val exitCode = codeText.toIntOrNull() ?: return null
                return exitCode to collected.toString().trimEnd('\n')
            }
            if (collected.isNotEmpty()) collected.append('\n')
            collected.append(line)
        }
        return null
    }

    fun formatStatusSummary(
        ready: Boolean,
        transport: LocalAdbTransportKind,
        directPort: Int,
        matchedChannel: String?,
        wirelessPort: Int?,
        wirelessConfigured: Boolean
    ): String = when {
        ready && transport == LocalAdbTransportKind.DIRECT_5555 ->
            "本机 ADB 已就绪（直连端口 $directPort，${channelLabel(matchedChannel)}）"
        ready && transport == LocalAdbTransportKind.WIRELESS_DEBUG ->
            "本机 ADB 已就绪（本机无线调试${wirelessPort?.let { "端口 $it" }.orEmpty()}）"
        wirelessConfigured ->
            "未检测到本机 ADB（已查直连端口 $directPort 与本机无线调试，请确认无线调试已开启）"
        else ->
            "未检测到本机 ADB（默认直连端口 $directPort，可检查调试状态或配置本机无线调试）"
    }

    fun isLikelyShellPrompt(text: String): Boolean {
        if (text.isBlank() || AdbPasswordPrompt.isPrompt(text)) return false
        val lastLine = text.lineSequence().map { it.trimEnd() }.lastOrNull { it.isNotBlank() } ?: return false
        val trimmed = lastLine.trim()
        return (trimmed.endsWith("$") || trimmed.endsWith("#")) && trimmed.length <= 120
    }

    fun shouldFallbackDirectToWireless(
        directEstablished: Boolean,
        wirelessEnabled: Boolean,
        error: Throwable
    ): Boolean {
        if (directEstablished || !wirelessEnabled) return false
        if (error is CancellationException) return false
        if (error is AdbVerificationRequiredException ||
            error is AdbVerificationRejectedException ||
            error is LocalAdbPackageRejectedException
        ) {
            return false
        }
        return true
    }
}
