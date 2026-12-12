package dev.deepal.toolbox.autoscale

import dev.deepal.toolbox.privilege.PrivilegeBackend
import dev.deepal.toolbox.privilege.PrivilegeSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class AutoScaleDaemonProtocolTest {

    @Test
    fun connectionPublicationBindsActiveGenerationAndRejectsStaleDeath() {
        val first = AutoScaleBridgePolicy.ConnectionIdentity(PrivilegeBackend.LOCAL_ADB, 7, "binder-a")
        val second = AutoScaleBridgePolicy.ConnectionIdentity(PrivilegeBackend.LOCAL_ADB, 8, "binder-b")
        assertEquals(7L, AutoScaleBridgePolicy.publishGeneration(first, first))
        assertEquals(0L, AutoScaleBridgePolicy.publishGeneration(first, second))
        assertFalse(AutoScaleBridgePolicy.acceptDeath(first, second))
        assertTrue(AutoScaleBridgePolicy.acceptDeath(second, second))
    }

    @Test
    fun earlyStateIsRetryableOnlyWhenProtocolIsCurrent() {
        val initializing = AutoScaleUserService.initialSnapshot(PrivilegeBackend.SHIZUKU)
        assertTrue(initializing.contains("initializing"))
        assertTrue(initializing.contains("serviceVersion"))
        assertTrue(AutoScaleBridgePolicy.stateDisposition(initializing, PrivilegeBackend.SHIZUKU, 39) is AutoScaleBridgePolicy.StateDisposition.Retry)
        val old = "{\"backend\":\"LOCAL_ADB\",\"serviceVersion\":38,\"initializing\":false}"
        assertTrue(AutoScaleBridgePolicy.stateDisposition(old, PrivilegeBackend.LOCAL_ADB, 39) is AutoScaleBridgePolicy.StateDisposition.Reject)
    }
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

    @Test
    fun serviceVersionIs39AndLaunchCommandCarriesIt() {
        assertEquals(39, AutoScaleUserService.SERVICE_VERSION)
        val cmd = AutoScaleDaemonProtocol.buildLaunchCommand(
            packageName = "dev.deepal.toolbox",
            ownerUid = 10234,
            authority = "dev.deepal.toolbox.autoscale.daemon",
            token = "abcdef12-3456-7890-abcd-ef1234567890",
            serviceVersion = AutoScaleUserService.SERVICE_VERSION
        )
        assertTrue(cmd.contains("--version 39"))
    }

    @Test
    fun registrationRejectsOtherBackendOldGenerationOrNonCurrentSession() {
        val captured = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 4L)
        fun accepted(
            expected: PrivilegeSession = captured,
            current: PrivilegeSession = captured,
            gateCurrent: Boolean = true,
            version: Int = 39,
            received: Int = 39,
            token: Boolean = true,
            alive: Boolean = true,
            canBind: Boolean = true
        ) = AutoScaleDaemonProtocol.acceptsRegistration(
            expectedVersion = version,
            receivedVersion = received,
            tokenMatches = token,
            binderAlive = alive,
            expected = expected,
            current = current,
            gateCurrent = gateCurrent,
            canBind = canBind
        )

        assertTrue(accepted())
        assertFalse("旧版本注册必须拒绝", accepted(received = 38))
        assertFalse("令牌不匹配必须拒绝", accepted(token = false))
        assertFalse("死亡 Binder 必须拒绝", accepted(alive = false))
        assertFalse("连接尝试已过期必须拒绝", accepted(canBind = false))
        assertFalse("切换中（门禁非当前）必须拒绝", accepted(gateCurrent = false))
        assertFalse(
            "切换提交后旧后端注册必须按后端拒绝",
            accepted(current = PrivilegeSession(PrivilegeBackend.SHIZUKU, 5L))
        )
        assertFalse(
            "同后端旧代次注册必须按代次拒绝",
            accepted(current = PrivilegeSession(PrivilegeBackend.LOCAL_ADB, 5L))
        )
    }

    @Test
    fun serviceSnapshotRejectsOtherBackendVersionOrMalformedPayload() {
        assertTrue(
            AutoScaleDaemonProtocol.acceptsSnapshot(
                PrivilegeBackend.SHIZUKU,
                39,
                "{\"backend\":\"SHIZUKU\",\"serviceVersion\":39,\"pendingRestore\":false}"
            )
        )
        assertFalse(
            "旧后端快照必须拒绝",
            AutoScaleDaemonProtocol.acceptsSnapshot(
                PrivilegeBackend.SHIZUKU,
                39,
                "{\"backend\":\"LOCAL_ADB\",\"serviceVersion\":39}"
            )
        )
        assertFalse(
            "旧版本快照必须拒绝",
            AutoScaleDaemonProtocol.acceptsSnapshot(
                PrivilegeBackend.SHIZUKU,
                39,
                "{\"backend\":\"SHIZUKU\",\"serviceVersion\":38}"
            )
        )
        assertFalse(
            "缺少后端字段的快照必须拒绝",
            AutoScaleDaemonProtocol.acceptsSnapshot(
                PrivilegeBackend.LOCAL_ADB,
                39,
                "{\"pendingRestore\":false}"
            )
        )
        assertFalse(
            "损坏快照必须拒绝",
            AutoScaleDaemonProtocol.acceptsSnapshot(PrivilegeBackend.LOCAL_ADB, 39, "{broken")
        )
    }

    @Test
    fun configureHandshakeCarriesConfigClientAndPrivilegeBinder() {
        val bridge = File("src/main/java/dev/deepal/toolbox/autoscale/AutoScaleBridge.kt").readText()
        assertTrue("CONFIGURE 必须写入配置", bridge.contains("data.writeString(json)"))
        assertTrue("CONFIGURE 必须写入客户端 life Binder", bridge.contains("data.writeStrongBinder(life)"))
        assertTrue(
            "CONFIGURE 必须写入可空特权服务 Binder（ADB 传 null）",
            bridge.contains("data.writeStrongBinder(privilegeBinder)")
        )
        val service = File("src/main/java/dev/deepal/toolbox/autoscale/AutoScaleUserService.kt").readText()
        assertTrue("服务端必须读取配置", service.contains("val json = data.readString()"))
        assertTrue("服务端必须读取客户端 Binder", service.contains("val clientBinder = data.readStrongBinder()"))
        assertTrue(
            "服务端必须读取可空特权服务 Binder",
            service.contains("val privilegeBinder = data.readStrongBinder()")
        )
        assertTrue(
            "服务端必须转发三参握手",
            service.contains("configure(json, clientBinder, privilegeBinder)")
        )
        assertTrue(
            "AutoScaleUserService 必须保留 Shizuku 反射需要的 (Context) 构造",
            service.contains("constructor(context: Context)")
        )
        assertTrue(
            "服务端必须区分 ADB 与 Shizuku 后端",
            service.contains("PrivilegeBackend.SHIZUKU")
        )
        assertTrue(
            "服务端不得在恢复失败后强制退出",
            !service.contains("stop(\"服务已关闭\")\n                System.exit(0)")
        )
        assertTrue(
            "Shizuku 切换退出必须 unbind remove=true",
            bridge.contains("Shizuku.unbindUserService(args, connection, true)")
        )
        assertTrue(
            "切换与恢复必须使用进程门禁",
            bridge.contains("PrivilegeOperationGate.process")
        )
        assertTrue(
            "切换屏障必须使用统一 Journal",
            bridge.contains("PrivilegeSwitchJournal")
        )
    }
}
