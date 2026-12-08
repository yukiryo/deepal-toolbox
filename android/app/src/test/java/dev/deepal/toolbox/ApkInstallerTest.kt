package dev.deepal.toolbox

import dev.deepal.toolbox.installer.DirectInstallCallback
import dev.deepal.toolbox.installer.DirectInstallCoordinator
import dev.deepal.toolbox.installer.DirectInstallEventSink
import dev.deepal.toolbox.installer.DirectInstallFailureException
import dev.deepal.toolbox.installer.DirectInstallFailureKind
import dev.deepal.toolbox.installer.DirectInstallPort
import dev.deepal.toolbox.installer.DirectInstallPreflight
import dev.deepal.toolbox.installer.DirectInstallResultReceiver
import dev.deepal.toolbox.installer.DirectInstallSession
import dev.deepal.toolbox.installer.DirectInstallStatusPolicy
import dev.deepal.toolbox.installer.InstallChannel
import dev.deepal.toolbox.installer.SystemInstallerUnavailableException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicBoolean

class ApkInstallerTest {
    @After
    fun tearDown() {
        DirectInstallResultReceiver.clearForTests()
    }

    @Test
    fun testStatusClassificationAndFallbackPolicy() {
        assertNull(DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_SUCCESS))
        assertEquals(
            DirectInstallFailureKind.USER_ACTION_REQUIRED,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_PENDING_USER_ACTION)
        )
        assertEquals(
            DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_BLOCKED)
        )
        assertEquals(
            DirectInstallFailureKind.CHANNEL_UNAVAILABLE,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_ABORTED)
        )
        assertEquals(
            DirectInstallFailureKind.PACKAGE_REJECTED,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_INVALID)
        )
        assertEquals(
            DirectInstallFailureKind.PACKAGE_REJECTED,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_CONFLICT)
        )
        assertEquals(
            DirectInstallFailureKind.PACKAGE_REJECTED,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_STORAGE)
        )
        assertEquals(
            DirectInstallFailureKind.PACKAGE_REJECTED,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_INCOMPATIBLE)
        )
        assertEquals(
            DirectInstallFailureKind.TIMEOUT,
            DirectInstallStatusPolicy.classifyStatus(DirectInstallStatusPolicy.STATUS_FAILURE_TIMEOUT)
        )

        assertTrue(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.SHIZUKU_NOT_INSTALLED))
        assertTrue(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.SHIZUKU_NOT_RUNNING))
        assertTrue(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.SHIZUKU_NOT_GRANTED))
        assertTrue(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.CHANNEL_UNAVAILABLE))
        assertTrue(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.USER_ACTION_REQUIRED))

        assertFalse(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.PACKAGE_REJECTED))
        assertFalse(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.TIMEOUT))
        assertFalse(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.CANCELLED))
        assertFalse(DirectInstallStatusPolicy.shouldFallbackToSystemInstaller(DirectInstallFailureKind.BUSY))
    }

    @Test
    fun testDirectInstallSuccessFlushesBeforeCommitAndSkipsSystemInstaller() = runBlocking {
        val payload = "deepal-toolbox-apk-bytes".toByteArray()
        val timeline = mutableListOf<String>()
        val writtenBuffer = ByteArrayOutputStream()
        val sink = RecordingEventSink(timeline)
        val port = FakeDirectInstallPort(
            sessionId = 42,
            preflightResult = DirectInstallPreflight.Ready(uid = 2000, userId = 0),
            writtenBuffer = writtenBuffer,
            timeline = timeline,
            commitCallback = { sessionId, onCommitStarted ->
                onCommitStarted()
                timeline += "commit:$sessionId"
                DirectInstallCallback(sessionId, DirectInstallStatusPolicy.STATUS_SUCCESS, "")
            }
        )
        var systemFallbackCount = 0
        val coordinator = DirectInstallCoordinator(port, sink)

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { systemFallbackCount++ }
        )

        assertTrue(result.isSuccess)
        val outcome = result.getOrThrow()
        assertEquals(InstallChannel.SHIZUKU_DIRECT, outcome.channel)
        assertTrue(outcome.confirmedInstalled)
        assertFalse(outcome.fallbackFromShizuku)
        assertEquals(0, systemFallbackCount)
        assertTrue(port.abandonedSessions.isEmpty())
        assertArrayEquals(payload, writtenBuffer.toByteArray())
        val flushIndex = timeline.indexOf("flush:42")
        val commitIndex = timeline.indexOf("commit:42")
        assertTrue(flushIndex >= 0)
        assertTrue(commitIndex > flushIndex)
    }

    @Test
    fun testPendingUserActionAbandonsSessionAndFallsBackToSystemInstaller() = runBlocking {
        val payload = ByteArray(128) { 7 }
        val sink = RecordingEventSink()
        val port = FakeDirectInstallPort(
            sessionId = 55,
            preflightResult = DirectInstallPreflight.Ready(uid = 2000, userId = 0),
            commitCallback = { sessionId, onCommitStarted ->
                onCommitStarted()
                DirectInstallCallback(sessionId, DirectInstallStatusPolicy.STATUS_PENDING_USER_ACTION, "user confirmation required")
            }
        )
        var systemFallbackCount = 0
        val coordinator = DirectInstallCoordinator(port, sink)

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { systemFallbackCount++ }
        )

        assertTrue(result.isSuccess)
        val outcome = result.getOrThrow()
        assertEquals(InstallChannel.SYSTEM_INSTALLER, outcome.channel)
        assertFalse(outcome.confirmedInstalled)
        assertTrue(outcome.fallbackFromShizuku)
        assertEquals(1, systemFallbackCount)
        assertEquals(listOf(55), port.abandonedSessions)
    }

    @Test
    fun testBlockedStatusFallsBackToSystemInstaller() = runBlocking {
        val payload = ByteArray(64) { 3 }
        val sink = RecordingEventSink()
        val port = FakeDirectInstallPort(
            sessionId = 61,
            preflightResult = DirectInstallPreflight.Ready(uid = 2000, userId = 0),
            commitCallback = { sessionId, onCommitStarted ->
                onCommitStarted()
                DirectInstallCallback(sessionId, DirectInstallStatusPolicy.STATUS_FAILURE_BLOCKED, "blocked by oem")
            }
        )
        var systemFallbackCount = 0
        val coordinator = DirectInstallCoordinator(port, sink)

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { systemFallbackCount++ }
        )

        assertTrue(result.isSuccess)
        val outcome = result.getOrThrow()
        assertEquals(InstallChannel.SYSTEM_INSTALLER, outcome.channel)
        assertTrue(outcome.fallbackFromShizuku)
        assertEquals(1, systemFallbackCount)
    }

    @Test
    fun testPackageConflictDoesNotFallbackAndSurfacesExactReason() = runBlocking {
        val payload = ByteArray(64) { 5 }
        val sink = RecordingEventSink()
        val port = FakeDirectInstallPort(
            sessionId = 62,
            preflightResult = DirectInstallPreflight.Ready(uid = 2000, userId = 0),
            commitCallback = { sessionId, onCommitStarted ->
                onCommitStarted()
                DirectInstallCallback(
                    sessionId,
                    DirectInstallStatusPolicy.STATUS_FAILURE_CONFLICT,
                    "INSTALL_FAILED_UPDATE_INCOMPATIBLE"
                )
            }
        )
        var systemFallbackCount = 0
        val coordinator = DirectInstallCoordinator(port, sink)

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { systemFallbackCount++ }
        )

        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull() as DirectInstallFailureException
        assertEquals(DirectInstallFailureKind.PACKAGE_REJECTED, failure.kind)
        assertEquals(DirectInstallStatusPolicy.STATUS_FAILURE_CONFLICT, failure.statusCode)
        assertTrue(failure.message.orEmpty().contains("冲突"))
        assertTrue(failure.message.orEmpty().contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
        assertEquals(0, systemFallbackCount)
    }

    @Test
    fun testPreCommitReflectiveErrorAbandonsSessionAndFallsBack() = runBlocking {
        val payload = ByteArray(64) { 1 }
        val sink = RecordingEventSink()
        val port = FakeDirectInstallPort(
            sessionId = 77,
            preflightResult = DirectInstallPreflight.Ready(uid = 2000, userId = 0),
            openSessionError = InvocationTargetException(SecurityException("shizuku binder dead"))
        )
        var systemFallbackCount = 0
        val coordinator = DirectInstallCoordinator(port, sink)

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { systemFallbackCount++ }
        )

        assertTrue(result.isSuccess)
        val outcome = result.getOrThrow()
        assertEquals(InstallChannel.SYSTEM_INSTALLER, outcome.channel)
        assertTrue(outcome.fallbackFromShizuku)
        assertEquals("shizuku binder dead", outcome.fallbackReason)
        assertEquals(1, systemFallbackCount)
        assertEquals(listOf(77), port.abandonedSessions)
    }

    @Test
    fun testPostCommitTimeoutDoesNotAbandonOrFallback() = runBlocking {
        val payload = ByteArray(64) { 9 }
        val sink = RecordingEventSink()
        val port = FakeDirectInstallPort(
            sessionId = 88,
            preflightResult = DirectInstallPreflight.Ready(uid = 2000, userId = 0),
            commitCallback = { _, onCommitStarted ->
                onCommitStarted()
                null
            }
        )
        var systemFallbackCount = 0
        val coordinator = DirectInstallCoordinator(port, sink)

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { systemFallbackCount++ }
        )

        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull() as DirectInstallFailureException
        assertEquals(DirectInstallFailureKind.TIMEOUT, failure.kind)
        assertTrue(failure.message.orEmpty().contains("可能已完成"))
        assertEquals(0, systemFallbackCount)
        assertTrue(port.abandonedSessions.isEmpty())
    }

    @Test
    fun testCancelBeforeCommitAbandonsSessionAndPropagatesCancellation() = runBlocking {
        val payload = ByteArray(1024) { 2 }
        val sink = RecordingEventSink()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val port = FakeDirectInstallPort(
            sessionId = 99,
            preflightResult = DirectInstallPreflight.Ready(uid = 2000, userId = 0),
            commitCallback = { _, _ ->
                started.complete(Unit)
                gate.await()
                null
            }
        )
        var systemFallbackCount = 0
        var caughtCancel = false
        val coordinator = DirectInstallCoordinator(port, sink)

        val job = launch {
            try {
                coordinator.install(
                    apkSize = payload.size.toLong(),
                    openInput = { ByteArrayInputStream(payload) },
                    preferShizuku = true,
                    launchSystemInstaller = { systemFallbackCount++ }
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }
        started.await()
        job.cancel()
        job.join()

        assertTrue(caughtCancel)
        assertEquals(0, systemFallbackCount)
        assertEquals(listOf(99), port.abandonedSessions)
    }

    @Test
    fun testConcurrentInstallRejectedAsBusyWithoutFallback() = runBlocking {
        val payload = ByteArray(64) { 4 }
        val sink = RecordingEventSink()
        val port = FakeDirectInstallPort(
            sessionId = 100,
            preflightResult = DirectInstallPreflight.Ready(uid = 2000, userId = 0)
        )
        var systemFallbackCount = 0
        val coordinator = DirectInstallCoordinator(port, sink, inFlight = AtomicBoolean(true))

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { systemFallbackCount++ }
        )

        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull() as DirectInstallFailureException
        assertEquals(DirectInstallFailureKind.BUSY, failure.kind)
        assertEquals(0, systemFallbackCount)
        assertFalse(port.preflightCalled)
    }

    @Test
    fun testSystemInstallerUnavailableThrowsDistinctException() = runBlocking {
        val payload = ByteArray(64) { 8 }
        val sink = RecordingEventSink()
        val port = FakeDirectInstallPort(
            sessionId = 101,
            preflightResult = DirectInstallPreflight.Unavailable(
                DirectInstallFailureKind.SHIZUKU_NOT_RUNNING,
                "Shizuku 服务未启动"
            )
        )
        val coordinator = DirectInstallCoordinator(port, sink)

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { throw RuntimeException("No Activity found") }
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SystemInstallerUnavailableException)
    }

    @Test
    fun testDisableFallbackReturnsFailureWithoutLaunchingSystemInstaller() = runBlocking {
        val payload = ByteArray(64) { 6 }
        val sink = RecordingEventSink()
        val port = FakeDirectInstallPort(
            sessionId = 102,
            preflightResult = DirectInstallPreflight.Unavailable(
                DirectInstallFailureKind.SHIZUKU_NOT_GRANTED,
                "Shizuku 尚未授权"
            )
        )
        var systemFallbackCount = 0
        val coordinator = DirectInstallCoordinator(port, sink)

        val result = coordinator.install(
            apkSize = payload.size.toLong(),
            openInput = { ByteArrayInputStream(payload) },
            preferShizuku = true,
            launchSystemInstaller = { systemFallbackCount++ },
            fallbackOnChannelFailure = false
        )

        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull() as DirectInstallFailureException
        assertEquals(DirectInstallFailureKind.SHIZUKU_NOT_GRANTED, failure.kind)
        assertEquals(0, systemFallbackCount)
    }

    @Test
    fun testDirectInstallResultReceiverValidatesSessionAndToken() = runBlocking {
        val deferred = DirectInstallResultReceiver.register(101, "tok-match")
        assertFalse(DirectInstallResultReceiver.dispatch(101, "tok-wrong", 0, ""))
        assertFalse(DirectInstallResultReceiver.dispatch(102, "tok-match", 0, ""))
        assertFalse(deferred.isCompleted)

        assertTrue(DirectInstallResultReceiver.dispatch(101, "tok-match", 0, "ok"))
        assertTrue(deferred.isCompleted)
        val callback = deferred.await()
        assertEquals(101, callback.sessionId)
        assertEquals(0, callback.status)
        assertEquals("ok", callback.message)

        assertFalse(DirectInstallResultReceiver.dispatch(101, "tok-match", 0, "dup"))
    }

    private class RecordingEventSink(
        private val timeline: MutableList<String> = mutableListOf()
    ) : DirectInstallEventSink {
        val logs = mutableListOf<String>()

        override fun onStageLog(stage: String, success: Boolean, detail: String, error: Throwable?) {
            logs += "$stage:$success:$detail"
            timeline += "log:$stage"
        }

        override fun flushBeforeCommit(sessionId: Int, expectedSize: Long) {
            timeline += "flush:$sessionId"
        }
    }

    private class FakeDirectInstallPort(
        private val sessionId: Int,
        private val preflightResult: DirectInstallPreflight,
        private val writtenBuffer: ByteArrayOutputStream = ByteArrayOutputStream(),
        private val timeline: MutableList<String> = mutableListOf(),
        private val openSessionError: Throwable? = null,
        private val commitCallback: suspend (Int, () -> Unit) -> DirectInstallCallback? = { id, onStart ->
            onStart()
            DirectInstallCallback(id, DirectInstallStatusPolicy.STATUS_SUCCESS, "")
        }
    ) : DirectInstallPort {
        var preflightCalled = false
        val abandonedSessions = mutableListOf<Int>()

        override fun preflight(): DirectInstallPreflight {
            preflightCalled = true
            return preflightResult
        }

        override fun createSession(expectedSize: Long): Int {
            timeline += "create:$sessionId"
            return sessionId
        }

        override fun openSession(sessionId: Int): DirectInstallSession {
            openSessionError?.let { throw it }
            return object : DirectInstallSession {
                override fun openWrite(expectedSize: Long): OutputStream = writtenBuffer
                override fun fsync(output: OutputStream) {
                    timeline += "fsync:$sessionId"
                }

                override suspend fun commitAndAwait(
                    sessionId: Int,
                    timeoutMs: Long,
                    onCommitStarted: () -> Unit
                ): DirectInstallCallback? = commitCallback(sessionId, onCommitStarted)

                override fun close() {
                    timeline += "close:$sessionId"
                }
            }
        }

        override fun abandonSession(sessionId: Int) {
            abandonedSessions += sessionId
        }
    }
}
