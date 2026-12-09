package dev.deepal.toolbox

import dev.deepal.toolbox.installer.DirectInstallFailureKind
import dev.deepal.toolbox.installer.DirectInstallResultReceiver
import dev.deepal.toolbox.installer.DirectInstallStatusPolicy
import dev.deepal.toolbox.installer.InstallChannel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Task 2 静态契约：Shizuku 依赖、Manifest 权限/queries/Provider/Receiver 与 .lab 共存约束。
 * 这些检查不依赖 Android 运行时，直接读取仓库内构建配置与清单文件。
 */
class ShizukuIntegrationTest {
    private val manifest = File("src/main/AndroidManifest.xml").readText()
    private val appGradle = File("build.gradle.kts").readText()
    private val settingsGradle = File("../settings.gradle.kts").readText()

    private fun blocks(xml: String, tag: String): List<String> =
        Regex("<$tag\\b[\\s\\S]*?/>").findAll(xml).map { it.value }.toList()

    private fun block(xml: String, tag: String, marker: String): String {
        val found = blocks(xml, tag).firstOrNull { it.contains(marker) }
        assertNotNull("缺少包含 $marker 的 <$tag> 元素", found)
        return found!!
    }

    @Test
    fun manifestDeclaresShizukuPermissionAndPackageQuery() {
        assertTrue(
            "缺少 Shizuku API_V23 权限声明",
            manifest.contains("""<uses-permission android:name="moe.shizuku.manager.permission.API_V23" />""")
        )
        assertTrue(
            "queries 缺少 Shizuku 包可见性声明",
            manifest.contains("""<package android:name="moe.shizuku.privileged.api" />""")
        )
    }

