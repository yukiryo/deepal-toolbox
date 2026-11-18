package dev.deepal.toolbox

import dev.deepal.toolbox.diagnostics.DiagnosticRedactor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    @Test
    fun redactsCredentialsAndPaths() {
        val input = "password=secret123456789 /data/user/0/dev.deepal.toolbox/cache/token.txt https://example.com/a.apk"
        val output = DiagnosticRedactor.redact(input)
        assertFalse(output.contains("secret123456789"))
        assertFalse(output.contains("/data/user/0"))
        assertFalse(output.contains("example.com/a.apk"))
        assertTrue(output.contains("已隐藏") || output.contains("私有路径") || output.contains("地址"))
    }

    @Test
    fun limitsSingleEvent() {
        val output = DiagnosticRedactor.redact("x".repeat(9000))
        assertTrue(output.length <= 4096)
    }
}
