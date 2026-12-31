package com.aquarius.database;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.aquarius.Proxy;
import com.aquarius.event.db.RedisRestartEvent;
import com.aquarius.util.Wait;
import org.jdbi.v3.core.HandleConsumer;
import org.jspecify.annotations.Nullable;
import org.redisson.RedissonShutdownException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.github.rfresh2.EventConsumer.of;
import static com.aquarius.Globals.*;
import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Base class for databases that require a lock to be acquired before writing
 */
public abstract class LockingDatabase extends Database {
    private static final int defaultMaxQueueLen = 100;
    protected final Queue<InsertInstance> insertQueue = new ConcurrentLinkedQueue<>();
    protected final AtomicBoolean lockAcquired = new AtomicBoolean(false);
    // null when the locks are in postgres
    protected final @Nullable RedisClient redisClient;
    private final String lockHolder = UUID.randomUUID().toString();
    private WriteLock lock;
    protected ScheduledExecutorService lockExecutorService;
    private ScheduledFuture<?> lockFuture;
    private ScheduledFuture<?> queryExecutorFuture;
    private final AtomicBoolean redisRestarted = new AtomicBoolean(false);
    private final Object eventListener = new Object();

    public LockingDatabase(final QueryExecutor queryExecutor, final @Nullable RedisClient redisClient) {
        super(queryExecutor);
        this.redisClient = redisClient;
    }

    public abstract String getLockKey();

    /**
     * Query the database, get latest entry
     * Then drop all records later than that in our queue
     */
    public abstract Instant getLastEntryTime();

    public int getMaxQueueLength() {
        return lockAcquired.get() ? 500 : defaultMaxQueueLen;
    }

    /**
     * Sync the current insert queue with what is in the remote database
     * intended as a deduping mechanism
     */
    public void syncQueue() {
        try {
            final long lastRecordSeenTimeEpochMs = getLastEntryTime().toEpochMilli();
            synchronized (this.insertQueue) {
                while (nonNull(this.insertQueue.peek()) && this.insertQueue.peek().instant().toEpochMilli()
                        <= lastRecordSeenTimeEpochMs + 5000 // buffer for latency or time shift
                ) {
                    this.insertQueue.poll();
                }
            }
        } catch (final Exception e) {
            DATABASE_LOG.warn("Error syncing {} database queue", getLockKey(), e);
        }
    }

    @Override
    public void start() {
        if (this.isRunning) return;
        super.start();
        EVENT_BUS.subscribe(eventListener, of(RedisRestartEvent.class, e -> redisRestarted.set(true)));
        this.lockAcquired.set(false);
        this.lock = null;
        synchronized (this) {
            if (isNull(lockExecutorService)) {
                lockExecutorService = Executors.newSingleThreadScheduledExecutor(
                    new ThreadFactoryBuilder()
                        .setUncaughtExceptionHandler((t, e) -> DATABASE_LOG.error("Uncaught exception in {} lock thread", getLockKey(), e))
                        .setNameFormat(getLockKey() + "-lock")
                        .setDaemon(true)
                        .build());
            }
        }
        lockFuture = lockExecutorService.scheduleAtFixedRate(this::tryLockProcess, ThreadLocalRandom.current().nextLong(1,10), 10L, TimeUnit.SECONDS);
    }

    @Override
    public void stop() {
        super.stop();
        synchronized (this) {
            EVENT_BUS.unsubscribe(eventListener);
            if (nonNull(lockFuture)) lockFuture.cancel(true); // it may be in one of its long waits
            if (nonNull(lockExecutorService)) {
                try {
                    lockExecutorService.submit(() -> {
                        if (hasLock() || lockAcquired.get()) {
                            releaseLock();
                            onLockReleased();
                        }
                    }, true).get(5, TimeUnit.SECONDS);
                } catch (final Exception e) {
                    DATABASE_LOG.warn("Failed releasing lock", e);
                }
                lockExecutorService.shutdownNow();
                lockExecutorService = null;
            }
            lockAcquired.set(false);
        }
    }

    public void onLockAcquired() {
        DATABASE_LOG.info("{} Database Lock Acquired", getLockKey());
        writeLockAcquiredMetadata();
        Wait.wait(20); // buffer for any lock releasers to finish up remaining writes
        syncQueue();
        if (isNull(queryExecutorFuture) || queryExecutorFuture.isDone()) {
            queryExecutorFuture = EXECUTOR.scheduleWithFixedDelay(this::processQueue, 0L, 50, TimeUnit.MILLISECONDS);
        }
    }

    public void onLockReleased() {
        DATABASE_LOG.info("{} Database Lock Released", getLockKey());
        if (nonNull(queryExecutorFuture)) {
            queryExecutorFuture.cancel(true);
            Wait.waitUntil(() -> queryExecutorFuture.isDone(), 5);
        }
        writeLockReleasedMetadata();
    }

