package com.anode.workflow.stream;

import com.anode.workflow.service.runtime.RuntimeService;
import com.anode.workflow.storage.WorkflowStore;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import tools.jackson.databind.JsonNode;

/**
 * Durable, offset-addressed event streams, one per workflow case.
 *
 * <p>A case's stream is an append-only log of {@link StreamItem}s, each with a topic and a JSON
 * payload, addressed by the case id. Publishers append to it; subscribers read it from an offset
 * they keep themselves, so they can disconnect and resume where they left off.
 *
 * <ul>
 *   <li><b>Publishing.</b> {@link #publish(String, String, Object)} (or the {@link CaseStream} a
 *       task gets from {@code WorkflowContext.getStream()}) appends at once. A {@link
 *       StreamPublisher} from {@link #publisher(String)} buffers events and writes them in batches,
 *       each tagged with the publisher's id and a sequence number so a retried batch lands once.
 *   <li><b>Subscribing.</b> {@link #poll} long-polls for events past an offset; {@link
 *       #subscribe(String)} wraps it in an iterator that ends when the stream is closed and read
 *       to the end.
 *   <li><b>Ordering.</b> Offsets are assigned once and never change. Events of one publisher keep
 *       their publish order; events of concurrent publishers interleave in the order they reach
 *       the stream.
 *   <li><b>End of stream.</b> {@link #close(String)} marks the end. A {@code RuntimeService} given
 *       this hub through {@code setStreams} closes the stream when the case completes and reopens it
 *       when the case is reopened, and with {@link StreamOptions#lifecycleEvents()} publishes case
 *       and step events to {@link #LIFECYCLE_TOPIC}.
 *   <li><b>Growth.</b> The whole retained log is rewritten to the store on every append; {@link
 *       #truncate} drops events that subscribers no longer need.
 * </ul>
 *
 * <p>The log is stored through the {@link WorkflowStore} under {@value #STREAM}{@code + SEP +
 * caseId} as a {@link StreamState} ({@code WorkflowJson} handles it for text stores). Appends and
 * polls of the same case are serialized inside this hub, and polls waiting in this JVM wake as
 * soon as an event is appended here. Several JVMs may share a store: waiting polls re-read it every
 * {@link StreamOptions#storeRecheckInterval()}, but the store has no compare-and-set, so only one
 * JVM at a time should append to a given case's stream.
 *
 * <p>Instances are thread-safe. Use one hub per store and {@link #close()} it on shutdown to stop
 * the publishers' background flushing.
 */
public final class WorkflowStreams implements AutoCloseable {

    /** Key prefix of stream state in the store. */
    public static final String STREAM = "workflow_stream";

    /** Topic of the engine's case and step events. */
    public static final String LIFECYCLE_TOPIC = "workflow";

    /** {@link #LIFECYCLE_TOPIC} with its event type. */
    public static final Topic<LifecycleEvent> LIFECYCLE =
            Topic.of(LIFECYCLE_TOPIC, LifecycleEvent.class);

    private final WorkflowStore store;
    private final StreamOptions options;
    private final Clock clock;
    private final ConcurrentHashMap<String, Channel> channels = new ConcurrentHashMap<>();
    private ScheduledExecutorService scheduler;
    private boolean shutdown;

    public WorkflowStreams(WorkflowStore store) {
        this(store, StreamOptions.DEFAULT);
    }

    public WorkflowStreams(WorkflowStore store, StreamOptions options) {
        this(store, options, Clock.systemUTC());
    }

