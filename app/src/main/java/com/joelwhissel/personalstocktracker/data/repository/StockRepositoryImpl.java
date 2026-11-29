package com.joelwhissel.personalstocktracker.data.repository;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;

import com.google.gson.JsonParseException;
import com.joelwhissel.personalstocktracker.data.local.AlertDao;
import com.joelwhissel.personalstocktracker.data.local.AppDatabase;
import com.joelwhissel.personalstocktracker.data.local.HoldingDao;
import com.joelwhissel.personalstocktracker.data.local.HoldingEntity;
import com.joelwhissel.personalstocktracker.data.local.PriceHistoryDao;
import com.joelwhissel.personalstocktracker.data.local.PriceHistoryEntity;
import com.joelwhissel.personalstocktracker.data.local.StockDao;
import com.joelwhissel.personalstocktracker.data.local.StockEntity;
import com.joelwhissel.personalstocktracker.data.remote.AlphaVantageApi;
import com.joelwhissel.personalstocktracker.data.remote.ApiClient;
import com.joelwhissel.personalstocktracker.data.remote.ApiException;
import com.joelwhissel.personalstocktracker.data.remote.FinnhubApi;
import com.joelwhissel.personalstocktracker.data.remote.RemoteMapper;
import com.joelwhissel.personalstocktracker.data.remote.dto.DailyDto;
import com.joelwhissel.personalstocktracker.data.remote.dto.QuoteDto;
import com.joelwhissel.personalstocktracker.data.remote.dto.SearchDto;
import com.joelwhissel.personalstocktracker.domain.DailyPrice;
import com.joelwhissel.personalstocktracker.domain.Holding;
import com.joelwhissel.personalstocktracker.domain.StockQuote;
import com.joelwhissel.personalstocktracker.domain.enums.ErrorType;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import retrofit2.Call;
import retrofit2.Response;

/** StockRepository backed by Room, Finnhub (quotes, search) and Alpha Vantage (history). */
public class StockRepositoryImpl implements StockRepository {

    /** Finnhub free tier. */
    static final int FINNHUB_CALLS_PER_MINUTE = 60;

    /** After an HTTP 429 from Finnhub, no Finnhub calls are made for this long. */
    static final long RATE_LIMIT_BACKOFF_MS = 120_000L;

    private static final Pattern TICKER = Pattern.compile("[A-Z0-9.\\-]{1,10}");

    /** Runs a block of DAO calls as one database transaction. */
    public interface TransactionRunner {
        void run(Runnable body);
    }

    private final StockDao stockDao;
    private final HoldingDao holdingDao;
    private final PriceHistoryDao historyDao;
    private final AlertDao alertDao;
    private final TransactionRunner transactions;
    private final FinnhubApi finnhub;
    private final AlphaVantageApi alphaVantage;
    private final AlertRepository alertRepository;
    private final SettingsRepository settings;
    private final ExecutorService executor;
    private final ScheduledExecutorService scheduler;
    private final Executor mainExecutor;
    private final RateLimiter finnhubLimiter;
    private final Clock clock;

    private final MutableLiveData<ErrorType> refreshError = new MutableLiveData<>(null);
    private final Map<String, Object> historyLocks = new ConcurrentHashMap<>();
    private final Object refreshLock = new Object();
    private int visibleScreens;
    private ScheduledFuture<?> refreshTask;
    private volatile long finnhubBlockedUntilMs;

    public StockRepositoryImpl(StockDao stockDao, HoldingDao holdingDao,
                               PriceHistoryDao historyDao, AlertDao alertDao,
                               TransactionRunner transactions,
                               FinnhubApi finnhub, AlphaVantageApi alphaVantage,
                               AlertRepository alertRepository, SettingsRepository settings,
                               ExecutorService executor, ScheduledExecutorService scheduler,
                               Executor mainExecutor, RateLimiter finnhubLimiter, Clock clock) {
        this.stockDao = stockDao;
        this.holdingDao = holdingDao;
        this.historyDao = historyDao;
        this.alertDao = alertDao;
        this.transactions = transactions;
        this.finnhub = finnhub;
        this.alphaVantage = alphaVantage;
        this.alertRepository = alertRepository;
        this.settings = settings;
        this.executor = executor;
        this.scheduler = scheduler;
        this.mainExecutor = mainExecutor;
        this.finnhubLimiter = finnhubLimiter;
        this.clock = clock;
    }

