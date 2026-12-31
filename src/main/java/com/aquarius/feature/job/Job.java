package com.aquarius.feature.job;

/** A module that works towards an end and tells {@link Jobs} how it went. */
public interface Job {
    String jobName();

    /** False when the module can be on without working; it then calls {@link Jobs#started} itself. */
    default boolean worksWhileEnabled() {
        return true;
    }
}
