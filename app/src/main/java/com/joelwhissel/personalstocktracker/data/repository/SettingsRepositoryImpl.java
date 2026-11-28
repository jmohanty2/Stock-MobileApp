package com.joelwhissel.personalstocktracker.data.repository;

import android.content.Context;
import android.content.SharedPreferences;

import java.time.Clock;
import java.time.LocalDate;

/** SettingsRepository backed by SharedPreferences, so values survive restarts. */
public class SettingsRepositoryImpl implements SettingsRepository {

    static final String PREFS_NAME = "settings";
    static final String KEY_SLOW_MOVER_PCT = "slow_mover_pct";
    static final String KEY_SLOW_MOVER_DAYS = "slow_mover_days";
    static final String KEY_HISTORY_CALLS = "history_calls";
    /** Day (yyyy-MM-dd, device time zone) the history counter belongs to. */
    static final String KEY_HISTORY_CALLS_DATE = "history_calls_date";

    private final SharedPreferences prefs;
    private final Clock clock;

    public SettingsRepositoryImpl(SharedPreferences prefs, Clock clock) {
        this.prefs = prefs;
        this.clock = clock;
    }

    public static SettingsRepositoryImpl create(Context context) {
        return new SettingsRepositoryImpl(
                context.getApplicationContext()
                        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                Clock.systemDefaultZone());
    }

    @Override
    public synchronized double slowMoverPct() {
        if (!prefs.contains(KEY_SLOW_MOVER_PCT)) return DEFAULT_SLOW_MOVER_PCT;
        // Stored as raw bits: a float would turn 2.1 into 2.0999999
        return Double.longBitsToDouble(prefs.getLong(KEY_SLOW_MOVER_PCT, 0L));
    }

    @Override
    public synchronized int slowMoverDays() {
        return prefs.getInt(KEY_SLOW_MOVER_DAYS, DEFAULT_SLOW_MOVER_DAYS);
    }

    /** @throws IllegalArgumentException if pct is not a positive number or days is below 1 */
    @Override
    public synchronized void setSlowMoverThresholds(double pct, int days) {
        if (!(pct > 0) || Double.isInfinite(pct) || days < 1) {
            throw new IllegalArgumentException("pct=" + pct + ", days=" + days);
        }
        prefs.edit()
                .putLong(KEY_SLOW_MOVER_PCT, Double.doubleToRawLongBits(pct))
                .putInt(KEY_SLOW_MOVER_DAYS, days)
                .apply();
    }

    @Override
    public synchronized int historyCallsToday() {
        return today().equals(prefs.getString(KEY_HISTORY_CALLS_DATE, null))
                ? prefs.getInt(KEY_HISTORY_CALLS, 0)
                : 0;
    }

    @Override
    public synchronized boolean tryUseHistoryCall() {
        int used = historyCallsToday();
        if (used >= HISTORY_CALLS_PER_DAY) return false;
        prefs.edit()
                .putString(KEY_HISTORY_CALLS_DATE, today())
                .putInt(KEY_HISTORY_CALLS, used + 1)
                .apply();
        return true;
    }

    private String today() {
        return LocalDate.now(clock).toString();
    }
}
