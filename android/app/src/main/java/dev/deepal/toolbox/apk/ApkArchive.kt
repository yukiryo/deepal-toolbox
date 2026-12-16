package dev.deepal.toolbox.apk

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

enum class ApkArchiveStage(val code: String) {
    READ_EOCD("read_eocd"),
    READ_CD("read_cd"),
    READ_SIGNING_BLOCK("read_signing_block"),
    READ_LFH("read_lfh"),
    READ_DESCRIPTOR("read_descriptor"),
    READ_MANIFEST("read_manifest"),
    INFLATE("inflate"),
    VERIFY_CRC("verify_crc"),
    VERIFY_LIMIT("verify_limit")
}

enum class ApkArchiveReason(val code: String, val userMessage: String) {
    INVALID_ZIP(
        "invalid_zip",
        "所选文件不是有效的标准 APK 安装包，请重新获取完整安装包后重试。"
    ),
    UNSUPPORTED_FORMAT(
        "unsupported_format",
        "暂不支持此 APK 的压缩格式（如 ZIP64、分卷、加密或特殊压缩方式）。"
    ),
    MALFORMED_STRUCTURE(
        "malformed_structure",
        "安装包结构异常或已截断，暂不能安全修改。原文件未改变，请重新获取完整 APK 后重试。"
    ),
    UNSAFE_PATH(
        "unsafe_path",
        "安装包内包含不安全的文件路径，已停止处理。"
    ),
    DUPLICATE_ENTRY(
        "duplicate_entry",
        "安装包内存在重复条目，暂不能安全修改。"
    ),
    MISSING_MANIFEST(
        "missing_manifest",
        "安装包缺少 AndroidManifest.xml，无法修改。"
    ),
    MANIFEST_TOO_LARGE(
        "manifest_too_large",
        "安装包的 AndroidManifest.xml 超过 16 MiB 安全限额，暂不支持修改。"
    ),
    SIZE_LIMIT_EXCEEDED(
        "size_limit_exceeded",
        "安装包解压内容超过安全处理限额，暂不支持修改。"
    ),
    DECOMPRESS_FAILED(
        "decompress_failed",
        "安装包内部压缩数据解压失败，文件可能已损坏。原文件未改变，请重新获取完整 APK 后重试。"
    ),
    SIZE_MISMATCH(
        "size_mismatch",
        "安装包校验未通过（条目大小不符），文件可能已损坏或使用了特殊打包方式。原文件未改变；请重新获取完整 APK 后重试，并可导出诊断日志。"
    ),
    CRC_MISMATCH(
        "crc_mismatch",
        "安装包校验未通过，暂不能安全修改。文件可能已损坏，或使用了特殊打包方式。原文件未改变；请重新获取完整 APK 后重试，并可导出诊断日志。"
    ),
    DESCRIPTOR_MISMATCH(
        "descriptor_mismatch",
        "安装包校验未通过（数据描述符不符），文件可能已损坏或使用了特殊打包方式。原文件未改变；请重新获取完整 APK 后重试，并可导出诊断日志。"
    ),
    TRAILING_COMPRESSED_DATA(
        "trailing_compressed_data",
        "安装包内部压缩数据存在未识别尾部内容，暂不能安全修改。原文件未改变；请重新获取完整 APK 后重试，并可导出诊断日志。"
    )
}

