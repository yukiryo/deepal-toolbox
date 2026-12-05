package dev.deepal.toolbox

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    @Test
    fun redactsCredentialsAndPaths() {
        val input = "password=secret123456789 verification=QwErTy12 /data/user/0/dev.deepal.toolbox/cache/token.txt https://example.com/a.apk"
        val output = DiagnosticRedactor.redact(input)
        assertFalse(output.contains("secret123456789"))
        assertFalse(output.contains("QwErTy12"))
        assertFalse(output.contains("/data/user/0"))
        assertFalse(output.contains("example.com/a.apk"))
        assertTrue(output.contains("已隐藏") || output.contains("私有路径") || output.contains("地址"))
    }

    @Test
    fun limitsSingleEvent() {
        val output = DiagnosticRedactor.redact("x".repeat(9000))
        assertTrue(output.length <= 4096)
    }

    @Test
    fun redactsNamedAuthenticationValuesWithoutMaskingUnrelatedIdentifiers() {
        val output = DiagnosticRedactor.redact(
            "verification=alpha123 pairing_code=123456 shell_password=secret sample_device_123 remains"
        )

        assertFalse(output.contains("alpha123"))
        assertFalse(output.contains("123456"))
        assertFalse(output.contains("secret"))
        assertTrue(output.contains("sample_device_123"))
    }

    @Test
    fun redactsGitHubTokensAndBearer() {
        val classicPat = "ghp_1234567890abcdefghijklmnopqrstuvwxyz"
        val fineGrainedPat = "github_pat_11AAAAAAA0000000000000_1234567890abcdefghijklmnopqrstuvwxyz"
        val bearerString = "Authorization: Bearer ghp_sampletokenvalue1234567890"
        val text = "Request failed with token $classicPat and $fineGrainedPat, header: $bearerString"
        val output = DiagnosticRedactor.redact(text)
        assertFalse(output.contains(classicPat))
        assertFalse(output.contains(fineGrainedPat))
        assertFalse(output.contains("ghp_sampletokenvalue1234567890"))
        assertTrue(output.contains("[已隐藏]"))
    }
}
