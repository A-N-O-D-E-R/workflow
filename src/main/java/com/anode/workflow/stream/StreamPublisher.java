package com.anode.workflow.stream;

import com.anode.workflow.stream.WorkflowStreams.Pending;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import lombok.extern.slf4j.Slf4j;

/**
 * Buffered publisher to one case's stream.
 *
 * <p>{@link #publish} only adds the event to an in-memory buffer. The buffer is written as one
 * batch every {@link PublisherOptions#batchInterval()}, when it reaches {@link
 * PublisherOptions#maxBatchSize()}, on a {@code forceFlush} publish, on {@link #flush()} and on
 * {@link #close()}. Each batch carries this publisher's id and the next sequence number; a batch
 * that fails is retried with the same number, so it lands in the stream once. A batch still failing
 * after {@link PublisherOptions#maxRetryDuration()} is dropped and a {@link
 * StreamPublishException} is thrown by the next {@code publish}, {@code flush} or {@code close}.
 *
 * <p>Events still in the buffer are lost if the process dies. A new publisher (for instance in a
 * retried task) has a new id, so its events never deduplicate against an earlier publisher's.
 *
 * <p>Thread-safe; events published from one thread keep their order.
 */
@Slf4j
public final class StreamPublisher implements AutoCloseable {

    private static final Duration FIRST_BACKOFF = Duration.ofMillis(100);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(5);

    private final WorkflowStreams streams;
    private final String caseId;
    private final PublisherOptions options;
    private final String publisherId = UUID.randomUUID().toString();

    private final ArrayDeque<Pending> buffer = new ArrayDeque<>();
    private final ReentrantLock flushLock = new ReentrantLock();
    private final ScheduledFuture<?> periodicFlush;

    /** Guarded by flushLock. */
    private long sequence;

    /** Batch being written, kept across attempts. Guarded by flushLock. */
    private Batch inFlight;

    private volatile StreamPublishException failure;
    private volatile boolean closed;

    StreamPublisher(WorkflowStreams streams, String caseId, PublisherOptions options) {
        this.streams = streams;
        this.caseId = caseId;
        this.options = options;
        long interval = options.batchInterval().toNanos();
        this.periodicFlush =
                streams.scheduler()
                        .scheduleWithFixedDelay(
                                this::backgroundFlush, interval, interval, TimeUnit.NANOSECONDS);
    }

    /** Unique id of this publisher, tagged on each of its batches. */
    public String publisherId() {
        return publisherId;
    }

    public String caseId() {
        return caseId;
    }

    /** Buffers an event; it is written with the next batch. */
    public void publish(String topic, Object data) {
        publish(topic, data, false);
    }

    /**
     * Buffers an event. With {@code forceFlush} the buffer is written right away in the background;
     * the call does not wait for it.
     */
    public void publish(String topic, Object data, boolean forceFlush) {
        ensureOpen();
        raiseFailure();
        Pending event = new Pending(topic, StreamCodec.encode(data));
        int size;
        synchronized (buffer) {
            buffer.add(event);
            size = buffer.size();
        }
        boolean full = options.maxBatchSize() > 0 && size >= options.maxBatchSize();
        if (forceFlush || full) {
            streams.scheduler().execute(this::backgroundFlush);
        }
    }

    public <T> void publish(Topic<T> topic, T data) {
        publish(topic.name(), data, false);
    }

    public <T> void publish(Topic<T> topic, T data, boolean forceFlush) {
        publish(topic.name(), data, forceFlush);
    }

    /** Writes everything buffered so far, waiting for it. */
    public void flush() {
        raiseFailure();
        flushNow();
        raiseFailure();
    }

    /** Flushes the buffer and stops this publisher. */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        periodicFlush.cancel(false);
        flushNow();
        raiseFailure();
    }

    private void backgroundFlush() {
        try {
            flushNow();
        } catch (RuntimeException e) {
            log.error("Stream publisher {} of case {}: flush failed", publisherId, caseId, e);
        }
    }

    private void flushNow() {
        flushLock.lock();
        try {
            while (true) {
                if (inFlight == null) {
                    List<Pending> events = take();
                    if (events.isEmpty()) {
                        return;
                    }
                    inFlight = new Batch(++sequence, events);
                }
                if (!send(inFlight)) {
                    return; // interrupted: the batch stays in flight for the next flush
                }
                inFlight = null;
            }
        } finally {
            flushLock.unlock();
        }
    }

    private List<Pending> take() {
        synchronized (buffer) {
            int max = options.maxBatchSize() > 0 ? options.maxBatchSize() : Integer.MAX_VALUE;
            List<Pending> events = new ArrayList<>(Math.min(buffer.size(), max));
            while (!buffer.isEmpty() && events.size() < max) {
                events.add(buffer.poll());
            }
            return events;
        }
    }

    /** Writes a batch, retrying; false if interrupted. Drops it after the retry window. */
    private boolean send(Batch batch) {
        long start = System.nanoTime();
        long backoff = FIRST_BACKOFF.toNanos();
        while (true) {
            try {
                streams.append(caseId, publisherId, batch.sequence(), batch.events());
                return true;
            } catch (RuntimeException e) {
                long elapsed = System.nanoTime() - start;
                if (elapsed + backoff > options.maxRetryDuration().toNanos()) {
                    inFlight = null;
                    failure =
                            new StreamPublishException(
                                    "Dropped batch "
                                            + batch.sequence()
                                            + " ("
                                            + batch.events().size()
                                            + " events) of publisher "
                                            + publisherId
                                            + " for case "
                                            + caseId,
                                    e);
                    log.error(failure.getMessage(), e);
                    return true;
                }
                log.warn(
                        "Stream publisher {} of case {}: batch {} failed, retrying",
                        publisherId,
                        caseId,
                        batch.sequence(),
                        e);
                try {
                    TimeUnit.NANOSECONDS.sleep(backoff);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                backoff = Math.min(backoff * 2, MAX_BACKOFF.toNanos());
            }
        }
    }

    private void raiseFailure() {
        StreamPublishException f = failure;
        if (f != null) {
            failure = null;
            throw f;
        }
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Publisher " + publisherId + " is closed");
        }
    }

    private record Batch(long sequence, List<Pending> events) {}
}