/** 仅包含脱敏安全字段的结构化失败上下文，绝不携带原文件名、路径、URI 或包名。 */
data class ApkArchiveFailureDetail(
    val reason: ApkArchiveReason,
    val stage: ApkArchiveStage,
    val entryIndex: Int? = null,
    val entryKind: String? = null,
    val entryDigest: String? = null,
    val method: Int? = null,
    val flags: Int? = null,
    val lfhFlags: Int? = null,
    val cdCrc: Long? = null,
    val lfhCrc: Long? = null,
    val ddCrc: Long? = null,
    val actualCrc: Long? = null,
    val cdCompSize: Long? = null,
    val lfhCompSize: Long? = null,
    val cdUncompSize: Long? = null,
    val lfhUncompSize: Long? = null,
    val actualSize: Long? = null,
    val consumedCompBytes: Long? = null,
    val localOffset: Long? = null,
    val mismatchKind: String? = null
) {
    fun toDiagnosticFields(): String = buildList {
        add("reason=${reason.code}")
        add("stage=${stage.code}")
        entryIndex?.let { add("entry_idx=$it") }
        entryKind?.let { add("kind=$it") }
        entryDigest?.let { add("digest=$it") }
        method?.let { add("method=$it") }
        flags?.let { add("flags=0x${it.toString(16)}") }
        lfhFlags?.let { add("lfh_flags=0x${it.toString(16)}") }
        cdCrc?.let { add("cd_crc=${hex32(it)}") }
        lfhCrc?.let { add("lfh_crc=${hex32(it)}") }
        ddCrc?.let { add("dd_crc=${hex32(it)}") }
        actualCrc?.let { add("actual_crc=${hex32(it)}") }
        cdCompSize?.let { add("cd_comp=$it") }
        lfhCompSize?.let { add("lfh_comp=$it") }
        cdUncompSize?.let { add("cd_uncomp=$it") }
        lfhUncompSize?.let { add("lfh_uncomp=$it") }
        actualSize?.let { add("actual_size=$it") }
        consumedCompBytes?.let { add("consumed_comp=$it") }
        localOffset?.let { add("offset=$it") }
        mismatchKind?.let { add("diff=$it") }
    }.joinToString(" ")

    private fun hex32(value: Long): String = "0x%08x".format(value and 0xFFFF_FFFFL)
}

class ApkArchiveException(
    val detail: ApkArchiveFailureDetail,
    cause: Throwable? = null
) : IOException(detail.reason.userMessage, cause)

/** 共享的 APK/ZIP 中央目录只读索引、边界验证与内容核验层。 */
internal object ApkArchive {
    const val MANIFEST = "AndroidManifest.xml"
    const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024
    const val MAX_CENTRAL_BYTES = 64 * 1024 * 1024
    const val DEFAULT_MAX_UNCOMPRESSED_TOTAL = 2L * 1024 * 1024 * 1024
    const val ZIP32_LIMIT = 0xFFFF_FFFFL
    private const val IO_BUFFER_SIZE = 64 * 1024

    class Entry(
        val index: Int,
        val name: String,
        val nameBytes: ByteArray,
        val flags: Int,
        val method: Int,
        val dosTimeDate: Long,
        val crc32: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val dataOffset: Long,
        val localExtra: ByteArray,
        val centralRecord: ByteArray,
        val lfhCrc32: Long,
        val lfhCompressedSize: Long,
        val lfhUncompressedSize: Long,
        val hasLfhMetadataMismatch: Boolean
    )

    class Archive(
        val entries: List<Entry>,
        val comment: ByteArray,
        val normalizedLfhCount: Int
    )

    class EntryVerification(
        val sha256: ByteArray,
        val bytes: ByteArray? = null
    )

    class UncompressedBudget(private val limitBytes: Long) {
        var totalBytes: Long = 0L
            private set

        fun consume(bytes: Long, entry: Entry, currentEntrySize: Long) {
            if (bytes < 0) failLimit(entry, currentEntrySize)
            if (totalBytes > limitBytes - bytes) {
                totalBytes = limitBytes
                failLimit(entry, currentEntrySize)
            }
            totalBytes += bytes
        }

        private fun failLimit(entry: Entry, currentEntrySize: Long): Nothing {
            throw ApkArchiveException(
                ApkArchiveFailureDetail(
                    reason = ApkArchiveReason.SIZE_LIMIT_EXCEEDED,
                    stage = ApkArchiveStage.VERIFY_LIMIT,
                    entryIndex = entry.index,
                    entryKind = entryKind(entry.name),
                    entryDigest = entryDigest(entry.name),
                    method = entry.method,
                    flags = entry.flags,
                    cdUncompSize = entry.uncompressedSize,
                    actualSize = currentEntrySize
                )
            )
        }
    }

