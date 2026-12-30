package com.anode.workflow.stream;

import java.time.Duration;

/**
 * Settings of a buffered {@link StreamPublisher}.
 *
 * @param batchInterval longest time an event waits in the buffer before an automatic flush
 *     (default 2 seconds); lower it for a livelier stream, raise it to write the store less often
 * @param maxBatchSize most events per batch, 0 for unbounded (default); reaching it also triggers
 *     a flush
 * @param maxRetryDuration how long a failing batch is retried before it is dropped and the error
 *     is raised (default 10 minutes); must be shorter than {@link StreamOptions#publisherTtl()}
 */
public record PublisherOptions(Duration batchInterval, int maxBatchSize, Duration maxRetryDuration) {

    public static final PublisherOptions DEFAULT =
            new PublisherOptions(Duration.ofSeconds(2), 0, Duration.ofMinutes(10));

    public PublisherOptions {
        StreamOptions.requirePositive(batchInterval, "batchInterval");
        StreamOptions.requirePositive(maxRetryDuration, "maxRetryDuration");
        if (maxBatchSize < 0) {
            throw new IllegalArgumentException("maxBatchSize must not be negative");
        }
    }

    public PublisherOptions withBatchInterval(Duration value) {
        return new PublisherOptions(value, maxBatchSize, maxRetryDuration);
    }

    public PublisherOptions withMaxBatchSize(int value) {
        return new PublisherOptions(batchInterval, value, maxRetryDuration);
    }

    public PublisherOptions withMaxRetryDuration(Duration value) {
        return new PublisherOptions(batchInterval, maxBatchSize, value);
    }
}
