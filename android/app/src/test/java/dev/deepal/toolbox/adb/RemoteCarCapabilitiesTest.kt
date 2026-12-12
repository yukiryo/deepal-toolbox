package dev.deepal.toolbox.adb

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.Base64
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics

class RemoteCarCapabilitiesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val car = AdbEndpoint("192.0.2.20", 5555, networkId = 1)

    @Test fun cancellingAnOverwritePreservesTheExistingFileAndOnlyCleansTheTemporaryFile() {
        fixture().use { fixture ->
            val file = temporary.newFile("same.txt").apply { writeText("new") }
            fixture.device.remoteFiles["/sdcard/Download/same.txt"] = "old".toByteArray()
            try { fixture.capabilities.pushFile(file, isCancelled = { true }); fail("取消却成功") }
            catch (_: IllegalStateException) { }
            assertEquals("old", fixture.device.remoteFiles.getValue("/sdcard/Download/same.txt").toString(Charsets.UTF_8))
            assertFalse(fixture.device.companionCommands.any { it.contains("mv -f") })
            fixture.device.companionCommands.filter { it.contains("rm -f --") }.forEach {
                assertTrue(it.contains(".deepal-") && it.contains(".tmp"))
            }
        }
    }

    @Test fun successfulOverwriteMovesTheCompleteTemporaryFileToItsTarget() {
        fixture().use { fixture ->
            val file = temporary.newFile("same.txt").apply { writeText("new data") }
            fixture.device.remoteFiles["/sdcard/Download/same.txt"] = "old".toByteArray()
            val result = fixture.capabilities.pushFile(file)
            assertEquals(file.length(), result.bytes)
            assertEquals("/sdcard/Download/same.txt", result.remotePath)
            assertEquals("new data", fixture.device.remoteFiles.getValue(result.remotePath).toString(Charsets.UTF_8))
            assertTrue(fixture.device.lastSendPath.contains(".deepal-"))
            assertFalse(fixture.device.remoteFiles.containsKey(fixture.device.lastSendPath))
        }
    }

    @Test fun conflictProbeFailureCannotBeTreatedAsAMissingFile() {
        fixture().use { fixture ->
            val file = temporary.newFile("same.txt").apply { writeText("new") }
            fixture.device.companionResponse = { 1 to "permission denied" }
            listOf(FileConflictAction.CANCEL, FileConflictAction.KEEP_BOTH).forEach { conflict ->
                try { fixture.capabilities.pushFile(file, conflict = conflict); fail("冲突检查失败仍开始上传") }
                catch (_: IllegalStateException) { }
            }
            assertEquals(0, fixture.device.uploadedBytes)
            assertFalse(fixture.device.companionCommands.any { it.contains("rm -f") })
        }
    }

    @Test fun failingDirectoryListingDoesNotTurnKeepBothIntoAnOverwrite() {
        fixture().use { fixture ->
            val file = temporary.newFile("same.txt").apply { writeText("new") }
            fixture.device.remoteFiles["/sdcard/Download/same.txt"] = "old".toByteArray()
            fixture.failListing = true
            try { fixture.capabilities.pushFile(file, conflict = FileConflictAction.KEEP_BOTH); fail("目录读取失败仍开始上传") }
            catch (_: IllegalStateException) { }
            assertEquals(0, fixture.device.uploadedBytes)
            assertEquals("old", fixture.device.remoteFiles.getValue("/sdcard/Download/same.txt").toString(Charsets.UTF_8))
        }
    }

    @Test fun keepBothUsesANewNameAndCancelNeverUploadsAnExistingName() {
        fixture().use { fixture ->
            val file = temporary.newFile("same.txt").apply { writeText("new") }
            fixture.device.remoteFiles["/sdcard/Download/same.txt"] = "old".toByteArray()
            try { fixture.capabilities.pushFile(file, conflict = FileConflictAction.CANCEL); fail("拒绝覆盖仍上传") }
            catch (_: CancellationException) { }
            val result = fixture.capabilities.pushFile(file, conflict = FileConflictAction.KEEP_BOTH)
            assertEquals("/sdcard/Download/same (2).txt", result.remotePath)
            assertEquals("old", fixture.device.remoteFiles.getValue("/sdcard/Download/same.txt").toString(Charsets.UTF_8))
            assertEquals("new", fixture.device.remoteFiles.getValue(result.remotePath).toString(Charsets.UTF_8))
        }
    }

    @Test fun conflictCheckAndUploadHoldOneTransactionUntilMoveFinishes() {
        fixture().use { fixture ->
            val file = temporary.newFile("data.txt").apply { writeText("new data") }
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val finished = CountDownLatch(1)
            var failure: Throwable? = null
            Thread {
                try { fixture.capabilities.pushFile(file, progress = { _, _ -> entered.countDown(); check(release.await(3, TimeUnit.SECONDS)) }) }
                catch (error: Throwable) { failure = error }
                finally { finished.countDown() }
            }.apply { isDaemon = true; start() }
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                try { fixture.session.executeShell("echo ok"); fail("传输事务内允许第二项操作") }
                catch (_: IllegalStateException) { }
            } finally { release.countDown() }
            assertTrue(finished.await(3, TimeUnit.SECONDS))
            assertNull(failure)
        }
    }

    @Test fun screenshotDownloadsAndValidatesACompletePngAndCleansRemoteFile() {
        fixture().use { fixture ->
            val png = pngBytes()
            fixture.screenshotBytes = png
            val file = fixture.capabilities.screenshot()
            assertTrue(file.readBytes().contentEquals(png))
            assertTrue(ScreenshotPolicy.validate(file).isSuccess)
            assertFalse(fixture.device.remoteFiles.keys.any { it.startsWith("/data/local/tmp/deepal-shot-") })
        }
    }

    @Test fun pngValidationRejectsTruncationBadChecksumsAndMissingImageData() {
        val bytes = pngBytes()
        val file = temporary.newFile("test.png")
        file.writeBytes(bytes)
        assertTrue(ScreenshotPolicy.validate(file).isSuccess)
        listOf(bytes.copyOf(8), bytes.copyOf(bytes.size - 1), bytes.copyOfRange(0, 33) + bytes.takeLast(12).toByteArray(),
            bytes.copyOf().apply { this[29] = (this[29].toInt() xor 1).toByte() })
            .forEach { file.writeBytes(it); assertTrue(ScreenshotPolicy.validate(file).isFailure) }
    }

    @Test fun documentSaveWorksWithoutAStoragePermissionAndCatchesDestinationFailures() {
        val file = temporary.newFile("save.png").apply { writeBytes(pngBytes()) }
        val output = ByteArrayOutputStream()
        assertTrue(ScreenshotPolicy.saveDocument(file) { output })
        assertTrue(file.readBytes().contentEquals(output.toByteArray()))
        assertFalse(ScreenshotPolicy.saveDocument(file) { throw SecurityException("permission denied") })
        assertFalse(ScreenshotPolicy.saveDocument(file) { null })
        val source = File("android/app/src/main/java/dev/deepal/toolbox/adb/RemoteCarCapabilities.kt").let {
            if (it.isFile) it else File("src/main/java/dev/deepal/toolbox/adb/RemoteCarCapabilities.kt")
        }.readText()
        assertTrue(source.contains("Intent.ACTION_CREATE_DOCUMENT"))
        assertFalse(source.contains("MediaStore"))
        assertFalse(source.contains("readNBytes"))
    }

    @Test fun activationUsesTheRealPackageAndLibraryPathsFromShellOutput() {
        fixture().use { fixture ->
            assertTrue(fixture.capabilities.activateShizuku())
            assertTrue(fixture.device.companionCommands.any {
                it.contains("'/data/app/shizuku/lib/arm64/libshizuku.so' --apk='/data/app/shizuku/base.apk'")
            })
        }
    }

    @Test fun fileAndScreenshotEventsAreExportableWithoutPrivateValues() {
        fixture().use { fixture ->
            val file = temporary.newFile("private-note.txt").apply { writeText("private contents") }
            fixture.capabilities.pushFile(file)
            fixture.device.companionResponse = { 1 to "permission denied" }
            try { fixture.capabilities.pushFile(file); fail("冲突检查失败仍上传") } catch (_: IllegalStateException) { }
            val report = ToolboxDiagnostics.readReportContent(fixture.diagnosticDirectory,
                ToolboxDiagnostics.formatReportHeader("test", 1, "15", 35, "test", "test"))
            assertTrue(report.contains("push_file"))
            listOf("START", "SUCCESS", "FAILURE").forEach { assertTrue(report.contains(it)) }
            listOf(file.name, file.absolutePath, "private contents", "/sdcard/", "192.0.2", "mv -f").forEach {
                assertFalse("日志泄露 $it", report.contains(it))
            }
        }
    }

    private fun pngBytes(): ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGNgAAIAAAUAAXpeqz8AAAAASUVORK5CYII=")

    private fun fixture(): Fixture = Fixture(temporary.newFolder())

    private class Fixture(directory: File) : AutoCloseable {
        val device = L06AdbClientProtocolTest.FakeDevice(noPassword = true)
        private val keys = File(directory, "keys")
        private val network = AdbLanNetwork(1, 7, "wlan0", listOf(AdbLocalAddress("192.0.2.10", 24)), true, false)
        val diagnosticDirectory = File(directory, "diagnostics").apply { mkdirs() }
        val session = RemoteAdbSessionManager(AdbInstaller(keys, AdbDiscoveryPort { _, _ -> emptyList() },
            object : AdbSubnetSource { override fun connectedNetworks() = listOf(network) },
            l06ClientFactory = { _, selected, generation, onAuth -> L06AdbClient(AdbEndpoint("127.0.0.1", device.port), null, keys,
                selected = selected, currentSession = generation, onAwaitingDeviceAuth = onAuth) }),
            diagnostic = { stage, result, detail, error ->
                File(diagnosticDirectory, "events.current.txt").appendText(checkNotNull(
                    ToolboxDiagnostics.formatEventLine("companion_adb", stage, result, detail, error)))
            })
        val capabilities = RemoteCarCapabilities(session, cacheDirectory = directory)
        var failListing = false
        var screenshotBytes = byteArrayOf()

        init {
            AdbHostIdentity.load(keys)
            device.expectedPublicKey = KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(File(keys, "identity.der").readBytes())) as RSAPublicKey
            device.companionResponse = { command -> response(command) }
            session.connect(AdbEndpoint("192.0.2.20", 5555, networkId = 1))
        }

        private fun response(wrapped: String): Pair<Int, String> {
            val command = wrapped.substringAfter("; ").substringBefore("; __dt_rc=")
            val paths = Regex("'([^']*)'").findAll(command).map { it.groupValues[1] }.toList()
            return when {
                command.startsWith("if [ -e ") -> 0 to if (device.remoteFiles.containsKey(paths[0])) "EXISTS" else "MISSING"
                command.startsWith("ls -1 ") -> if (failListing) 1 to "" else 0 to
                    device.remoteFiles.keys.map { it.substringAfterLast('/') }.joinToString("\n")
                command.startsWith("mv -f -- ") -> {
                    device.remoteFiles[paths[1]] = device.remoteFiles.remove(paths[0]) ?: error("临时文件缺失")
                    0 to ""
                }
                command.startsWith("rm -f -- ") -> { device.remoteFiles.remove(paths[0]); 0 to "" }
                command.startsWith("screencap -p ") -> { device.remoteFiles[paths[0]] = screenshotBytes; 0 to "" }
                command.startsWith("pm path ") -> 0 to "package:/data/app/shizuku/base.apk"
                command.startsWith("find ") -> 0 to "/data/app/shizuku/lib/arm64/libshizuku.so"
                command.startsWith("pidof shizuku_server") -> 0 to "1234"
                else -> 0 to ""
            }
        }

        override fun close() { session.close(); device.close() }
    }
}
