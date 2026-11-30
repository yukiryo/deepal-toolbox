package dev.deepal.toolbox.apk

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal class TestApkEntry(val name: String, val bytes: ByteArray, val stored: Boolean = false)

/** 宿主测试用：按测试数据生成普通 ZIP（等同无签名 APK）。 */
internal fun writeTestApk(file: File, entries: List<TestApkEntry>) {
    ZipOutputStream(file.outputStream()).use { zip ->
        for (entry in entries) {
            val item = ZipEntry(entry.name).apply {
                time = 0L
                if (entry.stored) {
                    method = ZipEntry.STORED
                    size = entry.bytes.size.toLong()
                    compressedSize = entry.bytes.size.toLong()
                    crc = CRC32().apply { update(entry.bytes) }.value
                }
            }
            zip.putNextEntry(item)
            zip.write(entry.bytes)
            zip.closeEntry()
        }
    }
}

/** `aapt2 link` 产出的真实二进制清单（com.demo.template / 1.2.3 / versionCode 7 / 两个 activity）。 */
internal fun readTestManifest(): ByteArray =
    checkNotNull(TestApkEntry::class.java.getResourceAsStream("/template-manifest.bin")) { "缺少清单测试资源" }
        .use { it.readBytes() }
