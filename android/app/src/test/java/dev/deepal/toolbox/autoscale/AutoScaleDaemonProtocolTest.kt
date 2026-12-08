package dev.deepal.toolbox.autoscale

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AutoScaleDaemonProtocolTest {
    @Test
    fun callerAuthorizationAllowsOnlyShellAndRoot() {
        assertTrue(AutoScaleDaemonProtocol.isAuthorizedCaller(2000))
        assertTrue(AutoScaleDaemonProtocol.isAuthorizedCaller(0))
        assertFalse(AutoScaleDaemonProtocol.isAuthorizedCaller(1000))
        assertFalse(AutoScaleDaemonProtocol.isAuthorizedCaller(10234))
        assertFalse(AutoScaleDaemonProtocol.isAuthorizedCaller(-1))
    }

    @Test
    fun packageAuthorityAndTokenValidationAreStrict() {
        assertTrue(AutoScaleDaemonProtocol.isValidPackage("dev.deepal.toolbox"))
        assertTrue(AutoScaleDaemonProtocol.isValidPackage("dev.deepal.toolbox.lab"))
        assertFalse(AutoScaleDaemonProtocol.isValidPackage("single"))
        assertFalse(AutoScaleDaemonProtocol.isValidPackage("dev.deepal;rm -rf /"))

        assertTrue(
            AutoScaleDaemonProtocol.isValidAuthority(
                "dev.deepal.toolbox.lab.autoscale.daemon",
                "dev.deepal.toolbox.lab"
            )
        )
        assertFalse(
            AutoScaleDaemonProtocol.isValidAuthority(
                "dev.deepal.toolbox.autoscale.daemon",
                "dev.deepal.toolbox.lab"
            )
        )

        val token = "12345678-1234-1234-1234-1234567890ab"
        assertTrue(AutoScaleDaemonProtocol.isValidToken(token))
        assertTrue(AutoScaleDaemonProtocol.matchesToken(token, token))
        assertFalse(AutoScaleDaemonProtocol.matchesToken(token, token.dropLast(1) + "c"))
        assertFalse(AutoScaleDaemonProtocol.matchesToken("", ""))
        assertFalse(AutoScaleDaemonProtocol.isValidToken("short"))
        assertFalse(AutoScaleDaemonProtocol.isValidToken("bad token with space!"))
    }

    @Test
    fun buildLaunchCommandIncludesCrStripAndRejectsUnsafeInputs() {
        val token = "abcdef12-3456-7890-abcd-ef1234567890"
        val cmd = AutoScaleDaemonProtocol.buildLaunchCommand(
            packageName = "dev.deepal.toolbox.lab",
            ownerUid = 10234,
            authority = "dev.deepal.toolbox.lab.autoscale.daemon",
            token = token,
            serviceVersion = 38
        )
        assertTrue(cmd.contains("/data/local/tmp/deepal-autoscale-10234"))
        assertTrue(cmd.contains("tr -d '\\r'"))
        assertTrue(cmd.contains("app_process / '${AutoScaleDaemonMain::class.java.name}'"))
        assertTrue(cmd.contains("--pkg 'dev.deepal.toolbox.lab'"))
        assertTrue(cmd.contains("--uid 10234"))
        assertTrue(cmd.contains("--authority 'dev.deepal.toolbox.lab.autoscale.daemon'"))
        assertTrue(cmd.contains("--token '$token'"))
        assertTrue(cmd.contains("--version 38"))

        val badCalls = listOf<() -> Unit>(
            {
                AutoScaleDaemonProtocol.buildLaunchCommand(
                    "bad pkg",
                    10234,
                    "bad pkg.autoscale.daemon",
                    token,
                    38
                )
            },
            {
                AutoScaleDaemonProtocol.buildLaunchCommand(
                    "dev.deepal.toolbox",
                    0,
                    "dev.deepal.toolbox.autoscale.daemon",
                    token,
                    38
                )
            },
            {
                AutoScaleDaemonProtocol.buildLaunchCommand(
                    "dev.deepal.toolbox",
                    10234,
                    "dev.deepal.other.autoscale.daemon",
                    token,
                    38
                )
            },
            {
                AutoScaleDaemonProtocol.buildLaunchCommand(
                    "dev.deepal.toolbox",
                    10234,
                    "dev.deepal.toolbox.autoscale.daemon",
                    "bad-token",
                    38
                )
            },
            {
                AutoScaleDaemonProtocol.buildLaunchCommand(
                    "dev.deepal.toolbox",
                    10234,
                    "dev.deepal.toolbox.autoscale.daemon",
                    token,
                    0
                )
            }
        )
        for (call in badCalls) {
            try {
                call()
                fail("expected IllegalArgumentException for unsafe launch parameter")
            } catch (_: IllegalArgumentException) {
            }
        }
    }
}
