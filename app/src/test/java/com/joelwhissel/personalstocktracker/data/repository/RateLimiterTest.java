package com.joelwhissel.personalstocktracker.data.repository;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class RateLimiterTest {

    /** Fake time: sleeping advances the clock. */
    private static final class FakeTicker implements RateLimiter.Ticker {
        long now;
        final List<Long> sleeps = new ArrayList<>();

        @Override
        public long nowMs() {
            return now;
        }

        @Override
        public void sleepMs(long ms) {
            sleeps.add(ms);
            now += ms;
        }
    }

    @Test
    public void allowsMaxCallsPerWindow_thenWaitsForOldestToExpire() throws Exception {
        FakeTicker ticker = new FakeTicker();
        RateLimiter limiter = new RateLimiter(3, 60_000L, ticker);

        limiter.acquire();
        ticker.now = 10_000;
        limiter.acquire();
        limiter.acquire();
        assertEquals(0, ticker.sleeps.size());

        limiter.acquire();   // 4th call waits until the first is 60 s old
        assertEquals(1, ticker.sleeps.size());
        assertEquals(50_000L, (long) ticker.sleeps.get(0));
        assertEquals(60_000L, ticker.now);
    }

    @Test
    public void callsSpreadOverTime_neverWait() throws Exception {
        FakeTicker ticker = new FakeTicker();
        RateLimiter limiter = new RateLimiter(2, 1_000L, ticker);

        for (int i = 0; i < 10; i++) {
            limiter.acquire();
            ticker.now += 500;
        }
        assertEquals(0, ticker.sleeps.size());
    }
}
