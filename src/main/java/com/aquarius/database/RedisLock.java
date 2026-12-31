package com.aquarius.database;

import org.redisson.api.RLock;

record RedisLock(RedisClient client, RLock lock) implements WriteLock {
    @Override
    public boolean isHeld() {
        return lock.isLocked() && lock.isHeldByCurrentThread();
    }

    @Override
    public boolean tryLock() {
        return lock.tryLock();
    }

    @Override
    public void unlock() {
        client.unlock(lock);
    }
}
