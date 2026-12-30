package com.anode.workflow.storage;

import java.io.Serializable;

/**
 * Storage the engine persists its state through.
 *
 * <p>The engine stores these values under string keys: the {@code WorkflowDefinition} of a case,
 * its {@code WorkflowInfo} (execution state), its SLA as a {@code List<Milestone>}, audit-log
 * entries as JSON strings and, when streams are used, a {@code StreamState} per case. A store keeping text rather than live objects can use {@link
 * WorkflowJson} to convert them.
 */
public interface WorkflowStore {

    /**
     * Returns the value stored under {@code key}, or {@code null} if there is none. {@code type} is
     * the type the engine expects; {@code Object.class} asks for whatever was stored.
     */
    <T> T get(Class<T> type, Serializable key);

    /** Stores {@code value} under {@code key}, replacing any previous value. */
    void saveOrUpdate(Serializable key, Object value);

    /**
     * Increments the counter named {@code key} and returns its new value. Used to order audit-log
     * entries of a case.
     */
    long incrCounter(String key);
}
