package com.anode.workflow;

import com.anode.workflow.storage.WorkflowJson;
import com.anode.workflow.storage.WorkflowStore;
import java.io.IOException;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Test store keeping one {@link WorkflowJson} document per key in a directory. */
public class FileDao implements WorkflowStore {

    private final String filePath;
    private final Map<String, Long> counters = new HashMap<>();

    public FileDao(String filePath) {
        this.filePath = filePath;
    }

    @Override
    public synchronized long incrCounter(String key) {
        return counters.merge(key, 1L, Long::sum) - 1;
    }

    @Override
    public void saveOrUpdate(Serializable id, Object object) {
        try {
            Path file = file(id);
            Files.createDirectories(file.getParent());
            Files.writeString(file, WorkflowJson.write(object));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public <T> T get(Class<T> type, Serializable id) {
        try {
            return WorkflowJson.read(Files.readString(file(id)), type);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Path file(Serializable id) {
        return Path.of(filePath + id + ".json");
    }
}
