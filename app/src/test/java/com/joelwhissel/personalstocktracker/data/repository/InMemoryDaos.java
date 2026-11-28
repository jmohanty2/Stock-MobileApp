package com.joelwhissel.personalstocktracker.data.repository;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.joelwhissel.personalstocktracker.data.local.HoldingDao;
import com.joelwhissel.personalstocktracker.data.local.HoldingEntity;
import com.joelwhissel.personalstocktracker.data.local.PriceHistoryDao;
import com.joelwhissel.personalstocktracker.data.local.PriceHistoryEntity;
import com.joelwhissel.personalstocktracker.data.local.StockDao;
import com.joelwhissel.personalstocktracker.data.local.StockEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Map-backed stock, holding and history DAOs with the same rules as the SQL: tracked means in
 * the watchlist or held, and deleting a stock row deletes its holding and history. Reads
 * return copies, like Room. LiveData methods return a snapshot.
 */
final class InMemoryDaos {

    final Map<String, StockEntity> stocks = new TreeMap<>();
    final Map<String, HoldingEntity> holdings = new TreeMap<>();
    /** ticker -> date -> row */
    final Map<String, TreeMap<String, PriceHistoryEntity>> history = new TreeMap<>();
    private long nextHoldingId = 1;

    final StockDao stockDao = new StockDao() {
        @Override
        public long insert(StockEntity stock) {
            if (stocks.containsKey(stock.ticker)) throw new IllegalStateException("exists");
            stocks.put(stock.ticker, copy(stock));
            return 1;
        }

        @Override
        public void update(StockEntity stock) {
            if (stocks.containsKey(stock.ticker)) stocks.put(stock.ticker, copy(stock));
        }

        @Override
        public void delete(StockEntity stock) {
            deleteStock(stock.ticker);
        }

        @Override
        public StockEntity getStock(String ticker) {
            StockEntity row = stocks.get(ticker);
            return row == null ? null : copy(row);
        }

        @Override
        public void setInWatchlist(String ticker, boolean status) {
            StockEntity row = stocks.get(ticker);
            if (row != null) row.inWatchlist = status;
        }

        @Override
        public LiveData<List<StockEntity>> observeWatchlist() {
            List<StockEntity> out = new ArrayList<>();
            for (StockEntity row : stocks.values()) if (row.inWatchlist) out.add(copy(row));
            return new MutableLiveData<>(out);
        }

        @Override
        public LiveData<List<StockEntity>> observeHeld() {
            List<StockEntity> out = new ArrayList<>();
            for (StockEntity row : stocks.values()) {
                if (holdings.containsKey(row.ticker)) out.add(copy(row));
            }
            return new MutableLiveData<>(out);
        }

        @Override
        public LiveData<StockEntity> observeTracked(String ticker) {
            return new MutableLiveData<>(isTracked(ticker) ? copy(stocks.get(ticker)) : null);
        }

        @Override
        public int updateQuote(String ticker, double price, double change, double changePercent,
                               double open, double dayHigh, double dayLow, double previousClose,
                               long lastUpdated) {
            StockEntity row = stocks.get(ticker);
            if (row == null) return 0;
            row.currentPrice = price;
            row.change = change;
            row.changePercent = changePercent;
            row.open = open;
            row.dayHigh = dayHigh;
            row.dayLow = dayLow;
            row.previousClose = previousClose;
            row.lastUpdated = lastUpdated;
            return 1;
        }

        @Override
        public void setHistoryFetchedOn(String ticker, String date) {
            StockEntity row = stocks.get(ticker);
            if (row != null) row.historyFetchedOn = date;
        }

        @Override
        public void setLastReminderAt(String ticker, long timeMillis) {
            StockEntity row = stocks.get(ticker);
            if (row != null) row.lastReminderAt = timeMillis;
        }

        @Override
        public List<StockEntity> getTracked() {
            List<StockEntity> out = new ArrayList<>();
            for (StockEntity row : stocks.values()) {
                if (isTracked(row.ticker)) out.add(copy(row));
            }
            return out;
        }

        @Override
        public int countTracked() {
            return getTracked().size();
        }

        @Override
        public int purgeOrphans() {
            int n = 0;
            for (String t : new ArrayList<>(stocks.keySet())) n += purgeIfOrphan(t);
            return n;
        }

        @Override
        public int purgeIfOrphan(String ticker) {
            if (!stocks.containsKey(ticker) || isTracked(ticker)) return 0;
            deleteStock(ticker);
            return 1;
        }
    };