    fun read(file: RandomAccessFile, checkCancelled: () -> Unit = {}): Archive {
        val length = file.length()
        if (length < 22) fail(ApkArchiveReason.INVALID_ZIP, ApkArchiveStage.READ_EOCD)
        if (length >= ZIP32_LIMIT) fail(ApkArchiveReason.UNSUPPORTED_FORMAT, ApkArchiveStage.READ_EOCD)

        val tailLength = minOf(length, 22L + 0xFFFF).toInt()
        val tail = ByteArray(tailLength)
        file.seek(length - tailLength)
        file.readFully(tail)
        var eocdIndex = -1
        for (index in tail.size - 22 downTo 0) {
            if (u32(tail, index) == 0x06054b50L && index + 22 + u16(tail, index + 20) == tail.size) {
                eocdIndex = index
                break
            }
        }
        if (eocdIndex < 0) fail(ApkArchiveReason.INVALID_ZIP, ApkArchiveStage.READ_EOCD)

        val eocdOffset = length - tailLength + eocdIndex
        val disk = u16(tail, eocdIndex + 4)
        val centralDisk = u16(tail, eocdIndex + 6)
        val diskCount = u16(tail, eocdIndex + 8)
        val count = u16(tail, eocdIndex + 10)
        val centralSize = u32(tail, eocdIndex + 12)
        val centralOffset = u32(tail, eocdIndex + 16)
        if (disk != 0 || centralDisk != 0 || diskCount != count) {
            fail(ApkArchiveReason.UNSUPPORTED_FORMAT, ApkArchiveStage.READ_EOCD)
        }
        if (count == 0xFFFF || centralSize == ZIP32_LIMIT || centralOffset == ZIP32_LIMIT) {
            fail(ApkArchiveReason.UNSUPPORTED_FORMAT, ApkArchiveStage.READ_EOCD)
        }
        if (centralOffset + centralSize != eocdOffset || centralSize > MAX_CENTRAL_BYTES) {
            fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_EOCD)
        }

        val contentEnd = findContentEnd(file, centralOffset)
        val central = ByteArray(centralSize.toInt())
        file.seek(centralOffset)
        file.readFully(central)

        val entries = ArrayList<Entry>(count)
        val names = HashSet<String>()
        val ranges = ArrayList<LongArray>()
        var normalizedLfhCount = 0
        var at = 0

