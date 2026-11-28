package com.joelwhissel.personalstocktracker.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

public class SettingsRepositoryImplTest {

    private static final double DELTA = 1e-12;
    private static final ZoneId DENVER = ZoneId.of("America/Denver");

    private InMemorySharedPreferences prefs;
    private MutableClock clock;
    private SettingsRepositoryImpl settings;

    @Before
    public void setUp() {
        prefs = new InMemorySharedPreferences();
        clock = new MutableClock(Instant.parse("2026-11-28T17:00:00Z"), DENVER);
        settings = new SettingsRepositoryImpl(prefs, clock);
    }

    // ---------------------------------------------------------------- thresholds

    @Test
    public void thresholds_defaultBeforeAnythingIsSaved() {
        assertEquals(SettingsRepository.DEFAULT_SLOW_MOVER_PCT, settings.slowMoverPct(), DELTA);
        assertEquals(SettingsRepository.DEFAULT_SLOW_MOVER_DAYS, settings.slowMoverDays());
    }

    @Test
    public void thresholds_savedValuesSurviveANewInstance() {
        settings.setSlowMoverThresholds(2.1, 15);

        SettingsRepositoryImpl reopened = new SettingsRepositoryImpl(prefs, clock);

        assertEquals(2.1, reopened.slowMoverPct(), 0.0);   // exact, not 2.0999999
        assertEquals(15, reopened.slowMoverDays());
    }

    @Test
    public void thresholds_invalidValuesAreRejected_andNothingIsSaved() {
        assertThrows(IllegalArgumentException.class, () -> settings.setSlowMoverThresholds(0, 10));
        assertThrows(IllegalArgumentException.class, () -> settings.setSlowMoverThresholds(-1, 10));
        assertThrows(IllegalArgumentException.class,
                () -> settings.setSlowMoverThresholds(Double.NaN, 10));
        assertThrows(IllegalArgumentException.class,
                () -> settings.setSlowMoverThresholds(Double.POSITIVE_INFINITY, 10));
        assertThrows(IllegalArgumentException.class, () -> settings.setSlowMoverThresholds(2, 0));

        assertTrue(prefs.getAll().isEmpty());
    }

    // ---------------------------------------------------------------- history budget

    @Test
    public void historyBudget_allows22Calls_refusesThe23rd() {
        for (int i = 1; i <= SettingsRepository.HISTORY_CALLS_PER_DAY; i++) {
            assertTrue("call " + i, settings.tryUseHistoryCall());
        }

        assertFalse(settings.tryUseHistoryCall());
        assertEquals(SettingsRepository.HISTORY_CALLS_PER_DAY, settings.historyCallsToday());
    }

    @Test
    public void historyBudget_resetsOnTheNextLocalDay() {
        useAllCalls();

        clock.instant = Instant.parse("2026-11-29T06:59:00Z");   // 23:59 in Denver, same day
        assertFalse(settings.tryUseHistoryCall());

        clock.instant = Instant.parse("2026-11-29T07:00:00Z");   // midnight in Denver
        assertEquals(0, settings.historyCallsToday());
        assertTrue(settings.tryUseHistoryCall());
        assertEquals(1, settings.historyCallsToday());
    }

    @Test
    public void historyBudget_countSurvivesANewInstance() {
        settings.tryUseHistoryCall();
        settings.tryUseHistoryCall();

        assertEquals(2, new SettingsRepositoryImpl(prefs, clock).historyCallsToday());
    }

    @Test
    public void historyBudget_countFromAnEarlierDayIsIgnored() {
        prefs.edit()
                .putString(SettingsRepositoryImpl.KEY_HISTORY_CALLS_DATE, "2026-11-27")
                .putInt(SettingsRepositoryImpl.KEY_HISTORY_CALLS, 22)
                .apply();

        assertEquals(0, settings.historyCallsToday());
        assertTrue(settings.tryUseHistoryCall());
        assertEquals("2026-11-28",
                prefs.getString(SettingsRepositoryImpl.KEY_HISTORY_CALLS_DATE, null));
    }

    private void useAllCalls() {
        for (int i = 0; i < SettingsRepository.HISTORY_CALLS_PER_DAY; i++) {
            settings.tryUseHistoryCall();
        }
    }

    /** A clock the test can move. */
    private static final class MutableClock extends Clock {
        Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone == null ? ZoneOffset.UTC : zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
