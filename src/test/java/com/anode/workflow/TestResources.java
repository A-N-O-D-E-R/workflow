package com.anode.workflow;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Reads test resources. */
public final class TestResources {

    private TestResources() {}

    /** Content of the classpath resource {@code path} relative to {@code clazz}, or null. */
    public static String getResourceAsString(Class<?> clazz, String path) {
        try (InputStream is = clazz.getResourceAsStream(path)) {
            return is == null ? null : new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
