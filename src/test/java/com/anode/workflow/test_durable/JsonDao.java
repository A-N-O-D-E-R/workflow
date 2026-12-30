package com.anode.workflow.test_durable;

import com.anode.workflow.storage.WorkflowJson;
import com.anode.workflow.storage.WorkflowStore;
import java.io.Serializable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Durable-like DAO for tests: every object is stored as JSON text only, so reading a key back always
 * goes through deserialization, exactly like a database-backed store after a restart.
 */
public class JsonDao implements WorkflowStore {

    private final Map<Serializable, String> rows;
    private final Map<String, Long> counters = new ConcurrentHashMap<>();

    public JsonDao(Map<Serializable, String> rows) {
        this.rows = rows;
    }

    @Override
    public void saveOrUpdate(Serializable id, Object object) {
        rows.put(id, WorkflowJson.write(object));
    }

    @Override
    public <T> T get(Class<T> type, Serializable id) {
        String json = rows.get(id);
        return json == null ? null : WorkflowJson.read(json, type);
    }

    @Override
    public long incrCounter(String key) {
        return counters.merge(key, 1L, Long::sum);
    }
}
