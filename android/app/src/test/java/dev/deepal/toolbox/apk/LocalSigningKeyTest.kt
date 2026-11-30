package dev.deepal.toolbox.apk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LocalSigningKeyTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun le32(bytes: ByteArray, at: Int): Int =
        ByteBuffer.wrap(bytes, at, 4).order(ByteOrder.LITTLE_ENDIAN).int

    @Test
    fun createsKeyThenReloadsSameIdentity() {
        val directory = File(temporary.root, "signing")
        val first = LocalSigningKey.identity(directory)

        val keyFile = LocalSigningKey.keyFile(directory)
        assertTrue("密钥文件名必须沿用 C# 版", keyFile.isFile)
        assertEquals("apk-signing-key-v1.key", keyFile.name)
        assertTrue("缺少锁文件", File(directory, "apk-signing-key.lock").isFile)

        val bytes = keyFile.readBytes()
        assertEquals("DPTKEY01", String(bytes, 0, 8, Charsets.US_ASCII))
        val certificateLength = le32(bytes, 8)
        val keyLength = le32(bytes, 12 + certificateLength)
        assertEquals("密钥文件长度必须与两段长度字段自洽", bytes.size, 16 + certificateLength + keyLength)
        assertTrue("RSA 2048 证书长度异常：$certificateLength", certificateLength > 500)
        assertTrue("PKCS#8 私钥长度异常：$keyLength", keyLength > 1000)

        val second = LocalSigningKey.identity(directory)
        assertEquals("同一密钥目录必须得到同一证书指纹", first.certificateSha256, second.certificateSha256)
        assertEquals(64, first.certificateSha256.length)
        assertEquals(first.certificateSha256, second.certificateSha256)

        val certificate = first.certificate()
        certificate.verify(certificate.publicKey)
        assertEquals("CN=Deepal Toolbox Local APK Signing", certificate.subjectX500Principal.name)
        assertEquals("SHA256withRSA", certificate.sigAlgName)
        assertEquals("自签证书不是 CA", -1, certificate.basicConstraints)
        assertTrue("证书有效期应覆盖 30 年", certificate.notAfter.time - certificate.notBefore.time > 30L * 365 * 24 * 3600 * 1000)
        assertTrue("私钥必须是 RSA", first.privateKey.algorithm == "RSA")
        assertTrue("必须能取出 SPKI 公钥", first.publicKeyDer().size > 200)
    }

    @Test
    fun restrictsKeyFileToOwner() {
        val directory = File(temporary.root, "permissions")
        LocalSigningKey.identity(directory)
        val path = LocalSigningKey.keyFile(directory).toPath()
        if (!path.fileSystem.supportedFileAttributeViews().contains("posix")) return
        assertEquals(
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            Files.getPosixFilePermissions(path)
        )
    }

    @Test
    fun concurrentFirstUseKeepsOneKey() {
        val directory = File(temporary.root, "concurrent")
        val ready = CountDownLatch(1)
        val started = CountDownLatch(4)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 4).map {
                pool.submit<String> {
                    started.countDown()
                    ready.await(10, TimeUnit.SECONDS)
                    LocalSigningKey.identity(directory).certificateSha256
                }
            }
            started.await(10, TimeUnit.SECONDS)
            ready.countDown()
            val fingerprints = futures.map { it.get(60, TimeUnit.SECONDS) }
            assertEquals("并发首次使用必须只生成一套身份", 1, fingerprints.toSet().size)
            assertEquals(
                fingerprints[0],
                LocalSigningKey.identity(directory).certificateSha256
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun rejectsCorruptedKeyFile() {
        val directory = File(temporary.root, "corrupted").apply { mkdirs() }
        val keyFile = LocalSigningKey.keyFile(directory)
        keyFile.writeBytes("DPTKEY01\u0000\u0000\u0000\u0001".toByteArray(Charsets.ISO_8859_1))
        try {
            LocalSigningKey.identity(directory)
            fail("损坏的密钥文件被接受")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("长度") || expected.message.orEmpty().contains("格式"))
        }
    }
}
