package com.aquarius.database;

/**
 * A row in write_locks that expires unless its holder renews it. {@link #isHeld()} renews.
 */
record PostgresLock(QueryExecutor queryExecutor, String key, String holder) implements WriteLock {
    // renewed every 10s, except in the 20s after taking the lock
    static final int LEASE_SECONDS = 45;

    @Override
    public boolean isHeld() {
        return update("UPDATE write_locks SET until = now() + make_interval(secs => :lease) WHERE key = :key AND holder = :holder AND until > now()", true);
    }

    @Override
    public boolean tryLock() {
        return update("INSERT INTO write_locks (key, holder, until) VALUES (:key, :holder, now() + make_interval(secs => :lease)) "
            + "ON CONFLICT (key) DO UPDATE SET holder = excluded.holder, until = excluded.until "
            + "WHERE write_locks.until <= now() OR write_locks.holder = excluded.holder", true);
    }

    @Override
    public void unlock() {
        update("UPDATE write_locks SET until = now() WHERE key = :key AND holder = :holder", false);
    }

    private boolean update(final String sql, final boolean lease) {
        try (var handle = queryExecutor.jdbi().open()) {
            var update = handle.createUpdate(sql).bind("key", key).bind("holder", holder);
            if (lease) update.bind("lease", LEASE_SECONDS);
            return update.execute() > 0;
        }
    }
}
