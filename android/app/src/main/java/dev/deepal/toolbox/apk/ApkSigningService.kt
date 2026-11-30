package dev.deepal.toolbox.apk

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** 要写入目标 APK 的成员；`replaceExisting` 必须显式声明是否覆盖源包同名成员。 */
data class ApkPayloadChange(
    val name: String,
    val bytes: ByteArray,
    val replaceExisting: Boolean = false
)

data class ApkSigningResult(
    val certificateSha256: String,
    val entries: Int,
    val removedSignatures: Int
)

/**
 * 重写并重签普通单盘 APK：无关成员按原压缩方式原样复制（不重压），
 * 移除旧 v1 签名，写入 v1（JAR）签名与 APK Signature Scheme v2 签名块。
 */
object ApkSigningService {
    private const val MANIFEST = "AndroidManifest.xml"
    private const val MAX_MANIFEST = 64 * 1024 * 1024
    private const val MAX_PAYLOAD = 64 * 1024 * 1024
    private const val MAX_CENTRAL = 64 * 1024 * 1024
    private const val CHUNK = 1 shl 20
    private const val ZIP32_LIMIT = 0xFFFF_FFFFL
    private const val SIGNATURE_BLOCK_ID = 0x7109871AL
    private const val RSA_PKCS1_SHA256 = 0x0103L
    private const val OID_SHA256 = "2.16.840.1.101.3.4.2.1"
    private const val OID_RSA = "1.2.840.113549.1.1.1"
    private const val OID_SIGNED_DATA = "1.2.840.113549.1.7.2"
    private const val OID_DATA = "1.2.840.113549.1.7.1"