    @Test
    fun shizukuProviderUsesApplicationIdAuthorityForLabCoexistence() {
        val provider = block(manifest, "provider", "rikka.shizuku.ShizukuProvider")
        assertTrue(
            "ShizukuProvider authority 必须使用 \${applicationId}.shizuku 占位符",
            provider.contains("""android:authorities="${'$'}{applicationId}.shizuku"""")
        )
        assertFalse(
            "不得硬编码正式包 authority，否则 .lab 与正式包冲突",
            manifest.contains("dev.deepal.toolbox.shizuku")
        )
        assertTrue("ShizukuProvider 需保持旧版导出限制", provider.contains("""android:exported="true""""))
        assertTrue(
            "ShizukuProvider 需保留跨用户权限限制",
            provider.contains("""android:permission="android.permission.INTERACT_ACROSS_USERS_FULL"""")
        )
    }

    @Test
    fun directInstallResultReceiverIsDeclaredNotExported() {
        val receiver = block(manifest, "receiver", "DirectInstallResultReceiver")
        assertTrue("直装回调必须显式声明 exported=false", receiver.contains("""android:exported="false""""))
        assertFalse("直装回调不得导出", receiver.contains("""android:exported="true""""))
    }

    @Test
    fun manifestKeepsExistingSplitScreenAndProviders() {
        assertTrue(manifest.contains("""android:resizeableActivity="true""""))
        assertTrue(manifest.contains("META_DATA_MULTI_WINDOW_MODE"))
        assertTrue(manifest.contains("""${'$'}{applicationId}.autoscale.daemon"""))
        assertTrue(manifest.contains("""${'$'}{applicationId}.fileprovider"""))
    }

    @Test
    fun localShizukuDependencyFilesAreRestored() {
        val expected = listOf(
            "api-13.1.5.aar",
            "provider-13.1.5.aar",
            "shared-13.1.5.aar",
            "aidl-13.1.5.aar",
            "annotation-1.3.0.jar",
            "api-13.1.5.pom",
            "provider-13.1.5.pom",
            "shared-13.1.5.pom",
            "aidl-13.1.5.pom",
            "annotation-1.3.0.pom",
            "maven-metadata.xml"
        )
        expected.forEach { name ->
            val file = File("../deps/shizuku/$name")
            assertTrue("缺少本地 Shizuku 依赖文件：$name", file.isFile)
            assertTrue("Shizuku 依赖文件为空：$name", file.length() > 0L)
        }
    }

    @Test
    fun gradleReferencesLocalShizukuAarsAndFlatDir() {
        listOf("api", "provider", "shared", "aidl").forEach { name ->
            assertTrue(
                "app/build.gradle.kts 缺少 $name-13.1.5.aar 本地依赖",
                appGradle.contains("deps/shizuku/$name-13.1.5.aar")
            )
        }
        assertTrue(
            "settings.gradle.kts flatDir 缺少 deps/shizuku",
            settingsGradle.contains("deps/shizuku")
        )
    }

    @After
    fun tearDown() {
        DirectInstallResultReceiver.clearForTests()
    }

    @Test
    fun installChannelAddsShizukuDirectAndKeepsSystemFallback() {
        val channels = InstallChannel.values().map { it.name }.toSet()
        assertEquals(setOf("SHIZUKU_DIRECT", "LOCAL_ADB", "SYSTEM_INSTALLER"), channels)
    }

    @Test
    fun directInstallStatusPolicyMapsSystemResultsSafely() {
        assertNull(DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_SUCCESS))
        assertEquals(
            DirectInstallFailureKind.USER_ACTION_REQUIRED,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_PENDING_USER_ACTION)
        )
        assertEquals(
            DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_BLOCKED)
        )
        assertEquals(
            DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_ABORTED)
        )
        assertEquals(
            DirectInstallFailureKind.TIMEOUT,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_TIMEOUT)
        )
        listOf(
            DirectInstallStatusPolicy.STATUS_FAILURE,
            DirectInstallStatusPolicy.STATUS_FAILURE_INVALID,
            DirectInstallStatusPolicy.STATUS_FAILURE_CONFLICT,
            DirectInstallStatusPolicy.STATUS_FAILURE_STORAGE,
            DirectInstallStatusPolicy.STATUS_FAILURE_INCOMPATIBLE,
            99
        ).forEach { status ->
            assertEquals(
                "状态 $status 应保守归类为包被拒绝",
                DirectInstallFailureKind.PACKAGE_REJECTED,
                DirectInstallStatusPolicy.classifyStatus(status)
            )
        }
        val described = DirectInstallStatusPolicy.describeFailure(
            DirectInstallStatusPolicy.STATUS_FAILURE_INVALID,
            "第一行\r\n第二行"
        )
        assertFalse(described.contains('\r'))
        assertFalse(described.contains('\n'))
        assertTrue(described.contains("第一行  第二行"))
        assertTrue(described.contains("4"))
    }

    @Test
    fun shizukuDirectFailuresOnlyFallBackToSystemInstallerNeverAdb() {
        listOf(
            DirectInstallFailureKind.SHIZUKU_NOT_INSTALLED,
            DirectInstallFailureKind.SHIZUKU_NOT_RUNNING,
            DirectInstallFailureKind.SHIZUKU_NOT_GRANTED,
            DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
            DirectInstallFailureKind.USER_ACTION_REQUIRED
        ).forEach { kind ->
            assertTrue("$kind 属于明确可兜底失败", DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(kind))
        }
        listOf(
            DirectInstallFailureKind.PACKAGE_REJECTED,
            DirectInstallFailureKind.TIMEOUT,
            DirectInstallFailureKind.CANCELLED,
            DirectInstallFailureKind.BUSY
        ).forEach { kind ->
            assertFalse("$kind 不得换通道重新提交", DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(kind))
        }
        val policySource = File("src/main/java/dev/deepal/toolbox/installer/InstallPolicy.kt").readText()
        assertFalse("不得恢复 UpdateInstallMode.AUTO 跨后端静默回退", policySource.contains("UpdateInstallMode"))
        assertFalse("不得恢复跨后端自动回退计划", policySource.contains("LOCAL_ADB_FALLBACK"))
    }

    @Test
    fun receiverDispatchCompletesOnlyMatchingWaiter() {
        val deferred = DirectInstallResultReceiver.register(41, "token-a")
        assertFalse(deferred.isCompleted)
        assertFalse(
            "错误 token 不得完成任务",
            DirectInstallResultReceiver.dispatch(41, "token-b", DirectInstallStatusPolicy.STATUS_SUCCESS, "ok")
        )
        assertFalse(deferred.isCompleted)
        assertTrue(
            DirectInstallResultReceiver.dispatch(41, "token-a", DirectInstallStatusPolicy.STATUS_SUCCESS, "ok")
        )
        assertTrue(deferred.isCompleted)
        val callback = runBlocking { deferred.await() }
        assertEquals(41, callback.sessionId)
        assertEquals(DirectInstallStatusPolicy.STATUS_SUCCESS, callback.status)
        assertFalse(
            "重复迟到回调不得再次命中",
            DirectInstallResultReceiver.dispatch(41, "token-a", DirectInstallStatusPolicy.STATUS_SUCCESS, "ok")
        )
    }

    @Test
    fun receiverRegisterCancelsPreviousWaiterForSameSession() {
        val first = DirectInstallResultReceiver.register(42, "token-1")
        val second = DirectInstallResultReceiver.register(42, "token-2")
        assertTrue("同一 session 重新登记必须取消旧等待者", first.isCancelled)
        assertFalse(second.isCancelled)
        assertTrue(DirectInstallResultReceiver.dispatch(42, "token-2", DirectInstallStatusPolicy.STATUS_FAILURE, "boom"))
    }

    @Test
    fun receiverUnregisterOnlyRemovesMatchingToken() {
        val kept = DirectInstallResultReceiver.register(43, "keep")
        DirectInstallResultReceiver.unregister(43, "other")
        assertTrue(DirectInstallResultReceiver.dispatch(43, "keep", DirectInstallStatusPolicy.STATUS_SUCCESS, "ok"))
        assertTrue(kept.isCompleted)

        val removed = DirectInstallResultReceiver.register(44, "gone")
        DirectInstallResultReceiver.unregister(44, "gone")
        assertFalse(DirectInstallResultReceiver.dispatch(44, "gone", DirectInstallStatusPolicy.STATUS_SUCCESS, "ok"))
        assertFalse("取消后的等待者不得被结果唤醒", removed.isCompleted)
    }

    @Test
    fun receiverRejectsInvalidDispatchPayload() {
        val deferred = DirectInstallResultReceiver.register(45, "tok")
        assertFalse(DirectInstallResultReceiver.dispatch(-1, "tok", DirectInstallStatusPolicy.STATUS_SUCCESS, "ok"))
        assertFalse(DirectInstallResultReceiver.dispatch(45, "tok", Int.MIN_VALUE, "ok"))
        assertFalse(deferred.isCompleted)
    }

    @Test
    fun directInstallCallbackPendingIntentUsesExplicitComponent() {
        val source = File("src/main/java/dev/deepal/toolbox/installer/DirectInstallResultReceiver.kt").readText()
        assertTrue(
            "回调 PendingIntent 必须显式指向 DirectInstallResultReceiver 组件",
            source.contains("Intent(context.applicationContext, DirectInstallResultReceiver::class.java)")
        )
        assertTrue(source.contains("PendingIntent.getBroadcast"))
        assertTrue("Android 12+ 需可变 PendingIntent 供系统填充结果", source.contains("FLAG_MUTABLE"))
        assertFalse("不得使用隐式 action-only Intent", source.contains("Intent(ACTION_INSTALL_RESULT)"))
    }

    @Test
    fun shizukuGatewayStaysWithinStatusAndPermissionScope() {
        val gateway = File("src/main/java/dev/deepal/toolbox/shizuku/ShizukuGateway.kt")
        assertTrue("ShizukuGateway 未恢复", gateway.isFile)
        val source = gateway.readText()
        assertTrue(source.contains("moe.shizuku.privileged.api"))
        assertTrue(source.contains("Shizuku.pingBinder"))
        assertFalse("本任务不在网关内实现自动缩放业务", source.contains("AutoScale"))
        assertFalse("本任务不在网关内实现横屏业务", source.contains("Landscape"))
    }
}
