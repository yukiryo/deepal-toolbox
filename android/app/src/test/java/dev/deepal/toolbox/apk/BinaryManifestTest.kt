package dev.deepal.toolbox.apk

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 测试用清单是 `aapt2 link` 真实产出的二进制 AXML（包名 com.demo.template、versionCode 7、
 * versionName 1.2.3、两个 activity），不是手写字节，确保解析真实 aapt2 结构。
 */
class BinaryManifestTest {
    private val manifest: ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/template-manifest.bin")) { "缺少清单测试资源" }.use { it.readBytes() }

    @Test
    fun readsPackageVersionAndActivityCount() {
        val info = BinaryManifest.read(manifest)
        assertEquals("com.demo.template", info.packageName)
        assertEquals("1.2.3", info.versionName)
        assertEquals(7L, info.versionCode)
        assertEquals(2, info.activityCount)
    }

    @Test
    fun setPackageNameOnlyRewritesPackageAttribute() {
        val changed = BinaryManifest.setPackageName(manifest, "com.demo.target")

        val info = BinaryManifest.read(changed)
        assertEquals("com.demo.target", info.packageName)
        assertEquals("1.2.3", info.versionName)
        assertEquals(7L, info.versionCode)
        assertEquals(2, info.activityCount)

        assertEquals("清单总长度字段必须自洽", changed.size, ByteBuffer.wrap(changed, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(0x0003, ByteBuffer.wrap(changed, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())
        // 字符串池只追加不重排，新包名进池后清单必然变长，旧索引含义不变。
        assertTrue(changed.size > manifest.size)
        assertFalse(changed.contentEquals(manifest))

        // 幂等：目标包名已在池里时再改一次，字节不再变化。
        assertArrayEquals(changed, BinaryManifest.setPackageName(changed, "com.demo.target"))

        // 再改回原包名也能回到可读状态（旧包名字符串仍在池里）。
        assertEquals("com.demo.template", BinaryManifest.read(BinaryManifest.setPackageName(changed, "com.demo.template")).packageName)
    }

    @Test
    fun setPackageNameRejectsInvalidTarget() {
        for (invalid in listOf("", "targetpackage", "com..demo", "1com.demo", "com.demo-target", "com.demo.")) {
            try {
                BinaryManifest.setPackageName(manifest, invalid)
                fail("非法包名被接受：$invalid")
            } catch (expected: BinaryManifestException) {
                assertTrue(expected.message.orEmpty().contains("包名"))
            }
        }
    }

    @Test
    fun rejectsNonBinaryManifest() {
        val text = "<?xml version=\"1.0\"?><manifest package=\"com.demo.template\"/>".toByteArray()
        try {
            BinaryManifest.read(text)
            fail("文本 XML 被当作二进制清单接受")
        } catch (expected: BinaryManifestException) {
            assertTrue(expected.message.orEmpty().contains("二进制清单"))
        }
    }

    @Test
    fun rejectsTruncatedManifest() {
        try {
            BinaryManifest.read(manifest.copyOfRange(0, manifest.size - 8))
            fail("截断的清单被接受")
        } catch (expected: BinaryManifestException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun enableL06SplitAddsResizableAndMetadataIdempotently() {
        val before = BinaryManifest.read(manifest)
        assertFalse(before.isSplitApk)
        assertEquals(0, before.configuredActivityCount)

        val first = BinaryManifest.enableL06Split(manifest)
        assertTrue(first.changes.isNotEmpty())
        assertEquals(first.bytes.size, ByteBuffer.wrap(first.bytes, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(0x0003, ByteBuffer.wrap(first.bytes, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())

        val after = BinaryManifest.read(first.bytes)
        assertEquals(before.packageName, after.packageName)
        assertEquals(before.versionName, after.versionName)
        assertEquals(before.versionCode, after.versionCode)
        assertEquals(before.activityCount, after.activityCount)
        assertEquals(before.activityCount, after.configuredActivityCount)

        // 幂等：再次执行不应产生新改动，输出字节保持一致。
        val second = BinaryManifest.enableL06Split(first.bytes)
        assertTrue(second.changes.isEmpty())
        assertArrayEquals(first.bytes, second.bytes)

        // 改写分屏后再改包名，分屏配置与包名应同时保留。
        val renamed = BinaryManifest.setPackageName(first.bytes, "com.demo.split")
        val renamedInfo = BinaryManifest.read(renamed)
        assertEquals("com.demo.split", renamedInfo.packageName)
        assertEquals(before.activityCount, renamedInfo.configuredActivityCount)
    }
}
