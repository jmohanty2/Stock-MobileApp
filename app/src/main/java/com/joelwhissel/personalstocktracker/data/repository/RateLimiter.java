package com.joelwhissel.personalstocktracker.data.repository;

import java.util.ArrayDeque;
import java.util.Deque;

/** Blocks callers so that at most {@code maxCalls} start in any {@code windowMs} window. */
public class RateLimiter {

    /** Time source and sleep, replaceable in tests. */
    public interface Ticker {
        long nowMs();

        void sleepMs(long ms) throws InterruptedException;
    }

    public static final Ticker SYSTEM = new Ticker() {
        @Override
        public long nowMs() {
            return System.nanoTime() / 1_000_000L;
        }

        @Override
        public void sleepMs(long ms) throws InterruptedException {
            Thread.sleep(ms);
        }
    };

    private final int maxCalls;
    private final long windowMs;
    private final Ticker ticker;
    private final Deque<Long> starts = new ArrayDeque<>();

    public RateLimiter(int maxCalls, long windowMs, Ticker ticker) {
        if (maxCalls < 1 || windowMs < 1) throw new IllegalArgumentException();
        this.maxCalls = maxCalls;
        this.windowMs = windowMs;
        this.ticker = ticker;
    }

    /** Waits until a call is allowed, then records it. */
    public synchronized void acquire() throws InterruptedException {
        while (true) {
            long now = ticker.nowMs();
            while (!starts.isEmpty() && now - starts.peekFirst() >= windowMs) {
                starts.pollFirst();
            }
            if (starts.size() < maxCalls) {
                starts.addLast(now);
                return;
            }
            ticker.sleepMs(windowMs - (now - starts.peekFirst()));
        }
    }
}
