package com.joelwhissel.personalstocktracker.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.google.gson.Gson;
import com.joelwhissel.personalstocktracker.data.local.AlertDao;
import com.joelwhissel.personalstocktracker.data.local.StockEntity;
import com.joelwhissel.personalstocktracker.data.remote.AlphaVantageApi;
import com.joelwhissel.personalstocktracker.data.remote.ApiException;
import com.joelwhissel.personalstocktracker.data.remote.FinnhubApi;
import com.joelwhissel.personalstocktracker.data.remote.dto.DailyDto;
import com.joelwhissel.personalstocktracker.data.remote.dto.QuoteDto;
import com.joelwhissel.personalstocktracker.data.remote.dto.SearchDto;
import com.joelwhissel.personalstocktracker.data.repository.fake.FakeSettingsRepository;
import com.joelwhissel.personalstocktracker.domain.DailyPrice;
import com.joelwhissel.personalstocktracker.domain.Holding;
import com.joelwhissel.personalstocktracker.domain.StockQuote;
import com.joelwhissel.personalstocktracker.domain.enums.ErrorType;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.Delayed;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class StockRepositoryImplTest {

    private static final double DELTA = 1e-9;
    private static final String TODAY = "2026-11-27";

    @Rule
    public InstantTaskExecutorRule instantTasks = new InstantTaskExecutorRule();

    private final Gson gson = new Gson();
    private InMemoryDaos daos;
    private AlertDao alertDao;
    private FinnhubApi finnhub;
    private AlphaVantageApi alphaVantage;
    private AlertRepository alerts;
    private FakeSettingsRepository settings;
    private RecordingScheduler scheduler;
    private List<Runnable> mainThread;
    private MutableClock clock;
    private StockRepositoryImpl repo;

    @Before
    public void setUp() {
        daos = new InMemoryDaos();
        alertDao = mock(AlertDao.class);
        finnhub = mock(FinnhubApi.class);
        alphaVantage = mock(AlphaVantageApi.class);
        alerts = mock(AlertRepository.class);
        settings = new FakeSettingsRepository();
        scheduler = new RecordingScheduler();
        mainThread = new ArrayList<>();
        clock = new MutableClock(Instant.parse(TODAY + "T15:00:00Z"));

        repo = new StockRepositoryImpl(daos.stockDao, daos.holdingDao, daos.historyDao, alertDao,
                Runnable::run, finnhub, alphaVantage, alerts, settings,
                new DirectExecutorService(), scheduler, mainThread::add,
                new RateLimiter(1000, 60_000L, RateLimiter.SYSTEM), clock);
    }

    // ---------------------------------------------------------------- watchlist add

    @Test
    public void addToWatchlist_newTicker_savesRowWithNameAndQuote() {
        givenSearch("AAPL", "AAPL", "APPLE INC");
        givenQuote("AAPL", 189.84, 188.22);

        Resource<StockQuote> r = repo.addToWatchlistSync(" aapl ");

        assertEquals(Resource.Status.SUCCESS, r.status);
        assertEquals("AAPL", r.data.getTicker());
        assertEquals("APPLE INC", r.data.getCompanyName());
        assertEquals(189.84, r.data.getPrice(), DELTA);
        StockEntity row = daos.stocks.get("AAPL");
        assertTrue(row.inWatchlist);
        assertEquals("APPLE INC", row.companyName);
    }

    @Test
    public void addToWatchlist_alreadyWatched_isDuplicate_withoutApiCalls() {
        daos.putStock("AAPL", true, 190);

        assertEquals(ErrorType.DUPLICATE, repo.addToWatchlistSync("AAPL").error);
        verifyNoInteractions(finnhub);
    }

    @Test
    public void addToWatchlist_heldTicker_isAddedWithoutApiCalls() {
        daos.putStock("MSFT", false, 415);
        daos.putHolding("MSFT", 2, 400);

        Resource<StockQuote> r = repo.addToWatchlistSync("MSFT");

        assertEquals(Resource.Status.SUCCESS, r.status);
        assertTrue(daos.stocks.get("MSFT").inWatchlist);
        verifyNoInteractions(finnhub);
    }

    @Test
    public void addToWatchlist_partialSearchMatchOnly_isNotFound_andNothingSaved() {
        givenSearch("AAP", "AAPL", "APPLE INC");

        assertEquals(ErrorType.STOCK_NOT_FOUND, repo.addToWatchlistSync("AAP").error);
        assertTrue(daos.stocks.isEmpty());
        verify(finnhub, never()).getQuote(anyString());
    }

    @Test
    public void addToWatchlist_zeroQuote_isNotFound() {
        givenSearch("ZZZZ", "ZZZZ", "ZZZZ CORP");
        givenQuote("ZZZZ", 0, 0);

        assertEquals(ErrorType.STOCK_NOT_FOUND, repo.addToWatchlistSync("ZZZZ").error);
        assertTrue(daos.stocks.isEmpty());
    }

    @Test
    public void addToWatchlist_malformedTicker_isNotFound_withoutApiCalls() {
        assertEquals(ErrorType.STOCK_NOT_FOUND, repo.addToWatchlistSync("  ").error);
        assertEquals(ErrorType.STOCK_NOT_FOUND, repo.addToWatchlistSync("ABCDEFGHIJK").error);
        assertEquals(ErrorType.STOCK_NOT_FOUND, repo.addToWatchlistSync("AB CD").error);
        verifyNoInteractions(finnhub);
    }

    @Test
    public void addToWatchlist_atLimit_isLimitReached_withoutApiCalls() {
        fillToLimit();

        assertEquals(ErrorType.LIMIT_REACHED, repo.addToWatchlistSync("AAPL").error);
        verifyNoInteractions(finnhub);
    }

    @Test
    public void addToWatchlist_atLimit_rowInUndoWindow_isLimitReached() {
        fillToLimit();
        daos.putStock("AAPL", false, 190);   // removed, Undo window still open

        assertEquals(ErrorType.LIMIT_REACHED, repo.addToWatchlistSync("AAPL").error);
        assertFalse(daos.stocks.get("AAPL").inWatchlist);
    }

    @Test
    public void addToWatchlist_timeout_isNetworkError() {
        when(finnhub.search("AAPL")).thenReturn(StubCall.fail(new SocketTimeoutException()));

        assertEquals(ErrorType.NETWORK_ERROR, repo.addToWatchlistSync("AAPL").error);
        assertTrue(daos.stocks.isEmpty());
    }

    @Test
    public void addToWatchlist_rateLimitedOrHttpError_isNetworkError() {
        when(finnhub.search("AAPL"))
                .thenReturn(StubCall.fail(new ApiException(429, true, "limit")));
        assertEquals(ErrorType.NETWORK_ERROR, repo.addToWatchlistSync("AAPL").error);

        when(finnhub.search("AAPL")).thenReturn(StubCall.httpError(401));
        assertEquals(ErrorType.NETWORK_ERROR, repo.addToWatchlistSync("AAPL").error);
    }

    @Test
    public void addToWatchlist_deliversResultOnMainExecutor() {
        daos.putStock("AAPL", true, 190);
        List<Resource<StockQuote>> results = new ArrayList<>();

        repo.addToWatchlist("AAPL", results::add);

        assertTrue(results.isEmpty());
        assertEquals(1, mainThread.size());
        mainThread.get(0).run();
        assertEquals(ErrorType.DUPLICATE, results.get(0).error);
    }

    // ---------------------------------------------------------------- portfolio

    @Test
    public void addHolding_newTicker_createsUnwatchedRowAndHolding() {
        givenSearch("NVDA", "NVDA", "NVIDIA CORP");
        givenQuote("NVDA", 142, 140);

        Resource<Holding> r = repo.addHoldingSync("nvda", 1.5, 120);

        assertEquals(Resource.Status.SUCCESS, r.status);
        assertEquals(1.5, r.data.getShares(), DELTA);
        assertEquals(142, r.data.getQuote().getPrice(), DELTA);
        assertFalse(daos.stocks.get("NVDA").inWatchlist);
        assertEquals(120, daos.holdings.get("NVDA").avgBuyPrice, DELTA);
    }

    @Test
    public void addHolding_alreadyHeld_isDuplicate() {
        daos.putStock("MSFT", false, 415);
        daos.putHolding("MSFT", 2, 400);

        assertEquals(ErrorType.DUPLICATE, repo.addHoldingSync("MSFT", 1, 1).error);
        assertEquals(2, daos.holdings.get("MSFT").shares, DELTA);
    }

    @Test
    public void addHolding_watchedTicker_usesExistingRow_withoutApiCalls() {
        daos.putStock("AAPL", true, 190);

        assertEquals(Resource.Status.SUCCESS, repo.addHoldingSync("AAPL", 10, 185).status);
        assertNotNull(daos.holdings.get("AAPL"));
        verifyNoInteractions(finnhub);
    }

    @Test
    public void updateHolding_changesSharesAndPrice() {
        daos.putStock("MSFT", false, 415);
        daos.putHolding("MSFT", 2, 400);

        repo.updateHolding("msft", 3.25, 410);

        assertEquals(3.25, daos.holdings.get("MSFT").shares, DELTA);
        assertEquals(410, daos.holdings.get("MSFT").avgBuyPrice, DELTA);
    }

    @Test
    public void removeHolding_notWatched_deletesRowAndHistory() {
        daos.putStock("MSFT", false, 415);
        daos.putHolding("MSFT", 2, 400);
        daos.putHistory("MSFT", "2026-11-26", 414);

        repo.removeHolding("MSFT");

        assertNull(daos.stocks.get("MSFT"));
        assertNull(daos.history.get("MSFT"));
    }

    @Test
    public void removeHolding_watched_keepsRow() {
        daos.putStock("AAPL", true, 190);
        daos.putHolding("AAPL", 10, 185);

        repo.removeHolding("AAPL");

        assertNull(daos.holdings.get("AAPL"));
        assertNotNull(daos.stocks.get("AAPL"));
    }

    // ---------------------------------------------------------------- remove and undo

    @Test
    public void remove_thenUndo_keepsRowWatched() {
        daos.putStock("AAPL", true, 190);

        repo.removeFromWatchlist("AAPL");
        assertFalse(daos.stocks.get("AAPL").inWatchlist);
        repo.undoRemove("AAPL");

        assertTrue(daos.stocks.get("AAPL").inWatchlist);
    }

    @Test
    public void remove_thenCommit_deletesUnheldRow_keepsHeldRow() {
        daos.putStock("AAPL", true, 190);
        daos.putStock("MSFT", true, 415);
        daos.putHolding("MSFT", 2, 400);

        repo.removeFromWatchlist("AAPL");
        repo.removeFromWatchlist("MSFT");
        repo.commitRemove("AAPL");
        repo.commitRemove("MSFT");

        assertNull(daos.stocks.get("AAPL"));
        assertNotNull(daos.stocks.get("MSFT"));
    }

    @Test
    public void countAlertsDeletedOnRemove_isZeroWhenHeld() {
        daos.putStock("AAPL", true, 190);
        daos.putStock("MSFT", true, 415);
        daos.putHolding("MSFT", 2, 400);
        when(alertDao.countForTicker("AAPL")).thenReturn(3);
        when(alertDao.countForTicker("MSFT")).thenReturn(2);
        List<Resource<Integer>> results = new ArrayList<>();

        repo.countAlertsDeletedOnRemove("AAPL", results::add);
        repo.countAlertsDeletedOnRemove("MSFT", results::add);
        mainThread.forEach(Runnable::run);

        assertEquals(Integer.valueOf(3), results.get(0).data);
        assertEquals(Integer.valueOf(0), results.get(1).data);
    }

    // ---------------------------------------------------------------- refresh

    @Test
    public void refresh_updatesTrackedRowsOnly_andEvaluatesAlerts() {
        daos.putStock("AAPL", true, 190);
        daos.putStock("KO", false, 63);   // in its Undo window: not tracked
        givenQuote("AAPL", 195.5, 190);

        Resource<List<StockQuote>> r = repo.refreshQuotesSync(Arrays.asList("aapl", "KO", "ZZZZ"));

        assertEquals(Resource.Status.SUCCESS, r.status);
        assertEquals(1, r.data.size());
        assertEquals(195.5, daos.stocks.get("AAPL").currentPrice, DELTA);
        assertEquals("AAPL Inc", r.data.get(0).getCompanyName());
        verify(finnhub, never()).getQuote("KO");
        assertNull(repo.observeRefreshError().getValue());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Double>> prices = ArgumentCaptor.forClass(Map.class);
        verify(alerts).evaluateAndNotify(prices.capture());
        assertEquals(Collections.singletonMap("AAPL", 195.5), prices.getValue());
    }

    @Test
    public void refresh_networkError_keepsUnfetchedRows_andReportsError() {
        daos.putStock("AAPL", true, 190);
        daos.putStock("MSFT", true, 415);
        givenQuote("AAPL", 195.5, 190);
        when(finnhub.getQuote("MSFT")).thenReturn(StubCall.fail(new IOException("offline")));

        Resource<List<StockQuote>> r = repo.refreshQuotesSync(repo.getTrackedTickersSync());

        assertEquals(ErrorType.NETWORK_ERROR, r.error);
        assertEquals(195.5, daos.stocks.get("AAPL").currentPrice, DELTA);
        assertEquals(415, daos.stocks.get("MSFT").currentPrice, DELTA);
        assertEquals(ErrorType.NETWORK_ERROR, repo.observeRefreshError().getValue());
        verify(alerts).evaluateAndNotify(Collections.singletonMap("AAPL", 195.5));
    }

    @Test
    public void refresh_nothingFetched_doesNotEvaluateAlerts() {
        daos.putStock("AAPL", true, 190);
        when(finnhub.getQuote("AAPL")).thenReturn(StubCall.fail(new IOException("offline")));

        repo.refreshQuotesSync(repo.getTrackedTickersSync());

        verify(alerts, never()).evaluateAndNotify(anyMap());
    }

    @Test
    public void autoRefresh_oneTimerForManyScreens_cancelledAtZero() {
        repo.startAutoRefresh();
        repo.startAutoRefresh();
        repo.stopAutoRefresh();
        CancelCountingFuture task = scheduler.futures.get(0);
        assertEquals(0, task.cancelCount);
        repo.stopAutoRefresh();
        repo.stopAutoRefresh();   // extra stop is ignored

        assertEquals(1, scheduler.futures.size());
        assertEquals(0L, scheduler.initialDelays.get(0).longValue());
        assertEquals(StockRepository.REFRESH_INTERVAL_MS, scheduler.delays.get(0).longValue());
        assertEquals(TimeUnit.MILLISECONDS, scheduler.units.get(0));
        assertEquals(1, task.cancelCount);
    }

    @Test
    public void purgeOrphansAsync_deletesUntrackedRowsOnly() {
        daos.putStock("AAPL", true, 190);
        daos.putStock("MSFT", false, 415);
        daos.putHolding("MSFT", 2, 400);
        daos.putStock("KO", false, 63);   // left behind by a kill during an Undo window
        daos.putHistory("KO", "2026-11-26", 63);

        repo.purgeOrphansAsync();

        assertNotNull(daos.stocks.get("AAPL"));
        assertNotNull(daos.stocks.get("MSFT"));
        assertNull(daos.stocks.get("KO"));
        assertNull(daos.history.get("KO"));
    }

    // ---------------------------------------------------------------- rate-limit back-off

    @Test
    public void http429_pausesFinnhubCallsForTwoMinutes_thenResumes() {
        daos.putStock("AAPL", true, 190);
        when(finnhub.getQuote("AAPL"))
                .thenReturn(StubCall.fail(new ApiException(429, true, "limit")));

        assertEquals(ErrorType.NETWORK_ERROR, repo.refreshQuotesSync(List.of("AAPL")).error);
        assertTrue(repo.isFinnhubBackingOff());

        clock.advance(Duration.ofMillis(StockRepositoryImpl.RATE_LIMIT_BACKOFF_MS - 1));
        assertEquals(ErrorType.NETWORK_ERROR, repo.refreshQuotesSync(List.of("AAPL")).error);
        assertEquals(ErrorType.NETWORK_ERROR, repo.addToWatchlistSync("MSFT").error);
        verify(finnhub, times(1)).getQuote("AAPL");
        verify(finnhub, never()).search(anyString());
        assertEquals(ErrorType.NETWORK_ERROR, repo.observeRefreshError().getValue());

        clock.advance(Duration.ofMillis(1));
        givenQuote("AAPL", 195.5, 190);
        assertFalse(repo.isFinnhubBackingOff());
        assertEquals(Resource.Status.SUCCESS, repo.refreshQuotesSync(List.of("AAPL")).status);
        assertEquals(195.5, daos.stocks.get("AAPL").currentPrice, DELTA);
        assertNull(repo.observeRefreshError().getValue());
    }

    @Test
    public void otherFailures_doNotPauseFinnhubCalls() {
        daos.putStock("AAPL", true, 190);
        when(finnhub.getQuote("AAPL"))
                .thenReturn(StubCall.fail(new ApiException(503, false, "server")))
                .thenReturn(StubCall.fail(new SocketTimeoutException()))
                .thenReturn(StubCall.httpError(403));

        for (int i = 0; i < 3; i++) repo.refreshQuotesSync(List.of("AAPL"));

        assertFalse(repo.isFinnhubBackingOff());
        verify(finnhub, times(3)).getQuote("AAPL");
    }

    @Test
    public void alphaVantageRateLimit_doesNotPauseFinnhubCalls() {
        daos.putStock("AAPL", true, 190);
        when(alphaVantage.getDailySeries("AAPL"))
                .thenReturn(StubCall.fail(new ApiException(200, true, "Note")));

        repo.getHistorySync("AAPL", 30);

        assertFalse(repo.isFinnhubBackingOff());
    }

    // ---------------------------------------------------------------- history

    @Test
    public void history_fetchesOncePerDay_thenServesCache() {
        daos.putStock("AAPL", true, 190);
        givenDaily("AAPL", "2026-11-25", 188.0, "2026-11-26", 189.5);

        Resource<List<DailyPrice>> first = repo.getHistorySync("AAPL", 30);
        Resource<List<DailyPrice>> second = repo.getHistorySync("AAPL", 30);

        assertEquals(2, first.data.size());
        assertEquals("2026-11-25", first.data.get(0).getDate());
        assertEquals(189.5, first.data.get(1).getClose(), DELTA);
        assertEquals(2, second.data.size());
        assertEquals(TODAY, daos.stocks.get("AAPL").historyFetchedOn);
        assertEquals(1, settings.historyCallsToday());
        verify(alphaVantage, times(1)).getDailySeries("AAPL");
    }

    @Test
    public void history_returnsOnlyLatestDays() {
        daos.putStock("AAPL", true, 190);
        daos.stocks.get("AAPL").historyFetchedOn = TODAY;
        daos.putHistory("AAPL", "2026-11-24", 186);
        daos.putHistory("AAPL", "2026-11-25", 188);
        daos.putHistory("AAPL", "2026-11-26", 189);

        List<DailyPrice> prices = repo.getHistorySync("AAPL", 2).data;

        assertEquals(2, prices.size());
        assertEquals("2026-11-25", prices.get(0).getDate());
    }

    @Test
    public void history_budgetSpent_refusesCall_andServesOlderCache() {
        daos.putStock("AAPL", true, 190);
        daos.stocks.get("AAPL").historyFetchedOn = "2026-11-26";
        daos.putHistory("AAPL", "2026-11-25", 188);
        for (int i = 0; i < SettingsRepository.HISTORY_CALLS_PER_DAY; i++) {
            assertTrue(settings.tryUseHistoryCall());
        }

        Resource<List<DailyPrice>> r = repo.getHistorySync("AAPL", 30);

        assertEquals(Resource.Status.SUCCESS, r.status);
        assertEquals("2026-11-25", r.data.get(0).getDate());
        verifyNoInteractions(alphaVantage);
        assertEquals("2026-11-26", daos.stocks.get("AAPL").historyFetchedOn);
    }

    @Test
    public void history_fetchFails_withoutCache_isNetworkError() {
        daos.putStock("AAPL", true, 190);
        when(alphaVantage.getDailySeries("AAPL"))
                .thenReturn(StubCall.fail(new ApiException(200, true, "Note")));

        assertEquals(ErrorType.NETWORK_ERROR, repo.getHistorySync("AAPL", 30).error);
        assertNull(daos.stocks.get("AAPL").historyFetchedOn);
    }

    @Test
    public void history_errorBody_servesCache_andRetriesLater() {
        daos.putStock("AAPL", true, 190);
        daos.putHistory("AAPL", "2026-11-25", 188);
        when(alphaVantage.getDailySeries("AAPL"))
                .thenReturn(StubCall.ok(gson.fromJson("{\"Error Message\":\"bad\"}", DailyDto.class)));

        Resource<List<DailyPrice>> r = repo.getHistorySync("AAPL", 30);

        assertEquals(1, r.data.size());
        assertNull(daos.stocks.get("AAPL").historyFetchedOn);
    }

    @Test
    public void history_untrackedTicker_isNotFound() {
        assertEquals(ErrorType.STOCK_NOT_FOUND, repo.getHistorySync("AAPL", 30).error);
        verifyNoInteractions(alphaVantage);
    }

    // ---------------------------------------------------------------- observe and reminders

    @Test
    public void observeWatchlistAndHoldings_mapRowsToDomain() {
        daos.putStock("AAPL", true, 190);
        daos.putStock("MSFT", false, 400);
        daos.putHolding("MSFT", 2, 350);

        List<StockQuote> watch = observe(repo.observeWatchlist());
        List<Holding> held = observe(repo.observeHoldings());

        assertEquals(1, watch.size());
        assertEquals("AAPL", watch.get(0).getTicker());
        assertEquals(1, held.size());
        assertEquals(800, held.get(0).marketValue(), DELTA);
        assertEquals(100, held.get(0).totalGain(), DELTA);
        assertNull(observe(repo.observeQuote("KO")));
        assertEquals(190, observe(repo.observeQuote("aapl")).getPrice(), DELTA);
    }

    @Test
    public void lastReminderAt_roundTrips() {
        daos.putStock("AAPL", true, 190);

        assertEquals(0, repo.getLastReminderAtSync("AAPL"));
        repo.setLastReminderAtSync("aapl", 1234L);
        assertEquals(1234L, repo.getLastReminderAtSync("AAPL"));
        assertEquals(0, repo.getLastReminderAtSync("ZZZZ"));
    }

    // ---------------------------------------------------------------- helpers

    private void givenSearch(String query, String symbol, String name) {
        SearchDto s = gson.fromJson("{\"count\":1,\"result\":[{\"symbol\":\"" + symbol
                + "\",\"displaySymbol\":\"" + symbol + "\",\"description\":\"" + name
                + "\",\"type\":\"Common Stock\"}]}", SearchDto.class);
        when(finnhub.search(query)).thenReturn(StubCall.ok(s));
    }

    private void givenQuote(String ticker, double price, double previousClose) {
        QuoteDto q = new QuoteDto();
        q.currentPrice = price;
        q.previousClose = previousClose;
        q.change = price - previousClose;
        q.changePercent = previousClose == 0 ? 0 : (price - previousClose) / previousClose * 100;
        q.open = previousClose;
        q.dayHigh = Math.max(price, previousClose);
        q.dayLow = Math.min(price, previousClose);
        q.timestamp = 1764190800L;
        when(finnhub.getQuote(ticker)).thenReturn(StubCall.ok(q));
    }

    private void givenDaily(String ticker, String date1, double close1, String date2,
                            double close2) {
        String json = "{\"Time Series (Daily)\":{"
                + "\"" + date2 + "\":{\"2. high\":\"" + close2 + "\",\"3. low\":\"" + close2
                + "\",\"4. close\":\"" + close2 + "\",\"5. volume\":\"10\"},"
                + "\"" + date1 + "\":{\"2. high\":\"" + close1 + "\",\"3. low\":\"" + close1
                + "\",\"4. close\":\"" + close1 + "\",\"5. volume\":\"10\"}}}";
        when(alphaVantage.getDailySeries(ticker))
                .thenAnswer(inv -> StubCall.ok(gson.fromJson(json, DailyDto.class)));
    }

    private void fillToLimit() {
        for (int i = 0; i < StockRepository.MAX_TRACKED; i++) {
            daos.putStock("T" + i, true, 10);
        }
    }

    private static <T> T observe(androidx.lifecycle.LiveData<T> live) {
        List<T> values = new ArrayList<>();
        live.observeForever(values::add);
        assertFalse("no value emitted", values.isEmpty());
        return values.get(values.size() - 1);
    }

    /** Hand-written because Mockito's inline mock maker cannot mock JDK concurrency interfaces here. */
    private static final class RecordingScheduler extends AbstractExecutorService
            implements ScheduledExecutorService {
        final List<Long> initialDelays = new ArrayList<>();
        final List<Long> delays = new ArrayList<>();
        final List<TimeUnit> units = new ArrayList<>();
        final List<CancelCountingFuture> futures = new ArrayList<>();

        @Override
        public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay,
                                                         long delay, TimeUnit unit) {
            initialDelays.add(initialDelay);
            delays.add(delay);
            units.add(unit);
            CancelCountingFuture future = new CancelCountingFuture();
            futures.add(future);
            return future;
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <V> ScheduledFuture<V> schedule(Callable<V> callable, long delay, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay,
                                                      long period, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {
        }

        @Override
        public List<Runnable> shutdownNow() {
            return Collections.emptyList();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }

    private static final class CancelCountingFuture implements ScheduledFuture<Object> {
        int cancelCount;

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            cancelCount++;
            return true;
        }

        @Override
        public boolean isCancelled() {
            return cancelCount > 0;
        }

        @Override
        public boolean isDone() {
            return cancelCount > 0;
        }

        @Override
        public Object get() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object get(long timeout, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public long getDelay(TimeUnit unit) {
            return 0;
        }

        @Override
        public int compareTo(Delayed other) {
            return 0;
        }
    }

    /** Runs tasks on the calling thread. */
    private static final class DirectExecutorService extends AbstractExecutorService {
        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {
        }

        @Override
        public List<Runnable> shutdownNow() {
            return Collections.emptyList();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }
}
