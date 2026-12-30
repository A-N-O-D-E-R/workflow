package com.anode.workflow.stream;

import java.time.Duration;

/**
 * Settings of a {@link WorkflowStreams} hub.
 *
 * @param publisherTtl how long per-publisher deduplication state is kept after the publisher's
 *     last batch (default 15 minutes); must exceed {@link PublisherOptions#maxRetryDuration()}
 * @param maxPollBytes approximate cap on the size of one poll response (default 1 MB); a single
 *     larger item is still returned on its own
 * @param storeRecheckInterval while a poll waits, how often it re-reads the store to see events
 *     appended by other JVMs sharing it (default 1 second); events appended in this JVM wake
 *     waiting polls immediately
 * @param lifecycleEvents whether a {@code RuntimeService} using this hub publishes case and step
 *     events to {@link WorkflowStreams#LIFECYCLE_TOPIC} (default false)
 */
public record StreamOptions(
        Duration publisherTtl,
        int maxPollBytes,
        Duration storeRecheckInterval,
        boolean lifecycleEvents) {

    public static final StreamOptions DEFAULT =
            new StreamOptions(Duration.ofMinutes(15), 1 << 20, Duration.ofSeconds(1), false);

    public StreamOptions {
        requirePositive(publisherTtl, "publisherTtl");
        requirePositive(storeRecheckInterval, "storeRecheckInterval");
        if (maxPollBytes <= 0) {
            throw new IllegalArgumentException("maxPollBytes must be positive");
        }
    }

    public StreamOptions withPublisherTtl(Duration value) {
        return new StreamOptions(value, maxPollBytes, storeRecheckInterval, lifecycleEvents);
    }

    public StreamOptions withMaxPollBytes(int value) {
        return new StreamOptions(publisherTtl, value, storeRecheckInterval, lifecycleEvents);
    }

    public StreamOptions withStoreRecheckInterval(Duration value) {
        return new StreamOptions(publisherTtl, maxPollBytes, value, lifecycleEvents);
    }

    public StreamOptions withLifecycleEvents(boolean value) {
        return new StreamOptions(publisherTtl, maxPollBytes, storeRecheckInterval, value);
    }

    static void requirePositive(Duration d, String name) {
        if (d == null || d.isNegative() || d.isZero()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
