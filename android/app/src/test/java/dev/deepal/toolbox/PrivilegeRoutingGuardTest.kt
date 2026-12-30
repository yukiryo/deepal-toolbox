package dev.deepal.toolbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 架构边界检查：本机业务必须经过全局路由，远端 ADB 则继续独立。 */
class PrivilegeRoutingGuardTest {
    private val source = File("src/main/java/dev/deepal/toolbox")

    @Test fun pagesDoNotProbeOrCancelUnselectedLocalTransport() {
        listOf("tools/ForceLandscapePage.kt", "tools/AdbInstallPage.kt", "tools/AboutPage.kt", "ui/OnboardingDialog.kt").forEach { path ->
            val text = File(source, path).readText()
            assertFalse("$path 仍直接探测或取消本机 ADB", Regex("LocalAdbRuntime\\.|LocalAdbInstaller\\.").containsMatchIn(text))
        }
    }

    @Test fun aboutIsTheOnlyInlineSelectorAndUsesGlobalGate() {
        val text = File(source, "ui/PrivilegeBackendChoicePanel.kt").readText()
        assertTrue("两项必须属于同一个单选组", text.contains("RadioGroup("))
        assertTrue(text.contains("MaterialRadioButton("))
        assertTrue("需要全局门禁状态，不能只看页面局部 busy", text.contains("PrivilegeRuntime.operationState"))
        assertFalse(text.contains("MaterialAlertDialogBuilder"))
        val about = File(source, "tools/AboutPage.kt").readText()
        assertTrue(about.contains("PrivilegeBackendChoicePanel(activity)"))
        assertTrue(about.contains("SettingsDisclosure(group, \"执行方式\", Glyph.TUNE"))
        listOf("ui/OnboardingDialog.kt", "tools/AutoScalePage.kt", "tools/ForceLandscapePage.kt",
            "tools/AdbInstallPage.kt", "tools/HudLyricsPage.kt", "tools/BackgroundBootPage.kt").forEach { path ->
            val page = File(source, path).readText()
            assertFalse("$path 仍有重复选择入口", page.contains("PrivilegeBackendChoicePanel"))
            if (path.startsWith("tools/")) {
                assertTrue(page.contains("twoPanePageRoot("))
            }
        }
        val onboarding = File(source, "ui/OnboardingDialog.kt").readText()
        assertTrue(onboarding.contains("PrivilegeBackendStatusPanel(activity)"))
        val statusPanel = File(source, "ui/PrivilegeBackendStatusPanel.kt")
        assertTrue("状态组件必须按全局选择检测", statusPanel.exists())
        assertTrue(statusPanel.readText().contains("PrivilegeRuntime.state(activity.applicationContext)"))
        assertTrue(statusPanel.readText().contains("可在「关于」更改"))
        assertFalse(statusPanel.readText().contains("RadioGroup"))
        assertFalse(onboarding.contains("ShizukuGateway.requestPermission"))
    }

    @Test fun privilegeStatusUsesOneStableRenderingPath() {
        val panel = File(source, "ui/PrivilegeBackendChoicePanel.kt").readText()
        val render = panel.substringAfter("private fun render()").substringBefore("private fun addAvailabilityAction(")
        assertTrue("完整状态详情由 render 写入", render.contains("detail.text = \"当前选择："))
        assertFalse("状态详情不能在周期刷新中重复淡出", panel.contains("detail.setTextAnimated("))
    }

    @Test fun localInstallPageRoutesProbesAndCancellationThroughTheSharedRuntime() {
        val page = File(source, "tools/AdbInstallPage.kt").readText()
        assertTrue(page.contains("PrivilegeRuntime.state("))
        assertFalse(page.contains("LocalAdbRuntime.probe("))
        assertTrue(page.contains("PrivilegeRuntime.cancelOperations()"))
    }