        for (index in 0 until count) {
            checkCancelled()
            if (at > central.size - 46 || u32(central, at) != 0x02014b50L) {
                fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_CD, entryIndex = index)
            }
            val nameLength = u16(central, at + 28)
            val extraLength = u16(central, at + 30)
            val commentLength = u16(central, at + 32)
            val recordLength = 46 + nameLength + extraLength + commentLength
            if (recordLength > central.size - at) {
                fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_CD, entryIndex = index)
            }
            val record = central.copyOfRange(at, at + recordLength)
            val nameBytes = record.copyOfRange(46, 46 + nameLength)
            val name = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(nameBytes)).toString()
            } catch (error: CharacterCodingException) {
                fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_CD, entryIndex = index, cause = error)
            }
            validateName(name, entryIndex = index)
            val kind = entryKind(name)
            val digest = entryDigest(name)
            if (!names.add(name)) {
                fail(
                    ApkArchiveReason.DUPLICATE_ENTRY,
                    ApkArchiveStage.READ_CD,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest
                )
            }

            // APPNOTE 只用低字节表示版本，部分打包器会写高字节（如 0x0314 仍是 2.0）。
            val flags = u16(record, 8)
            val method = u16(record, 10)
            val version = u16(record, 6) and 0xFF
            val crc = u32(record, 16)
            val compressed = u32(record, 20)
            val uncompressed = u32(record, 24)
            val localOffset = u32(record, 42)

            if (flags and 0x080E.inv() != 0 || (method != 0 && method != 8)) {
                fail(
                    ApkArchiveReason.UNSUPPORTED_FORMAT,
                    ApkArchiveStage.READ_CD,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest,
                    method = method,
                    flags = flags
                )
            }
            if (compressed == ZIP32_LIMIT || uncompressed == ZIP32_LIMIT ||
                localOffset == ZIP32_LIMIT || u16(record, 34) != 0 || version > 20
            ) {
                fail(
                    ApkArchiveReason.UNSUPPORTED_FORMAT,
                    ApkArchiveStage.READ_CD,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest,
                    method = method,
                    flags = flags,
                    localOffset = localOffset
                )
            }
            validateExtra(
                record.copyOfRange(46 + nameLength, 46 + nameLength + extraLength),
                ApkArchiveStage.READ_CD,
                index, kind, digest
            )

            if (localOffset + 30 > contentEnd) {
                fail(
                    ApkArchiveReason.MALFORMED_STRUCTURE,
                    ApkArchiveStage.READ_LFH,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest,
                    localOffset = localOffset
                )
            }
            val local = ByteArray(30)
            file.seek(localOffset)
            file.readFully(local)
            val lfhFlags = u16(local, 6)
            val lfhMethod = u16(local, 8)
            if (u32(local, 0) != 0x04034b50L || lfhFlags != flags || lfhMethod != method) {
                fail(
                    ApkArchiveReason.MALFORMED_STRUCTURE,
                    ApkArchiveStage.READ_LFH,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest,
                    method = method,
                    flags = flags,
                    lfhFlags = lfhFlags,
                    localOffset = localOffset,
                    mismatchKind = "lfh_flags_or_method"
                )
            }
            if (u32(local, 18) == ZIP32_LIMIT || u32(local, 22) == ZIP32_LIMIT) {
                fail(
                    ApkArchiveReason.UNSUPPORTED_FORMAT,
                    ApkArchiveStage.READ_LFH,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest,
                    method = method,
                    flags = flags,
                    localOffset = localOffset
                )
            }
            val localNameLength = u16(local, 26)
            val localExtraLength = u16(local, 28)
            val dataOffset = localOffset + 30 + localNameLength + localExtraLength
            if (dataOffset + compressed > contentEnd) {
                fail(
                    ApkArchiveReason.MALFORMED_STRUCTURE,
                    ApkArchiveStage.READ_LFH,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest,
                    method = method,
                    flags = flags,
                    cdCompSize = compressed,
                    localOffset = localOffset
                )
            }
            val localName = ByteArray(localNameLength)
            val localExtra = ByteArray(localExtraLength)
            file.readFully(localName)
            file.readFully(localExtra)
            if (!localName.contentEquals(nameBytes)) {
                fail(
                    ApkArchiveReason.MALFORMED_STRUCTURE,
                    ApkArchiveStage.READ_LFH,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest,
                    localOffset = localOffset,
                    mismatchKind = "lfh_name_mismatch"
                )
            }
            validateExtra(localExtra, ApkArchiveStage.READ_LFH, index, kind, digest)

            if (method == 0 && compressed != uncompressed) {
                fail(
                    ApkArchiveReason.SIZE_MISMATCH,
                    ApkArchiveStage.READ_LFH,
                    entryIndex = index,
                    entryKind = kind,
                    entryDigest = digest,
                    method = method,
                    flags = flags,
                    cdCompSize = compressed,
                    cdUncompSize = uncompressed,
                    localOffset = localOffset
                )
            }

            val lfhCrc = u32(local, 14)
            val lfhComp = u32(local, 18)
            val lfhUncomp = u32(local, 22)
            // 仅对无 DD 条目的冗余 LFH CRC/size 差异做登记并放行至内容校验，输出时会重建一致头部。
            val hasLfhMismatch = (flags and 8 == 0) &&
                (lfhCrc != crc || lfhComp != compressed || lfhUncomp != uncompressed)
            if (hasLfhMismatch) {
                normalizedLfhCount++
            }

            var rangeEnd = dataOffset + compressed
            if (flags and 8 != 0) {
                if (rangeEnd + 12 > contentEnd) {
                    fail(
                        ApkArchiveReason.MALFORMED_STRUCTURE,
                        ApkArchiveStage.READ_DESCRIPTOR,
                        entryIndex = index,
                        entryKind = kind,
                        entryDigest = digest,
                        method = method,
                        flags = flags,
                        cdCrc = crc,
                        cdCompSize = compressed,
                        cdUncompSize = uncompressed,
                        localOffset = localOffset
                    )
                }
                file.seek(rangeEnd)
                val descriptor = ByteArray(12)
                file.readFully(descriptor)
                val first = u32(descriptor, 0)
                val second = u32(descriptor, 4)
                val third = u32(descriptor, 8)
                var valid = first == crc && second == compressed && third == uncompressed
                var observedDdCrc = first
                if (!valid && first == 0x08074b50L && rangeEnd + 16 <= contentEnd) {
                    val last = ByteArray(4)
                    file.readFully(last)
                    val fourth = u32(last, 0)
                    valid = second == crc && third == compressed && fourth == uncompressed
                    observedDdCrc = second
                    rangeEnd += 4
                }
                if (!valid) {
                    fail(
                        ApkArchiveReason.DESCRIPTOR_MISMATCH,
                        ApkArchiveStage.READ_DESCRIPTOR,
                        entryIndex = index,
                        entryKind = kind,
                        entryDigest = digest,
                        method = method,
                        flags = flags,
                        cdCrc = crc,
                        ddCrc = observedDdCrc,
                        cdCompSize = compressed,
                        cdUncompSize = uncompressed,
                        localOffset = localOffset
                    )
                }
                rangeEnd += 12
            }

            ranges.add(longArrayOf(localOffset, rangeEnd, index.toLong()))
            entries.add(
                Entry(
                    index = index,
                    name = name,
                    nameBytes = nameBytes,
                    flags = flags,
                    method = method,
                    dosTimeDate = u32(record, 12),
                    crc32 = crc,
                    compressedSize = compressed,
                    uncompressedSize = uncompressed,
                    dataOffset = dataOffset,
                    localExtra = localExtra,
                    centralRecord = record,
                    lfhCrc32 = lfhCrc,
                    lfhCompressedSize = lfhComp,
                    lfhUncompressedSize = lfhUncomp,
                    hasLfhMetadataMismatch = hasLfhMismatch
                )
            )
            at += recordLength
        }

        if (at != central.size) {
            fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_CD)
        }
        val ordered = ranges.sortedBy { it[0] }
        for (i in 1 until ordered.size) {
            if (ordered[i][0] < ordered[i - 1][1]) {
                val overlapIdx = ordered[i][2].toInt()
                val overlapEntry = entries[overlapIdx]
                fail(
                    ApkArchiveReason.MALFORMED_STRUCTURE,
                    ApkArchiveStage.READ_CD,
                    entryIndex = overlapIdx,
                    entryKind = entryKind(overlapEntry.name),
                    entryDigest = entryDigest(overlapEntry.name),
                    localOffset = ordered[i][0],
                    mismatchKind = "entry_overlap"
                )
            }
        }
        return Archive(entries, tail.copyOfRange(eocdIndex + 22, tail.size), normalizedLfhCount)
    }

    fun verifyAndDigestEntry(
        source: RandomAccessFile,
        entry: Entry,
        buffer: ByteArray,
        budget: UncompressedBudget? = null,
        captureLimit: Int? = null,
        checkCancelled: () -> Unit = {}
    ): EntryVerification {
        val digest = MessageDigest.getInstance("SHA-256")
        val crc = CRC32()
        val capture = if (captureLimit != null) ByteArrayOutputStream() else null
        var count = 0L
        source.seek(entry.dataOffset)

        if (entry.method == 0) {
            var remaining = entry.compressedSize
            while (remaining > 0) {
                checkCancelled()
                val amount = minOf(buffer.size.toLong(), remaining).toInt()
                try {
                    source.readFully(buffer, 0, amount)
                } catch (error: IOException) {
                    failEntry(entry, ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.INFLATE, actualSize = count, cause = error)
                }
                remaining -= amount
                count += amount
                if (count > entry.uncompressedSize) {
                    failEntry(entry, ApkArchiveReason.SIZE_MISMATCH, ApkArchiveStage.INFLATE, actualSize = count)
                }
                budget?.consume(amount.toLong(), entry, count)
                crc.update(buffer, 0, amount)
                digest.update(buffer, 0, amount)
                appendCapture(capture, captureLimit, buffer, amount, entry, count)
            }
        } else {
            val inputBuffer = ByteArray(IO_BUFFER_SIZE)
            var compRemaining = entry.compressedSize
            val inflater = Inflater(true)
            try {
                while (!inflater.finished()) {
                    checkCancelled()
                    if (inflater.needsInput()) {
                        if (compRemaining <= 0L) break
                        val toRead = minOf(inputBuffer.size.toLong(), compRemaining).toInt()
                        try {
                            source.readFully(inputBuffer, 0, toRead)
                        } catch (error: IOException) {
                            failEntry(entry, ApkArchiveReason.DECOMPRESS_FAILED, ApkArchiveStage.INFLATE, actualSize = count, cause = error)
                        }
                        compRemaining -= toRead
                        inflater.setInput(inputBuffer, 0, toRead)
                    }
                    val produced = try {
                        inflater.inflate(buffer)
                    } catch (error: DataFormatException) {
                        failEntry(entry, ApkArchiveReason.DECOMPRESS_FAILED, ApkArchiveStage.INFLATE, actualSize = count, cause = error)
                    }
                    if (inflater.needsDictionary()) {
                        failEntry(entry, ApkArchiveReason.DECOMPRESS_FAILED, ApkArchiveStage.INFLATE, actualSize = count)
                    }
                    if (produced > 0) {
                        checkCancelled()
                        count += produced
                        if (count > entry.uncompressedSize) {
                            failEntry(entry, ApkArchiveReason.SIZE_MISMATCH, ApkArchiveStage.INFLATE, actualSize = count)
                        }
                        budget?.consume(produced.toLong(), entry, count)
                        crc.update(buffer, 0, produced)
                        digest.update(buffer, 0, produced)
                        appendCapture(capture, captureLimit, buffer, produced, entry, count)
                    } else if (!inflater.finished() && !inflater.needsInput()) {
                        failEntry(entry, ApkArchiveReason.DECOMPRESS_FAILED, ApkArchiveStage.INFLATE, actualSize = count)
                    }
                }
                if (!inflater.finished()) {
                    failEntry(entry, ApkArchiveReason.DECOMPRESS_FAILED, ApkArchiveStage.INFLATE, actualSize = count)
                }
                val consumed = inflater.bytesRead
                if (consumed != entry.compressedSize) {
                    failEntry(
                        entry,
                        ApkArchiveReason.TRAILING_COMPRESSED_DATA,
                        ApkArchiveStage.INFLATE,
                        actualSize = count,
                        consumedCompBytes = consumed
                    )
                }
            } finally {
                inflater.end()
            }
        }

        if (count != entry.uncompressedSize) {
            failEntry(entry, ApkArchiveReason.SIZE_MISMATCH, ApkArchiveStage.VERIFY_CRC, actualSize = count)
        }
        val actualCrc = crc.value
        if (actualCrc != entry.crc32) {
            val mismatchKind = if (entry.hasLfhMetadataMismatch) "lfh_and_actual_cd_crc" else "actual_cd_crc"
            failEntry(
                entry,
                ApkArchiveReason.CRC_MISMATCH,
                ApkArchiveStage.VERIFY_CRC,
                actualCrc = actualCrc,
                actualSize = count,
                mismatchKind = mismatchKind
            )
        }
        return EntryVerification(digest.digest(), capture?.toByteArray())
    }

    fun readManifest(file: File, checkCancelled: () -> Unit = {}): ByteArray =
        RandomAccessFile(file, "r").use { source ->
            val archive = read(source, checkCancelled)
            readManifest(source, archive, checkCancelled)
        }

    fun readManifest(source: RandomAccessFile, archive: Archive, checkCancelled: () -> Unit = {}): ByteArray {
        val manifest = findUniqueManifest(archive)
        if (manifest.uncompressedSize > MAX_MANIFEST_BYTES) {
            failEntry(
                manifest,
                ApkArchiveReason.MANIFEST_TOO_LARGE,
                ApkArchiveStage.READ_MANIFEST,
                actualSize = manifest.uncompressedSize
            )
        }
        val buffer = ByteArray(IO_BUFFER_SIZE)
        val verification = verifyAndDigestEntry(
            source = source,
            entry = manifest,
            buffer = buffer,
            budget = null,
            captureLimit = MAX_MANIFEST_BYTES,
            checkCancelled = checkCancelled
        )
        return verification.bytes ?: ByteArray(0)
    }

    fun findUniqueManifest(archive: Archive): Entry {
        val manifests = archive.entries.filter { it.name == MANIFEST }
        if (manifests.isEmpty()) {
            fail(ApkArchiveReason.MISSING_MANIFEST, ApkArchiveStage.READ_MANIFEST)
        }
        if (manifests.size > 1) {
            val second = manifests[1]
            fail(
                ApkArchiveReason.DUPLICATE_ENTRY,
                ApkArchiveStage.READ_MANIFEST,
                entryIndex = second.index,
                entryKind = entryKind(second.name),
                entryDigest = entryDigest(second.name)
            )
        }
        return manifests[0]
    }

    fun isOldSignature(name: String): Boolean {
        if (name.equals("META-INF/MANIFEST.MF", ignoreCase = true)) return true
        if (!name.startsWith("META-INF/", ignoreCase = true)) return false
        val leaf = name.substring(9)
        if (leaf.contains('/')) return false
        return leaf.startsWith("SIG-", ignoreCase = true) ||
            listOf(".SF", ".RSA", ".DSA", ".EC").any { leaf.endsWith(it, ignoreCase = true) }
    }

    fun validateName(name: String, entryIndex: Int? = null) {
        if (name.isEmpty() || name.startsWith('/') || name.contains('\\') || name.contains(':') ||
            name.any { it < ' ' } || name.split('/').any { it == "." || it == ".." } ||
            name.trimEnd('/').split('/').any { it.isEmpty() }
        ) {
            fail(ApkArchiveReason.UNSAFE_PATH, ApkArchiveStage.READ_CD, entryIndex = entryIndex)
        }
    }

    /** 去掉旧对齐字段；老版本 zipalign 会追加纯 0 填充，遇到全 0 尾部即停。 */
    fun withoutAlignment(fields: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        var at = 0
        while (at < fields.size) {
            if (isAllZero(fields, at)) break
            if (fields.size - at < 4) fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_LFH)
            val length = u16(fields, at + 2) + 4
            if (length > fields.size - at) fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_LFH)
            if (u16(fields, at) != 0xD935) output.write(fields, at, length)
            at += length
        }
        return output.toByteArray()
    }

    fun validateExtra(
        extra: ByteArray,
        stage: ApkArchiveStage = ApkArchiveStage.READ_CD,
        entryIndex: Int? = null,
        entryKind: String? = null,
        entryDigest: String? = null
    ) {
        var at = 0
        while (at < extra.size) {
            if (isAllZero(extra, at)) break
            if (extra.size - at < 4) {
                fail(
                    ApkArchiveReason.MALFORMED_STRUCTURE,
                    stage,
                    entryIndex = entryIndex,
                    entryKind = entryKind,
                    entryDigest = entryDigest
                )
            }
            val type = u16(extra, at)
            val length = u16(extra, at + 2)
            if (length > extra.size - at - 4) {
                fail(
                    ApkArchiveReason.MALFORMED_STRUCTURE,
                    stage,
                    entryIndex = entryIndex,
                    entryKind = entryKind,
                    entryDigest = entryDigest
                )
            }
            if (type == 1) {
                fail(
                    ApkArchiveReason.UNSUPPORTED_FORMAT,
                    stage,
                    entryIndex = entryIndex,
                    entryKind = entryKind,
                    entryDigest = entryDigest
                )
            }
            at += length + 4
        }
    }

    fun entryKind(name: String): String = when {
        name == MANIFEST -> "manifest"
        name.endsWith(".dex", ignoreCase = true) -> "dex"
        name == "resources.arsc" || name.startsWith("res/", ignoreCase = true) -> "resource"
        name.startsWith("lib/", ignoreCase = true) || name.endsWith(".so", ignoreCase = true) -> "native"
        name.startsWith("assets/", ignoreCase = true) -> "asset"
        name.startsWith("META-INF/", ignoreCase = true) -> "meta"
        else -> "other"
    }

    fun entryDigest(name: String): String = DiagnosticRedactor.digest(name)

    private fun findContentEnd(file: RandomAccessFile, centralOffset: Long): Long {
        if (centralOffset < 24) return centralOffset
        val footer = ByteArray(24)
        file.seek(centralOffset - 24)
        file.readFully(footer)
        if (!footer.copyOfRange(8, 24).contentEquals("APK Sig Block 42".toByteArray(Charsets.US_ASCII))) {
            return centralOffset
        }
        val size = u64(footer, 0)
        if (size < 24 || size > centralOffset - 8) {
            fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_SIGNING_BLOCK)
        }
        val start = centralOffset - size - 8
        val header = ByteArray(8)
        file.seek(start)
        file.readFully(header)
        if (u64(header, 0) != size) {
            fail(ApkArchiveReason.MALFORMED_STRUCTURE, ApkArchiveStage.READ_SIGNING_BLOCK)
        }
        return start
    }

    private fun appendCapture(
        capture: ByteArrayOutputStream?,
        captureLimit: Int?,
        buffer: ByteArray,
        amount: Int,
        entry: Entry,
        currentSize: Long
    ) {
        if (capture == null || captureLimit == null) return
        if (capture.size() + amount > captureLimit) {
            val reason = if (entry.name == MANIFEST) {
                ApkArchiveReason.MANIFEST_TOO_LARGE
            } else {
                ApkArchiveReason.SIZE_LIMIT_EXCEEDED
            }
            failEntry(entry, reason, ApkArchiveStage.READ_MANIFEST, actualSize = currentSize)
        }
        capture.write(buffer, 0, amount)
    }

    private fun isAllZero(bytes: ByteArray, from: Int): Boolean {
        for (index in from until bytes.size) if (bytes[index].toInt() != 0) return false
        return true
    }

    private fun failEntry(
        entry: Entry,
        reason: ApkArchiveReason,
        stage: ApkArchiveStage,
        actualCrc: Long? = null,
        actualSize: Long? = null,
        consumedCompBytes: Long? = null,
        mismatchKind: String? = null,
        cause: Throwable? = null
    ): Nothing {
        throw ApkArchiveException(
            ApkArchiveFailureDetail(
                reason = reason,
                stage = stage,
                entryIndex = entry.index,
                entryKind = entryKind(entry.name),
                entryDigest = entryDigest(entry.name),
                method = entry.method,
                flags = entry.flags,
                cdCrc = entry.crc32,
                lfhCrc = if (entry.flags and 8 == 0) entry.lfhCrc32 else null,
                actualCrc = actualCrc,
                cdCompSize = entry.compressedSize,
                lfhCompSize = if (entry.flags and 8 == 0) entry.lfhCompressedSize else null,
                cdUncompSize = entry.uncompressedSize,
                lfhUncompSize = if (entry.flags and 8 == 0) entry.lfhUncompressedSize else null,
                actualSize = actualSize,
                consumedCompBytes = consumedCompBytes,
                localOffset = entry.dataOffset,
                mismatchKind = mismatchKind
            ),
            cause
        )
    }

    private fun fail(
        reason: ApkArchiveReason,
        stage: ApkArchiveStage,
        entryIndex: Int? = null,
        entryKind: String? = null,
        entryDigest: String? = null,
        method: Int? = null,
        flags: Int? = null,
        lfhFlags: Int? = null,
        cdCrc: Long? = null,
        ddCrc: Long? = null,
        cdCompSize: Long? = null,
        cdUncompSize: Long? = null,
        localOffset: Long? = null,
        mismatchKind: String? = null,
        cause: Throwable? = null
    ): Nothing {
        throw ApkArchiveException(
            ApkArchiveFailureDetail(
                reason = reason,
                stage = stage,
                entryIndex = entryIndex,
                entryKind = entryKind,
                entryDigest = entryDigest,
                method = method,
                flags = flags,
                lfhFlags = lfhFlags,
                cdCrc = cdCrc,
                ddCrc = ddCrc,
                cdCompSize = cdCompSize,
                cdUncompSize = cdUncompSize,
                localOffset = localOffset,
                mismatchKind = mismatchKind
            ),
            cause
        )
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)

    private fun u64(bytes: ByteArray, at: Int): Long =
        u32(bytes, at) or (u32(bytes, at + 4) shl 32)
}