    /** Production wiring: app database, real APIs, 4 worker threads, main-thread callbacks. */
    public static StockRepositoryImpl create(Context context, AlertRepository alertRepository,
                                             SettingsRepository settings) {
        ApiClient api = ApiClient.create();
        AppDatabase db = AppDatabase.getInstance(context);
        return new StockRepositoryImpl(db.stockDao(), db.holdingDao(), db.priceHistoryDao(),
                db.alertDao(), db::runInTransaction,
                api.finnhub(), api.alphaVantage(), alertRepository, settings,
                Executors.newFixedThreadPool(4),
                Executors.newSingleThreadScheduledExecutor(),
                new Handler(Looper.getMainLooper())::post,
                new RateLimiter(FINNHUB_CALLS_PER_MINUTE, 60_000L, RateLimiter.SYSTEM),
                Clock.systemDefaultZone());
    }

    // ---------------------------------------------------------------- observe

    @Override
    public LiveData<List<StockQuote>> observeWatchlist() {
        return map(stockDao.observeWatchlist(), StockRepositoryImpl::toQuotes);
    }

    @Override
    public LiveData<List<Holding>> observeHoldings() {
        LiveData<List<HoldingEntity>> holdings = holdingDao.observeAll();
        LiveData<List<StockEntity>> stocks = stockDao.observeHeld();
        MediatorLiveData<List<Holding>> out = new MediatorLiveData<>();
        Runnable combine = () -> {
            List<HoldingEntity> h = holdings.getValue();
            List<StockEntity> s = stocks.getValue();
            if (h != null && s != null) out.setValue(toHoldings(h, s));
        };
        out.addSource(holdings, v -> combine.run());
        out.addSource(stocks, v -> combine.run());
        return out;
    }

    @Override
    public LiveData<StockQuote> observeQuote(String ticker) {
        return map(stockDao.observeTracked(normalize(ticker)),
                row -> row == null ? null : toQuote(row));
    }

    @Override
    public LiveData<ErrorType> observeRefreshError() {
        return refreshError;
    }

    // ---------------------------------------------------------------- watchlist

    @Override
    public void addToWatchlist(String ticker, Callback<StockQuote> callback) {
        runAndDeliver(() -> addToWatchlistSync(ticker), callback);
    }

    Resource<StockQuote> addToWatchlistSync(String ticker) {
        return track(normalize(ticker), row -> {
            if (row.inWatchlist) return Resource.error(ErrorType.DUPLICATE);
            stockDao.setInWatchlist(row.ticker, true);
            return Resource.success(toQuote(row));
        });
    }

    @Override
    public void removeFromWatchlist(String ticker) {
        String t = normalize(ticker);
        executor.execute(() -> stockDao.setInWatchlist(t, false));
    }

    @Override
    public void undoRemove(String ticker) {
        String t = normalize(ticker);
        executor.execute(() -> stockDao.setInWatchlist(t, true));
    }

    @Override
    public void commitRemove(String ticker) {
        String t = normalize(ticker);
        executor.execute(() -> stockDao.purgeIfOrphan(t));
    }

    @Override
    public void countAlertsDeletedOnRemove(String ticker, Callback<Integer> callback) {
        String t = normalize(ticker);
        runAndDeliver(() -> Resource.success(
                holdingDao.get(t) != null ? 0 : alertDao.countForTicker(t)), callback);
    }

    // ---------------------------------------------------------------- portfolio

    @Override
    public void addHolding(String ticker, double shares, double avgBuyPrice,
                           Callback<Holding> callback) {
        runAndDeliver(() -> addHoldingSync(ticker, shares, avgBuyPrice), callback);
    }

    Resource<Holding> addHoldingSync(String ticker, double shares, double avgBuyPrice) {
        return track(normalize(ticker), row -> {
            if (holdingDao.get(row.ticker) != null) return Resource.error(ErrorType.DUPLICATE);
            HoldingEntity h = new HoldingEntity();
            h.ticker = row.ticker;
            h.shares = shares;
            h.avgBuyPrice = avgBuyPrice;
            h.createdAt = clock.millis();
            holdingDao.insert(h);
            return Resource.success(new Holding(row.ticker, shares, avgBuyPrice, toQuote(row)));
        });
    }

