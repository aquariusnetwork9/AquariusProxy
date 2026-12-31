package com.aquarius.database;

/**
 * Decides which bot writes a table when several bots share one database
 */
interface WriteLock {
    boolean isHeld();

    boolean tryLock();

    void unlock();
}