    final HoldingDao holdingDao = new HoldingDao() {
        @Override
        public long insert(HoldingEntity holding) {
            if (!stocks.containsKey(holding.ticker)) throw new IllegalStateException("no stock row");
            if (holdings.containsKey(holding.ticker)) throw new IllegalStateException("unique");
            HoldingEntity h = copy(holding);
            h.id = nextHoldingId++;
            holdings.put(h.ticker, h);
            return h.id;
        }

        @Override
        public void update(HoldingEntity holding) {
            if (holdings.containsKey(holding.ticker)) holdings.put(holding.ticker, copy(holding));
        }

        @Override
        public void delete(HoldingEntity holding) {
            holdings.remove(holding.ticker);
        }

        @Override
        public LiveData<List<HoldingEntity>> observeForTicker(String ticker) {
            List<HoldingEntity> out = new ArrayList<>();
            HoldingEntity h = get(ticker);
            if (h != null) out.add(h);
            return new MutableLiveData<>(out);
        }

        @Override
        public LiveData<List<HoldingEntity>> observeAll() {
            List<HoldingEntity> out = new ArrayList<>();
            for (HoldingEntity h : holdings.values()) out.add(copy(h));
            return new MutableLiveData<>(out);
        }

        @Override
        public HoldingEntity get(String ticker) {
            HoldingEntity h = holdings.get(ticker);
            return h == null ? null : copy(h);
        }
    };

    final PriceHistoryDao historyDao = new PriceHistoryDao() {
        @Override
        public void insertAll(List<PriceHistoryEntity> rows) {
            for (PriceHistoryEntity r : rows) {
                if (!stocks.containsKey(r.ticker)) throw new IllegalStateException("no stock row");
                history.computeIfAbsent(r.ticker, k -> new TreeMap<>()).put(r.date, copy(r));
            }
        }

        @Override
        public void update(PriceHistoryEntity priceHistory) {
            insertAll(List.of(priceHistory));
        }

        @Override
        public List<PriceHistoryEntity> getHistoryForTicker(String ticker, String fromDate) {
            List<PriceHistoryEntity> out = new ArrayList<>();
            TreeMap<String, PriceHistoryEntity> rows = history.get(ticker);
            if (rows != null) {
                for (PriceHistoryEntity r : rows.tailMap(fromDate, true).values()) out.add(copy(r));
            }
            return out;
        }

        @Override
        public List<PriceHistoryEntity> getLatest(String ticker, int days) {
            List<PriceHistoryEntity> all = getHistoryForTicker(ticker, "");
            return new ArrayList<>(all.subList(Math.max(0, all.size() - days), all.size()));
        }

        @Override
        public String latestDate(String ticker) {
            TreeMap<String, PriceHistoryEntity> rows = history.get(ticker);
            return rows == null || rows.isEmpty() ? null : rows.lastKey();
        }
    };

    // ---------------------------------------------------------------- seeding

    StockEntity putStock(String ticker, boolean inWatchlist, double price) {
        StockEntity row = new StockEntity();
        row.ticker = ticker;
        row.companyName = ticker + " Inc";
        row.inWatchlist = inWatchlist;
        row.currentPrice = price;
        row.previousClose = price;
        stocks.put(ticker, row);
        return row;
    }

    void putHolding(String ticker, double shares, double avgBuyPrice) {
        HoldingEntity h = new HoldingEntity();
        h.ticker = ticker;
        h.shares = shares;
        h.avgBuyPrice = avgBuyPrice;
        holdingDao.insert(h);
    }

    void putHistory(String ticker, String date, double close) {
        PriceHistoryEntity r = new PriceHistoryEntity();
        r.ticker = ticker;
        r.date = date;
        r.close = close;
        r.high = close;
        r.low = close;
        historyDao.insertAll(List.of(r));
    }

    // ---------------------------------------------------------------- helpers

    private boolean isTracked(String ticker) {
        StockEntity row = stocks.get(ticker);
        return row != null && (row.inWatchlist || holdings.containsKey(ticker));
    }

    /** Cascade, as the foreign keys do. */
    private void deleteStock(String ticker) {
        stocks.remove(ticker);
        holdings.remove(ticker);
        history.remove(ticker);
    }

    private static StockEntity copy(StockEntity s) {
        StockEntity c = new StockEntity();
        c.ticker = s.ticker;
        c.companyName = s.companyName;
        c.currentPrice = s.currentPrice;
        c.change = s.change;
        c.changePercent = s.changePercent;
        c.previousClose = s.previousClose;
        c.open = s.open;
        c.dayHigh = s.dayHigh;
        c.dayLow = s.dayLow;
        c.inWatchlist = s.inWatchlist;
        c.lastUpdated = s.lastUpdated;
        c.lastReminderAt = s.lastReminderAt;
        c.historyFetchedOn = s.historyFetchedOn;
        return c;
    }

    private static HoldingEntity copy(HoldingEntity h) {
        HoldingEntity c = new HoldingEntity();
        c.id = h.id;
        c.ticker = h.ticker;
        c.shares = h.shares;
        c.avgBuyPrice = h.avgBuyPrice;
        c.createdAt = h.createdAt;
        return c;
    }

    private static PriceHistoryEntity copy(PriceHistoryEntity r) {
        PriceHistoryEntity c = new PriceHistoryEntity();
        c.ticker = r.ticker;
        c.date = r.date;
        c.close = r.close;
        c.high = r.high;
        c.low = r.low;
        c.volume = r.volume;
        return c;
    }
}