    WorkflowStreams(WorkflowStore store, StreamOptions options, Clock clock) {
        this.store = Objects.requireNonNull(store, "store");
        this.options = Objects.requireNonNull(options, "options");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public StreamOptions options() {
        return options;
    }

    /** Publishing handle bound to {@code caseId}. */
    public CaseStream forCase(String caseId) {
        return new CaseStream(this, caseId);
    }

    /**
     * Appends one event to the stream of {@code caseId} right away. {@code data} is converted to
     * JSON with Jackson (a {@link JsonNode} is kept as is).
     */
    public void publish(String caseId, String topic, Object data) {
        append(caseId, null, 0, List.of(new Pending(topic, StreamCodec.encode(data))));
    }

    /** Appends one event of a typed topic right away. */
    public <T> void publish(String caseId, Topic<T> topic, T data) {
        publish(caseId, topic.name(), data);
    }

    /** New buffered publisher for {@code caseId}, with default settings. */
    public StreamPublisher publisher(String caseId) {
        return publisher(caseId, PublisherOptions.DEFAULT);
    }

    /** New buffered publisher for {@code caseId}. Close it to flush and stop it. */
    public StreamPublisher publisher(String caseId, PublisherOptions publisherOptions) {
        if (publisherOptions.maxRetryDuration().compareTo(options.publisherTtl()) >= 0) {
            throw new IllegalArgumentException(
                    "maxRetryDuration ("
                            + publisherOptions.maxRetryDuration()
                            + ") must be shorter than publisherTtl ("
                            + options.publisherTtl()
                            + "), or a late retry could be written twice");
        }
        return new StreamPublisher(this, caseId, publisherOptions);
    }

    /**
     * Returns events of {@code caseId}'s stream from {@code fromOffset} on, waiting up to {@code
     * timeout} for at least one. Returns earlier, without events, when the stream is closed and
     * read to the end.
     *
     * @param topics topics to return; null or empty for all
     * @throws InterruptedException if the thread is interrupted while waiting
     */
    public PollResult poll(
            String caseId, long fromOffset, Collection<String> topics, Duration timeout)
            throws InterruptedException {
        Predicate<String> wanted =
                (topics == null || topics.isEmpty()) ? t -> true : Set.copyOf(topics)::contains;
        long deadline = System.nanoTime() + timeout.toNanos();
        long from = Math.max(0, fromOffset);
        boolean truncated = false;

        Channel channel = channel(caseId);
        channel.lock.lockInterruptibly();
        try {
            while (true) {
                StreamState state = load(caseId);
                if (from < state.baseOffset) {
                    from = state.baseOffset;
                    truncated = true;
                }
                List<StreamItem> out = new ArrayList<>();
                long next = from;
                int bytes = 0;
                boolean capped = false;
                for (long offset = from; offset < state.headOffset(); offset++) {
                    StreamItem item = state.items.get((int) (offset - state.baseOffset));
                    if (wanted.test(item.topic())) {
                        int size = StreamCodec.size(item);
                        if (!out.isEmpty() && bytes + size > options.maxPollBytes()) {
                            capped = true;
                            break;
                        }
                        out.add(item);
                        bytes += size;
                    }
                    next = offset + 1;
                }
                boolean atClosedEnd = state.closed && !capped && next >= state.headOffset();
                if (!out.isEmpty() || atClosedEnd) {
                    return new PollResult(List.copyOf(out), next, atClosedEnd, capped, truncated);
                }
                from = next;
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return new PollResult(List.of(), next, false, false, truncated);
                }
                channel.changed.awaitNanos(
                        Math.min(remaining, options.storeRecheckInterval().toNanos()));
            }
        } finally {
            channel.lock.unlock();
        }
    }

    /** Subscription to {@code caseId}'s stream, from offset 0 and on all topics unless changed. */
    public StreamSubscription subscribe(String caseId) {
        return new StreamSubscription(this, caseId);
    }

    /** Offset the next event of {@code caseId}'s stream will get. */
    public long headOffset(String caseId) {
        return read(caseId, StreamState::headOffset);
    }

    /** Offset of the oldest event still kept. */
    public long baseOffset(String caseId) {
        return read(caseId, s -> s.baseOffset);
    }

    /** Whether {@code caseId}'s stream is closed. */
    public boolean isClosed(String caseId) {
        return read(caseId, s -> s.closed);
    }