    @Override
    public void updateHolding(String ticker, double shares, double avgBuyPrice) {
        String t = normalize(ticker);
        executor.execute(() -> transactions.run(() -> {
            HoldingEntity h = holdingDao.get(t);
            if (h == null) return;
            h.shares = shares;
            h.avgBuyPrice = avgBuyPrice;
            holdingDao.update(h);
        }));
    }

    @Override
    public void removeHolding(String ticker) {
        String t = normalize(ticker);
        executor.execute(() -> removeHoldingSync(t));
    }

    void removeHoldingSync(String ticker) {
        transactions.run(() -> {
            HoldingEntity h = holdingDao.get(ticker);
            if (h == null) return;
            holdingDao.delete(h);
            stockDao.purgeIfOrphan(ticker);
        });
    }

    // ---------------------------------------------------------------- refresh

    @Override
    public void startAutoRefresh() {
        synchronized (refreshLock) {
            visibleScreens++;
            if (visibleScreens == 1) {
                refreshTask = scheduler.scheduleWithFixedDelay(
                        () -> executor.execute(() -> refreshQuotesSync(getTrackedTickersSync())),
                        0, REFRESH_INTERVAL_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    @Override
    public void stopAutoRefresh() {
        synchronized (refreshLock) {
            if (visibleScreens == 0) return;
            visibleScreens--;
            if (visibleScreens == 0 && refreshTask != null) {
                refreshTask.cancel(false);
                refreshTask = null;
            }
        }
    }

    @Override
    public void refreshNow(Callback<List<StockQuote>> callback) {
        runAndDeliver(() -> refreshQuotesSync(getTrackedTickersSync()), callback);
    }

    /**
     * Stops at the first failure (usually no connection); quotes fetched before it are still
     * saved and checked against alerts.
     */
    @Override
    public Resource<List<StockQuote>> refreshQuotesSync(List<String> tickers) {
        Set<String> tracked = new HashSet<>(getTrackedTickersSync());
        Set<String> wanted = new LinkedHashSet<>();
        for (String raw : tickers) {
            String t = normalize(raw);
            if (tracked.contains(t)) wanted.add(t);
        }

        Map<String, QuoteDto> fetched = new LinkedHashMap<>();
        ErrorType failure = null;
        for (String t : wanted) {
            try {
                QuoteDto q = fetchFinnhub(() -> finnhub.getQuote(t));
                if (!q.isNotFound()) fetched.put(t, q);
            } catch (FetchException e) {
                failure = e.type;
                break;
            }
        }

        List<StockQuote> saved = inTransaction(() -> {
            List<StockQuote> out = new ArrayList<>();
            for (Map.Entry<String, QuoteDto> e : fetched.entrySet()) {
                StockQuote q = RemoteMapper.toStockQuote(e.getKey(), null, e.getValue());
                int rows = stockDao.updateQuote(q.getTicker(), q.getPrice(), q.getChange(),
                        q.getChangePercent(), q.getOpen(), q.getDayHigh(), q.getDayLow(),
                        q.getPreviousClose(), q.getLastUpdated());
                StockEntity row = rows == 0 ? null : stockDao.getStock(q.getTicker());
                if (row != null) out.add(toQuote(row));
            }
            return out;
        });

        refreshError.postValue(failure);
        if (!saved.isEmpty()) {
            Map<String, Double> prices = new LinkedHashMap<>();
            for (StockQuote q : saved) prices.put(q.getTicker(), q.getPrice());
            alertRepository.evaluateAndNotify(prices);
        }
        return failure == null ? Resource.success(saved) : Resource.error(failure);
    }

    /** Deletes rows left untracked by a kill during an Undo window. Call once at app start. */
    public void purgeOrphansAsync() {
        executor.execute(stockDao::purgeOrphans);
    }

    @Override
    public List<String> getTrackedTickersSync() {
        List<String> tickers = new ArrayList<>();
        for (StockEntity row : stockDao.getTracked()) tickers.add(row.ticker);
        return tickers;
    }

    // ---------------------------------------------------------------- history

    @Override
    public void getHistory(String ticker, int days, Callback<List<DailyPrice>> callback) {
        runAndDeliver(() -> getHistorySync(ticker, days), callback);
    }

    /**
     * Fetches at most once per ticker per calendar day and only while the daily call budget
     * lasts; otherwise, or if the fetch fails, serves the cache.
     */
    @Override
    public Resource<List<DailyPrice>> getHistorySync(String ticker, int days) {
        String t = normalize(ticker);
        if (!isTracked(t)) return Resource.error(ErrorType.STOCK_NOT_FOUND);

        Object lock = historyLocks.computeIfAbsent(t, k -> new Object());
        synchronized (lock) {
            String today = LocalDate.now(clock).toString();
            StockEntity row = stockDao.getStock(t);
            if (row != null && !today.equals(row.historyFetchedOn)
                    && settings.tryUseHistoryCall()) {
                fetchHistory(t, today);
            }
        }

        List<DailyPrice> cached = new ArrayList<>();
        for (PriceHistoryEntity h : historyDao.getLatest(t, Math.max(days, 1))) {
            cached.add(new DailyPrice(h.date, h.close, h.high, h.low, h.volume));
        }
        return cached.isEmpty()
                ? Resource.error(ErrorType.NETWORK_ERROR)
                : Resource.success(cached);
    }

    private void fetchHistory(String t, String today) {
        List<PriceHistoryEntity> rows;
        try {
            DailyDto dto = fetch(alphaVantage.getDailySeries(t));
            rows = RemoteMapper.toHistoryEntities(t, dto);
        } catch (FetchException e) {
            return;
        }
        if (rows.isEmpty()) return;
        transactions.run(() -> {
            if (stockDao.getStock(t) == null) return;
            historyDao.insertAll(rows);
            stockDao.setHistoryFetchedOn(t, today);
        });
    }

    // ---------------------------------------------------------------- slow-mover reminders

    @Override
    public long getLastReminderAtSync(String ticker) {
        StockEntity row = stockDao.getStock(normalize(ticker));
        return row == null ? 0 : row.lastReminderAt;
    }

    @Override
    public void setLastReminderAtSync(String ticker, long timeMillis) {
        stockDao.setLastReminderAt(normalize(ticker), timeMillis);
    }

    // ---------------------------------------------------------------- tracking

    /** Attaches a stock row to the watchlist or portfolio; runs inside a transaction. */
    private interface Attach<T> {
        Resource<T> apply(StockEntity row);
    }

    /**
     * Shared add flow. A ticker that already has a row is attached without API calls. A new
     * ticker must be an exact search match with a non-zero quote, and is inserted only if the
     * limit still allows it once the API calls return.
     */
    private <T> Resource<T> track(String t, Attach<T> attach) {
        if (!TICKER.matcher(t).matches()) return Resource.error(ErrorType.STOCK_NOT_FOUND);

        Resource<T> local = inTransaction(() -> attachExisting(t, attach));
        if (local != null) return local;
        if (stockDao.countTracked() >= MAX_TRACKED) return Resource.error(ErrorType.LIMIT_REACHED);

        StockEntity fresh;
        try {
            fresh = fetchNewStock(t);
        } catch (FetchException e) {
            return Resource.error(e.type);
        }

        return inTransaction(() -> {
            Resource<T> existing = attachExisting(t, attach);
            if (existing != null) return existing;
            if (stockDao.countTracked() >= MAX_TRACKED) {
                return Resource.error(ErrorType.LIMIT_REACHED);
            }
            stockDao.insert(fresh);
            return attach.apply(fresh);
        });
    }

    /** Attaches to an existing row, or returns null when there is no row yet. */
    @Nullable
    private <T> Resource<T> attachExisting(String t, Attach<T> attach) {
        StockEntity row = stockDao.getStock(t);
        if (row == null) return null;
        boolean tracked = row.inWatchlist || holdingDao.get(t) != null;
        if (!tracked && stockDao.countTracked() >= MAX_TRACKED) {
            return Resource.error(ErrorType.LIMIT_REACHED);
        }
        return attach.apply(row);
    }

    /** Validates a new ticker against the API; returns an untracked row ready to insert. */
    private StockEntity fetchNewStock(String t) throws FetchException {
        SearchDto search = fetchFinnhub(() -> finnhub.search(t));
        SearchDto.Result match = search.findExactMatch(t);
        if (match == null) throw new FetchException(ErrorType.STOCK_NOT_FOUND);

        QuoteDto quote = fetchFinnhub(() -> finnhub.getQuote(t));
        if (quote.isNotFound() || quote.currentPrice <= 0) {
            throw new FetchException(ErrorType.STOCK_NOT_FOUND);
        }

        StockEntity row = new StockEntity();
        row.ticker = t;
        row.companyName = match.description;
        row.inWatchlist = false;
        RemoteMapper.applyQuote(row, quote);
        return row;
    }

    private boolean isTracked(String t) {
        StockEntity row = stockDao.getStock(t);
        return row != null && (row.inWatchlist || holdingDao.get(t) != null);
    }

    // ---------------------------------------------------------------- network

    private static final class FetchException extends Exception {
        private static final long serialVersionUID = 1L;
        final ErrorType type;
        /** The server answered HTTP 429. */
        final boolean tooManyRequests;

        FetchException(ErrorType type) {
            this(type, false);
        }

        FetchException(ErrorType type, boolean tooManyRequests) {
            super(type.name());
            this.type = type;
            this.tooManyRequests = tooManyRequests;
        }
    }

    /** True while Finnhub calls are paused after an HTTP 429. */
    boolean isFinnhubBackingOff() {
        return clock.millis() < finnhubBlockedUntilMs;
    }

    /**
     * Fails fast during a back-off, before the request is built, so timer ticks, adds and
     * workers make no calls.
     */
    private <T> T fetchFinnhub(Supplier<Call<T>> request) throws FetchException {
        if (isFinnhubBackingOff()) throw new FetchException(ErrorType.NETWORK_ERROR);
        try {
            finnhubLimiter.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FetchException(ErrorType.NETWORK_ERROR);
        }
        try {
            return fetch(request.get());
        } catch (FetchException e) {
            if (e.tooManyRequests) {
                finnhubBlockedUntilMs = clock.millis() + RATE_LIMIT_BACKOFF_MS;
            }
            throw e;
        }
    }

    /** Timeouts, lost connections, HTTP errors and bad bodies all become NETWORK_ERROR. */
    private static <T> T fetch(Call<T> call) throws FetchException {
        try {
            Response<T> response = call.execute();
            T body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new FetchException(ErrorType.NETWORK_ERROR);
            }
            return body;
        } catch (ApiException e) {
            throw new FetchException(ErrorType.NETWORK_ERROR, e.getHttpCode() == 429);
        } catch (IOException | JsonParseException e) {
            throw new FetchException(ErrorType.NETWORK_ERROR);
        }
    }

    // ---------------------------------------------------------------- helpers

    private interface Work<T> {
        Resource<T> run();
    }

    private <T> void runAndDeliver(Work<T> work, @Nullable Callback<T> callback) {
        executor.execute(() -> {
            Resource<T> result;
            try {
                result = work.run();
            } catch (RuntimeException e) {
                result = Resource.error(ErrorType.NETWORK_ERROR);
            }
            if (callback != null) {
                Resource<T> r = result;
                mainExecutor.execute(() -> callback.onResult(r));
            }
        });
    }

    /** {@link TransactionRunner} for a block that returns a value. */
    private <V> V inTransaction(Supplier<V> body) {
        List<V> result = new ArrayList<>(1);
        transactions.run(() -> result.add(body.get()));
        return result.get(0);
    }

    private static <X, Y> LiveData<Y> map(LiveData<X> source, Function<X, Y> fn) {
        MediatorLiveData<Y> out = new MediatorLiveData<>();
        out.addSource(source, x -> out.setValue(fn.apply(x)));
        return out;
    }

    static StockQuote toQuote(StockEntity row) {
        return new StockQuote(row.ticker, row.companyName, row.currentPrice, row.change,
                row.changePercent, row.open, row.dayHigh, row.dayLow, row.previousClose,
                row.lastUpdated);
    }

    private static List<StockQuote> toQuotes(List<StockEntity> rows) {
        if (rows == null) return Collections.emptyList();
        List<StockQuote> out = new ArrayList<>(rows.size());
        for (StockEntity row : rows) out.add(toQuote(row));
        return Collections.unmodifiableList(out);
    }

    private static List<Holding> toHoldings(List<HoldingEntity> holdings, List<StockEntity> rows) {
        Map<String, StockEntity> byTicker = new HashMap<>();
        for (StockEntity row : rows) byTicker.put(row.ticker, row);
        List<Holding> out = new ArrayList<>(holdings.size());
        for (HoldingEntity h : holdings) {
            StockEntity row = byTicker.get(h.ticker);
            out.add(new Holding(h.ticker, h.shares, h.avgBuyPrice,
                    row == null ? null : toQuote(row)));
        }
        return Collections.unmodifiableList(out);
    }

    static String normalize(String ticker) {
        return ticker == null ? "" : ticker.trim().toUpperCase(Locale.US);
    }
}
