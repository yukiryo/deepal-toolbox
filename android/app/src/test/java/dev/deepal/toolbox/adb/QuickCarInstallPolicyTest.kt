package dev.deepal.toolbox.adb

import dev.deepal.toolbox.ui.QuickCarInstallUiPolicy
import dev.deepal.toolbox.ui.QuickCarProgressMode
import org.junit.Assert.*
import org.junit.Test

class QuickCarInstallPolicyTest {
    private val network = AdbLanNetwork(1, 7, "wlan0", listOf(
        AdbLocalAddress("192.168.4.1", 24), AdbLocalAddress("fe80::1%7", 64)
    ), true)

    @Test
    fun anyCarFeatureIdentifiesTheCarIncludingTheDensityBoundary() {
        for (launcher in listOf(false, true)) for (density in listOf(959, 960, 1280)) for (carMode in listOf(false, true)) {
            val expected = if (launcher || density >= 960 || carMode) DeviceRole.L06_CAR else DeviceRole.PHONE_OR_OTHER
            assertEquals(expected, DeviceRolePolicy.detect(launcher, density, carMode))
        }
    }

    @Test
    fun aReadableNonemptySingleApkReturnsItsSize() {
        assertEquals(123L, SelfApkPolicy.validate("/data/app/private/base.apk", true, 123, null).getOrThrow())
        assertEquals(123L, SelfApkPolicy.validate("/data/app/private/base.apk", true, 123, emptyArray()).getOrThrow())
    }

    @Test
    fun missingEmptyOrSplitApksFailWithoutExposingPrivatePaths() {
        val privatePath = "/data/app/private-account/base.apk"
        val results = listOf(
            SelfApkPolicy.validate(null, true, 123, null),
            SelfApkPolicy.validate("", true, 123, null),
            SelfApkPolicy.validate("  ", true, 123, null),
            SelfApkPolicy.validate(privatePath, false, 123, null),
            SelfApkPolicy.validate(privatePath, true, 0, null),
            SelfApkPolicy.validate(privatePath, true, -1, null),
            SelfApkPolicy.validate(privatePath, true, 123, arrayOf("/data/app/private-account/split.apk"))
        )
        results.forEach {
            assertTrue(it.isFailure)
            val message = it.exceptionOrNull()!!.message.orEmpty()
            assertTrue(message.any { char -> char.code > 127 })
            assertFalse(message.contains("/data/"))
            assertFalse(message.contains("private-account"))
        }
    }

    @Test
    fun localAddressesPairingAndTlsAreExcludedAndDuplicatesAreMerged() {
        val target = AdbEndpoint("192.168.4.20", 5555, name = "car", networkId = 1)
        val result = QuickCarTargetPolicy.decide(listOf(
            target, target.copy(name = "duplicate"),
            AdbEndpoint("192.168.4.1", 5555), AdbEndpoint("fe80::1%7", 5555),
            AdbEndpoint("127.0.0.1", 5555), AdbEndpoint("::1", 5555),
            target.copy(kind = AdbServiceKind.PAIRING), target.copy(kind = AdbServiceKind.TLS_CONNECT)
        ), listOf(network))
        assertEquals(QuickCarCandidateDecision.AutoSelectSingle(target), result)
    }

    @Test
    fun globalIpv6PrecedesUlaLinkLocalAndIpv4RegardlessOfNetworkOrder() {
        val global = AdbEndpoint("2001:db8:1::21", 5555, networkId = 8)
        val ula = AdbEndpoint("fd00::22", 5555, networkId = 3)
        val link = AdbEndpoint("fe80::23%7", 5555, interfaceIndex = 7, networkId = 1)
        val ipv4 = AdbEndpoint("192.168.4.24", 5555, networkId = 1)
        val result = QuickCarTargetPolicy.decide(listOf(ipv4, link, ula, global), listOf(network))
        assertEquals(listOf(global, ula, link, ipv4), (result as QuickCarCandidateDecision.ChooseFromMultiple).endpoints)
        assertTrue(QuickCarTargetPolicy.targetHintLabel(global).contains("IPv6"))
        assertTrue(QuickCarTargetPolicy.targetHintLabel(ipv4).contains("IPv4"))
        listOf(global, ula, link, ipv4).forEach {
            assertFalse(QuickCarTargetPolicy.targetHintLabel(it).contains(it.host))
        }
    }