    /**
     * Drops the events below {@code upToOffset} (at most the head offset). A subscriber whose
     * offset falls below the new base continues from the base, with {@link PollResult#truncated()}
     * set on the poll that skipped.
     */
    public void truncate(String caseId, long upToOffset) {
        update(
                caseId,
                s -> {
                    long upTo = Math.min(upToOffset, s.headOffset());
                    if (upTo <= s.baseOffset) {
                        return false;
                    }
                    s.items.subList(0, (int) (upTo - s.baseOffset)).clear();
                    s.baseOffset = upTo;
                    return true;
                });
    }

    /**
     * Marks the end of {@code caseId}'s stream: subscriptions end once they have read everything.
     * Events can still be appended, but subscriptions that already ended will not see them.
     */
    public void close(String caseId) {
        update(caseId, s -> setClosed(s, true));
    }

    /** Reopens a closed stream, for a case that is reopened. */
    public void reopen(String caseId) {
        update(caseId, s -> setClosed(s, false));
    }

    /** Stops the background flushing of publishers. Publishers still flush when closed. */
    @Override
    public synchronized void close() {
        shutdown = true;
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }

    // ------------------------------------------------------------------ internals

    /** Appends a batch; false if this publisher already wrote this sequence. */
    boolean append(String caseId, String publisherId, long sequence, List<Pending> events) {
        return update(
                caseId,
                s -> {
                    long now = clock.millis();
                    if (publisherId != null) {
                        StreamState.PublisherMark mark = s.publishers.get(publisherId);
                        if (mark != null && sequence <= mark.sequence()) {
                            return false;
                        }
                    }
                    for (Pending p : events) {
                        s.items.add(new StreamItem(s.headOffset(), p.topic(), p.data(), now));
                    }
                    if (publisherId != null) {
                        s.publishers.put(
                                publisherId, new StreamState.PublisherMark(sequence, now));
                    }
                    long ttl = options.publisherTtl().toMillis();
                    s.publishers.values().removeIf(m -> now - m.lastSeenAt() > ttl);
                    return true;
                });
    }

    synchronized ScheduledExecutorService scheduler() {
        if (shutdown) {
            throw new IllegalStateException("WorkflowStreams is closed");
        }
        if (scheduler == null) {
            ScheduledThreadPoolExecutor executor =
                    new ScheduledThreadPoolExecutor(
                            2,
                            r -> {
                                Thread t = new Thread(r, "workflow-stream-flusher");
                                t.setDaemon(true);
                                return t;
                            });
            executor.setRemoveOnCancelPolicy(true);
            scheduler = executor;
        }
        return scheduler;
    }

    private static boolean setClosed(StreamState s, boolean closed) {
        if (s.closed == closed) {
            return false;
        }
        s.closed = closed;
        return true;
    }

    private interface Change {
        /** Applies the change; returns whether the state was modified. */
        boolean apply(StreamState state);
    }

    private boolean update(String caseId, Change change) {
        Channel channel = channel(caseId);
        channel.lock.lock();
        try {
            StreamState state = load(caseId);
            if (!change.apply(state)) {
                return false;
            }
            store.saveOrUpdate(key(caseId), state);
            channel.changed.signalAll();
            return true;
        } finally {
            channel.lock.unlock();
        }
    }

    private <R> R read(String caseId, java.util.function.Function<StreamState, R> f) {
        Channel channel = channel(caseId);
        channel.lock.lock();
        try {
            return f.apply(load(caseId));
        } finally {
            channel.lock.unlock();
        }
    }

    private StreamState load(String caseId) {
        StreamState state = store.get(StreamState.class, key(caseId));
        return state == null ? new StreamState() : state;
    }

    private static String key(String caseId) {
        return STREAM + RuntimeService.SEP + Objects.requireNonNull(caseId, "caseId");
    }

    private Channel channel(String caseId) {
        return channels.computeIfAbsent(caseId, k -> new Channel());
    }

    /** Event not yet written. */
    record Pending(String topic, JsonNode data) {
        Pending {
            Objects.requireNonNull(topic, "topic");
        }
    }

    /** Per-case lock and the condition polls wait on. */
    private static final class Channel {
        final ReentrantLock lock = new ReentrantLock();
        final Condition changed = lock.newCondition();
    }
}
