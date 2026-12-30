package com.anode.workflow.stream;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Reads a case's stream by long-polling, from an offset the caller can save and resume from.
 *
 * <pre>{@code
 * try (StreamSubscription sub = streams.subscribe(caseId).fromOffset(saved).topics("progress")) {
 *     for (StreamItem item : sub) {
 *         show(item);
 *         saved = sub.offset(); // resume point
 *     }
 * }
 * }</pre>
 *
 * <p>Iteration blocks while no event is available and ends when the stream is closed and read to
 * the end, when the subscription is closed (within one poll timeout), or when the thread is
 * interrupted (the interrupt flag stays set). Iterate from one thread; each call to {@link
 * #iterator()} continues from the current offset.
 */
public final class StreamSubscription implements Iterable<StreamItem>, AutoCloseable {

    private final WorkflowStreams streams;
    private final String caseId;
    private final ArrayDeque<StreamItem> buffer = new ArrayDeque<>();
    private List<String> topics = List.of();
    private Duration pollTimeout = Duration.ofSeconds(30);
    private Duration pollCooldown = Duration.ofMillis(100);

    private long pollOffset;
    private boolean ended;
    private boolean lastCapped = true;
    private long lastPollNanos;
    private boolean truncationSeen;
    private volatile boolean cancelled;

    StreamSubscription(WorkflowStreams streams, String caseId) {
        this.streams = streams;
        this.caseId = caseId;
    }

    /** Starts reading at {@code offset} (default 0). */
    public StreamSubscription fromOffset(long offset) {
        this.pollOffset = offset;
        this.buffer.clear();
        return this;
    }

    /** Only events of these topics (default all). */
    public StreamSubscription topics(String... names) {
        this.topics = List.copyOf(Arrays.asList(names));
        return this;
    }

    /** Only events of these topics (default all). */
    public StreamSubscription topics(Topic<?>... handles) {
        this.topics = Arrays.stream(handles).map(Topic::name).toList();
        return this;
    }

    /** How long one poll waits for events (default 30 seconds). */
    public StreamSubscription pollTimeout(Duration value) {
        StreamOptions.requirePositive(value, "pollTimeout");
        this.pollTimeout = value;
        return this;
    }

    /** Least time between two polls, unless the last one was capped (default 100 ms). */
    public StreamSubscription pollCooldown(Duration value) {
        this.pollCooldown = value;
        return this;
    }

    /** Offset of the next event this subscription will deliver: save it to resume later. */
    public long offset() {
        StreamItem next = buffer.peek();
        return next == null ? pollOffset : next.offset();
    }

    /** Whether events were skipped because they had been truncated before being read. */
    public boolean truncationSeen() {
        return truncationSeen;
    }

    /** Stops the iteration. */
    @Override
    public void close() {
        cancelled = true;
    }

    @Override
    public Iterator<StreamItem> iterator() {
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return fill();
            }

            @Override
            public StreamItem next() {
                if (!fill()) {
                    throw new NoSuchElementException();
                }
                return buffer.poll();
            }
        };
    }

    /** The events as a sequential, blocking {@link Stream}. */
    public Stream<StreamItem> stream() {
        return StreamSupport.stream(
                Spliterators.spliteratorUnknownSize(
                        iterator(), Spliterator.ORDERED | Spliterator.NONNULL),
                false);
    }

    private boolean fill() {
        while (buffer.isEmpty()) {
            if (ended || cancelled || Thread.currentThread().isInterrupted()) {
                return false;
            }
            try {
                if (!lastCapped) {
                    long wait = lastPollNanos + pollCooldown.toNanos() - System.nanoTime();
                    if (wait > 0) {
                        TimeUnit.NANOSECONDS.sleep(wait);
                    }
                }
                PollResult result = streams.poll(caseId, pollOffset, topics, pollTimeout);
                lastPollNanos = System.nanoTime();
                lastCapped = result.capped();
                truncationSeen |= result.truncated();
                buffer.addAll(result.items());
                pollOffset = result.nextOffset();
                ended = result.closed();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }
}
