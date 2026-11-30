package dev.deepal.toolbox.apk

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class ApkSigningServiceTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val manifest: ByteArray = readTestManifest()

    @Test
    fun signsApkAndKeepsUnrelatedEntries() {
        val source = File(temporary.root, "source.apk")
        val output = File(temporary.root, "signed.apk")
        val dex = ByteArray(300_000) { (it % 251).toByte() }
        val arsc = ByteArray(40) { (it + 1).toByte() }
        val service = "preserve me".toByteArray()
        buildApk(
            source,
            listOf(
                TestApkEntry("AndroidManifest.xml", manifest, stored = false),
                TestApkEntry("classes.dex", dex, stored = false),
                TestApkEntry("resources.arsc", arsc, stored = true),
                TestApkEntry("META-INF/services/example.Service", service, stored = false),
                TestApkEntry("META-INF/MANIFEST.MF", "old manifest".toByteArray(), stored = false),
                TestApkEntry("META-INF/OLD.SF", "old signature".toByteArray(), stored = false),
                TestApkEntry("META-INF/OLD.RSA", "old key".toByteArray(), stored = false)
            )
        )
        val sourceHash = source.readBytes().copyOf()

        val rewritten = BinaryManifest.setPackageName(manifest, "com.demo.target")
        val result = ApkSigningService.rewriteAndSign(source, output, rewritten, emptyList(), File(temporary.root, "keys"))

        assertTrue("输入 APK 被改动", sourceHash.contentEquals(source.readBytes()))
        assertEquals(64, result.certificateSha256.length)
        assertEquals("旧签名条目应为 3 个", 3, result.removedSignatures)
        assertEquals(
            LocalSigningKey.identity(File(temporary.root, "keys")).certificateSha256,
            result.certificateSha256
        )

        ZipFile(output).use { zip ->
            assertArrayEquals("新清单没有写入", rewritten, zip.read("AndroidManifest.xml"))
            assertEquals("com.demo.target", BinaryManifest.read(rewritten).packageName)
            assertArrayEquals("无关 DEX 被改动", dex, zip.read("classes.dex"))
            assertArrayEquals("resources.arsc 被改动", arsc, zip.read("resources.arsc"))
            assertArrayEquals("META-INF 非签名条目被丢弃", service, zip.read("META-INF/services/example.Service"))
            assertEquals("STORED 条目必须保持 STORED", ZipEntry.STORED, zip.getEntry("resources.arsc").method)
            assertNotNull(zip.getEntry("META-INF/MANIFEST.MF"))
            assertNotNull(zip.getEntry("META-INF/DEEPAL.SF"))
            assertNotNull(zip.getEntry("META-INF/DEEPAL.RSA"))
            assertNull("旧 .SF 未移除", zip.getEntry("META-INF/OLD.SF"))
            assertNull("旧 .RSA 未移除", zip.getEntry("META-INF/OLD.RSA"))
            assertTrue(
                "v1 清单缺少 v2 剥离保护",
                String(zip.read("META-INF/DEEPAL.SF"), Charsets.UTF_8).contains("X-Android-APK-Signed: 2")
            )
        }

        val outputBytes = output.readBytes()
        assertTrue("输出缺少 APK Sig Block 42", String(outputBytes, Charsets.ISO_8859_1).contains("APK Sig Block 42"))
        val stored = entries(outputBytes).map { it.name to it.dataOffset }
        val arscOffset = stored.first { it.first == "resources.arsc" }.second
        assertEquals("STORED 条目没有 4 字节对齐", 0L, arscOffset % 4)
    }

    @Test
    fun replacesAndAddsPayloads() {
        val source = File(temporary.root, "payload-source.apk")
        buildApk(
            source,
            listOf(
                TestApkEntry("AndroidManifest.xml", manifest, stored = false),
                TestApkEntry("assets/runtime.dex", "old dex".toByteArray(), stored = false)
            )
        )
        val replacement = ByteArray(4096) { (it % 97).toByte() }
        val hash = "abc123".toByteArray()
        val output = File(temporary.root, "payload-signed.apk")
        val keyDirectory = File(temporary.root, "keys")
        ApkSigningService.rewriteAndSign(
            source, output, manifest,
            listOf(
                ApkPayloadChange("assets/runtime.dex", replacement, replaceExisting = true),
                ApkPayloadChange("assets/runtime.sha256", hash)
            ),
            keyDirectory
        )
        ZipFile(output).use { zip ->
            assertArrayEquals("替换成员没有写入", replacement, zip.read("assets/runtime.dex"))
            assertArrayEquals("新增成员没有写入", hash, zip.read("assets/runtime.sha256"))
        }

        expectArgument("新增成员与源包同名却未声明替换") {
            ApkSigningService.rewriteAndSign(
                source, File(temporary.root, "collision.apk"), manifest,
                listOf(ApkPayloadChange("assets/runtime.dex", replacement)), keyDirectory
            )
        }
        expectArgument("声明替换但成员不存在") {
            ApkSigningService.rewriteAndSign(
                source, File(temporary.root, "missing.apk"), manifest,
                listOf(ApkPayloadChange("assets/missing.dex", replacement, replaceExisting = true)), keyDirectory
            )
        }
        expectArgument("重复成员请求") {
            ApkSigningService.rewriteAndSign(
                source, File(temporary.root, "duplicate.apk"), manifest,
                listOf(
                    ApkPayloadChange("assets/new.dex", replacement),
                    ApkPayloadChange("assets/new.dex", replacement)
                ),
                keyDirectory
            )
        }
        expectArgument("不安全的成员路径") {
            ApkSigningService.rewriteAndSign(
                source, File(temporary.root, "escape.apk"), manifest,
                listOf(ApkPayloadChange("../escape", replacement)), keyDirectory
            )
        }
        expectArgument("不允许把清单当 payload") {
            ApkSigningService.rewriteAndSign(
                source, File(temporary.root, "manifest-payload.apk"), manifest,
                listOf(ApkPayloadChange("AndroidManifest.xml", replacement)), keyDirectory
            )
        }
    }

    @Test
    fun alignsUncompressedNativeLibraries() {
        val source = File(temporary.root, "so-source.apk")
        val library = ByteArray(1234) { (it % 31).toByte() }
        buildApk(
            source,
            listOf(
                TestApkEntry("AndroidManifest.xml", manifest, stored = false),
                TestApkEntry("classes.dex", ByteArray(1000) { 7 }, stored = false),
                TestApkEntry("lib/arm64-v8a/libtest.so", library, stored = true)
            )
        )
        val output = File(temporary.root, "so-signed.apk")
        ApkSigningService.rewriteAndSign(source, output, manifest, emptyList(), File(temporary.root, "keys"))
        ZipFile(output).use { zip -> assertArrayEquals(library, zip.read("lib/arm64-v8a/libtest.so")) }
        val dataOffset = entries(output.readBytes()).first { it.name == "lib/arm64-v8a/libtest.so" }.dataOffset
        assertEquals("未压缩 .so 必须 16384 字节对齐", 0L, dataOffset % 16384)
    }

    @Test
    fun rejectsApkWithoutManifest() {
        val source = File(temporary.root, "no-manifest.apk")
        buildApk(source, listOf(TestApkEntry("classes.dex", ByteArray(64), stored = false)))
        try {
            ApkSigningService.rewriteAndSign(source, File(temporary.root, "out.apk"), manifest, emptyList(), File(temporary.root, "keys"))
            fail("缺少清单的 APK 被接受")
        } catch (expected: java.io.IOException) {
            assertTrue(expected.message.orEmpty().contains("AndroidManifest.xml"))
        }
    }

    private fun expectArgument(message: String, block: () -> Unit) {
        try {
            block()
            fail(message)
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }

    private fun buildApk(file: File, entries: List<TestApkEntry>) = writeTestApk(file, entries)

    private fun ZipFile.read(name: String): ByteArray =
        checkNotNull(getEntry(name)) { "缺少条目：$name" }.let { entry -> getInputStream(entry).use { it.readBytes() } }

    private class CentralEntry(val name: String, val dataOffset: Long)

    private fun entries(bytes: ByteArray): List<CentralEntry> {
        val eocd = (bytes.size - 22 downTo 0).first { u32(bytes, it) == 0x06054b50L }
        val count = u16(bytes, eocd + 10)
        var at = u32(bytes, eocd + 16).toInt()
        val result = ArrayList<CentralEntry>(count)
        repeat(count) {
            check(u32(bytes, at) == 0x02014b50L) { "中央目录损坏" }
            val nameLength = u16(bytes, at + 28)
            val extraLength = u16(bytes, at + 30)
            val commentLength = u16(bytes, at + 32)
            val localOffset = u32(bytes, at + 42).toInt()
            val name = String(bytes, at + 46, nameLength, Charsets.UTF_8)
            val localNameLength = u16(bytes, localOffset + 26)
            val localExtraLength = u16(bytes, localOffset + 28)
            result.add(
                CentralEntry(
                    name,
                    localOffset + 30L + localNameLength + localExtraLength
                )
            )
            at += 46 + nameLength + extraLength + commentLength
        }
        return result
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        ByteBuffer.wrap(bytes, at, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF

    private fun u32(bytes: ByteArray, at: Int): Long =
        ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
}