    @Test
    fun noCandidateAndSingleCandidateHaveDistinctDecisions() {
        assertSame(QuickCarCandidateDecision.NoneFound, QuickCarTargetPolicy.decide(emptyList(), emptyList()))
        val endpoint = AdbEndpoint("192.168.4.20", 5555)
        assertEquals(QuickCarCandidateDecision.AutoSelectSingle(endpoint), QuickCarTargetPolicy.decide(listOf(endpoint), emptyList()))
    }

    @Test
    fun diagnosticsAcceptOnlyKnownAsciiTokensAndNeverSanitizeSecretsIntoTokens() {
        val attacks = listOf("192.168.4.20", "2001:db8::1", "/data/app/private/base.apk", "C:\\private\\base.apk",
            "password=private-value", "secret_key", "SERIAL_ABCD1234", "abc123private", "密码")
        attacks.forEach { attack ->
            val result = QuickCarInstallDiagnostics.formatDetail(attack, detailCode = attack, errorType = attack)
            assertFalse(result.contains(attack))
            assertFalse(result.contains("private"))
            assertFalse(result.contains("password"))
            assertFalse(result.contains("SERIAL"))
            assertTrue(result.all { it.code in 32..126 })
            val withCode = QuickCarInstallDiagnostics.formatDetail("failure",
                errorType = "LocalAdbPackageRejectedException", failureCode = attack)
            assertFalse(withCode.contains(attack))
            assertFalse(withCode.contains("private"))
        }
        val safe = QuickCarInstallDiagnostics.formatDetail("scan", QuickInstallSource.HOME_CARD,
            DeviceRole.PHONE_OR_OTHER, "scan_progress", 2, 12, "SocketTimeoutException")
        assertTrue(safe.contains("stage=scan"))
        assertTrue(safe.contains("source=HOME_CARD"))
        assertTrue(safe.contains("role=PHONE_OR_OTHER"))
        assertTrue(safe.contains("count=2"))
        assertTrue(safe.contains("elapsed_ms=12"))
        assertTrue(safe.contains("SocketTimeoutException"))
        val negative = QuickCarInstallDiagnostics.formatDetail("scan", count = -2, elapsedMs = -1)
        assertFalse(negative.contains("-"))

        val rejected = QuickCarInstallDiagnostics.formatDetail("failure",
            source = QuickInstallSource.COMPANION_INSTALL,
            errorType = "LocalAdbPackageRejectedException",
            failureCode = "INSTALL_FAILED_INSUFFICIENT_STORAGE")
        assertTrue(rejected.contains("failure_code=INSTALL_FAILED_INSUFFICIENT_STORAGE"))
    }

    @Test
    fun companionQuickInstallDiagnosticsAndReusedSessionCopyStaySanitized() {
        val reused = QuickCarInstallDiagnostics.formatDetail("install", QuickInstallSource.COMPANION_INSTALL,
            detailCode = "reused_session", elapsedMs = 25)
        assertTrue(reused.contains("source=COMPANION_INSTALL"))
        assertTrue(reused.contains("detail=reused_session"))
        assertTrue(reused.contains("elapsed_ms=25"))

        val standard = QuickCarInstallDiagnostics.formatDetail("install", QuickInstallSource.COMPANION_INSTALL,
            detailCode = "standard_relaunch")
        assertTrue(standard.contains("detail=standard_relaunch"))

        val endpoint = AdbEndpoint("192.0.2.20", 5555)
        val pre = QuickCarInstallUiPolicy.resolve(QuickCarInstallStage.CheckingPrerequisites, reusedConnection = true)
        assertTrue(pre.busy)
        assertTrue(pre.message.contains("已复用当前车机连接"))
        assertEquals(QuickCarProgressMode.INDETERMINATE, pre.progressMode)

        val uploading = QuickCarInstallUiPolicy.resolve(
            QuickCarInstallStage.UploadingAndInstalling(endpoint, "正在传送 APK…", 48), reusedConnection = true)
        assertTrue(uploading.busy)
        assertEquals(QuickCarProgressMode.DETERMINATE, uploading.progressMode)
        assertEquals(48, uploading.percent)
        assertTrue(uploading.message.contains("当前连接"))

        val done = QuickCarInstallUiPolicy.resolve(
            QuickCarInstallStage.Succeeded(endpoint, "dev.deepal.toolbox/.MainActivity"), reusedConnection = true)
        assertFalse(done.busy)
        assertTrue(done.succeeded)
        assertEquals(QuickCarProgressMode.HIDDEN, done.progressMode)
        assertTrue(done.message.contains("保持不断开"))
    }
}
