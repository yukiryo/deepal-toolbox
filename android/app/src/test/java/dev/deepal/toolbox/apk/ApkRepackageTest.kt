package dev.deepal.toolbox.apk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

class ApkRepackageTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val manifest: ByteArray = readTestManifest()

    @Test
    fun repackagesTemplateToTargetPackage() {
        val template = File(temporary.root, "template.apk")
        val dex = ByteArray(2048) { (it % 13).toByte() }
        writeTestApk(
            template,
            listOf(
                TestApkEntry("AndroidManifest.xml", manifest),
                TestApkEntry("classes.dex", dex),
                TestApkEntry("resources.arsc", ByteArray(16) { 3 }, stored = true)
            )
        )
        val output = File(temporary.root, "bridgecheck.apk")
        val keyDirectory = File(temporary.root, "keys")

        val result = ApkModifier.repackageCore(template, "com.demo.bridgecheck", output, keyDirectory)

        assertEquals("com.demo.template", result.templatePackage)
        assertEquals("com.demo.bridgecheck", result.targetPackage)
        assertEquals(64, result.certificateSha256.length)
        assertTrue(output.isFile)
        ZipFile(output).use { zip ->
            val info = BinaryManifest.read(zip.getInputStream(zip.getEntry("AndroidManifest.xml")).use { it.readBytes() })
            assertEquals("com.demo.bridgecheck", info.packageName)
            assertEquals(2, info.activityCount)
            assertArrayEquals(dex, zip.getInputStream(zip.getEntry("classes.dex")).use { it.readBytes() })
            assertNotNull(zip.getEntry("META-INF/DEEPAL.RSA"))
        }
    }

    @Test
    fun repackageRejectsBadTargetAndSelfOverwrite() {
        val template = File(temporary.root, "template.apk")
        writeTestApk(template, listOf(TestApkEntry("AndroidManifest.xml", manifest)))
        val keys = File(temporary.root, "keys")
        try {
            ApkModifier.repackageCore(template, "not-a-package", File(temporary.root, "out.apk"), keys)
            fail("非法包名被接受")
        } catch (expected: BinaryManifestException) {
            assertTrue(expected.message.orEmpty().contains("包名"))
        }
        try {
            ApkModifier.repackageCore(template, "com.demo.target", template, keys)
            fail("允许覆盖模板 APK")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("覆盖"))
        }
        try {
            ApkModifier.repackageCore(File(temporary.root, "missing.apk"), "com.demo.target", File(temporary.root, "out.apk"), keys)
            fail("模板不存在却继续")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("模板"))
        }
    }
}
