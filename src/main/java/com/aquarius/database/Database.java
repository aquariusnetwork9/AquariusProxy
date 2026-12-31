package com.aquarius.database;

import static com.aquarius.Globals.EVENT_BUS;

public abstract class Database {
    protected final QueryExecutor queryExecutor;
    volatile boolean isRunning = false;

    public Database(final QueryExecutor queryExecutor) {
        this.queryExecutor = queryExecutor;
    }

    public void start() {
        subscribeEvents();
        isRunning = true;
    }

    public void stop() {
        EVENT_BUS.unsubscribe(this);
        isRunning = false;
    }

    public abstract void subscribeEvents();
}
