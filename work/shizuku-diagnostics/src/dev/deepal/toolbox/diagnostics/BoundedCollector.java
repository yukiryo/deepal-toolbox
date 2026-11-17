package dev.deepal.toolbox.diagnostics;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Binder transactions cannot be forcibly interrupted; one stalled collection owns the lease. */
final class BoundedCollector {
    private static final AtomicBoolean ACTIVE = new AtomicBoolean();
    private static final ThreadPoolExecutor WORKER = executor(1, "toolbox-diagnostics-control");
    private static final ThreadPoolExecutor READERS = executor(2, "toolbox-diagnostics-reader");
    private static final ThreadPoolExecutor CLEANER = executor(1, "toolbox-diagnostics-cleanup");

    interface Job { String collect(Control control) throws Exception; }
    interface Cleanup { void close() throws Exception; }

    static final class Control {
        private final long deadline;
        private final AtomicInteger tasks = new AtomicInteger(1);
        private final CountDownLatch finished = new CountDownLatch(1);
        private final List<Cleanup> cleanup = new ArrayList<>();
        private final StringBuilder notes = new StringBuilder();
        private final AtomicBoolean cleaning = new AtomicBoolean();
        private volatile boolean cancelled;
        private volatile String phase = "metadata";

        Control(long milliseconds) { deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(milliseconds); }

        void phase(String value) throws TimeoutException {
            check();
            phase = value;
        }

        synchronized void note(String value) {
            int remaining = 80 * 1024 - notes.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            if (remaining < 2) return;
            notes.append(Utf8.head(value, remaining - 1)).append('\n');
        }

        synchronized String notes() { return notes.toString(); }

        void check() throws TimeoutException {
            if (cancelled || System.nanoTime() >= deadline || Thread.currentThread().isInterrupted())
                throw new TimeoutException("diagnostic deadline reached");
        }

        long remaining() { return Math.max(0, deadline - System.nanoTime()); }

        void addCleanup(Cleanup action) {
            synchronized (cleanup) { cleanup.add(action); }
            if (cancelled) startCleanup();
        }

        Future<String> startRead(final InputStream stream, final int limit) throws Exception {
            addCleanup(stream::close);
            check();
            tasks.incrementAndGet();
            try {
                return READERS.submit(() -> {
                    try {
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream(Math.min(limit, 8192));
                        byte[] buffer = new byte[2048];
                        while (bytes.size() < limit) {
                            check();
                            int count = stream.read(buffer, 0, Math.min(buffer.length, limit - bytes.size()));
                            if (count < 0) break;
                            if (count == 0) continue;
                            bytes.write(buffer, 0, count);
                        }
                        return Utf8.decode(bytes.toByteArray(), bytes.size());
                    } finally { finishTask(); }
                });
            } catch (RuntimeException rejected) {
                finishTask();
                throw rejected;
            }
        }

        String awaitRead(Future<String> future) throws Exception {
            check();
            return future.get(remaining(), TimeUnit.NANOSECONDS);
        }

        String read(InputStream stream, int limit) throws Exception {
            return awaitRead(startRead(stream, limit));
        }

        void cancel() {
            cancelled = true;
            startCleanup();
        }

        void startCleanup() {
            synchronized (cleanup) {
                if (cleanup.isEmpty() || !cleaning.compareAndSet(false, true)) return;
            }
            tasks.incrementAndGet();
            try {
                CLEANER.execute(() -> {
                    try {
                        while (true) {
                            Cleanup action;
                            synchronized (cleanup) {
                                if (cleanup.isEmpty()) {
                                    cleaning.set(false);
                                    break;
                                }
                                action = cleanup.remove(cleanup.size() - 1);
                            }
                            phase = "cleanup";
                            try { action.close(); } catch (Throwable ignored) { }
                        }
                    } finally { finishTask(); }
                });
            } catch (RuntimeException rejected) {
                // The single active lease normally prevents this; keep failure bounded regardless.
                cleaning.set(false);
                finishTask();
                note("cleanup scheduling unavailable; process resources may remain pending");
            }
        }

        void finishTask() {
            if (tasks.decrementAndGet() == 0) {
                ACTIVE.set(false);
                finished.countDown();
            }
        }
    }

    static final class Result {
        final boolean timedOut;
        final String text;
        Result(boolean timedOut, String text) { this.timedOut = timedOut; this.text = text; }
    }

    static Result run(Job job, long milliseconds) {
        if (!ACTIVE.compareAndSet(false, true))
            return new Result(false, "busy: 上一次只读日志采集或资源清理仍未返回；本次仍可导出本地事件。\n");
        final Control control = new Control(milliseconds);
        Future<String> future;
        try {
            future = WORKER.submit(() -> {
                try { return job.collect(control); }
                finally { control.cancel(); control.finishTask(); }
            });
        } catch (RuntimeException rejected) {
            control.finishTask();
            return new Result(false, "只读采集线程暂不可用；仍可导出本地事件。\n");
        }
        try {
            String text = future.get(control.remaining(), TimeUnit.NANOSECONDS);
            if (!control.finished.await(control.remaining(), TimeUnit.NANOSECONDS)) throw new TimeoutException();
            return new Result(false, text == null ? control.notes() : text);
        } catch (TimeoutException timeout) {
            String phase = control.phase;
            control.cancel();
            future.cancel(true);
            return new Result(true, control.notes() + "timeout: " + phase +
                "；已达到只读采集总期限，保留本地事件。仍在等待的远程调用/清理最多占用一个采集组，不继续创建线程。\n");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            control.cancel();
            future.cancel(true);
            return new Result(false, control.notes() + "只读采集被取消；保留本地事件。\n");
        } catch (Exception failure) {
            control.cancel();
            Throwable cause = failure.getCause() == null ? failure : failure.getCause();
            return new Result(false, control.notes() + "只读采集不可用：" + Redactor.clean(cause.toString()) + "\n");
        }
    }

    private static ThreadPoolExecutor executor(int maximum, final String name) {
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
        return new ThreadPoolExecutor(0, maximum, 15, TimeUnit.SECONDS, new SynchronousQueue<>(), factory);
    }
}
