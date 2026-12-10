package dev.deepal.toolbox.mediacard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import dev.deepal.toolbox.apk.BinaryManifest

class MediaCardAssetsTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun templateHashFileMatchesBundledTemplate() {
        val dir = resolveAssetsDir()
        val bytes = File(dir, "template.apk").readBytes()
        val expected = File(dir, "template.sha256").readText().trim()
        assertEquals(64, expected.length)
        assertTrue("SHA256 必须是小写十六进制", expected.matches(Regex("[0-9a-f]{64}")))
        assertEquals(expected, sha256(bytes))
    }

    @Test
    fun slotsJsonMatchesCompiledSlotsAndTemplateIdentity() {
        val dir = resolveAssetsDir()
        val raw = File(dir, "slots.json").readText(Charsets.UTF_8)
        val parsed = MediaCardSlots.parse(raw)
        assertEquals(26, parsed.size)
        assertEquals(MediaCardSlots.ALL, parsed)
        assertEquals(26, parsed.map { it.packageName }.distinct().size)
        assertTrue(parsed.any { it.packageName == "com.ximalaya.ting.android.car" })
        assertTrue(parsed.any { it.packageName == "com.qiwu.story" })
        assertTrue(parsed.none { it.packageName == MediaCardSlots.TEMPLATE_PACKAGE })
    }

    @Test
    fun slotsNeverUsePackageNameAsTitle() {
        val parsed = MediaCardSlots.parse(
            File(resolveAssetsDir(), "slots.json").readText(Charsets.UTF_8)
        )
        assertTrue("槽位标题不能为空", parsed.none { it.label.isBlank() })
        assertTrue(
            "槽位标题不能等于包名：${parsed.filter { it.label == it.packageName }.map { it.packageName }}",
            parsed.none { it.label == it.packageName }
        )
    }

    @Test
    fun templateApkKeepsPlaceholderPackageFixedAuthorityAndNoLauncherEntry() {
        val template = File(resolveAssetsDir(), "template.apk")
        ZipFile(template).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
            assertNotNull("模板 APK 缺少 AndroidManifest.xml", entry)
            val manifest = zip.getInputStream(entry).use { it.readBytes() }
            val info = BinaryManifest.read(manifest)
            assertEquals(MediaCardSlots.TEMPLATE_PACKAGE, info.packageName)
            assertEquals(listOf(MediaCardSlots.AUTHORITY), info.providerAuthorities)
            assertEquals(0, info.launcherActivityCount)
        }
    }

    @Test
    fun manifestQueriesCoverEverySlotAndTemplatePackage() {
        val manifest = resolveManifestFile().readText(Charsets.UTF_8)
        val queries = manifest.substringAfter("<queries>", "").substringBefore("</queries>")
        assertTrue("Manifest 缺少 <queries>，卡片槽位包会因包可见性查不到", queries.isNotBlank())
        val declared = Regex("<package\\s+android:name=\"([^\"]+)\"")
            .findAll(queries)
            .map { it.groupValues[1] }
            .toSet()
        val expected = MediaCardSlots.ALL.map { it.packageName } + MediaCardSlots.TEMPLATE_PACKAGE
        expected.forEach { packageName ->
            assertTrue("Manifest <queries> 缺少 $packageName", packageName in declared)
        }
        assertTrue(
            "手机端伴侣需要读取本机已装应用列表",
            manifest.contains("android.permission.QUERY_ALL_PACKAGES")
        )
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun resolveManifestFile(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var current: File? = start
        repeat(6) {
            val base = current ?: return@repeat
            val candidates = listOf(
                File(base, "src/main/AndroidManifest.xml"),
                File(base, "app/src/main/AndroidManifest.xml"),
                File(base, "android/app/src/main/AndroidManifest.xml")
            )
            candidates.firstOrNull { it.isFile }?.let { return it }
            current = base.parentFile
        }
        throw AssertionError("找不到 AndroidManifest.xml（当前工作目录：$start）")
    }

    private fun resolveAssetsDir(): File {
        val start = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var current: File? = start
        repeat(6) {
            val base = current ?: return@repeat
            val candidates = listOf(
                File(base, "src/main/assets/bridge"),
                File(base, "app/src/main/assets/bridge"),
                File(base, "android/app/src/main/assets/bridge")
            )
            candidates.firstOrNull { it.isDirectory }?.let { return it }
            current = base.parentFile
        }
        throw AssertionError("找不到 assets/bridge 目录（当前工作目录：$start）")
    }
}
