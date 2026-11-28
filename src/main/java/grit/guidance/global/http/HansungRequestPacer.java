package grit.guidance.global.http;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

public final class HansungRequestPacer {
    private static final long INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(1_500);

    private final ReentrantLock lock = new ReentrantLock(true);
    private long lastRequestEnd = System.nanoTime() - INTERVAL_NANOS;

    public <T> T execute(HttpCall<T> call) throws IOException {
        try {
            lock.lockInterruptibly();
            try {
                long remaining;
                while ((remaining = INTERVAL_NANOS - (System.nanoTime() - lastRequestEnd)) > 0) {
                    TimeUnit.NANOSECONDS.sleep(remaining);
                }
                try {
                    return call.execute();
                } finally {
                    lastRequestEnd = System.nanoTime();
                }
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting to send a Hansung request");
        }
    }

    @FunctionalInterface
    public interface HttpCall<T> {
        T execute() throws IOException;
    }
}
