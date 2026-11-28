package com.joelwhissel.personalstocktracker.data.repository;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import androidx.lifecycle.LifecycleOwner;

import org.junit.Test;
import org.mockito.InOrder;

public class ForegroundRefreshObserverTest {

    private final StockRepository repository = mock(StockRepository.class);
    private final ForegroundRefreshObserver observer = new ForegroundRefreshObserver(repository);
    private final LifecycleOwner app = () -> null;

    @Test
    public void foreground_startsRefresh_background_stopsIt() {
        observer.onStart(app);
        observer.onStop(app);
        observer.onStart(app);

        InOrder order = inOrder(repository);
        order.verify(repository).startAutoRefresh();
        order.verify(repository).stopAutoRefresh();
        order.verify(repository).startAutoRefresh();
        order.verifyNoMoreInteractions();
    }

    @Test
    public void otherLifecycleEvents_doNothing() {
        observer.onCreate(app);
        observer.onResume(app);
        observer.onPause(app);
        observer.onDestroy(app);

        verifyNoInteractions(repository);
    }
}
