package com.joelwhissel.personalstocktracker.data.repository;

import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

/**
 * Refreshes quotes while any part of the app is visible. Register it on
 * {@code ProcessLifecycleOwner}, which starts when the first screen opens and stops shortly
 * after the last one closes, so moving between screens does not restart the timer.
 */
public class ForegroundRefreshObserver implements DefaultLifecycleObserver {

    private final StockRepository repository;

    public ForegroundRefreshObserver(StockRepository repository) {
        this.repository = repository;
    }

    @Override
    public void onStart(@NonNull LifecycleOwner owner) {
        repository.startAutoRefresh();
    }

    @Override
    public void onStop(@NonNull LifecycleOwner owner) {
        repository.stopAutoRefresh();
    }
}
