package dev.deepal.toolbox.adb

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
    }
}
