package dev.deepal.toolbox

import dev.deepal.toolbox.privilege.ShellProcessRunner
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference

class PrivilegeShellProcessTest {
    private class ProcessStub(output: String, private val exit: Int? = 0) : Process() {
        @Volatile var destroyed = false
        var inputClosed = false
        var errorClosed = false
        var outputClosed = false
        private val stdout = object : ByteArrayInputStream(output.toByteArray()) {
            override fun close() { inputClosed = true; super.close() }
        }
        private val stderr = object : ByteArrayInputStream("stderr\n".toByteArray()) {
            override fun close() { errorClosed = true; super.close() }
        }
        private val stdin = object : ByteArrayOutputStream() {
            override fun close() { outputClosed = true; super.close() }
        }
        override fun getInputStream() = stdout
        override fun getErrorStream() = stderr
        override fun getOutputStream() = stdin
        override fun exitValue(): Int = exit ?: throw IllegalThreadStateException()
        override fun waitFor(): Int = exitValue()
        override fun destroy() { destroyed = true }
    }

    @Test fun shellStreamsEachLineReturnsExitCodeAndClosesAllHandles() {
        val process = ProcessStub("first\nsecond\n", 17)
        val runner = ShellProcessRunner { command -> assertEquals("sample command", command); process }
        val lines = mutableListOf<String>()
        val stderr = StringBuilder()
        assertEquals(17, runner.run("sample command", 2_000, lines::add, stderr))
        assertEquals(listOf("first", "second"), lines)
        assertEquals("stderr\n", stderr.toString())
        assertTrue(process.destroyed && process.inputClosed && process.errorClosed && process.outputClosed)
    }

    @Test fun timeoutDestroysTheRemoteProcessAndClosesTheStreams() {
        val process = ProcessStub("", null)
        val runner = ShellProcessRunner { process }
        val failure = runCatching { runner.run("sample", 30, {}, StringBuilder()) }.exceptionOrNull()
        assertTrue(failure is TimeoutException)
        assertTrue(process.destroyed && process.inputClosed && process.errorClosed && process.outputClosed)
    }

    @Test fun cancellingAnActiveStreamStopsTheActualProcessWithoutStartingAnother() {
        val process = ProcessStub("started\n", null)
        val seen = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        var started = 0
        val runner = ShellProcessRunner { started++; process }
        val worker = Thread {
            failure.set(runCatching { runner.run("sample", 2_000, { seen.countDown() }, StringBuilder()) }.exceptionOrNull())
        }
        worker.start()
        assertTrue(seen.await(1, TimeUnit.SECONDS))
        runner.cancel()
        worker.join(1_000)
        assertFalse(worker.isAlive)
        assertTrue(failure.get() is CancellationException)
        assertTrue(process.destroyed)
        assertEquals(1, started)
    }

    @Test fun failingOutputConsumerClosesAStillRunningProcessImmediately() {
        val process = ProcessStub("started\n", null)
        val failure = IllegalArgumentException("consumer failed")
        val runner = ShellProcessRunner { process }
        val result = runCatching { runner.run("sample", 100, { throw failure }, StringBuilder()) }.exceptionOrNull()
        assertTrue("消费异常应保留原始原因而不是拖到超时", result === failure)
        assertTrue(process.destroyed)
    }
}
