package com.joelwhissel.personalstocktracker.data.local;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Update;

import java.util.List;

@Dao
public interface StockDao {
    @Insert
    long insert(StockEntity stock);
    @Update
    void update(StockEntity stock);
    @Delete
    void delete(StockEntity stock);
    @Query("SELECT * FROM stocks WHERE ticker = :ticker")
    StockEntity getStock(String ticker);
    @Query("UPDATE stocks SET inWatchlist = :status WHERE ticker = :ticker")
    void setInWatchlist(String ticker, boolean status);
    @Query("SELECT * FROM stocks WHERE inWatchlist = 1 ORDER BY ticker")
    LiveData<List<StockEntity>> observeWatchlist();

    /** Rows that have a holding. */
    @Query("SELECT * FROM stocks WHERE ticker IN (SELECT ticker FROM holdings) ORDER BY ticker")
    LiveData<List<StockEntity>> observeHeld();

    /** The row for a ticker while it is tracked; null otherwise. */
    @Query("SELECT * FROM stocks WHERE ticker = :ticker "
            + "AND (inWatchlist = 1 OR ticker IN (SELECT ticker FROM holdings))")
    LiveData<StockEntity> observeTracked(String ticker);

    /** Writes only the quote columns, so a concurrent watchlist change is not overwritten. */
    @Query("UPDATE stocks SET currentPrice = :price, change = :change, "
            + "changePercent = :changePercent, open = :open, dayHigh = :dayHigh, "
            + "dayLow = :dayLow, previousClose = :previousClose, lastUpdated = :lastUpdated "
            + "WHERE ticker = :ticker")
    int updateQuote(String ticker, double price, double change, double changePercent,
                    double open, double dayHigh, double dayLow, double previousClose,
                    long lastUpdated);

    @Query("UPDATE stocks SET historyFetchedOn = :date WHERE ticker = :ticker")
    void setHistoryFetchedOn(String ticker, String date);

    @Query("UPDATE stocks SET lastReminderAt = :timeMillis WHERE ticker = :ticker")
    void setLastReminderAt(String ticker, long timeMillis);

    /** Tracked rows (watchlist or portfolio). */
    @Query("SELECT * FROM stocks WHERE inWatchlist = 1 "
            + "OR ticker IN (SELECT ticker FROM holdings) ORDER BY ticker")
    List<StockEntity> getTracked();

    /** Number of tracked rows. */
    @Query("SELECT COUNT(*) FROM stocks WHERE inWatchlist = 1 "
            + "OR ticker IN (SELECT ticker FROM holdings)")
    int countTracked();

    /** Deletes every orphan row (with its alerts and history); run at app start. Returns rows deleted. */
    @Query("DELETE FROM stocks WHERE inWatchlist = 0 "
            + "AND ticker NOT IN (SELECT ticker FROM holdings)")
    int purgeOrphans();

    /** Deletes one row if it is an orphan; run when its Undo window closes. */
    @Query("DELETE FROM stocks WHERE ticker = :ticker AND inWatchlist = 0 "
            + "AND ticker NOT IN (SELECT ticker FROM holdings)")
    int purgeIfOrphan(String ticker);
}