    fun rewriteAndSign(
        source: File,
        destination: File,
        manifestBytes: ByteArray,
        payloads: List<ApkPayloadChange>,
        keyDirectory: File
    ): ApkSigningResult {
        if (manifestBytes.isEmpty() || manifestBytes.size > MAX_MANIFEST) {
            throw IllegalArgumentException("AndroidManifest.xml 的大小无效。")
        }
        val sourcePath = source.canonicalFile
        val destinationPath = destination.canonicalFile
        if (sourcePath == destinationPath) throw IllegalArgumentException("输出文件不能覆盖原始 APK。")
        val snapshots = LinkedHashMap<String, ApkPayloadChange>()
        var total = 0L
        for (change in payloads) {
            try {
                validateName(change.name)
            } catch (error: IOException) {
                throw IllegalArgumentException("新增 APK 成员的路径不安全：${change.name}", error)
            }
            if (change.name.endsWith("/") || change.name.equals(MANIFEST, ignoreCase = true) ||
                isOldSignature(change.name) || change.name.toByteArray(Charsets.UTF_8).size > 0xFFFF ||
                change.bytes.isEmpty() || change.bytes.size > MAX_PAYLOAD
            ) throw IllegalArgumentException("APK 成员请求包含保留路径或不支持的大小：${change.name}")
            total += change.bytes.size
            if (total > MAX_PAYLOAD) throw IllegalArgumentException("新增 APK 成员总大小超出限额。")
            val snapshot = ApkPayloadChange(change.name, change.bytes.copyOf(), change.replaceExisting)
            if (snapshots.put(change.name, snapshot) != null) {
                throw IllegalArgumentException("APK 成员请求包含重复路径：${change.name}")
            }
        }
        RandomAccessFile(sourcePath, "r").use { input ->
            val archive = readArchive(input)
            val manifestEntry = archive.entries.firstOrNull { it.name == MANIFEST }
                ?: throw IOException("APK 中没有 AndroidManifest.xml。")
            val sourceNames = archive.entries.mapTo(HashSet()) { it.name }
            for (change in snapshots.values) {
                if (change.replaceExisting != sourceNames.contains(change.name)) {
                    throw IllegalArgumentException(
                        if (change.replaceExisting) "要求替换的 APK 成员不存在：${change.name}"
                        else "新增 APK 成员已存在，必须明确指定替换：${change.name}"
                    )
                }
            }
            val identity = LocalSigningKey.identity(keyDirectory)
            val certificateDer = identity.certificateDer
            val certificate = identity.certificate()
            val digests = ArrayList<Pair<String, ByteArray>>()
            val records = ArrayList<ByteArray>()
            var removedSignatures = 0
            val result: ApkSigningResult
            try {
                result = RandomAccessFile(destinationPath, "rw").use { output ->
                    output.setLength(0)
                    val buffer = ByteArray(64 * 1024)
                    for (entry in archive.entries) {
                        if (isOldSignature(entry.name)) {
                            removedSignatures++
                            continue
                        }
                        val digest = hashAndValidate(input, entry, buffer)
                        val replacement = snapshots[entry.name]?.takeIf { it.replaceExisting }
                        when {
                            entry.name == MANIFEST -> {
                                writeNewEntry(output, entry, manifestBytes, records)
                                digests.add(entry.name to sha256(manifestBytes))
                            }
                            replacement != null -> {
                                // 替换成员前仍要校验原成员，避免掩盖损坏的源包。
                                writeNewEntry(output, entry, replacement.bytes, records)
                                digests.add(entry.name to sha256(replacement.bytes))
                            }
                            else -> {
                                if (!entry.name.endsWith("/")) digests.add(entry.name to digest)
                                writeRawEntry(input, output, entry, records)
                            }
                        }
                    }
                    for (addition in snapshots.values.filter { !it.replaceExisting }) {
                        writeNewEntry(output, newEntry(addition.name), addition.bytes, records)
                        digests.add(addition.name to sha256(addition.bytes))
                    }
                    val (jarManifest, signatureFile) = buildJarMetadata(digests)
                    writeNewEntry(output, newEntry("META-INF/MANIFEST.MF"), jarManifest, records)
                    writeNewEntry(output, newEntry("META-INF/DEEPAL.SF"), signatureFile, records)
                    writeNewEntry(
                        output, newEntry("META-INF/DEEPAL.RSA"),
                        buildPkcs7(signatureFile, certificate, identity.privateKey), records
                    )
                    if (records.size >= 0xFFFF) throw IOException("APK 的文件数超出普通 ZIP 限制。")
                    val central = concat(records)
                    val signingBlockOffset = output.length()
                    checkZip32(signingBlockOffset)
                    val eocd = buildEocd(records.size, central.size.toLong(), signingBlockOffset, archive.comment)
                    val block = buildV2Block(
                        computeV2Digest(output, signingBlockOffset, central, eocd),
                        certificateDer,
                        identity.publicKeyDer(),
                        identity.privateKey
                    )
                    checkZip32(signingBlockOffset + block.size + central.size + eocd.size)
                    w32(eocd, 16, signingBlockOffset + block.size)
                    output.seek(signingBlockOffset)
                    output.write(block)
                    output.write(central)
                    output.write(eocd)
                    output.fd.sync()
                    ApkSigningResult(identity.certificateSha256, records.size, removedSignatures)
                }
            } catch (error: Throwable) {
                destination.delete()
                throw error
            }
            return result
        }
    }

    // ---- ZIP 读取 ----

    private class Entry(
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
        val centralRecord: ByteArray
    )

    private class Archive(val entries: List<Entry>, val comment: ByteArray)

