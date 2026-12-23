package com.tomato.dispatch;

import com.tomato.config.AppProperties;
import com.tomato.dispatch.DispatchRepository.ActiveRiderOrder;
import com.tomato.dispatch.DispatchRepository.PendingOfferSchedule;
import com.tomato.riders.RiderGeoStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Runs the async dispatch queue consumer, due-timer expiry loop, and Postgres-only reconciler.
 * Zero Redis commands are issued while the queue and timers are idle.
 */
@Component
public class DispatchWorker implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);
    private static final int BATCH_LIMIT = 100;
    private static final int HYDRATION_LIMIT = 1000;

    private final DispatchQueue dispatchQueue;
    private final DispatchService dispatchService;
    private final DispatchRepository dispatchRepository;
    private final RiderGeoStore riderGeoStore;
    private final AppProperties properties;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private ExecutorService workers;
    private ScheduledExecutorService reconciler;

    public DispatchWorker(
            DispatchQueue dispatchQueue,
            DispatchService dispatchService,
            DispatchRepository dispatchRepository,
            RiderGeoStore riderGeoStore,
            AppProperties properties
    ) {
        this.dispatchQueue = dispatchQueue;
        this.dispatchService = dispatchService;
        this.dispatchRepository = dispatchRepository;
        this.riderGeoStore = riderGeoStore;
        this.properties = properties;
    }

    @Override
    public void start() {
        if (!properties.dispatch().enabled() || !running.compareAndSet(false, true)) {
            return;
        }
        hydrateOnStartup();

        workers = Executors.newVirtualThreadPerTaskExecutor();
        workers.submit(this::runQueueConsumer);
        workers.submit(this::runTimerLoop);

        reconciler = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("dispatch-reconciler").factory());
        long intervalMs = Math.max(5_000L, properties.dispatch().reconcilerIntervalMs());
        reconciler.scheduleWithFixedDelay(this::reconcileFromPostgres, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        log.info("DispatchWorker started (reconciler interval {} ms)", intervalMs);
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (reconciler != null) {
            reconciler.shutdownNow();
        }
        if (workers != null) {
            workers.shutdownNow();
        }
        log.info("DispatchWorker stopped");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    private void runQueueConsumer() {
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                Optional<UUID> orderIdOpt = dispatchQueue.popNext();
                if (orderIdOpt.isPresent()) {
                    dispatchService.dispatchOrder(orderIdOpt.get());
                } else {
                    dispatchQueue.awaitWork();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException ex) {
                log.error("Dispatch queue consumer error: {}", ex.getMessage(), ex);
                sleepQuietly(500L);
            }
        }
    }

    private void runTimerLoop() {
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                dispatchQueue.awaitNextDueTimer();
                double nowEpochSec = Instant.now().toEpochMilli() / 1000.0;

                for (int i = 0; i < BATCH_LIMIT; i++) {
                    Optional<UUID> offerId = dispatchQueue.claimDueTimeout(nowEpochSec);
                    if (offerId.isEmpty()) {
                        break;
                    }
                    dispatchService.expireOffer(offerId.get());
                }
                for (int i = 0; i < BATCH_LIMIT; i++) {
                    Optional<UUID> retryOrderId = dispatchQueue.claimDueRetry(nowEpochSec);
                    if (retryOrderId.isEmpty()) {
                        break;
                    }
                    dispatchQueue.enqueue(retryOrderId.get());
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException ex) {
                log.error("Dispatch timer loop error: {}", ex.getMessage(), ex);
                sleepQuietly(500L);
            }
        }
    }

    private void hydrateOnStartup() {
        try {
            List<ActiveRiderOrder> active = dispatchRepository.findActiveAssignedOrders();
            for (ActiveRiderOrder row : active) {
                riderGeoStore.addActiveOrder(row.riderId(), row.orderId());
            }
            List<PendingOfferSchedule> pending = dispatchRepository.findUpcomingPendingOffers(HYDRATION_LIMIT);
            for (PendingOfferSchedule offer : pending) {
                dispatchQueue.scheduleOfferTimeout(offer.offerId(), offer.expiresAt());
            }
            reconcileFromPostgres();
            log.info("Startup hydration done ({} active rider orders, {} pending offers)",
                    active.size(), pending.size());
        } catch (RuntimeException ex) {
            log.warn("Startup hydration failed (will retry via reconciler): {}", ex.getMessage());
        }
    }

    /**
     * Postgres-only check so idle periods make ZERO Redis calls.
     * Re-enqueues any orphaned READY orders or expires overdue PENDING offers missed by crashes/restarts.
     */
    void reconcileFromPostgres() {
        try {
            for (UUID offerId : dispatchRepository.findDueExpiredOfferIds(BATCH_LIMIT)) {
                dispatchService.expireOffer(offerId);
            }
            for (UUID orderId : dispatchRepository.findOrphanedReadyOrderIds(BATCH_LIMIT)) {
                dispatchQueue.enqueue(orderId);
            }
        } catch (RuntimeException ex) {
            log.warn("Dispatch reconciler tick failed: {}", ex.getMessage());
        }
    }

    private void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
