package dev.deepal.toolbox.apk

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.RSAPublicKeySpec
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 本机 APK 签名身份：自签证书 DER + 对应 RSA 私钥。 */
class SigningIdentity(
    val certificateDer: ByteArray,
    val privateKey: PrivateKey
) {
    val certificateSha256: String by lazy {
        MessageDigest.getInstance("SHA-256").digest(certificateDer)
            .joinToString("") { "%02x".format(it) }
    }

    fun certificate(): X509Certificate =
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certificateDer)) as X509Certificate

    fun publicKeyDer(): ByteArray {
        val key = privateKey as? RSAPrivateCrtKey ?: throw IOException("本地签名私钥不是 RSA 私钥。")
        return KeyFactory.getInstance("RSA")
            .generatePublic(RSAPublicKeySpec(key.modulus, key.publicExponent))
            .encoded
    }
}

/**
 * 本机签名密钥的加载与生成，格式沿用 C# 版：8 字节魔数 `DPTKEY01` +
 * int32 LE 证书长度 + 证书 DER + int32 LE PKCS#8 私钥长度 + 私钥。
 * 只有沿用既有密钥文件，用户旧包才能覆盖升级。
 */
object LocalSigningKey {
    const val KEY_FILE_NAME = "apk-signing-key-v1.key"
    private const val LOCK_FILE_NAME = "apk-signing-key.lock"
    private const val MAGIC = "DPTKEY01"
    private const val MAX_KEY_FILE = 65536
    private const val SUBJECT_CN = "Deepal Toolbox Local APK Signing"
    private const val OID_COMMON_NAME = "2.5.4.3"
    private const val OID_KEY_USAGE = "2.5.29.15"
    private const val OID_SHA256_WITH_RSA = "1.2.840.113549.1.1.11"

    // 签名是低频重活，进程内串行化，避免同进程多线程触发 OverlappingFileLockException。
    private val processLock = ReentrantLock()

    fun keyFile(directory: File): File = File(directory, KEY_FILE_NAME)

    fun identity(directory: File): SigningIdentity = processLock.withLock {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("无法创建本机签名目录。")
        }
        val lockFile = File(directory, LOCK_FILE_NAME)
        RandomAccessFile(lockFile, "rw").use { handle ->
            val lock = handle.channel.lock()
            try {
                val keyFile = keyFile(directory)
                if (keyFile.isFile) load(keyFile) else create(directory, keyFile)
            } finally {
                lock.release()
            }
        }
    }

    private fun create(directory: File, keyFile: File): SigningIdentity {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
        val pair = generator.generateKeyPair()
        val certificateDer = selfSignedCertificate(pair)
        val pkcs8 = pair.private.encoded
        val payload = ByteArrayOutputStream().apply {
            write(MAGIC.toByteArray(Charsets.US_ASCII))
            writeLe32(certificateDer.size)
            write(certificateDer)
            writeLe32(pkcs8.size)
            write(pkcs8)
        }.toByteArray()
        val temporary = File(directory, "$KEY_FILE_NAME.${UUID.randomUUID().toString().replace("-", "")}.tmp")
        try {
            if (!temporary.createNewFile()) throw IOException("无法创建本机签名临时文件。")
            restrictToOwner(temporary)
            FileOutputStream(temporary).use { output ->
                output.write(payload)
                output.fd.sync()
            }
            if (!temporary.renameTo(keyFile)) throw IOException("本机签名密钥写入失败。")
        } finally {
            payload.fill(0)
            pkcs8.fill(0)
            if (temporary.exists()) temporary.delete()
        }
        return load(keyFile)
    }

    private fun load(keyFile: File): SigningIdentity {
        if (keyFile.length() > MAX_KEY_FILE) throw IOException("本机签名密钥文件过大。")
        val stored = keyFile.readBytes()
        var pkcs8: ByteArray? = null
        try {
            if (stored.size < 16 || !stored.copyOfRange(0, 8).contentEquals(MAGIC.toByteArray(Charsets.US_ASCII))) {
                throw IOException("本机签名密钥格式不正确。")
            }
            val certificateLength = readLe32(stored, 8)
            if (certificateLength <= 0 || certificateLength > stored.size - 16) {
                throw IOException("本机签名证书长度不正确。")
            }
            val keyLength = readLe32(stored, 12 + certificateLength)
            if (keyLength <= 0 || keyLength != stored.size - 16 - certificateLength) {
                throw IOException("本机签名私钥长度不正确。")
            }
            val certificateDer = stored.copyOfRange(12, 12 + certificateLength)
            pkcs8 = stored.copyOfRange(16 + certificateLength, 16 + certificateLength + keyLength)
            val privateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
            val certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(certificateDer)) as X509Certificate
            val certificateKey = certificate.publicKey as? RSAPublicKey
            val privateRsa = privateKey as? RSAPrivateCrtKey
            if (certificateKey == null || privateRsa == null || certificateKey.modulus != privateRsa.modulus) {
                throw IOException("本机签名证书和私钥不匹配。")
            }
            return SigningIdentity(certificateDer, privateKey)
        } finally {
            stored.fill(0)
            pkcs8?.fill(0)
        }
    }

    private fun selfSignedCertificate(pair: KeyPair): ByteArray {
        val now = ZonedDateTime.now(ZoneOffset.UTC)
        val name = Der.sequence(
            Der.setOf(Der.sequence(Der.oid(OID_COMMON_NAME), Der.utf8String(SUBJECT_CN)))
        )
        val algorithm = Der.algorithm(OID_SHA256_WITH_RSA)
        val extensions = Der.explicit(
            3,
            Der.sequence(
                Der.sequence(
                    Der.oid(OID_KEY_USAGE),
                    Der.boolean(true),
                    // BIT STRING 03 02 07 80 = digitalSignature
                    Der.octetString(Der.bitString(byteArrayOf(0x80.toByte()), unusedBits = 7))
                )
            )
        )
        val serial = BigInteger(1, ByteArray(8).also { SecureRandom().nextBytes(it) })
        val tbs = Der.sequence(
            Der.explicit(0, Der.integer(BigInteger.valueOf(2))),
            Der.integer(serial),
            algorithm,
            name,
            Der.sequence(Der.time(now.minusDays(1)), Der.time(now.plusYears(30))),
            name,
            pair.public.encoded,
            extensions
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(pair.private)
            update(tbs)
            sign()
        }
        return Der.sequence(tbs, algorithm, Der.bitString(signature))
    }

    private fun restrictToOwner(file: File) {
        val path = file.toPath()
        if (!path.fileSystem.supportedFileAttributeViews().contains("posix")) return
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
    }

    private fun ByteArrayOutputStream.writeLe32(value: Int) {
        write(value)
        write(value ushr 8)
        write(value ushr 16)
        write(value ushr 24)
    }

    private fun readLe32(bytes: ByteArray, at: Int): Int {
        if (at < 0 || at + 4 > bytes.size) throw IOException("本机签名密钥格式不正确。")
        return (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or
            ((bytes[at + 3].toInt() and 0xFF) shl 24)
    }
}
