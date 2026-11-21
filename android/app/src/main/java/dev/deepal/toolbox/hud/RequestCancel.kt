package dev.deepal.toolbox.hud

import java.io.IOException
import java.net.HttpURLConnection
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal class RequestCancel private constructor(private val parent: RequestCancel?) {
    internal class CancelledException : IOException("cancelled")

    private val cancelled = AtomicBoolean()
    private val lock = Any()
    private val connections: MutableSet<HttpURLConnection> =
        Collections.newSetFromMap(IdentityHashMap<HttpURLConnection, Boolean>())
    private val children = ArrayList<RequestCancel>()

    constructor() : this(null)

    fun child(): RequestCancel {
        val child = RequestCancel(this)
        val alreadyCancelled = synchronized(lock) {
            val current = cancelled.get()
            if (!current) children.add(child)
            current
        }
        if (alreadyCancelled) child.cancel()
        return child
    }

    fun isCancelled(): Boolean =
        cancelled.get()
            || (parent != null && parent.isCancelled())
            || Thread.currentThread().isInterrupted

    @Throws(CancelledException::class)
    fun throwIfCancelled() {
        if (isCancelled()) throw CancelledException()
    }

    @Throws(CancelledException::class)
    fun register(connection: HttpURLConnection?) {
        if (connection == null) return
        val abort = synchronized(lock) {
            val current = isCancelled()
            if (!current) connections.add(connection)
            current
        }
        if (abort) {
            disconnectQuietly(connection)
            throw CancelledException()
        }
    }

    fun unregister(connection: HttpURLConnection?) {
        if (connection == null) return
        synchronized(lock) {
            connections.remove(connection)
        }
    }

    fun cancel() {
        if (!cancelled.compareAndSet(false, true)) return
        val (snapshotConnections, snapshotChildren) = synchronized(lock) {
            val keptConnections = ArrayList(connections)
            connections.clear()
            val keptChildren = ArrayList(children)
            children.clear()
            keptConnections to keptChildren
        }
        for (child in snapshotChildren) child.cancel()
        for (connection in snapshotConnections) disconnectQuietly(connection)
    }

    private companion object {
        fun disconnectQuietly(connection: HttpURLConnection) {
            try {
                connection.disconnect()
            } catch (_: Throwable) {
            }
        }
    }
}
