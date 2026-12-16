package dev.deepal.toolbox.apk

import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.tools.ApkModifyFailedException
import dev.deepal.toolbox.tools.executeSaveAndModify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

class ApkArchiveTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val manifest: ByteArray = readTestManifest()

    @Test
    fun readsAndSignsStoredDeflateEmptyAndBothDataDescriptorFormatsIncludingCrcMatchingDdSignature() {
        val source = File(temporary.root, "dd-formats.apk")
        val output = File(temporary.root, "dd-signed.apk")
        val crcMatchesDdSigPayload = payloadWithCrc32(0x08074b50L)
        assertEquals(0x08074b50L, crc32Of(crcMatchesDdSigPayload))

        val storedBytes = ByteArray(1500) { (it % 73).toByte() }
        val deflateBytes = ByteArray(5000) { (it % 29).toByte() }
        val dd12Bytes = "twelve-byte-dd-content".toByteArray()
        val dd16Bytes = "sixteen-byte-dd-with-signature".toByteArray()

        writeCustomZip(
            source,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("resources.arsc", storedBytes, method = 0),
                RawEntrySpec("classes.dex", deflateBytes, method = 8),
                RawEntrySpec("assets/empty-stored.bin", ByteArray(0), method = 0),
                RawEntrySpec("assets/empty-deflate.bin", ByteArray(0), method = 8),
                RawEntrySpec("assets/dd12.txt", dd12Bytes, method = 8, ddMode = DdMode.NO_SIG_12),
                RawEntrySpec("assets/dd16.txt", dd16Bytes, method = 8, ddMode = DdMode.SIG_16),
                RawEntrySpec("assets/dd-crc-sig.bin", crcMatchesDdSigPayload, method = 8, ddMode = DdMode.NO_SIG_12)
            )
        )

        val inspection = ApkModifier.inspectCore(source)
        assertEquals(8, inspection.entries)
        assertEquals(manifest.size, inspection.manifestBytes)
        assertEquals(0, inspection.normalizedLfhEntries)

        val keys = File(temporary.root, "keys")
        val signed = ApkSigningService.rewriteAndSign(source, output, manifest, emptyList(), keys)
        assertEquals(0, signed.normalizedLfhEntries)

        ZipFile(output).use { zip ->
            assertArrayEquals(manifest, zip.readBytes("AndroidManifest.xml"))
            assertArrayEquals(storedBytes, zip.readBytes("resources.arsc"))
            assertArrayEquals(deflateBytes, zip.readBytes("classes.dex"))
            assertArrayEquals(ByteArray(0), zip.readBytes("assets/empty-stored.bin"))
            assertArrayEquals(ByteArray(0), zip.readBytes("assets/empty-deflate.bin"))
            assertArrayEquals(dd12Bytes, zip.readBytes("assets/dd12.txt"))
            assertArrayEquals(dd16Bytes, zip.readBytes("assets/dd16.txt"))
            assertArrayEquals(crcMatchesDdSigPayload, zip.readBytes("assets/dd-crc-sig.bin"))
        }
    }

    @Test
    fun normalizesDirtyLfhMetadataWhenCdMatchesActualPayload() {
        val source = File(temporary.root, "dirty-lfh.apk")
        val output = File(temporary.root, "normalized.apk")
        val dex = ByteArray(4096) { (it % 101).toByte() }
        writeCustomZip(
            source,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(
                    name = "classes.dex",
                    bytes = dex,
                    method = 8,
                    lfhCrcOverride = 0x1b0ebcd0L,
                    lfhCompSizeOverride = 999L,
                    lfhUncompSizeOverride = 8888L
                )
            )
        )

        val inspection = ApkModifier.inspectCore(source)
        assertEquals(1, inspection.normalizedLfhEntries)

        val signed = ApkSigningService.rewriteAndSign(source, output, manifest, emptyList(), File(temporary.root, "keys"))
        assertEquals(1, signed.normalizedLfhEntries)

        val reinspected = ApkModifier.inspectCore(output)
        assertEquals(0, reinspected.normalizedLfhEntries)
        RandomAccessFile(output, "r").use { raf ->
            val archive = ApkArchive.read(raf)
            assertEquals(0, archive.normalizedLfhCount)
            val dexEntry = archive.entries.first { it.name == "classes.dex" }
            assertEquals(dexEntry.crc32, dexEntry.lfhCrc32)
            assertEquals(dexEntry.compressedSize, dexEntry.lfhCompressedSize)
            assertEquals(dexEntry.uncompressedSize, dexEntry.lfhUncompressedSize)
        }
        ZipFile(output).use { zip ->
            assertArrayEquals(dex, zip.readBytes("classes.dex"))
        }
    }

    @Test
    fun ignoresCorruptedOldSignatureEntriesAndKeepsNonSignatureMetaInfChecked() {
        val source = File(temporary.root, "old-sig-corrupt.apk")
        val output = File(temporary.root, "resigned.apk")
        val serviceBytes = "service-provider".toByteArray()
        writeCustomZip(
            source,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("META-INF/services/demo.Service", serviceBytes, method = 8),
                RawEntrySpec("META-INF/MANIFEST.MF", "old-mf".toByteArray(), method = 8, corruptFirstPayloadByte = true),
                RawEntrySpec("META-INF/OLD.SF", "old-sf".toByteArray(), method = 8, corruptFirstPayloadByte = true),
                RawEntrySpec("META-INF/OLD.RSA", "old-rsa".toByteArray(), method = 0, corruptFirstPayloadByte = true)
            )
        )

        val inspection = ApkModifier.inspectCore(source)
        assertEquals(5, inspection.entries)

        val result = ApkSigningService.rewriteAndSign(source, output, manifest, emptyList(), File(temporary.root, "keys"))
        assertEquals(3, result.removedSignatures)
        ZipFile(output).use { zip ->
            assertArrayEquals(serviceBytes, zip.readBytes("META-INF/services/demo.Service"))
        }

        // META-INF 子目录非签名成员损坏仍须拒绝
        val badService = File(temporary.root, "bad-service.apk")
        writeCustomZip(
            badService,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("META-INF/services/demo.Service", serviceBytes, method = 0, corruptFirstPayloadByte = true)
            )
        )
        val error = expectArchiveError(ApkArchiveReason.CRC_MISMATCH) {
            ApkModifier.inspectCore(badService)
        }
        assertEquals("meta", error.detail.entryKind)
    }

    @Test
    fun rejectsActualCrcMismatchFakeCrcSizeMismatchAndDescriptorMismatchWithoutLeavingOutput() {
        val keys = File(temporary.root, "keys")

        // 1) 真实 STORED 数据坏字节（actual CRC != CD CRC）
        val badStored = File(temporary.root, "bad-stored.apk")
        writeCustomZip(
            badStored,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("assets/data.bin", "payload-content".toByteArray(), method = 0, corruptFirstPayloadByte = true)
            )
        )
        val badStoredHash = badStored.readBytes()
        val storedOut = File(temporary.root, "stored-out.apk")
        val err1 = expectArchiveError(ApkArchiveReason.CRC_MISMATCH) {
            ApkModifier.inspectCore(badStored)
        }
        assertEquals(ApkArchiveStage.VERIFY_CRC, err1.detail.stage)
        assertTrue(err1.detail.cdCrc != err1.detail.actualCrc)
        expectArchiveError(ApkArchiveReason.CRC_MISMATCH) {
            ApkSigningService.rewriteAndSign(badStored, storedOut, manifest, emptyList(), keys)
        }
        assertFalse(storedOut.exists())
        assertArrayEquals(badStoredHash, badStored.readBytes())

        // 2) LFH 与 CD 同填一致的假 CRC（deflate 流可正常解压，仍拒绝）
        val fakeCrc = File(temporary.root, "fake-crc.apk")
        writeCustomZip(
            fakeCrc,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(
                    name = "classes.dex",
                    bytes = ByteArray(2048) { (it % 41).toByte() },
                    method = 8,
                    cdCrcOverride = 0x1b0ebcd0L,
                    lfhCrcOverride = 0x1b0ebcd0L
                )
            )
        )
        val fakeErr = expectArchiveError(ApkArchiveReason.CRC_MISMATCH) {
            ApkModifier.inspectCore(fakeCrc)
        }
        assertEquals(0x1b0ebcd0L, fakeErr.detail.cdCrc)
        assertEquals("actual_cd_crc", fakeErr.detail.mismatchKind)
        val fakeOut = File(temporary.root, "fake-out.apk")
        expectArchiveError(ApkArchiveReason.CRC_MISMATCH) {
            ApkSigningService.rewriteAndSign(fakeCrc, fakeOut, manifest, emptyList(), keys)
        }
        assertFalse(fakeOut.exists())

        // 3a) 解压实际长度大于 CD 声明
        val badSize = File(temporary.root, "bad-size.apk")
        writeCustomZip(
            badSize,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(
                    name = "assets/size-mismatch.bin",
                    bytes = ByteArray(500) { 9 },
                    method = 8,
                    cdUncompSizeOverride = 400L,
                    lfhUncompSizeOverride = 400L
                )
            )
        )
        expectArchiveError(ApkArchiveReason.SIZE_MISMATCH) {
            ApkModifier.inspectCore(badSize)
        }

        // 3b) 解压实际长度小于 CD 声明（终态 SIZE_MISMATCH）
        val underSize = File(temporary.root, "under-size.apk")
        writeCustomZip(
            underSize,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(
                    name = "assets/under-size.bin",
                    bytes = ByteArray(300) { 7 },
                    method = 8,
                    cdUncompSizeOverride = 500L,
                    lfhUncompSizeOverride = 500L
                )
            )
        )
        val underErr = expectArchiveError(ApkArchiveReason.SIZE_MISMATCH) {
            ApkModifier.inspectCore(underSize)
        }
        assertEquals(ApkArchiveStage.VERIFY_CRC, underErr.detail.stage)
        assertEquals(300L, underErr.detail.actualSize)

        // 4) Data Descriptor 的 CRC 与 CD 不一致
        val badDd = File(temporary.root, "bad-dd.apk")
        writeCustomZip(
            badDd,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(
                    name = "assets/bad-dd.bin",
                    bytes = "hello-dd".toByteArray(),
                    method = 8,
                    ddMode = DdMode.SIG_16,
                    ddCrcOverride = 0xdeadbeefL
                )
            )
        )
        val ddErr = expectArchiveError(ApkArchiveReason.DESCRIPTOR_MISMATCH) {
            ApkModifier.inspectCore(badDd)
        }
        assertEquals(ApkArchiveStage.READ_DESCRIPTOR, ddErr.detail.stage)
        assertEquals(0xdeadbeefL, ddErr.detail.ddCrc)
    }

    @Test
    fun enforcesSecurityBoundariesAndFormatLimits() {
        // 重复条目
        val dup = File(temporary.root, "dup.apk")
        writeCustomZip(
            dup,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("assets/a.txt", "1".toByteArray(), method = 0),
                RawEntrySpec("assets/a.txt", "2".toByteArray(), method = 0)
            )
        )
        expectArchiveError(ApkArchiveReason.DUPLICATE_ENTRY) { ApkModifier.inspectCore(dup) }

        // 不安全路径
        for (badName in listOf("../escape.txt", "/abs.txt", "a\\b.txt", "a//b.txt", "bad\u0001name")) {
            val f = File(temporary.root, "unsafe-${badName.hashCode()}.apk")
            writeCustomZip(
                f,
                listOf(
                    RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                    RawEntrySpec(badName, "x".toByteArray(), method = 0)
                )
            )
            expectArchiveError(ApkArchiveReason.UNSAFE_PATH) { ApkModifier.inspectCore(f) }
        }

        // 未知压缩方法（9）与加密位（bit 0）
        val badMethod = File(temporary.root, "bad-method.apk")
        writeCustomZip(
            badMethod,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("assets/a", "abc".toByteArray(), method = 9)
            )
        )
        expectArchiveError(ApkArchiveReason.UNSUPPORTED_FORMAT) { ApkModifier.inspectCore(badMethod) }

        val encrypted = File(temporary.root, "encrypted.apk")
        writeCustomZip(
            encrypted,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("assets/a", "abc".toByteArray(), method = 0, extraFlags = 0x0001)
            )
        )
        expectArchiveError(ApkArchiveReason.UNSUPPORTED_FORMAT) { ApkModifier.inspectCore(encrypted) }

        // 高字节版本 0x0314 仍允许（低字节 20），低字节 45（ZIP64）必须拒绝
        val unixVer = File(temporary.root, "ver-0314.apk")
        writeCustomZip(
            unixVer,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8, versionNeeded = 0x0314))
        )
        assertEquals(1, ApkModifier.inspectCore(unixVer).entries)

        val highVer = File(temporary.root, "ver-45.apk")
        writeCustomZip(
            highVer,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8, versionNeeded = 45))
        )
        expectArchiveError(ApkArchiveReason.UNSUPPORTED_FORMAT) { ApkModifier.inspectCore(highVer) }

        // ZIP64 extra (type=1) 必须拒绝
        val zip64Extra = ByteArray(12).apply {
            w16(this, 0, 1)
            w16(this, 2, 8)
        }
        val zip64File = File(temporary.root, "zip64-extra.apk")
        writeCustomZip(
            zip64File,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8, localExtra = zip64Extra))
        )
        expectArchiveError(ApkArchiveReason.UNSUPPORTED_FORMAT) { ApkModifier.inspectCore(zip64File) }

        // 6a) LFH 偏移指向前一成员导致名字不一致
        val wrongOffset = File(temporary.root, "wrong-offset.apk")
        writeCustomZip(
            wrongOffset,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("assets/first.bin", ByteArray(64) { 1 }, method = 0),
                RawEntrySpec("assets/second.bin", ByteArray(64) { 2 }, method = 0)
            )
        )
        corruptSecondEntryLocalOffsetToFirst(wrongOffset)
        val nameErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) { ApkModifier.inspectCore(wrongOffset) }
        assertEquals(ApkArchiveStage.READ_LFH, nameErr.detail.stage)
        assertEquals("lfh_name_mismatch", nameErr.detail.mismatchKind)

        // 6b) 真正的区间重叠：两个条目各自 LFH/名字/数据均合法，但条目 B 落在条目 A 数据内部
        val realOverlap = File(temporary.root, "real-overlap.apk")
        writeOverlappingTwoValidEntriesZip(realOverlap, manifest)
        val overlapErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) { ApkModifier.inspectCore(realOverlap) }
        assertEquals(ApkArchiveStage.READ_CD, overlapErr.detail.stage)
        assertEquals("entry_overlap", overlapErr.detail.mismatchKind)

        // 6c) CD ZIP64 extra、非法 UTF-8、LFH flags 不一致、双侧 count 一致但 CD 实际记录不足
        val cdZip64 = File(temporary.root, "cd-zip64.apk")
        writeCustomZip(
            cdZip64,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8, cdExtra = zip64Extra))
        )
        val cdZip64Err = expectArchiveError(ApkArchiveReason.UNSUPPORTED_FORMAT) { ApkModifier.inspectCore(cdZip64) }
        assertEquals(ApkArchiveStage.READ_CD, cdZip64Err.detail.stage)

        val badUtf8 = File(temporary.root, "bad-utf8.apk")
        writeCustomZip(
            badUtf8,
            listOf(
                RawEntrySpec(
                    name = "assets/x",
                    nameBytesOverride = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41),
                    bytes = ByteArray(4),
                    method = 0
                )
            )
        )
        val utf8Err = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) { ApkModifier.inspectCore(badUtf8) }
        assertEquals(ApkArchiveStage.READ_CD, utf8Err.detail.stage)

        val lfhFlagsMismatch = File(temporary.root, "lfh-flags-mismatch.apk")
        writeCustomZip(
            lfhFlagsMismatch,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8, lfhFlagsOverride = 0x0000))
        )
        val lfhFlagErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) {
            ApkModifier.inspectCore(lfhFlagsMismatch)
        }
        assertEquals(ApkArchiveStage.READ_LFH, lfhFlagErr.detail.stage)
        assertEquals("lfh_flags_or_method", lfhFlagErr.detail.mismatchKind)

        val mismatchedBothCounts = File(temporary.root, "both-counts-wrong.apk")
        writeCustomZip(mismatchedBothCounts, listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8)))
        patchEocdU16(mismatchedBothCounts, offsetFromEocd = 8, value = 2)
        patchEocdU16(mismatchedBothCounts, offsetFromEocd = 10, value = 2)
        val countErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) {
            ApkModifier.inspectCore(mismatchedBothCounts)
        }
        assertEquals(ApkArchiveStage.READ_CD, countErr.detail.stage)

        // 分卷标记、错误 CD 计数与截断文件
        val splitDisk = File(temporary.root, "split-disk.apk")
        writeCustomZip(splitDisk, listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8)))
        patchEocdU16(splitDisk, offsetFromEocd = 4, value = 1)
        expectArchiveError(ApkArchiveReason.UNSUPPORTED_FORMAT) { ApkModifier.inspectCore(splitDisk) }

        val badCdCount = File(temporary.root, "bad-cd-count.apk")
        writeCustomZip(badCdCount, listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8)))
        patchEocdU16(badCdCount, offsetFromEocd = 10, value = 2)
        expectArchiveError(ApkArchiveReason.UNSUPPORTED_FORMAT) { ApkModifier.inspectCore(badCdCount) }

        val truncated = File(temporary.root, "truncated.apk")
        truncated.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        expectArchiveError(ApkArchiveReason.INVALID_ZIP) { ApkModifier.inspectCore(truncated) }
    }

    @Test
    fun preservesUnknownExtraZeroPaddingAndRespectsSigningBlockBoundary() {
        val source = File(temporary.root, "extra-and-sigblock.apk")
        val output = File(temporary.root, "extra-signed.apk")
        val unknownExtra = ByteArray(10).apply {
            w16(this, 0, 0xCAFE)
            w16(this, 2, 2)
            this[4] = 0x11
            this[5] = 0x22
            // 末尾 4 个 0 字节（旧版 zipalign 遗留填充）
        }
        val soBytes = ByteArray(256) { (it % 19).toByte() }
        writeCustomZip(
            source,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("lib/arm64-v8a/libdemo.so", soBytes, method = 0, localExtra = unknownExtra)
            ),
            signingBlockSpec = SigningBlockSpec.VALID
        )

        val inspection = ApkModifier.inspectCore(source)
        assertEquals(2, inspection.entries)

        ApkSigningService.rewriteAndSign(source, output, manifest, emptyList(), File(temporary.root, "keys"))
        RandomAccessFile(output, "r").use { raf ->
            val archive = ApkArchive.read(raf)
            val so = archive.entries.first { it.name == "lib/arm64-v8a/libdemo.so" }
            assertEquals(0L, so.dataOffset % 16384L)
            assertTrue(so.localExtra.size >= 6)
            assertEquals(0xCAFE, u16(so.localExtra, 0))
        }

        // 签名块边界负例：1) 成员数据延伸进入有效签名块区域
        val invadeBlock = File(temporary.root, "invade-sigblock.apk")
        writeCustomZip(
            invadeBlock,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("assets/a.bin", ByteArray(16) { 3 }, method = 0, cdCompSizeOverride = 24L, lfhCompSizeOverride = 24L)
            ),
            signingBlockSpec = SigningBlockSpec.VALID
        )
        val invadeErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) { ApkModifier.inspectCore(invadeBlock) }
        assertEquals(ApkArchiveStage.READ_LFH, invadeErr.detail.stage)

        // 2) 签名块头尾 size 不一致
        val mismatchSizeBlock = File(temporary.root, "sigblock-head-mismatch.apk")
        writeCustomZip(
            mismatchSizeBlock,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8)),
            signingBlockSpec = SigningBlockSpec.HEADER_SIZE_MISMATCH
        )
        val headErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) { ApkModifier.inspectCore(mismatchSizeBlock) }
        assertEquals(ApkArchiveStage.READ_SIGNING_BLOCK, headErr.detail.stage)

        // 3) 签名块 size 过小 (< 24) 与超大/负值
        val tooSmallBlock = File(temporary.root, "sigblock-small.apk")
        writeCustomZip(
            tooSmallBlock,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8)),
            signingBlockSpec = SigningBlockSpec.TOO_SMALL_SIZE
        )
        val smallErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) { ApkModifier.inspectCore(tooSmallBlock) }
        assertEquals(ApkArchiveStage.READ_SIGNING_BLOCK, smallErr.detail.stage)

        val hugeBlock = File(temporary.root, "sigblock-huge.apk")
        writeCustomZip(
            hugeBlock,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8)),
            signingBlockSpec = SigningBlockSpec.HUGE_SIZE
        )
        val hugeErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) { ApkModifier.inspectCore(hugeBlock) }
        assertEquals(ApkArchiveStage.READ_SIGNING_BLOCK, hugeErr.detail.stage)

        val negativeBlock = File(temporary.root, "sigblock-negative.apk")
        writeCustomZip(
            negativeBlock,
            listOf(RawEntrySpec("AndroidManifest.xml", manifest, method = 8)),
            signingBlockSpec = SigningBlockSpec.NEGATIVE_SIZE
        )
        val negativeErr = expectArchiveError(ApkArchiveReason.MALFORMED_STRUCTURE) { ApkModifier.inspectCore(negativeBlock) }
        assertEquals(ApkArchiveStage.READ_SIGNING_BLOCK, negativeErr.detail.stage)
    }

    @Test
    fun detectsTruncatedDeflateTrailingCompressedGarbageOverBudgetOversizedManifestAndCancellation() {
        // 1) 截断 deflate 流
        val truncDeflate = File(temporary.root, "trunc-deflate.apk")
        val fullDeflated = rawDeflate(ByteArray(1024) { (it % 5).toByte() })
        writeCustomZip(
            truncDeflate,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(
                    name = "assets/trunc.bin",
                    bytes = ByteArray(1024) { (it % 5).toByte() },
                    method = 8,
                    rawPayloadOverride = fullDeflated.copyOfRange(0, fullDeflated.size / 2)
                )
            )
        )
        expectArchiveError(ApkArchiveReason.DECOMPRESS_FAILED) { ApkModifier.inspectCore(truncDeflate) }

        // 2) deflate 压缩区尾部掺入多余字节
        val trailing = File(temporary.root, "trailing-comp.apk")
        val goodText = "normal-deflate-payload".toByteArray()
        val withGarbage = rawDeflate(goodText) + byteArrayOf(0x01, 0x02, 0x03)
        writeCustomZip(
            trailing,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(
                    name = "assets/trailing.bin",
                    bytes = goodText,
                    method = 8,
                    rawPayloadOverride = withGarbage
                )
            )
        )
        val trailingErr = expectArchiveError(ApkArchiveReason.TRAILING_COMPRESSED_DATA) {
            ApkModifier.inspectCore(trailing)
        }
        assertEquals(withGarbage.size.toLong(), trailingErr.detail.cdCompSize)
        assertTrue((trailingErr.detail.consumedCompBytes ?: 0L) < withGarbage.size.toLong())

        // 3) 解压总量超过预算
        val overBudget = File(temporary.root, "over-budget.apk")
        writeCustomZip(
            overBudget,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec("assets/big1.bin", ByteArray(3000) { 1 }, method = 8),
                RawEntrySpec("assets/big2.bin", ByteArray(3000) { 2 }, method = 8)
            )
        )
        expectArchiveError(ApkArchiveReason.SIZE_LIMIT_EXCEEDED) {
            ApkModifier.inspectCore(overBudget, maxUncompressedTotal = 4096L)
        }

        // 4) 取消不被吞掉，且不写失败诊断
        val logs = ArrayList<Pair<DiagnosticResult, String>>()
        try {
            ApkModifier.inspectCore(
                source = overBudget,
                checkCancelled = { throw CancellationException("cancelled-by-test") },
                logger = ApkEventLogger { _, _, result, detail, _ -> logs.add(result to detail) }
            )
            fail("取消异常被吞掉")
        } catch (_: CancellationException) {
            assertTrue("取消不应记任何诊断事件", logs.isEmpty())
        }

        // 5) Manifest 超过 16 MiB 限额
        val bigManifest = File(temporary.root, "big-manifest.apk")
        writeCustomZip(
            bigManifest,
            listOf(
                RawEntrySpec(
                    name = "AndroidManifest.xml",
                    bytes = manifest,
                    method = 8,
                    cdUncompSizeOverride = (ApkArchive.MAX_MANIFEST_BYTES + 1).toLong(),
                    lfhUncompSizeOverride = (ApkArchive.MAX_MANIFEST_BYTES + 1).toLong()
                )
            )
        )
        expectArchiveError(ApkArchiveReason.MANIFEST_TOO_LARGE) { ApkModifier.inspectCore(bigManifest) }
    }

    @Test
    fun emitsRedactedDiagnosticsAndChineseUserMessagesAndSingleFailureEvent() {
        val secretEntryName = "assets/secret-channel-package.dex"
        val source = File(temporary.root, "diag-secret.apk")
        writeCustomZip(
            source,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(secretEntryName, "secret-dex-bytes".toByteArray(), method = 0, corruptFirstPayloadByte = true)
            )
        )

        val dir = File(temporary.root, "diag-dir").apply { mkdirs() }
        val eventsFile = File(dir, "events.current.txt")
        val captured = ArrayList<Pair<DiagnosticResult, String>>()
        val err = expectArchiveError(ApkArchiveReason.CRC_MISMATCH) {
            ApkModifier.inspectCore(
                source = source,
                logger = ApkEventLogger { module, stage, result, detail, throwable ->
                    captured.add(result to detail)
                    val line = ToolboxDiagnostics.formatEventLine(module, stage, result, detail, throwable)
                    if (line != null) eventsFile.appendText(line)
                }
            )
        }
        assertEquals(1, captured.size)
        assertEquals(DiagnosticResult.FAILURE, captured[0].first)
        val report = ToolboxDiagnostics.readReportContent(dir, "header\n")
        assertTrue(report.contains("reason=crc_mismatch"))
        assertTrue(report.contains("stage=verify_crc"))
        assertTrue(report.contains("kind=dex"))
        assertTrue(report.contains("digest=${ApkArchive.entryDigest(secretEntryName)}"))
        assertTrue(report.contains("cd_crc="))
        assertTrue(report.contains("actual_crc="))
        assertFalse(report.contains("secret-channel-package"))
        assertFalse(report.contains(".dex"))
        assertFalse(report.contains(temporary.root.name))

        val uiMsg = ApkModifier.userFacingMessage(err)
        assertTrue(uiMsg.contains("校验未通过"))
        assertFalse(uiMsg.contains("invalid entry CRC"))

        val zipMsg = ApkModifier.userFacingMessage(ZipException("invalid entry CRC (expected 0x1b0ebcd0 but got 0x253430b5)"))
        assertFalse(zipMsg.contains("invalid entry CRC"))
        assertTrue(zipMsg.contains("压缩格式异常"))

        val genericMsg = ApkModifier.userFacingMessage(IOException("low-level english failure"))
        assertFalse(genericMsg.contains("low-level english failure"))
        assertTrue(genericMsg.contains("请检查所选 APK"))

        // P2-3：混合中英文/中文路径/无斜杠外部名/英文/空消息均不得透传
        val expectedManifestFallback =
            "安装包清单格式不受支持或包含无法安全处理的配置，原文件未改变，请更换完整安装包后重试。"
        for (mixed in listOf(
            IOException("read failed: /storage/emulated/0/下载/app.apk"),
            IOException("content://com.example/文档/test.apk failed"),
            IOException(""),
            RuntimeException("读取失败 /data/user/0/secret")
        )) {
            val safe = ApkModifier.userFacingMessage(mixed)
            assertFalse(
                "泄漏路径/原文：$safe",
                safe.contains("/storage/") || safe.contains("content://") || safe.contains("/data/") || safe.contains("read failed")
            )
            assertTrue(safe.isNotBlank())
        }
        for (unsafeManifestErr in listOf(
            BinaryManifestException("异常：/data/user/0/secret"),
            BinaryManifestException("页面 read failed 中文目录 secret.apk 存在重复分屏配置，无法安全修改。"),
            BinaryManifestException("页面 secret.apk 的分屏配置使用资源引用，无法安全替换。"),
            BinaryManifestException("invalid manifest"),
            BinaryManifestException("读取失败 secret.apk"),
            BinaryManifestException("")
        )) {
            val safe = ApkModifier.userFacingMessage(unsafeManifestErr)
            assertEquals(expectedManifestFallback, safe)
            assertFalse(
                "清单错误不得透传外部文本：$safe",
                safe.contains("read failed") || safe.contains("secret.apk") || safe.contains("中文目录") ||
                    safe.contains("invalid manifest") || safe.contains("/data/")
            )
        }
        assertEquals("清单缺少应用包名。", ApkModifier.userFacingMessage(BinaryManifestException("清单缺少应用包名。")))
        assertEquals(
            "这是拆分安装包（split APK），请使用包含完整程序的独立 APK。",
            ApkModifier.userFacingMessage(BinaryManifestException("这是拆分安装包（split APK），请使用包含完整程序的独立 APK。"))
        )

        // 真实控制流端到端回归：Activity android:name 含无斜杠英文/相对文件名，经 BinaryManifest.enableL06Split 抛出后必须屏蔽
        val injectedActivityName = "read failed 中文目录 secret.apk"
        val badLabelManifest = buildManifestWithDuplicateSplitMeta(injectedActivityName)
        val realManifestErr = try {
            BinaryManifest.enableL06Split(badLabelManifest)
            fail("预期触发重复分屏配置 BinaryManifestException")
            error("unreachable")
        } catch (error: BinaryManifestException) {
            error
        }
        val rawManifestMsg = realManifestErr.message.orEmpty()
        assertTrue(rawManifestMsg.contains(injectedActivityName))
        assertTrue(rawManifestMsg.contains("重复分屏配置"))
        val safeRealManifestMsg = ApkModifier.userFacingMessage(realManifestErr)
        assertEquals(expectedManifestFallback, safeRealManifestMsg)
        assertFalse(safeRealManifestMsg.contains("read failed"))
        assertFalse(safeRealManifestMsg.contains("中文目录"))
        assertFalse(safeRealManifestMsg.contains("secret.apk"))
    }

    @Test
    fun inspectStreamCoreCoversCopyFailuresCancellationAndSafeDiagnostics() {
        val validApk = File(temporary.root, "stream-valid.apk")
        writeTestApk(validApk, listOf(TestApkEntry("AndroidManifest.xml", manifest, stored = false)))
        val validBytes = validApk.readBytes()

        fun runAndCollect(
            openInput: () -> InputStream?,
            maxInputBytes: Long = 512L * 1024 * 1024,
            checkCancelled: () -> Unit = {}
        ): Pair<Throwable?, List<Pair<DiagnosticResult, String>>> {
            val temp = File(temporary.root, "stream-tmp-${System.nanoTime()}.apk")
            val logs = ArrayList<Pair<DiagnosticResult, String>>()
            val diagDir = File(temporary.root, "stream-diag-${System.nanoTime()}").apply { mkdirs() }
            val eventsFile = File(diagDir, "events.current.txt")
            val err = try {
                ApkModifier.inspectStreamCore(
                    openInput = openInput,
                    tempFile = temp,
                    maxInputBytes = maxInputBytes,
                    checkCancelled = checkCancelled,
                    logger = ApkEventLogger { module, stage, result, detail, throwable ->
                        logs.add(result to detail)
                        ToolboxDiagnostics.formatEventLine(module, stage, result, detail, throwable)?.let {
                            eventsFile.appendText(it)
                        }
                    }
                )
                null
            } catch (thrown: Throwable) {
                thrown
            }
            assertFalse("临时输入文件未清理", temp.exists())
            if (logs.any { it.first == DiagnosticResult.FAILURE }) {
                val exported = ToolboxDiagnostics.readReportContent(diagDir, "header\n")
                assertFalse(exported.contains("/storage/"))
                assertFalse(exported.contains("中文目录"))
                assertFalse(exported.contains("read failed"))
            }
            return err to logs
        }

        // 1) openInput 返回 null
        val (nullErr, nullLogs) = runAndCollect(openInput = { null })
        assertTrue(nullErr is ApkUserMessageException)
        assertEquals(1, nullLogs.size)
        assertEquals(DiagnosticResult.FAILURE, nullLogs[0].first)
        assertTrue(nullLogs[0].second.contains("reason=input_unreadable"))

        // 2) openInput 抛权限异常
        val (openErr, openLogs) = runAndCollect(openInput = { throw SecurityException("permission denied /storage/中文目录/a.apk") })
        assertTrue(openErr is ApkUserMessageException)
        assertEquals(1, openLogs.size)
        assertTrue(openLogs[0].second.contains("reason=input_open_failed"))
        assertFalse(openLogs[0].second.contains("中文目录"))

        // 3) read 中途抛 IOException（含中文路径）
        val failingStream = object : InputStream() {
            var count = 0
            override fun read(): Int = throw IOException("read failed: /storage/中文目录/a.apk")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (count++ == 0) {
                    b[off] = 0x50
                    return 1
                }
                throw IOException("read failed: /storage/中文目录/a.apk")
            }
        }
        val (readErr, readLogs) = runAndCollect(openInput = { failingStream })
        assertTrue(readErr is ApkUserMessageException)
        assertEquals(1, readLogs.size)
        assertTrue(readLogs[0].second.contains("reason=input_read_failed"))
        assertFalse(ApkModifier.userFacingMessage(readErr!!).contains("read failed"))

        // 4) 空文件
        val (emptyErr, emptyLogs) = runAndCollect(openInput = { ByteArrayInputStream(ByteArray(0)) })
        assertTrue(emptyErr is ApkUserMessageException)
        assertEquals(1, emptyLogs.size)
        assertTrue(emptyLogs[0].second.contains("reason=input_empty"))

        // 5) 超 512 MiB（小阈值测试）
        val (bigErr, bigLogs) = runAndCollect(openInput = { ByteArrayInputStream(validBytes) }, maxInputBytes = 10L)
        assertTrue(bigErr is ApkUserMessageException)
        assertEquals(1, bigLogs.size)
        assertTrue(bigLogs[0].second.contains("reason=input_too_large"))

        // 6) 复制中取消：零失败日志，临时文件清理
        val (cancelErr, cancelLogs) = runAndCollect(
            openInput = { ByteArrayInputStream(validBytes) },
            checkCancelled = { throw CancellationException("copy-cancelled") }
        )
        assertTrue(cancelErr is CancellationException)
        assertTrue("取消不能产生任何失败日志", cancelLogs.isEmpty())
    }

    @Test
    fun executeSaveAndModifyCleansTargetAcrossAllCancelAndFailureWindows() = runBlocking {
        // 窗口 A：打开保存选择器挂起期间取消，随后选择器迟到返回非空 target
        val deletedA = ArrayList<String>()
        val committedA = ArrayList<String>()
        var modifyCalledA = false
        var lateCallback: ((String?) -> Unit)? = null
        val pickerStarted = CompletableDeferred<Unit>()
        val jobA = launch {
            executeSaveAndModify<String>(
                pickSaveTarget = { cb ->
                    lateCallback = cb
                    pickerStarted.complete(Unit)
                },
                runModify = {
                    modifyCalledA = true
                    Result.success("ok")
                },
                deleteTarget = { deletedA.add(it) },
                onCommitted = { committedA.add(it) }
            )
        }
        pickerStarted.await()
        jobA.cancel()
        jobA.join()
        lateCallback?.invoke("late-uri")
        assertFalse(modifyCalledA)
        assertEquals(listOf("late-uri"), deletedA)
        assertTrue(committedA.isEmpty())

        // 窗口 B：modify 执行中途取消
        val deletedB = ArrayList<String>()
        val committedB = ArrayList<String>()
        val modifyEntered = CompletableDeferred<Unit>()
        val neverFinish = CompletableDeferred<Unit>()
        val jobB = launch {
            executeSaveAndModify<String>(
                pickSaveTarget = { cb -> cb("mid-uri") },
                runModify = {
                    modifyEntered.complete(Unit)
                    neverFinish.await()
                    Result.success("unreachable")
                },
                deleteTarget = { deletedB.add(it) },
                onCommitted = { committedB.add(it) }
            )
        }
        modifyEntered.await()
        jobB.cancel()
        jobB.join()
        assertEquals(listOf("mid-uri"), deletedB)
        assertTrue(committedB.isEmpty())

        // 窗口 C：modify 刚刚完成准备返回 Result.success，但就在交接前协程已被取消
        val deletedC = ArrayList<String>()
        val committedC = ArrayList<String>()
        lateinit var jobC: kotlinx.coroutines.Job
        jobC = launch {
            executeSaveAndModify<String>(
                pickSaveTarget = { cb -> cb("handoff-uri") },
                runModify = {
                    // 模拟底层刚写完、切回主线程交接前一刻用户点了取消
                    jobC.cancel()
                    Result.success("written")
                },
                deleteTarget = { deletedC.add(it) },
                onCommitted = { committedC.add(it) }
            )
        }
        jobC.join()
        assertEquals(listOf("handoff-uri"), deletedC)
        assertTrue(committedC.isEmpty())

        // 窗口 D：modify 失败
        val deletedD = ArrayList<String>()
        val committedD = ArrayList<String>()
        try {
            executeSaveAndModify<String>(
                pickSaveTarget = { cb -> cb("fail-uri") },
                runModify = { Result.failure(IOException("boom")) },
                deleteTarget = { deletedD.add(it) },
                onCommitted = { committedD.add(it) }
            )
            fail("应该抛出 ApkModifyFailedException")
        } catch (_: ApkModifyFailedException) {
            assertEquals(listOf("fail-uri"), deletedD)
            assertTrue(committedD.isEmpty())
        }

        // 窗口 E：正常成功交接
        val deletedE = ArrayList<String>()
        val committedE = ArrayList<String>()
        val finalTarget = executeSaveAndModify<String>(
            pickSaveTarget = { cb -> cb("ok-uri") },
            runModify = { Result.success("done") },
            deleteTarget = { deletedE.add(it) },
            onCommitted = { committedE.add(it) }
        )
        assertEquals("ok-uri", finalTarget)
        assertEquals(listOf("ok-uri"), committedE)
        assertTrue(deletedE.isEmpty())
    }

    @Test
    fun rewriteAndSignDeletesPartialDestinationOnCancellation() {
        val source = File(temporary.root, "sign-cancel-src.apk")
        val destination = File(temporary.root, "sign-cancel-dst.apk")
        writeTestApk(
            source,
            listOf(
                TestApkEntry("AndroidManifest.xml", manifest, stored = false),
                TestApkEntry("classes.dex", ByteArray(4096) { 5 }, stored = false),
                TestApkEntry("resources.arsc", ByteArray(512) { 7 }, stored = true)
            )
        )
        var sawNonEmptyDestination = false
        try {
            ApkSigningService.rewriteAndSign(
                source = source,
                destination = destination,
                manifestBytes = manifest,
                payloads = emptyList(),
                keyDirectory = File(temporary.root, "keys"),
                checkCancelled = {
                    if (destination.exists() && destination.length() > 0L) {
                        sawNonEmptyDestination = true
                        throw CancellationException("mid-sign-cancel")
                    }
                }
            )
            fail("应该抛出 CancellationException")
        } catch (_: CancellationException) {
            assertTrue("取消必须发生在目标文件已写出部分数据之后", sawNonEmptyDestination)
            assertFalse("取消重签后不得残留半成品目标文件", destination.exists())
        }
    }

    @Test
    fun repackageCoreUsesSharedArchiveLayerAndNormalizesDirtyTemplateLfh() {
        val template = File(temporary.root, "dirty-template.apk")
        val dex = ByteArray(2048) { (it % 17).toByte() }
        writeCustomZip(
            template,
            listOf(
                RawEntrySpec("AndroidManifest.xml", manifest, method = 8),
                RawEntrySpec(
                    name = "classes.dex",
                    bytes = dex,
                    method = 8,
                    lfhCrcOverride = 0x12345678L,
                    lfhCompSizeOverride = 123L
                )
            )
        )
        val output = File(temporary.root, "repackaged.apk")
        val result = ApkModifier.repackageCore(template, "com.demo.normalized", output, File(temporary.root, "keys"))
        assertEquals("com.demo.template", result.templatePackage)
        assertEquals("com.demo.normalized", result.targetPackage)
        RandomAccessFile(output, "r").use { raf ->
            val outArchive = ApkArchive.read(raf)
            assertEquals(0, outArchive.normalizedLfhCount)
        }
        val outManifest = ApkArchive.readManifest(output)
        assertEquals("com.demo.normalized", BinaryManifest.read(outManifest).packageName)
    }

    @Test
    fun verifiesCryptographicV1AndV2SignaturesAndRoundTripsAllEntries() {
        val source = File(temporary.root, "crypto-source.apk")
        val output = File(temporary.root, "crypto-signed.apk")
        val dex = ByteArray(8192) { (it % 131).toByte() }
        val arsc = ByteArray(512) { (it % 59).toByte() }
        val exact1MbStored = ByteArray(1_048_576) { ((it * 31) xor (it ushr 8)).toByte() }
        val over1MbStored = ByteArray(1_048_576 + 137) { ((it * 17) xor (it ushr 7)).toByte() }
        val longName = "assets/" + "deep-subdir-".repeat(8) + "payload.bin"
        val longBytes = "long-name-content".toByteArray()

        writeTestApk(
            source,
            listOf(
                TestApkEntry("AndroidManifest.xml", manifest, stored = false),
                TestApkEntry("classes.dex", dex, stored = false),
                TestApkEntry("resources.arsc", arsc, stored = true),
                TestApkEntry("assets/exact-1mb.bin", exact1MbStored, stored = true),
                TestApkEntry("assets/over-1mb.bin", over1MbStored, stored = true),
                TestApkEntry(longName, longBytes, stored = false)
            )
        )

        val rewritten = BinaryManifest.setPackageName(manifest, "com.demo.verified")
        val keyDir = File(temporary.root, "keys")
        val signingResult = ApkSigningService.rewriteAndSign(source, output, rewritten, emptyList(), keyDir)
        val identity = LocalSigningKey.identity(keyDir)

        // 1) 逐条读回并验证内容及 v1 签名（MANIFEST.MF / DEEPAL.SF / DEEPAL.RSA）
        lateinit var certForBinding: X509Certificate
        lateinit var savedSfBytes: ByteArray
        lateinit var savedRsaSig: ByteArray
        ZipFile(output).use { zip ->
            assertArrayEquals(rewritten, zip.readBytes("AndroidManifest.xml"))
            assertArrayEquals(dex, zip.readBytes("classes.dex"))
            assertArrayEquals(arsc, zip.readBytes("resources.arsc"))
            assertArrayEquals(exact1MbStored, zip.readBytes("assets/exact-1mb.bin"))
            assertArrayEquals(over1MbStored, zip.readBytes("assets/over-1mb.bin"))
            assertArrayEquals(longBytes, zip.readBytes(longName))
            assertEquals(ZipEntry.STORED, zip.getEntry("resources.arsc").method)
            assertEquals(ZipEntry.STORED, zip.getEntry("assets/over-1mb.bin").method)

            val mfBytes = zip.readBytes("META-INF/MANIFEST.MF")
            val sfBytes = zip.readBytes("META-INF/DEEPAL.SF")
            val rsaBytes = zip.readBytes("META-INF/DEEPAL.RSA")
            savedSfBytes = sfBytes

            val sfText = String(sfBytes, Charsets.UTF_8)
            val expectedMfDigest = Base64.getEncoder().encodeToString(sha256(mfBytes))
            assertTrue(sfText.contains("SHA-256-Digest-Manifest: $expectedMfDigest"))
            assertTrue(sfText.contains("X-Android-APK-Signed: 2"))

            // 校验 MANIFEST.MF 中每个有效载荷的 SHA-256 摘要
            val mfSections = parseJarSections(String(mfBytes, Charsets.UTF_8))
            val sfSections = parseJarSections(sfText)
            for ((name, expectedBytes) in mapOf(
                "AndroidManifest.xml" to rewritten,
                "classes.dex" to dex,
                "resources.arsc" to arsc,
                "assets/exact-1mb.bin" to exact1MbStored,
                "assets/over-1mb.bin" to over1MbStored,
                longName to longBytes
            )) {
                val entryDigest = Base64.getEncoder().encodeToString(sha256(expectedBytes))
                assertEquals("MANIFEST.MF 摘要不匹配：$name", entryDigest, mfSections[name]?.digest)
                val mfSectionBytes = mfSections[name]?.rawSection ?: error("缺失 MF 段：$name")
                val expectedSfEntryDigest = Base64.getEncoder().encodeToString(sha256(mfSectionBytes))
                assertEquals("DEEPAL.SF 摘要不匹配：$name", expectedSfEntryDigest, sfSections[name]?.digest)
            }

            // 密码学验证 PKCS#7 RSA 签名
            val (certFromPkcs7, rsaSignature) = extractCertAndSignatureFromPkcs7(rsaBytes)
            savedRsaSig = rsaSignature
            assertArrayEquals(identity.certificateDer, certFromPkcs7)
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certFromPkcs7)) as X509Certificate
            certForBinding = cert
            val v1Verifier = Signature.getInstance("SHA256withRSA").apply {
                initVerify(cert.publicKey)
                update(sfBytes)
            }
            assertTrue("v1 PKCS#7 签名密码学校验失败", v1Verifier.verify(rsaSignature))
        }

        // 2) 密码学验证 APK Signature Scheme v2 签名块及跨 >1 MiB 多分块 Merkle 摘要
        val bytes = output.readBytes()
        val eocdOffset = (bytes.size - 22 downTo 0).first { u32(bytes, it) == 0x06054b50L }
        val centralSize = u32(bytes, eocdOffset + 12).toInt()
        val centralOffset = u32(bytes, eocdOffset + 16).toInt()
        val footerMagic = String(bytes, centralOffset - 16, 16, Charsets.US_ASCII)
        assertEquals("APK Sig Block 42", footerMagic)
        val blockSize = u64(bytes, centralOffset - 24).toInt()
        val sigBlockOffset = centralOffset - blockSize - 8
        assertTrue("签名前数据必须大于 2 MiB 以覆盖多 chunk Merkle", sigBlockOffset > 2 * 1024 * 1024)
        assertEquals(blockSize.toLong(), u64(bytes, sigBlockOffset))

        val pairLen = u64(bytes, sigBlockOffset + 8).toInt()
        assertEquals(0x7109871AL, u32(bytes, sigBlockOffset + 16))
        val valueBytes = bytes.copyOfRange(sigBlockOffset + 20, sigBlockOffset + 16 + pairLen)
        val signers = readLp(valueBytes, 0).first
        val signer = readLp(signers, 0).first
        val (signedData, pos1) = readLp(signer, 0)
        val (signatures, pos2) = readLp(signer, pos1)
        val (publicKeyDer, _) = readLp(signer, pos2)

        // 公钥与证书公钥绑定一致
        assertArrayEquals("v2 块内公钥与证书公钥不一致", certForBinding.publicKey.encoded, publicKeyDer)

        val firstSigPair = readLp(signatures, 0).first
        val sigAlg = u32(firstSigPair, 0)
        assertEquals(0x0103L, sigAlg)
        val v2Signature = readLp(firstSigPair, 4).first

        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(publicKeyDer))
        val v2Verifier = Signature.getInstance("SHA256withRSA").apply {
            initVerify(publicKey)
            update(signedData)
        }
        assertTrue("v2 签名密码学校验失败", v2Verifier.verify(v2Signature))

        val (digestsList, signedDataPos1) = readLp(signedData, 0)
        val (certsList, _) = readLp(signedData, signedDataPos1)
        val firstCert = readLp(certsList, 0).first
        assertArrayEquals(identity.certificateDer, firstCert)
        val firstDigestPair = readLp(digestsList, 0).first
        assertEquals(0x0103L, u32(firstDigestPair, 0))
        val recordedV2Digest = readLp(firstDigestPair, 4).first

        // 按 APK v2 规范用输出文件实际字节重算 Merkle 摘要
        val contentSection = bytes.copyOfRange(0, sigBlockOffset)
        val centralSection = bytes.copyOfRange(centralOffset, centralOffset + centralSize)
        val eocdSection = bytes.copyOfRange(eocdOffset, bytes.size).also { copy ->
            // v2 摘要计算时 EOCD 中的 centralOffset 字段指向签名块起点
            w32(copy, 16, sigBlockOffset.toLong())
        }
        val expectedV2Digest = computeExpectedV2Digest(contentSection, centralSection, eocdSection)
        assertArrayEquals("v2 整包 Merkle 摘要不匹配", expectedV2Digest, recordedV2Digest)
        assertEquals(identity.certificateSha256, signingResult.certificateSha256)

        // 3) 负例：篡改内容或签名必须校验失败
        val tamperedContent = contentSection.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        val tamperedDigest = computeExpectedV2Digest(tamperedContent, centralSection, eocdSection)
        assertFalse(tamperedDigest.contentEquals(recordedV2Digest))

        val tamperedV2Sig = v2Signature.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(Signature.getInstance("SHA256withRSA").apply {
            initVerify(publicKey)
            update(signedData)
        }.verify(tamperedV2Sig))

        val tamperedV1Sig = savedRsaSig.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(Signature.getInstance("SHA256withRSA").apply {
            initVerify(certForBinding.publicKey)
            update(savedSfBytes)
        }.verify(tamperedV1Sig))
    }

    // ---- 辅助：底层合成 ZIP、CRC32 逆向构造、PKCS#7 & v2 验签 ----

    private enum class DdMode { NONE, NO_SIG_12, SIG_16 }

    private enum class SigningBlockSpec {
        NONE,
        VALID,
        HEADER_SIZE_MISMATCH,
        TOO_SMALL_SIZE,
        HUGE_SIZE,
        NEGATIVE_SIZE
    }

    private class RawEntrySpec(
        val name: String,
        val bytes: ByteArray,
        val method: Int,
        val extraFlags: Int = 0,
        val versionNeeded: Int = 20,
        val localExtra: ByteArray = ByteArray(0),
        val cdExtra: ByteArray = ByteArray(0),
        val nameBytesOverride: ByteArray? = null,
        val lfhFlagsOverride: Int? = null,
        val ddMode: DdMode = DdMode.NONE,
        val corruptFirstPayloadByte: Boolean = false,
        val rawPayloadOverride: ByteArray? = null,
        val cdCrcOverride: Long? = null,
        val lfhCrcOverride: Long? = null,
        val ddCrcOverride: Long? = null,
        val cdUncompSizeOverride: Long? = null,
        val lfhUncompSizeOverride: Long? = null,
        val cdCompSizeOverride: Long? = null,
        val lfhCompSizeOverride: Long? = null
    )

    private fun writeCustomZip(
        file: File,
        specs: List<RawEntrySpec>,
        signingBlockSpec: SigningBlockSpec = SigningBlockSpec.NONE
    ) {
        val out = ByteArrayOutputStream()
        val cdRecords = ArrayList<ByteArray>()
        for (spec in specs) {
            val nameBytes = spec.nameBytesOverride ?: spec.name.toByteArray(Charsets.UTF_8)
            var payload = spec.rawPayloadOverride ?: when (spec.method) {
                0 -> spec.bytes.copyOf()
                8 -> rawDeflate(spec.bytes)
                else -> spec.bytes.copyOf()
            }
            if (spec.corruptFirstPayloadByte && payload.isNotEmpty()) {
                payload = payload.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
            }
            val actualCrc = crc32Of(spec.bytes)
            val cdCrc = spec.cdCrcOverride ?: actualCrc
            val cdComp = spec.cdCompSizeOverride ?: payload.size.toLong()
            val cdUncomp = spec.cdUncompSizeOverride ?: spec.bytes.size.toLong()
            val flags = 0x0800 or spec.extraFlags or (if (spec.ddMode != DdMode.NONE) 8 else 0)
            val lfhFlags = spec.lfhFlagsOverride ?: flags

            val lfhCrc = spec.lfhCrcOverride ?: if (spec.ddMode != DdMode.NONE) 0L else cdCrc
            val lfhComp = spec.lfhCompSizeOverride ?: if (spec.ddMode != DdMode.NONE) 0L else cdComp
            val lfhUncomp = spec.lfhUncompSizeOverride ?: if (spec.ddMode != DdMode.NONE) 0L else cdUncomp

            val localOffset = out.size().toLong()
            val lfh = ByteArray(30)
            w32(lfh, 0, 0x04034b50L)
            w16(lfh, 4, spec.versionNeeded)
            w16(lfh, 6, lfhFlags)
            w16(lfh, 8, spec.method)
            w32(lfh, 14, lfhCrc)
            w32(lfh, 18, lfhComp)
            w32(lfh, 22, lfhUncomp)
            w16(lfh, 26, nameBytes.size)
            w16(lfh, 28, spec.localExtra.size)
            out.write(lfh)
            out.write(nameBytes)
            out.write(spec.localExtra)
            out.write(payload)

            when (spec.ddMode) {
                DdMode.NONE -> Unit
                DdMode.NO_SIG_12 -> {
                    val dd = ByteArray(12)
                    w32(dd, 0, spec.ddCrcOverride ?: cdCrc)
                    w32(dd, 4, cdComp)
                    w32(dd, 8, cdUncomp)
                    out.write(dd)
                }
                DdMode.SIG_16 -> {
                    val dd = ByteArray(16)
                    w32(dd, 0, 0x08074b50L)
                    w32(dd, 4, spec.ddCrcOverride ?: cdCrc)
                    w32(dd, 8, cdComp)
                    w32(dd, 12, cdUncomp)
                    out.write(dd)
                }
            }

            val cd = ByteArray(46 + nameBytes.size + spec.cdExtra.size)
            w32(cd, 0, 0x02014b50L)
            w16(cd, 4, spec.versionNeeded)
            w16(cd, 6, spec.versionNeeded)
            w16(cd, 8, flags)
            w16(cd, 10, spec.method)
            w32(cd, 16, cdCrc)
            w32(cd, 20, cdComp)
            w32(cd, 24, cdUncomp)
            w16(cd, 28, nameBytes.size)
            w16(cd, 30, spec.cdExtra.size)
            w32(cd, 42, localOffset)
            nameBytes.copyInto(cd, 46)
            spec.cdExtra.copyInto(cd, 46 + nameBytes.size)
            cdRecords.add(cd)
        }

        if (signingBlockSpec != SigningBlockSpec.NONE) {
            // 合法结构：8 字节 headSize(=40) + 16 字节 pair(len=8, id=0x7109871A, 4字节值) + 8 字节 footSize(=40) + 16 字节 magic
            val block = ByteArray(48)
            val headSize = when (signingBlockSpec) {
                SigningBlockSpec.HEADER_SIZE_MISMATCH -> 36L
                SigningBlockSpec.TOO_SMALL_SIZE -> 16L
                SigningBlockSpec.HUGE_SIZE -> 0x7FFF_FFFF_FFFF_FFFFL
                SigningBlockSpec.NEGATIVE_SIZE -> -1L
                else -> 40L
            }
            val footSize = when (signingBlockSpec) {
                SigningBlockSpec.TOO_SMALL_SIZE -> 16L
                SigningBlockSpec.HUGE_SIZE -> 0x7FFF_FFFF_FFFF_FFFFL
                SigningBlockSpec.NEGATIVE_SIZE -> -1L
                else -> 40L
            }
            w64(block, 0, headSize)
            w64(block, 8, 8L)
            w32(block, 16, 0x7109871AL)
            w32(block, 20, 0L)
            w64(block, 24, footSize)
            "APK Sig Block 42".toByteArray(Charsets.US_ASCII).copyInto(block, 32)
            out.write(block)
        }

        val centralOffset = out.size().toLong()
        var centralSize = 0L
        for (cd in cdRecords) {
            out.write(cd)
            centralSize += cd.size
        }
        val eocd = ByteArray(22)
        w32(eocd, 0, 0x06054b50L)
        w16(eocd, 8, cdRecords.size)
        w16(eocd, 10, cdRecords.size)
        w32(eocd, 12, centralSize)
        w32(eocd, 16, centralOffset)
        out.write(eocd)
        file.writeBytes(out.toByteArray())
    }

    /** 构造真正的重叠 ZIP：outer 的数据区内部嵌着一条合法、名称一致的 inner LFH+数据。 */
    private fun writeOverlappingTwoValidEntriesZip(file: File, manifestBytes: ByteArray) {
        val out = ByteArrayOutputStream()
        val cdRecords = ArrayList<ByteArray>()

        // 条目 0：AndroidManifest.xml
        val mName = "AndroidManifest.xml".toByteArray(Charsets.UTF_8)
        val mComp = rawDeflate(manifestBytes)
        val mCrc = crc32Of(manifestBytes)
        val mOffset = out.size().toLong()
        out.write(buildLfh(mName, 0x0800, 8, mCrc, mComp.size.toLong(), manifestBytes.size.toLong()))
        out.write(mName)
        out.write(mComp)
        cdRecords.add(buildCd(mName, 0x0800, 8, mCrc, mComp.size.toLong(), manifestBytes.size.toLong(), mOffset))

        // 构造 inner 条目（放在 outer 数据内部偏移 innerRelOffset 处）
        val innerName = "assets/inner.bin".toByteArray(Charsets.UTF_8)
        val innerPayload = "inner-bytes".toByteArray(Charsets.UTF_8)
        val innerLfh = buildLfh(innerName, 0x0800, 0, crc32Of(innerPayload), innerPayload.size.toLong(), innerPayload.size.toLong())
        val innerBytes = innerLfh + innerName + innerPayload

        // 条目 1：assets/outer.bin（STORED），把 innerBytes 嵌在开头作为数据的一部分
        val outerName = "assets/outer.bin".toByteArray(Charsets.UTF_8)
        val outerPayload = innerBytes + ByteArray(16) { 0x55 }
        val outerOffset = out.size().toLong()
        val outerDataOffset = outerOffset + 30L + outerName.size
        out.write(buildLfh(outerName, 0x0800, 0, crc32Of(outerPayload), outerPayload.size.toLong(), outerPayload.size.toLong()))
        out.write(outerName)
        out.write(outerPayload)
        cdRecords.add(buildCd(outerName, 0x0800, 0, crc32Of(outerPayload), outerPayload.size.toLong(), outerPayload.size.toLong(), outerOffset))

        // 条目 2：assets/inner.bin 的 CD 指向 outerDataOffset 内部（LFH 与数据完全合法，但区间完全重叠）
        cdRecords.add(buildCd(innerName, 0x0800, 0, crc32Of(innerPayload), innerPayload.size.toLong(), innerPayload.size.toLong(), outerDataOffset))

        val centralOffset = out.size().toLong()
        var centralSize = 0L
        for (cd in cdRecords) {
            out.write(cd)
            centralSize += cd.size
        }
        val eocd = ByteArray(22)
        w32(eocd, 0, 0x06054b50L)
        w16(eocd, 8, cdRecords.size)
        w16(eocd, 10, cdRecords.size)
        w32(eocd, 12, centralSize)
        w32(eocd, 16, centralOffset)
        out.write(eocd)
        file.writeBytes(out.toByteArray())
    }

    private fun buildLfh(nameBytes: ByteArray, flags: Int, method: Int, crc: Long, compSize: Long, uncompSize: Long): ByteArray =
        ByteArray(30).apply {
            w32(this, 0, 0x04034b50L)
            w16(this, 4, 20)
            w16(this, 6, flags)
            w16(this, 8, method)
            w32(this, 14, crc)
            w32(this, 18, compSize)
            w32(this, 22, uncompSize)
            w16(this, 26, nameBytes.size)
        }

    private fun buildCd(nameBytes: ByteArray, flags: Int, method: Int, crc: Long, compSize: Long, uncompSize: Long, localOffset: Long): ByteArray =
        ByteArray(46 + nameBytes.size).apply {
            w32(this, 0, 0x02014b50L)
            w16(this, 4, 20)
            w16(this, 6, 20)
            w16(this, 8, flags)
            w16(this, 10, method)
            w32(this, 16, crc)
            w32(this, 20, compSize)
            w32(this, 24, uncompSize)
            w16(this, 28, nameBytes.size)
            w32(this, 42, localOffset)
            nameBytes.copyInto(this, 46)
        }

    private fun corruptSecondEntryLocalOffsetToFirst(file: File) {
        val bytes = file.readBytes()
        val eocd = (bytes.size - 22 downTo 0).first { u32(bytes, it) == 0x06054b50L }
        val cdOffset = u32(bytes, eocd + 16).toInt()
        val firstNameLen = u16(bytes, cdOffset + 28)
        val firstExtraLen = u16(bytes, cdOffset + 30)
        val firstCommentLen = u16(bytes, cdOffset + 32)
        val secondCd = cdOffset + 46 + firstNameLen + firstExtraLen + firstCommentLen
        val secondNameLen = u16(bytes, secondCd + 28)
        val secondExtraLen = u16(bytes, secondCd + 30)
        val secondCommentLen = u16(bytes, secondCd + 32)
        val thirdCd = secondCd + 46 + secondNameLen + secondExtraLen + secondCommentLen
        val secondLocalOffset = u32(bytes, secondCd + 42)
        // 让第 3 个条目的 localOffset 指向第 2 个条目内部（制造重叠）
        w32(bytes, thirdCd + 42, secondLocalOffset)
        file.writeBytes(bytes)
    }

    private fun patchEocdU16(file: File, offsetFromEocd: Int, value: Int) {
        val bytes = file.readBytes()
        val eocd = (bytes.size - 22 downTo 0).first { u32(bytes, it) == 0x06054b50L }
        w16(bytes, eocd + offsetFromEocd, value)
        file.writeBytes(bytes)
    }

    private fun buildManifestWithDuplicateSplitMeta(activityName: String): ByteArray {
        val strings = listOf(
            "name",
            "value",
            "resizeableActivity",
            "package",
            "android",
            "http://schemas.android.com/apk/res/android",
            "manifest",
            "application",
            "activity",
            "meta-data",
            "com.demo.badlabel",
            activityName,
            "META_DATA_MULTI_WINDOW_MODE"
        )

        fun writeUtf8Len(out: ByteArrayOutputStream, len: Int) {
            if (len > 0x7F) out.write((len shr 8) or 0x80)
            out.write(len and 0xFF)
        }

        val strData = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for (i in strings.indices) {
            offsets[i] = strData.size()
            val text = strings[i]
            val utf8 = text.toByteArray(Charsets.UTF_8)
            writeUtf8Len(strData, text.length)
            writeUtf8Len(strData, utf8.size)
            strData.write(utf8)
            strData.write(0)
        }
        while (strData.size() % 4 != 0) strData.write(0)
        val strBytes = strData.toByteArray()

        val poolHeaderSize = 28
        val stringsStart = poolHeaderSize + strings.size * 4
        val poolChunk = ByteArray(stringsStart + strBytes.size)
        w16(poolChunk, 0, 0x0001)
        w16(poolChunk, 2, poolHeaderSize)
        w32(poolChunk, 4, poolChunk.size.toLong())
        w32(poolChunk, 8, strings.size.toLong())
        w32(poolChunk, 12, 0L)
        w32(poolChunk, 16, 0x0100L)
        w32(poolChunk, 20, stringsStart.toLong())
        w32(poolChunk, 24, 0L)
        for (i in offsets.indices) {
            w32(poolChunk, poolHeaderSize + i * 4, offsets[i].toLong())
        }
        strBytes.copyInto(poolChunk, stringsStart)

        val resIds = longArrayOf(0x01010003L, 0x01010024L, 0x010104f6L)
        val mapChunk = ByteArray(8 + resIds.size * 4)
        w16(mapChunk, 0, 0x0180)
        w16(mapChunk, 2, 8)
        w32(mapChunk, 4, mapChunk.size.toLong())
        for (i in resIds.indices) w32(mapChunk, 8 + i * 4, resIds[i])

        fun nsChunk(type: Int, line: Long): ByteArray = ByteArray(24).apply {
            w16(this, 0, type)
            w16(this, 2, 16)
            w32(this, 4, 24L)
            w32(this, 8, line)
            w32(this, 12, 0xFFFF_FFFFL)
            w32(this, 16, 4L) // android
            w32(this, 20, 5L) // ANDROID_NS
        }

        fun startTag(tagIdx: Int, line: Long, attrs: List<Triple<Long, Long, Pair<Int, Long>>>): ByteArray {
            val chunk = ByteArray(36 + attrs.size * 20)
            w16(chunk, 0, 0x0102)
            w16(chunk, 2, 16)
            w32(chunk, 4, chunk.size.toLong())
            w32(chunk, 8, line)
            w32(chunk, 12, 0xFFFF_FFFFL)
            w32(chunk, 16, 0xFFFF_FFFFL)
            w32(chunk, 20, tagIdx.toLong())
            w16(chunk, 24, 20)
            w16(chunk, 26, 20)
            w16(chunk, 28, attrs.size)
            for (i in attrs.indices) {
                val (nsIdx, attrNameIdx, typed) = attrs[i]
                val at = 36 + i * 20
                w32(chunk, at, nsIdx)
                w32(chunk, at + 4, attrNameIdx)
                w32(chunk, at + 8, if (typed.first == 0x03) typed.second else 0xFFFF_FFFFL)
                w16(chunk, at + 12, 8)
                chunk[at + 14] = 0
                chunk[at + 15] = typed.first.toByte()
                w32(chunk, at + 16, typed.second)
            }
            return chunk
        }

        fun endTag(tagIdx: Int, line: Long): ByteArray = ByteArray(24).apply {
            w16(this, 0, 0x0103)
            w16(this, 2, 16)
            w32(this, 4, 24L)
            w32(this, 8, line)
            w32(this, 12, 0xFFFF_FFFFL)
            w32(this, 16, 0xFFFF_FFFFL)
            w32(this, 20, tagIdx.toLong())
        }

        val chunks = listOf(
            poolChunk,
            mapChunk,
            nsChunk(0x0100, 1L),
            startTag(6, 2L, listOf(Triple(0xFFFF_FFFFL, 3L, 0x03 to 10L))), // <manifest package="com.demo.badlabel">
            startTag(7, 3L, emptyList()), // <application>
            startTag(8, 4L, listOf(Triple(5L, 0L, 0x03 to 11L))), // <activity android:name="$activityName">
            startTag(9, 5L, listOf(Triple(5L, 0L, 0x03 to 12L), Triple(5L, 1L, 0x10 to 1L))), // <meta-data ... />
            endTag(9, 5L),
            startTag(9, 6L, listOf(Triple(5L, 0L, 0x03 to 12L), Triple(5L, 1L, 0x10 to 1L))), // duplicate <meta-data ... />
            endTag(9, 6L),
            endTag(8, 7L),
            endTag(7, 8L),
            endTag(6, 9L),
            nsChunk(0x0101, 9L)
        )
        val totalSize = 8 + chunks.sumOf { it.size }
        val doc = ByteArray(totalSize)
        w16(doc, 0, 0x0003)
        w16(doc, 2, 8)
        w32(doc, 4, totalSize.toLong())
        var pos = 8
        for (c in chunks) {
            c.copyInto(doc, pos)
            pos += c.size
        }
        return doc
    }

    private fun expectArchiveError(expected: ApkArchiveReason, block: () -> Unit): ApkArchiveException {
        try {
            block()
            fail("预期失败 $expected，但实际未抛出")
        } catch (error: ApkArchiveException) {
            assertEquals("失败 reason 不符合预期", expected, error.detail.reason)
            return error
        }
        error("unreachable")
    }

    /** 根据逆向 CRC-32 多项式生成任意 4 字节前像，使其实际 CRC32 精确等于 targetCrc。 */
    private fun payloadWithCrc32(targetCrc: Long): ByteArray {
        val desiredRaw = (targetCrc xor 0xFFFF_FFFFL) and 0xFFFF_FFFFL
        var state = desiredRaw
        for (bit in 0 until 32) {
            state = if ((state and 0x8000_0000L) != 0L) {
                ((state xor 0xEDB88320L) shl 1) or 1L
            } else {
                state shl 1
            } and 0xFFFF_FFFFL
        }
        val initialRaw = 0xFFFF_FFFFL
        val combined = state xor initialRaw
        return byteArrayOf(
            (combined and 0xFF).toByte(),
            ((combined ushr 8) and 0xFF).toByte(),
            ((combined ushr 16) and 0xFF).toByte(),
            ((combined ushr 24) and 0xFF).toByte()
        )
    }

    private fun rawDeflate(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            DeflaterOutputStream(out, deflater).use { it.write(bytes) }
        } finally {
            deflater.end()
        }
        return out.toByteArray()
    }

    private fun crc32Of(bytes: ByteArray): Long = CRC32().apply { update(bytes) }.value

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun ZipFile.readBytes(name: String): ByteArray =
        checkNotNull(getEntry(name)) { "缺少条目：$name" }.let { entry -> getInputStream(entry).use { it.readBytes() } }

    private data class JarSection(val digest: String, val rawSection: ByteArray)

    private fun parseJarSections(text: String): Map<String, JarSection> {
        val normalized = text.replace("\r\n", "\n")
        val blocks = normalized.split("\n\n").filter { it.isNotBlank() }
        val result = LinkedHashMap<String, JarSection>()
        // 第一块为主头，之后每块对应一个条目
        for (block in blocks.drop(1)) {
            val raw = (block + "\n\n").replace("\n", "\r\n").toByteArray(Charsets.UTF_8)
            val unfolded = block.replace("\n ", "")
            val lines = unfolded.split('\n')
            val name = lines.firstOrNull { it.startsWith("Name: ") }?.removePrefix("Name: ") ?: continue
            val digest = lines.firstOrNull { it.startsWith("SHA-256-Digest: ") }?.removePrefix("SHA-256-Digest: ") ?: ""
            result[name] = JarSection(digest, raw)
        }
        return result
    }

    private fun extractCertAndSignatureFromPkcs7(der: ByteArray): Pair<ByteArray, ByteArray> {
        // ContentInfo SEQUENCE -> [0] SignedData SEQUENCE -> [0] Certificate -> SET SignerInfos -> SEQUENCE SignerInfo -> last OCTET_STRING
        val root = readDerTlv(der, 0)
        val contentInfoChildren = readAllDerChildren(root.content)
        val signedDataWrapper = contentInfoChildren[1]
        val signedData = readDerTlv(signedDataWrapper.content, 0)
        val sdChildren = readAllDerChildren(signedData.content)
        val certWrapper = sdChildren.first { (it.tag and 0xE0) == 0xA0 }
        val certBytes = certWrapper.content
        val signerInfosSet = sdChildren.last()
        val signerInfo = readDerTlv(signerInfosSet.content, 0)
        val siChildren = readAllDerChildren(signerInfo.content)
        val signatureOctet = siChildren.last()
        return certBytes to signatureOctet.content
    }

    private data class DerTlv(val tag: Int, val content: ByteArray, val nextOffset: Int)

    private fun readDerTlv(bytes: ByteArray, offset: Int): DerTlv {
        val tag = bytes[offset].toInt() and 0xFF
        val firstLen = bytes[offset + 1].toInt() and 0xFF
        var cursor = offset + 2
        val len = if ((firstLen and 0x80) == 0) {
            firstLen
        } else {
            val count = firstLen and 0x7F
            var acc = 0
            repeat(count) {
                acc = (acc shl 8) or (bytes[cursor++].toInt() and 0xFF)
            }
            acc
        }
        val content = bytes.copyOfRange(cursor, cursor + len)
        return DerTlv(tag, content, cursor + len)
    }

    private fun readAllDerChildren(bytes: ByteArray): List<DerTlv> {
        val list = ArrayList<DerTlv>()
        var at = 0
        while (at < bytes.size) {
            val item = readDerTlv(bytes, at)
            list.add(item)
            at = item.nextOffset
        }
        return list
    }

    private fun computeExpectedV2Digest(vararg sections: ByteArray): ByteArray {
        val chunkLimit = 1 shl 20
        val chunkDigests = ArrayList<ByteArray>()
        for (section in sections) {
            var offset = 0
            if (section.isEmpty()) continue
            while (offset < section.size) {
                val len = minOf(chunkLimit, section.size - offset)
                val header = ByteArray(5).apply {
                    this[0] = 0xA5.toByte()
                    w32(this, 1, len.toLong())
                }
                chunkDigests.add(
                    MessageDigest.getInstance("SHA-256").run {
                        update(header)
                        update(section, offset, len)
                        digest()
                    }
                )
                offset += len
            }
        }
        val topHeader = ByteArray(5).apply {
            this[0] = 0x5A
            w32(this, 1, chunkDigests.size.toLong())
        }
        return MessageDigest.getInstance("SHA-256").run {
            update(topHeader)
            for (d in chunkDigests) update(d)
            digest()
        }
    }

    private fun readLp(bytes: ByteArray, offset: Int): Pair<ByteArray, Int> {
        val len = u32(bytes, offset).toInt()
        val start = offset + 4
        return bytes.copyOfRange(start, start + len) to (start + len)
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        ByteBuffer.wrap(bytes, at, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF

    private fun u32(bytes: ByteArray, at: Int): Long =
        ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL

    private fun u64(bytes: ByteArray, at: Int): Long =
        ByteBuffer.wrap(bytes, at, 8).order(ByteOrder.LITTLE_ENDIAN).long

    private fun w16(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = value.toByte()
        bytes[at + 1] = (value shr 8).toByte()
    }

    private fun w32(bytes: ByteArray, at: Int, value: Long) {
        bytes[at] = value.toByte()
        bytes[at + 1] = (value shr 8).toByte()
        bytes[at + 2] = (value shr 16).toByte()
        bytes[at + 3] = (value shr 24).toByte()
    }

    private fun w64(bytes: ByteArray, at: Int, value: Long) {
        w32(bytes, at, value)
        w32(bytes, at + 4, value ushr 32)
    }
}