    private void writeLockAcquiredMetadata() {
        if (nonNull(redisClient)) try {
            this.redisClient.getRedissonClient()
                .getBucket(getLockKey() + "_lock_info")
                .set(
                    "Player=" + CONFIG.authentication.username + ", " +
                    "IP=" + CONFIG.server.proxyIP + ", " +
                    "Time=" + Instant.now().toString() + ", " +
                    "Version=" + VERSION
                );
        } catch (final Exception e) {
            DATABASE_LOG.warn("Error writing lock info to redis for database: {}", getLockKey(), e);
        }
        try (var handle = this.queryExecutor.jdbi().open()) {
            handle.createUpdate("INSERT INTO database_writers (time, key, writing, player_name, version) VALUES (:time, :key, :writing, :player_name, :version);")
                .bind("time", Instant.now().atOffset(ZoneOffset.UTC))
                .bind("key", getLockKey())
                .bind("writing", true)
                .bind("player_name", CONFIG.authentication.username)
                .bind("version", VERSION)
                .execute();
        } catch (final Exception e) {
            DATABASE_LOG.warn("Error writing lock info to db for database: {}", getLockKey(), e);
        }
    }

    private void writeLockReleasedMetadata() {
        try (var handle = this.queryExecutor.jdbi().open()) {
            handle.createUpdate("INSERT INTO database_writers (time, key, writing, player_name, version) VALUES (:time, :key, :writing, :player_name, :version);")
                .bind("time", Instant.now().atOffset(ZoneOffset.UTC))
                .bind("key", getLockKey())
                .bind("writing", false)
                .bind("player_name", CONFIG.authentication.username)
                .bind("version", VERSION)
                .execute();
        } catch (final Exception e) {
            DATABASE_LOG.warn("Error writing lock info to db for database: {}", getLockKey(), e);
        }
    }

    /**
     * These lock methods must be executed within the lock thread
     **/

    public boolean hasLock() {
        try {
            return lock.isHeld();
        } catch (final Exception e) {
            return false;
        }
    }

    public boolean tryLock() {
        return lock.tryLock();
    }

    public void releaseLock() {
        try {
            lock.unlock();
        } catch (final Exception e) {
            DATABASE_LOG.warn("Error unlocking {} database", getLockKey(), e);
        }
        lockAcquired.set(false);
    }

    public void tryLockProcess() {
        try {
            if (nonNull(redisClient) && redisClient.isShutDown()) {
                redisClient.restart();
            }
            if (redisRestarted.getAndSet(false)) {
                releaseLock();
                onLockReleased();
                lock = null;
            }
            if (lock == null) {
                try {
                    lock = nonNull(redisClient)
                        ? new RedisLock(redisClient, redisClient.getLock(getLockKey()))
                        : new PostgresLock(queryExecutor, getLockKey(), lockHolder);
                } catch (final Exception e) {
                    DATABASE_LOG.error("Failed starting {} database. Unable to initialize lock", getLockKey(), e);
                    stop();
                    return;
                }
            }
            if (!Proxy.getInstance().isOnlineOn2b2tForAtLeastDuration(Duration.ofSeconds(30))) {
                if (hasLock() || lockAcquired.get()) {
                    // 5 second grace period to finish up remaining inserts
                    if (insertQueue.isEmpty()
                        || Proxy.getInstance().getDisconnectTime().isBefore(Instant.now().minusSeconds(5))) {
                        releaseLock();
                        onLockReleased();
                    }
                }
                return;
            }
            if (!hasLock()) {
                if (tryLock()) {
                    onLockAcquired();
                    lockAcquired.set(true);
                } else {
                    if (lockAcquired.compareAndSet(true, false)) {
                        onLockReleased();
                    }
                }
            } else {
                if (lockAcquired.compareAndSet(false, true)) {
                    onLockAcquired();
                }
            }
        } catch (final Throwable e) {
            if (!isRunning) return;
            DATABASE_LOG.warn("Try lock process exception", e);
            try {
                if (hasLock() || lockAcquired.get()) {
                    releaseLock();
                    onLockReleased();
                }
            } catch (final Exception e2) {
                DATABASE_LOG.error("Error releasing lock in try lock process exception", e2);
            }
            if (nonNull(redisClient) && e instanceof RedissonShutdownException) {
                redisClient.restart();
            }
            Wait.wait(30);
            Wait.waitRandomMs(5000);
        }
    }

    public void insert(final Instant instant, final HandleConsumer<?> query) {
        insert(instant, null, query);
    }

    protected void insert(final Instant instant, final Runnable liveRunnable, final HandleConsumer<?> query) {
        if (insertQueue.size() > getMaxQueueLength()) {
            if (lockAcquired.get()) {
                DATABASE_LOG.warn("Insert queue size: {} > {} : Flushing {} entries in DB: {}", insertQueue.size(), getMaxQueueLength(), insertQueue.size() - getMaxQueueLength(), getLockKey());
            }
            synchronized (insertQueue) {
                while (insertQueue.size() > getMaxQueueLength() / 2) {
                    insertQueue.poll();
                }
            }
        }
        insertQueue.offer(new InsertInstance(instant, liveRunnable, query));
    }

    protected void processQueue() {
        if (lockAcquired.get() && nonNull(lockExecutorService) && !lockExecutorService.isShutdown()) {
            try {
                final LockingDatabase.InsertInstance insertInstance = insertQueue.poll();
                if (insertInstance != null) {
                    queryExecutor.execute(insertInstance::query);
                    if (nonNull(insertInstance.redisQuery())) {
                        EXECUTOR.execute(() -> insertInstance.redisQuery().run());
                    }
                }
            } catch (final Exception e) {
                DATABASE_LOG.error("{} Database queue process exception", getLockKey(), e);
            }
        }
        Wait.waitRandomMs(50); // adds some jitter
    }


    public record InsertInstance(Instant instant, @Nullable Runnable redisQuery, HandleConsumer<?> query) { }
}
