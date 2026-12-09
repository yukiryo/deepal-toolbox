package dev.deepal.toolbox.adb

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LocalAdbRuntimePolicyTest {
    @Test
    fun buildMarkedShellCommandSplitsMarkersAgainstPtyEchoWrapping() {
        val token = "0123456789abcdef0123456789abcdef"
        val startMarker = "__DEEPAL_S_$token"
        val endMarker = "__DEEPAL_E_$token"
        val cmd = LocalAdbPolicy.buildMarkedShellCommand("echo ok", startMarker, endMarker)

        assertFalse("命令文本自身不能包含完整 startMarker 以避免 PTY 回显误命中", cmd.contains(startMarker))
        assertFalse("命令文本自身不能包含完整 endMarker 以避免 PTY 回显误命中", cmd.contains(endMarker))
        assertTrue(cmd.contains("printf '\\n%s%s\\n'"))
        assertTrue(cmd.contains("printf '\\n%s%s:%d\\n'"))
        assertTrue(cmd.contains("echo ok"))
    }

    @Test
    fun parseMarkedShellOutputHandlesPtyEchoCrLfNoTrailingNewlineAndExitCode() {
        val token = "abcdef1234567890abcdef1234567890"
        val startMarker = "__DEEPAL_S_$token"
        val endMarker = "__DEEPAL_E_$token"

        // 模拟交互式 PTY 先回显拆分后的命令行，再输出实际结果且命令末无换行
        val raw = buildString {
            append("printf '\\n%s%s\\n' '__DEEPAL_S_abcdef12' '34567890abcdef1234567890'; ")
            append("echo no-nl; printf '\\n%s%s:%d\\n' '__DEEPAL_E_abcdef12' '34567890abcdef1234567890' \"\$__dt_rc\"\r\n")
            append("\r\n")
            append(startMarker).append("\r\n")
            append("line-1\r\n")
            append("line-2-no-newline\r\n")
            append(endMarker).append(":42\r\n")
            append("shell:/ $ ")
        }
        val parsed = LocalAdbPolicy.parseMarkedShellOutput(raw, startMarker, endMarker)
        assertNotNull(parsed)
        assertEquals(42, parsed!!.first)
        assertEquals("line-1\nline-2-no-newline", parsed.second)
    }

    @Test
    fun parseMarkedShellOutputReturnsNullWhenMarkersMissing() {
        assertNull(LocalAdbPolicy.parseMarkedShellOutput("just noise", "__DEEPAL_S_1", "__DEEPAL_E_1"))
    }

    @Test
    fun ownHostAddressAndSocketFormattingCoverIpv4AndIpv6() {
        val networks = listOf(
            AdbLanNetwork(
                id = 1L,
                interfaceIndex = 3,
                name = "wlan0",
                addresses = listOf(
                    AdbLocalAddress("192.168.10.22", 24),
                    AdbLocalAddress("fe80::1%wlan0", 64)
                ),
                isCurrent = true
            )
        )
        assertTrue(LocalAdbPolicy.isOwnHostAddress("127.0.0.1", networks))
        assertTrue(LocalAdbPolicy.isOwnHostAddress("::1", networks))
        assertTrue(LocalAdbPolicy.isOwnHostAddress("192.168.10.22", networks))
        assertTrue(LocalAdbPolicy.isOwnHostAddress("[fe80::1%wlan0]", networks))
        assertFalse(LocalAdbPolicy.isOwnHostAddress("192.168.10.99", networks))
        assertFalse(LocalAdbPolicy.isOwnHostAddress("not-an-ip", networks))

        assertEquals("127.0.0.1:5555", LocalAdbPolicy.formatSocketAddress("127.0.0.1", 5555))
        assertEquals("[::1]:5555", LocalAdbPolicy.formatSocketAddress("[::1]", 5555))
        assertEquals("[fe80::1]:40123", LocalAdbPolicy.formatSocketAddress("fe80::1", 40123))
    }

    @Test
    fun formatStatusSummaryCoversDirectWirelessAndUnavailableStates() {
        val direct = LocalAdbPolicy.formatStatusSummary(
            ready = true,
            transport = LocalAdbTransportKind.DIRECT_5555,
            directPort = 5555,
            matchedChannel = "ipv6_loopback",
            wirelessPort = null,
            wirelessConfigured = false
        )
        assertTrue(direct.contains("5555"))
        assertTrue(direct.contains("IPv6 回环"))

        val wireless = LocalAdbPolicy.formatStatusSummary(
            ready = true,
            transport = LocalAdbTransportKind.WIRELESS_DEBUG,
            directPort = 5555,
            matchedChannel = "wireless_debug",
            wirelessPort = 39481,
            wirelessConfigured = true
        )
        assertTrue(wireless.contains("本机无线调试"))
        assertTrue(wireless.contains("39481"))

        val unavailableConfigured = LocalAdbPolicy.formatStatusSummary(
            ready = false,
            transport = LocalAdbTransportKind.NONE,
            directPort = 5555,
            matchedChannel = null,
            wirelessPort = null,
            wirelessConfigured = true
        )
        assertTrue(unavailableConfigured.contains("本机无线调试"))

        val unavailableDefault = LocalAdbPolicy.formatStatusSummary(
            ready = false,
            transport = LocalAdbTransportKind.NONE,
            directPort = 5555,
            matchedChannel = null,
            wirelessPort = null,
            wirelessConfigured = false
        )
        assertTrue(unavailableDefault.contains("5555"))
    }

    @Test
    fun isLikelyShellPromptRecognizesShellAndIgnoresPasswordPrompt() {
        assertTrue(LocalAdbPolicy.isLikelyShellPrompt("shell@device:/ $ "))
        assertTrue(LocalAdbPolicy.isLikelyShellPrompt("Welcome banner\nc518:/ #"))
        assertFalse(LocalAdbPolicy.isLikelyShellPrompt(""))
        assertFalse(LocalAdbPolicy.isLikelyShellPrompt("   \n  "))
        assertFalse(LocalAdbPolicy.isLikelyShellPrompt("Please input password:\n"))
        assertFalse(LocalAdbPolicy.isLikelyShellPrompt("permission denied while opening shell\n"))
        assertFalse(LocalAdbPolicy.isLikelyShellPrompt("a".repeat(121) + "$"))
    }

    @Test
    fun shouldFallbackDirectToWirelessProtectsEstablishedAndAuthErrors() {
        val networkErr = IllegalStateException("connect timed out")
        assertTrue(LocalAdbPolicy.shouldFallbackDirectToWireless(false, true, networkErr))
        assertFalse(LocalAdbPolicy.shouldFallbackDirectToWireless(true, true, networkErr))
        assertFalse(LocalAdbPolicy.shouldFallbackDirectToWireless(false, false, networkErr))
        assertFalse(LocalAdbPolicy.shouldFallbackDirectToWireless(false, true, CancellationException("cancel")))
        assertFalse(LocalAdbPolicy.shouldFallbackDirectToWireless(false, true, AdbVerificationRequiredException(true)))
        assertFalse(LocalAdbPolicy.shouldFallbackDirectToWireless(false, true, AdbVerificationRejectedException()))
        assertFalse(
            LocalAdbPolicy.shouldFallbackDirectToWireless(
                false,
                true,
                LocalAdbPackageRejectedException("rejected", "INSTALL_FAILED_INVALID_APK")
            )
        )
    }

    @Test
    fun withDirectSessionLockSerializesConcurrentDirectSessions() {
        val activeCount = AtomicInteger(0)
        val maxOverlap = AtomicInteger(0)
        val firstEntered = CountDownLatch(1)
        val bothFinished = CountDownLatch(2)

        val worker1 = Thread({
            LocalAdbRuntime.withDirectSessionLock {
                val now = activeCount.incrementAndGet()
                maxOverlap.updateAndGet { prev -> maxOf(prev, now) }
                firstEntered.countDown()
                Thread.sleep(120L)
                activeCount.decrementAndGet()
            }
            bothFinished.countDown()
        }, "direct-lock-1")

        val worker2 = Thread({
            assertTrue(firstEntered.await(2, TimeUnit.SECONDS))
            LocalAdbRuntime.withDirectSessionLock {
                val now = activeCount.incrementAndGet()
                maxOverlap.updateAndGet { prev -> maxOf(prev, now) }
                Thread.sleep(40L)
                activeCount.decrementAndGet()
            }
            bothFinished.countDown()
        }, "direct-lock-2")

        worker1.start()
        worker2.start()
        assertTrue(bothFinished.await(5, TimeUnit.SECONDS))
        assertEquals(1, maxOverlap.get())
        assertEquals(0, activeCount.get())
    }
}
