package dev.deepal.toolbox

import android.text.InputType
import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.installer.InstallChannel
import dev.deepal.toolbox.installer.InstallOutcome
import dev.deepal.toolbox.installer.UpdateInstallMode
import dev.deepal.toolbox.installer.UpdateInstallPlan
import dev.deepal.toolbox.installer.UpdateInstallPolicy
import dev.deepal.toolbox.tools.CustomProxyUrlPolicy
import dev.deepal.toolbox.tools.TokenDisplayPolicy
import dev.deepal.toolbox.update.RetryOutcome
import dev.deepal.toolbox.update.RetryStep
import dev.deepal.toolbox.update.UpdateCheckPolicy
import dev.deepal.toolbox.update.UpdateManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun testUpdateInstallPlanPrioritizesBuiltinInstallerAndFallsBackToLocalAdb() {
        assertEquals(
            UpdateInstallPlan.SHIZUKU_DIRECT,
            UpdateInstallPolicy.decidePlan(
                mode = UpdateInstallMode.AUTO,
                installed = true,
                running = true,
                granted = true,
                directCapable = true
            )
        )
        assertEquals(
            UpdateInstallPlan.LOCAL_ADB_FALLBACK,
            UpdateInstallPolicy.decidePlan(
                mode = UpdateInstallMode.AUTO,
                installed = true,
                running = true,
                granted = false,
                directCapable = false
            )
        )
        assertEquals(
            UpdateInstallPlan.LOCAL_ADB_FALLBACK,
            UpdateInstallPolicy.decidePlan(
                mode = UpdateInstallMode.AUTO,
                installed = true,
                running = false,
                granted = false,
                directCapable = false
            )
        )
        assertEquals(
            UpdateInstallPlan.LOCAL_ADB_FALLBACK,
            UpdateInstallPolicy.decidePlan(
                mode = UpdateInstallMode.AUTO,
                installed = false,
                running = false,
                granted = false,
                directCapable = false
            )
        )
        assertEquals(
            UpdateInstallPlan.LOCAL_ADB_FALLBACK,
            UpdateInstallPolicy.decidePlan(
                mode = UpdateInstallMode.AUTO,
                installed = true,
                running = true,
                granted = true,
                directCapable = false
            )
        )
        assertEquals(
            UpdateInstallPlan.LOCAL_ADB_ONLY,
            UpdateInstallPolicy.decidePlan(
                mode = UpdateInstallMode.LOCAL_ADB_ONLY,
                installed = true,
                running = true,
                granted = true,
                directCapable = true
            )
        )

        assertTrue(
            UpdateInstallPolicy.dialogChannelHint(UpdateInstallMode.AUTO, true, true, true, true).contains("内置 Shizuku")
        )
        assertTrue(
            UpdateInstallPolicy.dialogChannelHint(UpdateInstallMode.AUTO, true, true, false, false).contains("自动回退本机 ADB")
        )
        assertTrue(
            UpdateInstallPolicy.dialogChannelHint(UpdateInstallMode.AUTO, true, false, false, false).contains("自动回退本机 ADB")
        )
        assertTrue(
            UpdateInstallPolicy.dialogChannelHint(UpdateInstallMode.LOCAL_ADB_ONLY, true, true, true, true).contains("始终使用本机 ADB")
        )
    }

    @Test
    fun testUpdateInstallLogsAndFeedbackAreRedactionSafe() {
        val routeLog = UpdateInstallPolicy.formatRouteLogDetail(
            UpdateInstallPlan.SHIZUKU_DIRECT,
            "Shizuku 已就绪，可优先直接安装到本机"
        )
        val directOutcome = InstallOutcome(
            channel = InstallChannel.SHIZUKU_DIRECT,
            confirmedInstalled = true,
            message = "已通过内置 Shizuku 安装器完成安装"
        )
        val localAdbFallbackOutcome = InstallOutcome(
            channel = InstallChannel.LOCAL_ADB,
            confirmedInstalled = true,
            message = "已通过本机 ADB 完成更新",
            fallbackFromShizuku = true,
            fallbackReason = "Shizuku 未启动"
        )
        val localAdbOnlyOutcome = InstallOutcome(
            channel = InstallChannel.LOCAL_ADB,
            confirmedInstalled = true,
            message = "已通过本机 ADB 完成更新",
            fallbackFromShizuku = false
        )
        val systemFallbackOutcome = InstallOutcome(
            channel = InstallChannel.SYSTEM_INSTALLER,
            confirmedInstalled = false,
            message = "已打开系统安装界面",
            fallbackFromShizuku = true,
            fallbackReason = "Shizuku 服务未启动"
        )
        val directLog = UpdateInstallPolicy.formatOutcomeLogDetail(directOutcome)
        val localAdbLog = UpdateInstallPolicy.formatOutcomeLogDetail(localAdbFallbackOutcome)
        val fallbackLog = UpdateInstallPolicy.formatOutcomeLogDetail(systemFallbackOutcome)

        assertEquals(routeLog, DiagnosticRedactor.redact(routeLog))
        assertEquals(directLog, DiagnosticRedactor.redact(directLog))
        assertEquals(localAdbLog, DiagnosticRedactor.redact(localAdbLog))
        assertEquals(fallbackLog, DiagnosticRedactor.redact(fallbackLog))
        assertEquals("已通过内置 Shizuku 安装器完成安装", UpdateInstallPolicy.formatUpdateCompleteMessage(directOutcome))
        assertTrue(UpdateInstallPolicy.formatUpdateCompleteMessage(localAdbFallbackOutcome).contains("本机 ADB"))
        assertTrue(UpdateInstallPolicy.formatUpdateCompleteMessage(localAdbFallbackOutcome).contains("Shizuku 未启动"))
        assertEquals("已通过本机 ADB 完成更新", UpdateInstallPolicy.formatUpdateCompleteMessage(localAdbOnlyOutcome))
        assertTrue(UpdateInstallPolicy.formatUpdateCompleteMessage(systemFallbackOutcome).contains("Shizuku 服务未启动"))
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
}