    @Test fun allLocalBusinessEntrypointsUseSelectedBackend() {
        listOf("landscape/LandscapeCompatController.kt", "mediacard/MediaCardPackageQuery.kt",
            "installer/SelfRelaunchHelper.kt", "update/UpdateManager.kt").forEach { path ->
            val text = File(source, path).readText()
            assertFalse("$path 绕过了全局执行方式", text.contains("LocalAdbRuntime.") || text.contains("LocalAdbInstaller.install("))
            assertTrue("$path 未接通路由", text.contains("PrivilegeRuntime.") || text.contains("ApkInstaller.installFile("))
        }
        val allowedLocal = setOf("adb/LocalAdbRuntime.kt", "adb/LocalAdbInstaller.kt", "autoscale/AutoScaleBridge.kt",
            "privilege/PrivilegeRuntime.kt", "installer/ApkInstaller.kt", "ui/LocalAdbConfigDialog.kt")
        val bypasses = source.walkTopDown().filter { it.extension == "kt" }.mapNotNull { file ->
            val path = file.relativeTo(source).invariantSeparatorsPath
            if (path in allowedLocal) return@mapNotNull null
            if (Regex("LocalAdbRuntime\\.|LocalAdbInstaller\\.").containsMatchIn(file.readText())) path else null
        }.toList()
        assertTrue("本机调用绕过路由：$bypasses", bypasses.isEmpty())
        assertTrue(File(source, "installer/ApkInstaller.kt").readText().contains("SelectedBackendInstall(PrivilegeOperationGate.process).install("))
        val landscape = File(source, "landscape/LandscapeCompatController.kt").readText()
        assertTrue(landscape.contains("PrivilegeOperation.LANDSCAPE"))
        assertTrue(landscape.contains("PrivilegeOperation.BOOT_RESTORE"))
        assertTrue(landscape.contains("runSessionInterruptible(appContext, operation)"))
        val media = File(source, "mediacard/MediaCardInstaller.kt").readText()
        assertTrue(media.contains("MediaCardInstallPolicy.withOperation("))
        assertFalse(media.contains("captureAcquisition("))
    }

    @Test fun migrationRunsBeforeAnyCapabilityInitializes() {
        val text = File(source, "ToolboxApplication.kt").readText()
        val migration = text.indexOf("PrivilegeRuntime.initialize(")
        assertTrue("启动遗漏迁移", migration >= 0)
        assertTrue("迁移晚于能力初始化", migration < text.indexOf("AutoScaleController."))
    }

    @Test fun hostTestsDoNotReadReleaseSigningMaterial() {
        val text = File("build.gradle.kts").readText()
        assertTrue(text.contains("if (releaseSigningRequested && signingFile.isFile)"))
        val signingDecision = text.substringAfter("val releaseSigningRequested =").substringBefore("val signingFile")
        assertTrue("仅编译 Release Kotlin 时不得读发行签名", signingDecision.contains("assembleRelease"))
        assertFalse(signingDecision.contains("contains(\"Release\""))
        assertFalse(signingDecision.contains("testReleaseUnitTest"))
    }

    @Test fun onlyOfficialReleasePackagesAreBuiltAndInstalled() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("applicationId = \"dev.deepal.toolbox\""))
        assertFalse(gradle.contains("applicationIdSuffix"))
        assertFalse(gradle.contains("create(\"lab\")"))
        assertTrue(gradle.contains("beforeVariants(selector().withBuildType(\"debug\"))"))
        assertTrue(gradle.contains("variant.enable = false"))
        val build = File("../../构建.ps1").readText()
        assertTrue(build.contains(":app:assembleRelease"))
        assertFalse(build.contains(":app:assembleDebug"))
        val emulator = File("../../scripts/verify-emulator.ps1").readText()
        val identityCheck = emulator.indexOf("-IdentityOnly")
        assertTrue(identityCheck >= 0 && identityCheck < emulator.indexOf("@('install', '-r'"))
    }

    @Test fun remoteAdbDoesNotDependOnSelectedBackend() {
        assertFalse(File(source, "adb/AdbInstaller.kt").readText().contains("PrivilegeRuntime"))
    }

    @Test fun labEnableRequiresAnExplicitCoexistenceConfirmationAndPackageVisibility() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("<package android:name=\"dev.deepal.toolbox\""))
        listOf("tools/AutoScalePage.kt", "tools/ForceLandscapePage.kt").forEach { path ->
            assertTrue("$path 缺少实验包启用确认", File(source, path).readText().contains("LabCoexistence.confirm("))
        }
    }

    @Test fun privilegeDiagnosticEventsShareTheAboutExportPath() {
        assertTrue(File(source, "privilege/PrivilegeBackendState.kt").readText().contains("ToolboxDiagnostics.event(\"privilege\""))
        val about = File(source, "tools/AboutPage.kt").readText()
        val activity = File(source, "MainActivity.kt").readText()
        assertTrue(about.contains("activity.exportDiagnostics"))
        assertTrue(activity.contains("ToolboxDiagnostics.export("))
        assertTrue(activity.contains("ToolboxDiagnostics.writeTo("))
        assertTrue(File(source, "diagnostics/Diagnostics.kt").readText().contains("readReportContent(directory,"))
    }
}
