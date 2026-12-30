package com.anode.workflow.stream;

import java.util.Objects;

/**
 * Binds a topic name to the Java type of its events, so publish and subscribe sites agree on it.
 *
 * <pre>{@code
 * Topic<Progress> PROGRESS = Topic.of("progress", Progress.class);
 * publisher.publish(PROGRESS, new Progress(40));
 * for (StreamItem item : streams.subscribe(caseId).topics(PROGRESS)) {
 *     Progress p = PROGRESS.decode(item);
 * }
 * }</pre>
 *
 * @param name topic name; topics exist as soon as something is published to them
 * @param type Java type of the events
 */
public record Topic<T>(String name, Class<T> type) {

    public Topic {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
    }

    public static <T> Topic<T> of(String name, Class<T> type) {
        return new Topic<>(name, type);
    }

    /** The payload of {@code item} as a {@code T}. */
    public T decode(StreamItem item) {
        if (!name.equals(item.topic())) {
            throw new IllegalArgumentException(
                    "Item of topic " + item.topic() + " is not on topic " + name);
        }
        return StreamCodec.decode(item.data(), type);
    }
}
