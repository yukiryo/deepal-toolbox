package dev.deepal.toolbox.apk

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 最小 ASN.1 DER 编码器：只覆盖本机签名需要写出的结构（证书、PKCS#7 SignedData）。
 * 不依赖 BouncyCastle 或 JDK 内部 API，宿主 JVM 与 Android 行为一致。
 */
internal object Der {
    private val utcTime = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)
    private val generalizedTime = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

    fun sequence(vararg parts: ByteArray): ByteArray = tagged(0x30, join(parts.asList()))

    fun setOf(vararg parts: ByteArray): ByteArray = tagged(0x31, join(parts.asList()))

    fun explicit(tag: Int, content: ByteArray): ByteArray = tagged(0xA0 or tag, content)

    fun integer(value: BigInteger): ByteArray = tagged(0x02, value.toByteArray())

    fun octetString(value: ByteArray): ByteArray = tagged(0x04, value)

    fun bitString(value: ByteArray, unusedBits: Int = 0): ByteArray =
        tagged(0x03, byteArrayOf(unusedBits.toByte()) + value)

    fun boolean(value: Boolean): ByteArray = tagged(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))

    fun nullValue(): ByteArray = byteArrayOf(0x05, 0x00)

    fun utf8String(value: String): ByteArray = tagged(0x0C, value.toByteArray(Charsets.UTF_8))

    /** RFC 5280：2049 及以前用 UTCTime，2050 起用 GeneralizedTime。 */
    fun time(value: ZonedDateTime): ByteArray {
        val utc = value.year < 2050
        val text = if (utc) utcTime.format(value) else generalizedTime.format(value)
        return tagged(if (utc) 0x17 else 0x18, text.toByteArray(Charsets.US_ASCII))
    }

    fun algorithm(oid: String): ByteArray = sequence(oid(oid), nullValue())

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        require(arcs.size >= 2) { "OID 不完整" }
        val body = ByteArrayOutputStream()
        body.write((arcs[0] * 40 + arcs[1]).toInt())
        for (arc in arcs.drop(2)) {
            val digits = ArrayList<Int>()
            var rest = arc
            digits.add((rest and 0x7F).toInt())
            rest = rest shr 7
            while (rest > 0) {
                digits.add(((rest and 0x7F) or 0x80).toInt())
                rest = rest shr 7
            }
            for (index in digits.indices.reversed()) body.write(digits[index])
        }
        return tagged(0x06, body.toByteArray())
    }

    fun join(parts: List<ByteArray>): ByteArray {
        val total = parts.sumOf { it.size }
        val result = ByteArray(total)
        var offset = 0
        for (part in parts) {
            part.copyInto(result, offset)
            offset += part.size
        }
        return result
    }

    private fun tagged(tag: Int, content: ByteArray): ByteArray {
        val header = ByteArrayOutputStream()
        header.write(tag)
        when {
            content.size < 0x80 -> header.write(content.size)
            content.size < 0x100 -> {
                header.write(0x81); header.write(content.size)
            }
            content.size < 0x10000 -> {
                header.write(0x82); header.write(content.size ushr 8); header.write(content.size)
            }
            else -> {
                header.write(0x83)
                header.write(content.size ushr 16)
                header.write(content.size ushr 8)
                header.write(content.size)
            }
        }
        return header.toByteArray() + content
    }
}
