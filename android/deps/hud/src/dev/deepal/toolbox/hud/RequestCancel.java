package dev.deepal.toolbox.hud;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

final class RequestCancel {
    static final class CancelledException extends IOException {
        CancelledException() {
            super("cancelled");
        }
    }

    private final RequestCancel parent;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Object lock = new Object();
    private final Set<HttpURLConnection> connections =
            Collections.newSetFromMap(new IdentityHashMap<HttpURLConnection, Boolean>());
    private final List<RequestCancel> children = new ArrayList<>();

    RequestCancel() {
        this(null);
    }

    private RequestCancel(RequestCancel parent) {
        this.parent = parent;
    }

    RequestCancel child() {
        RequestCancel child = new RequestCancel(this);
        boolean alreadyCancelled;
        synchronized (lock) {
            alreadyCancelled = cancelled.get();
            if (!alreadyCancelled) children.add(child);
        }
        if (alreadyCancelled) child.cancel();
        return child;
    }

    boolean isCancelled() {
        return cancelled.get()
                || (parent != null && parent.isCancelled())
                || Thread.currentThread().isInterrupted();
    }

    void throwIfCancelled() throws CancelledException {
        if (isCancelled()) throw new CancelledException();
    }

    void register(HttpURLConnection connection) throws CancelledException {
        if (connection == null) return;
        boolean abort;
        synchronized (lock) {
            abort = isCancelled();
            if (!abort) connections.add(connection);
        }
        if (abort) {
            disconnectQuietly(connection);
            throw new CancelledException();
        }
    }

    void unregister(HttpURLConnection connection) {
        if (connection == null) return;
        synchronized (lock) {
            connections.remove(connection);
        }
    }

    void cancel() {
        if (!cancelled.compareAndSet(false, true)) return;
        List<HttpURLConnection> snapshotConnections;
        List<RequestCancel> snapshotChildren;
        synchronized (lock) {
            snapshotConnections = new ArrayList<>(connections);
            connections.clear();
            snapshotChildren = new ArrayList<>(children);
            children.clear();
        }
        for (RequestCancel child : snapshotChildren) {
            child.cancel();
        }
        for (HttpURLConnection connection : snapshotConnections) {
            disconnectQuietly(connection);
        }
    }

    private static void disconnectQuietly(HttpURLConnection connection) {
        try {
            connection.disconnect();
        } catch (Throwable ignored) {
        }
    }
}
