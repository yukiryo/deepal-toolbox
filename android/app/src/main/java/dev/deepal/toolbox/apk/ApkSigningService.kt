package dev.deepal.toolbox.apk

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.math.BigInteger
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** 要写入目标 APK 的成员；`replaceExisting` 必须显式声明是否覆盖源包同名成员。 */
data class ApkPayloadChange(
    val name: String,
    val bytes: ByteArray,
    val replaceExisting: Boolean = false
)

data class ApkSigningResult(
    val certificateSha256: String,
    val entries: Int,
    val removedSignatures: Int,
    val normalizedLfhEntries: Int = 0
)

/**
 * 重写并重签普通单盘 APK：无关成员按原压缩方式原样复制（不重压），
 * 移除旧 v1 签名，写入 v1（JAR）签名与 APK Signature Scheme v2 签名块。
 */
object ApkSigningService {
    private const val MANIFEST = ApkArchive.MANIFEST
    private const val MAX_MANIFEST = ApkArchive.MAX_MANIFEST_BYTES
    private const val MAX_PAYLOAD = 64 * 1024 * 1024
    private const val CHUNK = 1 shl 20
    private const val ZIP32_LIMIT = ApkArchive.ZIP32_LIMIT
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
    ): ApkSigningResult = rewriteAndSign(
        source = source,
        destination = destination,
        manifestBytes = manifestBytes,
        payloads = payloads,
        keyDirectory = keyDirectory,
        maxUncompressedTotal = ApkArchive.DEFAULT_MAX_UNCOMPRESSED_TOTAL,
        checkCancelled = {}
    )

    internal fun rewriteAndSign(
        source: File,
        destination: File,
        manifestBytes: ByteArray,
        payloads: List<ApkPayloadChange>,
        keyDirectory: File,
        maxUncompressedTotal: Long = ApkArchive.DEFAULT_MAX_UNCOMPRESSED_TOTAL,
        checkCancelled: () -> Unit = {}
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
                ApkArchive.validateName(change.name)
            } catch (error: IOException) {
                throw IllegalArgumentException("新增 APK 成员的路径不安全：${change.name}", error)
            }
            if (change.name.endsWith("/") || change.name.equals(MANIFEST, ignoreCase = true) ||
                ApkArchive.isOldSignature(change.name) || change.name.toByteArray(Charsets.UTF_8).size > 0xFFFF ||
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
            val archive = ApkArchive.read(input, checkCancelled)
            ApkArchive.findUniqueManifest(archive)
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
            val budget = ApkArchive.UncompressedBudget(maxUncompressedTotal)
            var removedSignatures = 0
            val result: ApkSigningResult
            try {
                result = RandomAccessFile(destinationPath, "rw").use { output ->
                    output.setLength(0)
                    val buffer = ByteArray(64 * 1024)
                    for (entry in archive.entries) {
                        checkCancelled()
                        if (ApkArchive.isOldSignature(entry.name)) {
                            removedSignatures++
                            continue
                        }
                        val digest = ApkArchive.verifyAndDigestEntry(
                            source = input,
                            entry = entry,
                            buffer = buffer,
                            budget = budget,
                            checkCancelled = checkCancelled
                        ).sha256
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
                                writeRawEntry(input, output, entry, records, checkCancelled)
                            }
                        }
                    }
                    for (addition in snapshots.values.filter { !it.replaceExisting }) {
                        checkCancelled()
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
                        computeV2Digest(output, signingBlockOffset, central, eocd, checkCancelled),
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
                    ApkSigningResult(
                        identity.certificateSha256,
                        records.size,
                        removedSignatures,
                        archive.normalizedLfhCount
                    )
                }
            } catch (error: Throwable) {
                destination.delete()
                throw error
            }
            return result
        }
    }

    // ---- 成员写入 ----

    private fun writeRawEntry(
        source: RandomAccessFile,
        output: RandomAccessFile,
        entry: ApkArchive.Entry,
        records: MutableList<ByteArray>,
        checkCancelled: () -> Unit
    ) {
        writeHeader(output, entry, entry.crc32, entry.compressedSize, entry.uncompressedSize, records)
        source.seek(entry.dataOffset)
        var remaining = entry.compressedSize
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            checkCancelled()
            val amount = minOf(buffer.size.toLong(), remaining).toInt()
            source.readFully(buffer, 0, amount)
            output.write(buffer, 0, amount)
            remaining -= amount
        }
    }

    private fun writeNewEntry(
        output: RandomAccessFile,
        entry: ApkArchive.Entry,
        bytes: ByteArray,
        records: MutableList<ByteArray>
    ) {
        val compressed = if (entry.method == 8) deflate(bytes) else bytes
        val crc = CRC32().apply { update(bytes) }.value
        writeHeader(output, entry, crc, compressed.size.toLong(), bytes.size.toLong(), records)
        output.write(compressed)
    }

    private fun writeHeader(
        output: RandomAccessFile,
        entry: ApkArchive.Entry,
        crc: Long,
        compressedSize: Long,
        uncompressedSize: Long,
        records: MutableList<ByteArray>
    ) {
        checkZip32(output.length())
        val offset = output.length()
        var extra = ApkArchive.withoutAlignment(entry.localExtra)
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

    private fun newEntry(name: String): ApkArchive.Entry {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val record = ByteArray(46 + nameBytes.size)
        w32(record, 0, 0x02014b50L)
        w16(record, 4, 20)
        w16(record, 6, 20)
        w16(record, 28, nameBytes.size)
        nameBytes.copyInto(record, 46)
        return ApkArchive.Entry(
            index = -1,
            name = name,
            nameBytes = nameBytes,
            flags = 0x0800,
            method = 0,
            dosTimeDate = 0L,
            crc32 = 0L,
            compressedSize = 0L,
            uncompressedSize = 0L,
            dataOffset = 0L,
            localExtra = ByteArray(0),
            centralRecord = record,
            lfhCrc32 = 0L,
            lfhCompressedSize = 0L,
            lfhUncompressedSize = 0L,
            hasLfhMetadataMismatch = false
        )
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

    private fun computeV2Digest(
        output: RandomAccessFile,
        contentLength: Long,
        central: ByteArray,
        eocd: ByteArray,
        checkCancelled: () -> Unit
    ): ByteArray {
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
            checkCancelled()
            val amount = minOf(CHUNK.toLong(), remaining).toInt()
            output.readFully(buffer, 0, amount)
            top.update(chunkDigest(buffer, amount))
            remaining -= amount
        }
        hashSection(top, central, buffer, checkCancelled)
        hashSection(top, eocd, buffer, checkCancelled)
        return top.digest()
    }

    private fun hashSection(top: MessageDigest, section: ByteArray, buffer: ByteArray, checkCancelled: () -> Unit) {
        var offset = 0
        while (offset < section.size) {
            checkCancelled()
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