    private fun readArchive(file: RandomAccessFile): Archive {
        val length = file.length()
        if (length < 22 || length >= ZIP32_LIMIT) throw IOException("APK 不是有效的普通 ZIP 文件。")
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
        if (eocdIndex < 0) throw IOException("APK 缺少完整的 ZIP 结束目录。")
        val eocdOffset = length - tailLength + eocdIndex
        val disk = u16(tail, eocdIndex + 4)
        val centralDisk = u16(tail, eocdIndex + 6)
        val diskCount = u16(tail, eocdIndex + 8)
        val count = u16(tail, eocdIndex + 10)
        val centralSize = u32(tail, eocdIndex + 12)
        val centralOffset = u32(tail, eocdIndex + 16)
        if (disk != 0 || centralDisk != 0 || diskCount != count) throw IOException("不支持分卷 ZIP APK。")
        if (count == 0xFFFF || centralSize == ZIP32_LIMIT || centralOffset == ZIP32_LIMIT) {
            throw IOException("不支持 ZIP64 APK。")
        }
        if (centralOffset + centralSize != eocdOffset || centralSize > MAX_CENTRAL) {
            throw IOException("APK 的中央目录位置或大小无效。")
        }
        val contentEnd = findContentEnd(file, centralOffset)
        val central = ByteArray(centralSize.toInt())
        file.seek(centralOffset)
        file.readFully(central)
        val entries = ArrayList<Entry>(count)
        val names = HashSet<String>()
        val ranges = ArrayList<LongArray>()
        var at = 0
        for (index in 0 until count) {
            if (at > central.size - 46 || u32(central, at) != 0x02014b50L) throw IOException("APK 中央目录损坏。")
            val nameLength = u16(central, at + 28)
            val extraLength = u16(central, at + 30)
            val commentLength = u16(central, at + 32)
            val recordLength = 46 + nameLength + extraLength + commentLength
            if (recordLength > central.size - at) throw IOException("APK 中央目录字段越界。")
            val record = central.copyOfRange(at, at + recordLength)
            val nameBytes = record.copyOfRange(46, 46 + nameLength)
            val name = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(nameBytes)).toString()
            } catch (error: CharacterCodingException) {
                throw IOException("APK 文件名不是有效的 UTF-8。", error)
            }
            validateName(name)
            if (!names.add(name)) throw IOException("APK 包含重复文件：$name")
            // APPNOTE 只用低字节表示版本，部分打包器会写高字节（如 0x0314 仍是 2.0）。
            val flags = u16(record, 8)
            val method = u16(record, 10)
            val version = u16(record, 6) and 0xFF
            val crc = u32(record, 16)
            val compressed = u32(record, 20)
            val uncompressed = u32(record, 24)
            val localOffset = u32(record, 42)
            if (flags and 0x080E.inv() != 0) throw IOException("不支持加密或特殊标记的 APK 成员。")
            if (method != 0 && method != 8) throw IOException("APK 包含不支持的压缩方法。")
            if (compressed == ZIP32_LIMIT || uncompressed == ZIP32_LIMIT || localOffset == ZIP32_LIMIT || u16(record, 34) != 0) {
                throw IOException("不支持 ZIP64 或分卷 APK。")
            }
            if (version > 20) throw IOException("APK 使用了不支持的 ZIP 扩展版本。")
            validateExtra(record.copyOfRange(46 + nameLength, 46 + nameLength + extraLength))
            if (localOffset + 30 > contentEnd) throw IOException("APK 的本地文件头越界。")
            val local = ByteArray(30)
            file.seek(localOffset)
            file.readFully(local)
            if (u32(local, 0) != 0x04034b50L || u16(local, 6) != flags || u16(local, 8) != method) {
                throw IOException("APK 的本地文件头与中央目录不一致。")
            }
            if (u32(local, 18) == ZIP32_LIMIT || u32(local, 22) == ZIP32_LIMIT) throw IOException("不支持 ZIP64 APK。")
            val localNameLength = u16(local, 26)
            val localExtraLength = u16(local, 28)
            val dataOffset = localOffset + 30 + localNameLength + localExtraLength
            if (dataOffset + compressed > contentEnd) throw IOException("APK 的成员数据越界。")
            val localName = ByteArray(localNameLength)
            val localExtra = ByteArray(localExtraLength)
            file.readFully(localName)
            file.readFully(localExtra)
            if (!localName.contentEquals(nameBytes)) throw IOException("APK 的两处文件名不一致。")
            validateExtra(localExtra)
            if (flags and 8 == 0 &&
                (u32(local, 14) != crc || u32(local, 18) != compressed || u32(local, 22) != uncompressed)
            ) throw IOException("APK 的两处成员大小或 CRC 不一致。")
            if (method == 0 && compressed != uncompressed) throw IOException("未压缩成员的大小不一致。")
            var rangeEnd = dataOffset + compressed
            if (flags and 8 != 0) {
                if (rangeEnd + 12 > contentEnd) throw IOException("APK 的数据描述符越界。")
                file.seek(rangeEnd)
                val descriptor = ByteArray(12)
                file.readFully(descriptor)
                var valid = u32(descriptor, 0) == crc && u32(descriptor, 4) == compressed && u32(descriptor, 8) == uncompressed
                if (!valid && u32(descriptor, 0) == 0x08074b50L && rangeEnd + 16 <= contentEnd) {
                    val last = ByteArray(4)
                    file.readFully(last)
                    valid = u32(descriptor, 4) == crc && u32(descriptor, 8) == compressed && u32(last, 0) == uncompressed
                    rangeEnd += 4
                }
                if (!valid) throw IOException("APK 的数据描述符与目录不一致。")
                rangeEnd += 12
            }
            ranges.add(longArrayOf(localOffset, rangeEnd))
            entries.add(Entry(name, nameBytes, flags, method, u32(record, 12), crc, compressed, uncompressed, dataOffset, localExtra, record))
            at += recordLength
        }
        if (at != central.size) throw IOException("APK 中央目录含有未识别数据。")
        val ordered = ranges.sortedBy { it[0] }
        for (index in 1 until ordered.size) {
            if (ordered[index][0] < ordered[index - 1][1]) throw IOException("APK 的成员数据相互重叠。")
        }
        return Archive(entries, tail.copyOfRange(eocdIndex + 22, tail.size))
    }

    private fun findContentEnd(file: RandomAccessFile, centralOffset: Long): Long {
        if (centralOffset < 24) return centralOffset
        val footer = ByteArray(24)
        file.seek(centralOffset - 24)
        file.readFully(footer)
        if (!footer.copyOfRange(8, 24).contentEquals("APK Sig Block 42".toByteArray(Charsets.US_ASCII))) return centralOffset
        val size = u64(footer, 0)
        if (size < 24 || size > centralOffset - 8) throw IOException("旧 APK 签名块长度无效。")
        val start = centralOffset - size - 8
        val header = ByteArray(8)
        file.seek(start)
        file.readFully(header)
        if (u64(header, 0) != size) throw IOException("旧 APK 签名块的两处长度不一致。")
        return start
    }

    private fun validateName(name: String) {
        if (name.isEmpty() || name.startsWith('/') || name.contains('\\') || name.contains(':') ||
            name.any { it < ' ' } || name.split('/').any { it == "." || it == ".." } ||
            name.trimEnd('/').split('/').any { it.isEmpty() }
        ) throw IOException("APK 含有不安全的成员路径。")
    }

    /** 去掉旧对齐字段；老版本 zipalign 会追加纯 0 填充，遇到全 0 尾部即停。 */
    private fun withoutAlignment(fields: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        var at = 0
        while (at < fields.size) {
            if (isAllZero(fields, at)) break
            if (fields.size - at < 4) throw IOException("ZIP 额外字段不完整。")
            val length = u16(fields, at + 2) + 4
            if (length > fields.size - at) throw IOException("ZIP 额外字段越界。")
            if (u16(fields, at) != 0xD935) output.write(fields, at, length)
            at += length
        }
        return output.toByteArray()
    }

    private fun validateExtra(extra: ByteArray) {
        var at = 0
        while (at < extra.size) {
            if (isAllZero(extra, at)) break
            if (extra.size - at < 4) throw IOException("ZIP 额外字段不完整。")
            val type = u16(extra, at)
            val length = u16(extra, at + 2)
            if (length > extra.size - at - 4) throw IOException("ZIP 额外字段越界。")
            if (type == 1) throw IOException("不支持 ZIP64 APK。")
            at += length + 4
        }
    }

    private fun isAllZero(bytes: ByteArray, from: Int): Boolean {
        for (index in from until bytes.size) if (bytes[index].toInt() != 0) return false
        return true
    }

    // ---- 成员读写 ----

    private fun hashAndValidate(source: RandomAccessFile, entry: Entry, buffer: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val crc = CRC32()
        var count = 0L
        source.seek(entry.dataOffset)
        val region = RegionInputStream(source, entry.compressedSize)
        val input: InputStream = if (entry.method == 0) region else InflaterInputStream(region, Inflater(true), 64 * 1024)
        input.use {
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                count += read
                if (count > entry.uncompressedSize) throw IOException("APK 的解压大小与目录不符。")
                digest.update(buffer, 0, read)
                crc.update(buffer, 0, read)
            }
        }
        if (count != entry.uncompressedSize || crc.value != entry.crc32) {
            throw IOException("APK 文件损坏，CRC 或大小不符：${entry.name}")
        }
        return digest.digest()
    }

    private fun writeRawEntry(source: RandomAccessFile, output: RandomAccessFile, entry: Entry, records: MutableList<ByteArray>) {
        writeHeader(output, entry, entry.crc32, entry.compressedSize, entry.uncompressedSize, records)
        source.seek(entry.dataOffset)
        var remaining = entry.compressedSize
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val amount = minOf(buffer.size.toLong(), remaining).toInt()
            source.readFully(buffer, 0, amount)
            output.write(buffer, 0, amount)
            remaining -= amount
        }
    }

    private fun writeNewEntry(output: RandomAccessFile, entry: Entry, bytes: ByteArray, records: MutableList<ByteArray>) {
        val compressed = if (entry.method == 8) deflate(bytes) else bytes
        val crc = CRC32().apply { update(bytes) }.value
        writeHeader(output, entry, crc, compressed.size.toLong(), bytes.size.toLong(), records)
        output.write(compressed)
    }

    private fun writeHeader(
        output: RandomAccessFile,
        entry: Entry,
        crc: Long,
        compressedSize: Long,
        uncompressedSize: Long,
        records: MutableList<ByteArray>
    ) {
        checkZip32(output.length())
        val offset = output.length()
        var extra = withoutAlignment(entry.localExtra)
        if (entry.method == 0) {
            val alignment = if (entry.name.endsWith(".so", ignoreCase = true)) 16384 else 4
            val dataStart = output.length() + 30 + entry.nameBytes.size + extra.size
            if (dataStart % alignment != 0L) {
                val padding = ((alignment - ((dataStart + 6) % alignment)) % alignment).toInt()
                val field = ByteArray(6 + padding)
                w16(field, 0, 0xD935)
                w16(field, 2, padding + 2)
                w16(field, 4, alignment)
                extra = extra + field
            }
        }
        if (extra.size > 0xFFFF) throw IOException("ZIP 的额外字段过长，无法对齐。")
        val flags = (entry.flags and 8.inv()) or 0x0800
        val header = ByteArray(30)
        w32(header, 0, 0x04034b50L)
        // 输出只使用 Store/Deflate 与 ZIP32，两处版本统一写 2.0。
        w16(header, 4, 20)
        w16(header, 6, flags)
        w16(header, 8, entry.method)
        w32(header, 10, entry.dosTimeDate)
        w32(header, 14, crc)
        w32(header, 18, compressedSize)
        w32(header, 22, uncompressedSize)
        w16(header, 26, entry.nameBytes.size)
        w16(header, 28, extra.size)
        output.write(header)
        output.write(entry.nameBytes)
        output.write(extra)
        val record = entry.centralRecord.copyOf()
        w16(record, 6, 20)
        w16(record, 8, flags)
        w32(record, 16, crc)
        w32(record, 20, compressedSize)
        w32(record, 24, uncompressedSize)
        w32(record, 42, offset)
        records.add(record)
    }

    private fun newEntry(name: String): Entry {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val record = ByteArray(46 + nameBytes.size)
        w32(record, 0, 0x02014b50L)
        w16(record, 4, 20)
        w16(record, 6, 20)
        w16(record, 28, nameBytes.size)
        nameBytes.copyInto(record, 46)
        return Entry(name, nameBytes, 0x0800, 0, 0L, 0L, 0L, 0L, 0L, ByteArray(0), record)
    }

    private fun isOldSignature(name: String): Boolean {
        if (name.equals("META-INF/MANIFEST.MF", ignoreCase = true)) return true
        if (!name.startsWith("META-INF/", ignoreCase = true)) return false
        val leaf = name.substring(9)
        if (leaf.contains('/')) return false
        return leaf.startsWith("SIG-", ignoreCase = true) ||
            listOf(".SF", ".RSA", ".DSA", ".EC").any { leaf.endsWith(it, ignoreCase = true) }
    }

    // ---- v1（JAR）签名 ----

    private fun buildJarMetadata(digests: List<Pair<String, ByteArray>>): Pair<ByteArray, ByteArray> {
        val main = "Manifest-Version: 1.0\r\nCreated-By: Deepal Toolbox\r\n\r\n".toByteArray(Charsets.UTF_8)
        val sections = digests.sortedBy { it.first }.map { (name, digest) ->
            name to (foldHeader("Name: $name") + "SHA-256-Digest: ${base64(digest)}\r\n\r\n").toByteArray(Charsets.UTF_8)
        }
        val manifest = concat(listOf(main) + sections.map { it.second })
        val signature = ByteArrayOutputStream()
        signature.write(
            ("Signature-Version: 1.0\r\nCreated-By: Deepal Toolbox\r\n" +
                "SHA-256-Digest-Manifest: ${base64(sha256(manifest))}\r\nX-Android-APK-Signed: 2\r\n\r\n")
                .toByteArray(Charsets.UTF_8)
        )
        for ((name, bytes) in sections) {
            signature.write((foldHeader("Name: $name") + "SHA-256-Digest: ${base64(sha256(bytes))}\r\n\r\n").toByteArray(Charsets.UTF_8))
        }
        return manifest to signature.toByteArray()
    }

    /** JAR 清单每行不超过 72 字节，超出按 UTF-8 字节折行。 */
    private fun foldHeader(text: String): String {
        val result = StringBuilder()
        var bytes = 0
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val rune = String(Character.toChars(codePoint))
            index += Character.charCount(codePoint)
            val size = rune.toByteArray(Charsets.UTF_8).size
            if (bytes + size > 72) {
                result.append("\r\n ")
                bytes = 1
            }
            result.append(rune)
            bytes += size
        }
        return result.append("\r\n").toString()
    }

    /** 分离式 PKCS#7 SignedData：不写 signedAttrs，签名直接覆盖 SF 字节。 */
    private fun buildPkcs7(signatureFile: ByteArray, certificate: X509Certificate, privateKey: PrivateKey): ByteArray {
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(signatureFile)
            sign()
        }
        val digestAlgorithm = Der.algorithm(OID_SHA256)
        val signerInfo = Der.sequence(
            Der.integer(BigInteger.ONE),
            Der.sequence(
                certificate.issuerX500Principal.encoded,
                Der.integer(certificate.serialNumber)
            ),
            digestAlgorithm,
            Der.algorithm(OID_RSA),
            Der.octetString(signature)
        )
        val signedData = Der.sequence(
            Der.integer(BigInteger.ONE),
            Der.setOf(digestAlgorithm),
            Der.sequence(Der.oid(OID_DATA)),
            Der.explicit(0, certificate.encoded),
            Der.setOf(signerInfo)
        )
        return Der.sequence(Der.oid(OID_SIGNED_DATA), Der.explicit(0, signedData))
    }

    // ---- v2 签名块 ----

    private fun computeV2Digest(output: RandomAccessFile, contentLength: Long, central: ByteArray, eocd: ByteArray): ByteArray {
        val chunks = chunkCount(contentLength) + chunkCount(central.size.toLong()) + chunkCount(eocd.size.toLong())
        val top = MessageDigest.getInstance("SHA-256")
        val prefix = ByteArray(5)
        prefix[0] = 0x5A
        w32(prefix, 1, chunks)
        top.update(prefix)
        val buffer = ByteArray(CHUNK)
        output.seek(0)
        var remaining = contentLength
        while (remaining > 0) {
            val amount = minOf(CHUNK.toLong(), remaining).toInt()
            output.readFully(buffer, 0, amount)
            top.update(chunkDigest(buffer, amount))
            remaining -= amount
        }
        hashSection(top, central, buffer)
        hashSection(top, eocd, buffer)
        return top.digest()
    }

    private fun hashSection(top: MessageDigest, section: ByteArray, buffer: ByteArray) {
        var offset = 0
        while (offset < section.size) {
            val amount = minOf(CHUNK, section.size - offset)
            section.copyInto(buffer, 0, offset, offset + amount)
            top.update(chunkDigest(buffer, amount))
            offset += amount
        }
    }

    private fun chunkDigest(buffer: ByteArray, length: Int): ByteArray {
        val header = ByteArray(5)
        header[0] = 0xA5.toByte()
        w32(header, 1, length.toLong())
        return MessageDigest.getInstance("SHA-256").run {
            update(header)
            update(buffer, 0, length)
            digest()
        }
    }

    private fun chunkCount(length: Long): Long = (length + CHUNK - 1) / CHUNK

    private fun buildV2Block(
        digest: ByteArray,
        certificateDer: ByteArray,
        publicKeyDer: ByteArray,
        privateKey: PrivateKey
    ): ByteArray {
        val signedData = concat(
            listOf(
                lp(lp(concat(listOf(u32(RSA_PKCS1_SHA256), lp(digest))))),
                lp(lp(certificateDer)),
                u32(0)
            )
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(signedData)
            sign()
        }
        val signer = concat(
            listOf(
                lp(signedData),
                lp(lp(concat(listOf(u32(RSA_PKCS1_SHA256), lp(signature))))),
                lp(publicKeyDer)
            )
        )
        val value = lp(lp(signer))
        val size = 36L + value.size
        return concat(
            listOf(
                u64(size),
                u64(4L + value.size),
                u32(SIGNATURE_BLOCK_ID),
                value,
                u64(size),
                "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
            )
        )
    }

    private fun buildEocd(count: Int, centralLength: Long, centralOffset: Long, comment: ByteArray): ByteArray {
        val data = ByteArray(22 + comment.size)
        w32(data, 0, 0x06054b50L)
        w16(data, 8, count)
        w16(data, 10, count)
        w32(data, 12, centralLength)
        w32(data, 16, centralOffset)
        w16(data, 20, comment.size)
        comment.copyInto(data, 22)
        return data
    }

    private fun checkZip32(size: Long) {
        if (size < 0 || size >= ZIP32_LIMIT) throw IOException("不支持需要 ZIP64 的 APK。")
    }

    // ---- 字节工具 ----

    private fun deflate(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            DeflaterOutputStream(output, deflater, 64 * 1024).use { it.write(bytes) }
        } finally {
            deflater.end()
        }
        return output.toByteArray()
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun lp(bytes: ByteArray): ByteArray = concat(listOf(u32(bytes.size.toLong()), bytes))

    private fun u32(value: Long): ByteArray = ByteArray(4).also { w32(it, 0, value) }

    private fun u64(value: Long): ByteArray = ByteArray(8).also { w64(it, 0, value) }

    private fun concat(parts: List<ByteArray>): ByteArray = Der.join(parts)

    private fun u16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)

    private fun u64(bytes: ByteArray, at: Int): Long =
        u32(bytes, at) or (u32(bytes, at + 4) shl 32)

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

    /** 只读取指定长度的一段成员数据，避免把整个成员载入内存。 */
    private class RegionInputStream(private val file: RandomAccessFile, private var remaining: Long) : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (remaining <= 0) return -1
            val amount = minOf(length.toLong(), remaining).toInt()
            file.readFully(buffer, offset, amount)
            remaining -= amount
            return amount
        }
    }
}
