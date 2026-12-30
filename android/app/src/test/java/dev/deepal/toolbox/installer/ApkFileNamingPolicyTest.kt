package dev.deepal.toolbox.installer

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import dev.deepal.toolbox.diagnostics.DiagnosticResult
import dev.deepal.toolbox.diagnostics.ToolboxDiagnostics
import dev.deepal.toolbox.tools.installPickerNoResultDetail
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkFileNamingPolicyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun acceptsApkAndNumberedSuffixesFromChatApps() {
        listOf(
            "工具.apk",
            "工具.APK",
            "工具.apk.1",
            "工具.APK.2",
            "工具.apk.10",
            "a.b.v2.2.0.apk.1",
            "工具.apk.1.1"
        ).forEach {
            assertTrue(it, ApkFileNamingPolicy.isSupportedApkName(it))
        }
        listOf(
            null,
            "",
            "  ",
            "工具.zip",
            "工具.apk.",
            "工具.apk.x",
            "工具.apk1",
            "apk",
            ".apk"
        ).forEach {
            assertFalse(it.orEmpty(), ApkFileNamingPolicy.isSupportedApkName(it))
        }
    }

    @Test
    fun numberedCheckModifiedOutputNameAndSanitizedDisplayName() {
        assertFalse(ApkFileNamingPolicy.isNumberedApkName(null))
        assertFalse(ApkFileNamingPolicy.isNumberedApkName("工具.apk"))
        assertFalse(ApkFileNamingPolicy.isNumberedApkName("工具.APK"))
        assertFalse(ApkFileNamingPolicy.isNumberedApkName("工具.zip"))
        assertTrue(ApkFileNamingPolicy.isNumberedApkName("工具.apk.1"))
        assertTrue(ApkFileNamingPolicy.isNumberedApkName("工具.APK.2"))
        assertTrue(ApkFileNamingPolicy.isNumberedApkName("工具.apk.1.1"))

        assertEquals("工具-修改.apk", ApkFileNamingPolicy.modifiedOutputName("工具.apk"))
        assertEquals("工具-修改.apk", ApkFileNamingPolicy.modifiedOutputName("工具.APK"))
        assertEquals("工具-修改.apk", ApkFileNamingPolicy.modifiedOutputName("工具.apk.1"))
        assertEquals("工具-修改.apk", ApkFileNamingPolicy.modifiedOutputName("工具.apk.12"))
        assertEquals("工具-修改.apk", ApkFileNamingPolicy.modifiedOutputName("工具.apk.1.1"))
        assertEquals("安装包-修改.apk", ApkFileNamingPolicy.modifiedOutputName(""))
        assertEquals("安装包-修改.apk", ApkFileNamingPolicy.modifiedOutputName("   "))

        assertEquals("QQapp.apk.1", ApkFileNamingPolicy.displayNameForUi("/storage/emulated/0/Download/QQ\u0000app.apk.1"))
        assertEquals("微信.apk.2", ApkFileNamingPolicy.displayNameForUi("C:\\temp\\微信.apk.2"))
        assertEquals("外部安装包.apk", ApkFileNamingPolicy.displayNameForUi("..", fallback = "外部安装包.apk"))
        assertEquals("外部安装包.apk", ApkFileNamingPolicy.displayNameForUi(".", fallback = "外部安装包.apk"))
        assertEquals("外部安装包.apk", ApkFileNamingPolicy.displayNameForUi(null, fallback = "外部安装包.apk"))
    }

    @Test
    fun validateApkFileAndStreamCopyRejectInvalidFilesAndCleanup() {
        val missing = File(tempFolder.root, "missing.apk")
        assertEquals("missing_file", (ApkFileNamingPolicy.validateApkFile(missing) as ApkValidationResult.Invalid).reasonCode)

        val empty = tempFolder.newFile("empty.apk.1")
        assertEquals("empty_file", (ApkFileNamingPolicy.validateApkFile(empty) as ApkValidationResult.Invalid).reasonCode)

        val plainText = tempFolder.newFile("fake.apk.1").apply { writeText("hello wechat") }
        assertEquals("not_zip", (ApkFileNamingPolicy.validateApkFile(plainText) as ApkValidationResult.Invalid).reasonCode)

        val pngHeader = tempFolder.newFile("img.apk.1").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        }
        assertEquals("not_zip", (ApkFileNamingPolicy.validateApkFile(pngHeader) as ApkValidationResult.Invalid).reasonCode)

        val corruptZip = tempFolder.newFile("corrupt.apk.1").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01, 0x02, 0x03))
        }
        assertEquals("corrupt_zip", (ApkFileNamingPolicy.validateApkFile(corruptZip) as ApkValidationResult.Invalid).reasonCode)

        val normalZipBytes = buildZipBytes("assets/readme.txt" to "plain zip".toByteArray())
        val normalZip = tempFolder.newFile("normal.apk.1").apply { writeBytes(normalZipBytes) }
        assertEquals("missing_manifest", (ApkFileNamingPolicy.validateApkFile(normalZip) as ApkValidationResult.Invalid).reasonCode)

        val validApkBytes = buildZipBytes("AndroidManifest.xml" to byteArrayOf(1, 2, 3, 4))
        val validApk = tempFolder.newFile("real.apk.1").apply { writeBytes(validApkBytes) }
        val validResult = ApkFileNamingPolicy.validateApkFile(validApk) as ApkValidationResult.Valid
        assertEquals(validApkBytes.size.toLong(), validResult.sizeBytes)

        val destValid = File(tempFolder.root, "copied/out.apk")
        val copiedValid = ApkFileNamingPolicy.copyStreamAndValidateApk(
            openInput = { ByteArrayInputStream(validApkBytes) },
            destination = destValid
        )
        assertTrue(copiedValid is ApkValidationResult.Valid)
        assertTrue(destValid.isFile)

        val destInvalid = File(tempFolder.root, "copied/bad.apk")
        val copiedInvalid = ApkFileNamingPolicy.copyStreamAndValidateApk(
            openInput = { ByteArrayInputStream(normalZipBytes) },
            destination = destInvalid
        )
        assertEquals("missing_manifest", (copiedInvalid as ApkValidationResult.Invalid).reasonCode)
        assertFalse(destInvalid.exists())

        val destNull = File(tempFolder.root, "copied/null.apk")
        val copiedNull = ApkFileNamingPolicy.copyStreamAndValidateApk(openInput = { null }, destination = destNull)
        assertEquals("unreadable_stream", (copiedNull as ApkValidationResult.Invalid).reasonCode)
        assertFalse(destNull.exists())

        val destTooLarge = File(tempFolder.root, "copied/large.apk")
        val copiedLarge = ApkFileNamingPolicy.copyStreamAndValidateApk(
            openInput = { ByteArrayInputStream(validApkBytes) },
            destination = destTooLarge,
            maxBytes = 8L
        )
        assertEquals("too_large", (copiedLarge as ApkValidationResult.Invalid).reasonCode)
        assertFalse(destTooLarge.exists())

        val destIo = File(tempFolder.root, "copied/io.apk")
        val copiedIo = ApkFileNamingPolicy.copyStreamAndValidateApk(
            openInput = {
                object : InputStream() {
                    override fun read(): Int = throw IOException("boom")
                }
            },
            destination = destIo
        )
        assertEquals("read_failed", (copiedIo as ApkValidationResult.Invalid).reasonCode)
        assertFalse(destIo.exists())

        val destCancel = File(tempFolder.root, "copied/cancel.apk")
        var threwCancel = false
        try {
            ApkFileNamingPolicy.copyStreamAndValidateApk(
                openInput = { ByteArrayInputStream(validApkBytes) },
                destination = destCancel,
                checkCancelled = { throw CancellationException("cancelled") }
            )
        } catch (_: CancellationException) {
            threwCancel = true
        }
        assertTrue(threwCancel)
        assertFalse(destCancel.exists())
    }

    @Test
    fun diagnosticFormatIsIdempotentUnderRedactorAndHidesNames() {
        assertEquals("apk", ApkFileNamingPolicy.kindLabel("工具.apk"))
        assertEquals("apk_numbered", ApkFileNamingPolicy.kindLabel("工具.apk.1"))
        assertEquals("apk_numbered", ApkFileNamingPolicy.kindLabel("工具.apk.1.1"))
        assertEquals("other", ApkFileNamingPolicy.kindLabel("photo.jpg"))
        assertEquals("unknown", ApkFileNamingPolicy.kindLabel(""))
        assertEquals("unknown", ApkFileNamingPolicy.kindLabel(null))

        val detail = ApkFileNamingPolicy.formatDiagnosticDetail(
            entry = "external_view",
            kind = ApkFileNamingPolicy.kindLabel("QQ群下载_深蓝车机.apk.1"),
            sizeBytes = 123456L,
            reason = "missing_manifest",
            target = "car"
        )
        assertEquals("entry=external_view kind=apk_numbered size_bytes=123456 target=car reason=missing_manifest", detail)
        assertEquals(detail, DiagnosticRedactor.redact(detail))
    }

    @Test
    fun installationHandoffQueriesTheCurrentResultOnIoAndNeverGuessesItsName() {
        val page = File("src/main/java/dev/deepal/toolbox/tools/SplitApkPage.kt").readText()
        val handoff = page.substringAfter("private fun buildAndInstall()").substringBefore("private suspend fun ensureResult(")
        val lookup = handoff.substringAfter("val result = ensureResult(source)", "")
            .substringAfter("withContext(Dispatchers.IO) {", "").substringBefore("}")
        assertTrue(lookup.contains("result.queryDisplayName(activity, fallback = \"\")"))
        assertTrue(lookup.contains("ApkFileNamingPolicy.displayNameForUi("))
        assertTrue(handoff.contains("openInstallFromSplit(result, outputName.ifEmpty { \"已生成的安装包\" })"))
        for (wrong in listOf("modifiedOutputName", "inputName", "hashCode(", "lastPathSegment", "result.toString()")) {
            assertFalse(handoff.contains(wrong))
        }
        for (raw in listOf("", "..", "/", "\u0000", null)) {
            assertEquals("", ApkFileNamingPolicy.displayNameForUi(raw, fallback = ""))
        }
        for (name in listOf("第一次另存.apk", "另存 (1).apk", "快捷制作.apk")) {
            assertEquals(name, ApkFileNamingPolicy.displayNameForUi(name, fallback = ""))
        }
    }

    @Test
    fun installPickerReturnsBeforeChangingSelectionWhenNoDocumentIsDelivered() {
        val page = File("src/main/java/dev/deepal/toolbox/tools/AdbInstallPage.kt").readText()
        val callback = page.substringAfter("private fun chooseApk()", "").substringBefore("private fun installApk()")
            .replace(Regex("""(?s)/\*.*?\*/|//[^\r\n]*"""), "")
            .replace(Regex("""\s+"""), "")
            .substringAfter("activity.chooseApk{uri->", "")
        val guard = callback.indexOf("if(uri==null){")
        val write = callback.indexOf("selectedApk=uri")
        assertTrue("必须先判空再写入选择", guard >= 0 && guard < write)
        assertEquals("if(disposed||quickMode)return@chooseApk", callback.take(guard))
        assertEquals(
            """logAction("installer","select",installPickerNoResultDetail(selectedApk!=null),DiagnosticResult.FAILURE)return@chooseApk""",
            callback.substringAfter("if(uri==null){").substringBefore("}")
        )
        assertTrue(callback.contains("fileText=ApkFileNamingPolicy.displayNameForUi(rawName)"))
        assertTrue(callback.contains("ApkFileNamingPolicy.isNumberedApkName(rawName)"))
        assertTrue(page.contains("install?.isEnabled = !isBusy && selectedApk != null"))
    }

    @Test
    fun installPickerReportOnlyExposesRetentionAndFileKind() {
        val events = tempFolder.newFile("events.current.txt")
        for (retained in listOf(false, true)) {
            val detail = installPickerNoResultDetail(retained)
            assertEquals("reason=no_result retained=$retained", detail)
            events.appendText(requireNotNull(ToolboxDiagnostics.formatEventLine("installer", "select", DiagnosticResult.FAILURE, detail, null)))
        }
        val name = "content://private-provider/secret-dir/private-name.apk.1"
        val detail = ApkFileNamingPolicy.formatDiagnosticDetail("install_page", ApkFileNamingPolicy.kindLabel(name))
        events.appendText(requireNotNull(ToolboxDiagnostics.formatEventLine("installer", "select_kind", DiagnosticResult.SUCCESS, detail, null)))
        val report = ToolboxDiagnostics.readReportContent(tempFolder.root, "")
        assertTrue(report.contains("reason=no_result retained=false"))
        assertTrue(report.contains("reason=no_result retained=true"))
        assertTrue(report.contains("entry=install_page kind=apk_numbered"))
        assertFalse(listOf("content:", "private-provider", "secret-dir", "private-name").any { it in report })
    }

    @Test
    fun manifestAndSourcesEnforceHostWildcardMultiDotAndCompanionOpen() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:launchMode=\"singleTask\""))
        assertTrue(manifest.contains("android.intent.action.VIEW"))
        assertTrue(manifest.contains("android:mimeType=\"application/vnd.android.package-archive\""))

        val filters = Regex("<intent-filter>[\\s\\S]*?</intent-filter>")
            .findAll(manifest)
            .map { it.value }
            .filter { it.contains("android:pathPattern") }
            .toList()
        assertTrue("至少存在两个带 pathPattern 的 intent-filter", filters.size >= 2)
        filters.forEach { filter ->
            assertTrue("pathPattern 必须配合 android:host=\"*\" 才生效", filter.contains("android:host=\"*\""))
            assertTrue(filter.contains("android:scheme=\"content\""))
            assertTrue(filter.contains("android:scheme=\"file\""))
            assertTrue("必须覆盖多点号带版本号文件名", filter.contains(".*\\\\..*\\\\..*\\\\.apk\\\\..*"))
        }

        val activity = File("src/main/java/dev/deepal/toolbox/MainActivity.kt").readText()
        assertTrue(activity.contains("ApkFileNamingPolicy.PICKER_MIME_TYPES"))
        assertTrue(activity.contains("queryDisplayName(this, fallback = \"\")"))
        assertTrue(activity.contains("showCompanionExternalApkDialog"))
        assertFalse(activity.contains("手机伴侣暂不支持直接打开外部安装包"))

        val companionScreen = File("src/main/java/dev/deepal/toolbox/companion/CompanionScreen.kt").readText()
        assertTrue(companionScreen.contains("ApkFileNamingPolicy.PICKER_MIME_TYPES"))
        assertTrue(companionScreen.contains("installExternalApkToCar"))
    }

    private fun buildZipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
