package com.tomato.dispatch;

import com.tomato.common.RedisKeys;
import java.time.Instant;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis-backed FIFO dispatch queue plus delayed retry/timeout ZSETs with zero-idle-polling
 * in-process wakeups so free-tier Redis command quotas (e.g., Upstash) stay near zero when idle.
 */
@Component
public class DispatchQueue {

    private final StringRedisTemplate redisTemplate;
    private final Semaphore workerSignal = new Semaphore(0);

    private final ReentrantLock timerLock = new ReentrantLock();
    private final Condition timerChanged = timerLock.newCondition();
    private final PriorityQueue<Long> wakeEpochsMs = new PriorityQueue<>();

    public DispatchQueue(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void enqueue(UUID orderId) {
        redisTemplate.opsForList().leftPush(RedisKeys.DISPATCH_QUEUE, orderId.toString());
        workerSignal.release();
    }

    public void signalWorker() {
        workerSignal.release();
    }

    public Optional<UUID> popNext() {
        String raw = redisTemplate.opsForList().rightPop(RedisKeys.DISPATCH_QUEUE);
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(raw));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public void awaitWork() throws InterruptedException {
        workerSignal.acquire();
    }

    public void scheduleRetry(UUID orderId, Instant runAt) {
        double score = runAt.toEpochMilli() / 1000.0;
        redisTemplate.opsForZSet().add(RedisKeys.DISPATCH_RETRY, orderId.toString(), score);
        registerWakeAt(runAt.toEpochMilli());
    }

    public void scheduleOfferTimeout(UUID offerId, Instant expiresAt) {
        double score = expiresAt.toEpochMilli() / 1000.0;
        redisTemplate.opsForZSet().add(RedisKeys.DISPATCH_TIMEOUTS, offerId.toString(), score);
        // +250 ms cushion ensures app-server wake runs after Postgres NOW() passes expires_at.
        registerWakeAt(expiresAt.toEpochMilli() + 250L);
    }

    public void registerWakeAt(long epochMs) {
        timerLock.lock();
        try {
            wakeEpochsMs.add(epochMs);
            timerChanged.signalAll();
        } finally {
            timerLock.unlock();
        }
    }

    /**
     * Parks with ZERO Redis calls until the earliest scheduled retry/timeout is due.
     */
    public void awaitNextDueTimer() throws InterruptedException {
        timerLock.lock();
        try {
            while (true) {
                Long next = wakeEpochsMs.peek();
                if (next == null) {
                    timerChanged.await();
                    continue;
                }
                long waitMs = next - System.currentTimeMillis();
                if (waitMs <= 0) {
                    wakeEpochsMs.poll();
                    return;
                }
                timerChanged.await(Math.min(waitMs, 5_000L), TimeUnit.MILLISECONDS);
            }
        } finally {
            timerLock.unlock();
        }
    }

    public Optional<UUID> claimDueTimeout(double nowEpochSec) {
        return claimDueMember(RedisKeys.DISPATCH_TIMEOUTS, nowEpochSec);
    }

    public Optional<UUID> claimDueRetry(double nowEpochSec) {
        return claimDueMember(RedisKeys.DISPATCH_RETRY, nowEpochSec);
    }

    private Optional<UUID> claimDueMember(String zsetKey, double nowEpochSec) {
        Set<String> due = redisTemplate.opsForZSet().rangeByScore(zsetKey, Double.NEGATIVE_INFINITY, nowEpochSec, 0, 1);
        if (due == null || due.isEmpty()) {
            return Optional.empty();
        }
        String member = due.iterator().next();
        Long removed = redisTemplate.opsForZSet().remove(zsetKey, member);
        if (removed == null || removed == 0L) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(member));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
