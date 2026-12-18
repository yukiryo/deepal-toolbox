package dev.deepal.toolbox

import android.text.InputType
import dev.deepal.toolbox.adb.LocalAdbInstaller
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.installer.InstallChannel
import dev.deepal.toolbox.installer.InstallOutcome
import dev.deepal.toolbox.installer.UpdateInstallPolicy
import dev.deepal.toolbox.tools.CustomProxyUrlPolicy
import dev.deepal.toolbox.tools.TokenDisplayPolicy
import dev.deepal.toolbox.update.ReleaseAtomParser
import dev.deepal.toolbox.update.ReleaseInfo
import dev.deepal.toolbox.update.RetryOutcome
import dev.deepal.toolbox.update.RetryStep
import dev.deepal.toolbox.update.UpdateChannelException
import dev.deepal.toolbox.update.UpdateCheckPolicy
import dev.deepal.toolbox.update.UpdateDownloadPolicy
import dev.deepal.toolbox.update.UpdateManager
import dev.deepal.toolbox.update.UpdateManifest
import dev.deepal.toolbox.update.firstChannelSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.deepal.toolbox.privilege.PrivilegeBackend
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class UpdateManagerTest {
    @Test
    fun submittedInstallSeparatesDisconnectFromUnknownResult() {
        val disconnected = "安装命令已提交到本机 ADB，但等待结果时连接中断，请检查应用列表后再决定是否重试"
        for (cause in listOf(SocketException(), EOFException(), SocketTimeoutException(),
            java.nio.channels.ClosedChannelException(), IOException("设备关闭了调试通道。"))) {
            assertEquals(disconnected, LocalAdbInstaller.submittedInstallHint(IllegalStateException(cause)))
        }
        assertEquals("安装命令已提交到本机 ADB，但安装结果未确认，请先核对应用版本再决定是否重试",
            LocalAdbInstaller.submittedInstallHint(IllegalStateException("所选设备未返回 Success 安装标记。")))
    }

    @Test
    fun testVersionComparison() {
        assertTrue(UpdateManager.isNewerVersion("0.5.6", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("v0.5.6", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("v0.5.6", "v0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("1.0.0", "0.5.5"))
        assertTrue(UpdateManager.isNewerVersion("0.5.10", "0.5.9"))
        assertTrue(UpdateManager.isNewerVersion("v0.6.0-beta", "0.5.9"))
        assertTrue(UpdateManager.isNewerVersion("0.6.0-alpha.1", "0.5.9"))

        assertFalse(UpdateManager.isNewerVersion("0.5.5", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.5.5", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.5", "v0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.5.5", "v0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.4", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("v0.4.24", "0.5.5"))
        assertFalse(UpdateManager.isNewerVersion("0.5.5-beta", "0.5.5"))
    }

    @Test
    fun testPrereleaseOrderingMatchesSemver() {
        // 正式版高于同号预发布：否则 alpha 用户永远收不到转为正式版的升级提示。
        assertTrue(UpdateManager.isNewerVersion("2.0.0", "2.0.0-alpha.4"))
        assertTrue(UpdateManager.isNewerVersion("2.0.0", "2.0.0-beta.2"))
        // 预发布之间逐段比较，数字标识按数值而非字典序。
        assertTrue(UpdateManager.isNewerVersion("2.0.0-alpha.10", "2.0.0-alpha.9"))
        assertTrue(UpdateManager.isNewerVersion("2.0.0-beta", "2.0.0-alpha.9"))
        assertFalse(UpdateManager.isNewerVersion("2.0.0-alpha.9", "2.0.0-alpha.10"))
        // 不提示更低版本，也不提示同号的更低预发布。
        assertFalse(UpdateManager.isNewerVersion("2.0.0-alpha.4", "2.0.0"))
        assertFalse(UpdateManager.isNewerVersion("1.9.0", "2.0.0"))
    }

    @Test
    fun testPeriodicCheckInterval() {
        val now = 1700000000000L

        assertFalse(UpdateManager.shouldCheckPeriodic(now, now - (3 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, now - (6 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, now - (10 * 3600 * 1000L)))
        assertTrue(UpdateManager.shouldCheckPeriodic(now, 0L))
    }

    @Test
    fun testIgnoredVersionMatching() {
        assertTrue(UpdateManager.isVersionIgnored("0.5.6", "v0.5.6"))
        assertTrue(UpdateManager.isVersionIgnored("v0.5.6", "0.5.6"))
        assertFalse(UpdateManager.isVersionIgnored("0.5.6", "v0.5.7"))
        assertFalse(UpdateManager.isVersionIgnored("", "v0.5.7"))
    }

    @Test
    fun testTokenDefaultsToHiddenSingleLinePassword() {
        assertTrue(TokenDisplayPolicy.DEFAULT_HIDDEN)
        assertFalse(TokenDisplayPolicy.nextHiddenState(true))
        assertTrue(TokenDisplayPolicy.nextHiddenState(false))
        assertTrue(TokenDisplayPolicy.shouldMaskTransformation(TokenDisplayPolicy.DEFAULT_HIDDEN))
        assertFalse(TokenDisplayPolicy.shouldMaskTransformation(false))

        val inputType = TokenDisplayPolicy.PASSWORD_INPUT_TYPE
        assertEquals(InputType.TYPE_CLASS_TEXT, inputType and InputType.TYPE_MASK_CLASS)
        assertEquals(InputType.TYPE_TEXT_VARIATION_PASSWORD, inputType and InputType.TYPE_MASK_VARIATION)
        assertEquals(0, inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE)
    }

    @Test
    fun testTokenVisibilityLogDetailIsReadableAndSafe() {
        val initDetail = TokenDisplayPolicy.formatVisibilityLogDetail(
            hidden = true,
            configured = true,
            isInitial = true
        )
        val toggleVisible = TokenDisplayPolicy.formatVisibilityLogDetail(
            hidden = false,
            configured = true,
            isInitial = false
        )
        val toggleHidden = TokenDisplayPolicy.formatVisibilityLogDetail(
            hidden = true,
            configured = false,
            isInitial = false
        )

        assertEquals("关于页 PAT 初始化显示状态=隐藏；已配置=true", initDetail)
        assertEquals("切换 PAT 显示状态=明文；已配置=true", toggleVisible)
        assertEquals("切换 PAT 显示状态=隐藏；已配置=false", toggleHidden)
        assertEquals(initDetail, DiagnosticRedactor.redact(initDetail))
        assertEquals(toggleVisible, DiagnosticRedactor.redact(toggleVisible))
        assertEquals(toggleHidden, DiagnosticRedactor.redact(toggleHidden))
    }

    @Test
    fun testUpdateInstallChannelHintsCoverReadyAndFallbackStates() {
        val readyHint = UpdateInstallPolicy.dialogChannelHint(
            backend = PrivilegeBackend.LOCAL_ADB, ready = true,
            statusMessage = "本机 ADB 已就绪（直连端口 5555）"
        )
        assertTrue(readyHint.contains("本机 ADB"))
        assertTrue(readyHint.contains("系统安装界面"))

        val notReadyHint = UpdateInstallPolicy.dialogChannelHint(
            backend = PrivilegeBackend.LOCAL_ADB, ready = false,
            statusMessage = "未检测到本机 ADB"
        )
        assertTrue(notReadyHint.contains("未检测到本机 ADB"))
        assertTrue(notReadyHint.contains("系统安装界面"))

        val emptyHint = UpdateInstallPolicy.dialogChannelHint(backend = PrivilegeBackend.LOCAL_ADB, ready = false, statusMessage = "")
        assertTrue(emptyHint.contains("未检测到本机 ADB"))
    }

    @Test
    fun testUpdateInstallLogsAndFeedbackAreRedactionSafe() {
        val routeLog = UpdateInstallPolicy.formatRouteLogDetail(
            backend = PrivilegeBackend.LOCAL_ADB, ready = true,
            statusMessage = "本机 ADB 已就绪（直连端口 5555，本机 IPv6 回环）"
        )
        val localAdbOutcome = InstallOutcome(
            channel = InstallChannel.LOCAL_ADB,
            confirmedInstalled = true,
            message = "已通过本机 ADB 完成更新"
        )
        val systemFallbackOutcome = InstallOutcome(
            channel = InstallChannel.SYSTEM_INSTALLER,
            confirmedInstalled = false,
            message = "已打开系统安装界面",
            fallbackFrom = PrivilegeBackend.LOCAL_ADB,
            fallbackReason = "本机 5555 端口未开放"
        )
        val directSystemOutcome = InstallOutcome(
            channel = InstallChannel.SYSTEM_INSTALLER,
            confirmedInstalled = false,
            message = "已打开系统安装界面"
        )
        val localAdbLog = UpdateInstallPolicy.formatOutcomeLogDetail(localAdbOutcome)
        val fallbackLog = UpdateInstallPolicy.formatOutcomeLogDetail(systemFallbackOutcome)

        assertEquals(routeLog, DiagnosticRedactor.redact(routeLog))
        assertEquals(localAdbLog, DiagnosticRedactor.redact(localAdbLog))
        assertEquals(fallbackLog, DiagnosticRedactor.redact(fallbackLog))
        assertEquals("已通过本机 ADB 完成更新", UpdateInstallPolicy.formatUpdateCompleteMessage(localAdbOutcome))
        assertTrue(UpdateInstallPolicy.formatUpdateCompleteMessage(systemFallbackOutcome).contains("本机 5555 端口未开放"))
        assertTrue(UpdateInstallPolicy.formatUpdateCompleteMessage(systemFallbackOutcome).contains("系统安装界面"))
        assertEquals("已打开系统安装界面", UpdateInstallPolicy.formatUpdateCompleteMessage(directSystemOutcome))
    }

    @Test
    fun testCheckRetrySpecUsesProgressiveTimeoutsAndBackoff() {
        assertEquals(3, UpdateCheckPolicy.DEFAULT_MAX_ATTEMPTS)

        val first = UpdateCheckPolicy.specForAttempt(1)
        assertEquals(1, first.attempt)
        assertEquals(12_000, first.connectTimeoutMs)
        assertEquals(15_000, first.readTimeoutMs)
        assertEquals(400L, first.retryDelayAfterFailureMs)

        val second = UpdateCheckPolicy.specForAttempt(2)
        assertEquals(2, second.attempt)
        assertEquals(15_000, second.connectTimeoutMs)
        assertEquals(20_000, second.readTimeoutMs)
        assertEquals(800L, second.retryDelayAfterFailureMs)

        val third = UpdateCheckPolicy.specForAttempt(3)
        assertEquals(3, third.attempt)
        assertEquals(20_000, third.connectTimeoutMs)
        assertEquals(25_000, third.readTimeoutMs)
        assertEquals(0L, third.retryDelayAfterFailureMs)

        val clampedLow = UpdateCheckPolicy.specForAttempt(0)
        assertEquals(1, clampedLow.attempt)
        val clampedHigh = UpdateCheckPolicy.specForAttempt(99)
        assertEquals(3, clampedHigh.attempt)
        assertEquals(0L, clampedHigh.retryDelayAfterFailureMs)
    }

    @Test
    fun testRetryableErrorAndHttpStatusClassification() {
        assertTrue(UpdateCheckPolicy.isRetryableHttpStatus(408))
        assertTrue(UpdateCheckPolicy.isRetryableHttpStatus(429))
        assertTrue(UpdateCheckPolicy.isRetryableHttpStatus(500))
        assertTrue(UpdateCheckPolicy.isRetryableHttpStatus(502))
        assertTrue(UpdateCheckPolicy.isRetryableHttpStatus(503))
        assertTrue(UpdateCheckPolicy.isRetryableHttpStatus(504))

        assertFalse(UpdateCheckPolicy.isRetryableHttpStatus(200))
        assertFalse(UpdateCheckPolicy.isRetryableHttpStatus(302))
        assertFalse(UpdateCheckPolicy.isRetryableHttpStatus(400))
        assertFalse(UpdateCheckPolicy.isRetryableHttpStatus(401))
        assertFalse(UpdateCheckPolicy.isRetryableHttpStatus(403))
        assertFalse(UpdateCheckPolicy.isRetryableHttpStatus(404))

        assertTrue(UpdateCheckPolicy.isRetryableError(SocketTimeoutException("connect timed out")))
        assertTrue(UpdateCheckPolicy.isRetryableError(UnknownHostException("api.github.com")))
        assertTrue(UpdateCheckPolicy.isRetryableError(ConnectException("failed to connect")))
        assertTrue(UpdateCheckPolicy.isRetryableError(SSLException("handshake aborted")))
        assertTrue(UpdateCheckPolicy.isRetryableError(EOFException("unexpected end of stream")))
        assertTrue(UpdateCheckPolicy.isRetryableError(SocketException("Connection reset")))
        assertTrue(UpdateCheckPolicy.isRetryableError(RuntimeException(IOException("wrapped"))))

        assertFalse(UpdateCheckPolicy.isRetryableError(CancellationException("cancelled")))
        assertFalse(UpdateCheckPolicy.isRetryableError(IllegalStateException("bad state")))
        assertFalse(UpdateCheckPolicy.isRetryableError(RuntimeException(CancellationException("wrapped cancel"))))
    }

    @Test
    fun testFailureMessagesAndRetryLogsAreReadableAndRedactionSafe() {
        val connectTimeoutMsg = UpdateCheckPolicy.formatCheckErrorMessage(SocketTimeoutException("connect timed out"), 3)
        val readTimeoutMsg = UpdateCheckPolicy.formatCheckErrorMessage(SocketTimeoutException("Read timed out"), 2)
        val genericTimeoutMsg = UpdateCheckPolicy.formatCheckErrorMessage(SocketTimeoutException(), 1)
        val dnsMsg = UpdateCheckPolicy.formatCheckErrorMessage(UnknownHostException("api.github.com"), 3)
        val sslMsg = UpdateCheckPolicy.formatCheckErrorMessage(SSLException("TLS handshake failed"), 2)
        val httpMsg = UpdateCheckPolicy.formatHttpErrorMessage(503, 3)
        val retryLog = UpdateCheckPolicy.formatRetryLogDetail("检查更新", 1, 3, "连接 GitHub 超时", 400L)

        assertEquals("连接 GitHub 超时（已重试 2 次）", connectTimeoutMsg)
        assertEquals("等待 GitHub 响应超时（已重试 1 次）", readTimeoutMsg)
        assertEquals("连接或读取 GitHub 超时", genericTimeoutMsg)
        assertEquals("无法解析 GitHub 域名，请检查网络（已重试 2 次）", dnsMsg)
        assertEquals("GitHub 安全连接握手失败（已重试 1 次）", sslMsg)
        assertEquals("GitHub 请求失败 (HTTP 503，已重试 2 次)", httpMsg)
        assertEquals("检查更新 第 1/3 次失败（连接 GitHub 超时），400ms 后重试", retryLog)

        listOf(connectTimeoutMsg, readTimeoutMsg, genericTimeoutMsg, dnsMsg, sslMsg, httpMsg, retryLog).forEach { msg ->
            assertEquals(msg, DiagnosticRedactor.redact(msg))
        }

        val leakyFallback = UpdateCheckPolicy.describeFailureReason(IllegalStateException("token=ghp_1234567890abcdefghij123456"))
        assertFalse(leakyFallback.contains("ghp_1234567890"))
    }

    @Test
    fun testRunWithRetryRecoversAfterTransientFailures() = runBlocking {
        var attempts = 0
        val delays = mutableListOf<Long>()
        val retryEvents = mutableListOf<String>()

        val outcome = UpdateManager.runWithRetry(
            maxAttempts = 3,
            delayFn = { delays.add(it) },
            onRetry = { attempt, max, reason, _, nextDelayMs ->
                retryEvents.add("$attempt/$max:$reason:$nextDelayMs")
            }
        ) { spec ->
            attempts++
            when (spec.attempt) {
                1 -> throw SocketTimeoutException("connect timed out")
                2 -> RetryStep.Retryable(reason = "GitHub 返回 HTTP 502", httpStatus = 502)
                else -> RetryStep.Success("recovered")
            }
        }

        assertEquals(3, attempts)
        assertEquals(listOf(400L, 800L), delays)
        assertEquals(
            listOf("1/3:连接 GitHub 超时:400", "2/3:GitHub 返回 HTTP 502:800"),
            retryEvents
        )
        assertEquals(RetryOutcome.Succeeded("recovered", 3), outcome)
    }

    @Test
    fun testRunWithRetryStopsImmediatelyOnTerminalOrNonRetryableFailure() = runBlocking {
        var terminalAttempts = 0
        val terminalDelays = mutableListOf<Long>()
        val terminalOutcome = UpdateManager.runWithRetry(
            maxAttempts = 3,
            delayFn = { terminalDelays.add(it) }
        ) {
            terminalAttempts++
            RetryStep.Terminal("auth_401")
        }
        assertEquals(1, terminalAttempts)
        assertTrue(terminalDelays.isEmpty())
        assertEquals(RetryOutcome.Terminal("auth_401", 1), terminalOutcome)

        var nonRetryableAttempts = 0
        val nonRetryableOutcome = UpdateManager.runWithRetry<String>(
            maxAttempts = 3,
            delayFn = {}
        ) {
            nonRetryableAttempts++
            throw IllegalStateException("bad payload")
        }
        assertEquals(1, nonRetryableAttempts)
        assertTrue(nonRetryableOutcome is RetryOutcome.Exhausted)
        assertEquals(1, (nonRetryableOutcome as RetryOutcome.Exhausted).attemptsUsed)

        var exhaustedAttempts = 0
        val exhaustedOutcome = UpdateManager.runWithRetry<String>(
            maxAttempts = 3,
            delayFn = {}
        ) {
            exhaustedAttempts++
            throw SocketTimeoutException("Read timed out")
        }
        assertEquals(3, exhaustedAttempts)
        assertTrue(exhaustedOutcome is RetryOutcome.Exhausted)
        assertEquals(3, (exhaustedOutcome as RetryOutcome.Exhausted).attemptsUsed)
        assertTrue(exhaustedOutcome.error is SocketTimeoutException)

        var cancelled = false
        try {
            UpdateManager.runWithRetry<String>(maxAttempts = 3, delayFn = {}) {
                throw CancellationException("user closed")
            }
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun testAssetAndUpdateCacheMatchingAndRepoIdentity() {
        assertEquals("yukiryo", UpdateManager.GITHUB_REPO_OWNER)
        assertEquals("deepal-toolbox", UpdateManager.GITHUB_REPO_NAME)

        assertTrue(UpdateManager.isPreferredApkAsset("deepal-l06-toolbox-0.9.0.apk"))
        assertTrue(UpdateManager.isPreferredApkAsset("deepal-toolbox-0.8.0.apk"))
        assertTrue(UpdateManager.isPreferredApkAsset("深蓝L06工具箱-Android.apk"))
        assertTrue(UpdateManager.isPreferredApkAsset("深蓝工具箱-Android.apk"))
        assertFalse(UpdateManager.isPreferredApkAsset("deepal-l06-toolbox-0.9.0-source.zip"))
        assertFalse(UpdateManager.isPreferredApkAsset("other-helper-app.apk"))

        assertTrue(UpdateManager.isManagedUpdateCacheFile("深蓝L06工具箱-v0.9.0.apk"))
        assertTrue(UpdateManager.isManagedUpdateCacheFile("深蓝L06工具箱-v0.9.0.apk.tmp"))
        assertTrue(UpdateManager.isManagedUpdateCacheFile("深蓝工具箱-v0.8.0.apk"))
        assertTrue(UpdateManager.isManagedUpdateCacheFile("深蓝工具箱-v0.8.0.apk.tmp"))
        assertFalse(UpdateManager.isManagedUpdateCacheFile("unrelated.apk"))
        assertFalse(UpdateManager.isManagedUpdateCacheFile("深蓝L06工具箱-v0.9.0.zip"))
    }

    @Test
    fun testRateLimitAndHttpFailureMessagesGuideTokenEntry() {
        val anon403 = UpdateCheckPolicy.formatApiFailureMessage(statusCode = 403, hasToken = false)
        assertTrue(anon403.contains("限流"))
        assertTrue(anon403.contains("关于"))
        assertTrue(anon403.contains("PAT"))
        assertFalse(anon403.contains("私有仓库"))

        val headerRateLimit403 = UpdateCheckPolicy.formatApiFailureMessage(
            statusCode = 403,
            hasToken = false,
            rateLimitRemaining = "0"
        )
        assertTrue(headerRateLimit403.contains("限流"))
        assertTrue(headerRateLimit403.contains("PAT"))

        val bodyRateLimit403WithToken = UpdateCheckPolicy.formatApiFailureMessage(
            statusCode = 403,
            hasToken = true,
            rateLimitRemaining = "10",
            responseBody = """{"message":"API rate limit exceeded for user ID 1"}"""
        )
        assertTrue(bodyRateLimit403WithToken.contains("限流"))
        assertTrue(bodyRateLimit403WithToken.contains("更换有效的"))

        val forbiddenWithToken = UpdateCheckPolicy.formatApiFailureMessage(
            statusCode = 403,
            hasToken = true,
            rateLimitRemaining = "4999",
            responseBody = """{"message":"Resource not accessible by personal access token"}"""
        )
        assertTrue(forbiddenWithToken.contains("访问被拒绝"))
        assertTrue(forbiddenWithToken.contains("PAT"))

        val rateLimit429NoToken = UpdateCheckPolicy.formatApiFailureMessage(statusCode = 429, hasToken = false)
        val rateLimit429WithToken = UpdateCheckPolicy.formatApiFailureMessage(statusCode = 429, hasToken = true)
        assertTrue(rateLimit429NoToken.contains("限流") && rateLimit429NoToken.contains("关于") && rateLimit429NoToken.contains("PAT"))
        assertTrue(rateLimit429WithToken.contains("限流") && rateLimit429WithToken.contains("更换有效的"))

        val retry429NoToken = UpdateCheckPolicy.formatHttpErrorMessage(statusCode = 429, attemptsUsed = 3, hasToken = false)
        val retry429WithToken = UpdateCheckPolicy.formatHttpErrorMessage(statusCode = 429, attemptsUsed = 2, hasToken = true)
        assertTrue(retry429NoToken.contains("HTTP 429，已重试 2 次") && retry429NoToken.contains("关于") && retry429NoToken.contains("PAT"))
        assertTrue(retry429WithToken.contains("HTTP 429，已重试 1 次") && retry429WithToken.contains("更换有效的"))

        val auth401WithToken = UpdateCheckPolicy.formatApiFailureMessage(statusCode = 401, hasToken = true)
        val auth401NoToken = UpdateCheckPolicy.formatApiFailureMessage(statusCode = 401, hasToken = false)
        val notFoundWithToken = UpdateCheckPolicy.formatApiFailureMessage(statusCode = 404, hasToken = true)
        val notFoundNoToken = UpdateCheckPolicy.formatApiFailureMessage(statusCode = 404, hasToken = false)
        assertTrue(auth401WithToken.contains("无效或已过期"))
        assertTrue(auth401NoToken.contains("认证失败"))
        assertTrue(notFoundWithToken.contains("PAT"))
        assertTrue(notFoundNoToken.contains("公开的更新版本信息"))

        listOf(
            anon403,
            headerRateLimit403,
            bodyRateLimit403WithToken,
            forbiddenWithToken,
            rateLimit429NoToken,
            rateLimit429WithToken,
            retry429NoToken,
            retry429WithToken,
            auth401WithToken,
            auth401NoToken,
            notFoundWithToken,
            notFoundNoToken
        ).forEach { message ->
            assertFalse("不应出现私有仓库字样: $message", message.contains("私有仓库"))
            assertEquals(message, DiagnosticRedactor.redact(message))
        }
    }

    @Test
    fun tokenSettingsGuidanceNamesBothPhoneAndCarPages() {
        val messages = listOf(
            UpdateCheckPolicy.formatApiFailureMessage(403, hasToken = false),
            UpdateCheckPolicy.formatApiFailureMessage(403, hasToken = true, rateLimitRemaining = "10"),
            UpdateCheckPolicy.formatApiFailureMessage(429, hasToken = false),
            UpdateCheckPolicy.formatApiFailureMessage(401, hasToken = true),
            UpdateCheckPolicy.formatApiFailureMessage(401, hasToken = false),
            UpdateCheckPolicy.formatApiFailureMessage(404, hasToken = true),
            UpdateCheckPolicy.formatHttpErrorMessage(429, attemptsUsed = 3, hasToken = false)
        )
        messages.forEach { message ->
            assertTrue(message, message.contains("手机「更多」"))
            assertTrue(message, message.contains("车机「关于」"))
            assertTrue(message, message.contains("PAT"))
            assertEquals(message, DiagnosticRedactor.redact(message))
        }
    }

    @Test
    fun testCustomProxyUrlPolicyRequiresHttps() {
        assertTrue(CustomProxyUrlPolicy.isValidHttpsUrl("https://proxy.example.com/"))
        assertTrue(CustomProxyUrlPolicy.isValidHttpsUrl("  HTTPS://mirror.example.org/gh/  "))
        assertFalse(CustomProxyUrlPolicy.isValidHttpsUrl("http://proxy.example.com/"))
        assertFalse(CustomProxyUrlPolicy.isValidHttpsUrl("https://"))
        assertFalse(CustomProxyUrlPolicy.isValidHttpsUrl("   "))
        assertFalse(CustomProxyUrlPolicy.isValidHttpsUrl("proxy.example.com"))
    }

    @Test
    fun testUpdateDialogScrollsReleaseNotesInsideCardOnly() {
        val source = File("src/main/java/dev/deepal/toolbox/update/UpdateDialog.kt").readText()
        assertTrue(source.contains("val notesCard = context.card(notesScroll, CardStyle.FILLED)"))
        assertTrue(source.contains("root.scrollContent = notesCard"))
        assertTrue(source.contains("scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY"))
        assertTrue(source.contains("日志框内滚动=true"))
        assertFalse(source.contains("val contentScroll"))
        assertFalse(source.contains("scrollToLatestStatus"))
    }

    @Test
    fun testUpdateManifestParsesValidPayloadAndRejectsMalformedFields() {
        val sha = "ab".repeat(32)
        val valid = """
            {
              "schema": 1,
              "tag": "v2.3.0",
              "version": "2.3.0",
              "title": "v2.3.0",
              "notes": "### 新增\n- 更新清单通道",
              "htmlUrl": "https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.3.0",
              "assetName": "deepal-l06-toolbox-2.3.0.apk",
              "assetSize": 12345678,
              "sha256": "$sha",
              "downloadUrls": [
                "https://github.com/yukiryo/deepal-toolbox/releases/download/v2.3.0/deepal-l06-toolbox-2.3.0.apk",
                "http://insecure.example/app.apk"
              ]
            }
        """.trimIndent()
        val manifest = UpdateManifest.parse(valid) ?: error("expected valid manifest")
        assertEquals("v2.3.0", manifest.tagName)
        assertEquals("2.3.0", manifest.versionName)
        assertEquals(1, manifest.downloadUrls.size)
        assertEquals(sha, manifest.sha256)
        val release = manifest.toReleaseInfo()
        assertEquals(0L, release.assetId)
        assertEquals(12345678L, release.assetSize)
        assertEquals(manifest.downloadUrls.first(), release.browserDownloadUrl)
        assertEquals(sha, release.assetSha256)
        assertEquals("v2.3.0", release.title)

        // 只有 tag 时也能从 tag 推导版本号与默认 htmlUrl
        val minimal = """
            {"tag":"v2.3.0","assetName":"deepal-l06-toolbox-2.3.0.apk","assetSize":100,
             "downloadUrls":["https://github.com/yukiryo/deepal-toolbox/releases/download/v2.3.0/deepal-l06-toolbox-2.3.0.apk"]}
        """.trimIndent()
        val minimalManifest = UpdateManifest.parse(minimal) ?: error("expected minimal manifest")
        assertEquals("2.3.0", minimalManifest.versionName)
        assertEquals(
            "https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.3.0",
            minimalManifest.htmlUrl
        )
        assertEquals(null, minimalManifest.sha256)

        assertTrue(UpdateManifest.parse("").let { it == null })
        assertTrue(UpdateManifest.parse("{bad json").let { it == null })
        assertTrue(UpdateManifest.parse(valid.replace("\"schema\": 1", "\"schema\": 2")).let { it == null })
        assertTrue(UpdateManifest.parse(valid.replace(sha, "not-a-sha")).let { it == null })
        assertTrue(
            UpdateManifest.parse(valid.replace("deepal-l06-toolbox-2.3.0.apk", "deepal-l06-toolbox-2.3.0-source.zip"))
                .let { it == null }
        )
        assertTrue(UpdateManifest.parse(valid.replace("12345678", "0")).let { it == null })
        assertTrue(
            UpdateManifest.parse(
                valid.replace(
                    "https://github.com/yukiryo/deepal-toolbox/releases/download/v2.3.0/deepal-l06-toolbox-2.3.0.apk",
                    "http://insecure.example/app.apk"
                )
            ).let { it == null }
        )
    }

    @Test
    fun testAtomParserSkipsPrereleaseAndConvertsReleaseNotes() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <entry>
                <id>tag:github.com,2008:Repository/123/v2.4.0-beta.1</id>
                <link rel="alternate" type="text/html" href="https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.4.0-beta.1" />
                <title>v2.4.0-beta.1</title>
                <content type="html">&lt;p&gt;beta&lt;/p&gt;</content>
              </entry>
              <entry>
                <id>tag:github.com,2008:Repository/123/v2.3.0</id>
                <link rel="alternate" type="text/html" href="https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.3.0" />
                <title>v2.3.0</title>
                <content type="html">&lt;h3&gt;新增&lt;/h3&gt;&lt;ul&gt;&lt;li&gt;更新清单通道&lt;/li&gt;&lt;li&gt;真实下载测速 &amp;amp; 慢速切换&lt;/li&gt;&lt;/ul&gt;</content>
              </entry>
            </feed>
        """.trimIndent()
        val release = ReleaseAtomParser.parseLatestStable(xml) ?: error("expected atom release")
        assertEquals("v2.3.0", release.tagName)
        assertEquals("v2.3.0", release.title)
        assertEquals("https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.3.0", release.htmlUrl)
        assertTrue(release.body.contains("新增"))
        assertTrue(release.body.contains("- 更新清单通道"))
        assertTrue(release.body.contains("- 真实下载测速 & 慢速切换"))
        assertTrue(ReleaseAtomParser.parseLatestStable("<feed></feed>") == null)
        assertEquals("a&b<c", ReleaseAtomParser.decodeXmlEntities("a&amp;b&lt;c"))
        assertEquals("中文", ReleaseAtomParser.decodeXmlEntities("&#x4E2D;&#25991;"))
    }

    @Test
    fun testChannelFallbackStopsAtFirstSuccessAndCollectsFailures() = runBlocking {
        val expected = ReleaseInfo(
            tagName = "v2.3.0",
            versionName = "2.3.0",
            title = "v2.3.0",
            body = "notes",
            htmlUrl = "https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.3.0",
            assetId = 0L,
            assetName = "deepal-l06-toolbox-2.3.0.apk",
            assetSize = 123L,
            browserDownloadUrl = "https://github.com/yukiryo/deepal-toolbox/releases/download/v2.3.0/deepal-l06-toolbox-2.3.0.apk",
            assetSha256 = "00".repeat(32)
        )
        val calls = mutableListOf<String>()
        val channels: List<Pair<String, suspend () -> ReleaseInfo?>> = listOf(
            "清单" to { calls += "清单"; throw UpdateChannelException("更新清单请求失败 (HTTP 404)") },
            "Atom" to { calls += "Atom"; null },
            "API" to { calls += "API"; expected }
        )
        val (hit, failures) = firstChannelSuccess(channels)
        assertEquals(listOf("清单", "Atom", "API"), calls)
        assertEquals("API" to expected, hit)
        assertEquals(listOf("清单", "Atom"), failures.map { it.first })
        assertTrue(failures[0].second is UpdateChannelException)
        assertTrue(failures[1].second is UpdateChannelException)

        var cancelled = false
        try {
            firstChannelSuccess(
                listOf<Pair<String, suspend () -> ReleaseInfo?>>(
                    "清单" to { throw CancellationException("用户关闭") },
                    "API" to { expected }
                )
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun testApiReleaseJsonParsingPrefersToolboxApkAndReadsDigest() {
        val digest = "CD".repeat(32)
        val json = """
            {
              "tag_name": "v2.3.0",
              "name": "v2.3.0",
              "body": "### 新增",
              "html_url": "https://github.com/yukiryo/deepal-toolbox/releases/tag/v2.3.0",
              "assets": [
                {"id": 7, "name": "deepal-l06-toolbox-2.3.0-source.zip", "size": 10, "browser_download_url": "https://example/source.zip"},
                {"id": 8, "name": "deepal-l06-toolbox-2.3.0.apk", "size": 12345,
                 "browser_download_url": "https://github.com/yukiryo/deepal-toolbox/releases/download/v2.3.0/deepal-l06-toolbox-2.3.0.apk",
                 "digest": "sha256:$digest"}
              ]
            }
        """.trimIndent()
        val release = UpdateManager.parseApiRelease(json) ?: error("expected api release")
        assertEquals("2.3.0", release.versionName)
        assertEquals(8L, release.assetId)
        assertEquals(12345L, release.assetSize)
        assertEquals("deepal-l06-toolbox-2.3.0.apk", release.assetName)
        assertEquals(digest, release.assetSha256)
        assertTrue(UpdateManager.parseApiRelease("""{"tag_name":"v2.3.0","assets":[]}""") == null)
    }

    @Test
    fun testDownloadSlowPolicyThresholds() {
        val total = 11_000_000L
        assertFalse(UpdateDownloadPolicy.isTooSlow(0L, 5_000L, total))
        assertFalse(UpdateDownloadPolicy.isTooSlow(2_000_000L, 2_999L, total))
        assertTrue(UpdateDownloadPolicy.isTooSlow(100_000L, 3_000L, total))
        assertFalse(UpdateDownloadPolicy.isTooSlow(300_000L, 3_000L, total))
        assertTrue(UpdateDownloadPolicy.isTooSlow(800_000L, 15_000L, total))
        assertFalse(UpdateDownloadPolicy.isTooSlow(1_500_000L, 15_000L, total))
        assertFalse(UpdateDownloadPolicy.isTooSlow(4_096L, 10_000L, 4_096L))
        assertEquals(100_000L, UpdateDownloadPolicy.averageBytesPerSecond(300_000L, 3_000L))
        assertTrue(UpdateDownloadPolicy.slowNodeStage(100_000L, 3_000L).contains("节点速度过慢"))
    }
}
